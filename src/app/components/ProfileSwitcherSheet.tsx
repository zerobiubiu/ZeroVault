/**
 * 多密码库快切 Bottom Sheet（解锁门户与列表页共用）：
 * - 纯化单库用户界面，多库用户点击库名即可切换、设为默认或添加新库；
 * - 位于宿主视图树内，完整受 FLAG_SECURE 保护。
 */
import React from 'react';
import { Pressable, Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { useVaultCoordinator } from '../state/VaultCoordinator';
import { BottomSheet } from './BottomSheet';
import { Icon } from './Icon';
import { Badge, Button } from './Primitives';

export function ProfileSwitcherSheet({
  visible,
  onClose,
  onAddVault,
}: {
  readonly visible: boolean;
  readonly onClose: () => void;
  readonly onAddVault: () => void;
}): React.JSX.Element {
  const { colors, radius, fontSize, fontWeight, spacing } = useTheme();
  const { profiles, activeProfile, defaultProfile, selectProfile, setDefaultProfile } = useVaultCoordinator();

  return (
    <BottomSheet visible={visible} onClose={onClose} title="切换密码库" subtitle={`共 ${profiles.length} 个密码库`}>
      {profiles.map((p) => {
        const isActive = p.id === activeProfile?.id;
        const isDefault = defaultProfile?.id === p.id;
        const sourceLabel =
          p.sourceKind === 'webdav'
            ? `WebDAV${p.keyFileSource.kind === 'webdav' ? ' · 远程密钥' : ''}`
            : `本地文件${p.keyFileSource.kind === 'local-saf' ? ' · 本地密钥' : ''}`;
        return (
          <View
            key={p.id}
            style={{
              flexDirection: 'row',
              alignItems: 'center',
              backgroundColor: isActive ? colors.actionSubtle : colors.surface,
              borderWidth: 1,
              borderColor: colors.borderSubtle,
              borderRadius: radius.md,
              paddingLeft: spacing['3'],
              paddingRight: spacing['1'],
              minHeight: 56,
              gap: spacing['2'],
            }}
          >
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={`切换到 ${p.name}`}
              accessibilityState={{ selected: isActive }}
              onPress={() => {
                selectProfile(p.id);
                onClose();
              }}
              style={{ flex: 1, minHeight: 56, flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}
            >
              <Icon
                name={p.sourceKind === 'webdav' ? 'cloud' : 'file'}
                size={20}
                color={isActive ? colors.actionSubtleText : colors.textSecondary}
              />
              <View style={{ flex: 1, minWidth: 0 }}>
                <Text
                  numberOfLines={1}
                  style={{
                    color: isActive ? colors.actionSubtleText : colors.text,
                    fontSize: fontSize.base,
                    fontWeight: fontWeight.semibold,
                  }}
                >
                  {p.name}
                </Text>
                <Text
                  numberOfLines={1}
                  style={{
                    color: isActive ? colors.actionSubtleText : colors.textMuted,
                    fontSize: fontSize.xs,
                    marginTop: 2,
                  }}
                >
                  {sourceLabel}
                </Text>
              </View>
              {isActive ? <Icon name="check" size={18} color={colors.actionSubtleText} /> : null}
            </Pressable>
            {isDefault ? (
              <View style={{ paddingRight: spacing['2'] }}>
                <Badge label="默认" tone="primary" />
              </View>
            ) : (
              <Button
                label="设为默认"
                variant="ghost"
                compact
                onPress={() => {
                  setDefaultProfile(p.id).catch(() => {});
                }}
              />
            )}
          </View>
        );
      })}

      <Button label="添加密码库" variant="secondary" leftIcon="plus" onPress={onAddVault} />
    </BottomSheet>
  );
}
