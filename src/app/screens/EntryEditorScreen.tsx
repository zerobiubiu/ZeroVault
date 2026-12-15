/**
 * 条目新建与编辑页（EntryEditorScreen）：
 * - 统一 ScreenHeader；Placeholder 仅放输入示例；零冗余说明。
 */
import React, { useMemo, useRef, useState } from 'react';
import { KeyboardAvoidingView, Platform, Pressable, ScrollView, Text, TextInput, View } from 'react-native';
import {
  formatTotpUri,
  fromBase64,
  parseTotpInput,
  type ParsedTotpItem,
  type TotpSecretEncoding,
  type TotpSourceFormat,
} from '../../kdbx';
import { getNativeQr, getNativeStorage } from '../../native';
import { DEFAULT_PASSWORD_OPTIONS, generatePassword } from '../../security';
import { useTheme } from '../../theme';
import {
  AlertBanner,
  Badge,
  Button,
  FormField,
  SectionHeader,
  SurfaceCard,
  SwitchRow,
} from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { StrengthMeter } from '../components/StrengthMeter';
import { TotpCard } from '../components/TotpCard';
import { useVaultCoordinator } from '../state/VaultCoordinator';

const LEGACY_TOTP_KEYS = [
  'TOTP',
  'TimeOtp-Secret-Base32',
  'TimeOtp-Secret-Hex',
  'TimeOtp-Secret-Base64',
  'TimeOtp-Secret-UTF8',
  'TimeOtp-Length',
  'TimeOtp-Period',
  'TimeOtp-Algorithm',
  'TOTP Seed',
  'TOTP Settings',
] as const;

const TOTP_INTERNAL_KEYS = new Set<string>(['otp', ...LEGACY_TOTP_KEYS]);

const TOTP_ENCODING_OPTIONS: readonly { readonly value: TotpSecretEncoding; readonly label: string }[] = [
  { value: 'auto', label: '自动' },
  { value: 'base32', label: 'Base32' },
  { value: 'base64', label: 'Base64' },
  { value: 'hex', label: 'Hex (16进制)' },
  { value: 'utf8', label: 'UTF-8' },
];

function formatSourceLabel(fmt: TotpSourceFormat): string {
  switch (fmt) {
    case 'otpauth-uri':
      return 'otpauth://';
    case 'google-migration':
      return 'Google 迁移码';
    case 'steam-uri':
      return 'Steam Guard';
    case 'base32':
      return 'Base32';
    case 'hex':
      return 'Hex';
    case 'base64':
      return 'Base64';
    case 'utf8':
      return 'UTF-8';
  }
}

interface EditableCustomField {
  readonly id: number;
  readonly originalKey?: string;
  key: string;
  value: string;
  protected: boolean;
}

