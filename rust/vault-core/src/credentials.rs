//! KDBX 复合密钥派生（Composite Key）与密钥文件语义：
//! 严格区分 password: None（无密码组件）与 Some("")（显式空密码组件），
//! 完整支持 XML KeyFile v1.0/v2.0（含校验和）、32B 原始、64B Hex、0 字节及任意二进制密钥文件。

use crate::crypto::{random_bytes, sha256};
use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::types::VaultCredentials;
use crate::util::{
    constant_time_equal, decode_utf8, from_base64, from_hex, to_hex, KDBX_LIMITS_MAX_KEYFILE_BYTES,
};
use crate::xml::parse_safe_xml;
use zeroize::Zeroizing;

pub const CREDENTIAL_MODE_ERROR: &str = "凭据模式无效。";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CredentialMode {
    PasswordOnly,
    EmptyPasswordOnly,
    KeyfileOnly,
    PasswordAndKeyfile,
}

pub fn parse_keyfile_component(bytes: &[u8]) -> VaultResult<Zeroizing<Vec<u8>>> {
    if bytes.len() > KDBX_LIMITS_MAX_KEYFILE_BYTES {
        return Err(VaultError::new(
            ErrorCode::InvalidKeyfile,
            "密钥文件大小超过 16 MiB 上限。",
        ));
    }

    let as_text = decode_utf8(bytes).ok();
    if let Some(text) = as_text.as_deref() {
        // 任何 XML 实体/DOCTYPE 声明一律拒绝，避免 XML 密钥文件解析被利用。
        let lower = text.to_ascii_lowercase();
        if lower.contains("<!doctype") || lower.contains("<!entity") {
            return Err(VaultError::new(
                ErrorCode::InvalidKeyfile,
                "密钥文件包含不安全的 XML 实体声明，已拒绝。",
            ));
        }
        if looks_like_xml_keyfile(text) {
            return parse_xml_keyfile(text);
        }
    }

    // KeePass 2.x 规则：32 字节原样使用；64 字节全 Hex 解码为 32 字节；其余取 SHA-256（含 0 字节文件）。
    if bytes.len() == 32 {
        return Ok(Zeroizing::new(bytes.to_vec()));
    }
    if bytes.len() == 64 {
        if let Some(text) = as_text.as_deref() {
            let trimmed = text.trim();
            if trimmed.len() == 64 && trimmed.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Ok(Zeroizing::new(from_hex(trimmed)?));
            }
        }
    }
    Ok(Zeroizing::new(sha256(bytes)))
}

fn looks_like_xml_keyfile(text: &str) -> bool {
    let mut rest = text.trim_start();
    // 跳过 <?xml ...?> 声明
    if rest.starts_with("<?xml") {
        if let Some(end) = rest.find("?>") {
            rest = rest[end + 2..].trim_start();
        } else {
            return false;
        }
    }
    // 跳过前导注释
    while rest.starts_with("<!--") {
        if let Some(end) = rest.find("-->") {
            rest = rest[end + 3..].trim_start();
        } else {
            break;
        }
    }
    if !rest.starts_with("<KeyFile") {
        return false;
    }
    matches!(
        rest.as_bytes().get("<KeyFile".len()),
        Some(b' ') | Some(b'\t') | Some(b'\r') | Some(b'\n') | Some(b'>')
    )
}

fn parse_xml_keyfile(text: &str) -> VaultResult<Zeroizing<Vec<u8>>> {
    let parse_result = (|| -> VaultResult<Zeroizing<Vec<u8>>> {
        let doc = parse_safe_xml(text, Some("KeyFile"))?;
        let root = &doc.root;
        let meta = root.first_child("Meta").ok_or_else(|| {
            VaultError::new(
                ErrorCode::InvalidKeyfile,
                "XML 密钥文件缺少 Meta/Key/Data 节点。",
            )
        })?;
        let key = root.first_child("Key").ok_or_else(|| {
            VaultError::new(
                ErrorCode::InvalidKeyfile,
                "XML 密钥文件缺少 Meta/Key/Data 节点。",
            )
        })?;
        let data = key.first_child("Data").ok_or_else(|| {
            VaultError::new(
                ErrorCode::InvalidKeyfile,
                "XML 密钥文件缺少 Meta/Key/Data 节点。",
            )
        })?;
        let version = meta.child_text("Version").trim().to_string();
        let raw_content = data.text_content();
        let parsed = if version_is_major(&version, 1) {
            from_base64(&raw_content)?
        } else if version_is_major(&version, 2) {
            let compact: String = raw_content.chars().filter(|c| !c.is_whitespace()).collect();
            let parsed = from_hex(&compact)?;
            let hash_attr = data
                .attr("Hash")
                .map(str::trim)
                .ok_or_else(|| {
                    VaultError::new(
                        ErrorCode::InvalidKeyfile,
                        "XML v2 密钥文件缺少有效的 4 字节 Hash 校验属性。",
                    )
                })?
                .to_string();
            if hash_attr.len() != 8 || !hash_attr.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Err(VaultError::new(
                    ErrorCode::InvalidKeyfile,
                    "XML v2 密钥文件缺少有效的 4 字节 Hash 校验属性。",
                ));
            }
            let expected = from_hex(&hash_attr)?;
            let actual = sha256(&parsed);
            if !constant_time_equal(&actual[0..4], &expected) {
                return Err(VaultError::new(
                    ErrorCode::InvalidKeyfile,
                    "XML v2 密钥文件校验和不匹配，文件可能已损坏。",
                ));
            }
            parsed
        } else {
            return Err(VaultError::new(
                ErrorCode::InvalidKeyfile,
                format!(
                    "不支持的 XML 密钥文件版本：{}",
                    if version.is_empty() {
                        "未知"
                    } else {
                        &version
                    }
                ),
            ));
        };
        if parsed.len() != 32 {
            return Err(VaultError::new(
                ErrorCode::InvalidKeyfile,
                format!(
                    "XML 密钥文件解码后应为 32 字节，实际为 {} 字节。",
                    parsed.len()
                ),
            ));
        }
        Ok(Zeroizing::new(parsed))
    })();

    match parse_result {
        Ok(v) => Ok(v),
        Err(err) if err.code == ErrorCode::InvalidKeyfile => Err(err),
        Err(_) => Err(VaultError::new(
            ErrorCode::InvalidKeyfile,
            "XML 密钥文件解析失败，不会退回为普通二进制哈希。",
        )),
    }
}

