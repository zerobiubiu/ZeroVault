/**
 * RFC 6238 / RFC 4226 TOTP 解析与实时验证码计算。
 * 兼容：
 * - 标准 otpauth://totp/... 与 otpauth://steam/... URI
 * - Google Authenticator 迁移导出二维码 otpauth-migration://offline?data=...（零依赖 Protobuf 解析）
 * - 直接输入 Base32（含 16/26/32/52/64 位与空格/连字符）、32/40/64 位 Hex、Base64/Base64URL、UTF-8 密钥
 * - KeePass 2.x TimeOtp-* 字段及 KeePass2Android / KeeTrayTOTP 旧字段（含 Steam Guard 5 位码）
 */
import { decodeUtf8, encodeUtf8, fromBase64, fromHex } from './binary';
import type { CryptoProvider, TotpCodeResult, TotpConfig } from './types';

const BASE32_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
const STEAM_ALPHABET = '23456789BCDFGHJKMNPQRTVWXY';

export type TotpSecretEncoding = 'auto' | 'base32' | 'base64' | 'hex' | 'utf8';

export type TotpSourceFormat =
  | 'otpauth-uri'
  | 'google-migration'
  | 'steam-uri'
  | 'base32'
  | 'hex'
  | 'base64'
  | 'utf8';

export interface ParsedTotpItem {
  readonly config: TotpConfig;
  readonly sourceFormat: TotpSourceFormat;
  readonly canonicalUri: string;
}

export interface ParseTotpInputOptions {
  readonly encoding?: TotpSecretEncoding;
  readonly algorithm?: 'SHA1' | 'SHA256' | 'SHA512';
  readonly digits?: 5 | 6 | 7 | 8;
  readonly period?: number;
  readonly encoder?: 'default' | 'steam';
  readonly fallbackIssuer?: string;
  readonly fallbackAccount?: string;
}

export type ParseTotpInputResult =
  | { readonly ok: true; readonly items: readonly ParsedTotpItem[] }
  | { readonly ok: false; readonly error: string };

export function decodeBase32(input: string): Uint8Array {
  const clean = input.toUpperCase().replace(/[\s=-]+/g, '');
  if (clean.length === 0) return new Uint8Array(0);
  let bits = 0;
  let value = 0;
  const bytes: number[] = [];
  for (let i = 0; i < clean.length; i++) {
    const idx = BASE32_ALPHABET.indexOf(clean[i]);
    if (idx < 0) {
      throw new Error('无效的 Base32 TOTP 密钥字符。');
    }
    value = (value << 5) | idx;
    bits += 5;
    if (bits >= 8) {
      bytes.push((value >>> (bits - 8)) & 0xff);
      bits -= 8;
    }
  }
  return new Uint8Array(bytes);
}

export function encodeBase32(bytes: Uint8Array): string {
  let out = '';
  let bits = 0;
  let value = 0;
  for (let i = 0; i < bytes.length; i++) {
    value = (value << 8) | bytes[i];
    bits += 8;
    while (bits >= 5) {
      out += BASE32_ALPHABET[(value >>> (bits - 5)) & 0x1f];
      bits -= 5;
    }
  }
  if (bits > 0) {
    out += BASE32_ALPHABET[(value << (5 - bits)) & 0x1f];
  }
  return out;
}

/** 兼容标准 Base64 与 Base64URL（允许空格、换行与省略末尾 = 填充） */
export function decodeBase64Flexible(input: string): Uint8Array {
  const compact = input.replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/');
  if (compact.length === 0) return new Uint8Array(0);
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(compact) || compact.length % 4 === 1) {
    throw new Error('无效的 Base64 密钥格式。');
  }
  const padLen = (4 - (compact.length % 4)) % 4;
  const padded = compact + '='.repeat(padLen);
  return fromBase64(padded);
}

/** 兼容 32/40/64 位等偶数长度十六进制密钥（允许 0x 前缀、空格、连字符、冒号） */
export function decodeHexFlexible(input: string): Uint8Array {
  const clean = input.trim().replace(/^0x/i, '').replace(/[\s:-]+/g, '');
  if (clean.length === 0) return new Uint8Array(0);
  if (clean.length % 2 !== 0 || !/^[0-9a-fA-F]+$/.test(clean)) {
    throw new Error('无效的十六进制（Hex）密钥格式。');
  }
  return fromHex(clean);
}

