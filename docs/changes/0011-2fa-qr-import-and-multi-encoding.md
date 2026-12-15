# 0011 - 0.3.1 增强 2FA 支持：离线二维码扫码/相册识图与多编码解析

- **状态**：已执行
- **影响范围**：`src/kdbx/totp.ts`、`src/kdbx/index.ts`、`src/native/`、`src/app/screens/EntryEditorScreen.tsx`、`android/app/src/main/java/com/zerovault/app/qr/`、`android/app/build.gradle`、`android/app/src/main/AndroidManifest.xml`、`android/app/proguard-rules.pro`、`tests/kdbx/totp.test.ts`、`android/app/src/test/java/com/zerovault/app/qr/QrCodeDecoderTest.kt`
- **前置文档**：[0010-webdav-instant-unlock-and-background-sync.md](0010-webdav-instant-unlock-and-background-sync.md)
- **替代文档**：无
- **生效版本**：`0.3.1`（`versionCode 8`）

## 背景

此前条目编辑页的 2FA 配置仅支持手工粘贴 `otpauth://` 或较长 Base32 字符串，存在以下使用限制：

1. 不支持通过摄像头扫描或从相册截图导入 2FA 二维码；
2. 不支持直接解析 32 位/40 位/64 位十六进制（Hex）、Base64/Base64URL、UTF-8 密钥及短 Base32（此前存在 `>= 10` 字节硬门槛）；
3. 不支持 Google Authenticator 的 `otpauth-migration://offline?data=...` 导出二维码；
4. 编辑页缺少实时验证码预览，保存时亦曾遗漏 Steam Guard 的 `encoder=steam` 参数。

## 方案

1. **增强纯 TS 2FA 解析与编码引擎（`src/kdbx/totp.ts`）**：
   - 新增 `decodeBase64Flexible`（兼容 Base64 / Base64URL 与省略填充）、`decodeHexFlexible`（支持 32/40/64 位等偶数长度 Hex、允许 `0x` 前缀及空格/连字符/冒号分隔）、放宽 `decodeBase32` 长度限制支持短码与 32 位/64 位带空格格式；
   - 新增零依赖 `parseGoogleMigrationUri` 解析 Google Authenticator `otpauth-migration://offline?data=...` Protobuf 多账号导出码（自动跳过不支持的 HOTP）；
   - 新增统一入口 `parseTotpInput`（支持 `auto / base32 / base64 / hex / utf8` 与显式前缀 `base32:/base64:/hex:/utf8:/steam:` 及 `otpauth://totp|steam/...`）与规范化输出 `formatTotpUri`（完整保留 `encoder=steam`、`algorithm`、`digits`、`period`、`issuer`）；
   - `extractTotpFromFields` 同步复用 `parseTotpInput`，列表/详情页兼容直接写入 `otp` 字段的多编码密钥。
2. **新增 Android 离线二维码扫码与相册识图（零 GMS）**：
   - 引入 `com.google.zxing:core:3.5.3` 与 AndroidX CameraX（`1.4.1`），实现纯离线本地识别；
   - `QrCodeDecoder.kt` 支持 `HybridBinarizer`、`GlobalHistogramBinarizer` 与反色解码（兼容深色模式黑底白码），图片 URI 严格校验 `content://` 并按最大边 1600px 安全降采样防 OOM；
   - `QrScannerActivity.kt` 强制开启 `FLAG_SECURE` 防截屏泄漏，支持相机实时扫码、手电筒开关与底部 SAF 相册选图（无需存储敏感权限）；
   - `QrScannerModule.kt`（`ZeroVaultQr`）暴露 `scanQrCode()` 与 `decodeQrFromImage()`，并注册至 `ZeroVaultPackage`、配置 `CAMERA` 权限（`required="false"`）与 R8 保留规则。
