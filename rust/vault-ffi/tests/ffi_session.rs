//! vault-ffi 集成测试：解锁、按需字段、附件分块、Autofill/Passkey 查询、并发锁定、沙盒路径与 64KB 流接口。

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};
use vault_core::{
    create_vault as core_create_vault, KdbxCipher, KdbxKdfType, KdbxVersion, VaultCreateOptions,
    VaultCredentials, VaultEntryInput,
};
use vault_ffi::{
    begin_external_unlock, create_vault_session, save_stream_max_chunk_bytes, FfiCreateOptions,
    FfiCredentials, FfiEntryQuery, FfiError, VaultSession,
};

static TEMP_SEQ: AtomicU64 = AtomicU64::new(0);

struct TempDir {
    path: PathBuf,
}

impl TempDir {
    fn new(label: &str) -> Self {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .expect("system time")
            .as_nanos();
        let seq = TEMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let path = std::env::temp_dir().join(format!(
            "zerovault-ffi-{label}-{}-{nanos}-{seq}",
            std::process::id()
        ));
        fs::create_dir_all(&path).expect("create temp dir");
        Self { path }
    }

    fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

fn fixture_root() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../vault-core/tests/fixtures/kdbx")
        .canonicalize()
        .expect("fixture root")
}

fn ffi_credentials(password: Option<&str>, key_file: Option<Vec<u8>>) -> FfiCredentials {
    FfiCredentials {
        password: password.map(str::to_string),
        key_file,
    }
}

fn fast_create_options(name: &str) -> FfiCreateOptions {
    FfiCreateOptions {
        name: Some(name.to_string()),
        description: Some("synthetic ffi test".to_string()),
        version: Some(vault_ffi::FfiKdbxVersion::Kdbx41),
        cipher: Some(vault_ffi::FfiCipher::Aes256Cbc),
        kdf: Some(vault_ffi::FfiKdfType::AesKdf),
        aes_rounds: Some(1_000),
        ..Default::default()
    }
}

fn unlocked_vault_with_attachment(temp: &TempDir) -> (String, Vec<u8>) {
    let mut vault = core_create_vault(
        &VaultCredentials::new(Some("ffi-test-password".to_string()), None),
        &VaultCreateOptions {
            name: Some("Synthetic FFI Attachment Vault".to_string()),
            description: Some("synthetic only".to_string()),
            version: Some(KdbxVersion::V4_1),
            cipher: Some(KdbxCipher::Aes256Cbc),
            kdf: Some(KdbxKdfType::AesKdf),
            aes_rounds: Some(1_000),
            ..Default::default()
        },
    )
    .expect("create core vault");
    let summary = vault
        .upsert_entry(&VaultEntryInput {
            title: "Attachment Synthetic Entry".to_string(),
            username: "attachment-user".to_string(),
            url: "https://attachment.synthetic.example.test".to_string(),
            password: Some("ATTACHMENT-SYNTHETIC-SECRET".to_string()),
            totp_uri: Some(
                "otpauth://totp/Synthetic:attach?secret=JBSWY3DPEHPK3PXP&issuer=Synthetic"
                    .to_string(),
            ),
            ..Default::default()
        })
        .expect("upsert entry");
    let payload: Vec<u8> = (0..150_000u32)
        .map(|i| (i.wrapping_mul(31) & 0xff) as u8)
        .collect();
    vault
        .add_attachment(&summary.id, "synthetic-large.bin", &payload)
        .expect("add attachment");
    let bytes = vault.serialize().expect("serialize");
    let relative = "zerovault/vaults/attachment.kdbx".to_string();
    let full = temp.path().join("zerovault").join("vaults");
    fs::create_dir_all(&full).expect("create vaults dir");
    fs::write(temp.path().join(&relative), &bytes).expect("write");
    (relative, payload)
}

