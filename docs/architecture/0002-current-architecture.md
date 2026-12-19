# 0002 - ZeroVault 当前系统架构（Jetpack Compose + Rust Core）

- **状态**：有效
- **影响范围**：全项目（`rust/`、`android/`、`docs/`、CI/发布）
- **前置文档**：[0001 系统架构与十步规划（已过期）](0001-system-architecture.md)、[ADR-0002](../decisions/0002-compose-rust-core.md)
- **替代文档**：替代 `0001-system-architecture.md` 的现状描述
- **生效版本**：`0.8.0`（`versionCode 12`，`com.zerovault.app`）

## 1. 系统范围

ZeroVault 是面向 Android 的标准 KeePass（`.kdbx`）密码管理器，采用 **Android Jetpack Compose（单 Activity）+ Kotlin 原生系统层 + Rust `vault-core`/`vault-ffi`（UniFFI）**。应用保持 `applicationId = com.zerovault.app`，原位兼容旧版私有文件、Keystore v1/v2 封装与 SAF 持久化 URI。

### 外部边界

- **Android 系统**：`AutofillService`（API 26+，含 API 30+ Inline Suggestions）、`CredentialProviderService` 预留的 `AutofillSessionQuery` 边界、`androidx.biometric` Class 3 `BiometricPrompt`、`Android Keystore`（StrongBox 优先，TEE 回退）、`SAF/DocumentProvider`、`ClipboardManager`、`WindowManager.FLAG_SECURE`。
- **WebDAV 服务端**：远程 `.kdbx` 密文与远程密钥；传输由 Kotlin OkHttp 完成（禁重定向、跨源拦截、TLS 1.2/1.3、显式局域网 HTTP 开关）。
- **本地文件**：应用私有目录 `filesDir/zerovault/`（`profiles.json`、`settings.json`、`vaults/<id>.kdbx`、`sealed/*.json`、`backups/`、`corrupt/`）；外部用户文件通过 SAF `content://` 持久授权访问。

## 2. 分层与职责

```mermaid
flowchart TD
    UI["Compose UI + ViewModel\nandroid/.../ui"] --> SYS["Kotlin 原生系统层\ncore / security / storage / network / autofill / qr"]
    SYS --> FFI["Rust UniFFI 桥\nrust/vault-ffi"]
    FFI --> CORE["Rust 核心\nrust/vault-core"]
    CORE --> FS["私有沙盒 std::fs 原子替换"]
    SYS --> SAF["外部 SAF 64KB 分块流"]
    SYS --> DAV["WebDAV OkHttp 传输"]
    FFI --> SYS
```

| 层 | 目录/入口 | 职责 | 不变量 |
| --- | --- | --- | --- |
| UI / 状态 | `android/app/src/main/java/com/zerovault/app/ui/`（`ZeroVaultApp.kt`、`UnlockScreen.kt`、`SourceScreen.kt`、`VaultScreens.kt`、`VaultForms.kt`、`VaultForms2.kt`） | 13 屏渲染、主题令牌（`design-tokens.json` → `android/tokens.gradle` → 生成 Compose 令牌）、`ProfilesViewModel` / `VaultGateway` / `OpenVault` 与各领域 ViewModel | 列表只保存 `EntryRow` 摘要；Composable 重组路径不调用 FFI；敏感字段按需读取并限时显示；`OpenVault` 单写事务经 `writer` 互斥 |
| 核心桥 | `rust/vault-ffi/src/` | UniFFI 粗粒度本地 RPC：不透明 `VaultSession`、摘要 DTO、按需字段/分块附件、外部流式解锁/保存、WebDAV 分步同步、冲突标题差异、PSL 匹配 | 不向 Kotlin/JVM 暴露整库明文树；分块上限 64KB、整库上限 64MiB；锁库后统一 `Locked` 错误 |
| 领域核心 | `rust/vault-core/src/` | KDBX 3.1/4.0/4.1 读写（AES-256-CBC、ChaCha20、Twofish-CBC；AES-KDF、Argon2d/id；gzip/none；Salsa20/ChaCha20 内层流）；凭据语义；CRUD/分组/自定义字段/附件/历史/回收站/墓碑/`{REF:...}`；多端合并；升级；TOTP/Steam；Bitwarden/Chrome/KeePass 导入；生成器；PSL；同步状态机；索引与搜索 | RustCrypto 标准 crate + `zeroize`/`secrecy`；主密码/派生密钥/受保护字段与会话秘密擦除；`password: null` 与 `""` 严格区分；未知头/VD 容错与资源上限校验；无静默回退 |
| 会话与存储 | `core/VaultSessionRepository.kt`、`core/NativeCoreProvider.kt`、`storage/PrivateFileStore.kt`、`storage/ProfileStoreV1.kt`、`storage/SettingsStoreV1.kt`、`storage/ProfileRepository.kt`、`storage/SafDocumentStore.kt` | 会话票据/锁库代次、原生自动锁库、`profiles.json`/`settings.json` v0/v1 迁移与损坏隔离、私有沙盒路径规范化与原子写、外部 SAF 分块与写前备份 | 损坏文件先隔离备份再抛错；未知高版本 fail-closed；SAF 写前备份失败中止写入；锁库/熄屏/超时立即擦除 Rust 会话并清除 Autofill 快照 |
| 安全 | `security/KeystoreVaultManager.kt`、`KeystoreAliasPolicy.kt`、`KeystoreEnvelope.kt`、`storage/ClipboardGuard.kt`、`storage/AndroidScreenOffLockGuard.kt`、`storage/NativeSessionAutoLockController.kt` | StrongBox/TEE 生物识别封包、旧 `zv_bio_*` v1/v2 与 `zv_dev_*` 别名、剪贴板代次与敏感标记、熄屏/后台锁库 | 敏感密文经硬件 Keystore 加密；生物特征变更失效；剪贴板 `EXTRA_IS_SENSITIVE` 与后台定时清除 |
| 网络/同步 | `network/WebDavTransport.kt`、`network/WebDavSyncClient.kt`、`network/DavAccess.kt`、`rust/vault-ffi/src/sync.rs` | 64KB 分块流式 WebDAV 请求/响应、禁重定向与跨源、强 ETag/内容哈希冲突检测、三方操作状态机 | 远端变化不得静默覆盖；冲突须用户显式选择本地/远端/另存/智能合并 |
| 系统入口 | `MainApplication.kt`、`MainActivity.kt`、`autofill/`、`qr/` | `FLAG_SECURE` 与生命周期、Compose 宿主、原生 Autofill Service/认证 Activity、CameraX+ZXing 扫码 | 锁态 Autofill 直接进入原生解锁 UI，不启动 Compose 主界面；隐藏/后退/锁屏按安全栈处理 |

