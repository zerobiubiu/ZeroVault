/**
 * ZeroVault 强密码、易记词组（Passphrase）与 PIN 生成器 + 密码强度熵评估引擎。
 * 全部随机抽取基于密码学安全随机源（CSPRNG）与拒绝采样，杜绝模偏差（Modulo Bias）。
 */
import { createRuntimeCryptoProvider, wipeBytes, type CryptoProvider } from '../kdbx';
import { PASSPHRASE_WORDLIST } from './wordlist';

const UPPER = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ';
const LOWER = 'abcdefghijklmnopqrstuvwxyz';
const DIGITS = '0123456789';
const SYMBOLS = '!@#$%^&*()-_=+[]{};:,.?/';
const AMBIGUOUS = new Set(['0', 'O', 'o', '1', 'l', 'I', '|']);

const COMMON_WEAK_PASSWORDS = new Set([
  '123456', '12345678', '123456789', '1234567890', 'password', 'password123',
  'qwerty', 'qwerty123', 'admin', 'admin123', 'root', 'letmein', 'welcome',
  'iloveyou', 'abc123', '111111', '000000', '888888', '654321', 'passw0rd',
  'p@ssw0rd', 'dragon', 'monkey', 'sunshine', 'princess', 'football', 'baseball',
  'zaq12wsx', '1q2w3e4r', '1qaz2wsx', 'asdfgh', 'zxcvbnm', 'master', 'qwertyuiop',
  'trustno1', 'superman', 'starwars', 'computer', 'secret', 'changeme', 'default',
]);

