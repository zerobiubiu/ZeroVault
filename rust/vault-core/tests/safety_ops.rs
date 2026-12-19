//! 凭据语义、标准密码学向量、全格式创建回环、锁库清零、资源上限与缺陷修复测试。

use std::sync::{Arc, Mutex};
use vault_core::crypto::{
    aes_cbc_decrypt, aes_cbc_encrypt, argon2_derive, chacha20_xor, chacha20_xor_with_counter,
    hmac_sha1, hmac_sha256, sha256, sha512, twofish_cbc_decrypt, twofish_cbc_encrypt,
    Argon2Algorithm,
};
use vault_core::error::ErrorCode;
use vault_core::header::{parse_variant_dictionary, serialize_variant_dictionary, VariantValue};
use vault_core::model::FieldValue;
use vault_core::util::{decode_utf8, encode_utf8, from_hex, parse_kdbx_time, to_base64, to_hex};
use vault_core::{
    build_credentials_from_mode, create_vault, derive_composite_key, generate_keyfile_v2,
    load_vault, parse_keyfile_component, CredentialMode, KdbxCipher, KdbxKdfType, KdbxVersion,
    PrecomputedTransformedKey, Vault, VaultCreateOptions, VaultCredentials,
    VaultCryptoSettingsPatch, VaultEntryInput, VaultFieldPatch, VaultGroupInput,
    VaultHistorySnapshot,
};
use zeroize::ZeroizeOnDrop;

fn assert_zeroize_on_drop<T: ZeroizeOnDrop>() {}
fn assert_send_sync<T: Send + Sync>() {}

#[test]
fn credentials_semantics_and_keyfiles() {
    assert_zeroize_on_drop::<VaultCredentials>();
    assert_zeroize_on_drop::<PrecomputedTransformedKey>();
    assert_zeroize_on_drop::<Vault>();
    assert_zeroize_on_drop::<FieldValue>();
    assert_send_sync::<Vault>();

    let key_file = vec![0x5au8; 32];
    let key_only =
        derive_composite_key(&VaultCredentials::new(None, Some(key_file.clone()))).unwrap();
    let empty_pwd_and_key =
        derive_composite_key(&VaultCredentials::new(Some(String::new()), Some(key_file))).unwrap();
    let empty_pwd_only = derive_composite_key(&VaultCredentials::empty_password()).unwrap();
    assert_ne!(to_hex(&key_only), to_hex(&empty_pwd_and_key));
    assert_ne!(to_hex(&empty_pwd_only), to_hex(&empty_pwd_and_key));
    assert_eq!(key_only.len(), 32);
    assert_eq!(empty_pwd_and_key.len(), 32);
    assert_eq!(empty_pwd_only.len(), 32);

    let err = derive_composite_key(&VaultCredentials::new(None, None)).unwrap_err();
    assert_eq!(err.code, ErrorCode::InvalidCredentials);

    let keyfile_v2 = generate_keyfile_v2().unwrap();
    let parsed = parse_keyfile_component(&keyfile_v2).unwrap();
    assert_eq!(parsed.len(), 32);
    let text = String::from_utf8(keyfile_v2.clone()).unwrap();
    let hash_start = text.find("Hash=\"").unwrap() + 6;
    let hash_bytes = text.as_bytes();
    let flipped = if hash_bytes[hash_start] == b'0' {
        '1'
    } else {
        '0'
    };
    let mut corrupted = text.clone();
    corrupted.replace_range(hash_start..hash_start + 1, &flipped.to_string());
    let err = parse_keyfile_component(corrupted.as_bytes()).unwrap_err();
    assert_eq!(err.code, ErrorCode::InvalidKeyfile);

    let raw32: Vec<u8> = (0..32u8).collect();
    let parsed_raw = parse_keyfile_component(&raw32).unwrap();
    assert_eq!(to_hex(&parsed_raw), to_hex(&raw32));
    let hex64 = to_hex(&raw32).into_bytes();
    assert_eq!(
        to_hex(&parse_keyfile_component(&hex64).unwrap()),
        to_hex(&raw32)
    );
    let v1_xml = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<KeyFile><Meta><Version>1.00</Version></Meta><Key><Data>{}</Data></Key></KeyFile>",
        to_base64(&raw32)
    );
    assert_eq!(
        to_hex(&parse_keyfile_component(v1_xml.as_bytes()).unwrap()),
        to_hex(&raw32)
    );
    assert_eq!(
        to_hex(&parse_keyfile_component(&[]).unwrap()),
        to_hex(&sha256(&[]))
    );
    let xxe = b"<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]><KeyFile/>";
    assert!(parse_keyfile_component(xxe).is_err());

    let kf = vec![1u8, 2, 3];
    let pwd_only = build_credentials_from_mode(CredentialMode::PasswordOnly, "pw", None).unwrap();
    assert_eq!(pwd_only.password_str(), Some("pw"));
    let empty_pwd =
        build_credentials_from_mode(CredentialMode::EmptyPasswordOnly, "ignored", None).unwrap();
    assert_eq!(empty_pwd.password_str(), Some(""));
    let only_kf =
        build_credentials_from_mode(CredentialMode::KeyfileOnly, "ignored", Some(kf.clone()))
            .unwrap();
    assert_eq!(only_kf.password_str(), None);
    assert_eq!(only_kf.key_file_bytes(), Some(&kf[..]));
    let both =
        build_credentials_from_mode(CredentialMode::PasswordAndKeyfile, "", Some(kf)).unwrap();
    assert_eq!(both.password_str(), Some(""));
    assert!(both.key_file_bytes().is_some());
    assert!(build_credentials_from_mode(CredentialMode::KeyfileOnly, "", None).is_err());
}

