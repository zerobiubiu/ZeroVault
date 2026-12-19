//! UniFFI 粗粒度本地 RPC DTO / 枚举定义。列表与查询只返回最小无密摘要。

use vault_core::{
    KdbxCipher, KdbxCompression, KdbxKdfType, KdbxVersion, PrecomputedTransformedKey, UnlockTiming,
    VaultCreateOptions, VaultCredentials, VaultEntrySummary, VaultGroup,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiKdbxVersion {
    Kdbx31,
    Kdbx40,
    Kdbx41,
}

impl FfiKdbxVersion {
    pub(crate) fn from_core(v: KdbxVersion) -> Self {
        match v {
            KdbxVersion::V3_1 => Self::Kdbx31,
            KdbxVersion::V4_0 => Self::Kdbx40,
            KdbxVersion::V4_1 => Self::Kdbx41,
        }
    }

    pub(crate) fn to_core(self) -> KdbxVersion {
        match self {
            Self::Kdbx31 => KdbxVersion::V3_1,
            Self::Kdbx40 => KdbxVersion::V4_0,
            Self::Kdbx41 => KdbxVersion::V4_1,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiCipher {
    Aes256Cbc,
    ChaCha20,
    TwofishCbc,
}

impl FfiCipher {
    pub(crate) fn from_core(v: KdbxCipher) -> Self {
        match v {
            KdbxCipher::Aes256Cbc => Self::Aes256Cbc,
            KdbxCipher::ChaCha20 => Self::ChaCha20,
            KdbxCipher::TwofishCbc => Self::TwofishCbc,
        }
    }

    pub(crate) fn to_core(self) -> KdbxCipher {
        match self {
            Self::Aes256Cbc => KdbxCipher::Aes256Cbc,
            Self::ChaCha20 => KdbxCipher::ChaCha20,
            Self::TwofishCbc => KdbxCipher::TwofishCbc,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiKdfType {
    AesKdf,
    Argon2d,
    Argon2Id,
}

impl FfiKdfType {
    pub(crate) fn from_core(v: KdbxKdfType) -> Self {
        match v {
            KdbxKdfType::AesKdf => Self::AesKdf,
            KdbxKdfType::Argon2d => Self::Argon2d,
            KdbxKdfType::Argon2id => Self::Argon2Id,
        }
    }

    pub(crate) fn to_core(self) -> KdbxKdfType {
        match self {
            Self::AesKdf => KdbxKdfType::AesKdf,
            Self::Argon2d => KdbxKdfType::Argon2d,
            Self::Argon2Id => KdbxKdfType::Argon2id,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiCompression {
    None,
    Gzip,
}

impl FfiCompression {
    pub(crate) fn from_core(v: KdbxCompression) -> Self {
        match v {
            KdbxCompression::None => Self::None,
            KdbxCompression::Gzip => Self::Gzip,
        }
    }
}

/// 凭据语义：password=None 表示无密码组件；Some("") 表示显式空密码组件。
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCredentials {
    pub password: Option<String>,
    pub key_file: Option<Vec<u8>>,
}

impl FfiCredentials {
    pub(crate) fn into_core(self, precomputed: Option<FfiPrecomputedKey>) -> VaultCredentials {
        let mut creds = VaultCredentials::new(self.password, self.key_file);
        if let Some(key) = precomputed {
            creds = creds.with_precomputed(key.into_core());
        }
        creds
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPrecomputedKey {
    pub kdf_fingerprint: String,
    pub key: Vec<u8>,
}

impl FfiPrecomputedKey {
    pub(crate) fn from_core(cache: PrecomputedTransformedKey) -> Self {
        Self {
            kdf_fingerprint: cache.kdf_fingerprint.clone(),
            key: cache.key.to_vec(),
        }
    }

    pub(crate) fn into_core(self) -> PrecomputedTransformedKey {
        PrecomputedTransformedKey::new(self.kdf_fingerprint, self.key)
    }
}

#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct FfiCreateOptions {
    pub name: Option<String>,
    pub description: Option<String>,
    pub version: Option<FfiKdbxVersion>,
    pub cipher: Option<FfiCipher>,
    pub kdf: Option<FfiKdfType>,
    pub kdf_iterations: Option<u64>,
    pub kdf_memory_kib: Option<u64>,
    pub kdf_parallelism: Option<u32>,
    pub aes_rounds: Option<u64>,
}

impl FfiCreateOptions {
    pub(crate) fn into_core(self) -> VaultCreateOptions {
        VaultCreateOptions {
            name: self.name,
            description: self.description,
            version: self.version.map(FfiKdbxVersion::to_core),
            cipher: self.cipher.map(FfiCipher::to_core),
            kdf: self.kdf.map(FfiKdfType::to_core),
            kdf_iterations: self.kdf_iterations,
            kdf_memory_kib: self.kdf_memory_kib,
            kdf_parallelism: self.kdf_parallelism,
            aes_rounds: self.aes_rounds,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiUnlockTiming {
    pub kdf_ms: u64,
    pub payload_ms: u64,
    pub xml_ms: u64,
    pub total_ms: u64,
    pub file_bytes: u64,
    pub kdf_summary: String,
    pub native_accelerated: bool,
    pub kdf_cache_hit: bool,
    pub kdf_invocations: u32,
}

impl FfiUnlockTiming {
    pub(crate) fn from_core(timing: &UnlockTiming) -> Self {
        Self {
            kdf_ms: timing.kdf_ms,
            payload_ms: timing.payload_ms,
            xml_ms: timing.xml_ms,
            total_ms: timing.total_ms,
            file_bytes: timing.file_bytes as u64,
            kdf_summary: timing.kdf_summary.clone(),
            native_accelerated: timing.native_accelerated,
            kdf_cache_hit: timing.kdf_cache_hit,
            kdf_invocations: timing.kdf_invocations,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiVaultInfo {
    pub name: String,
    pub description: String,
    pub version: FfiKdbxVersion,
    pub cipher: FfiCipher,
    pub kdf: FfiKdfType,
    pub compression: FfiCompression,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiGroup {
    pub id: String,
    pub name: String,
    pub notes: String,
    pub icon_id: i32,
    pub parent_id: Option<String>,
    pub path: String,
    pub is_recycle_bin: bool,
    pub entry_count: u32,
}

impl FfiGroup {
    pub(crate) fn from_core(group: VaultGroup) -> Self {
        Self {
            id: group.id,
            name: group.name,
            notes: group.notes,
            icon_id: group.icon_id,
            parent_id: group.parent_id,
            path: group.path,
            is_recycle_bin: group.is_recycle_bin,
            entry_count: group.entry_count as u32,
        }
    }
}

/// 最小无密摘要：绝不包含密码/受保护字段/附件字节。
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiEntrySummary {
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

impl FfiEntrySummary {
    pub(crate) fn from_core(summary: VaultEntrySummary) -> Self {
        Self {
            id: summary.id,
            group_id: summary.group_id,
            group_path: summary.group_path,
            title: summary.title,
            username: summary.username,
            url: summary.url,
            icon_id: summary.icon_id,
            tags: summary.tags,
            has_password: summary.has_password,
            has_totp: summary.has_totp,
            has_attachments: summary.has_attachments,
            expires: summary.expires,
            expiry_time: summary.expiry_time,
            is_expired: summary.is_expired,
            recycled: summary.recycled,
            created_at: summary.created_at,
            modified_at: summary.modified_at,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiEntryMatch {
    pub summary: FfiEntrySummary,
    pub match_score: u32,
}

impl FfiEntryMatch {
    pub(crate) fn from_core(summary: VaultEntrySummary, score: u8) -> Self {
        Self {
            summary: FfiEntrySummary::from_core(summary),
            match_score: score as u32,
        }
    }
}

/// 供 Autofill 与未来 CredentialProviderService（Passkey）共用的只读条目查询。
#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct FfiEntryQuery {
    pub text: Option<String>,
    pub target_package: Option<String>,
    pub target_web_domain: Option<String>,
    pub target_web_scheme: Option<String>,
    pub include_recycled: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiAttachmentMeta {
    pub id: String,
    pub name: String,
    pub size: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiAttachmentChunk {
    pub data: Vec<u8>,
    pub offset: u64,
    pub next_offset: Option<u64>,
    pub total_size: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTotpCode {
    pub code: String,
    pub period: u32,
    pub remaining_seconds: u32,
    pub issuer: Option<String>,
    pub account: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiWriteReceipt {
    pub bytes_written: u64,
    pub sha256: String,
}
