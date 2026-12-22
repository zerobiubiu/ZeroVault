# 变更日志

本文件遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 与语义化版本规范。0.8.0 起版本号以 `android/app/build.gradle` 的 `versionName` 为事实来源。

## [0.9.1] - 2026-12-22

### 设计语言 3.0「精密金库」重构

- **令牌体系 3.0 与纯黑 OLED 主题**：冷建筑石板中性色与深海青蓝主色（浅色 `#0f5e73` / 深色与纯黑 `#49b5cf`），四维高区分语义色（翡翠绿 / 琥珀金 / 建筑红 / 钢靛蓝）；新增「纯黑 (OLED)」第三套主题（保持 `settings.json` `schemaVersion = 1` 兼容）；补齐 `500` 中等字重、字距令牌、`tnum` 表格数字、收紧圆角至 `12/16/24dp` 并桥接 Material 3 主题；对比度门禁扩展至 **126 组**（最低 `5.10:1`）。
- **去白卡投影与组件分级**：内联容器统一 `1dp borderSubtle` 细描边，柔和投影仅保留给悬浮 Dock / FAB / Toast / BottomSheet；分离 `ZvRow`（导航/操作）与 `ZvKvRow`（键值 + 独立 48dp 图标动作）；新增 `ZvTone` 语义徽标、`ZvTotpRing` 环形倒计时、`ZvTotpPill` 列表实时 2FA 胶囊与 `ZvCountdownBar`；`PasswordGlyphs` 升级为单 `Text` + `AnnotatedString`（大字页支持 4 位分组）；`EntryAvatar` 恢复 KeePass 语义分类图标并统一星标语义。
- **跨端视觉同源**：`android/tokens.gradle` 导出 `ZvColorInts` / `ZvScannerColors`；`AutofillAuthActivity` 与 `QrScannerActivity` 全量移除硬编码色值（自动填充认证页支持浅/深/纯黑三态并保持 `FLAG_SECURE` 与零 Compose 隔离）；同步更新 `autofill_suggestion_item.xml` 与 `ic_zerovault_shield.xml`。
- **宽屏适配与界面精修**：`>= 768dp` 宽屏切换左侧 `80dp` `ZvNavRail` + `0.42/0.58` Master-Detail 双栏；手机端悬浮 Dock 改用实底 `tabBarBg` 消除文字透视残影，配合 `48–64dp` 三段式底部渐隐与动态 Toast 避让；`ZvSheet` 改为全屏 edge-to-edge 遮罩且仅拖柄区域下拉关闭；设置页 9 张碎卡重组为 5 个内聚分组（语言与主题改用 `ZvSegmented`，生物识别改状态徽标，备份展示体积与日期）；解锁页新增同心刻度环标志与键盘 Done 提交；`CryptoScreen` 高亮当前预设，`DiagnosticsScreen` 增加分段耗时条。

### 首页列表、系统栏与修复

- **新建按钮与单行工具栏**：首页「新建」悬浮按钮采用右下角缩放/淡出动画；分类筛选、分组、排序、清空回收站与刷新压缩单行自适应不横滚；筛选面板补齐「分类 / 分组 / 标签」三段筛选；分类空态按语义显示对应图标与文案；列表采用单层整组细描边容器 + `70dp` 内缩分隔线与实时每秒刷新 2FA 环。
- **体验断层全量修复**：详情页顶栏去重复标题、补齐右上角收藏星标开关、明文密码/受保护字段/历史密码全量启用分色与 `20s` 倒计时进度条、新增整卡可点复制的实时 2FA 大字卡（≤5s 切危险色）；`EditorModel` 正确消费 `prefill`（路由持久化仍剥离明文）、补齐未保存返回确认与行内强密码生成；全部高危操作（清空回收站、永久删除、删除分组、清空/删除历史、强制覆盖远端、清除浏览器信任记录）接入 `Confirm` 二次确认。
- **修复滑动收起时 Dock 与新建 FAB 动画冲突**：稳定 `bottomChromeHeight` 为仅随布局模式变化（不再随 `dockVisible` 瞬时在 `80dp`/`0dp` 间跳变），消除 `HideableFab` 瞬移撞上 Dock 及列表底部留白抖动，并收紧退出缓动。
- **系统栏与文档**：关闭系统导航栏/状态栏强制对比遮罩与分隔线；新增 `PRODUCT.md`，重写 `DESIGN.md` 为设计系统 3.0 手册，更新 `docs/design/README.md` 与变更记录 `0029` / `0030`。

