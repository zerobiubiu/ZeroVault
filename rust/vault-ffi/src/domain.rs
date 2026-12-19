//! 阶段 3 所需的粗粒度可变命令：条目/分组/历史/附件/加密设置/导入/合并/生成器。
//! 列表与搜索仍只返回无密摘要；明文只在按需读取时跨界，且不进入列表 DTO。

use crate::errors::FfiError;
use crate::session::{VaultSession, MAX_CHUNK_BYTES, MAX_VAULT_FILE_BYTES};
use crate::types::{
    FfiAttachmentMeta, FfiCipher, FfiCredentials, FfiEntrySummary, FfiGroup, FfiKdbxVersion,
    FfiKdfType, FfiPrecomputedKey,
};
use std::sync::{Arc, Mutex};
use vault_core::{
    can_disable_charset, evaluate_passphrase_strength, evaluate_password_strength,
    generate_keyfile_v2, generate_passphrase as core_generate_passphrase,
    generate_password as core_generate_password, generate_pin as core_generate_pin,
    parse_external_import, parse_propfind_multistatus, parse_totp_input, ImportFormatHint,
    ParseTotpInputOptions, PassphraseGeneratorOptions, PasswordGeneratorOptions, TotpAlgorithm,
    TotpEncoder, TotpSecretEncoding, VaultCryptoSettingsPatch, VaultEntryInput, VaultEntrySummary,
    VaultFieldPatch, VaultGroupInput,
};
use zeroize::Zeroize;

