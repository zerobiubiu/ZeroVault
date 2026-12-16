/**
 * 密码语义分色文本（现代密码管理器标配）：
 * - 字母沿用主文本色，数字使用 syntaxDigit，符号使用 syntaxSymbol（均通过 WCAG AA 校验）；
 * - 等宽字体 + tabular-nums，消除 0/O、1/l/I 视觉歧义；
 * - 支持单行/多行与「全屏大字分块编号」两种排布。
 */
import React from 'react';
import { Platform, Text, View, type StyleProp, type TextStyle, type ViewStyle } from 'react-native';
import { useTheme } from '../../theme';

export const MONO_FONT = Platform.select({ android: 'monospace', ios: 'Menlo', default: 'monospace' });

export type PasswordCharKind = 'letter' | 'digit' | 'symbol';

export function classifyPasswordChar(ch: string): PasswordCharKind {
  if (/\d/.test(ch)) return 'digit';
  if (/[^a-zA-Z0-9\s]/.test(ch)) return 'symbol';
  return 'letter';
}

export interface PasswordTextProps {
  readonly value: string;
  readonly size?: number;
  readonly selectable?: boolean;
  readonly style?: StyleProp<TextStyle>;
  /** 每 N 个字符分组并标注字符位序（全屏大字模式） */
  readonly groupSize?: number;
  readonly showIndex?: boolean;
  readonly containerStyle?: StyleProp<ViewStyle>;
}

export function PasswordText({
  value,
  size = 16,
  selectable = false,
  style,
  groupSize,
  showIndex = false,
  containerStyle,
}: PasswordTextProps): React.JSX.Element {
  const { colors, fontSize, fontWeight, spacing } = useTheme();

  const colorFor = (ch: string): string => {
    const kind = classifyPasswordChar(ch);
    if (kind === 'digit') return colors.syntaxDigit;
    if (kind === 'symbol') return colors.syntaxSymbol;
    return colors.syntaxLetter;
  };

  if (!groupSize) {
    return (
      <Text
        selectable={selectable}
        style={[
          {
            color: colors.syntaxLetter,
            fontSize: size,
            fontFamily: MONO_FONT,
            fontWeight: fontWeight.semibold,
            letterSpacing: 0.5,
            fontVariant: ['tabular-nums'],
          },
          style,
        ]}
      >
        {Array.from(value).map((ch, idx) => (
          <Text key={`${idx}-${ch}`} style={{ color: colorFor(ch) }}>
            {ch}
          </Text>
        ))}
      </Text>
    );
  }

  const groups: string[][] = [];
  const chars = Array.from(value);
  for (let i = 0; i < chars.length; i += groupSize) {
    groups.push(chars.slice(i, i + groupSize));
  }

  return (
    <View
      accessible
      accessibilityLabel="密码明文分块显示"
      style={[
        {
          flexDirection: 'row',
          flexWrap: 'wrap',
          rowGap: spacing['4'],
          columnGap: spacing['4'],
          alignItems: 'flex-start',
        },
        containerStyle,
      ]}
    >
      {groups.map((group, groupIdx) => (
        <View key={groupIdx} style={{ flexDirection: 'row', gap: spacing['1'] }}>
          {group.map((ch, charIdx) => {
            const absoluteIndex = groupIdx * groupSize + charIdx + 1;
            return (
              <View key={absoluteIndex} style={{ alignItems: 'center', minWidth: Math.round(size * 0.72) }}>
                {showIndex ? (
                  <Text
                    style={{
                      color: colors.textMuted,
                      fontSize: fontSize.xs,
                      fontFamily: MONO_FONT,
                      fontVariant: ['tabular-nums'],
                      marginBottom: spacing['1'],
                    }}
                  >
                    {absoluteIndex}
                  </Text>
                ) : null}
                <Text
                  selectable={selectable}
                  style={{
                    color: colorFor(ch),
                    fontSize: size,
                    lineHeight: Math.round(size * 1.25),
                    fontFamily: MONO_FONT,
                    fontWeight: fontWeight.semibold,
                    fontVariant: ['tabular-nums'],
                  }}
                >
                  {ch}
                </Text>
              </View>
            );
          })}
        </View>
      ))}
    </View>
  );
}
