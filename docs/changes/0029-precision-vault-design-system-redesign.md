# 0029 - 设计语言 3.0「精密金库」重构、跨端令牌统一与体验断层修复

- **状态**：已实现（待发布）
- **影响范围**：`design-tokens.json`、`android/tokens.gradle`、`PRODUCT.md`、`DESIGN.md`、`docs/design/README.md`、`android/app/src/main/java/com/zerovault/app/{ui,autofill,qr,storage}/`、`android/app/src/main/res/{drawable,layout}/`、`android/app/src/test/java/com/zerovault/app/ui/ContrastTokenTest.kt`
- **前置文档**：`docs/changes/0028-overall-design-consistency.md`
- **生效版本**：`0.9.1`（`versionCode 14`，未递增）

## 背景

在 v0.9.1（设计系统 2.4）源码与文档审阅中，Refactoring UI 8 项快诊得分为 **4/10**，主要不足包括：

1. **视觉同质化（「白卡套娃」）与层次扁平**：几乎全部页面套用同一「冷雾蓝灰底 + 投影白卡 + 淡蓝方底图标」模板；`ZvRow` 的 `trailing` 同时混用操作动词、实时值与静态元数据；`ZvBadge` 几乎全部复用同一青蓝浅底；列表收藏角标误用爱心图标且忽略 `iconId`。
2. **令牌体系不完整与跨端割裂**：缺 `500` 字重、字距令牌、`tnum` 表格数字规范与 Material 3 主题桥接；存在 `12dp` 圆角、`size * 0.28f`、`FontWeight.SemiBold`、`2dp` 阴影、`1.5dp` 边框与硬编码底边距；`AutofillAuthActivity` 与 `QrScannerActivity` 未接入设计令牌且前者不支持深色模式；语义色 `info`/`action` 过近、`dangerSubtle` 偏玫粉、`successSubtle` 偏青薄荷。
3. **平台适配与交互瑕疵**：宽屏（`>= 768dp`）仍沿用手机底部悬浮 Dock 而未切换 `NavigationRail`；`TabBar` 半透明导致滚动文字透视残影；`ZvSheet` 滚动易误关且遮罩未覆盖状态栏/导航栏；设置页堆叠 9 张卡片且生物识别用禁用开关表达状态；Toast 死钉 `116dp` 缺 `liveRegion`；多行备注未顶对齐；`DetailScreen` 标题与头部卡片重复。
4. **体验断层与文档漂移**：详情明文密码、受保护字段及大字页未调用 `PasswordGlyphs` 分色；详情页缺收藏星标入口；2FA 无实时每秒倒计时刷新；`VaultListModel` 的 `groupId`/`tag` 筛选未接入 UI；`EditorScreen` 未消费 `prefill` 与 `confirmLeave`；`Confirm` 弹层未接入任何高危操作；`DESIGN.md` 与 `docs/design/README.md` 仍保留过期 RN 描述与已删 `src/` 路径。

## 方案

### 1. 设计语言 3.0 与令牌单源（`design-tokens.json`、`android/tokens.gradle`、`ContrastTokenTest.kt`）

- 确立 **「精密金库（Precision Vault）」** 设计语言：冷建筑石板中性色 + 深海青蓝主色（浅色 `#0f5e73` / 深色与纯黑 `#49b5cf`）+ 四维清晰语义色（翡翠绿 / 琥珀金 / 建筑红 / 钢靛蓝）；新增 **纯黑 OLED**（`oled`）第三套主题（同步更新 `SettingsStoreV1` 白名单至 `system / light / dark / oled`，保持 `schemaVersion = 1` 向后兼容）。
- 补齐 `fontWeight.medium (500)`、`letterSpacing`、`borderWidth.focus (1.5dp)`、`spacing.10/14` 与 `radius.xs (6dp)`，收紧圆角至 `12/16/24dp`（控件/卡片/弹层）。
- `android/tokens.gradle` 扩充生成 `ZvColorInts`（浅/深/纯黑三套 ARGB `Int`）与 `ZvScannerColors`（固定深色扫码取景页），彻底消除原生 View 硬编码色值。
- `ContrastTokenTest` 扩展为校验 **浅 / 深 / 纯黑 126 组**语义文本与头像配对（WCAG AA `>= 4.5:1`，最低 **`5.10:1`**）。

