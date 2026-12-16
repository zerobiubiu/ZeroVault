/**
 * 底部 Snackbar（替代纯静态 Toast）：
 * - 语义图标 + 文案 + 右侧操作按钮（如「撤销」/「立即清除」）；
 * - 可选底部极细倒计时进度条；
 * - accessibilityLiveRegion 遵循语义（危险 assertive，其余 polite）。
 */
import React, { useEffect, useRef } from 'react';
import { Animated, Easing, Pressable, Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { useReduceMotion } from './BottomSheet';
import { Icon, type IconName } from './Icon';

export type SnackbarTone = 'info' | 'success' | 'warning' | 'danger';

export interface SnackbarProps {
  readonly message: string;
  readonly tone?: SnackbarTone;
  readonly actionLabel?: string;
  readonly onAction?: () => void;
  readonly durationMs?: number;
  readonly withCountdown?: boolean;
}

export function Snackbar({
  message,
  tone = 'info',
  actionLabel,
  onAction,
  durationMs = 3200,
  withCountdown = false,
}: SnackbarProps): React.JSX.Element {
  const { colors, radius, spacing, fontSize, fontWeight, elevation } = useTheme();
  const reduceMotion = useReduceMotion();
  const progress = useRef(new Animated.Value(1)).current;
  const enterOpacity = useRef(new Animated.Value(0)).current;
  const enterTranslateY = useRef(new Animated.Value(reduceMotion ? 0 : 12)).current;

  useEffect(() => {
    enterOpacity.setValue(0);
    enterTranslateY.setValue(reduceMotion ? 0 : 12);
    // 进场动画使用原生驱动；与内层进度条（JS 驱动宽度）分属不同 Animated.View
    const animations = [
      Animated.timing(enterOpacity, {
        toValue: 1,
        duration: 180,
        easing: Easing.out(Easing.cubic),
        useNativeDriver: true,
      }),
      ...(reduceMotion
        ? []
        : [
            Animated.timing(enterTranslateY, {
              toValue: 0,
              duration: 180,
              easing: Easing.out(Easing.cubic),
              useNativeDriver: true,
            }),
          ]),
    ];
    Animated.parallel(animations).start();
  }, [enterOpacity, enterTranslateY, reduceMotion]);

  useEffect(() => {
    progress.setValue(1);
    if (!withCountdown || durationMs <= 0) return;
    Animated.timing(progress, {
      toValue: 0,
      duration: durationMs,
      easing: Easing.linear,
      useNativeDriver: false,
    }).start();
  }, [durationMs, progress, withCountdown]);

  const palette = {
    info: { bg: colors.infoSubtle, fg: colors.infoSubtleText, bar: colors.info, icon: 'info' as IconName },
    success: { bg: colors.successSubtle, fg: colors.successSubtleText, bar: colors.success, icon: 'check-circle' as IconName },
    warning: { bg: colors.warningSubtle, fg: colors.warningSubtleText, bar: colors.warning, icon: 'alert' as IconName },
    danger: { bg: colors.dangerSubtle, fg: colors.dangerSubtleText, bar: colors.danger, icon: 'alert' as IconName },
  }[tone];

  return (
    <Animated.View
      pointerEvents="box-none"
      accessibilityLiveRegion={tone === 'danger' ? 'assertive' : 'polite'}
      accessibilityRole="alert"
      style={{
        backgroundColor: colors.surfaceRaised,
        borderWidth: 1,
        borderColor: colors.borderSubtle,
        borderRadius: radius.md,
        paddingHorizontal: spacing['4'],
        paddingVertical: spacing['3'],
        gap: spacing['2'],
        elevation: elevation.md,
        opacity: enterOpacity,
        transform: [{ translateY: enterTranslateY }],
      }}
    >
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
        <Icon name={palette.icon} size={20} color={palette.bar} />
        <Text
          style={{
            flex: 1,
            color: colors.text,
            fontSize: fontSize.sm,
            fontWeight: fontWeight.semibold,
          }}
        >
          {message}
        </Text>
        {actionLabel && onAction ? (
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={actionLabel}
            onPress={onAction}
            hitSlop={8}
            style={{
              minHeight: 36,
              paddingHorizontal: spacing['2'],
              justifyContent: 'center',
            }}
          >
            <Text style={{ color: colors.action, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
              {actionLabel}
            </Text>
          </Pressable>
        ) : null}
      </View>
      {withCountdown && durationMs > 0 ? (
        <View
          style={{
            height: 2,
            borderRadius: radius.full,
            backgroundColor: colors.surfaceSunken,
            overflow: 'hidden',
          }}
        >
          <Animated.View
            style={{
              height: '100%',
              backgroundColor: palette.bar,
              width: reduceMotion
                ? '100%'
                : progress.interpolate({ inputRange: [0, 1], outputRange: ['0%', '100%'] }),
            }}
          />
        </View>
      ) : null}
    </Animated.View>
  );
}
