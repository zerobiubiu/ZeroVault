//! KDBX 3.1 / 4.0 / 4.1 二进制外层头、VariantDictionary、内层头及块流编解码。

use crate::crypto::{hmac_sha256, sha256, sha512};
use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::types::{
    InnerStreamCipher, KdbxCipher, KdbxCompression, KdbxKdfType, KdbxVersion, KdfParams,
};
use crate::util::{
    concat_bytes, constant_time_equal, decode_utf8, i32_le, i64_le, to_hex, u16_le, u32_le, u64_le,
    KDBX_LIMITS_MAX_AES_ROUNDS, KDBX_LIMITS_MAX_ARGON2_ITERATIONS,
    KDBX_LIMITS_MAX_ARGON2_MEMORY_BYTES, KDBX_LIMITS_MAX_BLOCKS, KDBX_LIMITS_MAX_FILE_BYTES,
};
use zeroize::Zeroizing;

pub const KDBX_SIG_1: u32 = 0x9aa2_d903;
pub const KDBX_SIG_2: u32 = 0xb54b_fb67;
pub const HEADER_HMAC_INDEX: u64 = u64::MAX;

pub const CIPHER_UUID_AES256: [u8; 16] = [
    0x31, 0xc1, 0xf2, 0xe6, 0xbf, 0x71, 0x43, 0x50, 0xbe, 0x58, 0x05, 0x21, 0x6a, 0xfc, 0x5a, 0xff,
];
pub const CIPHER_UUID_CHACHA20: [u8; 16] = [
    0xd6, 0x03, 0x8a, 0x2b, 0x8b, 0x6f, 0x4c, 0xb5, 0xa5, 0x24, 0x33, 0x9a, 0x31, 0xdb, 0xb5, 0x9a,
];
pub const CIPHER_UUID_TWOFISH: [u8; 16] = [
    0xad, 0x68, 0xf2, 0x9f, 0x57, 0x6f, 0x4b, 0xb9, 0xa3, 0x6a, 0xd4, 0x7a, 0xf9, 0x65, 0x34, 0x6c,
];
pub const KDF_UUID_AES: [u8; 16] = [
    0xc9, 0xd9, 0xf3, 0x9a, 0x62, 0x8a, 0x44, 0x60, 0xbf, 0x74, 0x0d, 0x08, 0xc1, 0x8a, 0x4f, 0xea,
];
pub const KDF_UUID_ARGON2D: [u8; 16] = [
    0xef, 0x63, 0x6d, 0xdf, 0x8c, 0x29, 0x44, 0x4b, 0x91, 0xf7, 0xa9, 0xa4, 0x03, 0xe3, 0x0a, 0x0c,
];
pub const KDF_UUID_ARGON2ID: [u8; 16] = [
    0x9e, 0x29, 0x8b, 0x19, 0x56, 0xdb, 0x47, 0x73, 0xb2, 0x3d, 0xfc, 0x3e, 0xc6, 0xf0, 0xa1, 0xe6,
];

pub const OUTER_COMMENT: u8 = 1;
pub const OUTER_CIPHER_ID: u8 = 2;
pub const OUTER_COMPRESSION_FLAGS: u8 = 3;
pub const OUTER_MASTER_SEED: u8 = 4;
pub const OUTER_TRANSFORM_SEED: u8 = 5;
pub const OUTER_TRANSFORM_ROUNDS: u8 = 6;
pub const OUTER_ENCRYPTION_IV: u8 = 7;
pub const OUTER_PROTECTED_STREAM_KEY: u8 = 8;
pub const OUTER_STREAM_START_BYTES: u8 = 9;
pub const OUTER_INNER_RANDOM_STREAM_ID: u8 = 10;
pub const OUTER_KDF_PARAMETERS: u8 = 11;
pub const OUTER_PUBLIC_CUSTOM_DATA: u8 = 12;

pub const INNER_END: u8 = 0x00;
pub const INNER_RANDOM_STREAM_ID: u8 = 0x01;
pub const INNER_RANDOM_STREAM_KEY: u8 = 0x02;
pub const INNER_BINARY: u8 = 0x03;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum VariantValue {
    U32(u32),
    U64(u64),
    Bool(bool),
    I32(i32),
    I64(i64),
    String(String),
    Bytes(Vec<u8>),
    /// 未知值类型按扩展容错原样保留（type_id + 原始字节）。
    Unknown {
        type_id: u8,
        data: Vec<u8>,
    },
}

impl VariantValue {
    pub fn as_bytes(&self) -> Option<&[u8]> {
        match self {
            Self::Bytes(b) => Some(b),
            _ => None,
        }
    }

    pub fn as_u64(&self) -> Option<u64> {
        match self {
            Self::U64(v) => Some(*v),
            _ => None,
        }
    }

