//! 不透明 `VaultSession` 对象：粗粒度本地 RPC、互斥锁定、沙盒路径校验与原子写。

use crate::errors::{io_error, FfiError};
use crate::streams::{ExternalSaveStream, ExternalUnlockBuilder};
use crate::types::{
    FfiAttachmentChunk, FfiAttachmentMeta, FfiCreateOptions, FfiCredentials, FfiEntryMatch,
    FfiEntryQuery, FfiEntrySummary, FfiGroup, FfiPrecomputedKey, FfiTotpCode, FfiUnlockTiming,
    FfiVaultInfo, FfiWriteReceipt,
};
use std::collections::HashSet;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use vault_core::util::{now_ms, to_hex};
use vault_core::{
    create_vault as core_create_vault, crypto::sha256, load_vault as core_load_vault, Vault,
};

pub(crate) const MAX_CHUNK_BYTES: usize = 64 * 1024;
pub(crate) const MAX_VAULT_FILE_BYTES: u64 = 64 * 1024 * 1024;

fn locked_error() -> FfiError {
    FfiError::Locked {
        detail: "密码库已锁定，请重新解锁后再操作。".to_string(),
    }
}

fn validate_relative_path(relative_path: &str) -> Result<PathBuf, FfiError> {
    if relative_path.trim().is_empty() {
        return Err(FfiError::PathEscape {
            detail: "沙盒相对路径不能为空。".to_string(),
        });
    }
    if relative_path.ends_with('/') || relative_path.ends_with('\\') {
        return Err(FfiError::PathEscape {
            detail: "沙盒路径必须指向文件而不是目录。".to_string(),
        });
    }
    let path = Path::new(relative_path);
    if path.is_absolute() {
        return Err(FfiError::PathEscape {
            detail: "沙盒路径必须是相对路径。".to_string(),
        });
    }
    let mut clean = PathBuf::new();
    for component in path.components() {
        match component {
            Component::Normal(part) => clean.push(part),
            _ => {
                return Err(FfiError::PathEscape {
                    detail: "沙盒路径不得包含 ..、根目录或盘符前缀。".to_string(),
                })
            }
        }
    }
    if clean.as_os_str().is_empty() || clean.file_name().is_none() {
        return Err(FfiError::PathEscape {
            detail: "沙盒路径必须指向文件。".to_string(),
        });
    }
    Ok(clean)
}

fn canonical_root(app_root: &str) -> Result<PathBuf, FfiError> {
    let root = fs::canonicalize(app_root).map_err(|e| io_error("沙盒根目录不可访问", e))?;
    if !root.is_dir() {
        return Err(FfiError::PathEscape {
            detail: "沙盒根目录不是目录。".to_string(),
        });
    }
    Ok(root)
}

fn walk_private_path(
    app_root: &str,
    relative_path: &str,
    for_read: bool,
) -> Result<PathBuf, FfiError> {
    let root = canonical_root(app_root)?;
    let rel = validate_relative_path(relative_path)?;
    let components: Vec<Component<'_>> = rel.components().collect();
    let mut current = root.clone();
    for (index, component) in components.iter().enumerate() {
        let Component::Normal(part) = component else {
            return Err(FfiError::PathEscape {
                detail: "沙盒路径含非法组件。".to_string(),
            });
        };
        current.push(part);
        let is_last = index + 1 == components.len();
        match fs::symlink_metadata(&current) {
            Ok(meta) => {
                if meta.file_type().is_symlink() {
                    return Err(FfiError::PathEscape {
                        detail: "沙盒路径不得包含符号链接。".to_string(),
                    });
                }
                if is_last {
                    if for_read && !meta.is_file() {
                        return Err(FfiError::PathEscape {
                            detail: "沙盒路径不是普通文件。".to_string(),
                        });
                    }
                    if !for_read && meta.is_dir() {
                        return Err(FfiError::PathEscape {
                            detail: "沙盒目标路径不得是目录。".to_string(),
                        });
                    }
                } else if !meta.is_dir() {
                    return Err(FfiError::PathEscape {
                        detail: "沙盒路径的父级不是目录。".to_string(),
                    });
                }
            }
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => {
                if is_last && !for_read {
                    // 保存目标可以尚未创建，其父目录在下方再次校验。
                } else if !is_last && !for_read {
                    fs::create_dir(&current).map_err(|e| io_error("创建沙盒目录失败", e))?;
                } else {
                    return Err(io_error("沙盒路径不存在", err));
                }
            }
            Err(err) => return Err(io_error("检查沙盒路径失败", err)),
        }
    }
    let parent = current.parent().ok_or_else(|| FfiError::PathEscape {
        detail: "沙盒路径缺少父目录。".to_string(),
    })?;
    let parent_canonical =
        fs::canonicalize(parent).map_err(|e| io_error("沙盒父目录不可访问", e))?;
    if !parent_canonical.starts_with(&root) {
        return Err(FfiError::PathEscape {
            detail: "沙盒路径越界（符号链接或路径穿越）。".to_string(),
        });
    }
    Ok(
        parent_canonical.join(current.file_name().ok_or_else(|| FfiError::PathEscape {
            detail: "沙盒路径缺少文件名。".to_string(),
        })?),
    )
}

