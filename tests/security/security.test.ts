import { describe, expect, it } from 'vitest';
import { createFallbackCryptoProvider } from '../../src/kdbx';
import {
  canDisableCharset,
  DEFAULT_PASSWORD_OPTIONS,
  evaluatePassphraseStrength,
  evaluatePasswordStrength,
  generatePassphrase,
  generatePassword,
  generatePin,
  PASSPHRASE_WORDLIST,
  PASSWORD_PRESETS,
  shouldAutoLock,
} from '../../src/security';

const crypto = createFallbackCryptoProvider();

describe('密码生成器、强度评估与自动锁库', () => {
  it('生成符合长度、字符集约束与排除易混淆字符的高熵密码、词组与 PIN', () => {
    const pwd = generatePassword(
      { length: 24, uppercase: true, lowercase: true, digits: true, symbols: true, excludeAmbiguous: true },
      crypto,
    );
    expect(pwd).toHaveLength(24);
    expect(/[A-Z]/.test(pwd)).toBe(true);
    expect(/[a-z]/.test(pwd)).toBe(true);
    expect(/\d/.test(pwd)).toBe(true);
    expect(/[^a-zA-Z0-9]/.test(pwd)).toBe(true);
    expect(/[0Oo1lI|]/.test(pwd)).toBe(false);

    const phrase = generatePassphrase({ wordCount: 5, separator: '-', capitalize: true, includeNumber: true }, crypto);
    expect(phrase.split('-')).toHaveLength(5);
    expect(/\d{2}/.test(phrase)).toBe(true);

    const pin = generatePin(8, crypto);
    expect(pin).toMatch(/^\d{8}$/);
  });

  it('准确识别高频弱口令、顺序字符与强随机密码', () => {
    expect(evaluatePasswordStrength('password123').level).toBe('very-weak');
    expect(evaluatePasswordStrength('12345678').level).toBe('very-weak');
    const strong = evaluatePasswordStrength('K9#vM2$pQ8!xR5&zL7@wN4');
    expect(['strong', 'very-strong']).toContain(strong.level);
    expect(strong.score).toBeGreaterThanOrEqual(80);
  });

  it('自动锁库超时判断符合预期且能抵御系统时钟回拨', () => {
    expect(shouldAutoLock(1000, 1001, 0)).toBe(true);
    expect(shouldAutoLock(1000, 50_000, 60_000)).toBe(false);
    expect(shouldAutoLock(1000, 61_000, 60_000)).toBe(true);
    expect(shouldAutoLock(1000, 999_999_999, -1)).toBe(false);
    expect(shouldAutoLock(null, 999_999, 0)).toBe(false);
    // 时钟向前拨回时按安全失败原则立即锁库
    expect(shouldAutoLock(50_000, 10_000, 60_000)).toBe(true);
  });

  it('生成器最少保留一种字符类型，并内置常用场景快捷预设', () => {
    const onlyLower = {
      ...DEFAULT_PASSWORD_OPTIONS,
      uppercase: false,
      lowercase: true,
      digits: false,
      symbols: false,
    };
    expect(canDisableCharset(onlyLower, 'lowercase')).toBe(false);
    expect(canDisableCharset(onlyLower, 'digits')).toBe(true);
    expect(canDisableCharset(DEFAULT_PASSWORD_OPTIONS, 'symbols')).toBe(true);
    expect(PASSWORD_PRESETS.map((p) => p.options.length)).toEqual([20, 16, 32]);
    expect(PASSWORD_PRESETS[1]!.options.symbols).toBe(false);
  });

  it('生成器遇到 NaN 长度安全回退为合法默认值；1296 词表无重复且评估真实词组熵与 l33t 弱口令', () => {
    expect(generatePassword({ length: Number.NaN, uppercase: true, lowercase: true, digits: true, symbols: false, excludeAmbiguous: true }, crypto)).toHaveLength(20);
    expect(generatePin(Number.NaN, crypto)).toMatch(/^\d{6}$/);

    // 1,296 词表校验
    expect(PASSPHRASE_WORDLIST).toHaveLength(1296);
    expect(new Set(PASSPHRASE_WORDLIST).size).toBe(1296);

    // 真实词组熵（6 词 + 2 位数字 ≈ 68–72 bits，而非虚报 >100 bits）
    const pReport = evaluatePassphraseStrength({ wordCount: 6, separator: '-', capitalize: true, includeNumber: true });
    expect(pReport.entropyBits).toBeGreaterThanOrEqual(66);
    expect(pReport.entropyBits).toBeLessThanOrEqual(76);

    // l33t 变形弱口令识别
    expect(evaluatePasswordStrength('P@ssw0rd!').level).toBe('very-weak');
    expect(evaluatePasswordStrength('@dm1n123').level).toBe('very-weak');
  });
});
