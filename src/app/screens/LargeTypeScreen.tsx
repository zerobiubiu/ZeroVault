/**
 * 全屏大字分色密码页（LargeTypeScreen）：
 * - 密码按 4 字符一组排布并标注字符位序，syntaxLetter/syntaxDigit/syntaxSymbol 语义分色 + 底部图例；
 * - 30 秒自动关闭保护并实时显示倒计时；位于宿主视图树内，完整受 FLAG_SECURE 保护。
 */
import React, { useEffect, useMemo, useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { AlertBanner, Button } from '../components/Primitives';
import { Icon } from '../components/Icon';
import { PasswordText } from '../components/PasswordText';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { useVaultCoordinator } from '../state/VaultCoordinator';

const AUTO_CLOSE_SECONDS = 30;

export function LargeTypeScreen({
  entryId,
  onClose,
}: {
  readonly entryId: string;
  readonly onClose: () => void;
}): React.JSX.Element {
  const { colors, spacing, fontSize, radius } = useTheme();
  const insets = useSafeInsets();
  const { vaultRevision, getEntryDetail, readEntryField, copySensitive } = useVaultCoordinator();
  const [remaining, setRemaining] = useState(AUTO_CLOSE_SECONDS);

  const detail = useMemo(() => {
    void vaultRevision;
    try {
      return getEntryDetail(entryId);
    } catch {
      return null;
    }
  }, [entryId, getEntryDetail, vaultRevision]);

  useEffect(() => {
    const timer = setInterval(() => {
      setRemaining((prev) => {
        if (prev <= 1) {
          clearInterval(timer);
          onClose();
          return 0;
        }
        return prev - 1;
      });
    }, 1000);
    return () => clearInterval(timer);
  }, [onClose]);

  const password = detail?.hasPassword ? readEntryField(detail.id, 'Password') : '';

  const legend = [
    { label: '字母', color: colors.syntaxLetter },
    { label: '数字', color: colors.syntaxDigit },
    { label: '符号', color: colors.syntaxSymbol },
  ];

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title={detail?.title || '密码'}
        subtitle={`${remaining}s 后自动关闭`}
        right={
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="关闭大字模式"
            onPress={onClose}
            android_ripple={{ color: colors.ripple, borderless: true }}
            style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
          >
            <Icon name="x" size={22} color={colors.text} />
          </Pressable>
        }
      />

      <ScrollView
        contentContainerStyle={{
          flexGrow: 1,
          justifyContent: 'center',
          padding: spacing['5'] + Math.max(insets.left, insets.right),
        }}
      >
        <ContentFrame style={{ gap: spacing['6'] }}>
          {!detail ? (
            <AlertBanner title="条目不存在" message="该条目已删除或被远端同步移除。" tone="warning" />
          ) : !detail.hasPassword ? (
            <AlertBanner title="未设置密码" message="该条目没有可显示的密码。" tone="info" />
          ) : (
            <View
              style={{
                backgroundColor: colors.surface,
                borderWidth: 1,
                borderColor: colors.borderSubtle,
                borderRadius: radius.xl,
                padding: spacing['5'],
                gap: spacing['5'],
              }}
            >
              <PasswordText
                value={password}
                size={fontSize['4xl']}
                groupSize={4}
                showIndex
                selectable
              />

              <View
                style={{
                  flexDirection: 'row',
                  flexWrap: 'wrap',
                  gap: spacing['4'],
                  borderTopWidth: 1,
                  borderTopColor: colors.borderSubtle,
                  paddingTop: spacing['4'],
                }}
              >
                {legend.map((item) => (
                  <View key={item.label} style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                    <View
                      style={{
                        width: 10,
                        height: 10,
                        borderRadius: 5,
                        backgroundColor: item.color,
                        borderWidth: 1,
                        borderColor: colors.borderStrong,
                      }}
                    />
                    <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm }}>{item.label}</Text>
                  </View>
                ))}
              </View>
            </View>
          )}

          {detail?.hasPassword ? (
            <Button
              label="复制密码"
              leftIcon="copy"
              onPress={() => copySensitive(password, '密码')}
            />
          ) : null}
        </ContentFrame>
      </ScrollView>
    </View>
  );
}
