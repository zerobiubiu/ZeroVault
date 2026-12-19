//! 结构化 FFI 错误枚举：保留旧引擎错误语义，不依赖错误文案字符串判断类别。
//! 字段使用 `detail` 而非 `message`，避免 UniFFI 生成的 Kotlin 异常类与 Throwable.message 冲突。

use vault_core::error::{ErrorCode, VaultError};
use vault_core::webdav::StorageError;

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiError {
    #[error("INVALID_FILE: {detail}")]
    InvalidFile { detail: String },
    #[error("UNSUPPORTED_FORMAT: {detail}")]
    UnsupportedFormat { detail: String },
    #[error("UNSUPPORTED_ALGORITHM: {detail}")]
    UnsupportedAlgorithm { detail: String },
    #[error("INVALID_KEYFILE: {detail}")]
    InvalidKeyfile { detail: String },
    #[error("INVALID_CREDENTIALS: {detail}")]
    InvalidCredentials { detail: String },
    #[error("INTEGRITY_FAILURE: {detail}")]
    IntegrityFailure { detail: String },
    #[error("RESOURCE_LIMIT: {detail}")]
    ResourceLimit { detail: String },
    #[error("LOCKED: {detail}")]
    Locked { detail: String },
    #[error("NOT_FOUND: {detail}")]
    NotFound { detail: String },
    #[error("INVALID_EDIT: {detail}")]
    InvalidEdit { detail: String },
    #[error("IO_ERROR: {detail}")]
    IoError { detail: String },
    #[error("PATH_ESCAPE: {detail}")]
    PathEscape { detail: String },
    #[error("INVALID_CHUNK: {detail}")]
    InvalidChunk { detail: String },
    #[error("CLOSED: {detail}")]
    Closed { detail: String },
    #[error("STORAGE_ERROR({code}): {detail}")]
    StorageError {
        code: String,
        detail: String,
        status: Option<u16>,
    },
}

impl FfiError {
    pub(crate) fn from_storage(err: StorageError) -> Self {
        Self::StorageError {
            code: err.code.as_str().to_string(),
            detail: err.message,
            status: err.http_status,
        }
    }
}

impl From<VaultError> for FfiError {
    fn from(err: VaultError) -> Self {
        let detail = err.message;
        match err.code {
            ErrorCode::InvalidFile => Self::InvalidFile { detail },
            ErrorCode::UnsupportedFormat => Self::UnsupportedFormat { detail },
            ErrorCode::UnsupportedAlgorithm => Self::UnsupportedAlgorithm { detail },
            ErrorCode::InvalidKeyfile => Self::InvalidKeyfile { detail },
            ErrorCode::InvalidCredentials => Self::InvalidCredentials { detail },
            ErrorCode::IntegrityFailure => Self::IntegrityFailure { detail },
            ErrorCode::ResourceLimit => Self::ResourceLimit { detail },
            ErrorCode::Locked => Self::Locked { detail },
            ErrorCode::NotFound => Self::NotFound { detail },
            ErrorCode::InvalidEdit => Self::InvalidEdit { detail },
        }
    }
}

pub(crate) fn io_error(context: &str, err: std::io::Error) -> FfiError {
    FfiError::IoError {
        detail: format!("{context}：{err}"),
    }
}
