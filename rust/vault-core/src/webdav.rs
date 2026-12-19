//! WebDAV 安全边界纯逻辑：严格 URL 校验、Basic 认证头、强弱 ETag、重定向与 PROPFIND 解析。

use crate::crypto::sha256;
use crate::util::{to_base64, to_hex};
use crate::xml::{parse_safe_xml, Element};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StorageErrorCode {
    UnsafeUrl,
    InvalidState,
    AuthFailed,
    NotFound,
    Conflict,
    HttpError,
    RedirectBlocked,
    Network,
    InvalidResponse,
}

impl StorageErrorCode {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::UnsafeUrl => "unsafe-url",
            Self::InvalidState => "invalid-state",
            Self::AuthFailed => "auth-failed",
            Self::NotFound => "not-found",
            Self::Conflict => "conflict",
            Self::HttpError => "http-error",
            Self::RedirectBlocked => "redirect-blocked",
            Self::Network => "network",
            Self::InvalidResponse => "invalid-response",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StorageError {
    pub code: StorageErrorCode,
    pub message: String,
    pub http_status: Option<u16>,
}

impl StorageError {
    pub fn new(code: StorageErrorCode, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
            http_status: None,
        }
    }

    pub fn with_status(code: StorageErrorCode, message: impl Into<String>, status: u16) -> Self {
        Self {
            code,
            message: message.into(),
            http_status: Some(status),
        }
    }
}

impl std::fmt::Display for StorageError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code.as_str(), self.message)
    }
}

impl std::error::Error for StorageError {}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedHttpUrl {
    pub protocol: String,
    pub origin: String,
    pub pathname: String,
    pub href: String,
}

fn unsafe_url(message: impl Into<String>) -> StorageError {
    StorageError::new(StorageErrorCode::UnsafeUrl, message)
}

fn parse_webdav_url_strict(
    input: &str,
    allow_insecure_http: bool,
) -> Result<ParsedHttpUrl, StorageError> {
    let trimmed = input.trim();
    let Some(scheme_end) = trimmed.find("://") else {
        return Err(unsafe_url(
            "请输入有效的完整 WebDAV 地址（例如 https://dav.example.com/vault.kdbx）。",
        ));
    };
    let protocol_lower = trimmed[..scheme_end].to_ascii_lowercase();
    let protocol = match protocol_lower.as_str() {
        "http" => "http:".to_string(),
        "https" => "https:".to_string(),
        _ => {
            return Err(unsafe_url(
                "请输入有效的完整 WebDAV 地址（例如 https://dav.example.com/vault.kdbx）。",
            ))
        }
    };
    let rest = &trimmed[scheme_end + 3..];
    if protocol == "http:" && !allow_insecure_http {
        return Err(unsafe_url(
            "WebDAV 默认仅允许 HTTPS 连接；如确需连接局域网 HTTP 服务，请显式开启「允许非加密 HTTP」开关。",
        ));
    }
    if rest.contains('?') || rest.contains('#') {
        return Err(unsafe_url(
            "WebDAV 地址不得包含内嵌账号密码、查询参数或片段，请通过认证表单输入凭据。",
        ));
    }
    let (authority, raw_path) = match rest.find('/') {
        Some(idx) => (&rest[..idx], &rest[idx..]),
        None => (rest, "/"),
    };
    if authority.is_empty() {
        return Err(unsafe_url(
            "请输入有效的完整 WebDAV 地址（例如 https://dav.example.com/vault.kdbx）。",
        ));
    }
    if authority.contains('@') {
        return Err(unsafe_url(
            "WebDAV 地址不得包含内嵌账号密码、查询参数或片段，请通过认证表单输入凭据。",
        ));
    }
    if !authority
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'[' | b']' | b':' | b'-'))
    {
        return Err(unsafe_url("WebDAV 服务器主机名格式无效。"));
    }
    let normalized_authority = authority.to_ascii_lowercase();
    let origin = format!("{protocol}//{normalized_authority}");
    let href = format!("{origin}{raw_path}");
    Ok(ParsedHttpUrl {
        protocol,
        origin,
        pathname: raw_path.to_string(),
        href,
    })
}

pub fn normalize_webdav_url(
    input: &str,
    allow_insecure_http: bool,
) -> Result<String, StorageError> {
    parse_webdav_url_strict(input, allow_insecure_http).map(|u| u.href)
}