    pub fn as_u32(&self) -> Option<u32> {
        match self {
            Self::U32(v) => Some(*v),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VariantEntry {
    pub name: String,
    pub value: VariantValue,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VariantDictionary {
    pub version: u16,
    pub entries: Vec<VariantEntry>,
}

impl VariantDictionary {
    pub fn get(&self, name: &str) -> Option<&VariantValue> {
        self.entries
            .iter()
            .find(|e| e.name == name)
            .map(|e| &e.value)
    }

    pub fn set(&mut self, name: &str, value: VariantValue) {
        if let Some(entry) = self.entries.iter_mut().find(|e| e.name == name) {
            entry.value = value;
        } else {
            self.entries.push(VariantEntry {
                name: name.to_string(),
                value,
            });
        }
    }

    pub fn new() -> Self {
        Self {
            version: 0x0100,
            entries: Vec::new(),
        }
    }
}

pub fn parse_variant_dictionary(bytes: &[u8]) -> VaultResult<VariantDictionary> {
    let mut cur = Cursor::new(bytes);
    let version = cur.read_u16()?;
    if (version & 0xff00) != 0x0100 {
        return Err(VaultError::new(
            ErrorCode::UnsupportedFormat,
            format!("不支持的 VariantDictionary 版本：0x{version:x}"),
        ));
    }
    let mut entries = Vec::new();
    while cur.remaining() > 0 {
        let type_id = cur.read_u8()?;
        if type_id == 0 {
            break;
        }
        let name_len = cur.read_u32()? as usize;
        let name = decode_utf8(cur.read_bytes(name_len)?)?;
        let val_len = cur.read_u32()? as usize;
        let val_bytes = cur.read_bytes(val_len)?;
        let value = match type_id {
            0x04 => {
                if val_bytes.len() != 4 {
                    return Err(invalid_vd_len(&name, "uint32"));
                }
                VariantValue::U32(u32::from_le_bytes(val_bytes.try_into().unwrap()))
            }
            0x05 => {
                if val_bytes.len() != 8 {
                    return Err(invalid_vd_len(&name, "uint64"));
                }
                VariantValue::U64(u64::from_le_bytes(val_bytes.try_into().unwrap()))
            }
            0x08 => {
                if val_bytes.len() != 1 {
                    return Err(invalid_vd_len(&name, "bool"));
                }
                VariantValue::Bool(val_bytes[0] != 0)
            }
            0x0c => {
                if val_bytes.len() != 4 {
                    return Err(invalid_vd_len(&name, "int32"));
                }
                VariantValue::I32(i32::from_le_bytes(val_bytes.try_into().unwrap()))
            }
            0x0d => {
                if val_bytes.len() != 8 {
                    return Err(invalid_vd_len(&name, "int64"));
                }
                VariantValue::I64(i64::from_le_bytes(val_bytes.try_into().unwrap()))
            }
            0x18 => VariantValue::String(decode_utf8(val_bytes)?),
            0x42 => VariantValue::Bytes(val_bytes.to_vec()),
            other => VariantValue::Unknown {
                type_id: other,
                data: val_bytes.to_vec(),
            },
        };
        entries.push(VariantEntry { name, value });
    }
    Ok(VariantDictionary { version, entries })
}

fn invalid_vd_len(name: &str, kind: &str) -> VaultError {
    VaultError::new(
        ErrorCode::InvalidFile,
        format!("VariantDictionary {kind} 字段 {name} 长度无效。"),
    )
}

pub fn serialize_variant_dictionary(vd: &VariantDictionary) -> VaultResult<Vec<u8>> {
    let mut out = Vec::new();
    out.extend_from_slice(&u16_le(vd.version));
    for entry in &vd.entries {
        let name = entry.name.as_bytes();
        let val: Vec<u8> = match &entry.value {
            VariantValue::U32(v) => u32_le(*v).to_vec(),
            VariantValue::U64(v) => u64_le(*v).to_vec(),
            VariantValue::Bool(v) => vec![if *v { 1 } else { 0 }],
            VariantValue::I32(v) => i32_le(*v).to_vec(),
            VariantValue::I64(v) => i64_le(*v).to_vec(),
            VariantValue::String(v) => v.as_bytes().to_vec(),
            VariantValue::Bytes(v) => v.clone(),
            VariantValue::Unknown { type_id, data } => {
                out.push(*type_id);
                out.extend_from_slice(&u32_le(name.len() as u32));
                out.extend_from_slice(name);
                out.extend_from_slice(&u32_le(data.len() as u32));
                out.extend_from_slice(data);
                continue;
            }
        };
        let type_id = match &entry.value {
            VariantValue::U32(_) => 0x04,
            VariantValue::U64(_) => 0x05,
            VariantValue::Bool(_) => 0x08,
            VariantValue::I32(_) => 0x0c,
            VariantValue::I64(_) => 0x0d,
            VariantValue::String(_) => 0x18,
            VariantValue::Bytes(_) => 0x42,
            VariantValue::Unknown { .. } => unreachable!(),
        };
        out.push(type_id);
        out.extend_from_slice(&u32_le(name.len() as u32));
        out.extend_from_slice(name);
        out.extend_from_slice(&u32_le(val.len() as u32));
        out.extend_from_slice(&val);
    }
    out.push(0x00);
    Ok(out)
}

pub fn cipher_from_uuid(uuid: &[u8]) -> VaultResult<KdbxCipher> {
    if constant_time_equal(uuid, &CIPHER_UUID_AES256) {
        Ok(KdbxCipher::Aes256Cbc)
    } else if constant_time_equal(uuid, &CIPHER_UUID_CHACHA20) {
        Ok(KdbxCipher::ChaCha20)
    } else if constant_time_equal(uuid, &CIPHER_UUID_TWOFISH) {
        Ok(KdbxCipher::TwofishCbc)
    } else {
        Err(VaultError::new(
            ErrorCode::UnsupportedAlgorithm,
            format!("不支持的加密算法 UUID：{}", to_hex(uuid)),
        ))
    }
}

pub fn uuid_from_cipher(cipher: KdbxCipher) -> [u8; 16] {
    match cipher {
        KdbxCipher::Aes256Cbc => CIPHER_UUID_AES256,
        KdbxCipher::ChaCha20 => CIPHER_UUID_CHACHA20,
        KdbxCipher::TwofishCbc => CIPHER_UUID_TWOFISH,
    }
}

#[derive(Debug, Clone)]
pub struct UnknownOuterField {
    pub id: u8,
    pub data: Vec<u8>,
}

#[derive(Debug, Clone)]
pub struct ParsedOuterHeader {
    pub version: KdbxVersion,
    pub major: u16,
    pub minor: u16,
    pub cipher: KdbxCipher,
    pub compression: KdbxCompression,
    pub master_seed: Vec<u8>,
    pub encryption_iv: Vec<u8>,
    pub kdf: KdfParams,
    pub stream_start_bytes: Option<Vec<u8>>,
    pub protected_stream_key3: Option<Vec<u8>>,
    pub inner_stream_cipher3: Option<InnerStreamCipher>,
    pub comment: Option<Vec<u8>>,
    pub public_custom_data_raw: Option<Vec<u8>>,
    pub unknown_fields: Vec<UnknownOuterField>,
    pub raw_header_bytes: Vec<u8>,
    pub payload_offset: usize,
}

struct Cursor<'a> {
    data: &'a [u8],
    pos: usize,
}

impl<'a> Cursor<'a> {
    fn new(data: &'a [u8]) -> Self {
        Self { data, pos: 0 }
    }

    fn offset(&self) -> usize {
        self.pos
    }

    fn remaining(&self) -> usize {
        self.data.len().saturating_sub(self.pos)
    }

    fn take(&mut self, n: usize) -> VaultResult<&'a [u8]> {
        if self
            .pos
            .checked_add(n)
            .is_none_or(|end| end > self.data.len())
        {
            return Err(VaultError::new(
                ErrorCode::InvalidFile,
                "KDBX 二进制流意外截断。",
            ));
        }
        let slice = &self.data[self.pos..self.pos + n];
        self.pos += n;
        Ok(slice)
    }

    fn read_u8(&mut self) -> VaultResult<u8> {
        Ok(self.take(1)?[0])
    }

    fn read_u16(&mut self) -> VaultResult<u16> {
        Ok(u16::from_le_bytes(self.take(2)?.try_into().unwrap()))
    }

    fn read_u32(&mut self) -> VaultResult<u32> {
        Ok(u32::from_le_bytes(self.take(4)?.try_into().unwrap()))
    }

    fn read_bytes(&mut self, n: usize) -> VaultResult<&'a [u8]> {
        self.take(n)
    }
}

impl Default for VariantDictionary {
    fn default() -> Self {
        Self::new()
    }
}

pub fn parse_outer_header(file_bytes: &[u8]) -> VaultResult<ParsedOuterHeader> {
    if file_bytes.len() > KDBX_LIMITS_MAX_FILE_BYTES {
        return Err(VaultError::new(
            ErrorCode::ResourceLimit,
            "KDBX 文件大小超过 64 MiB 安全限制。",
        ));
    }
    if file_bytes.len() < 12 {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "文件过小，不是有效的 KDBX 文件。",
        ));
    }
    let mut cur = Cursor::new(file_bytes);
    let sig1 = cur.read_u32()?;
    let sig2 = cur.read_u32()?;
    if sig1 != KDBX_SIG_1 || sig2 != KDBX_SIG_2 {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "文件签名不匹配，不是标准的 KDBX 3.x / 4.x 数据库。",
        ));
    }
    let version_word = cur.read_u32()?;
    let minor = (version_word & 0xffff) as u16;
    let major = ((version_word >> 16) & 0xffff) as u16;
    let version = KdbxVersion::from_major_minor(major, minor)?;
    let is_kdbx4 = major == 4;

    let mut cipher: Option<KdbxCipher> = None;
    let mut compression = KdbxCompression::Gzip;
    let mut master_seed: Option<Vec<u8>> = None;
    let mut transform_seed: Option<Vec<u8>> = None;
    let mut transform_rounds: Option<u64> = None;
    let mut encryption_iv: Option<Vec<u8>> = None;
    let mut protected_stream_key3: Option<Vec<u8>> = None;
    let mut stream_start_bytes: Option<Vec<u8>> = None;
    let mut inner_stream_cipher3: Option<InnerStreamCipher> = None;
    let mut kdf_params_raw: Option<Vec<u8>> = None;
    let mut comment: Option<Vec<u8>> = None;
    let mut public_custom_data_raw: Option<Vec<u8>> = None;
    let mut unknown_fields = Vec::new();

    loop {
        let field_id = cur.read_u8()?;
        let field_len = if is_kdbx4 {
            cur.read_u32()? as usize
        } else {
            cur.read_u16()? as usize
        };
        let field_data = cur.read_bytes(field_len)?.to_vec();
        if field_id == 0 {
            break;
        }
        match field_id {
            OUTER_COMMENT => comment = Some(field_data),
            OUTER_CIPHER_ID => {
                if field_data.len() != 16 {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "CIPHER_ID 长度必须为 16 字节。",
                    ));
                }
                cipher = Some(cipher_from_uuid(&field_data)?);
            }
            OUTER_COMPRESSION_FLAGS => {
                if field_data.len() != 4 {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "COMPRESSION_FLAGS 长度必须为 4 字节。",
                    ));
                }
                let flag = u32::from_le_bytes(field_data.as_slice().try_into().unwrap());
                compression = match flag {
                    0 => KdbxCompression::None,
                    1 => KdbxCompression::Gzip,
                    other => {
                        return Err(VaultError::new(
                            ErrorCode::UnsupportedAlgorithm,
                            format!("不支持的压缩算法标记：{other}"),
                        ))
                    }
                };
            }
            OUTER_MASTER_SEED => master_seed = Some(field_data),
            OUTER_TRANSFORM_SEED => transform_seed = Some(field_data),
            OUTER_TRANSFORM_ROUNDS => {
                if field_data.len() != 8 {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "TRANSFORM_ROUNDS 长度必须为 8 字节。",
                    ));
                }
                transform_rounds = Some(u64::from_le_bytes(
                    field_data.as_slice().try_into().unwrap(),
                ));
            }
            OUTER_ENCRYPTION_IV => encryption_iv = Some(field_data),
            OUTER_PROTECTED_STREAM_KEY => protected_stream_key3 = Some(field_data),
            OUTER_STREAM_START_BYTES => stream_start_bytes = Some(field_data),
            OUTER_INNER_RANDOM_STREAM_ID => {
                if field_data.len() != 4 {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "INNER_RANDOM_STREAM_ID 长度必须为 4 字节。",
                    ));
                }
                let id = u32::from_le_bytes(field_data.as_slice().try_into().unwrap());
                inner_stream_cipher3 = Some(InnerStreamCipher::from_id(id)?);
            }
            OUTER_KDF_PARAMETERS => kdf_params_raw = Some(field_data),
            OUTER_PUBLIC_CUSTOM_DATA => public_custom_data_raw = Some(field_data),
            _ => unknown_fields.push(UnknownOuterField {
                id: field_id,
                data: field_data,
            }),
        }
    }

    let cipher = cipher.ok_or_else(|| {
        VaultError::new(
            ErrorCode::InvalidFile,
            "KDBX 外层头缺少必要加密字段（CIPHER / MASTER_SEED / IV）。",
        )
    })?;
    let master_seed = master_seed.ok_or_else(|| {
        VaultError::new(
            ErrorCode::InvalidFile,
            "KDBX 外层头缺少必要加密字段（CIPHER / MASTER_SEED / IV）。",
        )
    })?;
    let encryption_iv = encryption_iv.ok_or_else(|| {
        VaultError::new(
            ErrorCode::InvalidFile,
            "KDBX 外层头缺少必要加密字段（CIPHER / MASTER_SEED / IV）。",
        )
    })?;
    if master_seed.len() != 32 {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            format!(
                "MASTER_SEED 长度必须为 32 字节，实际为 {} 字节。",
                master_seed.len()
            ),
        ));
    }
    let expected_iv_len = cipher.iv_len();
    if encryption_iv.len() != expected_iv_len {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            format!(
                "ENCRYPTION_IV 长度必须为 {expected_iv_len} 字节，实际为 {} 字节。",
                encryption_iv.len()
            ),
        ));
    }

    let kdf =
        if is_kdbx4 {
            let raw = kdf_params_raw.ok_or_else(|| {
                VaultError::new(
                    ErrorCode::InvalidFile,
                    "KDBX 4.x 缺少 KDF_PARAMETERS 字段。",
                )
            })?;
            let vd = parse_variant_dictionary(&raw)?;
            let uuid = vd.get("$UUID").and_then(|v| v.as_bytes()).ok_or_else(|| {
                VaultError::new(ErrorCode::InvalidFile, "KDF_PARAMETERS 缺少 $UUID 字段。")
            })?;
            if constant_time_equal(uuid, &KDF_UUID_ARGON2D)
                || constant_time_equal(uuid, &KDF_UUID_ARGON2ID)
            {
                let salt = vd.get("S").and_then(|v| v.as_bytes()).ok_or_else(|| {
                    VaultError::new(ErrorCode::InvalidFile, "Argon2 KDF 参数不完整。")
                })?;
                let memory = vd.get("M").and_then(|v| v.as_u64()).ok_or_else(|| {
                    VaultError::new(ErrorCode::InvalidFile, "Argon2 KDF 参数不完整。")
                })?;
                let iterations = vd.get("I").and_then(|v| v.as_u64()).ok_or_else(|| {
                    VaultError::new(ErrorCode::InvalidFile, "Argon2 KDF 参数不完整。")
                })?;
                let parallelism = vd.get("P").and_then(|v| v.as_u32()).ok_or_else(|| {
                    VaultError::new(ErrorCode::InvalidFile, "Argon2 KDF 参数不完整。")
                })?;
                if salt.len() < 8
                    || memory < 8192
                    || iterations < 1
                    || parallelism == 0
                    || parallelism > 64
                {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "Argon2 KDF 参数不合法（内存/迭代/并行度/盐值低于协议下界）。",
                    ));
                }
                if memory > KDBX_LIMITS_MAX_ARGON2_MEMORY_BYTES
                    || iterations > KDBX_LIMITS_MAX_ARGON2_ITERATIONS
                {
                    return Err(VaultError::new(
                        ErrorCode::ResourceLimit,
                        "Argon2 参数超出设备安全上限。",
                    ));
                }
                let argon_version = match vd.get("V") {
                    Some(VariantValue::U32(v)) => *v,
                    Some(_) => {
                        return Err(VaultError::new(
                            ErrorCode::InvalidFile,
                            "Argon2 版本号字段长度无效。",
                        ))
                    }
                    None => 0x13,
                };
                if argon_version != 0x10 && argon_version != 0x13 {
                    return Err(VaultError::new(
                        ErrorCode::UnsupportedAlgorithm,
                        format!("不支持的 Argon2 版本号：0x{argon_version:x}"),
                    ));
                }
                KdfParams {
                    kind: if constant_time_equal(uuid, &KDF_UUID_ARGON2D) {
                        KdbxKdfType::Argon2d
                    } else {
                        KdbxKdfType::Argon2id
                    },
                    salt: Zeroizing::new(salt.to_vec()),
                    rounds: None,
                    iterations: Some(iterations),
                    memory_bytes: Some(memory),
                    parallelism: Some(parallelism),
                    version: Some(argon_version),
                }
            } else if constant_time_equal(uuid, &KDF_UUID_AES) {
                let salt = vd.get("S").and_then(|v| v.as_bytes()).ok_or_else(|| {
                    VaultError::new(ErrorCode::InvalidFile, "AES-KDF 参数不完整。")
                })?;
                let rounds = vd.get("R").and_then(|v| v.as_u64()).ok_or_else(|| {
                    VaultError::new(ErrorCode::InvalidFile, "AES-KDF 参数不完整。")
                })?;
                if rounds > KDBX_LIMITS_MAX_AES_ROUNDS {
                    return Err(VaultError::new(
                        ErrorCode::ResourceLimit,
                        "AES-KDF 轮数超出设备安全上限。",
                    ));
                }
                KdfParams {
                    kind: KdbxKdfType::AesKdf,
                    salt: Zeroizing::new(salt.to_vec()),
                    rounds: Some(rounds),
                    iterations: None,
                    memory_bytes: None,
                    parallelism: None,
                    version: None,
                }
            } else {
                return Err(VaultError::new(
                    ErrorCode::UnsupportedAlgorithm,
                    format!("不支持的 KDF UUID：{}", to_hex(uuid)),
                ));
            }
        } else {
            let transform_seed = transform_seed.ok_or_else(|| {
                VaultError::new(ErrorCode::InvalidFile, "KDBX 3.1 外层头缺少必需参数。")
            })?;
            let transform_rounds = transform_rounds.ok_or_else(|| {
                VaultError::new(ErrorCode::InvalidFile, "KDBX 3.1 外层头缺少必需参数。")
            })?;
            if stream_start_bytes.is_none() || protected_stream_key3.is_none() {
                return Err(VaultError::new(
                    ErrorCode::InvalidFile,
                    "KDBX 3.1 外层头缺少必需参数。",
                ));
            }
            if transform_rounds > KDBX_LIMITS_MAX_AES_ROUNDS {
                return Err(VaultError::new(
                    ErrorCode::ResourceLimit,
                    "KDBX 3.1 AES-KDF 轮数超出安全上限。",
                ));
            }
            KdfParams {
                kind: KdbxKdfType::AesKdf,
                salt: Zeroizing::new(transform_seed),
                rounds: Some(transform_rounds),
                iterations: None,
                memory_bytes: None,
                parallelism: None,
                version: None,
            }
        };

    let payload_offset = cur.offset();
    Ok(ParsedOuterHeader {
        version,
        major,
        minor,
        cipher,
        compression,
        master_seed,
        encryption_iv,
        kdf,
        stream_start_bytes,
        protected_stream_key3,
        inner_stream_cipher3,
        comment,
        public_custom_data_raw,
        unknown_fields,
        raw_header_bytes: file_bytes[..payload_offset].to_vec(),
        payload_offset,
    })
}

