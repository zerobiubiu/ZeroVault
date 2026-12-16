/**
 * 条目详情页（EntryDetailScreen）：
 * - 统一凭据行：轻点整行文本区即复制字段，右侧动作图标统一 48×48dp 热区；
 * - 密码 20 秒明文倒计时可视化（可点击延长或立即隐藏）、分色等宽、全屏大字模式入口；
 * - 历史密码默认掩码、变化字段圆点提示；移入回收站直接执行并给出 5 秒 Undo Snackbar。
 */
import React, { useEffect, useMemo, useState } from 'react';
import { Image, Linking, Pressable, ScrollView, Text, View } from 'react-native';
import { decodeUtf8, toBase64, wipeBytes } from '../../kdbx';
import { useTheme } from '../../theme';
import { BottomSheet } from '../components/BottomSheet';
import { ConfirmSheet } from '../components/ConfirmSheet';
import { EntryAvatar } from '../components/EntryAvatar';
import { Icon, type IconName } from '../components/Icon';
import { PasswordText } from '../components/PasswordText';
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

const TOTP_INTERNAL_KEYS: Record<string, true> = {
  otp: true,
  TOTP: true,
  'TimeOtp-Secret-Base32': true,
  'TimeOtp-Secret-Hex': true,
  'TimeOtp-Secret-Base64': true,
  'TimeOtp-Secret-UTF8': true,
  'TimeOtp-Length': true,
  'TimeOtp-Period': true,
  'TimeOtp-Algorithm': true,
  'TOTP Seed': true,
  'TOTP Settings': true,
};

function formatTimestamp(iso: string | null): string {
  return iso ? iso.slice(0, 19).replace('T', ' ') : '—';
}

function getPreviewKind(fileName: string, size: number): { kind: 'image'; mime: string } | { kind: 'text' } | null {
  const lower = fileName.toLowerCase();
  if (size <= 8 * 1024 * 1024) {
    if (lower.endsWith('.png')) return { kind: 'image', mime: 'image/png' };
    if (lower.endsWith('.jpg') || lower.endsWith('.jpeg')) return { kind: 'image', mime: 'image/jpeg' };
    if (lower.endsWith('.webp')) return { kind: 'image', mime: 'image/webp' };
    if (lower.endsWith('.gif')) return { kind: 'image', mime: 'image/gif' };
    if (lower.endsWith('.bmp')) return { kind: 'image', mime: 'image/bmp' };
  }
  if (size <= 512 * 1024 && /\.(txt|md|json|xml|csv|log|ini|conf|pem|pub|key|yml|yaml|env|totp)$/i.test(lower)) {
    return { kind: 'text' };
  }
  return null;
}

function ActionIconButton({
  icon,
  label,
  onPress,
  active = false,
  disabled = false,
}: {
  readonly icon: IconName;
  readonly label: string;
  readonly onPress: () => void;
  readonly active?: boolean;
  readonly disabled?: boolean;
}): React.JSX.Element {
  const { colors, radius } = useTheme();
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled, selected: active }}
      disabled={disabled}
      onPress={onPress}
      android_ripple={{ color: colors.ripple }}
      style={{
        width: 48,
        height: 48,
        borderRadius: radius.md,
        alignItems: 'center',
        justifyContent: 'center',
        backgroundColor: active ? colors.actionSubtle : 'transparent',
        opacity: disabled ? 0.4 : 1,
      }}
    >
      <Icon name={icon} size={20} color={active ? colors.actionSubtleText : colors.action} />
    </Pressable>
  );
}

