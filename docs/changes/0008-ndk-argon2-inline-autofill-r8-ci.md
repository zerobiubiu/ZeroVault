# 0008 - 0.3.0 原生 NDK 多线程 Argon2、Inline Autofill、R8 混淆压缩与 CI 门禁

- **状态**：已执行
- **影响范围**：`android/app/src/main/cpp/`、`android/app/src/main/java/com/zerovault/app/`、`android/app/src/test/`、`android/app/build.gradle`、`android/app/proguard-rules.pro`、`.github/workflows/`、`package.json`、`src/app/version.ts`
- **前置文档**：[0007-kdbx-merge-full-features-generator.md](0007-kdbx-merge-full-features-generator.md)
- **替代文档**：无
- **生效版本**：`0.3.0`（Android `versionCode 7`）

---

## 1. 背景

解决纯 JVM BouncyCastle Argon2 单线程性能瓶颈与 JVM 堆内存限制，补齐 Android 11+ 输入法候选条内联自动填充与锁定态解锁回填闭环，正式开启 R8 代码混淆/资源压缩，并将 Android Kotlin 编译与原生单元测试纳入 GitHub Actions CI 自动门禁。

## 2. 方案与实施清单

- **原生 NDK C/JNI 多线程 `libargon2`**：
  - 新增 `android/app/src/main/cpp/argon2_jni.c`：零外部依赖实现 RFC 7693 BLAKE2b、H' 可变长哈希与 RFC 9106 Argon2d / Argon2id（完整支持 v0x10 与 v0x13），通过 `pthread` 在 slice 内并行计算多 lane，原生堆支持高达 512 MiB 并在结束前强制 `secure_zero` 清零。
  - 新增 `android/app/src/main/cpp/OnLoad.cpp` 与 `CMakeLists.txt`：完整保留 React Native 0.88 New Architecture `libappmodules.so`，同步构建 `libzerovault_argon2.so`（覆盖 `arm64-v8a` / `armeabi-v7a` / `x86` / `x86_64`）。
  - 新增 `NativeArgon2.kt` 并接入 `NativeCryptoModule.kt`：Android 真机优先调用原生 `libzerovault_argon2.so`，JVM 单测或不支持环境无缝回退 BouncyCastle。
- **Android 11+ Inline Autofill 与认证回填闭环**：
  - 升级 `ZeroVaultAutofillService.kt`：基于 `androidx.autofill.inline.v1.InlineSuggestionUi` 为锁定态引导与已解锁候选凭据构建 `InlinePresentation`，兼容 Gboard/系统输入法候选条及旧版下拉框。
  - 升级 `AutofillAuthActivity.kt` 与 `AutofillSessionStore.kt`：监听解锁事件，在主应用完成身份验证后立即依据 `EXTRA_ASSIST_STRUCTURE` 构造 `FillResponse` 并通过 `EXTRA_AUTHENTICATION_RESULT` 回填原表单。
- **R8 混淆压缩、可选 ABI 拆包与 CI 门禁**：
  - 完善 `android/app/proguard-rules.pro` 并在 `android/app/build.gradle` 正式启用 `minifyEnabled true` 与 `shrinkResources true`，新增 `-PzerovaultSplitAbi=true` 可选 ABI 拆包与 `versionCode 7` / `versionName "0.3.0"`。
  - 新增 `android/app/src/test/java/com/zerovault/app/crypto/NativeCryptoValidationTest.kt`，验证 4 组与 `@noble/hashes` 及 C `argon2_jni.c` 完全对齐的 Argon2 向量以及 ChaCha20 / Twofish-CBC 往返。
  - 升级 `.github/workflows/ci.yml` 增加 `android-verify` job，升级 `.github/workflows/release-apk.yml` 安装 `cmake;3.22.1`。

## 3. 执行验证记录

- **执行环境**：Windows + Bun 1.4.5 + Zig 0.14 (`zig cc`) + OpenJDK 25.0.4 + Android SDK 37.0 / NDK 27.1.12297006 / CMake 3.22.1
- **验证命令与实际输出**：
  1. C `argon2_jni.c` 与 `@noble/hashes/argon2` 交叉测试向量校验：
     - `argon2id_v13_p2`、`argon2d_v13_p4`、`argon2id_v10_p2`、`argon2d_v10_p1` 4 组输出逐字节 100% 一致，`-Wall -Wextra -Werror` 零警告。
  2. `bun run verify:all`
     - `版本一致性门禁通过：0.3.0`
     - `设计令牌生成并校验通过：共 42 组深浅色文本配对，最低对比度 6.11:1 (>= 4.5:1)。`
     - `tsc --noEmit -p tsconfig.json`：零错误通过
     - `vitest run`：`Test Files 7 passed (7)`, `Tests 31 passed (31)`
  3. `.\gradlew.bat :app:testDebugUnitTest :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --console=plain`
     - `BUILD SUCCESSFUL in 2m 10s`（全部 JVM 单测、4-ABI CMake NDK 编译、R8 混淆与资源压缩、Lint Vital 与 Release APK 打包全部通过）
- **验证结论**：通过。
- **已知限制**：尚未在实体 Android 11+ 真机上执行 Gboard Inline Autofill 交互式 UI 实测与真机 Argon2 性能基准对比。

## 4. 后续验证建议

- 在 Android 11+ 真机安装 `app-release.apk`，实测高内存参数（如 64 MiB Argon2id）KDBX 4.1 解锁速度与 Gboard 输入法内联自动填充及锁态解锁回填体验。
