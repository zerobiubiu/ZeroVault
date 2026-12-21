# 0021 - Compose UI 对齐、间距与视觉层级修复

- **状态**：已实现（待发布）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/ui/`（共享组件、导航页头、列表、详情、编辑、生成器、设置、冲突页）
- **前置文档**：`docs/changes/0020-stage3-compose-ui-and-stage4-cutover.md`
- **生效版本**：`0.8.0` 后续修复（未递增版本号）

## 背景

正式版 0.8.0 实机使用后反馈新版 Compose UI 存在较多设计与对齐问题。在 API 37 完整系统镜像模拟器上逐屏取证（浅色/深色，1080×2400 @420dpi）确认以下根因：

1. **全局双重水平缩进**：`ZvRow` / `ZvSwitch` 自带 16dp 水平内边距，而 `Page` 已有 16dp、`ZvCard` 又有 16dp，导致设置行、详情行、开关相对 16dp 对齐的标题与输入框缩进 32–48dp，视觉基准线混乱。
2. **列表页无水平安全边距**：搜索框、筛选 Chips、工具栏分别贴屏幕左右边缘；空态按钮通栏贴边；底部残留一个左下角 `+` 图标按钮；列表页存在“新建条目”按钮与孤立图标两个重复入口。
3. **头部重复**：设置页、生成器页在品牌栏下又渲染 `Page` 标题，出现“品牌栏 + 页面标题”两层固定头部，浪费首屏高度。
4. **垂直节奏过大**：`Page` 对每个直接子项应用 14dp 间距，设置/详情中单行 `ZvRow` 也被撑成 60dp+；`ZvDivider` 的 `height(1.dp).padding(vertical=4.dp)` 顺序导致分隔线实际不可见。
5. **控件与文案问题**：`ZvField` 标签与占位符重复；密码显示按钮使用黑色 Info/Clear 图标；`ZvButton` 的 `danger + secondary` 变成大块实心红；Chips 视觉高度 48dp 过于臃肿；TabBar 使用锁/刷新等语义错误的图标；全局 Toast 无自动消失、跨页残留并遮挡控件。
6. **页头不一致**：`ConflictScreen` 自绘头部与 `Page` 返回箭头水平位置不一致；滚动内容在固定标题下方缺少分隔线。

## 方案

- 统一 16dp 页面栅格：移除 `ZvRow` / `ZvSwitch` 内部水平 padding；列表搜索、Chips、工具栏、空态按钮全部使用 16dp 水平边距。
- 修复 `ZvDivider` 修饰符顺序；设置页“当前密码库”与详情信息行改为 0 间距 Column + 分隔线分组；`Page` 内容间距 14dp → 12dp；`Page` 标题下补 1dp 分隔线。
- 列表：搜索框改用无标签紧凑样式（`showLabel=false`）；新增右下角胶囊 `ZvFab`；移除左下角孤立 `+`；搜索无结果时显示“清除搜索”次级按钮；空态按钮保持 16dp 边距。
- 头部：品牌栏仅在密码库主页显示；设置/生成器使用 `Page` 标题并在右侧提供锁定操作。
- 控件：`ZvField` 默认不再重复占位符，密码字段右侧改为 48dp 触控“显示/隐藏”文本按钮并统一 48dp 高度；`ZvChip` 视觉高度收紧为 32dp、外层保留 48dp 触控热区；`ZvButton` 增加次级描边与柔和的 `danger + secondary` 样式；`ZvSwitch` 支持禁用态透明度；`ZvSliderRow` 步进改为 `−` / `+` 文本按钮。
- 图标与 TabBar：移除占位图标，使用 Material Core 语义图标（Home/Create/Settings/List/Lock 等）；TabBar 增加顶部指示线与分隔线，裁切按压波纹。
- Toast：2.4 秒自动消失、跨 Tab/路由清理、全宽 Snackbar 样式；即时生效的设置开关/主题/语言不再弹“已保存”，仅显式操作保留结果提示。
- 编辑页：增加“基本信息 / 双因素认证 / 分组与到期 / 自定义字段 / 附件”分区标题与分隔线；详情页按信息行分组并收紧间距；`ConflictScreen` 改用统一 `Page`。
- 边缘缺陷：生成器 PIN 模式改用独立 `pinLength`（默认 6，范围 4..16）不再复用密码长度 20；大字密码放大字号时同步放大 `lineHeight` 防止长密码裁切；`ZvSheet` 面板本体消费点击避免点空白误关闭；`ZvField` 非密码字段恢复右侧 12dp 内边距；`ZvSliderRow` 拇指按可用宽度 offset 并垂直居中于轨道。
- 第二轮逐页复核补充：
  - 生成器：短语按连字符/空格/下划线换行不再截断单词；强度标签随语言本地化；PIN 与密码长度状态分离；`−`/`+` 步进按钮替换语义不清的箭头。
  - 解锁与弹层：打开密码库切换弹层时清焦点并隐藏软键盘；切换列表去掉多余行尾箭头；`ZvSheet` 面板消费点击避免穿透关闭。
  - 修改主密码：生成的新主密码不再直接静默应用，而是回填输入框并在卡片明文预览/复制；留空新密码时保持当前密码而不是误改为无密码；校验文案本地化。
  - 英文与文案：加密设置枚举改为 `KDBX 4.1 / AES-256-CBC / Argon2id` 等可读名称；诊断页 KDF 摘要与是否值本地化；同步状态映射为 Clean/Pending upload/Conflict；Settings/SyncModel 结果提示随语言切换。
  - 布局与响应式：Chips 视觉高度 32dp（触控 48dp），中文/英文筛选行适配；列表在竖屏使用 FlowRow 自动换行、在宽屏使用单行横向滚动以节省高度；`Page` 内容与标题统一最大宽度 720dp 居中，横屏设置/诊断页不再拉伸；列表标题/副标题/头像与 FAB 对齐；生成器大字密码页居中展示。
  - 其他：新建密码库页补充“KDBX 版本”标签；空搜索结果改为“清除搜索”；详情/设置/编辑分组分隔线与 16dp 基准一致；英文与 1.3 字号实机截图复核。
  - 宽屏修正：`Page` 的宽度上限改为 `widthIn(max = 720.dp).fillMaxWidth()`（原顺序导致上限失效），标题栏与内容区同步居中；横屏解锁页限制为 480dp 居中；分组管理根分组副标题去重。

## 实施文件

- `android/app/src/main/java/com/zerovault/app/ui/components/Components.kt`
- `android/app/src/main/java/com/zerovault/app/ui/components/Navigation.kt`
- `android/app/src/main/java/com/zerovault/app/ui/VaultScreens.kt`
- `android/app/src/main/java/com/zerovault/app/ui/VaultForms.kt`
- `android/app/src/main/java/com/zerovault/app/ui/VaultForms2.kt`
- `android/app/src/main/java/com/zerovault/app/ui/UnlockScreen.kt`
- `android/app/src/main/java/com/zerovault/app/ui/SourceScreen.kt`
- `docs/changes/0021-ui-alignment-and-layout-fixes.md`
- `docs/README.md`、`docs/changes/README.md`（索引同步）

## 执行验证记录

- 执行环境：Windows Git Bash；Rust 1.99.1；JDK 21；Android SDK 37 / build-tools 37.0.0；完整系统镜像模拟器 `ZV_Review`（API 37 / google_apis_playstore / x86_64 / 1080×2400 @420dpi）；真机 `BRT-AN00`（adb TLS 无线调试）。
- 视觉取证：临时 debug 包关闭 `secureScreenEnabled` 后实拍截图，覆盖解锁、空列表、有数据列表、搜索无结果、详情、编辑、生成器、设置（上/中/下）、分组、加密、诊断、修改主密码、同步与冲突、深浅色主题；修复后确认 16dp 左对齐基准一致、无孤立按钮、无残留 Toast、无重复页头。
- 第二轮逐页截图复核：完整系统镜像模拟器 `ZV_Review`（API 37，1080×2400 / 横屏 2400×1080）实拍 onboarding、建库来源三标签、密码库空态、英文/中文列表、生成器密码/词组/PIN、详情、编辑、大字密码、设置、分组、加密、诊断、修改主密码与生成预览、密码库切换弹层、1.3 字体缩放、横屏 Master-Detail 与横屏设置；确认无键盘残留、无控件截断、标题与内容对齐。修正 `widthIn`/`fillMaxWidth` 顺序后复拍横屏解锁页（480dp 居中）与横屏设置页（720dp 居中，标题与内容左基准一致）。
- 第二轮修复后复跑 Android 门禁：`verifyVersion / testDebugUnitTest / lintDebug / assembleRelease` → `BUILD SUCCESSFUL`；JVM 52/52、lint 0 errors / 28 warnings。
- 第二轮修复后复跑仪器化测试：`connectedDebugAndroidTest`（`ZV_Review`）→ 7/7 通过。
- Rust 门禁：`cargo fmt --all -- --check` 通过；`cargo clippy --workspace --all-targets -- -D warnings` 0 警告；`cargo test --workspace` 34/34 通过。
- Android 门禁：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a` → `BUILD SUCCESSFUL`；JVM 单测 **52/52**；`lintDebug` **0 errors / 28 warnings**；未签名 arm64 Release 构建成功。
- 仪器化测试：`connectedDebugAndroidTest -PzerovaultRustAbis=x86_64` → **7/7 通过**（`ZV_Review` 模拟器；第二轮修复后复跑通过）。
- 真机并排验证包：用正式签名密钥对当前工作树构建 `com.zerovault.app.compare`（标签 `ZeroVault 0.8`，正式证书 SHA-256 `27550bdf…13d3561`），`adb install -r` 成功；设备上保留旧版 `com.zerovault.app` 0.7.0，两包共存。产物位于 `C:/Users/root/.dev/ZeroVault-compare/ZeroVault-0.8.0-compare-arm64.apk`。
- 说明：本轮源码修改保留在工作区，未提交、未打新 tag；真实设备锁屏未解锁，仅完成安装与签名/包名核验。

## 后续验证建议

1. 在真机解锁后对更新后的 `ZeroVault 0.8` 逐屏复核浅/深色与大字体模式。
2. 若确认视觉通过，再递增版本号、提交并发布新的正式签名版本。
3. 可补充 Compose 截图回归测试（Paparazzi/Roborazzi）防止对齐与间距回退。
