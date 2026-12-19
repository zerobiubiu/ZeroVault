//! 阶段 1A 语料基线测试：F01–F09 旧引擎语义 diff = 0、F14a–h 负例/未知字段保留、KDF 指纹兼容。

use serde_json::{json, Value};
use std::fs;
use std::path::{Path, PathBuf};
use vault_core::crypto::sha256;
use vault_core::header::parse_outer_header;
use vault_core::totp::compute_totp;
use vault_core::util::{to_base64, to_hex};
use vault_core::{compute_kdf_fingerprint, load_vault, Vault, VaultCredentials};

fn fixture_root() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/kdbx")
}

fn read_manifest() -> Value {
    let text = fs::read_to_string(fixture_root().join("manifest.json")).expect("manifest readable");
    serde_json::from_str(&text).expect("manifest JSON valid")
}

fn collect_json_diffs(expected: &Value, actual: &Value, path: &str, out: &mut Vec<String>) {
    match (expected, actual) {
        (Value::Object(e), Value::Object(a)) => {
            let mut keys: Vec<&String> = e.keys().chain(a.keys()).collect();
            keys.sort();
            keys.dedup();
            for key in keys {
                let next = format!("{path}.{key}");
                match (e.get(key), a.get(key)) {
                    (Some(ev), Some(av)) => collect_json_diffs(ev, av, &next, out),
                    (Some(ev), None) => out.push(format!("{next}: 缺少，期望 {ev}")),
                    (None, Some(av)) => out.push(format!("{next}: 多余，实际 {av}")),
                    _ => {}
                }
            }
        }
        (Value::Array(e), Value::Array(a)) => {
            if e.len() != a.len() {
                out.push(format!(
                    "{path}: 数组长度 期望 {} 实际 {}; expected={e:?}; actual={a:?}",
                    e.len(),
                    a.len()
                ));
            }
            for (i, (ev, av)) in e.iter().zip(a.iter()).enumerate() {
                collect_json_diffs(ev, av, &format!("{path}[{i}]"), out);
            }
        }
        _ => {
            if expected != actual {
                out.push(format!("{path}: 期望 {expected} 实际 {actual}"));
            }
        }
    }
}

fn credentials_from_manifest(manifest_creds: &Value) -> VaultCredentials {
    let password = manifest_creds
        .get("password")
        .and_then(|v| v.as_str())
        .map(str::to_string);
    let key_file = manifest_creds
        .get("keyFile")
        .and_then(|v| v.as_str())
        .map(|rel| fs::read(fixture_root().join(rel)).expect("keyfile readable"));
    VaultCredentials::new(password, key_file)
}

