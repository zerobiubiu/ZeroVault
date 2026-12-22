# ZeroVault 设计系统 3.0：精密金库（Precision Vault）

> 本文件描述当前生效的 **ZeroVault 设计系统 3.0**（Compose 原生 + 原生 Android View 共享令牌）。
> 唯一事实来源：[design-tokens.json](design-tokens.json) → 由 [android/tokens.gradle](android/tokens.gradle) 在 `preBuild` 生成 `ZvTokens.kt`（含 Compose `ZvColors` 与原生 View `ZvColorInts` / `ZvScannerColors`）。
> 对比度门禁：`ContrastTokenTest` 校验浅色 / 深色 / 纯黑 OLED 三套主题共 **126 组**语义文本与头像配对（WCAG AA `≥ 4.5:1`，当前最低 **`5.10:1`**）。

## 1. 视觉个性与设计原则

1. **精密金库工具（克制、清晰、高可信）**：告别逐行浮起投影的「白卡套娃」，内联分组内容统一使用 `1dp borderSubtle` 细描边平面容器（`zvCardSurface`）；仅真正悬浮于内容之上的组件（手机底部悬浮 Dock、FAB、Toast/Snackbar、BottomSheet）使用柔和投影（`zvFloatingSurface`）。
2. **明确分离「导航 / 键值 / 动作」**：
   - `ZvRow`：导航或列表入口（图标 + 标题 + 副说明 + 静音元数据/徽标 + 箭头）。
   - `ZvKvRow`：详情/加密/诊断键值读数（弱化 `caption`/`meta` 标签 + 突出 `body`/`mono tnum` 数值 + 独立 48dp 图标动作）。
3. **跨端视觉同源**：主 Compose 界面、原生 `AutofillAuthActivity` 与 `QrScannerActivity` 全部消费 `design-tokens.json` 生成的语义令牌，严禁手写十六进制色值。
4. **隐私与可读不独靠颜色**：状态、错误、过期与密码字符歧义（`0/O`、`1/l/I`）同时使用颜色、文字、等宽分色与图标/形状表达。

## 2. 色彩与三套主题（浅色 / 深色 / 纯黑 OLED）

中性色锚定冷建筑石板灰（色相 ~218°），品牌色为深海青蓝（`primary.600` `#0f5e73` 浅色 / `primary.400` `#49b5cf` 深色与纯黑 OLED）。

| 语义角色 | 浅色 (`light`) | 深色 (`dark`) | 纯黑 (`oled`) | 用途 |
| --- | --- | --- | --- | --- |
| `background` | `#f6f7f9` | `#0e1116` | `#000000` | 全局画布 |
| `surface` | `#ffffff` | `#151921` | `#0b0d11` | 分组卡片与列表容器 |
| `surfaceRaised` | `#ffffff` | `#1c222c` | `#13171f` | 悬浮提示与弹层表面 |
| `surfaceNested` | `#eef1f5` | `#212834` | `#1a202b` | 填充式输入框、密码展示槽、图标底 |
| `surfaceSunken` | `#e6ebf1` | `#090b0f` | `#000000` | 滑块/开关/进度槽 |
| `borderSubtle` / `borderStrong` | `#e5e9ef` / `#bcc5d1` | `#202733` / `#3d4758` | `#1b212c` / `#364050` | 结构细描边 / 描边按钮与聚焦 |
| `action` / `actionText` | `#0f5e73` / `#ffffff` | `#49b5cf` / `#091318` | `#49b5cf` / `#091318` | 页面唯一主操作与活跃指示 |
| `success` / `warning` / `danger` / `info` | 翡翠绿 / 琥珀金 / 建筑红 / 钢靛蓝 | 高明度低饱和对应色 | 同深色 | 四维语义状态（与青蓝主色明显拉开色相） |
| `syntaxLetter` / `Digit` / `Symbol` | `#0e1116` / `#1e4fa3` / `#9a4d00` | `#f3f5f8` / `#7cc1d3` / `#f5b951` | 同深色 | 密码分色（详情、大字、生成器、历史、受保护字段全量覆盖） |

- **语义徽标 `ZvTone`**：`Neutral`（分组/一般元信息）、`Accent`（目标文件/关键选中）、`Success`（已同步/已启用/当前预设）、`Warning`（待上传/回收站/星标）、`Danger`（冲突/已过期/临近刷新）、`Info`（WebDAV/标签/提示）。
- **确定性头像色板（`avatarPalette`）**：6 组柔和低饱和配对（`teal`/`jade`/`indigo`/`amber`/`crimson`/`slate`），优先映射 KeePass 语义分类图标（`iconId`），其余回退首字母。

## 3. 排版、形状与间距阶梯

