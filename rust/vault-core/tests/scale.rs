//! F13 运行时大库（1200+ 条目）性能、搜索索引与合并复杂度回归测试。

use std::time::{Duration, Instant};
use vault_core::{
    create_vault, load_vault, KdbxCipher, KdbxKdfType, VaultCreateOptions, VaultCredentials,
    VaultEntryInput,
};

fn fast_options() -> VaultCreateOptions {
    VaultCreateOptions {
        name: Some("F13 Runtime Large Vault".to_string()),
        version: Some(vault_core::KdbxVersion::V4_1),
        cipher: Some(KdbxCipher::Aes256Cbc),
        kdf: Some(KdbxKdfType::AesKdf),
        aes_rounds: Some(1000),
        ..Default::default()
    }
}

#[test]
fn f13_1200_entries_create_search_merge_and_reload() {
    let creds = VaultCredentials::password("SYNTHETIC-TEST-ONLY-F13-PASSWORD");
    let mut vault = create_vault(&creds, &fast_options()).expect("create F13 vault");

    let add_start = Instant::now();
    let mut ids = Vec::with_capacity(1230);
    for i in 0..1200usize {
        let summary = vault
            .upsert_entry(&VaultEntryInput {
                title: format!("Runtime Entry {i:04}"),
                username: format!("runtime-user-{i}"),
                url: format!("https://site-{i}.synthetic.example.test/path"),
                notes: Some(format!("synthetic note body {i}")),
                icon_id: Some((i % 64) as i32),
                tags: Some(vec!["f13".to_string(), format!("bucket-{}", i % 12)]),
                password: Some(format!("runtime-pass-{i}")),
                ..Default::default()
            })
            .expect("upsert entry");
        ids.push(summary.id);
    }
    let add_elapsed = add_start.elapsed();
    assert!(
        add_elapsed < Duration::from_secs(20),
        "1200 条目增量写入耗时过长：{add_elapsed:?}"
    );

    // 搜索索引在插入时增量维护，查询应快速命中且返回最小摘要
    let search_start = Instant::now();
    let by_title = vault
        .search_entries("Runtime Entry 1199")
        .expect("search title");
    assert_eq!(by_title.len(), 1);
    assert_eq!(by_title[0].title, "Runtime Entry 1199");
    assert!(!by_title[0].has_totp);
    let by_user = vault
        .search_entries("runtime-user-777")
        .expect("search user");
    assert_eq!(by_user.len(), 1);
    assert_eq!(by_user[0].username, "runtime-user-777");
    let by_tag = vault.search_entries("f13 bucket-3").expect("search tag");
    assert_eq!(by_tag.len(), 100);
    let search_elapsed = search_start.elapsed();
    assert!(
        search_elapsed < Duration::from_secs(2),
        "搜索耗时过长：{search_elapsed:?}"
    );
    // 多词模糊搜索（标题 + 标签组合）
    assert_eq!(
        vault
            .search_entries("Runtime Entry 0005 f13")
            .unwrap()
            .len(),
        1
    );

    // 序列化 -> 重新加载（1000+ 条目真实 KDBX 往返）
    let bytes = vault.serialize().expect("serialize F13");
    assert!(bytes.len() > 8_000, "大库序列化体量异常：{}", bytes.len());
    let reloaded = load_vault(&bytes, &creds).expect("reload F13");
    assert_eq!(reloaded.list_entries(false).unwrap().len(), 1200);
    assert_eq!(
        reloaded.search_entries("Runtime Entry 0500").unwrap()[0].title,
        "Runtime Entry 0500"
    );

    // 合并 O(N) 回归：同源 fork，远端更新 30 条并新增 30 条，合并到本地
    let mut local = reloaded.fork().expect("fork local");
    let mut remote = reloaded.fork().expect("fork remote");
    std::thread::sleep(Duration::from_millis(10));
    for (i, id) in ids.iter().take(30).enumerate() {
        let id = id.clone();
        remote
            .upsert_entry(&VaultEntryInput {
                id: Some(id),
                title: format!("Runtime Entry {i:04} Remote Updated"),
                username: format!("runtime-user-{i}"),
                url: format!("https://site-{i}.synthetic.example.test/path"),
                notes: Some(format!("remote updated note {i}")),
                password: Some(format!("remote-updated-pass-{i}")),
                ..Default::default()
            })
            .expect("remote update");
    }
    for i in 0..30usize {
        remote
            .upsert_entry(&VaultEntryInput {
                title: format!("Remote New Entry {i:04}"),
                username: format!("remote-new-user-{i}"),
                url: format!("https://remote-{i}.synthetic.example.test"),
                notes: Some("remote new synthetic entry".to_string()),
                password: Some(format!("remote-new-pass-{i}")),
                ..Default::default()
            })
            .expect("remote add");
    }
    let merge_start = Instant::now();
    let report = local.merge_with(&remote).expect("merge F13");
    let merge_elapsed = merge_start.elapsed();
    assert_eq!(report.added_entries, 30, "report={report:?}");
    assert_eq!(report.updated_entries, 30, "report={report:?}");
    assert!(
        merge_elapsed < Duration::from_secs(10),
        "1200+ 条目合并耗时过长（应接近线性）：{merge_elapsed:?}"
    );
    assert_eq!(local.list_entries(false).unwrap().len(), 1230);
    assert_eq!(
        local.search_entries("Remote New Entry 0029").unwrap().len(),
        1
    );
    let updated = local.get_entry(&ids[0]).unwrap();
    assert_eq!(updated.summary.title, "Runtime Entry 0000 Remote Updated");
    assert_eq!(updated.history.len(), 1);
    let merged_bytes = local.serialize().expect("serialize merged F13");
    let merged_reloaded = load_vault(&merged_bytes, &creds).expect("reload merged F13");
    assert_eq!(merged_reloaded.list_entries(false).unwrap().len(), 1230);
}