## [0.9.0] - 2026-12-21

### 界面与动态交互

- **设计系统 2.2 / 2.3**：圆角升级为控件 `14dp` / 卡片 `20dp` / 弹层 `28dp`；浅色画布改为冷雾蓝灰、卡片柔和投影（深色细描边）；主按钮与底栏改为胶囊形；统一 Material Rounded 图标体系与分组卡片布局。
- **动态悬浮 Dock**：底部导航改为悬浮在内容之上的透明覆盖层，仅胶囊本体保留表面；支持按住横向拖动切换页面并带弹簧滑动指示器；浏览内容时 Dock 向下收起隐藏，反向滚动立即恢复，动画可被手势打断。
- **动态首页**：搜索框默认隐藏，入口为标题栏锁定按钮左侧的搜索图标；点击或列表顶部下拉展开并聚焦搜索，返回键收起；内容滚动时首页标题自动收起，搜索激活期间保持展开；主 FAB 随 Dock 显隐同步移动。
- **生成器重构**：模式切换（密码/词组/PIN）支持按住拖动并固定在内容上方占位，内容在其下方独立滚动；长度/词数滑块修复为真正可拖拽（按下即更新、全程连续拖拽、步进对齐、全量程稳定）；结果预览改为单行横向滚动以消除拖动时布局跳动；新增重新生成按钮、快捷预设、强度条与触觉步进。
- **平顺过渡与触觉**：根流程、主 Tab、路由栈与底部弹层加入方向一致的平顺过渡；新增统一触觉反馈层，覆盖按钮、图标、列表行、开关、筛选标签、滑块、密码显示/隐藏、Dock 与分段拖动等离散动作，并遵循系统 Reduce Motion 降级。
- **锁定安全边界**：锁定/解锁时立即销毁旧密码库或旧解锁页面，不保留敏感页面的退出动画。

### 修复

- **WebDAV 连接与文件选择**：WebDAV 来源改为输入服务器地址与账号密码后通过内嵌文件浏览器选择 `.kdbx` 与远程密钥文件；修复同源 WebDAV 密钥文件误用空密码导致 401 的问题；修复错误映射顺序导致认证/重定向/TLS/网络错误被统一显示为「文件读写失败」的问题。
- **条目详情与设置页**：详情页按凭据/信息/历史分组卡片展示并移除多余分隔线；设置页改为带图标行的分组卡片；修复全屏大字密码页短密码未居中的问题。
- **其他交互修正**：密码库空列表也可通过顶部下拉唤起搜索；路由页面滚动不再误触发 Dock 状态与触觉；全控件 48dp 触控底线复核通过。

### 验证

- Android 门禁：`verifyVersion`、JVM 55 项单测、`lintDebug`（0 errors）与 `assembleRelease`（arm64-v8a）全部通过。
- 对比度门禁 80 组 WCAG AA 全部通过（最低 `5.67:1`）；模拟器完成 Dock 拖动/滚动隐藏、动态搜索、折叠标题、生成器固定分段拖动与全量程滑块回归测试。

## [0.8.0] - 2026-12-19

### 全新正式签名版本

- **全新正式签名 App**：0.8.0 使用正式发布证书签名，不再使用旧版调试证书。旧版 v0.7.0 及更早版本无法直接覆盖安装；请先导出 `.kdbx` 密码库，卸载旧版后安装本版并重新导入。
- 自 0.8.0 起，后续版本沿用同一正式证书，可直接覆盖升级并保留应用数据。

### 变更

