/**
 * ZeroVault 多库存储、WebDAV 远程数据库/远程密钥与冲突同步契约。
 */
import type { GeneratorPreferences } from '../security/generator';

export type VaultSourceKind = 'local-saf' | 'webdav';

export type PasswordMode = 'password' | 'empty-password' | 'no-password';

export type SyncState =
  | 'clean'
  | 'dirty'
  | 'offline-dirty'
  | 'remote-ahead'
  | 'conflict'
  | 'unknown';

export interface WebDavEndpointConfig {
  readonly url: string;
  readonly username: string;
  /** 默认强制 HTTPS；仅用户显式确认局域网自建服务时可开启 */
  readonly allowInsecureHttp?: boolean;
  /** 可选自定义 HTTP 请求头（例如反向代理鉴权头，严禁存放主密码） */
  readonly customHeaders?: Readonly<Record<string, string>>;
  /** 可选请求超时（毫秒） */
  readonly timeoutMs?: number;
}

export type KeyFileSourceConfig =
  | { readonly kind: 'none' }
  | { readonly kind: 'local-saf'; readonly uri: string; readonly displayName: string }
  | {
      readonly kind: 'webdav';
      readonly url: string;
      readonly displayName: string;
      readonly useSameAuthAsVault: boolean;
      readonly username?: string;
      readonly allowInsecureHttp?: boolean;
    };

export interface VaultSyncMeta {
  /** 上次成功与来源对齐时的密文 SHA-256 十六进制摘要 */
  readonly baseHash: string | null;
  readonly baseEtag: string | null;
  /** 本地离线加密工作副本当前的 SHA-256 */
  readonly localHash: string | null;
  readonly lastSyncedAt: string | null;
  readonly state: SyncState;
  /** 上次对齐时的无密条目摘要基线（仅 UUID -> 修改时间与非密指纹，用于真三向冲突对比） */
  readonly baseEntryIndex?: Readonly<Record<string, string>>;
}

/**
 * 持久化存储的非秘密库配置档案。
 * 严禁包含主密码、WebDAV 密码或密钥文件明文！
 */
export interface VaultProfile {
  readonly id: string;
  readonly name: string;
  readonly sourceKind: VaultSourceKind;
  readonly localSafUri?: string;
  readonly localFileName?: string;
  readonly webdav?: WebDavEndpointConfig;
  readonly keyFileSource: KeyFileSourceConfig;
  /** 记住上次成功解锁的密码组件语义（用于正确处理空密码与仅密钥文件） */
  readonly lastPasswordMode: PasswordMode;
  readonly biometricEnabled: boolean;
  readonly biometricStrongBox?: boolean;
  /** 是否为启动默认密码库（冷启动自动唤起解锁） */
  readonly isDefault?: boolean;
  readonly hasCachedWebDavPassword: boolean;
  readonly hasCachedRemoteKeyFile: boolean;
  readonly syncMeta: VaultSyncMeta;
  readonly createdAt: string;
  readonly lastOpenedAt: string | null;
}

export interface WebDavCredentials {
  readonly username: string;
  readonly password: string;
}

export interface WebDavDirectoryItem {
  readonly href: string;
  readonly url: string;
  readonly name: string;
  readonly isDirectory: boolean;
  readonly size: number | null;
  readonly etag: string | null;
  readonly lastModified: string | null;
}

/**
 * 被 Android Keystore + BiometricPrompt 硬件封包的敏感解锁组合（绝不明文落盘）。
 */
export interface BiometricUnlockSecret {
  readonly password: string | null;
  readonly keyFileB64?: string;
  readonly webdavPassword?: string;
  readonly remoteKeyWebdavPassword?: string;
  /** 与 KDF 盐及参数绑定的派生键硬件缓存（仅存于 BiometricPrompt 硬件密文包内，盐变更时自动失效回退） */
  readonly cachedKdfFingerprint?: string;
  readonly cachedTransformedKeyB64?: string;
}

export type ConflictResolution =
  | 'merge-local-and-remote'
  | 'keep-local-overwrite-remote'
  | 'use-remote-discard-local'
  | 'save-local-recovery-then-use-remote';

/** 条目级冲突差异摘要（仅包含条目标题与数量，绝不含任何明文凭据） */
export interface ConflictEntryDiff {
  readonly localAdded: readonly string[];
  readonly localModified: readonly string[];
  readonly localDeleted: readonly string[];
  readonly remoteAdded: readonly string[];
  readonly remoteModified: readonly string[];
  readonly remoteDeleted: readonly string[];
  readonly concurrentModified: readonly string[];
}

/** 非秘密应用偏好持久化结构（安全超时、防截屏、剪贴板、Autofill 开关、触觉与主题模式） */
export interface PersistedAppPreferences {
  readonly autoLockTimeoutMs?: 0 | 60_000 | 300_000 | 900_000 | 1_800_000 | -1;
  /** 独立熄屏/锁屏即锁开关（监听系统 ACTION_SCREEN_OFF） */
  readonly lockOnScreenOff?: boolean;
  /** 只读防误改模式 */
  readonly readOnlyMode?: boolean;
  readonly clipboardClearMs?: number;
  readonly secureScreenEnabled?: boolean;
  readonly autofillSyncEnabled?: boolean;
  readonly autofillCopyTotpEnabled?: boolean;
  /** 用户主动信任的自定义浏览器包名列表 */
  readonly customTrustedBrowsers?: readonly string[];
  readonly hapticsEnabled?: boolean;
  readonly themeMode?: 'system' | 'light' | 'dark';
  /** 界面语言：简体中文或英文 */
  readonly language?: 'zh-CN' | 'en';
  /** 上次导出加密备份的本地时间（ISO 字符串） */
  readonly lastBackupAt?: string;
  /** 仅保存非敏感生成器选项，不保存任何生成历史 */
  readonly generatorPrefs?: GeneratorPreferences;
}

export type StorageErrorCode =
  | 'unsafe-url'
  | 'auth-failed'
  | 'not-found'
  | 'conflict'
  | 'redirect-blocked'
  | 'network'
  | 'http-error'
  | 'permission-revoked'
  | 'invalid-state';

export class StorageError extends Error {
  constructor(
    readonly code: StorageErrorCode,
    message: string,
    readonly httpStatus?: number,
    options?: ErrorOptions,
  ) {
    super(message, options);
    this.name = 'StorageError';
  }
}
