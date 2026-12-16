/**
 * 加密与解锁性能诊断二级页（DiagnosticsScreen）：
 * - 收纳原设置页主卡片裸露的 KDF/解密/XML 分段毫秒耗时与文件体积诊断；
 * - 全部数字使用 tabular-nums 等宽对齐。
 */
import React from 'react';
import { ScrollView, Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { Badge, Button, SectionHeader, SurfaceCard } from '../components/Primitives';
import { SettingRow } from '../components/SettingRow';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { useVaultCoordinator } from '../state/VaultCoordinator';

function ratioOf(ms: number, totalMs: number): number {
  if (!Number.isFinite(totalMs) || totalMs <= 0 || !Number.isFinite(ms)) return 0;
  return Math.max(0, Math.min(1, ms / totalMs));
}

function MetricRow({
  label,
  value,
  hint,
  topDivider = false,
  progress,
}: {
  readonly label: string;
  readonly value: string;
  readonly hint?: string;
  readonly topDivider?: boolean;
  readonly progress?: { readonly ratio: number; readonly color: string };
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const percent = progress ? Math.round(Math.max(0, Math.min(1, progress.ratio)) * 100) : 0;
  return (
    <View
      style={{
        gap: spacing['2'],
        paddingVertical: spacing['2'],
        ...(topDivider
          ? { borderTopWidth: 1, borderTopColor: colors.borderSubtle, paddingTop: spacing['3'] }
          : {}),
      }}
    >
      <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: spacing['3'] }}>
        <View style={{ flex: 1, minWidth: 0 }}>
          <Text style={{ color: colors.text, fontSize: fontSize.sm }}>{label}</Text>
          {hint ? (
            <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: spacing['1'] }}>{hint}</Text>
          ) : null}
        </View>
        <Text
          style={{
            color: colors.text,
            fontSize: fontSize.sm,
            fontWeight: fontWeight.semibold,
            fontVariant: ['tabular-nums'],
          }}
        >
          {value}
        </Text>
      </View>
      {progress ? (
        <View
          accessibilityRole="progressbar"
          accessibilityLabel={`${label}耗时占比`}
          accessibilityValue={{ min: 0, max: 100, now: percent }}
          style={{
            height: spacing['1'],
            borderRadius: radius.full,
            backgroundColor: colors.surfaceSunken,
            overflow: 'hidden',
          }}
        >
          <View
            style={{
              width: `${percent}%` as `${number}%`,
              height: '100%',
              borderRadius: radius.full,
              backgroundColor: progress.color,
            }}
          />
        </View>
      ) : null}
    </View>
  );
}

export function DiagnosticsScreen({ onClose }: { readonly onClose: () => void }): React.JSX.Element {
  const { colors, spacing, fontSize } = useTheme();
  const insets = useSafeInsets();
  const { vaultMeta, activeProfile, conflict } = useVaultCoordinator();
  const timing = vaultMeta?.lastUnlockTiming;
  const kdfRatio = timing ? ratioOf(timing.kdfMs, timing.totalMs) : 0;
  const payloadRatio = timing ? ratioOf(timing.payloadMs, timing.totalMs) : 0;
  const xmlRatio = timing ? ratioOf(timing.xmlMs, timing.totalMs) : 0;

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title="加密与解锁性能诊断"
        subtitle={vaultMeta?.name}
        left={<Button label="返回" variant="ghost" compact leftIcon="arrow-left" onPress={onClose} />}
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
          <SurfaceCard>
            <SectionHeader title="当前密码库" />
            {vaultMeta ? (
              <View>
                <View style={{ flexDirection: 'row', gap: spacing['2'], flexWrap: 'wrap', marginBottom: spacing['2'] }}>
                  <Badge label={`KDBX ${vaultMeta.format.version}`} tone="primary" />
                  <Badge
                    label={
                      vaultMeta.format.cipher === 'aes256-cbc'
                        ? 'AES-256-CBC'
                        : vaultMeta.format.cipher === 'chacha20'
                          ? 'ChaCha20'
                          : 'Twofish-CBC'
                    }
                    tone="info"
                  />
                  <Badge
                    label={vaultMeta.format.kdf === 'argon2id' ? 'Argon2id' : vaultMeta.format.kdf === 'argon2d' ? 'Argon2d' : 'AES-KDF'}
                    tone="neutral"
                  />
                </View>
                {timing ? (
                  <View>
                    <MetricRow label="派生方式" value={timing.kdfSummary} />
                    <MetricRow
                      label="原生加速"
                      value={timing.nativeAccelerated ? '已启用' : '纯 JS 回退'}
                      hint={timing.nativeAccelerated ? 'NEON 多线程原生管线' : '建议在真机使用原生加速'}
                    />
                    <MetricRow
                      label="硬件 KDF 缓存"
                      value={timing.kdfCacheHit ? '命中（0ms）' : '未命中'}
                      hint="启用生物识别后由 StrongBox/TEE 安全缓存派生键"
                    />
                    <MetricRow label="数据库大小" value={`${Math.max(1, Math.round(timing.fileBytes / 1024))} KB`} />
                  </View>
                ) : (
                  <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>暂无最近解锁记录。</Text>
                )}
              </View>
            ) : (
              <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>密码库已锁定。</Text>
            )}
          </SurfaceCard>

          {timing ? (
            <SurfaceCard>
              <SectionHeader title="最近一次解锁分段耗时" />
              <MetricRow
                label="KDF 密钥派生"
                value={`${timing.kdfMs} ms`}
                hint={`占总耗时 ${Math.round(kdfRatio * 100)}%`}
                progress={{ ratio: kdfRatio, color: colors.action }}
              />
              <MetricRow
                label="对称解密与解压"
                value={`${timing.payloadMs} ms`}
                hint={`占总耗时 ${Math.round(payloadRatio * 100)}%`}
                progress={{ ratio: payloadRatio, color: colors.info }}
              />
              <MetricRow
                label="XML 解析与摘要扫描"
                value={`${timing.xmlMs} ms`}
                hint={`占总耗时 ${Math.round(xmlRatio * 100)}%`}
                progress={{ ratio: xmlRatio, color: colors.success }}
              />
              <MetricRow label="端到端总计" value={`${timing.totalMs} ms`} topDivider />
            </SurfaceCard>
          ) : null}

          <SurfaceCard>
            <SectionHeader title="同步状态" />
            <SettingRow
              icon={activeProfile?.sourceKind === 'webdav' ? 'cloud' : 'file'}
              title={activeProfile?.sourceKind === 'webdav' ? 'WebDAV 远程来源' : '本地 SAF 文件'}
              subtitle={
                conflict
                  ? '存在待处理的版本冲突'
                  : activeProfile?.syncMeta.lastSyncedAt
                    ? `上次同步：${activeProfile.syncMeta.lastSyncedAt.slice(0, 19).replace('T', ' ')}`
                    : '尚未同步'
              }
              right={
                <Badge
                  label={
                    conflict
                      ? '冲突'
                      : activeProfile?.syncMeta.state === 'clean'
                        ? '已同步'
                        : activeProfile?.syncMeta.state === 'dirty' || activeProfile?.syncMeta.state === 'offline-dirty'
                          ? '待上传'
                          : '未同步'
                  }
                  tone={conflict ? 'danger' : 'neutral'}
                />
              }
            />
          </SurfaceCard>
        </ContentFrame>
      </ScrollView>
    </View>
  );
}
