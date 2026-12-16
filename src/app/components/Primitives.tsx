/**
 * ZeroVault 语义化基础 UI 原语（设计系统 2.0）：
 * - 仅消费 ThemeColors 语义令牌，严格 4pt 间距阶梯与 48×48dp 触控底线；
 * - Button 支持左右图标与 Android 原生波纹；SurfaceCard 浅色描边 + 轻阴影；
 * - FormField 焦点环 + 框内右侧操作位（显示/隐藏/生成/清除，48dp 热区）；
 * - SwitchRow 整行可点并合并 TalkBack 开关语义；新增 SearchBar、FilterChip。
 */
import React, { useState } from 'react';
import {
  ActivityIndicator,
  Pressable,
  Switch,
  Text,
  TextInput,
  View,
  type KeyboardTypeOptions,
  type ReturnKeyTypeOptions,
  type StyleProp,
  type ViewStyle,
} from 'react-native';
import { useTheme } from '../../theme';
import { Icon, type IconName } from './Icon';
import { MONO_FONT } from './PasswordText';

export { MONO_FONT };

export type ButtonVariant = 'primary' | 'secondary' | 'ghost' | 'danger' | 'danger-ghost';

export interface ButtonProps {
  readonly label: string;
  readonly onPress: () => void;
  readonly variant?: ButtonVariant;
  readonly disabled?: boolean;
  readonly loading?: boolean;
  readonly compact?: boolean;
  readonly leftIcon?: IconName;
  readonly rightIcon?: IconName;
  readonly accessibilityLabel?: string;
  readonly style?: StyleProp<ViewStyle>;
}

export function Button({
  label,
  onPress,
  variant = 'primary',
  disabled = false,
  loading = false,
  compact = false,
  leftIcon,
  rightIcon,
  accessibilityLabel,
  style,
}: ButtonProps): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing, opacity } = useTheme();
  const isDisabled = disabled || loading;

  const getContainerStyle = (pressed: boolean): ViewStyle => {
    const base: ViewStyle = {
      // compact 视觉高度 40dp，配合上下 hitSlop 4dp 补足 48dp 触控区；普通按钮最小 48dp
      minHeight: compact ? 40 : 48,
      paddingHorizontal: compact ? spacing['3'] : spacing['4'],
      paddingVertical: compact ? spacing['2'] : spacing['3'],
      borderRadius: radius.md,
      alignItems: 'center',
      justifyContent: 'center',
      flexDirection: 'row',
      gap: spacing['2'],
      opacity: isDisabled ? opacity.disabled : 1,
      overflow: 'hidden',
      transform: [{ scale: pressed && !isDisabled ? 0.985 : 1 }],
    };
    switch (variant) {
      case 'primary':
        return { ...base, backgroundColor: pressed ? colors.actionPressed : colors.action };
      case 'secondary':
        return {
          ...base,
          backgroundColor: pressed ? colors.surfacePressed : colors.surface,
          borderWidth: 1,
          borderColor: colors.borderStrong,
        };
      case 'danger':
        return { ...base, backgroundColor: pressed ? colors.dangerPressed : colors.danger };
      case 'danger-ghost':
      case 'ghost':
        return {
          ...base,
          backgroundColor: pressed ? colors.surfacePressed : 'transparent',
          paddingHorizontal: compact ? spacing['2'] : spacing['3'],
        };
    }
  };

  const textColor =
    variant === 'primary'
      ? colors.actionText
      : variant === 'danger'
        ? colors.dangerText
        : variant === 'danger-ghost'
          ? colors.danger
          : variant === 'ghost'
            ? colors.action
            : colors.text;
  const iconSize = compact ? 16 : 20;

  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel ?? label}
      accessibilityState={{ disabled: isDisabled, busy: loading }}
      disabled={isDisabled}
      onPress={onPress}
      hitSlop={compact ? { top: 4, bottom: 4 } : undefined}
      android_ripple={{
        color: variant === 'danger' || variant === 'danger-ghost' ? colors.dangerRipple : colors.ripple,
      }}
      style={({ pressed }) => [getContainerStyle(pressed), style]}
    >
      {loading ? (
        <ActivityIndicator size="small" color={textColor} />
      ) : (
        <>
          {leftIcon ? <Icon name={leftIcon} size={iconSize} color={textColor} /> : null}
          <Text
            style={{
              color: textColor,
              fontSize: compact ? fontSize.sm : fontSize.base,
              fontWeight: fontWeight.semibold,
            }}
            numberOfLines={1}
          >
            {label}
          </Text>
          {rightIcon ? <Icon name={rightIcon} size={iconSize} color={textColor} /> : null}
        </>
      )}
    </Pressable>
  );
}