- 主界面全面迁移至 Android Jetpack Compose（13 屏），解锁后的 KDBX 解析、密码学与业务状态由 Rust `vault-core` 通过 UniFFI 提供，不再依赖 React Native / Hermes / JS 密码学实现。
- 系统能力改为原生 Kotlin：AutofillService（含 Inline Suggestions、锁态原生认证、Rust PSL 与浏览器签名指纹校验）、Android Keystore / BiometricPrompt、SAF 分块流、WebDAV 强 ETag 同步与冲突合并、离线 QR 扫码、敏感剪贴板与熄屏/超时自动锁库。
- 移除 React Native、JS/TS 引擎、`argon2_jni.c`、BouncyCastle 依赖与旧 `debug.keystore`；arm64-v8a Release 包约 4.95 MB，仅保留 5 个原生库。
- 保留 `com.zerovault.app` 与应用数据格式兼容；设置页写前备份文案改为每个外部文件保留一份。

## [0.7.0] - 2026-12-16

### 新增与全面升级（全量落地设计方案 0002：Phase 1 / Phase 2 / Phase 3）

- **Phase 1 — 设计系统 2.1 与全端 UI/UX 深度精修**：
  - **设计令牌 2.1**：修正暗色模式表面层级阶梯（`surfaceSunken < background < surface < surfaceRaised < surfaceNested`）并拉开暗色文本灰阶（`50/300/400`），新增 `surfaceNested`、`dangerPressed`、`dangerRipple`、`switchThumb` 等语义令牌；`bun run tokens` 对比度门禁升级至 80 组深浅色配对（最低 `5.37:1`，全量 ≥ `4.5:1`）。
  - **6 色确定性头像与导航/原语重构**：默认 `iconId: 0/1` 改为回退 6 色确定性首字母头像；路由压栈改为宿主叠层保留底层主列表与搜索/滚动状态，并支持遵循 Reduce Motion 的轻盈过渡；`BottomSheet` 支持手柄下拉拖动关闭与键盘自适应避让；新增统一宿主安全 `ConfirmSheet`，彻底消除全仓 `Alert.alert`；重构 `SliderRow`（防断触手势锁）、`TotpCard`（共享 250ms 时钟与周期边界 HMAC 计算）与共享 `PasswordGeneratorPanel`（偏好持久化）。
  - **全量页面与原生 UI 精修**：精修全部 13 个 React Native 业务界面（解决列表筛选溢出、本地库状态文案、详情页密码区独占宽行与备注复制、无障碍与大字缩放等）；升级 Android `QrScannerActivity`（`dp` 单位规范、Edge-to-Edge、点击对焦、双指缩放、`RippleDrawable` 与无权限快捷跳转设置）及 `autofill_suggestion_item.xml` / 盾锁图标。
- **Phase 2 — 自动填充闭环、同步防丢失与底层能力全面释放**：
  - **Android 自动填充闭环**：`AndroidManifest.xml` 补齐 26 款海内外浏览器 `<queries>` 与 `MAIN/LAUNCHER` 查询；支持多 URL（`KP2A_URL*` / `URL_*` / `AndroidApp`）、`{REF:...}` 字段引用解析、全格式 TOTP 导出与原生 Steam Guard 5 位码计算、OTP 验证码输入框自动识别与填充、搜索挑选直接回填（可选顺便绑定网址/包名）、锁库状态 `SaveInfo` 与 5 分钟超时防丢失保留、以及自动填充待保存智能匹配已有条目更新或新建。
  - **KDBX 墓碑同步与安全写回**：KDBX 引擎新增 `<DeletedObjects>` 墓碑记录与双向合并消费；冲突解决页升级为基于共同基准索引与墓碑的真三向 Diff，修复冲突解决后远端哈希刷新与删除撤销按原分组精确恢复；新增本地 SAF 写前 SHA-256 外部变更检测；支持用户级 CA 证书信任（自签名私有 WebDAV/NAS）；修复 `exportVaultBackup` 使用深拷贝避免并发脏写。
  - **底层能力 UI 释放**：支持编辑已配置密码库来源（地址/账号/密钥文件）、管理并恢复/另存本地 SAF 写前自动备份、编辑当前密码库名称与描述、创建多级子分组与分组备注、主密码与密钥文件绑定/更换/新建 `.keyx`/移除（高危操作前强制验证当前主密码）、加密设置支持 Twofish 与 KDBX 3.1 → 4.1 一键无损升级、支持手动合并外部 `.kdbx`。