## 3. 规则权威归属

| 规则域 | 权威实现 | 主要验证 |
| --- | --- | --- |
| KDBX 协议/密码学/凭据语义 | `rust/vault-core/src/{kdbx,crypto,credentials}.rs` | `rust/vault-core/tests/{fixtures,safety_ops}.rs` |
| 合并/升级/附件/历史 | `rust/vault-core/src/{merge,vault}.rs` | `fixtures.rs`、`scale.rs` |
| TOTP/导入器/生成器/PSL | `rust/vault-core/src/{totp,importers,generator,psl}.rs` | `domain.rs`、`safety_ops.rs` |
| WebDAV 冲突/同步状态机 | `rust/vault-ffi/src/sync.rs`、`rust/vault-core/src/sync.rs` | `ffi_session.rs`、`sync_session.rs`、`WebDavSyncClientTest` |
| 私有存储/迁移/Keystore | `android/.../storage/{PrivateFileStore,ProfileStoreV1,SettingsStoreV1,ProfileRepository,SafDocumentStore}.kt`、`security/` | `ProfileStoreV1Test`、`SealedVaultStoreTest`、`SafDocumentStoreTest`、`Stage2NativeInstrumentedTest` |
| Autofill/剪贴板/自动锁库 | `autofill/*`、`storage/{ClipboardGuard,ScreenOffLockController}.kt` | `AutofillStage2Test`、`ClipboardGuardAndScreenOffTest`、仪器化测试 |
| 设计令牌/对比度 | `design-tokens.json` → `android/tokens.gradle` | `ContrastTokenTest`（80 组 WCAG AA） |
| 构建/版本/发布门禁 | `android/app/build.gradle`（`verifyVersion`、签名环境变量）、`.github/workflows/*.yml` | `verifyVersion`、CI workflow、`apksigner verify --print-certs` |

## 4. 依赖方向与变更局部性

依赖方向严格单向：`ui` → `ui/app`（`VaultGateway`/`OpenVault`）→ `core` / `storage` / `security` / `network` / `autofill` / `qr` → `uniffi.vault_ffi` → `vault-ffi` → `vault-core`；`vault-core` 不依赖 Android/JNI、Kotlin 或 FFI。

| 典型变更 | 影响范围 |
| --- | --- |
| 调整 KDBX 解析/密码学/合并语义 | `rust/vault-core` 对应模块 + Rust 测试/夹具；Kotlin UI 不改 |
| 新增 FFI 字段/操作 | `rust/vault-ffi` + 测试 + 生成的 UniFFI Kotlin 绑定 + 对应 `ui`/`storage` 调用点 |
| 修改解锁/锁库/生物识别 | `core/VaultSessionRepository`、`security/`、`storage/ProfileRepository` 与对应单测/仪器化测试 |
| 修改 SAF/WebDAV 传输或冲突策略 | `storage/SafDocumentStore`、`network/*`、`vault-ffi/src/sync.rs` 及同步测试 |
| 修改 UI 屏幕/令牌 | `ui/` + `design-tokens.json`（经 `android/tokens.gradle`）+ 单一 `ContrastTokenTest`；不波及 Rust/存储 |

## 5. 构建与发布边界

- Gradle 9.4.1 / AGP 9.2.1 / Kotlin 2.2.0 / Compose；`cargo-ndk` + `uniffi-bindgen` Gradle `Exec` 任务生成 Android 4 ABI `.so` 与 Kotlin 绑定。
- Release 签名只从环境变量 `ZEROVAULT_RELEASE_STORE_FILE` / `STORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` 注入；未配置时 Release 产物为未签名包（用于本地/CI R8 验证），**不再存在 debug keystore 回退**；GitHub tag 发布缺任一 Secrets 直接失败，并以 `apksigner verify --print-certs` 断言非 `CN=Android Debug`（可选 `ANDROID_CERT_SHA256` 精确匹配）。
- 版本单一事实来源：`android/app/build.gradle` 的 `versionName`/`versionCode`，由 `:app:verifyVersion` 校验存在对应 `CHANGELOG.md` 版本标题；发布工作流额外校验 `versionCode` 相对历史 tag 单调递增。

## 6. 已知残余边界

- 外部互操作样本 F10/F11/F15（Twofish、KeePassXC/KeePass 独立客户端）仍为 `external-pending`。
- 系统级真实浏览器/输入法 Autofill 回填、StrongBox/TEE 真机生物识别、外部云盘 SAF Provider、13 屏逐屏旋转/深浅色/进程回收与大库真机滚动帧率需真机环境补测。
- 旧 RN 历史文档与排查记录保留为已过期/历史参考，不代表当前实现。
