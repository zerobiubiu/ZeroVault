/**
 * 实时 TOTP 一次性验证码卡片（RFC 6238）：
 * - 全模块共享单一 250ms 时钟订阅器（无可见卡片自动停表），仅在周期边界重算 HMAC 验证码，消除 10 FPS 无效计算；
 * - 连续毫秒占比驱动圆环平滑倒计时，移除冗余线性进度条；
 * - 紧凑模式去外层边框，避免在 2FA 实时列表里卡片套卡片；剩余 ≤ 5 秒预显下一周期码可一键复制。
 */
import React, { useEffect, useMemo, useState } from 'react';
import { Pressable, Text, View } from 'react-native';
import Svg, { Circle } from 'react-native-svg';
import { computeTotp, type TotpConfig } from '../../kdbx';
import { useTheme } from '../../theme';
import { useVaultCoordinator } from '../state/VaultCoordinator';
import { MONO_FONT, SurfaceCard } from './Primitives';

/** 全局共享 250ms 时钟：多个可见 TOTP 卡片共用同一计时器 */
const clockListeners = new Set<(nowMs: number) => void>();
let sharedClockTimer: ReturnType<typeof setInterval> | null = null;

function subscribeSharedClock(listener: (nowMs: number) => void): () => void {
  clockListeners.add(listener);
  if (sharedClockTimer === null) {
    sharedClockTimer = setInterval(() => {
      const now = Date.now();
      for (const cb of clockListeners) cb(now);
    }, 250);
  }
  return () => {
    clockListeners.delete(listener);
    if (clockListeners.size === 0 && sharedClockTimer !== null) {
      clearInterval(sharedClockTimer);
      sharedClockTimer = null;
    }
  };
}

function useSharedClockNow(): number {
  const [nowMs, setNowMs] = useState(() => Date.now());
  useEffect(() => subscribeSharedClock(setNowMs), []);
  return nowMs;
}

export function formatOtpCode(code: string): string {
  if (code.length === 6) return `${code.slice(0, 3)} ${code.slice(3)}`;
  if (code.length === 8) return `${code.slice(0, 4)} ${code.slice(4)}`;
  return code;
}

