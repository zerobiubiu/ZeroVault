/**
 * 主密码库列表页（VaultListScreen）：
 * - SearchBar（放大镜 + 清除）、树形分组 BottomSheet、显式排序/筛选 BottomSheet；
 * - 「2FA 实时」独立视图：列表项直接展示实时验证码与倒计时环，一键复制；
 * - 确定性柔和头像 + 长按快捷动作抽屉 + 顶栏可点击同步按钮 + WebDAV 下拉刷新；
 * - 仅消费 VaultEntrySummary 摘要，密码/TOTP 按需读取，锁库即清零。
 */
import React, { useCallback, useMemo, useRef, useState } from 'react';
import {
  FlatList,
  Pressable,
  RefreshControl,
  ScrollView,
  Text,
  View,
} from 'react-native';
import { computeTotp, type VaultEntrySummary } from '../../kdbx';
import { t } from '../../i18n';
import { useTheme } from '../../theme';
import { BottomSheet } from '../components/BottomSheet';
import { ConfirmSheet } from '../components/ConfirmSheet';
import { EntryAvatar } from '../components/EntryAvatar';
import { Icon, type IconName } from '../components/Icon';
import {
  AlertBanner,
  Badge,
  Button,
  EmptyState,
  FilterChip,
  SearchBar,
  SurfaceCard,
  SwitchRow,
  type TextInputHandle,
} from '../components/Primitives';
import { ProfileSwitcherSheet } from '../components/ProfileSwitcherSheet';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { TotpCard } from '../components/TotpCard';
import type { EditorPrefill } from '../state/RouteStack';
import { useVaultCoordinator } from '../state/VaultCoordinator';

type FilterMode = 'all' | 'favorites' | 'totp-live' | 'recycle' | `group:${string}` | `tag:${string}`;
type SortField = 'modified' | 'title' | 'created';
type SortDirection = 'asc' | 'desc';

function isFavoriteSummary(entry: VaultEntrySummary): boolean {
  return entry.tags.some((tag) => tag.toLowerCase() === 'favorite');
}

interface SyncButtonMeta {
  readonly label: string;
  readonly icon: IconName;
  readonly tone: 'success' | 'warning' | 'danger' | 'info' | 'neutral';
}

function syncButtonMeta(state: string, syncing: boolean): SyncButtonMeta {
  if (syncing) return { label: '同步中', icon: 'refresh', tone: 'info' };
  switch (state) {
    case 'clean':
      return { label: '已同步', icon: 'check', tone: 'success' };
    case 'dirty':
      return { label: '待上传', icon: 'cloud', tone: 'warning' };
    case 'offline-dirty':
      return { label: '待上传', icon: 'cloud', tone: 'warning' };
    case 'conflict':
      return { label: '有冲突', icon: 'cloud-alert', tone: 'danger' };
    default:
      return { label: '同步', icon: 'cloud', tone: 'neutral' };
  }
}

function relativeSyncText(lastSyncedAt: string | null, state: string): string {
  if (state === 'conflict') return '存在同步冲突';
  if (state === 'dirty' || state === 'offline-dirty') return '有本地更改待上传';
  if (!lastSyncedAt) return '尚未同步';
  const ms = Date.now() - Date.parse(lastSyncedAt);
  if (!Number.isFinite(ms) || ms < 60_000) return '刚刚同步';
  if (ms < 3_600_000) return `${Math.floor(ms / 60_000)} 分钟前同步`;
  if (ms < 86_400_000) return `${Math.floor(ms / 3_600_000)} 小时前同步`;
  return `${lastSyncedAt.slice(0, 10)} 同步`;
}