#[test]
fn strict_utf8_and_crypto_standard_vectors() {
    let sample = "ZeroVault 密码库🔐🚀 — café & 日本語";
    let bytes = encode_utf8(sample);
    assert_eq!(decode_utf8(&bytes).unwrap(), sample);
    let mut with_bom = vec![0xef, 0xbb, 0xbf];
    with_bom.extend_from_slice(&bytes);
    assert_eq!(decode_utf8(&with_bom).unwrap(), sample);
    for invalid in [
        vec![0x80],
        vec![0xc0, 0xaf],
        vec![0xe5, 0xaf],
        vec![0xed, 0xa0, 0x80],
    ] {
        assert!(decode_utf8(&invalid).is_err());
    }

    assert_eq!(
        to_hex(&sha256(b"abc")),
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    );
    assert_eq!(
        to_hex(&sha512(b"abc")),
        "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f"
    );
    assert_eq!(
        to_hex(&hmac_sha1(&[0x0b; 20], b"Hi There")),
        "b617318655057264e28bc0b6fb378c8ef146be00"
    );
    assert_eq!(
        to_hex(&hmac_sha256(&[0x0b; 20], b"Hi There")),
        "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7"
    );

    // NIST SP 800-38A AES-256-CBC 第一块向量
    let aes_key =
        from_hex("603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4").unwrap();
    let iv = from_hex("000102030405060708090a0b0c0d0e0f").unwrap();
    let plaintext = from_hex("6bc1bee22e409f96e93d7e117393172a").unwrap();
    let ct = aes_cbc_encrypt(&aes_key, &iv, &plaintext).unwrap();
    assert_eq!(to_hex(&ct[..16]), "f58c4c04d6e5f1ba779eabfb5f7bfbd6");
    assert_eq!(aes_cbc_decrypt(&aes_key, &iv, &ct).unwrap(), plaintext);

    // RFC 8439 §2.3.2 ChaCha20 密钥流块向量（counter = 1）
    let cc_key: Vec<u8> = (0..32u8).collect();
    let cc_nonce = from_hex("000000090000004a00000000").unwrap();
    let zero_block = vec![0u8; 64];
    let stream = chacha20_xor_with_counter(&cc_key, &cc_nonce, 1, &zero_block).unwrap();
    assert_eq!(
        to_hex(&stream),
        "10f1e7e4d13b5915500fdd1fa32071c4c7d1f4c733c068030422aa9ac3d46c4ed2826446079faa0914c2d705d98b02a2b5129cd1de164eb9cbd083e8a2503c4e"
    );
    let mut rt = chacha20_xor(&cc_key, &cc_nonce, b"hello chacha20").unwrap();
    assert_ne!(rt, b"hello chacha20");
    rt = chacha20_xor(&cc_key, &cc_nonce, &rt).unwrap();
    assert_eq!(rt, b"hello chacha20");

    // RFC 9106 Argon2 标准向量（含 secret + associated data）
    use argon2::{Algorithm, Argon2, AssociatedData, ParamsBuilder, Version};
    fn rfc9106_tag(algorithm: Algorithm, version: Version) -> [u8; 32] {
        let params = ParamsBuilder::new()
            .m_cost(32)
            .t_cost(3)
            .p_cost(4)
            .data(AssociatedData::new(&[0x04; 12]).unwrap())
            .output_len(32)
            .build()
            .unwrap();
        let ctx = Argon2::new_with_secret(&[0x03; 8], algorithm, version, params).unwrap();
        let mut out = [0u8; 32];
        ctx.hash_password_into(&[0x01; 32], &[0x02; 16], &mut out)
            .unwrap();
        out
    }
    assert_eq!(
        to_hex(&rfc9106_tag(Algorithm::Argon2id, Version::V0x13)),
        "0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659"
    );
    assert_eq!(
        to_hex(&rfc9106_tag(Algorithm::Argon2d, Version::V0x10)),
        "96a9d4e5a1734092c85e29f410a45914a5dd1f5cbf08b2670da68a0285abf32b"
    );
    // 我们的 Argon2id wrapper 与参考实现 KAT（password/somesalt，m=256KiB,t=2,p=1）一致
    let derived = argon2_derive(
        Argon2Algorithm::Id,
        0x13,
        b"password",
        b"somesalt",
        2,
        256,
        1,
        32,
    )
    .unwrap();
    assert_eq!(
        to_hex(&derived),
        "9dfeb910e80bad0311fee20f9c0e2b12c17987b4cac90c2ef54d5b3021c68bfe"
    );

    // Twofish-CBC 往返（Twofish 不依赖旧 TS fallback；实际互操作由外部样本阶段补齐）
    let tf_key = [0x42u8; 32];
    let tf_iv = [0x24u8; 16];
    let tf_ct = twofish_cbc_encrypt(&tf_key, &tf_iv, b"twofish synthetic block").unwrap();
    let tf_pt = twofish_cbc_decrypt(&tf_key, &tf_iv, &tf_ct).unwrap();
    assert_eq!(tf_pt, b"twofish synthetic block");

    // 16 字节密钥的 Twofish 官方单块零向量验证 crate 实现
    use twofish::cipher::{BlockEncrypt, KeyInit};
    let cipher = twofish::Twofish::new_from_slice(&[0u8; 16]).unwrap();
    let mut block = twofish::cipher::generic_array::GenericArray::clone_from_slice(&[0u8; 16]);
    cipher.encrypt_block(&mut block);
    assert_eq!(to_hex(&block), "9f589f5cf6122c32b6bfec2f2ae8c35a");
}

