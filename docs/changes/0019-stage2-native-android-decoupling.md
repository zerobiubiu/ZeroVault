# 0019 — 阶段 2 Kotlin 原生系统层解耦与原位继承 PoC

- **状态**：已执行（自动测试通过；系统级 Autofill 回填端到端待补，等待项目负责人验收）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/{core,security,storage,autofill,network,qr}/`、`android/app/src/androidTest/`、`android/app/src/test/`、`android/app/build.gradle`、`rust/vault-ffi/src/{sync.rs,errors.rs,lib.rs}`、`rust/vault-ffi/tests/sync_session.rs`、`docs/refactor/`
- **前置文档**：[0018-stage1-rust-core-and-uniffi.md](0018-stage1-rust-core-and-uniffi.md)、[Compose + Rust Core 重构蓝图](../refactor/compose-rust-migration.md)
- **替代文档**：无
- **生效版本**：开发阶段（`0.7.0` 未递增；未发布行为变更）

---

## 1. 背景

阶段 1 已交付 Rust `vault-core`/`vault-ffi` 与 Android 编译闭环。阶段 2 目标是在保留旧 RN 壳与旧 TS 引擎作为对照、不删除 `src/` 的前提下，将原生系统层从 RN 胶水中剥离并直接接入 Rust 会话，修复审计 P0/P1 中与系统能力相关的缺陷，并用 Kotlin JVM 单测与 Android 仪器化测试验证原位兼容。

---

## 2. 方案与实施

- **会话与 I/O 边界**：`VaultSessionRepository`/`SessionHolder` 持有 UniFFI `VaultSession`，读写锁保证并发查询与 `lock()` 互斥；私有沙盒文件由 Rust 按规范化路径原子写，外部 `content://` SAF 文档通过 `ExternalUnlockBuilder`/`ExternalSaveStream` 以 ≤64KB 分块流式桥接，避免整文件 Base64。
- **Keystore 原位兼容与并发修复**：拆分 `KeystoreVaultManager`、`KeystoreAliasPolicy`、`KeystoreEnvelope`、`SealedVaultStore`；保留 v1/v2 别名/AAD、StrongBox→TEE 回退、Class 3 `BiometricPrompt` `CryptoObject` 与 `promptInFlight` 单飞；`BiometricKeystoreModule` 变为 RN 兼容薄层。
- **版本化存储与迁移**：`PrivateFileStore`、`ProfileStoreV1`、`SettingsStoreV1` 原位兼容 `profiles.json` v0/v1、`settings.json` v0/v1、`sealed/*.json`；损坏文件隔离备份后抛错，禁止静默回退；迁移前写 `.bak.v0.*`；旧 `customTrustedBrowsers` 只标记「待重新确认签名」，不自动放行。`PrivateFileStore` 在 API 26+ 使用 NIO，API 24/25 用 `File.renameTo` 回退；`AutofillAuthActivity` 兼容旧 `keyFileSource.kind`（回退 `type`）。
- **SAF/剪贴板/熄屏/超时**：`SafDocumentStore` 外部写前备份失败抛 `SafBackupException` 并中止写入，外部解锁输入流用 `use` 关闭；`ClipboardGuard` 修复代次竞态并保留 `EXTRA_IS_SENSITIVE`；`ScreenOffLockController` 修复 `screenOffLockedFlag` 残留；`AndroidNativeSessionAutoLockGuard`/`NativeSessionAutoLockController` 在退后台超时/0ms 时直接调用 Kotlin→Rust `lock()`，不等待 RN 回前台；`VaultSessionRepository` 以锁库代次拒绝解锁期间锁库后的迟到绑定；`SealedVaultStore.loadRemoteKeyFile` 返回原始 `keyFileBytes`（含零字节）。
- **Autofill 原生化**：`autofill_service_config.xml` 开启 `supportsInlineSuggestions`；`AutofillSecurityMatcher` 改用 Rust 标准 PSL 并校验安装签名 SHA-256 指纹，旧自定义浏览器 fail-closed；`AutofillSessionQuery` 提供 Autofill/未来 Passkey 共用按需查询边界；`ZeroVaultAutofillService` 后台协程直连 Rust 会话；`AutofillAuthActivity` 为原生 View 解锁页，不再拉起 `MainActivity`。
- **WebDAV/QR 与 FFI 分步同步**：`WebDavTransport` 以 OkHttp 实现方法白名单、禁重定向、TLS 边界、64KB 流式请求/响应、64 MiB 上限与取消；`WebDavSyncClient` 驱动新增 `vault-ffi` `FfiSyncSession`（pull/push/resolve 分步 DTO），为请求生成可取消 `requestId` 并提供 `cancelAll()`，将 ETag/条件写/冲突判定保留在 Rust；`QrCodeDecoder`/`QrScannerActivity` 复用 Y/旋转缓冲并限制相册图片降采样。

