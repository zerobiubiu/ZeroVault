# 0024 - Compose UI 现代视觉体系焕新（设计系统 2.2）

- **状态**：已实现（待发布）
- **影响范围**：`design-tokens.json`、`DESIGN.md`、`android/app/build.gradle`、`android/app/src/main/java/com/zerovault/app/ui/**`
- **前置文档**：`docs/changes/0021-ui-alignment-and-layout-fixes.md`、`docs/changes/0023-webdav-error-mapping-and-shared-key-auth.md`
- **生效版本**：`0.8.0`（未递增）

## 背景

用户反馈功能已基本对齐，但 UI 仍停留在早期「平铺细线 + 小圆角」风格，与当前主流 Android 设计语言存在明显代差：卡片与背景层次弱、输入框无填充感、底部导航为扁平横条、设置页与表单为长列表、图标仅使用 Material Core 基础集。需要在不改动业务逻辑的前提下做一次系统级视觉焕新。

## 方案

### 1. 设计系统 2.2（令牌层）

- 圆角升级：`radius.sm 8 / md 14 / lg 20 / xl 28`；新增 `ZvShape.button` 全胶囊按钮，卡片 `20dp`、弹层 `28dp`。
- 表面色彩刷新：
  - 浅色：画布 `#f2f5fa`、卡片 `#ffffff`、输入容器 `surfaceRaised` + `borderSubtle` 描边、按压态 `#edf2f8`、actionSubtle `#e7f5fa`。
  - 深色：画布 `#0b0f15`、卡片 `#141a22`、surfaceRaised `#1b222d`、surfaceNested `#202834`、surfaceSunken `#070b10`，卡片与底栏使用细描边而非投影。
- 排版：新增 `display`（24sp 半粗）、`label`（14sp 半粗）、`bodyStrong`（16sp 半粗）；`section` 改为 12sp 半粗 + 字距 0.4sp。
- 对比度门禁保持 80 组 WCAG AA 全部通过（`ContrastTokenTest`）。

### 2. 组件层（`Components.kt` / `Navigation.kt`）

- **图标体系**：引入 `material-icons-extended`（R8 裁剪未使用图标），`ZvIcons` 统一切换为 Material Rounded 图标并扩展搜索、可见性、复制、密钥、文件夹、历史、安全、云、指纹、同步、导入导出等语义图标。
- **按钮**：主/次/危险按钮统一胶囊形（52dp 高），主按钮带轻投影；次级使用 tonal `actionSubtle`。
- **输入框**：填充式 54dp 输入框（多行 96dp），聚焦时 1.5dp `action` 描边，错误态 `danger`；密码可见性改为图标按钮；支持前置搜索图标。
- **卡片**：浅色模式柔和投影、深色模式 1dp 描边（二者不叠加）；支持自定义内边距与间距。
- **行组件**：新增可选前置语义图标块（38dp 圆角浅色底），用于设置页与详情页分组行。
- **筛选标签**：选中态为 `actionSubtle` 填充 + 半粗文字，未选中为白底细描边胶囊，移除冗余勾选图标。
- **分段控件**：新增 `ZvSegmented`（`surfaceSunken` 轨道 + 白色激活胶囊），用于生成器模式与来源类型切换。
- **徽标**：新增 `ZvBadge`，用于来源、分组、回收站、过期、2FA 等状态。
- **开关/滑块**：开关滑块与轨道加入 `animateDpAsState` / `animateColorAsState` 过渡；滑块步进按钮改为圆形 tonal 图标按钮。
- **底部弹层**：圆角 28dp、拖动把手 36×4dp、浅色投影。
- **页面顶栏**：移除底部分隔线，高度 60dp，返回/操作按钮为 48dp 圆形描边图标按钮，内容区间距 14dp。

### 3. 页面层

- **主界面**：
  - 头部改为 `BrandMark(38)` + 密码库名称 + 来源/解锁状态副标题 + 圆形锁定按钮。
  - 底部导航改为悬浮胶囊 Dock（最大宽 520dp）：激活项显示 `actionSubtle` 胶囊背景 + 图标 + 文案。
  - 搜索框带前置搜索图标；筛选标签单行横向滚动；列表项改为独立 20dp 圆角卡片（浅色 1dp 描边）、2FA 以徽标展示、收藏图标、扩展 FAB。
  - Toast 改为悬浮投影卡片并上移避免与 Dock 重叠。
- **解锁页**：品牌标识 + 24sp 标题 + 来源徽标；表单收拢进卡片，主按钮带解锁图标、生物识别按钮带指纹图标；编辑来源/切换密码库合并为图标分组卡片；空状态提供本地/WebDAV 两张图标入口卡片。
- **条目详情**：分组徽标（分组/回收站/已过期）、标签徽标；凭据卡（用户名、密码、复制/全屏按钮）与信息卡（URL、2FA、备注、自定义字段、附件）分离，按条件渲染分隔线避免孤立横线；历史版本使用独立分组卡与卡片；底部操作改为图标胶囊按钮。
- **生成器**：分段模式选择、密码大字预览卡、强度标签 + 线性强度条 + 熵值、选项卡（滑块 + 字符集标签）、复制/新建胶囊按钮。
- **编辑表单**：基本信息、2FA、分组与到期、自定义字段、附件分别收拢为分组卡片；多行备注 96dp。
- **设置页**：所有分组改为带图标行的卡片：外观与语言、隐私与自动锁定（带分隔线的开关组）、切后台自动锁定、生物识别、受信任浏览器、本地备份、当前密码库（9 个图标导航行）、关于卡片（品牌标识 + 版本 + 说明）。
- **来源配置 / WebDAV 浏览器**：来源类型改为分段控件；基础信息、密钥文件、主密码与解锁分为三张卡片；WebDAV 浏览器移除底部分隔线，目录/文件项改为圆角卡片行并带文件夹/文件图标，空目录使用统一空状态。
- **分组/同步冲突/修改主密码**：分组列表与表单卡片化；同步状态徽标、差异摘要改用嵌套浅色面板避免卡片套卡片。

