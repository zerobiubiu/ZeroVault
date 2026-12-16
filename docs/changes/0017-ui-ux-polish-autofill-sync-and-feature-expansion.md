# 0017 — 0.7.0 UI/UX 深度精修、自动填充与同步闭环及全功能扩展

- **状态**：已执行
- **影响范围**：`design-tokens.json`、`DESIGN.md`、`tools/generate-and-verify-tokens.mts`、`src/theme/`、`src/kdbx/`、`src/storage/`、`src/security/`、`src/native/`、`src/i18n/`、`src/app/`、`android/`、`tests/`、`package.json`、`CHANGELOG.md`
- **前置文档**：[0002-ui-ux-polish-and-feature-roadmap.md](../design/0002-ui-ux-polish-and-feature-roadmap.md)、[0014-modern-ui-ux-redesign.md](0014-modern-ui-ux-redesign.md)、[0016-fix-cold-start-profiles-and-native-prefs-bridge.md](0016-fix-cold-start-profiles-and-native-prefs-bridge.md)
- **替代文档**：无
- **生效版本**：`0.7.0`（`versionCode: 11`）

---

## 1. 背景

基于 `v0.4.1` 全仓 UI/UX 与功能全面性审计（详见设计方案 [0002-ui-ux-polish-and-feature-roadmap.md](../design/0002-ui-ux-polish-and-feature-roadmap.md)），识别出三阶段演进目标：

1. **UI/UX 精修（Phase 1）**：修复暗色模式表面阶梯塌缩、激活 6 色确定性首字母头像、压栈保留主列表搜索与滚动状态、消除全部原生 `Alert.alert`、`BottomSheet` 手势下拉关闭与键盘避让、`SliderRow` 手势防断触、`TotpCard` 共享时钟降绘、共享密码生成面板与原生扫码/自动填充 UI 规范化。
2. **核心闭环与底层能力释放（Phase 2）**：补齐 Android 11+ 浏览器 `<queries>`、多 URL / `{REF:...}` / Steam 5 位 TOTP / OTP 填充 / 搜索直接回填 / 锁库保存与 5 分钟滞留；实现 KDBX `<DeletedObjects>` 墓碑合并、真三向冲突 Diff、本地 SAF 写前外部变更检测与用户 CA 信任；在 UI 层全面暴露 Profile 编辑、SAF 备份恢复/另存、库信息编辑、多级子分组与备注、密钥文件绑定/更换/新建/移除、Twofish + KDBX 3.1 → 4.1 一键无损升级与手动合并外部 `.kdbx`。
3. **迁移导入、高效管理、进阶安全与国际化（Phase 3）**：自主纯 TS 实现 Bitwarden JSON / Chrome & 通用 CSV / KeePass 2.x XML 导入；支持 `.kdbx` 系统 `ACTION_VIEW` 关联、收藏/克隆/标签筛选/批量移动删除/回收站长按恢复与永久删除/备注与非加密自定义字段检索、图标选择器与已安装 Android 应用选择器；补齐熄屏立即锁定、只读防误改模式、自定义受信任浏览器、纯内存安全附件预览（图片/文本受 `FLAG_SECURE` 保护，零明文落盘）、历史自定义字段与单条删除/清空、及轻量级中英文（`zh-CN` / `en`）切换。

---

## 2. 方案与关键设计

- **严格守住安全与架构红线**：
  - KDBX 引擎与外部数据导入解析器均在 `src/kdbx/` 内自主纯 TS 实现，不引入 `kdbxweb` 或 GMS；KeePass XML 导入复用防 XXE 的 `parseSafeXml`。
  - 零明文落盘：所有高危确认抽屉（`ConfirmSheet`）与附件内存预览（`BottomSheet`）均渲染于 React Native 宿主视图树内，全程受 `FLAG_SECURE` 保护；附件预览转码后立即清零临时字节缓冲区，关闭即释放状态。
  - UI 列表状态维持 `VaultEntrySummary` 最小化原则，备注/非加密自定义字段搜索在内存按需检查且绝不检索密码字段。
  - 维持密码库 / 生成器 / 设置三栏导航结构，不恢复 Watchtower。

---

## 3. 实施清单

### 设计系统与基础原语（Phase 1）
- `tools/generate-and-verify-tokens.mts`、`design-tokens.json`、`src/theme/tokens.ts`、`DESIGN.md`：升级设计系统至 2.1（80 组 WCAG AA 文本对比度校验，最低 `5.37:1`）。
- 新增：`src/app/components/ConfirmSheet.tsx`、`src/app/components/useKeyboardPadding.ts`、`src/app/components/PasswordGeneratorPanel.tsx`。
- 重构：`src/app/App.tsx`、`src/app/state/RouteStack.tsx`、`src/app/components/BottomSheet.tsx`、`src/app/components/Icon.tsx`、`src/app/components/EntryAvatar.tsx`、`src/app/components/Primitives.tsx`、`src/app/components/SliderRow.tsx`、`src/app/components/Snackbar.tsx`、`src/app/components/SafeLayout.tsx`、`src/app/components/SettingRow.tsx`、`src/app/components/BrandLogo.tsx`、`src/app/components/PasswordText.tsx`、`src/app/components/StrengthMeter.tsx`、`src/app/components/TotpCard.tsx`、`src/app/components/GeneratorSheet.tsx`。