### 2. 主题引擎与基础组件（`ZvTheme.kt`、`Components.kt`、`Navigation.kt`）

- `ZvTheme` 支持 `system / light / dark / oled` 四态解析，并桥接 Material 3 `colorScheme`、`typography`、`shapes`；新增 `LocalZvBottomChromeHeight` 动态下发底部导航占位高度。
- 层次克制：内联分组表面 `zvCardSurface` 全主题统一 `1dp borderSubtle` 细描边（取消逐行投影气泡）；悬浮层 `zvFloatingSurface` 专用于 Dock / FAB / Toast / BottomSheet。
- 明确分离 `ZvRow`（导航/操作，新增 `danger`/`trailingBadge`）与 `ZvKvRow`（键值对，弱化标签 + `tnum` 数值 + 独立 48dp 动作图标）。
- 新增 `ZvTone` 语义徽标、`ZvTotpRing` 环形倒计时、`ZvTotpPill` 列表实时 2FA 胶囊、`ZvCountdownBar` 限时进度条；`PasswordGlyphs` 改用单 `Text` + `AnnotatedString`（支持 `groupByFour`）；`EntryAvatar` 恢复 KeePass 语义分类图标映射并改用 `ZvIcons.Star`。
- 修复：`ZvSheet` 仅顶部拖柄区域响应下拉关闭（阈值 `56dp`）；`ZvField` 多行顶对齐与 `keyboardOptions/Actions`；`ZvSwitch` 拇指对称居中（`3dp / 23dp`）；`ZvDivider(startIndent)` 修正内缩对齐；`Icons.AutoMirrored.Rounded.OpenInNew` 替代弃用图标。
- `LocalTopInsetHandled` 配合 `ZeroVaultApp` 移除外层 `safeDrawing` 截断，实现 **`ZvSheet` 全屏 edge-to-edge 遮罩**，同时确保折叠标题、宽屏分栏与异形屏安全区正确。

### 3. 主架构与 13 屏重构

- **`UnlockScreen`**：精密同心刻度环标志、键盘 Done 提交、生物识别 tonal 快捷按钮、非卡片化底部操作行（分隔线与卡片边齐平）与同步冲突/待上传徽标。
- **`VaultScreens`（主壳 + 列表 + 详情 + 大字）**：
  - 宽屏（`>= 768dp`）切换左侧 `80dp` `ZvNavRail` + `0.42/0.58` Master-Detail 分栏与 `1dp` 垂直分隔线。
  - 手机底部悬浮 Dock 改为实底 `c.tabBarBg`（消除无模糊层透视文字残影），配 `48–64dp` 三段式底部渐隐；Toast 动态随 Dock 显隐贴合底部并补齐 `LiveRegionMode.Polite`。
  - 统一 `VaultListModel` 状态单源，筛选面板补齐「分类 / 分组 / 标签」三段筛选，列表每秒刷新 `ZvTotpPill` 与环形倒计时；采用单层 `drawBehind` 整组细描边容器 + `70dp` 内缩分隔线（消除相邻双线与逐行投影）。
  - `DetailScreen` 顶栏改为「条目详情」避免重复标题，右上角补齐**收藏星标开关**与编辑入口；明文密码、受保护字段与历史密码全部启用 `PasswordGlyphs` 分色与 `20s` 倒计时条；新增独立实时 **2FA 大字卡（整卡可点击复制，≤5s 切换危险色）**；永久删除 / 清空回收站 / 清空或删除历史接入 `Confirm` 二次确认。
  - `LargeScreen` 启用 4 位分组 `PasswordGlyphs` 分色大字与 `30s` 倒计时条。