---

## 3. 改动文件清单

- **新增原生模块（Kotlin）**：`android/app/src/main/java/com/zerovault/app/core/{ByteEncoding.kt,NativeCoreProvider.kt,VaultSessionRepository.kt}`；`security/{KeystoreAliasPolicy.kt,KeystoreEnvelope.kt,KeystoreVaultManager.kt,SealedVaultStore.kt}`；`storage/{AndroidScreenOffLockGuard.kt,ClipboardGuard.kt,PrivateFileStore.kt,NioFileOps.kt,ProfileStoreV1.kt,SafDocumentStore.kt,ScreenOffLockController.kt,SettingsStoreV1.kt,NativeSessionAutoLockController.kt,AndroidNativeSessionAutoLockGuard.kt}`；`autofill/{AutofillSessionQuery.kt,TrustedBrowserSettingsBootstrap.kt}`；`network/{WebDavSyncClient.kt,WebDavTransport.kt}`。
- **改造现有 Kotlin/资源/构建**：`MainApplication.kt`、`autofill/{AutofillAuthActivity.kt,AutofillSecurityMatcher.kt,AutofillTotp.kt,ZeroVaultAutofillService.kt}`、`network/WebDavNativeModule.kt`、`qr/{QrCodeDecoder.kt,QrScannerActivity.kt}`、`security/BiometricKeystoreModule.kt`、`storage/SafStorageModule.kt`、`res/xml/autofill_service_config.xml`、`android/app/build.gradle`（`testInstrumentationRunner`、androidTest 依赖与既有 Rust/UniFFI 构建任务；本次新增仪器化测试依赖）。
- **Rust FFI**：新增 `rust/vault-ffi/src/sync.rs`、`rust/vault-ffi/tests/sync_session.rs`；修改 `rust/vault-ffi/src/{errors.rs,lib.rs}`（新增 `StorageError` 错误映射与同步导出）。
- **测试**：新增 `android/app/src/androidTest/java/com/zerovault/app/Stage2NativeInstrumentedTest.kt`；新增 JVM 单测 `core/{FfiSmokeTest.kt,VaultSessionRepositoryTest.kt}`、`autofill/AutofillStage2Test.kt`、`network/{WebDavSyncClientTest.kt,WebDavTransportTest.kt}`、`storage/{NativeSessionAutoLockControllerTest.kt,ProfileStoreV1Test.kt,SafDocumentStoreTest.kt,ClipboardGuardAndScreenOffTest.kt}`、`security/SealedVaultStoreTest.kt`；更新 `qr/QrCodeDecoderTest.kt`。
- **文档**：更新 `docs/refactor/compose-rust-migration.md`（§0、§11）、`docs/refactor/README.md`、`docs/README.md`、`docs/changes/README.md`；新增本文件。
- **未改动**：`src/**`、旧 TS 引擎与 `android/app/src/main/cpp/**` 保留作阶段 4 前对照；未递增版本号、未修改 `CHANGELOG.md`、未提交 Git。

---

## 4. 执行验证记录

