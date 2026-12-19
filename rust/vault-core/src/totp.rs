//! RFC 6238 / RFC 4226 TOTP、Steam Guard 与 Google Authenticator 迁移码解析。

use crate::crypto::{hmac_sha1, hmac_sha256, hmac_sha512};
use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::util::{decode_utf8, encode_utf8, from_hex, to_base64};
use zeroize::Zeroizing;

const BASE32_ALPHABET: &[u8; 32] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
const STEAM_ALPHABET: &[u8; 26] = b"23456789BCDFGHJKMNPQRTVWXY";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TotpAlgorithm {
    Sha1,
    Sha256,
    Sha512,
}

impl TotpAlgorithm {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Sha1 => "SHA1",
            Self::Sha256 => "SHA256",
            Self::Sha512 => "SHA512",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TotpEncoder {
    Default,
    Steam,
}

impl TotpEncoder {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Default => "default",
            Self::Steam => "steam",
        }
    }
}

#[derive(Clone)]
pub struct TotpConfig {
    pub secret: Zeroizing<Vec<u8>>,
    pub algorithm: TotpAlgorithm,
    pub digits: u8,
    pub period: u32,
    pub encoder: TotpEncoder,
    pub issuer: Option<String>,
    pub account: Option<String>,
}

impl std::fmt::Debug for TotpConfig {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("TotpConfig")
            .field("secret_len", &self.secret.len())
            .field("algorithm", &self.algorithm)
            .field("digits", &self.digits)
            .field("period", &self.period)
            .field("encoder", &self.encoder)
            .field("issuer", &self.issuer)
            .field("account", &self.account)
            .finish()
    }
}

