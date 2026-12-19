//! 二进制编码、严格 UTF-8、常量时间比较、时间格式与资源限额。

use crate::error::{ErrorCode, VaultError, VaultResult};
use time::format_description::well_known::Rfc3339;
use time::OffsetDateTime;
use zeroize::Zeroize;

pub const KDBX_LIMITS_MAX_FILE_BYTES: usize = 64 * 1024 * 1024;
pub const KDBX_LIMITS_MAX_XML_BYTES: usize = 64 * 1024 * 1024;
pub const KDBX_LIMITS_MAX_KEYFILE_BYTES: usize = 16 * 1024 * 1024;
pub const KDBX_LIMITS_MAX_ARGON2_MEMORY_BYTES: u64 = 512 * 1024 * 1024;
pub const KDBX_LIMITS_MAX_ARGON2_ITERATIONS: u64 = 1_000_000;
pub const KDBX_LIMITS_MAX_AES_ROUNDS: u64 = 100_000_000;
pub const KDBX_LIMITS_MAX_BLOCKS: u64 = 100_000;

pub const EPOCH_0001_OFFSET_SECONDS: i64 = 62_135_596_800;
pub const MIN_SUPPORTED_UNIX_SECONDS: i64 = -62_135_596_800; // 0001-01-01T00:00:00Z
pub const MAX_SUPPORTED_UNIX_SECONDS: i64 = 253_402_300_799; // 9999-12-31T23:59:59Z

pub fn encode_utf8(s: &str) -> Vec<u8> {
    s.as_bytes().to_vec()
}

/// 严格 UTF-8 解码；与旧 TS 一致跳过 UTF-8 BOM。
pub fn decode_utf8(bytes: &[u8]) -> VaultResult<String> {
    let body = if bytes.len() >= 3 && bytes[0] == 0xef && bytes[1] == 0xbb && bytes[2] == 0xbf {
        &bytes[3..]
    } else {
        bytes
    };
    String::from_utf8(body.to_vec())
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "UTF-8 字节序列无效。"))
}

pub fn constant_time_equal(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub fn concat_bytes(parts: &[&[u8]]) -> Vec<u8> {
    let total: usize = parts.iter().map(|p| p.len()).sum();
    let mut out = Vec::with_capacity(total);
    for p in parts {
        out.extend_from_slice(p);
    }
    out
}

pub fn u16_le(v: u16) -> [u8; 2] {
    v.to_le_bytes()
}

pub fn u32_le(v: u32) -> [u8; 4] {
    v.to_le_bytes()
}

pub fn u64_le(v: u64) -> [u8; 8] {
    v.to_le_bytes()
}

pub fn i32_le(v: i32) -> [u8; 4] {
    v.to_le_bytes()
}

pub fn i64_le(v: i64) -> [u8; 8] {
    v.to_le_bytes()
}

pub fn to_hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        use std::fmt::Write as _;
        let _ = write!(&mut out, "{:02x}", b);
    }
    out
}

pub fn from_hex(hex: &str) -> VaultResult<Vec<u8>> {
    let clean = hex.trim();
    if !clean.len().is_multiple_of(2) || !clean.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "十六进制编码格式无效。",
        ));
    }
    let mut out = Vec::with_capacity(clean.len() / 2);
    for i in (0..clean.len()).step_by(2) {
        let b = u8::from_str_radix(&clean[i..i + 2], 16)
            .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "十六进制编码格式无效。"))?;
        out.push(b);
    }
    Ok(out)
}

const BASE64_CHARS: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

fn base64_value(c: u8) -> Option<u8> {
    match c {
        b'A'..=b'Z' => Some(c - b'A'),
        b'a'..=b'z' => Some(c - b'a' + 26),
        b'0'..=b'9' => Some(c - b'0' + 52),
        b'+' => Some(62),
        b'/' => Some(63),
        _ => None,
    }
}

