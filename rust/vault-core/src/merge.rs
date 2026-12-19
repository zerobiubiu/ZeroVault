//! 多端合并：按 UUID 索引与 LWW 时间戳合并，修复旧引擎附件、组墓碑、组元数据与 History 缺陷。

use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::model::{Entry, EntryAttachment, GroupChild, GroupData, HistorySnapshot, Vault};
use crate::vault::VaultMergeReport;
use std::collections::HashMap;

fn entry_modified_ms(entry: &Entry) -> i64 {
    entry.times.modified_ms.unwrap_or(0)
}

fn group_modified_ms(group: &GroupData) -> i64 {
    group.times.modified_ms.unwrap_or(0)
}

fn fields_equal(
    a: &indexmap::IndexMap<String, crate::model::FieldValue>,
    b: &indexmap::IndexMap<String, crate::model::FieldValue>,
) -> bool {
    if a.len() != b.len() {
        return false;
    }
    a.iter().all(|(key, lv)| {
        b.get(key)
            .is_some_and(|rv| lv.protected == rv.protected && lv.as_str() == rv.as_str())
    })
}

fn attachment_data<'a>(vault: &'a Vault, ref_id: &str) -> Option<&'a [u8]> {
    if vault.is_kdbx4() {
        ref_id
            .parse::<usize>()
            .ok()
            .and_then(|idx| vault.binaries4.get(idx))
            .map(|b| b.data.as_slice())
    } else {
        vault.binaries3.get(ref_id).map(|b| b.data.as_slice())
    }
}

fn attachments_equal(
    local: &Vault,
    local_atts: &[EntryAttachment],
    other: &Vault,
    remote_atts: &[EntryAttachment],
) -> bool {
    if local_atts.len() != remote_atts.len() {
        return false;
    }
    local_atts.iter().zip(remote_atts.iter()).all(|(la, ra)| {
        la.name == ra.name
            && match (
                attachment_data(local, &la.ref_id),
                attachment_data(other, &ra.ref_id),
            ) {
                (Some(a), Some(b)) => a == b,
                (None, None) => true,
                _ => false,
            }
    })
}

fn snapshot_equal(local: &Vault, a: &HistorySnapshot, other: &Vault, b: &HistorySnapshot) -> bool {
    a.icon_id == b.icon_id
        && a.tags == b.tags
        && a.times.creation_ms == b.times.creation_ms
        && a.times.modified_ms == b.times.modified_ms
        && a.times.expires == b.times.expires
        && a.times.expiry_ms == b.times.expiry_ms
        && fields_equal(&a.fields, &b.fields)
        && attachments_equal(local, &a.attachments, other, &b.attachments)
}

fn collect_group_order(vault: &Vault, group_id: &str, out: &mut Vec<String>) {
    let Some(group) = vault.groups.get(group_id) else {
        return;
    };
    out.push(group.uuid.clone());
    for child_id in &group.child_groups {
        collect_group_order(vault, child_id, out);
    }
}

impl Vault {
    fn entry_content_equal(&self, local: &Entry, other: &Vault, remote: &Entry) -> bool {
        fields_equal(&local.fields, &remote.fields)
            && local.tags == remote.tags
            && local.icon_id == remote.icon_id
            && attachments_equal(self, &local.attachments, other, &remote.attachments)
            && local.history.len() == remote.history.len()
            && local
                .history
                .iter()
                .zip(remote.history.iter())
                .all(|(a, b)| snapshot_equal(self, a, other, b))
    }

