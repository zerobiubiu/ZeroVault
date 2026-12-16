/**
 * ZeroVault 根入口与主导航框架（设计系统 2.0）：
 * - 显式 RouteStack + 统一 BackHandler，所有二级页/内嵌浏览器/分组管理均压栈；
 * - Material 3 NavigationBar 三栏主导航（图标 + 活跃胶囊 + 标签），大屏（≥768dp）Master-Detail；
 * - Snackbar 全局承载撤销与倒计时；实时同步状态栏/导航栏图标深浅色；根级错误边界。
 */
import React, { useEffect, useRef, useState } from 'react';
import {
  ActivityIndicator,
  Animated,
  BackHandler,
  Easing,
  Pressable,
  StatusBar,
  Text,
  useColorScheme,
  useWindowDimensions,
  View,
} from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';
import { t, type MessageKey } from '../i18n';
import { getNativeStorage } from '../native';
import { darkColors, lightColors, ThemeProvider, useTheme } from '../theme';
import { useReduceMotion } from './components/BottomSheet';
import { BrandLogo } from './components/BrandLogo';
import { Icon, type IconName } from './components/Icon';
import { EmptyState } from './components/Primitives';
import { useSafeInsets } from './components/SafeLayout';
import { Snackbar } from './components/Snackbar';
import { ChangePasswordScreen } from './screens/ChangePasswordScreen';
import { ConflictResolveScreen } from './screens/ConflictResolveScreen';
import { CryptoSettingsScreen } from './screens/CryptoSettingsScreen';
import { DiagnosticsScreen } from './screens/DiagnosticsScreen';
import { EntryDetailScreen } from './screens/EntryDetailScreen';
import { EntryEditorScreen } from './screens/EntryEditorScreen';
import { GeneratorScreen } from './screens/GeneratorScreen';
import { GroupManagerScreen } from './screens/GroupManagerScreen';
import { LargeTypeScreen } from './screens/LargeTypeScreen';
import { SettingsScreen } from './screens/SettingsScreen';
import { SourceSetupScreen } from './screens/SourceSetupScreen';
import { UnlockScreen } from './screens/UnlockScreen';
import { VaultListScreen } from './screens/VaultListScreen';
import { RouteStackProvider, useRouteStack, type EditorPrefill } from './state/RouteStack';
import { useVaultCoordinator, VaultCoordinatorProvider } from './state/VaultCoordinator';

type MainTab = 'vault' | 'generator' | 'settings';

const TAB_ITEMS: ReadonlyArray<{ readonly key: MainTab; readonly labelKey: MessageKey; readonly icon: IconName }> = [
  { key: 'vault', labelKey: 'tab.vault', icon: 'vault' },
  { key: 'generator', labelKey: 'tab.generator', icon: 'sparkles' },
  { key: 'settings', labelKey: 'tab.settings', icon: 'settings' },
];

/** 轻量路由叠层进场过渡容器（遵循系统 Reduce Motion，不卸载底层主列表） */
function RouteOverlayFrame({
  routeKey,
  bottomInset,
  children,
}: {
  readonly routeKey: string;
  readonly bottomInset: number;
  readonly children: React.ReactNode;
}): React.JSX.Element {
  const { colors, zIndex } = useTheme();
  const reduceMotion = useReduceMotion();
  const progress = useRef(new Animated.Value(0)).current;

  useEffect(() => {
    progress.setValue(0);
    Animated.timing(progress, {
      toValue: 1,
      duration: reduceMotion ? 120 : 180,
      easing: Easing.out(Easing.cubic),
      useNativeDriver: true,
    }).start();
  }, [progress, reduceMotion, routeKey]);

  const translateX = progress.interpolate({ inputRange: [0, 1], outputRange: [24, 0] });

  return (
    <Animated.View
      style={{
        position: 'absolute',
        top: 0,
        left: 0,
        right: 0,
        bottom: 0,
        backgroundColor: colors.background,
        paddingBottom: bottomInset,
        zIndex: zIndex.sticky,
        opacity: progress,
        transform: reduceMotion ? undefined : [{ translateX }],
      }}
    >
      {children}
    </Animated.View>
  );
}