export function TotpCard({
  config,
  onCopy,
  compact = false,
}: {
  readonly config: TotpConfig;
  readonly onCopy: (code: string) => void;
  /** 2FA 实时列表视图使用的紧凑形态 */
  readonly compact?: boolean;
}): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  const { crypto } = useVaultCoordinator();
  const nowMs = useSharedClockNow();

  const periodSec = Math.max(1, config.period || 30);
  const periodMs = periodSec * 1000;
  const periodStep = Math.floor(nowMs / periodMs);
  const remainingMs = periodMs - (nowMs % periodMs);
  const remainingSeconds = Math.max(1, Math.ceil(remainingMs / 1000));
  const ratio = Math.max(0, Math.min(1, remainingMs / periodMs));
  const expiring = remainingSeconds <= 5;

  // 仅在周期步进或配置变化时重新执行 HMAC 计算
  const currentResult = useMemo(
    () => computeTotp(config, crypto, periodStep * periodMs),
    [config, crypto, periodMs, periodStep],
  );

  const nextCode = useMemo(
    () => (expiring ? computeTotp(config, crypto, (periodStep + 1) * periodMs).code : null),
    [config, crypto, expiring, periodMs, periodStep],
  );

  const barColor = expiring ? colors.danger : colors.action;
  const ringRadius = compact ? 15 : 18;
  const ringSize = (ringRadius + 3) * 2;
  const circumference = 2 * Math.PI * ringRadius;
  const formattedCode = formatOtpCode(currentResult.code);
  const labelText = currentResult.issuer || currentResult.account || 'TOTP';

  if (compact) {
    return (
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={`复制 ${labelText} 验证码 ${formattedCode}，剩余 ${remainingSeconds} 秒`}
        onPress={() => onCopy(currentResult.code)}
        android_ripple={{ color: colors.ripple }}
        style={({ pressed }) => ({
          flexDirection: 'row',
          alignItems: 'center',
          gap: spacing['3'],
          backgroundColor: pressed ? colors.surfacePressed : 'transparent',
          borderRadius: radius.md,
          paddingHorizontal: spacing['2'],
          paddingVertical: spacing['2'],
          minHeight: 56,
        })}
      >
        <View style={{ flex: 1, minWidth: 0 }}>
          <Text numberOfLines={1} style={{ color: colors.textSecondary, fontSize: fontSize.xs }}>
            {labelText}
          </Text>
          <Text
            style={{
              color: expiring ? colors.danger : colors.text,
              fontSize: fontSize.xl,
              fontWeight: fontWeight.semibold,
              fontFamily: MONO_FONT,
              letterSpacing: 1.5,
              fontVariant: ['tabular-nums'],
              marginTop: spacing['1'],
            }}
          >
            {formattedCode}
          </Text>
        </View>
        <View style={{ width: ringSize, height: ringSize, alignItems: 'center', justifyContent: 'center' }}>
          <Svg width={ringSize} height={ringSize}>
            <Circle
              cx={ringSize / 2}
              cy={ringSize / 2}
              r={ringRadius}
              stroke={colors.surfaceSunken}
              strokeWidth={3}
              fill="none"
            />
            <Circle
              cx={ringSize / 2}
              cy={ringSize / 2}
              r={ringRadius}
              stroke={barColor}
              strokeWidth={3}
              fill="none"
              strokeDasharray={`${circumference} ${circumference}`}
              strokeDashoffset={circumference * (1 - ratio)}
              strokeLinecap="round"
              transform={`rotate(-90 ${ringSize / 2} ${ringSize / 2})`}
            />
          </Svg>
          <Text
            allowFontScaling={false}
            style={{
              position: 'absolute',
              color: expiring ? colors.danger : colors.textMuted,
              fontSize: fontSize.xs,
              fontFamily: MONO_FONT,
              fontVariant: ['tabular-nums'],
            }}
          >
            {remainingSeconds}
          </Text>
        </View>
      </Pressable>
    );
  }

  return (
    <SurfaceCard accentTone={expiring ? 'danger' : 'info'}>
      <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', gap: spacing['3'] }}>
        <View style={{ flex: 1, minWidth: 0 }}>
          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
            双因素验证码{currentResult.issuer ? ` · ${currentResult.issuer}` : ''}
          </Text>
          <Text
            selectable
            style={{
              color: expiring ? colors.danger : colors.text,
              fontSize: fontSize['2xl'],
              fontWeight: fontWeight.semibold,
              fontFamily: MONO_FONT,
              letterSpacing: 2,
              fontVariant: ['tabular-nums'],
              marginTop: spacing['1'],
            }}
          >
            {formattedCode}
          </Text>
        </View>

        <View style={{ width: ringSize, height: ringSize, alignItems: 'center', justifyContent: 'center' }}>
          <Svg width={ringSize} height={ringSize}>
            <Circle
              cx={ringSize / 2}
              cy={ringSize / 2}
              r={ringRadius}
              stroke={colors.surfaceSunken}
              strokeWidth={3}
              fill="none"
            />
            <Circle
              cx={ringSize / 2}
              cy={ringSize / 2}
              r={ringRadius}
              stroke={barColor}
              strokeWidth={3}
              fill="none"
              strokeDasharray={`${circumference} ${circumference}`}
              strokeDashoffset={circumference * (1 - ratio)}
              strokeLinecap="round"
              transform={`rotate(-90 ${ringSize / 2} ${ringSize / 2})`}
            />
          </Svg>
          <Text
            allowFontScaling={false}
            style={{
              position: 'absolute',
              color: expiring ? colors.danger : colors.textMuted,
              fontSize: fontSize.xs,
              fontWeight: fontWeight.semibold,
              fontFamily: MONO_FONT,
              fontVariant: ['tabular-nums'],
            }}
          >
            {remainingSeconds}s
          </Text>
        </View>

        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`复制验证码 ${formattedCode}`}
          onPress={() => onCopy(currentResult.code)}
          android_ripple={{ color: colors.ripple }}
          style={{
            backgroundColor: colors.actionSubtle,
            borderRadius: radius.md,
            minWidth: 56,
            minHeight: 48,
            justifyContent: 'center',
            alignItems: 'center',
            paddingHorizontal: spacing['3'],
          }}
        >
          <Text style={{ color: colors.actionSubtleText, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
            复制
          </Text>
        </Pressable>
      </View>

      {nextCode ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`复制下一周期验证码 ${formatOtpCode(nextCode)}`}
          onPress={() => onCopy(nextCode)}
          hitSlop={{ top: 6, bottom: 6 }}
          style={{ marginTop: spacing['3'], flexDirection: 'row', alignItems: 'center', gap: spacing['2'], minHeight: 36 }}
        >
          <Text style={{ color: colors.danger, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
            下一码：
          </Text>
          <Text
            style={{
              color: colors.text,
              fontSize: fontSize.sm,
              fontFamily: MONO_FONT,
              fontVariant: ['tabular-nums'],
              letterSpacing: 1,
            }}
          >
            {formatOtpCode(nextCode)}
          </Text>
          <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>点选复制</Text>
        </Pressable>
      ) : (
        <Text
          style={{
            color: colors.textMuted,
            fontSize: fontSize.xs,
            marginTop: spacing['2'],
            fontVariant: ['tabular-nums'],
          }}
        >
          剩余 {remainingSeconds} 秒自动刷新
        </Text>
      )}
    </SurfaceCard>
  );
}