#[allow(clippy::too_many_arguments)]
pub fn serialize_outer_header(
    version: KdbxVersion,
    cipher: KdbxCipher,
    compression: KdbxCompression,
    master_seed: &[u8],
    encryption_iv: &[u8],
    kdf: &KdfParams,
    stream_start_bytes: Option<&[u8]>,
    protected_stream_key3: Option<&[u8]>,
    inner_stream_cipher3: Option<InnerStreamCipher>,
    comment: Option<&[u8]>,
    public_custom_data_raw: Option<&[u8]>,
    unknown_fields: &[UnknownOuterField],
) -> VaultResult<Vec<u8>> {
    let is_kdbx4 = version.is_kdbx4();
    let (major, minor) = version.major_minor();
    let version_word = ((major as u32) << 16) | (minor as u32);
    let mut out = Vec::new();
    out.extend_from_slice(&u32_le(KDBX_SIG_1));
    out.extend_from_slice(&u32_le(KDBX_SIG_2));
    out.extend_from_slice(&u32_le(version_word));

    let mut push_field = |id: u8, data: &[u8]| -> VaultResult<()> {
        if !is_kdbx4 && data.len() > u16::MAX as usize {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "KDBX 3.1 外层头字段长度超过 65535 字节。",
            ));
        }
        out.push(id);
        if is_kdbx4 {
            out.extend_from_slice(&u32_le(data.len() as u32));
        } else {
            out.extend_from_slice(&u16_le(data.len() as u16));
        }
        out.extend_from_slice(data);
        Ok(())
    };

    if let Some(c) = comment {
        push_field(OUTER_COMMENT, c)?;
    }
    push_field(OUTER_CIPHER_ID, &uuid_from_cipher(cipher))?;
    push_field(
        OUTER_COMPRESSION_FLAGS,
        &u32_le(match compression {
            KdbxCompression::Gzip => 1,
            KdbxCompression::None => 0,
        }),
    )?;
    push_field(OUTER_MASTER_SEED, master_seed)?;
    if !is_kdbx4 {
        push_field(OUTER_TRANSFORM_SEED, &kdf.salt)?;
        push_field(OUTER_TRANSFORM_ROUNDS, &u64_le(kdf.rounds.unwrap_or(60000)))?;
    }
    push_field(OUTER_ENCRYPTION_IV, encryption_iv)?;
    if !is_kdbx4 {
        let psk = protected_stream_key3.ok_or_else(|| {
            VaultError::new(ErrorCode::InvalidFile, "KDBX 3.1 缺少 protectedStreamKey。")
        })?;
        let start = stream_start_bytes.ok_or_else(|| {
            VaultError::new(ErrorCode::InvalidFile, "KDBX 3.1 缺少 streamStartBytes。")
        })?;
        push_field(OUTER_PROTECTED_STREAM_KEY, psk)?;
        push_field(OUTER_STREAM_START_BYTES, start)?;
        push_field(
            OUTER_INNER_RANDOM_STREAM_ID,
            &u32_le(
                inner_stream_cipher3
                    .unwrap_or(InnerStreamCipher::Salsa20)
                    .id(),
            ),
        )?;
    } else {
        let mut vd = VariantDictionary::new();
        match kdf.kind {
            KdbxKdfType::AesKdf => {
                vd.set("$UUID", VariantValue::Bytes(KDF_UUID_AES.to_vec()));
                vd.set("S", VariantValue::Bytes(kdf.salt.to_vec()));
                vd.set("R", VariantValue::U64(kdf.rounds.unwrap_or(60000)));
            }
            KdbxKdfType::Argon2d | KdbxKdfType::Argon2id => {
                let uuid = if kdf.kind == KdbxKdfType::Argon2d {
                    KDF_UUID_ARGON2D
                } else {
                    KDF_UUID_ARGON2ID
                };
                vd.set("$UUID", VariantValue::Bytes(uuid.to_vec()));
                vd.set("S", VariantValue::Bytes(kdf.salt.to_vec()));
                vd.set("P", VariantValue::U32(kdf.parallelism.unwrap_or(2)));
                vd.set(
                    "M",
                    VariantValue::U64(kdf.memory_bytes.unwrap_or(16 * 1024 * 1024)),
                );
                vd.set("I", VariantValue::U64(kdf.iterations.unwrap_or(2)));
                vd.set("V", VariantValue::U32(kdf.version.unwrap_or(0x13)));
            }
        }
        let raw_vd = serialize_variant_dictionary(&vd)?;
        push_field(OUTER_KDF_PARAMETERS, &raw_vd)?;
        if let Some(pcd) = public_custom_data_raw {
            push_field(OUTER_PUBLIC_CUSTOM_DATA, pcd)?;
        }
    }
    for field in unknown_fields {
        push_field(field.id, &field.data)?;
    }
    push_field(0, &[0x0d, 0x0a, 0x0d, 0x0a])?;
    Ok(out)
}