#[test]
fn create_serialize_reload_all_formats() {
    let password = "SYNTHETIC-CREATE-TEST-PASSWORD".to_string();
    let creds = VaultCredentials::password(password.clone());
    let cases = vec![
        (
            "4.1-aes-aeskdf",
            VaultCreateOptions {
                name: Some("Case 4.1 AES".to_string()),
                version: Some(KdbxVersion::V4_1),
                cipher: Some(KdbxCipher::Aes256Cbc),
                kdf: Some(KdbxKdfType::AesKdf),
                aes_rounds: Some(1000),
                ..Default::default()
            },
        ),
        (
            "4.1-chacha-argon2id",
            VaultCreateOptions {
                name: Some("Case 4.1 ChaCha".to_string()),
                version: Some(KdbxVersion::V4_1),
                cipher: Some(KdbxCipher::ChaCha20),
                kdf: Some(KdbxKdfType::Argon2id),
                kdf_iterations: Some(1),
                kdf_memory_kib: Some(1024),
                kdf_parallelism: Some(1),
                ..Default::default()
            },
        ),
        (
            "4.0-twofish-argon2d",
            VaultCreateOptions {
                name: Some("Case 4.0 Twofish".to_string()),
                version: Some(KdbxVersion::V4_0),
                cipher: Some(KdbxCipher::TwofishCbc),
                kdf: Some(KdbxKdfType::Argon2d),
                kdf_iterations: Some(1),
                kdf_memory_kib: Some(1024),
                kdf_parallelism: Some(1),
                ..Default::default()
            },
        ),
        (
            "3.1-aes-aeskdf",
            VaultCreateOptions {
                name: Some("Case 3.1 AES".to_string()),
                version: Some(KdbxVersion::V3_1),
                cipher: Some(KdbxCipher::Aes256Cbc),
                aes_rounds: Some(1000),
                ..Default::default()
            },
        ),
    ];
    for (label, options) in cases {
        let mut vault = create_vault(&creds, &options).unwrap();
        let group = vault
            .upsert_group(&VaultGroupInput {
                name: "测试分组".to_string(),
                notes: Some("notes".to_string()),
                icon_id: Some(49),
                ..Default::default()
            })
            .unwrap();
        let entry = vault
            .upsert_entry(&VaultEntryInput {
                group_id: Some(group.id.clone()),
                title: format!("Entry {label}"),
                username: "user".to_string(),
                url: "https://example.test".to_string(),
                notes: Some("line1\nline2".to_string()),
                password: Some("secret-password".to_string()),
                totp_uri: Some(
                    "otpauth://totp/Test:user?secret=JBSWY3DPEHPK3PXP&issuer=Test".to_string(),
                ),
                tags: Some(vec!["tag1".to_string(), "tag2".to_string()]),
                custom_fields: Some(vec![
                    VaultFieldPatch {
                        key: "ProtectedCustom".to_string(),
                        value: Some("custom-secret".to_string()),
                        protected: Some(true),
                    },
                    VaultFieldPatch {
                        key: "PlainCustom".to_string(),
                        value: Some("plain-value".to_string()),
                        protected: Some(false),
                    },
                ]),
                ..Default::default()
            })
            .unwrap();
        let attachment = vault
            .add_attachment(&entry.id, "note.txt", b"SYNTHETIC ATTACHMENT DATA")
            .unwrap();
        // 更新一次生成历史快照
        let entry2 = vault
            .upsert_entry(&VaultEntryInput {
                id: Some(entry.id.clone()),
                group_id: Some(group.id.clone()),
                title: format!("Entry {label} Updated"),
                username: "user".to_string(),
                url: "https://example.test".to_string(),
                notes: Some("updated notes".to_string()),
                password: Some("secret-password-new".to_string()),
                ..Default::default()
            })
            .unwrap();
        assert_eq!(entry2.title, format!("Entry {label} Updated"));
        let bytes = vault.serialize().unwrap();
        let loaded = load_vault(&bytes, &creds).unwrap_or_else(|e| panic!("{label} reload: {e}"));
        assert_eq!(loaded.format().version, options.version.unwrap());
        assert_eq!(loaded.format().cipher, options.cipher.unwrap());
        assert_eq!(loaded.name(), options.name.as_deref().unwrap());
        assert_eq!(
            loaded.read_field(&entry.id, "Password").unwrap(),
            "secret-password-new"
        );
        assert_eq!(
            loaded.read_field(&entry.id, "ProtectedCustom").unwrap(),
            "custom-secret"
        );
        assert_eq!(
            loaded.read_attachment(&entry.id, &attachment.id).unwrap(),
            b"SYNTHETIC ATTACHMENT DATA"
        );
        let detail = loaded.get_entry(&entry.id).unwrap();
        assert_eq!(detail.history.len(), 1);
        assert_eq!(detail.attachments[0].name, "note.txt");
        assert!(loaded.read_totp_config(&entry.id).unwrap().is_some());
        assert_eq!(
            loaded.search_entries("Entry").unwrap().len(),
            1,
            "{label} search index after reload"
        );
    }
    // KDBX 3.1 拒绝 ChaCha20
    let err = create_vault(
        &creds,
        &VaultCreateOptions {
            version: Some(KdbxVersion::V3_1),
            cipher: Some(KdbxCipher::ChaCha20),
            ..Default::default()
        },
    )
    .unwrap_err();
    assert_eq!(err.code, ErrorCode::InvalidEdit);
}

