/**
 * ZeroVault 自主 KDBX 3.1 / 4.0 / 4.1 密码库核心会话引擎。
 * 职责：完整解密加载、新建库、分组与条目 CRUD、历史快照、回收站、附件读写、TOTP 提取、事务 fork 与安全锁定擦除。
 */
import {
  concatBytes,
  constantTimeEqual,
  decodeUtf8,
  encodeUtf8,
  fromBase64,
  generateUuidBase64,
  isZeroUuid,
  KDBX_LIMITS,
  toBase64,
  toHex,
  wipeBytes,
} from './binary';
import { deriveCompositeKey } from './credentials';
import { createFallbackCryptoProvider } from './crypto-fallback';
import {
  computeBlockHmacKey,
  parseInnerHeader,
  parseOuterHeader,
  readHashedBlockStream,
  readHmacBlockStream,
  serializeInnerHeader,
  serializeOuterHeader,
  writeHashedBlockStream,
  writeHmacBlockStream,
  type InnerBinaryAttachment,
} from './header';
import { extractTotpFromFields, formatTotpUri } from './totp';
import {
  VaultError,
  type CryptoProvider,
  type InnerStreamCipher,
  type KdbxCipher,
  type KdbxCompression,
  type KdbxKdfParams,
  type KdbxVersion,
  type PrecomputedTransformedKey,
  type TotpConfig,
  type VaultAttachmentMeta,
  type VaultCreateOptions,
  type VaultCredentials,
  type VaultCryptoSettings,
  type VaultCryptoSettingsPatch,
  type VaultCustomField,
  type VaultDeletedObject,
  type VaultEntry,
  type VaultEntryInput,
  type VaultEntrySummary,
  type VaultFormat,
  type VaultGroup,
  type VaultGroupInput,
  type VaultHistoryDetail,
  type VaultHistorySnapshot,
  type VaultMergeReport,
  type VaultModel,
  type VaultUnlockTiming,
} from './types';
import {
  childElements,
  decodeSecretBytes,
  firstChildElement,
  formatKdbxTime,
  getChildText,
  getOrCreateChild,
  parseKdbxTime,
  parseSafeXml,
  ProtectedStreamProcessor,
  serializeXml,
  setChildText,
  type XmlDocument,
  type XmlElement,
} from './xml';

const STANDARD_KEYS = new Set(['Title', 'UserName', 'Password', 'URL', 'Notes']);
const HEADER_HMAC_INDEX = 0xffffffffffffffffn;

interface InternalState {
  version: KdbxVersion;
  cipher: KdbxCipher;
  compression: KdbxCompression;
  kdf: KdbxKdfParams;
  innerStreamCipher: InnerStreamCipher;
  comment?: Uint8Array;
  publicCustomDataRaw?: Uint8Array;
  compositeKey: Uint8Array;
  doc: XmlDocument;
  /** 受保护字段的独立内存字节槽位，锁定或更新时可显式清零 */
  secrets: Map<string, Uint8Array>;
  secretCounter: number;
  /** KDBX 4.x 内层头附件表；KDBX 3.1 附件同步存放于 XML Meta/Binaries */
  binaries4: InnerBinaryAttachment[];
  dirty: boolean;
  locked: boolean;
  lastUnlockTiming?: VaultUnlockTiming;
  /** 仅存内存：当前已解锁 KDBX 对应的 KDF 派生键与指纹，锁库即清零 */
  biometricKdfCache?: PrecomputedTransformedKey;
}

const TOTP_FIELD_KEYS = new Set<string>([
  'otp',
  'TOTP',
  'TimeOtp-Secret-Base32',
  'TimeOtp-Secret-Hex',
  'TimeOtp-Secret-Base64',
  'TimeOtp-Secret-UTF8',
  'TOTP Seed',
]);

function computeKdfFingerprint(kdf: KdbxKdfParams, crypto: CryptoProvider): string {
  const meta = encodeUtf8(
    `${kdf.type}|${kdf.rounds?.toString() ?? ''}|${kdf.iterations?.toString() ?? ''}|${kdf.memoryBytes?.toString() ?? ''}|${kdf.parallelism ?? ''}|${kdf.version ?? ''}|`,
  );
  const combined = concatBytes(meta, kdf.salt);
  try {
    return toHex(crypto.sha256(combined));
  } finally {
    wipeBytes(combined);
  }
}

function summarizeKdfParams(kdf: KdbxKdfParams): string {
  if (kdf.type === 'aes-kdf') {
    return `AES-KDF ${(kdf.rounds ?? 60000n).toString()}轮`;
  }
  const memMiB = Math.max(1, Math.round(Number(kdf.memoryBytes ?? 16n * 1024n * 1024n) / (1024 * 1024)));
  const iter = Number(kdf.iterations ?? 2n);
  const par = kdf.parallelism ?? 2;
  return `${kdf.type.toUpperCase()} ${memMiB}MiB/${iter}次/${par}线程`;
}

async function runKdf(compositeKey: Uint8Array, kdf: KdbxKdfParams, crypto: CryptoProvider): Promise<Uint8Array> {
  if (kdf.type === 'aes-kdf') {
    return crypto.aesKdf(kdf.salt, compositeKey, kdf.rounds ?? 60000n);
  }
  const memoryKiB = Number((kdf.memoryBytes ?? 16n * 1024n * 1024n) / 1024n);
  return crypto.argon2({
    variant: kdf.type,
    password: compositeKey,
    salt: kdf.salt,
    iterations: Number(kdf.iterations ?? 2n),
    memoryKiB: Math.max(8, memoryKiB),
    parallelism: kdf.parallelism ?? 2,
    version: kdf.version ?? 0x13,
    hashLength: 32,
  });
}

async function encryptCipherPayload(
  cipher: KdbxCipher,
  masterKey: Uint8Array,
  iv: Uint8Array,
  plaintext: Uint8Array,
  crypto: CryptoProvider,
): Promise<Uint8Array> {
  if (cipher === 'aes256-cbc') return crypto.aesCbcEncrypt(masterKey, iv, plaintext);
  if (cipher === 'chacha20') return crypto.chacha20(masterKey, iv, plaintext);
  if (cipher === 'twofish-cbc' && crypto.twofishCbcEncrypt) {
    return crypto.twofishCbcEncrypt(masterKey, iv, plaintext);
  }
  throw new VaultError('UNSUPPORTED_ALGORITHM', `当前密码学引擎不支持加密算法：${cipher}`);
}

async function decryptCipherPayload(
  cipher: KdbxCipher,
  masterKey: Uint8Array,
  iv: Uint8Array,
  ciphertext: Uint8Array,
  crypto: CryptoProvider,
): Promise<Uint8Array> {
  if (cipher === 'aes256-cbc') return crypto.aesCbcDecrypt(masterKey, iv, ciphertext);
  if (cipher === 'chacha20') return crypto.chacha20(masterKey, iv, ciphertext);
  if (cipher === 'twofish-cbc' && crypto.twofishCbcDecrypt) {
    return crypto.twofishCbcDecrypt(masterKey, iv, ciphertext);
  }
  throw new VaultError('UNSUPPORTED_ALGORITHM', `当前密码学引擎不支持解密算法：${cipher}`);
}

function defaultIvLength(cipher: KdbxCipher): number {
  return cipher === 'chacha20' ? 12 : 16;
}

class KdbxVaultSession implements VaultModel {
  constructor(
    private readonly state: InternalState,
    private readonly crypto: CryptoProvider,
  ) {}

  private assertUnlocked(): void {
    if (this.state.locked) {
      throw new VaultError('LOCKED', '密码库已锁定，请重新解锁后再操作。');
    }
  }

  private get isKdbx4(): boolean {
    return this.state.version !== '3.1';
  }

  private get metaElement(): XmlElement {
    const root = this.state.doc.documentElement!;
    return getOrCreateChild(this.state.doc, root, 'Meta');
  }

  private get rootGroupElement(): XmlElement {
    const root = this.state.doc.documentElement!;
    const rootNode = getOrCreateChild(this.state.doc, root, 'Root');
    const group = firstChildElement(rootNode, 'Group');
    if (!group) {
      throw new VaultError('INVALID_FILE', 'KDBX XML 缺少 Root/Group 根分组。');
    }
    return group;
  }

  get format(): VaultFormat {
    return {
      version: this.state.version,
      cipher: this.state.cipher,
      kdf: this.state.kdf.type,
      compression: this.state.compression,
    };
  }

  get name(): string {
    if (this.state.locked) return '';
    return getChildText(this.metaElement, 'DatabaseName').trim() || '未命名密码库';
  }

  get description(): string {
    if (this.state.locked) return '';
    return getChildText(this.metaElement, 'DatabaseDescription').trim();
  }

  get locked(): boolean {
    return this.state.locked;
  }

  get dirty(): boolean {
    return this.state.dirty;
  }

  get recycleBinEnabled(): boolean {
    if (this.state.locked) return false;
    return getChildText(this.metaElement, 'RecycleBinEnabled').trim().toLowerCase() !== 'false';
  }

  get recycleBinId(): string | null {
    if (this.state.locked) return null;
    if (!this.recycleBinEnabled) return null;
    const uuid = getChildText(this.metaElement, 'RecycleBinUUID').trim();
    return isZeroUuid(uuid) ? null : uuid;
  }

  get lastUnlockTiming(): VaultUnlockTiming | undefined {
    return this.state.lastUnlockTiming;
  }

  /** 递归擦除并释放被删除 XML 子树内关联的全部受保护字节槽位，防止明文残留内存 */
  private releaseSecretsInSubtree(node: XmlElement): void {
    if (node.tagName === 'Value') {
      const slotId = node.getAttribute('ZeroVaultSlot');
      if (slotId) {
        wipeBytes(this.state.secrets.get(slotId));
        this.state.secrets.delete(slotId);
        node.removeAttribute('ZeroVaultSlot');
      }
    }
    for (let child = node.firstChild; child; child = child.nextSibling) {
      if (child.nodeType === 1) {
        this.releaseSecretsInSubtree(child as XmlElement);
      }
    }
  }

  private getStringNode(entryEl: XmlElement, key: string): XmlElement | null {
    for (const strEl of childElements(entryEl, 'String')) {
      if (getChildText(strEl, 'Key') === key) {
        return strEl;
      }
    }
    return null;
  }

  private readStringValue(entryEl: XmlElement, key: string): string {
    const strEl = this.getStringNode(entryEl, key);
    if (!strEl) return '';
    const valEl = firstChildElement(strEl, 'Value');
    if (!valEl) return '';
    if (valEl.getAttribute('Protected')?.toLowerCase() === 'true') {
      const slotId = valEl.getAttribute('ZeroVaultSlot');
      if (slotId && this.state.secrets.has(slotId)) {
        return decodeSecretBytes(this.state.secrets.get(slotId));
      }
    }
    return valEl.textContent ?? '';
  }

  private isStringProtected(entryEl: XmlElement, key: string): boolean {
    const strEl = this.getStringNode(entryEl, key);
    if (!strEl) return false;
    const valEl = firstChildElement(strEl, 'Value');
    return valEl?.getAttribute('Protected')?.toLowerCase() === 'true';
  }

  private setStringValue(entryEl: XmlElement, key: string, value: string, isProtected: boolean): void {
    let strEl = this.getStringNode(entryEl, key);
    if (!strEl) {
      strEl = this.state.doc.createElement('String');
      const keyEl = this.state.doc.createElement('Key');
      keyEl.textContent = key;
      const valEl = this.state.doc.createElement('Value');
      strEl.appendChild(keyEl);
      strEl.appendChild(valEl);
      entryEl.appendChild(strEl);
    }
    const valEl = getOrCreateChild(this.state.doc, strEl, 'Value');
    const prevSlot = valEl.getAttribute('ZeroVaultSlot');
    if (prevSlot) {
      wipeBytes(this.state.secrets.get(prevSlot));
      this.state.secrets.delete(prevSlot);
      valEl.removeAttribute('ZeroVaultSlot');
    }
    if (isProtected) {
      valEl.setAttribute('Protected', 'True');
      const slotId = `zv_sec_${this.state.secretCounter++}`;
      this.state.secrets.set(slotId, encodeUtf8(value));
      valEl.setAttribute('ZeroVaultSlot', slotId);
      valEl.textContent = '';
    } else {
      valEl.removeAttribute('Protected');
      valEl.textContent = value;
    }
  }