fn version_is_major(version: &str, major: u32) -> bool {
    let mut parts = version.split('.');
    let first = parts.next().and_then(|p| p.parse::<u32>().ok());
    if first != Some(major) {
        return false;
    }
    parts.all(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
}

/// 派生 32 字节 KDBX 复合密钥（Composite Key）。
pub fn derive_composite_key(credentials: &VaultCredentials) -> VaultResult<Zeroizing<Vec<u8>>> {
    if let Some(existing) = &credentials.composite_override {
        if existing.len() == 32 {
            return Ok(existing.clone());
        }
        return Err(VaultError::new(
            ErrorCode::InvalidCredentials,
            "内存中的复合密钥长度非法。",
        ));
    }
    if credentials.password.is_none() && credentials.key_file.is_none() {
        return Err(VaultError::new(
            ErrorCode::InvalidCredentials,
            "至少需要提供主密码（可为空字符串）或密钥文件。",
        ));
    }
    let mut components: Vec<Zeroizing<Vec<u8>>> = Vec::new();
    if let Some(password) = credentials.password.as_deref() {
        components.push(Zeroizing::new(sha256(password.as_bytes())));
    }
    if let Some(key_file) = credentials.key_file.as_deref() {
        components.push(parse_keyfile_component(key_file)?);
    }
    let mut merged: Vec<u8> = Vec::new();
    for c in &components {
        merged.extend_from_slice(c);
    }
    let result = Zeroizing::new(sha256(&merged));
    // merged 被 Zeroizing 包裹前立即手工清零（在析构前）
    use zeroize::Zeroize;
    merged.zeroize();
    Ok(result)
}

pub fn build_credentials_from_mode(
    mode: CredentialMode,
    password_text: &str,
    key_file: Option<Vec<u8>>,
) -> VaultResult<VaultCredentials> {
    match mode {
        CredentialMode::PasswordOnly => {
            Ok(VaultCredentials::new(Some(password_text.to_string()), None))
        }
        CredentialMode::EmptyPasswordOnly => Ok(VaultCredentials::empty_password()),
        CredentialMode::KeyfileOnly => {
            let key_file = key_file.ok_or_else(|| {
                VaultError::new(
                    ErrorCode::InvalidKeyfile,
                    "仅密钥文件模式必须提供密钥文件。",
                )
            })?;
            Ok(VaultCredentials::keyfile_only(key_file))
        }
        CredentialMode::PasswordAndKeyfile => {
            let key_file = key_file.ok_or_else(|| {
                VaultError::new(
                    ErrorCode::InvalidKeyfile,
                    "主密码 + 密钥文件模式必须提供密钥文件。",
                )
            })?;
            Ok(VaultCredentials::password_and_keyfile(
                password_text,
                key_file,
            ))
        }
    }
}

/// 生成标准 KeePass XML v2.0 密钥文件（带 4 字节 SHA-256 校验和）。
pub fn generate_keyfile_v2() -> VaultResult<Vec<u8>> {
    let key = Zeroizing::new(random_bytes(32)?);
    let key_bytes: &[u8] = &key;
    let hash4 = sha256(key_bytes);
    let hex_key = to_hex(key_bytes).to_ascii_uppercase();
    let formatted = hex_key
        .as_bytes()
        .chunks(8)
        .map(|chunk| std::str::from_utf8(chunk).expect("hex is ASCII"))
        .collect::<Vec<_>>()
        .join(" ");
    let hash_hex = to_hex(&hash4[..4]).to_ascii_uppercase();
    let xml = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<KeyFile>\n\t<Meta>\n\t\t<Version>2.0</Version>\n\t</Meta>\n\t<Key>\n\t\t<Data Hash=\"{}\">\n\t\t\t{}\n\t\t</Data>\n\t</Key>\n</KeyFile>\n",
        hash_hex, formatted
    );
    Ok(xml.into_bytes())
}