pub fn to_base64(bytes: &[u8]) -> String {
    if bytes.is_empty() {
        return String::new();
    }
    let mut out = Vec::with_capacity(bytes.len().div_ceil(3) * 4);
    let mut i = 0;
    while i < bytes.len() {
        let b0 = bytes[i];
        let b1 = if i + 1 < bytes.len() { bytes[i + 1] } else { 0 };
        let b2 = if i + 2 < bytes.len() { bytes[i + 2] } else { 0 };
        out.push(BASE64_CHARS[((b0 >> 2) & 0x3f) as usize]);
        out.push(BASE64_CHARS[(((b0 & 0x03) << 4) | ((b1 >> 4) & 0x0f)) as usize]);
        if i + 1 < bytes.len() {
            out.push(BASE64_CHARS[(((b1 & 0x0f) << 2) | ((b2 >> 6) & 0x03)) as usize]);
        } else {
            out.push(b'=');
        }
        if i + 2 < bytes.len() {
            out.push(BASE64_CHARS[(b2 & 0x3f) as usize]);
        } else {
            out.push(b'=');
        }
        i += 3;
    }
    String::from_utf8(out).expect("base64 alphabet is ASCII")
}

pub fn from_base64(input: &str) -> VaultResult<Vec<u8>> {
    let clean: Vec<u8> = input.bytes().filter(|b| !b.is_ascii_whitespace()).collect();
    if clean.is_empty() {
        return Ok(Vec::new());
    }
    if !clean.len().is_multiple_of(4) {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "Base64 编码长度无效。",
        ));
    }
    let first_pad = clean.iter().position(|&b| b == b'=');
    if let Some(pos) = first_pad {
        if pos < clean.len() - 2 {
            return Err(VaultError::new(
                ErrorCode::InvalidFile,
                "Base64 填充符位置非法。",
            ));
        }
        if pos == clean.len() - 2 && clean[clean.len() - 1] != b'=' {
            return Err(VaultError::new(
                ErrorCode::InvalidFile,
                "Base64 填充符格式非法。",
            ));
        }
    }
    let padding = if clean.ends_with(b"==") {
        2
    } else if clean.ends_with(b"=") {
        1
    } else {
        701 // unreachable marker
    };
    let pad = if padding <= 2 { padding } else { 0 };
    let out_len = (clean.len() / 4) * 3 - pad;
    let mut out = Vec::with_capacity(out_len);
    for chunk in clean.chunks(4) {
        let v0 = base64_value(chunk[0])
            .ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "Base64 字符非法。"))?;
        let v1 = base64_value(chunk[1])
            .ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "Base64 字符非法。"))?;
        let v2 = if chunk[2] == b'=' {
            0
        } else {
            base64_value(chunk[2])
                .ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "Base64 字符非法。"))?
        };
        let v3 = if chunk[3] == b'=' {
            0
        } else {
            base64_value(chunk[3])
                .ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "Base64 字符非法。"))?
        };
        let triple = ((v0 as u32) << 18) | ((v1 as u32) << 12) | ((v2 as u32) << 6) | (v3 as u32);
        if out.len() < out_len {
            out.push(((triple >> 16) & 0xff) as u8);
        }
        if out.len() < out_len {
            out.push(((triple >> 8) & 0xff) as u8);
        }
        if out.len() < out_len {
            out.push((triple & 0xff) as u8);
        }
    }
    Ok(out)
}

pub fn wipe_vec(bytes: &mut Vec<u8>) {
    bytes.zeroize();
    bytes.clear();
}

pub fn wipe_string(s: &mut String) {
    s.zeroize();
}

pub fn generate_uuid_base64() -> VaultResult<String> {
    let mut bytes = [0u8; 16];
    crate::crypto::fill_random(&mut bytes)?;
    Ok(to_base64(&bytes))
}

pub fn is_zero_uuid(uuid: &str) -> bool {
    if uuid.trim().is_empty() {
        return true;
    }
    match from_base64(uuid) {
        Ok(bytes) if bytes.len() == 16 => bytes.iter().all(|&b| b == 0),
        _ => false,
    }
}

