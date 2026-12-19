//! 外部数据迁移导入器：Bitwarden JSON、Chrome/通用 CSV（RFC 4180）与 KeePass 2.x XML（防 XXE）。

use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::xml::{parse_safe_xml, Element};
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum ImportSourceFormat {
    BitwardenJson,
    ChromeCsv,
    GenericCsv,
    KeepassXml,
}

impl ImportSourceFormat {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::BitwardenJson => "bitwarden-json",
            Self::ChromeCsv => "chrome-csv",
            Self::GenericCsv => "generic-csv",
            Self::KeepassXml => "keepass-xml",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ImportedCustomField {
    pub key: String,
    pub value: String,
    pub protected: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ImportedEntryDraft {
    pub title: String,
    pub username: String,
    pub password: String,
    pub url: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub additional_urls: Option<Vec<String>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub notes: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub totp_uri: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub group_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tags: Option<Vec<String>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub custom_fields: Option<Vec<ImportedCustomField>>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportParseResult {
    pub format: ImportSourceFormat,
    pub entries: Vec<ImportedEntryDraft>,
    pub skipped_count: usize,
    pub warnings: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImportFormatHint {
    Auto,
    BitwardenJson,
    ChromeCsv,
    GenericCsv,
    KeePassXml,
}

fn value_to_string(v: Option<&Value>) -> String {
    match v {
        None | Some(Value::Null) => String::new(),
        Some(Value::String(s)) => s.clone(),
        Some(Value::Number(n)) => n.to_string(),
        Some(Value::Bool(b)) => b.to_string(),
        Some(other) => other.to_string(),
    }
}

fn value_to_number(v: Option<&Value>) -> Option<i64> {
    match v {
        Some(Value::Number(n)) => n.as_i64().or_else(|| n.as_f64().map(|f| f as i64)),
        Some(Value::String(s)) => s.trim().parse::<i64>().ok(),
        Some(Value::Bool(b)) => Some(if *b { 1 } else { 0 }),
        _ => None,
    }
}

/// RFC 4180 CSV 解析（UTF-8 BOM、引号、"" 转义、字段内换行与 CRLF）。
pub fn parse_csv_rows(input: &str) -> Vec<Vec<String>> {
    let clean = input.strip_prefix('\u{feff}').unwrap_or(input);
    let chars: Vec<char> = clean.chars().collect();
    let mut rows = Vec::new();
    let mut row: Vec<String> = Vec::new();
    let mut cell = String::new();
    let mut in_quotes = false;
    let mut i = 0usize;
    while i < chars.len() {
        let ch = chars[i];
        if in_quotes {
            if ch == '"' {
                if chars.get(i + 1) == Some(&'"') {
                    cell.push('"');
                    i += 2;
                    continue;
                }
                in_quotes = false;
            } else {
                cell.push(ch);
            }
            i += 1;
            continue;
        }
        match ch {
            '"' => in_quotes = true,
            ',' => {
                row.push(std::mem::take(&mut cell));
            }
            '\r' => {
                if chars.get(i + 1) == Some(&'\n') {
                    i += 1;
                }
                row.push(std::mem::take(&mut cell));
                rows.push(std::mem::take(&mut row));
            }
            '\n' => {
                row.push(std::mem::take(&mut cell));
                rows.push(std::mem::take(&mut row));
            }
            other => cell.push(other),
        }
        i += 1;
    }
    if !cell.is_empty() || !row.is_empty() {
        row.push(cell);
        rows.push(row);
    }
    rows
}

fn parse_bitwarden_json(raw: &str) -> VaultResult<ImportParseResult> {
    let trimmed = raw.strip_prefix('\u{feff}').unwrap_or(raw);
    let parsed: Value = serde_json::from_str(trimmed).map_err(|err| {
        VaultError::new(
            ErrorCode::InvalidFile,
            format!("Bitwarden JSON 解析失败：{err}"),
        )
    })?;
    let obj = parsed.as_object().ok_or_else(|| {
        VaultError::new(
            ErrorCode::InvalidFile,
            "无效的 Bitwarden JSON 格式：缺少 items 数组。",
        )
    })?;
    let items = obj.get("items").and_then(Value::as_array).ok_or_else(|| {
        VaultError::new(
            ErrorCode::InvalidFile,
            "无效的 Bitwarden JSON 格式：缺少 items 数组。",
        )
    })?;
    let mut folder_map: std::collections::HashMap<String, String> =
        std::collections::HashMap::new();
    if let Some(folders) = obj.get("folders").and_then(Value::as_array) {
        for folder in folders {
            let id = folder
                .get("id")
                .map(|v| value_to_string(Some(v)))
                .unwrap_or_default();
            let name = folder
                .get("name")
                .map(|v| value_to_string(Some(v)))
                .unwrap_or_default();
            if !id.is_empty() && !name.is_empty() {
                folder_map.insert(id, name);
            }
        }
    }
    let mut entries = Vec::new();
    let mut skipped_count = 0usize;
    let mut warnings = Vec::new();
    for item in items {
        let item_obj = item.as_object();
        let type_num = value_to_number(item.get("type")).unwrap_or(1);
        let name = item
            .get("name")
            .map(|v| value_to_string(Some(v)))
            .unwrap_or_default();
        let title = if name.trim().is_empty() {
            "未命名条目".to_string()
        } else {
            name.trim().to_string()
        };
        let _ = item_obj;
        let notes = item
            .get("notes")
            .and_then(Value::as_str)
            .map(str::to_string);
        let group_name = item
            .get("folderId")
            .and_then(Value::as_str)
            .and_then(|id| folder_map.get(id).cloned());
        let tags = if item.get("favorite").and_then(Value::as_bool) == Some(true) {
            Some(vec!["favorite".to_string()])
        } else {
            None
        };
        let mut custom_fields = Vec::new();
        if let Some(fields) = item.get("fields").and_then(Value::as_array) {
            for field in fields {
                let key = field
                    .get("name")
                    .map(|v| value_to_string(Some(v)))
                    .unwrap_or_default();
                let key = key.trim().to_string();
                if key.is_empty() {
                    continue;
                }
                custom_fields.push(ImportedCustomField {
                    key,
                    value: field
                        .get("value")
                        .map(|v| value_to_string(Some(v)))
                        .unwrap_or_default(),
                    protected: value_to_number(field.get("type")) == Some(1),
                });
            }
        }
        let custom_opt = if custom_fields.is_empty() {
            None
        } else {
            Some(custom_fields)
        };
        if type_num == 1 {
            if let Some(login) = item.get("login").and_then(Value::as_object) {
                let uris: Vec<String> = login
                    .get("uris")
                    .and_then(Value::as_array)
                    .map(|arr| {
                        arr.iter()
                            .map(|u| {
                                u.get("uri")
                                    .map(|v| value_to_string(Some(v)))
                                    .unwrap_or_default()
                                    .trim()
                                    .to_string()
                            })
                            .filter(|s| !s.is_empty())
                            .collect()
                    })
                    .unwrap_or_default();
                let additional_urls = if uris.len() > 1 {
                    Some(uris[1..].to_vec())
                } else {
                    None
                };
                let totp_uri = login
                    .get("totp")
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string);
                entries.push(ImportedEntryDraft {
                    title,
                    username: login
                        .get("username")
                        .map(|v| value_to_string(Some(v)))
                        .unwrap_or_default(),
                    password: login
                        .get("password")
                        .map(|v| value_to_string(Some(v)))
                        .unwrap_or_default(),
                    url: uris.first().cloned().unwrap_or_default(),
                    additional_urls,
                    notes: notes.clone(),
                    totp_uri,
                    group_name: group_name.clone(),
                    tags: tags.clone(),
                    custom_fields: custom_opt.clone(),
                });
            } else {
                skipped_count += 1;
                warnings.push(format!("跳过暂不支持的 Bitwarden 条目类型 (1)：{title}"));
            }
        } else if type_num == 2 {
            entries.push(ImportedEntryDraft {
                title,
                username: String::new(),
                password: String::new(),
                url: String::new(),
                additional_urls: None,
                notes,
                totp_uri: None,
                group_name,
                tags,
                custom_fields: custom_opt,
            });
        } else {
            skipped_count += 1;
            warnings.push(format!(
                "跳过暂不支持的 Bitwarden 条目类型 ({type_num})：{title}"
            ));
        }
    }
    Ok(ImportParseResult {
        format: ImportSourceFormat::BitwardenJson,
        entries,
        skipped_count,
        warnings,
    })
}

fn parse_csv_import(raw: &str, hint: Option<ImportSourceFormat>) -> VaultResult<ImportParseResult> {
    let rows = parse_csv_rows(raw);
    if rows.len() < 2 {
        let format = if hint == Some(ImportSourceFormat::ChromeCsv) {
            ImportSourceFormat::ChromeCsv
        } else {
            ImportSourceFormat::GenericCsv
        };
        return Ok(ImportParseResult {
            format,
            entries: Vec::new(),
            skipped_count: 0,
            warnings: vec!["CSV 文件缺少数据行。".to_string()],
        });
    }
    let headers: Vec<String> = rows[0].iter().map(|h| h.trim().to_lowercase()).collect();
    let find_col = |aliases: &[&str]| -> Option<usize> {
        headers.iter().position(|h| aliases.iter().any(|a| a == h))
    };
    let title_col = find_col(&[
        "name", "title", "account", "service", "site", "标题", "名称",
    ]);
    let url_col = find_col(&["url", "website", "login_uri", "uri", "origin_url", "网址"]);
    let user_col = find_col(&[
        "username",
        "login_username",
        "email",
        "user",
        "用户名",
        "账号",
    ]);
    let pass_col = find_col(&["password", "login_password", "pass", "密码"]);
    let note_col = find_col(&["note", "notes", "extra", "comment", "备注"]);
    let totp_col = find_col(&["totp", "login_totp", "otp", "2fa"]);
    let group_col = find_col(&["group", "folder", "grouping", "category", "分组"]);
    let tags_col = find_col(&["tags", "tag", "标签"]);

    let is_chrome = hint == Some(ImportSourceFormat::ChromeCsv)
        || (headers.iter().any(|h| h == "name")
            && headers.iter().any(|h| h == "url")
            && headers.iter().any(|h| h == "username")
            && headers.iter().any(|h| h == "password"));

    let mut entries = Vec::new();
    let mut skipped_count = 0usize;
    for cols in rows.iter().skip(1) {
        if cols.iter().all(|c| c.trim().is_empty()) {
            skipped_count += 1;
            continue;
        }
        let get = |idx: Option<usize>| -> String {
            idx.and_then(|i| cols.get(i))
                .map(|s| s.trim().to_string())
                .unwrap_or_default()
        };
        let get_raw = |idx: Option<usize>| -> String {
            idx.and_then(|i| cols.get(i)).cloned().unwrap_or_default()
        };
        let url = get(url_col);
        let username = get(user_col);
        let password = get_raw(pass_col);
        let title_trimmed = get(title_col);
        let url_host = url
            .strip_prefix("https://")
            .or_else(|| url.strip_prefix("http://"))
            .unwrap_or(&url)
            .split('/')
            .next()
            .unwrap_or("")
            .to_string();
        let title = if !title_trimmed.is_empty() {
            title_trimmed
        } else if !url_host.is_empty() {
            url_host
        } else if !username.is_empty() {
            username.clone()
        } else {
            "未命名条目".to_string()
        };
        let notes = {
            let raw_note = get_raw(note_col);
            let trimmed = raw_note.trim();
            if trimmed.is_empty() {
                None
            } else {
                Some(trimmed.to_string())
            }
        };
        let totp_uri = {
            let v = get(totp_col);
            if v.is_empty() {
                None
            } else {
                Some(v)
            }
        };
        let group_name = {
            let v = get(group_col);
            if v.is_empty() {
                None
            } else {
                Some(v)
            }
        };
        let tags = {
            let raw_tags = get(tags_col);
            if raw_tags.is_empty() {
                None
            } else {
                let parsed: Vec<String> = raw_tags
                    .split([',', ';', '，', '；'])
                    .map(|t| t.trim().to_string())
                    .filter(|t| !t.is_empty())
                    .collect();
                if parsed.is_empty() {
                    None
                } else {
                    Some(parsed)
                }
            }
        };
        if title.is_empty() && username.is_empty() && password.is_empty() && url.is_empty() {
            skipped_count += 1;
            continue;
        }
        entries.push(ImportedEntryDraft {
            title,
            username,
            password,
            url,
            additional_urls: None,
            notes,
            totp_uri,
            group_name,
            tags,
            custom_fields: None,
        });
    }
    Ok(ImportParseResult {
        format: if is_chrome {
            ImportSourceFormat::ChromeCsv
        } else {
            ImportSourceFormat::GenericCsv
        },
        entries,
        skipped_count,
        warnings: Vec::new(),
    })
}

fn parse_keepass_xml(raw: &str) -> VaultResult<ImportParseResult> {
    let doc = parse_safe_xml(raw, None)?;
    let root_el = doc.root.first_child("Root").ok_or_else(|| {
        VaultError::new(
            ErrorCode::InvalidFile,
            "无效的 KeePass XML：缺少 Root/Group 结构。",
        )
    })?;
    let root_group = root_el.first_child("Group").ok_or_else(|| {
        VaultError::new(
            ErrorCode::InvalidFile,
            "无效的 KeePass XML：缺少 Root/Group 结构。",
        )
    })?;
    let mut entries = Vec::new();
    fn walk(group_el: &Element, path_prefix: &str, entries: &mut Vec<ImportedEntryDraft>) {
        let standard_keys = ["Title", "UserName", "Password", "URL", "Notes", "otp"];
        let g_name = group_el.child_text("Name").trim().to_string();
        let cur_path = if path_prefix.is_empty() {
            g_name.clone()
        } else {
            format!("{path_prefix}/{g_name}")
        };
        let is_extra_url_key = |key: &str| -> bool {
            let lower = key.to_ascii_lowercase();
            if lower == "kp2a_url" {
                return true;
            }
            if let Some(rest) = lower.strip_prefix("kp2a_url_") {
                return !rest.is_empty() && rest.chars().all(|c| c.is_ascii_digit());
            }
            if let Some(rest) = lower.strip_prefix("url_") {
                return !rest.is_empty() && rest.chars().all(|c| c.is_ascii_digit());
            }
            false
        };
        for entry_el in group_el.children_named("Entry") {
            let mut title = String::new();
            let mut username = String::new();
            let mut password = String::new();
            let mut url = String::new();
            let mut notes = String::new();
            let mut totp_uri = String::new();
            let mut additional_urls = Vec::new();
            let mut custom_fields = Vec::new();
            for str_el in entry_el.children_named("String") {
                let key = str_el.child_text("Key").trim().to_string();
                let Some(val_el) = str_el.first_child("Value") else {
                    continue;
                };
                let val = val_el.text_content();
                let is_prot = val_el
                    .attr("Protected")
                    .is_some_and(|v| v.eq_ignore_ascii_case("true"));
                if key.is_empty() {
                    continue;
                }
                match key.as_str() {
                    "Title" => title = val,
                    "UserName" => username = val,
                    "Password" => password = val,
                    "URL" => url = val,
                    "Notes" => notes = val,
                    "otp" => totp_uri = val.trim().to_string(),
                    _ if is_extra_url_key(&key) => {
                        let trimmed = val.trim().to_string();
                        if !trimmed.is_empty() {
                            additional_urls.push(trimmed);
                        }
                    }
                    _ if !standard_keys.contains(&key.as_str()) => {
                        custom_fields.push(ImportedCustomField {
                            key,
                            value: val,
                            protected: is_prot,
                        });
                    }
                    _ => {}
                }
            }
            let tags_raw = entry_el.child_text("Tags").trim().to_string();
            let tags = if tags_raw.is_empty() {
                None
            } else {
                let parsed: Vec<String> = tags_raw
                    .split([';', ','])
                    .map(|t| t.trim().to_string())
                    .filter(|t| !t.is_empty())
                    .collect();
                if parsed.is_empty() {
                    None
                } else {
                    Some(parsed)
                }
            };
            entries.push(ImportedEntryDraft {
                title: if title.trim().is_empty() {
                    "未命名条目".to_string()
                } else {
                    title.trim().to_string()
                },
                username,
                password,
                url,
                additional_urls: if additional_urls.is_empty() {
                    None
                } else {
                    Some(additional_urls)
                },
                notes: if notes.is_empty() { None } else { Some(notes) },
                totp_uri: if totp_uri.is_empty() {
                    None
                } else {
                    Some(totp_uri)
                },
                group_name: if path_prefix.is_empty() {
                    None
                } else {
                    Some(g_name.clone())
                },
                tags,
                custom_fields: if custom_fields.is_empty() {
                    None
                } else {
                    Some(custom_fields)
                },
            });
        }
        for sub in group_el.children_named("Group") {
            walk(sub, &cur_path, entries);
        }
    }
    walk(root_group, "", &mut entries);
    Ok(ImportParseResult {
        format: ImportSourceFormat::KeepassXml,
        entries,
        skipped_count: 0,
        warnings: Vec::new(),
    })
}

pub fn parse_external_import(
    content: &str,
    format_hint: ImportFormatHint,
) -> VaultResult<ImportParseResult> {
    let trimmed = content.strip_prefix('\u{feff}').unwrap_or(content).trim();
    if trimmed.is_empty() {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "导入文件内容为空。",
        ));
    }
    match format_hint {
        ImportFormatHint::BitwardenJson => parse_bitwarden_json(trimmed),
        ImportFormatHint::KeePassXml => parse_keepass_xml(trimmed),
        ImportFormatHint::ChromeCsv => {
            parse_csv_import(trimmed, Some(ImportSourceFormat::ChromeCsv))
        }
        ImportFormatHint::GenericCsv => {
            parse_csv_import(trimmed, Some(ImportSourceFormat::GenericCsv))
        }
        ImportFormatHint::Auto => {
            if trimmed.starts_with('{') {
                parse_bitwarden_json(trimmed)
            } else if trimmed.starts_with('<') {
                parse_keepass_xml(trimmed)
            } else {
                parse_csv_import(trimmed, None)
            }
        }
    }
}
