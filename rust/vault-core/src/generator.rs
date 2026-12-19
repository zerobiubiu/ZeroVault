//! 强密码、易记词组（Passphrase）与 PIN 生成器 + 密码强度熵评估引擎。
//! 随机抽取基于 CSPRNG 与拒绝采样，避免模偏差。

use crate::crypto::fill_random;
use crate::error::VaultResult;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::sync::LazyLock;
use zeroize::Zeroize;

const UPPER: &str = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
const LOWER: &str = "abcdefghijklmnopqrstuvwxyz";
const DIGITS: &str = "0123456789";
const SYMBOLS: &str = "!@#$%^&*()-_=+[]{};:,.?/";
const AMBIGUOUS: &[char] = &['0', 'O', 'o', '1', 'l', 'I', '|'];
// 1296 词 EFF 风格高熵词表（每词约 10.34 bit 熵）。
static WORDLIST_TEXT: &str = include_str!("wordlist.txt");

static WORDLIST: LazyLock<Vec<&'static str>> =
    LazyLock::new(|| WORDLIST_TEXT.split_whitespace().collect());

pub fn passphrase_wordlist() -> &'static [&'static str] {
    &WORDLIST
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PasswordGeneratorOptions {
    pub length: usize,
    pub uppercase: bool,
    pub lowercase: bool,
    pub digits: bool,
    pub symbols: bool,
    pub exclude_ambiguous: bool,
}

impl Default for PasswordGeneratorOptions {
    fn default() -> Self {
        Self {
            length: 20,
            uppercase: true,
            lowercase: true,
            digits: true,
            symbols: true,
            exclude_ambiguous: true,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PassphraseGeneratorOptions {
    pub word_count: usize,
    pub separator: String,
    pub capitalize: bool,
    pub include_number: bool,
}

impl Default for PassphraseGeneratorOptions {
    fn default() -> Self {
        Self {
            word_count: 6,
            separator: "-".to_string(),
            capitalize: true,
            include_number: true,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum StrengthLevel {
    #[serde(rename = "very-weak")]
    VeryWeak,
    #[serde(rename = "weak")]
    Weak,
    #[serde(rename = "fair")]
    Fair,
    #[serde(rename = "strong")]
    Strong,
    #[serde(rename = "very-strong")]
    VeryStrong,
}

impl StrengthLevel {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::VeryWeak => "very-weak",
            Self::Weak => "weak",
            Self::Fair => "fair",
            Self::Strong => "strong",
            Self::VeryStrong => "very-strong",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PasswordStrengthReport {
    pub score: u8,
    pub entropy_bits: u32,
    pub level: StrengthLevel,
    pub label: String,
    pub warnings: Vec<String>,
}

struct RandomPool {
    buf: Vec<u8>,
    offset: usize,
    batch_size: usize,
}

impl RandomPool {
    fn new(batch_size: usize) -> Self {
        Self {
            buf: Vec::new(),
            offset: 0,
            batch_size: batch_size.max(16),
        }
    }

    fn next_u32(&mut self) -> VaultResult<u32> {
        if self.offset + 4 > self.buf.len() {
            self.buf.zeroize();
            self.buf = vec![0u8; self.batch_size];
            fill_random(&mut self.buf)?;
            self.offset = 0;
        }
        let v = u32::from_be_bytes([
            self.buf[self.offset],
            self.buf[self.offset + 1],
            self.buf[self.offset + 2],
            self.buf[self.offset + 3],
        ]);
        self.offset += 4;
        Ok(v)
    }

    fn next_int(&mut self, max_exclusive: usize) -> VaultResult<usize> {
        if max_exclusive <= 1 {
            return Ok(0);
        }
        let max_usize = max_exclusive as u64;
        let max_u32 = 1u64 << 32;
        let limit = max_u32 - (max_u32 % max_usize);
        loop {
            let value = self.next_u32()? as u64;
            if value < limit {
                return Ok((value % max_usize) as usize);
            }
        }
    }
}

impl Drop for RandomPool {
    fn drop(&mut self) {
        self.buf.zeroize();
    }
}

fn filter_chars(chars: &str, exclude_ambiguous: bool) -> String {
    if !exclude_ambiguous {
        return chars.to_string();
    }
    chars.chars().filter(|c| !AMBIGUOUS.contains(c)).collect()
}

fn secure_shuffle(chars: &mut [char], pool: &mut RandomPool) -> VaultResult<()> {
    if chars.len() <= 1 {
        return Ok(());
    }
    for i in (1..chars.len()).rev() {
        let j = pool.next_int(i + 1)?;
        chars.swap(i, j);
    }
    Ok(())
}

pub fn can_disable_charset(options: &PasswordGeneratorOptions, key: &str) -> bool {
    let enabled = [
        options.uppercase,
        options.lowercase,
        options.digits,
        options.symbols,
    ]
    .iter()
    .filter(|v| **v)
    .count();
    let selected = match key {
        "uppercase" => options.uppercase,
        "lowercase" => options.lowercase,
        "digits" => options.digits,
        "symbols" => options.symbols,
        _ => false,
    };
    !(selected && enabled <= 1)
}

pub fn generate_password(options: &PasswordGeneratorOptions) -> VaultResult<String> {
    let length = options.length.clamp(4, 128);
    let mut pools: Vec<String> = Vec::new();
    if options.uppercase {
        pools.push(filter_chars(UPPER, options.exclude_ambiguous));
    }
    if options.lowercase {
        pools.push(filter_chars(LOWER, options.exclude_ambiguous));
    }
    if options.digits {
        pools.push(filter_chars(DIGITS, options.exclude_ambiguous));
    }
    if options.symbols {
        pools.push(filter_chars(SYMBOLS, options.exclude_ambiguous));
    }
    if pools.is_empty() {
        pools.push(filter_chars(LOWER, options.exclude_ambiguous));
        pools.push(filter_chars(DIGITS, options.exclude_ambiguous));
    }
    let combined: String = pools.concat();
    let combined_chars: Vec<char> = combined.chars().collect();
    let mut rand = RandomPool::new((length * 8).max(64));
    let mut chars: Vec<char> = Vec::with_capacity(length);
    for pool in &pools {
        if chars.len() < length {
            let pool_chars: Vec<char> = pool.chars().collect();
            let idx = rand.next_int(pool_chars.len())?;
            chars.push(pool_chars[idx]);
        }
    }
    while chars.len() < length {
        let idx = rand.next_int(combined_chars.len())?;
        chars.push(combined_chars[idx]);
    }
    secure_shuffle(&mut chars, &mut rand)?;
    Ok(chars.into_iter().collect())
}

pub fn generate_passphrase(options: &PassphraseGeneratorOptions) -> VaultResult<String> {
    let words = passphrase_wordlist();
    let count = options.word_count.clamp(3, 12);
    let mut rand = RandomPool::new(64);
    let mut selected: Vec<String> = Vec::with_capacity(count);
    for _ in 0..count {
        let idx = rand.next_int(words.len())?;
        let mut word = words[idx].to_string();
        if options.capitalize {
            let mut chars = word.chars();
            if let Some(first) = chars.next() {
                word = format!("{}{}", first.to_ascii_uppercase(), chars.as_str());
            }
        }
        selected.push(word);
    }
    if options.include_number {
        let idx = rand.next_int(selected.len())?;
        let number = rand.next_int(90)? + 10;
        selected[idx] = format!("{}{}", selected[idx], number);
    }
    Ok(selected.join(&options.separator))
}

pub fn generate_pin(length: usize) -> VaultResult<String> {
    let safe_len = length.clamp(4, 16);
    let mut rand = RandomPool::new(64);
    let mut out = String::with_capacity(safe_len);
    for _ in 0..safe_len {
        out.push(char::from_digit(rand.next_int(10)? as u32, 10).unwrap_or('0'));
    }
    Ok(out)
}

const COMMON_WEAK_PASSWORDS: &[&str] = &[
    "123456",
    "12345678",
    "123456789",
    "1234567890",
    "password",
    "password123",
    "qwerty",
    "qwerty123",
    "admin",
    "admin123",
    "root",
    "letmein",
    "welcome",
    "iloveyou",
    "abc123",
    "111111",
    "000000",
    "888888",
    "654321",
    "passw0rd",
    "p@ssw0rd",
    "dragon",
    "monkey",
    "sunshine",
    "princess",
    "football",
    "baseball",
    "zaq12wsx",
    "1q2w3e4r",
    "1qaz2wsx",
    "asdfgh",
    "zxcvbnm",
    "master",
    "qwertyuiop",
    "trustno1",
    "superman",
    "starwars",
    "computer",
    "secret",
    "changeme",
    "default",
];

fn normalize_leet(input: &str) -> String {
    let lower = input.to_lowercase();
    let trimmed =
        lower.trim_matches(|c: char| matches!(c, '!' | '?' | '.' | '#' | '*' | '_' | '-'));
    let without_digits = trimmed.trim_end_matches(|c: char| c.is_ascii_digit());
    let mapped: String = without_digits
        .chars()
        .map(|c| match c {
            '@' | '4' => 'a',
            '0' => 'o',
            '1' | '!' => 'i',
            '3' => 'e',
            '$' | '5' => 's',
            '7' => 't',
            other => other,
        })
        .filter(|c| c.is_ascii_alphanumeric())
        .collect();
    mapped
}

fn classify_entropy(entropy_bits: u32) -> (StrengthLevel, &'static str) {
    if entropy_bits < 28 {
        (StrengthLevel::VeryWeak, "极弱")
    } else if entropy_bits < 45 {
        (StrengthLevel::Weak, "较弱")
    } else if entropy_bits < 65 {
        (StrengthLevel::Fair, "一般")
    } else if entropy_bits < 85 {
        (StrengthLevel::Strong, "强")
    } else {
        (StrengthLevel::VeryStrong, "极强")
    }
}

pub fn evaluate_passphrase_strength(
    options: &PassphraseGeneratorOptions,
) -> PasswordStrengthReport {
    let count = options.word_count.clamp(3, 12);
    let per_word_bits = (passphrase_wordlist().len() as f64).log2();
    let extra_number_bits = if options.include_number {
        (90.0 * count as f64).log2()
    } else {
        0.0
    };
    let entropy_bits = (count as f64 * per_word_bits + extra_number_bits).round() as u32;
    let score = ((entropy_bits as f64 / 96.0) * 100.0)
        .round()
        .clamp(0.0, 100.0) as u8;
    let mut warnings = Vec::new();
    if count < 5 {
        warnings.push("建议至少选择 5–6 个随机词以达到高强度".to_string());
    }
    let (level, label) = classify_entropy(entropy_bits);
    PasswordStrengthReport {
        score,
        entropy_bits,
        level,
        label: label.to_string(),
        warnings,
    }
}

fn has_repeated_pattern(password: &str) -> bool {
    let chars: Vec<char> = password.chars().collect();
    let n = chars.len();
    // 连续 3 个相同字符
    for w in chars.windows(3) {
        if w[0] == w[1] && w[1] == w[2] {
            return true;
        }
    }
    // 长度 >= 3 的片段连续重复两次
    for start in 0..n {
        let max_len = (n - start) / 2;
        for len in 3..=max_len {
            let mut same = true;
            for k in 0..len {
                if chars[start + k] != chars[start + len + k] {
                    same = false;
                    break;
                }
            }
            if same {
                return true;
            }
        }
    }
    false
}

fn contains_keyboard_or_sequence(password: &str) -> bool {
    const PATTERNS: &[&str] = &[
        "0123", "1234", "2345", "3456", "4567", "5678", "6789", "9876", "8765", "abcd", "qwer",
        "wert", "asdf", "sdfg", "zxcv", "1qaz", "2wsx",
    ];
    let lower = password.to_ascii_lowercase();
    PATTERNS.iter().any(|p| lower.contains(p))
}

fn contains_year_pattern(password: &str) -> bool {
    let bytes = password.as_bytes();
    for w in bytes.windows(4) {
        if w.iter().all(|b| b.is_ascii_digit()) {
            let text = std::str::from_utf8(w).unwrap_or("");
            if let Ok(year) = text.parse::<u32>() {
                if (1950..=1999).contains(&year) || (2000..=2039).contains(&year) {
                    return true;
                }
            }
        }
    }
    false
}

pub fn evaluate_password_strength(password: &str) -> PasswordStrengthReport {
    if password.is_empty() {
        return PasswordStrengthReport {
            score: 0,
            entropy_bits: 0,
            level: StrengthLevel::VeryWeak,
            label: "空密码".to_string(),
            warnings: vec!["当前条目未设置密码".to_string()],
        };
    }
    let lower = password.to_lowercase();
    let leet = normalize_leet(password);
    if COMMON_WEAK_PASSWORDS.contains(&lower.as_str())
        || COMMON_WEAK_PASSWORDS.contains(&leet.as_str())
    {
        return PasswordStrengthReport {
            score: 5,
            entropy_bits: 8,
            level: StrengthLevel::VeryWeak,
            label: "极弱".to_string(),
            warnings: vec!["属于高频泄漏弱口令或其常见变体，请立即更换".to_string()],
        };
    }

    let mut warnings = Vec::new();
    let mut pool_size = 0u32;
    let has_lower = password.chars().any(|c| c.is_ascii_lowercase());
    let has_upper = password.chars().any(|c| c.is_ascii_uppercase());
    let has_digit = password.chars().any(|c| c.is_ascii_digit());
    let has_symbol = password.chars().any(|c| !c.is_ascii_alphanumeric());
    if has_lower {
        pool_size += 26;
    }
    if has_upper {
        pool_size += 26;
    }
    if has_digit {
        pool_size += 10;
    }
    if has_symbol {
        pool_size += 32;
    }
    let unique_chars = password.chars().collect::<HashSet<_>>().len();
    let effective_len = (password.chars().count() as f64).min(unique_chars as f64 * 1.5);
    let mut entropy = if pool_size > 0 {
        effective_len * (pool_size as f64).log2()
    } else {
        0.0
    };
    let len = password.chars().count();
    if len < 8 {
        warnings.push("密码长度不足 8 位".to_string());
        entropy *= 0.65;
    } else if len < 12 {
        warnings.push("建议长度至少达到 12 位".to_string());
    }
    if has_repeated_pattern(password) {
        warnings.push("包含连续重复字符或重复片段".to_string());
        entropy -= 14.0;
    }
    if password.chars().all(|c| c.is_ascii_digit()) {
        warnings.push("纯数字密码容易被暴力破解".to_string());
        entropy = entropy.min(len as f64 * 3.32);
    }
    if contains_keyboard_or_sequence(password) {
        warnings.push("包含常见键盘或顺序字符片段".to_string());
        entropy -= 18.0;
    }
    if contains_year_pattern(password) {
        warnings.push("包含常见年份数字模式".to_string());
        entropy -= 10.0;
    }
    let entropy_bits = entropy.max(0.0).round() as u32;
    let score = ((entropy_bits as f64 / 96.0) * 100.0)
        .round()
        .clamp(0.0, 100.0) as u8;
    let (level, label) = classify_entropy(entropy_bits);
    PasswordStrengthReport {
        score,
        entropy_bits,
        level,
        label: label.to_string(),
        warnings,
    }
}