pub(crate) fn resolve_private_read_path(
    app_root: &str,
    relative_path: &str,
) -> Result<PathBuf, FfiError> {
    walk_private_path(app_root, relative_path, true)
}

pub(crate) fn resolve_private_save_target(
    app_root: &str,
    relative_path: &str,
) -> Result<PathBuf, FfiError> {
    walk_private_path(app_root, relative_path, false)
}

pub(crate) fn read_private_bytes(app_root: &str, relative_path: &str) -> Result<Vec<u8>, FfiError> {
    let path = resolve_private_read_path(app_root, relative_path)?;
    let metadata = fs::metadata(&path).map_err(|e| io_error("读取沙盒文件元数据失败", e))?;
    if metadata.len() > MAX_VAULT_FILE_BYTES {
        return Err(FfiError::ResourceLimit {
            detail: "KDBX 文件超过 64 MiB 安全上限。".to_string(),
        });
    }
    fs::read(&path).map_err(|e| io_error("读取沙盒文件失败", e))
}

static TEMP_COUNTER: AtomicU64 = AtomicU64::new(0);

pub(crate) fn atomic_write_private(
    app_root: &str,
    relative_path: &str,
    data: &[u8],
) -> Result<FfiWriteReceipt, FfiError> {
    if data.len() as u64 > MAX_VAULT_FILE_BYTES {
        return Err(FfiError::ResourceLimit {
            detail: "KDBX 文件超过 64 MiB 安全上限。".to_string(),
        });
    }
    let target = resolve_private_save_target(app_root, relative_path)?;
    let parent = target.parent().ok_or_else(|| FfiError::PathEscape {
        detail: "沙盒目标缺少父目录。".to_string(),
    })?;
    let mut attempts = 0u32;
    let (temp_path, mut temp_file) = loop {
        let name = format!(
            ".zv_tmp_{}_{}",
            std::process::id(),
            TEMP_COUNTER.fetch_add(1, Ordering::Relaxed)
        );
        let path = parent.join(name);
        match OpenOptions::new().write(true).create_new(true).open(&path) {
            Ok(file) => break (path, file),
            Err(err) if err.kind() == std::io::ErrorKind::AlreadyExists && attempts < 8 => {
                attempts += 1;
            }
            Err(err) => return Err(io_error("创建沙盒临时文件失败", err)),
        }
    };
    let write_result = (|| -> Result<(), FfiError> {
        temp_file
            .write_all(data)
            .map_err(|e| io_error("写入沙盒临时文件失败", e))?;
        temp_file
            .sync_all()
            .map_err(|e| io_error("同步沙盒临时文件失败", e))?;
        Ok(())
    })();
    drop(temp_file);
    if let Err(err) = write_result {
        let _ = fs::remove_file(&temp_path);
        return Err(err);
    }
    if let Err(err) = fs::rename(&temp_path, &target) {
        let _ = fs::remove_file(&temp_path);
        return Err(io_error("沙盒原子替换失败", err));
    }
    #[cfg(unix)]
    {
        if let Ok(dir) = fs::File::open(parent) {
            let _ = dir.sync_all();
        }
    }
    Ok(FfiWriteReceipt {
        bytes_written: data.len() as u64,
        sha256: to_hex(&sha256(data)),
    })
}