/// 将 Unix 毫秒格式化为与旧引擎一致的 `YYYY-MM-DDTHH:MM:SS.mmmZ`（UTC）。
pub fn format_iso_ms(ms: i64) -> String {
    let nanos = (ms as i128) * 1_000_000;
    let dt = OffsetDateTime::from_unix_timestamp_nanos(nanos)
        .expect("validated timestamp range should convert to OffsetDateTime");
    let millis = ms.rem_euclid(1000);
    format!(
        "{:04}-{:02}-{:02}T{:02}:{:02}:{:02}.{:03}Z",
        dt.year(),
        u8::from(dt.month()),
        dt.day(),
        dt.hour(),
        dt.minute(),
        dt.second(),
        millis
    )
}

pub fn parse_iso_to_ms(raw: &str) -> Option<i64> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let dt = OffsetDateTime::parse(trimmed, &Rfc3339).ok()?;
    let nanos = dt.unix_timestamp_nanos();
    let ms = nanos / 1_000_000;
    i64::try_from(ms).ok()
}

/// 兼容解析 KDBX 3.1（ISO-8601）与 KDBX 4.x（Base64 Int64 秒数，自 0001-01-01T00:00:00Z）。
/// 返回 Unix 毫秒；空值返回 Ok(None)；合法 8 字节但超出支持范围返回受控 InvalidFile 错误。
pub fn parse_kdbx_time(raw: &str) -> VaultResult<Option<i64>> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    // KDBX 3.1 ISO-8601（与旧 TS 一致：仅识别以 YYYY-MM-DDT 开头）
    if trimmed.len() >= 11
        && trimmed.as_bytes()[0..4].iter().all(|b| b.is_ascii_digit())
        && trimmed.as_bytes()[4] == b'-'
        && trimmed.as_bytes()[7] == b'-'
        && trimmed.as_bytes()[10] == b'T'
    {
        return Ok(parse_iso_to_ms(trimmed));
    }
    let Ok(bytes) = from_base64(trimmed) else {
        return Ok(None);
    };
    if bytes.len() != 8 {
        return Ok(None);
    }
    let mut arr = [0u8; 8];
    arr.copy_from_slice(&bytes);
    let secs_since_0001 = i64::from_le_bytes(arr);
    let unix_seconds = secs_since_0001
        .checked_sub(EPOCH_0001_OFFSET_SECONDS)
        .ok_or_else(|| {
            VaultError::new(
                ErrorCode::InvalidFile,
                "KDBX 4.x 时间戳超出可表示范围，文件可能已损坏。",
            )
        })?;
    if !(MIN_SUPPORTED_UNIX_SECONDS..=MAX_SUPPORTED_UNIX_SECONDS).contains(&unix_seconds) {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "KDBX 4.x 时间戳超出受控支持范围，文件可能已损坏。",
        ));
    }
    let ms = unix_seconds
        .checked_mul(1000)
        .ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "KDBX 4.x 时间戳换算溢出。"))?;
    Ok(Some(ms))
}

/// 按 KDBX 版本格式化时间：KDBX4 为 Base64 LE Int64 秒数；KDBX3 为无毫秒 ISO-8601。
pub fn format_kdbx_time(ms: i64, is_kdbx4: bool) -> String {
    if is_kdbx4 {
        let unix_seconds = ms.div_euclid(1000);
        let secs_since_0001 = unix_seconds + EPOCH_0001_OFFSET_SECONDS;
        to_base64(&secs_since_0001.to_le_bytes())
    } else {
        let iso = format_iso_ms(ms);
        iso.strip_suffix(".000Z")
            .map(|prefix| format!("{prefix}Z"))
            .unwrap_or(iso)
    }
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// 受资源上限保护的 Gzip 解压（流式读取，超过 max_bytes 立即中止）。
pub fn max_output_len_checked(
    existing: usize,
    chunk: usize,
    max: usize,
    context: &str,
) -> VaultResult<()> {
    match existing.checked_add(chunk) {
        Some(total) if total <= max => Ok(()),
        _ => Err(VaultError::new(
            ErrorCode::ResourceLimit,
            format!("{context}超过安全上限（{max} 字节）。"),
        )),
    }
}
