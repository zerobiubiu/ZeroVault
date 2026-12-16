/**
 * 强密码与易记词组生成器页（GeneratorScreen）：
 * 复用共享 PasswordGeneratorPanel，与编辑页内嵌抽屉完全同步持久化偏好。
 */
import React from 'react';
import { ScrollView, View } from 'react-native';
import { useTheme } from '../../theme';
import { PasswordGeneratorPanel } from '../components/PasswordGeneratorPanel';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';

export function GeneratorScreen({
  onCreateEntryWithPassword,
}: {
  readonly onCreateEntryWithPassword: (password: string) => void;
}): React.JSX.Element {
  const { colors, spacing } = useTheme();
  const insets = useSafeInsets();

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader title="生成器" />

      <ScrollView
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'],
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
      >
        <ContentFrame>
          <PasswordGeneratorPanel variant="screen" onCreateEntryWithPassword={onCreateEntryWithPassword} />
        </ContentFrame>
      </ScrollView>
    </View>
  );
}