#[test]
fn orphan_binary_cleanup_and_history_attachment_retention() {
    let creds = VaultCredentials::password("SYNTHETIC-ORPHAN-TEST");
    let opts = VaultCreateOptions {
        version: Some(KdbxVersion::V4_1),
        cipher: Some(KdbxCipher::Aes256Cbc),
        kdf: Some(KdbxKdfType::AesKdf),
        aes_rounds: Some(1000),
        ..Default::default()
    };
    let mut vault = create_vault(&creds, &opts).unwrap();
    let entry = vault
        .upsert_entry(&VaultEntryInput {
            title: "Orphan Entry".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            ..Default::default()
        })
        .unwrap();
    vault
        .add_attachment(&entry.id, "orphan.bin", b"temporary bytes")
        .unwrap();
    assert_eq!(vault.binaries4.len(), 1);
    // 移除当前附件，但先生成历史快照引用它 -> 仍被历史引用，不得回收
    vault
        .upsert_entry(&VaultEntryInput {
            id: Some(entry.id.clone()),
            group_id: None,
            title: "Orphan Entry".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            ..Default::default()
        })
        .unwrap();
    let attachment_id = vault.get_entry(&entry.id).unwrap().attachments[0]
        .id
        .clone();
    vault.remove_attachment(&entry.id, &attachment_id).unwrap();
    assert!(vault.get_entry(&entry.id).unwrap().attachments.is_empty());
    assert_eq!(vault.binaries4.len(), 1, "历史引用仍存在时不得清理二进制");
    // 永久删除条目 -> 历史快照一并删除，回收孤儿附件
    vault.delete_entry(&entry.id, true).unwrap();
    assert!(
        vault.binaries4.is_empty(),
        "永久删除后 binaries4 不得存在孤儿附件"
    );
    let bytes = vault.serialize().unwrap();
    let reloaded = load_vault(&bytes, &creds).unwrap();
    assert!(reloaded.list_entries(true).unwrap().is_empty());

    // 永久删除分组中的附件条目同样回收孤儿附件
    let group = vault
        .upsert_group(&VaultGroupInput {
            name: "Group".to_string(),
            ..Default::default()
        })
        .unwrap();
    let entry2 = vault
        .upsert_entry(&VaultEntryInput {
            group_id: Some(group.id.clone()),
            title: "Group Entry".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            ..Default::default()
        })
        .unwrap();
    vault
        .add_attachment(&entry2.id, "g.bin", b"group bytes")
        .unwrap();
    assert_eq!(vault.binaries4.len(), 1);
    vault.delete_group(&group.id, true).unwrap();
    assert!(vault.binaries4.is_empty());
    assert!(vault.groups.values().all(|g| g.uuid != group.id));
}

