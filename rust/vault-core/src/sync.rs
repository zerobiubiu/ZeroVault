//! WebDAV 同步与冲突状态机：pull / push / conflict resolution，保证不静默覆盖冲突。

use crate::util::{format_iso_ms, now_ms};
use crate::webdav::{hash_bytes, is_strong_etag, StorageError, StorageErrorCode};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum SyncState {
    #[default]
    Unknown,
    Clean,
    Dirty,
    Conflict,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultSyncMeta {
    pub base_hash: Option<String>,
    pub base_etag: Option<String>,
    pub local_hash: Option<String>,
    pub last_synced_at: Option<String>,
    #[serde(default)]
    pub state: SyncState,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EtagProbe {
    Etag(String),
    Missing,
    Unsupported,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RemoteDownload {
    Unchanged {
        etag: Option<String>,
    },
    Missing,
    Downloaded {
        data: Vec<u8>,
        hash: String,
        etag: Option<String>,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PutPrecondition {
    None,
    CreateOnly,
    IfMatch(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RemotePutResult {
    pub etag: Option<String>,
    pub hash: String,
}

/// 传输抽象：Kotlin OkHttp 在阶段 2 实现此契约；Rust 侧保留纯状态机。
pub trait WebDavTransport {
    fn probe_etag(
        &mut self,
        url: &str,
        allow_insecure_http: bool,
    ) -> Result<EtagProbe, StorageError>;

    fn get_file(
        &mut self,
        url: &str,
        if_none_match: Option<&str>,
        allow_insecure_http: bool,
    ) -> Result<RemoteDownload, StorageError>;

    fn put_file(
        &mut self,
        url: &str,
        data: &[u8],
        precondition: PutPrecondition,
        allow_insecure_http: bool,
    ) -> Result<RemotePutResult, StorageError>;

    fn head_etag(
        &mut self,
        url: &str,
        allow_insecure_http: bool,
    ) -> Result<Option<String>, StorageError>;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PullOutcome {
    UpToDate {
        sync_meta: VaultSyncMeta,
    },
    FastForward {
        remote_bytes: Vec<u8>,
        sync_meta: VaultSyncMeta,
    },
    LocalAhead {
        sync_meta: VaultSyncMeta,
    },
    Conflict {
        remote_bytes: Vec<u8>,
        remote_hash: String,
        remote_etag: Option<String>,
        sync_meta: VaultSyncMeta,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PushOutcome {
    Pushed {
        sync_meta: VaultSyncMeta,
    },
    Conflict {
        sync_meta: VaultSyncMeta,
        remote_bytes: Vec<u8>,
        remote_hash: String,
        remote_etag: Option<String>,
    },
}

pub struct PullParams<'a> {
    pub url: &'a str,
    pub sync_meta: &'a VaultSyncMeta,
    pub local_bytes: Option<&'a [u8]>,
    pub local_hash_override: Option<&'a str>,
    pub allow_insecure_http: bool,
}

pub struct PushParams<'a> {
    pub url: &'a str,
    pub local_bytes: &'a [u8],
    pub sync_meta: &'a VaultSyncMeta,
    pub allow_insecure_http: bool,
    pub force_overwrite: bool,
}

pub fn pull_webdav_vault<T: WebDavTransport + ?Sized>(
    transport: &mut T,
    params: PullParams<'_>,
) -> Result<PullOutcome, StorageError> {
    let has_local_copy = params.local_bytes.is_some() || params.local_hash_override.is_some();
    let local_hash: Option<String> = params
        .local_hash_override
        .map(str::to_string)
        .or_else(|| params.local_bytes.map(hash_bytes))
        .or_else(|| params.sync_meta.local_hash.clone());
    let local_dirty = params.sync_meta.base_hash.is_some()
        && local_hash.is_some()
        && local_hash != params.sync_meta.base_hash;
    let now = format_iso_ms(now_ms());

    if params.sync_meta.base_etag.is_some() && has_local_copy {
        let probed = transport.probe_etag(params.url, params.allow_insecure_http)?;
        if probed == EtagProbe::Missing {
            return Err(StorageError::with_status(
                StorageErrorCode::NotFound,
                "远程 WebDAV 上的 KDBX 数据库文件不存在。",
                404,
            ));
        }
        if let EtagProbe::Etag(probe_etag) = probed {
            if Some(probe_etag.as_str()) == params.sync_meta.base_etag.as_deref() {
                if local_dirty {
                    let mut meta = params.sync_meta.clone();
                    meta.base_etag = Some(probe_etag);
                    meta.local_hash = local_hash;
                    meta.state = SyncState::Dirty;
                    return Ok(PullOutcome::LocalAhead { sync_meta: meta });
                }
                let mut meta = params.sync_meta.clone();
                meta.base_etag = Some(probe_etag);
                meta.local_hash = local_hash;
                meta.last_synced_at = Some(now);
                meta.state = SyncState::Clean;
                return Ok(PullOutcome::UpToDate { sync_meta: meta });
            }
        }
    }

    let download = transport.get_file(
        params.url,
        params.sync_meta.base_etag.as_deref(),
        params.allow_insecure_http,
    )?;
    match download {
        RemoteDownload::Missing => Err(StorageError::with_status(
            StorageErrorCode::NotFound,
            "远程 WebDAV 上的 KDBX 数据库文件不存在。",
            404,
        )),
        RemoteDownload::Unchanged { etag } => {
            if local_dirty {
                let mut meta = params.sync_meta.clone();
                meta.base_etag = etag;
                meta.local_hash = local_hash;
                meta.state = SyncState::Dirty;
                Ok(PullOutcome::LocalAhead { sync_meta: meta })
            } else {
                let mut meta = params.sync_meta.clone();
                meta.base_etag = etag;
                meta.local_hash = local_hash;
                meta.last_synced_at = Some(now);
                meta.state = SyncState::Clean;
                Ok(PullOutcome::UpToDate { sync_meta: meta })
            }
        }
        RemoteDownload::Downloaded { data, hash, etag } => {
            let remote_changed = params.sync_meta.base_hash.is_some()
                && Some(hash.as_str()) != params.sync_meta.base_hash.as_deref();
            if local_hash.as_deref() == Some(hash.as_str()) {
                let meta = VaultSyncMeta {
                    base_hash: Some(hash.clone()),
                    base_etag: etag,
                    local_hash: Some(hash),
                    last_synced_at: Some(now),
                    state: SyncState::Clean,
                };
                return Ok(PullOutcome::UpToDate { sync_meta: meta });
            }
            if !local_dirty || params.sync_meta.base_hash.is_none() {
                let meta = VaultSyncMeta {
                    base_hash: Some(hash.clone()),
                    base_etag: etag,
                    local_hash: Some(hash),
                    last_synced_at: Some(now),
                    state: SyncState::Clean,
                };
                return Ok(PullOutcome::FastForward {
                    remote_bytes: data,
                    sync_meta: meta,
                });
            }
            if !remote_changed {
                let mut meta = params.sync_meta.clone();
                meta.base_etag = etag;
                meta.local_hash = local_hash;
                meta.state = SyncState::Dirty;
                return Ok(PullOutcome::LocalAhead { sync_meta: meta });
            }
            let mut meta = params.sync_meta.clone();
            meta.local_hash = local_hash;
            meta.state = SyncState::Conflict;
            Ok(PullOutcome::Conflict {
                remote_bytes: data,
                remote_hash: hash,
                remote_etag: etag,
                sync_meta: meta,
            })
        }
    }
}

fn resolve_post_put_etag<T: WebDavTransport + ?Sized>(
    transport: &mut T,
    url: &str,
    put_etag: Option<String>,
    allow_insecure_http: bool,
) -> Result<Option<String>, StorageError> {
    if put_etag.is_some() {
        return Ok(put_etag);
    }
    transport.head_etag(url, allow_insecure_http)
}

pub fn push_webdav_vault<T: WebDavTransport + ?Sized>(
    transport: &mut T,
    params: PushParams<'_>,
) -> Result<PushOutcome, StorageError> {
    let local_hash = hash_bytes(params.local_bytes);
    let now = format_iso_ms(now_ms());

    if params.force_overwrite {
        let put_res = transport.put_file(
            params.url,
            params.local_bytes,
            PutPrecondition::None,
            params.allow_insecure_http,
        )?;
        let next_etag = resolve_post_put_etag(
            transport,
            params.url,
            put_res.etag,
            params.allow_insecure_http,
        )?;
        return Ok(PushOutcome::Pushed {
            sync_meta: VaultSyncMeta {
                base_hash: Some(put_res.hash.clone()),
                base_etag: next_etag,
                local_hash: Some(put_res.hash),
                last_synced_at: Some(now),
                state: SyncState::Clean,
            },
        });
    }

    if is_strong_etag(params.sync_meta.base_etag.as_deref()) {
        let precondition =
            PutPrecondition::IfMatch(params.sync_meta.base_etag.clone().expect("strong etag"));
        match transport.put_file(
            params.url,
            params.local_bytes,
            precondition,
            params.allow_insecure_http,
        ) {
            Ok(put_res) => {
                let next_etag = resolve_post_put_etag(
                    transport,
                    params.url,
                    put_res.etag,
                    params.allow_insecure_http,
                )?;
                return Ok(PushOutcome::Pushed {
                    sync_meta: VaultSyncMeta {
                        base_hash: Some(put_res.hash.clone()),
                        base_etag: next_etag,
                        local_hash: Some(put_res.hash),
                        last_synced_at: Some(now),
                        state: SyncState::Clean,
                    },
                });
            }
            Err(err) if err.code == StorageErrorCode::Conflict => {
                let latest = transport.get_file(params.url, None, params.allow_insecure_http)?;
                match latest {
                    RemoteDownload::Downloaded { data, hash, etag } => {
                        let mut meta = params.sync_meta.clone();
                        meta.local_hash = Some(local_hash);
                        meta.state = SyncState::Conflict;
                        return Ok(PushOutcome::Conflict {
                            sync_meta: meta,
                            remote_bytes: data,
                            remote_hash: hash,
                            remote_etag: etag,
                        });
                    }
                    _ => {
                        return Err(StorageError::with_status(
                            StorageErrorCode::NotFound,
                            "远端文件在冲突检查时已不存在或无法读取，本地修改已保存在离线缓存中，请稍后重试或重新导出。",
                            404,
                        ))
                    }
                }
            }
            Err(err) => return Err(err),
        }
    }

    let check = transport.get_file(params.url, None, params.allow_insecure_http)?;
    match check {
        RemoteDownload::Missing => {
            let put_res = transport.put_file(
                params.url,
                params.local_bytes,
                PutPrecondition::CreateOnly,
                params.allow_insecure_http,
            )?;
            let next_etag = resolve_post_put_etag(
                transport,
                params.url,
                put_res.etag,
                params.allow_insecure_http,
            )?;
            Ok(PushOutcome::Pushed {
                sync_meta: VaultSyncMeta {
                    base_hash: Some(put_res.hash.clone()),
                    base_etag: next_etag,
                    local_hash: Some(put_res.hash),
                    last_synced_at: Some(now),
                    state: SyncState::Clean,
                },
            })
        }
        RemoteDownload::Downloaded { data, hash, etag } => {
            if params.sync_meta.base_hash.is_some()
                && Some(hash.as_str()) != params.sync_meta.base_hash.as_deref()
            {
                let mut meta = params.sync_meta.clone();
                meta.local_hash = Some(local_hash);
                meta.state = SyncState::Conflict;
                return Ok(PushOutcome::Conflict {
                    sync_meta: meta,
                    remote_bytes: data,
                    remote_hash: hash,
                    remote_etag: etag,
                });
            }
            let precondition = if is_strong_etag(etag.as_deref()) {
                PutPrecondition::IfMatch(etag.clone().expect("strong etag"))
            } else {
                PutPrecondition::None
            };
            let put_res = transport.put_file(
                params.url,
                params.local_bytes,
                precondition,
                params.allow_insecure_http,
            )?;
            let next_etag = resolve_post_put_etag(
                transport,
                params.url,
                put_res.etag,
                params.allow_insecure_http,
            )?;
            Ok(PushOutcome::Pushed {
                sync_meta: VaultSyncMeta {
                    base_hash: Some(put_res.hash.clone()),
                    base_etag: next_etag,
                    local_hash: Some(put_res.hash),
                    last_synced_at: Some(now),
                    state: SyncState::Clean,
                },
            })
        }
        RemoteDownload::Unchanged { .. } => Err(StorageError::new(
            StorageErrorCode::InvalidState,
            "无法确认远程版本状态，已取消写入。",
        )),
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConflictResolution {
    MergeLocalAndRemote,
    KeepLocalOverwriteRemote,
    SaveLocalRecoveryThenUseRemote,
}

pub struct ResolveConflictParams<'a> {
    pub resolution: ConflictResolution,
    pub url: &'a str,
    pub local_bytes: &'a [u8],
    pub remote_bytes: &'a [u8],
    pub remote_hash: &'a str,
    pub remote_etag: Option<&'a str>,
    pub sync_meta: &'a VaultSyncMeta,
    pub allow_insecure_http: bool,
    /// MergeLocalAndRemote 时由调用方传入 Rust 核心合并后的 KDBX 字节。
    pub merged_bytes: Option<&'a [u8]>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResolveOutcome {
    pub active_bytes: Vec<u8>,
    pub sync_meta: VaultSyncMeta,
    /// SaveLocalRecoveryThenUseRemote 时返回给调用方落盘的本地恢复副本。
    pub recovery_copy: Option<Vec<u8>>,
}

pub fn resolve_webdav_conflict<T: WebDavTransport + ?Sized>(
    transport: &mut T,
    params: ResolveConflictParams<'_>,
) -> Result<ResolveOutcome, StorageError> {
    let now = format_iso_ms(now_ms());
    match params.resolution {
        ConflictResolution::MergeLocalAndRemote => {
            let merged = params.merged_bytes.ok_or_else(|| {
                StorageError::new(
                    StorageErrorCode::InvalidState,
                    "未提供条目级智能合并处理器。",
                )
            })?;
            let precondition = if is_strong_etag(params.remote_etag) {
                PutPrecondition::IfMatch(params.remote_etag.unwrap_or_default().to_string())
            } else {
                PutPrecondition::None
            };
            let put_res =
                transport.put_file(params.url, merged, precondition, params.allow_insecure_http)?;
            let next_etag = resolve_post_put_etag(
                transport,
                params.url,
                put_res.etag,
                params.allow_insecure_http,
            )?;
            Ok(ResolveOutcome {
                active_bytes: merged.to_vec(),
                sync_meta: VaultSyncMeta {
                    base_hash: Some(put_res.hash.clone()),
                    base_etag: next_etag,
                    local_hash: Some(put_res.hash),
                    last_synced_at: Some(now),
                    state: SyncState::Clean,
                },
                recovery_copy: None,
            })
        }
        ConflictResolution::KeepLocalOverwriteRemote => {
            let pushed = push_webdav_vault(
                transport,
                PushParams {
                    url: params.url,
                    local_bytes: params.local_bytes,
                    sync_meta: params.sync_meta,
                    allow_insecure_http: params.allow_insecure_http,
                    force_overwrite: true,
                },
            )?;
            match pushed {
                PushOutcome::Pushed { sync_meta } => Ok(ResolveOutcome {
                    active_bytes: params.local_bytes.to_vec(),
                    sync_meta,
                    recovery_copy: None,
                }),
                PushOutcome::Conflict { .. } => Err(StorageError::new(
                    StorageErrorCode::InvalidState,
                    "强制覆盖写入意外发生冲突。",
                )),
            }
        }
        ConflictResolution::SaveLocalRecoveryThenUseRemote => Ok(ResolveOutcome {
            active_bytes: params.remote_bytes.to_vec(),
            sync_meta: VaultSyncMeta {
                base_hash: Some(params.remote_hash.to_string()),
                base_etag: params.remote_etag.map(str::to_string),
                local_hash: Some(params.remote_hash.to_string()),
                last_synced_at: Some(now),
                state: SyncState::Clean,
            },
            recovery_copy: Some(params.local_bytes.to_vec()),
        }),
    }
}

// ---------------------------------------------------------------------------
// 条目级三向冲突差异（仅标题/数量，不含明文）
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConflictEntryDiff {
    pub local_added: Vec<String>,
    pub local_modified: Vec<String>,
    pub local_deleted: Vec<String>,
    pub remote_added: Vec<String>,
    pub remote_modified: Vec<String>,
    pub remote_deleted: Vec<String>,
    pub concurrent_modified: Vec<String>,
}

#[derive(Debug, Clone, Default)]
pub struct ConflictDiffContext {
    pub base_entry_index: BTreeMap<String, String>,
    pub local_deleted_ids: std::collections::HashSet<String>,
    pub remote_deleted_ids: std::collections::HashSet<String>,
}

fn conflict_fingerprint(entry: &crate::vault::VaultEntrySummary) -> String {
    serde_json::json!({
        "groupId": entry.group_id,
        "title": entry.title,
        "username": entry.username,
        "url": entry.url,
        "iconId": entry.icon_id,
        "tags": entry.tags,
        "hasPassword": entry.has_password,
        "hasTotp": entry.has_totp,
        "hasAttachments": entry.has_attachments,
        "expires": entry.expires,
        "expiryTime": entry.expiry_time,
        "recycled": entry.recycled,
        "modifiedAt": entry.modified_at,
    })
    .to_string()
}

pub fn build_base_entry_index(
    entries: &[crate::vault::VaultEntrySummary],
) -> BTreeMap<String, String> {
    entries
        .iter()
        .map(|e| (e.id.clone(), conflict_fingerprint(e)))
        .collect()
}

pub fn build_conflict_entry_diff(
    local_entries: &[crate::vault::VaultEntrySummary],
    remote_entries: &[crate::vault::VaultEntrySummary],
    context: Option<&ConflictDiffContext>,
) -> ConflictEntryDiff {
    let local_map: std::collections::HashMap<&str, &crate::vault::VaultEntrySummary> =
        local_entries.iter().map(|e| (e.id.as_str(), e)).collect();
    let remote_map: std::collections::HashMap<&str, &crate::vault::VaultEntrySummary> =
        remote_entries.iter().map(|e| (e.id.as_str(), e)).collect();
    let base_index = context.map(|c| &c.base_entry_index);
    let has_base = base_index.is_some_and(|b| !b.is_empty());
    let local_deleted = context.map(|c| &c.local_deleted_ids);
    let remote_deleted = context.map(|c| &c.remote_deleted_ids);

    let mut diff = ConflictEntryDiff::default();
    for entry in local_entries {
        let id = entry.id.as_str();
        let title = if entry.title.is_empty() {
            "未命名条目".to_string()
        } else {
            entry.title.clone()
        };
        match remote_map.get(id) {
            None => {
                let existed_in_base = has_base && base_index.and_then(|b| b.get(id)).is_some();
                if remote_deleted.is_some_and(|s| s.contains(id)) || existed_in_base {
                    diff.remote_deleted.push(title.clone());
                } else {
                    diff.local_added.push(title.clone());
                    if !has_base && remote_deleted.is_none() {
                        diff.remote_deleted.push(title);
                    }
                }
            }
            Some(remote) => {
                let local_fp = conflict_fingerprint(entry);
                let remote_fp = conflict_fingerprint(remote);
                if local_fp != remote_fp {
                    let base_fp = if has_base {
                        base_index.and_then(|b| b.get(id))
                    } else {
                        None
                    };
                    if let Some(base_fp) = base_fp {
                        let l_changed = &local_fp != base_fp;
                        let r_changed = &remote_fp != base_fp;
                        let remote_title = if remote.title.is_empty() {
                            "未命名条目".to_string()
                        } else {
                            remote.title.clone()
                        };
                        if l_changed && r_changed {
                            diff.local_modified.push(title.clone());
                            diff.remote_modified.push(remote_title.clone());
                            diff.concurrent_modified.push(title.clone());
                        } else if l_changed {
                            diff.local_modified.push(title.clone());
                        } else if r_changed {
                            diff.remote_modified.push(remote_title);
                        }
                    } else {
                        let remote_title = if remote.title.is_empty() {
                            "未命名条目".to_string()
                        } else {
                            remote.title.clone()
                        };
                        diff.local_modified.push(title.clone());
                        diff.remote_modified.push(remote_title);
                        diff.concurrent_modified.push(title.clone());
                    }
                }
            }
        }
    }
    for remote in remote_entries {
        let id = remote.id.as_str();
        if local_map.contains_key(id) {
            continue;
        }
        let title = if remote.title.is_empty() {
            "未命名条目".to_string()
        } else {
            remote.title.clone()
        };
        let existed_in_base = has_base && base_index.and_then(|b| b.get(id)).is_some();
        if local_deleted.is_some_and(|s| s.contains(id)) || existed_in_base {
            diff.local_deleted.push(title.clone());
        } else {
            diff.remote_added.push(title.clone());
            if !has_base && local_deleted.is_none() {
                diff.local_deleted.push(title);
            }
        }
    }
    diff
}
