/**
 * 分组管理二级页（GroupManagerScreen）：
 * - 收编进统一路由栈，完整响应物理/手势返回与宿主 FLAG_SECURE；
 * - 支持选择父分组创建任意层级子分组、编辑名称与备注、移入回收站；所有交互满足 48dp 触控底线。
 */
import React, { useMemo, useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';
import { useTheme } from '../../theme';
import { BottomSheet } from '../components/BottomSheet';
import { ConfirmSheet } from '../components/ConfirmSheet';
import { Icon } from '../components/Icon';
import { AlertBanner, Button, FormField, SectionHeader, SurfaceCard } from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { useKeyboardPadding } from '../components/useKeyboardPadding';
import { useVaultCoordinator } from '../state/VaultCoordinator';

export function GroupManagerScreen({ onClose }: { readonly onClose: () => void }): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const { groups, securityPrefs, upsertGroup, deleteGroup, showToast } = useVaultCoordinator();
  const keyboardPadding = useKeyboardPadding();

  const isReadOnly = Boolean(securityPrefs.readOnlyMode);
  const rootGroup = useMemo(() => groups.find((g) => g.parentId === null && !g.isRecycleBin) ?? null, [groups]);

  const [newGroupName, setNewGroupName] = useState('');
  const [groupNotes, setGroupNotes] = useState('');
  const [parentId, setParentId] = useState<string | null>(() => rootGroup?.id ?? null);
  const [parentPickerOpen, setParentPickerOpen] = useState(false);
  const [editingGroupId, setEditingGroupId] = useState<string | null>(null);
  const [groupBusy, setGroupBusy] = useState(false);
  const [pendingDelete, setPendingDelete] = useState<{ id: string; name: string } | null>(null);
  const [deleteBusy, setDeleteBusy] = useState(false);

  const orderedGroups = useMemo(() => {
    const result: Array<{ group: (typeof groups)[number]; depth: number }> = [];
    const walk = (pid: string | null, depth: number) => {
      const children = groups
        .filter((g) => !g.isRecycleBin && g.parentId === pid)
        .sort((a, b) => a.name.localeCompare(b.name, 'zh-CN'));
      for (const g of children) {
        result.push({ group: g, depth });
        walk(g.id, depth + 1);
      }
    };
    walk(null, 0);
    return result;
  }, [groups]);

  const editableGroups = useMemo(
    () => orderedGroups.filter(({ group }) => group.parentId !== null),
    [orderedGroups],
  );

  const selectedParent = useMemo(() => {
    const targetId = parentId ?? rootGroup?.id ?? null;
    return groups.find((g) => g.id === targetId) ?? rootGroup;
  }, [groups, parentId, rootGroup]);

  const resetForm = () => {
    setEditingGroupId(null);
    setNewGroupName('');
    setGroupNotes('');
    setParentId(rootGroup?.id ?? null);
  };

  const handleConfirmDelete = async () => {
    if (!pendingDelete) return;
    setDeleteBusy(true);
    try {
      await deleteGroup(pendingDelete.id, false);
      if (editingGroupId === pendingDelete.id) resetForm();
      setPendingDelete(null);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setDeleteBusy(false);
    }
  };

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title="分组管理"
        left={
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="返回"
            onPress={onClose}
            android_ripple={{ color: colors.ripple, borderless: true }}
            style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
          >
            <Icon name="arrow-left" size={22} color={colors.text} />
          </Pressable>
        }
      />
      <ScrollView
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'] + keyboardPadding,
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
        keyboardShouldPersistTaps="handled"
      >
        <ContentFrame style={{ gap: spacing['4'] }}>
          {isReadOnly ? (
            <AlertBanner title="当前为只读模式" message="关闭只读防误改模式后才能新增、编辑或删除分组。" tone="info" />
          ) : (
            <SurfaceCard>
              <SectionHeader title={editingGroupId ? '编辑分组' : '新建分组'} />
              {!editingGroupId && orderedGroups.length > 0 ? (
                <View style={{ marginBottom: spacing['3'] }}>
                  <Text
                    style={{
                      color: colors.textSecondary,
                      fontSize: fontSize.xs,
                      fontWeight: fontWeight.semibold,
                      marginBottom: spacing['1'],
                    }}
                  >
                    所属父分组
                  </Text>
                  <SurfaceCard
                    nested
                    onPress={() => setParentPickerOpen(true)}
                    accessibilityLabel={`所属父分组 ${selectedParent?.path || selectedParent?.name || '根目录'}，点按更换`}
                    style={{ minHeight: 48, justifyContent: 'center' }}
                  >
                    <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                      <Icon name="folder" size={18} color={colors.textSecondary} />
                      <Text numberOfLines={1} style={{ flex: 1, color: colors.text, fontSize: fontSize.sm }}>
                        {selectedParent ? selectedParent.path || selectedParent.name : '根目录'}
                      </Text>
                      <Icon name="chevron-right" size={18} color={colors.textMuted} />
                    </View>
                  </SurfaceCard>
                </View>
              ) : null}

              <FormField
                label="分组名称"
                value={newGroupName}
                onChangeText={setNewGroupName}
                placeholder="工作 / 金融 / 服务器"
              />
              <FormField
                label="分组备注（可选）"
                value={groupNotes}
                onChangeText={setGroupNotes}
                placeholder="说明该分类用途"
                multiline
              />
              <View style={{ flexDirection: 'row', gap: spacing['2'] }}>
                <Button
                  label={editingGroupId ? '保存修改' : '创建分组'}
                  loading={groupBusy}
                  style={{ flex: 1 }}
                  onPress={async () => {
                    if (!newGroupName.trim()) return;
                    setGroupBusy(true);
                    try {
                      await upsertGroup({
                        id: editingGroupId ?? undefined,
                        parentId: editingGroupId ? undefined : (selectedParent?.id ?? undefined),
                        name: newGroupName.trim(),
                        notes: groupNotes.trim(),
                      });
                      resetForm();
                    } catch (err) {
                      showToast(err instanceof Error ? err.message : String(err), 'danger');
                    } finally {
                      setGroupBusy(false);
                    }
                  }}
                />
                {editingGroupId ? (
                  <Button label="取消" variant="secondary" onPress={resetForm} />
                ) : null}
              </View>
            </SurfaceCard>
          )}

          <SurfaceCard>
            <SectionHeader title={`已有分组 (${editableGroups.length})`} />
            {editableGroups.length === 0 ? (
              <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>
                暂无自定义分组。
              </Text>
            ) : (
              editableGroups.map(({ group: g, depth }) => (
                <View
                  key={g.id}
                  style={{
                    flexDirection: 'row',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    paddingVertical: spacing['2'],
                    paddingLeft: Math.max(0, Math.min(depth - 1, 4)) * 14,
                    borderTopWidth: 1,
                    borderTopColor: colors.borderSubtle,
                    gap: spacing['2'],
                  }}
                >
                  <View style={{ flex: 1, minWidth: 0, flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                    <Icon name="folder" size={18} color={colors.textSecondary} />
                    <View style={{ flex: 1, minWidth: 0 }}>
                      <Text
                        numberOfLines={1}
                        style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}
                      >
                        {g.name}
                      </Text>
                      <Text numberOfLines={1} style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2 }}>
                        {g.path} · {g.entryCount} 条
                      </Text>
                      {g.notes ? (
                        <Text numberOfLines={2} style={{ color: colors.textSecondary, fontSize: fontSize.xs, marginTop: 2 }}>
                          {g.notes}
                        </Text>
                      ) : null}
                    </View>
                  </View>
                  {!isReadOnly ? (
                    <View style={{ flexDirection: 'row', gap: spacing['1'] }}>
                      <Button
                        label="编辑"
                        variant="ghost"
                        compact
                        onPress={() => {
                          setEditingGroupId(g.id);
                          setNewGroupName(g.name);
                          setGroupNotes(g.notes ?? '');
                        }}
                      />
                      <Button
                        label="删除"
                        variant="danger-ghost"
                        compact
                        onPress={() => setPendingDelete({ id: g.id, name: g.name })}
                      />
                    </View>
                  ) : null}
                </View>
              ))
            )}
          </SurfaceCard>
        </ContentFrame>
      </ScrollView>

      <BottomSheet
        visible={parentPickerOpen}
        onClose={() => setParentPickerOpen(false)}
        title="选择父分组"
        subtitle="新分组将创建在所选目录下方"
      >
        <View style={{ gap: spacing['1'] }}>
          {orderedGroups.map(({ group: g, depth }) => {
            const active = selectedParent?.id === g.id;
            return (
              <Pressable
                key={g.id}
                accessibilityRole="button"
                accessibilityLabel={g.path || g.name}
                accessibilityState={{ selected: active }}
                onPress={() => {
                  setParentId(g.id);
                  setParentPickerOpen(false);
                }}
                android_ripple={{ color: colors.ripple }}
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  gap: spacing['2'],
                  minHeight: 48,
                  paddingLeft: spacing['2'] + Math.min(depth, 5) * 16,
                  paddingRight: spacing['3'],
                  borderRadius: radius.md,
                  backgroundColor: active ? colors.actionSubtle : 'transparent',
                }}
              >
                <Icon name="folder" size={18} color={active ? colors.actionSubtleText : colors.textSecondary} />
                <Text
                  numberOfLines={1}
                  style={{
                    flex: 1,
                    color: active ? colors.actionSubtleText : colors.text,
                    fontSize: fontSize.sm,
                    fontWeight: active ? fontWeight.semibold : fontWeight.regular,
                  }}
                >
                  {g.parentId === null ? `${g.name}（根目录）` : g.name}
                </Text>
                {active ? <Icon name="check" size={16} color={colors.actionSubtleText} /> : null}
              </Pressable>
            );
          })}
        </View>
      </BottomSheet>

      <ConfirmSheet
        visible={pendingDelete !== null}
        title="删除分组"
        subtitle={pendingDelete?.name}
        message={`将分组「${pendingDelete?.name ?? ''}」移入回收站？`}
        confirmLabel="删除"
        destructive
        loading={deleteBusy}
        onConfirm={handleConfirmDelete}
        onCancel={() => {
          if (!deleteBusy) setPendingDelete(null);
        }}
      />
    </View>
  );
}