/** 列表标准条目行（React.memo 减少大库滚动与状态切换重渲染） */
const VaultEntryRow = React.memo(function VaultEntryRow({
  item,
  selected,
  batchMode,
  batchChecked,
  isAutofillPickMode,
  onSelect,
  onLongPress,
  onQuickCopyPassword,
}: {
  readonly item: VaultEntrySummary;
  readonly selected: boolean;
  readonly batchMode?: boolean;
  readonly batchChecked?: boolean;
  readonly isAutofillPickMode?: boolean;
  readonly onSelect: (id: string) => void;
  readonly onLongPress: (entry: VaultEntrySummary) => void;
  readonly onQuickCopyPassword: (entry: VaultEntrySummary) => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight, elevation } = useTheme();
  const isFav = isFavoriteSummary(item);
  const highlighted = batchMode ? Boolean(batchChecked) : selected;
  return (
    <ContentFrame>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={`${item.title}，${item.username || item.url || item.groupPath}${isFav ? '，已收藏' : ''}${item.hasTotp ? '，含双因素认证' : ''}${item.hasAttachments ? '，含附件' : ''}${item.isExpired ? '，已过期' : ''}`}
        accessibilityHint={
          batchMode ? '点按选中或取消选中' : isAutofillPickMode ? '点按立即回填该条目' : '点按查看详情，长按呼出快捷操作'
        }
        onPress={() => onSelect(item.id)}
        onLongPress={() => {
          if (!batchMode && !isAutofillPickMode) onLongPress(item);
        }}
        android_ripple={{ color: colors.ripple }}
        style={({ pressed }) => ({
          backgroundColor: highlighted ? colors.actionSubtle : pressed ? colors.surfacePressed : colors.surface,
          borderWidth: 1,
          borderColor: highlighted ? colors.action : colors.borderSubtle,
          borderRadius: radius.lg,
          paddingLeft: spacing['4'],
          paddingRight: spacing['2'],
          paddingVertical: spacing['3'],
          marginBottom: spacing['2'],
          flexDirection: 'row',
          alignItems: 'center',
          gap: spacing['3'],
          minHeight: 68,
          elevation: elevation.xs,
        })}
      >
        {batchMode ? (
          <View
            style={{
              width: 24,
              height: 24,
              borderRadius: radius.full,
              borderWidth: 2,
              borderColor: batchChecked ? colors.action : colors.border,
              backgroundColor: batchChecked ? colors.action : 'transparent',
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            {batchChecked ? <Icon name="check" size={14} color={colors.actionText} /> : null}
          </View>
        ) : (
          <EntryAvatar title={item.title} url={item.url} iconId={item.iconId} expired={item.isExpired} />
        )}

        <View style={{ flex: 1, minWidth: 0 }}>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['1'] }}>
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
            {isFav ? <Icon name="star" size={14} color={colors.warning} /> : null}
            {item.hasTotp ? <Icon name="totp" size={14} color={colors.info} /> : null}
            {item.hasAttachments ? <Icon name="paperclip" size={14} color={colors.textMuted} /> : null}
          </View>
          <Text numberOfLines={1} style={{ color: colors.textSecondary, fontSize: fontSize.sm, marginTop: 2 }}>
            {item.username || item.url || item.groupPath}
          </Text>
        </View>

        {isAutofillPickMode && !item.recycled ? (
          <Badge label="回填" tone="primary" />
        ) : !batchMode && item.hasPassword && !item.recycled ? (
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`复制 ${item.title} 的密码`}
            onPress={() => onQuickCopyPassword(item)}
            android_ripple={{ color: colors.ripple, borderless: true }}
            style={{
              width: 48,
              height: 48,
              borderRadius: radius.md,
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            <Icon name="copy" size={20} color={colors.action} />
          </Pressable>
        ) : null}
      </Pressable>
    </ContentFrame>
  );
});

/** 长按菜单左对齐操作行 */
function ActionSheetRow({
  icon,
  label,
  tone = 'default',
  onPress,
}: {
  readonly icon: IconName;
  readonly label: string;
  readonly tone?: 'default' | 'danger';
  readonly onPress: () => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const isDanger = tone === 'danger';
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      onPress={onPress}
      android_ripple={{ color: isDanger ? colors.dangerRipple : colors.ripple }}
      style={({ pressed }) => ({
        flexDirection: 'row',
        alignItems: 'center',
        gap: spacing['3'],
        minHeight: 52,
        paddingHorizontal: spacing['3'],
        borderRadius: radius.md,
        backgroundColor: pressed ? colors.surfacePressed : 'transparent',
      })}
    >
      <Icon name={icon} size={20} color={isDanger ? colors.danger : colors.textSecondary} />
      <Text
        style={{
          flex: 1,
          color: isDanger ? colors.danger : colors.text,
          fontSize: fontSize.base,
          fontWeight: fontWeight.semibold,
        }}
      >
        {label}
      </Text>
    </Pressable>
  );
}

/** 2FA 实时视图行：按需读取 TOTP 配置并渲染紧凑验证码卡片 */
function TotpLiveRow({
  item,
  onOpenDetail,
}: {
  readonly item: VaultEntrySummary;
  readonly onOpenDetail: () => void;
}): React.JSX.Element {
  const { colors, spacing, fontSize, fontWeight, radius } = useTheme();
  const { readEntryTotp, copySensitive, vaultRevision } = useVaultCoordinator();
  const config = useMemo(() => {
    void vaultRevision;
    return readEntryTotp(item.id);
  }, [item.id, readEntryTotp, vaultRevision]);

  return (
    <SurfaceCard style={{ marginBottom: spacing['2'], padding: spacing['3'] }}>
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
        <EntryAvatar title={item.title} url={item.url} iconId={item.iconId} size={36} expired={item.isExpired} />
        <Text
          numberOfLines={1}
          style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold, flex: 1 }}
        >
          {item.title}
        </Text>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`查看 ${item.title} 详情`}
          onPress={onOpenDetail}
          android_ripple={{ color: colors.ripple, borderless: true }}
          style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center', borderRadius: radius.full }}
        >
          <Icon name="chevron-right" size={18} color={colors.textMuted} />
        </Pressable>
      </View>
      {config ? (
        <View style={{ marginTop: spacing['1'] }}>
          <TotpCard config={config} compact onCopy={(code) => copySensitive(code, '2FA 验证码')} />
        </View>
      ) : (
        <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginTop: spacing['1'] }}>
          该条目未配置 2FA
        </Text>
      )}
    </SurfaceCard>
  );
}