export type Tone = 'neutral' | 'primary' | 'success' | 'warning' | 'danger' | 'info';

export function SurfaceCard({
  children,
  accentTone,
  style,
  onPress,
  accessibilityLabel,
  nested = false,
}: {
  readonly children: React.ReactNode;
  readonly accentTone?: Tone;
  readonly style?: StyleProp<ViewStyle>;
  readonly onPress?: () => void;
  readonly accessibilityLabel?: string;
  /** 嵌套在 BottomSheet 等抬升表面内部时使用嵌套表面色并去除投影，避免暗色层级倒挂 */
  readonly nested?: boolean;
}): React.JSX.Element {
  const { colors, radius, spacing, elevation, opacity } = useTheme();
  const accentColor =
    accentTone === 'danger'
      ? colors.danger
      : accentTone === 'warning'
        ? colors.warning
        : accentTone === 'success'
          ? colors.success
          : accentTone === 'info'
            ? colors.info
            : accentTone === 'primary'
              ? colors.action
              : undefined;

  const cardStyle: ViewStyle = {
    backgroundColor: nested ? colors.surfaceNested : colors.surface,
    borderRadius: radius.lg,
    padding: spacing['4'],
    borderWidth: 1,
    borderColor: colors.borderSubtle,
    elevation: nested ? elevation.none : elevation.xs,
    ...(accentColor ? { borderLeftWidth: 4, borderLeftColor: accentColor } : {}),
  };

  if (onPress) {
    return (
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={accessibilityLabel}
        onPress={onPress}
        android_ripple={{ color: colors.ripple }}
        style={({ pressed }) => [
          cardStyle,
          { overflow: 'hidden', opacity: pressed ? opacity.pressed : 1 },
          style,
        ]}
      >
        {children}
      </Pressable>
    );
  }

  return <View style={[cardStyle, style]}>{children}</View>;
}

export function Badge({
  label,
  tone = 'neutral',
}: {
  readonly label: string;
  readonly tone?: Tone;
}): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  const map: Record<Tone, { bg: string; fg: string }> = {
    neutral: { bg: colors.surfaceSunken, fg: colors.textSecondary },
    primary: { bg: colors.actionSubtle, fg: colors.actionSubtleText },
    success: { bg: colors.successSubtle, fg: colors.successSubtleText },
    warning: { bg: colors.warningSubtle, fg: colors.warningSubtleText },
    danger: { bg: colors.dangerSubtle, fg: colors.dangerSubtleText },
    info: { bg: colors.infoSubtle, fg: colors.infoSubtleText },
  };
  const palette = map[tone];
  return (
    <View
      style={{
        backgroundColor: palette.bg,
        borderRadius: radius.full,
        paddingHorizontal: spacing['2'],
        paddingVertical: spacing['1'],
        alignSelf: 'flex-start',
      }}
    >
      <Text
        numberOfLines={1}
        style={{
          color: palette.fg,
          fontSize: fontSize.xs,
          fontWeight: fontWeight.semibold,
          fontVariant: ['tabular-nums'],
        }}
      >
        {label}
      </Text>
    </View>
  );
}