fn dump_vault(vault: &Vault) -> Value {
    let groups: Vec<Value> = vault
        .list_groups()
        .expect("list groups")
        .into_iter()
        .map(|g| serde_json::to_value(g).expect("serialize group"))
        .collect();

    let summaries = vault.list_entries(true).expect("list entries");
    let mut entries = Vec::new();
    for summary in summaries {
        let id = summary.id.clone();
        let detail = vault.get_entry(&id).expect("get entry");
        let fields = json!({
            "Title": vault.read_field(&id, "Title").expect("read Title"),
            "UserName": vault.read_field(&id, "UserName").expect("read UserName"),
            "URL": vault.read_field(&id, "URL").expect("read URL"),
            "Password": vault.read_field(&id, "Password").expect("read Password"),
            "Notes": vault.read_field(&id, "Notes").expect("read Notes"),
        });
        let custom_fields: Vec<Value> = detail
            .custom_fields
            .iter()
            .map(|field| {
                json!({
                    "key": field.key,
                    "protected": field.protected,
                    "value": vault.read_field(&id, &field.key).expect("read custom field"),
                })
            })
            .collect();
        let attachments: Vec<Value> = detail
            .attachments
            .iter()
            .map(|att| {
                let data = vault
                    .read_attachment(&id, &att.id)
                    .expect("read attachment");
                json!({
                    "id": att.id,
                    "name": att.name,
                    "size": att.size,
                    "sha256": to_hex(&sha256(&data)),
                })
            })
            .collect();
        let history: Vec<Value> = detail
            .history
            .iter()
            .map(|snap| {
                let h = vault
                    .read_history_entry(&id, snap.index)
                    .expect("read history");
                let h_custom: Vec<Value> = h
                    .custom_fields
                    .iter()
                    .map(|c| {
                        json!({
                            "key": c.key,
                            "value": c.value,
                            "protected": c.protected,
                        })
                    })
                    .collect();
                json!({
                    "index": h.index,
                    "title": h.title,
                    "username": h.username,
                    "url": h.url,
                    "password": h.password,
                    "notes": h.notes,
                    "customFields": h_custom,
                    "modifiedAt": h.modified_at,
                })
            })
            .collect();
        let totp = vault
            .read_totp_config(&id)
            .expect("read totp config")
            .map(|config| {
                let at_ms = 1_767_225_600_000i64;
                let result = compute_totp(&config, at_ms).expect("compute totp");
                json!({
                    "secretB64": to_base64(config.secret_bytes()),
                    "algorithm": config.algorithm.as_str(),
                    "digits": config.digits,
                    "period": config.period,
                    "encoder": config.encoder.as_str(),
                    "issuer": config.issuer,
                    "account": config.account,
                    "atMs": at_ms,
                    "code": result.code,
                    "remainingSeconds": result.remaining_seconds,
                })
            })
            .unwrap_or(Value::Null);
        entries.push(json!({
            "summary": serde_json::to_value(&summary).expect("serialize summary"),
            "fields": fields,
            "customFields": custom_fields,
            "notes": detail.notes,
            "attachments": attachments,
            "history": history,
            "totp": totp,
        }));
    }

    let deleted_objects: Vec<Value> = vault
        .list_deleted_objects()
        .expect("list deleted")
        .into_iter()
        .map(|d| serde_json::to_value(d).expect("serialize deleted"))
        .collect();
    let autofill: Vec<Value> = vault
        .export_autofill_entries()
        .expect("autofill")
        .into_iter()
        .map(|e| serde_json::to_value(e).expect("serialize autofill"))
        .collect();

    json!({
        "name": vault.name(),
        "description": vault.description(),
        "format": serde_json::to_value(vault.format()).expect("format"),
        "cryptoSettings": serde_json::to_value(vault.get_cryptosettings().expect("settings")).expect("settings"),
        "recycleBinEnabled": vault.recycle_bin_enabled(),
        "recycleBinId": vault.recycle_bin_id(),
        "groups": groups,
        "entries": entries,
        "deletedObjects": deleted_objects,
        "autofill": autofill,
    })
}