#[test]
fn resource_limits_and_timestamp_boundaries() {
    let creds = VaultCredentials::password("SYNTHETIC-LIMIT-TEST");
    for options in [
        VaultCreateOptions {
            aes_rounds: Some(999),
            ..Default::default()
        },
        VaultCreateOptions {
            aes_rounds: Some(10_000_001),
            ..Default::default()
        },
        VaultCreateOptions {
            kdf_iterations: Some(0),
            ..Default::default()
        },
        VaultCreateOptions {
            kdf_iterations: Some(101),
            ..Default::default()
        },
        VaultCreateOptions {
            kdf_memory_kib: Some(512),
            ..Default::default()
        },
        VaultCreateOptions {
            kdf_memory_kib: Some(300_000),
            ..Default::default()
        },
        VaultCreateOptions {
            kdf_parallelism: Some(0),
            ..Default::default()
        },
        VaultCreateOptions {
            kdf_parallelism: Some(17),
            ..Default::default()
        },
    ] {
        let err = create_vault(&creds, &options).unwrap_err();
        assert_eq!(err.code, ErrorCode::InvalidEdit, "err={err}");
    }

    // 极大 int64 时间戳受控错误（不 panic）
    let extreme = to_base64(&i64::MAX.to_le_bytes());
    let err = parse_kdbx_time(&extreme).unwrap_err();
    assert_eq!(err.code, ErrorCode::InvalidFile);
    let extreme_min = to_base64(&i64::MIN.to_le_bytes());
    assert!(parse_kdbx_time(&extreme_min).is_err());
    // 合法时间解析
    assert_eq!(parse_kdbx_time("").unwrap(), None);
    assert_eq!(
        parse_kdbx_time("2026-01-01T00:00:00.000Z").unwrap(),
        Some(1_767_225_600_000)
    );

    // VariantDictionary 未知值类型扩展容错并原样保留
    let mut vd_bytes = Vec::new();
    vd_bytes.extend_from_slice(&0x0100u16.to_le_bytes());
    vd_bytes.push(0x77);
    vd_bytes.extend_from_slice(&1u32.to_le_bytes());
    vd_bytes.extend_from_slice(b"X");
    vd_bytes.extend_from_slice(&3u32.to_le_bytes());
    vd_bytes.extend_from_slice(&[1, 2, 3]);
    vd_bytes.push(0x00);
    let vd = parse_variant_dictionary(&vd_bytes).unwrap();
    assert_eq!(
        vd.get("X"),
        Some(&VariantValue::Unknown {
            type_id: 0x77,
            data: vec![1, 2, 3]
        })
    );
    assert_eq!(serialize_variant_dictionary(&vd).unwrap(), vd_bytes);

    // 保存上限：超过 64 MiB 内容必须返回 RESOURCE_LIMIT 而非生成不可加载文件
    let mut vault = create_vault(
        &creds,
        &VaultCreateOptions {
            aes_rounds: Some(1000),
            kdf: Some(KdbxKdfType::AesKdf),
            ..Default::default()
        },
    )
    .unwrap();
    let entry = vault
        .upsert_entry(&VaultEntryInput {
            title: "Huge".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            ..Default::default()
        })
        .unwrap();
    let huge = "A".repeat(64 * 1024 * 1024 + 1);
    vault
        .entries
        .get_mut(&entry.id)
        .unwrap()
        .fields
        .insert("HugeField".to_string(), FieldValue::new(false, huge));
    let err = vault.serialize().unwrap_err();
    assert_eq!(err.code, ErrorCode::ResourceLimit);
}

