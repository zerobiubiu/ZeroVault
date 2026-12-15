# 0013 - 0.3.1 零拷贝原生直读缓存、硬件 SHA-256 与 O(N) 延迟 Autofill 同步

- **状态**：已执行
- **影响范围**：`android/app/src/main/java/com/zerovault/app/crypto/Kdbx4NativePayload.kt`、`android/app/src/main/java/com/zerovault/app/crypto/NativeCryptoModule.kt`、`src/native/types.ts`、`src/kdbx/types.ts`、`src/kdbx/crypto-native.ts`、`src/kdbx/vault.ts`、`src/security/session-guard.ts`、`src/storage/profile-store.ts`、`src/storage/sync-engine.ts`、`src/app/state/VaultCoordinator.tsx`、`src/app/screens/UnlockScreen.tsx`、`android/app/src/test/java/com/zerovault/app/crypto/Kdbx4NativePayloadTest.kt`
- **前置文档**：[0012-kdbx-unlock-performance-neon-native-pipeline-biometric-kdf-cache.md](0012-kdbx-unlock-performance-neon-native-pipeline-biometric-kdf-cache.md)
- **替代文档**：无
- **生效版本**：`0.3.1`（`versionCode 8`）

## 背景

真机在 661 KB `.kdbx` 密码库上的分段耗时显示 `loadVault` 本身仅 `396ms`（硬件极速缓存 `0ms` / 解密 `116ms` / XML `276ms`），但端到端体感仍明显卡顿。进一步定位到 `loadVault` 之外的三大主线程阻塞源：

1. **Autofill 同步阻塞首帧且为 $O(N^2)$**：`refreshVaultProjection` 在首帧绘制前同步调用 `pushUnlockedVaultToAutofill`，后者对每条条目调用 `vault.readField(item.id, 'Password')`（内部每次全树遍历 `findEntryNode`），数百条目时同步阻塞 JS 线程数秒；
2. **661 KB 整库反复 Base64 跨桥与纯 JS SHA-256**：读缓存、解封后送原生解密、计算 `unlockedBytesHashRef` 与后台预拉取均在 Hermes JS 线程重复执行 `fromBase64` / `toBase64` / `@noble/sha256`（导致原生解密实际不足 10ms 却被 JS 侧 `toBase64` 拖到 116ms）；
3. **解锁页自动唤起延迟**：`UnlockScreen` 预设 180ms 延时才唤起生物识别弹窗。

## 方案

1. **Autofill 改为单遍 $O(N)$ + 首帧后异步执行**：
   - 在 `VaultModel` 新增 `exportAutofillEntries()` 单遍扫描 DOM，消除 $O(N^2)$ 查树；
   - `refreshVaultProjection` 通过 `setTimeout(..., 60)` 将 `pushUnlockedVaultToAutofill` 推迟至列表首帧渲染完成后再同步。
2. **原生零拷贝直读私有缓存 + 硬件 SHA-256**：
   - `Kdbx4NativePayload` 新增 `probeOuterHeader`（仅切出 < 1 KiB 的外层头与 64B 校验段）与硬件 `sha256Hex`；
   - `NativeCryptoModule` 新增 `readPrivateKdbxHeaderAndHash(relativePath)` 与 `decryptKdbx4FromPrivateFile(...)`（严格执行沙盒路径穿越校验），解锁与后台同步全程免 661 KB 整库 Base64 往返与纯 JS SHA-256；
   - `pullWebDavVault` 支持 `localHashOverride`，解锁页预拉取与后台同步在 `HEAD` 命中时零字节读入 JS 内存，仅在真正需要推送或解决冲突时才按需读取缓存字节。
3. **缩短自动解锁弹窗等待**：`UnlockScreen` 自动唤起延迟由 180ms 缩短至 40ms。

## 实施清单

| 文件 | 变更内容 |
| --- | --- |
| `android/app/src/main/java/com/zerovault/app/crypto/Kdbx4NativePayload.kt`、`NativeCryptoModule.kt` | 新增 `probeOuterHeader`、`sha256Hex`、`readPrivateKdbxHeaderAndHash`、`decryptKdbx4FromPrivateFile` |
| `src/native/types.ts`、`src/kdbx/types.ts`、`src/kdbx/crypto-native.ts`、`src/kdbx/vault.ts` | 接入原生直读文件头/解密路径与单遍 $O(N)$ `exportAutofillEntries()` |
| `src/security/session-guard.ts`、`src/storage/profile-store.ts`、`src/storage/sync-engine.ts` | 切换 $O(N)$ Autofill 导出、`getCachedVaultRelativePath` 与 `localHashOverride` |
| `src/app/state/VaultCoordinator.tsx`、`src/app/screens/UnlockScreen.tsx` | 接入零拷贝解锁、零拷贝后台同步、Autofill 首帧后异步化与 40ms 快速唤起 |
| `android/app/src/test/java/com/zerovault/app/crypto/Kdbx4NativePayloadTest.kt` | 新增外层头边界探测与硬件 SHA-256 单元测试 |
| `CHANGELOG.md`、`docs/changes/0013-zero-copy-native-kdbx-cache-and-autofill-on-unlock.md`、`docs/changes/README.md`、`docs/README.md` | 同步变更记录与索引 |

## 执行验证记录

- **执行环境**：Windows 11、Bun、Vitest、Android SDK (`platforms;android-37.0` / `ndk;27.1.12297006` / `cmake;3.22.1`)、Android Studio JBR (OpenJDK 25.0.4)
- **验证命令 1**：`bun run verify:all`
  - **实际输出**：版本 `0.3.1` 一致、42 组对比度通过、`tsc --noEmit` 0 错误、Vitest 7 文件 35 用例全通过
- **验证命令 2**：`$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"; $env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; Set-Location android; .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --console=plain`
  - **实际输出**：`BUILD SUCCESSFUL in 1m 25s`（含新增外层头探测单测、R8 混淆压缩与 Release APK `android/app/build/outputs/apk/release/app-release.apk` 全部通过）
- **验证结论**：静态检查、TS/Vitest 单元测试、Android 原生单元测试与 Release APK 构建全部通过。
- **已知限制**：真机 661 KB 密码库端到端体感耗时需安装新版 APK 实测确认。

## 后续验证建议

1. 覆盖安装 `android/app/build/outputs/apk/release/app-release.apk`，用指纹解锁并对比前后体感速度；
2. 打开「设置 → 密码库」观察 `解密` 阶段耗时是否从 `116ms` 降至 `~10–20ms`。