/// 不透明会话对象；所有操作在互斥状态下执行，lock() 后统一返回 Locked。
#[derive(uniffi::Object)]
pub struct VaultSession {
    state: Mutex<Option<Vault>>,
    diagnostics: Option<FfiUnlockTiming>,
}

impl VaultSession {
    pub(crate) fn from_vault(vault: Vault) -> Self {
        let diagnostics = vault.last_unlock_timing().map(FfiUnlockTiming::from_core);
        Self {
            state: Mutex::new(Some(vault)),
            diagnostics,
        }
    }

    pub(crate) fn with_vault<T>(
        &self,
        f: impl FnOnce(&Vault) -> Result<T, FfiError>,
    ) -> Result<T, FfiError> {
        let guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let Some(vault) = guard.as_ref() else {
            return Err(locked_error());
        };
        f(vault)
    }

    pub(crate) fn with_vault_mut<T>(
        &self,
        f: impl FnOnce(&mut Vault) -> Result<T, FfiError>,
    ) -> Result<T, FfiError> {
        let mut guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let Some(vault) = guard.as_mut() else {
            return Err(locked_error());
        };
        f(vault)
    }
}

#[uniffi::export]
impl VaultSession {
    #[uniffi::constructor]
    pub fn unlock_private(
        app_root: String,
        relative_path: String,
        credentials: FfiCredentials,
        precomputed_key: Option<FfiPrecomputedKey>,
    ) -> Result<Arc<Self>, FfiError> {
        let bytes = read_private_bytes(&app_root, &relative_path)?;
        let creds = credentials.into_core(precomputed_key);
        let vault = core_load_vault(&bytes, &creds).map_err(FfiError::from)?;
        Ok(Arc::new(Self::from_vault(vault)))
    }

    /// 立即擦除内存秘密与会话树并锁定；后续任何并发/延迟访问统一返回 Locked。
    pub fn lock(&self) {
        let mut guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if let Some(mut vault) = guard.take() {
            vault.lock();
            drop(vault);
        }
    }

    pub fn is_locked(&self) -> bool {
        let guard = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        guard.is_none() || guard.as_ref().is_some_and(|v| v.is_locked())
    }

    pub fn unlock_timing(&self) -> Option<FfiUnlockTiming> {
        self.diagnostics.clone()
    }

    pub fn vault_info(&self) -> Result<FfiVaultInfo, FfiError> {
        self.with_vault(|vault| {
            let format = vault.format();
            Ok(FfiVaultInfo {
                name: vault.name().to_string(),
                description: vault.description().to_string(),
                version: crate::types::FfiKdbxVersion::from_core(format.version),
                cipher: crate::types::FfiCipher::from_core(format.cipher),
                kdf: crate::types::FfiKdfType::from_core(format.kdf),
                compression: crate::types::FfiCompression::from_core(format.compression),
            })
        })
    }

    pub fn list_groups(&self) -> Result<Vec<FfiGroup>, FfiError> {
        self.with_vault(|vault| {
            let groups = vault.list_groups().map_err(FfiError::from)?;
            Ok(groups.into_iter().map(FfiGroup::from_core).collect())
        })
    }

    pub fn list_entries(&self, include_recycled: bool) -> Result<Vec<FfiEntrySummary>, FfiError> {
        self.with_vault(|vault| {
            let entries = vault
                .list_entries(include_recycled)
                .map_err(FfiError::from)?;
            Ok(entries
                .into_iter()
                .map(FfiEntrySummary::from_core)
                .collect())
        })
    }

