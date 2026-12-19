//! KDBX 3.1 / 4.0 / 4.1 核心会话模型：加载、创建、序列化、CRUD、附件、升级、搜索、自填充。

use crate::credentials::derive_composite_key;
use crate::crypto::{
    aes_cbc_decrypt, aes_cbc_encrypt, argon2_derive, chacha20_xor, gzip_compress, gzip_decompress,
    hmac_sha256, random_bytes, sha256, sha512, twofish_cbc_decrypt, twofish_cbc_encrypt,
    Argon2Algorithm,
};
use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::header::{
    compute_block_hmac_key, parse_inner_header, parse_outer_header, read_hashed_block_stream,
    read_hmac_block_stream, serialize_inner_header, serialize_outer_header,
    write_hashed_block_stream, write_hmac_block_stream, InnerBinaryAttachment, HEADER_HMAC_INDEX,
};
use crate::model::{
    build_xml_document, extract_vault_content, is_standard_field_key, join_tags,
    parse_model_from_xml, parse_tags, DeletedObject, Entry, EntryAttachment, EntryTimes,
    FieldValue, GroupChild, GroupData, HistorySnapshot, Kdbx3Binary, UnlockTiming, Vault,
};
use crate::totp::{
    compute_totp, extract_totp_from_fields, format_totp_uri, TotpCodeResult, TotpConfig,
};
use crate::types::{
    InnerStreamCipher, KdbxCipher, KdbxCompression, KdbxKdfType, KdbxVersion, KdfParams,
    PrecomputedTransformedKey, VaultCredentials, VaultFormat,
};
use crate::util::{
    concat_bytes, constant_time_equal, format_iso_ms, from_base64, generate_uuid_base64, now_ms,
    parse_iso_to_ms, to_base64, KDBX_LIMITS_MAX_FILE_BYTES, KDBX_LIMITS_MAX_XML_BYTES,
};
use crate::xml::{decrypt_protected_values, encrypt_protected_values, serialize_document};
use indexmap::IndexMap;
use serde::Serialize;
use std::collections::{HashMap, HashSet};
use std::time::Instant;
use zeroize::Zeroizing;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultGroup {
    pub id: String,
    pub name: String,
    pub notes: String,
    pub icon_id: i32,
    pub parent_id: Option<String>,
    pub path: String,
    pub is_recycle_bin: bool,
    pub entry_count: usize,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultEntrySummary {
    pub id: String,
    pub group_id: String,
    pub group_path: String,
    pub title: String,
    pub username: String,
    pub url: String,
    pub icon_id: i32,
    pub tags: Vec<String>,
    pub has_password: bool,
    pub has_totp: bool,
    pub has_attachments: bool,
    pub expires: bool,
    pub expiry_time: Option<String>,
    pub is_expired: bool,
    pub recycled: bool,
    pub created_at: Option<String>,
    pub modified_at: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct VaultCustomField {
    pub key: String,
    pub protected: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub value: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultAttachmentMeta {
    pub id: String,
    pub name: String,
    pub size: usize,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultHistorySnapshot {
    pub index: usize,
    pub title: String,
    pub username: String,
    pub url: String,
    pub modified_at: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct VaultHistoryCustomField {
    pub key: String,
    pub value: String,
    pub protected: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultHistoryDetail {
    pub index: usize,
    pub title: String,
    pub username: String,
    pub password: String,
    pub url: String,
    pub notes: String,
    pub custom_fields: Vec<VaultHistoryCustomField>,
    pub modified_at: Option<String>,
}

#[derive(Debug, Clone)]
pub struct VaultEntryDetail {
    pub summary: VaultEntrySummary,
    pub notes: String,
    pub custom_fields: Vec<VaultCustomField>,
    pub attachments: Vec<VaultAttachmentMeta>,
    pub history: Vec<VaultHistorySnapshot>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultDeletedObject {
    pub uuid: String,
    pub deletion_time: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultCryptoSettings {
    pub version: KdbxVersion,
    pub cipher: KdbxCipher,
    pub kdf: KdbxKdfType,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub kdf_iterations: Option<u64>,
    #[serde(rename = "kdfMemoryKiB", skip_serializing_if = "Option::is_none")]
    pub kdf_memory_kib: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub kdf_parallelism: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub aes_rounds: Option<u64>,
}

#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct VaultMergeReport {
    pub added_groups: usize,
    pub added_entries: usize,
    pub updated_entries: usize,
    pub deleted_entries: usize,
    pub preserved_history_snapshots: usize,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AutofillEntry {
    pub id: String,
    pub title: String,
    pub username: String,
    pub password: String,
    pub url: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub urls: Option<Vec<String>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub totp_uri: Option<String>,
}

#[derive(Debug, Clone, Default)]
pub struct VaultCreateOptions {
    pub name: Option<String>,
    pub description: Option<String>,
    pub version: Option<KdbxVersion>,
    pub cipher: Option<KdbxCipher>,
    pub kdf: Option<KdbxKdfType>,
    pub kdf_iterations: Option<u64>,
    pub kdf_memory_kib: Option<u64>,
    pub kdf_parallelism: Option<u32>,
    pub aes_rounds: Option<u64>,
}

#[derive(Debug, Clone, Default)]
pub struct VaultFieldPatch {
    pub key: String,
    pub value: Option<String>,
    pub protected: Option<bool>,
}

#[derive(Debug, Clone, Default)]
pub struct VaultEntryInput {
    pub id: Option<String>,
    pub group_id: Option<String>,
    pub title: String,
    pub username: String,
    pub url: String,
    pub notes: Option<String>,
    pub icon_id: Option<i32>,
    pub tags: Option<Vec<String>>,
    pub password: Option<String>,
    pub totp_uri: Option<String>,
    pub expires: Option<bool>,
    pub expiry_time: Option<String>,
    pub custom_fields: Option<Vec<VaultFieldPatch>>,
}

#[derive(Debug, Clone, Default)]
pub struct VaultGroupInput {
    pub id: Option<String>,
    pub parent_id: Option<String>,
    pub name: String,
    pub notes: Option<String>,
    pub icon_id: Option<i32>,
}

#[derive(Debug, Clone, Default)]
pub struct VaultCryptoSettingsPatch {
    pub target_version: Option<KdbxVersion>,
    pub cipher: Option<KdbxCipher>,
    pub kdf: Option<KdbxKdfType>,
    pub kdf_iterations: Option<u64>,
    pub kdf_memory_kib: Option<u64>,
    pub kdf_parallelism: Option<u32>,
    pub aes_rounds: Option<u64>,
}

const TOTP_FIELD_KEYS: [&str; 7] = [
    "otp",
    "TOTP",
    "TimeOtp-Secret-Base32",
    "TimeOtp-Secret-Hex",
    "TimeOtp-Secret-Base64",
    "TimeOtp-Secret-UTF8",
    "TOTP Seed",
];

fn kdf_summary(kdf: &KdfParams) -> String {
    if kdf.kind == KdbxKdfType::AesKdf {
        format!("AES-KDF {}轮", kdf.rounds.unwrap_or(60000))
    } else {
        let mem_bytes = kdf.memory_bytes.unwrap_or(16 * 1024 * 1024);
        let mib = ((mem_bytes as f64) / (1024.0 * 1024.0)).round().max(1.0) as u64;
        format!(
            "{} {}MiB/{}次/{}线程",
            kdf.kind.as_str().to_uppercase(),
            mib,
            kdf.iterations.unwrap_or(2),
            kdf.parallelism.unwrap_or(2)
        )
    }
}

fn run_kdf(
    composite_key: &[u8],
    kdf: &KdfParams,
    invocations: &mut u32,
) -> VaultResult<Zeroizing<Vec<u8>>> {
    *invocations = invocations.saturating_add(1);
    match kdf.kind {
        KdbxKdfType::AesKdf => {
            crate::crypto::aes_kdf(&kdf.salt, composite_key, kdf.rounds.unwrap_or(60000))
        }
        KdbxKdfType::Argon2d | KdbxKdfType::Argon2id => {
            let memory_bytes = kdf.memory_bytes.unwrap_or(16 * 1024 * 1024);
            let memory_kib = (memory_bytes / 1024).max(8) as u32;
            let iterations = kdf.iterations.unwrap_or(2);
            let parallelism = kdf.parallelism.unwrap_or(2);
            let algorithm = if kdf.kind == KdbxKdfType::Argon2d {
                Argon2Algorithm::D
            } else {
                Argon2Algorithm::Id
            };
            argon2_derive(
                algorithm,
                kdf.version.unwrap_or(0x13),
                composite_key,
                &kdf.salt,
                iterations,
                memory_kib,
                parallelism,
                32,
            )
        }
    }
}

fn derive_master_key(master_seed: &[u8], transformed_key: &[u8]) -> Zeroizing<Vec<u8>> {
    let input = concat_bytes(&[master_seed, transformed_key]);
    let key = sha256(&input);
    Zeroizing::new(key)
}

fn derive_hmac_key_base(master_seed: &[u8], transformed_key: &[u8]) -> Zeroizing<Vec<u8>> {
    let seed = concat_bytes(&[master_seed, transformed_key, &[0x01]]);
    let key = sha512(&seed);
    Zeroizing::new(key)
}

pub(crate) fn encrypt_cipher_payload(
    cipher: KdbxCipher,
    master_key: &[u8],
    iv: &[u8],
    plaintext: &[u8],
) -> VaultResult<Vec<u8>> {
    match cipher {
        KdbxCipher::Aes256Cbc => aes_cbc_encrypt(master_key, iv, plaintext),
        KdbxCipher::ChaCha20 => chacha20_xor(master_key, iv, plaintext),
        KdbxCipher::TwofishCbc => twofish_cbc_encrypt(master_key, iv, plaintext),
    }
}

pub(crate) fn decrypt_cipher_payload(
    cipher: KdbxCipher,
    master_key: &[u8],
    iv: &[u8],
    ciphertext: &[u8],
) -> VaultResult<Vec<u8>> {
    match cipher {
        KdbxCipher::Aes256Cbc => aes_cbc_decrypt(master_key, iv, ciphertext),
        KdbxCipher::ChaCha20 => chacha20_xor(master_key, iv, ciphertext),
        KdbxCipher::TwofishCbc => twofish_cbc_decrypt(master_key, iv, ciphertext),
    }
}

/// 加载并解密一个 KDBX 3.1 / 4.0 / 4.1 二进制数据库。
pub fn load_vault(file_bytes: &[u8], credentials: &VaultCredentials) -> VaultResult<Vault> {
    let t_start = Instant::now();
    let mut header = parse_outer_header(file_bytes)?;
    let composite_key = derive_composite_key(credentials)?;
    let kdf_fingerprint = header.kdf.fingerprint();
    let precomputed = credentials.precomputed_transformed_key.as_ref();
    let mut kdf_cache_hit =
        precomputed.is_some_and(|p| p.kdf_fingerprint == kdf_fingerprint && p.key.len() == 32);
    let mut kdf_invocations = 0u32;
    let t_kdf_start = Instant::now();
    let mut transformed_key = if kdf_cache_hit {
        Zeroizing::new(precomputed.expect("checked").key.to_vec())
    } else {
        run_kdf(&composite_key, &header.kdf, &mut kdf_invocations)?
    };
    let mut kdf_ms = if kdf_cache_hit {
        0
    } else {
        t_kdf_start.elapsed().as_millis() as u64
    };
    let mut master_key = derive_master_key(&header.master_seed, &transformed_key);
    let mut hmac_key_base: Option<Zeroizing<Vec<u8>>> = if header.major == 4 {
        Some(derive_hmac_key_base(&header.master_seed, &transformed_key))
    } else {
        None
    };

    if header.major == 4 {
        let offset = header.payload_offset;
        if file_bytes.len() < offset + 64 {
            return Err(VaultError::new(
                ErrorCode::InvalidFile,
                "KDBX 4.x 缺少头哈希或头 HMAC 校验段。",
            ));
        }
        let stored_header_hash = &file_bytes[offset..offset + 32];
        let stored_header_hmac = &file_bytes[offset + 32..offset + 64];
        let actual_header_hash = sha256(&header.raw_header_bytes);
        if !constant_time_equal(stored_header_hash, &actual_header_hash) {
            return Err(VaultError::new(
                ErrorCode::IntegrityFailure,
                "KDBX 4.x 外层头 SHA-256 校验失败，文件可能已损坏。",
            ));
        }
        let verify_header_hmac = |hk: &[u8]| -> bool {
            let key = compute_block_hmac_key(hk, HEADER_HMAC_INDEX);
            let actual = hmac_sha256(&key, &header.raw_header_bytes);
            constant_time_equal(stored_header_hmac, &actual)
        };
        if !verify_header_hmac(
            hmac_key_base
                .as_deref()
                .map(|v| v.as_slice())
                .unwrap_or(&[]),
        ) {
            if kdf_cache_hit {
                kdf_cache_hit = false;
                let t_fallback = Instant::now();
                transformed_key = run_kdf(&composite_key, &header.kdf, &mut kdf_invocations)?;
                kdf_ms = t_fallback.elapsed().as_millis() as u64;
                master_key = derive_master_key(&header.master_seed, &transformed_key);
                hmac_key_base = Some(derive_hmac_key_base(&header.master_seed, &transformed_key));
            }
            if !verify_header_hmac(
                hmac_key_base
                    .as_deref()
                    .map(|v| v.as_slice())
                    .unwrap_or(&[]),
            ) {
                return Err(VaultError::new(
                    ErrorCode::InvalidCredentials,
                    "主密码或密钥文件不正确（头 HMAC 认证失败）。",
                ));
            }
        }

        let t_payload_start = Instant::now();
        let hmac_key_base_bytes = hmac_key_base.as_deref().expect("KDBX4 hmac key");
        let encrypted_payload =
            read_hmac_block_stream(&file_bytes[offset + 64..], hmac_key_base_bytes)?;
        let decrypted = decrypt_cipher_payload(
            header.cipher,
            &master_key,
            &header.encryption_iv,
            &encrypted_payload,
        )?;
        let plain_bytes = if header.compression == KdbxCompression::Gzip {
            gzip_decompress(&decrypted, KDBX_LIMITS_MAX_XML_BYTES)?
        } else {
            decrypted
        };
        if plain_bytes.len() > KDBX_LIMITS_MAX_XML_BYTES {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "KDBX 4.x 解密载荷超过 64 MiB 安全限制。",
            ));
        }
        let inner = parse_inner_header(&plain_bytes)?;
        let xml_slice = plain_bytes.get(inner.xml_offset..).ok_or_else(|| {
            VaultError::new(ErrorCode::InvalidFile, "KDBX 4.x 内层载荷缺少 XML 数据。")
        })?;
        let xml_text = crate::util::decode_utf8(xml_slice)?;
        let payload_ms = t_payload_start.elapsed().as_millis() as u64;

        let t_xml_start = Instant::now();
        let mut root = parse_model_from_xml(&xml_text)?;
        decrypt_protected_values(&mut root, inner.cipher, &inner.key)?;
        let content = extract_vault_content(&root)?;
        let xml_ms = t_xml_start.elapsed().as_millis() as u64;
        let inner_cipher = inner.cipher;
        let binaries4 = inner.binaries;

        let mut vault = Vault {
            version: header.version,
            cipher: header.cipher,
            compression: header.compression,
            kdf: header.kdf.clone(),
            inner_stream_cipher: inner_cipher,
            comment: header.comment.clone(),
            public_custom_data_raw: header.public_custom_data_raw.clone(),
            unknown_outer_fields: header.unknown_fields.clone(),
            name: content.name,
            description: content.description,
            recycle_bin_enabled: content.recycle_bin_enabled,
            recycle_bin_uuid: content.recycle_bin_uuid,
            history_max_items: content.history_max_items,
            history_max_size: content.history_max_size,
            root_group_id: content.root_group_id,
            groups: content.groups,
            entries: content.entries,
            deleted_objects: content.deleted_objects,
            binaries4,
            binaries3: content.binaries3,
            composite_key,
            kdf_cache: Some(PrecomputedTransformedKey::new(
                kdf_fingerprint,
                transformed_key.to_vec(),
            )),
            last_unlock_timing: None,
            dirty: false,
            locked: false,
            search_index: HashMap::new(),
        };
        vault.rebuild_search_index();
        vault.last_unlock_timing = Some(UnlockTiming {
            kdf_ms,
            payload_ms,
            xml_ms,
            total_ms: t_start.elapsed().as_millis() as u64,
            file_bytes: file_bytes.len(),
            kdf_summary: kdf_summary(&vault.kdf),
            native_accelerated: false,
            kdf_cache_hit,
            kdf_invocations,
        });
        // 显式擦除本地外层头中的临时敏感字段
        if let Some(psk) = header.protected_stream_key3.as_mut() {
            use zeroize::Zeroize;
            psk.zeroize();
        }
        return Ok(vault);
    }

    // KDBX 3.1
    let t_payload_start = Instant::now();
    let encrypted_payload = &file_bytes[header.payload_offset..];
    let decrypt_payload = |master_key: &[u8]| -> VaultResult<Vec<u8>> {
        let decrypted = decrypt_cipher_payload(
            header.cipher,
            master_key,
            &header.encryption_iv,
            encrypted_payload,
        )?;
        let start = header.stream_start_bytes.as_deref().ok_or_else(|| {
            VaultError::new(ErrorCode::InvalidFile, "KDBX 3.1 缺少 streamStartBytes。")
        })?;
        if decrypted.len() < 32 || !constant_time_equal(&decrypted[..32], start) {
            return Err(VaultError::new(
                ErrorCode::InvalidCredentials,
                "主密码或密钥文件不正确（KDBX 3.1 启动校验字节不匹配）。",
            ));
        }
        Ok(decrypted)
    };
    let mut decrypted = match decrypt_payload(&master_key) {
        Ok(v) => v,
        Err(err) if err.code == ErrorCode::InvalidCredentials && kdf_cache_hit => {
            kdf_cache_hit = false;
            let t_fallback = Instant::now();
            transformed_key = run_kdf(&composite_key, &header.kdf, &mut kdf_invocations)?;
            kdf_ms = t_fallback.elapsed().as_millis() as u64;
            master_key = derive_master_key(&header.master_seed, &transformed_key);
            decrypt_payload(&master_key)?
        }
        Err(err) => return Err(err),
    };
    let stream_data = read_hashed_block_stream(&decrypted[32..])?;
    let xml_bytes = if header.compression == KdbxCompression::Gzip {
        gzip_decompress(&stream_data, KDBX_LIMITS_MAX_XML_BYTES)?
    } else {
        if stream_data.len() > KDBX_LIMITS_MAX_XML_BYTES {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "KDBX 3.1 解密载荷超过 64 MiB 安全限制。",
            ));
        }
        stream_data
    };
    let xml_text = crate::util::decode_utf8(&xml_bytes)?;
    let payload_ms = t_payload_start.elapsed().as_millis() as u64;

    let t_xml_start = Instant::now();
    let mut root = parse_model_from_xml(&xml_text)?;
    if let Some(stored_b64) = crate::xml::find_child_text(&root, &["Meta", "HeaderHash"]) {
        let trimmed = stored_b64.trim();
        if !trimmed.is_empty() {
            let stored = from_base64(trimmed)?;
            let actual = sha256(&header.raw_header_bytes);
            if !constant_time_equal(&stored, &actual) {
                return Err(VaultError::new(
                    ErrorCode::IntegrityFailure,
                    "KDBX 3.1 HeaderHash 校验不匹配。",
                ));
            }
        }
    }
    let inner_cipher = header
        .inner_stream_cipher3
        .unwrap_or(InnerStreamCipher::Salsa20);
    let mut protected_key = header.protected_stream_key3.clone().ok_or_else(|| {
        VaultError::new(ErrorCode::InvalidFile, "KDBX 3.1 缺少 protectedStreamKey。")
    })?;
    decrypt_protected_values(&mut root, inner_cipher, &protected_key)?;
    let content = extract_vault_content(&root)?;
    let xml_ms = t_xml_start.elapsed().as_millis() as u64;

    let mut vault = Vault {
        version: KdbxVersion::V3_1,
        cipher: header.cipher,
        compression: header.compression,
        kdf: header.kdf.clone(),
        inner_stream_cipher: inner_cipher,
        comment: header.comment.clone(),
        public_custom_data_raw: None,
        unknown_outer_fields: header.unknown_fields.clone(),
        name: content.name,
        description: content.description,
        recycle_bin_enabled: content.recycle_bin_enabled,
        recycle_bin_uuid: content.recycle_bin_uuid,
        history_max_items: content.history_max_items,
        history_max_size: content.history_max_size,
        root_group_id: content.root_group_id,
        groups: content.groups,
        entries: content.entries,
        deleted_objects: content.deleted_objects,
        binaries4: Vec::new(),
        binaries3: content.binaries3,
        composite_key,
        kdf_cache: Some(PrecomputedTransformedKey::new(
            kdf_fingerprint,
            transformed_key.to_vec(),
        )),
        last_unlock_timing: None,
        dirty: false,
        locked: false,
        search_index: HashMap::new(),
    };
    vault.rebuild_search_index();
    vault.last_unlock_timing = Some(UnlockTiming {
        kdf_ms,
        payload_ms,
        xml_ms,
        total_ms: t_start.elapsed().as_millis() as u64,
        file_bytes: file_bytes.len(),
        kdf_summary: kdf_summary(&vault.kdf),
        native_accelerated: false,
        kdf_cache_hit,
        kdf_invocations,
    });
    // 清零局部临时字节（decrypted 中可能含明文 XML / 秘密）
    {
        use zeroize::Zeroize;
        decrypted.zeroize();
        protected_key.zeroize();
    }
    Ok(vault)
}

fn validate_create_kdf_options(options: &VaultCreateOptions) -> VaultResult<()> {
    if let Some(rounds) = options.aes_rounds {
        if !(1000..=10_000_000).contains(&rounds) {
            return Err(VaultError::new(
                ErrorCode::InvalidEdit,
                "AES-KDF 轮数必须在 1,000 到 10,000,000 之间。",
            ));
        }
    }
    if let Some(iter) = options.kdf_iterations {
        if !(1..=100).contains(&iter) {
            return Err(VaultError::new(
                ErrorCode::InvalidEdit,
                "Argon2 迭代次数必须在 1 到 100 之间。",
            ));
        }
    }
    if let Some(mem) = options.kdf_memory_kib {
        if !(1024..=262_144).contains(&mem) {
            return Err(VaultError::new(
                ErrorCode::InvalidEdit,
                "Argon2 内存必须在 1 MiB 到 256 MiB 之间。",
            ));
        }
    }
    if let Some(par) = options.kdf_parallelism {
        if !(1..=16).contains(&par) {
            return Err(VaultError::new(
                ErrorCode::InvalidEdit,
                "Argon2 并行度必须在 1 到 16 之间。",
            ));
        }
    }
    Ok(())
}

/// 创建全新的空白 KDBX 数据库（默认 KDBX 4.1 / AES-256-CBC / Argon2id / Gzip）。
pub fn create_vault(
    credentials: &VaultCredentials,
    options: &VaultCreateOptions,
) -> VaultResult<Vault> {
    validate_create_kdf_options(options)?;
    let version = options.version.unwrap_or(KdbxVersion::V4_1);
    let is_kdbx4 = version.is_kdbx4();
    let cipher = options.cipher.unwrap_or(KdbxCipher::Aes256Cbc);
    if !is_kdbx4 && cipher == KdbxCipher::ChaCha20 {
        return Err(VaultError::new(
            ErrorCode::InvalidEdit,
            "KDBX 3.1 不支持 ChaCha20 加密算法。",
        ));
    }
    let kdf_type = if is_kdbx4 {
        options.kdf.unwrap_or(KdbxKdfType::Argon2id)
    } else {
        KdbxKdfType::AesKdf
    };
    let composite_key = derive_composite_key(credentials)?;
    let salt = Zeroizing::new(random_bytes(32)?);
    let kdf = if kdf_type == KdbxKdfType::AesKdf {
        KdfParams {
            kind: KdbxKdfType::AesKdf,
            salt,
            rounds: Some(options.aes_rounds.unwrap_or(60000)),
            iterations: None,
            memory_bytes: None,
            parallelism: None,
            version: None,
        }
    } else {
        let memory_kib = options.kdf_memory_kib.unwrap_or(16 * 1024);
        KdfParams {
            kind: kdf_type,
            salt,
            rounds: None,
            iterations: Some(options.kdf_iterations.unwrap_or(2)),
            memory_bytes: Some(memory_kib * 1024),
            parallelism: Some(options.kdf_parallelism.unwrap_or(2)),
            version: Some(0x13),
        }
    };
    let now = now_ms();
    let root_uuid = generate_uuid_base64()?;
    let db_name = options
        .name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("ZeroVault 密码库")
        .to_string();
    let db_desc = options.description.clone().unwrap_or_default();
    let mut groups = IndexMap::new();
    groups.insert(
        root_uuid.clone(),
        GroupData {
            uuid: root_uuid.clone(),
            name: db_name.clone(),
            notes: String::new(),
            icon_id: 48,
            times: EntryTimes {
                creation_ms: Some(now),
                modified_ms: Some(now),
                last_access_ms: Some(now),
                expires: false,
                expiry_ms: Some(now),
                usage_count: 0,
            },
            parent_id: None,
            child_groups: Vec::new(),
            entry_ids: Vec::new(),
            children_order: Vec::new(),
        },
    );
    Ok(Vault {
        version,
        cipher,
        compression: KdbxCompression::Gzip,
        kdf,
        inner_stream_cipher: if is_kdbx4 {
            InnerStreamCipher::ChaCha20
        } else {
            InnerStreamCipher::Salsa20
        },
        comment: None,
        public_custom_data_raw: None,
        unknown_outer_fields: Vec::new(),
        name: db_name,
        description: db_desc,
        recycle_bin_enabled: true,
        recycle_bin_uuid: None,
        history_max_items: 10,
        history_max_size: 6_291_456,
        root_group_id: root_uuid,
        groups,
        entries: IndexMap::new(),
        deleted_objects: Vec::new(),
        binaries4: Vec::new(),
        binaries3: IndexMap::new(),
        composite_key,
        kdf_cache: None,
        last_unlock_timing: None,
        dirty: true,
        locked: false,
        search_index: HashMap::new(),
    })
}

impl Vault {
    pub fn format(&self) -> VaultFormat {
        VaultFormat {
            version: self.version,
            cipher: self.cipher,
            kdf: self.kdf.kind,
            compression: self.compression,
        }
    }

    pub fn name(&self) -> &str {
        if self.locked {
            ""
        } else {
            self.name.trim()
        }
    }

    pub fn description(&self) -> &str {
        if self.locked {
            ""
        } else {
            self.description.trim()
        }
    }

    pub fn is_locked(&self) -> bool {
        self.locked
    }

    pub fn is_dirty(&self) -> bool {
        self.dirty
    }

    pub fn is_kdbx4(&self) -> bool {
        self.version.is_kdbx4()
    }

    pub fn assert_unlocked(&self) -> VaultResult<()> {
        if self.locked {
            Err(VaultError::new(
                ErrorCode::Locked,
                "密码库已锁定，请重新解锁后再操作。",
            ))
        } else {
            Ok(())
        }
    }

    pub fn recycle_bin_enabled(&self) -> bool {
        !self.locked && self.recycle_bin_enabled
    }

    pub fn recycle_bin_id(&self) -> Option<String> {
        if self.locked || !self.recycle_bin_enabled {
            return None;
        }
        self.recycle_bin_uuid.clone()
    }

    pub fn last_unlock_timing(&self) -> Option<&UnlockTiming> {
        self.last_unlock_timing.as_ref()
    }

    fn display_group_name(group: &GroupData) -> String {
        let trimmed = group.name.trim();
        if trimmed.is_empty() {
            "根目录".to_string()
        } else {
            trimmed.to_string()
        }
    }

    pub(crate) fn group_path(&self, group_id: &str) -> String {
        let mut names = Vec::new();
        let mut cur = Some(group_id.to_string());
        let mut guard = 0usize;
        while let Some(id) = cur {
            if guard > 1024 {
                break;
            }
            guard += 1;
            let Some(group) = self.groups.get(&id) else {
                break;
            };
            names.push(Self::display_group_name(group));
            cur = group.parent_id.clone();
        }
        names.reverse();
        names.join(" / ")
    }

    pub(crate) fn is_group_in_recycle(&self, group_id: &str) -> bool {
        let Some(recycle_id) = self.recycle_bin_id() else {
            return false;
        };
        let mut cur = Some(group_id.to_string());
        let mut guard = 0usize;
        while let Some(id) = cur {
            if guard > 1024 {
                break;
            }
            if id == recycle_id {
                return true;
            }
            guard += 1;
            cur = self.groups.get(&id).and_then(|g| g.parent_id.clone());
        }
        false
    }

    pub(crate) fn entry_is_recycled(&self, entry: &Entry) -> bool {
        self.is_group_in_recycle(&entry.group_id)
    }

    pub fn list_groups(&self) -> VaultResult<Vec<VaultGroup>> {
        self.assert_unlocked()?;
        let recycle_id = self.recycle_bin_id();
        let mut out = Vec::new();
        fn walk(
            vault: &Vault,
            group_id: &str,
            parent_path: &str,
            recycle_id: Option<&str>,
            out: &mut Vec<VaultGroup>,
        ) {
            let Some(group) = vault.groups.get(group_id) else {
                return;
            };
            let name = Vault::display_group_name(group);
            let path = if parent_path.is_empty() {
                name.clone()
            } else {
                format!("{parent_path} / {name}")
            };
            out.push(VaultGroup {
                id: group.uuid.clone(),
                name: name.clone(),
                notes: group.notes.clone(),
                icon_id: group.icon_id,
                parent_id: group.parent_id.clone(),
                path: path.clone(),
                is_recycle_bin: recycle_id == Some(group.uuid.as_str()),
                entry_count: group.entry_ids.len(),
            });
            for child_id in &group.child_groups {
                walk(vault, child_id, &path, recycle_id, out);
            }
        }
        let root_id = self.root_group_id.clone();
        walk(self, &root_id, "", recycle_id.as_deref(), &mut out);
        Ok(out)
    }

    pub(crate) fn has_non_empty_field(field: &FieldValue) -> bool {
        if field.protected {
            !field.value.is_empty()
        } else {
            !field.value.trim().is_empty()
        }
    }

    pub(crate) fn build_summary(&self, entry: &Entry) -> VaultEntrySummary {
        let group_path = self.group_path(&entry.group_id);
        let recycled = self.is_group_in_recycle(&entry.group_id);
        let has_password = entry
            .fields
            .get("Password")
            .is_some_and(Self::has_non_empty_field);
        let has_totp = TOTP_FIELD_KEYS.iter().any(|key| {
            entry
                .fields
                .get(*key)
                .is_some_and(Self::has_non_empty_field)
        });
        let expires = entry.times.expires;
        let expiry_time = entry.times.expiry_ms.map(format_iso_ms);
        let is_expired = expires && entry.times.expiry_ms.is_some_and(|ms| ms <= now_ms());
        VaultEntrySummary {
            id: entry.uuid.clone(),
            group_id: entry.group_id.clone(),
            group_path,
            title: entry.title_display(),
            username: entry.field_str("UserName").to_string(),
            url: entry.field_str("URL").to_string(),
            icon_id: entry.icon_id,
            tags: entry.tags.clone(),
            has_password,
            has_totp,
            has_attachments: !entry.attachments.is_empty(),
            expires,
            expiry_time,
            is_expired,
            recycled,
            created_at: entry.times.creation_ms.map(format_iso_ms),
            modified_at: entry.times.modified_ms.map(format_iso_ms),
        }
    }

    pub fn list_entries(&self, include_recycled: bool) -> VaultResult<Vec<VaultEntrySummary>> {
        self.assert_unlocked()?;
        let mut out = Vec::new();
        fn walk(
            vault: &Vault,
            group_id: &str,
            include_recycled: bool,
            out: &mut Vec<VaultEntrySummary>,
        ) {
            let Some(group) = vault.groups.get(group_id) else {
                return;
            };
            let recycled = vault.is_group_in_recycle(group_id);
            if include_recycled || !recycled {
                for entry_id in &group.entry_ids {
                    if let Some(entry) = vault.entries.get(entry_id) {
                        out.push(vault.build_summary(entry));
                    }
                }
            }
            for child_id in &group.child_groups {
                walk(vault, child_id, include_recycled, out);
            }
        }
        let root_id = self.root_group_id.clone();
        walk(self, &root_id, include_recycled, &mut out);
        Ok(out)
    }

    pub(crate) fn attachment_size(&self, ref_id: &str) -> usize {
        if self.is_kdbx4() {
            ref_id
                .parse::<usize>()
                .ok()
                .and_then(|idx| self.binaries4.get(idx))
                .map(|b| b.data.len())
                .unwrap_or(0)
        } else {
            self.binaries3
                .get(ref_id)
                .map(|b| b.data.len())
                .unwrap_or(0)
        }
    }

    pub fn get_entry(&self, id: &str) -> VaultResult<VaultEntryDetail> {
        self.assert_unlocked()?;
        let entry = self
            .entries
            .get(id)
            .ok_or_else(|| VaultError::new(ErrorCode::NotFound, format!("未找到条目：{id}")))?;
        let summary = self.build_summary(entry);
        let custom_fields = entry
            .fields
            .iter()
            .filter(|(key, _)| !is_standard_field_key(key))
            .map(|(key, field)| {
                if field.protected {
                    VaultCustomField {
                        key: key.clone(),
                        protected: true,
                        value: None,
                    }
                } else {
                    VaultCustomField {
                        key: key.clone(),
                        protected: false,
                        value: Some(field.as_str().to_string()),
                    }
                }
            })
            .collect();
        let attachments = entry
            .attachments
            .iter()
            .map(|att| VaultAttachmentMeta {
                id: att.ref_id.clone(),
                name: att.name.clone(),
                size: self.attachment_size(&att.ref_id),
            })
            .collect();
        let history = entry
            .history
            .iter()
            .enumerate()
            .map(|(index, snap)| VaultHistorySnapshot {
                index,
                title: snap
                    .fields
                    .get("Title")
                    .map(|f| f.as_str().to_string())
                    .unwrap_or_default(),
                username: snap
                    .fields
                    .get("UserName")
                    .map(|f| f.as_str().to_string())
                    .unwrap_or_default(),
                url: snap
                    .fields
                    .get("URL")
                    .map(|f| f.as_str().to_string())
                    .unwrap_or_default(),
                modified_at: snap.times.modified_ms.map(format_iso_ms),
            })
            .collect();
        Ok(VaultEntryDetail {
            summary,
            notes: entry.field_str("Notes").to_string(),
            custom_fields,
            attachments,
            history,
        })
    }

    fn find_entry_by_reference_criteria(
        &self,
        wanted_key: &str,
        search_code: &str,
        text: &str,
    ) -> Option<String> {
        let needle = text.trim();
        if needle.is_empty() {
            return None;
        }
        let needle_lower = needle.to_lowercase();
        fn walk(
            vault: &Vault,
            group_id: &str,
            wanted_key: &str,
            search_code: &str,
            needle_lower: &str,
            out: &mut Option<String>,
        ) {
            if out.is_some() {
                return;
            }
            let Some(group) = vault.groups.get(group_id) else {
                return;
            };
            for entry_id in &group.entry_ids {
                let Some(entry) = vault.entries.get(entry_id) else {
                    continue;
                };
                let matched = match search_code {
                    "I" => {
                        let uuid_b64 = entry.uuid.to_lowercase();
                        let uuid_hex = from_base64(&entry.uuid)
                            .map(|bytes| {
                                bytes
                                    .iter()
                                    .map(|b| format!("{:02x}", b))
                                    .collect::<String>()
                            })
                            .unwrap_or_default();
                        uuid_hex == needle_lower || uuid_b64 == needle_lower
                    }
                    "O" => entry.fields.iter().any(|(key, field)| {
                        !is_standard_field_key(key) && field.as_str().to_lowercase() == needle_lower
                    }),
                    other => main_field_key(other).is_some_and(|key| {
                        entry
                            .fields
                            .get(key)
                            .map(|f| f.as_str().to_lowercase() == needle_lower)
                            .unwrap_or(false)
                    }),
                };
                if matched {
                    let _ = wanted_key;
                    *out = Some(entry.uuid.clone());
                    return;
                }
            }
            for child_id in &group.child_groups {
                walk(vault, child_id, wanted_key, search_code, needle_lower, out);
                if out.is_some() {
                    return;
                }
            }
        }
        let mut found = None;
        let root_id = self.root_group_id.clone();
        walk(
            self,
            &root_id,
            wanted_key,
            search_code,
            &needle_lower,
            &mut found,
        );
        found
    }

    pub(crate) fn resolve_field_references(&self, raw: &str, depth: usize) -> String {
        if depth >= 4 || !raw.contains("{REF:") {
            return raw.to_string();
        }
        // 手动扫描 {REF:<W>@<S>:<Text>}，避免正则未匹配边界差异。
        let mut out = String::new();
        let mut rest = raw;
        loop {
            let Some(start) = rest.find("{REF:") else {
                out.push_str(rest);
                break;
            };
            out.push_str(&rest[..start]);
            let after = &rest[start + 5..];
            let Some(close) = after.find('}') else {
                out.push_str(&rest[start..]);
                break;
            };
            let inner = &after[..close];
            let matched_full = &rest[start..start + 5 + close + 1];
            let parsed = inner.split_once('@').and_then(|(wanted, tail)| {
                let (search, text) = tail.split_once(':')?;
                if wanted.len() != 1 || search.len() != 1 {
                    return None;
                }
                Some((
                    wanted.to_ascii_uppercase(),
                    search.to_ascii_uppercase(),
                    text.to_string(),
                ))
            });
            if let Some((wanted_raw, search_raw, text)) = parsed {
                let wanted_key = main_field_key(&wanted_raw);
                let search_code =
                    if matches!(search_raw.as_str(), "I" | "T" | "U" | "P" | "A" | "N" | "O") {
                        Some(search_raw.as_str())
                    } else {
                        None
                    };
                if let (Some(wanted_key), Some(search_code)) = (wanted_key, search_code) {
                    if let Some(target_id) =
                        self.find_entry_by_reference_criteria(wanted_key, search_code, &text)
                    {
                        let resolved = self
                            .entries
                            .get(&target_id)
                            .and_then(|e| e.fields.get(wanted_key))
                            .map(|f| f.as_str().to_string())
                            .unwrap_or_default();
                        let recursive = self.resolve_field_references(&resolved, depth + 1);
                        out.push_str(&recursive);
                        rest = &rest[start + 5 + close + 1..];
                        continue;
                    }
                }
            }
            out.push_str(matched_full);
            rest = &rest[start + 5 + close + 1..];
        }
        out
    }

    pub fn read_field(&self, id: &str, key: &str) -> VaultResult<String> {
        self.assert_unlocked()?;
        let entry = self
            .entries
            .get(id)
            .ok_or_else(|| VaultError::new(ErrorCode::NotFound, format!("未找到条目：{id}")))?;
        let raw = entry
            .fields
            .get(key)
            .map(|f| f.as_str().to_string())
            .unwrap_or_default();
        Ok(self.resolve_field_references(&raw, 0))
    }

    pub fn read_totp_config(&self, id: &str) -> VaultResult<Option<TotpConfig>> {
        self.assert_unlocked()?;
        let entry = self
            .entries
            .get(id)
            .ok_or_else(|| VaultError::new(ErrorCode::NotFound, format!("未找到条目：{id}")))?;
        Ok(extract_totp_from_fields(|key| {
            entry
                .fields
                .get(key)
                .map(|f| f.as_str().to_string())
                .filter(|v| !v.is_empty())
        }))
    }

    pub fn compute_totp_for_entry(
        &self,
        id: &str,
        timestamp_ms: i64,
    ) -> VaultResult<Option<TotpCodeResult>> {
        self.assert_unlocked()?;
        let Some(config) = self.read_totp_config(id)? else {
            return Ok(None);
        };
        compute_totp(&config, timestamp_ms).map(Some)
    }

    pub fn read_attachment(&self, entry_id: &str, attachment_id: &str) -> VaultResult<Vec<u8>> {
        self.assert_unlocked()?;
        let entry = self.entries.get(entry_id).ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
        })?;
        if !entry.attachments.iter().any(|a| a.ref_id == attachment_id) {
            return Err(VaultError::new(
                ErrorCode::NotFound,
                format!("条目不含附件引用：{attachment_id}"),
            ));
        }
        if self.is_kdbx4() {
            let idx = attachment_id.parse::<usize>().map_err(|_| {
                VaultError::new(
                    ErrorCode::NotFound,
                    format!("附件数据不存在：{attachment_id}"),
                )
            })?;
            let blob = self.binaries4.get(idx).ok_or_else(|| {
                VaultError::new(
                    ErrorCode::NotFound,
                    format!("附件数据不存在：{attachment_id}"),
                )
            })?;
            Ok(blob.data.to_vec())
        } else {
            let blob = self.binaries3.get(attachment_id).ok_or_else(|| {
                VaultError::new(
                    ErrorCode::NotFound,
                    format!("附件数据不存在：{attachment_id}"),
                )
            })?;
            Ok(blob.data.to_vec())
        }
    }

    pub fn read_history_entry(
        &self,
        entry_id: &str,
        history_index: usize,
    ) -> VaultResult<VaultHistoryDetail> {
        self.assert_unlocked()?;
        let entry = self.entries.get(entry_id).ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
        })?;
        let snap = entry.history.get(history_index).ok_or_else(|| {
            VaultError::new(
                ErrorCode::NotFound,
                format!("未找到历史版本 #{}", history_index + 1),
            )
        })?;
        let custom_fields = snap
            .fields
            .iter()
            .filter(|(key, _)| !is_standard_field_key(key))
            .map(|(key, field)| VaultHistoryCustomField {
                key: key.clone(),
                value: field.as_str().to_string(),
                protected: field.protected,
            })
            .collect();
        Ok(VaultHistoryDetail {
            index: history_index,
            title: snap
                .fields
                .get("Title")
                .map(|f| f.as_str().to_string())
                .unwrap_or_default(),
            username: snap
                .fields
                .get("UserName")
                .map(|f| f.as_str().to_string())
                .unwrap_or_default(),
            password: snap
                .fields
                .get("Password")
                .map(|f| f.as_str().to_string())
                .unwrap_or_default(),
            url: snap
                .fields
                .get("URL")
                .map(|f| f.as_str().to_string())
                .unwrap_or_default(),
            notes: snap
                .fields
                .get("Notes")
                .map(|f| f.as_str().to_string())
                .unwrap_or_default(),
            custom_fields,
            modified_at: snap.times.modified_ms.map(format_iso_ms),
        })
    }

    pub fn list_deleted_objects(&self) -> VaultResult<Vec<VaultDeletedObject>> {
        self.assert_unlocked()?;
        Ok(self
            .deleted_objects
            .iter()
            .map(|d| VaultDeletedObject {
                uuid: d.uuid.clone(),
                deletion_time: format_iso_ms(d.deletion_ms),
            })
            .collect())
    }

    pub fn get_cryptosettings(&self) -> VaultResult<VaultCryptoSettings> {
        self.assert_unlocked()?;
        Ok(VaultCryptoSettings {
            version: self.version,
            cipher: self.cipher,
            kdf: self.kdf.kind,
            kdf_iterations: self.kdf.iterations,
            kdf_memory_kib: self.kdf.memory_bytes.map(|b| (b / 1024).max(8)),
            kdf_parallelism: self.kdf.parallelism,
            aes_rounds: self.kdf.rounds,
        })
    }

    pub(crate) fn touch_times(times: &mut EntryTimes, is_new: bool) {
        let now = now_ms();
        if is_new {
            times.creation_ms = Some(now);
            times.usage_count = 0;
        }
        times.modified_ms = Some(now);
        times.last_access_ms = Some(now);
        if times.expiry_ms.is_none() {
            times.expiry_ms = Some(now);
        }
    }

    pub(crate) fn effective_max_history_items(&self) -> usize {
        if self.history_max_items == 0 {
            10
        } else {
            self.history_max_items
        }
    }

    pub(crate) fn record_deleted_object(&mut self, uuid: &str, deletion_ms: i64) {
        let clean = uuid.trim();
        if clean.is_empty() {
            return;
        }
        if let Some(existing) = self.deleted_objects.iter_mut().find(|d| d.uuid == clean) {
            existing.deletion_ms = deletion_ms;
        } else {
            self.deleted_objects.push(DeletedObject {
                uuid: clean.to_string(),
                deletion_ms,
            });
        }
    }

    pub(crate) fn remove_deleted_object(&mut self, uuid: &str) {
        self.deleted_objects.retain(|d| d.uuid != uuid);
    }

    pub(crate) fn ensure_recycle_bin_group(&mut self) -> VaultResult<String> {
        if let Some(existing_id) = self.recycle_bin_id() {
            if self.groups.contains_key(&existing_id) {
                return Ok(existing_id);
            }
        }
        let new_id = generate_uuid_base64()?;
        let now = now_ms();
        let group = GroupData {
            uuid: new_id.clone(),
            name: "回收站".to_string(),
            notes: String::new(),
            icon_id: 43,
            times: EntryTimes {
                creation_ms: Some(now),
                modified_ms: Some(now),
                last_access_ms: Some(now),
                expires: false,
                expiry_ms: Some(now),
                usage_count: 0,
            },
            parent_id: Some(self.root_group_id.clone()),
            child_groups: Vec::new(),
            entry_ids: Vec::new(),
            children_order: Vec::new(),
        };
        self.groups.insert(new_id.clone(), group);
        if let Some(root) = self.groups.get_mut(&self.root_group_id) {
            root.child_groups.push(new_id.clone());
            root.children_order.push(GroupChild::Group(new_id.clone()));
        }
        self.recycle_bin_enabled = true;
        self.recycle_bin_uuid = Some(new_id.clone());
        Ok(new_id)
    }

    pub fn upsert_group(&mut self, input: &VaultGroupInput) -> VaultResult<VaultGroup> {
        self.assert_unlocked()?;
        let name = input.name.trim().to_string();
        if name.is_empty() {
            return Err(VaultError::new(
                ErrorCode::InvalidEdit,
                "分组名称不能为空。",
            ));
        }
        let group_id = if let Some(id) = &input.id {
            let notes = input.notes.clone();
            let icon_id = input.icon_id;
            let group = self
                .groups
                .get_mut(id)
                .ok_or_else(|| VaultError::new(ErrorCode::NotFound, format!("未找到分组：{id}")))?;
            group.name = name;
            if let Some(n) = notes {
                group.notes = n;
            }
            if let Some(icon) = icon_id {
                group.icon_id = icon;
            }
            Self::touch_times(&mut group.times, false);
            id.clone()
        } else {
            let parent_id = input
                .parent_id
                .clone()
                .unwrap_or_else(|| self.root_group_id.clone());
            if !self.groups.contains_key(&parent_id) {
                return Err(VaultError::new(
                    ErrorCode::NotFound,
                    format!("未找到父分组：{parent_id}"),
                ));
            }
            let new_id = generate_uuid_base64()?;
            let now = now_ms();
            let group = GroupData {
                uuid: new_id.clone(),
                name,
                notes: input.notes.clone().unwrap_or_default(),
                icon_id: input.icon_id.unwrap_or(48),
                times: EntryTimes {
                    creation_ms: Some(now),
                    modified_ms: Some(now),
                    last_access_ms: Some(now),
                    expires: false,
                    expiry_ms: Some(now),
                    usage_count: 0,
                },
                parent_id: Some(parent_id.clone()),
                child_groups: Vec::new(),
                entry_ids: Vec::new(),
                children_order: Vec::new(),
            };
            self.groups.insert(new_id.clone(), group);
            if let Some(parent) = self.groups.get_mut(&parent_id) {
                parent.child_groups.push(new_id.clone());
                parent
                    .children_order
                    .push(GroupChild::Group(new_id.clone()));
            }
            new_id
        };
        self.dirty = true;
        self.list_groups()?
            .into_iter()
            .find(|g| g.id == group_id)
            .ok_or_else(|| VaultError::new(ErrorCode::NotFound, "分组创建后未找到。"))
    }

    pub(crate) fn collect_subtree(&self, group_id: &str) -> (Vec<String>, Vec<String>) {
        let mut group_ids = Vec::new();
        let mut entry_ids = Vec::new();
        fn walk(
            vault: &Vault,
            gid: &str,
            group_ids: &mut Vec<String>,
            entry_ids: &mut Vec<String>,
        ) {
            let Some(group) = vault.groups.get(gid) else {
                return;
            };
            group_ids.push(group.uuid.clone());
            for eid in &group.entry_ids {
                entry_ids.push(eid.clone());
            }
            for cid in &group.child_groups {
                walk(vault, cid, group_ids, entry_ids);
            }
        }
        walk(self, group_id, &mut group_ids, &mut entry_ids);
        (group_ids, entry_ids)
    }

    pub fn delete_group(&mut self, group_id: &str, permanent: bool) -> VaultResult<()> {
        self.assert_unlocked()?;
        if group_id == self.root_group_id {
            return Err(VaultError::new(ErrorCode::InvalidEdit, "不能删除根分组。"));
        }
        if !self.groups.contains_key(group_id) {
            return Err(VaultError::new(
                ErrorCode::NotFound,
                format!("未找到分组：{group_id}"),
            ));
        }
        let is_recycle = self.recycle_bin_id().as_deref() == Some(group_id);
        if permanent || is_recycle {
            let now = now_ms();
            let (group_ids, entry_ids) = self.collect_subtree(group_id);
            for uid in group_ids.iter().chain(entry_ids.iter()) {
                self.record_deleted_object(uid, now);
            }
            for eid in &entry_ids {
                self.entries.shift_remove(eid);
            }
            let parent_id = self.groups.get(group_id).and_then(|g| g.parent_id.clone());
            if let Some(parent) = parent_id.and_then(|pid| self.groups.get_mut(&pid)) {
                parent.child_groups.retain(|id| id != group_id);
                parent
                    .children_order
                    .retain(|c| !matches!(c, GroupChild::Group(id) if id == group_id));
            }
            for gid in &group_ids {
                self.groups.shift_remove(gid);
            }
            if is_recycle {
                self.recycle_bin_uuid = None;
            }
            self.gc_orphan_attachments()?;
            for eid in &entry_ids {
                self.search_index.remove(eid);
            }
        } else {
            let bin_id = self.ensure_recycle_bin_group()?;
            if bin_id != group_id {
                let parent_id = self.groups.get(group_id).and_then(|g| g.parent_id.clone());
                if let Some(parent) = parent_id.and_then(|pid| self.groups.get_mut(&pid)) {
                    parent.child_groups.retain(|id| id != group_id);
                    parent
                        .children_order
                        .retain(|c| !matches!(c, GroupChild::Group(id) if id == group_id));
                }
                if let Some(group) = self.groups.get_mut(group_id) {
                    group.parent_id = Some(bin_id.clone());
                }
                if let Some(bin) = self.groups.get_mut(&bin_id) {
                    bin.child_groups.push(group_id.to_string());
                    bin.children_order
                        .push(GroupChild::Group(group_id.to_string()));
                }
            }
        }
        self.dirty = true;
        Ok(())
    }

    pub fn empty_recycle_bin(&mut self) -> VaultResult<usize> {
        self.assert_unlocked()?;
        let Some(bin_id) = self.recycle_bin_id() else {
            return Ok(0);
        };
        if !self.groups.contains_key(&bin_id) {
            return Ok(0);
        }
        let now = now_ms();
        let mut removed = 0usize;
        let (entry_ids, group_child_ids) = {
            let bin = self.groups.get(&bin_id).expect("recycle bin exists");
            (bin.entry_ids.clone(), bin.child_groups.clone())
        };
        for eid in &entry_ids {
            self.record_deleted_object(eid, now);
            self.entries.shift_remove(eid);
            self.search_index.remove(eid);
            removed += 1;
        }
        for gid in &group_child_ids {
            let (sub_groups, sub_entries) = self.collect_subtree(gid);
            for uid in sub_groups.iter().chain(sub_entries.iter()) {
                self.record_deleted_object(uid, now);
            }
            for eid in &sub_entries {
                self.entries.shift_remove(eid);
                self.search_index.remove(eid);
                removed += 1;
            }
            for sub_gid in sub_groups {
                self.groups.shift_remove(&sub_gid);
            }
        }
        if let Some(bin) = self.groups.get_mut(&bin_id) {
            bin.entry_ids.clear();
            bin.child_groups.clear();
            bin.children_order.clear();
        }
        if removed > 0 {
            self.gc_orphan_attachments()?;
            self.dirty = true;
        }
        Ok(removed)
    }

    fn append_history_snapshot_pub(&mut self, entry_id: &str) {
        if let Some(entry) = self.entries.get(entry_id) {
            let max_items = self.effective_max_history_items();
            let snapshot = HistorySnapshot {
                uuid: entry.uuid.clone(),
                icon_id: entry.icon_id,
                tags: entry.tags.clone(),
                fields: entry.fields.clone(),
                times: entry.times.clone(),
                attachments: entry.attachments.clone(),
            };
            if let Some(entry_mut) = self.entries.get_mut(entry_id) {
                entry_mut.history.push(snapshot);
                while entry_mut.history.len() > max_items {
                    entry_mut.history.remove(0);
                }
            }
        }
    }

    pub fn upsert_entry(&mut self, input: &VaultEntryInput) -> VaultResult<VaultEntrySummary> {
        self.assert_unlocked()?;
        let is_new = input.id.is_none();
        let entry_id = if let Some(id) = &input.id {
            let (old_group_id, old_group_exists) = {
                let entry = self.entries.get(id).ok_or_else(|| {
                    VaultError::new(ErrorCode::NotFound, format!("未找到待更新条目：{id}"))
                })?;
                (
                    entry.group_id.clone(),
                    self.groups.contains_key(&entry.group_id),
                )
            };
            self.append_history_snapshot_pub(id);
            if let Some(target_group_id) = &input.group_id {
                if target_group_id != &old_group_id {
                    if !self.groups.contains_key(target_group_id) {
                        return Err(VaultError::new(
                            ErrorCode::NotFound,
                            format!("未找到目标分组：{target_group_id}"),
                        ));
                    }
                    if old_group_exists {
                        if let Some(old_group) = self.groups.get_mut(&old_group_id) {
                            old_group.entry_ids.retain(|eid| eid != id);
                            old_group
                                .children_order
                                .retain(|c| !matches!(c, GroupChild::Entry(eid) if eid == id));
                        }
                    }
                    if let Some(target_group) = self.groups.get_mut(target_group_id) {
                        target_group.entry_ids.push(id.clone());
                        target_group
                            .children_order
                            .push(GroupChild::Entry(id.clone()));
                    }
                    if let Some(entry) = self.entries.get_mut(id) {
                        entry.group_id = target_group_id.clone();
                    }
                }
            }
            id.clone()
        } else {
            let target_group_id = input
                .group_id
                .clone()
                .unwrap_or_else(|| self.root_group_id.clone());
            if !self.groups.contains_key(&target_group_id) {
                return Err(VaultError::new(
                    ErrorCode::NotFound,
                    format!("未找到目标分组：{}", target_group_id),
                ));
            }
            let new_id = generate_uuid_base64()?;
            let mut entry = Entry::new(new_id.clone());
            entry.group_id = target_group_id.clone();
            entry.icon_id = input.icon_id.unwrap_or(0);
            self.entries.insert(new_id.clone(), entry);
            if let Some(group) = self.groups.get_mut(&target_group_id) {
                group.entry_ids.push(new_id.clone());
                group.children_order.push(GroupChild::Entry(new_id.clone()));
            }
            new_id
        };

        {
            let entry = self
                .entries
                .get_mut(&entry_id)
                .expect("entry exists after creation");
            entry.set_field("Title", &input.title, false);
            entry.set_field("UserName", &input.username, false);
            entry.set_field("URL", &input.url, false);
            if input.notes.is_some() || is_new {
                let notes = input.notes.as_deref().unwrap_or("");
                entry.set_field("Notes", notes, false);
            }
            if input.password.is_some() || is_new {
                let password = input.password.as_deref().unwrap_or("");
                entry.set_field("Password", password, true);
            }
            if let Some(totp_uri) = &input.totp_uri {
                let clean = totp_uri.trim();
                if clean.is_empty() {
                    entry.remove_field("otp");
                } else {
                    entry.set_field("otp", clean, true);
                }
            }
            if let Some(icon_id) = input.icon_id {
                entry.icon_id = icon_id;
            }
            if let Some(tags) = &input.tags {
                entry.tags = parse_tags(&join_tags(tags));
            }
            if let Some(patches) = &input.custom_fields {
                for patch in patches {
                    let key = patch.key.trim();
                    if key.is_empty() || is_standard_field_key(key) {
                        continue;
                    }
                    if let Some(value) = &patch.value {
                        entry.set_field(key, value, patch.protected.unwrap_or(false));
                    } else {
                        entry.remove_field(key);
                    }
                }
            }
            let mut times = entry.times.clone();
            Self::touch_times(&mut times, is_new);
            if let Some(expires) = input.expires {
                times.expires = expires;
            }
            if let Some(expiry_time) = &input.expiry_time {
                if !expiry_time.is_empty() {
                    if let Some(ms) = parse_iso_to_ms(expiry_time) {
                        times.expiry_ms = Some(ms);
                    }
                }
            }
            entry.times = times;
        }
        self.dirty = true;
        self.update_search_index_for_entry(&entry_id);
        let entry = self.entries.get(&entry_id).expect("entry exists");
        Ok(self.build_summary(entry))
    }

    pub fn delete_entry(&mut self, id: &str, permanent: bool) -> VaultResult<()> {
        self.assert_unlocked()?;
        let (group_id, recycled, recycle_enabled) = {
            let entry = self
                .entries
                .get(id)
                .ok_or_else(|| VaultError::new(ErrorCode::NotFound, format!("未找到条目：{id}")))?;
            (
                entry.group_id.clone(),
                self.entry_is_recycled(entry),
                self.recycle_bin_enabled,
            )
        };
        if permanent || recycled || !recycle_enabled {
            let now = now_ms();
            self.record_deleted_object(id, now);
            self.entries.shift_remove(id);
            if let Some(group) = self.groups.get_mut(&group_id) {
                group.entry_ids.retain(|eid| eid != id);
                group
                    .children_order
                    .retain(|c| !matches!(c, GroupChild::Entry(eid) if eid == id));
            }
            self.search_index.remove(id);
            self.gc_orphan_attachments()?;
        } else {
            let bin_id = self.ensure_recycle_bin_group()?;
            if let Some(old_group) = self.groups.get_mut(&group_id) {
                old_group.entry_ids.retain(|eid| eid != id);
                old_group
                    .children_order
                    .retain(|c| !matches!(c, GroupChild::Entry(eid) if eid == id));
            }
            if let Some(bin) = self.groups.get_mut(&bin_id) {
                bin.entry_ids.push(id.to_string());
                bin.children_order.push(GroupChild::Entry(id.to_string()));
            }
            if let Some(entry) = self.entries.get_mut(id) {
                entry.group_id = bin_id;
                let mut times = entry.times.clone();
                Self::touch_times(&mut times, false);
                entry.times = times;
            }
        }
        self.dirty = true;
        Ok(())
    }

    pub fn restore_entry(
        &mut self,
        id: &str,
        target_group_id: Option<&str>,
    ) -> VaultResult<VaultEntrySummary> {
        self.assert_unlocked()?;
        let old_group_id = {
            let entry = self
                .entries
                .get(id)
                .ok_or_else(|| VaultError::new(ErrorCode::NotFound, format!("未找到条目：{id}")))?;
            entry.group_id.clone()
        };
        let target = target_group_id
            .map(str::to_string)
            .unwrap_or_else(|| self.root_group_id.clone());
        if !self.groups.contains_key(&target) {
            return Err(VaultError::new(
                ErrorCode::NotFound,
                format!("未找到目标分组：{target}"),
            ));
        }
        if let Some(old_group) = self.groups.get_mut(&old_group_id) {
            old_group.entry_ids.retain(|eid| eid != id);
            old_group
                .children_order
                .retain(|c| !matches!(c, GroupChild::Entry(eid) if eid == id));
        }
        if let Some(group) = self.groups.get_mut(&target) {
            group.entry_ids.push(id.to_string());
            group.children_order.push(GroupChild::Entry(id.to_string()));
        }
        {
            let entry = self.entries.get_mut(id).expect("entry exists");
            entry.group_id = target;
            let mut times = entry.times.clone();
            Self::touch_times(&mut times, false);
            entry.times = times;
        }
        self.dirty = true;
        self.update_search_index_for_entry(id);
        let entry = self.entries.get(id).expect("entry exists");
        Ok(self.build_summary(entry))
    }

    pub(crate) fn store_attachment_blob(&mut self, data: Vec<u8>) -> String {
        if self.is_kdbx4() {
            let idx = self.binaries4.len();
            self.binaries4.push(InnerBinaryAttachment::new(0x01, data));
            idx.to_string()
        } else {
            let next_id = self
                .binaries3
                .keys()
                .filter_map(|id| id.parse::<i64>().ok())
                .max()
                .map(|v| v + 1)
                .unwrap_or(0);
            let id = next_id.to_string();
            self.binaries3.insert(
                id.clone(),
                Kdbx3Binary {
                    data: Zeroizing::new(data),
                    compressed: true,
                },
            );
            id
        }
    }

    pub fn add_attachment(
        &mut self,
        entry_id: &str,
        name: &str,
        data: &[u8],
    ) -> VaultResult<VaultAttachmentMeta> {
        self.assert_unlocked()?;
        if !self.entries.contains_key(entry_id) {
            return Err(VaultError::new(
                ErrorCode::NotFound,
                format!("未找到条目：{entry_id}"),
            ));
        }
        let ref_id = self.store_attachment_blob(data.to_vec());
        {
            let entry = self.entries.get_mut(entry_id).expect("entry exists");
            entry.attachments.push(EntryAttachment {
                name: name.to_string(),
                ref_id: ref_id.clone(),
            });
            let mut times = entry.times.clone();
            Self::touch_times(&mut times, false);
            entry.times = times;
        }
        self.dirty = true;
        Ok(VaultAttachmentMeta {
            id: ref_id,
            name: name.to_string(),
            size: data.len(),
        })
    }

    pub(crate) fn collect_referenced_attachment_refs(&self) -> HashSet<String> {
        let mut refs = HashSet::new();
        for entry in self.entries.values() {
            for att in &entry.attachments {
                refs.insert(att.ref_id.clone());
            }
            for snap in &entry.history {
                for att in &snap.attachments {
                    refs.insert(att.ref_id.clone());
                }
            }
        }
        refs
    }

    pub(crate) fn gc_orphan_attachments(&mut self) -> VaultResult<()> {
        if self.is_kdbx4() {
            let refs = self.collect_referenced_attachment_refs();
            let mut old_to_new: HashMap<usize, usize> = HashMap::new();
            let old = std::mem::take(&mut self.binaries4);
            let mut kept = Vec::new();
            for (old_idx, blob) in old.into_iter().enumerate() {
                if refs.contains(&old_idx.to_string()) {
                    let new_idx = kept.len();
                    old_to_new.insert(old_idx, new_idx);
                    kept.push(blob);
                }
            }
            self.binaries4 = kept;
            let remap = |attachments: &mut Vec<EntryAttachment>| {
                for att in attachments {
                    if let Ok(idx) = att.ref_id.parse::<usize>() {
                        if let Some(new_idx) = old_to_new.get(&idx) {
                            att.ref_id = new_idx.to_string();
                        }
                    }
                }
            };
            for entry in self.entries.values_mut() {
                remap(&mut entry.attachments);
                for snap in &mut entry.history {
                    remap(&mut snap.attachments);
                }
            }
        } else {
            let refs = self.collect_referenced_attachment_refs();
            self.binaries3.retain(|id, _| refs.contains(id));
        }
        Ok(())
    }

    fn remap_refs_after_removed4_index(&mut self, removed_index: usize) {
        for entry in self.entries.values_mut() {
            for att in &mut entry.attachments {
                if let Ok(idx) = att.ref_id.parse::<usize>() {
                    if idx > removed_index {
                        att.ref_id = (idx - 1).to_string();
                    }
                }
            }
            for snap in &mut entry.history {
                for att in &mut snap.attachments {
                    if let Ok(idx) = att.ref_id.parse::<usize>() {
                        if idx > removed_index {
                            att.ref_id = (idx - 1).to_string();
                        }
                    }
                }
            }
        }
    }

    pub fn remove_attachment(&mut self, entry_id: &str, attachment_id: &str) -> VaultResult<()> {
        self.assert_unlocked()?;
        let entry = self.entries.get_mut(entry_id).ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
        })?;
        let Some(pos) = entry
            .attachments
            .iter()
            .position(|att| att.ref_id == attachment_id)
        else {
            return Err(VaultError::new(
                ErrorCode::NotFound,
                format!("未找到附件引用：{attachment_id}"),
            ));
        };
        entry.attachments.remove(pos);
        let remaining_refs = self.collect_referenced_attachment_refs();
        if !remaining_refs.contains(attachment_id) {
            if self.is_kdbx4() {
                if let Ok(idx) = attachment_id.parse::<usize>() {
                    if idx < self.binaries4.len() {
                        let removed = self.binaries4.remove(idx);
                        drop(removed);
                        self.remap_refs_after_removed4_index(idx);
                    }
                }
            } else {
                self.binaries3.shift_remove(attachment_id);
            }
        }
        if let Some(entry) = self.entries.get_mut(entry_id) {
            let mut times = entry.times.clone();
            Self::touch_times(&mut times, false);
            entry.times = times;
        }
        self.dirty = true;
        Ok(())
    }

    pub fn restore_history_snapshot(
        &mut self,
        entry_id: &str,
        history_index: usize,
    ) -> VaultResult<VaultEntrySummary> {
        self.assert_unlocked()?;
        let snapshot = {
            let entry = self.entries.get(entry_id).ok_or_else(|| {
                VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
            })?;
            entry.history.get(history_index).cloned().ok_or_else(|| {
                VaultError::new(
                    ErrorCode::NotFound,
                    format!("未找到历史版本 #{}", history_index + 1),
                )
            })?
        };
        self.append_history_snapshot_pub(entry_id);
        let (tags, fields, max_items) = (
            snapshot.tags,
            snapshot.fields,
            self.effective_max_history_items(),
        );
        {
            let entry = self.entries.get_mut(entry_id).expect("entry exists");
            // 保留历史快照引用；仅替换字段与标签，与旧引擎 restoreHistorySnapshot 一致。
            let _ = &fields;
            entry.fields = fields;
            entry.tags = tags;
            while entry.history.len() > max_items {
                entry.history.remove(0);
            }
            let mut times = entry.times.clone();
            Self::touch_times(&mut times, false);
            entry.times = times;
        }
        self.dirty = true;
        self.update_search_index_for_entry(entry_id);
        let entry = self.entries.get(entry_id).expect("entry exists");
        Ok(self.build_summary(entry))
    }

    pub fn delete_history_snapshot(
        &mut self,
        entry_id: &str,
        history_index: usize,
    ) -> VaultResult<()> {
        self.assert_unlocked()?;
        let entry = self.entries.get_mut(entry_id).ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
        })?;
        if history_index >= entry.history.len() {
            return Err(VaultError::new(
                ErrorCode::NotFound,
                format!("未找到历史版本 #{}", history_index + 1),
            ));
        }
        entry.history.remove(history_index);
        self.dirty = true;
        Ok(())
    }

    pub fn clear_history(&mut self, entry_id: Option<&str>) -> VaultResult<usize> {
        self.assert_unlocked()?;
        let mut cleared = 0usize;
        if let Some(id) = entry_id {
            let entry = self
                .entries
                .get_mut(id)
                .ok_or_else(|| VaultError::new(ErrorCode::NotFound, format!("未找到条目：{id}")))?;
            cleared += entry.history.len();
            entry.history.clear();
        } else {
            for entry in self.entries.values_mut() {
                cleared += entry.history.len();
                entry.history.clear();
            }
        }
        if cleared > 0 {
            self.dirty = true;
        }
        Ok(cleared)
    }

    pub fn clone_entry(&mut self, entry_id: &str) -> VaultResult<VaultEntrySummary> {
        self.assert_unlocked()?;
        let source = self.entries.get(entry_id).cloned().ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到待克隆条目：{entry_id}"))
        })?;
        let new_id = generate_uuid_base64()?;
        let mut new_entry = Entry::new(new_id.clone());
        new_entry.group_id = source.group_id.clone();
        new_entry.icon_id = source.icon_id;
        new_entry.tags = source.tags.clone();
        new_entry.fields = source.fields.clone();
        if let Some(title) = new_entry.fields.get("Title") {
            let current = title.as_str();
            let label = if current.is_empty() {
                "未命名条目"
            } else {
                current
            };
            new_entry.set_field("Title", &format!("{label} (副本)"), false);
        }
        let now = now_ms();
        new_entry.times = EntryTimes {
            creation_ms: Some(now),
            modified_ms: Some(now),
            last_access_ms: Some(now),
            expires: false,
            expiry_ms: Some(now),
            usage_count: 0,
        };
        self.entries.insert(new_id.clone(), new_entry);
        if let Some(group) = self.groups.get_mut(&source.group_id) {
            group.entry_ids.push(new_id.clone());
            group.children_order.push(GroupChild::Entry(new_id.clone()));
        }
        self.dirty = true;
        self.update_search_index_for_entry(&new_id);
        let entry = self.entries.get(&new_id).expect("clone exists");
        Ok(self.build_summary(entry))
    }

    pub fn update_metadata(
        &mut self,
        name: Option<&str>,
        description: Option<&str>,
    ) -> VaultResult<()> {
        self.assert_unlocked()?;
        if let Some(name) = name {
            self.name = name.trim().to_string();
        }
        if let Some(desc) = description {
            self.description = desc.to_string();
        }
        self.dirty = true;
        Ok(())
    }

    pub(crate) fn upgrade_kdbx31_to_41(&mut self) {
        if self.version != KdbxVersion::V3_1 {
            return;
        }
        let binaries3 = std::mem::take(&mut self.binaries3);
        let mut remap = HashMap::new();
        for (old_id, bin) in binaries3 {
            let new_idx = self.binaries4.len().to_string();
            self.binaries4
                .push(InnerBinaryAttachment::new(0x01, bin.data.to_vec()));
            if !old_id.is_empty() {
                remap.insert(old_id, new_idx);
            }
        }
        let remap_attachments = |attachments: &mut Vec<EntryAttachment>| {
            for att in attachments {
                if let Some(new_ref) = remap.get(&att.ref_id) {
                    att.ref_id = new_ref.clone();
                }
            }
        };
        for entry in self.entries.values_mut() {
            remap_attachments(&mut entry.attachments);
            for snap in &mut entry.history {
                remap_attachments(&mut snap.attachments);
            }
        }
        self.version = KdbxVersion::V4_1;
        self.inner_stream_cipher = InnerStreamCipher::ChaCha20;
        self.dirty = true;
    }

    pub fn update_cryptosettings(&mut self, patch: &VaultCryptoSettingsPatch) -> VaultResult<()> {
        self.assert_unlocked()?;
        if patch.target_version == Some(KdbxVersion::V4_1) && self.version == KdbxVersion::V3_1 {
            self.upgrade_kdbx31_to_41();
        }
        if let Some(cipher) = patch.cipher {
            if self.version == KdbxVersion::V3_1 && cipher == KdbxCipher::ChaCha20 {
                return Err(VaultError::new(
                    ErrorCode::InvalidEdit,
                    "KDBX 3.1 不支持 ChaCha20 加密算法，请先升级至 KDBX 4.1。",
                ));
            }
            self.cipher = cipher;
        }
        let next_kdf_type = patch.kdf.unwrap_or_else(|| {
            if patch.target_version == Some(KdbxVersion::V4_1)
                && self.kdf.kind == KdbxKdfType::AesKdf
            {
                KdbxKdfType::Argon2id
            } else {
                self.kdf.kind
            }
        });
        if self.version == KdbxVersion::V3_1 && next_kdf_type != KdbxKdfType::AesKdf {
            return Err(VaultError::new(
                ErrorCode::InvalidEdit,
                "KDBX 3.1 仅支持 AES-KDF，请先升级至 KDBX 4.1。",
            ));
        }
        let existing_salt = self.kdf.salt.clone();
        if next_kdf_type == KdbxKdfType::AesKdf {
            let existing_rounds = self.kdf.rounds.unwrap_or(60000);
            let raw = patch.aes_rounds.unwrap_or(existing_rounds);
            let rounds = raw.clamp(1000, 10_000_000);
            self.kdf = KdfParams {
                kind: KdbxKdfType::AesKdf,
                salt: existing_salt,
                rounds: Some(rounds),
                iterations: None,
                memory_bytes: None,
                parallelism: None,
                version: None,
            };
        } else {
            let existing_iterations = self.kdf.iterations.unwrap_or(2);
            let iterations = patch
                .kdf_iterations
                .unwrap_or(existing_iterations)
                .clamp(1, 100);
            let existing_memory_kib = self.kdf.memory_bytes.map(|b| b / 1024).unwrap_or(16 * 1024);
            let memory_kib = patch
                .kdf_memory_kib
                .unwrap_or(existing_memory_kib)
                .clamp(1024, 256 * 1024);
            let existing_parallelism = self.kdf.parallelism.unwrap_or(2);
            let parallelism = patch
                .kdf_parallelism
                .unwrap_or(existing_parallelism)
                .clamp(1, 16);
            self.kdf = KdfParams {
                kind: next_kdf_type,
                salt: existing_salt,
                rounds: None,
                iterations: Some(iterations),
                memory_bytes: Some(memory_kib * 1024),
                parallelism: Some(parallelism),
                version: Some(self.kdf.version.unwrap_or(0x13)),
            };
        }
        self.dirty = true;
        Ok(())
    }

    pub fn credentials_match(&self, credentials: &VaultCredentials) -> VaultResult<bool> {
        self.assert_unlocked()?;
        let next = derive_composite_key(credentials)?;
        Ok(constant_time_equal(
            self.composite_key.as_slice(),
            next.as_slice(),
        ))
    }

    /// 用当前会话已持有的复合密钥重载一份新密文，不把主密码留在调用方。
    pub fn reload_from_bytes(&mut self, file_bytes: &[u8]) -> VaultResult<()> {
        self.assert_unlocked()?;
        let creds = VaultCredentials::from_composite_key(self.composite_key.to_vec());
        let next = load_vault(file_bytes, &creds)?;
        *self = next;
        Ok(())
    }

    pub fn merge_bytes(
        &mut self,
        file_bytes: &[u8],
        credentials: &VaultCredentials,
    ) -> VaultResult<VaultMergeReport> {
        self.assert_unlocked()?;
        let other = load_vault(file_bytes, credentials)?;
        self.merge_with(&other)
    }

    pub fn change_credentials(&mut self, credentials: &VaultCredentials) -> VaultResult<()> {
        self.assert_unlocked()?;
        let next_key = derive_composite_key(credentials)?;
        self.composite_key = next_key;
        self.dirty = true;
        Ok(())
    }

    pub fn export_biometric_kdf_cache(&self) -> VaultResult<Option<PrecomputedTransformedKey>> {
        self.assert_unlocked()?;
        Ok(self
            .kdf_cache
            .as_ref()
            .filter(|c| c.key.len() == 32)
            .cloned())
    }

    pub fn export_autofill_entries(&self) -> VaultResult<Vec<AutofillEntry>> {
        self.assert_unlocked()?;
        let recycle_id = self.recycle_bin_id();
        let mut result = Vec::new();
        fn walk(
            vault: &Vault,
            group_id: &str,
            recycle_id: Option<&str>,
            result: &mut Vec<AutofillEntry>,
        ) {
            if recycle_id == Some(group_id) {
                return;
            }
            let Some(group) = vault.groups.get(group_id) else {
                return;
            };
            for child in &group.children_order {
                match child {
                    GroupChild::Group(cid) => walk(vault, cid, recycle_id, result),
                    GroupChild::Entry(eid) => {
                        let Some(entry) = vault.entries.get(eid) else {
                            continue;
                        };
                        let mut field_map: HashMap<String, String> = HashMap::new();
                        for (key, field) in &entry.fields {
                            field_map.insert(key.clone(), field.as_str().to_string());
                        }
                        let mut title = entry.field_str("Title").to_string();
                        let mut username = entry.field_str("UserName").to_string();
                        let mut password = entry.field_str("Password").to_string();
                        let mut url = entry.field_str("URL").to_string();
                        let mut extra_urls: Vec<String> = Vec::new();
                        for (key, value) in &entry.fields {
                            let key_lower = key.to_ascii_lowercase();
                            let is_extra = key_lower == "kp2a_url"
                                || key_lower.starts_with("kp2a_url_")
                                || (key_lower.starts_with("url_")
                                    && key_lower[4..].chars().all(|c| c.is_ascii_digit()))
                                || (key_lower.starts_with("additionalurl_")
                                    && key_lower[14..].chars().all(|c| c.is_ascii_digit()))
                                || key_lower == "androidapp";
                            if is_extra {
                                let trimmed = value.as_str().trim();
                                if !trimmed.is_empty() {
                                    extra_urls.push(trimmed.to_string());
                                }
                            }
                        }
                        if username.contains("{REF:") {
                            username = vault.resolve_field_references(&username, 0);
                        }
                        if password.contains("{REF:") {
                            password = vault.resolve_field_references(&password, 0);
                        }
                        if url.contains("{REF:") {
                            url = vault.resolve_field_references(&url, 0);
                        }
                        if title.is_empty() {
                            title = "未命名条目".to_string();
                        }
                        let totp_cfg = extract_totp_from_fields(|key| {
                            field_map.get(key).cloned().filter(|v| !v.is_empty())
                        });
                        let totp_uri = totp_cfg.map(|cfg| {
                            let fallback = if !username.is_empty() {
                                username.as_str()
                            } else if !title.is_empty() {
                                title.as_str()
                            } else {
                                "ZeroVault"
                            };
                            format_totp_uri(&cfg, Some(fallback))
                        });
                        if !entry.uuid.is_empty()
                            && (!url.is_empty() || !extra_urls.is_empty() || !username.is_empty())
                        {
                            result.push(AutofillEntry {
                                id: entry.uuid.clone(),
                                title,
                                username,
                                password,
                                url,
                                urls: if extra_urls.is_empty() {
                                    None
                                } else {
                                    Some(extra_urls)
                                },
                                totp_uri,
                            });
                        }
                    }
                }
            }
        }
        let root_id = self.root_group_id.clone();
        walk(self, &root_id, recycle_id.as_deref(), &mut result);
        Ok(result)
    }

    pub fn fork(&self) -> VaultResult<Vault> {
        self.assert_unlocked()?;
        let mut cloned = self.clone();
        cloned.search_index = self.search_index.clone();
        Ok(cloned)
    }

    /// 立即擦除敏感密钥、受保护字段与会话树，并锁定后续访问（统一返回 LOCKED）。
    pub fn lock(&mut self) {
        if self.locked {
            return;
        }
        if let Some(cache) = self.kdf_cache.take() {
            drop(cache);
        }
        self.entries.clear();
        self.groups.clear();
        self.deleted_objects.clear();
        self.binaries4.clear();
        self.binaries3.clear();
        self.search_index.clear();
        self.composite_key = Zeroizing::new(Vec::new());
        self.kdf.salt = Zeroizing::new(Vec::new());
        self.comment = None;
        self.public_custom_data_raw = None;
        self.unknown_outer_fields.clear();
        self.name.clear();
        self.description.clear();
        self.last_unlock_timing = None;
        self.locked = true;
        self.dirty = false;
    }

    fn estimate_content_bytes(&self) -> usize {
        let mut total = self.name.len() + self.description.len();
        for group in self.groups.values() {
            total = total
                .saturating_add(group.name.len())
                .saturating_add(group.notes.len())
                .saturating_add(128);
        }
        for entry in self.entries.values() {
            total = total
                .saturating_add(256)
                .saturating_add(entry.tags.iter().map(String::len).sum::<usize>());
            for (key, field) in &entry.fields {
                total = total
                    .saturating_add(key.len())
                    .saturating_add(field.as_str().len());
            }
            for att in &entry.attachments {
                total = total.saturating_add(att.name.len() + 64);
            }
            for snap in &entry.history {
                total = total
                    .saturating_add(256)
                    .saturating_add(snap.tags.iter().map(String::len).sum::<usize>());
                for (key, field) in &snap.fields {
                    total = total
                        .saturating_add(key.len())
                        .saturating_add(field.as_str().len());
                }
                for att in &snap.attachments {
                    total = total.saturating_add(att.name.len() + 64);
                }
            }
        }
        for bin in &self.binaries4 {
            total = total.saturating_add(bin.data.len());
        }
        for bin in self.binaries3.values() {
            total = total.saturating_add(bin.data.len());
        }
        for deleted in &self.deleted_objects {
            total = total.saturating_add(deleted.uuid.len() + 64);
        }
        total
    }

    pub fn serialize(&mut self) -> VaultResult<Vec<u8>> {
        self.assert_unlocked()?;
        if self.estimate_content_bytes() > KDBX_LIMITS_MAX_XML_BYTES {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "KDBX 内容超过 64 MiB 安全上限，已拒绝保存。",
            ));
        }
        let is_kdbx4 = self.is_kdbx4();
        let master_seed = random_bytes(32)?;
        let encryption_iv = random_bytes(self.cipher.iv_len())?;
        let fresh_salt = Zeroizing::new(random_bytes(32)?);
        let mut kdf = self.kdf.clone();
        kdf.salt = fresh_salt;
        let inner_cipher = if is_kdbx4 {
            InnerStreamCipher::ChaCha20
        } else {
            InnerStreamCipher::Salsa20
        };
        let inner_key = Zeroizing::new(random_bytes(if is_kdbx4 { 64 } else { 32 })?);
        let stream_start_bytes = if is_kdbx4 {
            None
        } else {
            Some(random_bytes(32)?)
        };

        // 先用目标 KDF 派生密钥（用于加密与头 HMAC；KDBX3 HeaderHash 在 XML 前写入）
        let mut invocations = 0u32;
        let transformed_key = run_kdf(&self.composite_key, &kdf, &mut invocations)?;
        let master_key = derive_master_key(&master_seed, &transformed_key);
        let hmac_key_base = if is_kdbx4 {
            Some(derive_hmac_key_base(&master_seed, &transformed_key))
        } else {
            None
        };

        let outer_header = serialize_outer_header(
            self.version,
            self.cipher,
            self.compression,
            &master_seed,
            &encryption_iv,
            &kdf,
            stream_start_bytes.as_deref(),
            if is_kdbx4 {
                None
            } else {
                Some(inner_key.as_slice())
            },
            if is_kdbx4 { None } else { Some(inner_cipher) },
            self.comment.as_deref(),
            self.public_custom_data_raw.as_deref(),
            &self.unknown_outer_fields,
        )?;

        let header_hash = sha256(&outer_header);
        if is_kdbx4 {
            let header_hmac_key = compute_block_hmac_key(
                hmac_key_base.as_deref().expect("kdbx4 hmac key"),
                HEADER_HMAC_INDEX,
            );
            let header_hmac = hmac_sha256(&header_hmac_key, &outer_header);

            let mut doc = build_xml_document(self, None)?;
            encrypt_protected_values(&mut doc.root, inner_cipher, &inner_key)?;
            let xml_text = serialize_document(&doc);
            let xml_bytes = xml_text.into_bytes();
            if xml_bytes.len() > KDBX_LIMITS_MAX_XML_BYTES {
                return Err(VaultError::new(
                    ErrorCode::ResourceLimit,
                    "KDBX XML 载荷超过 64 MiB 安全限制。",
                ));
            }
            let inner_header = serialize_inner_header(inner_cipher, &inner_key, &self.binaries4);
            let raw_payload = concat_bytes(&[&inner_header, &xml_bytes]);
            let compressed_payload = if self.compression == KdbxCompression::Gzip {
                gzip_compress(&raw_payload)?
            } else {
                raw_payload
            };
            let encrypted_payload = encrypt_cipher_payload(
                self.cipher,
                &master_key,
                &encryption_iv,
                &compressed_payload,
            )?;
            let hmac_blocks = write_hmac_block_stream(
                &encrypted_payload,
                hmac_key_base.as_deref().expect("kdbx4 hmac key"),
                1024 * 1024,
            );
            let file = concat_bytes(&[&outer_header, &header_hash, &header_hmac, &hmac_blocks]);
            if file.len() > KDBX_LIMITS_MAX_FILE_BYTES {
                return Err(VaultError::new(
                    ErrorCode::ResourceLimit,
                    "生成的 KDBX 文件超过 64 MiB 安全上限。",
                ));
            }
            self.kdf = kdf;
            self.kdf_cache = Some(PrecomputedTransformedKey::new(
                self.kdf.fingerprint(),
                transformed_key.to_vec(),
            ));
            self.dirty = false;
            return Ok(file);
        }
        // KDBX 3.1
        let header_hash_b64 = to_base64(&header_hash);
        let mut doc = build_xml_document(self, Some(&header_hash_b64))?;
        encrypt_protected_values(&mut doc.root, inner_cipher, &inner_key)?;
        let xml_text = serialize_document(&doc);
        let xml_bytes = xml_text.into_bytes();
        if xml_bytes.len() > KDBX_LIMITS_MAX_XML_BYTES {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "KDBX XML 载荷超过 64 MiB 安全限制。",
            ));
        }
        let compressed_xml = if self.compression == KdbxCompression::Gzip {
            gzip_compress(&xml_bytes)?
        } else {
            xml_bytes
        };
        let hashed_stream = write_hashed_block_stream(&compressed_xml, 1024 * 1024);
        let start = stream_start_bytes.as_deref().expect("kdbx3 start bytes");
        let mut plain_with_start = Vec::with_capacity(start.len() + hashed_stream.len());
        plain_with_start.extend_from_slice(start);
        plain_with_start.extend_from_slice(&hashed_stream);
        let encrypted_payload =
            encrypt_cipher_payload(self.cipher, &master_key, &encryption_iv, &plain_with_start)?;
        let file = concat_bytes(&[&outer_header, &encrypted_payload]);
        if file.len() > KDBX_LIMITS_MAX_FILE_BYTES {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "生成的 KDBX 文件超过 64 MiB 安全上限。",
            ));
        }
        self.kdf = kdf;
        self.kdf_cache = Some(PrecomputedTransformedKey::new(
            self.kdf.fingerprint(),
            transformed_key.to_vec(),
        ));
        self.dirty = false;
        Ok(file)
    }

    pub(crate) fn search_haystack(entry: &Entry, group_name: &str) -> String {
        let mut parts: Vec<String> = vec![
            entry.title_display(),
            entry.field_str("UserName").to_string(),
            entry.field_str("URL").to_string(),
            entry.field_str("Notes").to_string(),
            group_name.to_string(),
        ];
        parts.extend(entry.tags.iter().cloned());
        for (key, field) in &entry.fields {
            if is_standard_field_key(key) {
                continue;
            }
            parts.push(key.clone());
            parts.push(field.as_str().to_string());
        }
        parts.join("\n").to_lowercase()
    }

    pub(crate) fn rebuild_search_index(&mut self) {
        let mut index = HashMap::new();
        for (group_id, group) in &self.groups {
            let group_name = Self::display_group_name(group);
            for entry_id in &group.entry_ids {
                if let Some(entry) = self.entries.get(entry_id) {
                    index.insert(entry_id.clone(), Self::search_haystack(entry, &group_name));
                }
            }
            let _ = group_id;
        }
        self.search_index = index;
    }

    pub(crate) fn update_search_index_for_entry(&mut self, entry_id: &str) {
        if let Some(entry) = self.entries.get(entry_id) {
            let group_name = self
                .groups
                .get(&entry.group_id)
                .map(Self::display_group_name)
                .unwrap_or_default();
            let haystack = Self::search_haystack(entry, &group_name);
            self.search_index.insert(entry_id.to_string(), haystack);
        } else {
            self.search_index.remove(entry_id);
        }
    }

    pub fn search_entries(&self, query: &str) -> VaultResult<Vec<VaultEntrySummary>> {
        self.assert_unlocked()?;
        let normalized = query.trim().to_lowercase();
        let tokens: Vec<&str> = normalized
            .split_whitespace()
            .filter(|t| !t.is_empty())
            .collect();
        let mut out = Vec::new();
        let summaries = self.list_entries(true)?;
        for summary in summaries {
            if tokens.is_empty() {
                out.push(summary);
                continue;
            }
            let Some(haystack) = self.search_index.get(&summary.id) else {
                continue;
            };
            if tokens.iter().all(|token| haystack.contains(token)) {
                out.push(summary);
            }
        }
        Ok(out)
    }

    pub fn attachment_size_for(&self, entry_id: &str, attachment_id: &str) -> VaultResult<usize> {
        self.assert_unlocked()?;
        let entry = self.entries.get(entry_id).ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
        })?;
        if !entry.attachments.iter().any(|a| a.ref_id == attachment_id) {
            return Err(VaultError::new(
                ErrorCode::NotFound,
                format!("条目不含附件引用：{attachment_id}"),
            ));
        }
        if self.is_kdbx4() {
            let idx = attachment_id.parse::<usize>().map_err(|_| {
                VaultError::new(
                    ErrorCode::NotFound,
                    format!("附件数据不存在：{attachment_id}"),
                )
            })?;
            Ok(self.binaries4.get(idx).map(|b| b.data.len()).unwrap_or(0))
        } else {
            Ok(self
                .binaries3
                .get(attachment_id)
                .map(|b| b.data.len())
                .unwrap_or(0))
        }
    }

    /// 按偏移读取附件分块（最多不超过调用方 max_len；供 FFI 64KB 流式边界避免整文件复制）。
    pub fn read_attachment_range(
        &self,
        entry_id: &str,
        attachment_id: &str,
        offset: u64,
        max_len: usize,
    ) -> VaultResult<Vec<u8>> {
        self.assert_unlocked()?;
        let entry = self.entries.get(entry_id).ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
        })?;
        if !entry.attachments.iter().any(|a| a.ref_id == attachment_id) {
            return Err(VaultError::new(
                ErrorCode::NotFound,
                format!("条目不含附件引用：{attachment_id}"),
            ));
        }
        let data: &[u8] = if self.is_kdbx4() {
            let idx = attachment_id.parse::<usize>().map_err(|_| {
                VaultError::new(
                    ErrorCode::NotFound,
                    format!("附件数据不存在：{attachment_id}"),
                )
            })?;
            &self
                .binaries4
                .get(idx)
                .ok_or_else(|| {
                    VaultError::new(
                        ErrorCode::NotFound,
                        format!("附件数据不存在：{attachment_id}"),
                    )
                })?
                .data
        } else {
            &self
                .binaries3
                .get(attachment_id)
                .ok_or_else(|| {
                    VaultError::new(
                        ErrorCode::NotFound,
                        format!("附件数据不存在：{attachment_id}"),
                    )
                })?
                .data
        };
        let total = data.len();
        let offset_usize = usize::try_from(offset).unwrap_or(usize::MAX);
        if offset_usize >= total {
            return Ok(Vec::new());
        }
        let end = offset_usize.saturating_add(max_len).min(total);
        Ok(data[offset_usize..end].to_vec())
    }

    /// 按目标 webDomain / Android 包名只读匹配候选条目，不读取密码或受保护字段。
    pub fn query_autofill_matches(
        &self,
        target_package: Option<&str>,
        target_web_domain: Option<&str>,
        target_web_scheme: Option<&str>,
    ) -> VaultResult<Vec<(VaultEntrySummary, u8)>> {
        self.assert_unlocked()?;
        let summaries = self.list_entries(false)?;
        let mut matches: Vec<(VaultEntrySummary, u8)> = Vec::new();
        for summary in summaries {
            let Some(entry) = self.entries.get(&summary.id) else {
                continue;
            };
            let primary_url = entry.field_str("URL").to_string();
            let mut extra_urls = Vec::new();
            for key in entry.fields.keys() {
                let lower = key.to_ascii_lowercase();
                let is_extra = lower == "kp2a_url"
                    || lower.starts_with("kp2a_url_")
                    || (lower.starts_with("url_")
                        && lower[4..].chars().all(|c| c.is_ascii_digit()))
                    || (lower.starts_with("additionalurl_")
                        && lower[14..].chars().all(|c| c.is_ascii_digit()))
                    || lower == "androidapp";
                if is_extra {
                    let val = entry.field_str(key).trim();
                    if !val.is_empty() {
                        extra_urls.push(val.to_string());
                    }
                }
            }
            let score = crate::psl::match_entry_score(
                &primary_url,
                &extra_urls,
                target_package,
                target_web_domain,
                target_web_scheme,
            );
            if score > 0 {
                matches.push((summary, score));
            }
        }
        matches.sort_by(|a, b| {
            b.1.cmp(&a.1)
                .then_with(|| a.0.title.cmp(&b.0.title))
                .then_with(|| a.0.id.cmp(&b.0.id))
        });
        Ok(matches)
    }

    pub fn export_history_attachment_refs(
        &self,
        entry_id: &str,
        index: usize,
    ) -> VaultResult<Vec<String>> {
        self.assert_unlocked()?;
        let entry = self.entries.get(entry_id).ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
        })?;
        let snap = entry.history.get(index).ok_or_else(|| {
            VaultError::new(
                ErrorCode::NotFound,
                format!("未找到历史版本 #{}", index + 1),
            )
        })?;
        Ok(snap.attachments.iter().map(|a| a.ref_id.clone()).collect())
    }

    pub fn export_current_attachment_refs(&self, entry_id: &str) -> VaultResult<Vec<String>> {
        self.assert_unlocked()?;
        let entry = self.entries.get(entry_id).ok_or_else(|| {
            VaultError::new(ErrorCode::NotFound, format!("未找到条目：{entry_id}"))
        })?;
        Ok(entry.attachments.iter().map(|a| a.ref_id.clone()).collect())
    }
}

fn main_field_key(code: &str) -> Option<&'static str> {
    match code {
        "T" => Some("Title"),
        "U" => Some("UserName"),
        "P" => Some("Password"),
        "A" => Some("URL"),
        "N" => Some("Notes"),
        _ => None,
    }
}