#[derive(Debug, Clone)]
pub struct InnerBinaryAttachment {
    pub flags: u8,
    pub data: Zeroizing<Vec<u8>>,
}

impl InnerBinaryAttachment {
    pub fn new(flags: u8, data: Vec<u8>) -> Self {
        Self {
            flags,
            data: Zeroizing::new(data),
        }
    }
}

#[derive(Debug, Clone)]
pub struct ParsedInnerHeader {
    pub cipher: InnerStreamCipher,
    pub key: Zeroizing<Vec<u8>>,
    pub binaries: Vec<InnerBinaryAttachment>,
    pub xml_offset: usize,
}

pub fn parse_inner_header(bytes: &[u8]) -> VaultResult<ParsedInnerHeader> {
    let mut cur = Cursor::new(bytes);
    let mut cipher = InnerStreamCipher::None;
    let mut key = Zeroizing::new(Vec::new());
    let mut binaries = Vec::new();
    loop {
        let id = cur.read_u8()?;
        let len = cur.read_u32()? as usize;
        let data = cur.read_bytes(len)?;
        if id == INNER_END {
            break;
        }
        match id {
            INNER_RANDOM_STREAM_ID => {
                if data.len() != 4 {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "内层头 INNER_RANDOM_STREAM_ID 长度必须为 4 字节。",
                    ));
                }
                let id = u32::from_le_bytes(data.try_into().unwrap());
                cipher = InnerStreamCipher::from_id(id)?;
            }
            INNER_RANDOM_STREAM_KEY => {
                *key = data.to_vec();
            }
            INNER_BINARY => {
                if data.is_empty() {
                    return Err(VaultError::new(
                        ErrorCode::InvalidFile,
                        "内层头 BINARY 节点为空。",
                    ));
                }
                binaries.push(InnerBinaryAttachment::new(data[0], data[1..].to_vec()));
            }
            _ => {}
        }
    }
    Ok(ParsedInnerHeader {
        cipher,
        key,
        binaries,
        xml_offset: cur.offset(),
    })
}

