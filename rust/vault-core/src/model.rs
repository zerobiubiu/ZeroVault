//! KDBX 领域模型与 XML 双向转换（外层文件格式与密码学由 vault/crypto 模块处理）。

use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::header::{InnerBinaryAttachment, UnknownOuterField};
use crate::types::{
    InnerStreamCipher, KdbxCipher, KdbxCompression, KdbxVersion, KdfParams,
    PrecomputedTransformedKey,
};
use crate::util::{
    format_kdbx_time, from_base64, is_zero_uuid, parse_kdbx_time, to_base64,
    KDBX_LIMITS_MAX_FILE_BYTES,
};
use crate::xml::{parse_safe_xml, Document, Element};
use indexmap::IndexMap;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use zeroize::Zeroizing;

pub const STANDARD_FIELD_KEYS: [&str; 5] = ["Title", "UserName", "Password", "URL", "Notes"];

pub fn is_standard_field_key(key: &str) -> bool {
    STANDARD_FIELD_KEYS.contains(&key)
}

#[derive(Clone)]
pub struct FieldValue {
    pub protected: bool,
    pub value: Zeroizing<String>,
}

impl FieldValue {
    pub fn new(protected: bool, value: impl Into<String>) -> Self {
        Self {
            protected,
            value: Zeroizing::new(value.into()),
        }
    }

    pub fn as_str(&self) -> &str {
        self.value.as_str()
    }
}

impl zeroize::ZeroizeOnDrop for FieldValue {}

impl std::fmt::Debug for FieldValue {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FieldValue")
            .field("protected", &self.protected)
            .field("value", &"<redacted>")
            .finish()
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct EntryTimes {
    pub creation_ms: Option<i64>,
    pub modified_ms: Option<i64>,
    pub last_access_ms: Option<i64>,
    pub expires: bool,
    pub expiry_ms: Option<i64>,
    pub usage_count: u64,
}

#[derive(Debug, Clone)]
pub struct EntryAttachment {
    pub name: String,
    pub ref_id: String,
}

#[derive(Clone)]
pub struct HistorySnapshot {
    pub uuid: String,
    pub icon_id: i32,
    pub tags: Vec<String>,
    pub fields: IndexMap<String, FieldValue>,
    pub times: EntryTimes,
    pub attachments: Vec<EntryAttachment>,
}

impl std::fmt::Debug for HistorySnapshot {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("HistorySnapshot")
            .field("uuid", &self.uuid)
            .field("icon_id", &self.icon_id)
            .field("tags", &self.tags)
            .field("fields", &"<redacted>")
            .field("times", &self.times)
            .field("attachments", &self.attachments)
            .finish()
    }
}

#[derive(Clone)]
pub struct Entry {
    pub uuid: String,
    pub group_id: String,
    pub icon_id: i32,
    pub tags: Vec<String>,
    pub fields: IndexMap<String, FieldValue>,
    pub times: EntryTimes,
    pub attachments: Vec<EntryAttachment>,
    pub history: Vec<HistorySnapshot>,
}

impl std::fmt::Debug for Entry {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Entry")
            .field("uuid", &self.uuid)
            .field("icon_id", &self.icon_id)
            .field("tags", &self.tags)
            .field("fields", &"<redacted>")
            .field("times", &self.times)
            .field("attachments", &self.attachments)
            .field("history_len", &self.history.len())
            .finish()
    }
}

impl Entry {
    pub fn new(uuid: String) -> Self {
        Self {
            uuid,
            group_id: String::new(),
            icon_id: 0,
            tags: Vec::new(),
            fields: IndexMap::new(),
            times: EntryTimes::default(),
            attachments: Vec::new(),
            history: Vec::new(),
        }
    }

    pub fn field_str(&self, key: &str) -> &str {
        self.fields.get(key).map(|f| f.as_str()).unwrap_or_default()
    }

    pub fn set_field(&mut self, key: &str, value: &str, protected: bool) {
        if let Some(existing) = self.fields.get_mut(key) {
            existing.protected = protected;
            existing.value = Zeroizing::new(value.to_string());
        } else {
            self.fields
                .insert(key.to_string(), FieldValue::new(protected, value));
        }
    }