export function AlertBanner({
  title,
  message,
  tone = 'info',
  actionLabel,
  onAction,
}: {
  readonly title: string;
  readonly message: string;
  readonly tone?: Exclude<Tone, 'neutral' | 'primary'>;
  readonly actionLabel?: string;
  readonly onAction?: () => void;
}): React.JSX.Element {
  const { colors, radius, spacing, fontSize, fontWeight } = useTheme();
  const palette = {
    info: { bg: colors.infoSubtle, fg: colors.infoSubtleText, bar: colors.info, icon: 'info' as IconName },
    success: { bg: colors.successSubtle, fg: colors.successSubtleText, bar: colors.success, icon: 'check-circle' as IconName },
    warning: { bg: colors.warningSubtle, fg: colors.warningSubtleText, bar: colors.warning, icon: 'alert' as IconName },
    danger: { bg: colors.dangerSubtle, fg: colors.dangerSubtleText, bar: colors.danger, icon: 'alert' as IconName },
  }[tone];

  return (
    <View
      accessibilityRole="alert"
      accessibilityLiveRegion={tone === 'danger' ? 'assertive' : 'polite'}
      style={{
        backgroundColor: palette.bg,
        borderLeftWidth: 4,
        borderLeftColor: palette.bar,
        borderRadius: radius.md,
        padding: spacing['3'],
        gap: spacing['1'],
      }}
    >
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
        <Icon name={palette.icon} size={18} color={palette.bar} />
        <Text style={{ color: palette.fg, fontSize: fontSize.sm, fontWeight: fontWeight.semibold, flex: 1 }}>
          {title}
        </Text>
      </View>
      <Text style={{ color: palette.fg, fontSize: fontSize.sm, lineHeight: 20 }}>{message}</Text>
      {actionLabel && onAction ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={actionLabel}
          onPress={onAction}
          hitSlop={8}
          style={{ marginTop: 2, alignSelf: 'flex-start', minHeight: 36, justifyContent: 'center' }}
        >
          <Text
            style={{
              color: palette.fg,
              fontSize: fontSize.sm,
              fontWeight: fontWeight.semibold,
              textDecorationLine: 'underline',
            }}
          >
            {actionLabel}
          </Text>
        </Pressable>
      ) : null}
    </View>
  );
}

export interface FormFieldProps {
  readonly label: string;
  readonly value: string;
  readonly onChangeText: (text: string) => void;
  readonly placeholder?: string;
  readonly error?: string;
  readonly hint?: string;
  readonly secure?: boolean;
  readonly monospace?: boolean;
  readonly multiline?: boolean;
  readonly autoFocus?: boolean;
  readonly returnKeyType?: ReturnKeyTypeOptions;
  readonly onSubmitEditing?: () => void;
  readonly keyboardType?: KeyboardTypeOptions;
  readonly autoCapitalize?: 'none' | 'sentences' | 'words' | 'characters';
  /** 输入框内部右侧文字操作位（如「生成」「浏览目录」），最小 48×48dp 热区 */
  readonly rightAction?: { readonly label: string; readonly onPress: () => void; readonly icon?: IconName };
  readonly clearable?: boolean;
  readonly onClear?: () => void;
  readonly accessibilityLabel?: string;
  /** 可选输入框引用，供表单链式聚焦（下一项 focus）使用 */
  readonly inputRef?: React.RefObject<TextInputHandle | null>;
}