pub fn serialize_inner_header(
    cipher: InnerStreamCipher,
    key: &[u8],
    binaries: &[InnerBinaryAttachment],
) -> Vec<u8> {
    let mut out = Vec::new();
    let mut push = |id: u8, data: &[u8]| {
        out.push(id);
        out.extend_from_slice(&u32_le(data.len() as u32));
        out.extend_from_slice(data);
    };
    push(INNER_RANDOM_STREAM_ID, &u32_le(cipher.id()));
    push(INNER_RANDOM_STREAM_KEY, key);
    for bin in binaries {
        let mut wrapped = Vec::with_capacity(1 + bin.data.len());
        wrapped.push(bin.flags);
        wrapped.extend_from_slice(&bin.data);
        push(INNER_BINARY, &wrapped);
    }
    push(INNER_END, &[]);
    out
}

/// 派生 KDBX 4.x 块 HMAC 密钥：SHA512(u64Le(index) || hmacKeyBase)
pub fn compute_block_hmac_key(hmac_key_base: &[u8], block_index: u64) -> Vec<u8> {
    let input = concat_bytes(&[&u64_le(block_index), hmac_key_base]);
    sha512(&input)
}

pub fn read_hmac_block_stream(stream_bytes: &[u8], hmac_key_base: &[u8]) -> VaultResult<Vec<u8>> {
    let mut cur = Cursor::new(stream_bytes);
    let mut out = Vec::new();
    let mut block_index: u64 = 0;
    let mut total_bytes: usize = 0;
    loop {
        if block_index > KDBX_LIMITS_MAX_BLOCKS {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "HMAC 块流块数超过安全上限。",
            ));
        }
        let stored_hmac = cur.read_bytes(32)?;
        let block_size = cur.read_u32()? as usize;
        let block_data = cur.read_bytes(block_size)?;
        let block_key = compute_block_hmac_key(hmac_key_base, block_index);
        let message = concat_bytes(&[&u64_le(block_index), &u32_le(block_size as u32), block_data]);
        let computed = hmac_sha256(&block_key, &message);
        if !constant_time_equal(stored_hmac, &computed) {
            return Err(VaultError::new(
                ErrorCode::IntegrityFailure,
                format!("第 {block_index} 号 HMAC 密文块完整性校验失败。"),
            ));
        }
        if block_size == 0 {
            break;
        }
        total_bytes = total_bytes
            .checked_add(block_size)
            .ok_or_else(|| VaultError::new(ErrorCode::ResourceLimit, "密文块总长度溢出。"))?;
        if total_bytes > KDBX_LIMITS_MAX_FILE_BYTES {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "密文块总长度超出安全上限。",
            ));
        }
        out.extend_from_slice(block_data);
        block_index += 1;
    }
    Ok(out)
}