pub fn parse_webdav_url(
    input: &str,
    allow_insecure_http: bool,
) -> Result<ParsedHttpUrl, StorageError> {
    parse_webdav_url_strict(input, allow_insecure_http)
}

/// 强 ETag 判定：`"..."`，内部禁止空格、控制字符与双引号（按旧引擎逐字节规则）。
pub fn is_strong_etag(etag: Option<&str>) -> bool {
    let Some(raw) = etag else {
        return false;
    };
    let trimmed = raw.trim();
    let bytes = trimmed.as_bytes();
    if bytes.len() < 2 || bytes[0] != b'"' || bytes[bytes.len() - 1] != b'"' {
        return false;
    }
    bytes[1..bytes.len() - 1]
        .iter()
        .all(|&b| b == 0x21 || (0x23..=0x7e).contains(&b) || b >= 0x80)
}

pub fn parse_etag_header(raw: Option<&str>) -> Option<String> {
    let trimmed = raw?.trim();
    let candidate = trimmed.strip_prefix("W/").unwrap_or(trimmed);
    let bytes = candidate.as_bytes();
    if bytes.len() < 2 || bytes[0] != b'"' || bytes[bytes.len() - 1] != b'"' {
        return None;
    }
    if !bytes[1..bytes.len() - 1]
        .iter()
        .all(|&b| b == 0x21 || (0x23..=0x7e).contains(&b) || b >= 0x80)
    {
        return None;
    }
    Some(trimmed.to_string())
}

pub fn basic_auth_header(username: &str, password: &str) -> Result<String, StorageError> {
    if username.contains(':') {
        return Err(StorageError::new(
            StorageErrorCode::InvalidState,
            "WebDAV 用户名不能包含冒号 (:)。",
        ));
    }
    let raw = format!("{username}:{password}");
    Ok(format!("Basic {}", to_base64(raw.as_bytes())))
}

pub fn hash_bytes(bytes: &[u8]) -> String {
    to_hex(&sha256(bytes))
}

fn resolve_href_against_base(href: &str, base: &ParsedHttpUrl) -> Option<(String, String)> {
    let clean = href.trim();
    if clean.is_empty() {
        return None;
    }
    let lower = clean.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        let scheme_end = clean.find("://")?;
        let scheme = clean[..scheme_end].to_ascii_lowercase();
        let rest = &clean[scheme_end + 3..];
        let authority_end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
        let authority = &rest[..authority_end];
        if authority.is_empty() {
            return None;
        }
        let item_origin = format!("{scheme}://{}", authority.to_ascii_lowercase());
        if item_origin != base.origin {
            return None;
        }
        let pathname = if authority_end < rest.len() && rest.as_bytes()[authority_end] == b'/' {
            let path_rest = &rest[authority_end..];
            let end = path_rest.find(['?', '#']).unwrap_or(path_rest.len());
            path_rest[..end].to_string()
        } else {
            "/".to_string()
        };
        return Some((format!("{item_origin}{pathname}"), pathname));
    }
    if clean.starts_with("//") {
        return None;
    }
    if clean.starts_with('/') {
        return Some((format!("{}{}", base.origin, clean), clean.to_string()));
    }
    let base_dir = if base.pathname.ends_with('/') {
        base.pathname.clone()
    } else {
        format!("{}/", base.pathname)
    };
    let pathname = format!("{base_dir}{clean}");
    Some((format!("{}{}", base.origin, pathname), pathname))
}

fn percent_decode_path(input: &str) -> Option<String> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return None;
            }
            let hi = (bytes[i + 1] as char).to_digit(16)?;
            let lo = (bytes[i + 2] as char).to_digit(16)?;
            out.push(((hi << 4) | lo) as u8);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WebDavDirectoryItem {
    pub href: String,
    pub url: String,
    pub name: String,
    pub is_directory: bool,
    pub size: Option<u64>,
    pub etag: Option<String>,
    pub last_modified: Option<String>,
}

fn local_name(el: &Element) -> &str {
    el.local_name()
}

fn collect_responses<'a>(el: &'a Element, out: &mut Vec<&'a Element>) {
    if local_name(el) == "response" {
        out.push(el);
    }
    for child in el.child_elements() {
        collect_responses(child, out);
    }
}

fn visit_descendants<F: FnMut(&Element)>(el: &Element, f: &mut F) {
    for child in el.child_elements() {
        f(child);
        visit_descendants(child, f);
    }
}