impl TotpConfig {
    pub fn secret_bytes(&self) -> &[u8] {
        &self.secret
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TotpCodeResult {
    pub code: String,
    pub period: u32,
    pub remaining_seconds: u32,
    pub issuer: Option<String>,
    pub account: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TotpSourceFormat {
    OtpauthUri,
    GoogleMigration,
    SteamUri,
    Base32,
    Hex,
    Base64,
    Utf8,
}

impl TotpSourceFormat {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::OtpauthUri => "otpauth-uri",
            Self::GoogleMigration => "google-migration",
            Self::SteamUri => "steam-uri",
            Self::Base32 => "base32",
            Self::Hex => "hex",
            Self::Base64 => "base64",
            Self::Utf8 => "utf8",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TotpSecretEncoding {
    Auto,
    Base32,
    Base64,
    Hex,
    Utf8,
}

#[derive(Debug, Clone, Default)]
pub struct ParseTotpInputOptions {
    pub encoding: Option<TotpSecretEncoding>,
    pub algorithm: Option<TotpAlgorithm>,
    pub digits: Option<u8>,
    pub period: Option<u32>,
    pub encoder: Option<TotpEncoder>,
    pub fallback_issuer: Option<String>,
    pub fallback_account: Option<String>,
}

#[derive(Clone)]
pub struct ParsedTotpItem {
    pub config: TotpConfig,
    pub source_format: TotpSourceFormat,
    pub canonical_uri: String,
}

pub fn decode_base32(input: &str) -> Result<Vec<u8>, String> {
    let clean: Vec<u8> = input
        .bytes()
        .filter(|b| !b.is_ascii_whitespace() && *b != b'=' && *b != b'-')
        .map(|b| b.to_ascii_uppercase())
        .collect();
    if clean.is_empty() {
        return Ok(Vec::new());
    }
    let mut bits = 0u32;
    let mut value = 0u32;
    let mut bytes = Vec::new();
    for ch in clean {
        let idx = BASE32_ALPHABET
            .iter()
            .position(|&c| c == ch)
            .ok_or_else(|| "无效的 Base32 TOTP 密钥字符。".to_string())? as u32;
        value = (value << 5) | idx;
        bits += 5;
        if bits >= 8 {
            bytes.push(((value >> (bits - 8)) & 0xff) as u8);
            bits -= 8;
        }
    }
    Ok(bytes)
}

pub fn encode_base32(bytes: &[u8]) -> String {
    let mut out = String::new();
    let mut bits = 0u32;
    let mut value = 0u32;
    for &b in bytes {
        value = (value << 8) | (b as u32);
        bits += 8;
        while bits >= 5 {
            out.push(BASE32_ALPHABET[((value >> (bits - 5)) & 0x1f) as usize] as char);
            bits -= 5;
        }
    }
    if bits > 0 {
        out.push(BASE32_ALPHABET[((value << (5 - bits)) & 0x1f) as usize] as char);
    }
    out
}

fn decode_base64_flexible_inner(input: &str) -> Result<Vec<u8>, String> {
    let compact: String = input
        .chars()
        .filter(|c| !c.is_whitespace())
        .map(|c| match c {
            '-' => '+',
            '_' => '/',
            other => other,
        })
        .collect();
    if compact.is_empty() {
        return Ok(Vec::new());
    }
    if compact.len() % 4 == 1 {
        return Err("无效的 Base64 密钥格式。".to_string());
    }
    let base_part = compact.trim_end_matches('=');
    if !base_part
        .chars()
        .all(|c| c.is_ascii_alphanumeric() || c == '+' || c == '/')
    {
        return Err("无效的 Base64 密钥格式。".to_string());
    }
    if compact.len() - base_part.len() > 2 {
        return Err("无效的 Base64 密钥格式。".to_string());
    }
    let pad_len = (4 - (compact.len() % 4)) % 4;
    let mut padded = compact;
    for _ in 0..pad_len {
        padded.push('=');
    }
    crate::util::from_base64(&padded).map_err(|_| "无效的 Base64 密钥格式。".to_string())
}

pub fn decode_base64_flexible(input: &str) -> Result<Vec<u8>, String> {
    decode_base64_flexible_inner(input)
}

fn decode_hex_flexible_inner(input: &str) -> Result<Vec<u8>, String> {
    let trimmed = input.trim();
    let stripped = trimmed
        .strip_prefix("0x")
        .or_else(|| trimmed.strip_prefix("0X"))
        .unwrap_or(trimmed);
    let clean: String = stripped
        .chars()
        .filter(|c| !c.is_whitespace() && *c != ':' && *c != '-')
        .collect();
    if clean.is_empty() {
        return Ok(Vec::new());
    }
    if !clean.len().is_multiple_of(2) || !clean.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err("无效的十六进制（Hex）密钥格式。".to_string());
    }
    from_hex(&clean).map_err(|_| "无效的十六进制（Hex）密钥格式。".to_string())
}

pub fn decode_hex_flexible(input: &str) -> Result<Vec<u8>, String> {
    decode_hex_flexible_inner(input)
}

fn bytes_to_utf8(bytes: &[u8]) -> Result<String, String> {
    String::from_utf8(bytes.to_vec()).map_err(|_| "UTF-8 编码无效。".to_string())
}

fn normalize_algorithm(raw: Option<&str>) -> TotpAlgorithm {
    let upper: String = raw
        .unwrap_or("SHA1")
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_uppercase())
        .collect();
    match upper.as_str() {
        "SHA256" | "HMACSHA256" => TotpAlgorithm::Sha256,
        "SHA512" | "HMACSHA512" => TotpAlgorithm::Sha512,
        _ => TotpAlgorithm::Sha1,
    }
}

fn normalize_period(period: u32) -> u32 {
    if (10..=300).contains(&period) {
        period
    } else {
        30
    }
}

fn normalize_digits(digits: u8, is_steam: bool) -> u8 {
    if is_steam {
        5
    } else if matches!(digits, 5 | 7 | 8) {
        digits
    } else {
        6
    }
}

fn parse_js_int_prefix(raw: &str) -> Option<i64> {
    let trimmed = raw.trim();
    let mut chars = trimmed.chars().peekable();
    let mut sign = 1i64;
    if let Some(&c) = chars.peek() {
        if c == '-' {
            sign = -1;
            chars.next();
        } else if c == '+' {
            chars.next();
        }
    }
    let mut digits = String::new();
    while let Some(&c) = chars.peek() {
        if c.is_ascii_digit() {
            digits.push(c);
            chars.next();
        } else {
            break;
        }
    }
    if digits.is_empty() {
        None
    } else {
        digits.parse::<i64>().ok().map(|v| v * sign)
    }
}

fn encode_uri_component(input: &str) -> String {
    let mut out = String::new();
    for &b in input.as_bytes() {
        let keep = b.is_ascii_alphanumeric()
            || matches!(
                b,
                b'-' | b'_' | b'.' | b'!' | b'~' | b'*' | b'\'' | b'(' | b')'
            );
        if keep {
            out.push(b as char);
        } else {
            use std::fmt::Write as _;
            let _ = write!(&mut out, "%{:02X}", b);
        }
    }
    out
}

fn decode_uri_component(input: &str) -> Result<String, String> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        match bytes[i] {
            b'%' => {
                if i + 2 >= bytes.len() {
                    return Err("URI 百分号编码无效。".to_string());
                }
                let hi = (bytes[i + 1] as char).to_digit(16);
                let lo = (bytes[i + 2] as char).to_digit(16);
                match (hi, lo) {
                    (Some(h), Some(l)) => out.push(((h << 4) | l) as u8),
                    _ => return Err("URI 百分号编码无效。".to_string()),
                }
                i += 3;
            }
            b => {
                out.push(b);
                i += 1;
            }
        }
    }
    bytes_to_utf8(&out)
}