    pub fn remove_field(&mut self, key: &str) {
        self.fields.shift_remove(key);
    }

    pub fn title_display(&self) -> String {
        let title = self.field_str("Title");
        if title.is_empty() {
            "未命名条目".to_string()
        } else {
            title.to_string()
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum GroupChild {
    Entry(String),
    Group(String),
}

#[derive(Debug, Clone)]
pub struct GroupData {
    pub uuid: String,
    pub name: String,
    pub notes: String,
    pub icon_id: i32,
    pub times: EntryTimes,
    pub parent_id: Option<String>,
    pub child_groups: Vec<String>,
    pub entry_ids: Vec<String>,
    pub children_order: Vec<GroupChild>,
}

#[derive(Debug, Clone)]
pub struct DeletedObject {
    pub uuid: String,
    pub deletion_ms: i64,
}

#[derive(Clone)]
pub struct Kdbx3Binary {
    pub data: Zeroizing<Vec<u8>>,
    pub compressed: bool,
}

impl zeroize::ZeroizeOnDrop for Kdbx3Binary {}

impl std::fmt::Debug for Kdbx3Binary {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Kdbx3Binary")
            .field("bytes", &self.data.len())
            .field("compressed", &self.compressed)
            .finish()
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UnlockTiming {
    pub kdf_ms: u64,
    pub payload_ms: u64,
    pub xml_ms: u64,
    pub total_ms: u64,
    pub file_bytes: usize,
    pub kdf_summary: String,
    pub native_accelerated: bool,
    pub kdf_cache_hit: bool,
    pub kdf_invocations: u32,
}

#[derive(Clone)]
pub struct Vault {
    pub version: KdbxVersion,
    pub cipher: KdbxCipher,
    pub compression: KdbxCompression,
    pub kdf: KdfParams,
    pub inner_stream_cipher: InnerStreamCipher,
    pub comment: Option<Vec<u8>>,
    pub public_custom_data_raw: Option<Vec<u8>>,
    pub unknown_outer_fields: Vec<UnknownOuterField>,
    pub name: String,
    pub description: String,
    pub recycle_bin_enabled: bool,
    pub recycle_bin_uuid: Option<String>,
    pub history_max_items: usize,
    pub history_max_size: u64,
    pub root_group_id: String,
    pub groups: IndexMap<String, GroupData>,
    pub entries: IndexMap<String, Entry>,
    pub deleted_objects: Vec<DeletedObject>,
    pub binaries4: Vec<InnerBinaryAttachment>,
    pub binaries3: IndexMap<String, Kdbx3Binary>,
    pub composite_key: Zeroizing<Vec<u8>>,
    pub kdf_cache: Option<PrecomputedTransformedKey>,
    pub last_unlock_timing: Option<UnlockTiming>,
    pub dirty: bool,
    pub locked: bool,
    pub search_index: HashMap<String, String>,
}

impl zeroize::ZeroizeOnDrop for Vault {}

impl std::fmt::Debug for Vault {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Vault")
            .field("version", &self.version)
            .field("cipher", &self.cipher)
            .field("locked", &self.locked)
            .field("groups", &self.groups.len())
            .field("entries", &self.entries.len())
            .finish()
    }
}

pub fn parse_tags(raw: &str) -> Vec<String> {
    raw.split([';', ','])
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .map(|s| s.to_string())
        .collect()
}

pub fn join_tags(tags: &[String]) -> String {
    tags.iter()
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(";")
}

fn parse_i32_or(text: &str, default: i32) -> i32 {
    text.trim().parse::<i32>().unwrap_or(default)
}

fn parse_times_from_element(entry_or_group: &Element) -> VaultResult<EntryTimes> {
    let Some(times) = entry_or_group.first_child("Times") else {
        return Ok(EntryTimes::default());
    };
    let creation_ms = parse_kdbx_time(&times.child_text("CreationTime"))?;
    let modified_ms = parse_kdbx_time(&times.child_text("LastModificationTime"))?;
    let last_access_ms = parse_kdbx_time(&times.child_text("LastAccessTime"))?;
    let expires = times
        .child_text("Expires")
        .trim()
        .eq_ignore_ascii_case("true");
    let expiry_ms = parse_kdbx_time(&times.child_text("ExpiryTime"))?;
    let usage_count = times
        .child_text("UsageCount")
        .trim()
        .parse::<u64>()
        .unwrap_or(0);
    Ok(EntryTimes {
        creation_ms,
        modified_ms,
        last_access_ms,
        expires,
        expiry_ms,
        usage_count,
    })
}

fn parse_entry_fields(entry_el: &Element) -> (IndexMap<String, FieldValue>, Vec<EntryAttachment>) {
    let mut fields = IndexMap::new();
    for str_el in entry_el.children_named("String") {
        let key = str_el.child_text("Key");
        if key.is_empty() {
            continue;
        }
        let val_el = str_el.first_child("Value");
        let protected = val_el
            .and_then(|v| v.attr("Protected"))
            .is_some_and(|v| v.eq_ignore_ascii_case("true"));
        let text = val_el.map(|v| v.text_content()).unwrap_or_default();
        fields.insert(key, FieldValue::new(protected, text));
    }
    let mut attachments = Vec::new();
    for bin_el in entry_el.children_named("Binary") {
        let name = {
            let raw = bin_el.child_text("Key");
            if raw.is_empty() {
                "未命名附件".to_string()
            } else {
                raw
            }
        };
        if let Some(ref_id) = bin_el
            .first_child("Value")
            .and_then(|v| v.attr("Ref"))
            .filter(|r| !r.is_empty())
        {
            attachments.push(EntryAttachment {
                name,
                ref_id: ref_id.to_string(),
            });
        }
    }
    (fields, attachments)
}

fn parse_entry_element(entry_el: &Element) -> VaultResult<Entry> {
    let uuid = entry_el.child_text("UUID").trim().to_string();
    let icon_id = parse_i32_or(&entry_el.child_text("IconID"), 0);
    let tags = parse_tags(&entry_el.child_text("Tags"));
    let times = parse_times_from_element(entry_el)?;
    let (fields, attachments) = parse_entry_fields(entry_el);
    let mut history = Vec::new();
    if let Some(history_el) = entry_el.first_child("History") {
        for hist_el in history_el.children_named("Entry") {
            let h_uuid = hist_el.child_text("UUID").trim().to_string();
            let h_icon = parse_i32_or(&hist_el.child_text("IconID"), 0);
            let h_tags = parse_tags(&hist_el.child_text("Tags"));
            let h_times = parse_times_from_element(hist_el)?;
            let (h_fields, h_attachments) = parse_entry_fields(hist_el);
            history.push(HistorySnapshot {
                uuid: h_uuid,
                icon_id: h_icon,
                tags: h_tags,
                fields: h_fields,
                times: h_times,
                attachments: h_attachments,
            });
        }
    }
    Ok(Entry {
        uuid,
        group_id: String::new(),
        icon_id,
        tags,
        fields,
        times,
        attachments,
        history,
    })
}

fn parse_group_element(
    group_el: &Element,
    parent_id: Option<String>,
    groups: &mut IndexMap<String, GroupData>,
    entries: &mut IndexMap<String, Entry>,
) -> VaultResult<String> {
    let uuid = group_el.child_text("UUID").trim().to_string();
    if uuid.is_empty() {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "KDBX XML 分组缺少 UUID。",
        ));
    }
    let raw_name = group_el.child_text("Name");
    let trimmed_name = raw_name.trim();
    let name = if trimmed_name.is_empty() {
        "根目录".to_string()
    } else {
        trimmed_name.to_string()
    };
    let notes = group_el.child_text("Notes");
    let icon_id = parse_i32_or(&group_el.child_text("IconID"), 48);
    let times = parse_times_from_element(group_el)?;

    let mut entry_ids = Vec::new();
    let mut child_groups = Vec::new();
    let mut children_order = Vec::new();
    // 按 XML 文档顺序处理 Entry / Group 混合子节点（exportAutofill 需保持文档顺序）。
    for child_el in group_el.child_elements() {
        match child_el.name.as_str() {
            "Entry" => {
                let mut entry = parse_entry_element(child_el)?;
                let entry_id = entry.uuid.clone();
                if !entry_id.is_empty() {
                    entry.group_id = uuid.clone();
                    entries.insert(entry_id.clone(), entry);
                    entry_ids.push(entry_id.clone());
                    children_order.push(GroupChild::Entry(entry_id));
                }
            }
            "Group" => {
                let child_id = parse_group_element(child_el, Some(uuid.clone()), groups, entries)?;
                child_groups.push(child_id.clone());
                children_order.push(GroupChild::Group(child_id));
            }
            _ => {}
        }
    }
    let placeholder = GroupData {
        uuid: uuid.clone(),
        name,
        notes,
        icon_id,
        times,
        parent_id,
        child_groups,
        entry_ids,
        children_order,
    };
    groups.insert(uuid.clone(), placeholder);
    Ok(uuid)
}

pub(crate) struct VaultContent {
    pub name: String,
    pub description: String,
    pub recycle_bin_enabled: bool,
    pub recycle_bin_uuid: Option<String>,
    pub history_max_items: usize,
    pub history_max_size: u64,
    pub root_group_id: String,
    pub groups: IndexMap<String, GroupData>,
    pub entries: IndexMap<String, Entry>,
    pub deleted_objects: Vec<DeletedObject>,
    pub binaries3: IndexMap<String, Kdbx3Binary>,
}

pub(crate) fn extract_vault_content(root: &Element) -> VaultResult<VaultContent> {
    let meta = root.first_child("Meta");
    let name = meta
        .map(|m| m.child_text("DatabaseName"))
        .unwrap_or_default();
    let description = meta
        .map(|m| m.child_text("DatabaseDescription"))
        .unwrap_or_default();
    let recycle_bin_enabled = meta
        .map(|m| {
            !m.child_text("RecycleBinEnabled")
                .trim()
                .eq_ignore_ascii_case("false")
        })
        .unwrap_or(true);
    let recycle_bin_uuid_raw = meta
        .map(|m| m.child_text("RecycleBinUUID").trim().to_string())
        .unwrap_or_default();
    let recycle_bin_uuid = if recycle_bin_enabled && !is_zero_uuid(&recycle_bin_uuid_raw) {
        Some(recycle_bin_uuid_raw)
    } else {
        None
    };
    let history_max_items = meta
        .map(|m| m.child_text("HistoryMaxItems"))
        .and_then(|v| v.trim().parse::<usize>().ok())
        .unwrap_or(10);
    let history_max_size = meta
        .map(|m| m.child_text("HistoryMaxSize"))
        .and_then(|v| v.trim().parse::<u64>().ok())
        .unwrap_or(6_291_456);

    let mut binaries3 = IndexMap::new();
    if let Some(binaries_el) = meta.and_then(|m| m.first_child("Binaries")) {
        for bin_el in binaries_el.children_named("Binary") {
            let id = bin_el.attr("ID").unwrap_or("").to_string();
            let compressed = bin_el
                .attr("Compressed")
                .is_some_and(|v| v.eq_ignore_ascii_case("true"));
            let raw = from_base64(&bin_el.text_content())?;
            let plain = if compressed {
                crate::crypto::gzip_decompress(&raw, KDBX_LIMITS_MAX_FILE_BYTES)?
            } else {
                raw
            };
            binaries3.insert(
                id,
                Kdbx3Binary {
                    data: Zeroizing::new(plain),
                    compressed,
                },
            );
        }
    }

    let root_el = root
        .first_child("Root")
        .ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "KDBX XML 缺少 Root 节点。"))?;
    let root_group_el = root_el.first_child("Group").ok_or_else(|| {
        VaultError::new(ErrorCode::InvalidFile, "KDBX XML 缺少 Root/Group 根分组。")
    })?;
    let mut groups = IndexMap::new();
    let mut entries = IndexMap::new();
    let root_group_id = parse_group_element(root_group_el, None, &mut groups, &mut entries)?;

    let mut deleted_objects = Vec::new();
    if let Some(del_el) = root_el.first_child("DeletedObjects") {
        for obj_el in del_el.children_named("DeletedObject") {
            let uuid = obj_el.child_text("UUID").trim().to_string();
            if uuid.is_empty() {
                continue;
            }
            let deletion_ms = parse_kdbx_time(&obj_el.child_text("DeletionTime"))?;
            deleted_objects.push(DeletedObject {
                uuid,
                deletion_ms: deletion_ms.unwrap_or(0),
            });
        }
    }

    Ok(VaultContent {
        name,
        description,
        recycle_bin_enabled,
        recycle_bin_uuid,
        history_max_items,
        history_max_size,
        root_group_id,
        groups,
        entries,
        deleted_objects,
        binaries3,
    })
}