function ZeroVaultShell(): React.JSX.Element {
  const { colors, isDark, spacing, radius, fontSize, fontWeight, zIndex, elevation } = useTheme();
  const insets = useSafeInsets();
  const { width } = useWindowDimensions();
  const isWide = width >= 768;
  const { stack, top, push, pop, replace, reset, runGuards } = useRouteStack();
  const {
    ready,
    busyMessage,
    isUnlocked,
    profiles,
    selectProfile,
    pendingAutofillSave,
    dismissPendingAutofillSave,
    autofillPickRequest,
    pendingOpenUri,
    clearPendingOpenUri,
    language,
    toast,
    dismissToast,
    showToast,
  } = useVaultCoordinator();

  const [tab, setTab] = useState<MainTab>('vault');
  const [selectedEntryId, setSelectedEntryId] = useState<string | null>(null);

  // 同步 Android 系统状态栏与导航栏图标颜色
  useEffect(() => {
    const native = getNativeStorage();
    if (native && typeof native.setSystemBarsStyle === 'function') {
      native.setSystemBarsStyle(!isDark);
    }
  }, [isDark]);

  // 锁库时自动清理需要解锁状态的路由与选中条目
  useEffect(() => {
    if (!isUnlocked && top && top.kind !== 'source-setup') {
      reset();
    }
    if (!isUnlocked) {
      setSelectedEntryId(null);
    }
  }, [isUnlocked, reset, top]);

  // 响应外部文件管理器/应用发来的 .kdbx 打开意图（ACTION_VIEW）
  useEffect(() => {
    if (!ready || !pendingOpenUri) return;
    const matched = profiles.find((p) => p.localSafUri === pendingOpenUri.uri);
    if (matched) {
      selectProfile(matched.id);
      showToast(`已定位到「${matched.name}」`, 'info');
    } else {
      push({ kind: 'source-setup', initialTab: 'local', prefillLocalUri: pendingOpenUri });
    }
    clearPendingOpenUri();
  }, [clearPendingOpenUri, pendingOpenUri, profiles, push, ready, selectProfile, showToast]);

  // 响应自动填充「搜索并回填」请求：解锁后自动切回主密码库列表
  useEffect(() => {
    if (isUnlocked && autofillPickRequest) {
      setTab('vault');
      if (top) reset();
    }
  }, [autofillPickRequest, isUnlocked, reset, top]);

  // 统一 Android 物理返回键 / 预测性侧滑返回
  useEffect(() => {
    const sub = BackHandler.addEventListener('hardwareBackPress', () => {
      if (runGuards()) return true;
      if (stack.length > 0) {
        pop();
        return true;
      }
      if (isUnlocked && tab === 'vault' && isWide && selectedEntryId) {
        setSelectedEntryId(null);
        return true;
      }
      if (isUnlocked && tab !== 'vault') {
        setTab('vault');
        return true;
      }
      return false;
    });
    return () => sub.remove();
  }, [isUnlocked, isWide, pop, runGuards, selectedEntryId, stack.length, tab]);

  const openSourceSetup = (initialTab?: 'webdav' | 'local' | 'create') => {
    push({ kind: 'source-setup', initialTab });
  };

  const openEditor = (prefill?: EditorPrefill) => {
    push({ kind: 'editor', prefill });
  };

  const handleEditorSaved = (savedId: string) => {
    if (pendingAutofillSave && top && top.kind === 'editor' && top.prefill) {
      dismissPendingAutofillSave();
    }
    const previous = stack.length >= 2 ? stack[stack.length - 2] : null;
    if (previous && previous.kind === 'detail' && previous.entryId === savedId) {
      pop();
    } else {
      replace({ kind: 'detail', entryId: savedId });
    }
  };

  const renderRoute = (): React.JSX.Element | null => {
    if (!top) return null;
    switch (top.kind) {
      case 'source-setup':
        return (
          <SourceSetupScreen
            initialTab={top.initialTab}
            editProfileId={top.editProfileId}
            prefillLocalUri={top.prefillLocalUri}
            onClose={pop}
          />
        );
      case 'conflict':
        return <ConflictResolveScreen onClose={pop} />;
      case 'detail':
        return (
          <EntryDetailScreen
            entryId={top.entryId}
            onBack={pop}
            onEdit={(entryId) => push({ kind: 'editor', entryId })}
            onOpenLargeType={(entryId) => push({ kind: 'large-type', entryId })}
          />
        );
      case 'editor':
        return (
          <EntryEditorScreen
            entryId={top.entryId}
            prefill={top.prefill}
            onClose={pop}
            onSaved={handleEditorSaved}
          />
        );
      case 'group-manager':
        return <GroupManagerScreen onClose={pop} />;
      case 'large-type':
        return <LargeTypeScreen entryId={top.entryId} onClose={pop} />;
      case 'change-password':
        return <ChangePasswordScreen onClose={pop} />;
      case 'crypto-settings':
        return <CryptoSettingsScreen onClose={pop} />;
      case 'diagnostics':
        return <DiagnosticsScreen onClose={pop} />;
    }
  };

  const renderMainContent = (): React.JSX.Element => {
    if (!ready) {
      return (
        <View style={{ flex: 1, alignItems: 'center', justifyContent: 'center', gap: spacing['4'] }}>
          <BrandLogo size={64} />
          <ActivityIndicator size="small" color={colors.action} />
        </View>
      );
    }

    if (!isUnlocked) {
      return <UnlockScreen onOpenSourceSetup={openSourceSetup} />;
    }

    if (tab === 'vault') {
      if (isWide) {
        return (
          <View style={{ flex: 1, flexDirection: 'row' }}>
            <View
              style={{
                width: 360,
                borderRightWidth: 1,
                borderRightColor: colors.borderSubtle,
                backgroundColor: colors.background,
              }}
            >
              <VaultListScreen
                onSelectEntry={(entryId) => setSelectedEntryId(entryId)}
                selectedEntryId={selectedEntryId}
                onCreateEntry={openEditor}
                onEditEntry={(entryId) => push({ kind: 'editor', entryId })}
                onOpenConflict={() => push({ kind: 'conflict' })}
                onOpenGroupManager={() => push({ kind: 'group-manager' })}
                onOpenSourceSetup={openSourceSetup}
                onSaveAutofillPending={() => {
                  if (!pendingAutofillSave) return;
                  push({
                    kind: 'editor',
                    prefill: {
                      title: pendingAutofillSave.webDomain || pendingAutofillSave.packageName,
                      username: pendingAutofillSave.username,
                      password: pendingAutofillSave.password,
                      url: pendingAutofillSave.webDomain
                        ? `https://${pendingAutofillSave.webDomain}`
                        : `androidapp://${pendingAutofillSave.packageName}`,
                    },
                  });
                }}
                onUpdateAutofillExisting={(entryId) => {
                  if (!pendingAutofillSave) return;
                  push({
                    kind: 'editor',
                    entryId,
                    prefill: {
                      username: pendingAutofillSave.username || undefined,
                      password: pendingAutofillSave.password || undefined,
                    },
                  });
                }}
              />
            </View>
            <View style={{ flex: 1, backgroundColor: colors.background }}>
              {selectedEntryId ? (
                <EntryDetailScreen
                  key={selectedEntryId}
                  entryId={selectedEntryId}
                  embedded
                  onBack={() => setSelectedEntryId(null)}
                  onEdit={(entryId) => push({ kind: 'editor', entryId })}
                  onOpenLargeType={(entryId) => push({ kind: 'large-type', entryId })}
                />
              ) : (
                <View style={{ flex: 1, justifyContent: 'center' }}>
                  <EmptyState iconNode={<BrandLogo size={56} />} title="选择条目查看详情" />
                </View>
              )}
            </View>
          </View>
        );
      }
      return (
        <VaultListScreen
          onSelectEntry={(entryId) => push({ kind: 'detail', entryId })}
          onCreateEntry={openEditor}
          onEditEntry={(entryId) => push({ kind: 'editor', entryId })}
          onOpenConflict={() => push({ kind: 'conflict' })}
          onOpenGroupManager={() => push({ kind: 'group-manager' })}
          onOpenSourceSetup={openSourceSetup}
          onSaveAutofillPending={() => {
            if (!pendingAutofillSave) return;
            push({
              kind: 'editor',
              prefill: {
                title: pendingAutofillSave.webDomain || pendingAutofillSave.packageName,
                username: pendingAutofillSave.username,
                password: pendingAutofillSave.password,
                url: pendingAutofillSave.webDomain
                  ? `https://${pendingAutofillSave.webDomain}`
                  : `androidapp://${pendingAutofillSave.packageName}`,
              },
            });
          }}
          onUpdateAutofillExisting={(entryId) => {
            if (!pendingAutofillSave) return;
            push({
              kind: 'editor',
              entryId,
              prefill: {
                username: pendingAutofillSave.username || undefined,
                password: pendingAutofillSave.password || undefined,
              },
            });
          }}
        />
      );
    }

    if (tab === 'generator') {
      return <GeneratorScreen onCreateEntryWithPassword={(password) => openEditor({ password })} />;
    }

    return (
      <SettingsScreen
        onOpenSourceSetup={openSourceSetup}
        onEditProfile={(profileId) => push({ kind: 'source-setup', editProfileId: profileId })}
        onOpenChangePassword={() => push({ kind: 'change-password' })}
        onOpenCryptoSettings={() => push({ kind: 'crypto-settings' })}
        onOpenDiagnostics={() => push({ kind: 'diagnostics' })}
      />
    );
  };

  const hasBottomTabBar = ready && isUnlocked;
  const hasOverlayRoute = ready && top !== null && (isUnlocked || top.kind === 'source-setup');
  const showLockedHeaderBg = ready && (isUnlocked || top !== null);
  const routeKey = top
    ? `${stack.length}:${top.kind}:${'entryId' in top ? (top.entryId ?? '') : ''}`
    : 'none';

  return (
    <View style={{ flex: 1, backgroundColor: colors.background }}>
      <StatusBar barStyle={isDark ? 'light-content' : 'dark-content'} />

      {/* 顶部系统状态栏 / 刘海 / 挖孔绝对安全隔离区：所有界面内容与遮罩均位于此高度下方，确保状态栏始终清晰 */}
      <View style={{ height: insets.top, backgroundColor: showLockedHeaderBg ? colors.surface : colors.background }} />

      {/* 内容舞台区：主 Tab 与二级路由叠层共存，压栈不卸载列表页，保留搜索词/筛选与滚动位置 */}
      <View style={{ flex: 1 }}>
        <View
          style={{ flex: 1, paddingBottom: hasBottomTabBar ? 0 : insets.bottom }}
          accessibilityElementsHidden={hasOverlayRoute}
          importantForAccessibility={hasOverlayRoute ? 'no-hide-descendants' : 'auto'}
        >
          <View style={{ flex: 1 }}>{renderMainContent()}</View>

          {/* 底部主导航栏：Material 3 NavigationBar（48dp 热区 + 活跃胶囊 + 图标/文字双通道） */}
          {hasBottomTabBar ? (
            <View
              accessibilityRole="tablist"
              style={{
                flexDirection: 'row',
                backgroundColor: colors.tabBarBg,
                borderTopWidth: 1,
                borderTopColor: colors.borderSubtle,
                minHeight: 64 + insets.bottom,
                paddingBottom: Math.max(insets.bottom, spacing['2']),
                paddingTop: spacing['2'],
                paddingLeft: Math.max(insets.left, spacing['1']),
                paddingRight: Math.max(insets.right, spacing['1']),
              }}
            >
              {TAB_ITEMS.map((item) => {
                const active = tab === item.key;
                const label = t(item.labelKey, language);
                return (
                  <Pressable
                    key={item.key}
                    accessibilityRole="tab"
                    accessibilityLabel={label}
                    accessibilityState={{ selected: active }}
                    onPress={() => setTab(item.key)}
                    android_ripple={{ color: colors.ripple, borderless: true }}
                    style={{
                      flex: 1,
                      minHeight: 56,
                      alignItems: 'center',
                      justifyContent: 'center',
                      gap: spacing['1'],
                    }}
                  >
                    <View
                      style={{
                        width: 64,
                        height: 32,
                        borderRadius: radius.full,
                        backgroundColor: active ? colors.actionSubtle : 'transparent',
                        alignItems: 'center',
                        justifyContent: 'center',
                      }}
                    >
                      <Icon
                        name={item.icon}
                        size={24}
                        color={active ? colors.tabActive : colors.tabInactive}
                        strokeWidth={active ? 2.1 : 1.75}
                      />
                    </View>
                    <Text
                      numberOfLines={1}
                      maxFontSizeMultiplier={1.25}
                      style={{
                        color: active ? colors.tabActive : colors.tabInactive,
                        fontSize: fontSize.xs,
                        fontWeight: active ? fontWeight.semibold : fontWeight.regular,
                      }}
                    >
                      {label}
                    </Text>
                  </Pressable>
                );
              })}
            </View>
          ) : null}
        </View>

        {/* 二级路由全屏叠层（带轻量进场过渡，退出时底层列表原位保留） */}
        {hasOverlayRoute ? (
          <RouteOverlayFrame routeKey={routeKey} bottomInset={insets.bottom}>
            {renderRoute()}
          </RouteOverlayFrame>
        ) : null}
      </View>

      {/* 全局 Snackbar（支持撤销与倒计时进度条，在列表页抬升至 FAB 上方避免重叠） */}
      {toast ? (
        <View
          pointerEvents="box-none"
          style={{
            position: 'absolute',
            left: spacing['4'] + insets.left,
            right: spacing['4'] + insets.right,
            bottom:
              (hasBottomTabBar && !hasOverlayRoute
                ? tab === 'vault'
                  ? 144
                  : 80
                : spacing['4']) + insets.bottom,
            zIndex: zIndex.toast,
            alignItems: 'center',
          }}
        >
          <View style={{ width: '100%', maxWidth: 640 }}>
            <Snackbar
              key={toast.id}
              message={toast.text}
              tone={toast.tone}
              actionLabel={toast.actionLabel}
              onAction={
                toast.onAction
                  ? () => {
                      const action = toast.onAction;
                      dismissToast();
                      action?.();
                    }
                  : undefined
              }
              durationMs={toast.durationMs}
              withCountdown={toast.withCountdown}
            />
          </View>
        </View>
      ) : null}

      {/* 全局忙碌遮罩 */}
      {busyMessage ? (
        <View
          style={{
            position: 'absolute',
            top: 0,
            left: 0,
            right: 0,
            bottom: 0,
            backgroundColor: colors.scrim,
            alignItems: 'center',
            justifyContent: 'center',
            padding: spacing['6'],
            zIndex: zIndex.modal,
          }}
        >
          <View
            style={{
              backgroundColor: colors.surfaceRaised,
              borderWidth: 1,
              borderColor: colors.borderSubtle,
              borderRadius: radius.lg,
              padding: spacing['6'],
              alignItems: 'center',
              gap: spacing['3'],
              minWidth: 220,
              elevation: elevation.md,
            }}
          >
            <ActivityIndicator size="large" color={colors.action} />
            <Text style={{ color: colors.text, fontSize: fontSize.sm, fontWeight: fontWeight.semibold }}>
              {busyMessage}
            </Text>
          </View>
        </View>
      ) : null}
    </View>
  );
}