/// 将 TotpConfig 规范化为标准跨端互通的 otpauth://totp/... URI。
pub fn format_totp_uri(config: &TotpConfig, fallback_label: Option<&str>) -> String {
    let account = config
        .account
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .or_else(|| fallback_label.map(str::trim).filter(|s| !s.is_empty()))
        .unwrap_or("ZeroVault");
    let issuer = config
        .issuer
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());
    let label_raw = match issuer {
        Some(iss) if !account.starts_with(&format!("{iss}:")) => format!("{iss}:{account}"),
        _ => account.to_string(),
    };
    let mut params: Vec<String> = vec![format!("secret={}", encode_base32(&config.secret))];
    if let Some(iss) = issuer {
        params.push(format!("issuer={}", encode_uri_component(iss)));
    }
    if config.encoder == TotpEncoder::Steam {
        params.push("encoder=steam".to_string());
    } else {
        if config.algorithm != TotpAlgorithm::Sha1 {
            params.push(format!("algorithm={}", config.algorithm.as_str()));
        }
        if config.digits != 6 {
            params.push(format!("digits={}", config.digits));
        }
    }
    if config.period != 30 {
        params.push(format!("period={}", config.period));
    }
    format!(
        "otpauth://totp/{}?{}",
        encode_uri_component(&label_raw),
        params.join("&")
    )
}

fn decode_secret_by_encoding(raw: &str, encoding: TotpSecretEncoding) -> Result<Vec<u8>, String> {
    match encoding {
        TotpSecretEncoding::Base32 => decode_base32(raw),
        TotpSecretEncoding::Base64 => decode_base64_flexible_inner(raw),
        TotpSecretEncoding::Hex => decode_hex_flexible_inner(raw),
        TotpSecretEncoding::Utf8 => Ok(encode_utf8(raw)),
        TotpSecretEncoding::Auto => Err("无效的自动编码参数。".to_string()),
    }
}

fn decode_secret_auto(raw: &str) -> Option<(Vec<u8>, TotpSourceFormat)> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.starts_with("0x") || trimmed.starts_with("0X") {
        if let Ok(bytes) = decode_hex_flexible_inner(trimmed) {
            if !bytes.is_empty() {
                return Some((bytes, TotpSourceFormat::Hex));
            }
        }
    }
    let has_lower = trimmed.chars().any(|c| c.is_ascii_lowercase());
    let has_upper = trimmed.chars().any(|c| c.is_ascii_uppercase());
    let has_mixed_case = has_lower && has_upper;
    let base32_chars = trimmed
        .chars()
        .filter(|c| !c.is_whitespace() && !matches!(c, '=' | '-'))
        .all(|c| matches!(c, 'A'..='Z' | 'a'..='z' | '2'..='7'))
        && trimmed
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c.is_whitespace() || matches!(c, '=' | '-'));
    if !has_mixed_case && base32_chars {
        if let Ok(bytes) = decode_base32(trimmed) {
            if !bytes.is_empty() {
                return Some((bytes, TotpSourceFormat::Base32));
            }
        }
    }
    let hex_compact: String = trimmed
        .chars()
        .filter(|c| !c.is_whitespace() && *c != ':' && *c != '-')
        .collect();
    if hex_compact.len() >= 16
        && hex_compact.len().is_multiple_of(2)
        && hex_compact.bytes().all(|b| b.is_ascii_hexdigit())
    {
        if let Ok(bytes) = from_hex(&hex_compact) {
            if bytes.len() >= 8 {
                return Some((bytes, TotpSourceFormat::Hex));
            }
        }
    }
    if let Ok(bytes) = decode_base64_flexible_inner(trimmed) {
        if bytes.len() >= 5 {
            return Some((bytes, TotpSourceFormat::Base64));
        }
    }
    None
}

