# 0016 - 0.4.1 修复冷启动已有连接消失/重复配置与原生偏好桥参数错配

- **状态**：已执行
- **影响范围**：`src/native/types.ts`、`src/app/state/VaultCoordinator.tsx`、`package.json`、`android/app/build.gradle`、`src/app/version.ts`、`CHANGELOG.md`、`docs/`
- **前置文档**：[0014-modern-ui-ux-redesign.md](0014-modern-ui-ux-redesign.md)、[0015-fix-borderless-ripple-background.md](0015-fix-borderless-ripple-background.md)
- **替代文档**：无
- **生效版本**：`0.4.1`（`versionCode 10`）

## 背景

更新到 0.4.0 后冷启动会显示首次引导三卡，导致用户以为原有 WebDAV 连接被覆盖而重新配置；随后进入设置却能看到旧连接与新连接同时存在。

## 根因

`src/native/types.ts` 将 `configureAutofillPrefs` 声明为对象参数 `(prefs: { clipboardClearMs, copyTotpEnabled })`，而 Kotlin `SafStorageModule.configureAutofillPrefs(clipboardClearMs: Int, copyTotpEnabled: Boolean, promise: Promise)` 实际接收两个独立原始参数。冷启动初始化在 `setProfiles(list)` 之前调用该方法，React Native 桥参数数量不匹配同步抛错，被 `try/finally` 吞掉后仍设置 `ready = true`，导致 `profiles` 停留在初始空数组并渲染首次引导页。实际上 `profiles.json` 一直完整保留；重新配置走 `upsertProfile()` 直接读盘，于是旧连接与新增连接一起出现。

## 方案

1. 将 `NativeStorageBridge.configureAutofillPrefs` 改为与 Kotlin 一致的 `(clipboardClearMs: number, copyTotpEnabled: boolean): Promise<boolean>`，同步修正初始化与 `updateSecurityPrefs` 两处调用。
2. 在初始化流程中先执行 `setProfiles(list)` 与默认库 `setActiveProfileId`，再执行原生偏好同步与平台状态刷新，避免后续任何原生调用异常影响已有连接的展示。
3. 移除排查期间临时加入的 Alert 诊断代码与临时 `Alert` 导入，保持初始化为 `try/finally` 最小结构。

## 执行验证记录

- **执行环境**：Windows 11 x64、Bun 1.4.5、Android SDK（`Medium_Phone_API_37.0` 无头模拟器）、Android Studio JBR。
- **验证命令 1**：`bun run verify:all`
  - **实际输出**：`版本一致性门禁通过：0.4.1`；70 组对比度通过；`tsc --noEmit` 0 错误；Vitest 8 文件 38 用例全部通过。
- **验证命令 2**：`cd android && ./gradlew :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --no-daemon --console=plain`
  - **实际输出**：`BUILD SUCCESSFUL`（含 release JS 打包与 R8）。
- **验证命令 3**：在保留测试数据的模拟器上覆盖安装 APK 后 `am force-stop com.zerovault.app` 再冷启动，`uiautomator dump` 检查首屏。
  - **实际输出**：首屏显示既有连接解锁页（`当前密码库 ZeroVault，点按切换密码库`、`主密码` 输入框、`已配置 5 个密码库 · 点上方库名切换`），不再回退首次引导三卡；无桥参数异常日志。
- **已知限制**：用户设备上因旧版本缺陷已产生的重复连接不会自动删除，需在「设置 → 已配置密码库」中手动移除新增的那一条（旧连接数据完整保留）。

## 后续验证建议

1. 覆盖安装 `0.4.1` 后冷启动确认原有 WebDAV 连接直接进入解锁页；在「设置 → 已配置密码库」移除重复的新建连接。
2. 切换「剪贴板自动清除」「填充后自动复制 2FA 验证码」开关，确认无报错且重启后偏好生效。
