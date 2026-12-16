/**
 * 条目新建与编辑页（EntryEditorScreen）：
 * - 新建态轻量 KDBX 兼容模板（网站/银行卡/安全笔记/Wi-Fi/API 密钥），100% 标准 KDBX 字段；
 * - 表单脏状态离开防呆 BottomSheet（保存修改 / 放弃更改 / 继续编辑）；
 * - 内嵌密码生成器 BottomSheet，确认「填入密码」才替换原密码；
 * - 2FA 渐进式披露、常用标签联想、快捷到期日、加密自定义字段显示切换、新建态附件暂存。
 */
import React, { useMemo, useRef, useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';
import {
  formatTotpUri,
  fromBase64,
  parseTotpInput,
  wipeBytes,
  type ParsedTotpItem,
  type TotpSecretEncoding,
  type TotpSourceFormat,
} from '../../kdbx';
import { getNativeQr, getNativeStorage, type InstalledAppInfo } from '../../native';
import { useTheme } from '../../theme';
import { BottomSheet } from '../components/BottomSheet';
import { EntryAvatar } from '../components/EntryAvatar';
import { GeneratorSheet } from '../components/GeneratorSheet';
import { Icon, type IconName } from '../components/Icon';
import {
  AlertBanner,
  Badge,
  Button,
  FilterChip,
  FormField,
  SearchBar,
  SectionHeader,
  SurfaceCard,
  SwitchRow,
} from '../components/Primitives';
import { ContentFrame, ScreenHeader, useSafeInsets } from '../components/SafeLayout';
import { StrengthMeter } from '../components/StrengthMeter';
import { TotpCard } from '../components/TotpCard';
import { useKeyboardPadding } from '../components/useKeyboardPadding';
import { useBackGuard } from '../state/RouteStack';
import { useVaultCoordinator } from '../state/VaultCoordinator';

const LEGACY_TOTP_KEYS = [
  'TOTP',
  'TimeOtp-Secret-Base32',
  'TimeOtp-Secret-Hex',
  'TimeOtp-Secret-Base64',
  'TimeOtp-Secret-UTF8',
  'TimeOtp-Length',
  'TimeOtp-Period',
  'TimeOtp-Algorithm',
  'TOTP Seed',
  'TOTP Settings',
] as const;

const TOTP_INTERNAL_KEYS: Record<string, true> = {
  otp: true,
  TOTP: true,
  'TimeOtp-Secret-Base32': true,
  'TimeOtp-Secret-Hex': true,
  'TimeOtp-Secret-Base64': true,
  'TimeOtp-Secret-UTF8': true,
  'TimeOtp-Length': true,
  'TimeOtp-Period': true,
  'TimeOtp-Algorithm': true,
  'TOTP Seed': true,
  'TOTP Settings': true,
};

const TOTP_ENCODING_OPTIONS: readonly { readonly value: TotpSecretEncoding; readonly label: string }[] = [
  { value: 'auto', label: '自动' },
  { value: 'base32', label: 'Base32' },
  { value: 'base64', label: 'Base64' },
  { value: 'hex', label: 'Hex (16进制)' },
  { value: 'utf8', label: 'UTF-8' },
];

function formatSourceLabel(fmt: TotpSourceFormat): string {
  switch (fmt) {
    case 'otpauth-uri':
      return 'otpauth://';
    case 'google-migration':
      return 'Google 迁移码';
    case 'steam-uri':
      return 'Steam Guard';
    case 'base32':
      return 'Base32';
    case 'hex':
      return 'Hex';
    case 'base64':
      return 'Base64';
    case 'utf8':
      return 'UTF-8';
  }
}

interface EditableCustomField {
  readonly id: number;
  readonly originalKey?: string;
  key: string;
  value: string;
  protected: boolean;
}

interface StagedAttachment {
  readonly id: number;
  readonly name: string;
  readonly bytes: Uint8Array;
}

interface EntryTemplate {
  readonly key: string;
  readonly label: string;
  readonly icon: IconName;
  readonly titlePlaceholder: string;
  readonly iconId: number;
  readonly fields: ReadonlyArray<{ readonly key: string; readonly protected: boolean }>;
}

const ENTRY_TEMPLATES: readonly EntryTemplate[] = [
  { key: 'login', label: '网站登录', icon: 'globe', titlePlaceholder: 'GitHub', iconId: 1, fields: [] },
  {
    key: 'bank',
    label: '银行卡',
    icon: 'bank',
    titlePlaceholder: '招商银行储蓄卡',
    iconId: 37,
    fields: [
      { key: '卡号', protected: true },
      { key: '有效期', protected: false },
      { key: 'CVV', protected: true },
    ],
  },
  { key: 'note', label: '安全笔记', icon: 'file', titlePlaceholder: '恢复代码', iconId: 0, fields: [] },
  {
    key: 'wifi',
    label: 'Wi-Fi',
    icon: 'wifi',
    titlePlaceholder: '家庭 Wi-Fi',
    iconId: 62,
    fields: [
      { key: '网络名称', protected: false },
      { key: '加密方式', protected: false },
    ],
  },
  {
    key: 'api',
    label: '软件/API 密钥',
    icon: 'terminal',
    titlePlaceholder: 'OpenAI API',
    iconId: 23,
    fields: [
      { key: '服务商', protected: false },
      { key: '密钥 ID', protected: true },
    ],
  },
];

const ICON_PICKER_OPTIONS: ReadonlyArray<{ readonly id: number; readonly label: string }> = [
  { id: 0, label: '自动首字母' },
  { id: 19, label: '邮箱' },
  { id: 23, label: '开发/API' },
  { id: 37, label: '银行卡' },
  { id: 43, label: '安全盾' },
  { id: 48, label: '文件夹' },
  { id: 59, label: '社交/云' },
  { id: 62, label: 'Wi-Fi' },
  { id: 65, label: '手机应用' },
  { id: 68, label: '服务器' },
];

function offsetDateString(days: number): string {
  const d = new Date(Date.now() + days * 86_400_000);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

export function EntryEditorScreen({
  entryId,
  prefill,
  onClose,
  onSaved,
}: {
  readonly entryId?: string;
  readonly prefill?: { title?: string; username?: string; password?: string; url?: string };
  readonly onClose: () => void;
  readonly onSaved: (savedId: string) => void;
}): React.JSX.Element {
  const { colors, spacing, radius, fontSize, fontWeight } = useTheme();
  const insets = useSafeInsets();
  const keyboardPadding = useKeyboardPadding();
  const {
    vaultRevision,
    entries: vaultEntries,
    groups,
    crypto,
    getEntryDetail,
    readEntryField,
    readEntryTotp,
    upsertEntry,
    addAttachment,
    removeAttachment,
    listInstalledApps,
    copySensitive,
    runWithAutoLockSuspended,
    haptic,
    showToast,
  } = useVaultCoordinator();

  const existing = useMemo(() => {
    void vaultRevision;
    if (!entryId) return null;
    try {
      return getEntryDetail(entryId);
    } catch {
      return null;
    }
  }, [entryId, getEntryDetail, vaultRevision]);

  const selectableGroups = useMemo(() => groups.filter((g) => !g.isRecycleBin), [groups]);
  const sortedGroups = useMemo(
    () => [...selectableGroups].sort((a, b) => (a.path || a.name).localeCompare(b.path || b.name, 'zh-CN')),
    [selectableGroups],
  );

  const initialTotp = useMemo(() => {
    if (!existing) return '';
    const direct = readEntryField(existing.id, 'otp');
    if (direct) return direct;
    const cfg = readEntryTotp(existing.id);
    return cfg ? formatTotpUri(cfg, existing.username || existing.title) : '';
  }, [existing, readEntryField, readEntryTotp]);

  const initialCustomFields = useMemo<EditableCustomField[]>(() => {
    if (!existing) return [];
    return existing.customFields
      .filter((f) => !TOTP_INTERNAL_KEYS[f.key])
      .map((f, idx) => ({
        id: idx + 1,
        originalKey: f.key,
        key: f.key,
        value: f.protected ? readEntryField(existing.id, f.key) : (f.value ?? ''),
        protected: f.protected,
      }));
  }, [existing, readEntryField]);

  const [groupId, setGroupId] = useState(existing?.groupId ?? selectableGroups[0]?.id ?? '');
  const [title, setTitle] = useState(existing?.title ?? prefill?.title ?? '');
  const [username, setUsername] = useState(
    existing ? (prefill?.username || existing.username) : (prefill?.username ?? ''),
  );
  const [password, setPassword] = useState(
    existing ? (prefill?.password ?? readEntryField(existing.id, 'Password')) : (prefill?.password ?? ''),
  );
  const [url, setUrl] = useState(existing?.url ?? prefill?.url ?? '');
  const [totpUri, setTotpUri] = useState(initialTotp);
  const [totpEncoding, setTotpEncoding] = useState<TotpSecretEncoding>('auto');
  const [totpDigitsMode, setTotpDigitsMode] = useState<'6' | '8' | 'steam'>('6');
  const [totpPeriod, setTotpPeriod] = useState<30 | 60>(30);
  const [totpAlgorithm, setTotpAlgorithm] = useState<'SHA1' | 'SHA256' | 'SHA512'>('SHA1');
  const [migrationCandidates, setMigrationCandidates] = useState<readonly ParsedTotpItem[]>([]);
  const [qrBusy, setQrBusy] = useState(false);
  const [manualTotpOpen, setManualTotpOpen] = useState(initialTotp.trim().length > 0);
  const [advancedTotpOpen, setAdvancedTotpOpen] = useState(false);
  const [tagsText, setTagsText] = useState(existing ? existing.tags.join(', ') : '');
  const [notes, setNotes] = useState(existing?.notes ?? '');
  const [expires, setExpires] = useState(existing?.expires ?? false);
  const [expiryDate, setExpiryDate] = useState(
    existing?.expiryTime ? existing.expiryTime.slice(0, 10) : '',
  );
  const [iconId, setIconId] = useState(existing?.iconId ?? 0);
  const [templateKey, setTemplateKey] = useState<string | null>(null);
  const nextFieldIdRef = useRef(1000);
  const templateFieldIdsRef = useRef<Set<number>>(new Set());
  const [customFields, setCustomFields] = useState<EditableCustomField[]>(() => initialCustomFields);
  const [removedKeys, setRemovedKeys] = useState<string[]>([]);
  const [stagedAttachments, setStagedAttachments] = useState<StagedAttachment[]>([]);
  const [saving, setSaving] = useState(false);
  const [errorText, setErrorText] = useState<string | null>(null);
  const [titleError, setTitleError] = useState('');
  const [expiryError, setExpiryError] = useState('');
  const [totpError, setTotpError] = useState('');
  const [generatorOpen, setGeneratorOpen] = useState(false);
  const [groupSheetOpen, setGroupSheetOpen] = useState(false);
  const [iconPickerOpen, setIconPickerOpen] = useState(false);
  const [appPickerOpen, setAppPickerOpen] = useState(false);
  const [appPickerLoading, setAppPickerLoading] = useState(false);
  const [installedApps, setInstalledApps] = useState<readonly InstalledAppInfo[]>([]);
  const [appQuery, setAppQuery] = useState('');
  const [leaveSheetOpen, setLeaveSheetOpen] = useState(false);
  const scrollViewRef = useRef<React.ComponentRef<typeof ScrollView> | null>(null);
  const allowLeaveRef = useRef(false);

  const filteredApps = useMemo(() => {
    const q = appQuery.trim().toLowerCase();
    if (!q) return installedApps.slice(0, 60);
    return installedApps
      .filter((a) => a.label.toLowerCase().includes(q) || a.packageName.toLowerCase().includes(q))
      .slice(0, 60);
  }, [appQuery, installedApps]);

  const handleOpenAppPicker = async () => {
    setAppPickerOpen(true);
    setAppQuery('');
    if (installedApps.length > 0) return;
    setAppPickerLoading(true);
    try {
      const list = await listInstalledApps();
      setInstalledApps(list);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err), 'danger');
    } finally {
      setAppPickerLoading(false);
    }
  };

  const handleSelectAndroidApp = (app: InstalledAppInfo) => {
    const appUri = `androidapp://${app.packageName}`;
    if (!url.trim() || url.trim().toLowerCase().startsWith('androidapp://')) {
      setUrl(appUri);
      if (!title.trim()) setTitle(app.label);
    } else {
      // 保留原主网址，并将 androidapp:// 写入标准多网址自定义字段，支持网站 + App 双匹配
      const existingIndex = customFields.findIndex((f) => f.value.trim().toLowerCase() === appUri.toLowerCase());
      if (existingIndex === -1) {
        let nextNum = 1;
        while (customFields.some((f) => f.key.trim() === `KP2A_URL_${nextNum}`)) nextNum += 1;
        setCustomFields((prev) => [
          ...prev,
          { id: nextFieldIdRef.current++, key: `KP2A_URL_${nextNum}`, value: appUri, protected: false },
        ]);
      }
      showToast(`已关联应用 ${app.label}（保留原网址）`, 'success');
    }
    setAppPickerOpen(false);
  };

  const template = templateKey ? ENTRY_TEMPLATES.find((t) => t.key === templateKey) ?? null : null;
  const selectedGroup = selectableGroups.find((g) => g.id === groupId) ?? null;
  const selectedGroupLabel = selectedGroup ? selectedGroup.path || selectedGroup.name : '选择分组';

  const snapshot = JSON.stringify({
    groupId,
    title,
    username,
    password,
    url,
    totpUri,
    totpEncoding,
    totpDigitsMode,
    totpPeriod,
    totpAlgorithm,
    tagsText,
    notes,
    expires,
    expiryDate,
    iconId,
    templateKey,
    customFields: customFields.map((f) => ({
      originalKey: f.originalKey,
      key: f.key,
      value: f.value,
      protected: f.protected,
    })),
    stagedAttachments: stagedAttachments.map((a) => a.name),
  });
  const initialSnapshotRef = useRef<string | null>(null);
  if (initialSnapshotRef.current === null) {
    initialSnapshotRef.current = snapshot;
  }
  const isDirty = snapshot !== initialSnapshotRef.current;

  // 安卓物理/手势返回：未保存脏状态优先拦截并弹出确认抽屉
  useBackGuard(() => {
    if (allowLeaveRef.current || !isDirty) return false;
    setLeaveSheetOpen(true);
    return true;
  });

  const requestLeave = () => {
    if (allowLeaveRef.current || !isDirty) {
      allowLeaveRef.current = true;
      onClose();
      return;
    }
    setLeaveSheetOpen(true);
  };

  const isRawSecretInput =
    totpUri.trim().length > 0 && !/^otpauth(-migration)?:\/\//i.test(totpUri.trim());

  const parsedTotpResult = useMemo(() => {
    const trimmed = totpUri.trim();
    if (!trimmed) return null;
    return parseTotpInput(trimmed, {
      encoding: totpEncoding,
      algorithm: totpAlgorithm,
      digits: totpDigitsMode === 'steam' ? 5 : totpDigitsMode === '8' ? 8 : 6,
      period: totpPeriod,
      encoder: totpDigitsMode === 'steam' ? 'steam' : 'default',
      fallbackIssuer: title.trim() || undefined,
      fallbackAccount: username.trim() || title.trim() || undefined,
    });
  }, [title, totpAlgorithm, totpDigitsMode, totpEncoding, totpPeriod, totpUri, username]);

  const existingTags = useMemo(() => {
    const set = new Set<string>();
    for (const entry of vaultEntries) {
      for (const tag of entry.tags) set.add(tag);
    }
    return Array.from(set).sort((a, b) => a.localeCompare(b)).slice(0, 14);
  }, [vaultEntries]);

  const currentTags = useMemo(
    () =>
      tagsText
        .split(/[,;，；]+/)
        .map((s) => s.trim())
        .filter(Boolean),
    [tagsText],
  );

  const applyTemplate = (tpl: EntryTemplate) => {
    setTemplateKey(tpl.key);
    setIconId(tpl.iconId);
    const oldTemplateIds = templateFieldIdsRef.current;
    const nextTemplateFields = tpl.fields.map((field) => ({
      id: nextFieldIdRef.current++,
      key: field.key,
      value: '',
      protected: field.protected,
    }));
    templateFieldIdsRef.current = new Set(nextTemplateFields.map((f) => f.id));
    setCustomFields((prev) => [
      ...prev.filter((f) => !oldTemplateIds.has(f.id) || f.value.trim().length > 0),
      ...nextTemplateFields,
    ]);
  };

  const applyImportedTotpItem = (item: ParsedTotpItem) => {
    setTotpUri(item.canonicalUri);
    setTotpError('');
    setMigrationCandidates([]);
    if (!title.trim() && item.config.issuer) {
      setTitle(item.config.issuer);
    }
    if (!username.trim() && item.config.account) {
      setUsername(item.config.account);
    }
    haptic('confirm');
    showToast(`已导入 2FA（${formatSourceLabel(item.sourceFormat)}）`, 'success');
  };

  const handleQrTextImported = (qrText: string) => {
    const parsed = parseTotpInput(qrText, {
      encoding: 'auto',
      fallbackIssuer: title.trim() || undefined,
      fallbackAccount: username.trim() || title.trim() || undefined,
    });
    if (!parsed.ok) {
      setTotpUri(qrText.trim());
      setTotpError('');
      setMigrationCandidates([]);
      setManualTotpOpen(true);
      haptic('reject');
      showToast(parsed.error, 'warning');
      return;
    }
    if (parsed.items.length === 1) {
      applyImportedTotpItem(parsed.items[0]!);
      return;
    }
    setMigrationCandidates(parsed.items);
    showToast(`检测到 ${parsed.items.length} 个 2FA 账号，请选择要绑定的项`, 'info');
  };

  const handleImportQr = async (mode: 'camera' | 'image') => {
    const nativeQr = getNativeQr();
    if (!nativeQr) {
      showToast('当前环境不支持原生二维码识别，请直接粘贴密钥或 otpauth:// 链接', 'warning');
      return;
    }
    setQrBusy(true);
    try {
      const res = await runWithAutoLockSuspended(() =>
        mode === 'camera' ? nativeQr.scanQrCode() : nativeQr.decodeQrFromImage(),
      );
      if (res?.text) {
        handleQrTextImported(res.text);
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消') && !msg.includes('CANCELED')) {
        showToast(msg, 'danger');
      }
    } finally {
      setQrBusy(false);
    }
  };

  const handleAddCustomField = () => {
    const id = nextFieldIdRef.current++;
    setCustomFields((prev) => [...prev, { id, key: '', value: '', protected: false }]);
  };

  const handlePickAttachmentForNewEntry = async () => {
    const native = getNativeStorage();
    if (!native) {
      setErrorText('当前环境无法选择本地附件文件。');
      return;
    }
    try {
      const doc = await runWithAutoLockSuspended(() => native.pickDocument());
      const b64 = await native.readDocumentBase64(doc.uri);
      const bytes = fromBase64(b64);
      const id = nextFieldIdRef.current++;
      setStagedAttachments((prev) => [...prev, { id, name: doc.displayName || 'attachment.bin', bytes }]);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      if (!msg.includes('取消')) setErrorText(msg);
    }
  };

  const handleSave = async (): Promise<boolean> => {
    setErrorText(null);
    setTitleError('');
    setExpiryError('');
    setTotpError('');

    if (!title.trim()) {
      const msg = '请填写标题。';
      setTitleError(msg);
      setErrorText(msg);
      scrollViewRef.current?.scrollTo({ y: 0, animated: true });
      return false;
    }

    let expiryIso: string | undefined;
    if (expires) {
      const trimmedDate = expiryDate.trim();
      if (!/^\d{4}-\d{2}-\d{2}$/.test(trimmedDate) || Number.isNaN(Date.parse(`${trimmedDate}T23:59:59Z`))) {
        const msg = '到期日期格式无效，请使用 YYYY-MM-DD（例如 2027-06-30）。';
        setExpiryError(msg);
        setErrorText(msg);
        scrollViewRef.current?.scrollTo({ y: 0, animated: true });
        return false;
      }
      expiryIso = `${trimmedDate}T23:59:59Z`;
    }

    let normalizedTotpUri = '';
    if (totpUri.trim().length > 0) {
      if (!parsedTotpResult || !parsedTotpResult.ok) {
        const msg = parsedTotpResult?.error ?? '2FA 密钥格式无效，请检查后重试。';
        setTotpError(msg);
        setErrorText(msg);
        scrollViewRef.current?.scrollTo({ y: 0, animated: true });
        return false;
      }
      if (parsedTotpResult.items.length > 1) {
        setMigrationCandidates(parsedTotpResult.items);
        const msg = '检测到多个 Google 迁移 2FA 账号，请先点选要绑定到当前条目的那一条。';
        setTotpError(msg);
        setErrorText(msg);
        scrollViewRef.current?.scrollTo({ y: 0, animated: true });
        return false;
      }
      normalizedTotpUri = parsedTotpResult.items[0]!.canonicalUri;
    }

    setSaving(true);
    try {
      const deletedSet = new Set<string>(removedKeys);
      for (const f of customFields) {
        if (f.originalKey && f.originalKey !== f.key.trim()) {
          deletedSet.add(f.originalKey);
        }
      }
      const totpChanged = normalizedTotpUri !== initialTotp.trim();
      if (totpChanged) {
        for (const legacyKey of LEGACY_TOTP_KEYS) {
          deletedSet.add(legacyKey);
        }
      }

      const patches = [
        ...Array.from(deletedSet).map((key) => ({ key, value: null as string | null })),
        ...customFields
          .filter((f) => f.key.trim().length > 0)
          .map((f) => ({ key: f.key.trim(), value: f.value, protected: f.protected })),
      ];

      const saved = await upsertEntry({
        id: existing?.id,
        groupId: groupId || undefined,
        title: title.trim(),
        username: username.trim(),
        password,
        url: url.trim(),
        iconId,
        totpUri: totpChanged || !existing ? normalizedTotpUri : undefined,
        tags: currentTags,
        notes,
        expires,
        expiryTime: expiryIso,
        customFields: patches,
      });

      // 新建态暂存附件在条目落库后一次性写入
      for (const att of stagedAttachments) {
        await addAttachment(saved.id, att.name, att.bytes);
        wipeBytes(att.bytes);
      }
      allowLeaveRef.current = true;
      onSaved(saved.id);
      return true;
    } catch (err) {
      setErrorText(err instanceof Error ? err.message : String(err));
      scrollViewRef.current?.scrollTo({ y: 0, animated: true });
      return false;
    } finally {
      setSaving(false);
    }
  };

  const totpSummaryLabel = `${totpAlgorithm} · ${totpDigitsMode === 'steam' ? 'Steam 5位' : `${totpDigitsMode}位`} · ${totpPeriod}s`;

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <ScreenHeader
        title={existing ? '编辑条目' : '新建条目'}
        left={<Button label="取消" variant="ghost" compact onPress={requestLeave} />}
        right={
          <Button
            label="保存"
            variant="primary"
            compact
            onPress={() => {
              void handleSave();
            }}
            loading={saving}
          />
        }
      />

      <ScrollView
        ref={scrollViewRef}
        contentContainerStyle={{
          paddingTop: spacing['4'],
          paddingBottom: spacing['8'] + keyboardPadding,
          paddingLeft: spacing['4'] + insets.left,
          paddingRight: spacing['4'] + insets.right,
        }}
        keyboardShouldPersistTaps="handled"
      >
        <ContentFrame style={{ gap: spacing['4'] }}>
          {errorText ? <AlertBanner title="无法保存" message={errorText} tone="danger" /> : null}
          {existing && prefill?.password ? (
            <AlertBanner
              title="已填入自动填充捕获的新密码"
              message="请核对用户名与密码无误后点击右上角保存，原密码将自动归档至历史版本。"
              tone="info"
            />
          ) : null}

          {/* 仅新建态：轻量 KDBX 兼容模板 */}
          {!existing ? (
            <SurfaceCard>
              <SectionHeader title="选择模板" />
              <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
                {ENTRY_TEMPLATES.map((tpl) => (
                  <FilterChip
                    key={tpl.key}
                    label={tpl.label}
                    icon={tpl.icon}
                    selected={templateKey === tpl.key}
                    showCheck
                    onPress={() => applyTemplate(tpl)}
                  />
                ))}
              </View>
            </SurfaceCard>
          ) : null}

          <SurfaceCard>
            {selectableGroups.length > 1 ? (
              <View style={{ marginBottom: spacing['4'] }}>
                <SectionHeader title="分组" />
                <SurfaceCard
                  nested
                  onPress={() => setGroupSheetOpen(true)}
                  accessibilityLabel={`当前分组 ${selectedGroupLabel}，点按切换分组`}
                  style={{ minHeight: 48, justifyContent: 'center' }}
                >
                  <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'] }}>
                    <Icon name="folder" size={18} color={colors.textSecondary} />
                    <Text
                      numberOfLines={1}
                      style={{ flex: 1, color: colors.text, fontSize: fontSize.base }}
                    >
                      {selectedGroupLabel}
                    </Text>
                    <Icon name="chevron-right" size={18} color={colors.textMuted} />
                  </View>
                </SurfaceCard>
              </View>
            ) : null}

            <View
              style={{
                flexDirection: 'row',
                alignItems: 'center',
                gap: spacing['3'],
                marginBottom: spacing['3'],
              }}
            >
              <Pressable
                accessibilityRole="button"
                accessibilityLabel="更换条目图标"
                onPress={() => setIconPickerOpen(true)}
                android_ripple={{ color: colors.ripple }}
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  gap: spacing['2'],
                  paddingVertical: spacing['1'],
                  paddingRight: spacing['3'],
                  borderRadius: radius.md,
                }}
              >
                <EntryAvatar title={title || '条目'} url={url} iconId={iconId} size={44} />
                <View>
                  <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                    条目图标
                  </Text>
                  <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                    {ICON_PICKER_OPTIONS.find((opt) => opt.id === iconId)?.label ?? `图标 #${iconId}`} · 点按更换
                  </Text>
                </View>
              </Pressable>
            </View>

            <FormField
              label="标题"
              value={title}
              onChangeText={(text) => {
                setTitle(text);
                if (titleError) setTitleError('');
              }}
              placeholder={template?.titlePlaceholder ?? 'GitHub'}
              error={titleError}
            />
            <FormField label="用户名" value={username} onChangeText={setUsername} placeholder="alice@example.com" />
            <FormField
              label="密码"
              value={password}
              onChangeText={setPassword}
              placeholder="••••••••"
              secure
              monospace
              rightAction={{ label: '生成', icon: 'sparkles', onPress: () => setGeneratorOpen(true) }}
            />
            {password.length > 0 ? (
              <View style={{ marginTop: -spacing['2'], marginBottom: spacing['4'] }}>
                <StrengthMeter password={password} />
              </View>
            ) : null}
            <FormField
              label="网址"
              value={url}
              onChangeText={setUrl}
              placeholder="https://github.com 或 androidapp://包名"
              keyboardType="url"
              rightAction={{
                label: '选应用',
                icon: 'smartphone',
                onPress: () => handleOpenAppPicker().catch(() => {}),
              }}
            />
          </SurfaceCard>

          {/* 2FA 卡片：默认极简两按钮 + 手动输入折叠 */}
          <SurfaceCard>
            <SectionHeader title="双因素认证 (2FA)" />
            <View style={{ flexDirection: 'row', gap: spacing['2'], marginBottom: spacing['3'] }}>
              <Button
                label="扫二维码"
                variant="secondary"
                leftIcon="qr"
                loading={qrBusy}
                style={{ flex: 1 }}
                onPress={() => handleImportQr('camera')}
              />
              <Button
                label="从相册导入"
                variant="secondary"
                leftIcon="image"
                disabled={qrBusy}
                style={{ flex: 1 }}
                onPress={() => handleImportQr('image')}
              />
            </View>

            {totpUri.trim().length === 0 && !manualTotpOpen ? (
              <Pressable
                accessibilityRole="button"
                accessibilityLabel="手动输入密钥或 otpauth:// 链接"
                onPress={() => setManualTotpOpen(true)}
                android_ripple={{ color: colors.ripple }}
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  justifyContent: 'space-between',
                  minHeight: 48,
                  paddingHorizontal: spacing['2'],
                  borderRadius: radius.md,
                }}
              >
                <Text style={{ color: colors.action, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                  手动输入密钥或 otpauth:// 链接
                </Text>
                <Icon name="chevron-down" size={18} color={colors.action} />
              </Pressable>
            ) : (
              <>
                <FormField
                  label="密钥或链接"
                  value={totpUri}
                  onChangeText={(text) => {
                    setTotpUri(text);
                    setTotpError('');
                    if (migrationCandidates.length > 0) setMigrationCandidates([]);
                  }}
                  placeholder="otpauth://totp/... 或粘贴 Base32 密钥"
                  monospace
                  clearable
                  onClear={() => {
                    setTotpUri('');
                    setTotpError('');
                    setMigrationCandidates([]);
                    setManualTotpOpen(false);
                  }}
                  error={totpError}
                />

                {isRawSecretInput ? (
                  <View style={{ marginTop: -spacing['2'], marginBottom: spacing['3'] }}>
                    <Pressable
                      accessibilityRole="button"
                      accessibilityLabel={`高级参数 ${totpSummaryLabel}`}
                      accessibilityState={{ expanded: advancedTotpOpen }}
                      onPress={() => setAdvancedTotpOpen((v) => !v)}
                      android_ripple={{ color: colors.ripple }}
                      style={{
                        flexDirection: 'row',
                        alignItems: 'center',
                        justifyContent: 'space-between',
                        minHeight: 48,
                        paddingHorizontal: spacing['2'],
                        borderRadius: radius.md,
                        backgroundColor: colors.surfaceSunken,
                      }}
                    >
                      <Text style={{ color: colors.textSecondary, fontSize: fontSize.sm }}>
                        高级参数 ({totpSummaryLabel})
                      </Text>
                      <Icon name={advancedTotpOpen ? 'chevron-up' : 'chevron-down'} size={18} color={colors.textMuted} />
                    </Pressable>

                    {advancedTotpOpen ? (
                      <View style={{ gap: spacing['3'], marginTop: spacing['3'] }}>
                        <View>
                          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginBottom: spacing['1'] }}>
                            编码
                          </Text>
                          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: spacing['2'] }}>
                            {TOTP_ENCODING_OPTIONS.map((opt) => (
                              <FilterChip
                                key={opt.value}
                                label={opt.label}
                                selected={totpEncoding === opt.value}
                                showCheck
                                onPress={() => setTotpEncoding(opt.value)}
                              />
                            ))}
                          </ScrollView>
                        </View>
                        <View>
                          <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginBottom: spacing['1'] }}>
                            位数与周期
                          </Text>
                          <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
                            {(['6', '8', 'steam'] as const).map((mode) => (
                              <FilterChip
                                key={mode}
                                label={mode === 'steam' ? 'Steam 5位' : `${mode} 位`}
                                selected={totpDigitsMode === mode}
                                showCheck
                                onPress={() => setTotpDigitsMode(mode)}
                              />
                            ))}
                            {([30, 60] as const).map((sec) => (
                              <FilterChip
                                key={sec}
                                label={`${sec}s`}
                                selected={totpPeriod === sec}
                                showCheck
                                onPress={() => setTotpPeriod(sec)}
                              />
                            ))}
                          </View>
                        </View>
                        {totpDigitsMode !== 'steam' ? (
                          <View>
                            <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, marginBottom: spacing['1'] }}>
                              算法
                            </Text>
                            <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
                              {(['SHA1', 'SHA256', 'SHA512'] as const).map((alg) => (
                                <FilterChip
                                  key={alg}
                                  label={alg}
                                  selected={totpAlgorithm === alg}
                                  showCheck
                                  onPress={() => setTotpAlgorithm(alg)}
                                />
                              ))}
                            </View>
                          </View>
                        ) : null}
                      </View>
                    ) : null}
                  </View>
                ) : null}
              </>
            )}

            {migrationCandidates.length > 1 ? (
              <View style={{ gap: spacing['2'], marginBottom: spacing['2'] }}>
                <Text style={{ color: colors.textSecondary, fontSize: fontSize.xs, fontWeight: fontWeight.semibold }}>
                  选择要绑定的迁移账号（共 {migrationCandidates.length} 项）
                </Text>
                {migrationCandidates.map((item, idx) => (
                  <Pressable
                    key={`${item.canonicalUri}-${idx}`}
                    accessibilityRole="button"
                    accessibilityLabel={`绑定 ${item.config.issuer || item.config.account || `账号 ${idx + 1}`}`}
                    onPress={() => applyImportedTotpItem(item)}
                    android_ripple={{ color: colors.ripple }}
                    style={{
                      backgroundColor: colors.surfaceSunken,
                      borderRadius: radius.md,
                      paddingHorizontal: spacing['3'],
                      minHeight: 56,
                      flexDirection: 'row',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                    }}
                  >
                    <View style={{ flex: 1, paddingRight: spacing['2'] }}>
                      <Text
                        numberOfLines={1}
                        style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}
                      >
                        {item.config.issuer || item.config.account || `账号 #${idx + 1}`}
                      </Text>
                      {item.config.account ? (
                        <Text
                          numberOfLines={1}
                          style={{ color: colors.textSecondary, fontSize: fontSize.xs, marginTop: 2 }}
                        >
                          {item.config.account}
                        </Text>
                      ) : null}
                    </View>
                    <Badge label="导入" tone="info" />
                  </Pressable>
                ))}
              </View>
            ) : parsedTotpResult && parsedTotpResult.ok && parsedTotpResult.items.length === 1 && totpUri.trim().length > 0 ? (
              <View style={{ gap: spacing['2'] }}>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
                  <Badge
                    label={`已识别 · ${formatSourceLabel(parsedTotpResult.items[0]!.sourceFormat)}`}
                    tone="success"
                  />
                  <Badge
                    label={
                      parsedTotpResult.items[0]!.config.encoder === 'steam'
                        ? `Steam 5位 · ${parsedTotpResult.items[0]!.config.period}s`
                        : `${parsedTotpResult.items[0]!.config.algorithm} · ${parsedTotpResult.items[0]!.config.digits}位 · ${parsedTotpResult.items[0]!.config.period}s`
                    }
                    tone="neutral"
                  />
                </View>
                <TotpCard
                  config={parsedTotpResult.items[0]!.config}
                  onCopy={(code) => copySensitive(code, 'TOTP')}
                />
              </View>
            ) : parsedTotpResult && !parsedTotpResult.ok && totpUri.trim().length > 0 ? (
              <Text style={{ color: colors.danger, fontSize: fontSize.xs }}>{parsedTotpResult.error}</Text>
            ) : null}
          </SurfaceCard>

          <SurfaceCard>
            <SectionHeader title="附加信息" />
            <FormField label="标签" value={tagsText} onChangeText={setTagsText} placeholder="工作, 重要" />
            {existingTags.filter((tag) => !currentTags.includes(tag)).length > 0 ? (
              <View style={{ marginTop: -spacing['2'], marginBottom: spacing['4'] }}>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
                  {existingTags
                    .filter((tag) => !currentTags.includes(tag))
                    .slice(0, 10)
                    .map((tag) => (
                      <FilterChip
                        key={tag}
                        label={`#${tag}`}
                        icon="tag"
                        onPress={() => {
                          const next = currentTags.includes(tag) ? currentTags : [...currentTags, tag];
                          setTagsText(next.join(', '));
                        }}
                      />
                    ))}
                </View>
              </View>
            ) : null}
            <FormField label="备注" value={notes} onChangeText={setNotes} placeholder="写下恢复提示或补充信息" multiline />

            <SwitchRow
              label="设置到期日"
              value={expires}
              onValueChange={(val) => {
                setExpires(val);
                setExpiryError('');
              }}
              topDivider
            />
            {expires ? (
              <View style={{ marginTop: spacing['2'] }}>
                <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'], marginBottom: spacing['3'] }}>
                  {(
                    [
                      { label: '30 天后', days: 30 },
                      { label: '90 天后', days: 90 },
                      { label: '1 年后', days: 365 },
                    ] as const
                  ).map((preset) => (
                    <FilterChip
                      key={preset.days}
                      label={preset.label}
                      icon="calendar"
                      selected={expiryDate === offsetDateString(preset.days)}
                      onPress={() => {
                        setExpiryDate(offsetDateString(preset.days));
                        setExpiryError('');
                      }}
                    />
                  ))}
                </View>
                <FormField
                  label="到期日期 (YYYY-MM-DD)"
                  value={expiryDate}
                  onChangeText={(text) => {
                    setExpiryDate(text);
                    setExpiryError('');
                  }}
                  placeholder="2027-06-30"
                  error={expiryError}
                />
              </View>
            ) : null}
          </SurfaceCard>

          <SurfaceCard>
            <SectionHeader title="自定义字段" actionLabel="+ 添加" onAction={handleAddCustomField} />
            {customFields.map((item, idx) => (
              <View
                key={item.id}
                style={{
                  paddingVertical: spacing['3'],
                  borderTopWidth: idx === 0 ? 0 : 1,
                  borderTopColor: colors.borderSubtle,
                  gap: spacing['2'],
                }}
              >
                <View style={{ flexDirection: 'row', gap: spacing['2'], alignItems: 'flex-end' }}>
                  <View style={{ flex: 1, minWidth: 0 }}>
                    <FormField
                      label="字段名"
                      value={item.key}
                      onChangeText={(text) =>
                        setCustomFields((prev) => prev.map((f) => (f.id === item.id ? { ...f, key: text } : f)))
                      }
                      placeholder="字段名"
                    />
                  </View>
                  <Button
                    label="删除"
                    variant="danger-ghost"
                    compact
                    leftIcon="trash"
                    onPress={() => {
                      const keyToRemove = item.originalKey || item.key.trim();
                      if (keyToRemove) {
                        setRemovedKeys((prev) => [...prev, keyToRemove]);
                      }
                      setCustomFields((prev) => prev.filter((f) => f.id !== item.id));
                    }}
                  />
                </View>
                <FormField
                  label="字段值"
                  value={item.value}
                  onChangeText={(text) =>
                    setCustomFields((prev) => prev.map((f) => (f.id === item.id ? { ...f, value: text } : f)))
                  }
                  placeholder="字段值"
                  secure={item.protected}
                  monospace={item.protected}
                />
                <SwitchRow
                  label="加密保护"
                  value={item.protected}
                  onValueChange={(val) =>
                    setCustomFields((prev) => prev.map((f) => (f.id === item.id ? { ...f, protected: val } : f)))
                  }
                />
              </View>
            ))}
          </SurfaceCard>

          {existing ? (
            <SurfaceCard>
              <SectionHeader
                title={`附件 (${existing.attachments.length})`}
                actionLabel="+ 添加附件"
                onAction={async () => {
                  const native = getNativeStorage();
                  if (!native) {
                    setErrorText('当前环境无法选择本地附件文件。');
                    return;
                  }
                  try {
                    const doc = await runWithAutoLockSuspended(() => native.pickDocument());
                    const b64 = await native.readDocumentBase64(doc.uri);
                    const bytes = fromBase64(b64);
                    await addAttachment(existing.id, doc.displayName || 'attachment.bin', bytes);
                  } catch (err) {
                    const msg = err instanceof Error ? err.message : String(err);
                    if (!msg.includes('取消')) showToast(msg, 'danger');
                  }
                }}
              />
              {existing.attachments.map((att) => (
                <View
                  key={att.id}
                  style={{
                    flexDirection: 'row',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    paddingVertical: spacing['2'],
                    borderTopWidth: 1,
                    borderTopColor: colors.borderSubtle,
                    gap: spacing['2'],
                  }}
                >
                  <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'], flex: 1, minWidth: 0 }}>
                    <Icon name="paperclip" size={18} color={colors.textSecondary} />
                    <View style={{ flex: 1, minWidth: 0 }}>
                      <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm }}>
                        {att.name}
                      </Text>
                      <Text style={{ color: colors.textMuted, fontSize: fontSize.xs, fontVariant: ['tabular-nums'] }}>
                        {(att.size / 1024).toFixed(1)} KB
                      </Text>
                    </View>
                  </View>
                  <Button
                    label="删除"
                    variant="danger-ghost"
                    compact
                    onPress={async () => {
                      try {
                        await removeAttachment(existing.id, att.id);
                      } catch (err) {
                        showToast(err instanceof Error ? err.message : String(err), 'danger');
                      }
                    }}
                  />
                </View>
              ))}
            </SurfaceCard>
          ) : (
            <SurfaceCard>
              <SectionHeader
                title={`附件 (${stagedAttachments.length})`}
                actionLabel="+ 添加附件"
                onAction={handlePickAttachmentForNewEntry}
              />
              {stagedAttachments.length === 0 ? (
                <Text style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                  保存时与条目一并写入加密库。
                </Text>
              ) : (
                stagedAttachments.map((att) => (
                  <View
                    key={att.id}
                    style={{
                      flexDirection: 'row',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      paddingVertical: spacing['2'],
                      borderTopWidth: 1,
                      borderTopColor: colors.borderSubtle,
                      gap: spacing['2'],
                    }}
                  >
                    <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing['2'], flex: 1, minWidth: 0 }}>
                      <Icon name="paperclip" size={18} color={colors.textSecondary} />
                      <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm, flex: 1 }}>
                        {att.name}
                      </Text>
                    </View>
                    <Button
                      label="移除"
                      variant="danger-ghost"
                      compact
                      onPress={() => {
                        wipeBytes(att.bytes);
                        setStagedAttachments((prev) => prev.filter((x) => x.id !== att.id));
                      }}
                    />
                  </View>
                ))
              )}
            </SurfaceCard>
          )}
        </ContentFrame>
      </ScrollView>

      {/* 分组选择 BottomSheet */}
      <BottomSheet
        visible={groupSheetOpen}
        onClose={() => setGroupSheetOpen(false)}
        title="选择分组"
      >
        <ScrollView style={{ maxHeight: 360 }} keyboardShouldPersistTaps="handled">
          <View style={{ gap: spacing['1'] }}>
            {sortedGroups.map((g) => {
              const selected = g.id === groupId;
              const label = g.path || g.name;
              const depth = g.path ? Math.max(0, g.path.split('/').filter(Boolean).length - 1) : 0;
              return (
                <Pressable
                  key={g.id}
                  accessibilityRole="button"
                  accessibilityLabel={label}
                  accessibilityState={{ selected }}
                  onPress={() => {
                    setGroupId(g.id);
                    setGroupSheetOpen(false);
                  }}
                  android_ripple={{ color: colors.ripple }}
                  style={{
                    flexDirection: 'row',
                    alignItems: 'center',
                    gap: spacing['2'],
                    minHeight: 48,
                    paddingVertical: spacing['2'],
                    paddingRight: spacing['3'],
                    paddingLeft: spacing['3'] + Math.min(depth, 4) * spacing['3'],
                    borderRadius: radius.md,
                    backgroundColor: selected ? colors.actionSubtle : 'transparent',
                  }}
                >
                  <Icon
                    name="folder"
                    size={18}
                    color={selected ? colors.actionSubtleText : colors.textSecondary}
                  />
                  <Text
                    style={{
                      flex: 1,
                      color: selected ? colors.actionSubtleText : colors.text,
                      fontSize: fontSize.sm,
                      fontWeight: selected ? fontWeight.semibold : undefined,
                    }}
                  >
                    {label}
                  </Text>
                  {selected ? <Icon name="check" size={18} color={colors.actionSubtleText} /> : null}
                </Pressable>
              );
            })}
          </View>
        </ScrollView>
      </BottomSheet>

      {/* 内嵌密码生成器 BottomSheet */}
      <GeneratorSheet
        visible={generatorOpen}
        onClose={() => setGeneratorOpen(false)}
        onApply={(nextPassword) => {
          setPassword(nextPassword);
          haptic('confirm');
        }}
      />

      {/* 图标选择 BottomSheet */}
      <BottomSheet
        visible={iconPickerOpen}
        onClose={() => setIconPickerOpen(false)}
        title="选择条目图标"
        subtitle="选择「自动首字母」将使用柔和彩色首字头像"
      >
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing['2'] }}>
          {ICON_PICKER_OPTIONS.map((opt) => {
            const active = iconId === opt.id;
            return (
              <Pressable
                key={opt.id}
                accessibilityRole="button"
                accessibilityLabel={opt.label}
                accessibilityState={{ selected: active }}
                onPress={() => {
                  setIconId(opt.id);
                  setIconPickerOpen(false);
                }}
                android_ripple={{ color: colors.ripple }}
                style={{
                  width: '30%',
                  minHeight: 76,
                  borderRadius: radius.md,
                  borderWidth: 1,
                  borderColor: active ? colors.action : colors.borderSubtle,
                  backgroundColor: active ? colors.actionSubtle : colors.surfaceSunken,
                  alignItems: 'center',
                  justifyContent: 'center',
                  gap: spacing['1'],
                  padding: spacing['2'],
                }}
              >
                <EntryAvatar title={title || 'A'} url={url} iconId={opt.id} size={36} />
                <Text
                  numberOfLines={1}
                  style={{
                    color: active ? colors.actionSubtleText : colors.textSecondary,
                    fontSize: fontSize.xs,
                    fontWeight: active ? fontWeight.semibold : fontWeight.regular,
                  }}
                >
                  {opt.label}
                </Text>
              </Pressable>
            );
          })}
        </View>
      </BottomSheet>

      {/* 已安装 Android 应用选择 BottomSheet */}
      <BottomSheet
        visible={appPickerOpen}
        onClose={() => setAppPickerOpen(false)}
        title="关联已安装应用"
        subtitle="自动生成 androidapp:// 匹配规则"
      >
        <SearchBar value={appQuery} onChangeText={setAppQuery} placeholder="搜索应用名称或包名" />
        {appPickerLoading ? (
          <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>正在读取已安装应用列表…</Text>
        ) : filteredApps.length === 0 ? (
          <Text style={{ color: colors.textMuted, fontSize: fontSize.sm }}>未找到匹配应用。</Text>
        ) : (
          <ScrollView style={{ maxHeight: 320 }} keyboardShouldPersistTaps="handled">
            <View style={{ gap: spacing['1'] }}>
              {filteredApps.map((app) => (
                <Pressable
                  key={app.packageName}
                  accessibilityRole="button"
                  accessibilityLabel={`${app.label} ${app.packageName}`}
                  onPress={() => handleSelectAndroidApp(app)}
                  android_ripple={{ color: colors.ripple }}
                  style={{
                    minHeight: 52,
                    paddingHorizontal: spacing['3'],
                    paddingVertical: spacing['2'],
                    borderRadius: radius.md,
                    justifyContent: 'center',
                  }}
                >
                  <Text numberOfLines={1} style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
                    {app.label}
                  </Text>
                  <Text numberOfLines={1} style={{ color: colors.textMuted, fontSize: fontSize.xs }}>
                    {app.packageName}
                  </Text>
                </Pressable>
              ))}
            </View>
          </ScrollView>
        )}
      </BottomSheet>

      {/* 离开防呆确认 BottomSheet */}
      <BottomSheet
        visible={leaveSheetOpen}
        onClose={() => setLeaveSheetOpen(false)}
        title="保存修改？"
        subtitle="当前表单有尚未保存的更改"
      >
        <Button
          label="保存修改"
          leftIcon="check"
          loading={saving}
          onPress={async () => {
            const ok = await handleSave();
            if (ok) setLeaveSheetOpen(false);
          }}
        />
        <Button
          label="放弃更改"
          variant="danger-ghost"
          leftIcon="trash"
          disabled={saving}
          onPress={() => {
            allowLeaveRef.current = true;
            setLeaveSheetOpen(false);
            onClose();
          }}
        />
        <Button
          label="继续编辑"
          variant="secondary"
          disabled={saving}
          onPress={() => setLeaveSheetOpen(false)}
        />
      </BottomSheet>
    </View>
  );
}