pub fn parse_otp_auth_uri(uri: &str) -> Option<TotpConfig> {
    let trimmed = uri.trim();
    let lower = trimmed.to_ascii_lowercase();
    let (scheme_type, after_scheme) = if lower.starts_with("otpauth://totp/") {
        let prefix_len = "otpauth://totp/".len();
        ("totp", trimmed.get(prefix_len..).unwrap_or(""))
    } else if lower.starts_with("otpauth://steam/") {
        let prefix_len = "otpauth://steam/".len();
        ("steam", trimmed.get(prefix_len..).unwrap_or(""))
    } else {
        return None;
    };
    let q_idx = after_scheme.find('?');
    let raw_label = match q_idx {
        Some(idx) => &after_scheme[..idx],
        None => after_scheme,
    };
    let raw_query = match q_idx {
        Some(idx) => after_scheme[idx + 1..].split('#').next().unwrap_or(""),
        None => "",
    };
    let mut params: Vec<(String, String)> = Vec::new();
    if !raw_query.is_empty() {
        for part in raw_query.split('&') {
            if part.is_empty() {
                continue;
            }
            let eq = part.find('=');
            let (k_raw, v_raw) = match eq {
                Some(i) => (&part[..i], &part[i + 1..]),
                None => (part, ""),
            };
            let k = decode_uri_component(k_raw).ok()?.to_ascii_lowercase();
            let to_decode = if k == "secret" {
                v_raw.to_string()
            } else {
                v_raw.replace('+', " ")
            };
            let v = decode_uri_component(&to_decode).ok()?;
            params.push((k, v));
        }
    }
    let get_param = |name: &str| -> Option<&str> {
        params
            .iter()
            .rev()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.as_str())
    };
    let secret_raw = get_param("secret")?;
    if secret_raw.is_empty() {
        return None;
    }
    let encoding_hint = get_param("encoding")
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase();
    let secret = match encoding_hint.as_str() {
        "base64" => decode_base64_flexible_inner(secret_raw).ok()?,
        "hex" => decode_hex_flexible_inner(secret_raw).ok()?,
        "utf8" => encode_utf8(secret_raw),
        "base32" => decode_base32(secret_raw).ok()?,
        _ => match decode_base32(secret_raw) {
            Ok(bytes) => bytes,
            Err(_) => decode_secret_auto(secret_raw)
                .map(|(b, _)| b)
                .unwrap_or_default(),
        },
    };
    if secret.is_empty() {
        return None;
    }
    let digits_num = parse_js_int_prefix(get_param("digits").unwrap_or("6")).unwrap_or(6);
    let period_num = parse_js_int_prefix(get_param("period").unwrap_or("30")).unwrap_or(30);
    let encoder_raw = get_param("encoder")
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase();
    let is_steam = scheme_type == "steam" || encoder_raw == "steam";
    let label = decode_uri_component(raw_label.trim_start_matches('/')).ok()?;
    let (label_issuer, label_account) = match label.find(':') {
        Some(idx) => (
            Some(label[..idx].to_string()),
            if idx + 1 < label.len() {
                Some(label[idx + 1..].to_string())
            } else {
                None
            },
        ),
        None => (
            None,
            if label.is_empty() {
                None
            } else {
                Some(label.clone())
            },
        ),
    };
    let issuer = get_param("issuer")
        .map(str::to_string)
        .filter(|s| !s.is_empty())
        .or(label_issuer);
    let period = normalize_period(period_num.max(0) as u32);
    let digits = normalize_digits(digits_num.max(0) as u8, is_steam);
    Some(TotpConfig {
        secret: Zeroizing::new(secret),
        algorithm: if is_steam {
            TotpAlgorithm::Sha1
        } else {
            normalize_algorithm(get_param("algorithm"))
        },
        digits,
        period,
        encoder: if is_steam {
            TotpEncoder::Steam
        } else {
            TotpEncoder::Default
        },
        issuer,
        account: label_account,
    })
}

