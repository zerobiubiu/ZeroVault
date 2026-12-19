//! XXE 免疫 XML 解析/序列化与 KDBX InnerRandomStream 受保护字段流式加解密。

use crate::crypto::{sha256, sha512};
use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::types::InnerStreamCipher;
use crate::util::{decode_utf8, from_base64, to_base64};
use quick_xml::escape::escape;
use quick_xml::events::Event;
use quick_xml::Reader;

/// KeePass 协议固定的 Salsa20 8 字节 nonce。
pub const SALSA20_FIXED_NONCE: [u8; 8] = [0xe8, 0x30, 0x09, 0x4b, 0x97, 0x20, 0x5d, 0x2a];

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum XmlNode {
    Element(Element),
    Text(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Element {
    pub name: String,
    pub attrs: Vec<(String, String)>,
    pub children: Vec<XmlNode>,
}

impl Element {
    pub fn new(name: impl Into<String>) -> Self {
        Self {
            name: name.into(),
            attrs: Vec::new(),
            children: Vec::new(),
        }
    }

    pub fn with_text(name: impl Into<String>, text: impl Into<String>) -> Self {
        let mut el = Self::new(name);
        el.set_text(text);
        el
    }

    pub fn attr(&self, key: &str) -> Option<&str> {
        self.attrs
            .iter()
            .find(|(k, _)| k == key)
            .map(|(_, v)| v.as_str())
    }

    pub fn set_attr(&mut self, key: impl Into<String>, value: impl Into<String>) {
        let key = key.into();
        let value = value.into();
        if let Some((_, v)) = self.attrs.iter_mut().find(|(k, _)| *k == key) {
            *v = value;
        } else {
            self.attrs.push((key, value));
        }
    }

    pub fn remove_attr(&mut self, key: &str) {
        self.attrs.retain(|(k, _)| k != key);
    }

    pub fn push_element(&mut self, el: Element) {
        self.children.push(XmlNode::Element(el));
    }

    pub fn push_text(&mut self, text: impl Into<String>) {
        self.children.push(XmlNode::Text(text.into()));
    }

    pub fn set_text(&mut self, text: impl Into<String>) {
        self.children.clear();
        let text = text.into();
        if !text.is_empty() {
            self.children.push(XmlNode::Text(text));
        }
    }

    pub fn child_elements(&self) -> impl Iterator<Item = &Element> {
        self.children.iter().filter_map(|n| match n {
            XmlNode::Element(e) => Some(e),
            XmlNode::Text(_) => None,
        })
    }

    pub fn child_elements_mut(&mut self) -> impl Iterator<Item = &mut Element> {
        self.children.iter_mut().filter_map(|n| match n {
            XmlNode::Element(e) => Some(e),
            XmlNode::Text(_) => None,
        })
    }

    pub fn children_named<'a>(&'a self, name: &'a str) -> impl Iterator<Item = &'a Element> + 'a {
        self.child_elements().filter(move |e| e.name == name)
    }

    pub fn first_child(&self, name: &str) -> Option<&Element> {
        self.child_elements().find(|e| e.name == name)
    }

    pub fn first_child_mut(&mut self, name: &str) -> Option<&mut Element> {
        self.child_elements_mut().find(|e| e.name == name)
    }

    pub fn get_or_create_child(&mut self, name: &str) -> &mut Element {
        let exists = self.child_elements().any(|e| e.name == name);
        if !exists {
            self.push_element(Element::new(name));
        }
        self.child_elements_mut()
            .find(|e| e.name == name)
            .expect("child was ensured")
    }

    pub fn text_content(&self) -> String {
        let mut out = String::new();
        for node in &self.children {
            match node {
                XmlNode::Text(t) => out.push_str(t),
                XmlNode::Element(e) => out.push_str(&e.text_content()),
            }
        }
        out
    }

    pub fn child_text(&self, name: &str) -> String {
        self.first_child(name)
            .map(|e| e.text_content())
            .unwrap_or_default()
    }

    pub fn set_child_text(&mut self, name: &str, text: impl Into<String>) {
        self.get_or_create_child(name).set_text(text);
    }

    pub fn local_name(&self) -> &str {
        self.name.rsplit(':').next().unwrap_or(&self.name)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Document {
    pub root: Element,
}

fn has_forbidden_entity_decl(xml: &str) -> bool {
    let bytes = xml.as_bytes();
    let mut i = 0;
    while i + 2 < bytes.len() {
        if bytes[i] == b'<' && bytes[i + 1] == b'!' {
            let mut j = i + 2;
            while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                j += 1;
            }
            let rest = &xml[j..];
            let lower: String = rest
                .chars()
                .take(7)
                .collect::<String>()
                .to_ascii_lowercase();
            if lower.starts_with("doctype") || lower.starts_with("entity") {
                return true;
            }
        }
        i += 1;
    }
    false
}

fn parse_element_start(e: &quick_xml::events::BytesStart<'_>) -> VaultResult<Element> {
    let name = std::str::from_utf8(e.name().as_ref())
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "XML 元素名称不是有效 UTF-8。"))?
        .to_string();
    let mut attrs = Vec::new();
    for attr in e.attributes().with_checks(false) {
        let attr = attr.map_err(|err| {
            VaultError::new(ErrorCode::InvalidFile, format!("XML 属性格式无效：{err}"))
        })?;
        let key = std::str::from_utf8(attr.key.as_ref())
            .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "XML 属性名不是有效 UTF-8。"))?
            .to_string();
        let value = attr
            .unescape_value()
            .map_err(|err| {
                VaultError::new(ErrorCode::InvalidFile, format!("XML 属性值解码失败：{err}"))
            })?
            .into_owned();
        attrs.push((key, value));
    }
    Ok(Element {
        name,
        attrs,
        children: Vec::new(),
    })
}