#[test]
fn f01_f09_semantic_baselines_match_exactly() {
    let manifest = read_manifest();
    let fixtures = manifest["fixtures"].as_array().expect("fixtures array");
    let mut tested = 0usize;
    for fixture in fixtures {
        let id = fixture["id"].as_str().unwrap_or("");
        if id.len() != 3 || !id.starts_with("F0") {
            continue;
        }
        if !fixture["batch"].as_str().is_some_and(|b| b == "committed") {
            continue;
        }
        let kdbx_path = fixture["kdbx"]["path"].as_str().expect("kdbx path");
        let bytes = fs::read(fixture_root().join(kdbx_path)).expect("fixture readable");
        let creds = credentials_from_manifest(&fixture["credentials"]);
        let vault = match load_vault(&bytes, &creds) {
            Ok(v) => v,
            Err(err) => panic!("{id} 加载失败：{}", err),
        };
        let actual = dump_vault(&vault);
        let baseline_file = fixture["semanticBaseline"]
            .as_str()
            .expect("semantic baseline");
        let baseline_text =
            fs::read_to_string(fixture_root().join(baseline_file)).expect("baseline readable");
        let baseline_json: Value = serde_json::from_str(&baseline_text).expect("baseline JSON");
        let expected = &baseline_json["semantic"];
        if &actual != expected {
            let mut diffs = Vec::new();
            collect_json_diffs(expected, &actual, "$", &mut diffs);
            panic!(
                "{id} 语义基准不一致，共 {} 处差异：\n{}",
                diffs.len(),
                diffs
                    .iter()
                    .take(40)
                    .cloned()
                    .collect::<Vec<_>>()
                    .join("\n")
            );
        }
        // 验证加载后派生缓存存在，并与旧 TS 引擎差分输出的 fingerprint/transformedKey 逐字节一致
        let cache = vault
            .export_biometric_kdf_cache()
            .unwrap()
            .unwrap_or_else(|| panic!("{id} cache missing"));
        let fp_text = fs::read_to_string(
            Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/kdf-fingerprints.json"),
        )
        .expect("kdf-fingerprints.json readable");
        let expected_fps: Value = serde_json::from_str(&fp_text).expect("kdf fingerprints JSON");
        let expected_entry = &expected_fps[id];
        assert_eq!(
            cache.kdf_fingerprint,
            expected_entry["fingerprint"].as_str().unwrap(),
            "{id} KDF 指纹与旧 TS 引擎不一致"
        );
        assert_eq!(
            to_base64(&cache.key[..]),
            expected_entry["keyB64"].as_str().unwrap(),
            "{id} transformedKey 与旧 TS 引擎逐字节不一致"
        );
        tested += 1;
    }
    assert_eq!(tested, 9, "应覆盖 F01–F09 共 9 份夹具");
}

#[test]
fn f14_negative_and_unknown_outer_header_preserved() {
    let manifest = read_manifest();
    let f14 = manifest["fixtures"]
        .as_array()
        .unwrap()
        .iter()
        .find(|f| f["id"] == "F14")
        .expect("F14 manifest entry");
    let keyfile_bytes =
        fs::read(fixture_root().join("synthetic-f01-keyfile-v2.keyx")).expect("F01 keyfile");
    let creds = VaultCredentials::password_and_keyfile(
        "SYNTHETIC-TEST-ONLY-F01-MASTER-PASSWORD",
        keyfile_bytes,
    );
    for case in f14["cases"].as_array().expect("F14 cases") {
        let id = case["id"].as_str().unwrap();
        let path = case["file"]["path"].as_str().unwrap();
        let bytes = fs::read(fixture_root().join(path)).expect("case readable");
        let expected_outcome = case["expectedOutcome"].as_str().unwrap();
        let result = load_vault(&bytes, &creds);
        if expected_outcome == "error" {
            let expected_code = case["expectedError"]["code"].as_str().unwrap();
            let err = match result {
                Ok(_) => panic!("{id} 预期失败（{expected_code}），但加载成功"),
                Err(e) => e,
            };
            assert_eq!(err.code_str(), expected_code, "{id} 错误码不匹配：{err}");
        } else {
            let mut vault = result.unwrap_or_else(|e| panic!("{id} 预期成功，实际失败：{e}"));
            let serialized = vault
                .serialize()
                .unwrap_or_else(|e| panic!("{id} 序列化失败：{e}"));
            let header = parse_outer_header(&serialized).expect("serialized header parse");
            let preserved = header
                .unknown_fields
                .iter()
                .any(|f| f.id == 0x7f && f.data == b"SYNT");
            assert!(preserved, "{id} 写回后必须保留未知外层头字段 0x7f");
            // 重新加载验证头哈希/HMAC 与未知字段完整有效
            let reloaded = load_vault(&serialized, &creds).expect("reload serialized F14h");
            assert!(!reloaded.is_locked());
        }
    }
}