fn read_protobuf_varint(buf: &[u8], start: usize) -> Result<(u64, usize), String> {
    let mut result: u64 = 0;
    let mut shift = 0u32;
    let mut pos = start;
    while pos < buf.len() && shift <= 35 {
        let byte = buf[pos];
        pos += 1;
        result += ((byte & 0x7f) as u64) << shift;
        if (byte & 0x80) == 0 {
            return Ok((result, pos));
        }
        shift += 7;
    }
    Err("Protobuf varint 格式无效。".to_string())
}

fn skip_protobuf_field(buf: &[u8], pos: usize, wire_type: u64) -> Result<usize, String> {
    match wire_type {
        0 => Ok(read_protobuf_varint(buf, pos)?.1),
        1 => Ok(pos + 8),
        2 => {
            let (len, next) = read_protobuf_varint(buf, pos)?;
            Ok(next + len as usize)
        }
        5 => Ok(pos + 4),
        other => Err(format!("不支持的 Protobuf wireType: {other}")),
    }
}

fn read_len_delimited(buf: &[u8], pos: usize) -> Result<(&[u8], usize), String> {
    let (len, next) = read_protobuf_varint(buf, pos)?;
    let end = next + len as usize;
    if end > buf.len() {
        return Err("Protobuf 长度越界。".to_string());
    }
    Ok((&buf[next..end], end))
}

fn parse_google_otp_parameter_message(buf: &[u8]) -> Result<Option<TotpConfig>, String> {
    let mut pos = 0usize;
    let mut secret: Option<Vec<u8>> = None;
    let mut name: Option<String> = None;
    let mut issuer: Option<String> = None;
    let mut algorithm = TotpAlgorithm::Sha1;
    let mut digits = 6u8;
    let mut otp_type = 2u64;
    while pos < buf.len() {
        let (tag, next) = read_protobuf_varint(buf, pos)?;
        pos = next;
        let field_no = tag >> 3;
        let wire_type = tag & 0x07;
        match (field_no, wire_type) {
            (1, 2) => {
                let (data, next) = read_len_delimited(buf, pos)?;
                secret = Some(data.to_vec());
                pos = next;
            }
            (2, 2) => {
                let (data, next) = read_len_delimited(buf, pos)?;
                name = Some(decode_utf8(data).map_err(|e| e.message)?);
                pos = next;
            }
            (3, 2) => {
                let (data, next) = read_len_delimited(buf, pos)?;
                issuer = Some(decode_utf8(data).map_err(|e| e.message)?);
                pos = next;
            }
            (4, 0) => {
                let (v, next) = read_protobuf_varint(buf, pos)?;
                algorithm = match v {
                    2 => TotpAlgorithm::Sha256,
                    3 => TotpAlgorithm::Sha512,
                    _ => TotpAlgorithm::Sha1,
                };
                pos = next;
            }
            (5, 0) => {
                let (v, next) = read_protobuf_varint(buf, pos)?;
                digits = if v == 2 { 8 } else { 6 };
                pos = next;
            }
            (6, 0) => {
                let (v, next) = read_protobuf_varint(buf, pos)?;
                otp_type = v;
                pos = next;
            }
            _ => pos = skip_protobuf_field(buf, pos, wire_type)?,
        }
    }
    let Some(secret) = secret.filter(|s| !s.is_empty()) else {
        return Ok(None);
    };
    if otp_type == 1 {
        return Ok(None);
    }
    let (label_issuer, label_account) = match name.as_deref() {
        Some(n) if n.contains(':') => {
            let idx = n.find(':').unwrap();
            (Some(n[..idx].to_string()), Some(n[idx + 1..].to_string()))
        }
        Some(n) if !n.is_empty() => (None, Some(n.to_string())),
        _ => (None, None),
    };
    Ok(Some(TotpConfig {
        secret: Zeroizing::new(secret),
        algorithm,
        digits,
        period: 30,
        encoder: TotpEncoder::Default,
        issuer: issuer.filter(|s| !s.is_empty()).or(label_issuer),
        account: label_account,
    }))
}