export function FormField({
  label,
  value,
  onChangeText,
  placeholder,
  error,
  hint,
  secure = false,
  monospace = false,
  multiline = false,
  autoFocus = false,
  returnKeyType,
  onSubmitEditing,
  keyboardType,
  autoCapitalize = 'none',
  rightAction,
  clearable = false,
  onClear,
  accessibilityLabel,
  inputRef,
}: FormFieldProps): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  const [focused, setFocused] = useState(false);
  const [revealed, setRevealed] = useState(false);

  return (
    <View style={{ marginBottom: spacing['4'] }}>
      <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginBottom: spacing['2'] }}>
        <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
          {label}
        </Text>
        {hint ? (
          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>{hint}</Text>
        ) : null}
      </View>

      <View
        style={{
          flexDirection: 'row',
          alignItems: multiline ? 'flex-start' : 'center',
          backgroundColor: focused ? colors.focusRingBg : colors.surfaceSunken,
          borderColor: error ? colors.danger : focused ? colors.focusRing : colors.borderStrong,
          borderWidth: focused ? 2 : 1,
          borderRadius: radius.md,
          paddingLeft: spacing['3'],
          paddingRight: spacing['1'],
          minHeight: multiline ? 104 : 48,
        }}
      >
        <TextInput
          ref={inputRef}
          value={value}
          onChangeText={onChangeText}
          placeholder={placeholder}
          placeholderTextColor={colors.textMuted}
          secureTextEntry={secure && !revealed}
          multiline={multiline}
          autoFocus={autoFocus}
          returnKeyType={returnKeyType}
          onSubmitEditing={onSubmitEditing}
          keyboardType={keyboardType}
          autoCapitalize={autoCapitalize}
          autoCorrect={false}
          autoComplete={secure ? 'off' : undefined}
          importantForAutofill={secure ? 'no' : 'auto'}
          textContentType={secure ? 'none' : undefined}
          accessibilityLabel={accessibilityLabel ?? label}
          onFocus={() => setFocused(true)}
          onBlur={() => setFocused(false)}
          style={{
            flex: 1,
            color: colors.text,
            paddingVertical: multiline ? spacing['3'] : spacing['2'],
            paddingHorizontal: 0,
            minHeight: multiline ? 96 : 46,
            fontSize: fontSize.base,
            fontFamily: monospace ? MONO_FONT : undefined,
            textAlignVertical: multiline ? 'top' : 'center',
          }}
        />

        {secure ? (
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={revealed ? '隐藏密码' : '显示密码'}
            onPress={() => setRevealed((v) => !v)}
            android_ripple={{ color: colors.ripple, borderless: true }}
            style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
          >
            <Icon name={revealed ? 'eye-off' : 'eye'} size={20} color={colors.textSecondary} />
          </Pressable>
        ) : null}

        {clearable && value.length > 0 ? (
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`清除${label}`}
            onPress={onClear ?? (() => onChangeText(''))}
            android_ripple={{ color: colors.ripple, borderless: true }}
            style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
          >
            <Icon name="x" size={18} color={colors.textMuted} />
          </Pressable>
        ) : null}

        {rightAction ? (
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={rightAction.label}
            onPress={rightAction.onPress}
            android_ripple={{ color: colors.ripple }}
            style={{
              minWidth: 48,
              height: 48,
              paddingHorizontal: spacing['2'],
              flexDirection: 'row',
              alignItems: 'center',
              justifyContent: 'center',
              gap: 4,
              borderRadius: radius.sm,
            }}
          >
            {rightAction.icon ? <Icon name={rightAction.icon} size={18} color={colors.action} /> : null}
            <Text style={{ color: colors.action, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
              {rightAction.label}
            </Text>
          </Pressable>
        ) : null}
      </View>

      {error ? (
        <Text
          accessibilityLiveRegion="assertive"
          style={{ color: colors.danger, fontSize: fontSize.xs, marginTop: spacing['1'] }}
        >
          {error}
        </Text>
      ) : null}
    </View>
  );
}

export function SwitchRow({
  label,
  note,
  value,
  onValueChange,
  disabled = false,
  tone = 'primary',
  topDivider = false,
  icon,
}: {
  readonly label: string;
  readonly note?: string;
  readonly value: boolean;
  readonly onValueChange: (next: boolean) => void;
  readonly disabled?: boolean;
  readonly tone?: 'primary' | 'warning';
  readonly topDivider?: boolean;
  readonly icon?: IconName;
}): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  return (
    <Pressable
      accessibilityRole="switch"
      accessibilityLabel={label}
      accessibilityHint={note}
      accessibilityState={{ checked: value, disabled }}
      disabled={disabled}
      onPress={() => onValueChange(!value)}
      style={({ pressed }) => ({
        flexDirection: 'row',
        alignItems: 'center',
        justifyContent: 'space-between',
        minHeight: 52,
        paddingVertical: spacing['2'],
        paddingHorizontal: spacing['1'],
        gap: spacing['3'],
        borderRadius: radius.md,
        backgroundColor: pressed ? colors.surfacePressed : 'transparent',
        ...(topDivider ? { borderTopWidth: 1, borderTopColor: colors.border } : {}),
      })}
    >
      {icon ? <Icon name={icon} size={20} color={tone === 'warning' ? colors.warning : colors.textSecondary} /> : null}
      <View style={{ flex: 1 }}>
        <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
          {label}
        </Text>
        {note ? (
          <Text
            style={{
              color: tone === 'warning' ? colors.warning : colors.textMuted,
              fontSize: fontSize.xs,
              marginTop: 2,
            }}
          >
            {note}
          </Text>
        ) : null}
      </View>
      <View pointerEvents="none">
        <Switch
          disabled={disabled}
          value={value}
          thumbColor={colors.switchThumb}
          trackColor={{ false: colors.borderStrong, true: tone === 'warning' ? colors.warning : colors.action }}
        />
      </View>
    </Pressable>
  );
}