/// 解析 XML，严格禁用 DOCTYPE / ENTITY 声明防止 XXE / Billion Laughs 攻击。
pub fn parse_safe_xml(xml_text: &str, expected_root: Option<&str>) -> VaultResult<Document> {
    if has_forbidden_entity_decl(xml_text) {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "检测到不安全的 XML 实体或 DOCTYPE 声明，已拒绝解析。",
        ));
    }
    let mut reader = Reader::from_str(xml_text);
    reader.config_mut().trim_text(false);
    let mut stack: Vec<Element> = Vec::new();
    let mut root: Option<Element> = None;

    loop {
        match reader.read_event() {
            Ok(Event::Start(e)) => {
                let el = parse_element_start(&e)?;
                stack.push(el);
            }
            Ok(Event::Empty(e)) => {
                let el = parse_element_start(&e)?;
                if let Some(parent) = stack.last_mut() {
                    parent.push_element(el);
                } else if root.is_none() {
                    root = Some(el);
                } else {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "XML 存在多个根节点。",
                    ));
                }
            }
            Ok(Event::End(e)) => {
                let name = std::str::from_utf8(e.name().as_ref())
                    .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "XML 结束标签无效。"))?
                    .to_string();
                let finished = stack.pop().ok_or_else(|| {
                    VaultError::new(ErrorCode::InvalidFile, "XML 结束标签与开始标签不匹配。")
                })?;
                if finished.name != name {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        format!(
                            "XML 标签不匹配：期望 </{}>，实际 </{}>。",
                            finished.name, name
                        ),
                    ));
                }
                if let Some(parent) = stack.last_mut() {
                    parent.push_element(finished);
                } else if root.is_none() {
                    root = Some(finished);
                } else {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "XML 存在多个根节点。",
                    ));
                }
            }
            Ok(Event::Text(e)) => {
                let text = e.unescape().map_err(|err| {
                    VaultError::new(ErrorCode::InvalidFile, format!("XML 文本解码失败：{err}"))
                })?;
                if let Some(parent) = stack.last_mut() {
                    parent.push_text(text.as_ref());
                } else if !text.trim().is_empty() {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "XML 根节点外存在非空白文本。",
                    ));
                }
            }
            Ok(Event::CData(e)) => {
                let bytes = e.into_inner();
                let text = decode_utf8(bytes.as_ref())?;
                if let Some(parent) = stack.last_mut() {
                    parent.push_text(text);
                }
            }
            Ok(Event::Comment(_) | Event::Decl(_) | Event::PI(_)) => {}
            Ok(Event::DocType(_)) => {
                return Err(VaultError::new(
                    ErrorCode::InvalidFile,
                    "检测到不安全的 XML 实体或 DOCTYPE 声明，已拒绝解析。",
                ));
            }
            Ok(Event::Eof) => break,
            Err(err) => {
                return Err(VaultError::new(
                    ErrorCode::InvalidFile,
                    format!("XML 格式无效：{err}"),
                ));
            }
        }
    }
    if !stack.is_empty() {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "XML 文档节点未正确闭合。",
        ));
    }
    let root =
        root.ok_or_else(|| VaultError::new(ErrorCode::InvalidFile, "XML 格式无效：缺少根节点。"))?;
    if let Some(expected) = expected_root {
        if root.name != expected {
            return Err(VaultError::new(
                ErrorCode::InvalidFile,
                format!(
                    "XML 根节点不匹配，期望 <{}>，实际 <{}>。",
                    expected, root.name
                ),
            ));
        }
    }
    Ok(Document { root })
}

fn escape_attr(value: &str) -> String {
    escape(value).replace('"', "&quot;")
}

fn write_element(el: &Element, out: &mut String) {
    out.push('<');
    out.push_str(&el.name);
    for (k, v) in &el.attrs {
        out.push(' ');
        out.push_str(k);
        out.push_str("=\"");
        out.push_str(&escape_attr(v));
        out.push('"');
    }
    if el.children.is_empty() {
        out.push_str("/>");
        return;
    }
    out.push('>');
    for child in &el.children {
        match child {
            XmlNode::Element(e) => write_element(e, out),
            XmlNode::Text(t) => out.push_str(&escape(t.as_str())),
        }
    }
    out.push_str("</");
    out.push_str(&el.name);
    out.push('>');
}