fn times_to_element(times: &EntryTimes, is_kdbx4: bool) -> Element {
    let mut el = Element::new("Times");
    if let Some(ms) = times.creation_ms {
        el.push_element(Element::with_text(
            "CreationTime",
            format_kdbx_time(ms, is_kdbx4),
        ));
    }
    if let Some(ms) = times.modified_ms {
        el.push_element(Element::with_text(
            "LastModificationTime",
            format_kdbx_time(ms, is_kdbx4),
        ));
    }
    if let Some(ms) = times.last_access_ms {
        el.push_element(Element::with_text(
            "LastAccessTime",
            format_kdbx_time(ms, is_kdbx4),
        ));
    }
    el.push_element(Element::with_text(
        "Expires",
        if times.expires { "True" } else { "False" },
    ));
    if let Some(ms) = times.expiry_ms {
        el.push_element(Element::with_text(
            "ExpiryTime",
            format_kdbx_time(ms, is_kdbx4),
        ));
    }
    el.push_element(Element::with_text(
        "UsageCount",
        times.usage_count.to_string(),
    ));
    el
}

fn push_fields_and_attachments(
    el: &mut Element,
    fields: &IndexMap<String, FieldValue>,
    attachments: &[EntryAttachment],
) {
    for (key, field) in fields {
        let mut str_el = Element::new("String");
        str_el.push_element(Element::with_text("Key", key.clone()));
        let mut val_el = Element::new("Value");
        if field.protected {
            val_el.set_attr("Protected", "True");
        }
        val_el.set_text(field.as_str());
        str_el.push_element(val_el);
        el.push_element(str_el);
    }
    for att in attachments {
        let mut bin_el = Element::new("Binary");
        bin_el.push_element(Element::with_text("Key", att.name.clone()));
        let mut val_el = Element::new("Value");
        val_el.set_attr("Ref", att.ref_id.clone());
        bin_el.push_element(val_el);
        el.push_element(bin_el);
    }
}