    /// 从远端条目复制全部引用的附件字节到本地存储，并返回以本地 Ref 重映射后的条目副本（含 History）。
    fn clone_remote_entry_with_attachments(
        &mut self,
        other: &Vault,
        remote: &Entry,
    ) -> VaultResult<Entry> {
        let mut ref_map: HashMap<String, String> = HashMap::new();
        let mut all_refs: Vec<String> = Vec::new();
        for att in &remote.attachments {
            if !all_refs.contains(&att.ref_id) {
                all_refs.push(att.ref_id.clone());
            }
        }
        for snap in &remote.history {
            for att in &snap.attachments {
                if !all_refs.contains(&att.ref_id) {
                    all_refs.push(att.ref_id.clone());
                }
            }
        }
        for ref_id in all_refs {
            if let Some(data) = attachment_data(other, &ref_id) {
                let new_ref = self.store_attachment_blob(data.to_vec());
                ref_map.insert(ref_id, new_ref);
            }
        }
        let map_attachments = |atts: &[EntryAttachment]| -> Vec<EntryAttachment> {
            atts.iter()
                .map(|att| EntryAttachment {
                    name: att.name.clone(),
                    ref_id: ref_map
                        .get(&att.ref_id)
                        .cloned()
                        .unwrap_or_else(|| att.ref_id.clone()),
                })
                .collect()
        };
        let mut cloned = Entry::new(remote.uuid.clone());
        cloned.group_id = String::new();
        cloned.icon_id = remote.icon_id;
        cloned.tags = remote.tags.clone();
        cloned.fields = remote.fields.clone();
        cloned.times = remote.times.clone();
        cloned.attachments = map_attachments(&remote.attachments);
        cloned.history = remote
            .history
            .iter()
            .map(|snap| HistorySnapshot {
                uuid: snap.uuid.clone(),
                icon_id: snap.icon_id,
                tags: snap.tags.clone(),
                fields: snap.fields.clone(),
                times: snap.times.clone(),
                attachments: map_attachments(&snap.attachments),
            })
            .collect();
        Ok(cloned)
    }

    fn append_snapshot_and_merge_history(
        &mut self,
        entry_id: &str,
        local_snapshot: Option<HistorySnapshot>,
        remote_history: &[HistorySnapshot],
        local_uuid: &str,
    ) {
        let max_items = self.effective_max_history_items();
        let Some(entry) = self.entries.get_mut(entry_id) else {
            return;
        };
        if let Some(snap) = local_snapshot {
            entry.history.push(snap);
        }
        for remote_snap in remote_history {
            let candidate = HistorySnapshot {
                uuid: if remote_snap.uuid.is_empty() {
                    local_uuid.to_string()
                } else {
                    remote_snap.uuid.clone()
                },
                ..remote_snap.clone()
            };
            // 自比较去重：字段/时间/附件字节（此时本地附件已存在引用）
            let dup = entry.history.iter().any(|existing| {
                existing.icon_id == candidate.icon_id
                    && existing.tags == candidate.tags
                    && existing.times.creation_ms == candidate.times.creation_ms
                    && existing.times.modified_ms == candidate.times.modified_ms
                    && existing.times.expires == candidate.times.expires
                    && existing.times.expiry_ms == candidate.times.expiry_ms
                    && fields_equal(&existing.fields, &candidate.fields)
            });
            if !dup {
                entry.history.push(candidate);
            }
        }
        while entry.history.len() > max_items {
            entry.history.remove(0);
        }
    }

