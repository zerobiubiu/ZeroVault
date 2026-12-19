//! 标准密码学原语封装：全部基于 RustCrypto 等经过审计的 crate，禁止自写底层原语。
//! 提供 SHA-2/HMAC/HMAC-SHA1、AES-256-CBC、ChaCha20、Twofish-CBC、Salsa20、
//! AES-KDF、Argon2d/Argon2id、Gzip 以及 KDF 参数指纹。

use crate::error::{ErrorCode, VaultError, VaultResult};
use crate::util::{concat_bytes, max_output_len_checked, to_hex, wipe_vec};
use aes::cipher::block_padding::Pkcs7;
use aes::cipher::{BlockDecryptMut, BlockEncryptMut, KeyIvInit};
use argon2::{Algorithm, Argon2, Params, Version};
use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;
use hmac::{Hmac, Mac};
use sha1::Sha1;
use sha2::{Digest, Sha256, Sha512};
use zeroize::{Zeroize, Zeroizing};

type Aes256CbcEnc = cbc::Encryptor<aes::Aes256>;
type Aes256CbcDec = cbc::Decryptor<aes::Aes256>;
type TwofishCbcEnc = cbc::Encryptor<twofish::Twofish>;
type TwofishCbcDec = cbc::Decryptor<twofish::Twofish>;

pub fn fill_random(out: &mut [u8]) -> VaultResult<()> {
    getrandom::getrandom(out).map_err(|_| {
        VaultError::new(
            ErrorCode::UnsupportedAlgorithm,
            "当前运行环境缺少密码学安全随机源（CSPRNG）。",
        )
    })
}

pub fn random_bytes(len: usize) -> VaultResult<Vec<u8>> {
    let mut out = vec![0u8; len];
    fill_random(&mut out)?;
    Ok(out)
}

pub fn sha256(data: &[u8]) -> Vec<u8> {
    Sha256::digest(data).to_vec()
}

pub fn sha512(data: &[u8]) -> Vec<u8> {
    Sha512::digest(data).to_vec()
}

pub fn hmac_sha256(key: &[u8], data: &[u8]) -> Vec<u8> {
    let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(key).expect("HMAC accepts any key length");
    mac.update(data);
    mac.finalize().into_bytes().to_vec()
}

pub fn hmac_sha1(key: &[u8], data: &[u8]) -> Vec<u8> {
    let mut mac = <Hmac<Sha1> as Mac>::new_from_slice(key).expect("HMAC accepts any key length");
    mac.update(data);
    mac.finalize().into_bytes().to_vec()
}

pub fn hmac_sha512(key: &[u8], data: &[u8]) -> Vec<u8> {
    let mut mac = <Hmac<Sha512> as Mac>::new_from_slice(key).expect("HMAC accepts any key length");
    mac.update(data);
    mac.finalize().into_bytes().to_vec()
}

/// KDBX AES-KDF：对 32 字节复合密钥反复执行 AES-256-ECB 无填充加密，再 SHA-256。
pub fn aes_kdf(seed: &[u8], key: &[u8], rounds: u64) -> VaultResult<Zeroizing<Vec<u8>>> {
    if seed.len() != 32 || key.len() != 32 {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "AES-KDF 种子与输入密钥必须均为 32 字节。",
        ));
    }
    if rounds > crate::util::KDBX_LIMITS_MAX_AES_ROUNDS {
        return Err(VaultError::new(
            ErrorCode::ResourceLimit,
            "AES-KDF 轮数超出设备安全上限。",
        ));
    }
    use aes::cipher::BlockEncrypt;
    let cipher = <aes::Aes256 as aes::cipher::KeyInit>::new_from_slice(seed)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "AES-KDF 种子长度无效。"))?;
    let mut state = Zeroizing::new([0u8; 32]);
    state.copy_from_slice(key);
    for _ in 0..rounds {
        use aes::cipher::generic_array::GenericArray;
        let mut block0 = GenericArray::clone_from_slice(&state[0..16]);
        let mut block1 = GenericArray::clone_from_slice(&state[16..32]);
        cipher.encrypt_block(&mut block0);
        cipher.encrypt_block(&mut block1);
        state[0..16].copy_from_slice(&block0);
        state[16..32].copy_from_slice(&block1);
    }
    let digest = Zeroizing::new(sha256(&state[..]));
    Ok(digest)
}

