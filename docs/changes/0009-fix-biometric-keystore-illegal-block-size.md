# 0009 - 0.3.1 修复 Keystore 生物识别解锁报错 IllegalBlockSizeException 与旧封包 VERIFICATION_FAILED

- **状态**：已执行
- **影响范围**：`android/app/src/main/java/com/zerovault/app/security/BiometricKeystoreModule.kt`、`android/app/src/test/java/com/zerovault/app/security/BiometricAliasPolicyTest.kt`、版本号同步文件
- **前置文档**：[0008-ndk-argon2-inline-autofill-r8-ci.md](0008-ndk-argon2-inline-autofill-r8-ci.md)
- **替代文档**：无
- **生效版本**：`0.3.1`（`versionCode 8`）

## 背景

真机实测暴露两个串联的 Android Keystore 生物识别加解密缺陷（均位于 [BiometricKeystoreModule.kt](../../android/app/src/main/java/com/zerovault/app/security/BiometricKeystoreModule.kt)）：

1. **认证前调用 `cipher.updateAAD(...)` 触发 `javax.crypto.IllegalBlockSizeException`**：`v0.1.4` 在 `sealWithBiometric` 与 `unsealWithBiometric` 中加入 GCM AAD 上下文绑定，但将 `cipher.updateAAD(...)` 放在 `BiometricPrompt.authenticate(promptInfo, CryptoObject(cipher))` **之前**执行。对于启用 `setUserAuthenticationRequired(true)` 且 `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)` 的 Android Keystore / KeyMint 密钥，在尚未完成用户生物认证的 `Cipher` 上提前调用 `updateAAD` 会被 Keymaster 拒绝，并由 `AndroidKeyStoreCipherSpiBase` 统一包装抛出 `javax.crypto.IllegalBlockSizeException`。
2. **旧版 `0.1.3` 密钥别名误命中 `contains("_v")` 触发 `Keystore code: -30 (VERIFICATION_FAILED)`**：修复上述时序后，真机用升级前 `0.1.3` 绑定的生物识别凭据解锁时抛出 `Signature/MAC verification failed (Error::Km(r#VERIFICATION_FAILED))`。根因是 `unsealWithBiometric` 通过 `fullAlias.contains("_v")` 判断是否启用 AAD，而旧版 `0.1.3` 的 Keystore 别名为 `zv_bio_vault_<vaultId>`，其中的 `_vault_` 天然包含子串 `_v`，导致从未写入 AAD 的 `0.1.3` 旧密文在解密时被错误传入 AAD，必然触发 GCM 认证标签校验失败。
3. **部分机型设备密钥 `setUnlockedDeviceRequired(true)` 兼容性**：无系统锁屏或部分 OEM StrongBox 实现下，启用 `setUnlockedDeviceRequired(true)` 可能触发 `IllegalBlockSizeException` / `ProviderException`。

## 方案

1. **延迟 `updateAAD` 至生物认证成功回调内**：
   - 将 `sealWithBiometric` 与 `unsealWithBiometric` 中的 `cipher.updateAAD(...)` 从 `authenticate()` 之前全部移入 `onAuthenticationSucceeded` 回调中，紧邻 `authedCipher.doFinal(...)` 执行。
2. **严格区分 v1（无 AAD）与 v2（带时间戳版本后缀 + AAD）别名**：
   - 抽离纯函数对象 `BiometricAliasPolicy.isVersionedAadAlias(fullAlias)`，使用严格正则 `^zv_bio_.+_v\d{10,}$` 仅匹配 v2 时间戳版本别名（如 `zv_bio_vault_<id>_v1797346243020`），不再误命中 `zv_bio_vault_<id>` 中的 `_vault_`；
   - 新增 JVM 单元测试 `BiometricAliasPolicyTest.kt` 锁定旧版别名、含 `_v1` 别名、v2 时间戳别名与非生物前缀别名的判定行为。