function normalizeAlgorithm(raw: string | null | undefined): 'SHA1' | 'SHA256' | 'SHA512' {
  const upper = (raw ?? 'SHA1').toUpperCase().replace(/[^A-Z0-9]/g, '');
  if (upper === 'SHA256' || upper === 'HMACSHA256') return 'SHA256';
  if (upper === 'SHA512' || upper === 'HMACSHA512') return 'SHA512';
  return 'SHA1';
}

function normalizePeriod(periodNum: number): number {
  return Number.isFinite(periodNum) && periodNum >= 10 && periodNum <= 300 ? Math.floor(periodNum) : 30;
}

function normalizeDigits(digitsNum: number, isSteam: boolean): 5 | 6 | 7 | 8 {
  if (isSteam) return 5;
  if (digitsNum === 5 || digitsNum === 7 || digitsNum === 8) return digitsNum;
  return 6;
}

/** 将任意 TotpConfig 规范化为标准跨端互通的 otpauth://totp/... URI */
export function formatTotpUri(config: TotpConfig, fallbackLabel?: string): string {
  const account = config.account?.trim() || fallbackLabel?.trim() || 'ZeroVault';
  const issuer = config.issuer?.trim();
  const labelRaw = issuer && !account.startsWith(`${issuer}:`) ? `${issuer}:${account}` : account;
  const params: string[] = [`secret=${encodeBase32(config.secret)}`];
  if (issuer) params.push(`issuer=${encodeURIComponent(issuer)}`);
  if (config.encoder === 'steam') {
    params.push('encoder=steam');
  } else {
    if (config.algorithm !== 'SHA1') params.push(`algorithm=${config.algorithm}`);
    if (config.digits !== 6) params.push(`digits=${config.digits}`);
  }
  if (config.period !== 30) params.push(`period=${config.period}`);
  return `otpauth://totp/${encodeURIComponent(labelRaw)}?${params.join('&')}`;
}

function decodeSecretByEncoding(raw: string, encoding: Exclude<TotpSecretEncoding, 'auto'>): Uint8Array {
  switch (encoding) {
    case 'base32':
      return decodeBase32(raw);
    case 'base64':
      return decodeBase64Flexible(raw);
    case 'hex':
      return decodeHexFlexible(raw);
    case 'utf8':
      return encodeUtf8(raw);
  }
}

function decodeSecretAuto(
  raw: string,
): { readonly secret: Uint8Array; readonly format: 'base32' | 'hex' | 'base64' } | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;

  // 1. 显式 0x 前缀直接走十六进制
  if (/^0x/i.test(trimmed)) {
    try {
      const hexBytes = decodeHexFlexible(trimmed);
      if (hexBytes.length >= 1) return { secret: hexBytes, format: 'hex' };
    } catch {
      return null;
    }
  }

  // 2. 非大小写混合且完全符合 Base32 字符集 -> 优先按 Base32 解析（覆盖 16/26/32/52/64 位常见密钥）
  const hasMixedCase = /[a-z]/.test(trimmed) && /[A-Z]/.test(trimmed);
  if (!hasMixedCase && /^[A-Za-z2-7\s=-]+$/.test(trimmed)) {
    try {
      const b32Bytes = decodeBase32(trimmed);
      if (b32Bytes.length >= 1) {
        return { secret: b32Bytes, format: 'base32' };
      }
    } catch {
      // 回落后续编码检测
    }
  }

  // 3. 偶数位十六进制（如 32 位 128-bit / 40 位 SHA1 / 64 位 SHA256，允许空格、冒号、连字符）
  const hexCompact = trimmed.replace(/[\s:-]+/g, '');
  if (hexCompact.length >= 16 && hexCompact.length % 2 === 0 && /^[0-9a-fA-F]+$/.test(hexCompact)) {
    try {
      const hexBytes = fromHex(hexCompact);
      if (hexBytes.length >= 8) {
        return { secret: hexBytes, format: 'hex' };
      }
    } catch {
      // 回落 Base64
    }
  }

  // 4. Base64 / Base64URL（常见于 Steam shared_secret 与 Base64 导出密钥）
  try {
    const b64Bytes = decodeBase64Flexible(trimmed);
    if (b64Bytes.length >= 5) {
      return { secret: b64Bytes, format: 'base64' };
    }
  } catch {
    // 无法识别
  }

  return null;
}

