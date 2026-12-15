/**
 * 安全与系统设置页（SettingsScreen）：
 * - 修复原卡片头错位问题，全部开关采用统一 SwitchRow；
 * - 零功能解释段落；支持切换启动默认密码库；底部紧凑展示 BrandLogo 与版本号。
 */
import React, { useState } from 'react';
import { Alert, Pressable, ScrollView, Text, View } from 'react-native';
import type { KdbxCipher, KdbxKdf } from '../../kdbx';
import { AUTO_LOCK_OPTIONS, CLIPBOARD_CLEAR_OPTIONS } from '../../security';
import { useTheme, type ThemeMode } from '../../theme';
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
import { StrengthMeter } from '../components/StrengthMeter';
import { APP_VERSION } from '../version';
import { useVaultCoordinator } from '../state/VaultCoordinator';

export function SettingsScreen({
  onOpenSourceSetup,
}: {
  readonly onOpenSourceSetup: (initialTab?: 'webdav' | 'local' | 'create') => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight, mode, setMode } = useTheme();
  const insets = useSafeInsets();
  const {
    profiles,
    defaultProfile,
    activeProfile,
    vaultMeta,
    biometricCapability,
    autofillEnabled,
    securityPrefs,
    enableBiometricForActiveVault,
    disableBiometricForActiveVault,
    updateSecurityPrefs,
    openAutofillSettings,
    selectProfile,
    setDefaultProfile,
    removeProfile,
    getVaultCryptoSettings,
    updateVaultCryptoSettings,
    changeVaultMasterPassword,
    exportVaultBackup,
    lockVault,
    showToast,
  } = useVaultCoordinator();

  const [bioBusy, setBioBusy] = useState(false);
  const [vaultSecurityOpen, setVaultSecurityOpen] = useState(false);
  const [newMasterPwd, setNewMasterPwd] = useState('');
  const [confirmMasterPwd, setConfirmMasterPwd] = useState('');
  const [editCipher, setEditCipher] = useState<KdbxCipher>('aes256-cbc');
  const [editKdf, setEditKdf] = useState<KdbxKdf>('argon2id');
  const [editMemMiB, setEditMemMiB] = useState('16');
  const [editIter, setEditIter] = useState('2');
  const [editPar, setEditPar] = useState('2');
  const [editAesRounds, setEditAesRounds] = useState('60000');
  const [secError, setSecError] = useState<string | null>(null);
  const [secBusy, setSecBusy] = useState(false);

  const openVaultSecurityPanel = () => {
    const current = getVaultCryptoSettings();
    if (current) {
      setEditCipher(current.cipher);
      setEditKdf(current.kdf);
      setEditMemMiB(String(Math.max(1, Math.round((current.kdfMemoryKiB ?? 16384) / 1024))));
      setEditIter(String(current.kdfIterations ?? 2));
      setEditPar(String(current.kdfParallelism ?? 2));
      setEditAesRounds(String(current.aesRounds ?? 60000));
    }
    setNewMasterPwd('');
    setConfirmMasterPwd('');
    setSecError(null);
    setVaultSecurityOpen(true);
  };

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
    Alert.alert(
      '移除密码库',
      `移除「${name}」会清除本地缓存与硬件密钥，不影响原 SAF 或 WebDAV 文件。`,
      [
        { text: '取消', style: 'cancel' },
        { text: '移除', style: 'destructive', onPress: () => removeProfile(id) },
      ],
    );
  };

  const bioBadge = !biometricCapability.available
    ? { label: '不可用', tone: 'neutral' as const }
    : biometricCapability.strongBoxSupported
      ? { label: 'StrongBox', tone: 'success' as const }
      : { label: 'TEE', tone: 'primary' as const };

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader title="设置" />

      <ScrollView
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'],
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
      >
        <ContentFrame style={{ gap: spacing['4'] }}>
          {/* 1. 生物识别与硬件安全 */}
          <SurfaceCard accentTone={activeProfile?.biometricEnabled ? 'success' : 'primary'}>
            <SectionHeader title="生物识别" right={<Badge label={bioBadge.label} tone={bioBadge.tone} />} />
            <SwitchRow
              label="指纹 / 面容解锁"
              note={
                activeProfile?.biometricEnabled
                  ? '离线缓存的 WebDAV 凭据与远程密钥已绑定生物识别硬件封包'
                  : '未启用时离线缓存依赖 Android 设备锁屏态硬件密钥保护'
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
                  label="刷新极速解锁缓存（免重复 KDF）"
                  variant="secondary"
                  compact
                  loading={bioBusy}
                  onPress={() => handleToggleBiometric(true)}
                />
              </View>
            ) : null}
          </SurfaceCard>

          {/* 2. Android 系统自动填充 */}
          <SurfaceCard>
            <SectionHeader
              title="系统自动填充"
              right={
                <Badge
                  label={autofillEnabled ? '已启用' : '未启用'}
                  tone={autofillEnabled ? 'success' : 'warning'}
                />
              }
            />
            <SwitchRow
              label="同步已解锁凭据"
              value={securityPrefs.autofillSyncEnabled}
              onValueChange={(autofillSyncEnabled) => updateSecurityPrefs({ autofillSyncEnabled })}
            />
            <View style={{ marginTop: spacing['3'] }}>
              <Button
                label={autofillEnabled ? '系统设置' : '启用服务'}
                variant={autofillEnabled ? 'secondary' : 'primary'}
                onPress={openAutofillSettings}
              />
            </View>
          </SurfaceCard>

          {/* 3. 锁定与隐私 */}
          <SurfaceCard>
            <SectionHeader title="安全与隐私" />
            <SwitchRow
              label="防截屏 (FLAG_SECURE)"
              value={securityPrefs.secureScreenEnabled}
              onValueChange={(secureScreenEnabled) => updateSecurityPrefs({ secureScreenEnabled })}
            />

            <View style={{ marginTop: 10, paddingTop: 12, borderTopWidth: 1, borderTopColor: colors.border }}>
              <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, fontWeight: fontWeight.semibold, marginBottom: 8 }}>
                自动锁定
              </Text>
              <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 8 }}>
                {AUTO_LOCK_OPTIONS.map((opt) => {
                  const selected = securityPrefs.autoLockTimeoutMs === opt.value;
                  return (
                    <Pressable
                      key={opt.value}
                      onPress={() => updateSecurityPrefs({ autoLockTimeoutMs: opt.value })}
                      style={{
                        backgroundColor: selected ? colors.action : colors.surfaceSunken,
                        borderRadius: radius.full,
                        paddingHorizontal: 12,
                        paddingVertical: 7,
                      }}
                    >
                      <Text
                        style={{
                          color: selected ? colors.actionText : colors.textSecondary,
                          fontSize: fontSize.xs,
                          fontWeight: fontWeight.semibold,
                        }}
                      >
                        {opt.label.replace('（推荐）', '')}
                      </Text>
                    </Pressable>
                  );
                })}
              </View>
            </View>

            <View style={{ marginTop: 14, paddingTop: 12, borderTopWidth: 1, borderTopColor: colors.border }}>
              <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, fontWeight: fontWeight.semibold, marginBottom: 8 }}>
                剪贴板自动清除
              </Text>
              <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 8 }}>
                {CLIPBOARD_CLEAR_OPTIONS.map((opt) => {
                  const selected = securityPrefs.clipboardClearMs === opt.value;
                  return (
                    <Pressable
                      key={opt.value}
                      onPress={() => updateSecurityPrefs({ clipboardClearMs: opt.value })}
                      style={{
                        backgroundColor: selected ? colors.action : colors.surfaceSunken,
                        borderRadius: radius.full,
                        paddingHorizontal: 12,
                        paddingVertical: 7,
                      }}
                    >
                      <Text
                        style={{
                          color: selected ? colors.actionText : colors.textSecondary,
                          fontSize: fontSize.xs,
                          fontWeight: fontWeight.semibold,
                        }}
                      >
                        {opt.label.replace('（推荐）', '')}
                      </Text>
                    </Pressable>
                  );
                })}
              </View>
            </View>
          </SurfaceCard>

          {/* 4. 外观 */}
          <SurfaceCard>
            <SectionHeader title="外观" />
            <SegmentTabs
              items={[
                { key: 'system' as ThemeMode, label: '跟随系统' },
                { key: 'light' as ThemeMode, label: '浅色' },
                { key: 'dark' as ThemeMode, label: '深色' },
              ]}
              active={mode}
              onChange={setMode}
            />
          </SurfaceCard>

          {/* 5. 密码库管理 */}
          <SurfaceCard>
            <SectionHeader
              title={`密码库 (${profiles.length})`}
              actionLabel="+ 添加"
              onAction={() => onOpenSourceSetup('webdav')}
            />
            {vaultMeta ? (
              <View style={{ marginBottom: 10, gap: 8 }}>
                <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                  KDBX {vaultMeta.format.version} · {vaultMeta.format.cipher.toUpperCase()} · {vaultMeta.format.kdf.toUpperCase()}
                </Text>
                {vaultMeta.lastUnlockTiming ? (
                  <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                    {`${vaultMeta.lastUnlockTiming.kdfSummary} · ${Math.max(1, Math.round(vaultMeta.lastUnlockTiming.fileBytes / 1024))} KB · 解锁 ${vaultMeta.lastUnlockTiming.totalMs}ms（${vaultMeta.lastUnlockTiming.kdfCacheHit ? '硬件极速缓存 0ms' : `KDF ${vaultMeta.lastUnlockTiming.kdfMs}ms`} / 解密 ${vaultMeta.lastUnlockTiming.payloadMs}ms / XML ${vaultMeta.lastUnlockTiming.xmlMs}ms）`}
                  </Text>
                ) : null}
                <View style={{ flexDirection: 'row', gap: spacing['2'] }}>
                  <Button
                    label="主密码与加密参数"
                    variant="secondary"
                    compact
                    style={{ flex: 1 }}
                    onPress={openVaultSecurityPanel}
                  />
                  <Button
                    label="导出备份"
                    variant="ghost"
                    compact
                    onPress={async () => {
                      try {
                        await exportVaultBackup();
                      } catch (err) {
                        const msg = err instanceof Error ? err.message : String(err);
                        if (!msg.includes('取消')) showToast(msg, 'danger');
                      }
                    }}
                  />
                </View>
              </View>
            ) : null}

            {profiles.map((p) => {
              const isCurrent = p.id === activeProfile?.id;
              const isDef = defaultProfile?.id === p.id;
              return (
                <View
                  key={p.id}
                  style={{
                    flexDirection: 'row',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    minHeight: 54,
                    paddingVertical: 10,
                    borderTopWidth: 1,
                    borderTopColor: colors.border,
                    gap: 8,
                  }}
                >
                  <Pressable onPress={() => selectProfile(p.id)} style={{ flex: 1, minWidth: 0 }}>
                    <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6 }}>
                      <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold, flexShrink: 1 }}>
                        {p.name}
                      </Text>
                      {isDef ? <Badge label="默认" tone="primary" /> : null}
                      {isCurrent && !isDef ? <Badge label="当前" tone="neutral" /> : null}
                    </View>
                    <Text numberOfLines={1} style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2 }}>
                      {p.sourceKind === 'webdav' ? p.webdav?.url : p.localFileName}
                    </Text>
                  </Pressable>
                  <View style={{ flexDirection: 'row', alignItems: 'center', gap: 4 }}>
                    {!isDef ? (
                      <Button label="设默认" variant="ghost" compact onPress={() => setDefaultProfile(p.id)} />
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

            <View style={{ marginTop: spacing['3'] }}>
              <Button label="锁定" variant="secondary" onPress={() => lockVault(false)} />
            </View>
          </SurfaceCard>

          <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 10, paddingVertical: spacing['2'] }}>
            <BrandLogo size={24} />
            <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>ZeroVault {APP_VERSION}</Text>
          </View>
        </ContentFrame>
      </ScrollView>

      {/* 当前密码库安全参数与主密码修改覆盖层（内嵌 View 受 FLAG_SECURE 保护） */}
      {vaultSecurityOpen && vaultMeta ? (
        <View
          style={{
            position: 'absolute',
            top: 0,
            left: 0,
            right: 0,
            bottom: 0,
            backgroundColor: colors.background,
          }}
        >
          <ScreenHeader
            title="主密码与加密参数"
            subtitle={vaultMeta.name}
            right={<Button label="关闭" variant="ghost" compact onPress={() => setVaultSecurityOpen(false)} />}
          />
          <ScrollView
            contentContainerStyle={{ padding: spacing['4'], gap: spacing['4'] }}
            keyboardShouldPersistTaps="handled"
          >
            <ContentFrame style={{ gap: spacing['4'] }}>
              {secError ? <AlertBanner title="操作失败" message={secError} tone="danger" /> : null}

              <SurfaceCard>
                <SectionHeader title="修改主密码" />
                <FormField
                  label="新主密码"
                  value={newMasterPwd}
                  onChangeText={setNewMasterPwd}
                  placeholder="••••••••"
                  secure
                />
                {newMasterPwd.length > 0 ? (
                  <View style={{ marginTop: -10, marginBottom: 16 }}>
                    <StrengthMeter password={newMasterPwd} />
                  </View>
                ) : null}
                <FormField
                  label="确认新主密码"
                  value={confirmMasterPwd}
                  onChangeText={setConfirmMasterPwd}
                  placeholder="••••••••"
                  secure
                />
                <Button
                  label="更新主密码并重加密"
                  loading={secBusy}
                  onPress={async () => {
                    if (newMasterPwd !== confirmMasterPwd) {
                      setSecError('两次输入的新主密码不一致。');
                      return;
                    }
                    setSecError(null);
                    setSecBusy(true);
                    try {
                      await changeVaultMasterPassword(newMasterPwd);
                      setNewMasterPwd('');
                      setConfirmMasterPwd('');
                    } catch (err) {
                      setSecError(err instanceof Error ? err.message : String(err));
                    } finally {
                      setSecBusy(false);
                    }
                  }}
                />
              </SurfaceCard>

              <SurfaceCard>
                <SectionHeader title="加密算法与 KDF 参数" />
                {vaultMeta.format.version !== '3.1' ? (
                  <>
                    <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, marginBottom: 6 }}>
                      对称加密算法
                    </Text>
                    <SegmentTabs
                      items={[
                        { key: 'aes256-cbc' as KdbxCipher, label: 'AES-256' },
                        { key: 'chacha20' as KdbxCipher, label: 'ChaCha20' },
                      ]}
                      active={editCipher === 'chacha20' ? 'chacha20' : 'aes256-cbc'}
                      onChange={setEditCipher}
                    />
                    <View style={{ height: spacing['4'] }} />
                    <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, marginBottom: 6 }}>
                      密钥派生函数 (KDF)
                    </Text>
                    <SegmentTabs
                      items={[
                        { key: 'argon2id' as KdbxKdf, label: 'Argon2id' },
                        { key: 'argon2d' as KdbxKdf, label: 'Argon2d' },
                        { key: 'aes-kdf' as KdbxKdf, label: 'AES-KDF' },
                      ]}
                      active={editKdf}
                      onChange={setEditKdf}
                    />
                    <View style={{ height: spacing['4'] }} />
                  </>
                ) : null}

                {editKdf === 'aes-kdf' || vaultMeta.format.version === '3.1' ? (
                  <FormField
                    label="AES-KDF 迭代轮数"
                    value={editAesRounds}
                    onChangeText={setEditAesRounds}
                    keyboardType="numeric"
                    placeholder="60000"
                  />
                ) : (
                  <>
                    <FormField
                      label="Argon2 内存 (MiB，建议 16–64)"
                      value={editMemMiB}
                      onChangeText={setEditMemMiB}
                      keyboardType="numeric"
                      placeholder="16"
                    />
                    <FormField
                      label="Argon2 迭代次数 (1–100)"
                      value={editIter}
                      onChangeText={setEditIter}
                      keyboardType="numeric"
                      placeholder="2"
                    />
                    <FormField
                      label="Argon2 并行度 (1–16)"
                      value={editPar}
                      onChangeText={setEditPar}
                      keyboardType="numeric"
                      placeholder="2"
                    />
                  </>
                )}

                <Button
                  label="应用并重新加密"
                  variant="secondary"
                  loading={secBusy}
                  onPress={async () => {
                    setSecError(null);
                    setSecBusy(true);
                    try {
                      await updateVaultCryptoSettings({
                        cipher: editCipher,
                        kdf: editKdf,
                        kdfMemoryKiB: Math.max(1, Number.parseInt(editMemMiB, 10) || 16) * 1024,
                        kdfIterations: Math.max(1, Number.parseInt(editIter, 10) || 2),
                        kdfParallelism: Math.max(1, Number.parseInt(editPar, 10) || 2),
                        aesRounds: Math.max(1000, Number.parseInt(editAesRounds, 10) || 60000),
                      });
                    } catch (err) {
                      setSecError(err instanceof Error ? err.message : String(err));
                    } finally {
                      setSecBusy(false);
                    }
                  }}
                />
              </SurfaceCard>
            </ContentFrame>
          </ScrollView>
        </View>
      ) : null}
    </View>
  );
}