#[test]
fn f01_fixture_session_supports_lazy_fields_totp_attachments_and_lock() {
    let temp = TempDir::new("f01");
    let fixtures = fixture_root();
    let kdbx = fs::read(fixtures.join("synthetic-f01-kdbx41-aes-argon2id-full.kdbx"))
        .expect("read F01 kdbx");
    let key_file =
        fs::read(fixtures.join("synthetic-f01-keyfile-v2.keyx")).expect("read F01 keyfile");
    let relative = "vaults/f01.kdbx";
    fs::create_dir_all(temp.path().join("vaults")).expect("create vaults");
    fs::write(temp.path().join(relative), kdbx).expect("write F01");

    let session = VaultSession::unlock_private(
        temp.path().to_string_lossy().to_string(),
        relative.to_string(),
        ffi_credentials(
            Some("SYNTHETIC-TEST-ONLY-F01-MASTER-PASSWORD"),
            Some(key_file),
        ),
        None,
    )
    .expect("unlock F01 via FFI");
    assert!(!session.is_locked());
    let timing = session.unlock_timing().expect("unlock timing diagnostics");
    assert_eq!(timing.file_bytes, 2437);
    assert!(!timing.kdf_cache_hit);
    assert!(timing.kdf_invocations >= 1);
    let info = session.vault_info().expect("vault info");
    assert_eq!(info.name, "SYNTHETIC F01 Full Feature Vault");
    assert_eq!(info.version, vault_ffi::FfiKdbxVersion::Kdbx41);
    assert_eq!(info.cipher, vault_ffi::FfiCipher::Aes256Cbc);
    assert_eq!(info.kdf, vault_ffi::FfiKdfType::Argon2Id);

    let groups = session.list_groups().expect("list groups");
    assert_eq!(groups.len(), 4);
    let entries = session.list_entries(false).expect("list entries");
    assert_eq!(entries.len(), 3);
    assert!(entries
        .iter()
        .all(|entry| !entry.title.contains("SYNTHETIC-TEST-ONLY")));
    let rich = entries
        .iter()
        .find(|entry| entry.title == "Rich Synthetic Entry")
        .expect("rich entry summary");
    assert!(rich.has_attachments && rich.has_totp && rich.has_password);

    let primary_id = entries
        .iter()
        .find(|entry| entry.title == "Primary Synthetic Entry")
        .expect("primary summary")
        .id
        .clone();
    assert_eq!(
        session
            .read_field(primary_id.clone(), "Password".to_string())
            .expect("read password field"),
        "SYNTHETIC-TEST-ONLY-F01-PRIMARY"
    );
    assert_eq!(
        session
            .read_field(primary_id.clone(), "RecoveryCode".to_string())
            .expect("read protected custom field"),
        "SYNTHETIC-RECOVERY-CODE-0001"
    );
    assert_eq!(
        session
            .read_field(rich.id.clone(), "RefToPrimary".to_string())
            .expect("read REF field"),
        "primary-user"
    );

    let totp = session
        .read_totp(rich.id.clone(), Some(1_767_225_600_000))
        .expect("read totp")
        .expect("rich entry has totp");
    assert_eq!(totp.code, "260025");
    assert_eq!(totp.period, 30);
    assert_eq!(totp.remaining_seconds, 30);

    let attachments = session
        .attachment_info(rich.id.clone())
        .expect("attachment info");
    assert_eq!(attachments.len(), 1);
    assert_eq!(attachments[0].name, "synthetic-note.txt");
    assert_eq!(attachments[0].size, 27);
    let chunk = session
        .read_attachment_chunk(rich.id.clone(), attachments[0].id.clone(), 0, 64 * 1024)
        .expect("attachment chunk");
    assert_eq!(chunk.data.len(), 27);
    assert_eq!(chunk.next_offset, None);
    assert_eq!(chunk.total_size, 27);
    assert!(session
        .read_attachment_chunk(rich.id.clone(), attachments[0].id.clone(), 0, 64 * 1024 + 1)
        .is_err());

    let web_matches = session
        .query_entries(FfiEntryQuery {
            target_web_domain: Some("primary.synthetic.example.test".to_string()),
            target_web_scheme: Some("https".to_string()),
            ..Default::default()
        })
        .expect("query web domain");
    assert_eq!(web_matches[0].summary.id, primary_id);
    assert!(web_matches[0].match_score >= 2);
    let package_matches = session
        .query_entries(FfiEntryQuery {
            target_package: Some("com.example.synthetic.app".to_string()),
            ..Default::default()
        })
        .expect("query package");
    assert_eq!(package_matches[0].summary.id, primary_id);
    assert!(package_matches[0].match_score >= 2);
    let text_matches = session
        .query_entries(FfiEntryQuery {
            text: Some("Steam".to_string()),
            include_recycled: false,
            ..Default::default()
        })
        .expect("query text");
    assert_eq!(text_matches.len(), 1);
    assert_eq!(text_matches[0].summary.title, "Steam Synthetic Entry");
    let recycled = session
        .list_entries(true)
        .expect("list entries incl recycled");
    assert_eq!(recycled.len(), 4);
    assert!(recycled.iter().any(|entry| entry.recycled));

    // 历史版本默认不揭示受保护自定义字段，避免明文进入 Kotlin/Compose 状态。
    let hidden_history = session
        .read_history(rich.id.clone(), 0, false)
        .expect("read hidden history");
    assert!(hidden_history.password.is_empty());
    assert!(hidden_history
        .custom_fields
        .iter()
        .filter(|field| field.protected)
        .all(|field| field.value.is_none()));
    assert!(hidden_history
        .custom_fields
        .iter()
        .filter(|field| !field.protected)
        .all(|field| field.value.is_some()));
    let revealed_history = session
        .read_history(rich.id.clone(), 0, true)
        .expect("read revealed history");
    assert!(!revealed_history.password.is_empty());
    assert!(revealed_history
        .custom_fields
        .iter()
        .any(|field| field.protected && field.value.is_some()));

    let cache = session
        .export_biometric_kdf_cache()
        .expect("export kdf cache")
        .expect("cache exists");
    assert_eq!(cache.key.len(), 32);
    assert_eq!(cache.kdf_fingerprint.len(), 64);

    session.lock();
    assert!(session.is_locked());
    session.lock();
    assert!(matches!(
        session.list_entries(false),
        Err(FfiError::Locked { .. })
    ));
    assert!(matches!(
        session.read_field(primary_id, "Password".to_string()),
        Err(FfiError::Locked { .. })
    ));
    assert!(matches!(
        session.query_entries(FfiEntryQuery::default()),
        Err(FfiError::Locked { .. })
    ));
    assert!(matches!(
        session.save_to_private(
            temp.path().to_string_lossy().to_string(),
            "vaults/locked.kdbx".to_string()
        ),
        Err(FfiError::Locked { .. })
    ));
}

