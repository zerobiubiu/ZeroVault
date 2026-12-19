# 0018 — 阶段 1 Rust Core（vault-core / vault-ffi）与 UniFFI 管线

- **状态**：已执行（阶段 1 已验收，2026-12-18）
- **影响范围**：`rust/`（新增 Cargo workspace：`vault-core`、`vault-ffi`、`uniffi-bindgen`、`Cargo.lock`）、`android/app/build.gradle`、`.gitignore`、`tools/fixtures/`、`docs/refactor/`
- **前置文档**：[0017-ui-ux-polish-autofill-sync-and-feature-expansion.md](0017-ui-ux-polish-autofill-sync-and-feature-expansion.md)、[compose-rust-migration.md](../refactor/compose-rust-migration.md)
- **替代文档**：无
- **生效版本**：开发阶段（`0.7.0` 未递增；未改变已发布 Android 行为）

---

## 1. 背景

按已验收的架构重构蓝图执行阶段 1：在不改动现有 `src/` 与 `android/` 业务逻辑的前提下，建立纯 Rust 密码库核心与 UniFFI Android 桥接层，并用旧 TS 引擎作为差分语义基准，修复旧引擎已知 KDBX 缺陷，接通 Gradle 交叉编译闭环。

阶段 0 已确认 `intentional-divergences.json` 的 D01–D07 无冲突并标记 `accepted-for-stage-1`；阶段 1 完成后等待负责人验收，不进入阶段 2。

---

## 2. 方案与实施

- **Rust workspace**：`rust/Cargo.toml` 统一 release profile（`lto=true`、`opt-level="z"`、`strip=true`、`codegen-units=1`、`panic="abort"`），锁定 `Cargo.lock`；`vault-core` 零 Android/JNI 依赖，可在未来复用于桌面/iOS。
- **`vault-core`**：KDBX 3.1/4.0/4.1 完整读写与序列化；AES-256-CBC / ChaCha20 / Twofish-CBC；AES-KDF / Argon2d/id（v0x10/v0x13）；gzip/none；Salsa20/ChaCha20 内层流；凭据语义（`password: None` vs `Some("")`、XML KeyFile v1/v2、32B 原始、64B Hex、0 字节二进制）；UUID 索引、分组/条目 CRUD、附件/历史/回收站/`<DeletedObjects>` 墓碑、`{REF:...}` 防循环、搜索索引、多端合并、KDBX 3.1→4.1 升级、TOTP/Steam/Google 迁移码、Bitwarden/Chrome CSV/KeePass XML 导入器（防 XXE）、密码/词组/PIN 生成器与强度评估、标准 `psl` 域名匹配、WebDAV URL/ETag/条件写/同步状态机。
- **缺陷修复**：F7（仅附件变更合并、远端组墓碑、组元数据、非 String/History/CustomData）、F8（永久删除/清空回收站回收 KDBX4 孤儿 `binaries4`）、F9（3.1→4.1 升级重映射 History 附件 Ref）、F10/F14（保留未知外层头字段、VariantDictionary 扩展容错、64 MiB 上限、KDF 参数边界、极大时间戳受控错误）、F11（索引与近线性合并）。
- **内存安全**：`zeroize` 擦除主密码/派生密钥/凭据/会话秘密，`lock()` 立即清空并拒绝后续并发访问；受保护字段不进入摘要 DTO；`computeKdfFingerprint` 与旧 TS 逐字节对齐以保持 0ms 生物识别缓存兼容。
- **`vault-ffi`**：UniFFI `Object` 不透明 `VaultSession`；列表/搜索只返回最小无密摘要；按需单字段读取、TOTP、附件 64KB 分块、Autofill/未来 Passkey 共用的 `query_entries`；解锁耗时诊断；`save_to_private` 组件级路径校验 + 同目录临时文件 + `sync_all` + 原子 rename；外部 SAF `begin_external_unlock`/`begin_external_save` 64KB 分块流（单块与总量限制、中止/完成后清零）；统一结构化 `FfiError`（`detail` 字段避免与 Kotlin `Throwable.message` 冲突）。
- **Gradle 管线**：`android/app/build.gradle` 增加 `cargoBuildRust`（`cargo-ndk`，4 ABI，`-PzerovaultRustAbis` 可覆盖）、`cargoBuildRustHost`、`generateUniffiBindings` 三个 `Exec` 任务；`preBuild` 接入；生成 Kotlin 加入源集、`.so` 加入 `jniLibs`；引入 `net.java.dev.jna:jna:5.15.0@aar`。未修改任何现有 `src/` 或 `android/` 业务逻辑文件。