fn entry_to_element(entry: &Entry, is_kdbx4: bool) -> Element {
    let mut el = Element::new("Entry");
    el.push_element(Element::with_text("UUID", entry.uuid.clone()));
    el.push_element(Element::with_text("IconID", entry.icon_id.to_string()));
    el.push_element(Element::with_text("Tags", join_tags(&entry.tags)));
    el.push_element(times_to_element(&entry.times, is_kdbx4));
    push_fields_and_attachments(&mut el, &entry.fields, &entry.attachments);
    if !entry.history.is_empty() {
        let mut history_el = Element::new("History");
        for snap in &entry.history {
            let mut snap_el = Element::new("Entry");
            if !snap.uuid.is_empty() {
                snap_el.push_element(Element::with_text("UUID", snap.uuid.clone()));
            }
            snap_el.push_element(Element::with_text("IconID", snap.icon_id.to_string()));
            snap_el.push_element(Element::with_text("Tags", join_tags(&snap.tags)));
            snap_el.push_element(times_to_element(&snap.times, is_kdbx4));
            push_fields_and_attachments(&mut snap_el, &snap.fields, &snap.attachments);
            history_el.push_element(snap_el);
        }
        el.push_element(history_el);
    }
    el
}

fn group_to_element(group: &GroupData, vault: &Vault, is_kdbx4: bool) -> Element {
    let mut el = Element::new("Group");
    el.push_element(Element::with_text("UUID", group.uuid.clone()));
    el.push_element(Element::with_text("Name", group.name.clone()));
    el.push_element(Element::with_text("Notes", group.notes.clone()));
    el.push_element(Element::with_text("IconID", group.icon_id.to_string()));
    el.push_element(times_to_element(&group.times, is_kdbx4));
    for child in &group.children_order {
        match child {
            GroupChild::Entry(entry_id) => {
                if let Some(entry) = vault.entries.get(entry_id) {
                    el.push_element(entry_to_element(entry, is_kdbx4));
                }
            }
            GroupChild::Group(child_id) => {
                if let Some(child_group) = vault.groups.get(child_id) {
                    el.push_element(group_to_element(child_group, vault, is_kdbx4));
                }
            }
        }
    }
    el
}