- **`VaultForms`（编辑 + 生成器）**：`EditorModel` 真正消费内存 `prefill`（路由持久化仍剥离明文），新增未保存返回 `Confirm` 守卫、密码行内一键生成强密码图标、自定义字段独立删除图标与待保存附件移除；`GeneratorScreen` 增加字符分色图例、4 段式强度条、最后字符集禁用保护与动态底部留白。
- **`VaultForms2`（设置 + 辅助页）**：9 张碎卡重组为 5 个内聚分组（外观语言 / 安全锁定 / 自动填充浏览器 / 当前密码库与备份 / 关于）；语言与主题改用 `ZvSegmented`（含「纯黑」）；生物识别改为状态徽标 + 直操作；备份列表显示体积与修改时间；`CryptoScreen` 高亮当前预设；`DiagnosticsScreen` 新增可视化分段耗时条；删除分组、强制覆盖远端与清除浏览器信任记录全部接入 `Confirm`。
- **`SourceScreen`**：统一 `ZvSegmented`、`ZvKvRow`、内嵌目录浏览器单层细描边列表与目标文件 `ZvTone.Accent` 徽标。

### 4. 原生自动填充与扫码视觉统一

- `AutofillAuthActivity`：彻底移除 `Color.WHITE/BLACK/DKGRAY/RED` 硬编码，改用 `ZvColorInts`（自动匹配浅色/深色/纯黑 OLED），重做圆角卡片外壳、聚焦边框输入框、胶囊按钮与暗色兼容对话框，保持 `FLAG_SECURE` 与零 Compose 隔离。
- `QrScannerActivity`：全部硬编码色值迁移至 `ZvScannerColors`。
- `autofill_suggestion_item.xml` 与 `ic_zerovault_shield.xml` 同步新品牌色（`#0F5E73`）与排版留白。

### 5. 文档同步

- 新增 `PRODUCT.md`（确认的产品事实与安全约束，无视觉处方）。
- 重写 `DESIGN.md` 为设计系统 3.0 手册，消除与实现漂移及 RN 时代术语。
- 更新 `docs/design/README.md` 指向当前 Compose / Gradle / `ContrastTokenTest` 入口。

## 实施文件清单

- 新增：`PRODUCT.md`、`docs/changes/0029-precision-vault-design-system-redesign.md`
- 修改：`design-tokens.json`、`android/tokens.gradle`、`DESIGN.md`、`docs/design/README.md`、`docs/changes/README.md`、`docs/README.md`
- 修改（源码）：`SettingsStoreV1.kt`、`ZvTheme.kt`、`Components.kt`、`Navigation.kt`、`ZeroVaultApp.kt`、`UnlockScreen.kt`、`VaultScreens.kt`、`VaultForms.kt`、`VaultForms2.kt`、`SourceScreen.kt`、`AutofillAuthActivity.kt`、`QrScannerActivity.kt`、`autofill_suggestion_item.xml`、`ic_zerovault_shield.xml`
- 修改（测试）：`ContrastTokenTest.kt`

## 执行验证记录

- **执行环境**：Windows，JDK (`C:\Program Files\Android\Android Studio\jbr`)，Android SDK (`C:\Users\root\AppData\Local\Android\Sdk`)，`cargo-ndk`，`ZV_Review` 模拟器（`1080×2400`，`wm density 450` 即 `384dp` 手机同宽，及 `2400×1080 @ 420dpi` 平板宽屏模拟）。
- **硬编码复查**：对 `ui/`、`AutofillAuthActivity.kt`、`QrScannerActivity.kt` 检索十六进制色值、`Color.WHITE/BLACK/DKGRAY/RED` 与越界圆角/阴影/字重，结果 **0 处违规**。
- **对比度与单测/Lint/构建门禁**：
  - 命令：`.\gradlew.bat :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a --console=plain`
  - 实际输出：`Version gate OK: 0.9.1 (14)`；`Contrast gate OK: 126 pairs, min=5.10:1 (light syntaxSymbol/surfaceSunken)`；JVM 单测 **55 通过 / 0 失败 / 0 跳过**；Lint **0 errors, 30 warnings**；`BUILD SUCCESSFUL in 47s`。
  - 未签名 Release 产物（本地未注入正式签名环境变量）：`android/app/build/outputs/apk/release/app-release-unsigned.apk`，`5,117,843` 字节，SHA-256 `C57E6F53B1B7E53F84C06C0CCC5AAA65F0AE77D77913019BB7545CDD47887C5A`。