---

## 3. 文件清单

- 新增：`rust/Cargo.toml`、`rust/Cargo.lock`、`rust/vault-core/**`、`rust/vault-ffi/**`、`rust/uniffi-bindgen/**`、`tools/fixtures/verify-kdf-fingerprints.mts`、`tools/fixtures/verify-ts-interop.mts`、`docs/refactor/**`、`docs/changes/0018-stage1-rust-core-and-uniffi.md`。
- 修改：`android/app/build.gradle`（仅构建管线与 JNA 依赖）、`.gitignore`（`rust/target/` 与阶段 0 合成夹具精准例外）、`docs/README.md`、`docs/changes/README.md`。
- 未改动：`src/**`、`android/app/src/main/**` 现有业务代码与资源；未递增版本号或修改 `CHANGELOG.md`。

---

## 4. 执行验证记录

- **执行环境**：Windows（Git Bash）；`rustc/cargo 1.99.1`，经项目负责人同意安装 `cargo-ndk 4.1.2` 与 Android targets（`aarch64-linux-android`、`armv7-linux-androideabi`、`i686-linux-android`、`x86_64-linux-android`）；Android NDK `27.1.12297006`、Gradle 9.4.1、AGP 9.2.1、Kotlin 2.2.0；Bun 1.4.5 / TypeScript 6.0.3 / Vitest 5.1.1。
- **验证命令与实际输出**：
  1. `cd rust && cargo fmt --all -- --check` → 通过（无 diff）。
  2. `cd rust && cargo clippy --workspace --all-targets -- -D warnings` → 0 警告，exit 0。
  3. `cd rust && cargo test --workspace` → 全绿 28/28：`domain.rs` 9、`fixtures.rs` 6（F01–F09 语义基线、F12a–d、F14a–h、KDF 缓存命中/回退、F10/F11/F15 `external-pending` 显式提醒测试）、`safety_ops.rs` 6、`scale.rs` 1（运行时生成 F13 1200 条目）、`vault-ffi/tests/ffi_session.rs` 6（F01 FFI、按需字段/附件分块、路径校验/原子写、外部流、并发锁定）。
  4. `bun run verify:all` → 版本 `0.7.0` 通过；设计令牌 80 组对比度最低 `5.37:1` 通过；`tsc --noEmit` 通过；Vitest `9 passed (9)` / `44 passed (44)`。
  5. `bun tools/fixtures/verify-kdf-fingerprints.mts` → `KDF fingerprint + transformedKey 差分一致：9/9（指纹与 32B 派生键逐字节相同）`。
  6. `bun tools/fixtures/verify-ts-interop.mts` → F01–F09 共 9 份 Rust 写出 `.kdbx` 经旧 TS 引擎 `loadVault` 打开，语义 `diff = 0`。
  7. Android（`android/` 目录，命令级 `JAVA_HOME`/`ANDROID_HOME`）`gradlew.bat :app:compileDebugKotlin --console=plain` → `cargo-ndk` 四 ABI release 编译成功，UniFFI 生成 4135 行 Kotlin 绑定并实际通过 Kotlin 编译，`BUILD SUCCESSFUL`（完整 3m 8s；删除 Kotlin 输出后复跑 `BUILD SUCCESSFUL in 19s`）。产物：`arm64-v8a` 1,429,960 B、`armeabi-v7a` 1,047,712 B、`x86` 1,752,476 B、`x86_64` 1,718,288 B（均 stripped ELF）。
- **验证结论**：阶段 1 门禁通过，等待负责人验收。
- **已知限制**：F10/F11（Twofish 外部夹具）与 F15（独立 KeePass/KeePassXC 互操作样本）仍为 `external-pending`，由 `tests/fixtures.rs::external_pending_samples_are_explicitly_tracked` 显式断言并提醒，未伪造；外部样本补齐后按 `rust/vault-core/tests/fixtures/kdbx/external/README.md` 登记验证并同步更新该测试/manifest。Android 侧本阶段仅验证 `.so` 交叉编译与 Kotlin 绑定编译，运行期接入在阶段 2 验证。

---

## 5. 后续验证建议

1. 补齐 `external/` 的 F10/F11/F15 样本，并同时通过旧 Kotlin/BouncyCastle 路径与 Rust 互操作验证。
2. 阶段 2 将 `VaultSession` 接入原生 Kotlin 存储/自动填充层后，在模拟器/真机验证解锁、按需字段读取、附件分块、锁库并行安全与旧私有数据原位读取。
3. 继续遵循阶段门禁：阶段 1 负责人验收确认后，才更新蓝图 §0 并开始阶段 2。