### 领域引擎、同步、安全与国际化（Phase 2 & 3）
- `src/kdbx/types.ts`、`src/kdbx/vault.ts`、`src/kdbx/index.ts`：`<DeletedObjects>` 墓碑与双向合并、KDBX 3.1 → 4.1 无损升级、多 URL/`{REF:...}`/全格式 TOTP Autofill 导出、`cloneEntry`、`deleteHistorySnapshot`、`clearHistory` 与历史自定义字段读取。
- 新增：`src/kdbx/importers.ts`（Bitwarden JSON / RFC 4180 CSV / KeePass 2.x XML 导入解析器）、`src/i18n/index.ts`（`zh-CN` / `en` 词条体系）。
- `src/storage/types.ts`、`src/storage/conflict-diff.ts`、`src/storage/index.ts`、`src/security/session-guard.ts`、`src/native/types.ts`：真三向 Diff、基准索引与扩展安全偏好/原生桥类型契约。

### Android 原生模块与界面
- `android/app/src/main/AndroidManifest.xml`：新增 26 款海内外浏览器及 `MAIN/LAUNCHER` `<queries>` 与 `.kdbx` `ACTION_VIEW` Intent 过滤。
- `android/app/src/main/res/xml/network_security_config.xml`：`<base-config>` 启用 `<certificates src="user" />`。
- `android/app/src/main/java/com/zerovault/app/qr/QrScannerActivity.kt`：dp 换算、Edge-to-Edge、点击对焦、双指缩放、波纹反馈与无权限快捷跳转设置。
- `android/app/src/main/res/layout/autofill_suggestion_item.xml`、`android/app/src/main/res/drawable/ic_zerovault_shield.xml`、`android/app/src/main/java/com/zerovault/app/MainActivity.kt`。
- `android/app/src/main/java/com/zerovault/app/autofill/AutofillTotp.kt`、`AutofillSessionStore.kt`、`AutofillSecurityMatcher.kt`、`ZeroVaultAutofillService.kt`、`AutofillAuthActivity.kt`：Steam 5 位 TOTP、多 URL、自定义受信任浏览器、OTP 填充、搜索直接回填与锁库保存闭环。
- `android/app/src/main/java/com/zerovault/app/storage/SafStorageModule.kt`：新增 SAF SHA-256 校验、自动备份枚举、已安装应用查询、自定义受信任浏览器同步、Autofill 挑选回填、`.kdbx` 外部打开 URI 与熄屏即锁广播监听。

### 业务页面与状态协调（全量 13 屏）
- `src/app/state/VaultCoordinator.tsx` 及全部页面：`VaultListScreen.tsx`、`EntryDetailScreen.tsx`、`EntryEditorScreen.tsx`、`UnlockScreen.tsx`、`GeneratorScreen.tsx`、`SettingsScreen.tsx`、`SourceSetupScreen.tsx`、`ConflictResolveScreen.tsx`、`GroupManagerScreen.tsx`、`ChangePasswordScreen.tsx`、`CryptoSettingsScreen.tsx`、`DiagnosticsScreen.tsx`、`LargeTypeScreen.tsx`。

### 自动化测试与版本文件
- 新增：`tests/kdbx/importers.test.ts`；扩充：`tests/kdbx/vault.test.ts`、`tests/storage/conflict-diff.test.ts`、`android/app/src/test/java/com/zerovault/app/autofill/AutofillTotpTest.kt`、`AutofillSecurityMatcherTest.kt`。
- 版本同步：`package.json`、`android/app/build.gradle`、`src/app/version.ts`、`CHANGELOG.md` 均升级至 `0.7.0`（`versionCode: 11`）。

---

## 4. 执行验证记录

- **执行环境**：Windows（PowerShell 7）、Bun 1.4.5、TypeScript 6.0.3、Vitest 5.1.1、Android Studio JBR & 本机 Android SDK（通过命令级环境变量注入）
- **验证命令与实际输出**：
  1. `bun run verify:all`
     - `verify:version`：`版本一致性门禁通过：0.7.0`
     - `tokens`：`设计令牌生成并校验通过：共 80 组深浅色文本配对，最低对比度 5.37:1 (>= 4.5:1)。`
     - `check`：`tsc --noEmit -p tsconfig.json` 0 错误通过
     - `test`：`Test Files 9 passed (9)`，`Tests 44 passed (44)`（含 `importers.test.ts` 3 项、`conflict-diff.test.ts` 3 项、`vault.test.ts` 10 项）
  2. `Select-String -Path src\app\**\*.tsx -Pattern 'Alert\.alert'`
     - 仅命中 `ConfirmSheet.tsx` 文件头注释，全仓业务调用为 0 处。
  3. `$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"; $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; Set-Location android; .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --no-daemon --console=plain`
     - 实际结果：`BUILD SUCCESSFUL in 1m 16s`（Android JVM 单元测试、Hermes JS Bundle 打包、Release Lint Vital、R8 混淆压缩与签名打包全通过）
     - 产物：`android/app/build/outputs/apk/release/app-release.apk`（`62,342,375` 字节，约 `59.45 MiB`）
- **验证结论**：通过。
- **已知限制**：本次验收覆盖全量静态检查、设计对比度门禁、Vitest 单元测试、Android JVM 单元测试与 R8 Release APK 打包；未在物理真机上执行手工端到端交互测试。

---

## 5. 后续验证建议

1. 在 Android 13/14+ 实机安装 `app-release.apk`，实测 Chrome / 国产浏览器与原生 App 的自动填充、OTP 字段填充、搜索直接回填及绑定网址闭环。
2. 在实机核验双端修改 + 永久删除场景下 WebDAV 冲突页的三向差异摘要与 `<DeletedObjects>` 墓碑同步，以及外部文件管理器直接打开 `.kdbx` 文件与熄屏立即锁定行为。
3. 在实机开启 TalkBack 与 1.5x 系统字号检查核心高频流程（解锁 → 列表 → 详情 → 编辑 → 内存预览图片/文本附件）与深浅色视觉层次。
