# ADR 0002：Jetpack Compose + Rust Core（UniFFI）

- **状态**：已执行（2026-12-18，v0.8.0；替代 ADR-0001 的原运行技术栈路线）
- **影响范围**：Android UI、原生系统层、KDBX/密码学/业务域核心、构建与发布流水线
- **前置文档**：[ADR-0001](0001-tech-stack-and-security-boundary.md)、[重构蓝图](../refactor/compose-rust-migration.md)
- **替代文档**：替代 ADR-0001 中 React Native 运行时与 TS 核心路线；安全边界（Keystore/SAF/同步/零明文）沿用
- **生效版本**：`0.8.0`（`versionCode 12`，`com.zerovault.app`）

## 背景

v0.7.0 的 React Native 0.88 + Hermes UI 层需要维护 JS 密码学双实现与 RN 原生模块胶水；密码学/解析/合并逻辑在 JS 堆中存在明文滞留与性能上限，且 Autofill/Passkey/Keystore/SAF 系统能力被 RN 生命周期与桥接层牵制。阶段 0–1 已验证 Rust 核心的 KDBX 3.1/4.0/4.1 语义、差分基线与 UniFFI Android 编译闭环。

## 决策

1. **UI 与状态层**：全部迁移到 Android 原生 Jetpack Compose 单 Activity；按领域拆分为 Repository + ViewModel，Compose 重组路径不调用 FFI，列表只保留最小 `EntryRow` 摘要，详情/复制/自动填充分字段按需读取。
2. **核心层**：`rust/vault-core` 纯 Rust 实现 KDBX、RustCrypto 密码学、`zeroize` 会话、业务域（附件/历史/回收站/墓碑/合并/TOTP/导入器/生成器/PSL/同步状态机）；`rust/vault-ffi` 通过 UniFFI 暴露不透明 `VaultSession`、摘要 DTO、分块流与结构化错误；完整数据库树常驻 Rust 原生堆。
3. **Kotlin 原生系统层**：保留并去 RN 化的 `KeystoreVaultManager`、`SealedVaultStore`、`SafDocumentStore`、`ProfileRepository`/`ProfileStoreV1`/`SettingsStoreV1`、`WebDavTransport`/`WebDavSyncClient`、`ZeroVaultAutofillService`/`AutofillAuthActivity`、`QrScannerActivity`/`QrCodeDecoder`。私有沙盒由 Rust `std::fs` 按规范路径原子替换；外部 SAF 以 64KB 分块流桥接，不做跨 FFI `fd` 与整文件 Base64。
4. **原位兼容**：保持 `applicationId = com.zerovault.app`；原位读取旧 `profiles.json`/`settings.json`/`vaults/*.kdbx`/`sealed/*.json`/`backups/saf_*.bak.kdbx`；`profiles.json`/`settings.json` 兼容 v0 与 v1 信封，损坏文件先隔离备份并 fail-closed；Keystore `zv_bio_*` v1/v2 与 `zv_dev_*` 别名语义不变；0ms KDF 缓存指纹算法与旧 TS 对齐。
5. **构建与发布**：Gradle 9.4.1/AGP 9.2.1 + Kotlin 2.2.0 + Compose；Rust 使用 `cargo-ndk` + `uniffi-bindgen` + Gradle Exec；Release profile 固定 `lto = true`、`opt-level = "z"`、`strip = true`、`codegen-units = 1`；CI 运行 Rust fmt/clippy/test 与 Android `verifyVersion`/`testDebugUnitTest`/`lintDebug`/`assembleRelease`（未配置签名时产出未签名 R8 包）；无 `debug.keystore` 回退且已从 Git/忽略例外移除；tag 发布缺正式签名 Secrets 直接失败，校验 tag↔versionName 与 versionCode 单调递增，并用 `apksigner verify --print-certs` 断言非 debug 证书。

## 备选方案

- 留在 RN 做局部重构：无法根治 JS 堆明文与双密码学实现，系统生命周期仍受桥接层约束，否决。
- Flutter + Rust：引入第二套 UI 运行时与插件桥，单人维护成本高于原生 Compose，否决。
- 纯 Kotlin/JVM 无 Rust：JVM 密码学/GC 堆与多端复用不如 Rust 核心，且阶段 1 已建成 Rust 核心，否决。

## 后果与残余风险

- APK 体积显著下降（真实 arm64 过滤后的未签名 Release 4.71 MB vs 旧 universal 62.34 MB，约 -92.1%；`cargoBuildRust` 先清空输出目录，`ndk.abiFilters` 限制所有原生库 ABI），旧 RN/BouncyCastle/TS 工具链与公开 `debug.keystore` 已清除。
- 同模拟器 `am start -W` 实测新版 Release 冷启动 540–637 ms，旧 v0.7.0 为 390–509 ms（慢约 150 ms）；后续需做启动剖析优化，当前不宣称性能对标达标。
- 旧 RN APK 无法读取迁移后的 v1 `profiles.json`/`settings.json`，属接受单向升级；历史 debug 签名包升级正式签名包需卸载重装（发布公告注明）。
- F10/F11/F15 外部 KeePassXC/KeePass 样本仍 `external-pending`；真实浏览器/输入法 Autofill 端到端、StrongBox/TEE 真机生物识别、外部云盘 SAF Provider 与 13 屏全量旋转/进程回收矩阵需真机环境补测。