#[test]
fn precomputed_kdf_cache_hits_zero_kdf_and_mismatch_falls_back() {
    let temp = TempDir::new("cache");
    let fixtures = fixture_root();
    let kdbx = fs::read(fixtures.join("synthetic-f01-kdbx41-aes-argon2id-full.kdbx"))
        .expect("read F01 kdbx");
    let key_file =
        fs::read(fixtures.join("synthetic-f01-keyfile-v2.keyx")).expect("read F01 keyfile");
    let relative = "vaults/f01.kdbx";
    fs::create_dir_all(temp.path().join("vaults")).expect("create vaults");
    fs::write(temp.path().join(relative), kdbx).expect("write F01");
    let root = temp.path().to_string_lossy().to_string();
    let creds = || {
        ffi_credentials(
            Some("SYNTHETIC-TEST-ONLY-F01-MASTER-PASSWORD"),
            Some(key_file.clone()),
        )
    };
    let base = VaultSession::unlock_private(root.clone(), relative.to_string(), creds(), None)
        .expect("base unlock");
    let cache = base
        .export_biometric_kdf_cache()
        .expect("export cache")
        .expect("cache");
    drop(base);

    let cached = VaultSession::unlock_private(
        root.clone(),
        relative.to_string(),
        creds(),
        Some(cache.clone()),
    )
    .expect("cached unlock");
    let timing = cached.unlock_timing().expect("cached timing");
    assert!(timing.kdf_cache_hit);
    assert_eq!(timing.kdf_invocations, 0);

    let mut wrong = cache;
    let mut chars: Vec<char> = wrong.kdf_fingerprint.chars().collect();
    let last = chars.last_mut().expect("fingerprint char");
    *last = if *last == '0' { '1' } else { '0' };
    wrong.kdf_fingerprint = chars.into_iter().collect();
    let fallback = VaultSession::unlock_private(root, relative.to_string(), creds(), Some(wrong))
        .expect("fallback unlock");
    let timing = fallback.unlock_timing().expect("fallback timing");
    assert!(!timing.kdf_cache_hit);
    assert!(timing.kdf_invocations >= 1);
}

