/**
 * 滑块 + 步进双控（兼顾拖拽效率与 WCAG 2.2 SC 2.5.7 单点精准操作）：
 * - 左侧 − / 中间可拖拽滑块 / 右侧 +，全部满足 48×48dp 触控热区；
 * - 支持 TalkBack adjustable 角色与增减无障碍操作。
 */
import React, { useMemo, useRef, useState } from 'react';
import { PanResponder, Pressable, Text, View, type AccessibilityActionEvent } from 'react-native';
import { useTheme } from '../../theme';
import { useVaultCoordinator } from '../state/VaultCoordinator';
import { Icon } from './Icon';

/** 圆钮直径（圆心有效区间为 [THUMB_SIZE / 2, trackWidth - THUMB_SIZE / 2]） */
const THUMB_SIZE = 24;

export interface SliderRowProps {
  readonly label: string;
  readonly value: number;
  readonly min: number;
  readonly max: number;
  readonly step?: number;
  readonly suffix?: string;
  readonly onChange: (next: number) => void;
}

export function SliderRow({
  label,
  value,
  min,
  max,
  step = 1,
  suffix = '',
  onChange,
}: SliderRowProps): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  const { haptic } = useVaultCoordinator();
  const [trackWidth, setTrackWidth] = useState(0);
  const trackWidthRef = useRef(0);
  trackWidthRef.current = trackWidth;

  const latestRef = useRef({ value, min, max, step, onChange });
  latestRef.current = { value, min, max, step, onChange };

  const applyLocationRef = useRef<(locationX: number) => void>(() => {});
  applyLocationRef.current = (locationX: number) => {
    const width = trackWidthRef.current;
    const usableWidth = width - THUMB_SIZE;
    if (usableWidth <= 0) return;
    // 触点坐标以轨道父容器为基准，映射到圆钮圆心有效区间，避免末端与圆钮中心错位
    const clampedX = Math.max(THUMB_SIZE / 2, Math.min(width - THUMB_SIZE / 2, locationX));
    const ratio = (clampedX - THUMB_SIZE / 2) / usableWidth;
    const latest = latestRef.current;
    const raw = latest.min + ratio * (latest.max - latest.min);
    const stepped = Math.round((raw - latest.min) / latest.step) * latest.step + latest.min;
    const next = Math.max(latest.min, Math.min(latest.max, stepped));
    if (next !== latest.value) latest.onChange(next);
  };

  const panResponder = useMemo(
    () =>
      PanResponder.create({
        onStartShouldSetPanResponder: () => true,
        onMoveShouldSetPanResponder: () => true,
        // 防止 ScrollView 在横向拖动时抢走手势响应导致断触
        onPanResponderTerminationRequest: () => false,
        onShouldBlockNativeResponder: () => true,
        onPanResponderGrant: (evt) => applyLocationRef.current(evt.nativeEvent.locationX),
        onPanResponderMove: (evt) => applyLocationRef.current(evt.nativeEvent.locationX),
      }),
    [],
  );

  const ratio = max > min ? (value - min) / (max - min) : 0;
  const usableWidth = Math.max(0, trackWidth - THUMB_SIZE);
  const thumbLeft = trackWidth > 0 ? ratio * usableWidth : 0;
  const thumbColor = colors.action;

  const handleAccessibilityAction = (event: AccessibilityActionEvent) => {
    if (event.nativeEvent.actionName === 'increment') {
      const next = Math.min(max, value + step);
      if (next !== value) onChange(next);
    } else if (event.nativeEvent.actionName === 'decrement') {
      const next = Math.max(min, value - step);
      if (next !== value) onChange(next);
    }
  };

  return (
    <View style={{ marginBottom: spacing['3'] }}>
      <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: spacing['1'] }}>
        <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>{label}</Text>
        <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm, fontVariant: ['tabular-nums'], fontWeight: fontWeight.semibold }}>
          {value}
          {suffix}
        </Text>
      </View>

      <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`减少${label}`}
          accessibilityState={{ disabled: value <= min }}
          disabled={value <= min}
          onPress={() => {
            haptic('confirm');
            const next = Math.max(min, value - step);
            if (next !== value) onChange(next);
          }}
          android_ripple={{ color: colors.ripple }}
          style={{
            width: 48,
            height: 48,
            borderRadius: radius.md,
            backgroundColor: colors.surfaceSunken,
            alignItems: 'center',
            justifyContent: 'center',
            opacity: value <= min ? 0.4 : 1,
          }}
        >
          <Icon name="minus" size={18} color={colors.text} />
        </Pressable>

        <View
          accessible
          accessibilityRole="adjustable"
          accessibilityLabel={label}
          accessibilityValue={{ min, max, now: value, text: `${value}${suffix}` }}
          accessibilityActions={[{ name: 'increment' }, { name: 'decrement' }]}
          onAccessibilityAction={handleAccessibilityAction}
          onLayout={(e) => setTrackWidth(e.nativeEvent.layout.width)}
          style={{ flex: 1, height: 48, justifyContent: 'center' }}
          pointerEvents="box-only"
          {...panResponder.panHandlers}
        >
          <View
            pointerEvents="none"
            style={{
              height: 6,
              marginHorizontal: THUMB_SIZE / 2,
              borderRadius: radius.full,
              backgroundColor: colors.surfaceSunken,
            }}
          >
            <View
              pointerEvents="none"
              style={{
                height: 6,
                borderRadius: radius.full,
                backgroundColor: thumbColor,
                width: ratio * usableWidth,
              }}
            />
          </View>
          <View
            pointerEvents="none"
            style={{
              position: 'absolute',
              left: thumbLeft,
              top: (48 - THUMB_SIZE) / 2,
              width: THUMB_SIZE,
              height: THUMB_SIZE,
              borderRadius: THUMB_SIZE / 2,
              backgroundColor: colors.surfaceRaised,
              borderWidth: 3,
              borderColor: thumbColor,
            }}
          />
        </View>

        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`增加${label}`}
          accessibilityState={{ disabled: value >= max }}
          disabled={value >= max}
          onPress={() => {
            haptic('confirm');
            const next = Math.min(max, value + step);
            if (next !== value) onChange(next);
          }}
          android_ripple={{ color: colors.ripple }}
          style={{
            width: 48,
            height: 48,
            borderRadius: radius.md,
            backgroundColor: colors.surfaceSunken,
            alignItems: 'center',
            justifyContent: 'center',
            opacity: value >= max ? 0.4 : 1,
          }}
        >
          <Icon name="plus" size={18} color={colors.text} />
        </Pressable>
      </View>

      <View
        style={{
          flexDirection: 'row',
          justifyContent: 'space-between',
          marginTop: spacing['1'],
          paddingHorizontal: spacing['12'] + spacing['2'],
        }}
      >
        <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>{min}</Text>
        <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>{max}</Text>
      </View>
    </View>
  );
}