  private removeStringKey(entryEl: XmlElement, key: string): void {
    const strEl = this.getStringNode(entryEl, key);
    if (!strEl) return;
    const valEl = firstChildElement(strEl, 'Value');
    const prevSlot = valEl?.getAttribute('ZeroVaultSlot');
    if (prevSlot) {
      wipeBytes(this.state.secrets.get(prevSlot));
      this.state.secrets.delete(prevSlot);
    }
    entryEl.removeChild(strEl);
  }

  private touchTimes(el: XmlElement, isNew: boolean): void {
    const now = formatKdbxTime(new Date().toISOString(), this.isKdbx4);
    const timesEl = getOrCreateChild(this.state.doc, el, 'Times');
    if (isNew) {
      setChildText(this.state.doc, timesEl, 'CreationTime', now);
      setChildText(this.state.doc, timesEl, 'UsageCount', '0');
    }
    setChildText(this.state.doc, timesEl, 'LastModificationTime', now);
    setChildText(this.state.doc, timesEl, 'LastAccessTime', now);
    if (!firstChildElement(timesEl, 'Expires')) {
      setChildText(this.state.doc, timesEl, 'Expires', 'False');
    }
    if (!firstChildElement(timesEl, 'ExpiryTime')) {
      setChildText(this.state.doc, timesEl, 'ExpiryTime', now);
    }
  }

  private findGroupElement(groupId: string, node: XmlElement = this.rootGroupElement): XmlElement | null {
    if (getChildText(node, 'UUID').trim() === groupId) {
      return node;
    }
    for (const child of childElements(node, 'Group')) {
      const found = this.findGroupElement(groupId, child);
      if (found) return found;
    }
    return null;
  }

  private findEntryWithContext(
    entryId: string,
  ): { entryEl: XmlElement; groupEl: XmlElement; groupId: string; groupPath: string; recycled: boolean } | null {
    const recycleId = this.recycleBinId;
    const walk = (
      groupEl: XmlElement,
      parentPath: string,
      inRecycle: boolean,
    ): { entryEl: XmlElement; groupEl: XmlElement; groupId: string; groupPath: string; recycled: boolean } | null => {
      const gid = getChildText(groupEl, 'UUID').trim();
      const gname = getChildText(groupEl, 'Name').trim() || '根目录';
      const path = parentPath ? `${parentPath} / ${gname}` : gname;
      const recycled = inRecycle || (recycleId !== null && gid === recycleId);
      for (const entryEl of childElements(groupEl, 'Entry')) {
        if (getChildText(entryEl, 'UUID').trim() === entryId) {
          return { entryEl, groupEl, groupId: gid, groupPath: path, recycled };
        }
      }
      for (const sub of childElements(groupEl, 'Group')) {
        const hit = walk(sub, path, recycled);
        if (hit) return hit;
      }
      return null;
    };
    return walk(this.rootGroupElement, '', false);
  }

  private parseTags(entryEl: XmlElement): string[] {
    const raw = getChildText(entryEl, 'Tags').trim();
    if (!raw) return [];
    return raw
      .split(/[;,]+/)
      .map((s) => s.trim())
      .filter((s) => s.length > 0);
  }

  private readValueElementText(valEl: XmlElement | null): string {
    if (!valEl) return '';
    if (valEl.getAttribute('Protected')?.toLowerCase() === 'true') {
      const slotId = valEl.getAttribute('ZeroVaultSlot');
      if (slotId && this.state.secrets.has(slotId)) {
        return decodeSecretBytes(this.state.secrets.get(slotId));
      }
    }
    return valEl.textContent ?? '';
  }

  private hasNonEmptyValue(valEl: XmlElement | null): boolean {
    if (!valEl) return false;
    if (valEl.getAttribute('Protected')?.toLowerCase() === 'true') {
      const slotId = valEl.getAttribute('ZeroVaultSlot');
      if (slotId) {
        const bytes = this.state.secrets.get(slotId);
        return bytes !== undefined && bytes.length > 0;
      }
    }
    return (valEl.textContent ?? '').trim().length > 0;
  }

  private buildSummary(
    entryEl: XmlElement,
    groupId: string,
    groupPath: string,
    recycled: boolean,
  ): VaultEntrySummary {
    let id = '';
    let iconId = 0;
    let rawTags = '';
    let timesEl: XmlElement | null = null;
    let title = '';
    let username = '';
    let url = '';
    let hasPassword = false;
    let hasTotp = false;
    let hasAttachments = false;

    // 单遍扫描条目子节点，且绝不解码明文密码字符串到 JS 堆
    for (let node = entryEl.firstChild; node; node = node.nextSibling) {
      if (node.nodeType !== 1) continue;
      const el = node as XmlElement;
      switch (el.tagName) {
        case 'UUID':
          id = (el.textContent ?? '').trim();
          break;
        case 'IconID':
          iconId = Number.parseInt(el.textContent ?? '0', 10) || 0;
          break;
        case 'Tags':
          rawTags = (el.textContent ?? '').trim();
          break;
        case 'Times':
          timesEl = el;
          break;
        case 'Binary':
          hasAttachments = true;
          break;
        case 'String': {
          const key = getChildText(el, 'Key');
          if (!key) break;
          if (key === 'Password') {
            hasPassword = this.hasNonEmptyValue(firstChildElement(el, 'Value'));
          } else if (key === 'Title') {
            title = this.readValueElementText(firstChildElement(el, 'Value'));
          } else if (key === 'UserName') {
            username = this.readValueElementText(firstChildElement(el, 'Value'));
          } else if (key === 'URL') {
            url = this.readValueElementText(firstChildElement(el, 'Value'));
          } else if (!hasTotp && TOTP_FIELD_KEYS.has(key)) {
            hasTotp = this.hasNonEmptyValue(firstChildElement(el, 'Value'));
          }
          break;
        }
        default:
          break;
      }
    }

    const createdAt = timesEl ? parseKdbxTime(getChildText(timesEl, 'CreationTime')) : null;
    const modifiedAt = timesEl ? parseKdbxTime(getChildText(timesEl, 'LastModificationTime')) : null;
    const expires = timesEl ? getChildText(timesEl, 'Expires').trim().toLowerCase() === 'true' : false;
    const expiryTime = timesEl ? parseKdbxTime(getChildText(timesEl, 'ExpiryTime')) : null;
    const isExpired = expires && expiryTime !== null && Date.parse(expiryTime) <= Date.now();
    const tags = rawTags
      ? rawTags
          .split(/[;,]+/)
          .map((s) => s.trim())
          .filter((s) => s.length > 0)
      : [];

    return {
      id,
      groupId,
      groupPath,
      title: title || '未命名条目',
      username,
      url,
      iconId,
      tags,
      hasPassword,
      hasTotp,
      hasAttachments,
      expires,
      expiryTime,
      isExpired,
      recycled,
      createdAt,
      modifiedAt,
    };
  }

  listGroups(): readonly VaultGroup[] {
    this.assertUnlocked();
    const recycleId = this.recycleBinId;
    const groups: VaultGroup[] = [];
    const walk = (groupEl: XmlElement, parentId: string | null, parentPath: string): void => {
      const id = getChildText(groupEl, 'UUID').trim();
      const name = getChildText(groupEl, 'Name').trim() || '根目录';
      const notes = getChildText(groupEl, 'Notes');
      const iconId = Number.parseInt(getChildText(groupEl, 'IconID') || '48', 10) || 48;
      const path = parentPath ? `${parentPath} / ${name}` : name;
      const entryCount = childElements(groupEl, 'Entry').length;
      groups.push({
        id,
        name,
        notes,
        iconId,
        parentId,
        path,
        isRecycleBin: recycleId !== null && id === recycleId,
        entryCount,
      });
      for (const sub of childElements(groupEl, 'Group')) {
        walk(sub, id, path);
      }
    };
    walk(this.rootGroupElement, null, '');
    return groups;
  }

  listEntries(options: { includeRecycled?: boolean } = {}): readonly VaultEntrySummary[] {
    this.assertUnlocked();
    const includeRecycled = options.includeRecycled ?? true;
    const recycleId = this.recycleBinId;
    const items: VaultEntrySummary[] = [];
    const walk = (groupEl: XmlElement, parentPath: string, inRecycle: boolean): void => {
      const gid = getChildText(groupEl, 'UUID').trim();
      const gname = getChildText(groupEl, 'Name').trim() || '根目录';
      const path = parentPath ? `${parentPath} / ${gname}` : gname;
      const recycled = inRecycle || (recycleId !== null && gid === recycleId);
      if (includeRecycled || !recycled) {
        for (const entryEl of childElements(groupEl, 'Entry')) {
          items.push(this.buildSummary(entryEl, gid, path, recycled));
        }
      }
      for (const sub of childElements(groupEl, 'Group')) {
        walk(sub, path, recycled);
      }
    };
    walk(this.rootGroupElement, '', false);
    return items;
  }

  private getAttachmentSizeByRef(refId: string): number {
    if (this.isKdbx4) {
      const idx = Number.parseInt(refId, 10);
      if (Number.isInteger(idx) && idx >= 0 && idx < this.state.binaries4.length) {
        return this.state.binaries4[idx].data.byteLength;
      }
      return 0;
    }
    const binariesEl = firstChildElement(this.metaElement, 'Binaries');
    if (!binariesEl) return 0;
    for (const binEl of childElements(binariesEl, 'Binary')) {
      if (binEl.getAttribute('ID') === refId) {
        const raw = fromBase64(binEl.textContent ?? '');
        if (binEl.getAttribute('Compressed')?.toLowerCase() === 'true') {
          try {
            return this.crypto.gzipDecompress(raw, KDBX_LIMITS.maxFileBytes).byteLength;
          } catch {
            return raw.byteLength;
          }
        }
        return raw.byteLength;
      }
    }
    return 0;
  }

  getEntry(id: string): VaultEntry {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(id);
    if (!ctx) {
      throw new VaultError('NOT_FOUND', `未找到条目：${id}`);
    }
    const summary = this.buildSummary(ctx.entryEl, ctx.groupId, ctx.groupPath, ctx.recycled);
    const customFields: VaultCustomField[] = [];
    for (const strEl of childElements(ctx.entryEl, 'String')) {
      const key = getChildText(strEl, 'Key');
      if (!key || STANDARD_KEYS.has(key)) continue;
      const isProtected = this.isStringProtected(ctx.entryEl, key);
      customFields.push(
        isProtected
          ? { key, protected: true }
          : { key, protected: false, value: this.readStringValue(ctx.entryEl, key) },
      );
    }

    const attachments: VaultAttachmentMeta[] = [];
    for (const binEl of childElements(ctx.entryEl, 'Binary')) {
      const name = getChildText(binEl, 'Key') || '未命名附件';
      const valEl = firstChildElement(binEl, 'Value');
      const refId = valEl?.getAttribute('Ref') ?? '';
      if (refId) {
        attachments.push({ id: refId, name, size: this.getAttachmentSizeByRef(refId) });
      }
    }

    const history: VaultHistorySnapshot[] = [];
    const historyEl = firstChildElement(ctx.entryEl, 'History');
    if (historyEl) {
      childElements(historyEl, 'Entry').forEach((histEl, index) => {
        const timesEl = firstChildElement(histEl, 'Times');
        history.push({
          index,
          title: this.readStringValue(histEl, 'Title'),
          username: this.readStringValue(histEl, 'UserName'),
          url: this.readStringValue(histEl, 'URL'),
          modifiedAt: timesEl ? parseKdbxTime(getChildText(timesEl, 'LastModificationTime')) : null,
        });
      });
    }

    return {
      ...summary,
      notes: this.readStringValue(ctx.entryEl, 'Notes'),
      customFields,
      attachments,
      history,
    };
  }

