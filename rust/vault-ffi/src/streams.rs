//! 外部 SAF 64KB 分块流接口：解锁构建器与保存流对象，不跨 FFI 传整文件 Base64 或 fd。

use crate::errors::FfiError;
use crate::session::{VaultSession, MAX_CHUNK_BYTES, MAX_VAULT_FILE_BYTES};
use crate::types::{FfiCredentials, FfiPrecomputedKey};
use std::sync::{Arc, Mutex};
use vault_core::load_vault as core_load_vault;
use zeroize::Zeroize;

struct UnlockState {
    credentials: Option<FfiCredentials>,
    precomputed_key: Option<FfiPrecomputedKey>,
    bytes: Vec<u8>,
    finished: bool,
}

impl UnlockState {
    fn wipe(&mut self) {
        self.bytes.zeroize();
        self.bytes.clear();
        if let Some(mut credentials) = self.credentials.take() {
            if let Some(mut password) = credentials.password.take() {
                password.zeroize();
            }
            if let Some(mut key_file) = credentials.key_file.take() {
                key_file.zeroize();
            }
        }
        if let Some(mut key) = self.precomputed_key.take() {
            key.key.zeroize();
        }
        self.finished = true;
    }
}

impl Drop for UnlockState {
    fn drop(&mut self) {
        self.wipe();
    }
}

/// 外部文档（SAF content://）分块解锁构建器：push_chunk 单次 ≤64KB，总量 ≤64MiB。
#[derive(uniffi::Object)]
pub struct ExternalUnlockBuilder {
    state: Mutex<UnlockState>,
}

impl ExternalUnlockBuilder {
    pub(crate) fn new(
        credentials: FfiCredentials,
        precomputed_key: Option<FfiPrecomputedKey>,
    ) -> Self {
        Self {
            state: Mutex::new(UnlockState {
                credentials: Some(credentials),
                precomputed_key,
                bytes: Vec::new(),
                finished: false,
            }),
        }
    }
}

#[uniffi::export]
impl ExternalUnlockBuilder {
    /// 推送一个分块；单个分块不得超过 64KB，累计不得超过 64MiB。
    pub fn push_chunk(&self, chunk: Vec<u8>) -> Result<(), FfiError> {
        let mut chunk = chunk;
        let mut guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if guard.finished {
            chunk.zeroize();
            return Err(FfiError::Closed {
                detail: "外部解锁构建器已结束或已中止。".to_string(),
            });
        }
        if chunk.is_empty() {
            return Ok(());
        }
        if chunk.len() > MAX_CHUNK_BYTES {
            chunk.zeroize();
            return Err(FfiError::InvalidChunk {
                detail: format!(
                    "单次分块不得超过 {MAX_CHUNK_BYTES} 字节（实际 {}）。",
                    chunk.len()
                ),
            });
        }
        if guard.bytes.len().saturating_add(chunk.len()) > MAX_VAULT_FILE_BYTES as usize {
            chunk.zeroize();
            return Err(FfiError::ResourceLimit {
                detail: "外部 KDBX 文档超过 64 MiB 安全上限。".to_string(),
            });
        }
        guard.bytes.extend_from_slice(&chunk);
        chunk.zeroize();
        Ok(())
    }

    /// 完成外部文件拼接并解锁，返回不透明会话对象。重复调用返回 Closed。
    pub fn finish(&self) -> Result<Arc<VaultSession>, FfiError> {
        let (credentials, precomputed_key, bytes) = {
            let mut guard = self
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            if guard.finished {
                return Err(FfiError::Closed {
                    detail: "外部解锁构建器已结束或已中止。".to_string(),
                });
            }
            guard.finished = true;
            let credentials = guard.credentials.take().ok_or_else(|| FfiError::Closed {
                detail: "外部解锁凭据已失效。".to_string(),
            })?;
            let precomputed_key = guard.precomputed_key.take();
            let bytes = std::mem::take(&mut guard.bytes);
            (credentials, precomputed_key, bytes)
        };
        let mut bytes = bytes;
        let result = core_load_vault(&bytes, &credentials.into_core(precomputed_key));
        bytes.zeroize();
        let vault = result.map_err(FfiError::from)?;
        Ok(Arc::new(VaultSession::from_vault(vault)))
    }

    /// 中止流式接收并擦除已缓冲字节。
    pub fn abort(&self) {
        let mut guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.wipe();
    }
}

struct SaveState {
    data: Vec<u8>,
    offset: usize,
    finished: bool,
}

/// 外部文档分块保存流：每次 next_chunk() 最多返回 64KB。
#[derive(uniffi::Object)]
pub struct ExternalSaveStream {
    state: Mutex<SaveState>,
    total_size: u64,
}

impl ExternalSaveStream {
    pub(crate) fn new(data: Vec<u8>) -> Self {
        let total_size = data.len() as u64;
        Self {
            state: Mutex::new(SaveState {
                data,
                offset: 0,
                finished: false,
            }),
            total_size,
        }
    }
}

impl Drop for ExternalSaveStream {
    fn drop(&mut self) {
        let mut guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.data.zeroize();
        guard.data.clear();
    }
}

#[uniffi::export]
impl ExternalSaveStream {
    pub fn total_size(&self) -> u64 {
        self.total_size
    }

    /// 返回下一个 ≤64KB 分块；流结束后返回 None（可安全重复调用）。
    pub fn next_chunk(&self) -> Result<Option<Vec<u8>>, FfiError> {
        let mut guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if guard.finished || guard.offset >= guard.data.len() {
            guard.finished = true;
            guard.data.zeroize();
            guard.data.clear();
            return Ok(None);
        }
        let end = (guard.offset + MAX_CHUNK_BYTES).min(guard.data.len());
        let chunk = guard.data[guard.offset..end].to_vec();
        guard.offset = end;
        if guard.offset >= guard.data.len() {
            guard.finished = true;
            guard.data.zeroize();
            guard.data.clear();
        }
        Ok(Some(chunk))
    }

    /// 中止并擦除尚未读取的密文字节。
    pub fn abort(&self) {
        let mut guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.finished = true;
        guard.data.zeroize();
        guard.data.clear();
    }
}
