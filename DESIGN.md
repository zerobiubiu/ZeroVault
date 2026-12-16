# ZeroVault 设计系统手册：静谧金库蓝

> 本文件遵循 Refactoring UI 规则体系（原始色阶 + 语义令牌双层结构）与深浅色独立对比度校验门禁。
> 唯一事实来源：[design-tokens.json](design-tokens.json) → 自动生成 [src/theme/tokens.ts](src/theme/tokens.ts)。
> 设计系统 2.1（0.5.0）：校准深色表面深度与三层文字灰阶、新增 `surfaceNested`/`dangerPressed`/`dangerRipple`/`switchThumb` 令牌与 80 组 WCAG AA 对比度门禁。

## 1. 产品视觉个性（三轴定位）

1. **严肃 ↔ 活泼（偏向沉稳现代）**：采用克制的圆角层级——输入/按钮 `10px`（`radius.md`），主内容卡片 `16px`（`radius.lg`），弹窗/抽屉 `20px`（`radius.xl`），筛选标签胶囊 `999px`（`radius.full`）。
2. **经典 ↔ 现代（现代中性 + 冷灰微蓝）**：遵循系统无衬线字体（Android Roboto / 鸿蒙 / 思源无衬线）与冷石墨中性色（色相锚定 216°）；敏感密码、TOTP 验证码、哈希摘要使用系统等宽字体并强制 `fontVariant: ['tabular-nums']`，普通文本禁用等宽装饰。
3. **紧凑 ↔ 宽松（平衡高可读与信息密度）**：列表项具备清晰主次结构，所有可交互控件实际响应热区不小于 `48×48dp`；**组间距必须大于组内距**（卡片内距 `16px` / 项内距 `8–12px` / 组间距 `16–24px`）。

## 2. 色彩与深浅双色体系

- **双层隔离**：所有组件只允许消费 `ThemeColors` 语义令牌，禁止在界面代码中写死十六进制颜色或直接引用色阶编号。
- **品牌色（金库青蓝 `#1d6f8a`）**：用于页面唯一主操作、当前选中标签与交互焦点。
- **三层文本约束**：严格限定为 `text`（主内容）、`textSecondary`（次级说明与账号副标题）、`textMuted`（元信息与弱提示），三层均通过 WCAG AA（≥ 4.5:1）自动校验。
- **深色表面深度**：禁用纯黑 `#000000`；深色模式按物理深度逐级抬升：`surfaceSunken (#0b0e14)` < `background (#0e1218)` < `surface (#161c24)` < `surfaceRaised (#1d232d)` < `surfaceNested (#252c37)`，保证输入框凹陷、卡片抬升、抽屉内嵌套卡片层层分明。
- **交互状态与表面语义令牌**：
  - `borderSubtle`：卡片与输入容器默认 `1px` 细描边（浅色 `neutral.200` / 深色 `neutral.800`）；
  - `surfacePressed`：按压态背景；`ripple` / `dangerRipple`：常规与危险态 Android 原生波纹色；
  - `dangerPressed`：危险主按钮按压色；`switchThumb`：开关滑块高对比前景；
  - `scrim`：抽屉遮罩层；`focusRing` / `focusRingBg`：输入焦点环与极淡高亮底；
  - 浅色模式卡片辅以 `elevation.xs` 轻阴影，深色模式靠明度抬升 + 低饱和描边表达层级。
- **密码字符语义分色**：详情明文、全屏大字模式与生成器预览按字符类型着色，消除 `0/O`、`1/l/I` 视觉歧义：
  - `syntaxLetter`：主文本色；`syntaxDigit`：冷蓝/青蓝；`syntaxSymbol`：暖琥珀。
  - 三类字符色在 `surface` 与 `surfaceSunken` 上均纳入 `bun run tokens` ≥ 4.5:1 校验。
- **条目确定性头像色板（`avatarPalette`）**：6 组低饱和柔和底色 + 高对比前景（青蓝、松绿、靛紫、琥珀、珊瑚、石墨），按条目标题/域名哈希确定性映射，深浅色独立配对并通过 ≥ 4.5:1 校验；默认 `iconId`（`0/1`）回退至确定性首字母头像，高辨识分类图标（`19/23/37/48/62`）映射语义矢量图标。
- **状态语义不独靠颜色**：同步状态、冲突、过期与安全提示必须同时使用文字、图标/角标与颜色三通道表达。

## 3. 排版、字重与间距阶梯

- **字号阶梯**：`12 / 14 / 16 / 18 / 20 / 24 / 30 / 32` px（`32px` 仅用于全屏大字密码与 2FA 大码），不发明阶梯外字号。
- **仅两种字重**：常规 `400`（正文与辅助文字）与半粗 `600`（标题、标签与按钮），绝不使用细体（< 400）。
- **间距阶梯**：`4 / 8 / 12 / 16 / 20 / 24 / 32 / 48 / 64` px（严格 4pt 阶梯）。
  - 标签到输入框 `8px`；表单字段组间距 `16px`；卡片内距 `16px`；卡片间垂直间距 `16px`；列表项水平 `16px`、垂直 `12px`。
- **操作金字塔**：每个界面或弹窗至多 1 个主操作按钮（`primary`），其余为次级描边（`secondary`）、弱操作（`ghost`）或危险动作（`danger`）。
- **触控底线**：所有可交互控件响应热区 ≥ `48×48dp`；紧凑胶囊视觉高度可保持 `36dp`，通过 `hitSlop` 补足热区；相邻可点控件间距 ≥ `8dp`。

## 4. 图标与动效规范

- **矢量图标**：统一 `Icon` 组件（`react-native-svg`，24×24 视口、`1.75px` 圆角描边），内置 49 枚语义 Path；默认 `accessibilityElementsHidden` 避免重复朗读；同一语义全 App 使用唯一图标。
- **动效与触觉**（遵循系统 Reduce Motion 时统一降级为淡入）：
  - 按钮/列表点击：Android 原生波纹 + 轻按压 `0.985` 缩放；
  - 复制/解锁/删除：轻确认触觉 `CONFIRM`；错误/失败：轻双震 `REJECT`；
  - BottomSheet `240ms` 减速曲线上滑 + 遮罩淡入，自动接管返回键；
  - TOTP 倒计时环与进度条 `100ms` 步进平滑更新；扫码识别成功四角闪成功绿 + 触觉 + `120ms` 定格。

## 5. 无障碍与文案约定

- **TalkBack**：掩码密码朗读为「密码，已隐藏」，绝不让屏幕阅读器朗读圆点；`SwitchRow` 整行 `accessibilityRole="switch"`；`SegmentTabs` 使用 `tablist` / `tab`；表单错误采用 `accessibilityLiveRegion="assertive"`，Snackbar 使用 `polite`。
- **人话微文案**：禁用 `FLAG_SECURE`、`KDF`、`StrongBox`、`SHA-256`、`ms` 分段拆分等工程术语作为主文案（专家能力收纳入二级页折叠详情）；主文案 + 必要副说明，简洁平实。
- **安全弹层**：禁止使用脱离宿主 Activity 的原生 `Modal` 承载任何敏感内容；所有抽屉与二级页均在宿主视图树内渲染，完整受 `FLAG_SECURE` 保护。

## 6. 缺失处理约定

- 如遇现有令牌未覆盖的视觉需求，先在 [tools/generate-and-verify-tokens.mts](tools/generate-and-verify-tokens.mts) 新增语义令牌并通过 `bun run tokens` 对比度门禁校验，严禁在组件内临时硬编码色值或随意增添中间色阶。
