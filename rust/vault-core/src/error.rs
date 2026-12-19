//! 统一结构化错误类型；保留旧引擎错误码以便 FFI 与测试按类别判断。

use std::fmt;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ErrorCode {
    InvalidFile,
    UnsupportedFormat,
    UnsupportedAlgorithm,
    InvalidKeyfile,
    InvalidCredentials,
    IntegrityFailure,
    ResourceLimit,
    Locked,
    NotFound,
    InvalidEdit,
}

impl ErrorCode {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::InvalidFile => "INVALID_FILE",
            Self::UnsupportedFormat => "UNSUPPORTED_FORMAT",
            Self::UnsupportedAlgorithm => "UNSUPPORTED_ALGORITHM",
            Self::InvalidKeyfile => "INVALID_KEYFILE",
            Self::InvalidCredentials => "INVALID_CREDENTIALS",
            Self::IntegrityFailure => "INTEGRITY_FAILURE",
            Self::ResourceLimit => "RESOURCE_LIMIT",
            Self::Locked => "LOCKED",
            Self::NotFound => "NOT_FOUND",
            Self::InvalidEdit => "INVALID_EDIT",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VaultError {
    pub code: ErrorCode,
    pub message: String,
}

impl VaultError {
    pub fn new(code: ErrorCode, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
        }
    }

    pub fn code_str(&self) -> &'static str {
        self.code.as_str()
    }
}

impl fmt::Display for VaultError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}: {}", self.code.as_str(), self.message)
    }
}

impl std::error::Error for VaultError {}

pub type VaultResult<T> = Result<T, VaultError>;