  /**
   * 解析 KeePass 标准字段引用 `{REF:<WantedField>@<SearchIn>:<Text>}`（防循环引用最大深度 4）。
   */
  private resolveFieldReferences(raw: string, depth = 0): string {
    if (depth >= 4 || !raw.includes('{REF:')) return raw;
    const fieldCodeMap: Record<string, string> = {
      T: 'Title',
      U: 'UserName',
      P: 'Password',
      A: 'URL',
      N: 'Notes',
    };

    const findEntryByCriteria = (searchIn: string, text: string): XmlElement | null => {
      const needle = text.trim();
      if (!needle) return null;
      const needleLower = needle.toLowerCase();
      let hit: XmlElement | null = null;
      const walk = (groupEl: XmlElement): void => {
        if (hit) return;
        for (const entryEl of childElements(groupEl, 'Entry')) {
          if (searchIn === 'I') {
            const uuidB64 = getChildText(entryEl, 'UUID').trim();
            let uuidHex = '';
            try {
              const rawBytes = fromBase64(uuidB64);
              uuidHex = Array.from(rawBytes)
                .map((b) => b.toString(16).padStart(2, '0'))
                .join('');
            } catch {
              uuidHex = '';
            }
            if (uuidHex.toLowerCase() === needleLower || uuidB64.toLowerCase() === needleLower) {
              hit = entryEl;
              return;
            }
          } else if (searchIn === 'O') {
            for (const strEl of childElements(entryEl, 'String')) {
              const k = getChildText(strEl, 'Key');
              if (k && !STANDARD_KEYS.has(k) && this.readStringValue(entryEl, k).toLowerCase() === needleLower) {
                hit = entryEl;
                return;
              }
            }
          } else {
            const targetKey = fieldCodeMap[searchIn];
            if (targetKey && this.readStringValue(entryEl, targetKey).toLowerCase() === needleLower) {
              hit = entryEl;
              return;
            }
          }
        }
        for (const sub of childElements(groupEl, 'Group')) {
          walk(sub);
          if (hit) return;
        }
      };
      walk(this.rootGroupElement);
      return hit;
    };

    return raw.replace(/\{REF:([TUPAN])@([ITUPANO]):([^}]+)\}/gi, (full, wantedRaw: string, searchRaw: string, text: string) => {
      const wantedKey = fieldCodeMap[wantedRaw.toUpperCase()];
      if (!wantedKey) return full;
      const targetEl = findEntryByCriteria(searchRaw.toUpperCase(), text);
      if (!targetEl) return full;
      const resolved = this.readStringValue(targetEl, wantedKey);
      return this.resolveFieldReferences(resolved, depth + 1);
    });
  }

  readField(id: string, key: string): string {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(id);
    if (!ctx) {
      throw new VaultError('NOT_FOUND', `未找到条目：${id}`);
    }
    const raw = this.readStringValue(ctx.entryEl, key);
    return this.resolveFieldReferences(raw);
  }

  readHistoryEntry(entryId: string, historyIndex: number): VaultHistoryDetail {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(entryId);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${entryId}`);
    const historyEl = firstChildElement(ctx.entryEl, 'History');
    const snapshots = historyEl ? childElements(historyEl, 'Entry') : [];
    if (historyIndex < 0 || historyIndex >= snapshots.length) {
      throw new VaultError('NOT_FOUND', `未找到历史版本 #${historyIndex + 1}`);
    }
    const histEl = snapshots[historyIndex];
    const timesEl = firstChildElement(histEl, 'Times');
    const customFields: Array<{ key: string; value: string; protected: boolean }> = [];
    for (const strEl of childElements(histEl, 'String')) {
      const k = getChildText(strEl, 'Key');
      if (!k || STANDARD_KEYS.has(k)) continue;
      customFields.push({
        key: k,
        value: this.readStringValue(histEl, k),
        protected: this.isStringProtected(histEl, k),
      });
    }
    return {
      index: historyIndex,
      title: this.readStringValue(histEl, 'Title'),
      username: this.readStringValue(histEl, 'UserName'),
      password: this.readStringValue(histEl, 'Password'),
      url: this.readStringValue(histEl, 'URL'),
      notes: this.readStringValue(histEl, 'Notes'),
      customFields,
      modifiedAt: timesEl ? parseKdbxTime(getChildText(timesEl, 'LastModificationTime')) : null,
    };
  }

  deleteHistorySnapshot(entryId: string, historyIndex: number): void {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(entryId);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${entryId}`);
    const historyEl = firstChildElement(ctx.entryEl, 'History');
    const snapshots = historyEl ? childElements(historyEl, 'Entry') : [];
    if (historyIndex < 0 || historyIndex >= snapshots.length) {
      throw new VaultError('NOT_FOUND', `未找到历史版本 #${historyIndex + 1}`);
    }
    const target = snapshots[historyIndex]!;
    this.releaseSecretsInSubtree(target);
    historyEl!.removeChild(target);
    this.state.dirty = true;
  }

  clearHistory(entryId?: string): number {
    this.assertUnlocked();
    let cleared = 0;
    const clearOne = (el: XmlElement) => {
      const historyEl = firstChildElement(el, 'History');
      if (!historyEl) return;
      for (const snap of childElements(historyEl, 'Entry')) {
        this.releaseSecretsInSubtree(snap);
        historyEl.removeChild(snap);
        cleared += 1;
      }
    };
    if (entryId) {
      const ctx = this.findEntryWithContext(entryId);
      if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${entryId}`);
      clearOne(ctx.entryEl);
    } else {
      const walk = (g: XmlElement) => {
        for (const e of childElements(g, 'Entry')) clearOne(e);
        for (const c of childElements(g, 'Group')) walk(c);
      };
      walk(this.rootGroupElement);
    }
    if (cleared > 0) this.state.dirty = true;
    return cleared;
  }

  cloneEntry(entryId: string): VaultEntrySummary {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(entryId);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到待克隆条目：${entryId}`);
    const targetGroup = this.findGroupElement(ctx.groupId) ?? this.rootGroupElement;
    const newId = generateUuidBase64((len) => this.crypto.randomBytes(len));
    const newEntryEl = this.state.doc.createElement('Entry');
    setChildText(this.state.doc, newEntryEl, 'UUID', newId);
    setChildText(this.state.doc, newEntryEl, 'IconID', getChildText(ctx.entryEl, 'IconID') || '0');
    setChildText(this.state.doc, newEntryEl, 'Tags', getChildText(ctx.entryEl, 'Tags'));
    for (const strEl of childElements(ctx.entryEl, 'String')) {
      const k = getChildText(strEl, 'Key');
      if (!k) continue;
      const v = this.readStringValue(ctx.entryEl, k);
      const isProt = this.isStringProtected(ctx.entryEl, k);
      const nextVal = k === 'Title' ? `${v || '未命名条目'} (副本)` : v;
      this.setStringValue(newEntryEl, k, nextVal, isProt);
    }
    this.touchTimes(newEntryEl, true);
    targetGroup.appendChild(newEntryEl);
    this.state.dirty = true;
    const createdCtx = this.findEntryWithContext(newId)!;
    return this.buildSummary(createdCtx.entryEl, createdCtx.groupId, createdCtx.groupPath, createdCtx.recycled);
  }

  restoreHistorySnapshot(entryId: string, historyIndex: number): VaultEntrySummary {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(entryId);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${entryId}`);
    const historyEl = firstChildElement(ctx.entryEl, 'History');
    const snapshots = historyEl ? childElements(historyEl, 'Entry') : [];
    if (historyIndex < 0 || historyIndex >= snapshots.length) {
      throw new VaultError('NOT_FOUND', `未找到历史版本 #${historyIndex + 1}`);
    }
    const targetSnap = snapshots[historyIndex];
    // 先将当前条目归档进历史，再恢复选中历史快照的全部 String/Tags 字段，确保无损可逆
    this.appendHistorySnapshot(ctx.entryEl);

    const existingKeys = childElements(ctx.entryEl, 'String').map((s) => getChildText(s, 'Key')).filter(Boolean);
    for (const k of existingKeys) {
      this.removeStringKey(ctx.entryEl, k);
    }
    for (const strEl of childElements(targetSnap, 'String')) {
      const k = getChildText(strEl, 'Key');
      if (!k) continue;
      const isProt = this.isStringProtected(targetSnap, k);
      this.setStringValue(ctx.entryEl, k, this.readStringValue(targetSnap, k), isProt);
    }
    setChildText(this.state.doc, ctx.entryEl, 'Tags', getChildText(targetSnap, 'Tags'));
    this.touchTimes(ctx.entryEl, false);
    this.state.dirty = true;
    const updated = this.findEntryWithContext(entryId)!;
    return this.buildSummary(updated.entryEl, updated.groupId, updated.groupPath, updated.recycled);
  }

  readTotpConfig(id: string): TotpConfig | null {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(id);
    if (!ctx) return null;
    return extractTotpFromFields((key) => {
      const val = this.readStringValue(ctx.entryEl, key);
      return val.length > 0 ? val : undefined;
    });
  }

  readAttachment(entryId: string, attachmentId: string): Uint8Array {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(entryId);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${entryId}`);
    const existsOnEntry = childElements(ctx.entryEl, 'Binary').some(
      (b) => firstChildElement(b, 'Value')?.getAttribute('Ref') === attachmentId,
    );
    if (!existsOnEntry) throw new VaultError('NOT_FOUND', `条目不含附件引用：${attachmentId}`);

    if (this.isKdbx4) {
      const idx = Number.parseInt(attachmentId, 10);
      if (!Number.isInteger(idx) || idx < 0 || idx >= this.state.binaries4.length) {
        throw new VaultError('NOT_FOUND', `附件数据不存在：${attachmentId}`);
      }
      return this.state.binaries4[idx].data.slice();
    }

    const binariesEl = firstChildElement(this.metaElement, 'Binaries');
    if (binariesEl) {
      for (const binEl of childElements(binariesEl, 'Binary')) {
        if (binEl.getAttribute('ID') === attachmentId) {
          const raw = fromBase64(binEl.textContent ?? '');
          if (binEl.getAttribute('Compressed')?.toLowerCase() === 'true') {
            return this.crypto.gzipDecompress(raw, KDBX_LIMITS.maxFileBytes);
          }
          return raw;
        }
      }
    }
    throw new VaultError('NOT_FOUND', `附件数据不存在：${attachmentId}`);
  }

  upsertGroup(input: VaultGroupInput): VaultGroup {
    this.assertUnlocked();
    const name = input.name.trim();
    if (!name) throw new VaultError('INVALID_EDIT', '分组名称不能为空。');

    if (input.id) {
      const existing = this.findGroupElement(input.id);
      if (!existing) throw new VaultError('NOT_FOUND', `未找到分组：${input.id}`);
      setChildText(this.state.doc, existing, 'Name', name);
      if (input.notes !== undefined) setChildText(this.state.doc, existing, 'Notes', input.notes);
      if (input.iconId !== undefined) setChildText(this.state.doc, existing, 'IconID', String(input.iconId));
      this.touchTimes(existing, false);
      this.state.dirty = true;
      return this.listGroups().find((g) => g.id === input.id)!;
    }

    const parent = input.parentId ? this.findGroupElement(input.parentId) : this.rootGroupElement;
    if (!parent) throw new VaultError('NOT_FOUND', `未找到父分组：${input.parentId}`);

    const newId = generateUuidBase64((len) => this.crypto.randomBytes(len));
    const groupEl = this.state.doc.createElement('Group');
    setChildText(this.state.doc, groupEl, 'UUID', newId);
    setChildText(this.state.doc, groupEl, 'Name', name);
    setChildText(this.state.doc, groupEl, 'Notes', input.notes ?? '');
    setChildText(this.state.doc, groupEl, 'IconID', String(input.iconId ?? 48));
    this.touchTimes(groupEl, true);
    parent.appendChild(groupEl);
    this.state.dirty = true;
    return this.listGroups().find((g) => g.id === newId)!;
  }

  private ensureRecycleBinGroup(): XmlElement {
    const existingId = this.recycleBinId;
    if (existingId) {
      const el = this.findGroupElement(existingId);
      if (el) return el;
    }
    const newId = generateUuidBase64((len) => this.crypto.randomBytes(len));
    const binEl = this.state.doc.createElement('Group');
    setChildText(this.state.doc, binEl, 'UUID', newId);
    setChildText(this.state.doc, binEl, 'Name', '回收站');
    setChildText(this.state.doc, binEl, 'IconID', '43');
    this.touchTimes(binEl, true);
    this.rootGroupElement.appendChild(binEl);
    setChildText(this.state.doc, this.metaElement, 'RecycleBinEnabled', 'True');
    setChildText(this.state.doc, this.metaElement, 'RecycleBinUUID', newId);
    return binEl;
  }

  private get deletedObjectsElement(): XmlElement {
    const rootEl = firstChildElement(this.state.doc.documentElement!, 'Root');
    if (!rootEl) {
      throw new VaultError('INVALID_FILE', 'KDBX XML 缺少 Root 节点。');
    }
    return getOrCreateChild(this.state.doc, rootEl, 'DeletedObjects');
  }

  private recordDeletedObject(uuid: string, deletionIso = new Date().toISOString()): void {
    const cleanId = uuid.trim();
    if (!cleanId) return;
    const container = this.deletedObjectsElement;
    for (const node of childElements(container, 'DeletedObject')) {
      if (getChildText(node, 'UUID').trim() === cleanId) {
        setChildText(this.state.doc, node, 'DeletionTime', formatKdbxTime(deletionIso, this.isKdbx4));
        return;
      }
    }
    const delEl = this.state.doc.createElement('DeletedObject');
    setChildText(this.state.doc, delEl, 'UUID', cleanId);
    setChildText(this.state.doc, delEl, 'DeletionTime', formatKdbxTime(deletionIso, this.isKdbx4));
    container.appendChild(delEl);
  }

  private removeDeletedObject(uuid: string): void {
    const cleanId = uuid.trim();
    if (!cleanId) return;
    const rootEl = firstChildElement(this.state.doc.documentElement!, 'Root');
    const container = rootEl ? firstChildElement(rootEl, 'DeletedObjects') : null;
    if (!container) return;
    for (const node of childElements(container, 'DeletedObject')) {
      if (getChildText(node, 'UUID').trim() === cleanId) {
        container.removeChild(node);
      }
    }
  }

  private collectSubtreeUuids(el: XmlElement): string[] {
    const ids: string[] = [];
    const selfId = getChildText(el, 'UUID').trim();
    if (selfId) ids.push(selfId);
    for (const e of childElements(el, 'Entry')) {
      const eid = getChildText(e, 'UUID').trim();
      if (eid) ids.push(eid);
    }
    for (const g of childElements(el, 'Group')) {
      ids.push(...this.collectSubtreeUuids(g));
    }
    return ids;
  }

  listDeletedObjects(): readonly VaultDeletedObject[] {
    this.assertUnlocked();
    const rootEl = firstChildElement(this.state.doc.documentElement!, 'Root');
    const container = rootEl ? firstChildElement(rootEl, 'DeletedObjects') : null;
    if (!container) return [];
    const list: VaultDeletedObject[] = [];
    for (const node of childElements(container, 'DeletedObject')) {
      const uuid = getChildText(node, 'UUID').trim();
      if (!uuid) continue;
      const iso = parseKdbxTime(getChildText(node, 'DeletionTime')) ?? new Date(0).toISOString();
      list.push({ uuid, deletionTime: iso });
    }
    return list;
  }

  deleteGroup(groupId: string, options: { permanent?: boolean } = {}): void {
    this.assertUnlocked();
    const rootId = getChildText(this.rootGroupElement, 'UUID').trim();
    if (groupId === rootId) {
      throw new VaultError('INVALID_EDIT', '不能删除根分组。');
    }
    const target = this.findGroupElement(groupId);
    if (!target || !target.parentNode) {
      throw new VaultError('NOT_FOUND', `未找到分组：${groupId}`);
    }
    if (options.permanent || groupId === this.recycleBinId) {
      const nowIso = new Date().toISOString();
      for (const uid of this.collectSubtreeUuids(target)) {
        this.recordDeletedObject(uid, nowIso);
      }
      this.releaseSecretsInSubtree(target);
      target.parentNode.removeChild(target);
    } else {
      const bin = this.ensureRecycleBinGroup();
      if (bin !== target) {
        bin.appendChild(target);
      }
    }
    this.state.dirty = true;
  }

  emptyRecycleBin(): number {
    this.assertUnlocked();
    const binId = this.recycleBinId;
    if (!binId) return 0;
    const binEl = this.findGroupElement(binId);
    if (!binEl) return 0;
    let removed = 0;
    const nowIso = new Date().toISOString();
    for (const entryEl of childElements(binEl, 'Entry')) {
      const eid = getChildText(entryEl, 'UUID').trim();
      if (eid) this.recordDeletedObject(eid, nowIso);
      this.releaseSecretsInSubtree(entryEl);
      binEl.removeChild(entryEl);
      removed += 1;
    }
    for (const subGroup of childElements(binEl, 'Group')) {
      const countInGroup = (g: XmlElement): number =>
        childElements(g, 'Entry').length +
        childElements(g, 'Group').reduce((acc, c) => acc + countInGroup(c), 0);
      removed += countInGroup(subGroup);
      for (const uid of this.collectSubtreeUuids(subGroup)) {
        this.recordDeletedObject(uid, nowIso);
      }
      this.releaseSecretsInSubtree(subGroup);
      binEl.removeChild(subGroup);
    }
    if (removed > 0) {
      this.state.dirty = true;
    }
    return removed;
  }

  private appendHistorySnapshot(entryEl: XmlElement): void {
    const clone = entryEl.cloneNode(true) as XmlElement;
    const nestedHistory = firstChildElement(clone, 'History');
    if (nestedHistory) clone.removeChild(nestedHistory);

    // 为克隆出来的受保护节点分配独立槽位，防止后续编辑覆盖历史密码字节
    const rebindSlots = (node: XmlElement): void => {
      if (node.tagName === 'Value' && node.getAttribute('Protected')?.toLowerCase() === 'true') {
        const oldSlot = node.getAttribute('ZeroVaultSlot');
        const copy = oldSlot && this.state.secrets.has(oldSlot)
          ? this.state.secrets.get(oldSlot)!.slice()
          : encodeUtf8(node.textContent ?? '');
        const newSlot = `zv_sec_${this.state.secretCounter++}`;
        this.state.secrets.set(newSlot, copy);
        node.setAttribute('ZeroVaultSlot', newSlot);
        node.textContent = '';
        return;
      }
      for (let c = node.firstChild; c; c = c.nextSibling) {
        if (c.nodeType === 1) rebindSlots(c as XmlElement);
      }
    };
    rebindSlots(clone);

    const historyEl = getOrCreateChild(this.state.doc, entryEl, 'History');
    historyEl.appendChild(clone);

    const maxItems = Number.parseInt(getChildText(this.metaElement, 'HistoryMaxItems') || '10', 10) || 10;
    const snapshots = childElements(historyEl, 'Entry');
    while (snapshots.length > maxItems) {
      const oldest = snapshots.shift()!;
      this.releaseSecretsInSubtree(oldest);
      historyEl.removeChild(oldest);
    }
  }

  upsertEntry(input: VaultEntryInput): VaultEntrySummary {
    this.assertUnlocked();
    let entryEl: XmlElement;
    let isNew = false;

    if (input.id) {
      const ctx = this.findEntryWithContext(input.id);
      if (!ctx) {
        throw new VaultError('NOT_FOUND', `未找到待更新条目：${input.id}`);
      }
      entryEl = ctx.entryEl;
      this.appendHistorySnapshot(entryEl);
      if (input.groupId && input.groupId !== ctx.groupId) {
        const targetGroup = this.findGroupElement(input.groupId);
        if (!targetGroup) throw new VaultError('NOT_FOUND', `未找到目标分组：${input.groupId}`);
        targetGroup.appendChild(entryEl);
      }
    } else {
      isNew = true;
      const targetGroup = input.groupId ? this.findGroupElement(input.groupId) : this.rootGroupElement;
      if (!targetGroup) throw new VaultError('NOT_FOUND', `未找到目标分组：${input.groupId}`);
      entryEl = this.state.doc.createElement('Entry');
      const newId = generateUuidBase64((len) => this.crypto.randomBytes(len));
      setChildText(this.state.doc, entryEl, 'UUID', newId);
      setChildText(this.state.doc, entryEl, 'IconID', String(input.iconId ?? 0));
      targetGroup.appendChild(entryEl);
    }

    this.setStringValue(entryEl, 'Title', input.title, false);
    this.setStringValue(entryEl, 'UserName', input.username, false);
    this.setStringValue(entryEl, 'URL', input.url, false);
    if (input.notes !== undefined || isNew) {
      this.setStringValue(entryEl, 'Notes', input.notes ?? '', false);
    }
    if (input.password !== undefined || isNew) {
      this.setStringValue(entryEl, 'Password', input.password ?? '', true);
    }
    if (input.totpUri !== undefined) {
      const cleanOtp = input.totpUri.trim();
      if (cleanOtp.length === 0) {
        this.removeStringKey(entryEl, 'otp');
      } else {
        this.setStringValue(entryEl, 'otp', cleanOtp, true);
      }
    }
    if (input.iconId !== undefined) {
      setChildText(this.state.doc, entryEl, 'IconID', String(input.iconId));
    }
    if (input.tags !== undefined) {
      setChildText(this.state.doc, entryEl, 'Tags', input.tags.map((t) => t.trim()).filter(Boolean).join(';'));
    }
    if (input.customFields) {
      for (const patch of input.customFields) {
        const key = patch.key.trim();
        if (!key || STANDARD_KEYS.has(key)) continue;
        if (patch.value === null) {
          this.removeStringKey(entryEl, key);
        } else {
          this.setStringValue(entryEl, key, patch.value, patch.protected ?? false);
        }
      }
    }

    this.touchTimes(entryEl, isNew);
    if (input.expires !== undefined || input.expiryTime !== undefined) {
      const timesEl = getOrCreateChild(this.state.doc, entryEl, 'Times');
      if (input.expires !== undefined) {
        setChildText(this.state.doc, timesEl, 'Expires', input.expires ? 'True' : 'False');
      }
      if (input.expiryTime) {
        setChildText(this.state.doc, timesEl, 'ExpiryTime', formatKdbxTime(input.expiryTime, this.isKdbx4));
      }
    }

    this.state.dirty = true;
    const entryId = getChildText(entryEl, 'UUID').trim();
    const updatedCtx = this.findEntryWithContext(entryId)!;
    return this.buildSummary(updatedCtx.entryEl, updatedCtx.groupId, updatedCtx.groupPath, updatedCtx.recycled);
  }

  deleteEntry(id: string, options: { permanent?: boolean } = {}): void {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(id);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${id}`);
    const recycleEnabled = getChildText(this.metaElement, 'RecycleBinEnabled').trim().toLowerCase() !== 'false';
    if (options.permanent || ctx.recycled || !recycleEnabled) {
      this.recordDeletedObject(id);
      this.releaseSecretsInSubtree(ctx.entryEl);
      ctx.entryEl.parentNode?.removeChild(ctx.entryEl);
    } else {
      const bin = this.ensureRecycleBinGroup();
      bin.appendChild(ctx.entryEl);
      this.touchTimes(ctx.entryEl, false);
    }
    this.state.dirty = true;
  }

  restoreEntry(id: string, targetGroupId?: string): VaultEntrySummary {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(id);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${id}`);
    const targetGroup = targetGroupId ? this.findGroupElement(targetGroupId) : this.rootGroupElement;
    if (!targetGroup) throw new VaultError('NOT_FOUND', `未找到目标分组：${targetGroupId}`);
    targetGroup.appendChild(ctx.entryEl);
    this.touchTimes(ctx.entryEl, false);
    this.state.dirty = true;
    const updated = this.findEntryWithContext(id)!;
    return this.buildSummary(updated.entryEl, updated.groupId, updated.groupPath, updated.recycled);
  }

  addAttachment(entryId: string, name: string, data: Uint8Array): VaultAttachmentMeta {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(entryId);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${entryId}`);
    let refId: string;
    if (this.isKdbx4) {
      refId = String(this.state.binaries4.length);
      this.state.binaries4.push({ flags: 0x01, data: data.slice() });
    } else {
      const binariesEl = getOrCreateChild(this.state.doc, this.metaElement, 'Binaries');
      const existingIds = childElements(binariesEl, 'Binary').map((b) => Number.parseInt(b.getAttribute('ID') || '-1', 10));
      const nextId = existingIds.length > 0 ? Math.max(...existingIds) + 1 : 0;
      refId = String(nextId);
      const binMetaEl = this.state.doc.createElement('Binary');
      binMetaEl.setAttribute('ID', refId);
      binMetaEl.setAttribute('Compressed', 'True');
      binMetaEl.textContent = toBase64(this.crypto.gzipCompress(data));
      binariesEl.appendChild(binMetaEl);
    }

    const binEl = this.state.doc.createElement('Binary');
    const keyEl = this.state.doc.createElement('Key');
    keyEl.textContent = name;
    const valEl = this.state.doc.createElement('Value');
    valEl.setAttribute('Ref', refId);
    binEl.appendChild(keyEl);
    binEl.appendChild(valEl);
    ctx.entryEl.appendChild(binEl);
    this.touchTimes(ctx.entryEl, false);
    this.state.dirty = true;

    return { id: refId, name, size: data.byteLength };
  }

  private collectReferencedBinaryIds(): Set<string> {
    const refs = new Set<string>();
    const walk = (el: XmlElement): void => {
      if (el.tagName === 'Binary') {
        const refId = firstChildElement(el, 'Value')?.getAttribute('Ref');
        if (refId) refs.add(refId);
      }
      for (let child = el.firstChild; child; child = child.nextSibling) {
        if (child.nodeType === 1) walk(child as XmlElement);
      }
    };
    walk(this.rootGroupElement);
    return refs;
  }

  private remapBinaryRefs4(removedIndex: number): void {
    const walk = (el: XmlElement): void => {
      if (el.tagName === 'Binary') {
        const valEl = firstChildElement(el, 'Value');
        const refStr = valEl?.getAttribute('Ref');
        if (valEl && refStr) {
          const idx = Number.parseInt(refStr, 10);
          if (Number.isInteger(idx) && idx > removedIndex) {
            valEl.setAttribute('Ref', String(idx - 1));
          }
        }
      }
      for (let child = el.firstChild; child; child = child.nextSibling) {
        if (child.nodeType === 1) walk(child as XmlElement);
      }
    };
    walk(this.rootGroupElement);
  }

  removeAttachment(entryId: string, attachmentId: string): void {
    this.assertUnlocked();
    const ctx = this.findEntryWithContext(entryId);
    if (!ctx) throw new VaultError('NOT_FOUND', `未找到条目：${entryId}`);
    for (const binEl of childElements(ctx.entryEl, 'Binary')) {
      if (firstChildElement(binEl, 'Value')?.getAttribute('Ref') === attachmentId) {
        ctx.entryEl.removeChild(binEl);
        // 若全库（含历史快照）已无任何条目引用该附件，则回收底层附件字节，防止敏感附件永久残留
        const remainingRefs = this.collectReferencedBinaryIds();
        if (!remainingRefs.has(attachmentId)) {
          if (this.isKdbx4) {
            const idx = Number.parseInt(attachmentId, 10);
            if (Number.isInteger(idx) && idx >= 0 && idx < this.state.binaries4.length) {
              wipeBytes(this.state.binaries4[idx].data);
              this.state.binaries4.splice(idx, 1);
              this.remapBinaryRefs4(idx);
            }
          } else {
            const binariesEl = firstChildElement(this.metaElement, 'Binaries');
            if (binariesEl) {
              for (const metaBin of childElements(binariesEl, 'Binary')) {
                if (metaBin.getAttribute('ID') === attachmentId) {
                  binariesEl.removeChild(metaBin);
                  break;
                }
              }
            }
          }
        }
        this.touchTimes(ctx.entryEl, false);
        this.state.dirty = true;
        return;
      }
    }
    throw new VaultError('NOT_FOUND', `未找到附件引用：${attachmentId}`);
  }

  updateMetadata(patch: { name?: string; description?: string }): void {
    this.assertUnlocked();
    if (patch.name !== undefined) {
      setChildText(this.state.doc, this.metaElement, 'DatabaseName', patch.name.trim());
    }
    if (patch.description !== undefined) {
      setChildText(this.state.doc, this.metaElement, 'DatabaseDescription', patch.description);
    }
    this.state.dirty = true;
  }

  getCryptoSettings(): VaultCryptoSettings {
    this.assertUnlocked();
    return {
      version: this.state.version,
      cipher: this.state.cipher,
      kdf: this.state.kdf.type,
      kdfIterations: this.state.kdf.iterations !== undefined ? Number(this.state.kdf.iterations) : undefined,
      kdfMemoryKiB:
        this.state.kdf.memoryBytes !== undefined
          ? Math.max(8, Number(this.state.kdf.memoryBytes / 1024n))
          : undefined,
      kdfParallelism: this.state.kdf.parallelism,
      aesRounds: this.state.kdf.rounds !== undefined ? Number(this.state.kdf.rounds) : undefined,
    };
  }

  private upgradeKdbx31To41(): void {
    if (this.state.version !== '3.1') return;
    // 1. 迁移 KDBX 3.1 Meta/Binaries 附件至 KDBX 4.x 内层头 binaries4，并重映射 Entry Ref
    const binariesEl = firstChildElement(this.metaElement, 'Binaries');
    if (binariesEl) {
      const refRemap = new Map<string, string>();
      for (const binEl of childElements(binariesEl, 'Binary')) {
        const oldId = binEl.getAttribute('ID') ?? '';
        const raw = fromBase64(binEl.textContent ?? '');
        const plain =
          binEl.getAttribute('Compressed')?.toLowerCase() === 'true'
            ? this.crypto.gzipDecompress(raw, KDBX_LIMITS.maxFileBytes)
            : raw;
        const newIdx = String(this.state.binaries4.length);
        this.state.binaries4.push({ flags: 0x01, data: plain });
        if (oldId) refRemap.set(oldId, newIdx);
      }
      const remapRefs = (el: XmlElement) => {
        for (const e of childElements(el, 'Entry')) {
          for (const b of childElements(e, 'Binary')) {
            const valEl = firstChildElement(b, 'Value');
            const ref = valEl?.getAttribute('Ref');
            if (valEl && ref && refRemap.has(ref)) {
              valEl.setAttribute('Ref', refRemap.get(ref)!);
            }
          }
        }
        for (const g of childElements(el, 'Group')) remapRefs(g);
      };
      remapRefs(this.rootGroupElement);
      this.metaElement.removeChild(binariesEl);
    }
    // 2. 移除 KDBX 3.1 专属 HeaderHash，升级版本号与内层流加密，重写所有时间节点为 KDBX 4.x Base64 Int64 格式
    const headerHashEl = firstChildElement(this.metaElement, 'HeaderHash');
    if (headerHashEl) this.metaElement.removeChild(headerHashEl);
    this.state.version = '4.1';
    this.state.innerStreamCipher = 'chacha20';

    const convertTimes = (node: XmlElement) => {
      for (let c = node.firstChild; c; c = c.nextSibling) {
        if (c.nodeType !== 1) continue;
        const el = c as XmlElement;
        if (el.tagName.endsWith('Time') || el.tagName === 'DeletionTime') {
          const iso = parseKdbxTime(el.textContent ?? '');
          if (iso) el.textContent = formatKdbxTime(iso, true);
        } else {
          convertTimes(el);
        }
      }
    };
    convertTimes(this.state.doc.documentElement!);
  }

  updateCryptoSettings(patch: VaultCryptoSettingsPatch): void {
    this.assertUnlocked();
    if (patch.targetVersion === '4.1' && this.state.version === '3.1') {
      this.upgradeKdbx31To41();
    }
    if (patch.cipher) {
      if (this.state.version === '3.1' && patch.cipher === 'chacha20') {
        throw new VaultError('INVALID_EDIT', 'KDBX 3.1 不支持 ChaCha20 加密算法，请先升级至 KDBX 4.1。');
      }
      this.state.cipher = patch.cipher;
    }
    const nextKdfType = patch.kdf ?? (patch.targetVersion === '4.1' && this.state.kdf.type === 'aes-kdf' ? 'argon2id' : this.state.kdf.type);
    if (this.state.version === '3.1' && nextKdfType !== 'aes-kdf') {
      throw new VaultError('INVALID_EDIT', 'KDBX 3.1 仅支持 AES-KDF，请先升级至 KDBX 4.1。');
    }
    if (nextKdfType === 'aes-kdf') {
      const rounds = Math.max(1000, Math.min(10_000_000, Math.floor(patch.aesRounds ?? Number(this.state.kdf.rounds ?? 60000n))));
      this.state.kdf = {
        type: 'aes-kdf',
        salt: this.state.kdf.salt,
        rounds: BigInt(rounds),
      };
    } else {
      const iterations = Math.max(1, Math.min(100, Math.floor(patch.kdfIterations ?? Number(this.state.kdf.iterations ?? 2n))));
      const memoryKiB = Math.max(
        1024,
        Math.min(
          256 * 1024,
          Math.floor(patch.kdfMemoryKiB ?? Number((this.state.kdf.memoryBytes ?? 16n * 1024n * 1024n) / 1024n)),
        ),
      );
      const parallelism = Math.max(1, Math.min(16, Math.floor(patch.kdfParallelism ?? this.state.kdf.parallelism ?? 2)));
      this.state.kdf = {
        type: nextKdfType,
        salt: this.state.kdf.salt,
        iterations: BigInt(iterations),
        memoryBytes: BigInt(memoryKiB) * 1024n,
        parallelism,
        version: this.state.kdf.version ?? 0x13,
      };
    }
    this.state.dirty = true;
  }

  private getEntryTimestampMs(entryEl: XmlElement): number {
    const timesEl = firstChildElement(entryEl, 'Times');
    const iso = timesEl ? parseKdbxTime(getChildText(timesEl, 'LastModificationTime')) : null;
    const ms = iso ? Date.parse(iso) : 0;
    return Number.isNaN(ms) ? 0 : ms;
  }

  private isEntryContentEqual(localEl: XmlElement, remote: KdbxVaultSession, remoteEl: XmlElement): boolean {
    const localMap = new Map<string, { val: string; prot: boolean }>();
    for (const s of childElements(localEl, 'String')) {
      const k = getChildText(s, 'Key');
      if (k) localMap.set(k, { val: this.readStringValue(localEl, k), prot: this.isStringProtected(localEl, k) });
    }
    const remoteMap = new Map<string, { val: string; prot: boolean }>();
    for (const s of childElements(remoteEl, 'String')) {
      const k = getChildText(s, 'Key');
      if (k) remoteMap.set(k, { val: remote.readStringValue(remoteEl, k), prot: remote.isStringProtected(remoteEl, k) });
    }
    if (localMap.size !== remoteMap.size) return false;
    for (const [k, lv] of localMap) {
      const rv = remoteMap.get(k);
      if (!rv || rv.val !== lv.val || rv.prot !== lv.prot) return false;
    }
    return getChildText(localEl, 'Tags').trim() === getChildText(remoteEl, 'Tags').trim();
  }

  private copyEntryDataInto(targetEl: XmlElement, remote: KdbxVaultSession, remoteEl: XmlElement): void {
    const oldKeys = childElements(targetEl, 'String').map((s) => getChildText(s, 'Key')).filter(Boolean);
    for (const k of oldKeys) {
      this.removeStringKey(targetEl, k);
    }
    for (const strEl of childElements(remoteEl, 'String')) {
      const k = getChildText(strEl, 'Key');
      if (!k) continue;
      this.setStringValue(targetEl, k, remote.readStringValue(remoteEl, k), remote.isStringProtected(remoteEl, k));
    }
    setChildText(this.state.doc, targetEl, 'Tags', getChildText(remoteEl, 'Tags'));
    setChildText(this.state.doc, targetEl, 'IconID', getChildText(remoteEl, 'IconID') || '0');
    const remoteTimes = firstChildElement(remoteEl, 'Times');
    if (remoteTimes) {
      const localTimes = getOrCreateChild(this.state.doc, targetEl, 'Times');
      for (const tag of ['CreationTime', 'LastModificationTime', 'LastAccessTime', 'Expires', 'ExpiryTime', 'UsageCount']) {
        const val = getChildText(remoteTimes, tag);
        if (val) {
          const parsedIso = tag.endsWith('Time') ? parseKdbxTime(val) : null;
          setChildText(this.state.doc, localTimes, tag, parsedIso ? formatKdbxTime(parsedIso, this.isKdbx4) : val);
        }
      }
    }
  }

  private appendExternalEntryAsHistory(targetEl: XmlElement, remote: KdbxVaultSession, remoteEl: XmlElement): void {
    const snap = this.state.doc.createElement('Entry');
    setChildText(this.state.doc, snap, 'UUID', getChildText(targetEl, 'UUID').trim());
    this.copyEntryDataInto(snap, remote, remoteEl);
    const historyEl = getOrCreateChild(this.state.doc, targetEl, 'History');
    historyEl.appendChild(snap);
    const maxItems = Number.parseInt(getChildText(this.metaElement, 'HistoryMaxItems') || '10', 10) || 10;
    const snapshots = childElements(historyEl, 'Entry');
    while (snapshots.length > maxItems) {
      const oldest = snapshots.shift()!;
      this.releaseSecretsInSubtree(oldest);
      historyEl.removeChild(oldest);
    }
  }

  mergeWith(other: VaultModel): VaultMergeReport {
    this.assertUnlocked();
    if (!(other instanceof KdbxVaultSession)) {
      throw new VaultError('INVALID_EDIT', '只能与有效的 KDBX 会话执行合并。');
    }
    other.assertUnlocked();

    let addedGroups = 0;
    let addedEntries = 0;
    let updatedEntries = 0;
    let deletedEntries = 0;
    let preservedHistorySnapshots = 0;

    // 0. 收集双方 <DeletedObjects> 墓碑表（按 UUID -> 删除时间毫秒），防止多端合并时已删除条目复活
    const localDeletedMap = new Map<string, number>();
    for (const d of this.listDeletedObjects()) {
      const ms = Date.parse(d.deletionTime);
      localDeletedMap.set(d.uuid, Number.isNaN(ms) ? 0 : ms);
    }
    const remoteDeletedMap = new Map<string, number>();
    for (const d of other.listDeletedObjects()) {
      const ms = Date.parse(d.deletionTime);
      remoteDeletedMap.set(d.uuid, Number.isNaN(ms) ? 0 : ms);
    }

    // 0.1 消费远端删除墓碑：若远端删除时间晚于本地条目最后修改时间，则同步移除本地对应条目
    for (const [deletedId, remoteDelMs] of remoteDeletedMap) {
      const localCtx = this.findEntryWithContext(deletedId);
      if (localCtx) {
        const localModMs = this.getEntryTimestampMs(localCtx.entryEl);
        if (remoteDelMs >= localModMs) {
          this.releaseSecretsInSubtree(localCtx.entryEl);
          localCtx.entryEl.parentNode?.removeChild(localCtx.entryEl);
          this.recordDeletedObject(deletedId, new Date(remoteDelMs).toISOString());
          localDeletedMap.set(deletedId, remoteDelMs);
          deletedEntries += 1;
        }
      } else {
        const localDelMs = localDeletedMap.get(deletedId) ?? -1;
        if (remoteDelMs > localDelMs) {
          this.recordDeletedObject(deletedId, new Date(remoteDelMs).toISOString());
          localDeletedMap.set(deletedId, remoteDelMs);
        }
      }
    }

    // 1. 合并分组树（跳过对方根分组、回收站与本地已删墓碑分组）
    const remoteGroups = other.listGroups();
    const remoteRootId = remoteGroups.find((g) => g.parentId === null)?.id ?? null;
    const localRootId = getChildText(this.rootGroupElement, 'UUID').trim();
    const groupIdMap = new Map<string, string>();
    if (remoteRootId) groupIdMap.set(remoteRootId, localRootId);

    for (const rg of remoteGroups) {
      if (rg.parentId === null) continue;
      if (rg.isRecycleBin) {
        const localBin = this.ensureRecycleBinGroup();
        groupIdMap.set(rg.id, getChildText(localBin, 'UUID').trim());
        continue;
      }
      if (localDeletedMap.has(rg.id)) {
        continue;
      }
      const existing = this.findGroupElement(rg.id);
      if (existing) {
        groupIdMap.set(rg.id, rg.id);
      } else {
        const mappedParentId = rg.parentId ? groupIdMap.get(rg.parentId) ?? localRootId : localRootId;
        const parentEl = this.findGroupElement(mappedParentId) ?? this.rootGroupElement;
        const newGroupEl = this.state.doc.createElement('Group');
        setChildText(this.state.doc, newGroupEl, 'UUID', rg.id);
        setChildText(this.state.doc, newGroupEl, 'Name', rg.name);
        setChildText(this.state.doc, newGroupEl, 'Notes', rg.notes);
        setChildText(this.state.doc, newGroupEl, 'IconID', String(rg.iconId));
        this.touchTimes(newGroupEl, true);
        parentEl.appendChild(newGroupEl);
        groupIdMap.set(rg.id, rg.id);
        addedGroups += 1;
      }
    }

    // 2. 合并条目（按 UUID 对齐，并尊重本地删除墓碑）
    for (const remoteSummary of other.listEntries({ includeRecycled: true })) {
      const remoteCtx = other.findEntryWithContext(remoteSummary.id);
      if (!remoteCtx) continue;
      const localCtx = this.findEntryWithContext(remoteSummary.id);

      if (!localCtx) {
        const localDelMs = localDeletedMap.get(remoteSummary.id);
        if (localDelMs !== undefined) {
          const remoteModMs = other.getEntryTimestampMs(remoteCtx.entryEl);
          if (localDelMs >= remoteModMs) {
            // 本地已明确永久删除且删于远端最后修改之后：不复活该条目
            continue;
          }
          // 远端修改时间更新于本地删除：移除过时墓碑并接纳更新版本
          this.removeDeletedObject(remoteSummary.id);
        }
        const targetGroupId = groupIdMap.get(remoteCtx.groupId) ?? localRootId;
        const targetGroupEl = this.findGroupElement(targetGroupId) ?? this.rootGroupElement;
        const newEntryEl = this.state.doc.createElement('Entry');
        setChildText(this.state.doc, newEntryEl, 'UUID', remoteSummary.id);
        this.copyEntryDataInto(newEntryEl, other, remoteCtx.entryEl);
        targetGroupEl.appendChild(newEntryEl);
        // 迁移附件字节
        for (const att of other.getEntry(remoteSummary.id).attachments) {
          try {
            const raw = other.readAttachment(remoteSummary.id, att.id);
            this.addAttachment(remoteSummary.id, att.name, raw);
          } catch {
            // 忽略缺失附件
          }
        }
        addedEntries += 1;
        continue;
      }

      if (this.isEntryContentEqual(localCtx.entryEl, other, remoteCtx.entryEl)) {
        continue;
      }

      const localTs = this.getEntryTimestampMs(localCtx.entryEl);
      const remoteTs = other.getEntryTimestampMs(remoteCtx.entryEl);
      if (remoteTs > localTs) {
        // 远端更新：把本地版本压入历史快照，以远端内容更新当前条目
        this.appendHistorySnapshot(localCtx.entryEl);
        this.copyEntryDataInto(localCtx.entryEl, other, remoteCtx.entryEl);
        updatedEntries += 1;
        preservedHistorySnapshots += 1;
      } else {
        // 本地较新或同时间戳冲突：保留本地为主版本，将远端内容安全归档进历史快照
        this.appendExternalEntryAsHistory(localCtx.entryEl, other, remoteCtx.entryEl);
        preservedHistorySnapshots += 1;
      }
    }

    if (addedGroups > 0 || addedEntries > 0 || updatedEntries > 0 || deletedEntries > 0 || preservedHistorySnapshots > 0) {
      this.state.dirty = true;
    }

    return { addedGroups, addedEntries, updatedEntries, deletedEntries, preservedHistorySnapshots };
  }

  changeCredentials(credentials: VaultCredentials): void {
    this.assertUnlocked();
    const nextKey = deriveCompositeKey(credentials, this.crypto);
    wipeBytes(this.state.compositeKey);
    this.state.compositeKey = nextKey;
    this.state.dirty = true;
  }

  async serialize(): Promise<Uint8Array> {
    this.assertUnlocked();
    // 每次导出都重新生成随机 MasterSeed、IV、KDF Salt 和内层流密钥，符合密码学最佳实践
    const masterSeed = this.crypto.randomBytes(32);
    const encryptionIv = this.crypto.randomBytes(defaultIvLength(this.state.cipher));
    const freshSalt = this.crypto.randomBytes(32);
    const kdf: KdbxKdfParams = { ...this.state.kdf, salt: freshSalt };

    const innerCipher: InnerStreamCipher = this.isKdbx4 ? 'chacha20' : 'salsa20';
    const innerKey = this.crypto.randomBytes(innerCipher === 'chacha20' ? 64 : 32);

    const exportDoc = this.state.doc.cloneNode(true) as XmlDocument;
    const streamProc = new ProtectedStreamProcessor(innerCipher, innerKey, this.crypto);
    let transformedKey: Uint8Array | undefined;
    let masterKey: Uint8Array | undefined;
    let hmacKeyBase: Uint8Array | undefined;

    try {
      transformedKey = await runKdf(this.state.compositeKey, kdf, this.crypto);
      // 同步刷新内存中的 KDF 派生键缓存（与本次导出的新盐绑定），便于立即可用于生物识别硬件重封
      wipeBytes(this.state.biometricKdfCache?.key);
      this.state.biometricKdfCache = {
        kdfFingerprint: computeKdfFingerprint(kdf, this.crypto),
        key: transformedKey.slice(),
      };
      const masterInput = concatBytes(masterSeed, transformedKey);
      masterKey = this.crypto.sha256(masterInput);
      wipeBytes(masterInput);

      if (this.isKdbx4) {
        const hmacSeed = concatBytes(masterSeed, transformedKey, new Uint8Array([0x01]));
        hmacKeyBase = this.crypto.sha512(hmacSeed);
        wipeBytes(hmacSeed);

        const outerHeader = serializeOuterHeader({
          version: this.state.version,
          cipher: this.state.cipher,
          compression: this.state.compression,
          masterSeed,
          encryptionIv,
          kdf,
          comment: this.state.comment,
          publicCustomDataRaw: this.state.publicCustomDataRaw,
        });

        const headerHash = this.crypto.sha256(outerHeader);
        const headerHmacKey = computeBlockHmacKey(hmacKeyBase, HEADER_HMAC_INDEX, this.crypto);
        const headerHmac = this.crypto.hmacSha256(headerHmacKey, outerHeader);
        wipeBytes(headerHmacKey);

        streamProc.applyProtectedValues(exportDoc, this.state.secrets);
        const xmlBytes = encodeUtf8(serializeXml(exportDoc));
        const innerHeader = serializeInnerHeader(innerCipher, innerKey, this.state.binaries4);
        const rawPayload = concatBytes(innerHeader, xmlBytes);
        const compressedPayload = this.state.compression === 'gzip' ? this.crypto.gzipCompress(rawPayload) : rawPayload;
        const encryptedPayload = await encryptCipherPayload(
          this.state.cipher,
          masterKey,
          encryptionIv,
          compressedPayload,
          this.crypto,
        );
        const hmacBlocks = writeHmacBlockStream(encryptedPayload, hmacKeyBase, this.crypto);
        this.state.dirty = false;
        return concatBytes(outerHeader, headerHash, headerHmac, hmacBlocks);
      } else {
        const streamStartBytes = this.crypto.randomBytes(32);
        const outerHeader = serializeOuterHeader({
          version: '3.1',
          cipher: this.state.cipher,
          compression: this.state.compression,
          masterSeed,
          encryptionIv,
          kdf,
          streamStartBytes,
          protectedStreamKey3: innerKey,
          innerStreamCipher3: innerCipher,
          comment: this.state.comment,
        });
        const headerHash = this.crypto.sha256(outerHeader);
        const exportMeta = getOrCreateChild(exportDoc, exportDoc.documentElement!, 'Meta');
        setChildText(exportDoc, exportMeta, 'HeaderHash', toBase64(headerHash));

        streamProc.applyProtectedValues(exportDoc, this.state.secrets);
        const xmlBytes = encodeUtf8(serializeXml(exportDoc));
        const compressedXml = this.state.compression === 'gzip' ? this.crypto.gzipCompress(xmlBytes) : xmlBytes;
        const hashedStream = writeHashedBlockStream(compressedXml, this.crypto);
        const plainWithStart = concatBytes(streamStartBytes, hashedStream);
        const encryptedPayload = await encryptCipherPayload(
          this.state.cipher,
          masterKey,
          encryptionIv,
          plainWithStart,
          this.crypto,
        );
        this.state.dirty = false;
        return concatBytes(outerHeader, encryptedPayload);
      }
    } finally {
      streamProc.destroy();
      wipeBytes(innerKey);
      wipeBytes(transformedKey);
      wipeBytes(masterKey);
      wipeBytes(hmacKeyBase);
    }
  }

  exportBiometricKdfCache(): PrecomputedTransformedKey | null {
    this.assertUnlocked();
    const cached = this.state.biometricKdfCache;
    if (!cached || cached.key.length !== 32) return null;
    return {
      kdfFingerprint: cached.kdfFingerprint,
      key: cached.key.slice(),
    };
  }

  exportAutofillEntries(): readonly {
    readonly id: string;
    readonly title: string;
    readonly username: string;
    readonly password: string;
    readonly url: string;
    readonly urls?: readonly string[];
    readonly totpUri?: string;
  }[] {
    this.assertUnlocked();
    const recycleId = this.recycleBinId;
    const result: Array<{
      id: string;
      title: string;
      username: string;
      password: string;
      url: string;
      urls?: readonly string[];
      totpUri?: string;
    }> = [];
    const walk = (groupEl: XmlElement): void => {
      const gid = getChildText(groupEl, 'UUID').trim();
      if (recycleId !== null && gid === recycleId) return;
      for (let node = groupEl.firstChild; node; node = node.nextSibling) {
        if (node.nodeType !== 1) continue;
        const el = node as XmlElement;
        if (el.tagName === 'Entry') {
          let id = '';
          let title = '';
          let username = '';
          let password = '';
          let url = '';
          const extraUrls: string[] = [];
          const fieldMap = new Map<string, string>();
          for (let child = el.firstChild; child; child = child.nextSibling) {
            if (child.nodeType !== 1) continue;
            const c = child as XmlElement;
            if (c.tagName === 'UUID') {
              id = (c.textContent ?? '').trim();
            } else if (c.tagName === 'String') {
              const key = getChildText(c, 'Key');
              if (!key) continue;
              const rawVal = this.readValueElementText(firstChildElement(c, 'Value'));
              fieldMap.set(key, rawVal);
              if (key === 'Title') title = rawVal;
              else if (key === 'UserName') username = rawVal;
              else if (key === 'Password') password = rawVal;
              else if (key === 'URL') url = rawVal;
              else if (/^(KP2A_URL(_\d+)?|URL_\d+|AdditionalURL_\d+|AndroidApp)$/i.test(key) && rawVal.trim()) {
                extraUrls.push(rawVal.trim());
              }
            }
          }
          // 展开 KeePass 字段引用 {REF:...}，避免原样填出引用语法
          if (username.includes('{REF:')) username = this.resolveFieldReferences(username);
          if (password.includes('{REF:')) password = this.resolveFieldReferences(password);
          if (url.includes('{REF:')) url = this.resolveFieldReferences(url);

          // 兼容全格式 TOTP（otp / TOTP / TimeOtp-* / TOTP Seed / Steam）并标准化为 otpauth:// URI
          const totpCfg = extractTotpFromFields((key) => {
            const v = fieldMap.get(key);
            return v && v.length > 0 ? v : undefined;
          });
          const totpUri = totpCfg ? formatTotpUri(totpCfg, username || title || 'ZeroVault') : '';

          if (id && (url || extraUrls.length > 0 || username)) {
            result.push({
              id,
              title: title || '未命名条目',
              username,
              password,
              url,
              urls: extraUrls.length > 0 ? extraUrls : undefined,
              totpUri: totpUri || undefined,
            });
          }
        } else if (el.tagName === 'Group') {
          walk(el);
        }
      }
    };
    walk(this.rootGroupElement);
    return result;
  }

  fork(): VaultModel {
    this.assertUnlocked();
    const clonedSecrets = new Map<string, Uint8Array>();
    for (const [k, v] of this.state.secrets) {
      clonedSecrets.set(k, v.slice());
    }
    const clonedState: InternalState = {
      version: this.state.version,
      cipher: this.state.cipher,
      compression: this.state.compression,
      kdf: { ...this.state.kdf, salt: this.state.kdf.salt.slice() },
      innerStreamCipher: this.state.innerStreamCipher,
      comment: this.state.comment?.slice(),
      publicCustomDataRaw: this.state.publicCustomDataRaw?.slice(),
      compositeKey: this.state.compositeKey.slice(),
      doc: this.state.doc.cloneNode(true) as XmlDocument,
      secrets: clonedSecrets,
      secretCounter: this.state.secretCounter,
      binaries4: this.state.binaries4.map((b) => ({ flags: b.flags, data: b.data.slice() })),
      dirty: this.state.dirty,
      locked: false,
      lastUnlockTiming: this.state.lastUnlockTiming,
      biometricKdfCache: this.state.biometricKdfCache
        ? {
            kdfFingerprint: this.state.biometricKdfCache.kdfFingerprint,
            key: this.state.biometricKdfCache.key.slice(),
          }
        : undefined,
    };
    return new KdbxVaultSession(clonedState, this.crypto);
  }

  lock(): void {
    if (this.state.locked) return;
    wipeBytes(this.state.compositeKey);
    wipeBytes(this.state.biometricKdfCache?.key);
    this.state.biometricKdfCache = undefined;
    for (const secret of this.state.secrets.values()) {
      wipeBytes(secret);
    }
    this.state.secrets.clear();
    for (const bin of this.state.binaries4) {
      wipeBytes(bin.data);
    }
    this.state.binaries4.length = 0;
    this.state.locked = true;
  }
}