#[test]
fn biometric_kdf_cache_hit_zero_kdf_invocations_and_fallback() {
    let manifest = read_manifest();
    for id in ["F01", "F07"] {
        let fixture = manifest_fixture(&manifest, id);
        let bytes =
            fs::read(fixture_root().join(fixture["kdbx"]["path"].as_str().unwrap())).unwrap();
        let base_creds = credentials_from_manifest(&fixture["credentials"]);
        let vault = load_vault(&bytes, &base_creds).unwrap_or_else(|e| panic!("{id}: {e}"));
        let timing = vault.last_unlock_timing().unwrap();
        assert_eq!(timing.kdf_invocations, 1, "{id} 首次加载应执行 1 次 KDF");
        assert!(!timing.kdf_cache_hit);
        let cache = vault.export_biometric_kdf_cache().unwrap().unwrap();
        assert_eq!(cache.key.len(), 32);

        // 命中缓存：KDF 调用次数必须为 0
        let cached_creds =
            credentials_from_manifest(&fixture["credentials"]).with_precomputed(cache.clone());
        let cached_vault = load_vault(&bytes, &cached_creds)
            .unwrap_or_else(|e| panic!("{id} cache hit load failed: {e}"));
        let cached_timing = cached_vault.last_unlock_timing().unwrap();
        assert_eq!(
            cached_timing.kdf_invocations, 0,
            "{id} 缓存命中不得执行 KDF"
        );
        assert!(cached_timing.kdf_cache_hit, "{id} kdf_cache_hit 应为 true");
        assert_eq!(cached_vault.format(), vault.format());

        // 缓存密钥被篡改：透明回退完整 KDF 并成功解锁
        let mut tampered_key = cache.key.to_vec();
        tampered_key[0] ^= 0x5a;
        let tampered =
            vault_core::PrecomputedTransformedKey::new(cache.kdf_fingerprint.clone(), tampered_key);
        let tampered_creds =
            credentials_from_manifest(&fixture["credentials"]).with_precomputed(tampered);
        let fallback_vault = load_vault(&bytes, &tampered_creds)
            .unwrap_or_else(|e| panic!("{id} tampered cache should fall back: {e}"));
        let fallback_timing = fallback_vault.last_unlock_timing().unwrap();
        assert_eq!(
            fallback_timing.kdf_invocations, 1,
            "{id} 篡改缓存应回退 1 次完整 KDF"
        );
        assert!(!fallback_timing.kdf_cache_hit);

        // 指纹失配：直接走完整 KDF
        let wrong_fp =
            vault_core::PrecomputedTransformedKey::new("00".repeat(32), cache.key.to_vec());
        let wrong_fp_creds =
            credentials_from_manifest(&fixture["credentials"]).with_precomputed(wrong_fp);
        let mismatch_vault = load_vault(&bytes, &wrong_fp_creds).unwrap();
        let mismatch_timing = mismatch_vault.last_unlock_timing().unwrap();
        assert_eq!(mismatch_timing.kdf_invocations, 1);
        assert!(!mismatch_timing.kdf_cache_hit);

        // 当前文件头 KDF 指纹必须与缓存指纹一致；盐变化后指纹必须失配并触发完整 KDF 回退路径
        let header = parse_outer_header(&bytes).unwrap();
        let base_fp = header.kdf.fingerprint();
        assert_eq!(base_fp, cache.kdf_fingerprint);
        let mut changed_salt = header.kdf.clone();
        changed_salt.salt = zeroize::Zeroizing::new(vec![0xaa; 32]);
        assert_ne!(cache.kdf_fingerprint, changed_salt.fingerprint());
        let changed_salt_creds = credentials_from_manifest(&fixture["credentials"])
            .with_precomputed(vault_core::PrecomputedTransformedKey::new(
                changed_salt.fingerprint(),
                cache.key.to_vec(),
            ));
        let changed_salt_vault = load_vault(&bytes, &changed_salt_creds)
            .unwrap_or_else(|e| panic!("{id} 盐变化指纹失配时应回退完整 KDF: {e}"));
        let changed_timing = changed_salt_vault.last_unlock_timing().unwrap();
        assert_eq!(changed_timing.kdf_invocations, 1);
        assert!(!changed_timing.kdf_cache_hit);
    }
}