function ErrorFallback({
  error,
  onRetry,
}: {
  readonly error: Error;
  readonly onRetry: () => void;
}): React.JSX.Element {
  const scheme = useColorScheme();
  const colors = scheme === 'dark' ? darkColors : lightColors;
  return (
    <View style={{ flex: 1, backgroundColor: colors.background, padding: 24, justifyContent: 'center' }}>
      <Text style={{ color: colors.text, fontSize: 20, fontWeight: '600', marginBottom: 8 }}>
        ZeroVault 运行异常
      </Text>
      <Text style={{ color: colors.textSecondary, fontSize: 14, lineHeight: 20, marginBottom: 16 }}>
        {error.message || String(error)}
      </Text>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel="重试"
        onPress={onRetry}
        style={{
          alignSelf: 'flex-start',
          backgroundColor: colors.action,
          borderRadius: 10,
          paddingHorizontal: 20,
          minHeight: 48,
          justifyContent: 'center',
        }}
      >
        <Text style={{ color: colors.actionText, fontSize: 16, fontWeight: '600' }}>重试</Text>
      </Pressable>
    </View>
  );
}

class AppErrorBoundary extends React.Component<
  { readonly children: React.ReactNode },
  { readonly error: Error | null }
> {
  state: { readonly error: Error | null } = { error: null };

  static getDerivedStateFromError(error: Error): { readonly error: Error } {
    return { error };
  }

  render(): React.ReactNode {
    if (this.state.error) {
      return <ErrorFallback error={this.state.error} onRetry={() => this.setState({ error: null })} />;
    }
    return this.props.children;
  }
}

function ThemedShellBridge(): React.JSX.Element {
  const { themeMode, setThemeMode } = useVaultCoordinator();
  return (
    <ThemeProvider initialMode={themeMode} onModeChange={setThemeMode}>
      <RouteStackProvider>
        <ZeroVaultShell />
      </RouteStackProvider>
    </ThemeProvider>
  );
}

export function App(): React.JSX.Element {
  return (
    <SafeAreaProvider>
      <AppErrorBoundary>
        <VaultCoordinatorProvider>
          <ThemedShellBridge />
        </VaultCoordinatorProvider>
      </AppErrorBoundary>
    </SafeAreaProvider>
  );
}