/// 解析 Google Authenticator 迁移导出二维码（otpauth-migration://offline?data=...）。
pub fn parse_google_migration_uri(uri: &str) -> Vec<ParsedTotpItem> {
    let trimmed = uri.trim();
    if !trimmed
        .to_ascii_lowercase()
        .starts_with("otpauth-migration://offline")
    {
        return Vec::new();
    }
    let Some(q_idx) = trimmed.find('?') else {
        return Vec::new();
    };
    let raw_query = trimmed[q_idx + 1..].split('#').next().unwrap_or("");
    let mut raw_data: Option<String> = None;
    for part in raw_query.split('&') {
        let Some(eq_idx) = part.find('=') else {
            continue;
        };
        let Ok(k) = decode_uri_component(&part[..eq_idx]) else {
            continue;
        };
        if k.eq_ignore_ascii_case("data") {
            if let Ok(v) = decode_uri_component(&part[eq_idx + 1..]) {
                raw_data = Some(v);
                break;
            }
        }
    }
    let Some(raw_data) = raw_data else {
        return Vec::new();
    };
    let Ok(payload) = decode_base64_flexible_inner(&raw_data) else {
        return Vec::new();
    };
    let mut items = Vec::new();
    let mut pos = 0usize;
    while pos < payload.len() {
        let Ok((tag, next)) = read_protobuf_varint(&payload, pos) else {
            break;
        };
        pos = next;
        let field_no = tag >> 3;
        let wire_type = tag & 0x07;
        if field_no == 1 && wire_type == 2 {
            let Ok((data, next)) = read_len_delimited(&payload, pos) else {
                break;
            };
            if let Ok(Some(config)) = parse_google_otp_parameter_message(data) {
                let canonical_uri = format_totp_uri(&config, None);
                items.push(ParsedTotpItem {
                    config,
                    source_format: TotpSourceFormat::GoogleMigration,
                    canonical_uri,
                });
            }
            pos = next;
        } else {
            match skip_protobuf_field(&payload, pos, wire_type) {
                Ok(next) => pos = next,
                Err(_) => break,
            }
        }
    }
    items
}

pub fn parse_totp_input(
    raw_input: &str,
    options: &ParseTotpInputOptions,
) -> Result<Vec<ParsedTotpItem>, String> {
    let trimmed = raw_input.trim();
    if trimmed.is_empty() {
        return Err("请输入 2FA 密钥或扫描二维码。".to_string());
    }
    if trimmed
        .to_ascii_lowercase()
        .starts_with("otpauth-migration://")
    {
        let migrated = parse_google_migration_uri(trimmed);
        if migrated.is_empty() {
            return Err(
                "未在 Google Authenticator 迁移二维码中解析到有效的 TOTP 账号（暂不支持 HOTP）。"
                    .to_string(),
            );
        }
        return Ok(migrated);
    }
    if trimmed.to_ascii_lowercase().starts_with("otpauth://") {
        let parsed = parse_otp_auth_uri(trimmed)
            .ok_or_else(|| "无法解析 otpauth:// 链接，请检查 secret 与参数格式。".to_string())?;
        let source_format = if parsed.encoder == TotpEncoder::Steam {
            TotpSourceFormat::SteamUri
        } else {
            TotpSourceFormat::OtpauthUri
        };
        let canonical_uri = format_totp_uri(&parsed, options.fallback_account.as_deref());
        return Ok(vec![ParsedTotpItem {
            config: parsed,
            source_format,
            canonical_uri,
        }]);
    }

    let mut effective_input = trimmed.to_string();
    let mut effective_encoding = options.encoding.unwrap_or(TotpSecretEncoding::Auto);
    let mut force_steam = options.encoder == Some(TotpEncoder::Steam);
    let lower = trimmed.to_ascii_lowercase();
    if let Some(colon) = lower.find(':') {
        let prefix = &lower[..colon];
        if matches!(prefix, "base32" | "base64" | "hex" | "utf8" | "steam") {
            effective_input = trimmed[colon + 1..].trim().to_string();
            if prefix == "steam" {
                force_steam = true;
            } else {
                effective_encoding = match prefix {
                    "base32" => TotpSecretEncoding::Base32,
                    "base64" => TotpSecretEncoding::Base64,
                    "hex" => TotpSecretEncoding::Hex,
                    "utf8" => TotpSecretEncoding::Utf8,
                    _ => TotpSecretEncoding::Auto,
                };
            }
        }
    }

    let (secret, source_format) = match effective_encoding {
        TotpSecretEncoding::Auto => {
            let (secret, format) = decode_secret_auto(&effective_input).ok_or_else(|| {
                "未能自动识别密钥编码，请检查 Base32 / 32位Hex / Base64 格式，或手动切换编码类型。"
                    .to_string()
            })?;
            let format = match format {
                TotpSourceFormat::Base32 => TotpSourceFormat::Base32,
                TotpSourceFormat::Hex => TotpSourceFormat::Hex,
                TotpSourceFormat::Base64 => TotpSourceFormat::Base64,
                _ => TotpSourceFormat::Base32,
            };
            (secret, format)
        }
        explicit => {
            let secret = decode_secret_by_encoding(&effective_input, explicit)?;
            if secret.is_empty() {
                return Err("解析后的密钥为空，请检查输入内容。".to_string());
            }
            let format = match explicit {
                TotpSecretEncoding::Base32 => TotpSourceFormat::Base32,
                TotpSecretEncoding::Base64 => TotpSourceFormat::Base64,
                TotpSecretEncoding::Hex => TotpSourceFormat::Hex,
                TotpSecretEncoding::Utf8 => TotpSourceFormat::Utf8,
                TotpSecretEncoding::Auto => unreachable!(),
            };
            (secret, format)
        }
    };

    let config = TotpConfig {
        secret: Zeroizing::new(secret),
        algorithm: if force_steam {
            TotpAlgorithm::Sha1
        } else {
            options.algorithm.unwrap_or(TotpAlgorithm::Sha1)
        },
        digits: normalize_digits(options.digits.unwrap_or(6), force_steam),
        period: normalize_period(options.period.unwrap_or(30)),
        encoder: if force_steam {
            TotpEncoder::Steam
        } else {
            TotpEncoder::Default
        },
        issuer: options
            .fallback_issuer
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string),
        account: options
            .fallback_account
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string),
    };
    let canonical_uri = format_totp_uri(&config, options.fallback_account.as_deref());
    Ok(vec![ParsedTotpItem {
        config,
        source_format,
        canonical_uri,
    }])
}

