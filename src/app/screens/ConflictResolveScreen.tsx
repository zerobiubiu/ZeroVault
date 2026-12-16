/**
 * WebDAV 版本冲突解决页（ConflictResolveScreen）：
 * - 在内存中只读比对本地与远端 KDBX，呈现人类可读的条目级增删改摘要（仅标题与数量）；
 * - 主推荐：智能合并双方变更（旧版自动归档历史）；次推荐：先备份本地再采用远端；
 * - 高危覆盖操作折叠在「高级覆盖选项」下并二次确认；SHA-256 收归折叠技术详情。
 */
import React, { useEffect, useState } from 'react';
import { ActivityIndicator, Pressable, ScrollView, Text, View } from 'react-native';
import type { ConflictEntryDiff, ConflictResolution } from '../../storage';
import { hashBytes } from '../../storage';
import { useTheme } from '../../theme';
import { BottomSheet } from '../components/BottomSheet';
import { Icon } from '../components/Icon';
import {
  AlertBanner,
  Button,
  MONO_FONT,
  SectionHeader,
  SurfaceCard,
} from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { useVaultCoordinator } from '../state/VaultCoordinator';

function titlePreview(titles: readonly string[]): string {
  if (titles.length === 0) return '';
  const head = titles.slice(0, 3).join('、');
  return titles.length > 3 ? `${head} 等 ${titles.length} 条` : head;
}

function SideSummary({
  heading,
  added,
  modified,
  deleted,
}: {
  readonly heading: string;
  readonly added: readonly string[];
  readonly modified: readonly string[];
  readonly deleted: readonly string[];
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight, opacity } = useTheme();
  const [expandedKeys, setExpandedKeys] = useState<readonly string[]>([]);
  const rows = [
    { key: 'added', label: '新增', prefix: '+', titles: added },
    { key: 'modified', label: '修改', prefix: '~', titles: modified },
    { key: 'deleted', label: '删除', prefix: '-', titles: deleted },
  ] as const;
  const toneMap = {
    added: { bg: colors.successSubtle, fg: colors.successSubtleText },
    modified: { bg: colors.warningSubtle, fg: colors.warningSubtleText },
    deleted: { bg: colors.dangerSubtle, fg: colors.dangerSubtleText },
  } as const;

  return (
    <View style={{ gap: spacing['1'] }}>
      <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
        {heading}
      </Text>
      {rows.map((row) => {
        const count = row.titles.length;
        const isEmpty = count === 0;
        const isExpanded = expandedKeys.includes(row.key);
        const palette = isEmpty ? { bg: colors.surfaceSunken, fg: colors.textMuted } : toneMap[row.key];
        return (
          <View key={row.key} style={{ gap: spacing['1'] }}>
            <View style={{ flexDirection: 'row', alignItems: 'center' }}>
              <View
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  backgroundColor: palette.bg,
                  borderRadius: radius.full,
                  paddingHorizontal: spacing['2'],
                  paddingVertical: spacing['1'],
                  opacity: isEmpty ? opacity.disabled : 1,
                }}
              >
                <Text
                  style={{
                    color: palette.fg,
                    fontSize: fontSize.xs,
                    fontWeight: fontWeight.semibold,
                    fontVariant: ['tabular-nums'],
                  }}
                >
                  {row.prefix} {row.label} {count} 条
                </Text>
              </View>
            </View>
            {count > 0 ? (
              <Text
                numberOfLines={isExpanded ? undefined : 2}
                style={{ color: colors.textSecondary, fontSize: fontSize.xs }}
              >
                {isExpanded ? row.titles.join('、') : titlePreview(row.titles)}
              </Text>
            ) : null}
            {count > 3 ? (
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={isExpanded ? `收起${row.label}条目` : `展开全部 ${count} 条${row.label}条目`}
                accessibilityState={{ expanded: isExpanded }}
                onPress={() =>
                  setExpandedKeys((prev) =>
                    prev.includes(row.key) ? prev.filter((key) => key !== row.key) : [...prev, row.key],
                  )
                }
                android_ripple={{ color: colors.ripple }}
                hitSlop={{ top: 6, bottom: 6 }}
                style={{
                  alignSelf: 'flex-start',
                  minHeight: 36,
                  justifyContent: 'center',
                  paddingHorizontal: spacing['2'],
                  borderRadius: radius.sm,
                }}
              >
                <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                  {isExpanded ? '收起' : `展开全部 ${count} 条`}
                </Text>
              </Pressable>
            ) : null}
          </View>
        );
      })}
    </View>
  );
}