#[allow(clippy::too_many_arguments)]
pub fn argon2_derive(
    algorithm: Argon2Algorithm,
    version: u32,
    password: &[u8],
    salt: &[u8],
    iterations: u64,
    memory_kib: u32,
    parallelism: u32,
    output_len: usize,
) -> VaultResult<Zeroizing<Vec<u8>>> {
    if salt.len() < 8 {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "Argon2 盐值长度不足 8 字节。",
        ));
    }
    if iterations == 0 || iterations > u32::MAX as u64 {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "Argon2 迭代次数不合法。",
        ));
    }
    if parallelism == 0 || parallelism > 64 {
        return Err(VaultError::new(
            ErrorCode::InvalidFile,
            "Argon2 并行度不合法。",
        ));
    }
    let version_enum = match version {
        0x10 => Version::V0x10,
        0x13 => Version::V0x13,
        other => {
            return Err(VaultError::new(
                ErrorCode::UnsupportedAlgorithm,
                format!("不支持的 Argon2 版本号：0x{:x}", other),
            ))
        }
    };
    let algo = match algorithm {
        Argon2Algorithm::D => Algorithm::Argon2d,
        Argon2Algorithm::Id => Algorithm::Argon2id,
    };
    let params = Params::new(memory_kib, iterations as u32, parallelism, Some(output_len))
        .map_err(|_| {
            VaultError::new(
                ErrorCode::InvalidFile,
                "Argon2 KDF 参数不合法（内存/迭代/并行度/输出长度）。",
            )
        })?;
    let argon = Argon2::new(algo, version_enum, params);
    let mut out = Zeroizing::new(vec![0u8; output_len]);
    argon
        .hash_password_into(password, salt, &mut out)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "Argon2 派生失败。"))?;
    Ok(out)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Argon2Algorithm {
    D,
    Id,
}

pub fn aes_cbc_encrypt(key: &[u8], iv: &[u8], plaintext: &[u8]) -> VaultResult<Vec<u8>> {
    let enc = Aes256CbcEnc::new_from_slices(key, iv)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "AES-256-CBC 密钥或 IV 长度无效。"))?;
    Ok(enc.encrypt_padded_vec_mut::<Pkcs7>(plaintext))
}

pub fn aes_cbc_decrypt(key: &[u8], iv: &[u8], ciphertext: &[u8]) -> VaultResult<Vec<u8>> {
    if ciphertext.is_empty() || !ciphertext.len().is_multiple_of(16) {
        return Err(VaultError::new(
            ErrorCode::InvalidCredentials,
            "AES-256-CBC 解密失败，主密码、密钥文件或数据可能不正确。",
        ));
    }
    let dec = Aes256CbcDec::new_from_slices(key, iv)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "AES-256-CBC 密钥或 IV 长度无效。"))?;
    dec.decrypt_padded_vec_mut::<Pkcs7>(ciphertext)
        .map_err(|_| {
            VaultError::new(
                ErrorCode::InvalidCredentials,
                "AES-256-CBC 解密失败，主密码、密钥文件或数据可能不正确。",
            )
        })
}

pub fn twofish_cbc_encrypt(key: &[u8], iv: &[u8], plaintext: &[u8]) -> VaultResult<Vec<u8>> {
    let enc = TwofishCbcEnc::new_from_slices(key, iv)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "Twofish-CBC 密钥或 IV 长度无效。"))?;
    Ok(enc.encrypt_padded_vec_mut::<Pkcs7>(plaintext))
}

pub fn twofish_cbc_decrypt(key: &[u8], iv: &[u8], ciphertext: &[u8]) -> VaultResult<Vec<u8>> {
    if ciphertext.is_empty() || !ciphertext.len().is_multiple_of(16) {
        return Err(VaultError::new(
            ErrorCode::InvalidCredentials,
            "Twofish-CBC 解密失败，主密码、密钥文件或数据可能不正确。",
        ));
    }
    let dec = TwofishCbcDec::new_from_slices(key, iv)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "Twofish-CBC 密钥或 IV 长度无效。"))?;
    dec.decrypt_padded_vec_mut::<Pkcs7>(ciphertext)
        .map_err(|_| {
            VaultError::new(
                ErrorCode::InvalidCredentials,
                "Twofish-CBC 解密失败，主密码、密钥文件或数据可能不正确。",
            )
        })
}