## 实施文件清单

- `design-tokens.json`：圆角与浅/深色表面语义色刷新。
- `DESIGN.md`：升级为设计系统 2.2 说明。
- `android/app/build.gradle`：新增 `androidx.compose.material:material-icons-extended`。
- `android/app/src/main/java/com/zerovault/app/ui/theme/ZvTheme.kt`：新增 `ZvShape.button`、`ZvType.display/label/bodyStrong`。
- `android/app/src/main/java/com/zerovault/app/ui/components/Components.kt`：组件全面重构与新增 `ZvSegmented` / `ZvBadge` / 图标扩展。
- `android/app/src/main/java/com/zerovault/app/ui/components/Navigation.kt`：Page 顶栏与 Chip 间距更新。
- `android/app/src/main/java/com/zerovault/app/ui/VaultScreens.kt`：头部、悬浮 Dock、列表卡片、详情卡片、大字密码页。
- `android/app/src/main/java/com/zerovault/app/ui/UnlockScreen.kt`：解锁页、空状态、密码库切换弹层。
- `android/app/src/main/java/com/zerovault/app/ui/VaultForms.kt`：编辑表单分组卡片、生成器视觉重构。
- `android/app/src/main/java/com/zerovault/app/ui/VaultForms2.kt`：设置页分组卡片、分组管理、同步冲突、修改主密码。
- `android/app/src/main/java/com/zerovault/app/ui/SourceScreen.kt`：来源配置分组卡片、WebDAV 浏览器卡片行。

## 执行验证记录

- 对比度门禁：`./gradlew :app:testDebugUnitTest --tests com.zerovault.app.ui.ContrastTokenTest -PzerovaultRustAbis=x86_64` → **BUILD SUCCESSFUL**（80 组 WCAG AA 全部通过；重算最低对比度 `5.67:1`，出现在深色 `textMuted/surfaceNested`，已回填 `design-tokens.json#contrastVerified.minRatio` 与 `DESIGN.md`）。
- Android 门禁：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a` → **BUILD SUCCESSFUL**；JVM **55/55**；lint **0 errors / 28 warnings**（大字密码居中修正后复跑）。
- 包体：release unsigned APK **4,986,771 B**；并排对照包（正式签名 `com.zerovault.app.compare`，`versionCode=12`）**5,000,351 B**（此前版本 4,983,751 B，增加约 16.6 KB，R8 已裁剪未使用图标）；最终 SHA-256 `2540dcaa8aa2f05fb89313b34d8b7d1768d29f433e417dc06b80c1a6df1b18a2`；已 `adb install -r` 覆盖安装到真机 `BRT-AN00`（`Success`，`lastUpdateTime=2026-12-21 21:21:14`），旧版 `com.zerovault.app` 0.7.0 保留。
- 模拟器视觉检查（`ZV_Review` 1080×2400，x86_64 debug 包，禁用 FLAG_SECURE 仅用于截图）：
  - 覆盖解锁页、首次引导空状态、新建密码库、主页空态、主页列表（卡片 + 单行筛选标签 + 悬浮 Dock）、条目详情（无孤立分隔线）、条目编辑（96dp 备注框）、生成器（分段控件 + 强度条）、设置页上下半屏、来源配置页（WebDAV 已选文件）、WebDAV 浏览器。
  - 实际创建本地库 `DemoVault` 并新建 `GitHub` 条目，验证表单输入、保存与详情跳转。
  - 视觉修正：输入框由透明底改为白底细描边以在浅色画布上可辨识；筛选标签移除勾选图标并改为单行滚动；分段控件轨道改为 `surfaceSunken`；滑块步进按钮改为 `actionSubtle` 圆形；移除详情卡末尾多余分隔线；多行输入框高度提升至 96dp。
  - 大字密码页复测：`LargeScreen` 改为 `Box(fillMaxWidth, Center)` 包裹可横向滚动的 `Text`，避免 `horizontalScroll` 以无限宽测量导致短密码左对齐；模拟器截图确认 `Sup3rSecret!` 在大字卡片中水平居中，长密码仍可横滚。
- 已知限制：真机仅完成对照包覆盖安装，未逐屏截图；深色模式通过令牌对比度门禁与组件颜色逻辑验证，尚未做模拟器深色截图巡检。
- 对照包路径：`C:/Users/root/.dev/ZeroVault-compare/ZeroVault-0.8.0-compare-arm64.apk`（最终包含大字密码居中修正）。
- 分层验证：`ZvCard` 浅色仅投影、深色仅描边，未同时叠加；列表卡片与画布采用 `#ffffff` vs `#f2f5fa` + 细描边。

## 后续验证建议

1. 真机深色/浅色各巡检一次：解锁、主页列表、详情、生成器、设置、来源配置。
2. 检查大字体 / 窄屏（360dp）下筛选标签与底部 Dock 的文本截断。
3. 若后续继续引入自定义图标或动效，保持 `ZvIcons` 单一图标入口与 `LocalReduceMotion` 降级约定。