export function parseOtpAuthUri(uri: string): TotpConfig | null {
  const trimmed = uri.trim();
  const schemeMatch = trimmed.match(/^otpauth:\/\/(totp|steam)\//i);
  if (!schemeMatch) {
    return null;
  }
  const schemeType = schemeMatch[1].toLowerCase();
  try {
    // 不依赖 React Native 简陋版 URL.pathname（RN URL 正则仅匹配 http/https），手动按 RFC 规范解析
    const withoutScheme = trimmed.slice(schemeMatch[0].length);
    const qIdx = withoutScheme.indexOf('?');
    const rawLabel = qIdx >= 0 ? withoutScheme.slice(0, qIdx) : withoutScheme;
    const rawQuery = qIdx >= 0 ? withoutScheme.slice(qIdx + 1).split('#')[0] : '';

    const params = new Map<string, string>();
    if (rawQuery) {
      for (const part of rawQuery.split('&')) {
        if (!part) continue;
        const eqIdx = part.indexOf('=');
        const k = decodeURIComponent(eqIdx >= 0 ? part.slice(0, eqIdx) : part).toLowerCase();
        const rawVal = eqIdx >= 0 ? part.slice(eqIdx + 1) : '';
        // 对 secret 保留原始 '+'，防止部分非标准 Base64 secret 被 '+'->空格 破坏
        const v = decodeURIComponent(k === 'secret' ? rawVal : rawVal.replace(/\+/g, ' '));
        params.set(k, v);
      }
    }

    const secretRaw = params.get('secret');
    if (!secretRaw) return null;

    const encodingHint = (params.get('encoding') ?? '').trim().toLowerCase();
    let secret: Uint8Array | null = null;
    if (encodingHint === 'base64' || encodingHint === 'hex' || encodingHint === 'utf8' || encodingHint === 'base32') {
      secret = decodeSecretByEncoding(secretRaw, encodingHint);
    } else {
      try {
        secret = decodeBase32(secretRaw);
      } catch {
        const auto = decodeSecretAuto(secretRaw);
        secret = auto?.secret ?? null;
      }
    }
    if (!secret || secret.length === 0) return null;

    const digitsNum = Number.parseInt(params.get('digits') ?? '6', 10);
    const periodNum = Number.parseInt(params.get('period') ?? '30', 10);
    const encoderRaw = (params.get('encoder') ?? '').trim().toLowerCase();
    const isSteam = schemeType === 'steam' || encoderRaw === 'steam';
    const label = decodeURIComponent(rawLabel.replace(/^\/+/, ''));
    const [labelIssuer, labelAccount] = label.includes(':') ? label.split(':', 2) : [undefined, label || undefined];
    const issuer = params.get('issuer') || labelIssuer || undefined;

    return {
      secret,
      algorithm: isSteam ? 'SHA1' : normalizeAlgorithm(params.get('algorithm')),
      digits: normalizeDigits(digitsNum, isSteam),
      period: normalizePeriod(periodNum),
      encoder: isSteam ? 'steam' : 'default',
      issuer,
      account: labelAccount,
    };
  } catch {
    return null;
  }
}

/** 读取 Protobuf 无符号 varint（带越界保护） */
function readProtobufVarint(buf: Uint8Array, start: number): { value: number; next: number } {
  let result = 0;
  let shift = 0;
  let pos = start;
  while (pos < buf.length && shift <= 35) {
    const byte = buf[pos++];
    result += (byte & 0x7f) * 2 ** shift;
    if ((byte & 0x80) === 0) {
      return { value: result, next: pos };
    }
    shift += 7;
  }
  throw new Error('Protobuf varint 格式无效。');
}

function skipProtobufField(buf: Uint8Array, pos: number, wireType: number): number {
  switch (wireType) {
    case 0:
      return readProtobufVarint(buf, pos).next;
    case 1:
      return pos + 8;
    case 2: {
      const len = readProtobufVarint(buf, pos);
      return len.next + len.value;
    }
    case 5:
      return pos + 4;
    default:
      throw new Error(`不支持的 Protobuf wireType: ${wireType}`);
  }
}

function parseGoogleOtpParameterMessage(buf: Uint8Array): TotpConfig | null {
  let pos = 0;
  let secret: Uint8Array | null = null;
  let name: string | undefined;
  let issuer: string | undefined;
  let algorithm: 'SHA1' | 'SHA256' | 'SHA512' = 'SHA1';
  let digits: 5 | 6 | 7 | 8 = 6;
  let otpType = 2; // 默认 TOTP

  while (pos < buf.length) {
    const tag = readProtobufVarint(buf, pos);
    pos = tag.next;
    const fieldNo = tag.value >>> 3;
    const wireType = tag.value & 0x07;

    if (fieldNo === 1 && wireType === 2) {
      const len = readProtobufVarint(buf, pos);
      const end = len.next + len.value;
      if (end > buf.length) throw new Error('Protobuf secret 越界');
      secret = buf.slice(len.next, end);
      pos = end;
    } else if (fieldNo === 2 && wireType === 2) {
      const len = readProtobufVarint(buf, pos);
      const end = len.next + len.value;
      if (end > buf.length) throw new Error('Protobuf name 越界');
      name = decodeUtf8(buf.slice(len.next, end));
      pos = end;
    } else if (fieldNo === 3 && wireType === 2) {
      const len = readProtobufVarint(buf, pos);
      const end = len.next + len.value;
      if (end > buf.length) throw new Error('Protobuf issuer 越界');
      issuer = decodeUtf8(buf.slice(len.next, end));
      pos = end;
    } else if (fieldNo === 4 && wireType === 0) {
      const v = readProtobufVarint(buf, pos);
      pos = v.next;
      if (v.value === 2) algorithm = 'SHA256';
      else if (v.value === 3) algorithm = 'SHA512';
      else algorithm = 'SHA1';
    } else if (fieldNo === 5 && wireType === 0) {
      const v = readProtobufVarint(buf, pos);
      pos = v.next;
      digits = v.value === 2 ? 8 : 6;
    } else if (fieldNo === 6 && wireType === 0) {
      const v = readProtobufVarint(buf, pos);
      pos = v.next;
      otpType = v.value;
    } else {
      pos = skipProtobufField(buf, pos, wireType);
    }
  }

  // 仅保留 TOTP（type === 0 未指定或 2 TOTP），跳过 HOTP（type === 1）
  if (!secret || secret.length === 0 || otpType === 1) {
    return null;
  }

  const [labelIssuer, labelAccount] = name && name.includes(':') ? name.split(':', 2) : [undefined, name || undefined];
  return {
    secret,
    algorithm,
    digits,
    period: 30,
    encoder: 'default',
    issuer: issuer || labelIssuer || undefined,
    account: labelAccount,
  };
}

/**
 * 解析 Google Authenticator 迁移导出二维码（otpauth-migration://offline?data=...）。
 */
export function parseGoogleMigrationUri(uri: string): ParsedTotpItem[] {
  const trimmed = uri.trim();
  if (!/^otpauth-migration:\/\/offline\b/i.test(trimmed)) {
    return [];
  }
  const qIdx = trimmed.indexOf('?');
  if (qIdx < 0) return [];
  const rawQuery = trimmed.slice(qIdx + 1).split('#')[0];
  let rawData: string | null = null;
  for (const part of rawQuery.split('&')) {
    const eqIdx = part.indexOf('=');
    if (eqIdx < 0) continue;
    const k = decodeURIComponent(part.slice(0, eqIdx)).toLowerCase();
    if (k === 'data') {
      // 必须保留 '+' 不转空格，因为 data 为 Base64 编码
      rawData = decodeURIComponent(part.slice(eqIdx + 1));
      break;
    }
  }
  if (!rawData) return [];

  const payload = decodeBase64Flexible(rawData);
  const items: ParsedTotpItem[] = [];
  let pos = 0;
  while (pos < payload.length) {
    const tag = readProtobufVarint(payload, pos);
    pos = tag.next;
    const fieldNo = tag.value >>> 3;
    const wireType = tag.value & 0x07;
    if (fieldNo === 1 && wireType === 2) {
      const len = readProtobufVarint(payload, pos);
      const end = len.next + len.value;
      if (end > payload.length) break;
      const cfg = parseGoogleOtpParameterMessage(payload.slice(len.next, end));
      if (cfg) {
        items.push({
          config: cfg,
          sourceFormat: 'google-migration',
          canonicalUri: formatTotpUri(cfg),
        });
      }
      pos = end;
    } else {
      pos = skipProtobufField(payload, pos, wireType);
    }
  }
  return items;
}

/**
 * 统一解析用户输入或二维码扫描到的 2FA 内容（URI / Google 迁移码 / Base32 / 32位及任意Hex / Base64 / UTF-8）。
 */
export function parseTotpInput(rawInput: string, options: ParseTotpInputOptions = {}): ParseTotpInputResult {
  const trimmed = rawInput.trim();
  if (!trimmed) {
    return { ok: false, error: '请输入 2FA 密钥或扫描二维码。' };
  }

  // 1. Google Authenticator 迁移导出二维码
  if (/^otpauth-migration:\/\//i.test(trimmed)) {
    try {
      const migrated = parseGoogleMigrationUri(trimmed);
      if (migrated.length === 0) {
        return { ok: false, error: '未在 Google Authenticator 迁移二维码中解析到有效的 TOTP 账号（暂不支持 HOTP）。' };
      }
      return { ok: true, items: migrated };
    } catch {
      return { ok: false, error: 'Google Authenticator 迁移二维码数据损坏或格式无效。' };
    }
  }

  // 2. 标准 otpauth://totp/... 或 otpauth://steam/...
  if (/^otpauth:\/\//i.test(trimmed)) {
    const parsed = parseOtpAuthUri(trimmed);
    if (!parsed) {
      return { ok: false, error: '无法解析 otpauth:// 链接，请检查 secret 与参数格式。' };
    }
    return {
      ok: true,
      items: [
        {
          config: parsed,
          sourceFormat: parsed.encoder === 'steam' ? 'steam-uri' : 'otpauth-uri',
          canonicalUri: formatTotpUri(parsed, options.fallbackAccount),
        },
      ],
    };
  }

  // 3. 显式编码前缀：base32: / base64: / hex: / utf8: / steam:
  let effectiveInput = trimmed;
  let effectiveEncoding: TotpSecretEncoding = options.encoding ?? 'auto';
  let forceSteam = options.encoder === 'steam';
  const prefixMatch = trimmed.match(/^(base32|base64|hex|utf8|steam):(.*)$/i);
  if (prefixMatch) {
    const prefix = prefixMatch[1].toLowerCase();
    effectiveInput = prefixMatch[2].trim();
    if (prefix === 'steam') {
      forceSteam = true;
    } else {
      effectiveEncoding = prefix as Exclude<TotpSecretEncoding, 'auto'>;
    }
  }

  let secret: Uint8Array;
  let sourceFormat: TotpSourceFormat;
  try {
    if (effectiveEncoding === 'auto') {
      const auto = decodeSecretAuto(effectiveInput);
      if (!auto) {
        return {
          ok: false,
          error: '未能自动识别密钥编码，请检查 Base32 / 32位Hex / Base64 格式，或手动切换编码类型。',
        };
      }
      secret = auto.secret;
      sourceFormat = auto.format;
    } else {
      secret = decodeSecretByEncoding(effectiveInput, effectiveEncoding);
      if (secret.length === 0) {
        return { ok: false, error: '解析后的密钥为空，请检查输入内容。' };
      }
      sourceFormat = effectiveEncoding;
    }
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : '密钥解码失败。' };
  }

  const config: TotpConfig = {
    secret,
    algorithm: forceSteam ? 'SHA1' : (options.algorithm ?? 'SHA1'),
    digits: normalizeDigits(options.digits ?? 6, forceSteam),
    period: normalizePeriod(options.period ?? 30),
    encoder: forceSteam ? 'steam' : 'default',
    issuer: options.fallbackIssuer?.trim() || undefined,
    account: options.fallbackAccount?.trim() || undefined,
  };

  return {
    ok: true,
    items: [
      {
        config,
        sourceFormat,
        canonicalUri: formatTotpUri(config, options.fallbackAccount),
      },
    ],
  };
}

