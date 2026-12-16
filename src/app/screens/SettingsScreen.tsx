/**
 * 安全与系统设置页（SettingsScreen）：
 * - 五组清晰信息架构（解锁与自动填充 / 隐私与自动锁定 / 密码库管理 / 外观与交互 / 关于与诊断）；
 * - 全部人话微文案（移除 FLAG_SECURE、KDF 毫秒拆分等工程术语，专家能力收纳入二级页）；
 * - 超时/剪贴板使用单选 BottomSheet；统一图标 + 标题 + 现状副文 + 右箭头/开关行。
 */
import React, { useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';
import { t, type AppLanguage } from '../../i18n';
import {
  decodeUtf8,
  fromBase64,
  parseExternalImport,
  type ImportParseResult,
} from '../../kdbx';
import { getNativeStorage, type SafBackupItem } from '../../native';
import { AUTO_LOCK_OPTIONS, CLIPBOARD_CLEAR_OPTIONS } from '../../security';
import { useTheme, type ThemeMode } from '../../theme';
import { BottomsheetOptionPicker, SettingRow } from '../components/SettingRow';
import { BottomSheet } from '../components/BottomSheet';
import { ConfirmSheet } from '../components/ConfirmSheet';
import { BrandLogo } from '../components/BrandLogo';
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
import { APP_VERSION } from '../version';
import { useVaultCoordinator } from '../state/VaultCoordinator';

type TimeoutKind = 'autoLock' | 'clipboard' | null;

function formatImportFormat(format: ImportParseResult['format']): string {
  switch (format) {
    case 'bitwarden-json':
      return 'Bitwarden JSON';
    case 'keepass-xml':
      return 'KeePass 2.x XML';
    case 'chrome-csv':
      return 'Chrome / Edge CSV';
    default:
      return '通用 CSV';
  }
}

export function SettingsScreen({
  onOpenSourceSetup,
  onEditProfile,
  onOpenChangePassword,
  onOpenCryptoSettings,
  onOpenDiagnostics,
}: {
  readonly onOpenSourceSetup: (initialTab?: 'webdav' | 'local' | 'create') => void;
  readonly onEditProfile?: (profileId: string) => void;
  readonly onOpenChangePassword: () => void;
  readonly onOpenCryptoSettings: () => void;
  readonly onOpenDiagnostics: () => void;
}): React.JSX.Element {
  const { colors, spacing, fontSize, fontWeight, mode, setMode } = useTheme();
  const insets = useSafeInsets();
  const {
    profiles,
    defaultProfile,
    activeProfile,
    vaultMeta,
    lastBackupAt,
    biometricCapability,
    autofillEnabled,
    securityPrefs,
    language,
    setLanguage,
    enableBiometricForActiveVault,
    disableBiometricForActiveVault,
    updateSecurityPrefs,
    openAutofillSettings,
    selectProfile,
    setDefaultProfile,
    removeProfile,
    updateVaultMetadata,
    verifyCurrentMasterPassword,
    listSafBackups,
    exportSafBackup,
    restoreSafBackup,
    importExternalEntries,
    mergeExternalKdbx,
    exportVaultBackup,
    runWithAutoLockSuspended,
    lockVault,
    showToast,
  } = useVaultCoordinator();

  const [bioBusy, setBioBusy] = useState(false);
  const [picker, setPicker] = useState<TimeoutKind>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  const [removeTarget, setRemoveTarget] = useState<{ id: string; name: string } | null>(null);
  const [removeBusy, setRemoveBusy] = useState(false);

  // 编辑当前库名称与描述
  const [metaSheetOpen, setMetaSheetOpen] = useState(false);
  const [metaName, setMetaName] = useState('');
  const [metaDesc, setMetaDesc] = useState('');
  const [metaBusy, setMetaBusy] = useState(false);

  // 导出备份前主密码验证
  const [exportVerifyOpen, setExportVerifyOpen] = useState(false);
  const [exportVerifyPwd, setExportVerifyPwd] = useState('');
  const [exportVerifyErr, setExportVerifyErr] = useState<string | null>(null);

  // SAF 自动备份管理
  const [backupsOpen, setBackupsOpen] = useState(false);
  const [backupsLoading, setBackupsLoading] = useState(false);
  const [backupsList, setBackupsList] = useState<readonly SafBackupItem[]>([]);
  const [restoreTarget, setRestoreTarget] = useState<SafBackupItem | null>(null);
  const [restoreBusy, setRestoreBusy] = useState(false);

  // 数据导入与外部 KDBX 合并
  const [importOpen, setImportOpen] = useState(false);
  const [importPreview, setImportPreview] = useState<ImportParseResult | null>(null);
  const [importFileName, setImportFileName] = useState('');
  const [importBusy, setImportBusy] = useState(false);
  const [mergeKdbxBytes, setMergeKdbxBytes] = useState<Uint8Array | null>(null);
  const [mergeKdbxName, setMergeKdbxName] = useState('');
  const [mergeKdbxPassword, setMergeKdbxPassword] = useState('');
  const [mergeBusy, setMergeBusy] = useState(false);

  // 自定义受信任浏览器
  const [browsersOpen, setBrowsersOpen] = useState(false);
  const [newBrowserPkg, setNewBrowserPkg] = useState('');

  const isReadOnly = Boolean(securityPrefs.readOnlyMode);
  const customBrowsers = securityPrefs.customTrustedBrowsers ?? [];

  const handleToggleBiometric = async (enable: boolean) => {
    setBioBusy(true);
    try {
      if (enable) {
        await enableBiometricForActiveVault();
      } else {
        await disableBiometricForActiveVault();
      }
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setBioBusy(false);
    }
  };

  const handleRemoveProfile = (id: string, name: string) => {
    setRemoveTarget({ id, name });
  };

  const handleConfirmRemove = async () => {
    if (!removeTarget) return;
    setRemoveBusy(true);
    try {
      await removeProfile(removeTarget.id);
      setRemoveTarget(null);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setRemoveBusy(false);
    }
  };

  const executeExportBackup = async () => {
    setExportError(null);
    try {
      await exportVaultBackup();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消')) setExportError(msg);
    }
  };

  const handleExportBackup = () => {
    if (activeProfile?.lastPasswordMode === 'password') {
      setExportVerifyPwd('');
      setExportVerifyErr(null);
      setExportVerifyOpen(true);
      return;
    }
    executeExportBackup().catch(() => {});
  };

  const handleOpenMetaSheet = () => {
    setMetaName(vaultMeta?.name ?? '');
    setMetaDesc(vaultMeta?.description ?? '');
    setMetaSheetOpen(true);
  };

  const handleSaveMeta = async () => {
    setMetaBusy(true);
    try {
      await updateVaultMetadata({ name: metaName.trim() || 'ZeroVault', description: metaDesc.trim() });
      setMetaSheetOpen(false);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setMetaBusy(false);
    }
  };

  const handleOpenBackups = async () => {
    setBackupsOpen(true);
    setBackupsLoading(true);
    try {
      const list = await listSafBackups();
      setBackupsList(list);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
      setBackupsList([]);
    } finally {
      setBackupsLoading(false);
    }
  };

  const handlePickImportFile = async () => {
    const native = getNativeStorage();
    if (!native) {
      showToast('当前环境不支持文件选择', 'warning');
      return;
    }
    try {
      const doc = await runWithAutoLockSuspended(() => native.pickDocument());
      const b64 = await native.readDocumentBase64(doc.uri);
      const text = decodeUtf8(fromBase64(b64));
      const parsed = parseExternalImport(text);
      setImportFileName(doc.displayName);
      setImportPreview(parsed);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消')) showToast(msg, 'danger');
    }
  };

  const handleConfirmImport = async () => {
    if (!importPreview || importPreview.entries.length === 0) return;
    setImportBusy(true);
    try {
      await importExternalEntries(importPreview.entries);
      setImportPreview(null);
      setImportFileName('');
      setImportOpen(false);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setImportBusy(false);
    }
  };

  const handlePickMergeKdbx = async () => {
    const native = getNativeStorage();
    if (!native) {
      showToast('当前环境不支持文件选择', 'warning');
      return;
    }
    try {
      const doc = await runWithAutoLockSuspended(() => native.pickDocument());
      const b64 = await native.readDocumentBase64(doc.uri);
      setMergeKdbxBytes(fromBase64(b64));
      setMergeKdbxName(doc.displayName);
      setMergeKdbxPassword('');
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消')) showToast(msg, 'danger');
    }
  };

  const handleExecuteMergeKdbx = async () => {
    if (!mergeKdbxBytes) return;
    setMergeBusy(true);
    try {
      await mergeExternalKdbx(
        mergeKdbxBytes,
        mergeKdbxPassword ? { password: mergeKdbxPassword } : undefined,
      );
      setMergeKdbxBytes(null);
      setMergeKdbxName('');
      setMergeKdbxPassword('');
      setImportOpen(false);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setMergeBusy(false);
    }
  };

  const handleAddBrowserPkg = async () => {
    const cleaned = newBrowserPkg.trim();
    if (!cleaned || !/^[a-zA-Z0-9._]+$/.test(cleaned)) {
      showToast('请输入合法的 Android 应用包名（如 com.example.browser）', 'warning');
      return;
    }
    if (customBrowsers.includes(cleaned)) {
      setNewBrowserPkg('');
      return;
    }
    await updateSecurityPrefs({ customTrustedBrowsers: [...customBrowsers, cleaned] });
    setNewBrowserPkg('');
    showToast(`已信任浏览器：${cleaned}`, 'success');
  };

  const autoLockLabel = AUTO_LOCK_OPTIONS.find((o) => o.value === securityPrefs.autoLockTimeoutMs)?.label ?? '未知';
  const clipboardLabel = CLIPBOARD_CLEAR_OPTIONS.find((o) => o.value === securityPrefs.clipboardClearMs)?.label ?? '未知';
  const bioBadge = !biometricCapability.available
    ? { label: '不可用', tone: 'neutral' as const }
    : biometricCapability.strongBoxSupported
      ? { label: '硬件级保护', tone: 'success' as const }
      : { label: '安全区保护', tone: 'primary' as const };
  const algorithmSummary = vaultMeta
    ? `${
        vaultMeta.format.cipher === 'aes256-cbc'
          ? 'AES-256'
          : vaultMeta.format.cipher === 'chacha20'
            ? 'ChaCha20'
            : 'Twofish'
      } · ${
        vaultMeta.format.kdf === 'argon2id'
          ? 'Argon2id'
          : vaultMeta.format.kdf === 'argon2d'
            ? 'Argon2d'
            : 'AES-KDF'
      }`
    : '';
  const backupSubtitle = lastBackupAt
    ? `上次备份：${lastBackupAt.slice(0, 19).replace('T', ' ')}`
    : '尚未备份 · 建议定期备份';

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader title={t('settings.title', language)} />

      <ScrollView
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'],
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
      >
        <ContentFrame style={{ gap: spacing['4'] }}>
          {exportError ? <AlertBanner title="操作失败" message={exportError} tone="danger" /> : null}

          {/* 1. 解锁与自动填充 */}
          <View>
            <SectionHeader title="解锁与自动填充" right={<Badge label={bioBadge.label} tone={bioBadge.tone} />} />
            <SurfaceCard>
              <SwitchRow
                label="指纹 / 面容快捷解锁"
                icon="fingerprint"
                note={
                  activeProfile?.biometricEnabled
                    ? '离线缓存的 WebDAV 凭据与远程密钥已绑定硬件安全区'
                    : '开启后可用生物识别解封本机保存的解锁凭据'
                }
                disabled={!biometricCapability.available || bioBusy || !activeProfile}
                value={Boolean(activeProfile?.biometricEnabled)}
                onValueChange={handleToggleBiometric}
              />
              {activeProfile?.biometricEnabled &&
              biometricCapability.available &&
              !vaultMeta?.lastUnlockTiming?.kdfCacheHit ? (
                <View style={{ marginTop: spacing['2'] }}>
                  <Button
                    label="更新快捷解锁凭证"
                    variant="secondary"
                    compact
                    loading={bioBusy}
                    onPress={() => handleToggleBiometric(true)}
                  />
                  <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: spacing['1'] }}>
                    让指纹 / 面容解锁保持秒开
                  </Text>
                </View>
              ) : null}

              <View style={{ marginTop: spacing['2'], borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SettingRow
                  icon="shield-check"
                  title="系统自动填充"
                  subtitle={autofillEnabled ? '已启用 · 点按进入系统设置' : '未启用 · 点按启用服务'}
                  right={
                    <Badge label={autofillEnabled ? '已启用' : '未启用'} tone={autofillEnabled ? 'success' : 'warning'} />
                  }
                  onPress={openAutofillSettings}
                />
              </View>
              <SwitchRow
                label="允许向其他应用自动填充"
                icon="key"
                note="锁库后立即清空填充缓存"
                value={securityPrefs.autofillSyncEnabled}
                onValueChange={(autofillSyncEnabled) => updateSecurityPrefs({ autofillSyncEnabled })}
                topDivider
              />
              <SwitchRow
                label="填充后自动复制 2FA 验证码"
                icon="totp"
                note="自动以敏感标记写入剪贴板，登录后直接粘贴"
                value={securityPrefs.autofillCopyTotpEnabled}
                onValueChange={(autofillCopyTotpEnabled) => updateSecurityPrefs({ autofillCopyTotpEnabled })}
                topDivider
              />
              <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SettingRow
                  icon="smartphone"
                  title={t('settings.trustedBrowsers', language)}
                  subtitle={customBrowsers.length > 0 ? `已添加 ${customBrowsers.length} 个自定义浏览器包名` : '默认内置 26 款常见浏览器，可补充自定义包名'}
                  onPress={() => setBrowsersOpen(true)}
                />
              </View>
            </SurfaceCard>
          </View>

          {/* 2. 隐私与自动锁定 */}
          <View>
            <SectionHeader title="隐私与自动锁定" />
            <SurfaceCard>
              <SettingRow
                icon="history"
                title="切后台自动锁定"
                subtitle={autoLockLabel.replace('（推荐）', '')}
                onPress={() => setPicker('autoLock')}
              />
              <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SwitchRow
                  label={t('settings.lockOnScreenOff', language)}
                  icon="lock"
                  note="手机熄屏瞬间立即锁定并清理内存敏感状态"
                  value={Boolean(securityPrefs.lockOnScreenOff)}
                  onValueChange={(lockOnScreenOff) => updateSecurityPrefs({ lockOnScreenOff })}
                />
              </View>
              <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SettingRow
                  icon="copy"
                  title="剪贴板自动清除"
                  subtitle={clipboardLabel.replace('（推荐）', '')}
                  onPress={() => setPicker('clipboard')}
                />
              </View>
              <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SwitchRow
                  label="禁止截屏与后台预览"
                  icon="lock"
                  note="防止密码出现在截图与多任务卡片中"
                  value={securityPrefs.secureScreenEnabled}
                  onValueChange={(secureScreenEnabled) => updateSecurityPrefs({ secureScreenEnabled })}
                />
              </View>
              <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SwitchRow
                  label={t('settings.readOnlyMode', language)}
                  icon="shield-check"
                  note="开启后禁止新增、编辑或删除，仅允许查看、复制与自动填充"
                  value={isReadOnly}
                  onValueChange={(readOnlyMode) => updateSecurityPrefs({ readOnlyMode })}
                />
              </View>
            </SurfaceCard>
          </View>

          {/* 3. 当前密码库与多库管理 */}
          <View>
            <SectionHeader title="当前密码库与多库管理" />
            <SurfaceCard>
              {vaultMeta ? (
                <View>
                  <View
                    style={{
                      flexDirection: 'row',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      paddingBottom: spacing['2'],
                      gap: spacing['2'],
                    }}
                  >
                    <View style={{ flex: 1, minWidth: 0 }}>
                      <Text style={{ color: colors.text, fontSize: fontSize.base, fontWeight: fontWeight.semibold }}>
                        {vaultMeta.name}
                      </Text>
                      {vaultMeta.description ? (
                        <Text numberOfLines={2} style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2 }}>
                          {vaultMeta.description}
                        </Text>
                      ) : null}
                    </View>
                    {!isReadOnly ? (
                      <Button label="编辑信息" variant="ghost" compact leftIcon="edit" onPress={handleOpenMetaSheet} />
                    ) : null}
                  </View>
                  <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                    <SettingRow
                      icon="key"
                      title="主密码与密钥文件"
                      subtitle="更换主密码、绑定或移除密钥文件"
                      onPress={onOpenChangePassword}
                    />
                  </View>
                  <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                    <SettingRow
                      icon="shield-check"
                      title="加密与安全强度"
                      subtitle={algorithmSummary}
                      onPress={onOpenCryptoSettings}
                    />
                  </View>
                  <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                    <SettingRow
                      icon="download"
                      title="导出加密备份 (.kdbx)"
                      subtitle={backupSubtitle}
                      onPress={handleExportBackup}
                    />
                  </View>
                  <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                    <SettingRow
                      icon="history"
                      title={t('settings.safBackups', language)}
                      subtitle="查看、另存或恢复写前保留的本地副本"
                      onPress={() => handleOpenBackups().catch(() => {})}
                    />
                  </View>
                  {!isReadOnly ? (
                    <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                      <SettingRow
                        icon="upload"
                        title={t('settings.importExport', language)}
                        subtitle="导入 Bitwarden / CSV / KeePass XML 或合并外部 .kdbx"
                        onPress={() => setImportOpen(true)}
                      />
                    </View>
                  ) : null}
                </View>
              ) : (
                <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>当前无已解锁密码库。</Text>
              )}

              <View style={{ marginTop: spacing['4'], paddingTop: spacing['2'], borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SectionHeader
                  title={`已配置密码库 (${profiles.length})`}
                  actionLabel="+ 添加"
                  onAction={() => onOpenSourceSetup('webdav')}
                />
                {profiles.map((p) => {
                  const isCurrent = p.id === activeProfile?.id;
                  const isDef = defaultProfile?.id === p.id;
                  return (
                    <View
                      key={p.id}
                      style={{
                        flexDirection: 'row',
                        alignItems: 'center',
                        minHeight: 56,
                        paddingVertical: spacing['2'],
                        borderTopWidth: 1,
                        borderTopColor: colors.borderSubtle,
                        gap: spacing['2'],
                      }}
                    >
                      <Pressable
                        accessibilityRole="button"
                        accessibilityLabel={`切换到 ${p.name}`}
                        onPress={() => selectProfile(p.id)}
                        android_ripple={{ color: colors.ripple }}
                        style={{ flex: 1, minWidth: 0, minHeight: 48, justifyContent: 'center' }}
                      >
                        <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6 }}>
                          <Text
                            numberOfLines={1}
                            style={{
                              color: colors.text,
                              fontSize: fontSize.sm,
                              fontWeight: fontWeight.semibold,
                              flexShrink: 1,
                            }}
                          >
                            {p.name}
                          </Text>
                          {isDef ? <Badge label="默认" tone="primary" /> : null}
                          {isCurrent && !isDef ? <Badge label="当前" tone="neutral" /> : null}
                        </View>
                        <Text numberOfLines={1} style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2 }}>
                          {p.sourceKind === 'webdav' ? p.webdav?.url : p.localFileName}
                        </Text>
                      </Pressable>
                      <View style={{ flexDirection: 'row', alignItems: 'center', gap: 2 }}>
                        {onEditProfile ? (
                          <Button
                            label="编辑"
                            variant="ghost"
                            compact
                            onPress={() => onEditProfile(p.id)}
                          />
                        ) : null}
                        {!isDef ? (
                          <Button
                            label="设默认"
                            variant="ghost"
                            compact
                            onPress={() => setDefaultProfile(p.id).catch(() => {})}
                          />
                        ) : null}
                        <Button
                          label="移除"
                          variant="danger-ghost"
                          compact
                          onPress={() => handleRemoveProfile(p.id, p.name)}
                        />
                      </View>
                    </View>
                  );
                })}
              </View>

              <View style={{ marginTop: spacing['3'] }}>
                <Button
                  label="立即锁定"
                  variant="secondary"
                  leftIcon="lock"
                  onPress={() => lockVault(false)}
                />
              </View>
            </SurfaceCard>
          </View>

          {/* 4. 外观与交互 */}
          <View>
            <SectionHeader title="外观与交互" />
            <SurfaceCard>
              <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm, fontWeight: fontWeight.semibold, marginBottom: spacing['2'] }}>
                主题外观
              </Text>
              <SegmentTabs
                items={[
                  { key: 'system' as ThemeMode, label: '跟随系统' },
                  { key: 'light' as ThemeMode, label: '浅色' },
                  { key: 'dark' as ThemeMode, label: '深色' },
                ]}
                active={mode}
                onChange={setMode}
              />
              <Text
                style={{
                  color: colors.textSecondary,
                  fontSize: fontSize.sm,
                  fontWeight: fontWeight.semibold,
                  marginTop: spacing['4'],
                  marginBottom: spacing['2'],
                }}
              >
                {t('settings.language', language)}
              </Text>
              <SegmentTabs
                items={[
                  { key: 'zh-CN' as AppLanguage, label: '简体中文' },
                  { key: 'en' as AppLanguage, label: 'English' },
                ]}
                active={language}
                onChange={setLanguage}
              />
              <View style={{ marginTop: spacing['3'], borderTopWidth: 1, borderTopColor: colors.borderSubtle }}>
                <SwitchRow
                  label="触觉反馈"
                  icon="fingerprint"
                  note="复制成功、解锁与删除等关键动作轻震确认"
                  value={securityPrefs.hapticsEnabled}
                  onValueChange={(hapticsEnabled) => updateSecurityPrefs({ hapticsEnabled })}
                />
              </View>
            </SurfaceCard>
          </View>

          {/* 5. 关于与诊断 */}
          <View>
            <SectionHeader title="关于与诊断" />
            <SurfaceCard style={{ paddingVertical: spacing['2'] }}>
              <SettingRow
                icon="info"
                title="加密与解锁性能诊断"
                subtitle="查看 KDF / 解密 / XML 分段耗时与硬件加速状态"
                onPress={onOpenDiagnostics}
              />
              <View
                style={{
                  borderTopWidth: 1,
                  borderTopColor: colors.borderSubtle,
                  flexDirection: 'row',
                  alignItems: 'center',
                  gap: spacing['3'],
                  paddingVertical: spacing['3'],
                }}
              >
                <BrandLogo size={32} />
                <View style={{ flex: 1 }}>
                  <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                    ZeroVault {APP_VERSION}
                  </Text>
                  <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>MIT License · 离线零知识密码管理器</Text>
                </View>
              </View>
            </SurfaceCard>
          </View>
        </ContentFrame>
      </ScrollView>

      {/* 单选 BottomSheet：自动锁定 / 剪贴板自动清除 */}
      <BottomSheet
        visible={picker !== null}
        onClose={() => setPicker(null)}
        title={picker === 'autoLock' ? '切后台自动锁定' : '剪贴板自动清除'}
      >
        {picker === 'autoLock'
          ? AUTO_LOCK_OPTIONS.map((opt) => (
              <BottomsheetOptionPicker
                key={opt.value}
                label={opt.label}
                selected={securityPrefs.autoLockTimeoutMs === opt.value}
                onPress={() => {
                  updateSecurityPrefs({ autoLockTimeoutMs: opt.value }).catch(() => {});
                  setPicker(null);
                }}
              />
            ))
          : CLIPBOARD_CLEAR_OPTIONS.map((opt) => (
              <BottomsheetOptionPicker
                key={opt.value}
                label={opt.label}
                selected={securityPrefs.clipboardClearMs === opt.value}
                onPress={() => {
                  updateSecurityPrefs({ clipboardClearMs: opt.value }).catch(() => {});
                  setPicker(null);
                }}
              />
            ))}
      </BottomSheet>

      <ConfirmSheet
        visible={removeTarget !== null}
        title="移除密码库"
        subtitle={removeTarget?.name}
        message={`移除「${removeTarget?.name ?? ''}」会清除本地缓存与硬件密钥，不影响原 SAF 或 WebDAV 文件。`}
        confirmLabel="移除"
        destructive
        loading={removeBusy}
        onConfirm={handleConfirmRemove}
        onCancel={() => {
          if (!removeBusy) setRemoveTarget(null);
        }}
      />

      {/* 编辑密码库名称与描述 */}
      <BottomSheet visible={metaSheetOpen} onClose={() => setMetaSheetOpen(false)} title="编辑密码库信息">
        <FormField label="密码库名称" value={metaName} onChangeText={setMetaName} placeholder="ZeroVault" />
        <FormField
          label="描述说明（可选）"
          value={metaDesc}
          onChangeText={setMetaDesc}
          placeholder="例如：个人日常账号与 2FA 主库"
          multiline
        />
        <Button label="保存" leftIcon="check" loading={metaBusy} onPress={handleSaveMeta} />
      </BottomSheet>

      {/* 导出备份前主密码验证 */}
      <BottomSheet
        visible={exportVerifyOpen}
        onClose={() => setExportVerifyOpen(false)}
        title="验证当前主密码"
        subtitle="导出全量加密备份前请确认身份"
      >
        {exportVerifyErr ? <AlertBanner title="校验失败" message={exportVerifyErr} tone="danger" /> : null}
        <FormField
          label="当前主密码"
          value={exportVerifyPwd}
          onChangeText={(text) => {
            setExportVerifyPwd(text);
            setExportVerifyErr(null);
          }}
          placeholder="输入主密码"
          secure
        />
        <Button
          label="验证并导出"
          leftIcon="download"
          onPress={() => {
            if (!verifyCurrentMasterPassword(exportVerifyPwd)) {
              setExportVerifyErr('当前主密码不正确。');
              return;
            }
            setExportVerifyOpen(false);
            setExportVerifyPwd('');
            executeExportBackup().catch(() => {});
          }}
        />
      </BottomSheet>

      {/* SAF 写前自动备份管理 */}
      <BottomSheet
        visible={backupsOpen}
        onClose={() => setBackupsOpen(false)}
        title={t('settings.safBackups', language)}
        subtitle="每次本地写回前自动保留最近 5 份原始快照"
      >
        {backupsLoading ? (
          <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>正在扫描本地备份…</Text>
        ) : backupsList.length === 0 ? (
          <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>暂无本地写前自动备份。</Text>
        ) : (
          backupsList.map((item) => (
            <SurfaceCard key={item.relativePath} nested style={{ gap: spacing['2'] }}>
              <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                {item.name}
              </Text>
              <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>
                {new Date(item.modifiedAt).toLocaleString()} · {(item.size / 1024).toFixed(1)} KB
              </Text>
              <View style={{ flexDirection: 'row', gap: spacing['2'] }}>
                <Button
                  label="另存"
                  variant="secondary"
                  compact
                  leftIcon="download"
                  onPress={() => {
                    exportSafBackup(item.relativePath, item.name).catch((err) => {
                      const msg = err instanceof Error ? err.message : String(err);
                      if (!msg.includes('取消')) showToast(msg, 'danger');
                    });
                  }}
                />
                {!isReadOnly ? (
                  <Button
                    label="恢复此版本"
                    variant="danger-ghost"
                    compact
                    onPress={() => setRestoreTarget(item)}
                  />
                ) : null}
              </View>
            </SurfaceCard>
          ))
        )}
      </BottomSheet>

      <ConfirmSheet
        visible={restoreTarget !== null}
        title="恢复本地备份"
        subtitle={restoreTarget?.name}
        message="将使用此备份覆盖当前密码库内容（覆盖前仍会自动留存最新快照），确定继续？"
        confirmLabel="确认恢复"
        destructive
        loading={restoreBusy}
        onCancel={() => {
          if (!restoreBusy) setRestoreTarget(null);
        }}
        onConfirm={async () => {
          if (!restoreTarget) return;
          setRestoreBusy(true);
          try {
            await restoreSafBackup(restoreTarget.relativePath);
            setRestoreTarget(null);
            setBackupsOpen(false);
          } catch (err) {
            showToast(err instanceof Error ? err.message : String(err), 'danger');
          } finally {
            setRestoreBusy(false);
          }
        }}
      />

      {/* 数据导入与外部 .kdbx 合并 */}
      <BottomSheet
        visible={importOpen}
        onClose={() => setImportOpen(false)}
        title={t('settings.importExport', language)}
        subtitle="纯离线解析，不上传任何数据"
      >
        <SurfaceCard nested style={{ gap: spacing['3'] }}>
          <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
            导入外部密码管理器导出文件
          </Text>
          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, lineHeight: 18 }}>
            支持 Bitwarden JSON、Chrome / Edge CSV、KeePass 2.x XML 及通用 CSV，自动识别目录与 TOTP。
          </Text>
          <Button
            label={importFileName ? `已选：${importFileName}` : '选择 JSON / CSV / XML 文件'}
            variant="secondary"
            leftIcon="upload"
            onPress={() => handlePickImportFile().catch(() => {})}
          />
          {importPreview ? (
            <View style={{ gap: spacing['2'] }}>
              <AlertBanner
                title={`识别为 ${formatImportFormat(importPreview.format)}`}
                message={`共解析 ${importPreview.entries.length} 条可导入凭据${importPreview.warnings.length > 0 ? `（含 ${importPreview.warnings.length} 条提示）` : ''}`}
                tone={importPreview.entries.length > 0 ? 'success' : 'warning'}
              />
              {importPreview.entries.length > 0 ? (
                <Button
                  label={`导入全部 ${importPreview.entries.length} 条`}
                  leftIcon="check"
                  loading={importBusy}
                  onPress={handleConfirmImport}
                />
              ) : null}
            </View>
          ) : null}
        </SurfaceCard>

        <SurfaceCard nested style={{ gap: spacing['3'] }}>
          <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
            手动合并外部 .kdbx 密码库
          </Text>
          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, lineHeight: 18 }}>
            按 UUID 与修改时间执行无损合并与删除墓碑同步；若外部库与当前库主密码相同，下方密码可留空。
          </Text>
          <Button
            label={mergeKdbxName ? `已选：${mergeKdbxName}` : '选择外部 .kdbx 文件'}
            variant="secondary"
            leftIcon="file"
            onPress={() => handlePickMergeKdbx().catch(() => {})}
          />
          {mergeKdbxBytes ? (
            <>
              <FormField
                label="外部库主密码（可选）"
                value={mergeKdbxPassword}
                onChangeText={setMergeKdbxPassword}
                placeholder="与当前库相同时留空"
                secure
              />
              <Button
                label="开始合并"
                leftIcon="check"
                loading={mergeBusy}
                onPress={handleExecuteMergeKdbx}
              />
            </>
          ) : null}
        </SurfaceCard>
      </BottomSheet>

      {/* 自定义受信任浏览器管理 */}
      <BottomSheet
        visible={browsersOpen}
        onClose={() => setBrowsersOpen(false)}
        title={t('settings.trustedBrowsers', language)}
        subtitle="为小众浏览器或自编译 Chromium 启用按网址匹配自动填充"
      >
        <View style={{ flexDirection: 'row', alignItems: 'flex-end', gap: spacing['2'] }}>
          <View style={{ flex: 1 }}>
            <FormField
              label="Android 应用包名"
              value={newBrowserPkg}
              onChangeText={setNewBrowserPkg}
              placeholder="例如 com.kiwibrowser.browser"
            />
          </View>
          <View style={{ marginBottom: spacing['4'] }}>
            <Button label="添加" compact onPress={() => handleAddBrowserPkg().catch(() => {})} />
          </View>
        </View>
        {customBrowsers.length === 0 ? (
          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>尚未添加自定义浏览器包名。</Text>
        ) : (
          customBrowsers.map((pkg) => (
            <SurfaceCard key={pkg} nested style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' }}>
              <Text style={{ color: colors.text, fontSize: fontSize.sm, flex: 1 }}>{pkg}</Text>
              <Button
                label="移除"
                variant="danger-ghost"
                compact
                onPress={() => {
                  updateSecurityPrefs({
                    customTrustedBrowsers: customBrowsers.filter((item) => item !== pkg),
                  }).catch(() => {});
                }}
              />
            </SurfaceCard>
          ))
        )}
      </BottomSheet>
    </View>
  );
}
