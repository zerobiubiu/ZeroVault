# ZeroVault

**ZeroVault** 是一款面向 Android 的开源 KeePass（`.kdbx`）密码管理器，采用 **Jetpack Compose + Android 原生 Kotlin 系统层 + Rust 核心（UniFFI）** 构建。仓库保留 `com.zerovault.app`、旧版私有目录、Keystore v1/v2 信封和 SAF 持久化 URI 的原位兼容。

当前版本：`0.8.0`（`versionCode 12`，以 `android/app/build.gradle` 为准）。

> **安装说明**：0.8.0 为全新正式签名版本。旧版 v0.7.0 及更早版本使用调试证书签名，无法直接覆盖安装；请先导出 `.kdbx` 密码库，卸载旧版后安装 0.8.0 并重新导入。自 0.8.0 起，后续版本沿用同一正式证书，可直接覆盖升级并保留数据。

## 核心能力

- **KDBX 3.1 / 4.0 / 4.1**：AES-256-CBC、ChaCha20、Twofish-CBC；AES-KDF、Argon2d/id（v0x10/v0x13）；gzip/none；Salsa20/ChaCha20 内层保护流。
- **凭据与硬件安全**：严格区分无密码组件与显式空密码；支持 XML KeyFile v1/v2、32B 原始、64B Hex 与任意二进制密钥文件。Android Keystore StrongBox/TEE、Class 3 `BiometricPrompt`、0ms KDF 硬件缓存与版本化别名。
- **自动填充**：API 26+ `AutofillService`、API 30+ Inline Suggestions、Rust PSL 防钓鱼、受信任浏览器签名指纹 fail-closed；锁态认证页为原生 UI，不启动主界面。
- **同步与文件**：私有沙盒由 Rust `std::fs` 原子替换；外部 SAF 与 WebDAV 使用 64KB 分块流、写前备份中止与强 ETag 冲突保护。
- **界面**：13 个 Compose 页面、字节级语义令牌、深浅色主题、中英文词条、宽屏 Master-Detail、48dp 触控目标与敏感剪贴板自动清除。

## 工程结构

```text
rust/
├── Cargo.toml
├── vault-core/        # 纯 Rust：KDBX、密码学、TOTP、导入器、生成器、PSL、同步与合并
├── vault-ffi/         # UniFFI 粗粒度 RPC 与会话/流式接口
└── vault-core/tests/fixtures/kdbx/  # 合成夹具与语义基准（仅 synthetic- 文件）
android/
├── tokens.gradle      # design-tokens.json → Compose 令牌
└── app/src/main/java/com/zerovault/app/
    ├── core/          # VaultSessionRepository、NativeCoreProvider
    ├── security/      # KeystoreVaultManager、SealedVaultStore
    ├── storage/       # PrivateFileStore、ProfileRepository、ProfileStoreV1、SettingsStoreV1、SafDocumentStore
    ├── network/       # WebDavTransport、DavAccess、WebDavSyncClient
    ├── autofill/      # ZeroVaultAutofillService、AutofillAuthActivity、AutofillSessionQuery
    ├── qr/            # QrScannerActivity、QrCodeDecoder
    └── ui/            # Compose 主题、组件、ViewModel 与 13 屏
docs/                  # 架构、决策、变更、排查记录；重构蓝图在 docs/refactor/
```

## 构建与验证

前置：JDK 17+、Android SDK 37 / build-tools 37.0.0 / NDK 27.1.12297006、Rust stable 与 `cargo-ndk`、四套 Android Rust target。

```bash
# Rust 门禁
cd rust
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace

# Android JVM 单测与调试包（Windows Git Bash 示例）
cd android
JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" \
ANDROID_HOME="C:\Users\root\AppData\Local\Android\Sdk" \
./gradlew :app:testDebugUnitTest :app:assembleDebug --console=plain

# 可选：只为一个 ABI 构建以加速本地开发
./gradlew :app:assembleDebug -PzerovaultRustAbis=x86_64
```

Debug APK 输出到 `android/app/build/outputs/apk/debug/app-debug.apk`。正式发布必须配置 `ZEROVAULT_RELEASE_STORE_FILE`、`ZEROVAULT_RELEASE_STORE_PASSWORD`、`ZEROVAULT_RELEASE_KEY_ALIAS`、`ZEROVAULT_RELEASE_KEY_PASSWORD`；不配置签名环境变量时 `:app:assembleRelease` 仅产出未签名 R8 包用于本地/CI 验证（不存在 debug keystore 回退，仓库不跟踪 `debug.keystore`）。本地完整门禁：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`。GitHub Actions 的 `release-apk.yml` 使用仓库 Secrets `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`，缺任一直接失败，并校验 tag/versionName/versionCode 单调递增；可选 `ANDROID_CERT_SHA256` 做证书指纹断言。

## 文档

- [文档中心](docs/README.md)
- [重构迁移蓝图](docs/refactor/compose-rust-migration.md)
- [技术栈决策 ADR-0001](docs/decisions/0001-tech-stack-and-security-boundary.md) / [Compose+Rust 决策 ADR-0002](docs/decisions/0002-compose-rust-core.md)
- [设计系统](DESIGN.md)
- [变更日志](CHANGELOG.md)

## 许可

MIT License。