pub fn chacha20_xor(key: &[u8], nonce: &[u8], data: &[u8]) -> VaultResult<Vec<u8>> {
    chacha20_xor_with_counter(key, nonce, 0, data)
}

pub fn chacha20_xor_with_counter(
    key: &[u8],
    nonce: &[u8],
    counter: u32,
    data: &[u8],
) -> VaultResult<Vec<u8>> {
    use chacha20::cipher::{KeyIvInit, StreamCipher, StreamCipherSeek};
    let mut cipher = chacha20::ChaCha20::new_from_slices(key, nonce)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "ChaCha20 密钥或 nonce 长度无效。"))?;
    cipher.seek((counter as u64) * 64);
    let mut out = data.to_vec();
    cipher.apply_keystream(&mut out);
    Ok(out)
}

pub fn salsa20_keystream(key: &[u8], nonce: &[u8], length: usize) -> VaultResult<Vec<u8>> {
    use salsa20::cipher::{KeyIvInit, StreamCipher};
    let mut cipher = salsa20::Salsa20::new_from_slices(key, nonce)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "Salsa20 密钥或 nonce 长度无效。"))?;
    let mut out = vec![0u8; length];
    cipher.apply_keystream(&mut out);
    Ok(out)
}

pub fn chacha20_keystream(key: &[u8], nonce: &[u8], length: usize) -> VaultResult<Vec<u8>> {
    chacha20_xor(key, nonce, &vec![0u8; length])
}

pub fn gzip_compress(data: &[u8]) -> VaultResult<Vec<u8>> {
    use std::io::Write;
    let mut enc = GzEncoder::new(Vec::new(), Compression::default());
    enc.write_all(data)
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "Gzip 压缩失败。"))?;
    enc.finish()
        .map_err(|_| VaultError::new(ErrorCode::InvalidFile, "Gzip 压缩失败。"))
}

pub fn gzip_decompress(data: &[u8], max_bytes: usize) -> VaultResult<Vec<u8>> {
    use std::io::Read;
    let mut dec = GzDecoder::new(data);
    let mut out = Vec::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = dec.read(&mut buf).map_err(|err| {
            VaultError::new(ErrorCode::IntegrityFailure, format!("Gzip 解压失败：{err}"))
        })?;
        if n == 0 {
            break;
        }
        max_output_len_checked(out.len(), n, max_bytes, "Gzip 解压体积")?;
        out.extend_from_slice(&buf[..n]);
    }
    Ok(out)
}

/// 与旧 TS `computeKdfFingerprint` 逐字节对齐：
/// meta = "<type>|<rounds或空>|<iterations或空>|<memoryBytes或空>|<parallelism或空>|<version或空>|"
/// fingerprint = hex(SHA-256(UTF8(meta) || kdf.salt))
pub fn compute_kdf_fingerprint(
    kdf_type: &str,
    rounds: Option<u64>,
    iterations: Option<u64>,
    memory_bytes: Option<u64>,
    parallelism: Option<u32>,
    version: Option<u32>,
    salt: &[u8],
) -> String {
    let meta = format!(
        "{}|{}|{}|{}|{}|{}|",
        kdf_type,
        rounds.map(|v| v.to_string()).unwrap_or_default(),
        iterations.map(|v| v.to_string()).unwrap_or_default(),
        memory_bytes.map(|v| v.to_string()).unwrap_or_default(),
        parallelism.map(|v| v.to_string()).unwrap_or_default(),
        version.map(|v| v.to_string()).unwrap_or_default(),
    );
    let combined = concat_bytes(&[meta.as_bytes(), salt]);
    let digest = sha256(&combined);
    drop(combined);
    to_hex(&digest)
}

/// 清理中间秘密字节的辅助构造。
pub fn wipe_secret_vec(mut v: Vec<u8>) {
    wipe_vec(&mut v);
}

/// 将可变数组清零（编译期保证调用）。
pub fn wipe_array<const N: usize>(arr: &mut [u8; N]) {
    arr.zeroize();
}