pub fn serialize_document(doc: &Document) -> String {
    let mut out = String::from("<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?>\n");
    write_element(&doc.root, &mut out);
    out
}

/// 受保护流按文档顺序对每个 `<Value Protected="True">` 进行累计偏移 XOR。
/// decrypt=true: base64 密文 -> 明文 UTF-8 文本；decrypt=false: 明文文本 -> base64 密文。
fn transform_protected_values(
    root: &mut Element,
    cipher: InnerStreamCipher,
    raw_key: &[u8],
    decrypt: bool,
) -> VaultResult<()> {
    let (key, nonce): (Vec<u8>, Vec<u8>) = match cipher {
        InnerStreamCipher::None => (Vec::new(), Vec::new()),
        InnerStreamCipher::Salsa20 => (sha256(raw_key), SALSA20_FIXED_NONCE.to_vec()),
        InnerStreamCipher::ChaCha20 => {
            let digest = sha512(raw_key);
            (digest[0..32].to_vec(), digest[32..44].to_vec())
        }
    };
    let mut offset = 0usize;

    fn xor_at(
        cipher: InnerStreamCipher,
        key: &[u8],
        nonce: &[u8],
        offset: usize,
        data: &[u8],
    ) -> VaultResult<Vec<u8>> {
        if data.is_empty() || cipher == InnerStreamCipher::None {
            return Ok(data.to_vec());
        }
        match cipher {
            InnerStreamCipher::None => Ok(data.to_vec()),
            InnerStreamCipher::Salsa20 => {
                use salsa20::cipher::{KeyIvInit, StreamCipher, StreamCipherSeek};
                let mut c = salsa20::Salsa20::new_from_slices(key, nonce).map_err(|_| {
                    VaultError::new(ErrorCode::InvalidFile, "Salsa20 密钥或 nonce 无效。")
                })?;
                c.seek(offset as u64);
                let mut out = data.to_vec();
                c.apply_keystream(&mut out);
                Ok(out)
            }
            InnerStreamCipher::ChaCha20 => {
                use chacha20::cipher::{KeyIvInit, StreamCipher, StreamCipherSeek};
                let mut c = chacha20::ChaCha20::new_from_slices(key, nonce).map_err(|_| {
                    VaultError::new(ErrorCode::InvalidFile, "ChaCha20 密钥或 nonce 无效。")
                })?;
                c.seek(offset as u64);
                let mut out = data.to_vec();
                c.apply_keystream(&mut out);
                Ok(out)
            }
        }
    }

    fn walk(
        el: &mut Element,
        cipher: InnerStreamCipher,
        key: &[u8],
        nonce: &[u8],
        decrypt: bool,
        offset: &mut usize,
    ) -> VaultResult<()> {
        if el.name == "Value"
            && el
                .attr("Protected")
                .is_some_and(|v| v.eq_ignore_ascii_case("true"))
        {
            if decrypt {
                let raw_text = el.text_content();
                let b64 = raw_text.trim();
                let raw = if b64.is_empty() {
                    Vec::new()
                } else {
                    from_base64(b64)?
                };
                let plain = xor_at(cipher, key, nonce, *offset, &raw)?;
                *offset = offset.checked_add(raw.len()).ok_or_else(|| {
                    VaultError::new(ErrorCode::ResourceLimit, "受保护流偏移溢出。")
                })?;
                let text = decode_utf8(&plain)?;
                el.set_text(text);
            } else {
                let plain = el.text_content().into_bytes();
                let encrypted = xor_at(cipher, key, nonce, *offset, &plain)?;
                *offset = offset.checked_add(plain.len()).ok_or_else(|| {
                    VaultError::new(ErrorCode::ResourceLimit, "受保护流偏移溢出。")
                })?;
                el.set_text(to_base64(&encrypted));
            }
            return Ok(());
        }
        for child in el.child_elements_mut() {
            walk(child, cipher, key, nonce, decrypt, offset)?;
        }
        Ok(())
    }

    walk(root, cipher, &key, &nonce, decrypt, &mut offset)?;
    // 显式清理派生流密钥
    drop(key);
    drop(nonce);
    Ok(())
}

pub fn decrypt_protected_values(
    root: &mut Element,
    cipher: InnerStreamCipher,
    raw_key: &[u8],
) -> VaultResult<()> {
    transform_protected_values(root, cipher, raw_key, true)
}

pub fn encrypt_protected_values(
    root: &mut Element,
    cipher: InnerStreamCipher,
    raw_key: &[u8],
) -> VaultResult<()> {
    transform_protected_values(root, cipher, raw_key, false)
}

/// 读取 KDBX XML 中第一处位于指定路径的文本（用于 HeaderHash）。
pub fn find_child_text(root: &Element, path: &[&str]) -> Option<String> {
    let mut cur = root;
    for name in path {
        cur = cur.first_child(name)?;
    }
    Some(cur.text_content())
}

/// 计算 SHA-256 辅助（供兼容旧导入器使用）。
pub fn sha256_digest(bytes: &[u8]) -> Vec<u8> {
    sha256(bytes)
}