export function VaultListScreen({
  onSelectEntry,
  selectedEntryId,
  onCreateEntry,
  onEditEntry,
  onOpenConflict,
  onOpenGroupManager,
  onOpenSourceSetup,
  onSaveAutofillPending,
  onUpdateAutofillExisting,
}: {
  readonly onSelectEntry: (entryId: string) => void;
  readonly selectedEntryId?: string | null;
  readonly onCreateEntry: (prefill?: EditorPrefill) => void;
  readonly onEditEntry: (entryId: string) => void;
  readonly onOpenConflict: () => void;
  readonly onOpenGroupManager: () => void;
  readonly onOpenSourceSetup: (initialTab?: 'webdav' | 'local' | 'create') => void;
  readonly onSaveAutofillPending: () => void;
  readonly onUpdateAutofillExisting?: (entryId: string) => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight, elevation } = useTheme();
  const insets = useSafeInsets();
  const {
    activeProfile,
    backgroundSyncing,
    vaultMeta,
    groups,
    entries,
    conflict,
    securityPrefs,
    language,
    pendingAutofillSave,
    pendingAutofillSearch,
    autofillPickRequest,
    clearPendingAutofillSearch,
    deliverAutofillPick,
    clearAutofillPickRequest,
    lockVault,
    syncActiveVault,
    emptyRecycleBin,
    deleteEntry,
    restoreEntry,
    cloneEntry,
    toggleFavoriteEntry,
    batchMoveEntries,
    batchDeleteEntries,
    getEntryDetail,
    readEntryField,
    readEntryTotp,
    copySensitive,
    crypto,
    dismissPendingAutofillSave,
    showToast,
  } = useVaultCoordinator();

  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState<FilterMode>('all');
  const [sortField, setSortField] = useState<SortField>('modified');
  const [sortDirection, setSortDirection] = useState<SortDirection>('desc');
  const [onlyExpired, setOnlyExpired] = useState(false);
  const [onlyAttachments, setOnlyAttachments] = useState(false);
  const [groupSheetOpen, setGroupSheetOpen] = useState(false);
  const [tagSheetOpen, setTagSheetOpen] = useState(false);
  const [sortSheetOpen, setSortSheetOpen] = useState(false);
  const [switcherOpen, setSwitcherOpen] = useState(false);
  const [actionsEntry, setActionsEntry] = useState<VaultEntrySummary | null>(null);
  const [permDeleteTarget, setPermDeleteTarget] = useState<VaultEntrySummary | null>(null);
  const [permDeleteBusy, setPermDeleteBusy] = useState(false);
  const [emptyBinConfirmOpen, setEmptyBinConfirmOpen] = useState(false);
  const [emptyBinBusy, setEmptyBinBusy] = useState(false);
  const [bindPickUrl, setBindPickUrl] = useState(true);
  const [batchSelectedIds, setBatchSelectedIds] = useState<string[] | null>(null);
  const [batchMoveSheetOpen, setBatchMoveSheetOpen] = useState(false);
  const [batchDeleteConfirmOpen, setBatchDeleteConfirmOpen] = useState(false);
  const [batchBusy, setBatchBusy] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const searchInputRef = useRef<TextInputHandle | null>(null);

  const isReadOnly = Boolean(securityPrefs.readOnlyMode);
  const isBatchMode = batchSelectedIds !== null;
  const activeEntries = useMemo(() => entries.filter((e) => !e.recycled), [entries]);
  const recycledCount = entries.length - activeEntries.length;
  const favoriteCount = useMemo(() => activeEntries.filter(isFavoriteSummary).length, [activeEntries]);
  const allTags = useMemo(() => {
    const counts = new Map<string, number>();
    for (const entry of activeEntries) {
      for (const rawTag of entry.tags) {
        const clean = rawTag.trim();
        if (!clean || clean.toLowerCase() === 'favorite') continue;
        counts.set(clean, (counts.get(clean) ?? 0) + 1);
      }
    }
    return [...counts.entries()].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));
  }, [activeEntries]);

  // 自动填充待保存智能匹配：查找是否已有同域名/包名且账号相符（或同站点）的条目
  const matchedSaveEntry = useMemo(() => {
    if (!pendingAutofillSave) return null;
    const domain = (pendingAutofillSave.webDomain || '').trim().toLowerCase();
    const pkg = (pendingAutofillSave.packageName || '').trim().toLowerCase();
    const user = (pendingAutofillSave.username || '').trim().toLowerCase();
    let domainMatch: VaultEntrySummary | null = null;
    for (const item of activeEntries) {
      const urlLower = item.url.toLowerCase();
      const hitDomain = domain ? urlLower.includes(domain) : false;
      const hitPkg = pkg ? urlLower.includes(`androidapp://${pkg}`) : false;
      if (!hitDomain && !hitPkg) continue;
      if (user && item.username.trim().toLowerCase() === user) return item;
      if (!domainMatch) domainMatch = item;
    }
    return domainMatch;
  }, [activeEntries, pendingAutofillSave]);

  // Autofill 无匹配搜索入口：进入列表时自动聚焦搜索栏
  React.useEffect(() => {
    if (!pendingAutofillSearch && !autofillPickRequest) return;
    const timer = setTimeout(() => {
      searchInputRef.current?.focus();
    }, 120);
    if (pendingAutofillSearch) clearPendingAutofillSearch();
    return () => clearTimeout(timer);
  }, [autofillPickRequest, clearPendingAutofillSearch, pendingAutofillSearch]);

  const childrenByParent = useMemo(() => {
    const map = new Map<string, string[]>();
    for (const g of groups) {
      if (g.parentId && !g.isRecycleBin) {
        const list = map.get(g.parentId) ?? [];
        list.push(g.id);
        map.set(g.parentId, list);
      }
    }
    return map;
  }, [groups]);

  const groupSubtreeMap = useMemo(() => {
    const map = new Map<string, Set<string>>();
    const collect = (gid: string): Set<string> => {
      const existing = map.get(gid);
      if (existing) return existing;
      const set = new Set<string>([gid]);
      for (const childId of childrenByParent.get(gid) ?? []) {
        for (const subId of collect(childId)) set.add(subId);
      }
      map.set(gid, set);
      return set;
    };
    for (const g of groups) {
      if (!g.isRecycleBin) collect(g.id);
    }
    return map;
  }, [childrenByParent, groups]);

  const orderedTree = useMemo(() => {
    const result: Array<{ group: (typeof groups)[number]; depth: number; count: number }> = [];
    const walk = (parentId: string | null, depth: number) => {
      const nodes = groups
        .filter((g) => !g.isRecycleBin && (parentId === null ? g.parentId === null : g.parentId === parentId))
        .sort((a, b) => a.name.localeCompare(b.name));
      for (const g of nodes) {
        const subtree = groupSubtreeMap.get(g.id);
        const count = subtree ? activeEntries.filter((e) => subtree.has(e.groupId)).length : g.entryCount;
        result.push({ group: g, depth, count });
        walk(g.id, depth + 1);
      }
    };
    walk(null, 0);
    return result;
  }, [activeEntries, groupSubtreeMap, groups]);

  const currentGroup =
    filter.startsWith('group:') ? groups.find((g) => g.id === filter.slice(6)) ?? null : null;
  const currentTag = filter.startsWith('tag:') ? filter.slice(4) : null;

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    const list = entries.filter((item) => {
      if (filter === 'recycle') {
        if (!item.recycled) return false;
      } else {
        if (item.recycled) return false;
        if (filter === 'favorites' && !isFavoriteSummary(item)) return false;
        if (filter === 'totp-live' && !item.hasTotp) return false;
        if (onlyExpired && !item.isExpired) return false;
        if (onlyAttachments && !item.hasAttachments) return false;
        if (filter.startsWith('group:')) {
          const gid = filter.slice(6);
          const allowed = groupSubtreeMap.get(gid);
          if (allowed ? !allowed.has(item.groupId) : item.groupId !== gid) return false;
        }
        if (filter.startsWith('tag:')) {
          const targetTag = filter.slice(4).toLowerCase();
          if (!item.tags.some((tag) => tag.toLowerCase() === targetTag)) return false;
        }
      }
      if (!q) return true;
      if (
        item.title.toLowerCase().includes(q) ||
        item.username.toLowerCase().includes(q) ||
        item.url.toLowerCase().includes(q) ||
        item.groupPath.toLowerCase().includes(q) ||
        item.tags.some((tag) => tag.toLowerCase().includes(q))
      ) {
        return true;
      }
      // 按需检索非受保护备注与自定义字段，绝不检索密码字段也不写入 React 状态
      try {
        const notes = readEntryField(item.id, 'Notes');
        if (notes && notes.toLowerCase().includes(q)) return true;
        const detail = getEntryDetail(item.id);
        return detail.customFields.some(
          (f) => !f.protected && (f.key.toLowerCase().includes(q) || (f.value ?? '').toLowerCase().includes(q)),
        );
      } catch {
        return false;
      }
    });
    const dir = sortDirection === 'asc' ? 1 : -1;
    return [...list].sort((a, b) => {
      if (sortField === 'title') return a.title.localeCompare(b.title) * dir;
      if (sortField === 'created') {
        return ((a.createdAt ?? '').localeCompare(b.createdAt ?? '')) * dir;
      }
      return ((a.modifiedAt ?? '').localeCompare(b.modifiedAt ?? '')) * dir;
    });
  }, [entries, filter, getEntryDetail, groupSubtreeMap, onlyAttachments, onlyExpired, query, readEntryField, sortDirection, sortField]);

  const syncMeta = syncButtonMeta(activeProfile?.syncMeta.state ?? 'unknown', backgroundSyncing);
  const headerSubtitle =
    activeProfile?.sourceKind === 'webdav'
      ? `${activeEntries.length} 条 · ${relativeSyncText(activeProfile.syncMeta.lastSyncedAt ?? null, activeProfile.syncMeta.state ?? 'unknown')}${isReadOnly ? ` · ${t('vault.readOnlyBadge', language)}` : ''}`
      : `${activeEntries.length} 条 · ${t('vault.localFile', language)}${isReadOnly ? ` · ${t('vault.readOnlyBadge', language)}` : ''}`;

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

  const handleRefresh = useCallback(async () => {
    if (activeProfile?.sourceKind !== 'webdav') return;
    setRefreshing(true);
    try {
      if (conflict) {
        onOpenConflict();
      } else {
        await syncActiveVault();
      }
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setRefreshing(false);
    }
  }, [activeProfile?.sourceKind, conflict, onOpenConflict, showToast, syncActiveVault]);

  const quickCopy = useCallback(
    (entry: VaultEntrySummary, field: 'password' | 'username' | 'totp') => {
      try {
        if (field === 'password') {
          copySensitive(readEntryField(entry.id, 'Password'), '密码');
        } else if (field === 'username') {
          copySensitive(entry.username, '用户名');
        } else {
          const config = readEntryTotp(entry.id);
          if (!config) {
            showToast('该条目未配置 2FA', 'warning');
            return;
          }
          copySensitive(computeTotp(config, crypto, Date.now()).code, '2FA 验证码');
        }
      } catch (err) {
        showToast(err instanceof Error ? err.message : String(err), 'danger');
      }
    },
    [copySensitive, crypto, readEntryField, readEntryTotp, showToast],
  );

  const handleQuickCopyPassword = useCallback(
    (entry: VaultEntrySummary) => quickCopy(entry, 'password'),
    [quickCopy],
  );

  const syncTonePalette =
    syncMeta.tone === 'danger'
      ? { bg: colors.dangerSubtle, fg: colors.dangerSubtleText }
      : syncMeta.tone === 'warning'
        ? { bg: colors.warningSubtle, fg: colors.warningSubtleText }
        : syncMeta.tone === 'success'
          ? { bg: colors.successSubtle, fg: colors.successSubtleText }
          : syncMeta.tone === 'info'
            ? { bg: colors.infoSubtle, fg: colors.infoSubtleText }
            : { bg: colors.surfaceSunken, fg: colors.textSecondary };

  const handleRowSelect = useCallback(
    (entryId: string) => {
      if (batchSelectedIds !== null) {
        setBatchSelectedIds((prev) => {
          if (!prev) return [entryId];
          return prev.includes(entryId) ? prev.filter((id) => id !== entryId) : [...prev, entryId];
        });
        return;
      }
      if (autofillPickRequest) {
        deliverAutofillPick(entryId, bindPickUrl && !isReadOnly).catch((err) => {
          showToast(err instanceof Error ? err.message : String(err), 'danger');
        });
        return;
      }
      onSelectEntry(entryId);
    },
    [autofillPickRequest, batchSelectedIds, bindPickUrl, deliverAutofillPick, isReadOnly, onSelectEntry, showToast],
  );

  const renderEntryRow = useCallback(
    ({ item }: { item: VaultEntrySummary }) => (
      <VaultEntryRow
        item={item}
        selected={selectedEntryId === item.id}
        batchMode={batchSelectedIds !== null}
        batchChecked={batchSelectedIds?.includes(item.id) ?? false}
        isAutofillPickMode={Boolean(autofillPickRequest)}
        onSelect={handleRowSelect}
        onLongPress={setActionsEntry}
        onQuickCopyPassword={handleQuickCopyPassword}
      />
    ),
    [autofillPickRequest, batchSelectedIds, handleQuickCopyPassword, handleRowSelect, selectedEntryId],
  );

  const renderTotpRow = useCallback(
    ({ item }: { item: VaultEntrySummary }) => (
      <ContentFrame>
        <TotpLiveRow item={item} onOpenDetail={() => onSelectEntry(item.id)} />
      </ContentFrame>
    ),
    [onSelectEntry],
  );

  const emptyComponent =
    entries.length === 0 ? (
      <EmptyState
        iconNode={<Icon name="vault" size={44} color={colors.action} />}
        title="暂无条目"
        description="创建第一条凭据，或从 WebDAV 同步密码库。"
        primaryLabel="新建条目"
        onPrimary={() => onCreateEntry()}
      />
    ) : (
      <EmptyState
        iconNode={<Icon name="search" size={40} color={colors.textMuted} />}
        title={query.trim() ? '无匹配条目' : '当前筛选下暂无条目'}
        primaryLabel={query.trim() ? `新建名为「${query.trim()}」的条目` : '重置筛选'}
        onPrimary={() => {
          if (query.trim()) {
            onCreateEntry({ title: query.trim() });
          } else {
            setQuery('');
            setFilter('all');
            setOnlyExpired(false);
            setOnlyAttachments(false);
          }
        }}
        secondaryLabel={query.trim() ? '重置筛选' : undefined}
        onSecondary={
          query.trim()
            ? () => {
                setQuery('');
                setFilter('all');
                setOnlyExpired(false);
                setOnlyAttachments(false);
              }
            : undefined
        }
      />
    );

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title={vaultMeta?.name || activeProfile?.name || '密码库'}
        titleNode={
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="切换密码库"
            onPress={() => setSwitcherOpen(true)}
            android_ripple={{ color: colors.ripple }}
            style={{ flexDirection: 'row', alignItems: 'center', gap: 4, minHeight: 48, alignSelf: 'flex-start', paddingRight: 4 }}
          >
            <Text
              numberOfLines={1}
              style={{ color: colors.text, fontSize: fontSize.lg, fontWeight: fontWeight.semibold, flexShrink: 1 }}
            >
              {vaultMeta?.name || activeProfile?.name || '密码库'}
            </Text>
            <Icon name="chevron-down" size={18} color={colors.textSecondary} />
          </Pressable>
        }
        subtitle={headerSubtitle}
        right={
          <>
            {activeProfile?.sourceKind === 'webdav' ? (
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={`同步状态：${syncMeta.label}，点按立即同步`}
                onPress={handleSyncTap}
                hitSlop={{ top: 6, bottom: 6 }}
                android_ripple={{ color: colors.ripple }}
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  gap: 4,
                  backgroundColor: syncTonePalette.bg,
                  borderRadius: radius.full,
                  paddingHorizontal: spacing['2'],
                  minHeight: 36,
                  marginVertical: 6,
                }}
              >
                <Icon
                  name={syncMeta.icon}
                  size={16}
                  color={
                    syncMeta.tone === 'danger'
                      ? colors.danger
                      : syncMeta.tone === 'warning'
                        ? colors.warning
                        : syncMeta.tone === 'success'
                          ? colors.success
                          : syncMeta.tone === 'info'
                            ? colors.info
                            : colors.textMuted
                  }
                />
                <Text style={{ color: syncTonePalette.fg, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                  {syncMeta.label}
                </Text>
              </Pressable>
            ) : null}
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="锁定密码库"
              onPress={() => lockVault(false)}
              android_ripple={{ color: colors.ripple, borderless: true }}
              style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}
            >
              <Icon name="lock" size={22} color={colors.textSecondary} />
            </Pressable>
          </>
        }
      />

      {autofillPickRequest ? (
        <View
          style={{
            paddingTop: spacing['3'],
            paddingLeft: spacing['4'] + insets.left,
            paddingRight: spacing['4'] + insets.right,
          }}
        >
          <ContentFrame>
            <SurfaceCard style={{ borderColor: colors.action, gap: spacing['2'] }}>
              <AlertBanner
                title="选择条目以自动填充"
                message={`目标：${autofillPickRequest.webDomain || autofillPickRequest.packageName || '当前应用'} · 点按任意条目直接回填`}
                tone="info"
                actionLabel="取消"
                onAction={clearAutofillPickRequest}
              />
              {!isReadOnly && (autofillPickRequest.webDomain || autofillPickRequest.packageName) ? (
                <SwitchRow
                  label="回填时顺便绑定该地址到此条目"
                  note="下次登录同一网站或应用可直接自动匹配"
                  value={bindPickUrl}
                  onValueChange={setBindPickUrl}
                />
              ) : null}
            </SurfaceCard>
          </ContentFrame>
        </View>
      ) : null}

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

      {pendingAutofillSave && !isReadOnly ? (
        <View
          style={{
            paddingTop: spacing['3'],
            paddingLeft: spacing['4'] + insets.left,
            paddingRight: spacing['4'] + insets.right,
          }}
        >
          <ContentFrame>
            <AlertBanner
              title={matchedSaveEntry ? `检测到可更新条目：${matchedSaveEntry.title}` : '待保存凭据'}
              message={`${pendingAutofillSave.webDomain || pendingAutofillSave.packageName} · ${pendingAutofillSave.username || '未知账号'}`}
              tone="info"
              actionLabel={matchedSaveEntry && onUpdateAutofillExisting ? '更新已有' : '审核保存'}
              onAction={() => {
                if (matchedSaveEntry && onUpdateAutofillExisting) {
                  onUpdateAutofillExisting(matchedSaveEntry.id);
                } else {
                  onSaveAutofillPending();
                }
              }}
            />
            <View style={{ flexDirection: 'row', justifyContent: 'flex-end', alignItems: 'center', gap: spacing['2'] }}>
              {matchedSaveEntry && onUpdateAutofillExisting ? (
                <Button label="另存为新条目" variant="ghost" compact onPress={onSaveAutofillPending} />
              ) : null}
              <Button label="忽略" variant="ghost" compact onPress={dismissPendingAutofillSave} />
            </View>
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
            <SearchBar
              value={query}
              onChangeText={setQuery}
              placeholder="搜索标题、账号、网址、备注或标签"
              inputRef={searchInputRef}
            />
            <ScrollView
              horizontal
              showsHorizontalScrollIndicator={false}
              contentContainerStyle={{
                flexDirection: 'row',
                alignItems: 'center',
                gap: spacing['2'],
                paddingVertical: spacing['3'],
              }}
            >
              <FilterChip
                label={`${t('vault.all', language)} ${activeEntries.length}`}
                selected={filter === 'all'}
                showCheck
                onPress={() => setFilter('all')}
              />
              <FilterChip
                label={favoriteCount > 0 ? `${t('vault.favorites', language)} ${favoriteCount}` : t('vault.favorites', language)}
                icon="star"
                selected={filter === 'favorites'}
                onPress={() => setFilter(filter === 'favorites' ? 'all' : 'favorites')}
              />
              <FilterChip
                label={t('vault.totpLive', language)}
                icon="totp"
                selected={filter === 'totp-live'}
                onPress={() => setFilter(filter === 'totp-live' ? 'all' : 'totp-live')}
              />
              <FilterChip
                label={t('vault.groups', language)}
                icon="folder"
                selected={filter.startsWith('group:') || filter === 'recycle'}
                onPress={() => setGroupSheetOpen(true)}
              />
              {allTags.length > 0 ? (
                <FilterChip
                  label={t('vault.tags', language)}
                  icon="tag"
                  selected={filter.startsWith('tag:')}
                  onPress={() => setTagSheetOpen(true)}
                />
              ) : null}
              <FilterChip
                label={t('vault.sort', language)}
                icon="sort"
                selected={sortField !== 'modified' || sortDirection !== 'desc' || onlyExpired || onlyAttachments}
                onPress={() => setSortSheetOpen(true)}
              />
            </ScrollView>

            {(filter.startsWith('group:') && currentGroup) || currentTag || filter === 'recycle' || onlyExpired || onlyAttachments ? (
              <ScrollView
                horizontal
                showsHorizontalScrollIndicator={false}
                contentContainerStyle={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  gap: spacing['2'],
                  marginBottom: spacing['2'],
                }}
              >
                {filter.startsWith('group:') && currentGroup ? (
                  <FilterChip
                    label={`${currentGroup.path || currentGroup.name}  ×`}
                    selected
                    icon="folder"
                    onPress={() => setFilter('all')}
                    accessibilityLabel={`清除分组筛选 ${currentGroup.name}`}
                  />
                ) : null}
                {currentTag ? (
                  <FilterChip
                    label={`#${currentTag}  ×`}
                    selected
                    icon="tag"
                    onPress={() => setFilter('all')}
                    accessibilityLabel={`清除标签筛选 ${currentTag}`}
                  />
                ) : null}
                {filter === 'recycle' ? (
                  <FilterChip
                    label="回收站  ×"
                    selected
                    icon="trash"
                    onPress={() => setFilter('all')}
                    accessibilityLabel="退出回收站视图"
                  />
                ) : null}
                {onlyExpired ? (
                  <FilterChip
                    label="仅看已过期  ×"
                    selected
                    icon="alert"
                    onPress={() => setOnlyExpired(false)}
                    accessibilityLabel="清除已过期筛选"
                  />
                ) : null}
                {onlyAttachments ? (
                  <FilterChip
                    label="仅看含附件  ×"
                    selected
                    icon="paperclip"
                    onPress={() => setOnlyAttachments(false)}
                    accessibilityLabel="清除含附件筛选"
                  />
                ) : null}
              </ScrollView>
            ) : null}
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
              leftIcon="trash"
              compact
              onPress={() => setEmptyBinConfirmOpen(true)}
            />
          </ContentFrame>
        </View>
      ) : null}

      <FlatList
        data={filtered}
        keyExtractor={(item) => item.id}
        renderItem={filter === 'totp-live' ? renderTotpRow : renderEntryRow}
        removeClippedSubviews
        initialNumToRender={16}
        maxToRenderPerBatch={12}
        windowSize={9}
        refreshControl={
          activeProfile?.sourceKind === 'webdav' ? (
            <RefreshControl
              refreshing={refreshing || backgroundSyncing}
              onRefresh={handleRefresh}
              colors={[colors.action]}
              tintColor={colors.action}
              progressBackgroundColor={colors.surfaceRaised}
            />
          ) : undefined
        }
        contentContainerStyle={{
          paddingTop: entries.length > 0 ? 0 : spacing['3'],
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
          paddingBottom: 96,
          flexGrow: 1,
          justifyContent: filtered.length === 0 ? 'center' : undefined,
        }}
        ListEmptyComponent={emptyComponent}
      />

      {isBatchMode ? (
        <View
          style={{
            position: 'absolute',
            left: spacing['4'] + insets.left,
            right: spacing['4'] + insets.right,
            bottom: spacing['3'],
            backgroundColor: colors.surfaceRaised,
            borderWidth: 1,
            borderColor: colors.border,
            borderRadius: radius.lg,
            paddingHorizontal: spacing['3'],
            paddingVertical: spacing['2'],
            flexDirection: 'row',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: spacing['2'],
            elevation: elevation.md,
          }}
        >
          <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
            已选 {batchSelectedIds.length} 项
          </Text>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['1'] }}>
            <Button
              label={batchSelectedIds.length === filtered.length && filtered.length > 0 ? '全不选' : '全选'}
              variant="ghost"
              compact
              onPress={() => {
                if (batchSelectedIds.length === filtered.length) setBatchSelectedIds([]);
                else setBatchSelectedIds(filtered.map((item) => item.id));
              }}
            />
            <Button
              label="移动"
              variant="secondary"
              compact
              disabled={batchSelectedIds.length === 0 || batchBusy}
              onPress={() => setBatchMoveSheetOpen(true)}
            />
            <Button
              label="删除"
              variant="danger-ghost"
              compact
              disabled={batchSelectedIds.length === 0 || batchBusy}
              onPress={() => setBatchDeleteConfirmOpen(true)}
            />
            <Button
              label="完成"
              variant="ghost"
              compact
              onPress={() => setBatchSelectedIds(null)}
            />
          </View>
        </View>
      ) : entries.length > 0 && !isReadOnly && !autofillPickRequest ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="新建条目"
          onPress={() => onCreateEntry()}
          android_ripple={{ color: colors.ripple }}
          style={({ pressed }) => ({
            position: 'absolute',
            right: spacing['4'] + insets.right,
            bottom: spacing['4'],
            backgroundColor: pressed ? colors.actionPressed : colors.action,
            borderRadius: radius.full,
            paddingHorizontal: spacing['4'],
            minHeight: 52,
            flexDirection: 'row',
            alignItems: 'center',
            gap: spacing['2'],
            elevation: elevation.md,
          })}
        >
          <Icon name="plus" size={20} color={colors.actionText} />
          <Text style={{ color: colors.actionText, fontSize: fontSize.base, fontWeight: fontWeight.semibold }}>
            {t('vault.create', language)}
          </Text>
        </Pressable>
      ) : null}

      {/* 分组树 BottomSheet */}
      <BottomSheet
        visible={groupSheetOpen}
        onClose={() => setGroupSheetOpen(false)}
        title="按分组筛选"
        subtitle={`${groups.filter((g) => !g.isRecycleBin).length} 个分组`}
      >
        <View style={{ gap: spacing['1'] }}>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`全部条目，${activeEntries.length} 条`}
            accessibilityState={{ selected: filter === 'all' }}
            onPress={() => {
              setFilter('all');
              setGroupSheetOpen(false);
            }}
            android_ripple={{ color: colors.ripple }}
            style={{
              flexDirection: 'row',
              alignItems: 'center',
              gap: spacing['2'],
              minHeight: 48,
              paddingLeft: spacing['2'],
              paddingRight: spacing['3'],
              borderRadius: radius.md,
              backgroundColor: filter === 'all' ? colors.actionSubtle : 'transparent',
            }}
          >
            <Icon name="vault" size={18} color={filter === 'all' ? colors.actionSubtleText : colors.textSecondary} />
            <Text
              style={{
                flex: 1,
                color: filter === 'all' ? colors.actionSubtleText : colors.text,
                fontSize: fontSize.sm,
                fontWeight: fontWeight.semibold,
              }}
            >
              全部条目
            </Text>
            <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>
              {activeEntries.length}
            </Text>
            {filter === 'all' ? <Icon name="check" size={16} color={colors.actionSubtleText} /> : null}
          </Pressable>
          {orderedTree.map(({ group, depth, count }) => {
            const active = filter === `group:${group.id}`;
            return (
              <Pressable
                key={group.id}
                accessibilityRole="button"
                accessibilityLabel={`${group.name}，${count} 条`}
                accessibilityState={{ selected: active }}
                onPress={() => {
                  setFilter(`group:${group.id}`);
                  setGroupSheetOpen(false);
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
                    fontWeight: fontWeight.semibold,
                  }}
                >
                  {group.name}
                </Text>
                <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>
                  {count}
                </Text>
                {active ? <Icon name="check" size={16} color={colors.actionSubtleText} /> : null}
              </Pressable>
            );
          })}
          {recycledCount > 0 ? (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={`回收站，${recycledCount} 条`}
              onPress={() => {
                setFilter('recycle');
                setGroupSheetOpen(false);
              }}
              android_ripple={{ color: colors.ripple }}
              style={{
                flexDirection: 'row',
                alignItems: 'center',
                gap: spacing['2'],
                minHeight: 48,
                paddingHorizontal: spacing['2'],
                borderRadius: radius.md,
                borderTopWidth: 1,
                borderTopColor: colors.borderSubtle,
                marginTop: spacing['1'],
              }}
            >
              <Icon name="trash" size={18} color={colors.danger} />
              <Text style={{ flex: 1, color: colors.danger, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                回收站
              </Text>
              <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>
                {recycledCount}
              </Text>
            </Pressable>
          ) : null}
        </View>
        <Button
          label="管理分组"
          variant="secondary"
          leftIcon="folder"
          onPress={() => {
            setGroupSheetOpen(false);
            onOpenGroupManager();
          }}
        />
      </BottomSheet>

      {/* 排序与附加筛选 BottomSheet */}
      <BottomSheet visible={sortSheetOpen} onClose={() => setSortSheetOpen(false)} title="排序与筛选">
        <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
          排序字段
        </Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
          {(
            [
              { key: 'modified', label: '最近修改' },
              { key: 'title', label: '标题 A–Z' },
              { key: 'created', label: '最近创建' },
            ] as ReadonlyArray<{ key: SortField; label: string }>
          ).map((opt) => (
            <FilterChip
              key={opt.key}
              label={opt.label}
              selected={sortField === opt.key}
              showCheck
              onPress={() => setSortField(opt.key)}
            />
          ))}
        </View>
        <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
          排序方向
        </Text>
        <View style={{ flexDirection: 'row', gap: spacing['2'] }}>
          <FilterChip
            label="升序"
            selected={sortDirection === 'asc'}
            showCheck
            onPress={() => setSortDirection('asc')}
          />
          <FilterChip
            label="降序"
            selected={sortDirection === 'desc'}
            showCheck
            onPress={() => setSortDirection('desc')}
          />
        </View>
        <SurfaceCard nested style={{ marginTop: spacing['1'] }}>
          <SwitchRow
            label="仅看已过期"
            value={onlyExpired}
            onValueChange={setOnlyExpired}
            disabled={filter === 'recycle'}
          />
          <SwitchRow
            label="仅看含附件"
            value={onlyAttachments}
            onValueChange={setOnlyAttachments}
            disabled={filter === 'recycle'}
            topDivider
          />
        </SurfaceCard>
        <Button label="完成" onPress={() => setSortSheetOpen(false)} />
      </BottomSheet>

      {/* 长按快捷操作 BottomSheet */}
      <BottomSheet
        visible={actionsEntry !== null}
        onClose={() => setActionsEntry(null)}
        title={actionsEntry?.title}
        subtitle={actionsEntry?.username || actionsEntry?.url || actionsEntry?.groupPath}
      >
        {actionsEntry ? (
          <View style={{ gap: spacing['1'] }}>
            {actionsEntry.username ? (
              <ActionSheetRow
                icon="user"
                label="复制用户名"
                onPress={() => {
                  const entry = actionsEntry;
                  setActionsEntry(null);
                  quickCopy(entry, 'username');
                }}
              />
            ) : null}
            {actionsEntry.hasPassword ? (
              <ActionSheetRow
                icon="copy"
                label="复制密码"
                onPress={() => {
                  const entry = actionsEntry;
                  setActionsEntry(null);
                  quickCopy(entry, 'password');
                }}
              />
            ) : null}
            {actionsEntry.hasTotp ? (
              <ActionSheetRow
                icon="totp"
                label="复制 2FA 验证码"
                onPress={() => {
                  const entry = actionsEntry;
                  setActionsEntry(null);
                  quickCopy(entry, 'totp');
                }}
              />
            ) : null}
            {!isReadOnly && !actionsEntry.recycled ? (
              <>
                <ActionSheetRow
                  icon="star"
                  label={isFavoriteSummary(actionsEntry) ? '取消收藏' : '加入收藏'}
                  onPress={() => {
                    const entry = actionsEntry;
                    setActionsEntry(null);
                    toggleFavoriteEntry(entry.id).catch((err) => {
                      showToast(err instanceof Error ? err.message : String(err), 'danger');
                    });
                  }}
                />
                <ActionSheetRow
                  icon="edit"
                  label="编辑条目"
                  onPress={() => {
                    const entry = actionsEntry;
                    setActionsEntry(null);
                    onEditEntry(entry.id);
                  }}
                />
                <ActionSheetRow
                  icon="copy"
                  label="复制为新条目"
                  onPress={() => {
                    const entry = actionsEntry;
                    setActionsEntry(null);
                    cloneEntry(entry.id).catch((err) => {
                      showToast(err instanceof Error ? err.message : String(err), 'danger');
                    });
                  }}
                />
                {filter !== 'totp-live' ? (
                  <ActionSheetRow
                    icon="check"
                    label="进入批量选择"
                    onPress={() => {
                      const entry = actionsEntry;
                      setActionsEntry(null);
                      setBatchSelectedIds([entry.id]);
                    }}
                  />
                ) : null}
                <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle, marginTop: spacing['1'], paddingTop: spacing['1'] }}>
                  <ActionSheetRow
                    icon="trash"
                    label="移入回收站"
                    tone="danger"
                    onPress={() => {
                      const entry = actionsEntry;
                      setActionsEntry(null);
                      deleteEntry(entry.id, false).catch((err) => {
                        showToast(err instanceof Error ? err.message : String(err), 'danger');
                      });
                    }}
                  />
                </View>
              </>
            ) : null}
            {!isReadOnly && actionsEntry.recycled ? (
              <>
                <ActionSheetRow
                  icon="refresh"
                  label="恢复到密码库"
                  onPress={() => {
                    const entry = actionsEntry;
                    setActionsEntry(null);
                    restoreEntry(entry.id).catch((err) => {
                      showToast(err instanceof Error ? err.message : String(err), 'danger');
                    });
                  }}
                />
                <View style={{ borderTopWidth: 1, borderTopColor: colors.borderSubtle, marginTop: spacing['1'], paddingTop: spacing['1'] }}>
                  <ActionSheetRow
                    icon="trash"
                    label="永久删除"
                    tone="danger"
                    onPress={() => {
                      const entry = actionsEntry;
                      setActionsEntry(null);
                      setPermDeleteTarget(entry);
                    }}
                  />
                </View>
              </>
            ) : null}
          </View>
        ) : null}
      </BottomSheet>

      {/* 标签筛选 BottomSheet */}
      <BottomSheet visible={tagSheetOpen} onClose={() => setTagSheetOpen(false)} title="按标签筛选">
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
          {allTags.map(([tagName, count]) => (
            <FilterChip
              key={tagName}
              label={`#${tagName} (${count})`}
              selected={filter === `tag:${tagName}`}
              showCheck
              onPress={() => {
                setFilter(filter === `tag:${tagName}` ? 'all' : `tag:${tagName}`);
                setTagSheetOpen(false);
              }}
            />
          ))}
        </View>
      </BottomSheet>

      {/* 批量移动目标分组 BottomSheet */}
      <BottomSheet
        visible={batchMoveSheetOpen}
        onClose={() => setBatchMoveSheetOpen(false)}
        title="批量移动到分组"
        subtitle={`将所选 ${batchSelectedIds?.length ?? 0} 条凭据移至目标分组`}
      >
        <View style={{ gap: spacing['1'] }}>
          {orderedTree.map(({ group, depth }) => (
            <Pressable
              key={group.id}
              accessibilityRole="button"
              accessibilityLabel={`移动到 ${group.name}`}
              disabled={batchBusy}
              onPress={async () => {
                if (!batchSelectedIds || batchSelectedIds.length === 0) return;
                setBatchBusy(true);
                try {
                  await batchMoveEntries(batchSelectedIds, group.id);
                  setBatchMoveSheetOpen(false);
                  setBatchSelectedIds(null);
                } catch (err) {
                  showToast(err instanceof Error ? err.message : String(err), 'danger');
                } finally {
                  setBatchBusy(false);
                }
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
              }}
            >
              <Icon name="folder" size={18} color={colors.textSecondary} />
              <Text numberOfLines={1} style={{ flex: 1, color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                {group.name}
              </Text>
            </Pressable>
          ))}
        </View>
      </BottomSheet>

      <ConfirmSheet
        visible={batchDeleteConfirmOpen}
        title={filter === 'recycle' ? '批量永久删除' : '批量移入回收站'}
        message={
          filter === 'recycle'
            ? `确定永久删除已选的 ${batchSelectedIds?.length ?? 0} 条凭据？此操作不可撤销。`
            : `确定将已选的 ${batchSelectedIds?.length ?? 0} 条凭据移入回收站？`
        }
        confirmLabel={filter === 'recycle' ? '永久删除' : '移入回收站'}
        confirmIcon="trash"
        destructive
        loading={batchBusy}
        onCancel={() => setBatchDeleteConfirmOpen(false)}
        onConfirm={async () => {
          if (!batchSelectedIds || batchSelectedIds.length === 0) return;
          setBatchBusy(true);
          try {
            await batchDeleteEntries(batchSelectedIds, filter === 'recycle');
            setBatchDeleteConfirmOpen(false);
            setBatchSelectedIds(null);
          } catch (err) {
            showToast(err instanceof Error ? err.message : String(err), 'danger');
          } finally {
            setBatchBusy(false);
          }
        }}
      />

      <ConfirmSheet
        visible={permDeleteTarget !== null}
        title="永久删除条目"
        subtitle={permDeleteTarget?.title}
        message={`永久删除「${permDeleteTarget?.title ?? ''}」？删除后会记录同步墓碑，不可恢复。`}
        confirmLabel="永久删除"
        confirmIcon="trash"
        destructive
        loading={permDeleteBusy}
        onCancel={() => {
          if (!permDeleteBusy) setPermDeleteTarget(null);
        }}
        onConfirm={async () => {
          if (!permDeleteTarget) return;
          setPermDeleteBusy(true);
          try {
            await deleteEntry(permDeleteTarget.id, true);
            setPermDeleteTarget(null);
          } catch (err) {
            showToast(err instanceof Error ? err.message : String(err), 'danger');
          } finally {
            setPermDeleteBusy(false);
          }
        }}
      />

      <ConfirmSheet
        visible={emptyBinConfirmOpen}
        title="清空回收站"
        message={`永久删除回收站内全部 ${recycledCount} 条记录？此操作不可撤销。`}
        confirmLabel="永久清空"
        confirmIcon="trash"
        destructive
        loading={emptyBinBusy}
        onCancel={() => setEmptyBinConfirmOpen(false)}
        onConfirm={async () => {
          setEmptyBinBusy(true);
          try {
            await emptyRecycleBin();
            setEmptyBinConfirmOpen(false);
            setFilter('all');
          } catch (err) {
            showToast(err instanceof Error ? err.message : String(err), 'danger');
          } finally {
            setEmptyBinBusy(false);
          }
        }}
      />

      <ProfileSwitcherSheet
        visible={switcherOpen}
        onClose={() => setSwitcherOpen(false)}
        onAddVault={() => {
          setSwitcherOpen(false);
          onOpenSourceSetup('webdav');
        }}
      />
    </View>
  );
}