/// 从条目字段集合中按优先级解析 TOTP 配置。
pub fn extract_totp_from_fields<F: Fn(&str) -> Option<String>>(get: F) -> Option<TotpConfig> {
    let otp_raw = get("otp")
        .filter(|v| !v.is_empty())
        .or_else(|| get("TOTP").filter(|v| !v.is_empty()));
    if let Some(raw) = otp_raw {
        if let Ok(items) = parse_totp_input(&raw, &ParseTotpInputOptions::default()) {
            if let Some(first) = items.into_iter().next() {
                return Some(first.config);
            }
        }
    }

    let secret_base32 = get("TimeOtp-Secret-Base32").filter(|v| !v.is_empty());
    let secret_hex = get("TimeOtp-Secret-Hex").filter(|v| !v.is_empty());
    let secret_base64 = get("TimeOtp-Secret-Base64").filter(|v| !v.is_empty());
    let secret_utf8 = get("TimeOtp-Secret-UTF8").filter(|v| !v.is_empty());
    if secret_base32.is_some()
        || secret_hex.is_some()
        || secret_base64.is_some()
        || secret_utf8.is_some()
    {
        let decoded = if let Some(s) = secret_base32 {
            decode_base32(&s)
        } else if let Some(s) = secret_hex {
            decode_hex_flexible_inner(&s)
        } else if let Some(s) = secret_base64 {
            decode_base64_flexible_inner(&s)
        } else if let Some(s) = secret_utf8 {
            Ok(encode_utf8(&s))
        } else {
            Ok(Vec::new())
        };
        match decoded {
            Ok(secret) if !secret.is_empty() => {
                let len_raw = get("TimeOtp-Length")
                    .unwrap_or_else(|| "6".to_string())
                    .trim()
                    .to_string();
                let is_steam = len_raw.eq_ignore_ascii_case("S");
                let digits_num = parse_js_int_prefix(&len_raw);
                let digits =
                    normalize_digits(digits_num.unwrap_or(0).clamp(0, 255) as u8, is_steam);
                let period_num = get("TimeOtp-Period")
                    .and_then(|v| parse_js_int_prefix(&v))
                    .unwrap_or(30);
                let period = normalize_period(period_num.max(0) as u32);
                let algorithm_raw = get("TimeOtp-Algorithm");
                return Some(TotpConfig {
                    secret: Zeroizing::new(secret),
                    algorithm: if is_steam {
                        TotpAlgorithm::Sha1
                    } else {
                        normalize_algorithm(algorithm_raw.as_deref())
                    },
                    digits,
                    period,
                    encoder: if is_steam {
                        TotpEncoder::Steam
                    } else {
                        TotpEncoder::Default
                    },
                    issuer: None,
                    account: None,
                });
            }
            Err(_) => return None,
            _ => {}
        }
    }

    let legacy_seed = get("TOTP Seed").filter(|v| !v.is_empty());
    if let Some(seed) = legacy_seed {
        let (secret, _) = decode_secret_auto(&seed)?;
        if secret.is_empty() {
            return None;
        }
        let settings = get("TOTP Settings").unwrap_or_else(|| "30;6".to_string());
        let parts: Vec<&str> = settings.split(';').collect();
        let period_num = parts
            .first()
            .and_then(|v| parse_js_int_prefix(v))
            .unwrap_or(30);
        let digits_raw = parts.get(1).map(|s| s.trim()).unwrap_or("6");
        let is_steam = digits_raw.eq_ignore_ascii_case("S");
        let digits_num = parse_js_int_prefix(digits_raw);
        return Some(TotpConfig {
            secret: Zeroizing::new(secret),
            algorithm: TotpAlgorithm::Sha1,
            digits: normalize_digits(digits_num.unwrap_or(0).clamp(0, 255) as u8, is_steam),
            period: normalize_period(period_num.max(0) as u32),
            encoder: if is_steam {
                TotpEncoder::Steam
            } else {
                TotpEncoder::Default
            },
            issuer: None,
            account: None,
        });
    }
    None
}