pub(crate) fn build_xml_document(
    vault: &Vault,
    kdbx3_header_hash_b64: Option<&str>,
) -> VaultResult<Document> {
    let is_kdbx4 = vault.version.is_kdbx4();
    let mut root = Element::new("KeePassFile");
    let mut meta = Element::new("Meta");
    meta.push_element(Element::with_text("Generator", "ZeroVault"));
    meta.push_element(Element::with_text("DatabaseName", vault.name.clone()));
    meta.push_element(Element::with_text(
        "DatabaseDescription",
        vault.description.clone(),
    ));
    meta.push_element(Element::with_text(
        "RecycleBinEnabled",
        if vault.recycle_bin_enabled {
            "True"
        } else {
            "False"
        },
    ));
    meta.push_element(Element::with_text(
        "RecycleBinUUID",
        vault
            .recycle_bin_uuid
            .clone()
            .unwrap_or_else(|| "AAAAAAAAAAAAAAAAAAAAAA==".to_string()),
    ));
    meta.push_element(Element::with_text(
        "HistoryMaxItems",
        vault.history_max_items.to_string(),
    ));
    meta.push_element(Element::with_text(
        "HistoryMaxSize",
        vault.history_max_size.to_string(),
    ));
    if !is_kdbx4 {
        if let Some(hash) = kdbx3_header_hash_b64 {
            meta.push_element(Element::with_text("HeaderHash", hash.to_string()));
        }
        if !vault.binaries3.is_empty() {
            let mut binaries_el = Element::new("Binaries");
            for (id, bin) in &vault.binaries3 {
                let raw = if bin.compressed {
                    crate::crypto::gzip_compress(&bin.data)?
                } else {
                    bin.data.to_vec()
                };
                let mut bin_el = Element::with_text("Binary", to_base64(&raw));
                bin_el.set_attr("ID", id.clone());
                if bin.compressed {
                    bin_el.set_attr("Compressed", "True");
                }
                binaries_el.push_element(bin_el);
            }
            meta.push_element(binaries_el);
        }
    }
    root.push_element(meta);

    let mut root_el = Element::new("Root");
    let root_group = vault
        .groups
        .get(&vault.root_group_id)
        .ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "密码库缺少根分组。"))?;
    root_el.push_element(group_to_element(root_group, vault, is_kdbx4));
    if !vault.deleted_objects.is_empty() {
        let mut del_el = Element::new("DeletedObjects");
        for deleted in &vault.deleted_objects {
            let mut obj = Element::new("DeletedObject");
            obj.push_element(Element::with_text("UUID", deleted.uuid.clone()));
            obj.push_element(Element::with_text(
                "DeletionTime",
                format_kdbx_time(deleted.deletion_ms, is_kdbx4),
            ));
            del_el.push_element(obj);
        }
        root_el.push_element(del_el);
    }
    root.push_element(root_el);
    Ok(Document { root })
}

pub(crate) fn parse_model_from_xml(xml_text: &str) -> VaultResult<Element> {
    let doc = parse_safe_xml(xml_text, Some("KeePassFile"))?;
    Ok(doc.root)
}