- **执行环境**：Windows（Git Bash）；`rustc/cargo 1.99.1`、`cargo-ndk 4.1.2`；Android Gradle 9.4.1 / AGP 9.2.1 / Kotlin 2.2.0，compileSdk 37 / minSdk 24 / targetSdk 36；Bun 1.4.5 / Vitest 5.1.1。仪器化设备：`Agent_ATD_37`（Android 17 / API 37，x86_64 ATD 镜像），无头静默启动（`-no-window -no-audio -no-snapshot-save -no-boot-anim -gpu swiftshader_indirect`），`ANDROID_SERIAL=emulator-5554`。
- **实际命令与结果**：
  1. `cd rust && cargo fmt --all -- --check` → 通过。
  2. `cd rust && cargo clippy --workspace --all-targets -- -D warnings` → 0 警告，exit 0。
  3. `cd rust && cargo test --workspace` → **31/31 passed**：`domain.rs` 9、`fixtures.rs` 6、`safety_ops.rs` 6、`scale.rs` 1、`ffi_session.rs` 6、新增 `sync_session.rs` 3（pull/push/冲突 resolve 分步 FFI 会话）。
  4. `bun run verify:all` → 版本 `0.7.0` 一致；80 组设计令牌对比度最低 5.37:1；`tsc --noEmit` 通过；Vitest 9 个测试文件、44/44 通过。
  5. `cd android && JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" ANDROID_HOME="C:\Users\root\AppData\Local\Android\Sdk" cmd.exe /c "gradlew.bat :app:testDebugUnitTest --console=plain"` → `BUILD SUCCESSFUL`；16 个测试类汇总 **50 tests / 0 failures / 0 errors / 0 skipped**（含新增锁库代次竞态测试）。
  6. 同一环境执行 `cmd.exe /c "gradlew.bat :app:connectedDebugAndroidTest --console=plain"`（`ANDROID_SERIAL=emulator-5554`）→ `Starting 5 tests on Agent_ATD_37(AVD) - 17`、`Finished 5 tests`、`BUILD SUCCESSFUL`；XML 汇总 **5 tests / 0 failures / 0 errors / 0 skipped**，覆盖旧 profiles/settings/sealed 信封与 Keystore v1/v2、MediaStore SAF 分块备份、FFI 解锁/锁库、原生 Autofill 解锁不启动 `MainActivity`、真实 `AutofillId` 构建 `Dataset`。
  7. 多 ABI Rust `.so`（`android/app/build/rustJniLibs/`）重新构建：`arm64-v8a` 1,472,064 B、`armeabi-v7a` 1,077,360 B、`x86` 1,807,684 B、`x86_64` 1,770,208 B。
- **验证结论**：自动测试门禁通过；但按验收门禁「锁态 Autofill … 解锁回填」尚有系统级候选点击→回填端到端未自动化，阶段 2 如实记为**部分通过，等待项目负责人验收**；不进入阶段 3。
- **已知限制**：
  - F10/F11/F15 外部 KeePassXC/KeePass 样本仍 `external-pending`，未伪造。
  - 仪器化验证了原生解锁页不启动 RN、按需字段读取与 Dataset 构建；未自动完成第三方浏览器/真实输入法候选条点击回填端到端 UI 流程，需真机/浏览器环境补充；因此不将阶段 2 标为门禁全通过。
  - 模拟器覆盖 Android Keystore v1/v2 信封，但 StrongBox/TEE 硬件差异、真实生物识别提示与 OEM Keymaster 回退需真机补测；云盘 SAF Provider 仅以 FakeBackend + MediaStore 覆盖。
  - 旧 RN 壳、旧 TS 引擎与旧 C/BouncyCastle 密码学路径按阶段计划保留至阶段 4。

---

## 5. 后续验证建议

1. 先补系统 Autofill 候选点击→原生解锁→系统回填的端到端测试（或由负责人明确接受当前 PoC 范围），再验收阶段 2 并按蓝图 §8.3 的 5 个垂直切片开始阶段 3；每片记录编译、单测与界面冒烟结果后再进入下一片。
2. 补真实浏览器/输入法系统 Autofill 点击回填端到端测试与真机 Keystore/StrongBox 覆盖；补齐 `external/` 的 F10/F11/F15 样本。
3. 阶段 3/4 接管设置写入后，正式启用 `profiles.json`/`settings.json` v1 单向升级，并同步修正 SAF 备份轮转设置页文案为单槽覆盖。
