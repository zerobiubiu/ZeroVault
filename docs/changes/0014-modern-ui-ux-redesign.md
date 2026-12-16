# 0014 - 0.4.0 现代化 UI/UX 整体重构与原生体验融合

- **状态**：已执行
- **影响范围**：`design-tokens.json`、`DESIGN.md`、`tools/generate-and-verify-tokens.mts`、`src/theme/`、`src/app/`、`src/security/`、`src/storage/`、`src/kdbx/vault.ts`、`src/native/types.ts`、`android/app/build.gradle`、`android/app/src/main/java/com/zerovault/app/`、`android/app/src/main/res/`、`package.json`、`bun.lock`、`CHANGELOG.md`、`docs/`
- **前置文档**：[0001-modern-ui-ux-optimization-plan.md](../design/0001-modern-ui-ux-optimization-plan.md)、[0013-zero-copy-native-kdbx-cache-and-autofill-on-unlock.md](0013-zero-copy-native-kdbx-cache-and-autofill-on-unlock.md)
- **替代文档**：无
- **生效版本**：`0.4.0`（`versionCode 9`）

## 背景

按设计文档 `docs/design/0001-modern-ui-ux-optimization-plan.md` 的阶段规划，在 100% 坚守零明文落盘、UI 摘要最小化、原生 `FLAG_SECURE` 保护、零 GMS / 零第三方 KDBX 库与不恢复 Watchtower 等安全红线的前提下，对 v0.3.1 的界面视觉层次、人机交互、48dp 触控热区、返回栈一致性、文案人话化与原生融合体验进行整体升级。

## 方案

1. **设计系统 2.0**：在令牌生成器新增 `borderSubtle`、`surfacePressed`、`ripple`、`scrim`、`focusRingBg`、`syntaxLetter/syntaxDigit/syntaxSymbol`、6 组 `avatarPalette`（深浅双色），间距补充 `20px`、字号补充 `32px`，对比度门禁从 42 组扩展到 70 组；主题上下文完整透出 `elevation / opacity / lineHeight / zIndex / avatarPalette`。
2. **矢量图标与基础原语**：引入 `react-native-svg@15.16.2` 与 49 枚内置语义图标的 `Icon`；新增 `PasswordText`、`EntryAvatar`、`SearchBar`、`FilterChip`、`BottomSheet`（宿主内嵌，不使用原生 Modal）、`SliderRow`、`Snackbar`、`SettingRow`、`GeneratorSheet`、`ProfileSwitcherSheet`，并升级 `Button / SurfaceCard / FormField / SwitchRow / SegmentTabs / TotpCard / StrengthMeter / BrandLogo`。
3. **统一路由栈与返回契约**：`App.tsx` 改为显式 `routeStack` + 统一 `BackHandler` + `useBackGuard`；「分组管理」「全屏大字密码」「修改主密码」「加密与安全强度」「加密与解锁性能诊断」「WebDAV 目录浏览器」全部纳入内嵌安全路由；条目编辑页实现未保存脏状态离开防呆抽屉。
4. **逐页交互重构**：解锁页首次三卡分流 + 沉浸式单库解锁 + 多库快切 BottomSheet；列表页 SearchBar、树形分组/排序抽屉、2FA 实时验证码视图、长按快捷动作、WebDAV 下拉刷新、空搜索新建闭环；详情页统一整行复制、20 秒明文倒计时可视化、全屏大字分色模式、TOTP 平滑进度与最后 5 秒下一码预览、历史密码默认掩码、移入回收站 5 秒 Undo Snackbar；编辑页 5 类模板、内嵌生成器抽屉、2FA 渐进式披露、标签联想、到期日预设、加密自定义字段显示切换、新建态附件暂存；生成器页滑块+步进、场景预设、最后字符集锁定、偏好持久化与「用此密码新建条目」；设置页五组人话化重构与三个独立二级页；冲突页内存只读条目级差异摘要与折叠高危确认；来源配置页测试连接、常见服务帮助与内嵌目录浏览器；≥768dp 宽屏 Master-Detail 双栏布局。
5. **原生体验融合**：Android 原生触觉桥接（`CONFIRM`/`REJECT`，遵循用户开关与 Reduce Motion 降级）；自动填充下拉项与 Inline 候选条挂载盾锁图标，新增原生 TOTP 计算（`AutofillTotp.kt`）与填充时自动复制 2FA 到敏感剪贴板（带自动清除），无匹配时提供「在 ZeroVault 中搜索凭据…」入口并自动聚焦列表搜索栏；`QrScannerActivity` 对齐静谧金库蓝令牌、48dp 胶囊按钮与成功绿色高亮 + 触觉 + 120ms 定格；主界面返回键行为统一。

## 实施清单