- **Phase 3 — 迁移导入、高效管理、进阶安全与国际化**：
  - **纯 TS 离线数据导入**：自主实现 Bitwarden JSON、Chrome / Edge CSV、通用 RFC 4180 CSV 与 KeePass 2.x XML（防 XXE）解析器，提供识别预览与一键批量导入。
  - **系统关联与高效管理**：支持系统文件管理器 `.kdbx` 文件 `ACTION_VIEW` 关联打开；支持条目收藏、克隆、标签筛选、批量多选移动/删除、回收站长按恢复/永久删除、按需备注与非加密自定义字段检索、条目图标选择器、以及已安装 Android 应用选择器（自动生成 `androidapp://`）。
  - **进阶安全与国际化**：新增熄屏/锁屏立即锁定（`ACTION_SCREEN_OFF`）、只读防误改模式、自定义受信任浏览器包名管理、纯内存安全附件预览（图片/文本位于宿主 `BottomSheet`，零明文落盘且受 `FLAG_SECURE` 保护）、历史版本自定义字段展示及单条删除/清空历史，以及轻量级中英文（`zh-CN` / `en`）界面语言切换。

## [0.4.1] - 2026-12-16

### 修复

- **修复冷启动后已有 WebDAV / 本地密码库连接消失、被迫重新配置并出现重复连接的问题**：`NativeStorageBridge.configureAutofillPrefs` 原先声明为对象参数，而 Kotlin `@ReactMethod` 实际接收两个原始参数，导致冷启动初始化在设置密码库列表前同步抛错，首屏回退到首次引导页；实际 `profiles.json` 从未被删除，重新配置后旧连接连同新连接一起出现在设置中。现统一为 `(clipboardClearMs, copyTotpEnabled)` 独立参数签名，并将 `setProfiles(list)` / 默认库选择移至原生偏好同步之前，确保任何偏好同步异常都不再影响已有连接展示。

## [0.4.0] - 2026-12-16

### 新增与体验重构