pub fn write_hmac_block_stream(
    encrypted_payload: &[u8],
    hmac_key_base: &[u8],
    chunk_size: usize,
) -> Vec<u8> {
    let mut out = Vec::new();
    let mut offset = 0usize;
    let mut block_index: u64 = 0;
    while offset < encrypted_payload.len() {
        let end = (offset + chunk_size).min(encrypted_payload.len());
        let slice = &encrypted_payload[offset..end];
        let block_key = compute_block_hmac_key(hmac_key_base, block_index);
        let message = concat_bytes(&[&u64_le(block_index), &u32_le(slice.len() as u32), slice]);
        let mac = hmac_sha256(&block_key, &message);
        out.extend_from_slice(&mac);
        out.extend_from_slice(&u32_le(slice.len() as u32));
        out.extend_from_slice(slice);
        offset = end;
        block_index += 1;
    }
    let end_key = compute_block_hmac_key(hmac_key_base, block_index);
    let end_msg = concat_bytes(&[&u64_le(block_index), &u32_le(0)]);
    let end_mac = hmac_sha256(&end_key, &end_msg);
    out.extend_from_slice(&end_mac);
    out.extend_from_slice(&u32_le(0));
    out
}

pub fn read_hashed_block_stream(stream_bytes: &[u8]) -> VaultResult<Vec<u8>> {
    let mut cur = Cursor::new(stream_bytes);
    let mut out = Vec::new();
    let mut expected_index: u32 = 0;
    let mut total_bytes: usize = 0;
    loop {
        if expected_index as u64 > KDBX_LIMITS_MAX_BLOCKS {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "KDBX 3.1 哈希块数量超过上限。",
            ));
        }
        let index = cur.read_u32()?;
        let stored_hash = cur.read_bytes(32)?;
        let size = cur.read_u32()? as usize;
        if index != expected_index {
            return Err(VaultError::new(
                ErrorCode::IntegrityFailure,
                format!("KDBX 3.1 块序号错位：期望 {expected_index}，实际 {index}。"),
            ));
        }
        if size == 0 {
            if stored_hash.iter().any(|&b| b != 0) {
                return Err(VaultError::new(
                    ErrorCode::IntegrityFailure,
                    "KDBX 3.1 终止块哈希非零。",
                ));
            }
            break;
        }
        total_bytes = total_bytes.checked_add(size).ok_or_else(|| {
            VaultError::new(ErrorCode::ResourceLimit, "KDBX 3.1 哈希块流总长度溢出。")
        })?;
        if total_bytes > KDBX_LIMITS_MAX_FILE_BYTES {
            return Err(VaultError::new(
                ErrorCode::ResourceLimit,
                "KDBX 3.1 哈希块流总长度超过安全上限。",
            ));
        }
        let data = cur.read_bytes(size)?;
        let actual_hash = sha256(data);
        if !constant_time_equal(stored_hash, &actual_hash) {
            return Err(VaultError::new(
                ErrorCode::IntegrityFailure,
                format!("KDBX 3.1 第 {index} 块 SHA-256 校验失败。"),
            ));
        }
        out.extend_from_slice(data);
        expected_index += 1;
    }
    Ok(out)
}

pub fn write_hashed_block_stream(payload: &[u8], chunk_size: usize) -> Vec<u8> {
    let mut out = Vec::new();
    let mut offset = 0usize;
    let mut index: u32 = 0;
    while offset < payload.len() {
        let end = (offset + chunk_size).min(payload.len());
        let slice = &payload[offset..end];
        let hash = sha256(slice);
        out.extend_from_slice(&u32_le(index));
        out.extend_from_slice(&hash);
        out.extend_from_slice(&u32_le(slice.len() as u32));
        out.extend_from_slice(slice);
        offset = end;
        index += 1;
    }
    out.extend_from_slice(&u32_le(index));
    out.extend_from_slice(&[0u8; 32]);
    out.extend_from_slice(&u32_le(0));
    out
}