export function EntryEditorScreen({
  entryId,
  prefill,
  onClose,
  onSaved,
}: {
  readonly entryId?: string;
  readonly prefill?: { title?: string; username?: string; password?: string; url?: string };
  readonly onClose: () => void;
  readonly onSaved: (savedId: string) => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const {
    vaultRevision,
    groups,
    crypto,
    getEntryDetail,
    readEntryField,
    readEntryTotp,
    upsertEntry,
    addAttachment,
    removeAttachment,
    copySensitive,
    runWithAutoLockSuspended,
    showToast,
  } = useVaultCoordinator();

  const existing = useMemo(() => {
    void vaultRevision;
    if (!entryId) return null;
    try {
      return getEntryDetail(entryId);
    } catch {
      return null;
    }
  }, [entryId, getEntryDetail, vaultRevision]);

  const selectableGroups = useMemo(() => groups.filter((g) => !g.isRecycleBin), [groups]);

  const initialTotp = useMemo(() => {
    if (!existing) return '';
    const direct = readEntryField(existing.id, 'otp');
    if (direct) return direct;
    const cfg = readEntryTotp(existing.id);
    return cfg ? formatTotpUri(cfg, existing.username || existing.title) : '';
  }, [existing, readEntryField, readEntryTotp]);

  const [groupId, setGroupId] = useState(existing?.groupId ?? selectableGroups[0]?.id ?? '');
  const [title, setTitle] = useState(existing?.title ?? prefill?.title ?? '');
  const [username, setUsername] = useState(existing?.username ?? prefill?.username ?? '');
  const [password, setPassword] = useState(
    existing ? readEntryField(existing.id, 'Password') : (prefill?.password ?? ''),
  );
  const [url, setUrl] = useState(existing?.url ?? prefill?.url ?? '');
  const [totpUri, setTotpUri] = useState(initialTotp);
  const [totpEncoding, setTotpEncoding] = useState<TotpSecretEncoding>('auto');
  const [totpDigitsMode, setTotpDigitsMode] = useState<'6' | '8' | 'steam'>('6');
  const [totpPeriod, setTotpPeriod] = useState<30 | 60>(30);
  const [totpAlgorithm, setTotpAlgorithm] = useState<'SHA1' | 'SHA256' | 'SHA512'>('SHA1');
  const [migrationCandidates, setMigrationCandidates] = useState<readonly ParsedTotpItem[]>([]);
  const [qrBusy, setQrBusy] = useState(false);
  const [tagsText, setTagsText] = useState(existing ? existing.tags.join(', ') : '');
  const [notes, setNotes] = useState(existing?.notes ?? '');
  const [expires, setExpires] = useState(existing?.expires ?? false);
  const [expiryDate, setExpiryDate] = useState(
    existing?.expiryTime ? existing.expiryTime.slice(0, 10) : '',
  );
  const nextFieldIdRef = useRef(1000);
  const [customFields, setCustomFields] = useState<EditableCustomField[]>(() =>
    existing
      ? existing.customFields
          .filter((f) => !TOTP_INTERNAL_KEYS.has(f.key))
          .map((f, idx) => ({
            id: idx + 1,
            originalKey: f.key,
            key: f.key,
            value: f.protected ? readEntryField(existing.id, f.key) : (f.value ?? ''),
            protected: f.protected,
          }))
      : [],
  );
  const [removedKeys, setRemovedKeys] = useState<string[]>([]);
  const [saving, setSaving] = useState(false);
  const [errorText, setErrorText] = useState<string | null>(null);

  const isRawSecretInput =
    totpUri.trim().length > 0 && !/^otpauth(-migration)?:\/\//i.test(totpUri.trim());

  const parsedTotpResult = useMemo(() => {
    const trimmed = totpUri.trim();
    if (!trimmed) return null;
    return parseTotpInput(trimmed, {
      encoding: totpEncoding,
      algorithm: totpAlgorithm,
      digits: totpDigitsMode === 'steam' ? 5 : totpDigitsMode === '8' ? 8 : 6,
      period: totpPeriod,
      encoder: totpDigitsMode === 'steam' ? 'steam' : 'default',
      fallbackIssuer: title.trim() || undefined,
      fallbackAccount: username.trim() || title.trim() || undefined,
    });
  }, [title, totpAlgorithm, totpDigitsMode, totpEncoding, totpPeriod, totpUri, username]);

  const applyImportedTotpItem = (item: ParsedTotpItem) => {
    setTotpUri(item.canonicalUri);
    setMigrationCandidates([]);
    if (!title.trim() && item.config.issuer) {
      setTitle(item.config.issuer);
    }
    if (!username.trim() && item.config.account) {
      setUsername(item.config.account);
    }
    showToast(`已导入 2FA（${formatSourceLabel(item.sourceFormat)}）`, 'success');
  };

  const handleQrTextImported = (qrText: string) => {
    const parsed = parseTotpInput(qrText, {
      encoding: 'auto',
      fallbackIssuer: title.trim() || undefined,
      fallbackAccount: username.trim() || title.trim() || undefined,
    });
    if (!parsed.ok) {
      // 保留原始文本到输入框，方便用户手动切换编码或核对
      setTotpUri(qrText.trim());
      setMigrationCandidates([]);
      showToast(parsed.error, 'warning');
      return;
    }
    if (parsed.items.length === 1) {
      applyImportedTotpItem(parsed.items[0]);
      return;
    }
    setMigrationCandidates(parsed.items);
    showToast(`检测到 ${parsed.items.length} 个 2FA 账号，请选择要绑定的项`, 'info');
  };

  const handleImportQr = async (mode: 'camera' | 'image') => {
    const nativeQr = getNativeQr();
    if (!nativeQr) {
      showToast('当前环境不支持原生二维码识别，请直接粘贴密钥或 otpauth:// 链接', 'warning');
      return;
    }
    setQrBusy(true);
    try {
      const res = await runWithAutoLockSuspended(() =>
        mode === 'camera' ? nativeQr.scanQrCode() : nativeQr.decodeQrFromImage(),
      );
      if (res?.text) {
        handleQrTextImported(res.text);
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消') && !msg.includes('CANCELED')) {
        showToast(msg, 'danger');
      }
    } finally {
      setQrBusy(false);
    }
  };

  const handleQuickGenerate = () => {
    setPassword(generatePassword(DEFAULT_PASSWORD_OPTIONS, crypto));
  };

  const handleAddCustomField = () => {
    const id = nextFieldIdRef.current++;
    setCustomFields((prev) => [...prev, { id, key: '', value: '', protected: false }]);
  };

  const handleSave = async () => {
    if (!title.trim()) {
      setErrorText('请填写标题。');
      return;
    }

    let expiryIso: string | undefined;
    if (expires) {
      const trimmedDate = expiryDate.trim();
      if (!/^\d{4}-\d{2}-\d{2}$/.test(trimmedDate) || Number.isNaN(Date.parse(`${trimmedDate}T23:59:59Z`))) {
        setErrorText('到期日期格式无效，请使用 YYYY-MM-DD（例如 2027-06-30）。');
        return;
      }
      expiryIso = `${trimmedDate}T23:59:59Z`;
    }

    setErrorText(null);
    setSaving(true);
    try {
      const deletedSet = new Set<string>(removedKeys);
      // 自定义字段重命名时，自动移除旧字段名，防止产生重复副本
      for (const f of customFields) {
        if (f.originalKey && f.originalKey !== f.key.trim()) {
          deletedSet.add(f.originalKey);
        }
      }
      // 校验并规范化 2FA 配置为标准 otpauth:// URI（保留 Steam/算法/位数/周期，确保跨软件 100% 互通）
      let normalizedTotpUri = '';
      if (totpUri.trim().length > 0) {
        if (!parsedTotpResult || !parsedTotpResult.ok) {
          setErrorText(parsedTotpResult?.error ?? '2FA 密钥格式无效，请检查后重试。');
          setSaving(false);
          return;
        }
        if (parsedTotpResult.items.length > 1) {
          setMigrationCandidates(parsedTotpResult.items);
          setErrorText('检测到多个 Google 迁移 2FA 账号，请先点选要绑定到当前条目的那一条。');
          setSaving(false);
          return;
        }
        normalizedTotpUri = parsedTotpResult.items[0].canonicalUri;
      }

      // 若用户修改或清空了 TOTP，同步清理历史 KeePass/KeeTrayTOTP 兼容字段，统一规范到 otp
      const totpChanged = normalizedTotpUri !== initialTotp.trim();
      if (totpChanged) {
        for (const legacyKey of LEGACY_TOTP_KEYS) {
          deletedSet.add(legacyKey);
        }
      }

      const patches = [
        ...Array.from(deletedSet).map((key) => ({ key, value: null as string | null })),
        ...customFields
          .filter((f) => f.key.trim().length > 0)
          .map((f) => ({ key: f.key.trim(), value: f.value, protected: f.protected })),
      ];

      const saved = await upsertEntry({
        id: existing?.id,
        groupId: groupId || undefined,
        title: title.trim(),
        username: username.trim(),
        password,
        url: url.trim(),
        totpUri: totpChanged || !existing ? normalizedTotpUri : undefined,
        tags: tagsText
          .split(/[,;，；]+/)
          .map((s) => s.trim())
          .filter(Boolean),
        notes,
        expires,
        expiryTime: expiryIso,
        customFields: patches,
      });
      onSaved(saved.id);
    } catch (err) {
      setErrorText(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  };

  return (
    <KeyboardAvoidingView
      style={{ flex: 1, backgroundColor: colors.background }}
      behavior={Platform.OS === 'ios' ? 'padding' : 'height'}
    >
      <ScreenHeader
        title={existing ? '编辑条目' : '新建条目'}
        left={<Button label="取消" variant="ghost" compact onPress={onClose} />}
        right={<Button label="保存" variant="primary" compact onPress={handleSave} loading={saving} />}
      />

      <ScrollView
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'],
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
        keyboardShouldPersistTaps="handled"
      >
        <ContentFrame style={{ gap: spacing['4'] }}>
          {errorText ? <AlertBanner title="保存失败" message={errorText} tone="danger" /> : null}

          <SurfaceCard>
            {selectableGroups.length > 1 ? (
              <View style={{ marginBottom: 16 }}>
                <SectionHeader title="分组" />
                <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 8 }}>
                  {selectableGroups.map((g) => {
                    const selected = g.id === groupId;
                    return (
                      <Pressable
                        key={g.id}
                        onPress={() => setGroupId(g.id)}
                        style={{
                          backgroundColor: selected ? colors.action : colors.surfaceSunken,
                          borderRadius: radius.full,
                          paddingHorizontal: 14,
                          height: 34,
                          justifyContent: 'center',
                        }}
                      >
                        <Text
                          style={{
                            color: selected ? colors.actionText : colors.textSecondary,
                            fontSize: fontSize.xs,
                            fontWeight: fontWeight.semibold,
                          }}
                        >
                          {g.name}
                        </Text>
                      </Pressable>
                    );
                  })}
                </ScrollView>
              </View>
            ) : null}

            <FormField label="标题" value={title} onChangeText={setTitle} placeholder="GitHub" />
            <FormField label="用户名" value={username} onChangeText={setUsername} placeholder="alice@example.com" />
            <FormField
              label="密码"
              value={password}
              onChangeText={setPassword}
              placeholder="••••••••"
              secure
              monospace
              rightAction={{ label: '生成', onPress: handleQuickGenerate }}
            />
            {password.length > 0 ? (
              <View style={{ marginTop: -10, marginBottom: 18 }}>
                <StrengthMeter password={password} />
              </View>
            ) : null}
            <FormField
              label="网址"
              value={url}
              onChangeText={setUrl}
              placeholder="https://github.com"
              keyboardType="url"
            />
          </SurfaceCard>

          <SurfaceCard>
            <SectionHeader title="双因素认证 (2FA)" />
            <View style={{ flexDirection: 'row', gap: 8, marginBottom: spacing['3'] }}>
              <View style={{ flex: 1 }}>
                <Button
                  label="扫二维码"
                  variant="secondary"
                  compact
                  loading={qrBusy}
                  onPress={() => handleImportQr('camera')}
                />
              </View>
              <View style={{ flex: 1 }}>
                <Button
                  label="相册识图"
                  variant="secondary"
                  compact
                  disabled={qrBusy}
                  onPress={() => handleImportQr('image')}
                />
              </View>
              {totpUri.trim().length > 0 ? (
                <Button
                  label="清空"
                  variant="ghost"
                  compact
                  onPress={() => {
                    setTotpUri('');
                    setMigrationCandidates([]);
                  }}
                />
              ) : null}
            </View>

            <FormField
              label="密钥或链接（otpauth:// / Base32 / 32位Hex / Base64）"
              value={totpUri}
              onChangeText={(text) => {
                setTotpUri(text);
                if (migrationCandidates.length > 0) setMigrationCandidates([]);
              }}
              placeholder="otpauth://totp/... 或粘贴密钥"
              monospace
            />

            {isRawSecretInput ? (
              <View style={{ gap: 10, marginTop: -6, marginBottom: spacing['3'] }}>
                <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 6 }}>
                  {TOTP_ENCODING_OPTIONS.map((opt) => {
                    const selected = totpEncoding === opt.value;
                    return (
                      <Pressable
                        key={opt.value}
                        onPress={() => setTotpEncoding(opt.value)}
                        style={{
                          backgroundColor: selected ? colors.action : colors.surfaceSunken,
                          borderRadius: radius.full,
                          paddingHorizontal: 12,
                          height: 30,
                          justifyContent: 'center',
                        }}
                      >
                        <Text
                          style={{
                            color: selected ? colors.actionText : colors.textSecondary,
                            fontSize: fontSize.xs,
                            fontWeight: fontWeight.semibold,
                          }}
                        >
                          {opt.label}
                        </Text>
                      </Pressable>
                    );
                  })}
                </ScrollView>

                <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 6 }}>
                  {(['6', '8', 'steam'] as const).map((mode) => {
                    const selected = totpDigitsMode === mode;
                    const label = mode === 'steam' ? 'Steam 5位' : `${mode} 位`;
                    return (
                      <Pressable
                        key={mode}
                        onPress={() => setTotpDigitsMode(mode)}
                        style={{
                          backgroundColor: selected ? colors.actionSubtle : colors.surfaceSunken,
                          borderRadius: radius.full,
                          paddingHorizontal: 10,
                          height: 28,
                          justifyContent: 'center',
                        }}
                      >
                        <Text
                          style={{
                            color: selected ? colors.actionSubtleText : colors.textSecondary,
                            fontSize: fontSize.xs,
                            fontWeight: fontWeight.semibold,
                          }}
                        >
                          {label}
                        </Text>
                      </Pressable>
                    );
                  })}
                  {([30, 60] as const).map((sec) => {
                    const selected = totpPeriod === sec;
                    return (
                      <Pressable
                        key={sec}
                        onPress={() => setTotpPeriod(sec)}
                        style={{
                          backgroundColor: selected ? colors.actionSubtle : colors.surfaceSunken,
                          borderRadius: radius.full,
                          paddingHorizontal: 10,
                          height: 28,
                          justifyContent: 'center',
                        }}
                      >
                        <Text
                          style={{
                            color: selected ? colors.actionSubtleText : colors.textSecondary,
                            fontSize: fontSize.xs,
                            fontWeight: fontWeight.semibold,
                          }}
                        >
                          {sec}s
                        </Text>
                      </Pressable>
                    );
                  })}
                  {totpDigitsMode !== 'steam'
                    ? (['SHA1', 'SHA256', 'SHA512'] as const).map((alg) => {
                        const selected = totpAlgorithm === alg;
                        return (
                          <Pressable
                            key={alg}
                            onPress={() => setTotpAlgorithm(alg)}
                            style={{
                              backgroundColor: selected ? colors.actionSubtle : colors.surfaceSunken,
                              borderRadius: radius.full,
                              paddingHorizontal: 10,
                              height: 28,
                              justifyContent: 'center',
                            }}
                          >
                            <Text
                              style={{
                                color: selected ? colors.actionSubtleText : colors.textSecondary,
                                fontSize: fontSize.xs,
                                fontWeight: fontWeight.semibold,
                              }}
                            >
                              {alg}
                            </Text>
                          </Pressable>
                        );
                      })
                    : null}
                </ScrollView>
              </View>
            ) : null}

            {migrationCandidates.length > 1 ? (
              <View style={{ gap: 8, marginBottom: spacing['2'] }}>
                <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                  选择要绑定的迁移账号（共 {migrationCandidates.length} 项）
                </Text>
                {migrationCandidates.map((item, idx) => (
                  <Pressable
                    key={`${item.canonicalUri}-${idx}`}
                    onPress={() => applyImportedTotpItem(item)}
                    style={{
                      backgroundColor: colors.surfaceSunken,
                      borderRadius: radius.md,
                      paddingHorizontal: 12,
                      paddingVertical: 10,
                      flexDirection: 'row',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                    }}
                  >
                    <View style={{ flex: 1, paddingRight: 8 }}>
                      <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                        {item.config.issuer || item.config.account || `账号 #${idx + 1}`}
                      </Text>
                      {item.config.account ? (
                        <Text numberOfLines={1} style={{ color: colors.textSecondary, fontSize: fontSize.xs, marginTop: 2 }}>
                          {item.config.account}
                        </Text>
                      ) : null}
                    </View>
                    <Badge label="导入" tone="info" />
                  </Pressable>
                ))}
              </View>
            ) : parsedTotpResult && parsedTotpResult.ok && parsedTotpResult.items.length === 1 ? (
              <View style={{ gap: 8 }}>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6 }}>
                  <Badge label={`已识别 · ${formatSourceLabel(parsedTotpResult.items[0].sourceFormat)}`} tone="success" />
                  <Badge
                    label={
                      parsedTotpResult.items[0].config.encoder === 'steam'
                        ? `Steam 5位 · ${parsedTotpResult.items[0].config.period}s`
                        : `${parsedTotpResult.items[0].config.algorithm} · ${parsedTotpResult.items[0].config.digits}位 · ${parsedTotpResult.items[0].config.period}s`
                    }
                    tone="neutral"
                  />
                </View>
                <TotpCard
                  config={parsedTotpResult.items[0].config}
                  onCopy={(code) => copySensitive(code, '2FA 验证码')}
                />
              </View>
            ) : parsedTotpResult && !parsedTotpResult.ok ? (
              <Text style={{ color: colors.danger, fontSize: fontSize.xs, marginTop: -4 }}>
                {parsedTotpResult.error}
              </Text>
            ) : null}
          </SurfaceCard>

          <SurfaceCard>
            <SectionHeader title="附加信息" />
            <FormField label="标签" value={tagsText} onChangeText={setTagsText} placeholder="工作, 重要" />
            <FormField label="备注" value={notes} onChangeText={setNotes} placeholder="" multiline />

            <SwitchRow label="设置到期日" value={expires} onValueChange={setExpires} topDivider />
            {expires ? (
              <View style={{ marginTop: spacing['2'] }}>
                <FormField
                  label="到期日期 (YYYY-MM-DD)"
                  value={expiryDate}
                  onChangeText={setExpiryDate}
                  placeholder="2027-06-30"
                />
              </View>
            ) : null}
          </SurfaceCard>

          <SurfaceCard>
            <SectionHeader title="自定义字段" actionLabel="+ 添加" onAction={handleAddCustomField} />
            {customFields.map((item, idx) => (
              <View
                key={item.id}
                style={{
                  paddingVertical: 12,
                  borderTopWidth: idx === 0 ? 0 : 1,
                  borderTopColor: colors.border,
                  gap: 8,
                }}
              >
                <View style={{ flexDirection: 'row', gap: 8, alignItems: 'center' }}>
                  <TextInput
                    value={item.key}
                    onChangeText={(text) =>
                      setCustomFields((prev) =>
                        prev.map((f) => (f.id === item.id ? { ...f, key: text } : f)),
                      )
                    }
                    placeholder="字段名"
                    placeholderTextColor={colors.textMuted}
                    style={{
                      flex: 1,
                      backgroundColor: colors.surfaceSunken,
                      color: colors.text,
                      borderRadius: radius.sm,
                      paddingHorizontal: 12,
                      minHeight: 42,
                    }}
                  />
                  <Button
                    label="删除"
                    variant="danger-ghost"
                    compact
                    onPress={() => {
                      const keyToRemove = item.originalKey || item.key.trim();
                      if (keyToRemove) {
                        setRemovedKeys((prev) => [...prev, keyToRemove]);
                      }
                      setCustomFields((prev) => prev.filter((f) => f.id !== item.id));
                    }}
                  />
                </View>
                <TextInput
                  value={item.value}
                  onChangeText={(text) =>
                    setCustomFields((prev) =>
                      prev.map((f) => (f.id === item.id ? { ...f, value: text } : f)),
                    )
                  }
                  placeholder="字段值"
                  placeholderTextColor={colors.textMuted}
                  secureTextEntry={item.protected}
                  autoCorrect={false}
                  autoComplete={item.protected ? 'off' : undefined}
                  importantForAutofill={item.protected ? 'no' : 'auto'}
                  style={{
                    backgroundColor: colors.surfaceSunken,
                    color: colors.text,
                    borderRadius: radius.sm,
                    paddingHorizontal: 12,
                    minHeight: 42,
                  }}
                />
                <SwitchRow
                  label="加密保护"
                  value={item.protected}
                  onValueChange={(val) =>
                    setCustomFields((prev) =>
                      prev.map((f) => (f.id === item.id ? { ...f, protected: val } : f)),
                    )
                  }
                />
              </View>
            ))}
          </SurfaceCard>

          {existing ? (
            <SurfaceCard>
              <SectionHeader
                title={`附件 (${existing.attachments.length})`}
                actionLabel="+ 添加附件"
                onAction={async () => {
                  const native = getNativeStorage();
                  if (!native) {
                    setErrorText('当前环境无法选择本地附件文件。');
                    return;
                  }
                  try {
                    const doc = await runWithAutoLockSuspended(() => native.pickDocument());
                    const b64 = await native.readDocumentBase64(doc.uri);
                    const bytes = fromBase64(b64);
                    await addAttachment(existing.id, doc.displayName || 'attachment.bin', bytes);
                  } catch (err) {
                    const msg = err instanceof Error ? err.message : String(err);
                    if (!msg.includes('取消')) showToast(msg, 'danger');
                  }
                }}
              />
              {existing.attachments.map((att) => (
                <View
                  key={att.id}
                  style={{
                    flexDirection: 'row',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    paddingVertical: 8,
                    borderTopWidth: 1,
                    borderTopColor: colors.border,
                    gap: 8,
                  }}
                >
                  <View style={{ flex: 1, minWidth: 0 }}>
                    <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm }}>
                      {att.name}
                    </Text>
                    <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                      {(att.size / 1024).toFixed(1)} KB
                    </Text>
                  </View>
                  <Button
                    label="删除"
                    variant="danger-ghost"
                    compact
                    onPress={async () => {
                      try {
                        await removeAttachment(existing.id, att.id);
                      } catch (err) {
                        showToast(err instanceof Error ? err.message : String(err), 'danger');
                      }
                    }}
                  />
                </View>
              ))}
            </SurfaceCard>
          ) : null}
        </ContentFrame>
      </ScrollView>
    </KeyboardAvoidingView>
  );
}