- **整体 UI/UX 现代化升级（执行设计文档 0001，覆盖四个阶段）**：
  - **设计系统 2.0**：设计令牌新增 `borderSubtle`、`surfacePressed`、`ripple`、`scrim`、`focusRingBg`、`syntaxLetter` / `syntaxDigit` / `syntaxSymbol` 密码分色与 6 组深浅色确定性头像色板；`bun run tokens` 对比度门禁由 42 组扩展到 70 组（全部 ≥ 4.5:1，最低 6.11:1）；主题上下文完整透出 `elevation / opacity / lineHeight / zIndex / avatarPalette`；间距补充 `20px`、字号补充 `32px` 大字模式专用号。
  - **矢量图标与设计原语**：引入 `react-native-svg` 轻量依赖与 49 枚内置语义矢量图标（`Icon`），新增 `PasswordText`（等宽分色）、`EntryAvatar`（KeePass iconId 映射 + 确定性柔和色板 + 过期角标）、`SearchBar`、`FilterChip`、`BottomSheet`（宿主内嵌，严格受 `FLAG_SECURE` 保护）、`SliderRow`（滑块 + 步进双控）、`Snackbar`（撤销 + 倒计时进度条）；升级 `Button` / `SurfaceCard` / `FormField` / `SwitchRow` / `SegmentTabs` / `TotpCard` / `StrengthMeter` / `BrandLogo`，全仓交互热区补齐 48×48dp。
  - **统一路由栈与返回契约**：`App.tsx` 重构为显式 `routeStack` + 统一 `BackHandler` + 屏幕级 `useBackGuard`；「分组管理」「修改主密码」「加密与安全强度」「加密与解锁性能诊断」「全屏大字密码」「WebDAV 目录浏览器」全部纳入内嵌安全路由，移除原生 `Modal`；条目编辑页实现未保存脏状态离开防呆抽屉。
  - **高频取密流重构**：解锁页首次三卡片分流 + 沉浸式单库解锁 + 多库快切 BottomSheet + 仅密钥模式无歧义提示；密码库列表新增 SearchBar、树形分组 BottomSheet、显式排序筛选、**2FA 实时验证码视图**、长按快捷动作抽屉、WebDAV 下拉刷新与空搜索「新建名为『query』的条目」闭环；详情页统一整行轻点复制、20 秒明文倒计时可视化、**全屏大字分色模式**、TOTP 平滑进度环与最后 5 秒下一码预览、历史密码默认掩码与变化字段圆点、移入回收站 Undo Snackbar。
  - **表单减负与配置重构**：编辑页支持 5 类 KDBX 兼容模板、内嵌密码生成器 BottomSheet（确认填入才替换）、2FA 渐进式披露、常用标签联想、快捷到期日、加密自定义字段显示切换与新建态附件内存暂存；生成器页分色预览 + 人话破解时间口径 + 滑块步进双控 + 场景预设 + 最后字符集锁定约束 + 「用此密码新建条目」闭环 + 非敏感偏好持久化；设置页重组为五组并全量人话化，拆分修改主密码 / 加密预设档位 / 性能诊断三个二级页；冲突页新增内存只读条目级差异摘要与折叠高危覆盖确认；来源配置新增 WebDAV 测试连接、常见服务帮助抽屉、内嵌目录浏览器面包屑与上一级导航、新建库易记词组与不可找回提示。
  - **原生体验融合**：新增 Android 原生触觉反馈桥接（CONFIRM / REJECT，遵循用户开关与 Reduce Motion 降级）；自动填充下拉项与输入法候选条挂载 ZeroVault 盾锁图标，支持填充同时自动复制 2FA 验证码至敏感剪贴板（原生 TOTP 计算 + 自动清除）及无匹配时「在 ZeroVault 中搜索凭据…」入口；离线 2FA 扫码页对齐静谧金库蓝令牌、48dp 胶囊按钮与成功绿色高亮 + 触觉确认 + 120ms 定格；≥768dp 宽屏支持密码库 Master-Detail 双栏布局。

### 修复

- 浅色模式卡片边界发飘：`SurfaceCard` 增加 1px 极细描边与轻阴影；输入框补齐焦点环（Focus Ring）与框内右侧操作位；底部导航升级为 Material 3 NavigationBar（图标 + 活跃胶囊 + 标签）。
- 修复 Android Fabric 下 `Pressable` 同时使用 `android_ripple={{ borderless: true }}` 与 `backgroundColor` 导致背景丢失的问题（悬浮「新建」按钮仅剩模糊阴影、选中筛选胶囊不可见），改为有边界波纹后恢复正常。

## [0.3.1] - 未发布（开发中）

### 优化

- **KDBX 解锁全链路极速优化（生物识别 0ms KDF 硬件缓存 + ARMv8 NEON Argon2 + 原生 KDBX 4.x 解密管线）**：
  - **生物识别硬件 0ms KDF 缓存**：将绑定 KDF 盐与参数指纹的派生键随现有主凭据一并封入 Android StrongBox/TEE `BiometricPrompt` 硬件密文包，只读指纹解锁跳过重复 Argon2 运算直降 50~100 倍；当 `.kdbx` 被任何设备重新保存生成新盐时自动透明回退完整 KDF；设置页提供一键「刷新极速解锁缓存」与毫秒级分段耗时诊断；
  - **ARMv8 NEON Argon2 与持久化线程池**：为 `arm64-v8a` 实现 128-bit NEON SIMD `fill_block`、内存屏障高效清零与跨 slice 持久化 `pthread` 线程池；
  - **KDBX 4.x 原生热路径与单遍零明文摘要扫描**：新增原生零拷贝直读私有缓存（`readPrivateKdbxHeaderAndHash` / `decryptKdbx4FromPrivateFile`）与硬件 SHA-256，解锁与后台同步全程消除整库 Base64 跨桥往返与纯 JS SHA-256；单次原生调用完成 HMAC-SHA256 块流校验、对称解密、`libz` Gzip 解压与 ART 原生严格 UTF-8 解码；`buildSummary` 与 Autofill 同步升级为单遍 $O(N)$ 扫描并将 Autofill 推迟至首帧渲染后异步执行。
