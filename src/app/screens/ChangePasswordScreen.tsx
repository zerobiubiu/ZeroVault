/**
 * 主密码与密钥文件管理二级页（ChangePasswordScreen）：
 * - 高危变更前强制验证当前主密码（若当前库设置了主密码）；
 * - 支持一键生成易记 6 词高熵词组（Diceware 风格）；
 * - 支持保持现有密钥文件、绑定/更换本地密钥文件、生成全新 .keyx 或移除密钥文件；
 * - 明确提示主密码/密钥文件丢失不可找回与自动重加密、同步刷新生物识别凭证。
 */
import React, { useRef, useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';
import { fromBase64, generateKeyFileV2, toBase64, wipeBytes } from '../../kdbx';
import { getNativeStorage } from '../../native';
import {
  DEFAULT_PASSPHRASE_OPTIONS,
  evaluatePassphraseStrength,
  generatePassphrase,
} from '../../security';
import type { KeyFileSourceConfig } from '../../storage';
import { useTheme } from '../../theme';
import { BottomSheet } from '../components/BottomSheet';
import { Icon } from '../components/Icon';
import {
  AlertBanner,
  Button,
  FormField,
  SectionHeader,
  SegmentTabs,
  SurfaceCard,
  SwitchRow,
  type TextInputHandle,
} from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { StrengthMeter } from '../components/StrengthMeter';
import { useKeyboardPadding } from '../components/useKeyboardPadding';
import { useVaultCoordinator } from '../state/VaultCoordinator';

type KeyFileAction = 'keep' | 'replace-local' | 'generate' | 'remove';

export function ChangePasswordScreen({ onClose }: { readonly onClose: () => void }): React.JSX.Element {
  const { colors, spacing, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const keyboardPadding = useKeyboardPadding();
  const {
    crypto,
    activeProfile,
    verifyCurrentMasterPassword,
    changeVaultCredentials,
    runWithAutoLockSuspended,
    showToast,
    haptic,
  } = useVaultCoordinator();

  const needsCurrentPassword = activeProfile?.lastPasswordMode === 'password';
  const currentlyHasKeyFile = Boolean(activeProfile && activeProfile.keyFileSource.kind !== 'none');

  const newPasswordRef = useRef<TextInputHandle>(null);
  const confirmPasswordRef = useRef<TextInputHandle>(null);
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [useKeyFileOnly, setUseKeyFileOnly] = useState(false);

  const [keyAction, setKeyAction] = useState<KeyFileAction>('keep');
  const [pickedKeyBytes, setPickedKeyBytes] = useState<Uint8Array | null>(null);
  const [pickedKeySource, setPickedKeySource] = useState<KeyFileSourceConfig | null>(null);
  const [pickedKeyName, setPickedKeyName] = useState('');

  const [errorText, setErrorText] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [phraseSheetOpen, setPhraseSheetOpen] = useState(false);
  const [phrasePreview, setPhrasePreview] = useState(() => generatePassphrase(DEFAULT_PASSPHRASE_OPTIONS, crypto));

  const willHaveKeyFile =
    keyAction === 'keep'
      ? currentlyHasKeyFile
      : keyAction === 'remove'
        ? false
        : pickedKeyBytes !== null;

  const handlePickLocalKeyFile = async () => {
    const native = getNativeStorage();
    if (!native) {
      setErrorText('当前环境无法选择本地密钥文件。');
      return;
    }
    try {
      const doc = await runWithAutoLockSuspended(() => native.pickDocument());
      const b64 = await native.readDocumentBase64(doc.uri);
      if (pickedKeyBytes) wipeBytes(pickedKeyBytes);
      setPickedKeyBytes(fromBase64(b64));
      setPickedKeySource({ kind: 'local-saf', uri: doc.uri, displayName: doc.displayName });
      setPickedKeyName(doc.displayName);
      setErrorText(null);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消')) setErrorText(msg);
    }
  };

  const handleGenerateKeyFile = async () => {
    const native = getNativeStorage();
    if (!native) {
      setErrorText('当前环境无法保存新密钥文件。');
      return;
    }
    const bytes = generateKeyFileV2(crypto);
    try {
      const suggested = `${activeProfile?.name || 'zerovault'}.keyx`;
      const doc = await runWithAutoLockSuspended(() => native.createDocument(suggested));
      await native.writeDocumentBase64(doc.uri, toBase64(bytes));
      if (pickedKeyBytes) wipeBytes(pickedKeyBytes);
      setPickedKeyBytes(bytes);
      setPickedKeySource({ kind: 'local-saf', uri: doc.uri, displayName: doc.displayName });
      setPickedKeyName(doc.displayName);
      setErrorText(null);
      haptic('confirm');
      showToast(`已生成并保存密钥文件：${doc.displayName}`, 'success');
    } catch (err) {
      wipeBytes(bytes);
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消')) setErrorText(msg);
    }
  };

  const handleSubmit = async () => {
    setErrorText(null);

    if (needsCurrentPassword && !verifyCurrentMasterPassword(currentPassword)) {
      setErrorText('当前主密码不正确，请核对后重试。');
      haptic('reject');
      return;
    }

    if ((keyAction === 'replace-local' || keyAction === 'generate') && !pickedKeyBytes) {
      setErrorText(keyAction === 'generate' ? '请先生成并保存新的 .keyx 密钥文件。' : '请先选择要绑定的本地密钥文件。');
      return;
    }

    if (useKeyFileOnly) {
      if (!willHaveKeyFile) {
        setErrorText('仅密钥文件模式必须先绑定一个有效的密钥文件。');
        return;
      }
    } else {
      if (newPassword !== confirmPassword) {
        setErrorText('两次输入的新主密码不一致。');
        return;
      }
      if (newPassword.length === 0) {
        if (keyAction === 'keep') {
          setErrorText('请输入新主密码，或选择要变更的密钥文件操作。');
          return;
        }
        if (!needsCurrentPassword && !willHaveKeyFile) {
          setErrorText('移除密钥文件后必须设置非空主密码。');
          return;
        }
      }
    }

    setBusy(true);
    try {
      const finalPassword: string | null = useKeyFileOnly
        ? null
        : newPassword.length > 0
          ? newPassword
          : needsCurrentPassword
            ? currentPassword
            : null;

      if (finalPassword === null && !willHaveKeyFile) {
        throw new Error('不能同时移除主密码和密钥文件，至少保留一项凭据。');
      }

      await changeVaultCredentials({
        newPassword: finalPassword,
        keyFileBytes:
          keyAction === 'keep'
            ? undefined
            : keyAction === 'remove'
              ? null
              : pickedKeyBytes,
        keyFileSource:
          keyAction === 'keep'
            ? undefined
            : keyAction === 'remove'
              ? { kind: 'none' }
              : pickedKeySource ?? undefined,
      });

      if (pickedKeyBytes) {
        wipeBytes(pickedKeyBytes);
        setPickedKeyBytes(null);
      }
      setCurrentPassword('');
      setNewPassword('');
      setConfirmPassword('');
      haptic('confirm');
      onClose();
    } catch (err) {
      setErrorText(err instanceof Error ? err.message : String(err));
      haptic('reject');
    } finally {
      setBusy(false);
    }
  };

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title="主密码与密钥文件"
        subtitle={activeProfile?.name}
        left={
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="返回"
            onPress={onClose}
            android_ripple={{ color: colors.ripple, borderless: true }}
            style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
          >
            <Icon name="arrow-left" size={22} color={colors.text} />
          </Pressable>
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
          {errorText ? <AlertBanner title="操作失败" message={errorText} tone="danger" /> : null}

          <AlertBanner
            title="凭据不可找回，请先备份"
            message="修改主密码或密钥文件后将重新加密整个数据库并同步更新生物识别凭证；主密码或密钥文件一旦丢失无人可恢复。"
            tone="warning"
          />

          {needsCurrentPassword ? (
            <SurfaceCard>
              <SectionHeader title="1. 验证当前身份" />
              <FormField
                label="当前主密码"
                value={currentPassword}
                onChangeText={setCurrentPassword}
                placeholder="输入当前主密码以继续"
                secure
                returnKeyType="next"
                onSubmitEditing={() => newPasswordRef.current?.focus()}
              />
            </SurfaceCard>
          ) : null}

          <SurfaceCard>
            <SectionHeader title={needsCurrentPassword ? '2. 密钥文件设置' : '1. 密钥文件设置'} />
            <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginBottom: spacing['2'] }}>
              当前状态：{currentlyHasKeyFile ? `已绑定（${activeProfile?.keyFileSource.kind === 'local-saf' || activeProfile?.keyFileSource.kind === 'webdav' ? activeProfile.keyFileSource.displayName : '密钥文件'}）` : '未绑定密钥文件'}
            </Text>
            <SegmentTabs
              items={[
                { key: 'keep' as KeyFileAction, label: '保持不变' },
                { key: 'replace-local' as KeyFileAction, label: '选择本地' },
                { key: 'generate' as KeyFileAction, label: '新建 .keyx' },
                ...(currentlyHasKeyFile ? [{ key: 'remove' as KeyFileAction, label: '移除' }] : []),
              ]}
              active={keyAction}
              onChange={(next) => {
                setKeyAction(next);
                if (next === 'keep' || next === 'remove') {
                  if (pickedKeyBytes) wipeBytes(pickedKeyBytes);
                  setPickedKeyBytes(null);
                  setPickedKeySource(null);
                  setPickedKeyName('');
                }
                if (next === 'remove') setUseKeyFileOnly(false);
              }}
            />

            {keyAction === 'replace-local' ? (
              <View style={{ marginTop: spacing['3'] }}>
                <Button
                  label={pickedKeyName ? `已选：${pickedKeyName}` : '选择本地密钥文件'}
                  variant="secondary"
                  leftIcon="keyfile"
                  onPress={handlePickLocalKeyFile}
                />
              </View>
            ) : null}

            {keyAction === 'generate' ? (
              <View style={{ marginTop: spacing['3'], gap: spacing['2'] }}>
                <Button
                  label={pickedKeyName ? `已生成：${pickedKeyName}` : '生成 256-bit .keyx 密钥文件'}
                  variant="secondary"
                  leftIcon="keyfile"
                  onPress={handleGenerateKeyFile}
                />
                <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                  请将生成的 .keyx 文件妥善备份到独立介质，避免与 .kdbx 放在同一云盘目录。
                </Text>
              </View>
            ) : null}

            {keyAction === 'remove' ? (
              <View style={{ marginTop: spacing['3'] }}>
                <AlertBanner
                  title="将移除密钥文件要求"
                  message="保存后仅使用主密码即可解锁此数据库，原密钥文件不再参与加密派生。"
                  tone="info"
                />
              </View>
            ) : null}
          </SurfaceCard>

          <SurfaceCard>
            <SectionHeader title={needsCurrentPassword ? '3. 主密码设置' : '2. 主密码设置'} />
            {willHaveKeyFile ? (
              <View style={{ marginBottom: spacing['2'] }}>
                <SwitchRow
                  label="仅使用密钥文件解锁（不设主密码）"
                  note="严格写入无密码复合凭据（password: null）"
                  value={useKeyFileOnly}
                  onValueChange={setUseKeyFileOnly}
                />
              </View>
            ) : null}

            {!useKeyFileOnly ? (
              <>
                <FormField
                  label="新主密码"
                  value={newPassword}
                  onChangeText={setNewPassword}
                  placeholder={keyAction !== 'keep' && needsCurrentPassword ? '留空则保持当前主密码不变' : '输入新主密码'}
                  secure
                  inputRef={newPasswordRef}
                  returnKeyType="next"
                  onSubmitEditing={() => confirmPasswordRef.current?.focus()}
                  rightAction={{ label: '易记词组', icon: 'sparkles', onPress: () => setPhraseSheetOpen(true) }}
                />
                {newPassword.length > 0 ? (
                  <View style={{ marginTop: -spacing['2'], marginBottom: spacing['4'] }}>
                    <StrengthMeter password={newPassword} />
                  </View>
                ) : null}
                <FormField
                  label="确认新主密码"
                  value={confirmPassword}
                  onChangeText={setConfirmPassword}
                  placeholder={keyAction !== 'keep' && needsCurrentPassword ? '留空则保持当前主密码不变' : '再次输入新主密码'}
                  secure
                  inputRef={confirmPasswordRef}
                />
              </>
            ) : null}

            <Button label="应用并重新加密" leftIcon="shield-check" loading={busy} onPress={handleSubmit} />
          </SurfaceCard>

          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, textAlign: 'center' }}>
            主密码与密钥文件只在内存中派生加密密钥，绝不明文落盘。
          </Text>
        </ContentFrame>
      </ScrollView>

      <BottomSheet
        visible={phraseSheetOpen}
        onClose={() => setPhraseSheetOpen(false)}
        title="生成易记主密码"
        subtitle="6 个随机词词组，兼顾高强度与易记忆"
        footer={
          <View style={{ flexDirection: 'row', gap: spacing['2'] }}>
            <Button
              label="换一组"
              variant="secondary"
              leftIcon="refresh"
              style={{ flex: 1 }}
              onPress={() => setPhrasePreview(generatePassphrase(DEFAULT_PASSPHRASE_OPTIONS, crypto))}
            />
            <Button
              label="使用此词组"
              leftIcon="check"
              style={{ flex: 1 }}
              onPress={() => {
                setNewPassword(phrasePreview);
                setConfirmPassword(phrasePreview);
                setPhraseSheetOpen(false);
                haptic('confirm');
              }}
            />
          </View>
        }
      >
        <SurfaceCard nested>
          <Text
            selectable
            style={{
              color: colors.text,
              fontSize: fontSize.lg,
              fontWeight: fontWeight.semibold,
              lineHeight: 28,
            }}
          >
            {phrasePreview}
          </Text>
          <View style={{ marginTop: spacing['3'] }}>
            <StrengthMeter
              password={phrasePreview}
              overrideReport={evaluatePassphraseStrength(DEFAULT_PASSPHRASE_OPTIONS)}
            />
          </View>
        </SurfaceCard>
      </BottomSheet>
    </View>
  );
}