| 类别 | 文件 | 变更内容 |
| --- | --- | --- |
| 设计令牌 | `tools/generate-and-verify-tokens.mts`、`design-tokens.json`、`src/theme/tokens.ts`、`src/theme/theme-context.tsx`、`src/theme/index.ts`、`DESIGN.md` | 设计系统 2.0 令牌、70 组对比度校验、完整主题上下文暴露与手册同步 |
| 依赖 | `package.json`、`bun.lock` | 新增轻量 `react-native-svg@15.16.2` |
| 图标与原语 | `src/app/components/Icon.tsx`、`PasswordText.tsx`、`EntryAvatar.tsx`、`BottomSheet.tsx`、`Snackbar.tsx`、`SliderRow.tsx`、`SettingRow.tsx`、`GeneratorSheet.tsx`、`ProfileSwitcherSheet.tsx`、`Primitives.tsx`、`SafeLayout.tsx`、`TotpCard.tsx`、`StrengthMeter.tsx`、`BrandLogo.tsx` | 矢量图标表、分色密码、确定性头像、宿主内嵌抽屉、撤销/倒计时 Snackbar、滑块双控、48dp 触控与焦点环等 |
| 路由与全局状态 | `src/app/state/RouteStack.tsx`、`src/app/App.tsx`、`src/app/state/VaultCoordinator.tsx` | 统一路由栈/返回守卫、Material 3 NavigationBar、全局 Snackbar、触觉/偏好/生成器偏好持久化、冲突差异摘要、WebDAV 测试连接、Autofill 搜索请求承接 |
| 页面 | `src/app/screens/UnlockScreen.tsx`、`VaultListScreen.tsx`、`EntryDetailScreen.tsx`、`EntryEditorScreen.tsx`、`GeneratorScreen.tsx`、`SettingsScreen.tsx`、`ConflictResolveScreen.tsx`、`SourceSetupScreen.tsx`、`GroupManagerScreen.tsx`、`LargeTypeScreen.tsx`、`ChangePasswordScreen.tsx`、`CryptoSettingsScreen.tsx`、`DiagnosticsScreen.tsx` | 全界面按蓝图重构（布局、交互、人话文案、渐进式披露、可访问性） |
| 领域/存储 | `src/kdbx/vault.ts`、`src/security/session-guard.ts`、`src/security/generator.ts`、`src/storage/types.ts`、`src/storage/conflict-diff.ts`、`src/storage/index.ts`、`src/native/types.ts` | Autofill 单遍导出附带 TOTP URI、场景预设与字符集约束、冲突差异纯函数、新增安全/生成器偏好与原生桥类型 |
| 原生 Android | `SafStorageModule.kt`、`MainActivity.kt`、`AutofillSessionStore.kt`、`AutofillTotp.kt`、`AutofillAuthActivity.kt`、`ZeroVaultAutofillService.kt`、`QrScannerActivity.kt`、`autofill_suggestion_item.xml`、`ic_zerovault_shield.xml`、`android/app/build.gradle` | 触觉桥接、Autofill 偏好与 TOTP 自动复制/搜索入口/盾锁图标、扫码页令牌对齐与成功反馈、版本号 0.4.0 / versionCode 9 |
| 测试 | `tests/storage/conflict-diff.test.ts`、`tests/security/security.test.ts`、`android/app/src/test/java/com/zerovault/app/autofill/AutofillTotpTest.kt` | 冲突差异摘要、生成器约束/预设、RFC 6238 原生 TOTP 向量测试 |
| 文档与版本 | `CHANGELOG.md`、`src/app/version.ts`、`docs/design/0001-modern-ui-ux-optimization-plan.md`、`docs/design/README.md`、`docs/README.md`、`docs/changes/README.md`、`docs/changes/0014-modern-ui-ux-redesign.md`、`docs/assets/ui-overview.svg`、`.gitignore` | 版本递增、文档索引/状态同步、界面示意图刷新、忽略 Kotlin 构建目录 |

## 执行验证记录

- **执行环境**：Windows 11 x64、Bun 1.4.5、TypeScript 6.0.3、Vitest 5.1.1、Android SDK（`platforms;android-37.0` / `build-tools;37.0.0` / `ndk;27.1.12297006` / `cmake;3.22.1`）、Android Studio JBR（OpenJDK）
- **验证命令 1**：`bun run verify:all`
  - **实际输出**：`版本一致性门禁通过：0.4.0`；`设计令牌生成并校验通过：共 70 组深浅色文本配对，最低对比度 6.11:1 (>= 4.5:1)`；`tsc --noEmit` 无错误；`Test Files 8 passed (8) / Tests 38 passed (38)`
- **验证命令 2**：`ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk`、`JAVA_HOME=C:\Program Files\Android\Android Studio\jbr` 下执行 `cd android && ./gradlew :app:testDebugUnitTest :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --no-daemon --console=plain`
  - **实际输出**：`BUILD SUCCESSFUL in 1m 48s`（211 tasks，含 `AutofillTotpTest` 等 14 项 JVM 单测、`react-native-svg` 自动链接编译、Release Kotlin 编译、LintVital、R8 混淆压缩与 Release APK 打包）
- **验证命令 3**（最终 TS 改动后复验）：`bun run verify:all` 与 `cd android && ./gradlew :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --no-daemon --console=plain`
  - **实际输出**：`版本一致性门禁通过：0.4.0`、70 组对比度通过、`tsc --noEmit` 0 错误、Vitest 8 文件 38 用例通过；Android 增量打包 `BUILD SUCCESSFUL in 23s`
- **验证结论**：设计令牌门禁、TypeScript 静态检查、Vitest 单测、Android 原生 JVM 单测与启用 R8 的 Release APK 构建全部通过。
- **已知限制**：本机未执行真机/模拟器安装后的 TalkBack、异形屏、150%/200% 系统字号与真实 Autofill 下拉交互人工走查；WebDAV 测试连接与冲突差异摘要依赖真实远端服务与多端数据，未做联网端到端验证。

## 后续验证建议

1. 将 `android/app/build/outputs/apk/release/app-release.apk` 安装到 Android 真机，走查：解锁 → 2FA 实时视图 → 详情大字分色 → 编辑脏状态返回 → 设置二级页 → 冲突页；核对深浅双色与 200% 系统字号下无裁切。
2. 开启 TalkBack 核查掩码密码不朗读圆点、开关整行朗读与 Snackbar 播报。
3. 在受支持浏览器表单上验证 Autofill 盾锁图标、无匹配搜索入口与「填充后自动复制 2FA 验证码」的剪贴板自动清除行为。
4. 核对锁库后 Autofill 会话与内存中的 TOTP 种子被清空、弹层与二级页在截屏中均显示黑屏。
