/**
 * ZeroVault 全局应用状态协调者（VaultCoordinator）：
 * 严格执行零明文 UI 状态最小化约束：
 * - React State 仅保存多库非秘密档案与 VaultEntrySummary 摘要；
 * - 实际 KDBX VaultModel 实例留在 ref 中，密码/受保护字段/附件按需读取；
 * - 统一协调本地 SAF、WebDAV（含远程密钥）、硬件生物识别解锁、冲突解决与后台自动锁库。
 */
import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { AppState, type AppStateStatus } from 'react-native';
import {
  createRuntimeCryptoProvider,
  createVault,
  fromBase64,
  loadVaultWithEmptyPasswordProbe,
  toBase64,
  wipeBytes,
  type CryptoProvider,
  type PrecomputedTransformedKey,
  type TotpConfig,
  type VaultCreateOptions,
  type VaultCredentials,
  type VaultCryptoSettings,
  type VaultCryptoSettingsPatch,
  type VaultEntry,
  type VaultEntryInput,
  type VaultEntrySummary,
  type VaultFormat,
  type VaultGroup,
  type VaultGroupInput,
  type VaultHistoryDetail,
  type VaultModel,
  type VaultUnlockTiming,
} from '../../kdbx';
import {
  getNativeStorage,
  queryBiometricCapability,
  type BiometricCapability,
  type PendingAutofillSave,
} from '../../native';
import {
  clearNativeAutofillSession,
  configureNativeAutofillAutoLock,
  copySecretSafely,
  DEFAULT_SECURITY_PREFERENCES,
  getMonotonicNowMs,
  pushUnlockedVaultToAutofill,
  shouldAutoLock,
  type SecurityPreferences,
} from '../../security';
import type { ThemeMode } from '../../theme';
import {
  hashBytes,
  pullWebDavVault,
  pushWebDavVault,
  resolveWebDavConflict,
  VaultProfileStore,
  WebDavClient,
  type ConflictResolution,
  type KeyFileSourceConfig,
  type PasswordMode,
  type PersistedAppPreferences,
  type VaultProfile,
  type VaultSyncMeta,
  type WebDavCredentials,
  type WebDavDirectoryItem,
} from '../../storage';

export interface ActiveConflict {
  readonly profileId: string;
  readonly localBytes: Uint8Array;
  readonly remoteBytes: Uint8Array;
  readonly remoteHash: string;
  readonly remoteEtag: string | null;
}

export interface UnlockedVaultMeta {
  readonly name: string;
  readonly description: string;
  readonly format: VaultFormat;
  readonly dirty: boolean;
  readonly recycleBinEnabled: boolean;
  readonly lastUnlockTiming?: VaultUnlockTiming;
}

export interface ToastMessage {
  readonly id: number;
  readonly text: string;
  readonly tone: 'info' | 'success' | 'warning' | 'danger';
}

export interface UnlockAttemptInput {
  readonly profileId: string;
  /** null 表示仅密钥文件（无密码组件）；'' 表示显式空密码 */
  readonly password: string | null;
  readonly probeEmptyPasswordWithKeyFile?: boolean;
  readonly webdavPassword?: string;
  readonly remoteKeyWebdavPassword?: string;
  readonly overrideKeyFileBytes?: Uint8Array;
  readonly rememberSecretsInKeystore?: boolean;
  readonly precomputedTransformedKey?: PrecomputedTransformedKey;
}

export interface AddWebDavVaultInput {
  readonly name: string;
  readonly vaultUrl: string;
  readonly username: string;
  readonly password: string;
  readonly allowInsecureHttp?: boolean;
  readonly keyFileSource: KeyFileSourceConfig;
  readonly remoteKeyWebdavPassword?: string;
  readonly cacheWebDavSecrets: boolean;
}

export interface CreateLocalVaultInput {
  readonly name: string;
  readonly safUri: string;
  readonly fileName: string;
  readonly credentials: VaultCredentials;
  readonly keyFileSource: KeyFileSourceConfig;
  readonly options?: VaultCreateOptions;
}

export interface VaultCoordinatorValue {
  readonly ready: boolean;
  readonly busyMessage: string | null;
  readonly backgroundSyncing: boolean;
  readonly profiles: readonly VaultProfile[];
  readonly defaultProfile: VaultProfile | null;
  readonly activeProfile: VaultProfile | null;
  /** 递增序号：驱动 UnlockScreen 在冷启动或超时锁库回前台时自动唤起默认库解锁 */
  readonly autoUnlockNonce: number;
  readonly isUnlocked: boolean;
  readonly vaultRevision: number;
  readonly vaultMeta: UnlockedVaultMeta | null;
  readonly groups: readonly VaultGroup[];
  readonly entries: readonly VaultEntrySummary[];
  readonly biometricCapability: BiometricCapability;
  readonly autofillEnabled: boolean;
  readonly pendingAutofillSave: PendingAutofillSave | null;
  readonly conflict: ActiveConflict | null;
  readonly securityPrefs: SecurityPreferences;
  readonly themeMode: ThemeMode;
  readonly toast: ToastMessage | null;
  readonly crypto: CryptoProvider;

  selectProfile: (profileId: string) => void;
  setDefaultProfile: (profileId: string) => Promise<void>;
  addLocalSafVault: (params: {
    name: string;
    safUri: string;
    fileName: string;
    keyFileSource: KeyFileSourceConfig;
    remoteKeyWebdavPassword?: string;
    cacheRemoteKeySecrets?: boolean;
  }) => Promise<VaultProfile>;
  createNewLocalVault: (input: CreateLocalVaultInput) => Promise<VaultProfile>;
  addWebDavVault: (input: AddWebDavVaultInput) => Promise<VaultProfile>;
  removeProfile: (profileId: string) => Promise<void>;
  browseWebDavDirectory: (
    dirUrl: string,
    credentials?: WebDavCredentials,
    allowInsecureHttp?: boolean,
  ) => Promise<WebDavDirectoryItem[]>;

  unlockVault: (input: UnlockAttemptInput) => Promise<void>;
  unlockWithBiometric: (profileId: string) => Promise<void>;
  lockVault: (silent?: boolean) => void;

  enableBiometricForActiveVault: () => Promise<void>;
  disableBiometricForActiveVault: () => Promise<void>;

  getEntryDetail: (entryId: string) => VaultEntry;
  readEntryField: (entryId: string, key: string) => string;
  readEntryTotp: (entryId: string) => TotpConfig | null;
  readHistoryEntry: (entryId: string, historyIndex: number) => VaultHistoryDetail;
  restoreHistorySnapshot: (entryId: string, historyIndex: number) => Promise<void>;
  upsertEntry: (input: VaultEntryInput) => Promise<VaultEntrySummary>;
  deleteEntry: (entryId: string, permanent?: boolean) => Promise<void>;
  restoreEntry: (entryId: string, targetGroupId?: string) => Promise<void>;
  upsertGroup: (input: VaultGroupInput) => Promise<VaultGroup>;
  deleteGroup: (groupId: string, permanent?: boolean) => Promise<void>;
  emptyRecycleBin: () => Promise<number>;
  addAttachment: (entryId: string, name: string, data: Uint8Array) => Promise<void>;
  removeAttachment: (entryId: string, attachmentId: string) => Promise<void>;
  exportAttachment: (entryId: string, attachmentId: string, fileName: string) => Promise<void>;
  getVaultCryptoSettings: () => VaultCryptoSettings | null;
  updateVaultCryptoSettings: (patch: VaultCryptoSettingsPatch) => Promise<void>;
  changeVaultMasterPassword: (newPassword: string | null) => Promise<void>;
  exportVaultBackup: () => Promise<void>;

  syncActiveVault: (overrideWebDavPassword?: string) => Promise<void>;
  resolveConflict: (resolution: ConflictResolution) => Promise<void>;
  dismissConflict: () => void;

  copySensitive: (value: string, label: string) => Promise<void>;
  updateSecurityPrefs: (patch: Partial<SecurityPreferences>) => Promise<void>;
  setThemeMode: (mode: ThemeMode) => void;
  runWithAutoLockSuspended: <T>(action: () => Promise<T>) => Promise<T>;
  openAutofillSettings: () => Promise<void>;
  refreshPlatformStatus: () => Promise<void>;
  dismissPendingAutofillSave: () => void;
  showToast: (text: string, tone?: ToastMessage['tone']) => void;
}

const CoordinatorContext = createContext<VaultCoordinatorValue | null>(null);

