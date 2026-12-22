# 0027 - 首页列表单行工具栏、新建按钮缩放显隐与底部系统横条优化

- **状态**：已实现（待发布）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/MainActivity.kt`、`android/app/src/main/java/com/zerovault/app/ui/VaultScreens.kt`、`android/app/src/main/java/com/zerovault/app/ui/components/Components.kt`、`android/app/src/main/java/com/zerovault/app/ui/components/Navigation.kt`、`android/app/src/main/java/com/zerovault/app/ui/VaultForms.kt`
- **前置文档**：`docs/changes/0026-dynamic-ui-interactions.md`
- **生效版本**：`0.9.1`（`versionCode 14`）

## 背景

用户反馈首页与系统栏体验问题：

1. 「新建」悬浮按钮固定显示或上下滑动出现，希望改为缩小/放大的显隐动画并及时隐藏，避免遮挡条目卡片。
2. 分类筛选胶囊横向滚动，分组与排序分占多行，窄屏需要横向查找；希望分类 / 分组 / 排序工具栏采用统一逻辑压缩在一行显示。
3. 底部系统手势横条区域与页面内容衔接生硬，系统导航栏可能出现强制对比遮罩形成白色底带。

## 方案

### 1. 新建按钮缩小/放大显隐

- `VaultListPanel` 参数改为 `showFab`，调用侧传入 `dockVisible && !searchActive`，面板内再约束 `showFab && !readOnly && visible.isNotEmpty()`：滚动浏览使 Dock 收起、搜索激活、只读或列表为空时隐藏；空列表自带的「新建条目」按钮不受影响。
- 新增 `HideableFab`：使用 `AnimatedVisibility`，显示时从右下角 `TransformOrigin(1f, 1f)` 以 0.55→1.0 弹簧放大并短淡入，隐藏时 1.0→0.55 弹簧缩小并淡出；不再使用上下滑动。Reduce Motion 时仅做 100ms/80ms 淡入淡出。
- 退出期间以 `clearAndSetSemantics {}` 清除无障碍子树并用 `if (visible)` 拦截点击，动画结束后不占位；保留 118dp 底部间距避免与悬浮 Dock 重叠。

### 2. 单行分类 / 分组 / 排序工具栏

- 移除可横向滚动的分类胶囊行与独立第二行工具条，改为 `BoxWithConstraints` 内单一 Row：
  - **分类胶囊**（`ToolbarPill`）：筛选图标 + 当前分类（全部/收藏/2FA/回收站/已过期/附件）+ 下拉箭头；点击打开「筛选分类」`ZvSheet`，以 `ChipsWrap` 展示六类并支持单选后关闭；非「全部」时切换 `actionSubtle` 高亮态。
  - **分组管理**：`ZvIconButton(ZvIcons.Folder, "分组管理")`，直接进入 `VaultRoute.Groups`。
  - **排序胶囊**（同一 `ToolbarPill` 组件）：排序图标 + 短字段标签（最近/标题/创建）+ 升/降序箭头；点击打开「排序方式」`ZvSheet` 选择完整字段（最近修改/标题/创建时间）与方向（降序/升序）；偏离默认排序（最近修改+降序）时高亮。
  - **右侧操作**：回收站筛选时显示「清空回收站」图标，刷新保持圆形图标按钮；中间 `Spacer(weight=1f)` 吸收剩余宽度。
- 宽度自适应：容器宽度 ≥370dp 且字体缩放 ≤1.05 时显示前置图标，行水平内边距 12dp、间距 6dp；窄屏或大字号隐藏分类/排序前置图标，内边距 10dp、间距 4dp，保证 384dp 与 343dp 宽度下回收站五控件仍完整单行显示、无横向滚动。
- 查询、过滤、排序字段或方向变化时 `LazyColumn` 回到顶部，避免排序重排后首条被锚点滚出视口。
- 空态文案按筛选分类区分：回收站/收藏/2FA/已过期/附件为空时显示对应提示，仅在「全部」且非只读空列表显示「新建条目」按钮。
- 清理 `VaultListPanel` 未使用的死参数与调用闭包：`profile/rowsSource/groups/busy/onGroup/onTag/onEdit/onDelete/onRestore/onFavorite/onSettings`。

### 3. 底部系统横条显示优化

- `MainActivity`：API 27+ 显式调用 `enableEdgeToEdge(statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))` 消除部分 ROM 的默认浅色导航栏 scrim；API 24–26 因不支持浅色导航栏图标保留系统默认回退，避免白底白图标。API 29+ 关闭 `isNavigationBarContrastEnforced` / `isStatusBarContrastEnforced`；API 28+ 导航栏分隔线透明；深浅色图标由 `ZeroVaultApp` 的 `WindowCompat.getInsetsController` 同步。
- `ZeroVaultApp` 根 `Box` 在 `background(zvColors().background)` 之后才应用 `windowInsetsPadding(WindowInsets.safeDrawing)`，背景延伸至状态栏与手势条下方；`TabBar` 保留 `navigationBarsPadding()`，FAB/Toast 位于根安全区内，无双间距。
- 内容底部渐隐：
  - `VaultListPanel` 在列表底部增加 32dp 从透明到画布色的垂直渐变，排在 LazyColumn 之上、FAB 之下（不拦截触摸）；
  - `Page` 在滚动内容容器底部增加 28dp 同色渐变，默认底部留白从 20dp 提升至 32dp，避免末项操作被渐隐覆盖；
  - `GeneratorScreen` 独立滚动区底部增加同样 28dp 渐变（仍预留 124dp 供 Dock 滚动避让）。

## 执行验证记录

- 模拟器实测（`ZV_Review` 1080×2400，x86_64 debug 包）：
  - **384dp 手机同宽**（`wm density 450`）：单行工具栏显示 `筛选图标 全部 ▾`、文件夹图标、`⇅ 最近 ▾`、刷新；点击分类胶囊打开「筛选分类」面板，六项分类可单选；切到回收站后单行显示 `回收站 ▾`、文件夹、`最近 ▾`、清空回收站、刷新，无溢出、无横向滚动；空态显示「回收站为空 / 被删除的条目会保留在这里」，不显示新建条目按钮与 FAB。
  - **窄屏 343dp**（`wm density 500`）：自动进入紧凑模式，隐藏前置筛选/排序图标，回收站五控件仍完整单行显示。
  - **排序与滚动**：排序面板选 `标题 + 升序` 后胶囊保持高亮并显示 `标题 ↑`，列表首条 GitHub 回到顶部；9 条数据上滑后无障碍树中 `新建`/`生成器` 计数均为 0，短距离下滑恢复后均回到 1。
  - 新建按钮显隐改为 `scaleIn/scaleOut`（0.55→1.0，右下角原点）弹簧缩放 + 短淡入淡出，无上下位移动画；退出期间语义清空、点击受保护。
- 发布门禁与构建（2026-12-22，Windows Git Bash，Android SDK 36 / JBR / Rust `cargo-ndk` arm64-v8a）：
  - 命令：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a --console=plain`（注入 `ZEROVAULT_RELEASE_*` 正式签名环境变量）
  - 输出：`Version gate OK: 0.9.1 (14)`；`BUILD SUCCESSFUL in 1m 18s`；JVM 单测 55 通过 / 0 失败 / 0 错误 / 0 跳过；Lint `0 errors, 30 warnings`。
  - 产物（最终单行工具栏版）：`android/app/build/outputs/apk/release/app-release.apk`，5,064,591 字节；SHA-256 `1c4f98dde9bb8cc5102ab8b4a4cb359911af5d8e19421cefab866dd846cb8500`；`apksigner verify --print-certs` 通过，签名证书 DN `CN=ZeroVault, OU=Android, O=ZeroVault, L=Unknown, ST=Unknown, C=CN`，证书 SHA-256 `27550bdf7f8bf2e3909f8281aadba85623f951f015392b1d3f080a34913d3561`。
- 真机覆盖安装（2026-12-22，Honor BRT-AN00，无线调试）：执行 `adb install -r app-release.apk` 返回 `Success`；升级前后 `versionName=0.9.1 / versionCode=14`，`firstInstallTime=2026-12-21 23:30:29` 保持不变，`lastUpdateTime` 更新为 `2026-12-22 19:21:59`，确认原位升级且保留应用数据。