3. **增强设备密钥 OEM 兼容回退与可读错误提示**：
   - 仅当 `KeyguardManager.isDeviceSecure == true` 时设置 `setUnlockedDeviceRequired(true)`；
   - `sealDeviceSecret` 遇到 `IllegalBlockSizeException`、`UserNotAuthenticatedException` 或 `ProviderException` 时自动回退为非 StrongBox（TEE）密钥重试；`unsealDeviceSecret` 旧版无 AAD 兼容分支捕获 `GeneralSecurityException`；
   - 新增 `formatCryptoFailureMessage`，将 `KeyPermanentlyInvalidatedException`、`UserNotAuthenticatedException`、`IllegalBlockSizeException` 与 `AEADBadTagException` / `VERIFICATION_FAILED` 统一映射为简洁的中文排查指引，不再直接暴露原始 Java/Rust Keystore2 内部堆栈。
4. **版本号递增**：按语义化补丁版本规范递增至 `0.3.1`（`versionCode 8`），同步更新 `package.json`、`android/app/build.gradle`、`src/app/version.ts` 与 `CHANGELOG.md`。

## 实施清单

| 文件 | 变更内容 |
| --- | --- |
| `android/app/src/main/java/com/zerovault/app/security/BiometricKeystoreModule.kt` | 将 `updateAAD` 移入 `onAuthenticationSucceeded`；新增 `BiometricAliasPolicy` 严格正则判定 AAD；新增 `isDeviceKeyguardSecure`、`formatCryptoFailureMessage`（含 `AEADBadTagException`）与 `sealDeviceSecret` TEE 回退 |
| `android/app/src/test/java/com/zerovault/app/security/BiometricAliasPolicyTest.kt` | 新增生物识别 Keystore 别名 AAD 判定防回归单元测试 |
| `package.json` | 版本号 `0.3.0` → `0.3.1` |
| `android/app/build.gradle` | `versionCode 7 → 8`，`versionName "0.3.0" → "0.3.1"` |
| `src/app/version.ts` | `APP_VERSION` 更新为 `0.3.1` |
| `CHANGELOG.md` | 新增 `0.3.1` 补丁发布记录 |
| `docs/changes/0009-fix-biometric-keystore-illegal-block-size.md` | 本次变更记录文档 |
| `docs/changes/README.md`、`docs/README.md` | 补录 `0009` 变更文档索引 |

## 执行验证记录

- **执行环境**：Windows 11、Bun、Vitest、Android SDK (`platforms;android-37.0` / `ndk;27.1.12297006` / `cmake;3.22.1`)、Android Studio JBR (OpenJDK 25.0.4)
- **验证命令 1**：`bun run verify:all`
  - **实际输出**：
    - `verify:version` 通过（`0.3.1`，`package.json` / `build.gradle` / `version.ts` / `CHANGELOG.md` 一致）
    - `verify:contrast` 通过（42 组对比度最低 `6.11:1`）
    - `tsc --noEmit` 通过（0 错误）
    - Vitest 通过（7 个测试文件、31 个用例全部通过）
- **验证命令 2**：`$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"; $env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; Set-Location android; .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --console=plain`
  - **实际输出**：`BUILD SUCCESSFUL in 1m 5s`（含新增 `BiometricAliasPolicyTest` 在内的全部 Android JVM 单测、CMake 4 ABI 编译、R8 混淆压缩、Lint Vital 与 Release APK 产物 `android/app/build/outputs/apk/release/app-release.apk` 全部构建通过）
- **验证结论**：静态检查、TypeScript / Vitest 单元测试、Android 原生单元测试与 Release APK 构建全部通过。
- **已知限制**：本机未连接真机硬件 Keystore / StrongBox 生物识别传感器，真机生物识别解封仍需安装新版 `0.3.1` APK 实机确认。

## 后续验证建议

1. 在真机覆盖安装最新构建的 `android/app/build/outputs/apk/release/app-release.apk`。
2. 直接使用现有 `0.1.3` 遗留的生物识别绑定尝试解锁，确认可一次性通过 StrongBox/TEE 解封并进入密码库。
3. 可选在设置中关闭再重新开启生物识别，验证新版带 AAD 的 `v2` 密钥封包与后续解封全链路正常。