/**
 * 从条目字段集合中按优先级解析 TOTP 配置。
 */
export function extractTotpFromFields(getField: (key: string) => string | undefined): TotpConfig | null {
  // 1. 标准 otp / otpauth 字段（同时兼容直接填入 Base32 / 32位Hex / Base64 / 迁移码）
  const otpRaw = getField('otp') || getField('TOTP');
  if (otpRaw) {
    const parsed = parseTotpInput(otpRaw);
    if (parsed.ok && parsed.items.length > 0) {
      return parsed.items[0].config;
    }
  }

  // 2. KeePass 2.x 原生 TimeOtp-* 字段（完整支持 Base32 / Hex / Base64 / UTF-8）
  const secretBase32 = getField('TimeOtp-Secret-Base32');
  const secretHex = getField('TimeOtp-Secret-Hex');
  const secretBase64 = getField('TimeOtp-Secret-Base64');
  const secretUtf8 = getField('TimeOtp-Secret-UTF8');
  if (secretBase32 || secretHex || secretBase64 || secretUtf8) {
    try {
      const secret = secretBase32
        ? decodeBase32(secretBase32)
        : secretHex
          ? decodeHexFlexible(secretHex)
          : secretBase64
            ? decodeBase64Flexible(secretBase64)
            : encodeUtf8(secretUtf8!);
      if (secret.length > 0) {
        const lenRaw = (getField('TimeOtp-Length') ?? '6').trim();
        const isSteam = lenRaw.toUpperCase() === 'S';
        const digits = Number.parseInt(lenRaw, 10);
        const period = Number.parseInt(getField('TimeOtp-Period') ?? '30', 10);
        return {
          secret,
          algorithm: isSteam ? 'SHA1' : normalizeAlgorithm(getField('TimeOtp-Algorithm')),
          digits: normalizeDigits(digits, isSteam),
          period: normalizePeriod(period),
          encoder: isSteam ? 'steam' : 'default',
        };
      }
    } catch {
      return null;
    }
  }

  // 3. KeePass2Android / KeeTrayTOTP 旧字段（TOTP Seed + TOTP Settings，含 Steam 'S' 标记）
  const legacySeed = getField('TOTP Seed');
  if (legacySeed) {
    try {
      const auto = decodeSecretAuto(legacySeed);
      if (auto && auto.secret.length > 0) {
        const settings = (getField('TOTP Settings') ?? '30;6').split(';');
        const period = Number.parseInt(settings[0] ?? '30', 10);
        const digitsRaw = (settings[1] ?? '6').trim();
        const isSteam = digitsRaw.toUpperCase() === 'S';
        const digits = Number.parseInt(digitsRaw, 10);
        return {
          secret: auto.secret,
          algorithm: 'SHA1',
          digits: normalizeDigits(digits, isSteam),
          period: normalizePeriod(period),
          encoder: isSteam ? 'steam' : 'default',
        };
      }
    } catch {
      return null;
    }
  }

  return null;
}