3. **升级编辑页 2FA 卡片（`EntryEditorScreen.tsx`）**：
   - 独立为「双因素认证 (2FA)」卡片，提供「扫二维码」与「相册识图」按钮（包裹在 `runWithAutoLockSuspended` 防触发自动锁库）；
   - 输入纯密钥时按需展开编码（`自动 / Base32 / Base64 / Hex / UTF-8`）与参数芯片（`6位 / 8位 / Steam 5位`、`30s / 60s`、`SHA1 / SHA256 / SHA512`）；
   - 扫到 Google Authenticator 多账号迁移码时展示简洁账号选择器；
   - 内嵌实时 `TotpCard` 验证码与格式识别徽标，保存前自动校验并规范化为标准 `otpauth://` URI。

## 实施清单

| 文件 | 变更内容 |
| --- | --- |
| `src/kdbx/totp.ts`、`src/kdbx/index.ts` | 新增多编码解码、`parseGoogleMigrationUri`、`parseTotpInput`、`formatTotpUri` 并导出 |
| `android/app/src/main/java/com/zerovault/app/qr/QrCodeDecoder.kt` | 离线 ZXing 二维码解码器（常规/反色 + 安全降采样） |
| `android/app/src/main/java/com/zerovault/app/qr/QrScannerActivity.kt` | `FLAG_SECURE` 离线 CameraX 扫码页（手电筒 + 页内相册识图） |
| `android/app/src/main/java/com/zerovault/app/qr/QrScannerModule.kt` | `ZeroVaultQr` React Native 桥接模块 |
| `android/app/src/main/java/com/zerovault/app/ZeroVaultPackage.kt`、`android/app/build.gradle`、`android/app/src/main/AndroidManifest.xml`、`android/app/proguard-rules.pro` | 注册原生模块、声明非强制相机权限、引入 CameraX + ZXing 依赖与 R8 规则 |
| `src/native/types.ts`、`src/native/bridge.ts`、`src/native/index.ts` | 新增 `NativeQrBridge` 与 `getNativeQr()` |
| `src/app/screens/EntryEditorScreen.tsx` | 升级 2FA 卡片（扫码/相册识图、多编码与参数切换、Google 迁移选择器、实时验证码预览） |
| `tests/kdbx/totp.test.ts`、`android/app/src/test/java/com/zerovault/app/qr/QrCodeDecoderTest.kt` | 补充 Base32/32位Hex/Base64/UTF-8/Google 迁移码与正反色 QR 解码单测 |
| `CHANGELOG.md`、`docs/changes/0011-2fa-qr-import-and-multi-encoding.md`、`docs/changes/README.md`、`docs/README.md` | 同步变更记录与文档索引 |

## 执行验证记录

- **执行环境**：Windows 11、Bun、Vitest、Android SDK (`platforms;android-37.0` / `ndk;27.1.12297006` / `cmake;3.22.1`)、Android Studio JBR (OpenJDK 25.0.4)
- **验证命令 1**：`bun run verify:all`
  - **实际输出**：
    - `verify:version` 通过（`0.3.1`）
    - `verify:contrast` 通过（42 组对比度最低 `6.11:1`）
    - `tsc --noEmit` 通过（0 错误）
    - Vitest 通过（7 个测试文件、34 个用例全部通过，含多编码与 Google 迁移码单测）
- **验证命令 2**：`$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"; $env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; Set-Location android; .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --console=plain`
  - **实际输出**：`BUILD SUCCESSFUL in 1m 22s`（含 `QrCodeDecoderTest` 在内的全部 Android 原生 JVM 单测、R8 混淆压缩、Lint Vital 与 Release APK `android/app/build/outputs/apk/release/app-release.apk` 全部通过）
- **验证结论**：静态检查、TS/Vitest 单元测试、Android 原生二维码与安全单元测试以及 Release APK 打包全部通过。
- **已知限制**：本机无真机摄像头硬件，真机实时相机对焦与相册实际截图识别需安装新版 APK 实机确认。

## 后续验证建议

1. 覆盖安装 `android/app/build/outputs/apk/release/app-release.apk`，在新建/编辑条目页测试「扫二维码」与「相册识图」导入常见 2FA 二维码及 Google Authenticator 迁移码。
2. 测试直接粘贴 32 位 Hex、32 位 Base32（带空格）、Base64 密钥，并切换编码芯片核对实时预览验证码是否与服务端一致。
