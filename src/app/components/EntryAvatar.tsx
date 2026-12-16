/**
 * 条目确定性柔和头像：
 * - 优先使用 KeePass 标准 iconId 语义矢量图标；
 * - 无特殊图标时按标题/域名哈希映射到 6 组低饱和色板 + 规范化首字母；
 * - 过期条目叠加清晰状态角标（不依赖颜色单一通道）。
 */
import React from 'react';
import { Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { Icon, keePassIconName, type IconName } from './Icon';

export function hashString(input: string): number {
  let hash = 2166136261;
  for (let i = 0; i < input.length; i++) {
    hash ^= input.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  return hash >>> 0;
}

export function avatarSwatchIndex(input: string, paletteSize: number): number {
  if (paletteSize <= 0) return 0;
  return hashString(input) % paletteSize;
}

function fallbackGlyph(title: string, url: string): string {
  const trimmed = title.trim();
  if (trimmed.length > 0) return Array.from(trimmed)[0]!.toUpperCase();
  const cleanedUrl = url.replace(/^[a-z]+:\/\//i, '').replace(/^www\./i, '').trim();
  if (cleanedUrl.length > 0) return Array.from(cleanedUrl)[0]!.toUpperCase();
  return '?';
}

export interface EntryAvatarProps {
  readonly title: string;
  readonly url?: string;
  readonly iconId?: number;
  readonly size?: number;
  readonly expired?: boolean;
  /** 覆盖图标（例如详情页操作或特殊语义场合） */
  readonly iconOverride?: IconName;
}

export function EntryAvatar({
  title,
  url = '',
  iconId = 0,
  size = 44,
  expired = false,
  iconOverride,
}: EntryAvatarProps): React.JSX.Element {
  const { colors, avatarPalette, radius, fontSize, fontWeight } = useTheme();
  const seed = `${title.trim().toLowerCase()}|${url.trim().toLowerCase()}`;
  const swatch = avatarPalette[avatarSwatchIndex(seed, avatarPalette.length)] ?? avatarPalette[0]!;
  const iconName = iconOverride ?? keePassIconName(iconId);
  const glyph = fallbackGlyph(title, url);
  const cornerSize = Math.max(16, Math.round(size * 0.36));

  return (
    <View
      style={{
        width: size,
        height: size,
        borderRadius: radius.md,
        backgroundColor: swatch.bg,
        alignItems: 'center',
        justifyContent: 'center',
        flexShrink: 0,
      }}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
    >
      {iconName ? (
        <Icon name={iconName} size={Math.round(size * 0.52)} color={swatch.fg} />
      ) : (
        <Text
          allowFontScaling={false}
          style={{
            color: swatch.fg,
            fontSize: Math.round(size * 0.42),
            fontWeight: fontWeight.semibold,
            includeFontPadding: false,
          }}
        >
          {glyph}
        </Text>
      )}
      {expired ? (
        <View
          style={{
            position: 'absolute',
            right: -4,
            top: -4,
            minWidth: cornerSize,
            height: cornerSize,
            borderRadius: cornerSize / 2,
            backgroundColor: colors.danger,
            alignItems: 'center',
            justifyContent: 'center',
            paddingHorizontal: 2,
          }}
        >
          <Text
            allowFontScaling={false}
            style={{
              color: colors.dangerText,
              fontSize: fontSize.xs,
              fontWeight: fontWeight.semibold,
              includeFontPadding: false,
            }}
          >
            !
          </Text>
        </View>
      ) : null}
    </View>
  );
}