/**
 * 计算当前时间戳下的 TOTP 验证码与剩余秒数。
 */
export function computeTotp(
  config: TotpConfig,
  crypto: CryptoProvider,
  timestampMs: number = Date.now(),
): TotpCodeResult {
  const epochSeconds = Math.floor(timestampMs / 1000);
  const counter = BigInt(Math.floor(epochSeconds / config.period));
  const counterBuf = new Uint8Array(8);
  new DataView(counterBuf.buffer).setBigUint64(0, counter, false); // RFC 4226 规定大端序

  const digest =
    config.algorithm === 'SHA256'
      ? crypto.hmacSha256(config.secret, counterBuf)
      : config.algorithm === 'SHA512'
        ? crypto.hmacSha512(config.secret, counterBuf)
        : crypto.hmacSha1(config.secret, counterBuf);

  const offset = digest[digest.length - 1] & 0x0f;
  const binary =
    ((digest[offset] & 0x7f) << 24) |
    ((digest[offset + 1] & 0xff) << 16) |
    ((digest[offset + 2] & 0xff) << 8) |
    (digest[offset + 3] & 0xff);

  let code: string;
  if (config.encoder === 'steam') {
    let val = binary >>> 0;
    let out = '';
    for (let i = 0; i < 5; i++) {
      out += STEAM_ALPHABET[val % STEAM_ALPHABET.length];
      val = Math.floor(val / STEAM_ALPHABET.length);
    }
    code = out;
  } else {
    const mod = 10 ** config.digits;
    code = String(binary % mod).padStart(config.digits, '0');
  }
  const remainingSeconds = config.period - (epochSeconds % config.period);

  return {
    code,
    period: config.period,
    remainingSeconds,
    issuer: config.issuer,
    account: config.account,
  };
}
