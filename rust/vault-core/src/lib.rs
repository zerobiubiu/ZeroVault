//! ZeroVault 纯 Rust 核心库：KDBX 3.1/4.0/4.1、密码学、凭据语义与领域内核。

pub mod credentials;
pub mod crypto;
pub mod error;
pub mod generator;
pub mod header;
pub mod importers;
pub mod merge;
pub mod model;
pub mod psl;
pub mod sync;
pub mod totp;
pub mod types;
pub mod util;
pub mod vault;
pub mod webdav;
pub mod xml;

pub use credentials::{
    build_credentials_from_mode, derive_composite_key, generate_keyfile_v2,
    parse_keyfile_component, CredentialMode,
};
pub use crypto::compute_kdf_fingerprint;
pub use error::{ErrorCode, VaultError, VaultResult};
pub use generator::{
    can_disable_charset, evaluate_passphrase_strength, evaluate_password_strength,
    generate_passphrase, generate_password, generate_pin, passphrase_wordlist,
    PassphraseGeneratorOptions, PasswordGeneratorOptions, PasswordStrengthReport, StrengthLevel,
};
pub use importers::{
    parse_csv_rows, parse_external_import, ImportFormatHint, ImportParseResult, ImportSourceFormat,
    ImportedCustomField, ImportedEntryDraft,
};
pub use model::{UnlockTiming, Vault};
pub use psl::{
    extract_registrable_domain, is_ip_literal, match_entry_score, match_single_url_score,
    normalize_host, parse_entry_url, ParsedEntryUrl,
};
pub use sync::{
    build_base_entry_index, build_conflict_entry_diff, pull_webdav_vault, push_webdav_vault,
    resolve_webdav_conflict, ConflictDiffContext, ConflictEntryDiff, ConflictResolution, EtagProbe,
    PullOutcome, PullParams, PushOutcome, PushParams, PutPrecondition, RemoteDownload,
    RemotePutResult, ResolveConflictParams, ResolveOutcome, SyncState, VaultSyncMeta,
    WebDavTransport,
};
pub use totp::{
    compute_totp, decode_base32, decode_base64_flexible, decode_hex_flexible, encode_base32,
    extract_totp_from_fields, format_totp_uri, parse_google_migration_uri, parse_otp_auth_uri,
    parse_totp_input, ParseTotpInputOptions, ParsedTotpItem, TotpAlgorithm, TotpCodeResult,
    TotpConfig, TotpEncoder, TotpSecretEncoding, TotpSourceFormat,
};
pub use types::{
    InnerStreamCipher, KdbxCipher, KdbxCompression, KdbxKdfType, KdbxVersion, KdfParams,
    PrecomputedTransformedKey, VaultCredentials, VaultFormat,
};
pub use util::KDBX_LIMITS_MAX_FILE_BYTES;
pub use vault::{
    create_vault, load_vault, AutofillEntry, VaultAttachmentMeta, VaultCreateOptions,
    VaultCryptoSettings, VaultCryptoSettingsPatch, VaultCustomField, VaultDeletedObject,
    VaultEntryDetail, VaultEntryInput, VaultEntrySummary, VaultFieldPatch, VaultGroup,
    VaultGroupInput, VaultHistoryCustomField, VaultHistoryDetail, VaultHistorySnapshot,
    VaultMergeReport,
};
pub use webdav::{
    basic_auth_header, hash_bytes, is_strong_etag, normalize_webdav_url, parse_etag_header,
    parse_propfind_multistatus, parse_webdav_url, ParsedHttpUrl, StorageError, StorageErrorCode,
    WebDavDirectoryItem,
};