export function SectionHeader({
  title,
  right,
  actionLabel,
  onAction,
}: {
  readonly title: string;
  readonly right?: React.ReactNode;
  readonly actionLabel?: string;
  readonly onAction?: () => void;
}): React.JSX.Element {
  const { colors, fontSize, fontWeight, spacing } = useTheme();
  return (
    <View
      style={{
        flexDirection: 'row',
        justifyContent: 'space-between',
        alignItems: 'center',
        marginBottom: spacing['2'],
        gap: spacing['2'],
      }}
    >
      <Text
        numberOfLines={1}
        style={{
          color: colors.textMuted,
          fontSize: fontSize.xs,
          fontWeight: fontWeight.semibold,
          letterSpacing: 0.5,
          flexShrink: 1,
        }}
      >
        {title}
      </Text>
      {right ? (
        <View style={{ flexShrink: 0 }}>{right}</View>
      ) : actionLabel && onAction ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={actionLabel}
          onPress={onAction}
          hitSlop={10}
          style={{ minHeight: 36, justifyContent: 'center' }}
        >
          <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
            {actionLabel}
          </Text>
        </Pressable>
      ) : null}
    </View>
  );
}

export function EmptyState({
  iconNode,
  symbol,
  title,
  description,
  primaryLabel,
  onPrimary,
  secondaryLabel,
  onSecondary,
}: {
  readonly iconNode?: React.ReactNode;
  readonly symbol?: string;
  readonly title: string;
  readonly description?: string;
  readonly primaryLabel?: string;
  readonly onPrimary?: () => void;
  readonly secondaryLabel?: string;
  readonly onSecondary?: () => void;
}): React.JSX.Element {
  const { colors, radius, spacing, fontSize, fontWeight } = useTheme();
  return (
    <View style={{ alignItems: 'center', paddingVertical: spacing['8'], paddingHorizontal: spacing['4'] }}>
      {iconNode ? (
        <View style={{ marginBottom: spacing['4'] }}>{iconNode}</View>
      ) : symbol ? (
        <View
          style={{
            width: 56,
            height: 56,
            borderRadius: radius.full,
            backgroundColor: colors.actionSubtle,
            alignItems: 'center',
            justifyContent: 'center',
            marginBottom: spacing['4'],
          }}
        >
          <Text style={{ color: colors.actionSubtleText, fontSize: fontSize.xl, fontWeight: fontWeight.semibold }}>
            {symbol}
          </Text>
        </View>
      ) : null}
      <Text
        style={{
          color: colors.text,
          fontSize: fontSize.lg,
          fontWeight: fontWeight.semibold,
          textAlign: 'center',
          marginBottom: description ? spacing['2'] : spacing['6'],
        }}
      >
        {title}
      </Text>
      {description ? (
        <Text
          style={{
            color: colors.textSecondary,
            fontSize: fontSize.sm,
            textAlign: 'center',
            lineHeight: 20,
            maxWidth: 300,
            marginBottom: spacing['6'],
          }}
        >
          {description}
        </Text>
      ) : null}
      {primaryLabel && onPrimary ? (
        <Button label={primaryLabel} onPress={onPrimary} style={{ minWidth: 200 }} />
      ) : null}
      {secondaryLabel && onSecondary ? (
        <Button label={secondaryLabel} variant="ghost" onPress={onSecondary} style={{ marginTop: spacing['2'] }} />
      ) : null}
    </View>
  );
}

export function SegmentTabs<T extends string>({
  items,
  active,
  onChange,
}: {
  readonly items: ReadonlyArray<{ readonly key: T; readonly label: string; readonly icon?: IconName }>;
  readonly active: T;
  readonly onChange: (key: T) => void;
}): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  return (
    <View
      accessibilityRole="tablist"
      style={{
        flexDirection: 'row',
        backgroundColor: colors.surfaceSunken,
        borderRadius: radius.md,
        padding: spacing['1'],
        gap: spacing['1'],
      }}
    >
      {items.map((item) => {
        const selected = item.key === active;
        return (
          <Pressable
            key={item.key}
            accessibilityRole="tab"
            accessibilityLabel={item.label}
            accessibilityState={{ selected }}
            onPress={() => onChange(item.key)}
            hitSlop={{ top: 2, bottom: 2 }}
            style={{
              flex: 1,
              minHeight: 44,
              borderRadius: radius.sm,
              backgroundColor: selected ? colors.surface : 'transparent',
              alignItems: 'center',
              justifyContent: 'center',
              paddingHorizontal: spacing['2'],
              flexDirection: 'row',
              gap: spacing['1'],
            }}
          >
            {item.icon ? (
              <Icon name={item.icon} size={16} color={selected ? colors.text : colors.textMuted} />
            ) : null}
            <Text
              numberOfLines={1}
              maxFontSizeMultiplier={1.25}
              style={{
                color: selected ? colors.text : colors.textMuted,
                fontSize: fontSize.sm,
                fontWeight: selected ? fontWeight.semibold : fontWeight.regular,
              }}
            >
              {item.label}
            </Text>
          </Pressable>
        );
      })}
    </View>
  );
}

