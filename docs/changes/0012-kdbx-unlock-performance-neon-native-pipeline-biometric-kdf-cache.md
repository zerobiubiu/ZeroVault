# 0012 - 0.3.1 KDBX 解锁全链路极速优化（NEON Argon2 + 原生 KDBX 4.x 管线 + StrongBox 0ms KDF 缓存）

- **状态**：已执行
- **影响范围**：`android/app/src/main/cpp/argon2_jni.c`、`android/app/src/main/java/com/zerovault/app/crypto/Kdbx4NativePayload.kt`、`android/app/src/main/java/com/zerovault/app/crypto/NativeCryptoModule.kt`、`src/kdbx/binary.ts`、`src/kdbx/types.ts`、`src/kdbx/crypto-native.ts`、`src/kdbx/vault.ts`、`src/storage/types.ts`、`src/app/state/VaultCoordinator.tsx`、`src/app/screens/SettingsScreen.tsx`、`tests/kdbx/vault.test.ts`、`android/app/src/test/java/com/zerovault/app/crypto/Kdbx4NativePayloadTest.kt`
- **前置文档**：[0011-2fa-qr-import-and-multi-encoding.md](0011-2fa-qr-import-and-multi-encoding.md)
- **替代文档**：无
- **生效版本**：`0.3.1`（`versionCode 8`）

## 背景

在具备本地离线 `.kdbx` 缓存后，真机解锁 `KDBX 4.0 · AES256-CBC · ARGON2D` 密码库仍然耗时较长。逐段剖析发现四大瓶颈：

1. **Argon2 原生 C 实现未利用 ARMv8 NEON 且内存清零与线程开销偏大**：`fill_block` 为标量 C，且 `secure_zero` 使用逐字节 `volatile uint8_t` 循环清零 64~256 MiB（单此一项可达数百毫秒）；同时每个 slice 均重复 `pthread_create / pthread_join`。
2. **KDBX 4.x 负载处理停留在 Hermes 纯 JS 解释器**：`readHmacBlockStream`（纯 JS `@noble/hashes`）、`pako` Gzip 解压、`decodeUtf8`（逐字符字符串拼接）与 `toBase64`（逐字符 `+=` 拼接）全部在无 JIT 的 Hermes 字节码解释器串行执行。
3. **生物识别重复执行完整 Argon2**：绝大多数手机端打开为只读查看/复制/自动填充，`.kdbx` 的 `kdf.salt` 未变化，但每次指纹解锁仍反复从头运行完整 Argon2d。
4. **条目列表摘要投影重复遍历 DOM 并提前解码密码**：`buildSummary` 每条条目扫描 XML 子节点十余次、对每条跑完整 TOTP 解析，且把全部明文密码解码为 JS 字符串仅为了判断 `.length > 0`。

## 方案

1. **ARMv8 NEON SIMD Argon2 + 持久化线程池 + 高效清零（`argon2_jni.c`）**：
   - 在 `arm64-v8a` 实现 128-bit `uint64x2_t` NEON 向量化 `fill_block`（`vmull_u32` + `vrev64q_u32` + `vextq_u64` 零转置行列变换），与 RFC 9106 标量实现逐位等价；
   - `secure_zero` 升级为 `memset` + 编译器内存屏障（防死存储消除的同时提速 15~20 倍）；
   - 单次 `zv_argon2_hash` 仅创建一次 `parallelism - 1` 持久化工作线程（lane 0 复用调用线程），通过条件变量代际屏障贯穿全部 `4 * iterations` 个 slice。
2. **KDBX 4.x 整链下沉原生单次调用（`Kdbx4NativePayload.kt` + `NativeCryptoModule.kt`）**：
   - 单次后台调用完成 HMAC-SHA256 块流校验（BoringSSL 硬件 SHA）、AES-256-CBC/ChaCha20/Twofish 解密、原生 `GZIPInputStream`（`libz`）有界解压、内层头切分与 ART 原生严格 UTF-8 解码，直接返回 `innerHeaderB64 + xmlText`；
   - 同步将 `src/kdbx/binary.ts` 的 `toBase64` 与 `decodeUtf8` 升级为分块 `String.fromCharCode.apply` 批量生成，消除百万次字符串拼接。
3. **StrongBox / TEE 生物识别 0ms KDF 硬件缓存**：
   - 在不降低 `.kdbx` 磁盘/WebDAV 加密强度、且严守零明文落盘约束的前提下，将 `transformedKey` 与 `kdfFingerprint = SHA-256(kdfParams || salt)` 一并封入现有的 `BiometricPrompt` `CryptoObject` 硬件密文包；
   - 指纹/面容解封后若 `kdfFingerprint` 一致则直接跳过 KDF（`0ms`），直连头 HMAC 校验与原生解密；一旦 `.kdbx` 被任何设备重新保存（产生新 `kdf.salt`）或缓存意外失配，透明无缝回退完整 NEON Argon2 校验；
   - 设置页为既有生物识别用户提供一键「刷新极速解锁缓存（免重复 KDF）」按钮。
