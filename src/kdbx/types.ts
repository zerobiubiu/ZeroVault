/**
 * ZeroVault KDBX 3.1 / 4.0 / 4.1 领域模型与密码学提供者契约。
 */

export type KdbxVersion = '3.1' | '4.0' | '4.1';
export type KdbxCipher = 'aes256-cbc' | 'chacha20' | 'twofish-cbc';
export type KdbxKdf = 'aes-kdf' | 'argon2d' | 'argon2id';
export type KdbxCompression = 'none' | 'gzip';
export type InnerStreamCipher = 'none' | 'salsa20' | 'chacha20';

/**
 * 凭据模型：
 * - password === null 表示「无密码组件」（仅密钥文件模式）
 * - password === '' 表示「显式空密码组件」（允许无密钥文件纯空密码，或空密码 + 密钥文件）
 */
export interface PrecomputedTransformedKey {
  readonly kdfFingerprint: string;
  readonly key: Uint8Array;
}

export interface VaultCredentials {
  readonly password: string | null;
  readonly keyFile?: Uint8Array;
  /** 可选：来自生物识别硬件封包的 KDF 派生缓存（仅当 KDF 指纹完全匹配时生效，失配自动回退完整 KDF） */
  readonly precomputedTransformedKey?: PrecomputedTransformedKey;
}

export interface KdbxKdfParams {
  readonly type: KdbxKdf;
  readonly salt: Uint8Array;
  readonly rounds?: bigint;
  readonly iterations?: bigint;
  readonly memoryBytes?: bigint;
  readonly parallelism?: number;
  readonly version?: number;
}

export interface VaultFormat {
  readonly version: KdbxVersion;
  readonly cipher: KdbxCipher;
  readonly kdf: KdbxKdf;
  readonly compression: KdbxCompression;
}

export interface VaultGroup {
  readonly id: string;
  readonly name: string;
  readonly notes: string;
  readonly iconId: number;
  readonly parentId: string | null;
  readonly path: string;
  readonly isRecycleBin: boolean;
  readonly entryCount: number;
}

/**
 * 普通列表与搜索状态仅持有此摘要，禁止包含明文密码或受保护自定义字段。
 */
export interface VaultEntrySummary {
  readonly id: string;
  readonly groupId: string;
  readonly groupPath: string;
  readonly title: string;
  readonly username: string;
  readonly url: string;
  readonly iconId: number;
  readonly tags: readonly string[];
  readonly hasPassword: boolean;
  readonly hasTotp: boolean;
  readonly hasAttachments: boolean;
  readonly expires: boolean;
  readonly expiryTime: string | null;
  readonly isExpired: boolean;
  readonly recycled: boolean;
  readonly createdAt: string | null;
  readonly modifiedAt: string | null;
}

export interface VaultCustomField {
  readonly key: string;
  readonly protected: boolean;
  /** 当 protected === true 时不在此对象返回明文，需通过 readField 按需读取 */
  readonly value?: string;
}

export interface VaultAttachmentMeta {
  readonly id: string;
  readonly name: string;
  readonly size: number;
}

export interface VaultHistorySnapshot {
  readonly index: number;
  readonly title: string;
  readonly username: string;
  readonly url: string;
  readonly modifiedAt: string | null;
}

export interface VaultHistoryDetail extends VaultHistorySnapshot {
  readonly password: string;
  readonly notes: string;
  readonly customFields?: readonly { readonly key: string; readonly value: string; readonly protected: boolean }[];
}

export interface VaultCryptoSettings {
  readonly version: KdbxVersion;
  readonly cipher: KdbxCipher;
  readonly kdf: KdbxKdf;
  readonly kdfIterations?: number;
  readonly kdfMemoryKiB?: number;
  readonly kdfParallelism?: number;
  readonly aesRounds?: number;
}

export interface VaultCryptoSettingsPatch {
  /** 可选：将 KDBX 3.1 升级转换至 KDBX 4.1 */
  readonly targetVersion?: KdbxVersion;
  readonly cipher?: KdbxCipher;
  readonly kdf?: KdbxKdf;
  readonly kdfIterations?: number;
  readonly kdfMemoryKiB?: number;
  readonly kdfParallelism?: number;
  readonly aesRounds?: number;
}

export interface VaultDeletedObject {
  readonly uuid: string;
  readonly deletionTime: string;
}

export interface VaultMergeReport {
  readonly addedGroups: number;
  readonly addedEntries: number;
  readonly updatedEntries: number;
  readonly deletedEntries: number;
  readonly preservedHistorySnapshots: number;
}

export interface VaultEntry extends VaultEntrySummary {
  readonly notes: string;
  readonly customFields: readonly VaultCustomField[];
  readonly attachments: readonly VaultAttachmentMeta[];
  readonly history: readonly VaultHistorySnapshot[];
}

export interface VaultFieldPatch {
  readonly key: string;
  /** null 表示删除该字段 */
  readonly value: string | null;
  readonly protected?: boolean;
}

