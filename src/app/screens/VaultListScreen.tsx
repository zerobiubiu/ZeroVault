/**
 * 主密码库列表页（VaultListScreen）：
 * - 统一 ScreenHeader 与横屏安全区；空库隐藏搜索/筛选栏，零冗余说明文案；
 * - 仅消费 VaultEntrySummary 摘要，按需读密码复制。
 */
import React, { useMemo, useState } from 'react';
import { Alert, FlatList, Pressable, ScrollView, Text, TextInput, View } from 'react-native';
import type { VaultEntrySummary } from '../../kdbx';
import { useTheme } from '../../theme';
import { AlertBanner, Badge, Button, EmptyState, FormField, SectionHeader, SurfaceCard } from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { useVaultCoordinator } from '../state/VaultCoordinator';

type FilterChip = 'all' | 'totp' | 'expired' | 'recycle' | `group:${string}`;
type SortMode = 'modified' | 'title' | 'created';

function syncBadgeMeta(
  state: string,
  syncing: boolean,
): { label: string; tone: 'success' | 'warning' | 'danger' | 'neutral' | 'info' } {
  if (syncing) {
    return { label: '同步中…', tone: 'info' };
  }
  switch (state) {
    case 'clean':
      return { label: '已同步', tone: 'success' };
    case 'dirty':
      return { label: '待同步', tone: 'warning' };
    case 'offline-dirty':
      return { label: '离线变更', tone: 'warning' };
    case 'conflict':
      return { label: '冲突', tone: 'danger' };
    default:
      return { label: '同步', tone: 'neutral' };
  }
}