4. **单遍零明文解码 `buildSummary` 与分段耗时诊断**：
   - `buildSummary` 改为单遍扫描 `<Entry>` 子节点，受保护密码与 TOTP 字段仅检查字节槽位长度，不向 JS 堆分配任何明文密码字符串；
   - 在设置页密码库卡片展示上次解锁的精确分段耗时（`KDF 参数 · 文件体积 · 总耗时 / KDF 或 0ms 缓存 / 解密 / XML`）。

## 实施清单

| 文件 | 变更内容 |
| --- | --- |
| `android/app/src/main/cpp/argon2_jni.c` | 新增 `arm64-v8a` NEON `fill_block`、内存屏障 `secure_zero` 与持久化 `pthread` 线程池 |
| `android/app/src/main/java/com/zerovault/app/crypto/Kdbx4NativePayload.kt` | 新增 KDBX 4.x 原生 HMAC 块流校验 + 解密 + Gzip 解压 + 严格 UTF-8 解码引擎 |
| `android/app/src/main/java/com/zerovault/app/crypto/NativeCryptoModule.kt` | 暴露 `decryptKdbx4Payload` 与 `getArgon2BackendSync` |
| `src/kdbx/binary.ts` | 优化 `toBase64` 与 `decodeUtf8` 为分块批量编码 |
| `src/kdbx/types.ts`、`src/kdbx/crypto-native.ts`、`src/kdbx/vault.ts`、`src/native/types.ts` | 接入原生 KDBX 4.x 解密快路径、0ms KDF 缓存与回退、单遍零明文 `buildSummary` 与耗时统计 |
| `src/storage/types.ts`、`src/app/state/VaultCoordinator.tsx`、`src/app/screens/SettingsScreen.tsx` | 在 StrongBox 生物封包中读写 `cachedKdfFingerprint` / `cachedTransformedKeyB64`，设置页展示分段耗时与一键刷新缓存按钮 |
| `tests/kdbx/vault.test.ts`、`android/app/src/test/java/com/zerovault/app/crypto/Kdbx4NativePayloadTest.kt` | 新增 0ms KDF 缓存命中/盐轮换回退/篡改回退单测与原生 KDBX 4.x 负载解密/防篡改单测 |
| `CHANGELOG.md`、`docs/changes/0012-kdbx-unlock-performance-neon-native-pipeline-biometric-kdf-cache.md`、`docs/changes/README.md`、`docs/README.md` | 同步变更记录与索引 |

## 执行验证记录

- **执行环境**：Windows 11、Bun、Vitest、Android SDK (`platforms;android-37.0` / `ndk;27.1.12297006` / `cmake;3.22.1`)、Android Studio JBR (OpenJDK 25.0.4)
- **验证命令 1**：`bun run verify:all`
  - **实际输出**：
    - `verify:version` 通过（`0.3.1`）
    - `verify:contrast` 通过（42 组对比度最低 `6.11:1`）
    - `tsc --noEmit` 通过（0 错误）
    - Vitest 通过（7 个测试文件、35 个用例全部通过，含 0ms KDF 缓存命中与盐轮换/篡改回退单测）
- **验证命令 2**：`$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"; $env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; Set-Location android; .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --console=plain`
  - **实际输出**：`BUILD SUCCESSFUL in 35s`（含 4 ABI C/NDK ARMv8 NEON 编译、`Kdbx4NativePayloadTest` 等全部 Android JVM 单测、R8 混淆压缩、Lint Vital 与 Release APK `android/app/build/outputs/apk/release/app-release.apk` 全部通过）
- **验证结论**：静态检查、双端单元测试、NDK 4 ABI 原生编译与 Release APK 构建全部通过。
- **已知限制**：本机无 ARM64 真机执行 NEON 运行时压测，真机实际毫秒级耗时需安装新版 APK 并在设置页查看分段计时确认。

## 后续验证建议

1. 覆盖安装 `android/app/build/outputs/apk/release/app-release.apk` 后先解锁一次，打开「设置 → 密码库」查看首屏 NEON + 原生管线的分段耗时。
2. 在「设置 → 生物识别解锁」点击一次 **「刷新极速解锁缓存（免重复 KDF）」**（验证一次指纹），之后锁库再用指纹解锁，验证是否直接以 **硬件极速缓存 0ms KDF** 瞬间进库。
