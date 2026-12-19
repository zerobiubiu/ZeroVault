//! 自动填充安全域名匹配内核：采用标准 Mozilla PSL 数据（`psl` crate）并保留共享托管域精确主机规则。

use std::net::Ipv4Addr;

/// 共享多租户托管公共后缀：不同子域归属不同主体，强制要求精确主机名匹配。
const SHARED_HOSTING_SUFFIXES: &[&str] = &[
    "github.io",
    "gitlab.io",
    "pages.dev",
    "workers.dev",
    "vercel.app",
    "netlify.app",
    "herokuapp.com",
    "appspot.com",
    "web.app",
    "firebaseapp.com",
    "azurewebsites.net",
    "cloudfront.net",
    "amazonaws.com",
    "fly.dev",
    "onrender.com",
    "railway.app",
    "surge.sh",
    "blogspot.com",
    "wordpress.com",
    "tumblr.com",
    "notion.site",
    "myshopify.com",
];

pub fn normalize_host(raw: Option<&str>) -> Option<String> {
    let clean = raw?.trim().to_ascii_lowercase();
    let clean = clean.trim_end_matches('.').to_string();
    if clean.is_empty() || clean.len() > 253 {
        return None;
    }
    if clean.contains("..") || clean.starts_with('.') || clean.chars().any(char::is_whitespace) {
        return None;
    }
    Some(clean)
}

pub fn is_ip_literal(host: &str) -> bool {
    if host.contains(':') {
        return true;
    }
    let parts: Vec<&str> = host.split('.').collect();
    if parts.len() != 4 {
        return false;
    }
    parts.iter().all(|seg| seg.parse::<u8>().is_ok()) && host.parse::<Ipv4Addr>().is_ok()
}

fn is_shared_hosting_host(host: &str) -> bool {
    SHARED_HOSTING_SUFFIXES
        .iter()
        .any(|suffix| host == *suffix || host.ends_with(&format!(".{suffix}")))
}

/// 提取可注册主域（eTLD+1）：
/// - 单标签/TLD 与公共后缀本身返回 None；
/// - 使用标准 PSL 识别多级公共后缀（如 com.ph、co.uk）；
/// - 共享托管后缀（github.io 等）下返回完整主机名，强制精确主机匹配防跨租户泄露。
pub fn extract_registrable_domain(raw_host: Option<&str>) -> Option<String> {
    let host = normalize_host(raw_host)?;
    if is_ip_literal(&host) {
        return Some(host);
    }
    let labels: Vec<&str> = host.split('.').collect();
    if labels.len() < 2 || labels.iter().any(|l| l.is_empty()) {
        return None;
    }
    if is_shared_hosting_host(&host) {
        if SHARED_HOSTING_SUFFIXES.iter().any(|s| host == *s) {
            return None;
        }
        return Some(host);
    }
    // 标准 Mozilla PSL 数据（public suffix list）解析可注册主域；后缀本身/单标签返回 None。
    psl::domain_str(&host).map(str::to_string)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedEntryUrl {
    pub scheme: String,
    pub host: Option<String>,
    pub android_package: Option<String>,
}

fn is_valid_android_package(pkg: &str) -> bool {
    if pkg.is_empty() {
        return false;
    }
    let segments: Vec<&str> = pkg.split('.').collect();
    if segments.len() < 2 {
        return false;
    }
    segments.iter().all(|seg| {
        !seg.is_empty()
            && seg
                .bytes()
                .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_')
    })
}

fn extract_host_from_authority(authority: &str) -> Option<String> {
    let authority = authority.rsplit('@').next().unwrap_or(authority);
    if authority.is_empty() {
        return None;
    }
    if let Some(start) = authority.find('[') {
        let end = authority[start + 1..].find(']')? + start + 1;
        let host = &authority[start + 1..end];
        return normalize_host(Some(host));
    }
    let host = authority.split(':').next().unwrap_or(authority);
    normalize_host(Some(host))
}

pub fn parse_entry_url(raw_url: &str) -> Option<ParsedEntryUrl> {
    let trimmed = raw_url.trim();
    if trimmed.is_empty() {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    if let Some(rest) = lower.strip_prefix("androidapp://") {
        let pkg = rest
            .split('/')
            .next()
            .unwrap_or("")
            .split('?')
            .next()
            .unwrap_or("")
            .trim();
        if !is_valid_android_package(pkg) {
            return None;
        }
        return Some(ParsedEntryUrl {
            scheme: "androidapp".to_string(),
            host: None,
            android_package: Some(pkg.to_string()),
        });
    }
    let normalized = if trimmed.contains("://") {
        trimmed.to_string()
    } else {
        format!("https://{trimmed}")
    };
    let scheme_idx = normalized.find("://")?;
    let scheme = normalized[..scheme_idx].to_ascii_lowercase();
    if scheme.is_empty()
        || !scheme
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'+' | b'-' | b'.'))
    {
        return None;
    }
    let rest = &normalized[scheme_idx + 3..];
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host = extract_host_from_authority(authority)?;
    Some(ParsedEntryUrl {
        scheme,
        host: Some(host),
        android_package: None,
    })
}

pub fn match_single_url_score(
    raw_url: &str,
    target_package: Option<&str>,
    target_web_domain: Option<&str>,
    target_web_scheme: Option<&str>,
) -> u8 {
    let Some(parsed) = parse_entry_url(raw_url) else {
        return 0;
    };
    let target_host = normalize_host(target_web_domain);
    if let (Some(target_host), Some(entry_host)) = (target_host.as_deref(), parsed.host.as_deref())
    {
        let norm_target_scheme = target_web_scheme
            .map(|s| s.trim().to_ascii_lowercase())
            .unwrap_or_default();
        if norm_target_scheme == "http" && parsed.scheme == "https" {
            return 0;
        }
        if is_ip_literal(target_host) || is_ip_literal(entry_host) {
            return if target_host == entry_host { 2 } else { 0 };
        }
        let Some(target_reg) = extract_registrable_domain(Some(target_host)) else {
            return 0;
        };
        let Some(entry_reg) = extract_registrable_domain(Some(entry_host)) else {
            return 0;
        };
        if target_reg != entry_reg {
            return 0;
        }
        let t_bare = target_host.strip_prefix("www.").unwrap_or(target_host);
        let e_bare = entry_host.strip_prefix("www.").unwrap_or(entry_host);
        return if t_bare == e_bare { 2 } else { 1 };
    }

    let norm_pkg = target_package
        .map(|p| p.trim().to_ascii_lowercase())
        .filter(|p| !p.is_empty());
    if let (Some(norm_pkg), Some(android_pkg)) = (norm_pkg, parsed.android_package) {
        return if android_pkg == norm_pkg { 2 } else { 0 };
    }
    0
}

pub fn match_entry_score(
    entry_url: &str,
    additional_urls: &[String],
    target_package: Option<&str>,
    target_web_domain: Option<&str>,
    target_web_scheme: Option<&str>,
) -> u8 {
    let mut best = 0u8;
    let urls = std::iter::once(entry_url).chain(additional_urls.iter().map(String::as_str));
    for raw in urls {
        if raw.trim().is_empty() {
            continue;
        }
        let score =
            match_single_url_score(raw, target_package, target_web_domain, target_web_scheme);
        if score > best {
            best = score;
            if best == 2 {
                return 2;
            }
        }
    }
    best
}
