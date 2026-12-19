//! WebDAV 同步状态机分步 DTO 桥接：
//! Kotlin OkHttp 只负责执行 `FfiSyncHttpRequest` 并回传 `FfiSyncHttpResponse`；
//! pull/push/conflict-resolve 的 ETag/条件写/冲突判定全部在 vault-core 的 Rust 状态机执行。

use crate::errors::FfiError;
use std::sync::{Arc, Mutex};
use vault_core::sync::{
    pull_webdav_vault, push_webdav_vault, resolve_webdav_conflict, ConflictResolution, EtagProbe,
    PullOutcome, PullParams, PushOutcome, PushParams, PutPrecondition, RemoteDownload,
    RemotePutResult, ResolveConflictParams, ResolveOutcome, SyncState, VaultSyncMeta,
    WebDavTransport,
};
use vault_core::webdav::{
    hash_bytes, normalize_webdav_url, parse_etag_header, StorageError, StorageErrorCode,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiSyncState {
    Unknown,
    Clean,
    Dirty,
    Conflict,
}

impl FfiSyncState {
    fn from_core(state: SyncState) -> Self {
        match state {
            SyncState::Unknown => Self::Unknown,
            SyncState::Clean => Self::Clean,
            SyncState::Dirty => Self::Dirty,
            SyncState::Conflict => Self::Conflict,
        }
    }

    fn into_core(self) -> SyncState {
        match self {
            Self::Unknown => SyncState::Unknown,
            Self::Clean => SyncState::Clean,
            Self::Dirty => SyncState::Dirty,
            Self::Conflict => SyncState::Conflict,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSyncMeta {
    pub base_hash: Option<String>,
    pub base_etag: Option<String>,
    pub local_hash: Option<String>,
    pub last_synced_at: Option<String>,
    pub state: FfiSyncState,
}

impl FfiSyncMeta {
    fn from_core(meta: &VaultSyncMeta) -> Self {
        Self {
            base_hash: meta.base_hash.clone(),
            base_etag: meta.base_etag.clone(),
            local_hash: meta.local_hash.clone(),
            last_synced_at: meta.last_synced_at.clone(),
            state: FfiSyncState::from_core(meta.state),
        }
    }

    fn into_core(self) -> VaultSyncMeta {
        VaultSyncMeta {
            base_hash: self.base_hash,
            base_etag: self.base_etag,
            local_hash: self.local_hash,
            last_synced_at: self.last_synced_at,
            state: self.state.into_core(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiConflictResolution {
    MergeLocalAndRemote,
    KeepLocalOverwriteRemote,
    SaveLocalRecoveryThenUseRemote,
}

impl FfiConflictResolution {
    fn into_core(self) -> ConflictResolution {
        match self {
            Self::MergeLocalAndRemote => ConflictResolution::MergeLocalAndRemote,
            Self::KeepLocalOverwriteRemote => ConflictResolution::KeepLocalOverwriteRemote,
            Self::SaveLocalRecoveryThenUseRemote => {
                ConflictResolution::SaveLocalRecoveryThenUseRemote
            }
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiSyncRequestKind {
    ProbeEtag,
    GetFile,
    PutFile,
    HeadEtag,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiSyncBodySource {
    None,
    Local,
    Merged,
}

/// 供 Kotlin OkHttp 执行的一步 HTTP 请求（不含秘密；认证头由上层 WebDAV 配置/传输负责）。
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSyncHttpRequest {
    pub kind: FfiSyncRequestKind,
    pub url: String,
    pub allow_insecure_http: bool,
    pub if_none_match: Option<String>,
    pub if_match: Option<String>,
    pub create_only: bool,
    pub body_source: FfiSyncBodySource,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSyncHttpResponse {
    pub status: u16,
    pub etag: Option<String>,
    pub body: Option<Vec<u8>>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiPullOutcomeKind {
    UpToDate,
    FastForward,
    LocalAhead,
    Conflict,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPullOutcome {
    pub kind: FfiPullOutcomeKind,
    pub sync_meta: FfiSyncMeta,
    pub remote_bytes: Option<Vec<u8>>,
    pub remote_hash: Option<String>,
    pub remote_etag: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPushOutcome {
    pub conflict: bool,
    pub sync_meta: FfiSyncMeta,
    pub remote_bytes: Option<Vec<u8>>,
    pub remote_hash: Option<String>,
    pub remote_etag: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiResolveOutcome {
    pub active_bytes: Vec<u8>,
    pub sync_meta: FfiSyncMeta,
    pub recovery_copy: Option<Vec<u8>>,
}

enum SyncOperation {
    Pull {
        url: String,
        sync_meta: VaultSyncMeta,
        local_bytes: Option<Vec<u8>>,
        local_hash_override: Option<String>,
        allow_insecure_http: bool,
    },
    Push {
        url: String,
        local_bytes: Vec<u8>,
        sync_meta: VaultSyncMeta,
        allow_insecure_http: bool,
        force_overwrite: bool,
    },
    Resolve {
        resolution: ConflictResolution,
        url: String,
        local_bytes: Vec<u8>,
        remote_bytes: Vec<u8>,
        remote_hash: String,
        remote_etag: Option<String>,
        sync_meta: VaultSyncMeta,
        allow_insecure_http: bool,
        merged_bytes: Option<Vec<u8>>,
    },
}

enum SyncDone {
    Pull(FfiPullOutcome),
    Push(FfiPushOutcome),
    Resolve(FfiResolveOutcome),
}

struct SyncSessionState {
    operation: SyncOperation,
    responses: Vec<FfiSyncHttpResponse>,
    pending: Option<FfiSyncHttpRequest>,
    done: Option<SyncDone>,
}

/// 分步同步会话：每次 `next_request()` 返回一个需要 Kotlin 执行的 HTTP 请求或 None（完成），
/// `submit_response()` 回传对应响应后继续推进；所有决策复用 vault-core 的真实同步状态机。
#[derive(uniffi::Object)]
pub struct FfiSyncSession {
    state: Mutex<SyncSessionState>,
}

const PENDING_SENTINEL: &str = "__zv_ffi_sync_pending__";

struct ReplayTransport<'a> {
    responses: &'a [FfiSyncHttpResponse],
    cursor: usize,
    pending: Option<FfiSyncHttpRequest>,
    merged_bytes: Option<&'a [u8]>,
}

impl<'a> ReplayTransport<'a> {
    fn take_response(&mut self) -> Option<FfiSyncHttpResponse> {
        if self.cursor < self.responses.len() {
            let resp = self.responses[self.cursor].clone();
            self.cursor += 1;
            Some(resp)
        } else {
            None
        }
    }

    fn pending_error(&mut self, request: FfiSyncHttpRequest) -> StorageError {
        self.pending = Some(request);
        StorageError::new(StorageErrorCode::InvalidState, PENDING_SENTINEL)
    }

    fn body_source(&self, data: &[u8]) -> FfiSyncBodySource {
        if self.merged_bytes.is_some_and(|merged| merged == data) {
            FfiSyncBodySource::Merged
        } else {
            FfiSyncBodySource::Local
        }
    }
}

fn http_error(status: u16, context: &str) -> StorageError {
    let code = match status {
        401 | 403 => StorageErrorCode::AuthFailed,
        409 | 412 => StorageErrorCode::Conflict,
        301 | 302 | 303 | 307 | 308 => StorageErrorCode::RedirectBlocked,
        404 => StorageErrorCode::NotFound,
        _ => StorageErrorCode::HttpError,
    };
    StorageError::with_status(code, format!("{context}（HTTP {status}）"), status)
}

fn assert_ok(status: u16, context: &str) -> Result<(), StorageError> {
    if (200..300).contains(&status) {
        Ok(())
    } else {
        Err(http_error(status, context))
    }
}

impl WebDavTransport for ReplayTransport<'_> {
    fn probe_etag(
        &mut self,
        url: &str,
        allow_insecure_http: bool,
    ) -> Result<EtagProbe, StorageError> {
        if let Some(resp) = self.take_response() {
            if resp.status == 404 {
                return Ok(EtagProbe::Missing);
            }
            if resp.status == 405 || resp.status == 501 {
                return Ok(EtagProbe::Unsupported);
            }
            assert_ok(resp.status, "WebDAV ETag 探测失败")?;
            return Ok(match parse_etag_header(resp.etag.as_deref()) {
                Some(etag) => EtagProbe::Etag(etag),
                None => EtagProbe::Unsupported,
            });
        }
        Err(self.pending_error(FfiSyncHttpRequest {
            kind: FfiSyncRequestKind::ProbeEtag,
            url: url.to_string(),
            allow_insecure_http,
            if_none_match: None,
            if_match: None,
            create_only: false,
            body_source: FfiSyncBodySource::None,
        }))
    }

    fn get_file(
        &mut self,
        url: &str,
        if_none_match: Option<&str>,
        allow_insecure_http: bool,
    ) -> Result<RemoteDownload, StorageError> {
        if let Some(resp) = self.take_response() {
            if resp.status == 404 {
                return Ok(RemoteDownload::Missing);
            }
            if resp.status == 304 {
                if if_none_match.is_none() {
                    return Err(http_error(304, "无条件 GET 收到异常 304"));
                }
                let etag = parse_etag_header(resp.etag.as_deref())
                    .or_else(|| if_none_match.map(str::to_string));
                return Ok(RemoteDownload::Unchanged { etag });
            }
            assert_ok(resp.status, "WebDAV 下载失败")?;
            let data = resp.body.ok_or_else(|| {
                StorageError::new(StorageErrorCode::InvalidResponse, "WebDAV GET 响应缺少正文")
            })?;
            let hash = hash_bytes(&data);
            return Ok(RemoteDownload::Downloaded {
                data,
                hash,
                etag: parse_etag_header(resp.etag.as_deref()),
            });
        }
        Err(self.pending_error(FfiSyncHttpRequest {
            kind: FfiSyncRequestKind::GetFile,
            url: url.to_string(),
            allow_insecure_http,
            if_none_match: if_none_match.map(str::to_string),
            if_match: None,
            create_only: false,
            body_source: FfiSyncBodySource::None,
        }))
    }

    fn put_file(
        &mut self,
        url: &str,
        data: &[u8],
        precondition: PutPrecondition,
        allow_insecure_http: bool,
    ) -> Result<RemotePutResult, StorageError> {
        if let Some(resp) = self.take_response() {
            assert_ok(resp.status, "WebDAV 条件写入失败")?;
            return Ok(RemotePutResult {
                etag: parse_etag_header(resp.etag.as_deref()),
                hash: hash_bytes(data),
            });
        }
        let (create_only, if_match) = match &precondition {
            PutPrecondition::None => (false, None),
            PutPrecondition::CreateOnly => (true, None),
            PutPrecondition::IfMatch(etag) => (false, Some(etag.clone())),
        };
        Err(self.pending_error(FfiSyncHttpRequest {
            kind: FfiSyncRequestKind::PutFile,
            url: url.to_string(),
            allow_insecure_http,
            if_none_match: None,
            if_match,
            create_only,
            body_source: self.body_source(data),
        }))
    }

    fn head_etag(
        &mut self,
        url: &str,
        allow_insecure_http: bool,
    ) -> Result<Option<String>, StorageError> {
        if let Some(resp) = self.take_response() {
            if (200..300).contains(&resp.status) {
                return Ok(parse_etag_header(resp.etag.as_deref()));
            }
            return Ok(None);
        }
        Err(self.pending_error(FfiSyncHttpRequest {
            kind: FfiSyncRequestKind::HeadEtag,
            url: url.to_string(),
            allow_insecure_http,
            if_none_match: None,
            if_match: None,
            create_only: false,
            body_source: FfiSyncBodySource::None,
        }))
    }
}

impl SyncOperation {
    fn merged_bytes(&self) -> Option<&[u8]> {
        match self {
            Self::Resolve { merged_bytes, .. } => merged_bytes.as_deref(),
            _ => None,
        }
    }
}

fn pull_to_ffi(outcome: PullOutcome) -> FfiPullOutcome {
    match outcome {
        PullOutcome::UpToDate { sync_meta } => FfiPullOutcome {
            kind: FfiPullOutcomeKind::UpToDate,
            sync_meta: FfiSyncMeta::from_core(&sync_meta),
            remote_bytes: None,
            remote_hash: None,
            remote_etag: None,
        },
        PullOutcome::FastForward {
            remote_bytes,
            sync_meta,
        } => FfiPullOutcome {
            kind: FfiPullOutcomeKind::FastForward,
            sync_meta: FfiSyncMeta::from_core(&sync_meta),
            remote_bytes: Some(remote_bytes),
            remote_hash: None,
            remote_etag: None,
        },
        PullOutcome::LocalAhead { sync_meta } => FfiPullOutcome {
            kind: FfiPullOutcomeKind::LocalAhead,
            sync_meta: FfiSyncMeta::from_core(&sync_meta),
            remote_bytes: None,
            remote_hash: None,
            remote_etag: None,
        },
        PullOutcome::Conflict {
            remote_bytes,
            remote_hash,
            remote_etag,
            sync_meta,
        } => FfiPullOutcome {
            kind: FfiPullOutcomeKind::Conflict,
            sync_meta: FfiSyncMeta::from_core(&sync_meta),
            remote_bytes: Some(remote_bytes),
            remote_hash: Some(remote_hash),
            remote_etag,
        },
    }
}

fn push_to_ffi(outcome: PushOutcome) -> FfiPushOutcome {
    match outcome {
        PushOutcome::Pushed { sync_meta } => FfiPushOutcome {
            conflict: false,
            sync_meta: FfiSyncMeta::from_core(&sync_meta),
            remote_bytes: None,
            remote_hash: None,
            remote_etag: None,
        },
        PushOutcome::Conflict {
            sync_meta,
            remote_bytes,
            remote_hash,
            remote_etag,
        } => FfiPushOutcome {
            conflict: true,
            sync_meta: FfiSyncMeta::from_core(&sync_meta),
            remote_bytes: Some(remote_bytes),
            remote_hash: Some(remote_hash),
            remote_etag,
        },
    }
}

fn resolve_to_ffi(outcome: ResolveOutcome) -> FfiResolveOutcome {
    FfiResolveOutcome {
        active_bytes: outcome.active_bytes,
        sync_meta: FfiSyncMeta::from_core(&outcome.sync_meta),
        recovery_copy: outcome.recovery_copy,
    }
}

impl FfiSyncSession {
    fn new(operation: SyncOperation) -> Self {
        Self {
            state: Mutex::new(SyncSessionState {
                operation,
                responses: Vec::new(),
                pending: None,
                done: None,
            }),
        }
    }
}

#[uniffi::export]
impl FfiSyncSession {
    /// 返回下一步需要 Kotlin 执行的请求；返回 None 表示同步动作完成（通过 pull/push/resolve_outcome 获取结果）。
    pub fn next_request(&self) -> Result<Option<FfiSyncHttpRequest>, FfiError> {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if state.done.is_some() {
            return Ok(None);
        }
        if let Some(pending) = state.pending.clone() {
            return Ok(Some(pending));
        }

        let (result, pending) = {
            let merged = state.operation.merged_bytes();
            let mut replay = ReplayTransport {
                responses: &state.responses,
                cursor: 0,
                pending: None,
                merged_bytes: merged,
            };
            let result = match &state.operation {
                SyncOperation::Pull {
                    url,
                    sync_meta,
                    local_bytes,
                    local_hash_override,
                    allow_insecure_http,
                } => pull_webdav_vault(
                    &mut replay,
                    PullParams {
                        url,
                        sync_meta,
                        local_bytes: local_bytes.as_deref(),
                        local_hash_override: local_hash_override.as_deref(),
                        allow_insecure_http: *allow_insecure_http,
                    },
                )
                .map(|outcome| SyncDone::Pull(pull_to_ffi(outcome))),
                SyncOperation::Push {
                    url,
                    local_bytes,
                    sync_meta,
                    allow_insecure_http,
                    force_overwrite,
                } => push_webdav_vault(
                    &mut replay,
                    PushParams {
                        url,
                        local_bytes,
                        sync_meta,
                        allow_insecure_http: *allow_insecure_http,
                        force_overwrite: *force_overwrite,
                    },
                )
                .map(|outcome| SyncDone::Push(push_to_ffi(outcome))),
                SyncOperation::Resolve {
                    resolution,
                    url,
                    local_bytes,
                    remote_bytes,
                    remote_hash,
                    remote_etag,
                    sync_meta,
                    allow_insecure_http,
                    merged_bytes,
                } => resolve_webdav_conflict(
                    &mut replay,
                    ResolveConflictParams {
                        resolution: *resolution,
                        url,
                        local_bytes,
                        remote_bytes,
                        remote_hash,
                        remote_etag: remote_etag.as_deref(),
                        sync_meta,
                        allow_insecure_http: *allow_insecure_http,
                        merged_bytes: merged_bytes.as_deref(),
                    },
                )
                .map(|outcome| SyncDone::Resolve(resolve_to_ffi(outcome))),
            };
            (result, replay.pending)
        };

        if let Some(request) = pending {
            state.pending = Some(request.clone());
            return Ok(Some(request));
        }
        match result {
            Ok(done) => {
                state.done = Some(done);
                Ok(None)
            }
            Err(err) => Err(FfiError::from_storage(err)),
        }
    }

    /// 回传上一步请求的 HTTP 响应（status/etag/body）。
    pub fn submit_response(&self, response: FfiSyncHttpResponse) -> Result<(), FfiError> {
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if state.done.is_some() {
            return Err(FfiError::Closed {
                detail: "同步会话已结束。".to_string(),
            });
        }
        if state.pending.take().is_none() {
            return Err(FfiError::InvalidEdit {
                detail: "当前没有待回传响应的同步请求。".to_string(),
            });
        }
        state.responses.push(response);
        Ok(())
    }

    pub fn is_done(&self) -> bool {
        self.state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .done
            .is_some()
    }

    pub fn pull_outcome(&self) -> Option<FfiPullOutcome> {
        let state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        match state.done.as_ref() {
            Some(SyncDone::Pull(outcome)) => Some(outcome.clone()),
            _ => None,
        }
    }

    pub fn push_outcome(&self) -> Option<FfiPushOutcome> {
        let state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        match state.done.as_ref() {
            Some(SyncDone::Push(outcome)) => Some(outcome.clone()),
            _ => None,
        }
    }

    pub fn resolve_outcome(&self) -> Option<FfiResolveOutcome> {
        let state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        match state.done.as_ref() {
            Some(SyncDone::Resolve(outcome)) => Some(outcome.clone()),
            _ => None,
        }
    }
}

#[uniffi::export]
pub fn begin_sync_pull(
    url: String,
    sync_meta: FfiSyncMeta,
    local_bytes: Option<Vec<u8>>,
    local_hash_override: Option<String>,
    allow_insecure_http: bool,
) -> Result<Arc<FfiSyncSession>, FfiError> {
    let normalized =
        normalize_webdav_url(&url, allow_insecure_http).map_err(FfiError::from_storage)?;
    Ok(Arc::new(FfiSyncSession::new(SyncOperation::Pull {
        url: normalized,
        sync_meta: sync_meta.into_core(),
        local_bytes,
        local_hash_override,
        allow_insecure_http,
    })))
}

#[uniffi::export]
pub fn begin_sync_push(
    url: String,
    local_bytes: Vec<u8>,
    sync_meta: FfiSyncMeta,
    allow_insecure_http: bool,
    force_overwrite: bool,
) -> Result<Arc<FfiSyncSession>, FfiError> {
    let normalized =
        normalize_webdav_url(&url, allow_insecure_http).map_err(FfiError::from_storage)?;
    Ok(Arc::new(FfiSyncSession::new(SyncOperation::Push {
        url: normalized,
        local_bytes,
        sync_meta: sync_meta.into_core(),
        allow_insecure_http,
        force_overwrite,
    })))
}

#[uniffi::export]
#[allow(clippy::too_many_arguments)]
pub fn begin_sync_resolve(
    resolution: FfiConflictResolution,
    url: String,
    local_bytes: Vec<u8>,
    remote_bytes: Vec<u8>,
    remote_hash: String,
    remote_etag: Option<String>,
    sync_meta: FfiSyncMeta,
    allow_insecure_http: bool,
    merged_bytes: Option<Vec<u8>>,
) -> Result<Arc<FfiSyncSession>, FfiError> {
    let normalized =
        normalize_webdav_url(&url, allow_insecure_http).map_err(FfiError::from_storage)?;
    Ok(Arc::new(FfiSyncSession::new(SyncOperation::Resolve {
        resolution: resolution.into_core(),
        url: normalized,
        local_bytes,
        remote_bytes,
        remote_hash,
        remote_etag,
        sync_meta: sync_meta.into_core(),
        allow_insecure_http,
        merged_bytes,
    })))
}