/**
 * 加载并解密一个 KDBX 3.1 / 4.0 / 4.1 二进制数据库。
 */
export async function loadVault(
  fileBytes: Uint8Array,
  credentials: VaultCredentials,
  crypto: CryptoProvider = createFallbackCryptoProvider(),
  nativeFileSource?: { readonly relativePath: string; readonly totalFileSize: number },
): Promise<VaultModel> {
  const tStart = Date.now();
  const header = parseOuterHeader(fileBytes);
  const compositeKey = deriveCompositeKey(credentials, crypto);
  const kdfFingerprint = computeKdfFingerprint(header.kdf, crypto);
  let transformedKey: Uint8Array | undefined;
  let masterKey: Uint8Array | undefined;
  let hmacKeyBase: Uint8Array | undefined;

  const deriveKeysFromTransformed = (tk: Uint8Array) => {
    const masterInput = concatBytes(header.masterSeed, tk);
    const mk = crypto.sha256(masterInput);
    wipeBytes(masterInput);
    let hk: Uint8Array | undefined;
    if (header.major === 4) {
      const hmacSeed = concatBytes(header.masterSeed, tk, new Uint8Array([0x01]));
      hk = crypto.sha512(hmacSeed);
      wipeBytes(hmacSeed);
    }
    return { mk, hk };
  };

  try {
    const tKdfStart = Date.now();
    const precomputed = credentials.precomputedTransformedKey;
    let kdfCacheHit = Boolean(
      precomputed && precomputed.kdfFingerprint === kdfFingerprint && precomputed.key.length === 32,
    );
    transformedKey = kdfCacheHit ? precomputed!.key.slice() : await runKdf(compositeKey, header.kdf, crypto);
    let kdfMs = kdfCacheHit ? 0 : Math.max(0, Date.now() - tKdfStart);

    const derived = deriveKeysFromTransformed(transformedKey);
    masterKey = derived.mk;
    hmacKeyBase = derived.hk;

    if (header.major === 4) {
      const offset = header.payloadOffset;
      if (fileBytes.byteLength < offset + 64) {
        throw new VaultError('INVALID_FILE', 'KDBX 4.x 缺少头哈希或头 HMAC 校验段。');
      }
      const storedHeaderHash = fileBytes.subarray(offset, offset + 32);
      const storedHeaderHmac = fileBytes.subarray(offset + 32, offset + 64);

      const actualHeaderHash = crypto.sha256(header.rawHeaderBytes);
      if (!constantTimeEqual(storedHeaderHash, actualHeaderHash)) {
        throw new VaultError('INTEGRITY_FAILURE', 'KDBX 4.x 外层头 SHA-256 校验失败，文件可能已损坏。');
      }

      const verifyHeaderHmac = (hk: Uint8Array): boolean => {
        const headerHmacKey = computeBlockHmacKey(hk, HEADER_HMAC_INDEX, crypto);
        const actualHeaderHmac = crypto.hmacSha256(headerHmacKey, header.rawHeaderBytes);
        wipeBytes(headerHmacKey);
        return constantTimeEqual(storedHeaderHmac, actualHeaderHmac);
      };

      if (!verifyHeaderHmac(hmacKeyBase!)) {
        // 若硬件 KDF 缓存意外失配，透明回退执行完整 KDF 再验一次
        if (kdfCacheHit) {
          kdfCacheHit = false;
          wipeBytes(transformedKey);
          wipeBytes(masterKey);
          wipeBytes(hmacKeyBase);
          const tFallback = Date.now();
          transformedKey = await runKdf(compositeKey, header.kdf, crypto);
          kdfMs = Math.max(0, Date.now() - tFallback);
          const retry = deriveKeysFromTransformed(transformedKey);
          masterKey = retry.mk;
          hmacKeyBase = retry.hk;
        }
        if (!verifyHeaderHmac(hmacKeyBase!)) {
          throw new VaultError('INVALID_CREDENTIALS', '主密码或密钥文件不正确（头 HMAC 认证失败）。');
        }
      }

      const tPayloadStart = Date.now();
      let inner: ReturnType<typeof parseInnerHeader>;
      let xmlText: string;
      let usedNativePayload = false;

      if (nativeFileSource && typeof crypto.decryptKdbx4FromPrivateFile === 'function') {
        const unpacked = await crypto.decryptKdbx4FromPrivateFile({
          relativePath: nativeFileSource.relativePath,
          payloadStreamOffset: offset + 64,
          cipher: header.cipher,
          compressed: header.compression === 'gzip',
          masterKey,
          iv: header.encryptionIv,
          hmacKeyBase: hmacKeyBase!,
          maxPlainBytes: KDBX_LIMITS.maxXmlBytes,
        });
        inner = parseInnerHeader(unpacked.innerHeaderBytes);
        xmlText = unpacked.xmlText;
        usedNativePayload = true;
      } else if (typeof crypto.decryptKdbx4Payload === 'function') {
        const unpacked = await crypto.decryptKdbx4Payload({
          cipher: header.cipher,
          compressed: header.compression === 'gzip',
          masterKey,
          iv: header.encryptionIv,
          hmacKeyBase: hmacKeyBase!,
          hmacStreamBytes: fileBytes.subarray(offset + 64),
          maxPlainBytes: KDBX_LIMITS.maxXmlBytes,
        });
        inner = parseInnerHeader(unpacked.innerHeaderBytes);
        xmlText = unpacked.xmlText;
        usedNativePayload = true;
      } else {
        const encryptedPayload = readHmacBlockStream(fileBytes.subarray(offset + 64), hmacKeyBase!, crypto);
        const decrypted = await decryptCipherPayload(header.cipher, masterKey, header.encryptionIv, encryptedPayload, crypto);
        const plainBytes =
          header.compression === 'gzip' ? crypto.gzipDecompress(decrypted, KDBX_LIMITS.maxXmlBytes) : decrypted;
        inner = parseInnerHeader(plainBytes);
        xmlText = decodeUtf8(plainBytes.subarray(inner.xmlOffset));
      }
      const payloadMs = Math.max(0, Date.now() - tPayloadStart);

      const tXmlStart = Date.now();
      const doc = parseSafeXml(xmlText, 'KeePassFile');
      const streamProc = new ProtectedStreamProcessor(inner.cipher, inner.key, crypto);
      let secrets: Map<string, Uint8Array>;
      try {
        secrets = streamProc.extractProtectedValues(doc);
      } finally {
        streamProc.destroy();
        wipeBytes(inner.key);
      }
      const xmlMs = Math.max(0, Date.now() - tXmlStart);

      const state: InternalState = {
        version: header.version,
        cipher: header.cipher,
        compression: header.compression,
        kdf: header.kdf,
        innerStreamCipher: inner.cipher,
        comment: header.comment,
        publicCustomDataRaw: header.publicCustomDataRaw,
        compositeKey,
        doc,
        secrets,
        secretCounter: secrets.size,
        binaries4: inner.binaries,
        dirty: false,
        locked: false,
        biometricKdfCache: { kdfFingerprint, key: transformedKey.slice() },
        lastUnlockTiming: {
          kdfMs,
          payloadMs,
          xmlMs,
          totalMs: Math.max(0, Date.now() - tStart),
          fileBytes: nativeFileSource?.totalFileSize ?? fileBytes.byteLength,
          kdfSummary: summarizeKdfParams(header.kdf),
          nativeAccelerated: usedNativePayload || crypto.argon2Backend === 'ndk-c-neon',
          kdfCacheHit,
        },
      };
      return new KdbxVaultSession(state, crypto);
    } else {
      // KDBX 3.1
      const tPayloadStart = Date.now();
      const encryptedPayload = fileBytes.subarray(header.payloadOffset);
      let decrypted: Uint8Array;
      try {
        decrypted = await decryptCipherPayload(header.cipher, masterKey, header.encryptionIv, encryptedPayload, crypto);
      } catch (err) {
        if (kdfCacheHit) {
          kdfCacheHit = false;
          wipeBytes(transformedKey);
          wipeBytes(masterKey);
          const tFallback = Date.now();
          transformedKey = await runKdf(compositeKey, header.kdf, crypto);
          kdfMs = Math.max(0, Date.now() - tFallback);
          masterKey = deriveKeysFromTransformed(transformedKey).mk;
          decrypted = await decryptCipherPayload(header.cipher, masterKey, header.encryptionIv, encryptedPayload, crypto);
        } else {
          throw err;
        }
      }
      if (decrypted.length < 32 || !constantTimeEqual(decrypted.subarray(0, 32), header.streamStartBytes!)) {
        if (kdfCacheHit) {
          kdfCacheHit = false;
          wipeBytes(transformedKey);
          wipeBytes(masterKey);
          const tFallback = Date.now();
          transformedKey = await runKdf(compositeKey, header.kdf, crypto);
          kdfMs = Math.max(0, Date.now() - tFallback);
          masterKey = deriveKeysFromTransformed(transformedKey).mk;
          decrypted = await decryptCipherPayload(header.cipher, masterKey, header.encryptionIv, encryptedPayload, crypto);
        }
        if (decrypted.length < 32 || !constantTimeEqual(decrypted.subarray(0, 32), header.streamStartBytes!)) {
          throw new VaultError('INVALID_CREDENTIALS', '主密码或密钥文件不正确（KDBX 3.1 启动校验字节不匹配）。');
        }
      }
      const streamData = readHashedBlockStream(decrypted.subarray(32), crypto);
      const xmlBytes =
        header.compression === 'gzip' ? crypto.gzipDecompress(streamData, KDBX_LIMITS.maxXmlBytes) : streamData;
      const xmlText = decodeUtf8(xmlBytes);
      const payloadMs = Math.max(0, Date.now() - tPayloadStart);

      const tXmlStart = Date.now();
      const doc = parseSafeXml(xmlText, 'KeePassFile');

      // 校验 Meta/HeaderHash（如存在）
      const metaEl = firstChildElement(doc.documentElement!, 'Meta');
      const storedHashB64 = metaEl ? getChildText(metaEl, 'HeaderHash').trim() : '';
      if (storedHashB64) {
        const storedHash = fromBase64(storedHashB64);
        const actualHash = crypto.sha256(header.rawHeaderBytes);
        if (!constantTimeEqual(storedHash, actualHash)) {
          throw new VaultError('INTEGRITY_FAILURE', 'KDBX 3.1 HeaderHash 校验不匹配。');
        }
      }

      const innerCipher = header.innerStreamCipher3 ?? 'salsa20';
      const streamProc = new ProtectedStreamProcessor(innerCipher, header.protectedStreamKey3!, crypto);
      let secrets: Map<string, Uint8Array>;
      try {
        secrets = streamProc.extractProtectedValues(doc);
      } finally {
        streamProc.destroy();
      }
      const xmlMs = Math.max(0, Date.now() - tXmlStart);

      const state: InternalState = {
        version: '3.1',
        cipher: header.cipher,
        compression: header.compression,
        kdf: header.kdf,
        innerStreamCipher: innerCipher,
        comment: header.comment,
        compositeKey,
        doc,
        secrets,
        secretCounter: secrets.size,
        binaries4: [],
        dirty: false,
        locked: false,
        biometricKdfCache: { kdfFingerprint, key: transformedKey.slice() },
        lastUnlockTiming: {
          kdfMs,
          payloadMs,
          xmlMs,
          totalMs: Math.max(0, Date.now() - tStart),
          fileBytes: nativeFileSource?.totalFileSize ?? fileBytes.byteLength,
          kdfSummary: summarizeKdfParams(header.kdf),
          nativeAccelerated: crypto.argon2Backend === 'ndk-c-neon',
          kdfCacheHit,
        },
      };
      return new KdbxVaultSession(state, crypto);
    }
  } catch (err) {
    wipeBytes(compositeKey);
    throw err;
  } finally {
    wipeBytes(transformedKey);
    wipeBytes(masterKey);
    wipeBytes(hmacKeyBase);
  }
}