#[test]
fn external_pending_samples_are_explicitly_tracked() {
    let manifest = read_manifest();
    let fixtures = manifest["fixtures"].as_array().expect("fixtures");
    let pending: Vec<&Value> = fixtures
        .iter()
        .filter(|f| f["status"] == "external-pending")
        .collect();
    let pending_ids: Vec<&str> = pending
        .iter()
        .filter_map(|fixture| fixture["id"].as_str())
        .collect();
    assert_eq!(
        pending_ids,
        vec!["F10", "F11", "F15"],
        "external-pending 夹具应仅为 F10/F11/F15；样本补齐后需同步更新 external/samples.json、语义基准与 manifest 状态"
    );
    let external_dir = fixture_root().join("external");
    let samples_json = external_dir.join("samples.json");
    assert!(
        !samples_json.exists(),
        "external/samples.json 已存在但 manifest 仍标记 external-pending；请同步回填 manifest 与互操作测试"
    );
    let mut reminders = Vec::new();
    for fixture in pending {
        let id = fixture["id"].as_str().expect("fixture id");
        if let Some(expected_file) = fixture["expectedFile"].as_str() {
            let expected_path = fixture_root().join(expected_file);
            assert!(
                !expected_path.exists(),
                "{id} 外部样本文件已存在（{expected_file}）但 manifest 仍为 external-pending；请回填 external/samples.json 并执行互操作验证"
            );
            for key_file in fixture["expectedKeyFiles"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(Value::as_str)
            {
                assert!(
                    !fixture_root().join(key_file).exists(),
                    "{id} 外部密钥文件已存在（{key_file}）但 manifest 仍为 external-pending；请同步登记验证"
                );
            }
            reminders.push(format!("{id}: {expected_file}"));
        } else {
            let pattern = fixture["expectedFilesPattern"]
                .as_str()
                .unwrap_or("external/synthetic-f15-*.kdbx");
            let has_sample = fs::read_dir(&external_dir)
                .map(|entries| {
                    entries.filter_map(Result::ok).any(|entry| {
                        entry
                            .file_name()
                            .to_string_lossy()
                            .starts_with("synthetic-f15-")
                    })
                })
                .unwrap_or(false);
            assert!(
                !has_sample,
                "F15 外部样本文件已存在但 manifest 仍为 external-pending；请回填 external/samples.json 与语义基准后更新状态"
            );
            reminders.push(format!("{id}: {pattern}"));
        }
    }
    println!(
        "external-pending 提醒：{} 尚未补入（不得伪造或跳过）；请按 external/README.md 补齐独立 KeePass 2.x/KeePassXC 样本、external/samples.json 与旧 Kotlin/BouncyCastle 校验后回填 manifest。",
        reminders.join("；")
    );
}

#[test]
fn kdf_fingerprint_matches_known_value_shape() {
    // 由旧 TS 脚本核对的期望值（见 tools/fixtures/verify-kdf-fingerprints.mts 输出）。
    // 这里先验证长度与稳定性，完整 F01–F09 差分在 test_ts_kdf_fingerprints_match 中比对。
    let fp = compute_kdf_fingerprint(
        "argon2id",
        None,
        Some(2),
        Some(16 * 1024 * 1024),
        Some(2),
        Some(0x13),
        &[0u8; 32],
    );
    assert_eq!(fp.len(), 64);
    assert!(fp.bytes().all(|b| b.is_ascii_hexdigit()));
}

fn manifest_fixture<'a>(manifest: &'a Value, id: &str) -> &'a Value {
    manifest["fixtures"]
        .as_array()
        .expect("fixtures")
        .iter()
        .find(|f| f["id"] == id)
        .unwrap_or_else(|| panic!("missing fixture {id}"))
}

fn load_fixture_file(rel_path: &str, credentials: &VaultCredentials) -> Vault {
    let bytes = fs::read(fixture_root().join(rel_path)).expect("fixture readable");
    load_vault(&bytes, credentials).unwrap_or_else(|e| panic!("{rel_path} load failed: {e}"))
}

