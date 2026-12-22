# 0028 - 整体设计风格、对齐与一致性打磨

- **状态**：已实现（待发布）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/ui/` 下共享组件与各页面
- **前置文档**：`docs/changes/0027-list-toolbar-fab-and-system-bar.md`
- **生效版本**：`0.9.1`（`versionCode 14`）

## 背景

用户反馈整体设计风格、对齐与一致感需要提升。逐页走查（384dp 手机同宽、浅/深色、1.3 字体缩放）发现：

1. 浅色模式下设置卡片使用柔和投影，而首页列表与 WebDAV 浏览行仅用描边；同为卡片却出现两种层级语言。
2. 次级按钮全部使用浅蓝实底，设置页多个卡片内形成大面积蓝色块，主按钮的视觉权重被稀释。
3. 输入框在白色卡片内使用白色底 `surfaceRaised`，只能依赖细边框识别字段，与设计手册「填充式输入框」不一致。
4. 对齐网格不统一：工具栏左缘 12dp、列表与卡片 16dp；列表行内距 14dp、卡片内距 16dp；页面组间距 14dp、卡片间距 12/14/10dp 混用；无返回按钮的顶栏标题位于 20dp 而内容在 16dp。
5. 设置自动锁时间、生成器字符集、来源密钥类型等 `Chips` 横向滚动在 384dp 下被裁切半个胶囊；设置页首屏底部滚动内容在手势条上方 10dp 透明区出现残影。
6. 加密设置与解锁诊断使用「标题 + 下方副标题」展示键值，信息占用高度大且与其他列表右对齐的值不一致；空状态全部使用盾牌图标，缺少语义区分。

## 方案

### 令牌与共享组件（`Components.kt`、`Navigation.kt`）

- 新增 `Modifier.zvCardSurface(c, shape, elevation)`：浅色仅柔和投影、深色仅 1dp 细描边，绝不叠加；`ZvCard`、首页列表行（`ZvElevation.xs`）与 WebDAV 浏览行统一使用。
- `ZvButton`：主按钮保持 `action` 实底 + 浅色 `sm` 投影；次级按钮改为 `surface` 底 + `borderStrong` 描边 + `text` 前景的胶囊；次级危险按钮保持 `dangerSubtle`，禁用态统一 `surfacePressed` + `textMuted`；深色主按钮不再叠加投影。
- `ZvField`：可用态背景改为 `surfaceNested` 填充，禁用态 `surfacePressed`；保留 1dp/1.5dp 聚焦与错误边框。
- `Page`：内容间距 14dp → 16dp；底部渐隐由两段透明→画布色改为 **透明 → 92% 画布色 → 画布色** 三段式（32dp），底部完全不透明以遮住 Dock 下方内容残影。
- `PageTopBar`：无返回按钮时标题起始内距改为 4dp（12dp 容器 + 4dp = 16dp 网格），有返回按钮保持 8dp。
- `ZvSectionTitle`：上 8dp / 下 0，由 16dp 组间距形成「组间 24dp、组内 16dp」节奏。
- `ZvEmpty`：新增 `icon` 参数（默认盾牌），按语义传入回收站/收藏/2FA/计时/附件/分组/文件夹图标；图标 28dp、图文间距 12dp。

### 页面调整

- **首页列表**（`VaultScreens.kt`）：列表行内距 16/12dp；卡片改为 `zvCardSurface(xs)`；底部渐隐 44dp 三段式；工具栏左缘 16dp、右缘 12dp（圆形按钮视觉右边缘正好 16dp），胶囊高度 40dp 与圆形按钮一致；工具栏 `fullRow` 阈值 380dp；空态图标按筛选语义变化。
- **条目详情/编辑**（`VaultScreens.kt`、`VaultForms.kt`）：`URL` 标签本地化为「网址」；标签与分组选项使用 `ChipsWrap`；详情页徽标行仅在存在徽标时占位；操作行间距统一 12dp；移除编辑器/详情写死的 `Chips` 横滚。
- **生成器**：结果卡与页面组间距统一 16dp；按钮间距 12dp；预设与字符集胶囊改用 `ChipsWrap`；底部渐隐 56dp 三段式。
- **设置**（`VaultForms2.kt`）：语言、主题、自动锁时间选项全部改用 `ChipsWrap` 并以 12/10dp 水平内距适配 384dp（自动锁五项单行完整显示）；外观卡间距 16dp、自动锁卡 12dp。
- **加密设置 / 解锁诊断**：所有键值改为 `ZvCard(spacing = 0.dp)` + `ZvRow(title, null, trailing = value, showChevron = false)` + `ZvDivider`，值右对齐、无副标题、行高一致。
- **来源编辑 / WebDAV 浏览**（`SourceScreen.kt`）：浏览器行使用 `zvCardSurface(xs)` 且内距 16dp；KDBX 版本与密钥文件类型改用 `ChipsWrap`；浏览器空态使用文件夹图标；面包屑保留横滚（导航路径语义）。
- **排序/筛选面板**：排序字段与方向胶囊改用 `ChipsWrap`。
- **分组管理**：空态使用文件夹图标。

## 执行验证记录

- 模拟器（`ZV_Review`，1080×2400，`wm density 450` 即 384dp 手机同宽，x86_64 debug 包）逐屏截图检查：
  - 浅色：首页、条目详情、新建条目、生成器、设置（多页）、分组管理、修改主密码、加密设置、解锁诊断、编辑来源、解锁页。
  - 深色（`cmd uimode night yes`）：解锁页、首页、编辑页、设置页；卡片描边/输入填充/描边次级按钮对比正常。
  - 字体缩放 1.3（`settings put system font_scale 1.3`）：首页工具栏自动进入紧凑模式仍单行；设置选项自动换行；生成器按钮与滑块无裁切；随后恢复 1.0 与浅色模式。
  - 修复了设置自动锁选项裁切、首页/设置底部 Dock 下方内容残影、密钥文件与分组选项横向裁切；加密/诊断键值右对齐。
- 发布门禁与构建（2026-12-22，Windows Git Bash，Android SDK 36 / JBR / `cargo-ndk` arm64-v8a）：
  - 命令：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a --console=plain`（注入 `ZEROVAULT_RELEASE_*` 正式签名环境变量）。
  - 输出：`Version gate OK: 0.9.1 (14)`；`BUILD SUCCESSFUL in 42s`；JVM 单测 55 通过 / 0 失败 / 0 错误 / 0 跳过；Lint `0 errors, 30 warnings`。
  - 产物：`android/app/build/outputs/apk/release/app-release.apk`，5,064,591 字节；SHA-256 `64401ff17960986505116a5cc730e14755f917b442d68cb55bef4d50dd498f04`；`apksigner verify --print-certs` 通过，签名证书 SHA-256 `27550bdf7f8bf2e3909f8281aadba85623f951f015392b1d3f080a34913d3561`。
- 真机覆盖安装（2026-12-22，Honor BRT-AN00，无线调试）：`adb install -r` 返回 `Success`；升级前后均为 `versionName=0.9.1 / versionCode=14`；`firstInstallTime=2026-12-21 23:30:29` 保持不变，`lastUpdateTime` 更新为 `2026-12-22 19:51:53`，应用数据原位保留。
