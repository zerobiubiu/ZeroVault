//! ZeroVault UniFFI 桥接层入口。
//! 通过不透明 VaultSession（Arc）暴露粗粒度本地 RPC，不向 Kotlin 暴露整库明文树。

pub mod domain;
pub mod errors;
pub mod session;
pub mod streams;
pub mod sync;
pub mod types;

pub use errors::FfiError;
pub use session::{
    begin_external_unlock, create_vault_session, save_stream_max_chunk_bytes, VaultSession,
};
pub use streams::{ExternalSaveStream, ExternalUnlockBuilder};
pub use sync::{
    begin_sync_pull, begin_sync_push, begin_sync_resolve, FfiConflictResolution, FfiPullOutcome,
    FfiPullOutcomeKind, FfiPushOutcome, FfiResolveOutcome, FfiSyncBodySource, FfiSyncHttpRequest,
    FfiSyncHttpResponse, FfiSyncMeta, FfiSyncRequestKind, FfiSyncSession, FfiSyncState,
};
pub use types::*;

uniffi::setup_scaffolding!();