fn edit(detail: impl Into<String>) -> FfiError {
    FfiError::InvalidEdit {
        detail: detail.into(),
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiFieldPatch {
    pub key: String,
    pub value: Option<String>,
    pub protected: Option<bool>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiEntryInput {
    pub id: Option<String>,
    pub group_id: Option<String>,
    pub title: String,
    pub username: String,
    pub url: String,
    pub notes: Option<String>,
    pub icon_id: Option<i32>,
    pub tags: Option<Vec<String>>,
    pub password: Option<String>,
    pub totp_uri: Option<String>,
    pub expires: Option<bool>,
    pub expiry_time: Option<String>,
    pub custom_fields: Option<Vec<FfiFieldPatch>>,
}

impl FfiEntryInput {
    fn into_core(self) -> VaultEntryInput {
        VaultEntryInput {
            id: self.id,
            group_id: self.group_id,
            title: self.title,
            username: self.username,
            url: self.url,
            notes: self.notes,
            icon_id: self.icon_id,
            tags: self.tags,
            password: self.password,
            totp_uri: self.totp_uri,
            expires: self.expires,
            expiry_time: self.expiry_time,
            custom_fields: self.custom_fields.map(|fields| {
                fields
                    .into_iter()
                    .map(|field| VaultFieldPatch {
                        key: field.key,
                        value: field.value,
                        protected: field.protected,
                    })
                    .collect()
            }),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCustomField {
    pub key: String,
    pub protected: bool,
    pub value: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiHistorySnapshot {
    pub index: u32,
    pub title: String,
    pub username: String,
    pub url: String,
    pub modified_at: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiHistoryDetail {
    pub index: u32,
    pub title: String,
    pub username: String,
    pub password: String,
    pub url: String,
    pub notes: String,
    pub custom_fields: Vec<FfiCustomField>,
    pub modified_at: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiEntryDetail {
    pub summary: FfiEntrySummary,
    pub notes: String,
    pub custom_fields: Vec<FfiCustomField>,
    pub attachments: Vec<FfiAttachmentMeta>,
    pub history: Vec<FfiHistorySnapshot>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiGroupInput {
    pub id: Option<String>,
    pub parent_id: Option<String>,
    pub name: String,
    pub notes: Option<String>,
    pub icon_id: Option<i32>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCryptoSettings {
    pub version: FfiKdbxVersion,
    pub cipher: FfiCipher,
    pub kdf: FfiKdfType,
    pub kdf_iterations: Option<u64>,
    pub kdf_memory_kib: Option<u64>,
    pub kdf_parallelism: Option<u32>,
    pub aes_rounds: Option<u64>,
}

#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct FfiCryptoPatch {
    pub target_version: Option<FfiKdbxVersion>,
    pub cipher: Option<FfiCipher>,
    pub kdf: Option<FfiKdfType>,
    pub kdf_iterations: Option<u64>,
    pub kdf_memory_kib: Option<u64>,
    pub kdf_parallelism: Option<u32>,
    pub aes_rounds: Option<u64>,
}

impl FfiCryptoPatch {
    fn into_core(self) -> VaultCryptoSettingsPatch {
        VaultCryptoSettingsPatch {
            target_version: self.target_version.map(FfiKdbxVersion::to_core),
            cipher: self.cipher.map(FfiCipher::to_core),
            kdf: self.kdf.map(FfiKdfType::to_core),
            kdf_iterations: self.kdf_iterations,
            kdf_memory_kib: self.kdf_memory_kib,
            kdf_parallelism: self.kdf_parallelism,
            aes_rounds: self.aes_rounds,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiMergeReport {
    pub added_groups: u32,
    pub added_entries: u32,
    pub updated_entries: u32,
    pub deleted_entries: u32,
    pub preserved_history_snapshots: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiImportHint {
    Auto,
    BitwardenJson,
    ChromeCsv,
    GenericCsv,
    KeePassXml,
}

impl FfiImportHint {
    fn into_core(self) -> ImportFormatHint {
        match self {
            Self::Auto => ImportFormatHint::Auto,
            Self::BitwardenJson => ImportFormatHint::BitwardenJson,
            Self::ChromeCsv => ImportFormatHint::ChromeCsv,
            Self::GenericCsv => ImportFormatHint::GenericCsv,
            Self::KeePassXml => ImportFormatHint::KeePassXml,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiImportReport {
    pub format: String,
    pub imported: u32,
    pub skipped: u32,
    pub warnings: Vec<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiConflictDiff {
    pub local_added: Vec<String>,
    pub local_modified: Vec<String>,
    pub local_deleted: Vec<String>,
    pub remote_added: Vec<String>,
    pub remote_modified: Vec<String>,
    pub remote_deleted: Vec<String>,
    pub concurrent_modified: Vec<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPasswordOptions {
    pub length: u32,
    pub uppercase: bool,
    pub lowercase: bool,
    pub digits: bool,
    pub symbols: bool,
    pub exclude_ambiguous: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPassphraseOptions {
    pub word_count: u32,
    pub separator: String,
    pub capitalize: bool,
    pub include_number: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiStrengthReport {
    pub score: u32,
    pub entropy_bits: u32,
    pub level: String,
    pub label: String,
    pub warnings: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiTotpEncoding {
    Auto,
    Base32,
    Base64,
    Hex,
    Utf8,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTotpParseOptions {
    pub encoding: FfiTotpEncoding,
    pub algorithm: Option<String>,
    pub digits: Option<u32>,
    pub period: Option<u32>,
    pub steam: bool,
    pub fallback_issuer: Option<String>,
    pub fallback_account: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiParsedTotp {
    pub uri: String,
    pub issuer: String,
    pub account: String,
    pub source_format: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiWebDavItem {
    pub href: String,
    pub url: String,
    pub name: String,
    pub is_directory: bool,
    pub size: Option<u64>,
    pub etag: Option<String>,
    pub last_modified: Option<String>,
}

fn summary_to_core(summary: FfiEntrySummary) -> VaultEntrySummary {
    VaultEntrySummary {
        id: summary.id,
        group_id: summary.group_id,
        group_path: summary.group_path,
        title: summary.title,
        username: summary.username,
        url: summary.url,
        icon_id: summary.icon_id,
        tags: summary.tags,
        has_password: summary.has_password,
        has_totp: summary.has_totp,
        has_attachments: summary.has_attachments,
        expires: summary.expires,
        expiry_time: summary.expiry_time,
        is_expired: summary.is_expired,
        recycled: summary.recycled,
        created_at: summary.created_at,
        modified_at: summary.modified_at,
    }
}

fn as_u32(value: usize) -> u32 {
    u32::try_from(value).unwrap_or(u32::MAX)
}

#[uniffi::export]
impl VaultSession {
    pub fn is_dirty(&self) -> Result<bool, FfiError> {
        self.with_vault(|vault| Ok(vault.is_dirty()))
    }

    pub fn entry_detail(&self, entry_id: String) -> Result<FfiEntryDetail, FfiError> {
        self.with_vault(|vault| {
            let detail = vault.get_entry(&entry_id).map_err(FfiError::from)?;
            Ok(FfiEntryDetail {
                summary: FfiEntrySummary::from_core(detail.summary),
                notes: detail.notes,
                custom_fields: detail
                    .custom_fields
                    .into_iter()
                    .map(|field| FfiCustomField {
                        key: field.key,
                        protected: field.protected,
                        value: field.value,
                    })
                    .collect(),
                attachments: detail
                    .attachments
                    .into_iter()
                    .map(|att| FfiAttachmentMeta {
                        id: att.id,
                        name: att.name,
                        size: att.size as u64,
                    })
                    .collect(),
                history: detail
                    .history
                    .into_iter()
                    .map(|item| FfiHistorySnapshot {
                        index: as_u32(item.index),
                        title: item.title,
                        username: item.username,
                        url: item.url,
                        modified_at: item.modified_at,
                    })
                    .collect(),
            })
        })
    }

    pub fn upsert_entry(&self, input: FfiEntryInput) -> Result<FfiEntrySummary, FfiError> {
        self.with_vault_mut(|vault| {
            let summary = vault
                .upsert_entry(&input.into_core())
                .map_err(FfiError::from)?;
            Ok(FfiEntrySummary::from_core(summary))
        })
    }

    pub fn delete_entry(&self, entry_id: String, permanent: bool) -> Result<(), FfiError> {
        self.with_vault_mut(|vault| {
            vault
                .delete_entry(&entry_id, permanent)
                .map_err(FfiError::from)
        })
    }

    pub fn restore_entry(
        &self,
        entry_id: String,
        target_group_id: Option<String>,
    ) -> Result<FfiEntrySummary, FfiError> {
        self.with_vault_mut(|vault| {
            let summary = vault
                .restore_entry(&entry_id, target_group_id.as_deref())
                .map_err(FfiError::from)?;
            Ok(FfiEntrySummary::from_core(summary))
        })
    }

    pub fn clone_entry(&self, entry_id: String) -> Result<FfiEntrySummary, FfiError> {
        self.with_vault_mut(|vault| {
            let summary = vault.clone_entry(&entry_id).map_err(FfiError::from)?;
            Ok(FfiEntrySummary::from_core(summary))
        })
    }

    pub fn upsert_group(&self, input: FfiGroupInput) -> Result<FfiGroup, FfiError> {
        self.with_vault_mut(|vault| {
            let group = vault
                .upsert_group(&VaultGroupInput {
                    id: input.id,
                    parent_id: input.parent_id,
                    name: input.name,
                    notes: input.notes,
                    icon_id: input.icon_id,
                })
                .map_err(FfiError::from)?;
            Ok(FfiGroup::from_core(group))
        })
    }

    pub fn delete_group(&self, group_id: String, permanent: bool) -> Result<(), FfiError> {
        self.with_vault_mut(|vault| {
            vault
                .delete_group(&group_id, permanent)
                .map_err(FfiError::from)
        })
    }

    pub fn empty_recycle_bin(&self) -> Result<u32, FfiError> {
        self.with_vault_mut(|vault| {
            let count = vault.empty_recycle_bin().map_err(FfiError::from)?;
            Ok(as_u32(count))
        })
    }

    pub fn add_attachment(
        &self,
        entry_id: String,
        name: String,
        data: Vec<u8>,
    ) -> Result<FfiAttachmentMeta, FfiError> {
        if data.len() > 8 * 1024 * 1024 {
            return Err(FfiError::ResourceLimit {
                detail: "单个附件不能超过 8 MiB。".to_string(),
            });
        }
        self.with_vault_mut(|vault| {
            let meta = vault
                .add_attachment(&entry_id, &name, &data)
                .map_err(FfiError::from)?;
            Ok(FfiAttachmentMeta {
                id: meta.id,
                name: meta.name,
                size: meta.size as u64,
            })
        })
    }

    pub fn remove_attachment(
        &self,
        entry_id: String,
        attachment_id: String,
    ) -> Result<(), FfiError> {
        self.with_vault_mut(|vault| {
            vault
                .remove_attachment(&entry_id, &attachment_id)
                .map_err(FfiError::from)
        })
    }

    pub fn read_history(
        &self,
        entry_id: String,
        index: u32,
        reveal_password: bool,
    ) -> Result<FfiHistoryDetail, FfiError> {
        self.with_vault(|vault| {
            let detail = vault
                .read_history_entry(&entry_id, index as usize)
                .map_err(FfiError::from)?;
            Ok(FfiHistoryDetail {
                index: as_u32(detail.index),
                title: detail.title,
                username: detail.username,
                password: if reveal_password {
                    detail.password
                } else {
                    String::new()
                },
                url: detail.url,
                notes: detail.notes,
                custom_fields: detail
                    .custom_fields
                    .into_iter()
                    .map(|field| FfiCustomField {
                        key: field.key,
                        protected: field.protected,
                        value: if field.protected && !reveal_password {
                            None
                        } else {
                            Some(field.value)
                        },
                    })
                    .collect(),
                modified_at: detail.modified_at,
            })
        })
    }

    pub fn restore_history(
        &self,
        entry_id: String,
        index: u32,
    ) -> Result<FfiEntrySummary, FfiError> {
        self.with_vault_mut(|vault| {
            let summary = vault
                .restore_history_snapshot(&entry_id, index as usize)
                .map_err(FfiError::from)?;
            Ok(FfiEntrySummary::from_core(summary))
        })
    }

    pub fn delete_history(&self, entry_id: String, index: u32) -> Result<(), FfiError> {
        self.with_vault_mut(|vault| {
            vault
                .delete_history_snapshot(&entry_id, index as usize)
                .map_err(FfiError::from)
        })
    }

    pub fn clear_history(&self, entry_id: Option<String>) -> Result<u32, FfiError> {
        self.with_vault_mut(|vault| {
            let count = vault
                .clear_history(entry_id.as_deref())
                .map_err(FfiError::from)?;
            Ok(as_u32(count))
        })
    }

    pub fn crypto_settings(&self) -> Result<FfiCryptoSettings, FfiError> {
        self.with_vault(|vault| {
            let settings = vault.get_cryptosettings().map_err(FfiError::from)?;
            Ok(FfiCryptoSettings {
                version: FfiKdbxVersion::from_core(settings.version),
                cipher: FfiCipher::from_core(settings.cipher),
                kdf: FfiKdfType::from_core(settings.kdf),
                kdf_iterations: settings.kdf_iterations,
                kdf_memory_kib: settings.kdf_memory_kib,
                kdf_parallelism: settings.kdf_parallelism,
                aes_rounds: settings.aes_rounds,
            })
        })
    }

    pub fn update_crypto_settings(&self, patch: FfiCryptoPatch) -> Result<(), FfiError> {
        self.with_vault_mut(|vault| {
            vault
                .update_cryptosettings(&patch.into_core())
                .map_err(FfiError::from)
        })
    }

    pub fn change_credentials(&self, credentials: FfiCredentials) -> Result<(), FfiError> {
        self.with_vault_mut(|vault| {
            vault
                .change_credentials(&credentials.into_core(None))
                .map_err(FfiError::from)
        })
    }

    pub fn credentials_match(
        &self,
        credentials: FfiCredentials,
        precomputed_key: Option<FfiPrecomputedKey>,
    ) -> Result<bool, FfiError> {
        self.with_vault(|vault| {
            vault
                .credentials_match(&credentials.into_core(precomputed_key))
                .map_err(FfiError::from)
        })
    }

    pub fn import_text(
        &self,
        content: String,
        hint: FfiImportHint,
    ) -> Result<FfiImportReport, FfiError> {
        self.with_vault_mut(|vault| {
            let parsed =
                parse_external_import(&content, hint.into_core()).map_err(FfiError::from)?;
            let mut named_groups: std::collections::HashMap<String, String> = vault
                .list_groups()
                .map_err(FfiError::from)?
                .into_iter()
                .map(|group| (group.name, group.id))
                .collect();
            let mut imported = 0u32;
            for draft in parsed.entries {
                let group_id = match draft
                    .group_name
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                {
                    None => None,
                    Some(name) => {
                        if let Some(existing) = named_groups.get(name) {
                            Some(existing.clone())
                        } else {
                            let created = vault
                                .upsert_group(&VaultGroupInput {
                                    id: None,
                                    parent_id: None,
                                    name: name.to_string(),
                                    notes: None,
                                    icon_id: None,
                                })
                                .map_err(FfiError::from)?;
                            named_groups.insert(name.to_string(), created.id.clone());
                            Some(created.id)
                        }
                    }
                };
                let mut fields = Vec::new();
                if let Some(urls) = &draft.additional_urls {
                    for (index, url) in urls.iter().enumerate() {
                        fields.push(VaultFieldPatch {
                            key: format!("KP2A_URL_{}", index + 1),
                            value: Some(url.clone()),
                            protected: Some(false),
                        });
                    }
                }
                if let Some(custom) = &draft.custom_fields {
                    for field in custom {
                        fields.push(VaultFieldPatch {
                            key: field.key.clone(),
                            value: Some(field.value.clone()),
                            protected: Some(field.protected),
                        });
                    }
                }
                vault
                    .upsert_entry(&VaultEntryInput {
                        id: None,
                        group_id,
                        title: draft.title,
                        username: draft.username,
                        url: draft.url,
                        notes: draft.notes,
                        icon_id: None,
                        tags: draft.tags,
                        password: Some(draft.password),
                        totp_uri: draft.totp_uri,
                        expires: None,
                        expiry_time: None,
                        custom_fields: if fields.is_empty() {
                            None
                        } else {
                            Some(fields)
                        },
                    })
                    .map_err(FfiError::from)?;
                imported += 1;
            }
            Ok(FfiImportReport {
                format: parsed.format.as_str().to_string(),
                imported,
                skipped: as_u32(parsed.skipped_count),
                warnings: parsed.warnings,
            })
        })
    }

    pub fn reload_private(&self, app_root: String, relative_path: String) -> Result<(), FfiError> {
        let bytes = crate::session::read_private_bytes(&app_root, &relative_path)?;
        self.with_vault_mut(|vault| vault.reload_from_bytes(&bytes).map_err(FfiError::from))
    }

    pub fn begin_external_merge(&self, credentials: FfiCredentials) -> Arc<ExternalMergeBuilder> {
        Arc::new(ExternalMergeBuilder {
            state: Mutex::new(MergeBuf {
                credentials,
                bytes: Vec::new(),
                finished: false,
            }),
        })
    }
}

struct MergeBuf {
    credentials: FfiCredentials,
    bytes: Vec<u8>,
    finished: bool,
}

impl Drop for MergeBuf {
    fn drop(&mut self) {
        self.bytes.zeroize();
        if let Some(file) = &mut self.credentials.key_file {
            file.zeroize();
        }
        if let Some(password) = &mut self.credentials.password {
            password.zeroize();
        }
    }
}

/// 外部 KDBX 合并构建器：push_chunk 单次 ≤64KB，finish 时才并入已解锁会话。
#[derive(uniffi::Object)]
pub struct ExternalMergeBuilder {
    state: Mutex<MergeBuf>,
}

#[uniffi::export]
impl ExternalMergeBuilder {
    pub fn push_chunk(&self, chunk: Vec<u8>) -> Result<(), FfiError> {
        if chunk.len() > MAX_CHUNK_BYTES {
            return Err(FfiError::InvalidChunk {
                detail: format!("合并分块不能超过 {MAX_CHUNK_BYTES} 字节。"),
            });
        }
        let mut state = self
            .state
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if state.finished {
            return Err(FfiError::Closed {
                detail: "合并构建器已结束。".to_string(),
            });
        }
        if state.bytes.len() as u64 + chunk.len() as u64 > MAX_VAULT_FILE_BYTES {
            return Err(FfiError::ResourceLimit {
                detail: "待合并的 KDBX 超过 64 MiB 安全上限。".to_string(),
            });
        }
        state.bytes.extend_from_slice(&chunk);
        Ok(())
    }

    pub fn finish(&self, session: Arc<VaultSession>) -> Result<FfiMergeReport, FfiError> {
        let (bytes, credentials) = {
            let mut state = self
                .state
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            if state.finished {
                return Err(FfiError::Closed {
                    detail: "合并构建器已结束。".to_string(),
                });
            }
            state.finished = true;
            let bytes = std::mem::take(&mut state.bytes);
            let credentials = FfiCredentials {
                password: state.credentials.password.clone(),
                key_file: state.credentials.key_file.clone(),
            };
            (bytes, credentials)
        };
        session.with_vault_mut(|vault| {
            let merged = vault
                .merge_bytes(&bytes, &credentials.into_core(None))
                .map_err(FfiError::from)?;
            Ok(FfiMergeReport {
                added_groups: as_u32(merged.added_groups),
                added_entries: as_u32(merged.added_entries),
                updated_entries: as_u32(merged.updated_entries),
                deleted_entries: as_u32(merged.deleted_entries),
                preserved_history_snapshots: as_u32(merged.preserved_history_snapshots),
            })
        })
    }

    pub fn abort(&self) {
        if let Ok(mut state) = self.state.lock() {
            state.finished = true;
            state.bytes.zeroize();
        }
    }
}

#[uniffi::export]
pub fn generate_password(options: FfiPasswordOptions) -> Result<String, FfiError> {
    core_generate_password(&PasswordGeneratorOptions {
        length: options.length as usize,
        uppercase: options.uppercase,
        lowercase: options.lowercase,
        digits: options.digits,
        symbols: options.symbols,
        exclude_ambiguous: options.exclude_ambiguous,
    })
    .map_err(FfiError::from)
}

#[uniffi::export]
pub fn generate_passphrase(options: FfiPassphraseOptions) -> Result<String, FfiError> {
    core_generate_passphrase(&PassphraseGeneratorOptions {
        word_count: options.word_count as usize,
        separator: options.separator,
        capitalize: options.capitalize,
        include_number: options.include_number,
    })
    .map_err(FfiError::from)
}

#[uniffi::export]
pub fn generate_pin(length: u32) -> Result<String, FfiError> {
    core_generate_pin(length as usize).map_err(FfiError::from)
}

#[uniffi::export]
pub fn evaluate_password(password: String) -> FfiStrengthReport {
    let report = evaluate_password_strength(&password);
    FfiStrengthReport {
        score: report.score as u32,
        entropy_bits: report.entropy_bits,
        level: report.level.as_str().to_string(),
        label: report.label,
        warnings: report.warnings,
    }
}

#[uniffi::export]
pub fn evaluate_passphrase(options: FfiPassphraseOptions) -> Result<FfiStrengthReport, FfiError> {
    let report = evaluate_passphrase_strength(&PassphraseGeneratorOptions {
        word_count: options.word_count as usize,
        separator: options.separator,
        capitalize: options.capitalize,
        include_number: options.include_number,
    });
    Ok(FfiStrengthReport {
        score: report.score as u32,
        entropy_bits: report.entropy_bits,
        level: report.level.as_str().to_string(),
        label: report.label,
        warnings: report.warnings,
    })
}

#[uniffi::export]
pub fn can_disable_password_charset(options: FfiPasswordOptions, key: String) -> bool {
    can_disable_charset(
        &PasswordGeneratorOptions {
            length: options.length as usize,
            uppercase: options.uppercase,
            lowercase: options.lowercase,
            digits: options.digits,
            symbols: options.symbols,
            exclude_ambiguous: options.exclude_ambiguous,
        },
        &key,
    )
}

#[uniffi::export]
pub fn generate_keyfile_v2_bytes() -> Result<Vec<u8>, FfiError> {
    generate_keyfile_v2().map_err(FfiError::from)
}

#[uniffi::export]
pub fn parse_totp_entries(
    raw_input: String,
    options: FfiTotpParseOptions,
) -> Result<Vec<FfiParsedTotp>, FfiError> {
    let encoding = match options.encoding {
        FfiTotpEncoding::Auto => TotpSecretEncoding::Auto,
        FfiTotpEncoding::Base32 => TotpSecretEncoding::Base32,
        FfiTotpEncoding::Base64 => TotpSecretEncoding::Base64,
        FfiTotpEncoding::Hex => TotpSecretEncoding::Hex,
        FfiTotpEncoding::Utf8 => TotpSecretEncoding::Utf8,
    };
    let algorithm = match options.algorithm.as_deref() {
        None => None,
        Some("SHA1") => Some(TotpAlgorithm::Sha1),
        Some("SHA256") => Some(TotpAlgorithm::Sha256),
        Some("SHA512") => Some(TotpAlgorithm::Sha512),
        Some(other) => return Err(edit(format!("不支持的 TOTP 算法：{other}"))),
    };
    let parsed = parse_totp_input(
        &raw_input,
        &ParseTotpInputOptions {
            encoding: Some(encoding),
            algorithm,
            digits: options.digits.map(|value| value as u8),
            period: options.period,
            encoder: if options.steam {
                Some(TotpEncoder::Steam)
            } else {
                None
            },
            fallback_issuer: options.fallback_issuer,
            fallback_account: options.fallback_account,
        },
    )
    .map_err(edit)?;
    Ok(parsed
        .into_iter()
        .map(|item| FfiParsedTotp {
            uri: item.canonical_uri,
            issuer: item.config.issuer.unwrap_or_default(),
            account: item.config.account.unwrap_or_default(),
            source_format: item.source_format.as_str().to_string(),
        })
        .collect())
}

#[uniffi::export]
pub fn check_webdav_url(input: String, allow_insecure_http: bool) -> Result<String, FfiError> {
    vault_core::normalize_webdav_url(&input, allow_insecure_http).map_err(FfiError::from_storage)
}

#[uniffi::export]
pub fn parse_webdav_directory(
    xml_text: String,
    base_url: String,
    allow_insecure_http: bool,
) -> Result<Vec<FfiWebDavItem>, FfiError> {
    let items = parse_propfind_multistatus(&xml_text, &base_url, allow_insecure_http)
        .map_err(FfiError::from_storage)?;
    Ok(items
        .into_iter()
        .map(|item| FfiWebDavItem {
            href: item.href,
            url: item.url,
            name: item.name,
            is_directory: item.is_directory,
            size: item.size,
            etag: item.etag,
            last_modified: item.last_modified,
        })
        .collect())
}

#[uniffi::export]
pub fn conflict_title_diff(
    local: Vec<FfiEntrySummary>,
    remote: Vec<FfiEntrySummary>,
) -> FfiConflictDiff {
    let diff = vault_core::build_conflict_entry_diff(
        &local.into_iter().map(summary_to_core).collect::<Vec<_>>(),
        &remote.into_iter().map(summary_to_core).collect::<Vec<_>>(),
        None,
    );
    FfiConflictDiff {
        local_added: diff.local_added,
        local_modified: diff.local_modified,
        local_deleted: diff.local_deleted,
        remote_added: diff.remote_added,
        remote_modified: diff.remote_modified,
        remote_deleted: diff.remote_deleted,
        concurrent_modified: diff.concurrent_modified,
    }
}
