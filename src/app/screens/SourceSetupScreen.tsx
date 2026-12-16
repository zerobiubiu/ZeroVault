/**
 * 来源配置与新建密码库页（SourceSetupScreen）：
 * - WebDAV「测试连接」实时诊断 401/404/TLS/路径；常见服务配置帮助抽屉；
 * - 远程目录浏览器改为宿主视图树内嵌全屏路由（移除原生 Modal，完整受 FLAG_SECURE 保护），
 *   提供返回上一级、可点击路径面包屑与 .kdbx/.keyx 文件高亮置顶；
 * - 新建库提供易记词组生成与「主密码不可找回」清晰提示。
 */
import React, { useMemo, useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';
import {
  DEFAULT_PASSPHRASE_OPTIONS,
  generatePassphrase,
} from '../../security';
import {
  generateKeyFileV2,
  toBase64,
  type KdbxVersion,
  type VaultCredentials,
} from '../../kdbx';
import { getNativeStorage } from '../../native';
import { StorageError, type KeyFileSourceConfig, type WebDavDirectoryItem } from '../../storage';
import { useTheme } from '../../theme';
import { BottomSheet } from '../components/BottomSheet';
import { Icon } from '../components/Icon';
import {
  AlertBanner,
  Badge,
  Button,
  FormField,
  SectionHeader,
  SegmentTabs,
  SurfaceCard,
  SwitchRow,
} from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { StrengthMeter } from '../components/StrengthMeter';
import { useKeyboardPadding } from '../components/useKeyboardPadding';
import { useBackGuard } from '../state/RouteStack';
import { useVaultCoordinator, type WebDavConnectionTestResult } from '../state/VaultCoordinator';

type SetupTab = 'webdav' | 'local' | 'create';
type KeyFileMode = 'none' | 'local-saf' | 'webdav';

const HELPER_PROVIDERS: ReadonlyArray<{ readonly name: string; readonly url: string; readonly note: string }> = [
  {
    name: '坚果云',
    url: 'https://dav.jianguoyun.com/dav/',
    note: '需在网页端生成「应用密码」，不要使用登录密码；地址填写 .kdbx 文件完整路径。',
  },
  {
    name: 'Nextcloud',
    url: 'https://cloud.example.com/remote.php/dav/files/<用户名>/',
    note: '在文件 App 中开启 WebDAV 访问，路径以实际用户名与文件夹为准。',
  },
  {
    name: '群晖 NAS',
    url: 'https://nas.example.com:5006/dav/',
    note: '需在套件中心安装 WebDAV Server 并启用 HTTPS 端口。',
  },
  {
    name: 'Alist',
    url: 'https://alist.example.com/dav/',
    note: '在 Alist 后台创建 WebDAV 账号并挂载目标存储。',
  },
];

function stripFileNameToDir(url: string): string {
  const trimmed = url.trim();
  if (!trimmed || /^https?:\/\/?$/i.test(trimmed)) return trimmed;
  if (trimmed.endsWith('/')) return trimmed;
  return trimmed.replace(/\/[^/]*\.[a-zA-Z0-9]+$/, '/');
}

function parentDirectoryUrl(url: string): string | null {
  const match = url.match(/^(https?:\/\/[^/]+)(\/.*)?$/i);
  if (!match) return null;
  const origin = match[1]!;
  const path = match[2] || '/';
  const trimmed = path.endsWith('/') ? path.slice(0, -1) : path;
  if (!trimmed) return null;
  const idx = trimmed.lastIndexOf('/');
  const parentPath = idx <= 0 ? '/' : `${trimmed.slice(0, idx + 1)}`;
  if (parentPath === path) return null;
  return `${origin}${parentPath}`;
}

function describeBrowseError(err: unknown): string {
  if (err instanceof StorageError) {
    if (err.code === 'auth-failed') return '认证失败：请检查账号与应用专用密码。';
    if (err.code === 'not-found') return '目录不存在（HTTP 404）。';
    if (err.code === 'network') return '网络不可达或 TLS 证书校验失败。';
    if (err.code === 'unsafe-url') return err.message;
  }
  return err instanceof Error ? err.message : String(err);
}

export function SourceSetupScreen({
  initialTab = 'webdav',
  editProfileId,
  prefillLocalUri,
  onClose,
}: {
  readonly initialTab?: SetupTab;
  readonly editProfileId?: string;
  readonly prefillLocalUri?: { readonly uri: string; readonly displayName: string };
  readonly onClose: () => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const keyboardPadding = useKeyboardPadding();
  const {
    crypto,
    profiles,
    addWebDavVault,
    addLocalSafVault,
    updateProfile,
    createNewLocalVault,
    browseWebDavDirectory,
    testWebDavConnection,
    runWithAutoLockSuspended,
    showToast,
    haptic,
  } = useVaultCoordinator();

  const editingProfile = useMemo(
    () => (editProfileId ? profiles.find((p) => p.id === editProfileId) ?? null : null),
    [editProfileId, profiles],
  );

  const [tab, setTab] = useState<SetupTab>(() => {
    if (editingProfile) return editingProfile.sourceKind === 'webdav' ? 'webdav' : 'local';
    if (prefillLocalUri) return 'local';
    return initialTab;
  });
  const [vaultName, setVaultName] = useState(
    () => editingProfile?.name ?? (prefillLocalUri ? prefillLocalUri.displayName.replace(/\.kdbx$/i, '') : ''),
  );
  const [errorText, setErrorText] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [helpOpen, setHelpOpen] = useState(false);

  // WebDAV 状态
  const [davUrl, setDavUrl] = useState(() => editingProfile?.webdav?.url ?? 'https://');
  const [davUsername, setDavUsername] = useState(() => editingProfile?.webdav?.username ?? '');
  const [davPassword, setDavPassword] = useState('');
  const [allowHttp, setAllowHttp] = useState(() => editingProfile?.webdav?.allowInsecureHttp ?? false);
  const [cacheSecrets, setCacheSecrets] = useState(true);
  const [testBusy, setTestBusy] = useState(false);
  const [testResult, setTestResult] = useState<WebDavConnectionTestResult | null>(null);

  // 密钥文件状态
  const [keyMode, setKeyMode] = useState<KeyFileMode>(() => editingProfile?.keyFileSource.kind ?? 'none');
  const [localKeyUri, setLocalKeyUri] = useState(() =>
    editingProfile?.keyFileSource.kind === 'local-saf' ? editingProfile.keyFileSource.uri : '',
  );
  const [localKeyName, setLocalKeyName] = useState(() =>
    editingProfile?.keyFileSource.kind === 'local-saf' ? editingProfile.keyFileSource.displayName : '',
  );
  const [remoteKeyUrl, setRemoteKeyUrl] = useState(() =>
    editingProfile?.keyFileSource.kind === 'webdav' ? editingProfile.keyFileSource.url : 'https://',
  );
  const [remoteKeySameAuth, setRemoteKeySameAuth] = useState(() =>
    editingProfile?.keyFileSource.kind === 'webdav' ? editingProfile.keyFileSource.useSameAuthAsVault : true,
  );
  const [remoteKeyUser, setRemoteKeyUser] = useState(() =>
    editingProfile?.keyFileSource.kind === 'webdav' ? (editingProfile.keyFileSource.username ?? '') : '',
  );
  const [remoteKeyPass, setRemoteKeyPass] = useState('');

  // 本地 SAF 打开状态
  const [localVaultUri, setLocalVaultUri] = useState(
    () => editingProfile?.localSafUri ?? prefillLocalUri?.uri ?? '',
  );
  const [localVaultName, setLocalVaultName] = useState(
    () => editingProfile?.localFileName ?? prefillLocalUri?.displayName ?? '',
  );

  // 新建库状态
  const [newPassword, setNewPassword] = useState('');
  const [newPasswordConfirm, setNewPasswordConfirm] = useState('');
  const [allowEmptyNewPassword, setAllowEmptyNewPassword] = useState(false);
  const [createVersion, setCreateVersion] = useState<KdbxVersion>('4.1');
  const [generatedKeyBytes, setGeneratedKeyBytes] = useState<Uint8Array | null>(null);
  const [generatedKeyUri, setGeneratedKeyUri] = useState('');
  const [generatedKeyName, setGeneratedKeyName] = useState('');

  // 内嵌 WebDAV 目录浏览器状态
  const [browserTarget, setBrowserTarget] = useState<'vault' | 'keyfile' | null>(null);
  const [browserUrl, setBrowserUrl] = useState('');
  const [browserItems, setBrowserItems] = useState<WebDavDirectoryItem[]>([]);
  const [browserLoading, setBrowserLoading] = useState(false);
  const [browserError, setBrowserError] = useState<string | null>(null);

  // 目录浏览器位于内嵌路由内，返回键优先收起浏览器
  useBackGuard(() => {
    if (browserTarget !== null) {
      setBrowserTarget(null);
      return true;
    }
    return false;
  });

  const openBrowser = async (target: 'vault' | 'keyfile', initialDirUrl: string) => {
    setBrowserTarget(target);
    const cleaned = stripFileNameToDir(initialDirUrl);
    setBrowserUrl(cleaned);
    await loadDirectory(cleaned, target);
  };

  const loadDirectory = async (dirUrl: string, target: 'vault' | 'keyfile') => {
    setBrowserLoading(true);
    setBrowserError(null);
    try {
      const creds =
        target === 'keyfile' && !remoteKeySameAuth
          ? { username: remoteKeyUser, password: remoteKeyPass }
          : { username: davUsername, password: davPassword };
      const list = await browseWebDavDirectory(dirUrl, creds, allowHttp);
      setBrowserUrl(dirUrl);
      setBrowserItems(list);
    } catch (err) {
      setBrowserError(describeBrowseError(err));
      setBrowserItems([]);
    } finally {
      setBrowserLoading(false);
    }
  };

  const handleTestConnection = async () => {
    setTestBusy(true);
    setTestResult(null);
    try {
      const result = await testWebDavConnection({
        url: davUrl,
        username: davUsername,
        password: davPassword,
        allowInsecureHttp: allowHttp,
      });
      setTestResult(result);
      if (result.ok) haptic('confirm');
      else haptic('reject');
    } finally {
      setTestBusy(false);
    }
  };

  const handlePickLocalVault = async () => {
    const native = getNativeStorage();
    if (!native) {
      setErrorText('无法调用系统文件选择器。');
      return;
    }
    try {
      const doc = await runWithAutoLockSuspended(() => native.pickDocument());
      setLocalVaultUri(doc.uri);
      setLocalVaultName(doc.displayName);
      if (!vaultName.trim()) {
        setVaultName(doc.displayName.replace(/\.kdbx$/i, ''));
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消')) setErrorText(msg);
    }
  };

  const handlePickLocalKeyFile = async () => {
    const native = getNativeStorage();
    if (!native) {
      setErrorText('无法调用系统文件选择器。');
      return;
    }
    try {
      const doc = await runWithAutoLockSuspended(() => native.pickDocument());
      setLocalKeyUri(doc.uri);
      setLocalKeyName(doc.displayName);
      setKeyMode('local-saf');
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消')) setErrorText(msg);
    }
  };

  const handleGenerateKeyFileForNewVault = async () => {
    const native = getNativeStorage();
    const bytes = generateKeyFileV2(crypto);
    if (native) {
      try {
        const doc = await runWithAutoLockSuspended(() =>
          native.createDocument(`${vaultName.trim() || 'zerovault'}.keyx`),
        );
        await native.writeDocumentBase64(doc.uri, toBase64(bytes));
        setGeneratedKeyBytes(bytes);
        setGeneratedKeyUri(doc.uri);
        setGeneratedKeyName(doc.displayName);
        showToast('已生成密钥文件', 'success');
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err);
        if (!msg.includes('取消')) setErrorText(msg);
      }
    } else {
      setGeneratedKeyBytes(bytes);
      setGeneratedKeyName('zerovault.keyx');
    }
  };

  const fillGeneratedPhrase = () => {
    const phrase = generatePassphrase(DEFAULT_PASSPHRASE_OPTIONS, crypto);
    setNewPassword(phrase);
    setNewPasswordConfirm(phrase);
    haptic('confirm');
  };

  const buildKeyFileConfig = (): KeyFileSourceConfig => {
    if (keyMode === 'local-saf' && localKeyUri) {
      return { kind: 'local-saf', uri: localKeyUri, displayName: localKeyName || 'keyfile' };
    }
    if (keyMode === 'webdav' && remoteKeyUrl.trim().length > 8) {
      const rawSeg = remoteKeyUrl.trim().split('/').pop() || 'remote.keyx';
      let name = rawSeg;
      try {
        name = decodeURIComponent(rawSeg);
      } catch {
        // 保留原始片段名
      }
      const sameAuth = tab === 'webdav' && remoteKeySameAuth;
      return {
        kind: 'webdav',
        url: remoteKeyUrl.trim(),
        displayName: name,
        useSameAuthAsVault: sameAuth,
        username: sameAuth ? undefined : remoteKeyUser.trim(),
        allowInsecureHttp: allowHttp,
      };
    }
    return { kind: 'none' };
  };

  const handleSubmit = async () => {
    setErrorText(null);
    setSubmitting(true);
    try {
      if (editingProfile) {
        if (editingProfile.sourceKind === 'webdav' && !davUrl.trim()) {
          throw new Error('请填写 WebDAV 地址。');
        }
        if (editingProfile.sourceKind === 'local-saf' && !localVaultUri) {
          throw new Error('请选择 .kdbx 文件。');
        }
        await updateProfile(editingProfile.id, {
          name: vaultName.trim() || editingProfile.name,
          localSafUri: editingProfile.sourceKind === 'local-saf' ? localVaultUri : undefined,
          localFileName: editingProfile.sourceKind === 'local-saf' ? localVaultName : undefined,
          webdavUrl: editingProfile.sourceKind === 'webdav' ? davUrl.trim() : undefined,
          webdavUsername: editingProfile.sourceKind === 'webdav' ? davUsername.trim() : undefined,
          webdavPassword: editingProfile.sourceKind === 'webdav' && davPassword ? davPassword : undefined,
          allowInsecureHttp: editingProfile.sourceKind === 'webdav' ? allowHttp : undefined,
          keyFileSource: buildKeyFileConfig(),
          remoteKeyWebdavPassword: remoteKeyPass || undefined,
          cacheWebDavSecrets: cacheSecrets,
        });
        onClose();
        return;
      }

      if (tab === 'webdav') {
        await addWebDavVault({
          name: vaultName,
          vaultUrl: davUrl,
          username: davUsername,
          password: davPassword,
          allowInsecureHttp: allowHttp,
          keyFileSource: buildKeyFileConfig(),
          remoteKeyWebdavPassword: remoteKeySameAuth ? undefined : remoteKeyPass,
          cacheWebDavSecrets: cacheSecrets,
        });
        onClose();
        return;
      }

      if (tab === 'local') {
        if (!localVaultUri) {
          throw new Error('请选择 .kdbx 文件。');
        }
        await addLocalSafVault({
          name: vaultName,
          safUri: localVaultUri,
          fileName: localVaultName,
          keyFileSource: buildKeyFileConfig(),
          remoteKeyWebdavPassword: keyMode === 'webdav' ? remoteKeyPass || undefined : undefined,
          cacheRemoteKeySecrets: cacheSecrets,
        });
        onClose();
        return;
      }

      if (!allowEmptyNewPassword && !generatedKeyBytes && newPassword.length === 0) {
        throw new Error('请填写主密码、开启空密码或生成密钥文件。');
      }
      if (newPassword !== newPasswordConfirm) {
        throw new Error('两次输入的密码不一致。');
      }

      const native = getNativeStorage();
      let targetUri = '';
      let targetName = `${vaultName.trim() || 'ZeroVault'}.kdbx`;
      if (native) {
        const createdDoc = await runWithAutoLockSuspended(() => native.createDocument(targetName));
        targetUri = createdDoc.uri;
        targetName = createdDoc.displayName;
      }

      const credentials: VaultCredentials =
        generatedKeyBytes && newPassword.length === 0 && !allowEmptyNewPassword
          ? { password: null, keyFile: generatedKeyBytes }
          : { password: newPassword, keyFile: generatedKeyBytes ?? undefined };

      const keyCfg: KeyFileSourceConfig = generatedKeyUri
        ? { kind: 'local-saf', uri: generatedKeyUri, displayName: generatedKeyName }
        : { kind: 'none' };

      await createNewLocalVault({
        name: vaultName.trim() || 'ZeroVault',
        safUri: targetUri,
        fileName: targetName,
        credentials,
        keyFileSource: keyCfg,
        options: { version: createVersion },
      });
      onClose();
    } catch (err) {
      setErrorText(err instanceof Error ? err.message : String(err));
    } finally {
      setSubmitting(false);
    }
  };

  const browserParent = parentDirectoryUrl(browserUrl);
  const browserCrumbs = useMemo(() => {
    const match = browserUrl.match(/^(https?:\/\/[^/]+)(\/.*)?$/i);
    const origin = match?.[1] ?? browserUrl;
    const path = match?.[2] ?? '/';
    const segments = path.split('/').filter(Boolean);
    return { origin, segments };
  }, [browserUrl]);

  const sortedBrowserItems = useMemo(() => {
    const matchFile = (name: string) =>
      browserTarget === 'vault' ? /\.kdbx$/i.test(name) : /\.(keyx|key)$/i.test(name);
    return [...browserItems].sort((a, b) => {
      if (a.isDirectory !== b.isDirectory) return a.isDirectory ? -1 : 1;
      if (!a.isDirectory) {
        const am = matchFile(a.name) ? 0 : 1;
        const bm = matchFile(b.name) ? 0 : 1;
        if (am !== bm) return am - bm;
      }
      return a.name.localeCompare(b.name);
    });
  }, [browserItems, browserTarget]);

  // 内嵌全屏安全目录浏览器（非原生 Modal，受宿主 FLAG_SECURE 保护）
  if (browserTarget !== null) {
    return (
      <View style={{ flex: 1, backgroundColor: colors.background }}>
        <ScreenHeader
          title={browserTarget === 'vault' ? '选择数据库' : '选择远程密钥'}
          subtitle={browserCrumbs.origin}
          left={
            <Button
              label="关闭"
              variant="ghost"
              compact
              leftIcon="x"
              accessibilityLabel="关闭目录浏览"
              onPress={() => setBrowserTarget(null)}
            />
          }
        />

        {/* 路径面包屑与返回上一级 */}
        <View
          style={{
            borderBottomWidth: 1,
            borderBottomColor: colors.borderSubtle,
            backgroundColor: colors.surface,
            paddingHorizontal: spacing['4'] + insets.left,
            paddingRight: spacing['4'] + insets.right,
            paddingVertical: spacing['2'],
            gap: spacing['2'],
          }}
        >
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
            <Button
              label="返回上一级"
              variant="secondary"
              compact
              leftIcon="arrow-left"
              disabled={browserParent === null || browserLoading}
              onPress={() => {
                if (browserParent) loadDirectory(browserParent, browserTarget);
              }}
            />
            {browserLoading ? (
              <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>加载中…</Text>
            ) : null}
          </View>
          <ScrollView
            horizontal
            showsHorizontalScrollIndicator={false}
            contentContainerStyle={{ gap: spacing['1'], alignItems: 'center' }}
          >
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="根目录"
              onPress={() => loadDirectory(`${browserCrumbs.origin}/`, browserTarget)}
              android_ripple={{ color: colors.ripple }}
              hitSlop={{ top: 6, bottom: 6 }}
              style={{
                paddingHorizontal: spacing['2'],
                minHeight: 36,
                justifyContent: 'center',
                borderRadius: radius.sm,
                backgroundColor: browserCrumbs.segments.length === 0 ? colors.actionSubtle : colors.surfaceSunken,
              }}
            >
              <Icon name="folder" size={16} color={colors.textSecondary} />
            </Pressable>
            {browserCrumbs.segments.map((segment, idx) => {
              const crumbUrl = `${browserCrumbs.origin}/${browserCrumbs.segments.slice(0, idx + 1).join('/')}/`;
              const isLast = idx === browserCrumbs.segments.length - 1;
              return (
                <React.Fragment key={crumbUrl}>
                  <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>/</Text>
                  <Pressable
                    accessibilityRole="button"
                    accessibilityLabel={`进入目录 ${segment}`}
                    onPress={() => loadDirectory(crumbUrl, browserTarget)}
                    android_ripple={{ color: colors.ripple }}
                    hitSlop={{ top: 6, bottom: 6 }}
                    style={{
                      paddingHorizontal: spacing['2'],
                      minHeight: 36,
                      justifyContent: 'center',
                      borderRadius: radius.sm,
                      backgroundColor: isLast ? colors.actionSubtle : colors.surfaceSunken,
                    }}
                  >
                    <Text
                      numberOfLines={1}
                      style={{
                        color: isLast ? colors.actionSubtleText : colors.textSecondary,
                        fontSize: fontSize.xs,
                        fontWeight: isLast ? fontWeight.semibold : fontWeight.regular,
                      }}
                    >
                      {decodeURIComponent(segment)}
                    </Text>
                  </Pressable>
                </React.Fragment>
              );
            })}
          </ScrollView>
        </View>

        <ScrollView
          contentContainerStyle={{
            paddingTop: spacing['4'],
            paddingBottom: spacing['8'],
            paddingLeft: spacing['4'] + insets.left,
            paddingRight: spacing['4'] + insets.right,
            gap: spacing['2'],
          }}
        >
          {browserError ? <AlertBanner title="读取失败" message={browserError} tone="danger" /> : null}
          {!browserLoading && !browserError && sortedBrowserItems.length === 0 ? (
            <Text style={{ color: colors.textMuted, textAlign: 'center', padding: spacing['6'] }}>
              此目录下没有可浏览的文件。
            </Text>
          ) : null}
          {sortedBrowserItems.map((item) => {
            const matches =
              !item.isDirectory &&
              (browserTarget === 'vault' ? /\.kdbx$/i.test(item.name) : /\.(keyx|key)$/i.test(item.name));
            return (
              <Pressable
                key={item.url}
                accessibilityRole="button"
                accessibilityLabel={`${item.name}${item.isDirectory ? '，目录' : matches ? '，可选用' : ''}`}
                onPress={() => {
                  if (item.isDirectory) {
                    loadDirectory(item.url.endsWith('/') ? item.url : `${item.url}/`, browserTarget);
                  } else if (browserTarget === 'vault') {
                    setDavUrl(item.url);
                    if (!vaultName.trim()) setVaultName(item.name.replace(/\.kdbx$/i, ''));
                    setBrowserTarget(null);
                  } else {
                    setRemoteKeyUrl(item.url);
                    setBrowserTarget(null);
                  }
                }}
                android_ripple={{ color: colors.ripple }}
                style={{
                  backgroundColor: colors.surface,
                  borderWidth: 1,
                  borderColor: matches ? colors.action : colors.borderSubtle,
                  borderRadius: radius.md,
                  paddingHorizontal: spacing['3'],
                  minHeight: 56,
                  flexDirection: 'row',
                  justifyContent: 'space-between',
                  alignItems: 'center',
                  gap: spacing['2'],
                }}
              >
                <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['3'], flex: 1, minWidth: 0 }}>
                  <Icon
                    name={item.isDirectory ? 'folder' : matches ? (browserTarget === 'vault' ? 'vault' : 'keyfile') : 'file'}
                    size={20}
                    color={matches ? colors.action : colors.textSecondary}
                  />
                  <View style={{ flex: 1, minWidth: 0 }}>
                    <Text
                      numberOfLines={1}
                      style={{
                        color: colors.text,
                        fontSize: fontSize.base,
                        fontWeight: fontWeight.semibold,
                      }}
                    >
                      {item.name}
                    </Text>
                    {item.size !== null ? (
                      <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2, fontVariant: ['tabular-nums'] }}>
                        {(item.size / 1024).toFixed(1)} KB
                      </Text>
                    ) : null}
                  </View>
                </View>
                {item.isDirectory ? (
                  <Badge label="目录" tone="neutral" />
                ) : matches ? (
                  <Badge
                    label={browserTarget === 'vault' ? 'KDBX' : '密钥'}
                    tone="primary"
                  />
                ) : (
                  <Badge label="选用" tone="neutral" />
                )}
              </Pressable>
            );
          })}
        </ScrollView>
      </View>
    );
  }

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title={editingProfile ? '编辑密码库配置' : '添加密码库'}
        right={
          <>
            {tab === 'webdav' ? (
              <Button
                label="配置帮助"
                variant="ghost"
                compact
                leftIcon="info"
                onPress={() => setHelpOpen(true)}
              />
            ) : null}
            <Button label="关闭" variant="ghost" compact onPress={onClose} />
          </>
        }
      />

      <ScrollView
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'] + keyboardPadding,
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
        keyboardShouldPersistTaps="handled"
      >
        <ContentFrame style={{ gap: spacing['4'] }}>
          {!editingProfile ? (
            <SegmentTabs
              items={[
                { key: 'webdav', label: 'WebDAV', icon: 'cloud' },
                { key: 'local', label: '本地文件', icon: 'file' },
                { key: 'create', label: '新建', icon: 'plus' },
              ]}
              active={tab}
              onChange={(next) => {
                setTab(next);
                setErrorText(null);
              }}
            />
          ) : (
            <AlertBanner
              title={`正在编辑 ${editingProfile.sourceKind === 'webdav' ? 'WebDAV 远程库' : '本地 SAF 密码库'}`}
              message="修改地址、账号或密钥来源后立即生效；WebDAV 密码留空则保留原缓存。"
              tone="info"
            />
          )}

          {errorText ? <AlertBanner title="操作失败" message={errorText} tone="danger" /> : null}

          <SurfaceCard>
            <FormField
              label="名称"
              value={vaultName}
              onChangeText={setVaultName}
              placeholder="个人主库"
            />

            {tab === 'webdav' ? (
              <>
                <FormField
                  label="数据库地址 (.kdbx)"
                  value={davUrl}
                  onChangeText={(text) => {
                    setDavUrl(text);
                    setTestResult(null);
                  }}
                  placeholder="https://dav.example.com/vault.kdbx"
                  keyboardType="url"
                  rightAction={{
                    label: '浏览',
                    icon: 'folder',
                    onPress: () => openBrowser('vault', davUrl).catch(() => {}),
                  }}
                />
                <FormField
                  label="用户名"
                  value={davUsername}
                  onChangeText={(text) => {
                    setDavUsername(text);
                    setTestResult(null);
                  }}
                  placeholder="alice@example.com"
                />
                <FormField
                  label="密码"
                  value={davPassword}
                  onChangeText={(text) => {
                    setDavPassword(text);
                    setTestResult(null);
                  }}
                  placeholder={editingProfile ? '留空则保留原密码' : '输入 WebDAV 密码或应用专用密码'}
                  secure
                />

                <Button
                  label="测试连接"
                  variant="secondary"
                  leftIcon="cloud"
                  loading={testBusy}
                  onPress={handleTestConnection}
                  style={{ marginBottom: spacing['3'] }}
                />

                {testResult ? (
                  <View style={{ marginBottom: spacing['3'] }}>
                    <AlertBanner
                      title={testResult.ok ? '连接正常' : '连接失败'}
                      message={testResult.message}
                      tone={testResult.ok ? 'success' : 'danger'}
                    />
                  </View>
                ) : null}

                <SwitchRow
                  label="允许 HTTP"
                  note="明文传输，仅限受信任局域网"
                  value={allowHttp}
                  onValueChange={setAllowHttp}
                  tone="warning"
                  topDivider
                />
                <SwitchRow
                  label="硬件加密缓存凭据与远程密钥"
                  note="启用生物识别后走强生物封包；未启用时受设备锁屏硬件密钥保护"
                  value={cacheSecrets}
                  onValueChange={setCacheSecrets}
                  topDivider
                />
              </>
            ) : null}

            {tab === 'local' ? (
              <Button
                label={localVaultName ? `已选：${localVaultName}` : '选择 .kdbx 文件'}
                variant="secondary"
                leftIcon="file"
                onPress={handlePickLocalVault}
              />
            ) : null}

            {tab === 'create' ? (
              <>
                <FormField
                  label="主密码"
                  value={newPassword}
                  onChangeText={setNewPassword}
                  placeholder={allowEmptyNewPassword ? '可留空' : '输入主密码'}
                  secure
                  rightAction={{ label: '易记词组', icon: 'sparkles', onPress: fillGeneratedPhrase }}
                />
                {newPassword.length > 0 ? (
                  <View style={{ marginTop: -spacing['2'], marginBottom: spacing['4'] }}>
                    <StrengthMeter password={newPassword} />
                  </View>
                ) : null}
                <FormField
                  label="确认主密码"
                  value={newPasswordConfirm}
                  onChangeText={setNewPasswordConfirm}
                  placeholder="再次输入主密码"
                  secure
                />

                <View style={{ marginBottom: spacing['3'] }}>
                  <AlertBanner
                    title="请务必牢记主密码并定期备份"
                    message="ZeroVault 为离线零知识软件，主密码丢失后无人可恢复。"
                    tone="info"
                  />
                </View>

                <SwitchRow
                  label="允许空密码"
                  value={allowEmptyNewPassword}
                  onValueChange={setAllowEmptyNewPassword}
                  topDivider
                />

                <View style={{ marginTop: spacing['3'] }}>
                  <SectionHeader title="格式" />
                  <SegmentTabs
                    items={[
                      { key: '4.1' as KdbxVersion, label: 'KDBX 4.1' },
                      { key: '3.1' as KdbxVersion, label: 'KDBX 3.1' },
                    ]}
                    active={createVersion}
                    onChange={setCreateVersion}
                  />
                </View>

                <View style={{ marginTop: spacing['4'] }}>
                  <Button
                    label={generatedKeyName ? `密钥：${generatedKeyName}` : '生成密钥文件 (可选)'}
                    variant="secondary"
                    leftIcon="keyfile"
                    onPress={handleGenerateKeyFileForNewVault}
                  />
                </View>
              </>
            ) : null}
          </SurfaceCard>

          {tab !== 'create' ? (
            <SurfaceCard>
              <SectionHeader title="密钥文件" />
              <SegmentTabs
                items={[
                  { key: 'none' as KeyFileMode, label: '无' },
                  { key: 'webdav' as KeyFileMode, label: 'WebDAV 远程' },
                  { key: 'local-saf' as KeyFileMode, label: '本地' },
                ]}
                active={keyMode}
                onChange={setKeyMode}
              />

              {keyMode === 'local-saf' ? (
                <View style={{ marginTop: spacing['4'] }}>
                  <Button
                    label={localKeyName ? `已选：${localKeyName}` : '选择密钥文件'}
                    variant="secondary"
                    leftIcon="keyfile"
                    onPress={handlePickLocalKeyFile}
                  />
                </View>
              ) : null}

              {keyMode === 'webdav' ? (
                <View style={{ marginTop: spacing['4'] }}>
                  <FormField
                    label="远程密钥地址"
                    value={remoteKeyUrl}
                    onChangeText={setRemoteKeyUrl}
                    placeholder="https://dav.example.com/master.keyx"
                    keyboardType="url"
                    rightAction={{
                      label: '浏览',
                      icon: 'folder',
                      onPress: () =>
                        openBrowser('keyfile', remoteKeyUrl.length > 8 ? remoteKeyUrl : davUrl).catch(() => {}),
                    }}
                  />
                  {tab === 'webdav' ? (
                    <SwitchRow
                      label="复用数据库认证"
                      value={remoteKeySameAuth}
                      onValueChange={setRemoteKeySameAuth}
                    />
                  ) : null}
                  {!remoteKeySameAuth || tab !== 'webdav' ? (
                    <View style={{ marginTop: spacing['2'] }}>
                      <FormField
                        label="密钥服务用户名"
                        value={remoteKeyUser}
                        onChangeText={setRemoteKeyUser}
                        placeholder="alice@example.com"
                      />
                      <FormField
                        label="密钥服务密码"
                        value={remoteKeyPass}
                        onChangeText={setRemoteKeyPass}
                        placeholder="输入密钥服务密码"
                        secure
                      />
                    </View>
                  ) : null}
                </View>
              ) : null}
            </SurfaceCard>
          ) : null}

          <Button
            label={editingProfile ? '保存配置' : tab === 'create' ? '创建' : '添加'}
            leftIcon={editingProfile ? 'check' : tab === 'create' ? 'plus' : 'check'}
            onPress={handleSubmit}
            loading={submitting}
          />
        </ContentFrame>
      </ScrollView>

      {/* 常见 WebDAV 服务配置帮助 BottomSheet */}
      <BottomSheet
        visible={helpOpen}
        onClose={() => setHelpOpen(false)}
        title="常见 WebDAV 服务配置"
        subtitle="纯离线帮助文案，不绑定任何云服务"
      >
        {HELPER_PROVIDERS.map((provider) => (
          <SurfaceCard key={provider.name} nested>
            <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
              {provider.name}
            </Text>
            <Text
              selectable
              style={{
                color: colors.action,
                fontSize: fontSize.xs,
                marginTop: 4,
              }}
            >
              {provider.url}
            </Text>
            <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, marginTop: 4, lineHeight: 18 }}>
              {provider.note}
            </Text>
          </SurfaceCard>
        ))}
        <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
          坚果云等多数服务要求使用「应用专用密码」，请勿填写主账号登录密码。
        </Text>
      </BottomSheet>
    </View>
  );
}