/** 常见 l33t 字符映射，用于识别变形弱口令（如 P@ssw0rd! / @dm1n123 -> password / admin） */
function normalizeLeet(input: string): string {
  const stripped = input
    .toLowerCase()
    .replace(/^[!?.#*_-]+|[!?.#*_-]+$/g, '')
    .replace(/\d+$/, '');
  return stripped
    .replace(/@/g, 'a')
    .replace(/4/g, 'a')
    .replace(/0/g, 'o')
    .replace(/1/g, 'i')
    .replace(/!/g, 'i')
    .replace(/3/g, 'e')
    .replace(/\$/g, 's')
    .replace(/5/g, 's')
    .replace(/7/g, 't')
    .replace(/[^a-z0-9]/g, '');
}

export interface PasswordGeneratorOptions {
  readonly length: number;
  readonly uppercase: boolean;
  readonly lowercase: boolean;
  readonly digits: boolean;
  readonly symbols: boolean;
  readonly excludeAmbiguous: boolean;
}

export interface PassphraseGeneratorOptions {
  readonly wordCount: number;
  readonly separator: string;
  readonly capitalize: boolean;
  readonly includeNumber: boolean;
}

export type StrengthLevel = 'very-weak' | 'weak' | 'fair' | 'strong' | 'very-strong';

export interface PasswordStrengthReport {
  readonly score: number; // 0-100
  readonly entropyBits: number;
  readonly level: StrengthLevel;
  readonly label: string;
  readonly warnings: readonly string[];
}

export const DEFAULT_PASSWORD_OPTIONS: PasswordGeneratorOptions = {
  length: 20,
  uppercase: true,
  lowercase: true,
  digits: true,
  symbols: true,
  excludeAmbiguous: true,
};

export const DEFAULT_PASSPHRASE_OPTIONS: PassphraseGeneratorOptions = {
  wordCount: 6,
  separator: '-',
  capitalize: true,
  includeNumber: true,
};

export type GeneratorMode = 'password' | 'passphrase' | 'pin';

/** 仅持久化非敏感生成偏好，绝不保存任何生成历史密码 */
export interface GeneratorPreferences {
  readonly mode: GeneratorMode;
  readonly password: PasswordGeneratorOptions;
  readonly passphrase: PassphraseGeneratorOptions;
  readonly pinLength: number;
}

export const DEFAULT_GENERATOR_PREFERENCES: GeneratorPreferences = {
  mode: 'password',
  password: DEFAULT_PASSWORD_OPTIONS,
  passphrase: DEFAULT_PASSPHRASE_OPTIONS,
  pinLength: 6,
};

/** 场景快捷预设（密码模式） */
export const PASSWORD_PRESETS: ReadonlyArray<{
  readonly key: string;
  readonly label: string;
  readonly options: PasswordGeneratorOptions;
}> = [
  {
    key: 'default',
    label: '默认强随机 20位',
    options: DEFAULT_PASSWORD_OPTIONS,
  },
  {
    key: 'compat',
    label: '兼容无符号 16位',
    options: { ...DEFAULT_PASSWORD_OPTIONS, length: 16, symbols: false },
  },
  {
    key: 'max',
    label: '超强 32位',
    options: { ...DEFAULT_PASSWORD_OPTIONS, length: 32 },
  },
];

/** 判断还能否关闭指定字符集（至少保留一种字符类型） */
export function canDisableCharset(
  options: PasswordGeneratorOptions,
  key: 'uppercase' | 'lowercase' | 'digits' | 'symbols',
): boolean {
  const enabled = [
    options.uppercase,
    options.lowercase,
    options.digits,
    options.symbols,
  ].filter(Boolean).length;
  return !(options[key] && enabled <= 1);
}

/** 批量随机字节池，降低同步跨桥 randomBytes 调用频次并保证用后立即擦除 */
class RandomPool {
  private buf: Uint8Array = new Uint8Array(0);
  private offset = 0;

  constructor(
    private readonly crypto: CryptoProvider,
    private readonly batchSize = 128,
  ) {}

  nextU32(): number {
    if (this.offset + 4 > this.buf.length) {
      wipeBytes(this.buf);
      this.buf = this.crypto.randomBytes(this.batchSize);
      this.offset = 0;
    }
    const v = new DataView(this.buf.buffer, this.buf.byteOffset + this.offset, 4).getUint32(0, false);
    this.offset += 4;
    return v;
  }

  nextInt(maxExclusive: number): number {
    if (maxExclusive <= 1) return 0;
    const maxU32 = 0x100000000;
    const limit = maxU32 - (maxU32 % maxExclusive);
    while (true) {
      const value = this.nextU32();
      if (value < limit) {
        return value % maxExclusive;
      }
    }
  }

  destroy(): void {
    wipeBytes(this.buf);
    this.buf = new Uint8Array(0);
    this.offset = 0;
  }
}

function clampSafeInt(raw: number, min: number, max: number, fallback: number): number {
  if (!Number.isFinite(raw)) return fallback;
  return Math.max(min, Math.min(max, Math.floor(raw)));
}

function filterChars(chars: string, excludeAmbiguous: boolean): string {
  if (!excludeAmbiguous) return chars;
  return Array.from(chars)
    .filter((ch) => !AMBIGUOUS.has(ch))
    .join('');
}

function secureShuffle<T>(arr: T[], pool: RandomPool): T[] {
  for (let i = arr.length - 1; i > 0; i--) {
    const j = pool.nextInt(i + 1);
    const tmp = arr[i];
    arr[i] = arr[j];
    arr[j] = tmp;
  }
  return arr;
}

export function generatePassword(
  options: PasswordGeneratorOptions = DEFAULT_PASSWORD_OPTIONS,
  crypto: CryptoProvider = createRuntimeCryptoProvider(),
): string {
  const length = clampSafeInt(options.length, 4, 128, DEFAULT_PASSWORD_OPTIONS.length);
  const pools: string[] = [];
  if (options.uppercase) pools.push(filterChars(UPPER, options.excludeAmbiguous));
  if (options.lowercase) pools.push(filterChars(LOWER, options.excludeAmbiguous));
  if (options.digits) pools.push(filterChars(DIGITS, options.excludeAmbiguous));
  if (options.symbols) pools.push(filterChars(SYMBOLS, options.excludeAmbiguous));
  if (pools.length === 0) {
    pools.push(filterChars(LOWER, options.excludeAmbiguous), filterChars(DIGITS, options.excludeAmbiguous));
  }

  const combined = pools.join('');
  const chars: string[] = [];
  const rand = new RandomPool(crypto, Math.max(64, length * 8));
  try {
    // 保证每个启用的字符池至少包含 1 个字符（长度允许时）
    for (const pool of pools) {
      if (chars.length < length) {
        chars.push(pool[rand.nextInt(pool.length)]);
      }
    }
    while (chars.length < length) {
      chars.push(combined[rand.nextInt(combined.length)]);
    }
    return secureShuffle(chars, rand).join('');
  } finally {
    rand.destroy();
  }
}

export function generatePassphrase(
  options: PassphraseGeneratorOptions = DEFAULT_PASSPHRASE_OPTIONS,
  crypto: CryptoProvider = createRuntimeCryptoProvider(),
): string {
  const count = clampSafeInt(options.wordCount, 3, 12, DEFAULT_PASSPHRASE_OPTIONS.wordCount);
  const words: string[] = [];
  const rand = new RandomPool(crypto, 64);
  try {
    for (let i = 0; i < count; i++) {
      let w = PASSPHRASE_WORDLIST[rand.nextInt(PASSPHRASE_WORDLIST.length)];
      if (options.capitalize) {
        w = w.charAt(0).toUpperCase() + w.slice(1);
      }
      words.push(w);
    }
    if (options.includeNumber) {
      const idx = rand.nextInt(words.length);
      words[idx] = `${words[idx]}${rand.nextInt(90) + 10}`;
    }
    return words.join(options.separator);
  } finally {
    rand.destroy();
  }
}

export function generatePin(
  length = 6,
  crypto: CryptoProvider = createRuntimeCryptoProvider(),
): string {
  const safeLen = clampSafeInt(length, 4, 16, 6);
  const rand = new RandomPool(crypto, 64);
  try {
    let out = '';
    for (let i = 0; i < safeLen; i++) {
      out += String(rand.nextInt(10));
    }
    return out;
  } finally {
    rand.destroy();
  }
}

/**
 * 按词表真实信息熵评估 Diceware 易记词组强度（避免用字符集公式虚高估算）。
 */
export function evaluatePassphraseStrength(options: PassphraseGeneratorOptions): PasswordStrengthReport {
  const count = clampSafeInt(options.wordCount, 3, 12, DEFAULT_PASSPHRASE_OPTIONS.wordCount);
  const perWordBits = Math.log2(PASSPHRASE_WORDLIST.length);
  const extraNumberBits = options.includeNumber ? Math.log2(90 * count) : 0;
  const entropyBits = Math.round(count * perWordBits + extraNumberBits);
  const score = Math.max(0, Math.min(100, Math.round((entropyBits / 96) * 100)));
  const warnings: string[] = [];
  if (count < 5) {
    warnings.push('建议至少选择 5–6 个随机词以达到高强度');
  }
  const { level, label } = classifyEntropy(entropyBits);
  return { score, entropyBits, level, label, warnings };
}

function classifyEntropy(entropyBits: number): { level: StrengthLevel; label: string } {
  if (entropyBits < 28) return { level: 'very-weak', label: '极弱' };
  if (entropyBits < 45) return { level: 'weak', label: '较弱' };
  if (entropyBits < 65) return { level: 'fair', label: '一般' };
  if (entropyBits < 85) return { level: 'strong', label: '强' };
  return { level: 'very-strong', label: '极强' };
}

export function evaluatePasswordStrength(password: string): PasswordStrengthReport {
  if (!password) {
    return {
      score: 0,
      entropyBits: 0,
      level: 'very-weak',
      label: '空密码',
      warnings: ['当前条目未设置密码'],
    };
  }

  const warnings: string[] = [];
  const lower = password.toLowerCase();
  const leetNormalized = normalizeLeet(password);
  if (COMMON_WEAK_PASSWORDS.has(lower) || COMMON_WEAK_PASSWORDS.has(leetNormalized)) {
    return {
      score: 5,
      entropyBits: 8,
      level: 'very-weak',
      label: '极弱',
      warnings: ['属于高频泄漏弱口令或其常见变体，请立即更换'],
    };
  }

  let poolSize = 0;
  const hasLower = /[a-z]/.test(password);
  const hasUpper = /[A-Z]/.test(password);
  const hasDigit = /\d/.test(password);
  const hasSymbol = /[^a-zA-Z0-9]/.test(password);
  if (hasLower) poolSize += 26;
  if (hasUpper) poolSize += 26;
  if (hasDigit) poolSize += 10;
  if (hasSymbol) poolSize += 32;

  const uniqueChars = new Set(password).size;
  const effectiveLen = Math.min(password.length, uniqueChars * 1.5);
  let entropy = poolSize > 0 ? effectiveLen * Math.log2(poolSize) : 0;

  if (password.length < 8) {
    warnings.push('密码长度不足 8 位');
    entropy *= 0.65;
  } else if (password.length < 12) {
    warnings.push('建议长度至少达到 12 位');
  }

  // 重复连续字符或重复多字符片段扣分
  if (/(.)\1{2,}/.test(password) || /(.{3,})\1+/.test(password)) {
    warnings.push('包含连续重复字符或重复片段');
    entropy -= 14;
  }
  if (/^\d+$/.test(password)) {
    warnings.push('纯数字密码容易被暴力破解');
    entropy = Math.min(entropy, password.length * 3.32);
  }
  if (/(?:0123|1234|2345|3456|4567|5678|6789|9876|8765|abcd|qwer|wert|asdf|sdfg|zxcv|1qaz|2wsx)/i.test(password)) {
    warnings.push('包含常见键盘或顺序字符片段');
    entropy -= 18;
  }
  if (/(?:19[5-9]\d|20[0-3]\d)/.test(password)) {
    warnings.push('包含常见年份数字模式');
    entropy -= 10;
  }

  const entropyBits = Math.max(0, Math.round(entropy));
  const score = Math.max(0, Math.min(100, Math.round((entropyBits / 96) * 100)));
  const { level, label } = classifyEntropy(entropyBits);

  return { score, entropyBits, level, label, warnings };
}
