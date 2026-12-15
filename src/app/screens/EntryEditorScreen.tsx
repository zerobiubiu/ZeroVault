/**
 * 条目新建与编辑页（EntryEditorScreen）：
 * - 统一 ScreenHeader；Placeholder 仅放输入示例；零冗余说明。
 */
import React, { useMemo, useRef, useState } from 'react';
import { KeyboardAvoidingView, Platform, Pressable, ScrollView, Text, TextInput, View } from 'react-native';
import { encodeBase32, fromBase64, type TotpConfig } from '../../kdbx';
import { getNativeStorage } from '../../native';
import { DEFAULT_PASSWORD_OPTIONS, generatePassword } from '../../security';
import { useTheme } from '../../theme';
import {
  AlertBanner,
  Button,
  FormField,
  SectionHeader,
  SurfaceCard,
  SwitchRow,
} from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { StrengthMeter } from '../components/StrengthMeter';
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

function formatTotpConfigAsUri(cfg: TotpConfig, fallbackLabel: string): string {
  const label = encodeURIComponent(cfg.account || fallbackLabel || 'ZeroVault');
  const params: string[] = [`secret=${encodeBase32(cfg.secret)}`];
  if (cfg.issuer) params.push(`issuer=${encodeURIComponent(cfg.issuer)}`);
  if (cfg.algorithm !== 'SHA1') params.push(`algorithm=${cfg.algorithm}`);
  if (cfg.digits !== 6) params.push(`digits=${cfg.digits}`);
  if (cfg.period !== 30) params.push(`period=${cfg.period}`);
  return `otpauth://totp/${label}?${params.join('&')}`;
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
    return cfg ? formatTotpConfigAsUri(cfg, existing.username || existing.title) : '';
  }, [existing, readEntryField, readEntryTotp]);

  const [groupId, setGroupId] = useState(existing?.groupId ?? selectableGroups[0]?.id ?? '');
  const [title, setTitle] = useState(existing?.title ?? prefill?.title ?? '');
  const [username, setUsername] = useState(existing?.username ?? prefill?.username ?? '');
  const [password, setPassword] = useState(
    existing ? readEntryField(existing.id, 'Password') : (prefill?.password ?? ''),
  );
  const [url, setUrl] = useState(existing?.url ?? prefill?.url ?? '');
  const [totpUri, setTotpUri] = useState(initialTotp);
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
      // 若用户修改或清空了 TOTP，同步清理历史 KeePass/KeeTrayTOTP 兼容字段，统一规范到 otp
      const totpChanged = totpUri.trim() !== initialTotp.trim();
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
        totpUri: totpChanged || !existing ? totpUri.trim() : undefined,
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
            <FormField
              label="TOTP (otpauth:// 或 Base32)"
              value={totpUri}
              onChangeText={setTotpUri}
              placeholder="otpauth://totp/..."
              monospace
            />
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
