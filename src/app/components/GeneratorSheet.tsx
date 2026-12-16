/**
 * 内嵌密码生成器 Bottom Sheet（编辑页专用）：
 * - 复用共享 PasswordGeneratorPanel，同步持久化 generatorPrefs；
 * - 点击「填入密码」才正式替换原有密码，避免误覆导致数据丢失。
 */
import React, { useEffect, useRef, useState } from 'react';
import { View } from 'react-native';
import { useTheme } from '../../theme';
import { BottomSheet } from './BottomSheet';
import { PasswordGeneratorPanel, type PasswordGeneratorPanelHandle } from './PasswordGeneratorPanel';
import { Button } from './Primitives';

export function GeneratorSheet({
  visible,
  onClose,
  onApply,
}: {
  readonly visible: boolean;
  readonly onClose: () => void;
  readonly onApply: (password: string) => void;
}): React.JSX.Element {
  const { spacing } = useTheme();
  const panelRef = useRef<PasswordGeneratorPanelHandle | null>(null);
  const [generated, setGenerated] = useState('');
  const [refreshNonce, setRefreshNonce] = useState(0);

  useEffect(() => {
    if (visible) setRefreshNonce((n) => n + 1);
  }, [visible]);

  return (
    <BottomSheet
      visible={visible}
      onClose={onClose}
      title="生成密码"
      footer={
        <View style={{ flexDirection: 'row', gap: spacing['2'] }}>
          <Button
            label="换一个"
            variant="secondary"
            leftIcon="refresh"
            onPress={() => panelRef.current?.regenerate()}
            style={{ flex: 1 }}
          />
          <Button
            label="填入密码"
            leftIcon="check"
            onPress={() => {
              const value = panelRef.current?.getCurrentValue() || generated;
              onApply(value);
              onClose();
            }}
            style={{ flex: 1 }}
          />
        </View>
      }
    >
      <PasswordGeneratorPanel
        ref={panelRef}
        variant="sheet"
        refreshNonce={refreshNonce}
        onGeneratedChange={setGenerated}
      />
    </BottomSheet>
  );
}