fn ref_sha256(vault: &Vault, ref_id: &str) -> String {
    let data: &[u8] = if vault.is_kdbx4() {
        let idx: usize = ref_id.parse().expect("kdbx4 ref numeric");
        &vault.binaries4[idx].data
    } else {
        &vault.binaries3[ref_id].data
    };
    to_hex(&sha256(data))
}

#[test]
fn f12_merge_and_upgrade_deficiencies_fixed() {
    let manifest = read_manifest();

    // F12a: 仅附件变更合并（D01）
    {
        let fixture = manifest_fixture(&manifest, "F12a");
        let creds = credentials_from_manifest(&fixture["credentials"]);
        let mut local =
            load_fixture_file(fixture["files"]["local"]["path"].as_str().unwrap(), &creds);
        let remote =
            load_fixture_file(fixture["files"]["remote"]["path"].as_str().unwrap(), &creds);
        let baseline: Value = serde_json::from_str(
            &fs::read_to_string(fixture_root().join(fixture["semanticBaseline"].as_str().unwrap()))
                .unwrap(),
        )
        .unwrap();
        let entry_id = baseline["ids"]["entryId"].as_str().unwrap();
        let expected_new_sha = baseline["expectedNewBehavior"]["currentAttachment"]["sha256"]
            .as_str()
            .unwrap();
        let old_sha = baseline["expectedNewBehavior"]["oldAttachmentArchived"]["sha256"]
            .as_str()
            .unwrap();

        let report = local.merge_with(&remote).expect("merge F12a");
        assert_eq!(report.updated_entries, 1, "F12a updatedEntries");
        let detail = local.get_entry(entry_id).expect("entry detail");
        let att = detail
            .attachments
            .iter()
            .find(|a| a.name == "note.txt")
            .expect("note.txt");
        assert_eq!(ref_sha256(&local, &att.id), expected_new_sha);
        // 旧附件必须保留在历史/存储中
        let old_refs: Vec<String> = local.entries[entry_id]
            .history
            .iter()
            .flat_map(|snap| snap.attachments.iter().map(|a| a.ref_id.clone()))
            .collect();
        assert!(
            old_refs.iter().any(|r| ref_sha256(&local, r) == old_sha),
            "F12a 旧附件必须被归档保留"
        );
        // 写回并重新加载保持可读
        let bytes = local.serialize().expect("serialize F12a");
        let mut reloaded = load_vault(&bytes, &creds).expect("reload F12a");
        assert_eq!(
            ref_sha256(
                &reloaded,
                &reloaded.get_entry(entry_id).unwrap().attachments[0].id
            ),
            expected_new_sha
        );
        reloaded.lock();
    }

    // F12b: 远端组墓碑同步删除本地组（D02）
    {
        let fixture = manifest_fixture(&manifest, "F12b");
        let creds = credentials_from_manifest(&fixture["credentials"]);
        let mut local =
            load_fixture_file(fixture["files"]["local"]["path"].as_str().unwrap(), &creds);
        let remote =
            load_fixture_file(fixture["files"]["remote"]["path"].as_str().unwrap(), &creds);
        let baseline: Value = serde_json::from_str(
            &fs::read_to_string(fixture_root().join(fixture["semanticBaseline"].as_str().unwrap()))
                .unwrap(),
        )
        .unwrap();
        let group_id = baseline["ids"]["groupId"].as_str().unwrap();
        let entry_id = baseline["ids"]["entryId"].as_str().unwrap();
        let report = local.merge_with(&remote).expect("merge F12b");
        assert!(report.deleted_entries >= 1, "F12b deletedEntriesAtLeast 1");
        assert!(local
            .list_groups()
            .unwrap()
            .iter()
            .all(|g| g.id != group_id));
        assert!(local
            .list_entries(true)
            .unwrap()
            .iter()
            .all(|e| e.id != entry_id));
        assert!(local
            .list_deleted_objects()
            .unwrap()
            .iter()
            .any(|d| d.uuid == group_id));
        assert!(local.deleted_objects.iter().any(|d| d.uuid == entry_id));
    }

    // F12c: 远端分组元数据更新（D03）
    {
        let fixture = manifest_fixture(&manifest, "F12c");
        let creds = credentials_from_manifest(&fixture["credentials"]);
        let mut local =
            load_fixture_file(fixture["files"]["local"]["path"].as_str().unwrap(), &creds);
        let remote =
            load_fixture_file(fixture["files"]["remote"]["path"].as_str().unwrap(), &creds);
        let baseline: Value = serde_json::from_str(
            &fs::read_to_string(fixture_root().join(fixture["semanticBaseline"].as_str().unwrap()))
                .unwrap(),
        )
        .unwrap();
        let expected_group = &baseline["expectedNewBehavior"]["group"];
        let group_id = expected_group["id"].as_str().unwrap();
        local.merge_with(&remote).expect("merge F12c");
        let group = local
            .list_groups()
            .unwrap()
            .into_iter()
            .find(|g| g.id == group_id)
            .expect("group exists");
        assert_eq!(group.name, expected_group["name"].as_str().unwrap());
        assert_eq!(group.notes, expected_group["notes"].as_str().unwrap());
        assert_eq!(
            group.icon_id as i64,
            expected_group["iconId"].as_i64().unwrap()
        );
    }

    // F12d: KDBX 3.1 History 附件升级重映射（D04）
    {
        let fixture = manifest_fixture(&manifest, "F12d");
        let creds = credentials_from_manifest(&fixture["credentials"]);
        let mut vault = load_fixture_file(fixture["kdbx"]["path"].as_str().unwrap(), &creds);
        let baseline: Value = serde_json::from_str(
            &fs::read_to_string(fixture_root().join(fixture["semanticBaseline"].as_str().unwrap()))
                .unwrap(),
        )
        .unwrap();
        let entry_id = baseline["semantic"]["entries"][0]["summary"]["id"]
            .as_str()
            .unwrap();
        assert_eq!(
            vault.export_current_attachment_refs(entry_id).unwrap(),
            vec!["1"]
        );
        assert_eq!(
            vault.export_history_attachment_refs(entry_id, 0).unwrap(),
            vec!["1"]
        );

        let patch = vault_core::VaultCryptoSettingsPatch {
            target_version: Some(vault_core::KdbxVersion::V4_1),
            ..Default::default()
        };
        vault.update_cryptosettings(&patch).expect("upgrade F12d");
        assert_eq!(vault.format().version, vault_core::KdbxVersion::V4_1);
        let expected = &baseline["expectedNewBehavior"]["afterUpgradeTo41"];
        let current_refs = vault.export_current_attachment_refs(entry_id).unwrap();
        let history_refs = vault.export_history_attachment_refs(entry_id, 0).unwrap();
        assert_eq!(current_refs, vec!["0"]);
        assert_eq!(history_refs, vec!["0"]);
        assert!(vault.binaries3.is_empty(), "Meta/Binaries 必须迁移后移除");
        for r in current_refs.iter().chain(history_refs.iter()) {
            let idx: usize = r.parse().unwrap();
            assert!(
                idx < vault.binaries4.len(),
                "附件 Ref 必须在 binaries4 有效范围内"
            );
        }
        let data = vault.read_attachment(entry_id, &current_refs[0]).unwrap();
        assert_eq!(
            to_hex(&sha256(&data)),
            expected["currentAttachmentDataSha256"].as_str().unwrap()
        );
        let bytes = vault.serialize().expect("serialize upgraded F12d");
        let reloaded = load_vault(&bytes, &creds).expect("reload upgraded F12d");
        assert_eq!(reloaded.format().version, vault_core::KdbxVersion::V4_1);
        assert_eq!(
            reloaded.export_current_attachment_refs(entry_id).unwrap(),
            vec!["0"]
        );
        assert_eq!(
            reloaded
                .export_history_attachment_refs(entry_id, 0)
                .unwrap(),
            vec!["0"]
        );
    }
}
