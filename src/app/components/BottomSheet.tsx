/**
 * 宿主视图树内嵌 Bottom Sheet（严格受 FLAG_SECURE 保护，禁止脱离 Activity 的原生 Modal）：
 * - 240ms 减速曲线上滑 + 遮罩淡入；遵循系统 Reduce Motion 时降级为淡入；
 * - 顶部拖拽把手与标题栏支持真实 PanResponder 下拉跟手关闭与回弹；
 * - 遮罩位于状态栏安全区下方（避免亮色模式下压暗状态栏文字）、自动接管返回键与键盘避让。
 */
import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  Animated,
  BackHandler,
  Easing,
  PanResponder,
  Platform,
  Pressable,
  ScrollView,
  Text,
  View,
} from 'react-native';
import { useTheme } from '../../theme';
import { Icon } from './Icon';
import { useSafeInsets } from './SafeLayout';
import { useKeyboardPadding } from './useKeyboardPadding';

let cachedReduceMotion: boolean | null = null;
const reduceMotionListeners = new Set<(value: boolean) => void>();

if (typeof AccessibilityInfo.addEventListener === 'function') {
  AccessibilityInfo.addEventListener('reduceMotionChanged', (enabled: boolean) => {
    cachedReduceMotion = enabled;
    for (const listener of reduceMotionListeners) {
      listener(enabled);
    }
  });
}

export function useReduceMotion(): boolean {
  const [reduceMotion, setReduceMotion] = useState<boolean>(cachedReduceMotion ?? false);

  useEffect(() => {
    let mounted = true;
    if (cachedReduceMotion === null) {
      AccessibilityInfo.isReduceMotionEnabled()
        .then((enabled) => {
          cachedReduceMotion = enabled;
          if (mounted) setReduceMotion(enabled);
        })
        .catch(() => {});
    }
    const listener = (enabled: boolean) => {
      if (mounted) setReduceMotion(enabled);
    };
    reduceMotionListeners.add(listener);
    return () => {
      mounted = false;
      reduceMotionListeners.delete(listener);
    };
  }, []);

  return reduceMotion;
}

export interface BottomSheetProps {
  readonly visible: boolean;
  readonly title?: string;
  readonly subtitle?: string;
  readonly onClose: () => void;
  readonly children: React.ReactNode;
  readonly footer?: React.ReactNode;
  /** 是否允许内容滚动，默认 true */
  readonly scrollable?: boolean;
}