    /// Autofill 与未来 CredentialProviderService（Passkey）共用的只读查询入口。
    pub fn query_entries(&self, query: FfiEntryQuery) -> Result<Vec<FfiEntryMatch>, FfiError> {
        self.with_vault(|vault| {
            let text = query
                .text
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string);
            let text_filter: Option<HashSet<String>> = match &text {
                Some(value) => {
                    let hits = vault.search_entries(value).map_err(FfiError::from)?;
                    Some(hits.into_iter().map(|s| s.id).collect())
                }
                None => None,
            };
            let has_target = query
                .target_package
                .as_deref()
                .is_some_and(|s| !s.trim().is_empty())
                || query
                    .target_web_domain
                    .as_deref()
                    .is_some_and(|s| !s.trim().is_empty());
            if has_target {
                let matches = vault
                    .query_autofill_matches(
                        query.target_package.as_deref(),
                        query.target_web_domain.as_deref(),
                        query.target_web_scheme.as_deref(),
                    )
                    .map_err(FfiError::from)?;
                let mut out = Vec::new();
                for (summary, score) in matches {
                    if let Some(filter) = &text_filter {
                        if !filter.contains(&summary.id) {
                            continue;
                        }
                    }
                    if !query.include_recycled && summary.recycled {
                        continue;
                    }
                    out.push(FfiEntryMatch::from_core(summary, score));
                }
                Ok(out)
            } else if let Some(value) = text {
                let hits = vault.search_entries(&value).map_err(FfiError::from)?;
                Ok(hits
                    .into_iter()
                    .filter(|s| query.include_recycled || !s.recycled)
                    .map(|s| FfiEntryMatch::from_core(s, 0))
                    .collect())
            } else {
                let entries = vault
                    .list_entries(query.include_recycled)
                    .map_err(FfiError::from)?;
                Ok(entries
                    .into_iter()
                    .map(|s| FfiEntryMatch::from_core(s, 0))
                    .collect())
            }
        })
    }

    /// 按需读取单个字段（调用方不得持久缓存返回值；受保护字段不进入列表 DTO）。
    pub fn read_field(&self, entry_id: String, field_key: String) -> Result<String, FfiError> {
        self.with_vault(|vault| {
            vault
                .read_field(&entry_id, &field_key)
                .map_err(FfiError::from)
        })
    }

    pub fn read_totp(
        &self,
        entry_id: String,
        timestamp_ms: Option<i64>,
    ) -> Result<Option<FfiTotpCode>, FfiError> {
        self.with_vault(|vault| {
            let at = timestamp_ms.unwrap_or_else(now_ms);
            match vault
                .compute_totp_for_entry(&entry_id, at)
                .map_err(FfiError::from)?
            {
                Some(result) => Ok(Some(FfiTotpCode {
                    code: result.code,
                    period: result.period,
                    remaining_seconds: result.remaining_seconds,
                    issuer: result.issuer,
                    account: result.account,
                })),
                None => Ok(None),
            }
        })
    }

    pub fn attachment_info(&self, entry_id: String) -> Result<Vec<FfiAttachmentMeta>, FfiError> {
        self.with_vault(|vault| {
            let detail = vault.get_entry(&entry_id).map_err(FfiError::from)?;
            Ok(detail
                .attachments
                .into_iter()
                .map(|att| FfiAttachmentMeta {
                    id: att.id,
                    name: att.name,
                    size: att.size as u64,
                })
                .collect())
        })
    }

    /// 附件分块读取：单次最多 64KB，不跨 FFI 暴露整文件字节。
    pub fn read_attachment_chunk(
        &self,
        entry_id: String,
        attachment_id: String,
        offset: u64,
        max_len: u32,
    ) -> Result<FfiAttachmentChunk, FfiError> {
        if max_len == 0 || max_len as usize > MAX_CHUNK_BYTES {
            return Err(FfiError::InvalidChunk {
                detail: format!("附件分块长度必须在 1..={MAX_CHUNK_BYTES} 字节之间。"),
            });
        }
        self.with_vault(|vault| {
            let total = vault
                .attachment_size_for(&entry_id, &attachment_id)
                .map_err(FfiError::from)? as u64;
            if offset >= total {
                return Ok(FfiAttachmentChunk {
                    data: Vec::new(),
                    offset,
                    next_offset: None,
                    total_size: total,
                });
            }
            let data = vault
                .read_attachment_range(&entry_id, &attachment_id, offset, max_len as usize)
                .map_err(FfiError::from)?;
            let next = offset.saturating_add(data.len() as u64);
            Ok(FfiAttachmentChunk {
                data,
                offset,
                next_offset: if next < total { Some(next) } else { None },
                total_size: total,
            })
        })
    }

    /// 私有沙盒文件原子写：路径 canonical 校验 + 同目录临时文件 + fsync + 原子 rename。
    pub fn save_to_private(
        &self,
        app_root: String,
        relative_path: String,
    ) -> Result<FfiWriteReceipt, FfiError> {
        self.with_vault_mut(|vault| {
            let bytes = vault.serialize().map_err(FfiError::from)?;
            atomic_write_private(&app_root, &relative_path, &bytes)
        })
    }

    /// 外部 SAF 保存：单次 next_chunk() 最多返回 64KB 字节。
    pub fn begin_external_save(&self) -> Result<Arc<ExternalSaveStream>, FfiError> {
        let bytes = self.with_vault_mut(|vault| vault.serialize().map_err(FfiError::from))?;
        Ok(Arc::new(ExternalSaveStream::new(bytes)))
    }

    pub fn export_biometric_kdf_cache(&self) -> Result<Option<FfiPrecomputedKey>, FfiError> {
        self.with_vault(|vault| {
            let cache = vault.export_biometric_kdf_cache().map_err(FfiError::from)?;
            Ok(cache.map(FfiPrecomputedKey::from_core))
        })
    }
}