- **2FA / TOTP 全面增强（离线扫码、相册识图与多编码解析）**：
  - 新增纯离线 Android 原生二维码扫描页（CameraX + ZXing Core，零 GMS 依赖、默认开启 `FLAG_SECURE`、支持深色反色二维码与手电筒）以及无需存储权限的「相册识图」二维码导入；
  - 完整支持标准 `otpauth://totp|steam/...`、Google Authenticator 多账号迁移码 `otpauth-migration://offline?data=...`、Base32（含短码/32位/空格/连字符）、32/40/64 位十六进制（Hex）、Base64/Base64URL 与 UTF-8 密钥解析；
  - 编辑页升级为独立「双因素认证 (2FA)」卡片，支持手动切换编码与算法/位数/周期/Steam 参数、Google 迁移多账号挑选与当场实时验证码预览，保存时统一规范化为标准跨端 `otpauth://` URI。
- **WebDAV 密码库秒开与实时同步架构**：
  - **解锁页提前预拉取**：打开解锁页时在用户输入密码/按指纹的空档提前在后台静默检查远端更新；
  - **本地缓存秒开 + 解锁后后台热刷新**：本地已有离线加密 `.kdbx` 副本时直接解密进列表（零网络等待），后台同步在顶部以「同步中…」轻状态进行，发现远端新版自动热刷新并提示、发现离线修改自动补推、发现双端变更立即进入冲突合并；
  - **远程 `.key` 密钥文件优先读本地 Keystore 缓存**：毫秒级读取，仅当缺失或解密失败时回源刷新；
  - **轻量 `HEAD` ETag 预检与回前台静默刷新**：命中相同 ETag 直接跳过整库下载（兼容忽略 `If-None-Match` 的 WebDAV 服务端），切回前台超 30 秒自动静默检查更新。

### 修复

- 修复 Android 生物识别硬件加解密在真机上触发 `javax.crypto.IllegalBlockSizeException` 与旧版封包触发 `Keystore code: -30 (VERIFICATION_FAILED)` 的双重缺陷：
  1. 将 `cipher.updateAAD(...)` 从 `BiometricPrompt.authenticate(...)` 之前移至 `onAuthenticationSucceeded` 硬件授权完成后执行，避免未授权的 Keymaster `CryptoObject` 句柄失效；
  2. 修正生物识别密钥 AAD 版本判定条件（由误命中 `zv_bio_vault_*` 中 `_v` 的 `contains("_v")` 改为严格正则 `^zv_bio_.+_v\d{10,}$` 抽离为 `BiometricAliasPolicy` 并补充 JVM 单元测试），彻底恢复 `0.1.3` 旧版无 AAD 生物识别封包的无损解封兼容；
  3. 为设备级 Keystore 密钥增加锁屏检测与 TEE 自动回退，并将 `AEADBadTagException` / `VERIFICATION_FAILED` 等 Keystore 底层异常统一映射为简洁中文指引。

## [0.3.0] - 未发布（开发中）

### 新增与性能升级