/// 计算给定时间戳下的 TOTP/Steam 验证码与剩余秒数。
pub fn compute_totp(config: &TotpConfig, timestamp_ms: i64) -> VaultResult<TotpCodeResult> {
    if config.period == 0 {
        return Err(VaultError::new(
            ErrorCode::InvalidEdit,
            "TOTP 周期不能为 0。",
        ));
    }
    let epoch_seconds = timestamp_ms.div_euclid(1000);
    let counter = epoch_seconds.div_euclid(config.period as i64) as u64;
    let counter_buf = counter.to_be_bytes();
    let digest = match config.algorithm {
        TotpAlgorithm::Sha1 => hmac_sha1(&config.secret, &counter_buf),
        TotpAlgorithm::Sha256 => hmac_sha256(&config.secret, &counter_buf),
        TotpAlgorithm::Sha512 => hmac_sha512(&config.secret, &counter_buf),
    };
    let offset = (digest[digest.len() - 1] & 0x0f) as usize;
    if offset + 4 > digest.len() {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "TOTP 摘要偏移越界。",
        ));
    }
    let binary: u64 = (((digest[offset] & 0x7f) as u64) << 24)
        | ((digest[offset + 1] as u64) << 16)
        | ((digest[offset + 2] as u64) << 8)
        | (digest[offset + 3] as u64);
    let code = if config.encoder == TotpEncoder::Steam {
        let mut val = binary;
        let mut out = String::with_capacity(5);
        for _ in 0..5 {
            let idx = (val % STEAM_ALPHABET.len() as u64) as usize;
            out.push(STEAM_ALPHABET[idx] as char);
            val /= STEAM_ALPHABET.len() as u64;
        }
        out
    } else {
        let digits = config.digits.clamp(5, 8) as u32;
        let modulus = 10u64.pow(digits);
        format!("{:0width$}", binary % modulus, width = digits as usize)
    };
    let epoch_mod = epoch_seconds.rem_euclid(config.period as i64) as u32;
    let remaining_seconds = config.period - epoch_mod;
    Ok(TotpCodeResult {
        code,
        period: config.period,
        remaining_seconds,
        issuer: config.issuer.clone(),
        account: config.account.clone(),
    })
}

/// 将密钥转换为 Base64 文本（语义基准导出辅助）。
pub fn secret_base64(config: &TotpConfig) -> String {
    to_base64(&config.secret)
}