export function VaultListScreen({
  onSelectEntry,
  onCreateEntry,
  onOpenConflict,
  onSaveAutofillPending,
}: {
  readonly onSelectEntry: (entryId: string) => void;
  readonly onCreateEntry: () => void;
  readonly onOpenConflict: () => void;
  readonly onSaveAutofillPending: () => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const {
    activeProfile,
    backgroundSyncing,
    vaultMeta,
    groups,
    entries,
    conflict,
    pendingAutofillSave,
    lockVault,
    syncActiveVault,
    upsertGroup,
    deleteGroup,
    emptyRecycleBin,
    readEntryField,
    copySensitive,
    dismissPendingAutofillSave,
    showToast,
  } = useVaultCoordinator();

  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState<FilterChip>('all');
  const [sortMode, setSortMode] = useState<SortMode>('modified');
  const [groupManagerOpen, setGroupManagerOpen] = useState(false);
  const [newGroupName, setNewGroupName] = useState('');
  const [editingGroupId, setEditingGroupId] = useState<string | null>(null);
  const [groupBusy, setGroupBusy] = useState(false);

  const activeEntries = useMemo(() => entries.filter((e) => !e.recycled), [entries]);
  const recycledCount = entries.length - activeEntries.length;

  // 预计算每个分组包含自身与全部子孙分组的 ID 集合及总条目数，确保多级子分组与根目录均可准确筛选
  const groupSubtreeMap = useMemo(() => {
    const childrenByParent = new Map<string, string[]>();
    for (const g of groups) {
      if (g.parentId && !g.isRecycleBin) {
        const list = childrenByParent.get(g.parentId) ?? [];
        list.push(g.id);
        childrenByParent.set(g.parentId, list);
      }
    }
    const map = new Map<string, Set<string>>();
    const collect = (gid: string): Set<string> => {
      const existing = map.get(gid);
      if (existing) return existing;
      const set = new Set<string>([gid]);
      for (const childId of childrenByParent.get(gid) ?? []) {
        for (const subId of collect(childId)) {
          set.add(subId);
        }
      }
      map.set(gid, set);
      return set;
    };
    for (const g of groups) {
      if (!g.isRecycleBin) collect(g.id);
    }
    return map;
  }, [groups]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    const list = entries.filter((item) => {
      if (filter === 'recycle') {
        if (!item.recycled) return false;
      } else {
        if (item.recycled) return false;
        if (filter === 'totp' && !item.hasTotp) return false;
        if (filter === 'expired' && !item.isExpired) return false;
        if (filter.startsWith('group:')) {
          const gid = filter.slice(6);
          const allowed = groupSubtreeMap.get(gid);
          if (allowed ? !allowed.has(item.groupId) : item.groupId !== gid) return false;
        }
      }
      if (!q) return true;
      return (
        item.title.toLowerCase().includes(q) ||
        item.username.toLowerCase().includes(q) ||
        item.url.toLowerCase().includes(q) ||
        item.groupPath.toLowerCase().includes(q) ||
        item.tags.some((t) => t.toLowerCase().includes(q))
      );
    });
    return [...list].sort((a, b) => {
      if (sortMode === 'title') return a.title.localeCompare(b.title);
      if (sortMode === 'created') {
        return (b.createdAt ?? '').localeCompare(a.createdAt ?? '');
      }
      return (b.modifiedAt ?? '').localeCompare(a.modifiedAt ?? '');
    });
  }, [entries, filter, groupSubtreeMap, query, sortMode]);

  const syncBadge = syncBadgeMeta(activeProfile?.syncMeta.state ?? 'unknown', backgroundSyncing);

  const handleSyncTap = async () => {
    if (conflict) {
      onOpenConflict();
      return;
    }
    try {
      await syncActiveVault();
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    }
  };

  const renderEntryRow = ({ item }: { item: VaultEntrySummary }) => {
    const initial = (item.title.trim()[0] || '?').toUpperCase();
    return (
      <ContentFrame>
        <Pressable
          onPress={() => onSelectEntry(item.id)}
          style={({ pressed }) => ({
            backgroundColor: colors.surface,
            borderRadius: radius.lg,
            paddingHorizontal: spacing['4'],
            paddingVertical: spacing['3'],
            marginBottom: spacing['2'],
            flexDirection: 'row',
            alignItems: 'center',
            gap: spacing['3'],
            opacity: pressed ? 0.85 : 1,
          })}
        >
          <View
            style={{
              width: 40,
              height: 40,
              borderRadius: radius.md,
              backgroundColor: item.isExpired ? colors.dangerSubtle : colors.actionSubtle,
              alignItems: 'center',
              justifyContent: 'center',
              flexShrink: 0,
            }}
          >
            <Text
              style={{
                color: item.isExpired ? colors.dangerSubtleText : colors.actionSubtleText,
                fontSize: fontSize.base,
                fontWeight: fontWeight.semibold,
              }}
            >
              {initial}
            </Text>
          </View>

          <View style={{ flex: 1, minWidth: 0 }}>
            <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6 }}>
              <Text
                numberOfLines={1}
                style={{
                  color: colors.text,
                  fontSize: fontSize.base,
                  fontWeight: fontWeight.semibold,
                  flexShrink: 1,
                }}
              >
                {item.title}
              </Text>
              {item.hasTotp ? <Badge label="2FA" tone="info" /> : null}
              {item.isExpired ? <Badge label="过期" tone="danger" /> : null}
            </View>
            <Text numberOfLines={1} style={{ color: colors.textSecondary, fontSize: fontSize.sm, marginTop: 2 }}>
              {item.username || item.url || item.groupPath}
            </Text>
          </View>

          {item.hasPassword && !item.recycled ? (
            <Pressable
              accessibilityLabel={`复制 ${item.title} 密码`}
              onPress={() => {
                const pwd = readEntryField(item.id, 'Password');
                copySensitive(pwd, item.title);
              }}
              style={{
                minWidth: 44,
                minHeight: 40,
                borderRadius: radius.md,
                backgroundColor: colors.surfaceSunken,
                alignItems: 'center',
                justifyContent: 'center',
                paddingHorizontal: 10,
                flexShrink: 0,
              }}
            >
              <Text style={{ color: colors.action, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                复制
              </Text>
            </Pressable>
          ) : null}
        </Pressable>
      </ContentFrame>
    );
  };

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title={vaultMeta?.name || activeProfile?.name || '密码库'}
        subtitle={`${activeEntries.length} 条 · KDBX ${vaultMeta?.format.version ?? '4.1'}`}
        right={
          <>
            {activeProfile?.sourceKind === 'webdav' ? (
              <Pressable onPress={handleSyncTap} hitSlop={8}>
                <Badge label={syncBadge.label} tone={syncBadge.tone} />
              </Pressable>
            ) : null}
            <Button label="锁定" variant="ghost" compact onPress={() => lockVault(false)} />
          </>
        }
      />

      {conflict ? (
        <View
          style={{
            paddingTop: spacing['3'],
            paddingLeft: spacing['4'] + insets.left,
            paddingRight: spacing['4'] + insets.right,
          }}
        >
          <ContentFrame>
            <AlertBanner
              title="WebDAV 版本冲突"
              message="本地与远端均已修改，已暂停自动覆盖。"
              tone="danger"
              actionLabel="处理冲突"
              onAction={onOpenConflict}
            />
          </ContentFrame>
        </View>
      ) : null}

      {pendingAutofillSave ? (
        <View
          style={{
            paddingTop: spacing['3'],
            paddingLeft: spacing['4'] + insets.left,
            paddingRight: spacing['4'] + insets.right,
          }}
        >
          <ContentFrame>
            <AlertBanner
              title="待保存凭据"
              message={`${pendingAutofillSave.webDomain || pendingAutofillSave.packageName} · ${pendingAutofillSave.username || '未知账号'}`}
              tone="info"
              actionLabel="审核保存"
              onAction={onSaveAutofillPending}
            />
            <Pressable onPress={dismissPendingAutofillSave} style={{ alignSelf: 'flex-end', paddingTop: 4 }}>
              <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>忽略</Text>
            </Pressable>
          </ContentFrame>
        </View>
      ) : null}

      {entries.length > 0 ? (
        <View
          style={{
            paddingTop: spacing['3'],
            paddingLeft: spacing['4'] + insets.left,
            paddingRight: spacing['4'] + insets.right,
          }}
        >
          <ContentFrame>
            <View style={{ flexDirection: 'row', gap: 8, alignItems: 'center' }}>
              <TextInput
                value={query}
                onChangeText={setQuery}
                placeholder="搜索"
                placeholderTextColor={colors.textMuted}
                style={{
                  flex: 1,
                  backgroundColor: colors.surface,
                  color: colors.text,
                  borderColor: colors.border,
                  borderWidth: 1,
                  borderRadius: radius.md,
                  paddingHorizontal: 14,
                  minHeight: 44,
                  fontSize: fontSize.sm,
                }}
              />
              <Button
                label={sortMode === 'modified' ? '最近' : sortMode === 'title' ? 'A-Z' : '创建'}
                variant="secondary"
                compact
                onPress={() =>
                  setSortMode((m) => (m === 'modified' ? 'title' : m === 'title' ? 'created' : 'modified'))
                }
              />
              <Button label="分组" variant="ghost" compact onPress={() => setGroupManagerOpen(true)} />
            </View>
            <ScrollView
              horizontal
              showsHorizontalScrollIndicator={false}
              contentContainerStyle={{ paddingVertical: spacing['3'], gap: spacing['2'] }}
              style={{ flexGrow: 0 }}
            >
              {[
                { key: 'all' as FilterChip, label: `全部 (${activeEntries.length})` },
                { key: 'totp' as FilterChip, label: '2FA' },
                { key: 'expired' as FilterChip, label: '已过期' },
                ...groups
                  .filter((g) => !g.isRecycleBin && (g.parentId !== null || g.entryCount > 0))
                  .map((g) => {
                    const subtreeIds = groupSubtreeMap.get(g.id);
                    const total =
                      g.parentId === null
                        ? g.entryCount
                        : activeEntries.filter((e) => subtreeIds?.has(e.groupId)).length;
                    return {
                      key: `group:${g.id}` as FilterChip,
                      label: `${g.parentId === null ? '根目录' : g.name} (${total})`,
                    };
                  }),
                ...(recycledCount > 0 ? [{ key: 'recycle' as FilterChip, label: `回收站 (${recycledCount})` }] : []),
              ].map((chip) => {
                const selected = filter === chip.key;
                return (
                  <Pressable
                    key={chip.key}
                    onPress={() => setFilter(chip.key)}
                    style={{
                      backgroundColor: selected ? colors.action : colors.surface,
                      borderRadius: radius.full,
                      paddingHorizontal: 14,
                      height: 34,
                      justifyContent: 'center',
                    }}
                  >
                    <Text
                      style={{
                        color: selected ? colors.actionText : colors.textSecondary,
                        fontSize: fontSize.xs,
                        fontWeight: fontWeight.semibold,
                      }}
                    >
                      {chip.label}
                    </Text>
                  </Pressable>
                );
              })}
            </ScrollView>
          </ContentFrame>
        </View>
      ) : null}

      {filter === 'recycle' && recycledCount > 0 ? (
        <View
          style={{
            paddingBottom: spacing['2'],
            paddingLeft: spacing['4'] + insets.left,
            paddingRight: spacing['4'] + insets.right,
          }}
        >
          <ContentFrame>
            <Button
              label={`清空回收站 (${recycledCount})`}
              variant="danger-ghost"
              compact
              onPress={() => {
                Alert.alert('清空回收站', `永久删除回收站内全部 ${recycledCount} 条记录？此操作不可撤销。`, [
                  { text: '取消', style: 'cancel' },
                  {
                    text: '清空',
                    style: 'destructive',
                    onPress: async () => {
                      await emptyRecycleBin();
                      setFilter('all');
                    },
                  },
                ]);
              }}
            />
          </ContentFrame>
        </View>
      ) : null}

      <FlatList
        data={filtered}
        keyExtractor={(item) => item.id}
        renderItem={renderEntryRow}
        contentContainerStyle={{
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
          paddingBottom: 92,
          flexGrow: 1,
          justifyContent: filtered.length === 0 ? 'center' : undefined,
        }}
        ListEmptyComponent={
          entries.length === 0 ? (
            <EmptyState symbol="+" title="暂无条目" primaryLabel="新建条目" onPrimary={onCreateEntry} />
          ) : (
            <EmptyState
              symbol="?"
              title="无匹配条目"
              primaryLabel="重置筛选"
              onPrimary={() => {
                setQuery('');
                setFilter('all');
              }}
            />
          )
        }
      />

      {entries.length > 0 ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="新建条目"
          onPress={onCreateEntry}
          style={({ pressed }) => ({
            position: 'absolute',
            right: spacing['4'] + insets.right,
            bottom: spacing['4'],
            backgroundColor: pressed ? colors.actionPressed : colors.action,
            borderRadius: radius.full,
            paddingHorizontal: 18,
            minHeight: 50,
            alignItems: 'center',
            justifyContent: 'center',
            elevation: 6,
          })}
        >
          <Text style={{ color: colors.actionText, fontSize: fontSize.base, fontWeight: fontWeight.semibold }}>
            + 新建
          </Text>
        </Pressable>
      ) : null}

      {/* 分组管理内嵌覆盖层（位于宿主 Activity 内，完整受 FLAG_SECURE 防截屏保护） */}
      {groupManagerOpen ? (
        <View
          style={{
            position: 'absolute',
            top: 0,
            left: 0,
            right: 0,
            bottom: 0,
            backgroundColor: colors.background,
          }}
        >
          <ScreenHeader
            title="分组管理"
            right={
              <Button
                label="完成"
                variant="ghost"
                compact
                onPress={() => {
                  setGroupManagerOpen(false);
                  setEditingGroupId(null);
                  setNewGroupName('');
                }}
              />
            }
          />
          <ScrollView
            contentContainerStyle={{
              padding: spacing['4'],
              gap: spacing['4'],
            }}
            keyboardShouldPersistTaps="handled"
          >
            <ContentFrame style={{ gap: spacing['4'] }}>
              <SurfaceCard>
                <SectionHeader title={editingGroupId ? '重命名分组' : '新建分组'} />
                <FormField
                  label="分组名称"
                  value={newGroupName}
                  onChangeText={setNewGroupName}
                  placeholder="工作 / 金融 / 服务器"
                />
                <View style={{ flexDirection: 'row', gap: spacing['2'] }}>
                  <Button
                    label={editingGroupId ? '保存重命名' : '创建分组'}
                    loading={groupBusy}
                    style={{ flex: 1 }}
                    onPress={async () => {
                      if (!newGroupName.trim()) return;
                      setGroupBusy(true);
                      try {
                        await upsertGroup({
                          id: editingGroupId ?? undefined,
                          name: newGroupName.trim(),
                        });
                        setEditingGroupId(null);
                        setNewGroupName('');
                      } catch (err) {
                        showToast(err instanceof Error ? err.message : String(err), 'danger');
                      } finally {
                        setGroupBusy(false);
                      }
                    }}
                  />
                  {editingGroupId ? (
                    <Button
                      label="取消"
                      variant="secondary"
                      onPress={() => {
                        setEditingGroupId(null);
                        setNewGroupName('');
                      }}
                    />
                  ) : null}
                </View>
              </SurfaceCard>

              <SurfaceCard>
                <SectionHeader title={`已有分组 (${groups.filter((g) => !g.isRecycleBin && g.parentId !== null).length})`} />
                {groups
                  .filter((g) => !g.isRecycleBin && g.parentId !== null)
                  .map((g) => (
                    <View
                      key={g.id}
                      style={{
                        flexDirection: 'row',
                        justifyContent: 'space-between',
                        alignItems: 'center',
                        paddingVertical: 10,
                        borderTopWidth: 1,
                        borderTopColor: colors.border,
                        gap: 8,
                      }}
                    >
                      <View style={{ flex: 1, minWidth: 0 }}>
                        <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                          {g.name}
                        </Text>
                        <Text numberOfLines={1} style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: 2 }}>
                          {g.path} · {g.entryCount} 条
                        </Text>
                      </View>
                      <View style={{ flexDirection: 'row', gap: 4 }}>
                        <Button
                          label="重命名"
                          variant="ghost"
                          compact
                          onPress={() => {
                            setEditingGroupId(g.id);
                            setNewGroupName(g.name);
                          }}
                        />
                        <Button
                          label="删除"
                          variant="danger-ghost"
                          compact
                          onPress={() => {
                            Alert.alert('删除分组', `将分组「${g.name}」移入回收站？`, [
                              { text: '取消', style: 'cancel' },
                              {
                                text: '删除',
                                style: 'destructive',
                                onPress: async () => {
                                  await deleteGroup(g.id, false);
                                  if (filter === `group:${g.id}`) setFilter('all');
                                },
                              },
                            ]);
                          }}
                        />
                      </View>
                    </View>
                  ))}
              </SurfaceCard>
            </ContentFrame>
          </ScrollView>
        </View>
      ) : null}
    </View>
  );
}
