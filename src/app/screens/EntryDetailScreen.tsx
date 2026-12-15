/**
 * 条目详情页（EntryDetailScreen）：
 * - 统一 ScreenHeader 与规整分组卡片；密码 20 秒自动隐藏；零冗余说明文案。
 */
import React, { useEffect, useMemo, useState } from 'react';
import { Alert, Linking, Pressable, ScrollView, Text, View } from 'react-native';
import { useTheme } from '../../theme';
import {
  AlertBanner,
  Badge,
  Button,
  MONO_FONT,
  SectionHeader,
  SurfaceCard,
} from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { StrengthMeter } from '../components/StrengthMeter';
import { TotpCard } from '../components/TotpCard';
import { useVaultCoordinator } from '../state/VaultCoordinator';

const TOTP_INTERNAL_KEYS = new Set([
  'otp',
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
]);

export function EntryDetailScreen({
  entryId,
  onBack,
  onEdit,
}: {
  readonly entryId: string;
  readonly onBack: () => void;
  readonly onEdit: (entryId: string) => void;
}): React.JSX.Element {
  const { colors, spacing, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const {
    vaultRevision,
    vaultMeta,
    getEntryDetail,
    readEntryField,
    readEntryTotp,
    readHistoryEntry,
    restoreHistorySnapshot,
    exportAttachment,
    copySensitive,
    deleteEntry,
    restoreEntry,
    showToast,
  } = useVaultCoordinator();

  const [passwordRevealed, setPasswordRevealed] = useState(false);
  const [revealedCustomKeys, setRevealedCustomKeys] = useState<Record<string, boolean>>({});
  const [expandedHistoryIdx, setExpandedHistoryIdx] = useState<number | null>(null);
  const [historyBusy, setHistoryBusy] = useState(false);

  const detail = useMemo(() => {
    void vaultRevision;
    try {
      return getEntryDetail(entryId);
    } catch {
      return null;
    }
  }, [entryId, getEntryDetail, vaultRevision]);

  const totpConfig = useMemo(() => {
    void vaultRevision;
    return readEntryTotp(entryId);
  }, [entryId, readEntryTotp, vaultRevision]);

  useEffect(() => {
    if (!passwordRevealed) return;
    const timer = setTimeout(() => setPasswordRevealed(false), 20_000);
    return () => clearTimeout(timer);
  }, [passwordRevealed]);

  if (!detail) {
    return (
      <View style={{ flex: 1, backgroundColor: colors.background }}>
        <ScreenHeader
          title="条目详情"
          left={<Button label="返回" variant="ghost" compact onPress={onBack} />}
        />
        <View style={{ flex: 1, justifyContent: 'center', padding: spacing['6'] }}>
          <AlertBanner title="条目不存在" message="该条目已删除或被远端同步移除。" tone="warning" />
        </View>
      </View>
    );
  }

  const willPermanentDelete = detail.recycled || vaultMeta?.recycleBinEnabled === false;

  const handleCopyPassword = () => {
    const pwd = readEntryField(detail.id, 'Password');
    copySensitive(pwd, '密码');
  };

  const revealedPassword = detail.hasPassword && passwordRevealed ? readEntryField(detail.id, 'Password') : '';

  const handleOpenUrl = async () => {
    if (!detail.url) return;
    const normalized = detail.url.includes('://') ? detail.url : `https://${detail.url}`;
    try {
      await Linking.openURL(normalized);
    } catch {
      showToast('链接无效', 'warning');
    }
  };

  const handleDelete = () => {
    const permanent = willPermanentDelete;
    Alert.alert(
      permanent ? '永久删除' : '移入回收站',
      permanent
        ? `永久删除「${detail.title}」后无法恢复${!detail.recycled ? '（当前密码库已禁用回收站）' : ''}。`
        : `将「${detail.title}」移入回收站。`,
      [
        { text: '取消', style: 'cancel' },
        {
          text: permanent ? '永久删除' : '移入回收站',
          style: 'destructive',
          onPress: async () => {
            await deleteEntry(detail.id, permanent);
            onBack();
          },
        },
      ],
    );
  };

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title={detail.title}
        subtitle={detail.groupPath}
        left={<Button label="返回" variant="ghost" compact onPress={onBack} />}
        right={
          detail.recycled ? (
            <Button
              label="恢复"
              variant="secondary"
              compact
              onPress={async () => {
                await restoreEntry(detail.id);
                onBack();
              }}
            />
          ) : (
            <Button label="编辑" variant="primary" compact onPress={() => onEdit(detail.id)} />
          )
        }
      />

      <ScrollView
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'],
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
      >
        <ContentFrame style={{ gap: spacing['4'] }}>
          {detail.tags.length > 0 ? (
            <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6 }}>
              {detail.tags.map((tag) => (
                <Badge key={tag} label={`#${tag}`} tone="neutral" />
              ))}
            </View>
          ) : null}

          {detail.isExpired ? (
            <AlertBanner
              title="已过期"
              message={`到期日：${detail.expiryTime ? detail.expiryTime.slice(0, 10) : '未知'}`}
              tone="danger"
            />
          ) : null}

          {totpConfig ? (
            <TotpCard config={totpConfig} onCopy={(code) => copySensitive(code, 'TOTP')} />
          ) : null}

          <SurfaceCard>
            <SectionHeader title="凭据" />

            <View style={{ paddingVertical: 10, borderBottomWidth: 1, borderBottomColor: colors.border }}>
              <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>用户名</Text>
              <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginTop: 4 }}>
                <Text style={{ color: colors.text, fontSize: fontSize.base, flex: 1 }}>
                  {detail.username || '—'}
                </Text>
                {detail.username ? (
                  <Button
                    label="复制"
                    variant="ghost"
                    compact
                    onPress={() => copySensitive(detail.username, '用户名')}
                  />
                ) : null}
              </View>
            </View>

            <View style={{ paddingTop: 12 }}>
              <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' }}>
                <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>密码</Text>
                {detail.hasPassword ? (
                  <View style={{ flexDirection: 'row', gap: 14 }}>
                    <Pressable onPress={() => setPasswordRevealed((v) => !v)} hitSlop={8}>
                      <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                        {passwordRevealed ? '隐藏' : '显示'}
                      </Text>
                    </Pressable>
                    <Pressable onPress={handleCopyPassword} hitSlop={8}>
                      <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                        复制
                      </Text>
                    </Pressable>
                  </View>
                ) : null}
              </View>

              <Text
                selectable={passwordRevealed}
                style={{
                  color: colors.text,
                  fontSize: fontSize.base,
                  fontFamily: MONO_FONT,
                  marginTop: 6,
                  letterSpacing: passwordRevealed ? 0.5 : 2,
                }}
              >
                {!detail.hasPassword ? '—' : passwordRevealed ? revealedPassword : '••••••••••••••••'}
              </Text>

              {detail.hasPassword && passwordRevealed ? (
                <View style={{ marginTop: 10 }}>
                  <StrengthMeter password={revealedPassword} />
                </View>
              ) : null}
            </View>
          </SurfaceCard>

          {detail.url ? (
            <SurfaceCard>
              <SectionHeader title="网址" />
              <Text style={{ color: colors.text, fontSize: fontSize.sm, marginBottom: 10 }}>{detail.url}</Text>
              <View style={{ flexDirection: 'row', gap: 10 }}>
                <Button label="打开" variant="secondary" compact onPress={handleOpenUrl} />
                <Button label="复制" variant="ghost" compact onPress={() => copySensitive(detail.url, '网址')} />
              </View>
            </SurfaceCard>
          ) : null}

          {detail.customFields.filter((f) => !TOTP_INTERNAL_KEYS.has(f.key)).length > 0 ? (
            <SurfaceCard>
              <SectionHeader title="自定义字段" />
              {detail.customFields
                .filter((f) => !TOTP_INTERNAL_KEYS.has(f.key))
                .map((field) => {
                  const isShown = !field.protected || revealedCustomKeys[field.key];
                  const fieldVal =
                    field.protected && isShown
                      ? readEntryField(detail.id, field.key)
                      : !field.protected
                        ? (field.value ?? '')
                        : '';
                  return (
                    <View
                      key={field.key}
                      style={{
                        paddingVertical: 10,
                        borderBottomWidth: 1,
                        borderBottomColor: colors.border,
                      }}
                    >
                      <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' }}>
                        <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                          {field.key}
                          {field.protected ? ' · 加密' : ''}
                        </Text>
                        <View style={{ flexDirection: 'row', gap: 14 }}>
                          {field.protected ? (
                            <Pressable
                              onPress={() =>
                                setRevealedCustomKeys((prev) => ({ ...prev, [field.key]: !prev[field.key] }))
                              }
                              hitSlop={8}
                            >
                              <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                                {isShown ? '隐藏' : '显示'}
                              </Text>
                            </Pressable>
                          ) : null}
                          <Pressable
                            onPress={() => {
                              const val = field.protected ? readEntryField(detail.id, field.key) : (field.value ?? '');
                              copySensitive(val, field.key);
                            }}
                            hitSlop={8}
                          >
                            <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                              复制
                            </Text>
                          </Pressable>
                        </View>
                      </View>
                      <Text
                        style={{
                          color: colors.text,
                          fontSize: fontSize.sm,
                          fontFamily: field.protected ? MONO_FONT : undefined,
                          marginTop: 4,
                        }}
                      >
                        {isShown ? fieldVal : '••••••••••••'}
                      </Text>
                    </View>
                  );
                })}
            </SurfaceCard>
          ) : null}

          {detail.notes ? (
            <SurfaceCard>
              <SectionHeader title="备注" />
              <Text style={{ color: colors.text, fontSize: fontSize.sm, lineHeight: 22 }}>{detail.notes}</Text>
            </SurfaceCard>
          ) : null}

          {detail.attachments.length > 0 ? (
            <SurfaceCard>
              <SectionHeader title={`附件 (${detail.attachments.length})`} />
              {detail.attachments.map((att) => (
                <View
                  key={att.id}
                  style={{
                    flexDirection: 'row',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    paddingVertical: 8,
                    borderBottomWidth: 1,
                    borderBottomColor: colors.border,
                    gap: 8,
                  }}
                >
                  <View style={{ flex: 1, minWidth: 0 }}>
                    <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm }}>
                      {att.name}
                    </Text>
                    <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2 }}>
                      {(att.size / 1024).toFixed(1)} KB
                    </Text>
                  </View>
                  <Button
                    label="导出"
                    variant="ghost"
                    compact
                    onPress={async () => {
                      try {
                        await exportAttachment(detail.id, att.id, att.name);
                      } catch (err) {
                        const msg = err instanceof Error ? err.message : String(err);
                        if (!msg.includes('取消')) showToast(msg, 'danger');
                      }
                    }}
                  />
                </View>
              ))}
            </SurfaceCard>
          ) : null}

          {detail.history.length > 0 ? (
            <SurfaceCard>
              <SectionHeader title={`历史版本 (${detail.history.length})`} />
              {detail.history.map((snap) => {
                const isExpanded = expandedHistoryIdx === snap.index;
                const snapDetail = isExpanded
                  ? (() => {
                      try {
                        return readHistoryEntry(detail.id, snap.index);
                      } catch {
                        return null;
                      }
                    })()
                  : null;
                return (
                  <View
                    key={snap.index}
                    style={{
                      paddingVertical: 10,
                      borderBottomWidth: 1,
                      borderBottomColor: colors.border,
                    }}
                  >
                    <Pressable
                      onPress={() => setExpandedHistoryIdx(isExpanded ? null : snap.index)}
                      style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' }}
                    >
                      <View style={{ flex: 1, minWidth: 0 }}>
                        <Text numberOfLines={1} style={{ color: colors.textSecondary, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                          #{snap.index + 1} · {snap.title || '—'}
                        </Text>
                        <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2 }}>
                          {snap.modifiedAt ? snap.modifiedAt.slice(0, 19).replace('T', ' ') : '—'}
                        </Text>
                      </View>
                      <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                        {isExpanded ? '收起' : '查看'}
                      </Text>
                    </Pressable>

                    {isExpanded && snapDetail ? (
                      <View style={{ marginTop: 10, gap: 6, backgroundColor: colors.surfaceSunken, borderRadius: 8, padding: 12 }}>
                        <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs }}>
                          用户名：{snapDetail.username || '—'}
                        </Text>
                        <Text style={{ color: colors.text, fontSize: fontSize.xs, fontFamily: MONO_FONT }}>
                          密码：{snapDetail.password || '—'}
                        </Text>
                        {snapDetail.url ? (
                          <Text numberOfLines={1} style={{ color: colors.textSecondary, fontSize: fontSize.xs }}>
                            网址：{snapDetail.url}
                          </Text>
                        ) : null}
                        <View style={{ flexDirection: 'row', gap: 8, marginTop: 6 }}>
                          {snapDetail.password ? (
                            <Button
                              label="复制密码"
                              variant="ghost"
                              compact
                              onPress={() => copySensitive(snapDetail.password, '历史密码')}
                            />
                          ) : null}
                          <Button
                            label="恢复此版本"
                            variant="secondary"
                            compact
                            loading={historyBusy}
                            onPress={() => {
                              Alert.alert(
                                '恢复历史版本',
                                `将当前版本归档进历史，并恢复至 #${snap.index + 1}？`,
                                [
                                  { text: '取消', style: 'cancel' },
                                  {
                                    text: '恢复',
                                    onPress: async () => {
                                      setHistoryBusy(true);
                                      try {
                                        await restoreHistorySnapshot(detail.id, snap.index);
                                        setExpandedHistoryIdx(null);
                                      } catch (err) {
                                        showToast(err instanceof Error ? err.message : String(err), 'danger');
                                      } finally {
                                        setHistoryBusy(false);
                                      }
                                    },
                                  },
                                ],
                              );
                            }}
                          />
                        </View>
                      </View>
                    ) : null}
                  </View>
                );
              })}
            </SurfaceCard>
          ) : null}

          <View style={{ alignItems: 'center', gap: 6, paddingTop: spacing['2'] }}>
            <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
              更新于 {detail.modifiedAt ? detail.modifiedAt.slice(0, 19).replace('T', ' ') : '—'}
            </Text>
            <Button
              label={willPermanentDelete ? '永久删除' : '移入回收站'}
              variant="danger-ghost"
              onPress={handleDelete}
            />
          </View>
        </ContentFrame>
      </ScrollView>
    </View>
  );
}
