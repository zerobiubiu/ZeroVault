# 架构文档索引

本目录维护 ZeroVault 的现状架构说明、职责边界、接口契约与变更局部性评估。旧版 React Native 架构文档保留为历史归档。

## 文档清单

| 编号 / 文件 | 类型 | 状态 | 阅读顺序 | 说明 |
| --- | --- | --- | --- | --- |
| [0002-current-architecture.md](0002-current-architecture.md) | 架构说明 | 有效 | 1 | **当前实现**：Jetpack Compose UI + Kotlin 原生系统层 + Rust `vault-core`/`vault-ffi`（UniFFI）、职责与规则权威、依赖方向、构建/签名边界与残余风险 |
| [0001-system-architecture.md](0001-system-architecture.md) | 架构说明 | 已过期（历史） | 2 | v0.7.0 及之前的 React Native + TypeScript 架构，已被 0002 替代（旧 `src/`/`tests/`/`tools/` 已清除） |

## 核心源码入口导航

| 职责单元 | 入口文件 | 说明 |
| --- | --- | --- |
| Compose UI 与 ViewModel | `../../android/app/src/main/java/com/zerovault/app/ui/` | `ZeroVaultApp.kt`、`UnlockScreen.kt`、`SourceScreen.kt`、`VaultScreens.kt`、`VaultForms.kt`、`VaultForms2.kt` 与 `ui/app/`、`ui/components/`、`ui/theme/` |
| 会话与 FFI 桥 | `../../android/app/src/main/java/com/zerovault/app/core/`、`../../rust/vault-ffi/` | `VaultSessionRepository`、`NativeCoreProvider`、UniFFI 导出与 64KB 流式接口 |
| Rust 核心引擎 | `../../rust/vault-core/` | KDBX 3.1/4.0/4.1、RustCrypto 密码学、凭据语义、合并/升级、TOTP/导入器/生成器/PSL/同步状态机 |
| 原生存档与 Keystore | `../../android/app/src/main/java/com/zerovault/app/storage/`、`security/` | `PrivateFileStore`、`ProfileStoreV1`、`SettingsStoreV1`、`SafDocumentStore`、`KeystoreVaultManager`、`SealedVaultStore` |
| 网络与同步 | `../../android/app/src/main/java/com/zerovault/app/network/`、`../../rust/vault-ffi/src/sync.rs` | `WebDavTransport`（OkHttp 分块、禁重定向/跨源）、`WebDavSyncClient` 与 Rust 分步同步 |
| 自动填充与扫码 | `../../android/app/src/main/java/com/zerovault/app/autofill/`、`qr/` | `ZeroVaultAutofillService`、`AutofillAuthActivity`、`AutofillSecurityMatcher`（Rust PSL + 签名指纹）、CameraX/ZXing 扫码 |
| 设计令牌与主题 | `../../design-tokens.json`、`../../android/tokens.gradle`、`ui/theme/` | 单一令牌源生成 Compose 主题，80 组对比度门禁 |
| 构建与发布 | `../../android/app/build.gradle`、`../../.github/workflows/` | `cargo-ndk` + `uniffi-bindgen`、R8、`verifyVersion`、正式签名 Secrets 与非 debug 证书断言 |

## 关联文档

- 运行技术栈决策：[ADR-0002](../decisions/0002-compose-rust-core.md)（替代 [ADR-0001](../decisions/0001-tech-stack-and-security-boundary.md) 的运行时路线）
- 重构迁移蓝图与验证记录：[docs/refactor/compose-rust-migration.md](../refactor/compose-rust-migration.md)
- 最新变更记录：[0020 阶段 3 Compose UI 与阶段 4 清场收口](../changes/0020-stage3-compose-ui-and-stage4-cutover.md)
- 历史排查（已过期）：[0001 Hermes 运行时排查](../troubleshooting/0001-android-release-and-hermes-runtime.md)