export function EntryDetailScreen({
  entryId,
  onBack,
  onEdit,
  onOpenLargeType,
  embedded = false,
}: {
  readonly entryId: string;
  readonly onBack: () => void;
  readonly onEdit: (entryId: string) => void;
  readonly onOpenLargeType?: (entryId: string) => void;
  /** 大屏 Master-Detail 右侧嵌入时隐藏返回按钮 */
  readonly embedded?: boolean;
}): React.JSX.Element {
  const { colors, spacing, fontSize, fontWeight, radius } = useTheme();
  const insets = useSafeInsets();
  const {
    vaultRevision,
    vaultMeta,
    securityPrefs,
    getEntryDetail,
    readEntryField,
    readEntryTotp,
    readEntryAttachmentBytes,
    readHistoryEntry,
    restoreHistorySnapshot,
    deleteHistorySnapshot,
    clearEntryHistory,
    toggleFavoriteEntry,
    exportAttachment,
    copySensitive,
    deleteEntry,
    restoreEntry,
    showToast,
  } = useVaultCoordinator();

  const [revealedUntil, setRevealedUntil] = useState<number | null>(null);
  const [nowMs, setNowMs] = useState(() => Date.now());
  const [revealedCustomUntil, setRevealedCustomUntil] = useState<Record<string, number>>({});
  const [expandedHistoryIdx, setExpandedHistoryIdx] = useState<number | null>(null);
  const [revealedHistoryPasswordIdx, setRevealedHistoryPasswordIdx] = useState<number | null>(null);
  const [historyBusy, setHistoryBusy] = useState(false);
  const [headerCompact, setHeaderCompact] = useState(false);
  const [deleteConfirmOpen, setDeleteConfirmOpen] = useState(false);
  const [deleteBusy, setDeleteBusy] = useState(false);
  const [restoreHistoryIndex, setRestoreHistoryIndex] = useState<number | null>(null);
  const [deleteHistoryIndex, setDeleteHistoryIndex] = useState<number | null>(null);
  const [clearHistoryConfirmOpen, setClearHistoryConfirmOpen] = useState(false);
  const [previewAtt, setPreviewAtt] = useState<{
    readonly name: string;
    readonly kind: 'image' | 'text';
    readonly content: string;
  } | null>(null);

  const isReadOnly = Boolean(securityPrefs.readOnlyMode);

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

  const hasRevealedCustom = Object.keys(revealedCustomUntil).length > 0;

  // 20 秒明文倒计时（同时覆盖主密码与已展开的加密自定义字段）
  useEffect(() => {
    if (revealedUntil === null && !hasRevealedCustom) return;
    const timer = setInterval(() => {
      const current = Date.now();
      setNowMs(current);
      if (revealedUntil !== null && current >= revealedUntil) {
        setRevealedUntil(null);
      }
      if (hasRevealedCustom) {
        setRevealedCustomUntil((prev) => {
          let changed = false;
          const next: Record<string, number> = {};
          for (const [k, exp] of Object.entries(prev)) {
            if (exp > current) {
              next[k] = exp;
            } else {
              changed = true;
            }
          }
          return changed ? next : prev;
        });
      }
    }, 250);
    return () => clearInterval(timer);
  }, [hasRevealedCustom, revealedUntil]);

  if (!detail) {
    return (
      <View style={{ flex: 1, backgroundColor: colors.background }}>
        <ScreenHeader
          title="条目详情"
          left={<Button label="返回" variant="ghost" compact leftIcon="arrow-left" onPress={onBack} />}
        />
        <View style={{ flex: 1, justifyContent: 'center', padding: spacing['6'] }}>
          <AlertBanner title="条目不存在" message="该条目已删除或被远端同步移除。" tone="warning" />
        </View>
      </View>
    );
  }

  const passwordRevealed = revealedUntil !== null && revealedUntil > nowMs;
  const remainingMs = passwordRevealed ? Math.max(0, revealedUntil! - nowMs) : 0;
  const remainingSeconds = passwordRevealed ? Math.max(0, Math.ceil(remainingMs / 1000)) : 0;
  const revealRatio = passwordRevealed ? Math.max(0, Math.min(1, remainingMs / 20_000)) : 0;
  const willPermanentDelete = detail.recycled || vaultMeta?.recycleBinEnabled === false;
  const revealedPassword = detail.hasPassword && passwordRevealed ? readEntryField(detail.id, 'Password') : '';

  const handleCopyPassword = () => {
    const pwd = readEntryField(detail.id, 'Password');
    copySensitive(pwd, '密码');
  };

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
    if (!willPermanentDelete) {
      deleteEntry(detail.id, false)
        .then(() => onBack())
        .catch((err) => showToast(err instanceof Error ? err.message : String(err), 'danger'));
      return;
    }
    setDeleteConfirmOpen(true);
  };

  const customFields = detail.customFields.filter((f) => !TOTP_INTERNAL_KEYS[f.key]);
  const isFavorite = detail.tags.some((tag) => tag.toLowerCase() === 'favorite');
  // 严格遵守最小化明文约束：仅在用户实际展开某条历史版本时才按需读取当前密码做对比
  const currentPasswordForDiff =
    expandedHistoryIdx !== null && detail.hasPassword ? readEntryField(detail.id, 'Password') : '';

  const handlePreviewAttachment = (attId: string, attName: string, attSize: number) => {
    const spec = getPreviewKind(attName, attSize);
    if (!spec) {
      showToast('该附件格式暂不支持应用内预览，请导出查看', 'info');
      return;
    }
    try {
      const bytes = readEntryAttachmentBytes(detail.id, attId);
      try {
        if (spec.kind === 'image') {
          setPreviewAtt({ name: attName, kind: 'image', content: `data:${spec.mime};base64,${toBase64(bytes)}` });
        } else {
          setPreviewAtt({ name: attName, kind: 'text', content: decodeUtf8(bytes) });
        }
      } finally {
        wipeBytes(bytes);
      }
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    }
  };

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title={headerCompact ? detail.title : '条目详情'}
        subtitle={headerCompact ? detail.groupPath : undefined}
        left={
          embedded ? undefined : (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="返回"
              onPress={onBack}
              android_ripple={{ color: colors.ripple, borderless: true }}
              style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
            >
              <Icon name="arrow-left" size={22} color={colors.text} />
            </Pressable>
          )
        }
        right={
          isReadOnly ? (
            <Badge label="只读" tone="neutral" />
          ) : detail.recycled ? (
            <Button
              label="恢复"
              variant="secondary"
              compact
              leftIcon="restore"
              onPress={async () => {
                await restoreEntry(detail.id);
                onBack();
              }}
            />
          ) : (
            <View style={{ flexDirection: 'row', alignItems: 'center', gap: 2 }}>
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={isFavorite ? '取消收藏' : '加入收藏'}
                onPress={() => {
                  toggleFavoriteEntry(detail.id).catch((err) => {
                    showToast(err instanceof Error ? err.message : String(err), 'danger');
                  });
                }}
                android_ripple={{ color: colors.ripple, borderless: true }}
                style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
              >
                <Icon name="star" size={20} color={isFavorite ? colors.warning : colors.textMuted} />
              </Pressable>
              <Button
                label="编辑"
                variant="ghost"
                compact
                leftIcon="edit"
                accessibilityLabel="编辑条目"
                onPress={() => onEdit(detail.id)}
              />
            </View>
          )
        }
      />

      <ScrollView
        scrollEventThrottle={16}
        onScroll={(e) => {
          const nextCompact = e.nativeEvent.contentOffset.y > 56;
          if (nextCompact !== headerCompact) setHeaderCompact(nextCompact);
        }}
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'],
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
      >
        <ContentFrame style={{ gap: spacing['4'] }}>
          {/* 身份区：大头像 + 标题 + 分组路径 + 标签 */}
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['3'] }}>
            <EntryAvatar
              title={detail.title}
              url={detail.url}
              iconId={detail.iconId}
              size={56}
              expired={detail.isExpired}
            />
            <View style={{ flex: 1, minWidth: 0 }}>
              <Text
                numberOfLines={2}
                style={{ color: colors.text, fontSize: fontSize.xl, fontWeight: fontWeight.semibold }}
              >
                {detail.title}
              </Text>
              <Text numberOfLines={1} style={{ color: colors.textSecondary, fontSize: fontSize.sm, marginTop: 2 }}>
                {detail.groupPath || '根目录'}
                {detail.tags.length > 0 ? ` · ${detail.tags.map((t) => `#${t}`).join(' ')}` : ''}
              </Text>
            </View>
          </View>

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

          <SurfaceCard style={{ paddingVertical: spacing['2'] }}>
            {/* 用户名行 */}
            <View
              style={{
                flexDirection: 'row',
                alignItems: 'center',
                borderBottomWidth: 1,
                borderBottomColor: colors.borderSubtle,
                minHeight: 64,
              }}
            >
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={`复制用户名 ${detail.username || ''}`}
                disabled={!detail.username}
                onPress={() => copySensitive(detail.username, '用户名')}
                android_ripple={{ color: colors.ripple }}
                style={{ flex: 1, minWidth: 0, paddingVertical: spacing['3'], paddingLeft: spacing['2'], gap: 2 }}
              >
                <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>用户名</Text>
                <Text style={{ color: colors.text, fontSize: fontSize.base }} numberOfLines={2}>
                  {detail.username || '—'}
                </Text>
              </Pressable>
              {detail.username ? (
                <ActionIconButton
                  icon="copy"
                  label="复制用户名"
                  onPress={() => copySensitive(detail.username, '用户名')}
                />
              ) : null}
            </View>

            {/* 密码行：内容独占整行避免被操作按钮挤窄，操作栏收拢至下方 */}
            <View style={{ borderBottomWidth: 1, borderBottomColor: colors.borderSubtle, paddingVertical: spacing['2'] }}>
              <View style={{ flexDirection: 'row', alignItems: 'center', paddingHorizontal: spacing['2'], minHeight: 36 }}>
                <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, flex: 1 }}>密码</Text>
                {detail.hasPassword && passwordRevealed ? (
                  <Pressable
                    accessibilityRole="button"
                    accessibilityLabel={`${remainingSeconds} 秒后自动隐藏，点按延长显示时间`}
                    onPress={() => {
                      setNowMs(Date.now());
                      setRevealedUntil(Date.now() + 20_000);
                    }}
                    hitSlop={{ top: 6, bottom: 6, left: 6, right: 6 }}
                    style={{ minHeight: 36, justifyContent: 'center' }}
                  >
                    <Text
                      style={{
                        color: colors.warning,
                        fontSize: fontSize.xs,
                        fontWeight: fontWeight.semibold,
                        fontVariant: ['tabular-nums'],
                      }}
                    >
                      {remainingSeconds}s 后隐藏 · 点按延长
                    </Text>
                  </Pressable>
                ) : null}
              </View>

              <View style={{ paddingHorizontal: spacing['2'] }}>
                {detail.hasPassword && passwordRevealed ? (
                  <View
                    accessible
                    accessibilityLabel="密码明文显示"
                    accessibilityHint="20 秒后自动隐藏"
                    style={{
                      backgroundColor: colors.surfaceSunken,
                      borderRadius: radius.md,
                      padding: spacing['3'],
                    }}
                  >
                    <PasswordText
                      value={revealedPassword}
                      size={fontSize.base}
                      selectable
                      containerStyle={{ flexDirection: 'row', flexWrap: 'wrap' }}
                    />
                    <View
                      style={{
                        height: 3,
                        borderRadius: radius.full,
                        backgroundColor: colors.borderSubtle,
                        overflow: 'hidden',
                        marginTop: spacing['2'],
                      }}
                    >
                      <View
                        style={{
                          height: '100%',
                          width: `${Math.round(revealRatio * 100)}%`,
                          backgroundColor: remainingSeconds <= 5 ? colors.danger : colors.warning,
                        }}
                      />
                    </View>
                  </View>
                ) : (
                  <Pressable
                    accessibilityRole="button"
                    accessibilityLabel={detail.hasPassword ? '密码，已隐藏，点按复制密码' : '未设置密码'}
                    disabled={!detail.hasPassword}
                    onPress={handleCopyPassword}
                    android_ripple={{ color: colors.ripple }}
                    style={{ minHeight: 48, justifyContent: 'center' }}
                  >
                    <Text
                      numberOfLines={1}
                      style={{
                        color: detail.hasPassword ? colors.text : colors.textMuted,
                        fontSize: fontSize.base,
                        fontFamily: MONO_FONT,
                        letterSpacing: 2,
                      }}
                    >
                      {detail.hasPassword ? '••••••••••••••••' : '—'}
                    </Text>
                  </Pressable>
                )}
              </View>

              {detail.hasPassword ? (
                <View
                  style={{
                    flexDirection: 'row',
                    alignItems: 'center',
                    justifyContent: 'flex-end',
                    gap: spacing['1'],
                    paddingHorizontal: spacing['1'],
                    marginTop: spacing['1'],
                  }}
                >
                  {onOpenLargeType ? (
                    <ActionIconButton
                      icon="maximize"
                      label="全屏大字查看密码"
                      onPress={() => onOpenLargeType(detail.id)}
                    />
                  ) : null}
                  <ActionIconButton
                    icon={passwordRevealed ? 'eye-off' : 'eye'}
                    label={passwordRevealed ? '隐藏密码' : '显示密码'}
                    active={passwordRevealed}
                    onPress={() => {
                      if (passwordRevealed) {
                        setRevealedUntil(null);
                      } else {
                        setNowMs(Date.now());
                        setRevealedUntil(Date.now() + 20_000);
                      }
                    }}
                  />
                  <ActionIconButton icon="copy" label="复制密码" onPress={handleCopyPassword} />
                </View>
              ) : null}

              {detail.hasPassword && passwordRevealed ? (
                <View style={{ paddingHorizontal: spacing['2'], marginTop: spacing['1'] }}>
                  <StrengthMeter password={revealedPassword} />
                </View>
              ) : null}
            </View>

            {/* 网址行 */}
            {detail.url ? (
              <View style={{ flexDirection: 'row', alignItems: 'center', minHeight: 64 }}>
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel={`复制网址 ${detail.url}`}
                  onPress={() => copySensitive(detail.url, '网址')}
                  android_ripple={{ color: colors.ripple }}
                  style={{ flex: 1, minWidth: 0, paddingVertical: spacing['3'], paddingLeft: spacing['2'], gap: 2 }}
                >
                  <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>网址</Text>
                  <Text style={{ color: colors.text, fontSize: fontSize.sm }} numberOfLines={2}>
                    {detail.url}
                  </Text>
                </Pressable>
                <ActionIconButton icon="external-link" label="在浏览器打开网址" onPress={handleOpenUrl} />
                <ActionIconButton
                  icon="copy"
                  label="复制网址"
                  onPress={() => copySensitive(detail.url, '网址')}
                />
              </View>
            ) : null}
          </SurfaceCard>

          {customFields.length > 0 ? (
            <SurfaceCard style={{ paddingVertical: spacing['2'] }}>
              <View style={{ paddingHorizontal: spacing['2'], paddingTop: spacing['2'] }}>
                <SectionHeader title="自定义字段" />
              </View>
              {customFields.map((field, idx) => {
                const customExp = revealedCustomUntil[field.key] ?? 0;
                const isShown = !field.protected || customExp > nowMs;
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
                      flexDirection: 'row',
                      alignItems: 'center',
                      paddingLeft: spacing['2'],
                      borderTopWidth: idx === 0 ? 0 : 1,
                      borderTopColor: colors.borderSubtle,
                      minHeight: 60,
                    }}
                  >
                    <Pressable
                      accessibilityRole="button"
                      accessibilityLabel={`复制 ${field.key}${field.protected ? '，已加密' : ''}`}
                      onPress={() => {
                        const val = field.protected ? readEntryField(detail.id, field.key) : (field.value ?? '');
                        copySensitive(val, field.key);
                      }}
                      android_ripple={{ color: colors.ripple }}
                      style={{ flex: 1, minWidth: 0, paddingVertical: spacing['2'], gap: 2 }}
                    >
                      <View style={{ flexDirection: 'row', alignItems: 'center', gap: 4 }}>
                        {field.protected ? <Icon name="lock" size={12} color={colors.textMuted} /> : null}
                        <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>{field.key}</Text>
                      </View>
                      {isShown ? (
                        field.protected ? (
                          <PasswordText value={fieldVal} size={fontSize.sm} />
                        ) : (
                          <Text numberOfLines={2} style={{ color: colors.text, fontSize: fontSize.sm }}>
                            {fieldVal || '—'}
                          </Text>
                        )
                      ) : (
                        <Text
                          style={{
                            color: colors.text,
                            fontSize: fontSize.sm,
                            fontFamily: MONO_FONT,
                            letterSpacing: 2,
                          }}
                        >
                          ••••••••••••
                        </Text>
                      )}
                    </Pressable>
                    {field.protected ? (
                      <ActionIconButton
                        icon={isShown ? 'eye-off' : 'eye'}
                        label={isShown ? `隐藏 ${field.key}` : `显示 ${field.key}`}
                        active={isShown}
                        onPress={() => {
                          setNowMs(Date.now());
                          setRevealedCustomUntil((prev) => {
                            const next = { ...prev };
                            if (isShown) {
                              delete next[field.key];
                            } else {
                              next[field.key] = Date.now() + 20_000;
                            }
                            return next;
                          });
                        }}
                      />
                    ) : null}
                    <ActionIconButton
                      icon="copy"
                      label={`复制 ${field.key}`}
                      onPress={() => {
                        const val = field.protected ? readEntryField(detail.id, field.key) : (field.value ?? '');
                        copySensitive(val, field.key);
                      }}
                    />
                  </View>
                );
              })}
            </SurfaceCard>
          ) : null}

          {detail.notes ? (
            <SurfaceCard>
              <SectionHeader
                title="备注"
                actionLabel="复制"
                onAction={() => copySensitive(detail.notes, '备注')}
              />
              <Text selectable style={{ color: colors.text, fontSize: fontSize.sm, lineHeight: 22 }}>
                {detail.notes}
              </Text>
            </SurfaceCard>
          ) : null}

          {detail.attachments.length > 0 ? (
            <SurfaceCard style={{ paddingVertical: spacing['3'] }}>
              <SectionHeader title={`附件 (${detail.attachments.length})`} />
              {detail.attachments.map((att) => (
                <View
                  key={att.id}
                  style={{
                    flexDirection: 'row',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    paddingVertical: spacing['2'],
                    borderTopWidth: 1,
                    borderTopColor: colors.borderSubtle,
                    gap: spacing['2'],
                  }}
                >
                  <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'], flex: 1, minWidth: 0 }}>
                    <Icon name="paperclip" size={18} color={colors.textSecondary} />
                    <View style={{ flex: 1, minWidth: 0 }}>
                      <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm }}>
                        {att.name}
                      </Text>
                      <Text
                        style={{
                          color: colors.textMuted,
                          fontSize: fontSize.xs,
                          marginTop: 2,
                          fontVariant: ['tabular-nums'],
                        }}
                      >
                        {(att.size / 1024).toFixed(1)} KB
                      </Text>
                    </View>
                  </View>
                  <View style={{ flexDirection: 'row', alignItems: 'center', gap: 2 }}>
                    {getPreviewKind(att.name, att.size) ? (
                      <Button
                        label="预览"
                        variant="ghost"
                        compact
                        leftIcon="eye"
                        onPress={() => handlePreviewAttachment(att.id, att.name, att.size)}
                      />
                    ) : null}
                    <Button
                      label="导出"
                      variant="ghost"
                      compact
                      leftIcon="download"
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
                </View>
              ))}
            </SurfaceCard>
          ) : null}

          {detail.history.length > 0 ? (
            <SurfaceCard style={{ paddingVertical: spacing['3'] }}>
              <SectionHeader
                title={`历史版本 (${detail.history.length})`}
                actionLabel={!isReadOnly ? '清空历史' : undefined}
                onAction={!isReadOnly ? () => setClearHistoryConfirmOpen(true) : undefined}
              />
              {detail.history.map((snap, idx) => {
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
                const pwdRevealed = revealedHistoryPasswordIdx === snap.index;
                const usernameChanged = snapDetail ? snapDetail.username !== detail.username : false;
                const passwordChanged = snapDetail ? snapDetail.password !== currentPasswordForDiff : false;
                const urlChanged = snapDetail ? snapDetail.url !== detail.url : false;

                return (
                  <View
                    key={snap.index}
                    style={{
                      borderTopWidth: idx === 0 ? 0 : 1,
                      borderTopColor: colors.borderSubtle,
                    }}
                  >
                    <Pressable
                      accessibilityRole="button"
                      accessibilityLabel={`历史版本 ${snap.index + 1}，${snap.title || '未命名'}，${formatTimestamp(snap.modifiedAt)}`}
                      accessibilityState={{ expanded: isExpanded }}
                      onPress={() => {
                        setExpandedHistoryIdx(isExpanded ? null : snap.index);
                        setRevealedHistoryPasswordIdx(null);
                      }}
                      android_ripple={{ color: colors.ripple }}
                      style={{
                        flexDirection: 'row',
                        justifyContent: 'space-between',
                        alignItems: 'center',
                        minHeight: 56,
                        paddingVertical: spacing['2'],
                        gap: spacing['2'],
                      }}
                    >
                      <View style={{ flex: 1, minWidth: 0 }}>
                        <Text
                          numberOfLines={1}
                          style={{ color: colors.textSecondary, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}
                        >
                          #{snap.index + 1} · {snap.title || '—'}
                        </Text>
                        <Text
                          style={{
                            color: colors.textMuted,
                            fontSize: fontSize.xs,
                            marginTop: 2,
                            fontVariant: ['tabular-nums'],
                          }}
                        >
                          {formatTimestamp(snap.modifiedAt)}
                        </Text>
                      </View>
                      <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                        {isExpanded ? '收起' : '查看'}
                      </Text>
                    </Pressable>

                    {isExpanded && snapDetail ? (
                      <View
                        style={{
                          marginBottom: spacing['3'],
                          gap: spacing['2'],
                          backgroundColor: colors.surfaceSunken,
                          borderRadius: radius.md,
                          padding: spacing['3'],
                        }}
                      >
                        <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                          {usernameChanged ? (
                            <View style={{ width: 6, height: 6, borderRadius: 3, backgroundColor: colors.warning }} />
                          ) : null}
                          <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs }}>
                            用户名：{snapDetail.username || '—'}
                            {usernameChanged ? '（已变更）' : ''}
                          </Text>
                        </View>

                        <View style={{ gap: spacing['1'] }}>
                          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                            {passwordChanged ? (
                              <View style={{ width: 6, height: 6, borderRadius: 3, backgroundColor: colors.warning }} />
                            ) : null}
                            <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs }}>
                              历史密码{passwordChanged ? '（已变更）' : ''}
                            </Text>
                          </View>
                          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['1'] }}>
                            {pwdRevealed ? (
                              <View style={{ flex: 1 }}>
                                <PasswordText value={snapDetail.password || '—'} size={fontSize.sm} />
                              </View>
                            ) : (
                              <Text
                                style={{
                                  flex: 1,
                                  color: colors.text,
                                  fontSize: fontSize.sm,
                                  fontFamily: MONO_FONT,
                                  letterSpacing: 2,
                                }}
                              >
                                {snapDetail.password ? '••••••••••••' : '—'}
                              </Text>
                            )}
                            {snapDetail.password ? (
                              <>
                                <ActionIconButton
                                  icon={pwdRevealed ? 'eye-off' : 'eye'}
                                  label={pwdRevealed ? '隐藏历史密码' : '显示历史密码'}
                                  active={pwdRevealed}
                                  onPress={() => setRevealedHistoryPasswordIdx(pwdRevealed ? null : snap.index)}
                                />
                                <ActionIconButton
                                  icon="copy"
                                  label="复制历史密码"
                                  onPress={() => copySensitive(snapDetail.password, '历史密码')}
                                />
                              </>
                            ) : null}
                          </View>
                        </View>

                        {snapDetail.url ? (
                          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                            {urlChanged ? (
                              <View style={{ width: 6, height: 6, borderRadius: 3, backgroundColor: colors.warning }} />
                            ) : null}
                            <Text
                              numberOfLines={1}
                              style={{ color: colors.textSecondary, fontSize: fontSize.xs, flex: 1 }}
                            >
                              网址：{snapDetail.url}
                              {urlChanged ? '（已变更）' : ''}
                            </Text>
                          </View>
                        ) : null}

                        {snapDetail.customFields && snapDetail.customFields.length > 0 ? (
                          <View style={{ gap: 4, paddingTop: spacing['1'] }}>
                            <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>历史自定义字段</Text>
                            {snapDetail.customFields
                              .filter((cf) => !TOTP_INTERNAL_KEYS[cf.key])
                              .map((cf) => (
                                <View
                                  key={cf.key}
                                  style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: spacing['2'] }}
                                >
                                  <Text numberOfLines={1} style={{ color: colors.textSecondary, fontSize: fontSize.xs, flex: 1 }}>
                                    {cf.key}：{cf.protected ? '••••••••' : cf.value || '—'}
                                  </Text>
                                  <Button
                                    label="复制"
                                    variant="ghost"
                                    compact
                                    onPress={() => copySensitive(cf.value, `历史 ${cf.key}`)}
                                  />
                                </View>
                              ))}
                          </View>
                        ) : null}

                        {!isReadOnly ? (
                          <View style={{ flexDirection: 'row', gap: spacing['2'], marginTop: spacing['1'] }}>
                            <Button
                              label="恢复此版本"
                              variant="secondary"
                              compact
                              loading={historyBusy}
                              onPress={() => setRestoreHistoryIndex(snap.index)}
                            />
                            <Button
                              label="删除"
                              variant="danger-ghost"
                              compact
                              disabled={historyBusy}
                              onPress={() => setDeleteHistoryIndex(snap.index)}
                            />
                          </View>
                        ) : null}
                      </View>
                    ) : null}
                  </View>
                );
              })}
            </SurfaceCard>
          ) : null}

          <View style={{ alignItems: 'center', gap: spacing['2'], paddingTop: spacing['2'] }}>
            <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>
              更新于 {formatTimestamp(detail.modifiedAt)}
            </Text>
            {!isReadOnly ? (
              detail.recycled ? (
                <Button
                  label="恢复到密码库"
                  variant="secondary"
                  leftIcon="restore"
                  onPress={async () => {
                    await restoreEntry(detail.id);
                    onBack();
                  }}
                />
              ) : (
                <Button
                  label={willPermanentDelete ? '永久删除' : '移入回收站'}
                  variant="danger-ghost"
                  leftIcon="trash"
                  onPress={handleDelete}
                />
              )
            ) : null}
          </View>
        </ContentFrame>
      </ScrollView>

      <ConfirmSheet
        visible={deleteConfirmOpen}
        title="永久删除条目"
        message={`永久删除「${detail.title}」后无法恢复${!detail.recycled ? '（当前密码库已禁用回收站）' : ''}。`}
        confirmLabel="永久删除"
        confirmIcon="trash"
        destructive
        loading={deleteBusy}
        onCancel={() => setDeleteConfirmOpen(false)}
        onConfirm={async () => {
          setDeleteBusy(true);
          try {
            await deleteEntry(detail.id, true);
            setDeleteConfirmOpen(false);
            onBack();
          } catch (err) {
            showToast(err instanceof Error ? err.message : String(err), 'danger');
          } finally {
            setDeleteBusy(false);
          }
        }}
      />

      <ConfirmSheet
        visible={restoreHistoryIndex !== null}
        title="恢复历史版本"
        message={
          restoreHistoryIndex !== null
            ? `将当前版本归档进历史，并恢复至 #${restoreHistoryIndex + 1}？`
            : ''
        }
        confirmLabel="恢复此版本"
        confirmIcon="restore"
        loading={historyBusy}
        onCancel={() => setRestoreHistoryIndex(null)}
        onConfirm={async () => {
          if (restoreHistoryIndex === null) return;
          setHistoryBusy(true);
          try {
            await restoreHistorySnapshot(detail.id, restoreHistoryIndex);
            setRestoreHistoryIndex(null);
            setExpandedHistoryIdx(null);
          } catch (err) {
            showToast(err instanceof Error ? err.message : String(err), 'danger');
          } finally {
            setHistoryBusy(false);
          }
        }}
      />
      {/* 内存安全附件预览（位于宿主视图树内，受 FLAG_SECURE 保护，零明文落盘） */}
      <BottomSheet
        visible={previewAtt !== null}
        onClose={() => setPreviewAtt(null)}
        title={previewAtt?.name}
        subtitle="纯内存安全预览 · 不写入设备存储"
      >
        {previewAtt?.kind === 'image' ? (
          <Image
            source={{ uri: previewAtt.content }}
            resizeMode="contain"
            style={{ width: '100%', height: 320, borderRadius: radius.md, backgroundColor: colors.surfaceSunken }}
          />
        ) : previewAtt?.kind === 'text' ? (
          <View style={{ gap: spacing['2'] }}>
            <ScrollView
              style={{
                maxHeight: 320,
                backgroundColor: colors.surfaceSunken,
                borderRadius: radius.md,
                padding: spacing['3'],
              }}
            >
              <Text selectable style={{ color: colors.text, fontSize: fontSize.xs, fontFamily: MONO_FONT, lineHeight: 18 }}>
                {previewAtt.content}
              </Text>
            </ScrollView>
            <Button
              label="复制文本内容"
              variant="secondary"
              leftIcon="copy"
              onPress={() => copySensitive(previewAtt.content, previewAtt.name)}
            />
          </View>
        ) : null}
      </BottomSheet>

      <ConfirmSheet
        visible={deleteHistoryIndex !== null}
        title="删除历史快照"
        message={deleteHistoryIndex !== null ? `永久删除历史版本 #${deleteHistoryIndex + 1}？此操作不可撤销。` : ''}
        confirmLabel="删除"
        confirmIcon="trash"
        destructive
        loading={historyBusy}
        onCancel={() => setDeleteHistoryIndex(null)}
        onConfirm={async () => {
          if (deleteHistoryIndex === null) return;
          setHistoryBusy(true);
          try {
            await deleteHistorySnapshot(detail.id, deleteHistoryIndex);
            setDeleteHistoryIndex(null);
            setExpandedHistoryIdx(null);
          } catch (err) {
            showToast(err instanceof Error ? err.message : String(err), 'danger');
          } finally {
            setHistoryBusy(false);
          }
        }}
      />

      <ConfirmSheet
        visible={clearHistoryConfirmOpen}
        title="清空此条目历史"
        message={`将清除「${detail.title}」的全部 ${detail.history.length} 个历史版本，仅保留当前最新内容。`}
        confirmLabel="清空历史"
        confirmIcon="trash"
        destructive
        loading={historyBusy}
        onCancel={() => setClearHistoryConfirmOpen(false)}
        onConfirm={async () => {
          setHistoryBusy(true);
          try {
            await clearEntryHistory(detail.id);
            setClearHistoryConfirmOpen(false);
            setExpandedHistoryIdx(null);
          } catch (err) {
            showToast(err instanceof Error ? err.message : String(err), 'danger');
          } finally {
            setHistoryBusy(false);
          }
        }}
      />
    </View>
  );
}
