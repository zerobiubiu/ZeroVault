/**
 * 密码强度可视化仪表：
 * - 五段进度条 + 人话等级（如「极强 · 离线暴力破解需数百年」）；
 * - 熵值以次级胶囊呈现（tabular-nums 等宽数字，避免跳动）；
 * - 纯语义色 + 文本等级双重信号。
 */
import React from 'react';
import { Text, View } from 'react-native';
import { evaluatePasswordStrength, type PasswordStrengthReport } from '../../security';
import { useTheme } from '../../theme';

const CRACK_TIME_TEXT: Record<PasswordStrengthReport['level'], string> = {
  'very-weak': '离线暴力破解瞬间攻破',
  weak: '离线暴力破解需数分钟',
  fair: '离线暴力破解需数月',
  strong: '离线暴力破解需数十年',
  'very-strong': '离线暴力破解需数百年',
};

export function StrengthMeter({
  password,
  overrideReport,
}: {
  readonly password: string;
  readonly overrideReport?: PasswordStrengthReport;
}): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  const report = overrideReport ?? evaluatePasswordStrength(password);
  const activeSegments =
    report.level === 'very-weak'
      ? 1
      : report.level === 'weak'
        ? 2
        : report.level === 'fair'
          ? 3
          : report.level === 'strong'
            ? 4
            : 5;

  const toneColor =
    report.level === 'very-weak' || report.level === 'weak'
      ? colors.danger
      : report.level === 'fair'
        ? colors.warning
        : colors.success;

  const hasValue = password.length > 0;

  return (
    <View
      accessible
      accessibilityLabel={
        hasValue ? `${report.label}，${CRACK_TIME_TEXT[report.level]}` : report.label
      }
    >
      <View style={{ flexDirection: 'row', gap: spacing['1'] }}>
        {[1, 2, 3, 4, 5].map((idx) => (
          <View
            key={idx}
            style={{
              flex: 1,
              height: 4,
              borderRadius: radius.full,
              backgroundColor: idx <= activeSegments && hasValue ? toneColor : colors.surfaceSunken,
            }}
          />
        ))}
      </View>
      <View
        style={{
          flexDirection: 'row',
          justifyContent: 'space-between',
          alignItems: 'center',
          marginTop: spacing['2'],
          gap: spacing['2'],
        }}
      >
        <Text
          style={{
            flex: 1,
            color: hasValue ? toneColor : colors.textMuted,
            fontSize: fontSize.xs,
            fontWeight: fontWeight.semibold,
          }}
        >
          {hasValue ? `${report.label} · ${CRACK_TIME_TEXT[report.level]}` : report.label}
        </Text>
        <View
          style={{
            backgroundColor: colors.surfaceSunken,
            borderRadius: radius.full,
            paddingHorizontal: spacing['2'],
            paddingVertical: spacing['1'],
          }}
        >
          <Text
            style={{
              color: colors.textMuted,
              fontSize: fontSize.xs,
              fontVariant: ['tabular-nums'],
            }}
          >
            {report.entropyBits} bits
          </Text>
        </View>
      </View>
      {report.warnings.length > 0 && hasValue ? (
        <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: spacing['1'] }}>
          {report.warnings[0]}
        </Text>
      ) : null}
    </View>
  );
}
