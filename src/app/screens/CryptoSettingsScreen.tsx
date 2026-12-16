/**
 * 加密与安全强度二级页（CryptoSettingsScreen）：
 * - 三档清晰预设卡片（极速兼容 / 平衡安全（推荐）/ 高强防护）免去心智负担；
 * - 专家能力「自定义高级参数」折叠保留，提交前做上下界校验与高耗时预警。
 */
import React, { useMemo, useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';
import type { KdbxCipher, KdbxKdf } from '../../kdbx';
import { useTheme } from '../../theme';
import { BottomSheet } from '../components/BottomSheet';
import { Icon } from '../components/Icon';
import {
  AlertBanner,
  Badge,
  Button,
  FormField,
  SectionHeader,
  SegmentTabs,
  SurfaceCard,
} from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { useKeyboardPadding } from '../components/useKeyboardPadding';
import { useVaultCoordinator } from '../state/VaultCoordinator';

interface KdfPreset {
  readonly key: 'fast' | 'balanced' | 'high';
  readonly title: string;
  readonly spec: string;
  readonly note: string;
  readonly recommended: boolean;
  readonly memoryMiB: number;
  readonly iterations: number;
  readonly parallelism: number;
}

const PRESETS: readonly KdfPreset[] = [
  {
    key: 'fast',
    title: '极速兼容',
    spec: 'Argon2id · 16 MiB · 2 次',
    note: '推荐中低端机型，解锁约 100ms 内',
    recommended: false,
    memoryMiB: 16,
    iterations: 2,
    parallelism: 2,
  },
  {
    key: 'balanced',
    title: '平衡安全',
    spec: 'Argon2id · 64 MiB · 3 次',
    note: '推荐主流机型，兼顾抗暴力破解与流畅度',
    recommended: true,
    memoryMiB: 64,
    iterations: 3,
    parallelism: 2,
  },
  {
    key: 'high',
    title: '高强防护',
    spec: 'Argon2id · 128 MiB · 4 次',
    note: '适合高敏感库，解锁耗时略增',
    recommended: false,
    memoryMiB: 128,
    iterations: 4,
    parallelism: 2,
  },
];

export function CryptoSettingsScreen({ onClose }: { readonly onClose: () => void }): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const keyboardPadding = useKeyboardPadding();
  const { vaultMeta, getVaultCryptoSettings, updateVaultCryptoSettings, showToast, haptic } = useVaultCoordinator();

  const current = useMemo(() => getVaultCryptoSettings(), [getVaultCryptoSettings]);
  const isKdbx31 = vaultMeta?.format.version === '3.1';
  const [cipher, setCipher] = useState<KdbxCipher>(current?.cipher ?? 'aes256-cbc');
  const [kdf, setKdf] = useState<KdbxKdf>(isKdbx31 ? 'aes-kdf' : (current?.kdf ?? 'argon2id'));
  const [upgradeConfirmOpen, setUpgradeConfirmOpen] = useState(false);
  const [presetKey, setPresetKey] = useState<'fast' | 'balanced' | 'high' | 'custom'>(() => {
    if (isKdbx31) return 'custom';
    const mem = Math.round((current?.kdfMemoryKiB ?? 16384) / 1024);
    const iter = current?.kdfIterations ?? 2;
    const found = PRESETS.find((p) => p.memoryMiB === mem && p.iterations === iter);
    return found ? found.key : 'custom';
  });
  const [advancedOpen, setAdvancedOpen] = useState(false);
  const [memoryMiB, setMemoryMiB] = useState(String(Math.max(8, Math.round((current?.kdfMemoryKiB ?? 16384) / 1024))));
  const [iterations, setIterations] = useState(String(current?.kdfIterations ?? 2));
  const [parallelism, setParallelism] = useState(String(current?.kdfParallelism ?? 2));
  const [aesRounds, setAesRounds] = useState(String(current?.aesRounds ?? 60000));
  const [errorText, setErrorText] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [confirmOpen, setConfirmOpen] = useState(false);

  const highCostWarning = (() => {
    const mem = Number.parseInt(memoryMiB, 10) || 0;
    const iter = Number.parseInt(iterations, 10) || 0;
    return !isKdbx31 && kdf !== 'aes-kdf' && (mem > 128 || iter > 6);
  })();

  const handleApply = async () => {
    setErrorText(null);
    let patch: {
      cipher: KdbxCipher;
      kdf: KdbxKdf;
      kdfMemoryKiB?: number;
      kdfIterations?: number;
      kdfParallelism?: number;
      aesRounds?: number;
    };
    if (isKdbx31 || kdf === 'aes-kdf') {
      const rounds = Number.parseInt(aesRounds, 10);
      if (!Number.isFinite(rounds) || rounds < 1000 || rounds > 10_000_000) {
        setErrorText('AES-KDF 迭代轮数应在 1,000 到 10,000,000 之间。');
        return;
      }
      patch = { cipher, kdf: 'aes-kdf', aesRounds: rounds };
    } else {
      const mem = Number.parseInt(memoryMiB, 10);
      const iter = Number.parseInt(iterations, 10);
      const par = Number.parseInt(parallelism, 10);
      if (!Number.isFinite(mem) || mem < 8 || mem > 256) {
        setErrorText('Argon2 内存应在 8–256 MiB 之间。');
        return;
      }
      if (!Number.isFinite(iter) || iter < 1 || iter > 10) {
        setErrorText('Argon2 迭代次数应在 1–10 之间。');
        return;
      }
      if (!Number.isFinite(par) || par < 1 || par > 8) {
        setErrorText('Argon2 并行度应在 1–8 之间。');
        return;
      }
      patch = {
        cipher,
        kdf,
        kdfMemoryKiB: mem * 1024,
        kdfIterations: iter,
        kdfParallelism: par,
      };
    }
    setConfirmOpen(false);
    setBusy(true);
    try {
      await updateVaultCryptoSettings(patch);
      haptic('confirm');
      showToast('安全参数已更新并重新加密', 'success');
      onClose();
    } catch (err) {
      haptic('reject');
      setErrorText(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  const handleUpgradeToKdbx41 = async () => {
    setErrorText(null);
    setUpgradeConfirmOpen(false);
    setBusy(true);
    try {
      await updateVaultCryptoSettings({
        targetVersion: '4.1',
        cipher: 'chacha20',
        kdf: 'argon2id',
        kdfMemoryKiB: 64 * 1024,
        kdfIterations: 3,
        kdfParallelism: 2,
      });
      haptic('confirm');
      showToast('已无损升级至 KDBX 4.1 (ChaCha20 + Argon2id)', 'success');
      onClose();
    } catch (err) {
      haptic('reject');
      setErrorText(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  const summary =
    isKdbx31 || kdf === 'aes-kdf'
      ? `AES-KDF · ${aesRounds} 轮`
      : `${kdf === 'argon2id' ? 'Argon2id' : 'Argon2d'} · ${memoryMiB} MiB · ${iterations} 次 · 并行 ${parallelism}`;

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title="加密与安全强度"
        subtitle={vaultMeta?.name}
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

          {isKdbx31 ? (
            <SurfaceCard style={{ gap: spacing['3'] }}>
              <SectionHeader title="格式版本：KDBX 3.1" right={<Badge label="可升级" tone="warning" />} />
              <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm, lineHeight: 20 }}>
                当前密码库使用较旧的 KDBX 3.1（仅支持 AES-KDF）。建议无损升级至 KDBX 4.1，以启用抗 GPU/ASIC 破解的 Argon2id 与 ChaCha20 / HMAC-SHA256 头部完整性保护。
              </Text>
              <Button
                label="一键无损升级至 KDBX 4.1"
                leftIcon="shield-check"
                loading={busy}
                onPress={() => setUpgradeConfirmOpen(true)}
              />
            </SurfaceCard>
          ) : (
            <SurfaceCard>
              <SectionHeader title="对称加密算法" />
              <SegmentTabs
                items={[
                  { key: 'aes256-cbc' as KdbxCipher, label: 'AES-256' },
                  { key: 'chacha20' as KdbxCipher, label: 'ChaCha20' },
                  { key: 'twofish-cbc' as KdbxCipher, label: 'Twofish' },
                ]}
                active={cipher}
                onChange={setCipher}
              />
            </SurfaceCard>
          )}

          {!isKdbx31 ? (
            <View>
              <SectionHeader title="密钥派生强度预设" />
              <View style={{ gap: spacing['2'] }}>
                {PRESETS.map((preset) => {
                  const selected = presetKey === preset.key && kdf !== 'aes-kdf';
                  return (
                    <Pressable
                      key={preset.key}
                      accessibilityRole="radio"
                      accessibilityLabel={`${preset.title}，${preset.spec}`}
                      accessibilityState={{ selected, checked: selected }}
                      onPress={() => {
                        setPresetKey(preset.key);
                        setKdf('argon2id');
                        setMemoryMiB(String(preset.memoryMiB));
                        setIterations(String(preset.iterations));
                        setParallelism(String(preset.parallelism));
                      }}
                      android_ripple={{ color: colors.ripple }}
                      style={{
                        backgroundColor: selected ? colors.actionSubtle : colors.surface,
                        borderWidth: 1,
                        borderColor: selected ? colors.action : colors.borderSubtle,
                        borderRadius: radius.lg,
                        padding: spacing['4'],
                        gap: 4,
                      }}
                    >
                      <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                        <Text
                          style={{
                            color: selected ? colors.actionSubtleText : colors.text,
                            fontSize: fontSize.base,
                            fontWeight: fontWeight.semibold,
                            flex: 1,
                          }}
                        >
                          {preset.title}
                        </Text>
                        {preset.recommended ? <Badge label="推荐" tone="primary" /> : null}
                        {selected ? <Icon name="check" size={18} color={colors.actionSubtleText} /> : null}
                      </View>
                      <Text style={{ color: selected ? colors.actionSubtleText : colors.textSecondary, fontSize: fontSize.sm }}>
                        {preset.spec}
                      </Text>
                      <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>{preset.note}</Text>
                    </Pressable>
                  );
                })}
              </View>
            </View>
          ) : null}

          <SurfaceCard style={{ paddingVertical: spacing['2'] }}>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="自定义高级参数"
              accessibilityState={{ expanded: advancedOpen }}
              onPress={() => setAdvancedOpen((v) => !v)}
              android_ripple={{ color: colors.ripple }}
              style={{
                flexDirection: 'row',
                alignItems: 'center',
                justifyContent: 'space-between',
                minHeight: 48,
                paddingHorizontal: spacing['2'],
              }}
            >
              <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                自定义高级参数
              </Text>
              <Icon name={advancedOpen ? 'chevron-up' : 'chevron-down'} size={18} color={colors.textMuted} />
            </Pressable>
            {advancedOpen ? (
              <View style={{ marginTop: spacing['2'] }}>
                {!isKdbx31 ? (
                  <>
                    <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, marginBottom: spacing['2'] }}>
                      密钥派生函数 (KDF)
                    </Text>
                    <SegmentTabs
                      items={[
                        { key: 'argon2id' as KdbxKdf, label: 'Argon2id' },
                        { key: 'argon2d' as KdbxKdf, label: 'Argon2d' },
                        { key: 'aes-kdf' as KdbxKdf, label: 'AES-KDF' },
                      ]}
                      active={kdf}
                      onChange={(next) => {
                        setKdf(next);
                        setPresetKey('custom');
                      }}
                    />
                    <View style={{ height: spacing['4'] }} />
                  </>
                ) : null}

                {kdf === 'aes-kdf' || isKdbx31 ? (
                  <FormField
                    label="AES-KDF 迭代轮数 (1,000–10,000,000)"
                    value={aesRounds}
                    onChangeText={setAesRounds}
                    keyboardType="numeric"
                    placeholder="60000"
                  />
                ) : (
                  <>
                    <FormField
                      label="Argon2 内存 (MiB，8–256)"
                      value={memoryMiB}
                      onChangeText={(text) => {
                        setMemoryMiB(text);
                        setPresetKey('custom');
                      }}
                      keyboardType="numeric"
                      placeholder="64"
                    />
                    <FormField
                      label="Argon2 迭代次数 (1–10)"
                      value={iterations}
                      onChangeText={(text) => {
                        setIterations(text);
                        setPresetKey('custom');
                      }}
                      keyboardType="numeric"
                      placeholder="3"
                    />
                    <FormField
                      label="Argon2 并行度 (1–8)"
                      value={parallelism}
                      onChangeText={(text) => {
                        setParallelism(text);
                        setPresetKey('custom');
                      }}
                      keyboardType="numeric"
                      placeholder="2"
                    />
                  </>
                )}
                {highCostWarning ? (
                  <AlertBanner
                    title="高耗时预警"
                    message="当前参数偏高，中低端机型解锁可能明显变慢甚至卡顿，请确认设备性能。"
                    tone="warning"
                  />
                ) : null}
              </View>
            ) : null}
          </SurfaceCard>

          <SurfaceCard>
            <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, marginBottom: spacing['3'] }}>
              即将应用：{cipher === 'aes256-cbc' ? 'AES-256' : cipher === 'chacha20' ? 'ChaCha20' : 'Twofish'} · {summary}
            </Text>
            <Button
              label="应用并重新加密"
              leftIcon="shield-check"
              loading={busy}
              onPress={() => setConfirmOpen(true)}
            />
          </SurfaceCard>
        </ContentFrame>
      </ScrollView>

      <BottomSheet
        visible={confirmOpen}
        onClose={() => setConfirmOpen(false)}
        title="重新加密密码库？"
        subtitle="将使用新参数重写整个数据库并与当前密码库保存同步。"
      >
        <SurfaceCard nested>
          <Text style={{ color: colors.text, fontSize: fontSize.sm }}>{summary}</Text>
          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 4 }}>
            加密算法：{cipher === 'aes256-cbc' ? 'AES-256' : cipher === 'chacha20' ? 'ChaCha20' : 'Twofish'}
          </Text>
        </SurfaceCard>
        <Button label="确认应用并重新加密" loading={busy} onPress={handleApply} />
        <Button label="取消" variant="secondary" disabled={busy} onPress={() => setConfirmOpen(false)} />
      </BottomSheet>

      <BottomSheet
        visible={upgradeConfirmOpen}
        onClose={() => setUpgradeConfirmOpen(false)}
        title="无损升级至 KDBX 4.1？"
        subtitle="保留所有条目、历史记录、附件与自定义字段，迁移至 KDBX 4.1 + ChaCha20 + Argon2id (64 MiB / 3 次)。"
      >
        <AlertBanner
          title="兼容性提示"
          message="升级后不再兼容仅支持 KDBX 3.1 的极旧客户端，KeePass 2.x / KeePassXC / KeePassDX / ZeroVault 均可完美读写。"
          tone="info"
        />
        <Button label="确认升级并重新加密" leftIcon="shield-check" loading={busy} onPress={handleUpgradeToKdbx41} />
        <Button label="取消" variant="secondary" disabled={busy} onPress={() => setUpgradeConfirmOpen(false)} />
      </BottomSheet>
    </View>
  );
}