/**
 * 创建全新的空白 KDBX 数据库（默认 KDBX 4.1 / AES-256-CBC / Argon2id / Gzip）。
 */
export function createVault(
  credentials: VaultCredentials,
  options: VaultCreateOptions = {},
  crypto: CryptoProvider = createFallbackCryptoProvider(),
): VaultModel {
  const version: KdbxVersion = options.version ?? '4.1';
  const isKdbx4 = version !== '3.1';
  const cipher: KdbxCipher = options.cipher ?? 'aes256-cbc';
  const kdfType = isKdbx4 ? (options.kdf ?? 'argon2id') : 'aes-kdf';
  const compositeKey = deriveCompositeKey(credentials, crypto);

  const kdf: KdbxKdfParams =
    kdfType === 'aes-kdf'
      ? {
          type: 'aes-kdf',
          salt: crypto.randomBytes(32),
          rounds: BigInt(options.aesRounds ?? 60000),
        }
      : {
          type: kdfType,
          salt: crypto.randomBytes(32),
          iterations: BigInt(options.kdfIterations ?? 2),
          memoryBytes: BigInt(options.kdfMemoryKiB ?? 16 * 1024) * 1024n,
          parallelism: options.kdfParallelism ?? 2,
          version: 0x13,
        };

  const now = formatKdbxTime(new Date().toISOString(), isKdbx4);
  const rootUuid = generateUuidBase64((len) => crypto.randomBytes(len));
  const dbName = options.name?.trim() || 'ZeroVault 密码库';
  const dbDesc = options.description ?? '';

  const skeletonXml = `<?xml version="1.0" encoding="utf-8" standalone="yes"?>
<KeePassFile>
  <Meta>
    <Generator>ZeroVault</Generator>
    <DatabaseName></DatabaseName>
    <DatabaseDescription></DatabaseDescription>
    <RecycleBinEnabled>True</RecycleBinEnabled>
    <RecycleBinUUID>AAAAAAAAAAAAAAAAAAAAAA==</RecycleBinUUID>
    <HistoryMaxItems>10</HistoryMaxItems>
    <HistoryMaxSize>6291456</HistoryMaxSize>
  </Meta>
  <Root>
    <Group>
      <UUID>${rootUuid}</UUID>
      <Name></Name>
      <Notes></Notes>
      <IconID>48</IconID>
      <Times>
        <CreationTime>${now}</CreationTime>
        <LastModificationTime>${now}</LastModificationTime>
        <LastAccessTime>${now}</LastAccessTime>
        <Expires>False</Expires>
        <ExpiryTime>${now}</ExpiryTime>
        <UsageCount>0</UsageCount>
      </Times>
    </Group>
  </Root>
</KeePassFile>`;

  const doc = parseSafeXml(skeletonXml, 'KeePassFile');
  // 通过 DOM textContent 安全写入，避免含 & / < / > 的库名被篡改或破坏 XML 结构
  const rootEl = doc.documentElement!;
  const metaNode = firstChildElement(rootEl, 'Meta')!;
  setChildText(doc, metaNode, 'DatabaseName', dbName);
  setChildText(doc, metaNode, 'DatabaseDescription', dbDesc);
  const rootGroupNode = firstChildElement(firstChildElement(rootEl, 'Root')!, 'Group')!;
  setChildText(doc, rootGroupNode, 'Name', dbName);
  const state: InternalState = {
    version,
    cipher,
    compression: 'gzip',
    kdf,
    innerStreamCipher: isKdbx4 ? 'chacha20' : 'salsa20',
    compositeKey,
    doc,
    secrets: new Map(),
    secretCounter: 0,
    binaries4: [],
    dirty: true,
    locked: false,
  };
  return new KdbxVaultSession(state, crypto);
}