#[test]
fn lock_wipes_state_and_rejects_concurrent_delayed_access() {
    let creds = VaultCredentials::password("SYNTHETIC-LOCK-TEST");
    let mut vault = create_vault(
        &creds,
        &VaultCreateOptions {
            aes_rounds: Some(1000),
            kdf: Some(KdbxKdfType::AesKdf),
            ..Default::default()
        },
    )
    .unwrap();
    let entry = vault
        .upsert_entry(&VaultEntryInput {
            title: "Lock Entry".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            password: Some("secret".to_string()),
            ..Default::default()
        })
        .unwrap();
    let entry_id = entry.id.clone();
    vault.lock();
    assert!(vault.is_locked());
    assert!(vault.entries.is_empty());
    assert!(vault.groups.is_empty());
    assert!(vault.binaries4.is_empty());
    assert!(vault.binaries3.is_empty());
    assert!(vault.composite_key.is_empty());
    assert!(vault.kdf.salt.is_empty());
    assert!(vault.kdf_cache.is_none());
    for res in [
        vault.list_entries(true).map(|_| ()),
        vault.list_groups().map(|_| ()),
        vault.get_entry(&entry_id).map(|_| ()),
        vault.read_field(&entry_id, "Password").map(|_| ()),
        vault.export_autofill_entries().map(|_| ()),
        vault.export_biometric_kdf_cache().map(|_| ()),
        vault.fork().map(|_| ()),
    ] {
        let err = res.unwrap_err();
        assert_eq!(err.code, ErrorCode::Locked);
    }
    let err = vault.serialize().unwrap_err();
    assert_eq!(err.code, ErrorCode::Locked);
    let err = vault
        .upsert_entry(&VaultEntryInput {
            title: "After Lock".to_string(),
            username: "".to_string(),
            url: "".to_string(),
            ..Default::default()
        })
        .unwrap_err();
    assert_eq!(err.code, ErrorCode::Locked);

    // 并发/延迟访问：共享会话上锁后所有线程统一得到 LOCKED
    let shared = Arc::new(Mutex::new(vault));
    let mut handles = Vec::new();
    for _ in 0..4 {
        let shared_clone = Arc::clone(&shared);
        let entry_id_clone = entry_id.clone();
        handles.push(std::thread::spawn(move || {
            let guard = shared_clone.lock().unwrap();
            let err = guard.list_entries(true).unwrap_err();
            assert_eq!(err.code, ErrorCode::Locked);
            let err = guard.read_field(&entry_id_clone, "Password").unwrap_err();
            assert_eq!(err.code, ErrorCode::Locked);
        }));
    }
    for handle in handles {
        handle.join().unwrap();
    }
    // 同时确认未锁定前可正常访问
    let mut fresh = create_vault(
        &creds,
        &VaultCreateOptions {
            aes_rounds: Some(1000),
            kdf: Some(KdbxKdfType::AesKdf),
            ..Default::default()
        },
    )
    .unwrap();
    let saved = fresh
        .upsert_entry(&VaultEntryInput {
            title: "Before Lock".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            ..Default::default()
        })
        .unwrap();
    assert_eq!(fresh.read_field(&saved.id, "Title").unwrap(), "Before Lock");
    // 修改加密设置边界与升级接口可调用
    let patch = VaultCryptoSettingsPatch {
        cipher: Some(KdbxCipher::ChaCha20),
        kdf: Some(KdbxKdfType::Argon2id),
        kdf_iterations: Some(1),
        kdf_memory_kib: Some(1024),
        kdf_parallelism: Some(1),
        ..Default::default()
    };
    fresh.update_cryptosettings(&patch).unwrap();
    let settings = fresh.get_cryptosettings().unwrap();
    assert_eq!(settings.cipher, KdbxCipher::ChaCha20);
    assert_eq!(settings.kdf, KdbxKdfType::Argon2id);
    // 保持 VaultHistorySnapshot 导出使用（避免未使用导入）
    let _ = std::mem::size_of::<VaultHistorySnapshot>();
}

