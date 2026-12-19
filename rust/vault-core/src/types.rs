//! 核心枚举、格式参数、凭据与 KDF 参数定义。

use crate::error::{ErrorCode, VaultError, VaultResult};
use serde::{Deserialize, Serialize};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum KdbxVersion {
    #[serde(rename = "3.1")]
    V3_1,
    #[serde(rename = "4.0")]
    V4_0,
    #[serde(rename = "4.1")]
    V4_1,
}

impl KdbxVersion {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::V3_1 => "3.1",
            Self::V4_0 => "4.0",
            Self::V4_1 => "4.1",
        }
    }

    pub const fn major_minor(self) -> (u16, u16) {
        match self {
            Self::V3_1 => (3, 1),
            Self::V4_0 => (4, 0),
            Self::V4_1 => (4, 1),
        }
    }

    pub const fn is_kdbx4(self) -> bool {
        !matches!(self, Self::V3_1)
    }

    pub fn from_major_minor(major: u16, minor: u16) -> VaultResult<Self> {
        match (major, minor) {
            (3, 1) => Ok(Self::V3_1),
            (4, 0) => Ok(Self::V4_0),
            (4, 1) => Ok(Self::V4_1),
            _ => Err(VaultError::new(
                ErrorCode::UnsupportedFormat,
                format!("不支持的 KDBX 版本：{major}.{minor}"),
            )),
        }
    }

    pub fn parse(value: &str) -> VaultResult<Self> {
        match value {
            "3.1" => Ok(Self::V3_1),
            "4.0" => Ok(Self::V4_0),
            "4.1" => Ok(Self::V4_1),
            _ => Err(VaultError::new(
                ErrorCode::UnsupportedFormat,
                format!("不支持的 KDBX 版本：{value}"),
            )),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum KdbxCipher {
    #[serde(rename = "aes256-cbc")]
    Aes256Cbc,
    #[serde(rename = "chacha20")]
    ChaCha20,
    #[serde(rename = "twofish-cbc")]
    TwofishCbc,
}

impl KdbxCipher {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Aes256Cbc => "aes256-cbc",
            Self::ChaCha20 => "chacha20",
            Self::TwofishCbc => "twofish-cbc",
        }
    }

    pub const fn iv_len(self) -> usize {
        match self {
            Self::ChaCha20 => 12,
            Self::Aes256Cbc | Self::TwofishCbc => 16,
        }
    }

    pub fn parse(value: &str) -> VaultResult<Self> {
        match value {
            "aes256-cbc" => Ok(Self::Aes256Cbc),
            "chacha20" => Ok(Self::ChaCha20),
            "twofish-cbc" => Ok(Self::TwofishCbc),
            _ => Err(VaultError::new(
                ErrorCode::UnsupportedAlgorithm,
                format!("不支持的加密算法：{value}"),
            )),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum KdbxKdfType {
    #[serde(rename = "aes-kdf")]
    AesKdf,
    #[serde(rename = "argon2d")]
    Argon2d,
    #[serde(rename = "argon2id")]
    Argon2id,
}

impl KdbxKdfType {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::AesKdf => "aes-kdf",
            Self::Argon2d => "argon2d",
            Self::Argon2id => "argon2id",
        }
    }

    pub fn parse(value: &str) -> VaultResult<Self> {
        match value {
            "aes-kdf" => Ok(Self::AesKdf),
            "argon2d" => Ok(Self::Argon2d),
            "argon2id" => Ok(Self::Argon2id),
            _ => Err(VaultError::new(
                ErrorCode::UnsupportedAlgorithm,
                format!("不支持的 KDF 类型：{value}"),
            )),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum KdbxCompression {
    #[serde(rename = "none")]
    None,
    #[serde(rename = "gzip")]
    Gzip,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum InnerStreamCipher {
    #[serde(rename = "none")]
    None,
    #[serde(rename = "salsa20")]
    Salsa20,
    #[serde(rename = "chacha20")]
    ChaCha20,
}

impl InnerStreamCipher {
    pub fn from_id(id: u32) -> VaultResult<Self> {
        match id {
            0 => Ok(Self::None),
            2 => Ok(Self::Salsa20),
            3 => Ok(Self::ChaCha20),
            other => Err(VaultError::new(
                ErrorCode::UnsupportedAlgorithm,
                format!("不支持的内层随机流算法 ID：{other}"),
            )),
        }
    }

    pub const fn id(self) -> u32 {
        match self {
            Self::None => 0,
            Self::Salsa20 => 2,
            Self::ChaCha20 => 3,
        }
    }
}

#[derive(Debug, Clone)]
pub struct KdfParams {
    pub kind: KdbxKdfType,
    pub salt: Zeroizing<Vec<u8>>,
    pub rounds: Option<u64>,
    pub iterations: Option<u64>,
    pub memory_bytes: Option<u64>,
    pub parallelism: Option<u32>,
    pub version: Option<u32>,
}

impl KdfParams {
    pub fn salt_slice(&self) -> &[u8] {
        &self.salt
    }

    pub fn fingerprint(&self) -> String {
        crate::crypto::compute_kdf_fingerprint(
            self.kind.as_str(),
            self.rounds,
            self.iterations,
            self.memory_bytes,
            self.parallelism,
            self.version,
            &self.salt,
        )
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct VaultFormat {
    pub version: KdbxVersion,
    pub cipher: KdbxCipher,
    pub kdf: KdbxKdfType,
    pub compression: KdbxCompression,
}

/// 仅用于 0ms 生物识别 KDF 缓存的派生键；指纹完全匹配且键长为 32 字节才生效。
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct PrecomputedTransformedKey {
    #[zeroize(skip)]
    pub kdf_fingerprint: String,
    pub key: Zeroizing<Vec<u8>>,
}

impl PrecomputedTransformedKey {
    pub fn new(kdf_fingerprint: String, key: Vec<u8>) -> Self {
        Self {
            kdf_fingerprint,
            key: Zeroizing::new(key),
        }
    }
}

/// 凭据语义：None 表示无密码组件，Some("") 表示显式空密码组件。
#[derive(Clone)]
pub struct VaultCredentials {
    pub password: Option<Zeroizing<String>>,
    pub key_file: Option<Zeroizing<Vec<u8>>>,
    pub precomputed_transformed_key: Option<PrecomputedTransformedKey>,
    /// 仅供已解锁会话用内存中的复合密钥重载密文，不接受外部口令输入。
    pub(crate) composite_override: Option<Zeroizing<Vec<u8>>>,
}

impl VaultCredentials {
    pub fn new(password: Option<String>, key_file: Option<Vec<u8>>) -> Self {
        Self {
            password: password.map(Zeroizing::new),
            key_file: key_file.map(Zeroizing::new),
            precomputed_transformed_key: None,
            composite_override: None,
        }
    }

    pub(crate) fn from_composite_key(key: Vec<u8>) -> Self {
        Self {
            password: None,
            key_file: None,
            precomputed_transformed_key: None,
            composite_override: Some(Zeroizing::new(key)),
        }
    }

    pub fn password(password: impl Into<String>) -> Self {
        Self::new(Some(password.into()), None)
    }

    pub fn empty_password() -> Self {
        Self::new(Some(String::new()), None)
    }

    pub fn keyfile_only(key_file: Vec<u8>) -> Self {
        Self::new(None, Some(key_file))
    }

    pub fn password_and_keyfile(password: impl Into<String>, key_file: Vec<u8>) -> Self {
        Self::new(Some(password.into()), Some(key_file))
    }

    pub fn with_precomputed(mut self, key: PrecomputedTransformedKey) -> Self {
        self.precomputed_transformed_key = Some(key);
        self
    }

    pub fn password_str(&self) -> Option<&str> {
        self.password.as_deref().map(|s| s.as_str())
    }

    pub fn key_file_bytes(&self) -> Option<&[u8]> {
        self.key_file.as_deref().map(|v| v.as_slice())
    }
}

impl std::fmt::Debug for VaultCredentials {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("VaultCredentials")
            .field("has_password", &self.password.is_some())
            .field("has_key_file", &self.key_file.is_some())
            .field(
                "precomputed_transformed_key",
                &self.precomputed_transformed_key.is_some(),
            )
            .finish()
    }
}

impl Drop for VaultCredentials {
    fn drop(&mut self) {
        if let Some(p) = &mut self.password {
            p.zeroize();
        }
        if let Some(k) = &mut self.key_file {
            k.zeroize();
        }
        if let Some(k) = &mut self.composite_override {
            k.zeroize();
        }
    }
}

impl ZeroizeOnDrop for VaultCredentials {}