export type TextInputHandle = React.ComponentRef<typeof TextInput>;

export function SearchBar({
  value,
  onChangeText,
  placeholder = '搜索',
  autoFocus = false,
  inputRef,
}: {
  readonly value: string;
  readonly onChangeText: (text: string) => void;
  readonly placeholder?: string;
  readonly autoFocus?: boolean;
  readonly inputRef?: React.RefObject<TextInputHandle | null>;
}): React.JSX.Element {
  const { colors, radius, fontSize, spacing } = useTheme();
  const [focused, setFocused] = useState(false);

  return (
    <View
      style={{
        flexDirection: 'row',
        alignItems: 'center',
        backgroundColor: focused ? colors.focusRingBg : colors.surface,
        borderColor: focused ? colors.focusRing : colors.borderSubtle,
        borderWidth: focused ? 2 : 1,
        borderRadius: radius.md,
        paddingLeft: spacing['3'],
        paddingRight: spacing['1'],
        minHeight: 48,
        gap: spacing['2'],
      }}
    >
      <Icon name="search" size={20} color={colors.textMuted} />
      <TextInput
        ref={inputRef}
        value={value}
        onChangeText={onChangeText}
        placeholder={placeholder}
        placeholderTextColor={colors.textMuted}
        autoFocus={autoFocus}
        autoCorrect={false}
        returnKeyType="search"
        accessibilityLabel="搜索密码库"
        onFocus={() => setFocused(true)}
        onBlur={() => setFocused(false)}
        style={{
          flex: 1,
          color: colors.text,
          fontSize: fontSize.base,
          paddingVertical: spacing['2'],
          minHeight: 44,
        }}
      />
      {value.length > 0 ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="清除搜索"
          onPress={() => onChangeText('')}
          android_ripple={{ color: colors.ripple, borderless: true }}
          style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
        >
          <Icon name="x" size={18} color={colors.textMuted} />
        </Pressable>
      ) : null}
    </View>
  );
}

export function FilterChip({
  label,
  selected = false,
  onPress,
  icon,
  showCheck = false,
  accessibilityLabel,
}: {
  readonly label: string;
  readonly selected?: boolean;
  readonly onPress: () => void;
  readonly icon?: IconName;
  readonly showCheck?: boolean;
  readonly accessibilityLabel?: string;
}): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  const fg = selected ? colors.actionText : colors.textSecondary;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel ?? label}
      accessibilityState={{ selected }}
      onPress={onPress}
      hitSlop={{ top: 4, bottom: 4, left: 2, right: 2 }}
      android_ripple={{ color: colors.ripple }}
      style={({ pressed }) => ({
        minHeight: 36,
        flexDirection: 'row',
        alignItems: 'center',
        gap: spacing['1'],
        backgroundColor: selected ? colors.action : pressed ? colors.surfacePressed : colors.surface,
        borderWidth: selected ? 0 : 1,
        borderColor: colors.borderSubtle,
        borderRadius: radius.full,
        paddingHorizontal: spacing['3'],
        justifyContent: 'center',
      })}
    >
      {showCheck && selected ? <Icon name="check" size={14} color={fg} /> : null}
      {icon ? <Icon name={icon} size={16} color={fg} /> : null}
      <Text
        numberOfLines={1}
        maxFontSizeMultiplier={1.25}
        style={{
          color: fg,
          fontSize: fontSize.xs,
          fontWeight: fontWeight.semibold,
          fontVariant: ['tabular-nums'],
        }}
      >
        {label}
      </Text>
    </Pressable>
  );
}
