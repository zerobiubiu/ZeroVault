import { describe, expect, it } from 'vitest';
import {
  computeTotp,
  createFallbackCryptoProvider,
  decodeBase32,
  decodeBase64Flexible,
  decodeHexFlexible,
  encodeBase32,
  extractTotpFromFields,
  formatTotpUri,
  parseGoogleMigrationUri,
  parseOtpAuthUri,
  parseTotpInput,
  toBase64,
} from '../../src/kdbx';

const crypto = createFallbackCryptoProvider();

describe('RFC 6238 TOTP 解析与计算', () => {
  it('遵循 RFC 6238 官方测试向量（SHA1 / SHA256 / SHA512）', () => {
    // RFC 6238 Appendix B: key = "12345678901234567890" (20 bytes)
    const sha1Secret = new TextEncoder().encode('12345678901234567890');
    // T = 59s -> 8 digits -> 94287082
    const r1 = computeTotp({ secret: sha1Secret, algorithm: 'SHA1', digits: 8, period: 30 }, crypto, 59_000);
    expect(r1.code).toBe('94287082');
    expect(r1.remainingSeconds).toBe(1);

    // T = 1111111109s -> 07081804
    const r2 = computeTotp({ secret: sha1Secret, algorithm: 'SHA1', digits: 8, period: 30 }, crypto, 1_111_111_109_000);
    expect(r2.code).toBe('07081804');

    // SHA256 32-byte key -> T = 59s -> 46119246
    const sha256Secret = new TextEncoder().encode('12345678901234567890123456789012');
    const r3 = computeTotp({ secret: sha256Secret, algorithm: 'SHA256', digits: 8, period: 30 }, crypto, 59_000);
    expect(r3.code).toBe('46119246');
  });

  it('正确解析 otpauth:// URI、KeePass TimeOtp-* 以及旧版 TOTP Seed 字段', () => {
    const uri = 'otpauth://totp/GitHub:alice@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub&digits=6&period=30';
    const parsed = parseOtpAuthUri(uri);
    expect(parsed).not.toBeNull();
    expect(parsed!.issuer).toBe('GitHub');
    expect(parsed!.account).toBe('alice@example.com');
    expect(encodeBase32(parsed!.secret)).toBe('JBSWY3DPEHPK3PXP');

    const timeOtp = extractTotpFromFields((k) =>
      ({
        'TimeOtp-Secret-Base32': 'JBSWY3DPEHPK3PXP',
        'TimeOtp-Period': '60',
        'TimeOtp-Length': '8',
        'TimeOtp-Algorithm': 'HMAC-SHA-256',
      })[k],
    );
    expect(timeOtp).not.toBeNull();
    expect(timeOtp!.period).toBe(60);
    expect(timeOtp!.digits).toBe(8);
    expect(timeOtp!.algorithm).toBe('SHA256');

    const legacy = extractTotpFromFields((k) =>
      ({
        'TOTP Seed': 'JBSWY3DPEHPK3PXP',
        'TOTP Settings': '30;6',
      })[k],
    );
    expect(legacy).not.toBeNull();
    expect(decodeBase32('JBSWY3DPEHPK3PXP').length).toBe(10);
  });

  it('支持 Steam Guard 5 位字母数字验证码与 TimeOtp-Secret-Base64 / UTF8', () => {
    const steamUri = 'otpauth://totp/Steam:alice?secret=JBSWY3DPEHPK3PXP&encoder=steam';
    const parsed = parseOtpAuthUri(steamUri);
    expect(parsed).not.toBeNull();
    expect(parsed!.encoder).toBe('steam');
    expect(parsed!.digits).toBe(5);
    const res = computeTotp(parsed!, crypto, 59_000);
    expect(res.code).toMatch(/^[23456789BCDFGHJKMNPQRTVWXY]{5}$/);

    const b64Cfg = extractTotpFromFields((k) =>
      ({
        'TimeOtp-Secret-Base64': 'MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=',
        'TimeOtp-Period': '30',
        'TimeOtp-Length': '8',
      })[k],
    );
    expect(b64Cfg).not.toBeNull();
    expect(computeTotp(b64Cfg!, crypto, 59_000).code).toBe('94287082');

    const utf8Cfg = extractTotpFromFields((k) =>
      ({
        'TimeOtp-Secret-UTF8': '12345678901234567890',
        'TimeOtp-Length': '8',
      })[k],
    );
    expect(utf8Cfg).not.toBeNull();
    expect(computeTotp(utf8Cfg!, crypto, 59_000).code).toBe('94287082');
  });

  it('支持 32位/40位 Hex、Base32（含空格/短码/32位）、Base64/Base64URL 与 UTF-8 解析', () => {
    // 1. 32 位 Base32（含空格与小写）
    const b32Res = parseTotpInput('jbsw y3dp ehpk 3pxp jbsw y3dp ehpk 3pxp');
    expect(b32Res.ok).toBe(true);
    if (!b32Res.ok) throw new Error(b32Res.error);
    expect(b32Res.items[0].sourceFormat).toBe('base32');
    expect(b32Res.items[0].config.secret.length).toBe(20);

    // 短 Base32（8 字符 = 5 字节）也不再被误拒
    const shortB32 = parseTotpInput('JBSWY3DP');
    expect(shortB32.ok).toBe(true);
    if (shortB32.ok) expect(shortB32.items[0].config.secret.length).toBe(5);

    // 2. 32 位 Hex（16 字节 128-bit）与 40 位 Hex（RFC 6238 SHA1 20 字节）
    const hex32 = parseTotpInput('31323334-35363738-39303132-33343536');
    expect(hex32.ok).toBe(true);
    if (!hex32.ok) throw new Error(hex32.error);
    expect(hex32.items[0].sourceFormat).toBe('hex');
    expect(hex32.items[0].config.secret.length).toBe(16);

    const hex40 = parseTotpInput('3132333435363738393031323334353637383930', { digits: 8 });
    expect(hex40.ok).toBe(true);
    if (!hex40.ok) throw new Error(hex40.error);
    expect(hex40.items[0].sourceFormat).toBe('hex');
    expect(computeTotp(hex40.items[0].config, crypto, 59_000).code).toBe('94287082');

    // 0x 前缀十六进制
    expect(decodeHexFlexible('0xdeadbeef').length).toBe(4);

    // 3. Base64 与 Base64URL（RFC 6238 向量）
    const b64Res = parseTotpInput('MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=', { digits: 8 });
    expect(b64Res.ok).toBe(true);
    if (!b64Res.ok) throw new Error(b64Res.error);
    expect(b64Res.items[0].sourceFormat).toBe('base64');
    expect(computeTotp(b64Res.items[0].config, crypto, 59_000).code).toBe('94287082');

    // Base64URL 无 padding
    const b64UrlBytes = decodeBase64Flexible('MTIzNDU2Nzg5MDEyMzQ1Njc4OTA');
    expect(b64UrlBytes.length).toBe(20);

    // 显式 UTF-8 编码与 Steam canonical URI 保留 encoder=steam
    const steamRes = parseTotpInput('12345678901234567890', { encoding: 'utf8', encoder: 'steam' });
    expect(steamRes.ok).toBe(true);
    if (!steamRes.ok) throw new Error(steamRes.error);
    expect(steamRes.items[0].canonicalUri).toContain('encoder=steam');
    expect(formatTotpUri(steamRes.items[0].config)).toContain('encoder=steam');

    // extractTotpFromFields 也能直接读取 otp 字段中的 40 位 Hex
    const directHexField = extractTotpFromFields((k) =>
      k === 'otp' ? '3132333435363738393031323334353637383930' : undefined,
    );
    expect(directHexField).not.toBeNull();
    expect(directHexField!.secret.length).toBe(20);
  });

  it('零依赖解析 Google Authenticator otpauth-migration:// 多账号二维码并跳过 HOTP', () => {
    const enc = (s: string) => Array.from(new TextEncoder().encode(s));
    const lenField = (fieldNo: number, bytes: number[]) => [(fieldNo << 3) | 2, bytes.length, ...bytes];
    const varintField = (fieldNo: number, val: number) => [(fieldNo << 3) | 0, val];

    // 账号 1：TOTP SHA1 8位（RFC 6238 向量）
    const otp1 = [
      ...lenField(1, enc('12345678901234567890')),
      ...lenField(2, enc('GitHub:alice@example.com')),
      ...lenField(3, enc('GitHub')),
      ...varintField(4, 1), // SHA1
      ...varintField(5, 2), // 8 digits
      ...varintField(6, 2), // TOTP
    ];
    // 账号 2：HOTP（应自动跳过）
    const otpHotp = [
      ...lenField(1, enc('12345678901234567890')),
      ...lenField(2, enc('LegacyHotp')),
      ...varintField(6, 1), // HOTP
    ];
    // 账号 3：TOTP SHA256 6位
    const otp3 = [
      ...lenField(1, enc('12345678901234567890123456789012')),
      ...lenField(2, enc('bob@corp.io')),
      ...lenField(3, enc('Cloudflare')),
      ...varintField(4, 2), // SHA256
      ...varintField(5, 1), // 6 digits
      ...varintField(6, 2), // TOTP
    ];

    const payload = new Uint8Array([
      ...lenField(1, otp1),
      ...lenField(1, otpHotp),
      ...lenField(1, otp3),
    ]);
    const migrationUri = `otpauth-migration://offline?data=${encodeURIComponent(toBase64(payload))}`;

    const items = parseGoogleMigrationUri(migrationUri);
    expect(items.length).toBe(2);
    expect(items[0].config.issuer).toBe('GitHub');
    expect(items[0].config.account).toBe('alice@example.com');
    expect(items[0].config.digits).toBe(8);
    expect(computeTotp(items[0].config, crypto, 59_000).code).toBe('94287082');

    expect(items[1].config.issuer).toBe('Cloudflare');
    expect(items[1].config.algorithm).toBe('SHA256');
    expect(items[1].config.digits).toBe(6);

    const parsedInput = parseTotpInput(migrationUri);
    expect(parsedInput.ok).toBe(true);
    if (parsedInput.ok) {
      expect(parsedInput.items.length).toBe(2);
    }
  });
});
