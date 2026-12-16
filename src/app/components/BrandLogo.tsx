/**
 * ZeroVault App 内同源几何盾锁 BrandLogo（与 Android 桌面 Adaptive Icon 完全同源）。
 * 全量消费主题语义令牌，深浅色自动协调描边与填充，零外部图片依赖。
 */
import React from 'react';
import { Text, View } from 'react-native';
import { useTheme } from '../../theme';

export function BrandLogo({ size = 56 }: { readonly size?: number }): React.JSX.Element {
  const { colors, isDark } = useTheme();
  const outerRadius = Math.round(size * 0.26);
  const innerSize = Math.round(size * 0.64);
  const innerRadius = Math.round(innerSize * 0.24);
  const dotSize = Math.max(4, Math.round(size * 0.1));
  const innerBg = isDark ? colors.background : colors.actionSubtleText;
  const innerBorder = isDark ? colors.text : colors.surface;
  const glyphColor = isDark ? colors.action : colors.actionSubtle;

  return (
    <View
      accessibilityLabel="ZeroVault 徽标"
      style={{
        width: size,
        height: size,
        borderRadius: outerRadius,
        backgroundColor: colors.action,
        alignItems: 'center',
        justifyContent: 'center',
        borderWidth: Math.max(1.5, size * 0.03),
        borderColor: colors.actionPressed,
      }}
    >
      {/* 内盾牌壳体 */}
      <View
        style={{
          width: innerSize,
          height: Math.round(innerSize * 1.06),
          borderTopLeftRadius: innerRadius,
          borderTopRightRadius: innerRadius,
          borderBottomLeftRadius: Math.round(innerSize * 0.48),
          borderBottomRightRadius: Math.round(innerSize * 0.48),
          backgroundColor: innerBg,
          borderWidth: Math.max(2, Math.round(size * 0.055)),
          borderColor: innerBorder,
          alignItems: 'center',
          justifyContent: 'center',
        }}
      >
        <Text
          allowFontScaling={false}
          style={{
            color: glyphColor,
            fontSize: Math.round(size * 0.34),
            fontWeight: '600',
            lineHeight: Math.round(size * 0.38),
            includeFontPadding: false,
          }}
        >
          Z
        </Text>
        <View
          style={{
            position: 'absolute',
            width: dotSize,
            height: dotSize,
            borderRadius: dotSize / 2,
            backgroundColor: innerBorder,
          }}
        />
      </View>
    </View>
  );
}
