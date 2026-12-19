//! FFI 分步 WebDAV 同步会话测试：验证 Rust 状态机通过 stepwise DTO 驱动拉取/推送/冲突解决。

use vault_core::hash_bytes;
use vault_ffi::{
    begin_sync_pull, begin_sync_push, begin_sync_resolve, FfiConflictResolution,
    FfiPullOutcomeKind, FfiSyncBodySource, FfiSyncHttpResponse, FfiSyncMeta, FfiSyncRequestKind,
    FfiSyncState,
};

fn empty_meta() -> FfiSyncMeta {
    FfiSyncMeta {
        base_hash: None,
        base_etag: None,
        local_hash: None,
        last_synced_at: None,
        state: FfiSyncState::Unknown,
    }
}

fn ok_response(body: Option<Vec<u8>>, etag: Option<&str>) -> FfiSyncHttpResponse {
    FfiSyncHttpResponse {
        status: 200,
        etag: etag.map(str::to_string),
        body,
    }
}

#[test]
fn pull_stepwise_fast_forward_and_up_to_date_probe() {
    let url = "https://dav.example.com/vault.kdbx";
    let session = begin_sync_pull(url.to_string(), empty_meta(), None, None, false).unwrap();
    let first = session.next_request().unwrap().expect("GET request");
    assert_eq!(first.kind, FfiSyncRequestKind::GetFile);
    assert_eq!(first.url, url);
    assert!(!first.create_only);
    assert_eq!(first.body_source, FfiSyncBodySource::None);
    session
        .submit_response(ok_response(Some(vec![1, 2, 3]), Some("\"etag-1\"")))
        .unwrap();
    assert!(session.next_request().unwrap().is_none());
    let outcome = session.pull_outcome().unwrap();
    assert_eq!(outcome.kind, FfiPullOutcomeKind::FastForward);
    assert_eq!(outcome.sync_meta.state, FfiSyncState::Clean);
    assert_eq!(outcome.sync_meta.base_etag.as_deref(), Some("\"etag-1\""));
    assert_eq!(
        outcome.sync_meta.base_hash.as_deref(),
        Some(hash_bytes(&[1, 2, 3]).as_str())
    );
    assert_eq!(
        outcome.remote_bytes.as_deref(),
        Some([1u8, 2, 3].as_slice())
    );

    let meta = FfiSyncMeta {
        base_hash: Some(hash_bytes(&[1, 2, 3])),
        base_etag: Some("\"etag-1\"".to_string()),
        local_hash: Some(hash_bytes(&[1, 2, 3])),
        last_synced_at: None,
        state: FfiSyncState::Clean,
    };
    let session2 =
        begin_sync_pull(url.to_string(), meta, Some(vec![1, 2, 3]), None, false).unwrap();
    let probe = session2.next_request().unwrap().expect("HEAD probe");
    assert_eq!(probe.kind, FfiSyncRequestKind::ProbeEtag);
    session2
        .submit_response(ok_response(None, Some("\"etag-1\"")))
        .unwrap();
    assert!(session2.next_request().unwrap().is_none());
    assert_eq!(
        session2.pull_outcome().unwrap().kind,
        FfiPullOutcomeKind::UpToDate
    );
}

#[test]
fn push_uses_if_match_and_maps_conflict_then_get() {
    let url = "https://dav.example.com/vault.kdbx";
    let meta = FfiSyncMeta {
        base_hash: Some(hash_bytes(&[1])),
        base_etag: Some("\"etag-1\"".to_string()),
        local_hash: Some(hash_bytes(&[1])),
        last_synced_at: None,
        state: FfiSyncState::Clean,
    };
    let local = vec![9u8, 9, 9];
    let session =
        begin_sync_push(url.to_string(), local.clone(), meta.clone(), false, false).unwrap();
    let put = session.next_request().unwrap().expect("PUT request");
    assert_eq!(put.kind, FfiSyncRequestKind::PutFile);
    assert_eq!(put.if_match.as_deref(), Some("\"etag-1\""));
    assert_eq!(put.body_source, FfiSyncBodySource::Local);
    session
        .submit_response(ok_response(None, Some("\"etag-2\"")))
        .unwrap();
    assert!(session.next_request().unwrap().is_none());
    let pushed = session.push_outcome().unwrap();
    assert!(!pushed.conflict);
    assert_eq!(pushed.sync_meta.base_etag.as_deref(), Some("\"etag-2\""));
    assert_eq!(pushed.sync_meta.state, FfiSyncState::Clean);

    // 412 冲突：继续 GET 远端，返回 Conflict 而不覆盖远端
    let conflict_session = begin_sync_push(url.to_string(), local, meta, false, false).unwrap();
    let put2 = conflict_session
        .next_request()
        .unwrap()
        .expect("PUT request");
    assert_eq!(put2.kind, FfiSyncRequestKind::PutFile);
    conflict_session
        .submit_response(FfiSyncHttpResponse {
            status: 412,
            etag: None,
            body: Some(b"conflict body".to_vec()),
        })
        .unwrap();
    let get = conflict_session
        .next_request()
        .unwrap()
        .expect("GET after 412");
    assert_eq!(get.kind, FfiSyncRequestKind::GetFile);
    conflict_session
        .submit_response(ok_response(Some(vec![7, 7, 7]), Some("\"etag-remote\"")))
        .unwrap();
    assert!(conflict_session.next_request().unwrap().is_none());
    let conflict = conflict_session.push_outcome().unwrap();
    assert!(conflict.conflict);
    assert_eq!(
        conflict.remote_bytes.as_deref(),
        Some([7u8, 7, 7].as_slice())
    );
    assert_eq!(conflict.remote_etag.as_deref(), Some("\"etag-remote\""));
    assert_eq!(conflict.sync_meta.state, FfiSyncState::Conflict);
}

#[test]
fn resolve_merge_pushes_merged_bytes_with_if_match() {
    let url = "https://dav.example.com/vault.kdbx";
    let meta = FfiSyncMeta {
        base_hash: Some(hash_bytes(&[1])),
        base_etag: Some("\"etag-1\"".to_string()),
        local_hash: Some(hash_bytes(&[2])),
        last_synced_at: None,
        state: FfiSyncState::Conflict,
    };
    let remote = vec![3u8, 3, 3];
    let merged = vec![4u8, 4, 4, 4];
    let session = begin_sync_resolve(
        FfiConflictResolution::MergeLocalAndRemote,
        url.to_string(),
        vec![2u8, 2, 2],
        remote.clone(),
        hash_bytes(&remote),
        Some("\"etag-remote\"".to_string()),
        meta,
        false,
        Some(merged.clone()),
    )
    .unwrap();
    let put = session.next_request().unwrap().expect("PUT merged");
    assert_eq!(put.kind, FfiSyncRequestKind::PutFile);
    assert_eq!(put.if_match.as_deref(), Some("\"etag-remote\""));
    assert_eq!(put.body_source, FfiSyncBodySource::Merged);
    session
        .submit_response(ok_response(None, Some("\"etag-merged\"")))
        .unwrap();
    assert!(session.next_request().unwrap().is_none());
    let resolved = session.resolve_outcome().unwrap();
    assert_eq!(resolved.active_bytes, merged);
    assert_eq!(resolved.sync_meta.state, FfiSyncState::Clean);
    assert_eq!(
        resolved.sync_meta.base_etag.as_deref(),
        Some("\"etag-merged\"")
    );
    assert!(resolved.recovery_copy.is_none());
}