export function ConflictResolveScreen({
  onClose,
}: {
  readonly onClose: () => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const { activeProfile, conflict, crypto, resolveConflict, summarizeConflict, showToast } =
    useVaultCoordinator();
  const [busy, setBusy] = useState(false);
  const [errorText, setErrorText] = useState<string | null>(null);
  const [diff, setDiff] = useState<ConflictEntryDiff | null>(null);
  const [diffLoading, setDiffLoading] = useState(true);
  const [diffError, setDiffError] = useState<string | null>(null);
  const [advancedOpen, setAdvancedOpen] = useState(false);
  const [techOpen, setTechOpen] = useState(false);
  const [confirmResolution, setConfirmResolution] = useState<ConflictResolution | null>(null);

  useEffect(() => {
    let mounted = true;
    setDiffLoading(true);
    summarizeConflict()
      .then((result) => {
        if (!mounted) return;
        setDiff(result);
        setDiffError(result ? null : '当前会话缺少解锁凭据，暂时无法生成条目级差异摘要。');
      })
      .catch((err) => {
        if (!mounted) return;
        setDiffError(err instanceof Error ? err.message : String(err));
      })
      .finally(() => {
        if (mounted) setDiffLoading(false);
      });
    return () => {
      mounted = false;
    };
  }, [summarizeConflict]);

  if (!conflict || !activeProfile) {
    return (
      <View style={{ flex: 1, backgroundColor: colors.background }}>
        <ScreenHeader
          title="同步冲突"
          right={<Button label="关闭" variant="ghost" compact onPress={onClose} />}
        />
        <View style={{ flex: 1, justifyContent: 'center', padding: spacing['6'] }}>
          <AlertBanner title="当前没有待处理的冲突" message="密码库已对齐。" tone="info" />
        </View>
      </View>
    );
  }

  const localHash = hashBytes(conflict.localBytes, crypto);

  const handleChoose = async (resolution: ConflictResolution) => {
    setErrorText(null);
    setBusy(true);
    try {
      await resolveConflict(resolution);
      onClose();
    } catch (err) {
      setErrorText(err instanceof Error ? err.message : String(err));
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setBusy(false);
    }
  };

  const dangerousResolution =
    confirmResolution === 'use-remote-discard-local' || confirmResolution === 'keep-local-overwrite-remote'
      ? confirmResolution
      : null;

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title="同步冲突"
        subtitle={activeProfile.name}
        right={<Button label="关闭" variant="ghost" compact onPress={onClose} />}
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
          <AlertBanner
            title="本地与远端均已修改"
            message="已暂停自动覆盖，请先核对双方差异再选择处理方式。"
            tone="danger"
          />

          {errorText ? <AlertBanner title="操作失败" message={errorText} tone="danger" /> : null}

          <SurfaceCard>
            <SectionHeader title="双方差异摘要" />
            {diffLoading ? (
              <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                <ActivityIndicator size="small" color={colors.action} />
                <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>正在比对本地与远端条目…</Text>
              </View>
            ) : diff ? (
              <View style={{ gap: spacing['4'] }}>
                <SideSummary
                  heading="本地较远端"
                  added={diff.localAdded}
                  modified={diff.localModified}
                  deleted={diff.localDeleted}
                />
                <View style={{ height: 1, backgroundColor: colors.borderSubtle }} />
                <SideSummary
                  heading="远端较本地"
                  added={diff.remoteAdded}
                  modified={diff.remoteModified}
                  deleted={diff.remoteDeleted}
                />
                {diff.concurrentModified.length > 0 ? (
                  <View
                    style={{
                      backgroundColor: colors.warningSubtle,
                      borderRadius: radius.md,
                      padding: spacing['3'],
                      gap: 4,
                    }}
                  >
                    <Text
                      style={{
                        color: colors.warningSubtleText,
                        fontSize: fontSize.sm,
                        fontWeight: fontWeight.semibold,
                        fontVariant: ['tabular-nums'],
                      }}
                    >
                      同条目并发修改 {diff.concurrentModified.length} 条
                    </Text>
                    <Text numberOfLines={2} style={{ color: colors.warningSubtleText, fontSize: fontSize.xs }}>
                      {titlePreview(diff.concurrentModified)}
                    </Text>
                    <Text style={{ color: colors.warningSubtleText, fontSize: fontSize.xs }}>
                      智能合并会保留最新修改，同时把较早版本完整归档到该条目的历史版本中，不会丢失数据。
                    </Text>
                  </View>
                ) : null}
              </View>
            ) : (
              <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>
                {diffError ?? '无法生成条目级差异摘要。'}
              </Text>
            )}
          </SurfaceCard>

          {/* 技术校验详情（折叠） */}
          <SurfaceCard style={{ paddingVertical: spacing['2'] }}>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="技术校验详情"
              accessibilityState={{ expanded: techOpen }}
              onPress={() => setTechOpen((v) => !v)}
              android_ripple={{ color: colors.ripple }}
              style={{
                flexDirection: 'row',
                alignItems: 'center',
                justifyContent: 'space-between',
                minHeight: 48,
                paddingHorizontal: spacing['2'],
              }}
            >
              <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                技术校验详情（SHA-256 与文件大小）
              </Text>
              <Icon name={techOpen ? 'chevron-up' : 'chevron-down'} size={18} color={colors.textMuted} />
            </Pressable>
            {techOpen ? (
              <View style={{ paddingHorizontal: spacing['2'], paddingBottom: spacing['2'], gap: spacing['2'] }}>
                <View>
                  <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>
                    本地 · {(conflict.localBytes.byteLength / 1024).toFixed(1)} KB
                  </Text>
                  <Text style={{ color: colors.text, fontFamily: MONO_FONT, fontSize: fontSize.xs, marginTop: 2 }}>
                    {localHash}
                  </Text>
                </View>
                <View>
                  <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>
                    远端 · {(conflict.remoteBytes.byteLength / 1024).toFixed(1)} KB
                  </Text>
                  <Text style={{ color: colors.text, fontFamily: MONO_FONT, fontSize: fontSize.xs, marginTop: 2 }}>
                    {conflict.remoteHash}
                  </Text>
                </View>
              </View>
            ) : null}
          </SurfaceCard>

          <SurfaceCard>
            <SectionHeader title="处理方式" />
            <View style={{ gap: spacing['3'] }}>
              <Button
                label="智能合并双方变更（推荐）"
                leftIcon="check-circle"
                onPress={() => handleChoose('merge-local-and-remote')}
                loading={busy}
              />
              <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: -spacing['2'] }}>
                零数据丢失：逐条合并双方新增与修改，旧版本自动进入历史记录。
              </Text>
              <Button
                label="先备份本地副本，再采用远端"
                variant="secondary"
                leftIcon="download"
                onPress={() => handleChoose('save-local-recovery-then-use-remote')}
                disabled={busy}
              />
            </View>

            <Pressable
              accessibilityRole="button"
              accessibilityLabel="高级覆盖选项，可能丢失数据"
              accessibilityState={{ expanded: advancedOpen }}
              onPress={() => setAdvancedOpen((v) => !v)}
              android_ripple={{ color: colors.ripple }}
              style={{
                flexDirection: 'row',
                alignItems: 'center',
                justifyContent: 'space-between',
                minHeight: 48,
                marginTop: spacing['4'],
                paddingHorizontal: spacing['2'],
                borderRadius: radius.md,
                backgroundColor: colors.surfaceSunken,
              }}
            >
              <Text style={{ color: colors.danger, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                高级覆盖选项（可能丢失数据）
              </Text>
              <Icon name={advancedOpen ? 'chevron-up' : 'chevron-down'} size={18} color={colors.danger} />
            </Pressable>

            {advancedOpen ? (
              <View style={{ gap: spacing['3'], marginTop: spacing['3'] }}>
                <Button
                  label="采用远端（放弃本地修改）"
                  variant="danger-ghost"
                  leftIcon="cloud-alert"
                  onPress={() => setConfirmResolution('use-remote-discard-local')}
                  disabled={busy}
                />
                <Button
                  label="强制覆盖远端（丢弃远端变更）"
                  variant="danger"
                  leftIcon="cloud-alert"
                  onPress={() => setConfirmResolution('keep-local-overwrite-remote')}
                  disabled={busy}
                />
              </View>
            ) : null}
          </SurfaceCard>
        </ContentFrame>
      </ScrollView>

      {/* 高危覆盖二次确认抽屉 */}
      <BottomSheet
        visible={dangerousResolution !== null}
        onClose={() => setConfirmResolution(null)}
        title="确认覆盖操作？"
        subtitle="此操作不可撤销，可能永久丢失一侧的修改"
      >
        <AlertBanner
          title={dangerousResolution === 'use-remote-discard-local' ? '放弃本地修改' : '强制覆盖远端'}
          message={
            dangerousResolution === 'use-remote-discard-local'
              ? '本地尚未同步的修改将被丢弃且无法恢复，仅采用远端版本。'
              : '远端的所有变更将被本地版本覆盖且无法恢复。'
          }
          tone="danger"
        />
        <Button
          label={dangerousResolution === 'use-remote-discard-local' ? '放弃本地并采用远端' : '强制覆盖远端'}
          variant="danger"
          loading={busy}
          onPress={() => {
            if (dangerousResolution) {
              setConfirmResolution(null);
              handleChoose(dangerousResolution);
            }
          }}
        />
        <Button label="取消" variant="secondary" disabled={busy} onPress={() => setConfirmResolution(null)} />
      </BottomSheet>
    </View>
  );
}