export interface VaultEntryInput {
  /** 省略表示新建；提供时必须指向已存在的条目 ID */
  readonly id?: string;
  readonly groupId?: string;
  readonly title: string;
  readonly username: string;
  readonly url: string;
  readonly notes?: string;
  readonly iconId?: number;
  readonly tags?: readonly string[];
  /** 编辑时省略则原样保留；传 '' 表示清空密码 */
  readonly password?: string;
  /** 编辑时省略则原样保留；传 '' 表示清除 TOTP URI */
  readonly totpUri?: string;
  readonly expires?: boolean;
  readonly expiryTime?: string | null;
  readonly customFields?: readonly VaultFieldPatch[];
}

export interface VaultGroupInput {
  readonly id?: string;
  readonly parentId?: string | null;
  readonly name: string;
  readonly notes?: string;
  readonly iconId?: number;
}

export interface VaultCreateOptions {
  readonly name?: string;
  readonly description?: string;
  readonly version?: KdbxVersion;
  readonly cipher?: KdbxCipher;
  readonly kdf?: KdbxKdf;
  /** 测试或自定义性能档位可覆写 KDF 参数 */
  readonly kdfIterations?: number;
  readonly kdfMemoryKiB?: number;
  readonly kdfParallelism?: number;
  readonly aesRounds?: number;
}

export interface TotpConfig {
  readonly secret: Uint8Array;
  readonly algorithm: 'SHA1' | 'SHA256' | 'SHA512';
  readonly digits: number;
  readonly period: number;
  readonly encoder?: 'default' | 'steam';
  readonly issuer?: string;
  readonly account?: string;
}

export interface TotpCodeResult {
  readonly code: string;
  readonly period: number;
  readonly remainingSeconds: number;
  readonly issuer?: string;
  readonly account?: string;
}

/**
 * 密码学原语提供者：
 * - Android 运行时由 Kotlin 原生安全模块实现（硬件/JVM 加速）
 * - Node / Vitest 与回退环境由 crypto-fallback.ts（@noble/* + pako）实现
 */
export interface VaultUnlockTiming {
  readonly kdfMs: number;
  readonly payloadMs: number;
  readonly xmlMs: number;
  readonly totalMs: number;
  readonly fileBytes: number;
  readonly kdfSummary: string;
  readonly nativeAccelerated: boolean;
  readonly kdfCacheHit?: boolean;
}

export interface CryptoProvider {
  readonly name: string;
  randomBytes(length: number): Uint8Array;
  sha256(data: Uint8Array): Uint8Array;
  sha512(data: Uint8Array): Uint8Array;
  hmacSha256(key: Uint8Array, data: Uint8Array): Uint8Array;
  hmacSha1(key: Uint8Array, data: Uint8Array): Uint8Array;
  hmacSha512(key: Uint8Array, data: Uint8Array): Uint8Array;
  argon2(params: {
    variant: 'argon2d' | 'argon2id';
    password: Uint8Array;
    salt: Uint8Array;
    iterations: number;
    memoryKiB: number;
    parallelism: number;
    version: number;
    hashLength: number;
  }): Promise<Uint8Array>;
  aesKdf(seed: Uint8Array, key: Uint8Array, rounds: bigint): Promise<Uint8Array>;
  aesCbcEncrypt(key: Uint8Array, iv: Uint8Array, plaintext: Uint8Array): Promise<Uint8Array>;
  aesCbcDecrypt(key: Uint8Array, iv: Uint8Array, ciphertext: Uint8Array): Promise<Uint8Array>;
  chacha20(key: Uint8Array, nonce: Uint8Array, data: Uint8Array): Promise<Uint8Array>;
  twofishCbcDecrypt?(key: Uint8Array, iv: Uint8Array, ciphertext: Uint8Array): Promise<Uint8Array>;
  twofishCbcEncrypt?(key: Uint8Array, iv: Uint8Array, plaintext: Uint8Array): Promise<Uint8Array>;
  salsa20Keystream(key32: Uint8Array, nonce8: Uint8Array, length: number): Uint8Array;
  chacha20Keystream(key32: Uint8Array, nonce12: Uint8Array, length: number): Uint8Array;
  gzipCompress(data: Uint8Array): Uint8Array;
  gzipDecompress(data: Uint8Array, maxBytes: number): Uint8Array;
  /** 可选原生热路径：单次原生调用完成 KDBX 4.x HMAC 块校验 + 解密 + Gzip 解压 + 严格 UTF-8 解码 */
  decryptKdbx4Payload?(params: {
    cipher: KdbxCipher;
    compressed: boolean;
    masterKey: Uint8Array;
    iv: Uint8Array;
    hmacKeyBase: Uint8Array;
    hmacStreamBytes: Uint8Array;
    maxPlainBytes: number;
  }): Promise<{ readonly innerHeaderBytes: Uint8Array; readonly xmlText: string }>;
  /** 原生零拷贝直读私有沙盒缓存的 KDBX 文件头与硬件 SHA-256（免整库 Base64 往返） */
  readPrivateKdbxHeaderAndHash?(relativePath: string): Promise<{
    readonly fileSize: number;
    readonly sha256Hex: string;
    readonly major: number;
    readonly payloadOffset: number;
    readonly headerAndCheckBytes: Uint8Array | null;
  } | null>;
  /** 原生直读私有沙盒缓存的 KDBX 4.x 密文并完成 HMAC/解密/Gzip/UTF-8 解码 */
  decryptKdbx4FromPrivateFile?(params: {
    relativePath: string;
    payloadStreamOffset: number;
    cipher: KdbxCipher;
    compressed: boolean;
    masterKey: Uint8Array;
    iv: Uint8Array;
    hmacKeyBase: Uint8Array;
    maxPlainBytes: number;
  }): Promise<{ readonly innerHeaderBytes: Uint8Array; readonly xmlText: string }>;
  readonly argon2Backend?: string;
}

