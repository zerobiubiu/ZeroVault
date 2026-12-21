# 0026 - Compose 动态交互重构（悬浮 Dock / 动态搜索 / 折叠标题 / 触觉）

- **状态**：已实现（待发布）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/ui/**`、`DESIGN.md`
- **前置文档**：`docs/changes/0024-modern-ui-visual-refresh.md`、`docs/changes/0025-generator-slider-and-ux-redesign.md`
- **生效版本**：`0.8.0`（未递增）

## 需求分析与计划

用户提出的交互目标可拆成 7 条可验证原则：

1. **悬浮 Dock**：Dock 浮在内容之上，外层不铺整宽背景，透明区域直接看到当前页面内容；内容可滚到 Dock 下方。支持按住横向拖动切换 Tab；浏览下方内容（内容上移）时 Dock 向下收起至隐藏，反向滚动立即出现；动画可被打断。
2. **动态搜索**：首页搜索框默认隐藏，触发入口在标题栏右上角锁定按钮左侧；点击或列表顶部向下拖拽时弹出并聚焦；返回键/关闭按钮收起并清空。
3. **折叠标题**：首页标题块随内容滚动上滑自动收起，反向滚动恢复；搜索激活期间保持展开。
4. **平顺页面切换**：根流程（加载/来源/解锁/密码库）、主 Tab、路由栈、底部弹层均使用方向一致的柔顺过渡。
5. **生成器模式切换**：密码/词组/PIN 分段支持按住拖动切换；分段固定在顶栏下方占位，内容在其下方独立滚动，滚动不移动分段。
6. **马达反馈**：所有可交互动作按语义分级触觉（选择/确认/危险/开关/长按/外壳显隐）。
7. **泛化**：同样的拖动分段、平移动画、可打断弹簧、触觉与底部适配应用到其他类似页面与控件。

执行计划：基础反馈层（Haptics + 分段拖动 + 弹层动画）→ 首页动态外壳（滚动感知控制器、搜索、悬浮 Dock）→ 生成器固定分段与内容滚动 → 全局页面过渡 → 门禁与模拟器验证。

## 方案与实施

### 1. 基础反馈层

- 新增 `ui/components/Haptics.kt`：`ZvHaptics` 统一封装 `View.performHapticFeedback`，分级提供 `tick / select / toggle / confirm / reject / longPress`；API 30+ 使用 `CONFIRM/REJECT`，低版本回退 `LONG_PRESS`。
- 接入范围：`ZvButton`（主操作确认、次操作轻触、危险拒绝）、`ZvIconButton`、`ZvRow`、`ZvSwitch`（toggle）、`ZvChip`（选择）、`ZvFab`（确认）、`ZvField` 密码显示/隐藏切换（toggle）、`ZvSliderRow`（每步选择 + 按钮）、`ZvSegmented`（跨段轻触 + 提交确认）、`ZvSheet`（进入与关闭）。
- `ZvSegmented` 重写：`BoxWithConstraints` + 弹簧滑动指示器；手势与外层 48dp 满高区域绑定（分段项语义高度 48dp，视觉指示器 40dp 内缩 4dp），`indexAt` 扣除左右 4dp padding 后映射；按住横向拖动时指示器跟随手指、跨段触发触觉，抬手提交选择；保留 TalkBack 语义 `Role.Tab` 与 `onClick`；无子项 `selectable` 抢手势。
- `ZvSheet` 增加 `230ms` 减速入场（遮罩淡入 + 面板上滑）与开关触觉。
- `ZvField` 增加 `textModifier` 以支持聚焦请求落到内层 `BasicTextField`。
- `LocalReduceMotion` 降级：Dock/FAB/分段/开关/弹层动画在系统 Reduce Motion 时使用 `snap()`，标题/搜索/Tab/路由/根流程降级为短淡入淡出，不执行位移动画。

### 2. 滚动感知外壳（`ScrollChrome.kt`）

- 新增 `ScrollChromeState` + `rememberScrollChromeState()`：
  - 通过 `NestedScrollConnection.onPostScroll` 读取**实际消费**的滚动增量，累计超过 22dp 触发状态切换，避免顶部/底部越界误触。
  - 向下浏览内容（`consumed.y < 0`）：隐藏 Dock；若允许折叠则同时收起首页标题。
  - 反向滚动（`consumed.y > 0`）：恢复 Dock 与标题；支持被反向滚动立即打断弹簧动画。
  - 顶部继续下拉（`available.y > 0`）累计超过 56dp：恢复外壳并触发 `onPullDownAtTop`（展开搜索框）。
  - `updateScrollResponsive(enabled)`：路由栈存在时禁用外壳反馈，避免详情/编辑页滚动误触发 Dock/触觉；`updateHeaderCollapseEnabled` 控制搜索激活时只隐藏 Dock、不折叠标题。

### 3. 首页动态化（`VaultScreens.kt`）

- **标题栏搜索**：默认只显示标题 + 搜索图标 + 锁定按钮（搜索图标紧邻锁定按钮左侧）。点击搜索图标或顶部下拉触发 `AnimatedContent` 展开搜索输入框（淡入 + 横向滑入），自动请求焦点并弹出键盘；关闭/返回清空查询并折叠。搜索激活时标题栏保持展开。
- **折叠标题**：`AnimatedVisibility`（`expandVertically/shrinkVertically` 弹簧 + 淡入淡出）包裹标题块；滚动浏览时收起，反向滚动或下拉搜索时恢复。
- **悬浮透明 Dock**：Dock 从 `Column` 布局流移至根 `Box` 底部 overlay（`zIndex(10f)`）；外层无背景，仅胶囊本体带表面与投影，透明区域直接显示页面内容。`offset(y)` 由弹簧 `animateDpAsState` 驱动（0 ↔ 170dp）；隐藏时清除语义并禁用手势。按住 Dock 横向拖动时滑动指示胶囊跟随手指、跨 Tab 轻触、抬手确认并切换。
- 内容底部适配：列表 `contentPadding.bottom = 128dp`，空状态也改为可滚动 `LazyColumn` 以支持顶部下拉搜索；FAB 随 Dock 显隐在 `118dp ↔ 20dp` 间弹簧移动；设置页 `Page(bottomInset = 108dp)`；生成器底部预留 124dp。
- 列表入口移除旧搜索框（搜索统一收归标题栏）；路由页面隐藏 Dock。

### 4. 生成器固定分段头（`VaultForms.kt` / `Navigation.kt`）

- 新增 `PageFixed`（复用 `PageTopBar`，但内容区不整体滚动）。
- `GeneratorScreen` 改为：顶栏下方固定 `ZvSegmented`（密码/词组/PIN），下方独立 `verticalScroll` 内容（结果卡、重新生成/复制、主按钮、选项卡片）。滚动内容时分段头边界保持不变，内容在分段头下方滚动；拖动分段条切换模式并触觉确认。

### 5. 页面过渡（`ZeroVaultApp.kt` / `VaultScreens.kt`）

- 根流程 `AnimatedContent`：加载 / 来源配置 / 密码库容器之间淡入 + 轻微缩放（`scale 0.985→1`，退出 `0.99`），旧容器以旧 `OpenVault` 快照退出，避免状态切换时崩溃。
- **锁定/解锁安全边界**：`RootStage.Unlock` 不走 `AnimatedContent` 退出保留，直接渲染解锁页；锁定瞬间立即销毁旧 `VaultHomeContent` 及其 ViewModelStore，解锁瞬间立即销毁旧 `UnlockScreen`，敏感页面不会因退出动画延迟销毁。
- 主 Tab：`AnimatedContent` 按 `vault→generator→settings` 方向横向滑入淡入 + 反向滑出。
- 路由栈：`AnimatedContent(targetState = stack, contentKey = last route)`，推进从右滑入、返回向右滑出，支持连续打断。
- `VaultHomeContent` 改为 `internal`，供根阶段直接以旧 vault 快照渲染退出动画。

## 执行验证记录

- Android 门禁：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a` → **BUILD SUCCESSFUL**；JVM **55/55**；lint **0 errors / 30 warnings**（最终 48dp 分段触控、Reduce Motion 与锁定边界修正后复跑）。
- 模拟器实测（`ZV_Review` 1080×2400，x86_64 debug 包）：
  - **悬浮 Dock 拖动切换**：从底部 Dock 横向拖动（`260→900`）由「密码库」切到「设置」，反向（`900→250`）切回「密码库」；滑动指示跟随、选中内容正常切换。
  - **Dock 滚动隐藏/恢复**：设置页向上滑动内容后 Dock 文本完全从无障碍树消失（收起隐藏）；反向滑动后 Dock 恢复至 `[205,2201][313,2253]` 等原始位置。
  - **首页折叠标题与 Dock**：7 条条目列表中向上滚动，标题搜索图标计数从 1 变 0、Dock 隐藏，主 FAB 下移至 `[901,2180][985,2241]`；反向滚回顶部时标题与 Dock 恢复，并在顶部继续下拉自动展开搜索框。
  - **动态搜索**：点击搜索图标（`[820,192][878,250]`，锁定按钮 `[957,192][1015,250]` 左侧）展开输入框并聚焦弹出键盘，输入 `git` 过滤列表；返回键先收键盘、再收起搜索并恢复标题。顶部下拉（`540,750→540,1600`）同样弹出搜索框。
  - **生成器固定分段**：滚动内容前后 `密码/词组/PIN` 文本边界完全一致（`[176,344][248,396]` / `[505,344][577,396]` / `[839,349][898,392]`），内容在分段头下方独立滚动；拖动分段条 `250→900` 切到 PIN（`位数 / 6 位`），`900→520` 切到词组（`6 词`）；48dp 触控区重排后复测拖动切换仍正常。
  - **锁定/解锁边界**：生成器页点击锁定后立即切换到解锁页（无旧页退出保留），输入主密码解锁后立即回到密码库首页；无崩溃日志。
  - **页面过渡与路由**：锁定后回到解锁页、再次解锁正常（无重复解锁/崩溃日志）；打开 `GitHub` 详情页时 Dock 消失，返回首页 Dock 恢复到底部；Tab 拖动切换日志无 FATAL/AndroidRuntime 崩溃。
  - **动态 FAB/底部适配**：Dock 隐藏时 FAB 从 `118dp` 下移到 `20dp` 安全区上方；设置页、生成器底部预留滚动空间，最后内容可滚出 Dock 遮挡区域。
  - **触觉**：模拟器 `VibratorManagerService` 报告 `vibrateOn=true`；`ZvHaptics` 已接入所有共享控件（含 `ZvField` 密码显示/隐藏按钮）与自定义 Dock/分段/滑块/搜索/外壳状态切换（模拟器无实体马达，触感强度需真机确认）。
  - **真机更新保数据**：对 `com.zerovault.app.compare` 使用 `adb install -r` 原地更新后 `firstInstallTime` 保持 `2026-12-19 21:36:09` 不变，未卸载重装，保存的数据库连接与私有数据保持原位。
  - **旧版移除**：卸载旧包 `com.zerovault.app`（0.7.0）后设备仅保留新版 `com.zerovault.app.compare`（0.8.0），新版数据目录未受影响。
- 已知限制：页面过渡中间帧未逐帧录屏；深色模式未截图巡检；真机仅完成对照包覆盖安装。
- 对照包（`com.zerovault.app.compare`，`0.8.0` / `versionCode=12`，正式证书 `CN=ZeroVault`）：**5,049,503 B**，SHA-256 `b0d0c3e33bd45bd71a181d24a8677ea9b830169da75e9efeb1dc5b32e735732e`；已 `adb install -r` 原地更新到真机 `BRT-AN00`（`Success`，`lastUpdateTime=2026-12-21 23:15:58`），设备内 APK 与本地哈希一致；`firstInstallTime=2026-12-19 21:36:09` 与更新前一致、`dataDir=/data/user/0/com.zerovault.app.compare` 未变，证明未卸载重装、数据库连接与私有数据原位保留；旧版 `com.zerovault.app` 0.7.0 已卸载（`Success`），设备仅保留新版 `com.zerovault.app.compare`；路径 `C:/Users/root/.dev/ZeroVault-compare/ZeroVault-0.8.0-compare-arm64.apk`。