/// 创建空白会话（后续通过 save_to_private / begin_external_save 落盘）。
#[uniffi::export]
pub fn create_vault_session(
    credentials: FfiCredentials,
    options: FfiCreateOptions,
) -> Result<Arc<VaultSession>, FfiError> {
    let creds = credentials.into_core(None);
    let core_options = options.into_core();
    let vault = core_create_vault(&creds, &core_options).map_err(FfiError::from)?;
    Ok(Arc::new(VaultSession::from_vault(vault)))
}

/// 外部 SAF 解锁：Kotlin 按 64KB 分块推送后调用 finish()。
#[uniffi::export]
pub fn begin_external_unlock(
    credentials: FfiCredentials,
    precomputed_key: Option<FfiPrecomputedKey>,
) -> Arc<ExternalUnlockBuilder> {
    Arc::new(ExternalUnlockBuilder::new(credentials, precomputed_key))
}

/// 供测试/调用方按需构造外部保存流（保留对 ExternalSaveStream 的公开类型导出检查）。
#[uniffi::export]
pub fn save_stream_max_chunk_bytes() -> u32 {
    MAX_CHUNK_BYTES as u32
}

/// 标准 PSL 域名匹配（直接复用 vault-core 的 `psl` crate 数据，Kotlin Autofill 不再维护手写公共后缀表）。
#[uniffi::export]
pub fn psl_match_entry_score(
    entry_url: String,
    additional_urls: Vec<String>,
    target_package: Option<String>,
    target_web_domain: Option<String>,
    target_web_scheme: Option<String>,
) -> u32 {
    vault_core::match_entry_score(
        &entry_url,
        &additional_urls,
        target_package.as_deref(),
        target_web_domain.as_deref(),
        target_web_scheme.as_deref(),
    ) as u32
}

/// 提取可注册主域（标准 PSL + 共享托管精确主机隔离），供 Kotlin 侧展示/校验使用。
#[uniffi::export]
pub fn psl_extract_registrable_domain(raw_host: Option<String>) -> Option<String> {
    vault_core::extract_registrable_domain(raw_host.as_deref())
}