export function BottomSheet({
  visible,
  title,
  subtitle,
  onClose,
  children,
  footer,
  scrollable = true,
}: BottomSheetProps): React.JSX.Element | null {
  const { colors, radius, spacing, fontSize, fontWeight, elevation, zIndex } = useTheme();
  const insets = useSafeInsets();
  const keyboardPadding = useKeyboardPadding();
  const reduceMotion = useReduceMotion();
  const [rendered, setRendered] = useState(visible);
  const progress = useRef(new Animated.Value(0)).current;
  const dragY = useRef(new Animated.Value(0)).current;
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  useEffect(() => {
    if (visible) {
      setRendered(true);
      progress.setValue(0);
      dragY.setValue(0);
      Animated.timing(progress, {
        toValue: 1,
        duration: reduceMotion ? 160 : 240,
        easing: Easing.out(Easing.cubic),
        useNativeDriver: true,
      }).start();
      return;
    }
    if (rendered) {
      Animated.timing(progress, {
        toValue: 0,
        duration: reduceMotion ? 120 : 180,
        easing: Easing.in(Easing.cubic),
        useNativeDriver: true,
      }).start(({ finished }) => {
        if (finished) {
          dragY.setValue(0);
          setRendered(false);
        }
      });
    }
  }, [dragY, progress, reduceMotion, rendered, visible]);

  const panResponder = useMemo(
    () =>
      PanResponder.create({
        onStartShouldSetPanResponder: () => false,
        onMoveShouldSetPanResponder: (_, gesture) =>
          gesture.dy > 6 && Math.abs(gesture.dy) > Math.abs(gesture.dx) * 1.2,
        onPanResponderTerminationRequest: () => false,
        onPanResponderMove: (_, gesture) => {
          dragY.setValue(Math.max(0, gesture.dy));
        },
        onPanResponderRelease: (_, gesture) => {
          if (gesture.dy > 80 || gesture.vy > 0.65) {
            Animated.timing(dragY, {
              toValue: 320,
              duration: 160,
              easing: Easing.in(Easing.cubic),
              useNativeDriver: true,
            }).start(() => {
              onCloseRef.current();
            });
          } else {
            Animated.spring(dragY, {
              toValue: 0,
              useNativeDriver: true,
              bounciness: 4,
              speed: 18,
            }).start();
          }
        },
        onPanResponderTerminate: () => {
          Animated.spring(dragY, {
            toValue: 0,
            useNativeDriver: true,
            bounciness: 4,
            speed: 18,
          }).start();
        },
      }),
    [dragY],
  );

  useEffect(() => {
    if (!visible) return;
    const sub = BackHandler.addEventListener('hardwareBackPress', () => {
      onClose();
      return true;
    });
    return () => sub.remove();
  }, [onClose, visible]);

  if (!rendered) return null;

  const enterTranslateY = progress.interpolate({ inputRange: [0, 1], outputRange: [160, 0] });
  const combinedTranslateY = Animated.add(enterTranslateY, dragY);
  const bottomPad = keyboardPadding > 0 ? spacing['3'] : Math.max(insets.bottom, spacing['3']);

  return (
    <View
      style={{
        position: 'absolute',
        top: 0,
        left: 0,
        right: 0,
        bottom: 0,
        zIndex: zIndex.modal,
        elevation: elevation.xl,
      }}
      accessibilityViewIsModal
    >
      <Animated.View style={{ position: 'absolute', top: 0, left: 0, right: 0, bottom: 0, opacity: progress }}>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="关闭抽屉"
          onPress={onClose}
          style={{ flex: 1, backgroundColor: colors.scrim }}
        />
      </Animated.View>

      <View
        style={{
          flex: 1,
          justifyContent: 'flex-end',
          paddingBottom: Platform.OS === 'android' ? keyboardPadding : keyboardPadding,
        }}
        pointerEvents="box-none"
      >
        <Animated.View
          style={{
            maxHeight: '88%',
            backgroundColor: colors.surfaceRaised,
            borderTopLeftRadius: radius.xl,
            borderTopRightRadius: radius.xl,
            borderTopWidth: 1,
            borderTopColor: colors.borderSubtle,
            paddingBottom: bottomPad,
            opacity: reduceMotion ? progress : 1,
            transform: reduceMotion ? undefined : [{ translateY: combinedTranslateY }],
          }}
        >
          {/* 顶部拖拽把手与标题栏统一接入下拉关闭手势 */}
          <View {...panResponder.panHandlers}>
            <View style={{ alignItems: 'center', paddingTop: spacing['2'], paddingBottom: spacing['1'] }}>
              <View
                style={{
                  width: 36,
                  height: 4,
                  borderRadius: radius.full,
                  backgroundColor: colors.borderStrong,
                }}
              />
            </View>

            {title ? (
              <View
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  paddingLeft: spacing['4'] + insets.left,
                  paddingRight: spacing['2'] + insets.right,
                  paddingTop: spacing['1'],
                  gap: spacing['2'],
                }}
              >
                <View style={{ flex: 1, minWidth: 0 }}>
                  <Text style={{ color: colors.text, fontSize: fontSize.lg, fontWeight: fontWeight.semibold }}>
                    {title}
                  </Text>
                  {subtitle ? (
                    <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2 }}>{subtitle}</Text>
                  ) : null}
                </View>
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel="关闭"
                  onPress={onClose}
                  hitSlop={4}
                  style={{
                    width: 48,
                    height: 48,
                    alignItems: 'center',
                    justifyContent: 'center',
                  }}
                >
                  <Icon name="x" size={20} color={colors.textSecondary} />
                </Pressable>
              </View>
            ) : null}
          </View>

          {scrollable ? (
            <ScrollView
              keyboardShouldPersistTaps="handled"
              contentContainerStyle={{
                paddingHorizontal: spacing['4'] + Math.max(insets.left, insets.right),
                paddingTop: spacing['3'],
                paddingBottom: spacing['2'],
                gap: spacing['3'],
              }}
            >
              {children}
            </ScrollView>
          ) : (
            <View
              style={{
                paddingHorizontal: spacing['4'] + Math.max(insets.left, insets.right),
                paddingTop: spacing['3'],
                paddingBottom: spacing['2'],
                gap: spacing['3'],
              }}
            >
              {children}
            </View>
          )}

          {footer ? (
            <View
              style={{
                paddingHorizontal: spacing['4'] + Math.max(insets.left, insets.right),
                paddingTop: spacing['2'],
              }}
            >
              {footer}
            </View>
          ) : null}
        </Animated.View>
      </View>
    </View>
  );
}
