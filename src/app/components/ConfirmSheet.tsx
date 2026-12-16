/**
 * 统一安全二次确认抽屉（ConfirmSheet）：
 * - 基于宿主视图树内嵌 BottomSheet 实现，100% 受 FLAG_SECURE 保护；
 * - 替代系统原生 Alert.alert，消除深浅色与安全窗口割裂；
 * - 遵循操作金字塔：至多 1 个主确认按钮（常规或危险态）+ 次级取消按钮。
 */
import React from 'react';
import { Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { BottomSheet } from './BottomSheet';
import { type IconName } from './Icon';
import { AlertBanner, Button } from './Primitives';

export interface ConfirmSheetProps {
  readonly visible: boolean;
  readonly title: string;
  readonly subtitle?: string;
  readonly message: string;
  readonly confirmLabel: string;
  readonly cancelLabel?: string;
  readonly confirmIcon?: IconName;
  readonly destructive?: boolean;
  readonly loading?: boolean;
  readonly onConfirm: () => void;
  readonly onCancel: () => void;
}

export function ConfirmSheet({
  visible,
  title,
  subtitle,
  message,
  confirmLabel,
  cancelLabel = '取消',
  confirmIcon,
  destructive = false,
  loading = false,
  onConfirm,
  onCancel,
}: ConfirmSheetProps): React.JSX.Element {
  const { colors, spacing, fontSize } = useTheme();

  return (
    <BottomSheet visible={visible} onClose={onCancel} title={title} subtitle={subtitle}>
      {destructive ? (
        <AlertBanner title="请确认不可逆操作" message={message} tone="danger" />
      ) : (
        <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm, lineHeight: 22 }}>
          {message}
        </Text>
      )}
      <View style={{ gap: spacing['2'], marginTop: spacing['1'] }}>
        <Button
          label={confirmLabel}
          variant={destructive ? 'danger' : 'primary'}
          leftIcon={confirmIcon}
          loading={loading}
          onPress={onConfirm}
        />
        <Button label={cancelLabel} variant="secondary" disabled={loading} onPress={onCancel} />
      </View>
    </BottomSheet>
  );
}