    /// 条目级智能合并另一个会话（UUID 索引 + LWW；完整处理附件、非 String 字段、History、自定义字段与组墓碑/元数据）。
    pub fn merge_with(&mut self, other: &Vault) -> VaultResult<VaultMergeReport> {
        self.assert_unlocked()?;
        other.assert_unlocked()?;

        let mut added_groups = 0usize;
        let mut added_entries = 0usize;
        let mut updated_entries = 0usize;
        let mut deleted_entries = 0usize;
        let mut preserved_history_snapshots = 0usize;
        let mut changed = false;

        let mut local_deleted: HashMap<String, i64> = self
            .deleted_objects
            .iter()
            .map(|d| (d.uuid.clone(), d.deletion_ms))
            .collect();
        let remote_deleted = other.deleted_objects.clone();

        // 0. 消费远端删除墓碑：条目/分组永久删除均按 LWW 应用，避免已删数据复活。
        for deleted in remote_deleted {
            let remote_del_ms = deleted.deletion_ms;
            let uuid = deleted.uuid.clone();
            if let Some(entry) = self.entries.get(&uuid) {
                let local_mod_ms = entry_modified_ms(entry);
                if remote_del_ms >= local_mod_ms {
                    let group_id = entry.group_id.clone();
                    self.entries.shift_remove(&uuid);
                    self.search_index.remove(&uuid);
                    if let Some(group) = self.groups.get_mut(&group_id) {
                        group.entry_ids.retain(|eid| eid != &uuid);
                        group
                            .children_order
                            .retain(|c| !matches!(c, GroupChild::Entry(eid) if eid == &uuid));
                    }
                    self.record_deleted_object(&uuid, remote_del_ms);
                    local_deleted.insert(uuid.clone(), remote_del_ms);
                    deleted_entries += 1;
                    changed = true;
                }
                continue;
            }
            if uuid != self.root_group_id && self.groups.contains_key(&uuid) {
                let local_mod_ms = self.groups.get(&uuid).map(group_modified_ms).unwrap_or(0);
                if remote_del_ms >= local_mod_ms {
                    let (group_ids, entry_ids) = self.collect_subtree(&uuid);
                    let parent_id = self.groups.get(&uuid).and_then(|g| g.parent_id.clone());
                    if let Some(parent) = parent_id.and_then(|pid| self.groups.get_mut(&pid)) {
                        parent.child_groups.retain(|id| id != &uuid);
                        parent
                            .children_order
                            .retain(|c| !matches!(c, GroupChild::Group(id) if id == &uuid));
                    }
                    for eid in &entry_ids {
                        if self.entries.shift_remove(eid).is_some() {
                            deleted_entries += 1;
                        }
                        self.search_index.remove(eid);
                    }
                    for uid in group_ids.iter().chain(entry_ids.iter()) {
                        self.record_deleted_object(uid, remote_del_ms);
                        local_deleted.insert(uid.clone(), remote_del_ms);
                    }
                    for gid in &group_ids {
                        self.groups.shift_remove(gid);
                    }
                    changed = true;
                }
                continue;
            }
            let local_del_ms = local_deleted.get(&uuid).copied().unwrap_or(-1);
            if remote_del_ms > local_del_ms {
                self.record_deleted_object(&uuid, remote_del_ms);
                local_deleted.insert(uuid, remote_del_ms);
                changed = true;
            }
        }

        // 1. 合并分组树：跳过对方根（映射到本地根）、回收站映射到本地回收站；新增缺失组，更新较新的元数据。
        let mut remote_group_order = Vec::new();
        let remote_root_id = other
            .groups
            .values()
            .find(|g| g.parent_id.is_none())
            .map(|g| g.uuid.clone())
            .ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "远端会话缺少根分组。"))?;
        collect_group_order(other, &remote_root_id, &mut remote_group_order);
        let mut group_id_map: HashMap<String, String> = HashMap::new();
        group_id_map.insert(remote_root_id.clone(), self.root_group_id.clone());
        let remote_recycle_id = other.recycle_bin_id();

        for remote_group_id in remote_group_order {
            if remote_group_id == remote_root_id {
                continue;
            }
            let Some(remote_group) = other.groups.get(&remote_group_id).cloned() else {
                continue;
            };
            if remote_recycle_id.as_deref() == Some(remote_group_id.as_str()) {
                let local_bin = self.ensure_recycle_bin_group()?;
                group_id_map.insert(remote_group_id, local_bin);
                continue;
            }
            if local_deleted.contains_key(&remote_group_id) {
                continue;
            }
            if let Some(local_group) = self.groups.get(&remote_group_id) {
                group_id_map.insert(remote_group_id.clone(), remote_group_id.clone());
                let content_diff = local_group.name != remote_group.name
                    || local_group.notes != remote_group.notes
                    || local_group.icon_id != remote_group.icon_id;
                let remote_ts = group_modified_ms(&remote_group);
                let local_ts = group_modified_ms(local_group);
                if content_diff && remote_ts > local_ts {
                    if let Some(target) = self.groups.get_mut(&remote_group_id) {
                        target.name = remote_group.name.clone();
                        target.notes = remote_group.notes.clone();
                        target.icon_id = remote_group.icon_id;
                        target.times = remote_group.times.clone();
                    }
                    changed = true;
                }
            } else {
                let mapped_parent_id = remote_group
                    .parent_id
                    .as_ref()
                    .and_then(|pid| group_id_map.get(pid).cloned())
                    .unwrap_or_else(|| self.root_group_id.clone());
                let parent_id = if self.groups.contains_key(&mapped_parent_id) {
                    mapped_parent_id
                } else {
                    self.root_group_id.clone()
                };
                let new_group = GroupData {
                    uuid: remote_group.uuid.clone(),
                    name: remote_group.name.clone(),
                    notes: remote_group.notes.clone(),
                    icon_id: remote_group.icon_id,
                    times: remote_group.times.clone(),
                    parent_id: Some(parent_id.clone()),
                    child_groups: Vec::new(),
                    entry_ids: Vec::new(),
                    children_order: Vec::new(),
                };
                self.groups.insert(remote_group_id.clone(), new_group);
                if let Some(parent) = self.groups.get_mut(&parent_id) {
                    parent.child_groups.push(remote_group_id.clone());
                    parent
                        .children_order
                        .push(GroupChild::Group(remote_group_id.clone()));
                }
                group_id_map.insert(remote_group_id.clone(), remote_group_id);
                added_groups += 1;
                changed = true;
            }
        }

        // 2. 合并条目：按 UUID 对齐，应用附件/字段/History 的 LWW 与墓碑防复活。
        let remote_summaries = other.list_entries(true)?;
        for remote_summary in remote_summaries {
            let Some(remote_entry) = other.entries.get(&remote_summary.id).cloned() else {
                continue;
            };
            let remote_id = remote_entry.uuid.clone();
            let remote_mod_ms = entry_modified_ms(&remote_entry);
            let target_group_id = group_id_map
                .get(&remote_entry.group_id)
                .cloned()
                .unwrap_or_else(|| self.root_group_id.clone());
            let target_group_id = if self.groups.contains_key(&target_group_id) {
                target_group_id
            } else {
                self.root_group_id.clone()
            };

            let local_exists = self.entries.contains_key(&remote_id);
            if !local_exists {
                if let Some(local_del_ms) = local_deleted.get(&remote_id).copied() {
                    if local_del_ms >= remote_mod_ms {
                        continue;
                    }
                    self.remove_deleted_object(&remote_id);
                }
                let mut cloned = self.clone_remote_entry_with_attachments(other, &remote_entry)?;
                cloned.group_id = target_group_id.clone();
                self.entries.insert(remote_id.clone(), cloned);
                if let Some(group) = self.groups.get_mut(&target_group_id) {
                    group.entry_ids.push(remote_id.clone());
                    group
                        .children_order
                        .push(GroupChild::Entry(remote_id.clone()));
                }
                self.update_search_index_for_entry(&remote_id);
                added_entries += 1;
                changed = true;
                continue;
            }

            let (local_equal, local_ts) = {
                let local_entry = self.entries.get(&remote_id).expect("local exists");
                (
                    self.entry_content_equal(local_entry, other, &remote_entry),
                    entry_modified_ms(local_entry),
                )
            };
            if local_equal {
                continue;
            }

            if remote_mod_ms > local_ts {
                // 远端更新：先把远端数据（含附件引用重映射）克隆进本地存储；归档本地当前版本，再应用远端版本。
                let cloned_remote =
                    self.clone_remote_entry_with_attachments(other, &remote_entry)?;
                let local_snapshot = {
                    let local_entry = self.entries.get(&remote_id).expect("local exists");
                    HistorySnapshot {
                        uuid: local_entry.uuid.clone(),
                        icon_id: local_entry.icon_id,
                        tags: local_entry.tags.clone(),
                        fields: local_entry.fields.clone(),
                        times: local_entry.times.clone(),
                        attachments: local_entry.attachments.clone(),
                    }
                };
                self.append_snapshot_and_merge_history(
                    &remote_id,
                    Some(local_snapshot),
                    &cloned_remote.history,
                    &remote_id,
                );
                if let Some(local_entry) = self.entries.get_mut(&remote_id) {
                    local_entry.icon_id = cloned_remote.icon_id;
                    local_entry.tags = cloned_remote.tags;
                    local_entry.fields = cloned_remote.fields;
                    local_entry.times = cloned_remote.times;
                    local_entry.attachments = cloned_remote.attachments;
                }
                self.update_search_index_for_entry(&remote_id);
                updated_entries += 1;
                preserved_history_snapshots += 1;
                changed = true;
            } else {
                // 本地较新或同时间戳冲突：保留本地当前版本，将远端版本与远端历史安全归档到本地历史。
                let cloned_remote =
                    self.clone_remote_entry_with_attachments(other, &remote_entry)?;
                let remote_as_snapshot = HistorySnapshot {
                    uuid: remote_id.clone(),
                    icon_id: cloned_remote.icon_id,
                    tags: cloned_remote.tags.clone(),
                    fields: cloned_remote.fields.clone(),
                    times: cloned_remote.times.clone(),
                    attachments: cloned_remote.attachments.clone(),
                };
                self.append_snapshot_and_merge_history(
                    &remote_id,
                    Some(remote_as_snapshot),
                    &cloned_remote.history,
                    &remote_id,
                );
                preserved_history_snapshots += 1;
                changed = true;
            }
        }

        if self.is_kdbx4() {
            self.gc_orphan_attachments()?;
        }
        self.dirty = changed;
        Ok(VaultMergeReport {
            added_groups,
            added_entries,
            updated_entries,
            deleted_entries,
            preserved_history_snapshots,
        })
    }
}