/**
 * 便捷智能解锁助手：
 * 当密码框为空且附带了密钥文件，并且显式开启兼容探测时，
 * 先尝试「无密码组件（password: null）+ 密钥文件」，若凭据失败再尝试「空密码 "" + 密钥文件」，
 * 并返回实际命中的凭据语义，方便记住正确的解锁组合。
 */
export async function loadVaultWithEmptyPasswordProbe(
  fileBytes: Uint8Array,
  options: {
    password: string | null;
    keyFile?: Uint8Array;
    probeEmptyPasswordWithKeyFile?: boolean;
    precomputedTransformedKey?: PrecomputedTransformedKey;
    nativeFileSource?: { readonly relativePath: string; readonly totalFileSize: number };
  },
  crypto: CryptoProvider = createFallbackCryptoProvider(),
): Promise<{ vault: VaultModel; resolvedPasswordMode: 'password' | 'empty-password' | 'no-password' }> {
  const tryLoad = async (pwd: string | null): Promise<VaultModel> =>
    loadVault(
      fileBytes,
      {
        password: pwd,
        keyFile: options.keyFile,
        precomputedTransformedKey: options.precomputedTransformedKey,
      },
      crypto,
      options.nativeFileSource,
    );

  if (options.password !== null && options.password.length > 0) {
    const vault = await tryLoad(options.password);
    return { vault, resolvedPasswordMode: 'password' };
  }

  // 无密钥文件时，只能使用显式空密码 ''
  if (!options.keyFile) {
    const vault = await tryLoad('');
    return { vault, resolvedPasswordMode: 'empty-password' };
  }

  // 有密钥文件且未输入非空密码
  if (!options.probeEmptyPasswordWithKeyFile) {
    const vault = await tryLoad(options.password);
    return {
      vault,
      resolvedPasswordMode: options.password === null ? 'no-password' : 'empty-password',
    };
  }

  // 智能兼容：先试仅密钥文件 (null)，再试空密码 + 密钥文件 ('')
  try {
    const vault = await tryLoad(null);
    return { vault, resolvedPasswordMode: 'no-password' };
  } catch (err) {
    if (err instanceof VaultError && err.code === 'INVALID_CREDENTIALS') {
      const vault = await tryLoad('');
      return { vault, resolvedPasswordMode: 'empty-password' };
    }
    throw err;
  }
}