- **字号阶梯（`sp`，尊重系统缩放）**：`12 / 14 / 16 / 18 / 20 / 24 / 28 / 32`。
- **三种字重**：`regular (400)`、`medium (500)`（按钮/标签/列表标题/徽标/分段）、`semibold (600)`（大标题/页头）。
- **字距令牌（`ZvLetterSpacing`）**：`tight -0.4sp`、`snug -0.2sp`、`normal 0`、`wide 0.3sp`、`wider 0.6sp`。
- **等宽与表格数字**：密码、TOTP 验证码、文件大小、字节数、熵值、耗时与版本号统一启用 `fontFeatureSettings = "tnum"`。
- **圆角（`ZvRadius`）**：`xs 6dp`（徽标/图标底）、`sm 8dp`、`md 12dp`（输入框/头像/分段）、`lg 16dp`（分组卡片/列表容器）、`xl 24dp`（BottomSheet 顶角）、`full 999dp`（按钮/芯片/FAB/Dock）。
- **描边与阴影**：`hairline 1dp`、`focus 1.5dp`、`emphasis 2dp`；`elevation` 严格限定 `0 / 1 / 2 / 6 / 10 / 18dp`。
- **4pt 间距与 16dp 栅格**：`4 / 8 / 12 / 16 / 20 / 24 / 32 / 40 / 48 / 56 / 64dp`；全站水平边距 `16dp`，列表内分隔线内缩 `70dp`（对齐正文起点），设置/菜单图标行内缩 `48dp`。
- **触控底线**：全部可交互控件实际响应热区 `≥ 48×48dp`（如紧凑 `ZvChip` 34dp、工具栏胶囊 36dp 外包 `48dp` 点击热区）。
- **Material 3 桥接**：`ZvTheme` 同步构建 `MaterialTheme(colorScheme, typography, shapes)`，确保系统波纹、选区句柄与无障碍语义一致。

## 4. 导航、交互与安全边界

- **响应式导航**：
  - 手机（`< 768dp`）：`60dp` 实底（`c.tabBarBg` + `1dp` 细描边 + 柔和投影，防止无模糊层时文字透视残影）底部悬浮胶囊 Dock，支持按住横向拖动切 Tab 与滚动隐藏/反向恢复；配合底部三段式渐隐（`Page` `48dp`、`VaultListPanel` `56dp`、`GeneratorScreen` `64dp`）与 `LocalZvBottomChromeHeight` 动态占位。
  - 平板/折叠屏（`>= 768dp`）：左侧 `80dp` 竖向 `NavigationRail` + 密码库 `0.42 / 0.58` Master-Detail 双栏与 `1dp` 垂直分隔线，不再悬浮手机底栏。
- **列表工具栏与 FAB**：单行自适应分类/分组/排序/刷新栏（无横滚）；筛选面板集成「分类 / 分组 / 标签」三段筛选；`HideableFab` 从右下角原点 `0.6 → 1.0` 弹簧缩放显隐（滚动收起/搜索/只读/空表时隐藏并清除语义）。
- **动态搜索与触觉**：标题栏锁定按钮左侧搜索入口（支持点击或列表顶部下拉展开），单一 `LaunchedEffect` 管理聚焦；`ZvHaptics` 统一分级触觉，遵循 `LocalReduceMotion` 自动降级。
- **底部弹层 `ZvSheet`**：宿主视图树内渲染（受 `FLAG_SECURE` 保护），**仅顶部拖柄区域**响应下拉关闭（阈值 `56dp`），避免滚动长内容误关；所有高危操作（清空回收站、永久删除、删除分组、清空/删除历史、强制覆盖远端、清除受信任浏览器）及未保存编辑返回均走 `Confirm` 弹层。
- **安全红线**：`RootStage.Unlock` 禁止保留退出动画（即时销毁敏感树）；`Editor.prefill` 不写入路由持久化状态；列表仅持 `EntryRow` 摘要；明文密码与受保护字段 20s 限时显示并配 `ZvCountdownBar`；TOTP 每秒刷新并附 `ZvTotpRing` 倒计时环（≤5s 切危险色）；`AutofillAuthActivity` 保持原生 View 隔离与 `FLAG_SECURE`。

## 5. 无障碍与文案约定

- **TalkBack**：掩码密码朗读「密码，已隐藏」；开关 `Role.Switch` + `toggleable`；分段与 Tab `Role.Tab` + `selected`；错误横幅 `LiveRegionMode.Assertive`；Toast/状态反馈 `LiveRegionMode.Polite`。
- **双语与人话**：保持中英文（`zh-CN` / `en`）同步；禁用 `FLAG_SECURE` / `KDF` / `StrongBox` / `SHA-256` 等底层术语作主文案；全部文档、变更记录与新增注释使用简体中文。

## 6. 缺失处理约定

如现有令牌未覆盖新需求，先在 [design-tokens.json](design-tokens.json) 增补并经 `ContrastTokenTest` 验证（126 组 ≥ 4.5:1），禁止在组件内临时硬编码色值或阶梯外尺寸。