- **原生 NDK C/JNI 多线程 `libargon2`**：内置零依赖 RFC 9106（BLAKE2b + Argon2d / Argon2id v1.0 & v1.3）C 实现与 `pthread` 多线程并行，内存块全部分配于原生堆（支持高达 512 MiB 且彻底规避 JVM Heap OOM），计算后立即执行防优化清零；JVM 测试或非原生环境无缝回退 BouncyCastle。
- **Android 11+ Inline Autofill 与无缝认证回填**：`ZeroVaultAutofillService` 接入 `androidx.autofill` `InlineSuggestionUi`，在 Gboard/系统输入法候选条直接渲染解锁提示与匹配凭据；`AutofillAuthActivity` 补齐 `EXTRA_AUTHENTICATION_RESULT` 回填闭环，解锁后自动回填原表单。
- **R8 混淆压缩与工程化门禁**：Release 构建正式启用 `minifyEnabled true` 与 `shrinkResources true` 并配置完整 `proguard-rules.pro`；支持 `-PzerovaultSplitAbi=true` 按 ABI 拆包；扩充 Android JVM 单元测试（Argon2 交叉向量、ChaCha20/Twofish 往返、Autofill 防钓鱼与 TTL）并纳入 `.github/workflows/ci.yml` 自动校验。

## [0.2.0] - 未发布（开发中）

### 新增

- **WebDAV 条目级智能三向合并**：在 KDBX 引擎中实现 `mergeWith()`，按 UUID 与 `LastModificationTime` 自动对齐双端分组、条目、受保护字段与附件，较旧或冲突版本无损归档入 `History`；冲突解决页首选「智能合并双方变更（推荐）」。
- **KDBX 功能完整闭环**：
  - 支持在设置页在线修改主密码、调整加密算法（AES-256-CBC / ChaCha20）与 KDF 参数（Argon2id / Argon2d / AES-KDF 内存、迭代、并行度与轮数）及一键导出加密 `.kdbx` 备份。
  - 新增完整分组管理面板（新建 / 重命名 / 删除）、列表排序（最近修改 / 标题 A-Z / 创建时间）与回收站一键清空。
  - 新增条目附件完整闭环（编辑页通过 SAF 添加/删除附件并自动回收孤立实体；详情页支持导出附件）与历史快照展开查看/复制/一键无损恢复。
  - 扩展 TOTP 支持 Steam Guard 5 位字母数字验证码（`encoder=steam`）与 `TimeOtp-Secret-Base64`/`UTF8`，并实现 KeePass 标准字段引用 `{REF:<Wanted>@<SearchIn>:<Text>}` 自动解析。
- **高熵密码生成器与精准强度评估**：升级词表至 1,296 词 EFF 风格高熵词表（$6^4$ 空间，每词 10.34 bit 熵），词组模式独立计算真实信息熵，增强 l33t 变形弱口令/年份/重复片段检测，并新增纯内存会话级生成历史。

## [0.1.4] - 未发布（开发中）

### 安全加固与修复

- **Autofill 防钓鱼与后台自动锁库**：移除高危包名末段模糊标题匹配，新增内置 PSL（Public Suffix List）严格 eTLD+1 校验、共享托管域隔离、协议降级拦截（禁止向 `http://` 填 `https://` 凭据）、跨源 iframe 隔离与受信任主流浏览器包名+签名证书白名单；`AutofillSessionStore` 新增基于单调时钟的原生后台 TTL 定时清空并同步清除 `pendingSave`；过滤不可见输入框、响应 `cancellationSignal`、保留密码首尾空格并适配深浅色弹窗文字。
- **SAF 写盘保护与异步 I/O**：外部 SAF `.kdbx` 写入前自动保留私有目录恢复备份，优先 `openFileDescriptor` 截断并 `fd.sync()` 刷盘；全部 SAF/沙盒文件读写切入 `Dispatchers.IO` 协程、限制 64 MiB 安全上限、强制 `content://` 校验并采用唯一临时文件原子替换；修复 `pendingPromise` 异常泄漏致 `SAF_BUSY` 死锁。
- **硬件 Keystore、剪贴板与防截屏**：`BiometricKeystoreModule` 改为版本化别名防重绑取消损坏旧密钥，启用 GCM 12B IV 校验、AAD 上下文绑定、后台 IO 线程及设备密钥 `setUnlockedDeviceRequired(true)`；剪贴板改用 `OnPrimaryClipChangedListener` 代次机制彻底解决 Android 10+ 后台清除失效与明文闭包驻留，API 24+ 统一写入敏感标记；全局 `ActivityLifecycleCallbacks` 统一覆盖 `MainActivity` 与 `AutofillAuthActivity` 的 `FLAG_SECURE`；新增 `data_extraction_rules.xml` 与 `network_security_config.xml` 阻断 Android 12+ D2D 备份并修复 Release 局域网 HTTP 冲突。
- **KDBX、WebDAV 同步与状态稳定性**：将 `ProtectedStreamProcessor` 从 $O(N^2)$ 优化为 $O(N)$ 单次密钥流生成；补齐外层头/VariantDictionary 字段长度校验、永久删除/历史裁剪槽位清零、孤立附件实体回收、XML 注释密钥文件兼容与含 `&` 库名无损保留；修复 `persistVaultMutation` 异常锁死主会话、`resolveConflict` 误覆写缓存、WebDAV `PROPFIND` 跨源 `href` 拦截与 `PUT` 无 ETag 自动 `HEAD` 补采；持久化安全偏好与深浅色主题，修复 TOTP 兼容编辑、自定义字段重命名与分组递归筛选，并将 App 版本展示纳入 `verify:version` 单一事实来源门禁。

