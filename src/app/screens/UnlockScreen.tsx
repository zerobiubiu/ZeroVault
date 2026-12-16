/**
 * 解锁门户页（UnlockScreen）：
 * - 首次使用：三张价值区隔卡片分流（WebDAV / 本地 .kdbx / 从零新建）；
 * - 已配置库：沉浸式单库解锁，多库收纳入库名下拉 BottomSheet；
 * - 生物识别为唯一视觉焦点，取消/失败温和承接；
 * - 仅密钥模式直接呈现无歧义提示，彻底移除「可留空」占位符。
 */
import React, { useEffect, useRef, useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { BrandLogo } from '../components/BrandLogo';
import { Icon, type IconName } from '../components/Icon';
import {
  AlertBanner,
  Badge,
  Button,
  FormField,
  SurfaceCard,
  SwitchRow,
  type TextInputHandle,
} from '../components/Primitives';
import { ProfileSwitcherSheet } from '../components/ProfileSwitcherSheet';
import { ContentFrame, useSafeInsets } from '../components/SafeLayout';
import { useKeyboardPadding } from '../components/useKeyboardPadding';
import { useVaultCoordinator } from '../state/VaultCoordinator';

const ENTRY_CARDS: ReadonlyArray<{
  readonly key: 'webdav' | 'local' | 'create';
  readonly icon: IconName;
  readonly title: string;
  readonly subtitle: string;
}> = [
  { key: 'webdav', icon: 'cloud', title: '连接 WebDAV 同步库', subtitle: '多设备加密同步，防冲突' },
  { key: 'local', icon: 'file', title: '打开本地 .kdbx', subtitle: '直接读写手机或云盘文件' },
  { key: 'create', icon: 'plus', title: '从零新建密码库', subtitle: '生成标准 KDBX 4.1 库' },
];

export function UnlockScreen({
  onOpenSourceSetup,
}: {
  readonly onOpenSourceSetup: (initialTab?: 'webdav' | 'local' | 'create') => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const keyboardPadding = useKeyboardPadding();
  const {
    profiles,
    defaultProfile,
    activeProfile,
    autoUnlockNonce,
    biometricCapability,
    unlockVault,
    unlockWithBiometric,
  } = useVaultCoordinator();

  const [password, setPassword] = useState('');
  const [noPasswordComponent, setNoPasswordComponent] = useState(false);
  const [webdavPassword, setWebdavPassword] = useState('');
  const [remoteKeyPassword, setRemoteKeyPassword] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [errorText, setErrorText] = useState<string | null>(null);
  const [switcherOpen, setSwitcherOpen] = useState(false);
  const lastHandledNonceRef = useRef(0);
  const webdavPwdRef = useRef<TextInputHandle | null>(null);

  useEffect(() => {
    setPassword('');
    setWebdavPassword('');
    setRemoteKeyPassword('');
    setErrorText(null);
    if (activeProfile) {
      setNoPasswordComponent(
        activeProfile.keyFileSource.kind !== 'none' && activeProfile.lastPasswordMode === 'no-password',
      );
    }
  }, [activeProfile?.id]);

  // 启动或超时锁库回前台时自动唤起默认密码库解锁（防重复弹窗）
  useEffect(() => {
    if (autoUnlockNonce <= 0 || autoUnlockNonce === lastHandledNonceRef.current) return;
    const target = activeProfile ?? defaultProfile;
    if (!target) return;
    lastHandledNonceRef.current = autoUnlockNonce;

    const timer = setTimeout(() => {
      // 1. 已绑定生物识别且设备可用 -> 自动弹出系统 BiometricPrompt
      if (target.biometricEnabled && biometricCapability.available) {
        setSubmitting(true);
        unlockWithBiometric(target.id)
          .catch((err) => {
            const msg = err instanceof Error ? err.message : String(err);
            if (!msg.includes('取消') && !msg.includes('CANCELED')) {
              setErrorText(msg);
            }
          })
          .finally(() => setSubmitting(false));
        return;
      }

      // 2. 无密码组件（仅密钥）或空密码库，且所需 WebDAV 凭据已就绪 -> 自动尝试直接解锁
      const davReady = target.sourceKind !== 'webdav' || target.hasCachedWebDavPassword;
      const keyReady =
        target.keyFileSource.kind !== 'webdav' ||
        target.hasCachedRemoteKeyFile ||
        target.hasCachedWebDavPassword;
      if (
        davReady &&
        keyReady &&
        (target.lastPasswordMode === 'no-password' || target.lastPasswordMode === 'empty-password')
      ) {
        setSubmitting(true);
        unlockVault({
          profileId: target.id,
          password: target.lastPasswordMode === 'no-password' ? null : '',
          probeEmptyPasswordWithKeyFile: target.keyFileSource.kind !== 'none',
          rememberSecretsInKeystore: true,
        })
          .catch((err) => {
            setErrorText(err instanceof Error ? err.message : String(err));
          })
          .finally(() => setSubmitting(false));
      }
    }, 40);

    return () => clearTimeout(timer);
  }, [activeProfile, autoUnlockNonce, biometricCapability.available, defaultProfile, unlockVault, unlockWithBiometric]);

  if (profiles.length === 0 || !activeProfile) {
    return (
      <ScrollView
        style={{ flex: 1, backgroundColor: colors.background }}
        contentContainerStyle={{
          flexGrow: 1,
          justifyContent: 'center',
          paddingHorizontal: spacing['4'] + Math.max(insets.left, insets.right),
          paddingVertical: spacing['8'],
        }}
      >
        <ContentFrame style={{ maxWidth: 420, gap: spacing['6'] }}>
          <View style={{ alignItems: 'center', gap: spacing['3'] }}>
            <BrandLogo size={76} />
            <Text style={{ color: colors.text, fontSize: fontSize['2xl'], fontWeight: fontWeight.semibold }}>
              ZeroVault
            </Text>
            <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm }}>
              本地加密 · 完全掌控你的密码
            </Text>
          </View>

          <View style={{ gap: spacing['3'] }}>
            {ENTRY_CARDS.map((card) => (
              <SurfaceCard
                key={card.key}
                onPress={() => onOpenSourceSetup(card.key)}
                accessibilityLabel={`${card.title}，${card.subtitle}`}
                style={{ minHeight: 76, justifyContent: 'center' }}
              >
                <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['4'] }}>
                  <View
                    style={{
                      width: 44,
                      height: 44,
                      borderRadius: radius.md,
                      backgroundColor: colors.actionSubtle,
                      alignItems: 'center',
                      justifyContent: 'center',
                    }}
                  >
                    <Icon name={card.icon} size={22} color={colors.actionSubtleText} />
                  </View>
                  <View style={{ flex: 1, minWidth: 0 }}>
                    <View
                      style={{
                        flexDirection: 'row',
                        alignItems: 'center',
                        flexWrap: 'wrap',
                        gap: spacing['2'],
                      }}
                    >
                      <Text style={{ color: colors.text, fontSize: fontSize.base, fontWeight: fontWeight.semibold }}>
                        {card.title}
                      </Text>
                      {card.key === 'webdav' ? <Badge label="常用" tone="primary" /> : null}
                    </View>
                    <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm, marginTop: 2 }}>
                      {card.subtitle}
                    </Text>
                  </View>
                  <Icon name="chevron-right" size={18} color={colors.textMuted} />
                </View>
              </SurfaceCard>
            ))}
          </View>
        </ContentFrame>
      </ScrollView>
    );
  }

  const hasKeyFile = activeProfile.keyFileSource.kind !== 'none';
  const needWebDavPassword =
    activeProfile.sourceKind === 'webdav' && !activeProfile.hasCachedWebDavPassword;
  const needSeparateKeyDavPwd =
    activeProfile.keyFileSource.kind === 'webdav' &&
    !activeProfile.keyFileSource.useSameAuthAsVault &&
    !activeProfile.hasCachedRemoteKeyFile &&
    !activeProfile.hasCachedWebDavPassword;
  const showBiometricPrimary = activeProfile.biometricEnabled && biometricCapability.available;

  const metaLine =
    activeProfile.sourceKind === 'webdav'
      ? `WebDAV${activeProfile.keyFileSource.kind === 'webdav' ? ' · 已绑定远程密钥' : ''}${activeProfile.biometricEnabled ? ' · 生物识别' : ''}`
      : `本地文件${activeProfile.keyFileSource.kind === 'local-saf' ? ' · 本地密钥文件' : ''}${activeProfile.biometricEnabled ? ' · 生物识别' : ''}`;

  const handleUnlock = async () => {
    setErrorText(null);
    setSubmitting(true);
    try {
      await unlockVault({
        profileId: activeProfile.id,
        password: noPasswordComponent ? null : password,
        probeEmptyPasswordWithKeyFile: hasKeyFile && password.length === 0,
        webdavPassword: webdavPassword || undefined,
        remoteKeyWebdavPassword: remoteKeyPassword || undefined,
        rememberSecretsInKeystore: true,
      });
      setPassword('');
    } catch (err) {
      setErrorText(err instanceof Error ? err.message : String(err));
    } finally {
      setSubmitting(false);
    }
  };

  const handleBiometric = async () => {
    setErrorText(null);
    setSubmitting(true);
    try {
      await unlockWithBiometric(activeProfile.id);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消') && !msg.includes('CANCELED')) {
        setErrorText(msg);
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
    <ScrollView
      style={{ flex: 1 }}
      contentContainerStyle={{
        paddingTop: spacing['4'],
        paddingBottom: spacing['8'] + keyboardPadding,
        paddingLeft: spacing['4'] + insets.left,
        paddingRight: spacing['4'] + insets.right,
      }}
      keyboardShouldPersistTaps="handled"
    >
      <ContentFrame style={{ gap: spacing['5'] }}>
        {/* 紧凑品牌顶栏 */}
        <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' }}>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['3'] }}>
            <Text style={{ color: colors.text, fontSize: fontSize.xl, fontWeight: fontWeight.semibold }}>
              ZeroVault
            </Text>
          </View>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="添加密码库"
            onPress={() => onOpenSourceSetup('webdav')}
            android_ripple={{ color: colors.ripple, borderless: true }}
            style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
          >
            <Icon name="plus" size={22} color={colors.textSecondary} />
          </Pressable>
        </View>

        {/* 沉浸式当前库标题与元信息 */}
        <View style={{ alignItems: 'center', gap: spacing['3'], paddingTop: spacing['2'] }}>
          <BrandLogo size={64} />
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`当前密码库 ${activeProfile.name}，点按切换密码库`}
            onPress={() => setSwitcherOpen(true)}
            android_ripple={{ color: colors.ripple }}
            style={{
              flexDirection: 'row',
              alignItems: 'center',
              gap: spacing['1'],
              minHeight: 48,
              paddingHorizontal: spacing['3'],
              borderRadius: radius.full,
            }}
          >
            <Text
              numberOfLines={1}
              style={{ color: colors.text, fontSize: fontSize.xl, fontWeight: fontWeight.semibold }}
            >
              {activeProfile.name}
            </Text>
            <Icon name="chevron-down" size={18} color={colors.textSecondary} />
          </Pressable>
          <Text numberOfLines={1} style={{ color: colors.textMuted, fontSize: fontSize.sm }}>
            {metaLine}
          </Text>
        </View>

        {errorText ? <AlertBanner title="解锁失败" message={errorText} tone="danger" /> : null}

        <SurfaceCard>
          {showBiometricPrimary ? (
            <>
              <Button
                label="生物识别解锁"
                leftIcon="fingerprint"
                onPress={handleBiometric}
                loading={submitting}
              />
              <View
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  gap: spacing['3'],
                  marginVertical: spacing['4'],
                }}
              >
                <View style={{ flex: 1, height: 1, backgroundColor: colors.borderSubtle }} />
                <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>或使用主密码</Text>
                <View style={{ flex: 1, height: 1, backgroundColor: colors.borderSubtle }} />
              </View>
            </>
          ) : null}

          {hasKeyFile && noPasswordComponent ? (
            <View
              style={{
                backgroundColor: colors.actionSubtle,
                borderRadius: radius.md,
                paddingHorizontal: spacing['3'],
                paddingVertical: spacing['3'],
                marginBottom: spacing['3'],
                gap: spacing['2'],
              }}
            >
              <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                <Icon name="keyfile" size={18} color={colors.actionSubtleText} />
                <Text style={{ color: colors.actionSubtleText, fontSize: fontSize.sm, fontWeight: fontWeight.semibold, flex: 1 }}>
                  使用密钥文件解锁（无主密码）
                </Text>
              </View>
              <Button
                label="改用主密码解锁"
                variant="ghost"
                compact
                onPress={() => setNoPasswordComponent(false)}
              />
            </View>
          ) : null}

          {hasKeyFile && !noPasswordComponent ? (
            <View style={{ marginBottom: spacing['2'] }}>
              <SwitchRow
                label="仅用密钥文件解锁（无主密码）"
                icon="keyfile"
                value={noPasswordComponent}
                onValueChange={setNoPasswordComponent}
              />
            </View>
          ) : null}

          {!noPasswordComponent ? (
            <FormField
              label="主密码"
              value={password}
              onChangeText={setPassword}
              placeholder="输入主密码"
              secure
              autoFocus={!showBiometricPrimary && activeProfile.lastPasswordMode === 'password'}
              returnKeyType={needWebDavPassword ? 'next' : 'done'}
              onSubmitEditing={needWebDavPassword ? () => webdavPwdRef.current?.focus() : handleUnlock}
            />
          ) : null}

          {needWebDavPassword ? (
            <FormField
              label="WebDAV 密码"
              value={webdavPassword}
              onChangeText={setWebdavPassword}
              placeholder="输入 WebDAV 密码"
              secure
              inputRef={webdavPwdRef}
              returnKeyType="done"
              onSubmitEditing={handleUnlock}
            />
          ) : null}

          {needSeparateKeyDavPwd ? (
            <FormField
              label="远程密钥 WebDAV 密码"
              value={remoteKeyPassword}
              onChangeText={setRemoteKeyPassword}
              placeholder="输入远程密钥密码"
              secure
            />
          ) : null}

          <Button
            label={noPasswordComponent && !showBiometricPrimary ? '用密钥文件解锁' : '解锁'}
            variant={showBiometricPrimary ? 'secondary' : 'primary'}
            leftIcon={noPasswordComponent ? 'keyfile' : 'shield-check'}
            onPress={handleUnlock}
            loading={submitting}
          />

        </SurfaceCard>

        {profiles.length > 1 ? (
          <View style={{ alignItems: 'center' }}>
            <Badge label={`已配置 ${profiles.length} 个密码库 · 点上方库名切换`} tone="neutral" />
          </View>
        ) : null}
      </ContentFrame>
    </ScrollView>

      <ProfileSwitcherSheet
        visible={switcherOpen}
        onClose={() => setSwitcherOpen(false)}
        onAddVault={() => {
          setSwitcherOpen(false);
          onOpenSourceSetup('webdav');
        }}
      />
    </View>
  );
}