function generateProfileId(crypto: CryptoProvider): string {
  const bytes = crypto.randomBytes(8);
  return Array.from(bytes)
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

export function VaultCoordinatorProvider({
  children,
}: {
  readonly children: React.ReactNode;
}): React.JSX.Element {
  const crypto = useMemo(() => createRuntimeCryptoProvider(), []);
  const profileStore = useMemo(() => new VaultProfileStore(), []);
  const webdav = useMemo(() => new WebDavClient(undefined, crypto), [crypto]);

  // 敏感会话对象仅放 ref，不触发全量序列化或进 React DevTools 树
  const vaultRef = useRef<VaultModel | null>(null);
  // 当前解锁会话的凭据副本（仅留内存用于支持开启生物识别与热重载），锁库即清空
  const sessionSecretRef = useRef<{
    password: string | null;
    keyFile?: Uint8Array;
    webdavPassword?: string;
    remoteKeyWebdavPassword?: string;
  } | null>(null);
  const backgroundedAtRef = useRef<number | null>(null);
  const autoLockSuspendedCountRef = useRef(0);
  const toastTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const toastSeqRef = useRef(1);
  const biometricCapRef = useRef<BiometricCapability>({
    available: false,
    hardwarePresent: false,
    enrolled: false,
    strongBoxSupported: false,
    statusCode: -1,
  });
  const autofillEnabledRef = useRef(false);
  const securityPrefsRef = useRef<SecurityPreferences>(DEFAULT_SECURITY_PREFERENCES);
  const themeModeRef = useRef<ThemeMode>('system');
  const profilesRef = useRef<VaultProfile[]>([]);
  const activeProfileIdRef = useRef<string | null>(null);
  const vaultMutationSeqRef = useRef(0);
  const unlockedBytesHashRef = useRef<string | null>(null);
  const bgSyncInFlightRef = useRef<Map<string, Promise<void>>>(new Map());
  const lastBgSyncCompletedAtRef = useRef<Map<string, number>>(new Map());
  const bgSyncHandlerRef = useRef<
    ((profileId: string, options?: { webdavPassword?: string; silent?: boolean; force?: boolean }) => Promise<void>) | null
  >(null);

  const [ready, setReady] = useState(false);
  const [busyMessage, setBusyMessage] = useState<string | null>(null);
  const [backgroundSyncing, setBackgroundSyncing] = useState(false);
  const [profiles, setProfiles] = useState<VaultProfile[]>([]);
  const [activeProfileId, setActiveProfileId] = useState<string | null>(null);
  const [autoUnlockNonce, setAutoUnlockNonce] = useState(0);
  const [isUnlocked, setIsUnlocked] = useState(false);
  const [vaultRevision, setVaultRevision] = useState(0);
  const [vaultMeta, setVaultMeta] = useState<UnlockedVaultMeta | null>(null);
  const [groups, setGroups] = useState<VaultGroup[]>([]);
  const [entries, setEntries] = useState<VaultEntrySummary[]>([]);
  const [conflict, setConflict] = useState<ActiveConflict | null>(null);
  const [securityPrefs, setSecurityPrefs] = useState<SecurityPreferences>(DEFAULT_SECURITY_PREFERENCES);
  const [themeMode, setThemeModeState] = useState<ThemeMode>('system');
  const [biometricCapability, setBiometricCapability] = useState<BiometricCapability>(biometricCapRef.current);
  const [autofillEnabled, setAutofillEnabled] = useState(false);
  const [pendingAutofillSave, setPendingAutofillSave] = useState<PendingAutofillSave | null>(null);
  const [toast, setToast] = useState<ToastMessage | null>(null);

  const showToast = useCallback((text: string, tone: ToastMessage['tone'] = 'info') => {
    if (toastTimerRef.current) {
      clearTimeout(toastTimerRef.current);
      toastTimerRef.current = null;
    }
    const id = toastSeqRef.current++;
    setToast({ id, text, tone });
    toastTimerRef.current = setTimeout(() => {
      toastTimerRef.current = null;
      setToast((prev) => (prev?.id === id ? null : prev));
    }, 3200);
  }, []);

  useEffect(() => {
    return () => {
      if (toastTimerRef.current) {
        clearTimeout(toastTimerRef.current);
        toastTimerRef.current = null;
      }
    };
  }, []);

  const runWithAutoLockSuspended = useCallback(async <T,>(action: () => Promise<T>): Promise<T> => {
    autoLockSuspendedCountRef.current += 1;
    try {
      return await action();
    } finally {
      // 给系统 Activity 返回前台的短暂缓冲，避免 SAF/生物识别弹窗关闭瞬间触发立即锁库
      setTimeout(() => {
        autoLockSuspendedCountRef.current = Math.max(0, autoLockSuspendedCountRef.current - 1);
      }, 600);
    }
  }, []);

  const defaultProfile = useMemo(
    () => profiles.find((p) => p.isDefault) ?? profiles[0] ?? null,
    [profiles],
  );

  const activeProfile = useMemo(
    () => profiles.find((p) => p.id === activeProfileId) ?? defaultProfile,
    [profiles, activeProfileId, defaultProfile],
  );

  useEffect(() => {
    profilesRef.current = profiles;
  }, [profiles]);

  useEffect(() => {
    activeProfileIdRef.current = activeProfile?.id ?? null;
  }, [activeProfile?.id]);

  const refreshVaultProjection = useCallback((profileId: string, model: VaultModel) => {
    setVaultMeta({
      name: model.name,
      description: model.description,
      format: model.format,
      dirty: model.dirty,
      recycleBinEnabled: model.recycleBinEnabled,
      lastUnlockTiming: model.lastUnlockTiming,
    });
    setGroups([...model.listGroups()]);
    setEntries([...model.listEntries({ includeRecycled: true })]);
    setVaultRevision((r) => r + 1);
    if (autofillEnabledRef.current && securityPrefsRef.current.autofillSyncEnabled) {
      // 延后至列表首帧绘制完成后异步同步 Autofill，不阻塞解锁进库渲染
      setTimeout(() => {
        if (vaultRef.current === model && !model.locked) {
          pushUnlockedVaultToAutofill(profileId, model).catch(() => {});
        }
      }, 60);
    } else {
      clearNativeAutofillSession().catch(() => {});
    }
  }, []);

  const lockVault = useCallback(
    (silent = false) => {
      vaultMutationSeqRef.current += 1;
      unlockedBytesHashRef.current = null;
      vaultRef.current?.lock();
      vaultRef.current = null;
      if (sessionSecretRef.current) {
        wipeBytes(sessionSecretRef.current.keyFile);
        sessionSecretRef.current = null;
      }
      setIsUnlocked(false);
      setBackgroundSyncing(false);
      setVaultMeta(null);
      setGroups([]);
      setEntries([]);
      setConflict(null);
      setVaultRevision((r) => r + 1);
      clearNativeAutofillSession().catch(() => {});
      if (!silent) {
        showToast('已锁定', 'info');
      }
    },
    [showToast],
  );

  const refreshPlatformStatus = useCallback(async () => {
    const bio = await queryBiometricCapability().catch(() => biometricCapRef.current);
    biometricCapRef.current = bio;
    setBiometricCapability(bio);
    const nativeStorage = getNativeStorage();
    if (nativeStorage) {
      const enabled = await nativeStorage.isAutofillServiceEnabled().catch(() => false);
      const changed = enabled !== autofillEnabledRef.current;
      autofillEnabledRef.current = enabled;
      setAutofillEnabled(enabled);
      if (changed && vaultRef.current && activeProfileId) {
        if (enabled && securityPrefsRef.current.autofillSyncEnabled) {
          pushUnlockedVaultToAutofill(activeProfileId, vaultRef.current).catch(() => {});
        } else if (!enabled) {
          clearNativeAutofillSession().catch(() => {});
        }
      }
      const pending = await nativeStorage.consumePendingAutofillSave().catch(() => null);
      if (pending) setPendingAutofillSave(pending);
    }
  }, [activeProfileId]);

  // 初始化加载持久化偏好、多库配置与硬件能力，默认选中默认密码库并触发启动自动唤起解锁
  useEffect(() => {
    let mounted = true;
    (async () => {
      try {
        const [savedPrefs, list] = await Promise.all([
          profileStore.loadAppPreferences().catch((): PersistedAppPreferences => ({})),
          profileStore.listProfiles(),
        ]);
        if (!mounted) return;

        const hydratedSecurity: SecurityPreferences = {
          autoLockTimeoutMs:
            savedPrefs.autoLockTimeoutMs !== undefined
              ? savedPrefs.autoLockTimeoutMs
              : DEFAULT_SECURITY_PREFERENCES.autoLockTimeoutMs,
          clipboardClearMs:
            typeof savedPrefs.clipboardClearMs === 'number'
              ? savedPrefs.clipboardClearMs
              : DEFAULT_SECURITY_PREFERENCES.clipboardClearMs,
          secureScreenEnabled:
            typeof savedPrefs.secureScreenEnabled === 'boolean'
              ? savedPrefs.secureScreenEnabled
              : DEFAULT_SECURITY_PREFERENCES.secureScreenEnabled,
          autofillSyncEnabled:
            typeof savedPrefs.autofillSyncEnabled === 'boolean'
              ? savedPrefs.autofillSyncEnabled
              : DEFAULT_SECURITY_PREFERENCES.autofillSyncEnabled,
        };
        securityPrefsRef.current = hydratedSecurity;
        setSecurityPrefs(hydratedSecurity);

        const hydratedTheme: ThemeMode =
          savedPrefs.themeMode === 'light' || savedPrefs.themeMode === 'dark' || savedPrefs.themeMode === 'system'
            ? savedPrefs.themeMode
            : 'system';
        themeModeRef.current = hydratedTheme;
        setThemeModeState(hydratedTheme);

        // 冷启动同步原生安全策略（FLAG_SECURE 与 Autofill 后台超时）
        const nativeStorage = getNativeStorage();
        if (nativeStorage) {
          nativeStorage.setSecureScreen(hydratedSecurity.secureScreenEnabled).catch(() => {});
        }
        configureNativeAutofillAutoLock(hydratedSecurity.autoLockTimeoutMs).catch(() => {});

        setProfiles(list);
        const def = list.find((p) => p.isDefault) ?? list[0] ?? null;
        if (def) {
          setActiveProfileId(def.id);
        }
        await refreshPlatformStatus();
        if (mounted && def) {
          setAutoUnlockNonce((n) => n + 1);
        }
      } finally {
        if (mounted) setReady(true);
      }
    })();
    return () => {
      mounted = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // 监听 App 前后台切换，使用单调时钟执行自动锁定与待保存 Autofill 检查
  useEffect(() => {
    const sub = AppState.addEventListener('change', (nextState: AppStateStatus) => {
      if (nextState === 'background' || nextState === 'inactive') {
        if (autoLockSuspendedCountRef.current > 0) {
          return;
        }
        if (backgroundedAtRef.current === null) {
          backgroundedAtRef.current = getMonotonicNowMs();
        }
        if (isUnlocked && securityPrefs.autoLockTimeoutMs === 0) {
          lockVault(true);
        }
      } else if (nextState === 'active') {
        const timedOut =
          isUnlocked &&
          autoLockSuspendedCountRef.current === 0 &&
          shouldAutoLock(backgroundedAtRef.current, getMonotonicNowMs(), securityPrefs.autoLockTimeoutMs);
        if (timedOut) {
          lockVault(true);
          setAutoUnlockNonce((n) => n + 1);
        } else if (isUnlocked && activeProfileIdRef.current) {
          // 切回前台未超时时，若距上次同步已超过 30 秒则静默检查远端更新
          const pid = activeProfileIdRef.current;
          const lastAt = lastBgSyncCompletedAtRef.current.get(pid) ?? 0;
          if (getMonotonicNowMs() - lastAt > 30_000) {
            void bgSyncHandlerRef.current?.(pid, { silent: true });
          }
        }
        backgroundedAtRef.current = null;
        refreshPlatformStatus().catch(() => {});
      }
    });
    return () => sub.remove();
  }, [isUnlocked, lockVault, refreshPlatformStatus, securityPrefs.autoLockTimeoutMs]);

  const selectProfile = useCallback(
    (profileId: string) => {
      if (profileId === activeProfileId) return;
      lockVault(true);
      setActiveProfileId(profileId);
    },
    [activeProfileId, lockVault],
  );

  const setDefaultProfile = useCallback(
    async (profileId: string) => {
      const next = profiles.map((p) => ({ ...p, isDefault: p.id === profileId }));
      await profileStore.saveProfiles(next);
      setProfiles(next);
      showToast('已设为默认库', 'success');
    },
    [profileStore, profiles, showToast],
  );

  const browseWebDavDirectory = useCallback(
    async (
      dirUrl: string,
      credentials?: WebDavCredentials,
      allowInsecureHttp = false,
    ): Promise<WebDavDirectoryItem[]> => {
      return webdav.listDirectory(dirUrl, { credentials, allowInsecureHttp });
    },
    [webdav],
  );

  const addLocalSafVault = useCallback(
    async (params: {
      name: string;
      safUri: string;
      fileName: string;
      keyFileSource: KeyFileSourceConfig;
      remoteKeyWebdavPassword?: string;
      cacheRemoteKeySecrets?: boolean;
    }): Promise<VaultProfile> => {
      const id = generateProfileId(crypto);
      let hasCachedWebDavPassword = false;
      let hasCachedRemoteKeyFile = false;

      if (params.keyFileSource.kind === 'webdav') {
        const keyCreds =
          params.keyFileSource.username || params.remoteKeyWebdavPassword
            ? {
                username: params.keyFileSource.username ?? '',
                password: params.remoteKeyWebdavPassword ?? '',
              }
            : undefined;
        if (params.cacheRemoteKeySecrets !== false && params.remoteKeyWebdavPassword) {
          await profileStore
            .saveSealedWebDavSecrets(id, { remoteKeyPassword: params.remoteKeyWebdavPassword })
            .then(() => {
              hasCachedWebDavPassword = true;
            })
            .catch(() => {});
        }
        if (params.cacheRemoteKeySecrets !== false) {
          const keyRes = await webdav
            .getFile(params.keyFileSource.url, null, {
              credentials: keyCreds,
              allowInsecureHttp: params.keyFileSource.allowInsecureHttp,
            })
            .catch(() => null);
          if (keyRes && keyRes.kind === 'downloaded') {
            await profileStore
              .saveSealedRemoteKeyFile(id, keyRes.data)
              .then(() => {
                hasCachedRemoteKeyFile = true;
              })
              .catch(() => {});
          }
        }
      }

      const profile: VaultProfile = {
        id,
        name: params.name.trim() || params.fileName.replace(/\.kdbx$/i, ''),
        sourceKind: 'local-saf',
        localSafUri: params.safUri,
        localFileName: params.fileName,
        keyFileSource: params.keyFileSource,
        lastPasswordMode: params.keyFileSource.kind === 'none' ? 'password' : 'no-password',
        biometricEnabled: false,
        isDefault: profiles.length === 0,
        hasCachedWebDavPassword,
        hasCachedRemoteKeyFile,
        syncMeta: { baseHash: null, baseEtag: null, localHash: null, lastSyncedAt: null, state: 'unknown' },
        createdAt: new Date().toISOString(),
        lastOpenedAt: null,
      };
      const next = await profileStore.upsertProfile(profile);
      setProfiles(next);
      setActiveProfileId(profile.id);
      showToast('已添加密码库', 'success');
      return profile;
    },
    [crypto, profileStore, profiles.length, showToast, webdav],
  );

  const createNewLocalVault = useCallback(
    async (input: CreateLocalVaultInput): Promise<VaultProfile> => {
      setBusyMessage('正在加密创建 KDBX 密码库…');
      try {
        const model = createVault(
          input.credentials,
          { name: input.name, ...input.options },
          crypto,
        );
        const bytes = await model.serialize();
        const nativeStorage = getNativeStorage();
        if (nativeStorage && input.safUri) {
          await nativeStorage.writeDocumentBase64(input.safUri, toBase64(bytes));
        }
        const id = generateProfileId(crypto);
        await profileStore.writeCachedVaultBytes(id, bytes);
        const fileHash = hashBytes(bytes, crypto);
        const mode: PasswordMode =
          input.credentials.password === null
            ? 'no-password'
            : input.credentials.password === ''
              ? 'empty-password'
              : 'password';
        const now = new Date().toISOString();
        const profile: VaultProfile = {
          id,
          name: input.name.trim() || '新建密码库',
          sourceKind: 'local-saf',
          localSafUri: input.safUri,
          localFileName: input.fileName,
          keyFileSource: input.keyFileSource,
          lastPasswordMode: mode,
          biometricEnabled: false,
          isDefault: profiles.length === 0,
          hasCachedWebDavPassword: false,
          hasCachedRemoteKeyFile: false,
          syncMeta: {
            baseHash: fileHash,
            baseEtag: null,
            localHash: fileHash,
            lastSyncedAt: now,
            state: 'clean',
          },
          createdAt: now,
          lastOpenedAt: now,
        };
        const next = await profileStore.upsertProfile(profile);
        setProfiles(next);
        setActiveProfileId(id);

        vaultRef.current?.lock();
        vaultRef.current = model;
        sessionSecretRef.current = {
          password: input.credentials.password,
          keyFile: input.credentials.keyFile?.slice(),
        };
        setIsUnlocked(true);
        refreshVaultProjection(id, model);
        showToast('已创建并解锁', 'success');
        return profile;
      } finally {
        setBusyMessage(null);
      }
    },
    [crypto, profileStore, profiles.length, refreshVaultProjection, showToast],
  );

  const addWebDavVault = useCallback(
    async (input: AddWebDavVaultInput): Promise<VaultProfile> => {
      setBusyMessage('正在连接 WebDAV 并拉取远程数据库…');
      try {
        const vaultCreds: WebDavCredentials | undefined =
          input.username || input.password
            ? { username: input.username, password: input.password }
            : undefined;
        const download = await webdav.getFile(input.vaultUrl, null, {
          credentials: vaultCreds,
          allowInsecureHttp: input.allowInsecureHttp,
        });
        if (download.kind !== 'downloaded') {
          throw new Error('远程 WebDAV 地址未找到 KDBX 数据库文件（HTTP 404）。');
        }

        let remoteKeyBytes: Uint8Array | undefined;
        if (input.keyFileSource.kind === 'webdav') {
          const keyCreds = input.keyFileSource.useSameAuthAsVault
            ? vaultCreds
            : input.keyFileSource.username || input.remoteKeyWebdavPassword
              ? {
                  username: input.keyFileSource.username ?? '',
                  password: input.remoteKeyWebdavPassword ?? '',
                }
              : undefined;
          const keyRes = await webdav.getFile(input.keyFileSource.url, null, {
            credentials: keyCreds,
            allowInsecureHttp: input.keyFileSource.allowInsecureHttp ?? input.allowInsecureHttp,
          });
          if (keyRes.kind !== 'downloaded') {
            throw new Error('远程 WebDAV 地址未找到指定的远程密钥文件。');
          }
          remoteKeyBytes = keyRes.data;
        }

        const id = generateProfileId(crypto);
        await profileStore.writeCachedVaultBytes(id, download.data);

        let hasCachedWebDavPassword = false;
        let hasCachedRemoteKeyFile = false;
        if (input.cacheWebDavSecrets && (input.password || input.remoteKeyWebdavPassword)) {
          await profileStore.saveSealedWebDavSecrets(id, {
            vaultPassword: input.password || undefined,
            remoteKeyPassword: input.remoteKeyWebdavPassword || undefined,
          });
          hasCachedWebDavPassword = true;
        }
        if (input.cacheWebDavSecrets && remoteKeyBytes) {
          await profileStore.saveSealedRemoteKeyFile(id, remoteKeyBytes);
          hasCachedRemoteKeyFile = true;
        }

        const now = new Date().toISOString();
        const lastSeg = input.vaultUrl.trim().split('/').filter(Boolean).pop() || 'WebDAV 密码库';
        let decodedSeg = lastSeg;
        try {
          decodedSeg = decodeURIComponent(lastSeg);
        } catch {
          // 保留原始文件名
        }
        const defaultName = input.name.trim() || decodedSeg.replace(/\.kdbx$/i, '');
        const profile: VaultProfile = {
          id,
          name: defaultName,
          sourceKind: 'webdav',
          webdav: {
            url: input.vaultUrl.trim(),
            username: input.username.trim(),
            allowInsecureHttp: input.allowInsecureHttp,
          },
          keyFileSource: input.keyFileSource,
          lastPasswordMode: input.keyFileSource.kind === 'none' ? 'password' : 'no-password',
          biometricEnabled: false,
          isDefault: profiles.length === 0,
          hasCachedWebDavPassword,
          hasCachedRemoteKeyFile,
          syncMeta: {
            baseHash: download.hash,
            baseEtag: download.etag,
            localHash: download.hash,
            lastSyncedAt: now,
            state: 'clean',
          },
          createdAt: now,
          lastOpenedAt: null,
        };
        const next = await profileStore.upsertProfile(profile);
        setProfiles(next);
        setActiveProfileId(id);
        showToast('已添加 WebDAV 库', 'success');
        return profile;
      } finally {
        setBusyMessage(null);
      }
    },
    [crypto, profileStore, profiles.length, showToast, webdav],
  );

  const removeProfile = useCallback(
    async (profileId: string) => {
      if (activeProfile?.id === profileId) {
        lockVault(true);
      }
      const next = await profileStore.deleteProfile(profileId);
      setProfiles(next);
      setActiveProfileId(next[0]?.id ?? null);
      showToast('已移除密码库及其本地加密缓存与硬件密钥', 'info');
    },
    [activeProfile?.id, lockVault, profileStore, showToast],
  );

  const resolveKeyFileForProfile = useCallback(
    async (
      profile: VaultProfile,
      options: {
        overrideBytes?: Uint8Array;
        webdavPassword?: string;
        remoteKeyWebdavPassword?: string;
        cacheRemoteKey?: boolean;
        forceRemoteKeyRefresh?: boolean;
      },
    ): Promise<{ bytes: Uint8Array | undefined; fromCache: boolean }> => {
      if (options.overrideBytes) return { bytes: options.overrideBytes.slice(), fromCache: false };
      const src = profile.keyFileSource;
      if (src.kind === 'none') return { bytes: undefined, fromCache: false };

      if (src.kind === 'local-saf') {
        const nativeStorage = getNativeStorage();
        if (!nativeStorage) throw new Error('当前环境无法读取 Android SAF 本地密钥文件。');
        const b64 = await nativeStorage.readDocumentBase64(src.uri);
        return { bytes: fromBase64(b64), fromCache: false };
      }

      // 远程 WebDAV 密钥文件：优先毫秒级读取本机硬件 Keystore 加密缓存，仅在无缓存或显式刷新时联网拉取
      if (!options.forceRemoteKeyRefresh) {
        const cached = await profileStore.loadSealedRemoteKeyFile(profile.id).catch(() => null);
        if (cached) {
          return { bytes: cached, fromCache: true };
        }
      }

      const keyCreds: WebDavCredentials | undefined = src.useSameAuthAsVault
        ? profile.webdav?.username || options.webdavPassword
          ? { username: profile.webdav?.username ?? '', password: options.webdavPassword ?? '' }
          : undefined
        : src.username || options.remoteKeyWebdavPassword
          ? { username: src.username ?? '', password: options.remoteKeyWebdavPassword ?? '' }
          : undefined;

      try {
        const res = await webdav.getFile(src.url, null, {
          credentials: keyCreds,
          allowInsecureHttp: src.allowInsecureHttp ?? profile.webdav?.allowInsecureHttp,
          timeoutMs: 12_000,
        });
        if (res.kind === 'downloaded') {
          if (options.cacheRemoteKey) {
            await profileStore.saveSealedRemoteKeyFile(profile.id, res.data).catch(() => {});
          }
          return { bytes: res.data, fromCache: false };
        }
      } catch {
        // 回退尝试本地硬件加密缓存
      }

      const fallbackCached = await profileStore.loadSealedRemoteKeyFile(profile.id).catch(() => null);
      if (fallbackCached) return { bytes: fallbackCached, fromCache: true };
      throw new Error('无法拉取 WebDAV 远程密钥文件，且本地无硬件加密离线缓存，请检查网络或认证信息。');
    },
    [profileStore, webdav],
  );

  const loadVaultBytesForProfile = useCallback(
    async (
      profile: VaultProfile,
      webdavPassword?: string,
    ): Promise<{
      bytes: Uint8Array;
      updatedProfile: VaultProfile;
      deferRemoteSync: boolean;
      bytesHash?: string;
      nativeFileSource?: { readonly relativePath: string; readonly totalFileSize: number };
    }> => {
      // 零拷贝原生直读路径（WebDAV 离线缓存 + KDBX 4.x）：免 661KB+ 整库 Base64 往返与纯 JS SHA-256
      if (
        profile.sourceKind === 'webdav' &&
        profile.webdav &&
        typeof crypto.readPrivateKdbxHeaderAndHash === 'function' &&
        typeof crypto.decryptKdbx4FromPrivateFile === 'function'
      ) {
        const cacheRelPath = profileStore.getCachedVaultRelativePath(profile.id);
        const probe = await crypto.readPrivateKdbxHeaderAndHash(cacheRelPath).catch(() => null);
        if (probe && probe.major >= 4 && probe.headerAndCheckBytes) {
          return {
            bytes: probe.headerAndCheckBytes,
            updatedProfile: profile,
            deferRemoteSync: true,
            bytesHash: probe.sha256Hex,
            nativeFileSource: { relativePath: cacheRelPath, totalFileSize: probe.fileSize },
          };
        }
      }

      const cachedBytes = await profileStore.readCachedVaultBytes(profile.id);

      if (profile.sourceKind === 'local-saf' && profile.localSafUri) {
        const nativeStorage = getNativeStorage();
        if (nativeStorage) {
          try {
            const b64 = await nativeStorage.readDocumentBase64(profile.localSafUri);
            const diskBytes = fromBase64(b64);
            const diskHash = hashBytes(diskBytes, crypto);
            await profileStore.writeCachedVaultBytes(profile.id, diskBytes);
            const updated: VaultProfile = {
              ...profile,
              syncMeta: {
                ...profile.syncMeta,
                baseHash: diskHash,
                localHash: diskHash,
                lastSyncedAt: new Date().toISOString(),
                state: 'clean',
              },
            };
            return { bytes: diskBytes, updatedProfile: updated, deferRemoteSync: false, bytesHash: diskHash };
          } catch (err) {
            if (!cachedBytes) throw err;
          }
        }
      }

      if (profile.sourceKind === 'webdav' && profile.webdav) {
        // 缓存秒开：本地已有加密离线工作副本时立即返回解密，远端同步交由后台静默拉取与热刷新
        if (cachedBytes) {
          return { bytes: cachedBytes, updatedProfile: profile, deferRemoteSync: true };
        }

        // 首次打开或缓存缺失时再同步拉取初始副本
        const creds =
          profile.webdav.username || webdavPassword
            ? { username: profile.webdav.username, password: webdavPassword ?? '' }
            : undefined;
        const pulled = await pullWebDavVault({
          client: webdav,
          url: profile.webdav.url,
          syncMeta: profile.syncMeta,
          localBytes: null,
          credentials: creds,
          allowInsecureHttp: profile.webdav.allowInsecureHttp,
          timeoutMs: 15_000,
          crypto,
        });
        if (pulled.kind === 'fast-forward') {
          await profileStore.writeCachedVaultBytes(profile.id, pulled.remoteBytes);
          lastBgSyncCompletedAtRef.current.set(profile.id, getMonotonicNowMs());
          return {
            bytes: pulled.remoteBytes,
            updatedProfile: { ...profile, syncMeta: pulled.syncMeta },
            deferRemoteSync: false,
            bytesHash: pulled.syncMeta.localHash ?? undefined,
          };
        }
      }

      if (cachedBytes) {
        return { bytes: cachedBytes, updatedProfile: profile, deferRemoteSync: false };
      }
      throw new Error('找不到可读的 KDBX 数据库文件，请重新拉取或授权本地文件。');
    },
    [crypto, profileStore, webdav],
  );

  /**
   * 后台静默同步 / 解锁页预拉取 WebDAV：
   * - 同一库并发去重，不阻塞界面操作；
   * - 解锁前预拉取直接更新本地加密副本，让解锁瞬间读取最新数据；
   * - 解锁后检测到远端 fast-forward 时自动热刷新内存密码库并轻提示；
   * - 本地离线变更自动推送，双向改动立即进入冲突页绝不静默覆盖。
   */
  const syncWebDavInBackground = useCallback(
    async (
      profileId: string,
      options: { webdavPassword?: string; silent?: boolean; force?: boolean } = {},
    ): Promise<void> => {
      const existing = bgSyncInFlightRef.current.get(profileId);
      if (existing) {
        // 若正在进行预拉取且当前已解锁，给顶部徽标展示同步中状态并等待同一次请求完成
        if (vaultRef.current && activeProfileIdRef.current === profileId) {
          setBackgroundSyncing(true);
        }
        try {
          await existing;
        } finally {
          if (activeProfileIdRef.current === profileId && !bgSyncInFlightRef.current.has(profileId)) {
            setBackgroundSyncing(false);
          }
        }
        return;
      }

      const task = (async () => {
        const profile = profilesRef.current.find((p) => p.id === profileId);
        if (!profile || profile.sourceKind !== 'webdav' || !profile.webdav) return;

        const nowMs = getMonotonicNowMs();
        const lastCompleted = lastBgSyncCompletedAtRef.current.get(profileId);
        const cacheRelPath = profileStore.getCachedVaultRelativePath(profileId);
        if (!options.force && lastCompleted !== undefined && nowMs - lastCompleted < 10_000) {
          // 刚刚预拉取完成：先用原生 <1ms 哈希核对，仅当本地缓存确实新于当前会话时才热加载
          const probe =
            typeof crypto.readPrivateKdbxHeaderAndHash === 'function'
              ? await crypto.readPrivateKdbxHeaderAndHash(cacheRelPath).catch(() => null)
              : null;
          if (probe && unlockedBytesHashRef.current === probe.sha256Hex) {
            return;
          }
          const cachedBytes = await profileStore.readCachedVaultBytes(profileId);
          const cachedHash = probe?.sha256Hex ?? (cachedBytes ? hashBytes(cachedBytes, crypto) : null);
          if (
            cachedBytes &&
            cachedHash &&
            vaultRef.current &&
            activeProfileIdRef.current === profileId &&
            sessionSecretRef.current &&
            unlockedBytesHashRef.current !== cachedHash
          ) {
            const seqBefore = vaultMutationSeqRef.current;
            try {
              const { vault: freshVault } = await loadVaultWithEmptyPasswordProbe(
                cachedBytes,
                {
                  password: sessionSecretRef.current.password,
                  keyFile: sessionSecretRef.current.keyFile,
                  probeEmptyPasswordWithKeyFile: false,
                },
                crypto,
              );
              if (
                vaultMutationSeqRef.current === seqBefore &&
                vaultRef.current &&
                activeProfileIdRef.current === profileId
              ) {
                vaultRef.current.lock();
                vaultRef.current = freshVault;
                unlockedBytesHashRef.current = cachedHash;
                refreshVaultProjection(profileId, freshVault);
                if (!options.silent) {
                  showToast('已同步远端最新变更', 'success');
                }
              } else {
                freshVault.lock();
              }
            } catch {
              // 忽略预热刷新失败，保持现有已解锁会话
            }
          }
          return;
        }

        const sealedDav = await profileStore.loadSealedWebDavSecrets(profileId).catch(() => null);
        const davPwd =
          options.webdavPassword ?? sessionSecretRef.current?.webdavPassword ?? sealedDav?.vaultPassword;
        if (profile.webdav.username && !davPwd) {
          return;
        }
        const creds =
          profile.webdav.username || davPwd
            ? { username: profile.webdav.username, password: davPwd ?? '' }
            : undefined;

        const showSpinner = () => vaultRef.current !== null && activeProfileIdRef.current === profileId;
        if (showSpinner()) {
          setBackgroundSyncing(true);
        }

        const startMutationSeq = vaultMutationSeqRef.current;
        try {
          // 优先使用原生 <1ms 硬件 SHA-256 探测本地缓存，避免后台预拉取/检查把整库读进 Hermes JS 线程
          const probe =
            typeof crypto.readPrivateKdbxHeaderAndHash === 'function'
              ? await crypto.readPrivateKdbxHeaderAndHash(cacheRelPath).catch(() => null)
              : null;
          let localBytes: Uint8Array | null = probe ? null : await profileStore.readCachedVaultBytes(profileId);
          const ensureLocalBytes = async (): Promise<Uint8Array | null> => {
            if (localBytes) return localBytes;
            localBytes = await profileStore.readCachedVaultBytes(profileId);
            return localBytes;
          };

          const pulled = await pullWebDavVault({
            client: webdav,
            url: profile.webdav.url,
            syncMeta: profile.syncMeta,
            localBytes,
            localHashOverride: probe?.sha256Hex ?? null,
            credentials: creds,
            allowInsecureHttp: profile.webdav.allowInsecureHttp,
            timeoutMs: 10_000,
            crypto,
          });

          const latestProfile = profilesRef.current.find((p) => p.id === profileId) ?? profile;

          if (pulled.kind === 'conflict') {
            const bytesForConflict = await ensureLocalBytes();
            if (!bytesForConflict) return;
            const next = await profileStore.upsertProfile({ ...latestProfile, syncMeta: pulled.syncMeta });
            setProfiles(next);
            if (vaultRef.current && activeProfileIdRef.current === profileId) {
              setConflict({
                profileId,
                localBytes: bytesForConflict,
                remoteBytes: pulled.remoteBytes,
                remoteHash: pulled.remoteHash,
                remoteEtag: pulled.remoteEtag,
              });
              showToast('检测到 WebDAV 远端冲突，请选择合并方式', 'warning');
            }
            lastBgSyncCompletedAtRef.current.set(profileId, getMonotonicNowMs());
            return;
          }

          if (pulled.kind === 'local-ahead') {
            const bytesToPush = await ensureLocalBytes();
            if (!bytesToPush) return;
            // 若期间用户正在保存新的本地修改，交由保存流程统一推送
            if (vaultMutationSeqRef.current !== startMutationSeq) return;
            const pushed = await pushWebDavVault({
              client: webdav,
              url: latestProfile.webdav!.url,
              localBytes: bytesToPush,
              syncMeta: pulled.syncMeta,
              credentials: creds,
              allowInsecureHttp: latestProfile.webdav!.allowInsecureHttp,
              crypto,
            });
            const next = await profileStore.upsertProfile({ ...latestProfile, syncMeta: pushed.syncMeta });
            setProfiles(next);
            if (pushed.kind === 'conflict' && pushed.remoteBytes && pushed.remoteHash) {
              if (vaultRef.current && activeProfileIdRef.current === profileId) {
                setConflict({
                  profileId,
                  localBytes: bytesToPush,
                  remoteBytes: pushed.remoteBytes,
                  remoteHash: pushed.remoteHash,
                  remoteEtag: pushed.remoteEtag ?? null,
                });
                showToast('检测到 WebDAV 远端冲突，请选择合并方式', 'warning');
              }
            } else if (vaultRef.current && activeProfileIdRef.current === profileId && !options.silent) {
              showToast('离线修改已自动同步到 WebDAV', 'success');
            }
            lastBgSyncCompletedAtRef.current.set(profileId, getMonotonicNowMs());
            return;
          }

          if (pulled.kind === 'fast-forward') {
            // 仅当期间未发生新的本地修改时写入远端快进副本（锁库态仍安全更新本地缓存供下次秒开）
            if (vaultRef.current && vaultMutationSeqRef.current !== startMutationSeq) {
              return;
            }
            await profileStore.writeCachedVaultBytes(profileId, pulled.remoteBytes);
            const next = await profileStore.upsertProfile({ ...latestProfile, syncMeta: pulled.syncMeta });
            setProfiles(next);
            lastBgSyncCompletedAtRef.current.set(profileId, getMonotonicNowMs());

            const isStillUnlockedTarget =
              vaultRef.current !== null &&
              activeProfileIdRef.current === profileId &&
              sessionSecretRef.current !== null;
            if (isStillUnlockedTarget && unlockedBytesHashRef.current !== pulled.syncMeta.localHash) {
              try {
                const { vault: freshVault } = await loadVaultWithEmptyPasswordProbe(
                  pulled.remoteBytes,
                  {
                    password: sessionSecretRef.current!.password,
                    keyFile: sessionSecretRef.current!.keyFile,
                    probeEmptyPasswordWithKeyFile: false,
                  },
                  crypto,
                );
                if (
                  vaultRef.current &&
                  activeProfileIdRef.current === profileId &&
                  vaultMutationSeqRef.current === startMutationSeq
                ) {
                  vaultRef.current.lock();
                  vaultRef.current = freshVault;
                  unlockedBytesHashRef.current = pulled.syncMeta.localHash;
                  refreshVaultProjection(profileId, freshVault);
                  showToast('已同步远端最新变更', 'success');
                } else {
                  freshVault.lock();
                }
              } catch {
                showToast('远端主密码或密钥文件可能已变更，请重新解锁以同步', 'warning');
              }
            }
            return;
          }

          // up-to-date
          const next = await profileStore.upsertProfile({ ...latestProfile, syncMeta: pulled.syncMeta });
          setProfiles(next);
          lastBgSyncCompletedAtRef.current.set(profileId, getMonotonicNowMs());
        } catch {
          // 后台同步遇到离线/弱网超时静默保留本地缓存，不打断用户操作
        } finally {
          if (activeProfileIdRef.current === profileId) {
            setBackgroundSyncing(false);
          }
        }
      })();

      bgSyncInFlightRef.current.set(profileId, task);
      try {
        await task;
      } finally {
        if (bgSyncInFlightRef.current.get(profileId) === task) {
          bgSyncInFlightRef.current.delete(profileId);
        }
      }
    },
    [crypto, profileStore, refreshVaultProjection, showToast, webdav],
  );

  // 解锁页自动预拉取：用户按指纹或输密码的 1~3 秒空档提前静默检查远端更新，兼顾秒开与最新数据
  useEffect(() => {
    bgSyncHandlerRef.current = syncWebDavInBackground;
  }, [syncWebDavInBackground]);

  useEffect(() => {
    if (!ready || isUnlocked) return;
    if (!activeProfile || activeProfile.sourceKind !== 'webdav' || !activeProfile.hasCachedWebDavPassword) return;
    void syncWebDavInBackground(activeProfile.id, { silent: true });
  }, [activeProfile, isUnlocked, ready, syncWebDavInBackground]);

  const unlockVault = useCallback(
    async (input: UnlockAttemptInput) => {
      const profile = profilesRef.current.find((p) => p.id === input.profileId);
      if (!profile) throw new Error('未找到指定的密码库配置。');

      setBusyMessage('正在解密 KDBX 密码库…');
      try {
        const sealedDav = await profileStore.loadSealedWebDavSecrets(profile.id).catch(() => null);
        const effectiveDavPwd = input.webdavPassword ?? sealedDav?.vaultPassword;
        const effectiveKeyDavPwd = input.remoteKeyWebdavPassword ?? sealedDav?.remoteKeyPassword;

        const [{ bytes, updatedProfile, deferRemoteSync, bytesHash, nativeFileSource }, initialKeyResult] =
          await Promise.all([
            loadVaultBytesForProfile(profile, effectiveDavPwd),
            resolveKeyFileForProfile(profile, {
              overrideBytes: input.overrideKeyFileBytes,
              webdavPassword: effectiveDavPwd,
              remoteKeyWebdavPassword: effectiveKeyDavPwd,
              cacheRemoteKey: input.rememberSecretsInKeystore ?? true,
            }),
          ]);

        let activeKeyFileBytes = initialKeyResult.bytes;
        let unlockedResult: Awaited<ReturnType<typeof loadVaultWithEmptyPasswordProbe>>;
        try {
          unlockedResult = await loadVaultWithEmptyPasswordProbe(
            bytes,
            {
              password: input.password,
              keyFile: activeKeyFileBytes,
              probeEmptyPasswordWithKeyFile: input.probeEmptyPasswordWithKeyFile ?? true,
              precomputedTransformedKey: input.precomputedTransformedKey,
              nativeFileSource,
            },
            crypto,
          );
        } catch (err) {
          // 若使用本地缓存的远程密钥文件解密失败，自动回源刷新一次远程密钥后重试
          if (initialKeyResult.fromCache && profile.keyFileSource.kind === 'webdav') {
            const refreshedKey = await resolveKeyFileForProfile(profile, {
              webdavPassword: effectiveDavPwd,
              remoteKeyWebdavPassword: effectiveKeyDavPwd,
              cacheRemoteKey: input.rememberSecretsInKeystore ?? true,
              forceRemoteKeyRefresh: true,
            }).catch(() => null);
            if (refreshedKey?.bytes) {
              wipeBytes(activeKeyFileBytes);
              activeKeyFileBytes = refreshedKey.bytes;
              unlockedResult = await loadVaultWithEmptyPasswordProbe(
                bytes,
                {
                  password: input.password,
                  keyFile: activeKeyFileBytes,
                  probeEmptyPasswordWithKeyFile: input.probeEmptyPasswordWithKeyFile ?? true,
                  nativeFileSource,
                },
                crypto,
              );
            } else {
              throw err;
            }
          } else {
            throw err;
          }
        }

        const { vault, resolvedPasswordMode } = unlockedResult;
        const resolvedPassword =
          resolvedPasswordMode === 'no-password'
            ? null
            : resolvedPasswordMode === 'empty-password'
              ? ''
              : input.password;

        let cachedDavPwd = updatedProfile.hasCachedWebDavPassword;
        let cachedRemoteKey = updatedProfile.hasCachedRemoteKeyFile;

        if (input.rememberSecretsInKeystore && (effectiveDavPwd || effectiveKeyDavPwd)) {
          const saved = await profileStore
            .saveSealedWebDavSecrets(profile.id, {
              vaultPassword: effectiveDavPwd,
              remoteKeyPassword: effectiveKeyDavPwd,
            })
            .then(() => true)
            .catch(() => false);
          if (saved) cachedDavPwd = true;
        }
        if (profile.keyFileSource.kind === 'webdav' && activeKeyFileBytes && (input.rememberSecretsInKeystore ?? true)) {
          cachedRemoteKey = true;
        }

        const latestBeforeSave = profilesRef.current.find((p) => p.id === profile.id) ?? updatedProfile;
        const finalizedProfile: VaultProfile = {
          ...latestBeforeSave,
          syncMeta: deferRemoteSync ? latestBeforeSave.syncMeta : updatedProfile.syncMeta,
          hasCachedWebDavPassword: cachedDavPwd,
          hasCachedRemoteKeyFile: cachedRemoteKey,
          lastPasswordMode: resolvedPasswordMode,
          lastOpenedAt: new Date().toISOString(),
        };
        const nextProfiles = await profileStore.upsertProfile(finalizedProfile);
        setProfiles(nextProfiles);
        setActiveProfileId(profile.id);
        activeProfileIdRef.current = profile.id;

        vaultRef.current?.lock();
        vaultRef.current = vault;
        unlockedBytesHashRef.current = bytesHash ?? hashBytes(bytes, crypto);
        sessionSecretRef.current = {
          password: resolvedPassword,
          keyFile: activeKeyFileBytes?.slice(),
          webdavPassword: effectiveDavPwd,
          remoteKeyWebdavPassword: effectiveKeyDavPwd,
        };
        wipeBytes(activeKeyFileBytes);

        setIsUnlocked(true);
        refreshVaultProjection(profile.id, vault);

        // 秒开后立即在后台接续或发起 WebDAV 静默同步，不阻塞主界面
        if (deferRemoteSync) {
          void syncWebDavInBackground(profile.id, { webdavPassword: effectiveDavPwd });
        }
      } finally {
        setBusyMessage(null);
      }
    },
    [
      crypto,
      loadVaultBytesForProfile,
      profileStore,
      refreshVaultProjection,
      resolveKeyFileForProfile,
      syncWebDavInBackground,
    ],
  );

  const unlockWithBiometric = useCallback(
    async (profileId: string) => {
      const profile = profiles.find((p) => p.id === profileId);
      if (!profile) throw new Error('未找到密码库配置。');
      const secret = await runWithAutoLockSuspended(() =>
        profileStore.unsealBiometricUnlock(profile.id, profile.name),
      );
      const keyBytes = secret.keyFileB64 ? fromBase64(secret.keyFileB64) : undefined;
      const precomputedKey =
        secret.cachedKdfFingerprint && secret.cachedTransformedKeyB64
          ? {
              kdfFingerprint: secret.cachedKdfFingerprint,
              key: fromBase64(secret.cachedTransformedKeyB64),
            }
          : undefined;
      try {
        await unlockVault({
          profileId: profile.id,
          password: secret.password,
          probeEmptyPasswordWithKeyFile: false,
          overrideKeyFileBytes: keyBytes,
          webdavPassword: secret.webdavPassword,
          remoteKeyWebdavPassword: secret.remoteKeyWebdavPassword,
          precomputedTransformedKey: precomputedKey,
          // 已启用生物识别的库由强生物封包承接全部凭据，不再重复写入普通设备密钥
          rememberSecretsInKeystore: false,
        });
      } finally {
        wipeBytes(keyBytes);
        wipeBytes(precomputedKey?.key);
      }
    },
    [profileStore, profiles, runWithAutoLockSuspended, unlockVault],
  );

  const enableBiometricForActiveVault = useCallback(async () => {
    if (!activeProfile || !sessionSecretRef.current) {
      throw new Error('请先解锁密码库后再启用生物识别。');
    }
    const kdfCache = vaultRef.current?.exportBiometricKdfCache?.() ?? null;
    try {
      const { strongBox } = await runWithAutoLockSuspended(() =>
        profileStore.enableBiometricUnlock(activeProfile.id, activeProfile.name, {
          password: sessionSecretRef.current!.password,
          keyFileB64: sessionSecretRef.current!.keyFile
            ? toBase64(sessionSecretRef.current!.keyFile)
            : undefined,
          webdavPassword: sessionSecretRef.current!.webdavPassword,
          remoteKeyWebdavPassword: sessionSecretRef.current!.remoteKeyWebdavPassword,
          cachedKdfFingerprint: kdfCache?.kdfFingerprint,
          cachedTransformedKeyB64: kdfCache ? toBase64(kdfCache.key) : undefined,
        }),
      );
      const updated: VaultProfile = {
        ...activeProfile,
        biometricEnabled: true,
        biometricStrongBox: strongBox,
      };
      const next = await profileStore.upsertProfile(updated);
      setProfiles(next);
      showToast(
        strongBox ? '已启用 StrongBox 极速生物识别' : '已启用极速生物识别',
        'success',
      );
    } finally {
      wipeBytes(kdfCache?.key);
    }
  }, [activeProfile, profileStore, runWithAutoLockSuspended, showToast]);

  const disableBiometricForActiveVault = useCallback(async () => {
    if (!activeProfile) return;
    await profileStore.disableBiometricUnlock(activeProfile.id);
    const updated: VaultProfile = { ...activeProfile, biometricEnabled: false, biometricStrongBox: false };
    const next = await profileStore.upsertProfile(updated);
    setProfiles(next);
    showToast('已关闭生物识别', 'info');
  }, [activeProfile, profileStore, showToast]);

  /** 持久化编辑变更：先在事务副本加密并完成落盘，成功后再原子替换主会话，杜绝异常锁死 */
  const persistVaultMutation = useCallback(
    async (mutator: (draft: VaultModel) => void) => {
      const currentVault = vaultRef.current;
      if (!currentVault || !activeProfile) {
        throw new Error('密码库已锁定，无法保存更改。');
      }
      const draft = currentVault.fork();
      let committed = false;
      try {
        mutator(draft);
        const bytes = await draft.serialize();
        await profileStore.writeCachedVaultBytes(activeProfile.id, bytes);
        const localHash = hashBytes(bytes, crypto);

        let nextSyncMeta: VaultSyncMeta = {
          ...activeProfile.syncMeta,
          localHash,
          state: 'dirty',
        };

        if (activeProfile.sourceKind === 'local-saf' && activeProfile.localSafUri) {
          const nativeStorage = getNativeStorage();
          if (nativeStorage) {
            await nativeStorage.writeDocumentBase64(activeProfile.localSafUri, toBase64(bytes));
            nextSyncMeta = {
              baseHash: localHash,
              baseEtag: null,
              localHash,
              lastSyncedAt: new Date().toISOString(),
              state: 'clean',
            };
          }
        } else if (activeProfile.sourceKind === 'webdav' && activeProfile.webdav) {
          try {
            const davPwd = sessionSecretRef.current?.webdavPassword;
            const creds =
              activeProfile.webdav.username || davPwd
                ? { username: activeProfile.webdav.username, password: davPwd ?? '' }
                : undefined;
            const pushed = await pushWebDavVault({
              client: webdav,
              url: activeProfile.webdav.url,
              localBytes: bytes,
              syncMeta: activeProfile.syncMeta,
              credentials: creds,
              allowInsecureHttp: activeProfile.webdav.allowInsecureHttp,
              crypto,
            });
            nextSyncMeta = pushed.syncMeta;
            if (pushed.kind === 'conflict' && pushed.remoteBytes && pushed.remoteHash) {
              setConflict({
                profileId: activeProfile.id,
                localBytes: bytes,
                remoteBytes: pushed.remoteBytes,
                remoteHash: pushed.remoteHash,
                remoteEtag: pushed.remoteEtag ?? null,
              });
              showToast('检测到 WebDAV 远端冲突，已保护本地修改，请决定合并方式', 'warning');
            }
          } catch {
            // 网络不可用：已安全落盘到本地加密工作副本
            nextSyncMeta = { ...nextSyncMeta, state: 'offline-dirty' };
            showToast('离线已保存在本机加密副本，连网后请同步至 WebDAV', 'warning');
          }
        }

        const updatedProfile: VaultProfile = { ...activeProfile, syncMeta: nextSyncMeta };
        const nextProfiles = await profileStore.upsertProfile(updatedProfile);

        // 仅在全部落盘步骤成功后再原子切换主会话，确保异常时旧会话保持可用
        vaultMutationSeqRef.current += 1;
        unlockedBytesHashRef.current = localHash;
        if (activeProfile.sourceKind === 'webdav' && nextSyncMeta.state === 'clean') {
          lastBgSyncCompletedAtRef.current.set(activeProfile.id, getMonotonicNowMs());
        }
        currentVault.lock();
        vaultRef.current = draft;
        committed = true;

        setProfiles(nextProfiles);
        refreshVaultProjection(activeProfile.id, draft);
      } catch (err) {
        if (!committed) {
          draft.lock();
        }
        throw err;
      }
    },
    [activeProfile, crypto, profileStore, refreshVaultProjection, showToast, webdav],
  );

  const getEntryDetail = useCallback((entryId: string): VaultEntry => {
    if (!vaultRef.current) throw new Error('密码库已锁定。');
    return vaultRef.current.getEntry(entryId);
  }, []);

  const readEntryField = useCallback((entryId: string, key: string): string => {
    if (!vaultRef.current) throw new Error('密码库已锁定。');
    return vaultRef.current.readField(entryId, key);
  }, []);

  const readEntryTotp = useCallback((entryId: string): TotpConfig | null => {
    if (!vaultRef.current) return null;
    return vaultRef.current.readTotpConfig(entryId);
  }, []);

  const readHistoryEntry = useCallback((entryId: string, historyIndex: number): VaultHistoryDetail => {
    if (!vaultRef.current) throw new Error('密码库已锁定。');
    return vaultRef.current.readHistoryEntry(entryId, historyIndex);
  }, []);

  const restoreHistorySnapshot = useCallback(
    async (entryId: string, historyIndex: number) => {
      await persistVaultMutation((draft) => {
        draft.restoreHistorySnapshot(entryId, historyIndex);
      });
      showToast('已恢复所选历史版本', 'success');
    },
    [persistVaultMutation, showToast],
  );

  const upsertEntry = useCallback(
    async (input: VaultEntryInput): Promise<VaultEntrySummary> => {
      let saved!: VaultEntrySummary;
      await persistVaultMutation((draft) => {
        saved = draft.upsertEntry(input);
      });
      showToast('已保存', 'success');
      return saved;
    },
    [persistVaultMutation, showToast],
  );

  const deleteEntry = useCallback(
    async (entryId: string, permanent = false) => {
      await persistVaultMutation((draft) => {
        draft.deleteEntry(entryId, { permanent });
      });
      showToast(permanent ? '已永久删除' : '已移入回收站', 'info');
    },
    [persistVaultMutation, showToast],
  );

  const restoreEntry = useCallback(
    async (entryId: string, targetGroupId?: string) => {
      await persistVaultMutation((draft) => {
        draft.restoreEntry(entryId, targetGroupId);
      });
      showToast('已恢复', 'success');
    },
    [persistVaultMutation, showToast],
  );

  const upsertGroup = useCallback(
    async (input: VaultGroupInput): Promise<VaultGroup> => {
      let saved!: VaultGroup;
      await persistVaultMutation((draft) => {
        saved = draft.upsertGroup(input);
      });
      showToast('分组已保存', 'success');
      return saved;
    },
    [persistVaultMutation, showToast],
  );

  const deleteGroup = useCallback(
    async (groupId: string, permanent = false) => {
      await persistVaultMutation((draft) => {
        draft.deleteGroup(groupId, { permanent });
      });
      showToast(permanent ? '分组已永久删除' : '分组已移入回收站', 'info');
    },
    [persistVaultMutation, showToast],
  );

  const emptyRecycleBin = useCallback(async (): Promise<number> => {
    let count = 0;
    await persistVaultMutation((draft) => {
      count = draft.emptyRecycleBin();
    });
    showToast(count > 0 ? `已永久清空 ${count} 项回收站内容` : '回收站为空', 'info');
    return count;
  }, [persistVaultMutation, showToast]);

  const addAttachment = useCallback(
    async (entryId: string, name: string, data: Uint8Array) => {
      await persistVaultMutation((draft) => {
        draft.addAttachment(entryId, name, data);
      });
      showToast(`已添加附件：${name}`, 'success');
    },
    [persistVaultMutation, showToast],
  );

  const removeAttachment = useCallback(
    async (entryId: string, attachmentId: string) => {
      await persistVaultMutation((draft) => {
        draft.removeAttachment(entryId, attachmentId);
      });
      showToast('附件已删除并回收加密存储空间', 'info');
    },
    [persistVaultMutation, showToast],
  );

  const exportAttachment = useCallback(
    async (entryId: string, attachmentId: string, fileName: string) => {
      if (!vaultRef.current) throw new Error('密码库已锁定。');
      const nativeStorage = getNativeStorage();
      if (!nativeStorage) throw new Error('当前环境不支持导出附件。');
      const bytes = vaultRef.current.readAttachment(entryId, attachmentId);
      const handle = await runWithAutoLockSuspended(() => nativeStorage.createDocument(fileName));
      await nativeStorage.writeDocumentBase64(handle.uri, toBase64(bytes));
      wipeBytes(bytes);
      showToast(`已导出：${handle.displayName}`, 'success');
    },
    [runWithAutoLockSuspended, showToast],
  );

  const getVaultCryptoSettings = useCallback((): VaultCryptoSettings | null => {
    if (!vaultRef.current || vaultRef.current.locked) return null;
    return vaultRef.current.getCryptoSettings();
  }, []);

  const updateVaultCryptoSettings = useCallback(
    async (patch: VaultCryptoSettingsPatch) => {
      setBusyMessage('正在重新加密密码库安全参数…');
      try {
        await persistVaultMutation((draft) => {
          draft.updateCryptoSettings(patch);
        });
        showToast('安全参数已更新并重新加密', 'success');
      } finally {
        setBusyMessage(null);
      }
    },
    [persistVaultMutation, showToast],
  );

  const changeVaultMasterPassword = useCallback(
    async (newPassword: string | null) => {
      if (!activeProfile || !sessionSecretRef.current) {
        throw new Error('密码库已锁定。');
      }
      if (newPassword === null && !sessionSecretRef.current.keyFile) {
        throw new Error('当前密码库未配置密钥文件，无法移除主密码。');
      }
      setBusyMessage('正在使用新主凭据重新加密密码库…');
      try {
        const nextCreds: VaultCredentials = {
          password: newPassword,
          keyFile: sessionSecretRef.current.keyFile,
        };
        await persistVaultMutation((draft) => {
          draft.changeCredentials(nextCreds);
        });
        sessionSecretRef.current = {
          ...sessionSecretRef.current,
          password: newPassword,
        };
        const nextMode: PasswordMode =
          newPassword === null ? 'no-password' : newPassword === '' ? 'empty-password' : 'password';

        // 修改主密码后吊销旧生物识别封包，要求用户按新凭据重新开启，避免解出过期密码
        if (activeProfile.biometricEnabled) {
          await profileStore.disableBiometricUnlock(activeProfile.id).catch(() => {});
        }
        const latestProfiles = await profileStore.listProfiles();
        const latest = latestProfiles.find((p) => p.id === activeProfile.id) ?? activeProfile;
        const updated = await profileStore.upsertProfile({
          ...latest,
          lastPasswordMode: nextMode,
          biometricEnabled: false,
          biometricStrongBox: false,
        });
        setProfiles(updated);
        showToast(
          activeProfile.biometricEnabled
            ? '主密码已修改（请重新启用生物识别）'
            : '主密码已修改并重新加密',
          'success',
        );
      } finally {
        setBusyMessage(null);
      }
    },
    [activeProfile, persistVaultMutation, profileStore, showToast],
  );

  const exportVaultBackup = useCallback(async () => {
    if (!vaultRef.current || !activeProfile) throw new Error('密码库已锁定。');
    const nativeStorage = getNativeStorage();
    if (!nativeStorage) throw new Error('当前环境不支持 SAF 导出备份。');
    setBusyMessage('正在导出加密 .kdbx 备份…');
    try {
      const bytes = await vaultRef.current.serialize();
      const stamp = new Date().toISOString().slice(0, 10);
      const handle = await runWithAutoLockSuspended(() =>
        nativeStorage.createDocument(`${activeProfile.name}-backup-${stamp}.kdbx`),
      );
      await nativeStorage.writeDocumentBase64(handle.uri, toBase64(bytes));
      showToast(`已导出备份：${handle.displayName}`, 'success');
    } finally {
      setBusyMessage(null);
    }
  }, [activeProfile, runWithAutoLockSuspended, showToast]);

  const syncActiveVault = useCallback(
    async (overrideWebDavPassword?: string) => {
      if (!activeProfile) return;
      if (activeProfile.sourceKind !== 'webdav' || !activeProfile.webdav) {
        showToast('当前为本地 SAF 密码库，所有修改均已直接回写本地文件', 'info');
        return;
      }
      setBusyMessage('正在与 WebDAV 同步…');
      try {
        const localBytes = await profileStore.readCachedVaultBytes(activeProfile.id);
        const davPwd = overrideWebDavPassword ?? sessionSecretRef.current?.webdavPassword;
        const creds =
          activeProfile.webdav.username || davPwd
            ? { username: activeProfile.webdav.username, password: davPwd ?? '' }
            : undefined;

        const pulled = await pullWebDavVault({
          client: webdav,
          url: activeProfile.webdav.url,
          syncMeta: activeProfile.syncMeta,
          localBytes,
          credentials: creds,
          allowInsecureHttp: activeProfile.webdav.allowInsecureHttp,
          crypto,
        });

        if (pulled.kind === 'conflict' && localBytes) {
          setConflict({
            profileId: activeProfile.id,
            localBytes,
            remoteBytes: pulled.remoteBytes,
            remoteHash: pulled.remoteHash,
            remoteEtag: pulled.remoteEtag,
          });
          const next = await profileStore.upsertProfile({ ...activeProfile, syncMeta: pulled.syncMeta });
          setProfiles(next);
          showToast('远端与本地均发生变更，请选择冲突处理方式', 'warning');
          return;
        }

        if (pulled.kind === 'local-ahead' && localBytes) {
          const pushed = await pushWebDavVault({
            client: webdav,
            url: activeProfile.webdav.url,
            localBytes,
            syncMeta: pulled.syncMeta,
            credentials: creds,
            allowInsecureHttp: activeProfile.webdav.allowInsecureHttp,
            crypto,
          });
          const next = await profileStore.upsertProfile({ ...activeProfile, syncMeta: pushed.syncMeta });
          setProfiles(next);
          if (pushed.kind === 'conflict' && pushed.remoteBytes && pushed.remoteHash) {
            setConflict({
              profileId: activeProfile.id,
              localBytes,
              remoteBytes: pushed.remoteBytes,
              remoteHash: pushed.remoteHash,
              remoteEtag: pushed.remoteEtag ?? null,
            });
          } else {
            lastBgSyncCompletedAtRef.current.set(activeProfile.id, getMonotonicNowMs());
            showToast('本地更改已成功推送到 WebDAV', 'success');
          }
          return;
        }

        if (pulled.kind === 'fast-forward') {
          await profileStore.writeCachedVaultBytes(activeProfile.id, pulled.remoteBytes);
          const next = await profileStore.upsertProfile({ ...activeProfile, syncMeta: pulled.syncMeta });
          setProfiles(next);
          if (sessionSecretRef.current) {
            const { vault } = await loadVaultWithEmptyPasswordProbe(
              pulled.remoteBytes,
              {
                password: sessionSecretRef.current.password,
                keyFile: sessionSecretRef.current.keyFile,
                probeEmptyPasswordWithKeyFile: false,
              },
              crypto,
            );
            vaultRef.current?.lock();
            vaultRef.current = vault;
            unlockedBytesHashRef.current = pulled.syncMeta.localHash;
            refreshVaultProjection(activeProfile.id, vault);
          }
          lastBgSyncCompletedAtRef.current.set(activeProfile.id, getMonotonicNowMs());
          showToast('已从 WebDAV 拉取最新版本并刷新密码库', 'success');
          return;
        }

        const next = await profileStore.upsertProfile({ ...activeProfile, syncMeta: pulled.syncMeta });
        setProfiles(next);
        lastBgSyncCompletedAtRef.current.set(activeProfile.id, getMonotonicNowMs());
        showToast('密码库已是最新状态', 'success');
      } finally {
        setBusyMessage(null);
      }
    },
    [activeProfile, crypto, profileStore, refreshVaultProjection, showToast, webdav],
  );

  const resolveConflict = useCallback(
    async (resolution: ConflictResolution) => {
      if (!conflict || !activeProfile || !activeProfile.webdav) return;
      setBusyMessage('正在执行冲突解决策略…');
      try {
        const davPwd = sessionSecretRef.current?.webdavPassword;
        const creds =
          activeProfile.webdav.username || davPwd
            ? { username: activeProfile.webdav.username, password: davPwd ?? '' }
            : undefined;
        const resolved = await resolveWebDavConflict({
          resolution,
          client: webdav,
          url: activeProfile.webdav.url,
          localBytes: conflict.localBytes,
          remoteBytes: conflict.remoteBytes,
          remoteHash: conflict.remoteHash,
          remoteEtag: conflict.remoteEtag,
          syncMeta: activeProfile.syncMeta,
          credentials: creds,
          allowInsecureHttp: activeProfile.webdav.allowInsecureHttp,
          crypto,
          exportRecoveryCopy: async (localBytes) => {
            const nativeStorage = getNativeStorage();
            if (!nativeStorage) {
              throw new Error('当前环境不支持 SAF 导出恢复副本。');
            }
            const handle = await runWithAutoLockSuspended(() =>
              nativeStorage.createDocument(`${activeProfile.name}-recovery-${Date.now()}.kdbx`),
            );
            await nativeStorage.writeDocumentBase64(handle.uri, toBase64(localBytes));
          },
          mergeVaults: async (localBytes, remoteBytes) => {
            if (!sessionSecretRef.current) {
              throw new Error('缺少当前解锁凭据，无法执行条目级智能合并。');
            }
            const { vault: localModel } = await loadVaultWithEmptyPasswordProbe(
              localBytes,
              {
                password: sessionSecretRef.current.password,
                keyFile: sessionSecretRef.current.keyFile,
                probeEmptyPasswordWithKeyFile: false,
              },
              crypto,
            );
            const { vault: remoteModel } = await loadVaultWithEmptyPasswordProbe(
              remoteBytes,
              {
                password: sessionSecretRef.current.password,
                keyFile: sessionSecretRef.current.keyFile,
                probeEmptyPasswordWithKeyFile: false,
              },
              crypto,
            );
            try {
              localModel.mergeWith(remoteModel);
              return await localModel.serialize();
            } finally {
              localModel.lock();
              remoteModel.lock();
            }
          },
        });

        // 若采用远端版本，先验证远端库能正常加载，防止远端已改主密码时误覆写本地缓存
        let reloadedVault: VaultModel | null = null;
        if (resolution !== 'keep-local-overwrite-remote' && sessionSecretRef.current) {
          const { vault } = await loadVaultWithEmptyPasswordProbe(
            resolved.activeBytes,
            {
              password: sessionSecretRef.current.password,
              keyFile: sessionSecretRef.current.keyFile,
              probeEmptyPasswordWithKeyFile: false,
            },
            crypto,
          );
          reloadedVault = vault;
        }

        await profileStore.writeCachedVaultBytes(activeProfile.id, resolved.activeBytes);
        const next = await profileStore.upsertProfile({ ...activeProfile, syncMeta: resolved.syncMeta });
        setProfiles(next);
        setConflict(null);

        if (reloadedVault) {
          vaultRef.current?.lock();
          vaultRef.current = reloadedVault;
          refreshVaultProjection(activeProfile.id, reloadedVault);
        }
        showToast('同步冲突已解决并对齐版本', 'success');
      } finally {
        setBusyMessage(null);
      }
    },
    [activeProfile, conflict, crypto, profileStore, refreshVaultProjection, runWithAutoLockSuspended, showToast, webdav],
  );

  const copySensitive = useCallback(
    async (value: string, label: string) => {
      const copied = await copySecretSafely(value, label, securityPrefs.clipboardClearMs);
      if (copied) {
        const secs = Math.round(securityPrefs.clipboardClearMs / 1000);
        showToast(secs > 0 ? `已复制 · ${secs}s 后清除` : '已复制', 'success');
      } else {
        showToast('无法写入剪贴板', 'warning');
      }
    },
    [securityPrefs.clipboardClearMs, showToast],
  );

  const updateSecurityPrefs = useCallback(
    async (patch: Partial<SecurityPreferences>) => {
      const next: SecurityPreferences = { ...securityPrefsRef.current, ...patch };
      securityPrefsRef.current = next;
      setSecurityPrefs(next);

      await profileStore
        .saveAppPreferences({
          ...next,
          themeMode: themeModeRef.current,
        })
        .catch(() => {});

      const nativeStorage = getNativeStorage();
      if (nativeStorage && patch.secureScreenEnabled !== undefined) {
        await nativeStorage.setSecureScreen(patch.secureScreenEnabled).catch(() => {});
      }
      if (patch.autoLockTimeoutMs !== undefined) {
        await configureNativeAutofillAutoLock(patch.autoLockTimeoutMs).catch(() => {});
      }
      if (patch.autofillSyncEnabled === false) {
        await clearNativeAutofillSession().catch(() => {});
      } else if (
        patch.autofillSyncEnabled === true &&
        autofillEnabledRef.current &&
        activeProfile &&
        vaultRef.current
      ) {
        await pushUnlockedVaultToAutofill(activeProfile.id, vaultRef.current).catch(() => {});
      }
    },
    [activeProfile, profileStore],
  );

  const setThemeMode = useCallback(
    (nextMode: ThemeMode) => {
      themeModeRef.current = nextMode;
      setThemeModeState(nextMode);
      profileStore
        .saveAppPreferences({
          ...securityPrefsRef.current,
          themeMode: nextMode,
        })
        .catch(() => {});
    },
    [profileStore],
  );

  const openAutofillSettings = useCallback(async () => {
    const nativeStorage = getNativeStorage();
    if (!nativeStorage) {
      showToast('仅 Android 真机/模拟器支持打开系统自动填充设置', 'warning');
      return;
    }
    await nativeStorage.openAutofillSettings();
  }, [showToast]);

  const dismissConflict = useCallback(() => setConflict(null), []);
  const dismissPendingAutofillSave = useCallback(() => setPendingAutofillSave(null), []);

  const value: VaultCoordinatorValue = {
    ready,
    busyMessage,
    backgroundSyncing,
    profiles,
    defaultProfile,
    activeProfile,
    autoUnlockNonce,
    isUnlocked,
    vaultRevision,
    vaultMeta,
    groups,
    entries,
    biometricCapability,
    autofillEnabled,
    pendingAutofillSave,
    conflict,
    securityPrefs,
    themeMode,
    toast,
    crypto,
    selectProfile,
    setDefaultProfile,
    addLocalSafVault,
    createNewLocalVault,
    addWebDavVault,
    removeProfile,
    browseWebDavDirectory,
    unlockVault,
    unlockWithBiometric,
    lockVault,
    enableBiometricForActiveVault,
    disableBiometricForActiveVault,
    getEntryDetail,
    readEntryField,
    readEntryTotp,
    readHistoryEntry,
    restoreHistorySnapshot,
    upsertEntry,
    deleteEntry,
    restoreEntry,
    upsertGroup,
    deleteGroup,
    emptyRecycleBin,
    addAttachment,
    removeAttachment,
    exportAttachment,
    getVaultCryptoSettings,
    updateVaultCryptoSettings,
    changeVaultMasterPassword,
    exportVaultBackup,
    syncActiveVault,
    resolveConflict,
    dismissConflict,
    copySensitive,
    updateSecurityPrefs,
    setThemeMode,
    runWithAutoLockSuspended,
    openAutofillSettings,
    refreshPlatformStatus,
    dismissPendingAutofillSave,
    showToast,
  };

  return <CoordinatorContext.Provider value={value}>{children}</CoordinatorContext.Provider>;
}

export function useVaultCoordinator(): VaultCoordinatorValue {
  const ctx = useContext(CoordinatorContext);
  if (!ctx) throw new Error('useVaultCoordinator 必须在 VaultCoordinatorProvider 内使用。');
  return ctx;
}