fn direct_children<'a>(el: &'a Element, name: &'a str) -> impl Iterator<Item = &'a Element> + 'a {
    el.child_elements().filter(move |c| c.local_name() == name)
}

fn status_is_2xx_or_empty(status: &str) -> bool {
    let trimmed = status.trim();
    if trimmed.is_empty() {
        return true;
    }
    trimmed.split_whitespace().any(|token| {
        token.len() == 3 && token.starts_with('2') && token.bytes().all(|b| b.is_ascii_digit())
    })
}

pub fn parse_propfind_multistatus(
    xml_text: &str,
    base_url: &str,
    allow_insecure_http: bool,
) -> Result<Vec<WebDavDirectoryItem>, StorageError> {
    let base_parsed = parse_webdav_url_strict(base_url, allow_insecure_http)?;
    let doc = parse_safe_xml(xml_text, None).map_err(|err| {
        StorageError::new(
            StorageErrorCode::InvalidResponse,
            format!("PROPFIND XML 解析失败：{err}"),
        )
    })?;
    let mut responses = Vec::new();
    collect_responses(&doc.root, &mut responses);
    let base_path = percent_decode_path(&base_parsed.pathname)
        .unwrap_or_else(|| base_parsed.pathname.clone())
        .trim_end_matches('/')
        .to_string();
    let base_path = if base_path.is_empty() {
        "/".to_string()
    } else {
        base_path
    };
    let mut items = Vec::new();
    for response in responses {
        let mut href = String::new();
        let mut display_name = String::new();
        let mut is_directory = false;
        let mut size: Option<u64> = None;
        let mut etag: Option<String> = None;
        let mut last_modified: Option<String> = None;

        for child in response.child_elements() {
            if local_name(child) == "href" && href.is_empty() {
                href = child.text_content().trim().to_string();
            }
        }
        let mut valid_propstats: Vec<&Element> = Vec::new();
        for propstat in direct_children(response, "propstat") {
            let status_text = direct_children(propstat, "status")
                .next()
                .map(|s| s.text_content())
                .unwrap_or_default();
            if status_is_2xx_or_empty(&status_text) {
                valid_propstats.push(propstat);
            }
        }
        let containers: Vec<&Element> = if valid_propstats.is_empty() {
            vec![response]
        } else {
            valid_propstats
        };
        for container in containers {
            visit_descendants(container, &mut |el| match local_name(el) {
                "href" => {
                    if href.is_empty() {
                        href = el.text_content().trim().to_string();
                    }
                }
                "displayname" => {
                    if display_name.is_empty() {
                        display_name = el.text_content().trim().to_string();
                    }
                }
                "collection" => is_directory = true,
                "getcontentlength" => {
                    if size.is_none() {
                        size = el.text_content().trim().parse::<u64>().ok();
                    }
                }
                "getetag" => {
                    if etag.is_none() {
                        let text = el.text_content();
                        etag = parse_etag_header(Some(text.as_str()));
                    }
                }
                "getlastmodified" if last_modified.is_none() => {
                    let trimmed = el.text_content().trim().to_string();
                    if !trimmed.is_empty() {
                        last_modified = Some(trimmed);
                    }
                }
                _ => {}
            });
        }
        if href.is_empty() {
            continue;
        }
        let Some((url, resolved_path)) = resolve_href_against_base(&href, &base_parsed) else {
            continue;
        };
        let decoded_path =
            percent_decode_path(&resolved_path).unwrap_or_else(|| resolved_path.clone());
        let item_path = {
            let trimmed = decoded_path.trim_end_matches('/').to_string();
            if trimmed.is_empty() {
                "/".to_string()
            } else {
                trimmed
            }
        };
        if item_path == base_path {
            continue;
        }
        let fallback_name = item_path
            .split('/')
            .rfind(|s| !s.is_empty())
            .unwrap_or(item_path.as_str())
            .to_string();
        let name = if display_name.is_empty() {
            fallback_name
        } else {
            display_name
        };
        items.push(WebDavDirectoryItem {
            href,
            url,
            name,
            is_directory,
            size,
            etag,
            last_modified,
        });
    }
    items.sort_by(|a, b| {
        if a.is_directory != b.is_directory {
            if a.is_directory {
                std::cmp::Ordering::Less
            } else {
                std::cmp::Ordering::Greater
            }
        } else {
            a.name.cmp(&b.name)
        }
    });
    Ok(items)
}