- **模拟器截图验收（仅操作 `ZV_Review`，未触碰已连接真机）**：
  - 安装 `x86_64` Debug 包并在合成密码库 `ReviewVault`（含 RFC 6238 测试向量 `JBSWY3DPEHPK3PXP` 2FA 与星标）中逐屏核查：
    - 浅色（`light`）：解锁页（键盘展开/收起）、`ProfileSwitcher` 弹层、新建库、空首页、新建条目（含行内生成强密码按钮）、详情页（未展开 + 展开分色密码 + 20s 进度条 + 2s 紧急红色 2FA 卡 + 底部 Toast）、列表（含实时 2FA 环 + 星标）、生成器（分色图例 + 4 段强度条）、设置（5 组内聚 + 纯黑入口）。
    - 深色（`dark`）与纯黑（`oled`）：解锁页、全屏 edge-to-edge 遮罩弹层、列表（含普通/警告琥珀/紧急红三态 2FA 胶囊）、生成器、设置。
    - 大字号（`font_scale 1.3`）：生成器选项、预设与底栏无裁切。
    - 平板宽屏（`2400×1080 @ 420dpi`）：左侧 `80dp` `ZvNavRail` + `0.42/0.58` Master-Detail 双栏与 `1dp` 分隔线渲染正常。
  - 截图复核后完成一轮集中打磨并重新构建验证：Dock 改实底消除文字透视残影、拉高底部渐隐、`ZvSwitch` 拇指对称居中、`ZvField` 多行顶对齐、`DetailScreen` 去重复标题且 2FA 整卡可点复制、`UnlockScreen` 分隔线齐平、`ZvSheet` 全屏 edge-to-edge 遮罩与 `AutoMirrored` `OpenInNew`。
- **签名 Release 构建与真机覆盖安装**（2026-12-22，Honor `BRT-AN00`，无线调试）：
  - 命令：内存加载 `C:\Users\root\.dev\ZeroVault-signing\keystore.properties` 至 `ZEROVAULT_RELEASE_*` 后执行 `.\gradlew.bat :app:assembleRelease -PzerovaultRustAbis=arm64-v8a --console=plain`（未回显任何密钥值）。
  - 输出：`BUILD SUCCESSFUL in 33s`；产物 `android/app/build/outputs/apk/release/app-release.apk`，`5,130,131` 字节，SHA-256 `ebd2c838427fcd68e88a228f5a96ec3dabf89d961cc78defa3a970c6000d0f9e`。
  - 签名校验：`apksigner verify --print-certs` 通过，证书 SHA-256 `27550bdf7f8bf2e3909f8281aadba85623f951f015392b1d3f080a34913d3561`（与 `keystore.properties` 一致）。
  - 安装结果：`adb -s adb-A7UX6R6924019608-oe39Uq._adb-tls-connect._tcp install -r` 返回 `Success`；`versionName=0.9.1 / versionCode=14`；`firstInstallTime=2026-12-21 23:30:29` 保持不变，`lastUpdateTime` 更新为 `2026-12-22 20:26:10`，应用数据原位保留。
- **已知限制 / 未执行项**：
  - 未执行 `connectedDebugAndroidTest` 仪器化测试；
  - `AutofillAuthActivity` 与 `QrScannerActivity` 已通过编译与静态检查，尚未在真机/模拟器内触发真实第三方表单自动填充或相机实景截图；
  - 宽屏（`>= 768dp`）下左侧 `ZvNavRail` 顶部与右侧 `HomeHeader` 左侧同时展示 `BrandMark`，属轻微视觉冗余，后续可微调隐藏右侧重复标志；
  - Rust 核心源码本轮未改动，未重跑 `cargo test --workspace`；
  - `0.9.1` 版本号与 `CHANGELOG.md` 未递增（如需发版可另行递增至 `0.10.0`）。

## 后续验证建议

1. 在真机上核对浅色/深色/纯黑 OLED 三套主题、`AutofillAuthActivity`、`QrScannerActivity` 实景取景及 120Hz 滚动/触觉表现。
2. 补齐 `connectedDebugAndroidTest` 回归与 `font_scale 1.3` 下首页/设置/编辑页的窄屏（343dp）截屏核对。
3. 视发版计划决定是否将 `versionName` 递增为 `0.10.0` 并补全 `CHANGELOG.md`。