## [0.1.3] - 未发布（开发中）

### 移除

- 移除安全体检（Watchtower）引擎模块、底部导航入口及相关界面与测试，底部主导航精简为「密码库 / 生成器 / 设置」。

## [0.1.2] - 未发布（开发中）

### 变更与优化

- 新增 ZeroVault 原创几何盾锁 App Logo（Android Adaptive 矢量图标、5 套密度 PNG 图标及 App 内 `BrandLogo` 组件）。
- 完整适配异形屏、刘海屏、挖孔屏与底部手势栏：新增原生 `DisplayCutout` 窗口模式、`getSystemInsetsSync()` 同步安全区读取、状态栏/导航栏图标深浅色同步及统一 `ScreenHeader` 安全隔离层，确保全部页面与弹窗内容不越过系统顶部状态栏。
- 新增启动默认密码库（`isDefault`）配置：打开 App 或超时锁库回前台时自动唤起默认库生物识别弹窗（或无密码直解 / 自动聚焦密码框）。
- 按高信息密度极简规范完成全部 9 个界面的布局规整与文案精简。

## [0.1.1] - 未发布（开发中）

### 修复

- 彻底消除 React Native Hermes 缺少全局 `TextEncoder` / `TextDecoder` 导致的真机启动即崩问题（纯 TypeScript 严格 RFC 3629 UTF-8 编解码 + 入口自动 polyfill）。
- 消除 `totp.ts`、`webdav.ts`、`watchtower.ts` 对 React Native 残缺版 `URL.js` 的隐式依赖，改用严格 RFC 3986 解析。
- 新增 Android 原生 OkHttp WebDAV 模块（`WebDavNativeModule.kt`），原生支持 `GET`/`PUT`/`HEAD`/`PROPFIND`、禁用重定向与原始二进制字节传输。
- 新增根级 `AppErrorBoundary`，并通过 `assembleRelease` 构建内置完整 Hermes JS Bundle 的独立真机安装包（`app-release.apk`），解决 `app-debug.apk` 无内嵌 bundle 脱离 Metro 报 `Unable to load script` 的问题。

## [0.1.0] - 未发布（开发中）

### 新增

- 初始化 ZeroVault 项目架构、协作规范（`AGENTS.md`）与文档体系（`docs/`）。
- 规划并构建 React Native 0.88 Android 裸工程与 Kotlin 原生安全基座。
- 自主实现 KDBX 3.1 / 4.0 / 4.1 协议引擎（严格区分空密码与无密码组件、支持密钥文件与 TOTP）。
- 实现本地 SAF 与 WebDAV（含远程数据库与远程密钥文件）多库同步及冲突处理引擎。
- 实现 Android Keystore + BiometricPrompt 硬件级生物识别解锁、原生密码学加速、`FLAG_SECURE`、敏感剪贴板与系统自动填充服务（AutofillService）。
- 构建 Keyguard 风格商业界面、密码/词组生成器与 Watchtower 安全体检。