#[test]
fn empty_password_and_totp_clear_fields_while_none_preserves() {
    let creds = VaultCredentials::password("SYNTHETIC-CLEAR-FIELDS-TEST");
    let opts = VaultCreateOptions {
        version: Some(KdbxVersion::V4_1),
        cipher: Some(KdbxCipher::Aes256Cbc),
        kdf: Some(KdbxKdfType::AesKdf),
        aes_rounds: Some(1000),
        ..Default::default()
    };
    let mut vault = create_vault(&creds, &opts).unwrap();
    let entry = vault
        .upsert_entry(&VaultEntryInput {
            title: "Clear Fields Entry".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            password: Some("OLD-PASSWORD".to_string()),
            totp_uri: Some("otpauth://totp/Test?secret=JBSWY3DPEHPK3PXP".to_string()),
            ..Default::default()
        })
        .unwrap();
    // None 表示不修改：旧密码与 TOTP 必须保留。
    vault
        .upsert_entry(&VaultEntryInput {
            id: Some(entry.id.clone()),
            title: "Clear Fields Entry".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            ..Default::default()
        })
        .unwrap();
    assert_eq!(
        vault.read_field(&entry.id, "Password").unwrap(),
        "OLD-PASSWORD"
    );
    assert!(vault
        .read_field(&entry.id, "otp")
        .unwrap()
        .contains("JBSWY3DP"));
    // Some("") 表示用户显式清空：必须真正移除旧值。
    vault
        .upsert_entry(&VaultEntryInput {
            id: Some(entry.id.clone()),
            title: "Clear Fields Entry".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            password: Some(String::new()),
            totp_uri: Some(String::new()),
            ..Default::default()
        })
        .unwrap();
    assert_eq!(vault.read_field(&entry.id, "Password").unwrap(), "");
    assert_eq!(vault.read_field(&entry.id, "otp").unwrap(), "");
}