#[test]
fn attachment_streaming_supports_multiple_64k_chunks() {
    let temp = TempDir::new("attach");
    let (relative, expected_payload) = unlocked_vault_with_attachment(&temp);
    let session = VaultSession::unlock_private(
        temp.path().to_string_lossy().to_string(),
        relative,
        ffi_credentials(Some("ffi-test-password"), None),
        None,
    )
    .expect("unlock attachment vault");
    let entry = session
        .list_entries(false)
        .expect("list")
        .into_iter()
        .next()
        .expect("one entry");
    assert_eq!(
        session
            .read_field(entry.id.clone(), "Password".to_string())
            .expect("password"),
        "ATTACHMENT-SYNTHETIC-SECRET"
    );
    let meta = session
        .attachment_info(entry.id.clone())
        .expect("attachment info")
        .into_iter()
        .next()
        .expect("one attachment");
    assert_eq!(meta.size, expected_payload.len() as u64);
    let mut offset = 0u64;
    let mut assembled = Vec::new();
    let mut chunk_sizes = Vec::new();
    loop {
        let chunk = session
            .read_attachment_chunk(entry.id.clone(), meta.id.clone(), offset, 64 * 1024)
            .expect("read chunk");
        assert_eq!(chunk.offset, offset);
        assert_eq!(chunk.total_size, expected_payload.len() as u64);
        if chunk.data.is_empty() {
            assert_eq!(chunk.next_offset, None);
            break;
        }
        chunk_sizes.push(chunk.data.len());
        assembled.extend_from_slice(&chunk.data);
        let Some(next) = chunk.next_offset else {
            break;
        };
        assert_eq!(next, offset + chunk.data.len() as u64);
        offset = next;
    }
    assert_eq!(assembled, expected_payload);
    assert_eq!(chunk_sizes, vec![65536, 65536, 18_928]);
}

#[test]
fn private_path_validation_blocks_traversal_and_writes_atomically() {
    let temp = TempDir::new("paths");
    let root = temp.path().to_string_lossy().to_string();
    let session = create_vault_session(
        ffi_credentials(Some("synthetic-path-password"), None),
        fast_create_options("Synthetic Path Vault"),
    )
    .expect("create session");
    for bad in [
        "../escape.kdbx",
        "vaults/../../escape.kdbx",
        ".",
        "",
        "vaults/",
    ] {
        let result = session.save_to_private(root.clone(), bad.to_string());
        assert!(
            matches!(result, Err(FfiError::PathEscape { .. })),
            "path {bad:?} must be rejected, got {result:?}"
        );
    }
    let absolute = temp.path().join("absolute.kdbx");
    assert!(matches!(
        session.save_to_private(root.clone(), absolute.to_string_lossy().to_string()),
        Err(FfiError::PathEscape { .. })
    ));
    assert!(!temp.path().join("escape.kdbx").exists());

    let relative = "zerovault/vaults/main.kdbx";
    let receipt = session
        .save_to_private(root.clone(), relative.to_string())
        .expect("atomic save");
    let bytes = fs::read(temp.path().join(relative)).expect("read saved");
    assert_eq!(receipt.bytes_written, bytes.len() as u64);
    assert_eq!(
        receipt.sha256,
        vault_core::util::to_hex(&vault_core::crypto::sha256(&bytes))
    );
    assert_eq!(&bytes[..4], &[0x03, 0xd9, 0xa2, 0x9a]);
    let parent_entries: Vec<_> = fs::read_dir(temp.path().join("zerovault").join("vaults"))
        .expect("read parent")
        .map(|entry| entry.expect("dir entry").file_name())
        .collect();
    assert_eq!(parent_entries.len(), 1);
    assert_eq!(parent_entries[0], "main.kdbx");

    let second = session
        .save_to_private(root.clone(), relative.to_string())
        .expect("atomic replace");
    assert_eq!(
        second.bytes_written,
        fs::metadata(temp.path().join(relative))
            .expect("metadata")
            .len()
    );
    let reopened = VaultSession::unlock_private(
        root.clone(),
        relative.to_string(),
        ffi_credentials(Some("synthetic-path-password"), None),
        None,
    )
    .expect("unlock saved");
    assert_eq!(
        reopened.vault_info().expect("info").name,
        "Synthetic Path Vault"
    );
    assert!(matches!(
        VaultSession::unlock_private(
            root,
            "../escape.kdbx".to_string(),
            ffi_credentials(Some("synthetic-path-password"), None),
            None
        ),
        Err(FfiError::PathEscape { .. })
    ));
}

