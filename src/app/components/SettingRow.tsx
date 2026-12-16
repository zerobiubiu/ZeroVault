/**
 * 设置页行原语：
 * - SettingRow：统一「图标 + 标题 + 现状副文 + 右箭头/自定义右侧」，整行 56dp 触控热区；
 * - BottomsheetOptionPicker：BottomSheet 单选行（52dp 热区 + 选中勾选，推荐标签独立呈现）。
 */
import React from 'react';
import { Pressable, Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { Badge } from './Primitives';
import { Icon, type IconName } from './Icon';

export function SettingRow({
  icon,
  title,
  subtitle,
  right,
  onPress,
}: {
  readonly icon?: IconName;
  readonly title: string;
  readonly subtitle?: string;
  readonly right?: React.ReactNode;
  readonly onPress?: () => void;
}): React.JSX.Element {
  const { colors, radius, spacing, fontSize, fontWeight } = useTheme();
  const content = (
    <View
      style={{
        flexDirection: 'row',
        alignItems: 'center',
        gap: spacing['3'],
        minHeight: 56,
        paddingVertical: spacing['2'],
      }}
    >
      {icon ? <Icon name={icon} size={20} color={colors.textSecondary} /> : null}
      <View style={{ flex: 1, minWidth: 0 }}>
        <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>{title}</Text>
        {subtitle ? (
          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: spacing['1'] }}>{subtitle}</Text>
        ) : null}
      </View>
      {right}
      {onPress ? <Icon name="chevron-right" size={18} color={colors.textMuted} /> : null}
    </View>
  );

  if (!onPress) return content;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`${title}${subtitle ? `，${subtitle}` : ''}`}
      onPress={onPress}
      android_ripple={{ color: colors.ripple }}
      style={{ borderRadius: radius.md }}
    >
      {content}
    </Pressable>
  );
}

export function BottomsheetOptionPicker({
  label,
  selected,
  onPress,
}: {
  readonly label: string;
  readonly selected: boolean;
  readonly onPress: () => void;
}): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  const recommended = label.includes('推荐');
  const displayLabel = label.replace('（推荐）', '');
  return (
    <Pressable
      accessibilityRole="radio"
      accessibilityLabel={displayLabel}
      accessibilityState={{ selected, checked: selected }}
      onPress={onPress}
      android_ripple={{ color: colors.ripple }}
      style={{
        minHeight: 52,
        flexDirection: 'row',
        alignItems: 'center',
        gap: spacing['3'],
        paddingHorizontal: spacing['3'],
        borderRadius: radius.md,
        backgroundColor: selected ? colors.actionSubtle : colors.surface,
        borderWidth: 1,
        borderColor: selected ? colors.action : colors.borderSubtle,
      }}
    >
      <Text
        style={{
          flex: 1,
          color: selected ? colors.actionSubtleText : colors.text,
          fontSize: fontSize.base,
          fontWeight: selected ? fontWeight.semibold : fontWeight.regular,
        }}
      >
        {displayLabel}
      </Text>
      {recommended ? <Badge label="推荐" tone="primary" /> : null}
      {selected ? <Icon name="check" size={18} color={colors.actionSubtleText} /> : null}
    </Pressable>
  );
}