#[test]
fn omitted_protected_field_patch_preserves_existing_field() {
    let creds = VaultCredentials::password("SYNTHETIC-PROTECTED-FIELD-TEST");
    let opts = VaultCreateOptions {
        version: Some(KdbxVersion::V4_1),
        cipher: Some(KdbxCipher::Aes256Cbc),
        kdf: Some(KdbxKdfType::AesKdf),
        aes_rounds: Some(1000),
        ..Default::default()
    };
    let mut vault = create_vault(&creds, &opts).unwrap();
    let entry = vault
        .upsert_entry(&VaultEntryInput {
            title: "Protected Field Entry".to_string(),
            username: "u".to_string(),
            url: "https://example.test".to_string(),
            custom_fields: Some(vec![VaultFieldPatch {
                key: "vault-pin".to_string(),
                value: Some("1234".to_string()),
                protected: Some(true),
            }]),
            ..Default::default()
        })
        .unwrap();
    // 模拟 UI 打开含受保护字段的条目但不改动字段直接保存：不提交受保护字段 patch。
    vault
        .upsert_entry(&VaultEntryInput {
            id: Some(entry.id.clone()),
            title: entry.title.clone(),
            username: entry.username.clone(),
            url: entry.url.clone(),
            custom_fields: Some(vec![]),
            ..Default::default()
        })
        .unwrap();
    assert_eq!(vault.read_field(&entry.id, "vault-pin").unwrap(), "1234");
    // 用户显式提交 value=None 时才允许删除字段。
    vault
        .upsert_entry(&VaultEntryInput {
            id: Some(entry.id.clone()),
            title: entry.title.clone(),
            username: entry.username.clone(),
            url: entry.url.clone(),
            custom_fields: Some(vec![VaultFieldPatch {
                key: "vault-pin".to_string(),
                value: None,
                protected: None,
            }]),
            ..Default::default()
        })
        .unwrap();
    assert_eq!(vault.read_field(&entry.id, "vault-pin").unwrap(), "");
}