#[test]
fn external_chunk_streams_unlock_and_save_round_trip() {
    let base = create_vault_session(
        ffi_credentials(Some("synthetic-stream-password"), None),
        fast_create_options("Synthetic Stream Vault"),
    )
    .expect("create session");
    assert_eq!(save_stream_max_chunk_bytes(), 64 * 1024);

    let save_stream = base.begin_external_save().expect("begin external save");
    let total = save_stream.total_size();
    let mut stored = Vec::new();
    while let Some(chunk) = save_stream.next_chunk().expect("next chunk") {
        assert!(chunk.len() <= 64 * 1024);
        stored.push(chunk);
    }
    let stored_bytes: Vec<u8> = stored.iter().flatten().copied().collect();
    assert!(!stored_bytes.is_empty());
    assert_eq!(stored_bytes.len() as u64, total);
    assert!(save_stream.next_chunk().expect("eof").is_none());

    let builder = begin_external_unlock(
        ffi_credentials(Some("synthetic-stream-password"), None),
        None,
    );
    assert!(matches!(
        builder.push_chunk(vec![0u8; 64 * 1024 + 1]),
        Err(FfiError::InvalidChunk { .. })
    ));
    for chunk in stored_bytes.chunks(7_919) {
        builder.push_chunk(chunk.to_vec()).expect("push chunk");
    }
    let session = builder.finish().expect("finish unlock");
    assert_eq!(
        session.vault_info().expect("info").name,
        "Synthetic Stream Vault"
    );
    assert!(matches!(
        builder.push_chunk(vec![1, 2, 3]),
        Err(FfiError::Closed { .. })
    ));
    assert!(matches!(builder.finish(), Err(FfiError::Closed { .. })));

    let aborted = begin_external_unlock(
        ffi_credentials(Some("synthetic-stream-password"), None),
        None,
    );
    for chunk in stored_bytes.chunks(64 * 1024) {
        aborted.push_chunk(chunk.to_vec()).expect("push");
    }
    aborted.abort();
    assert!(matches!(aborted.finish(), Err(FfiError::Closed { .. })));

    let oversized = begin_external_unlock(
        ffi_credentials(Some("synthetic-stream-password"), None),
        None,
    );
    let zeros = vec![0u8; 64 * 1024];
    let mut rejections = 0;
    for _ in 0..=1024 {
        match oversized.push_chunk(zeros.clone()) {
            Ok(()) => {}
            Err(FfiError::ResourceLimit { .. }) => {
                rejections += 1;
                break;
            }
            Err(other) => panic!("unexpected error: {other:?}"),
        }
    }
    assert_eq!(rejections, 1);
}

#[test]
fn concurrent_reads_and_lock_never_expose_unlocked_state_after_lock() {
    let temp = TempDir::new("concurrent");
    let fixtures = fixture_root();
    let kdbx = fs::read(fixtures.join("synthetic-f01-kdbx41-aes-argon2id-full.kdbx"))
        .expect("read F01 kdbx");
    let key_file =
        fs::read(fixtures.join("synthetic-f01-keyfile-v2.keyx")).expect("read F01 keyfile");
    let relative = "vaults/f01.kdbx";
    fs::create_dir_all(temp.path().join("vaults")).expect("create vaults");
    fs::write(temp.path().join(relative), kdbx).expect("write F01");
    let session = Arc::new(
        VaultSession::unlock_private(
            temp.path().to_string_lossy().to_string(),
            relative.to_string(),
            ffi_credentials(
                Some("SYNTHETIC-TEST-ONLY-F01-MASTER-PASSWORD"),
                Some(key_file),
            ),
            None,
        )
        .expect("unlock"),
    );
    let entry_id = session
        .list_entries(false)
        .expect("list")
        .into_iter()
        .next()
        .expect("entry")
        .id;
    let reader_session = Arc::clone(&session);
    let reader_entry = entry_id.clone();
    let reader = std::thread::spawn(move || {
        for _ in 0..100 {
            match reader_session.read_field(reader_entry.clone(), "Title".to_string()) {
                Ok(title) => assert!(!title.is_empty()),
                Err(FfiError::Locked { .. }) => {}
                Err(other) => panic!("unexpected error: {other:?}"),
            }
        }
    });
    std::thread::sleep(std::time::Duration::from_millis(1));
    session.lock();
    reader.join().expect("reader thread");
    assert!(session.is_locked());
    assert!(matches!(
        session.read_field(entry_id, "Password".to_string()),
        Err(FfiError::Locked { .. })
    ));
}