export interface VaultModel {
  readonly format: VaultFormat;
  readonly name: string;
  readonly description: string;
  readonly locked: boolean;
  readonly dirty: boolean;
  readonly recycleBinEnabled: boolean;
  readonly recycleBinId: string | null;
  readonly lastUnlockTiming?: VaultUnlockTiming;
  listGroups(): readonly VaultGroup[];
  listEntries(options?: { includeRecycled?: boolean }): readonly VaultEntrySummary[];
  getEntry(id: string): VaultEntry;
  /** 按需读取明文密码或受保护自定义字段，调用方不得持久缓存 */
  readField(id: string, key: string): string;
  readTotpConfig(id: string): TotpConfig | null;
  readAttachment(entryId: string, attachmentId: string): Uint8Array;
  readHistoryEntry(entryId: string, historyIndex: number): VaultHistoryDetail;
  restoreHistorySnapshot(entryId: string, historyIndex: number): VaultEntrySummary;
  deleteHistorySnapshot?(entryId: string, historyIndex: number): void;
  clearHistory?(entryId?: string): number;
  cloneEntry?(entryId: string): VaultEntrySummary;
  listDeletedObjects?(): readonly VaultDeletedObject[];
  upsertGroup(input: VaultGroupInput): VaultGroup;
  deleteGroup(groupId: string, options?: { permanent?: boolean }): void;
  emptyRecycleBin(): number;
  upsertEntry(input: VaultEntryInput): VaultEntrySummary;
  deleteEntry(id: string, options?: { permanent?: boolean }): void;
  restoreEntry(id: string, targetGroupId?: string): VaultEntrySummary;
  addAttachment(entryId: string, name: string, data: Uint8Array): VaultAttachmentMeta;
  removeAttachment(entryId: string, attachmentId: string): void;
  updateMetadata(patch: { name?: string; description?: string }): void;
  getCryptoSettings(): VaultCryptoSettings;
  updateCryptoSettings(patch: VaultCryptoSettingsPatch): void;
  /** 条目级智能合并另一个同源/同格式 KDBX 会话（按 UUID 与修改时间对齐，旧版入历史） */
  mergeWith(other: VaultModel): VaultMergeReport;
  /** 更新主凭据（如修改主密码或更换密钥文件），随下次 serialize 生效 */
  changeCredentials(credentials: VaultCredentials): void;
  /** 导出完整 KDBX 加密二进制字节 */
  serialize(): Promise<Uint8Array>;
  /** 导出当前会话的 KDF 派生键副本（仅用于写入 BiometricPrompt StrongBox/TEE 硬件封包） */
  exportBiometricKdfCache?(): PrecomputedTransformedKey | null;
  /** 单遍 O(N) 导出可自动填充的非回收站条目（含多 URL、展开字段引用与标准化 TOTP URI） */
  exportAutofillEntries?(): readonly {
    readonly id: string;
    readonly title: string;
    readonly username: string;
    readonly password: string;
    readonly url: string;
    readonly urls?: readonly string[];
    readonly totpUri?: string;
  }[];
  /** 事务副本：用于写入/同步失败时回滚 */
  fork(): VaultModel;
  /** 擦除内存敏感字节并锁定会话 */
  lock(): void;
}

export type VaultErrorCode =
  | 'INVALID_FILE'
  | 'UNSUPPORTED_FORMAT'
  | 'UNSUPPORTED_ALGORITHM'
  | 'INVALID_KEYFILE'
  | 'INVALID_CREDENTIALS'
  | 'INTEGRITY_FAILURE'
  | 'RESOURCE_LIMIT'
  | 'LOCKED'
  | 'NOT_FOUND'
  | 'INVALID_EDIT';

export class VaultError extends Error {
  constructor(
    readonly code: VaultErrorCode,
    message: string,
    options?: ErrorOptions,
  ) {
    super(message, options);
    this.name = 'VaultError';
  }
}
