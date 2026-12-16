/**
 * ZeroVault 安全会话守护：
 * - 统一管理自动锁定超时、防截屏开关、剪贴板自动清除时长
 * - 同步/清空 Android 系统 AutofillSessionStore，确保锁库瞬间不留任何明文凭据
 */
import type { VaultModel } from '../kdbx';
import { getNativeStorage, type AutofillEntryPayload } from '../native';

export type AutoLockTimeoutMs = 0 | 60_000 | 300_000 | 900_000 | 1_800_000 | -1;

export interface SecurityPreferences {
  readonly autoLockTimeoutMs: AutoLockTimeoutMs;
  readonly lockOnScreenOff: boolean;
  readonly readOnlyMode: boolean;
  readonly clipboardClearMs: number;
  readonly secureScreenEnabled: boolean;
  readonly autofillSyncEnabled: boolean;
  readonly autofillCopyTotpEnabled: boolean;
  readonly customTrustedBrowsers: readonly string[];
  readonly hapticsEnabled: boolean;
}

export const DEFAULT_SECURITY_PREFERENCES: SecurityPreferences = {
  autoLockTimeoutMs: 300_000, // 默认切后台 5 分钟自动锁定
  lockOnScreenOff: true, // 默认熄屏/锁屏立即锁定
  readOnlyMode: false,
  clipboardClearMs: 30_000, // 默认敏感剪贴板 30 秒自动清除
  secureScreenEnabled: true, // 默认开启 FLAG_SECURE 防截屏
  autofillSyncEnabled: true,
  autofillCopyTotpEnabled: true,
  customTrustedBrowsers: [],
  hapticsEnabled: true,
};

export const AUTO_LOCK_OPTIONS: ReadonlyArray<{ label: string; value: AutoLockTimeoutMs }> = [
  { label: '切后台立即锁定', value: 0 },
  { label: '1 分钟', value: 60_000 },
  { label: '5 分钟（推荐）', value: 300_000 },
  { label: '15 分钟', value: 900_000 },
  { label: '30 分钟', value: 1_800_000 },
  { label: '仅手动锁定', value: -1 },
];

export const CLIPBOARD_CLEAR_OPTIONS: ReadonlyArray<{ label: string; value: number }> = [
  { label: '15 秒', value: 15_000 },
  { label: '30 秒（推荐）', value: 30_000 },
  { label: '60 秒', value: 60_000 },
  { label: '不自动清除', value: 0 },
];

export function getMonotonicNowMs(): number {
  const native = getNativeStorage();
  if (native && typeof native.getElapsedRealtimeMsSync === 'function') {
    try {
      const val = native.getElapsedRealtimeMsSync();
      if (Number.isFinite(val) && val >= 0) return val;
    } catch {
      // 回退到 Date.now()
    }
  }
  return Date.now();
}

export function shouldAutoLock(
  backgroundedAtMs: number | null,
  nowMs: number,
  timeoutMs: AutoLockTimeoutMs,
): boolean {
  if (backgroundedAtMs === null) return false;
  if (timeoutMs < 0) return false;
  if (timeoutMs === 0) return true;
  // 防墙钟回拨绕过：若当前时间早于记录时间，按安全失败原则立即锁库
  if (nowMs < backgroundedAtMs) return true;
  return nowMs - backgroundedAtMs >= timeoutMs;
}

export async function configureNativeAutofillAutoLock(timeoutMs: AutoLockTimeoutMs): Promise<void> {
  const native = getNativeStorage();
  if (!native || typeof native.configureAutofillAutoLock !== 'function') return;
  await native.configureAutofillAutoLock(timeoutMs);
}

/**
 * 将已解锁库的可填充非回收站条目同步到 Android 进程内 AutofillSessionStore。
 */
export async function pushUnlockedVaultToAutofill(vaultId: string, vault: VaultModel): Promise<void> {
  const native = getNativeStorage();
  if (!native || vault.locked) return;
  const payload: AutofillEntryPayload[] = vault.exportAutofillEntries
    ? [...vault.exportAutofillEntries()]
    : vault
        .listEntries({ includeRecycled: false })
        .filter((item) => Boolean(item.url || item.username))
        .map((item) => ({
          id: item.id,
          title: item.title,
          username: item.username,
          password: vault.readField(item.id, 'Password'),
          url: item.url,
        }));
  await native.syncAutofillSession(vaultId, payload);
}

export async function clearNativeAutofillSession(): Promise<void> {
  const native = getNativeStorage();
  if (!native) return;
  await native.clearAutofillSession();
}

export async function copySecretSafely(
  text: string,
  label: string,
  clearAfterMs: number,
): Promise<boolean> {
  const native = getNativeStorage();
  if (!native) return false;
  return native.copySensitiveToClipboard(text, label, clearAfterMs);
}

/** 触发 Android 原生触觉反馈（CONFIRM 轻脆单次确认 / REJECT 轻双震） */
export async function triggerNativeHaptic(kind: 'confirm' | 'reject'): Promise<boolean> {
  const native = getNativeStorage();
  if (!native || typeof native.triggerHaptic !== 'function') return false;
  try {
    return await native.triggerHaptic(kind);
  } catch {
    return false;
  }
}
