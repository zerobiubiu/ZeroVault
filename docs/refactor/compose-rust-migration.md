# ZeroVault 架构重构蓝图：Jetpack Compose + Rust Core (UniFFI)

- **状态**：有效（阶段 0/1 已验收；阶段 2 已实现且自动门禁通过，系统级 Autofill 真机回填与覆盖安装矩阵待环境补测；阶段 3/4 已执行完成，见 §12–§13）
- **影响范围**：全仓架构、`android/`、`rust/`、`src/`、应用私有存储、Android Keystore/SAF、CI 与 Release 发布
- **前置文档**：[系统架构与十步规划](../architecture/0001-system-architecture.md)、[技术栈与安全边界决策](../decisions/0001-tech-stack-and-security-boundary.md)、[Compose + Rust 技术栈决策 ADR-0002](../decisions/0002-compose-rust-core.md)
- **替代文档**：[ADR-0002 Compose + Rust Core 与 UniFFI 核心决策](../decisions/0002-compose-rust-core.md)（替代 ADR-0001 的运行时路线）
- **生效版本**：基线 `0.7.0`（`versionCode 11`，`com.zerovault.app`）→ `0.8.0`（`versionCode 12`）
- **硬约束**：`applicationId` 保持 `com.zerovault.app`；阶段 0–3 保留的旧 TS 基线在阶段 4 清场中删除（合成夹具已入库 `rust/vault-core/tests/fixtures/kdbx/`）

> **当前活动项**：阶段 3（13 屏 Compose UI）与阶段 4（清场、R8/ABI、CI/签名门禁、文档同步）已执行，详见 §12–§13。剩余限制：真实浏览器/输入法宿主上的系统 Autofill 实机回填、`external/` 的 F10/F11/F15 外部样本、GitHub 正式签名 Secrets 与真实设备/真机覆盖安装矩阵需在具备环境后补测；不伪造验证结果。

---

## 0. 进度清单（每次阶段开始前先更新本节）

> 更新约定：任何阶段开始前，先修改本表状态与"当前活动项"；阶段门禁全部通过并经项目负责人确认后，才可进入下一阶段并更新对应行。验证记录只能填写实际执行过的命令与输出。

| 阶段 | 状态 | 阶段目标 | 验收门禁 | 当前记录 |
|---|---|---|---|---|
| **阶段 0**：基线冻结、差分语料库与蓝图 | **已验收（封板）** | 只读核查私有 JSON/Keystore/签名/13 屏；产出本蓝图；生成确定性 KDBX 基准语料库 | 蓝图文档 + 基准语料库 + 外部 KeePassXC 样本入口；经项目负责人确认 | 已验收封板：本文件、导出脚本、F01–F09/F12/F14 合成夹具与语义基准、manifest、差异清单、`external/` 入口已确认；`bun run check` 通过、`bun run test` 44/44 通过、两次导出全部文件 SHA-256 一致（见 §7.6） |
| **阶段 1**：Rust `vault-core` + `vault-ffi` + UniFFI 管线 | **已验收（封板）** | Cargo workspace、KDBX/安全/业务域全量 Rust 化、修复 KDBX 缺陷、UniFFI 绑定 | `cargo clippy --workspace --all-targets -- -D warnings` 0 警告；`cargo test --workspace` 全绿；语料语义 diff = 0；Rust 写出的 `.kdbx` 可被旧 TS 引擎打开（Twofish 例外按 §9 决定） | 1A/1B/1C 已实现并实跑门禁：`cargo fmt --check`、clippy 0 警告、`cargo test --workspace` 28/28 通过；KDF 指纹差分 9/9、Rust→旧 TS 互操作 F01–F09 diff=0；`cargo-ndk` 4 ABI `.so` 与 4135 行 UniFFI Kotlin 绑定通过 Gradle `:app:compileDebugKotlin`；`bun run verify:all` 通过；**项目负责人阶段 1 验收通过（2026-12-18）**（详见 §10） |
| **阶段 2**：Kotlin 原生化、系统层解耦与原位继承 PoC | **验证通过（待负责人验收）** | 剥离 RN 胶水；`KeystoreVaultManager`/`SafDocumentStore`/Autofill/WebDAV/QR；旧数据与 Keystore v1/v2 原位兼容与版本化迁移；P0/P1 系统缺陷修复 | `./gradlew testDebugUnitTest` 全绿；锁态 Autofill 不启动任何 RN 组件可直接原生解锁回填；旧私有数据与 Keystore 信封原位读取通过 | 自动测试通过（当前 JVM 52/52、仪器化 7/7、Rust 34/34）；独立包名宿主完成系统 Autofill 端到端：锁态弹出「解锁 ZeroVault」→ 原生 AuthActivity 解锁（未启动 MainActivity）→ 候选「AutofillDemo / autofill-user」→ 宿主用户名/密码真实填入；另修复解锁响应误用 response 级认证隐藏候选 dataset；详见 §11/§13 与 `docs/changes/0020` |
| **阶段 3**：Jetpack Compose UI 全量重构 | 已实现（自动门禁通过，待逐屏验收） | 13 屏 + 17 组件 + 设计令牌 + 分层 ViewModel 全面替代 `VaultCoordinator` | 13 屏功能对齐清单全部打勾；旋转/深浅色/进程回收健壮；1000+ 条目滑动无掉帧且无 FFI 重组调用 | 13 屏与 ViewModel 已落地为 Compose 源码；`:app:compileDebugKotlin`、`:app:testDebugUnitTest` 52/52、`:app:connectedDebugAndroidTest` 7/7、Debug 安装真机创建/解锁/主页冒烟通过；逐屏人工矩阵未完成，千条性能以 Rust `scale.rs` 1 例覆盖（详见 §12） |
| **阶段 4**：彻底清场、包体瘦身与全量验收 | 已执行（待负责人验收） | 删除 RN/JS/TS/Metro/Babel/node_modules、`argon2_jni.c` 旧密码学与 BouncyCastle；收紧 R8/ABI；CI 更新 | Rust + Android 全套 CI 通过；输出重构前后 APK 体积、冷启动、解密耗时对比报告；相关文档/规则完成同步 | 已删除全部 RN/JS/TS/C 旧代码与 BouncyCastle、`debug.keystore` 及 release debug 回退；`assembleRelease` R8 通过，arm64 未签名 APK 4,937,403 B（旧 universal 62,342,375 B，约 -92.1%）；CI/Release 增加 `verifyVersion`、`lintDebug`、unsigned R8、强制正式签名与版本码单调检查；冷启动实测同模拟器旧 390–509 ms / 新 540–637 ms；见 §13 |

**阶段 0 子清单**

- [x] 只读核查 `profiles.json` / `settings.json` / `sealed/*.json` 完整结构（§4）
- [x] 只读核查现有 Keystore v1/v2 别名与信封格式（§4.4–§4.5）
- [x] 只读核查签名配置与 `.github/workflows/release-apk.yml`（§5）
- [x] 只读盘点 13 个页面、17 个组件与导航/路由映射（§3）
- [x] 核查基准夹具导出可行性、TS 引擎限制与仓库缺口（§7）
- [x] 输出本蓝图文档与索引（§0–§9）
- [x] 执行基准夹具导出脚本，生成 F01–F09/F12/F14 合成夹具、语义基准 JSON、manifest、`intentional-divergences.json` 草案与 `external/` 说明（按项目负责人确认的 §9 决策执行）
- [x] 阶段 0 验收确认（项目负责人已验收封板，进入阶段 1）

**阶段 1 子清单**

- [x] 里程碑 1A：搭建 `rust/` Cargo workspace（`vault-core` / `vault-ffi` / `uniffi-bindgen` + `Cargo.lock`），实现 KDBX 3.1/4.0/4.1 加解密、KDF、凭据与压缩/受保护流，修复 F10/F14
- [x] 里程碑 1B：实现业务域内核（索引、CRUD、附件/历史/回收站/墓碑、`{REF:...}`、搜索、多端合并、升级、TOTP/Steam、导入器、生成器、PSL、WebDAV 同步），修复 F7/F8/F9/F11
- [x] 里程碑 1C：完成 UniFFI 粗粒度本地 RPC 契约、私有路径原子写、外部 64KB 分块流与 Gradle `Exec` 管线接入（`cargo-ndk` 4 ABI + Kotlin 绑定编译）
- [x] 阶段 1 门禁实跑（见 §10；`cargo fmt --check`、clippy 0 警告、`cargo test --workspace` 28/28、KDF 差分 9/9、TS 互操作 9/9 diff=0、Android `.so` 与 Kotlin 编译通过）
- [x] 阶段 1 验收确认（项目负责人已验收通过，2026-12-18 进入阶段 2）

**阶段 2 子清单**

- [x] 原生会话层：`VaultSessionRepository`/`SessionHolder` 接入 UniFFI `VaultSession`，互斥锁定、进程/锁屏/后台超时原生锁库与旧 RN 壳兼容边界
- [x] `KeystoreVaultManager`：去 RN 胶水，保留 StrongBox/TEE、`zv_bio_*` v1/v2 别名与 AAD、`zv_dev_*` 语义并修复别名清理竞态
- [x] `SafDocumentStore` + 控制器：私有沙盒路径校验与 Rust 原子写；外部 SAF 64KB 分块流、写前备份失败中止；修复剪贴板代次竞态与 `screenOffLockedFlag` 残留
- [x] `ProfileStoreV1` + schemaVersion 迁移：原位兼容 `profiles.json` v0/v1、`settings.json`、`sealed/*.json`；损坏隔离备份禁止静默回退；自定义受信任浏览器指纹 fail-closed
- [x] Autofill 原生化：`supportsInlineSuggestions`、标准 PSL 接入、签名指纹校验、后台直连 Rust 查询、废弃 60ms 全量快照、原生解锁 Activity、预留 Passkey `SessionQuery`
- [x] `WebDavTransport`（Kotlin OkHttp 64KB 分块 + 禁重定向/跨源 + 强 ETag 边界）、`WebDavSyncClient` Rust 分步同步会话与 QR 内存/旋转优化接入
- [x] 原位继承 PoC 与 Kotlin 单测：旧私有数据/Keystore 信封/SAF 持久 URI 读取；模拟器验证锁态 Autofill 不启动 RN 组件
- [x] 系统级 Autofill 端到端验证（独立包名宿主 `com.example.zvhost`：系统候选「解锁 ZeroVault」→ 原生 AuthActivity 解锁（未启动 MainActivity）→ 候选行「AutofillDemo / autofill-user」→ 宿主用户名/密码真实填入；修复 unlocked FillResponse 误设 response 级 authentication 隐藏 dataset）
- [x] 阶段 2 门禁实跑与文档记录（自动门禁与系统级回填均已实跑；待项目负责人验收）

**阶段 3 切片清单（编译、单测、界面冒烟均通过后勾选）**

- [x] 3.1 档案、建库、来源、解锁与锁库（Compose 实现 + Debug 设备创建/解锁冒烟）
- [x] 3.2 密码库列表、分组、搜索、回收站、实时 2FA（实现 + 编译/单测通过 + 模拟器冒烟：搜索命中/无结果、分组创建与归属、回收站移入/恢复、实时 TOTP 码）
- [x] 3.3 详情、敏感复制、附件、历史（实现 + 编译/单测通过；详情/受保护字段/历史揭示/大字/附件选择-保存-文本预览实机冒烟；AndroidClipboardPort 在前台 Activity 仪器化验证 API 33+ EXTRA_IS_SENSITIVE 与清除通过）
- [x] 3.4 编辑、生成器、扫码、迁移码（编辑器新增/编辑/清空密码与2FA/自定义字段/附件、生成器三模式冒烟通过；`QrCodeDecoder.decodeImageUri` 缺陷修复并由 `QrImageDecodeInstrumentedTest` 验证 content URI 解码；Google 迁移码多账户解析由 Rust `domain.rs` 测试覆盖；ATD DocumentsUI 相册 `image/*` 过滤与 headless 相机为环境限制）
- [x] 3.5 来源与冲突、导入、设置、改密、加密、诊断、大字（本地/WebDAV 来源页、设置页、改密并重启新密码解锁、加密页与 ChaCha20 切换重启解锁、诊断页、CSV 导入 1 条、1,352 B KDBX 导出、全屏大字均实机验证；ConflictScreen 真实冲突端到端已验证（本机 10.0.2.2 mock WebDAV：拉取冲突→差异摘要→智能合并→状态 clean→服务端 PUT 更新））
- [x] 综合验收：13 屏逐屏均已渲染冒烟（Unlock/Source/Home/Detail/Editor/Generator/Settings/Group/Conflict/ChangePassword/Crypto/Diagnostics/Large），旋转横屏 Master-Detail、深色模式切换、进程回收后重新解锁、1000 条目大库解锁并 6 次滑动无崩溃；ATD `gfxinfo` 无帧数据，千条性能以 Rust `scale.rs` 1200 条目测试为量化依据，不虚报帧率

---

## 1. 重构总目标与不可变边界

### 1.1 总目标

- 迁移至 **Android 原生 Jetpack Compose + Rust 核心库（`rust/vault-core` + `rust/vault-ffi`，UniFFI 绑定）**。
- 最终彻底移除 React Native、Hermes、JS 密码学双实现、自研 `argon2_jni.c` 与 `org.bouncycastle:bcprov-jdk18on`。
- 执行顺序固定为：**先建基线 → 后替核心 → 再换 UI → 最后清场**。

### 1.2 不可变边界（全阶段生效）

1. **身份不变**：`applicationId = "com.zerovault.app"`、`namespace = "com.zerovault.app"` 不得改变（`android/app/build.gradle:81-87`）；覆盖升级必须使用同一签名证书，否则 Android 拒绝升级并导致 UID 变化，Keystore 别名、私有目录与 SAF 持久化授权全部丢失。
2. **旧数据原位兼容**：必须原位读取旧版 `filesDir/zerovault/` 下 `profiles.json`、`settings.json`、`vaults/<id>.kdbx`、`sealed/<id>.bio.json`、`sealed/<id>.webdav.json`、`sealed/<id>.rkey.json`、`backups/saf_*.bak.kdbx`，不得要求用户重新配置（§4）。
3. **旧引擎作为语义参照**：阶段 4 验收通过前，`src/` 旧 TS 引擎不得删除；它同时充当 KDBX 行为差分测试的对照实现（有意修复的缺陷见 §6/§7.4）。
4. **零明文落盘**：主密码、派生密钥、远程密钥明文、WebDAV 密码不得写入任何本地文件/偏好/日志；仅允许经 Android Keystore 硬件加密封包。
5. **密码学合规**：Rust 核心全部使用经过审计的 RustCrypto 等标准 crate，禁止手写底层密码学原语；测试禁止 Mock 加密、禁止用缩水 Argon2 参数冒充生产验证、禁止跳过错误校验。
6. **UI 状态最小化**：列表与搜索仅跨界返回无密摘要 DTO；字段按需读取；禁止整库明文树进入 Kotlin/JVM 堆。
7. **安全默认值**：默认开启 `FLAG_SECURE`、Android 13+ `EXTRA_IS_SENSITIVE` 剪贴板标记、禁用备份（`allowBackup=false` + `dataExtractionRules`）。
8. **文档与门禁纪律**：每个阶段开始前更新 §0；每个阶段结束记录实际执行的命令与结果；不把未执行/失败的验证写成通过。

### 1.3 当前基线摘要（只读核查）

| 项 | 现状 | 依据 |
|---|---|---|
| 版本 / 身份 | `0.7.0` / `versionCode 11` / `com.zerovault.app` | `package.json:3`、`android/app/build.gradle:83-87` |
| 运行时代码 | 30,032 行：TS 23,894（13 屏 UI/状态 15,527；KDBX 5,549；storage 1,482；security 545；native 295）+ Kotlin 5,248 + C/C++ 890 | 只读统计（`src/`、`android/app/src/main/`） |
| 构建链 | RN 0.88.1 / React 19.3 / Hermes / `newArchEnabled=true` / 旧式 `NativeModules`；Gradle 9.4.1、AGP 9.2.1（RN 插件解析）、Kotlin 2.2.0、NDK 27.1、CMake 3.22.1；minSdk 24 / targetSdk 36 / compileSdk 37 | `package.json:30-53`、`android/build.gradle:3-8`、`android/gradle.properties:35,39` |
| 自动化测试 | JS 44 例（Vitest，node 环境）+ Kotlin 18 例（JUnit4 JVM）；**无 `androidTest` 仪器化测试**；TS 用例使用纯 JS fallback 与低 KDF 参数自环回 | `tests/`、`android/app/src/test/`、`tests/kdbx/vault.test.ts:12-16` |
| 私有状态 | 无 schema 版本；JSON 解析失败静默回退 `{}` / `[]`；本地/远程密钥与 WebDAV 密码经 Keystore 封包 | `src/storage/profile-store.ts:109-138,181-267` |
| Release APK | 文档记录 59.45 MiB（62,342,375 字节，4 ABI 通用包）；`.github/workflows/release-apk.yml` 支持 debug 签名回退 | `docs/changes/0017-ui-ux-polish-autofill-sync-and-feature-expansion.md:73`、`.github/workflows/release-apk.yml:88-117` |

---

## 2. 存量资产处置与目标工程结构

### 2.1 Kotlin 系统资产（复用并去 RN 化）

| 现有文件（行数） | 主要职责 | 目标资产 | 改造要点 |
|---|---|---|---|
| `android/.../security/BiometricKeystoreModule.kt`（643） | StrongBox/TEE AES-256-GCM、`BiometricPrompt` `CryptoObject`、v1/v2 别名与 AAD、设备密钥 | `KeystoreVaultManager` | 去 `ReactContextBaseJavaModule`/`Promise`/Base64 桥；保留全部别名/信封语义（§4.4–§4.5）；修复旧别名清理竞态与设备密钥回退删除旧键的竞态；直接收/返 `ByteArray`/流 |
| `android/.../storage/SafStorageModule.kt`（930） | SAF 选择/持久 URI、沙盒原子写、写前备份、剪贴板、FLAG_SECURE 开关、Autofill 会话桥、已安装应用、QR/URI 意图、熄屏广播 | `SafDocumentStore` + 拆分 `ClipboardGuard`、`SecureScreenController`、`ScreenOffLockController`、`InstalledAppsRepository` | 去掉 Base64 整文件接口，改 `ParcelFileDescriptor`/流式读写；外部写前备份失败必须中止写入并报错；修复剪贴板代次与 `screenOffLockedFlag` 残留；移除 `syncAutofillSession` 全量明文推送 |
| `android/.../autofill/ZeroVaultAutofillService.kt`（583）、`AutofillAuthActivity.kt`（231）、`AutofillSessionStore.kt`（294）、`AutofillSecurityMatcher.kt`（334）、`AutofillTotp.kt`（168） | 系统自动填充、锁定态认证回填、会话缓存、域名/包名匹配、TOTP | `autofill/` 原生 Kotlin 模块（直连 Rust `VaultSession`） | 脱离 `MainActivity`/RN；按需向 Rust 查询匹配摘要与字段；匹配与 PSL 下沉 Rust，浏览器包签名校验留在 Kotlin 并修复签名缺失；TOTP 计算下沉 Rust；为 Passkey 预留统一 `SessionQuery` 边界 |
| `android/.../network/WebDavNativeModule.kt`（183） | OkHttp WebDAV 传输、HTTPS/MODERN_TLS、禁重定向、方法白名单、64 MiB 上限、取消 | `WebDavTransport`（纯 Kotlin OkHttp） | 改为 64KB 分块流式请求/响应，不整包 Base64；保留方法白名单、禁重定向、TLS 策略；继续拦截跨源；ETag/同步状态机策略归 Rust |
| `android/.../qr/QrScannerActivity.kt`（549）、`QrScannerModule.kt`（130）、`QrCodeDecoder.kt`（109） | 离线 CameraX+ZXing 扫码/相册识图 | `qr/` 原生 Kotlin + Compose 或原生 Activity | 保留离线能力；复用 Y 平面缓冲、按旋转/ROI 解码、控制每帧分配；收敛 CameraX ProGuard 规则；去除 RN Promise 桥 |
| `MainActivity.kt`（124）、`MainApplication.kt`（97）、`ZeroVaultPackage.kt`（26） | RN Activity/Application/模块注册、FLAG_SECURE、生命周期 | Compose `MainActivity` + Application + `SessionHolder` | 阶段 3 替换为 Compose 单 Activity；阶段 2 先把会话前景/后台/熄屏锁定状态收归原生；移除 ReactPackage 注册 |
| `android/app/src/main/cpp/*`（890） | `argon2_jni.c` 自研 Argon2 + RN `OnLoad.cpp` | **全部删除** | 阶段 4 删除；Rust `argon2` crate 替代，不再需要 CMake/NDK C 代码 |

**保留边界**：`KeystoreVaultManager` 必须冻结旧别名/信封兼容（不能“顺手重命名”别名）。其余系统模块以“去 RN 化、流式化、与 Rust 会话直连”为改造原则。

### 2.2 Rust 接管范围（`rust/vault-core` + `rust/vault-ffi`）

- **替代清单**：`src/kdbx/**`（5,549 行）、`src/security/**`（545 行，生成器/锁库判定/Autofill 投影）、`src/storage/**` 状态机与 URL/ETag/冲突逻辑（1,482 行中纯逻辑部分）、`src/kdbx/crypto-*`、`NativeCryptoModule.kt`、`Kdbx4NativePayload.kt`、`NativeArgon2.kt`、`argon2_jni.c`、`bcprov-jdk18on`。
- **核心职责**：
  1. KDBX 3.1 / 4.0 / 4.1 解析、序列化、完整性校验：AES-256-CBC、ChaCha20、Twofish-CBC；AES-KDF、Argon2d/id（v0x10/v0x13）；gzip/none；Salsa20/ChaCha20 内层受保护流；保留未知外层头字段与 VariantDictionary 扩展容错（§6）。
  2. 凭据语义：`password: None`（无密码组件） vs `Some("")`（显式空密码组件）；XML KeyFile v1.0/v2.0（含 4 字节校验和）、32B 原始、64B Hex、任意二进制（含 0 字节）。
  3. 内存安全：`zeroize` + `secrecy` 管理主密码、派生密钥、受保护字段明文与会话秘密；解锁后的完整数据库树、UUID 索引与全文模糊搜索索引常驻 Rust 原生堆，`VaultSession::lock()` 立即擦除并封闭会话。
  4. 业务域：分组/条目 CRUD、自定义字段、附件（流式）、历史快照、回收站、`<DeletedObjects>` 墓碑、`{REF:...}`、KDBX 3.1→4.1 升级、三方/LWW 合并（修复 §6 缺陷）、TOTP/Steam 与 Google 迁移码解析、Bitwarden/CSV/KeePass XML 导入器、密码/词组/PIN 生成器、标准 PSL 域名匹配内核。
  5. 依赖策略：KDBX/加密/XML/压缩/PSL/CSV/JSON 采用经审计 crate（候选：`aes`+`cbc`、`chacha20`、`twofish`、`argon2`、`sha2`、`hmac`、`blake2`、`flate2`（纯 Rust `miniz_oxide` 后端）、`zeroize`、`secrecy`、`quick-xml` 或经评估的 XML crate、`psl`、`csv`、`serde`/`serde_json`）；通过 `Cargo.lock` + `cargo-deny`/`cargo-audit` 锁定与审计。禁止自写 BLAKE2/Argon2/AES/ChaCha/Twofish 原语。
- **FFI 边界原则**（`vault-ffi`，UniFFI）：
  - 使用不透明 `Object`（`Arc<VaultSession>`）；所有会话操作走粗粒度“本地 RPC”，禁止向 Kotlin 暴露整库明文树。
  - 解锁/会话打开后，列表与搜索只返回最小摘要 `EntrySummary`（无密码/无受保护字段）；详情/复制/自动填充时按需读取单个字段；读取结果使用最小生命周期类型，Kotlin 侧不缓存明文。
  - **I/O 边界简化（已确认）**：应用私有沙盒文件（`filesDir/zerovault/vaults/<id>.kdbx` 等）由 Kotlin 传入经 `canonicalPath` 校验的路径字符串，Rust 直接使用 `std::fs` 读写与原子替换（同目录临时文件 + `fsync` + 原子 rename），**不需要跨界传 `fd`**；Rust 必须校验路径位于应用沙盒根内并拒绝路径穿越。外部 SAF `content://` 文档统一在 Kotlin 侧通过 `ContentResolver` 按 **64KB 分块**流式读取/写入并桥接 Rust，消除非 seekable 云 Provider 的 `fd` 兼容坑与整文件 Base64 内存峰值；禁止整文件 Base64。
  - **0ms 生物识别缓存兼容（已确认）**：`vault-core` 的 KDF 参数指纹算法必须逐字节对齐旧 TS `computeKdfFingerprint`（`src/kdbx/vault.ts:113-124`）：`meta = "<type>|<rounds或空>|<iterations或空>|<memoryBytes或空>|<parallelism或空>|<version或空>|"`，`fingerprint = hex(SHA-256(UTF8(meta) || kdf.salt))`。覆盖升级后旧 `sealed/*.bio.json` 内的 `cachedKdfFingerprint` / `cachedTransformedKeyB64` 必须直接命中并跳过 KDF；仅当指纹匹配且派生键为 32 字节时使用，盐/参数变化或失配时透明回退完整 KDF（见 §8.1 验收）。
  - 锁库/超时/熄屏由 Kotlin 原生层调用 Rust `lock()`；`lock()` 与任何并发查询通过互斥状态保证，锁后调用统一返回 `Locked` 错误。
  - UniFFI 错误枚举保留旧错误语义（`InvalidFile`、`UnsupportedFormat`、`UnsupportedAlgorithm`、`InvalidCredentials`、`IntegrityFailure`、`ResourceLimit` 等），不得依赖错误文案字符串判断类别。
  - **构建管线止损（已确认）**：当前工程为 Gradle 9.4.1 + AGP 9.2.1；阶段 1 优先采用 **`cargo-ndk` + `uniffi-bindgen` + Gradle `Exec` 任务**。若尝试 Gobley Gradle 插件，仅限快速限时验证，确认不兼容立即切回 `cargo-ndk`，不得在插件适配上消耗时间；决策结果记录在本文件。Release 配置固定 `lto = true`、`opt-level = "z"`、`strip = true`、`codegen-units = 1`。

### 2.3 Compose UI/状态接管范围

- 替代 `src/app/` 全部 13 屏、17 组件、`VaultCoordinator.tsx`（2,937 行、94 成员 Context、24 `useState` + 20 `useRef`）、`RouteStack.tsx`、`theme`、`i18n`。
- 保留 `design-tokens.json` 与 `tools/generate-and-verify-tokens.mts` 的 80 组深浅色文本对比度门禁（最低 5.37:1）作为设计事实源，阶段 3 生成/同步 Compose 主题令牌；保留中英文词条体系（`zh-CN` / `en`）。
- UI 基于 **Compose Foundation + 独立 Design Token** 构建，不套用默认 Material 模板外观；维持紧凑信息密度、清晰层级、克制圆角、48dp 触控热区、Reduce Motion 降级、TalkBack 语义与无障碍。
- 架构：按领域拆分 Repository + 轻量 scoped `ViewModel` + 单向数据流 `StateFlow`（见 §3.4）；**严禁在 Composable 重组路径或 `LazyColumn` item 回调内调用 FFI**。

### 2.4 目标仓库布局（拟定）

```text
rust/
├── Cargo.toml                  # workspace，统一 release profile
├── vault-core/                 # 纯 Rust：零 Android/JNI 依赖，可未来桌面/iOS 复用
│   ├── src/{kdbx,crypto,credentials,merge,totp,importers,generator,psl,sync}/...
│   └── tests/fixtures/kdbx/    # 阶段 0/1 合成基准语料（与 Rust 测试共享；仅 synthetic-* 可入库，external/ 见 §7.5）
└── vault-ffi/                  # UniFFI 接口、错误映射、分块流式适配、生成绑定配置
android/app/src/main/java/com/zerovault/app/
├── app/                        # Application、MainActivity、SessionHolder
├── core/                       # VaultSessionRepository、FFI 生命周期封装
├── security/                   # KeystoreVaultManager
├── storage/                    # SafDocumentStore、ProfileStoreV1、SchemaMigration
├── network/                    # WebDavTransport (OkHttp)
├── autofill/                   # AutofillService / AuthActivity / Matcher / 会话查询边界
├── qr/                         # QrScannerActivity / Decoder
└── ui/                         # theme、navigation、components、screens、viewmodels
docs/refactor/compose-rust-migration.md
```

---

## 3. 13 屏功能映射与 Compose 导航/状态架构

### 3.1 当前导航与系统入口

- 主壳：`src/app/App.tsx` 三栏主 Tab `vault`（密码库）/ `generator`（生成器）/ `settings`（设置）（`App.tsx:48-52`）；`isWide = width >= 768` 时密码库 Tab 采用 Master-Detail（左 360dp 列表，右详情嵌入）（`App.tsx:104,266-330`）。
- 路由栈：`RouteStack.tsx:15-31` 定义 9 类覆盖路由：`source-setup`（参数 `initialTab`、`editProfileId`、`prefillLocalUri`）、`detail`（`entryId`）、`editor`（`entryId?`、`prefill?`）、`conflict`、`group-manager`、`large-type`（`entryId`）、`change-password`、`crypto-settings`、`diagnostics`；所有二级页与内嵌 WebDAV 目录浏览器都压栈，统一 `BackHandler`，支持 `useBackGuard`（编辑页脏状态）。
- 外部/系统入口：`.kdbx` `ACTION_VIEW`（`MainActivity.captureIntentFlags` 暂存 URI → 匹配已有 profile 或跳 `source-setup` 预填，`App.tsx:144-155`）；Autofill 搜索/挑选请求（解锁后切回密码库并重置路由，`App.tsx:157-163`）；待保存 Autofill 凭据（`pendingAutofillSave` 用于创建或更新条目，`App.tsx:285-309,339-363`）；锁库时清空非 `source-setup` 路由与选中项（`App.tsx:134-142`）。
- Compose 目标：`NavHost`/自研 `RouteStack` + `MainTab` 等价状态机；锁库 `reset()` 与 Tab 退回语义保持一致；系统 Intent 解析移到原生 Activity/`ViewModel`（不经 RN 状态）。

### 3.2 13 屏功能映射清单（Compose 验收对照）

| # | 当前文件 / 路由 | 现有功能与交互清单（必须对齐） | 数据/系统依赖 | 目标 Compose 路由 + ViewModel |
|---:|---|---|---|---|
| 1 | `UnlockScreen.tsx`（主壳，未解锁） | 首次使用三卡分流（WebDAV / 本地 `.kdbx` / 从零新建）；已配置库沉浸解锁；多库 `ProfileSwitcherSheet`（切换/设默认/新增）；启动/锁库回前台自动生物识别（`autoUnlockNonce` 防重复）；仅密钥（`password: null`）与空密码库在凭据齐备时自动直解；主密码/无密码组件勾选、WebDAV 密码、独立远程密钥 WebDAV 密码；错误提示、提交态、自动聚焦；解锁后后台预拉取/热刷新触发 | `profiles`、`defaultProfile`、`activeProfile`、`biometricCapability`、`unlockVault`、`unlockWithBiometric`、Keystore/Rust 解锁、WebDAV 预拉取 | 主壳 `UnlockRoute` + `UnlockViewModel` |
| 2 | `VaultListScreen.tsx`（主 Tab 密码库） | 顶栏标题/库切换/同步按钮/状态（冲突、离线脏、同步中）；SearchBar 即时检索（标题/用户名/URL/标签，非加密自定义字段与备注按需）；筛选：全部/收藏/2FA 实时/回收站/分组/标签，附加“仅看已过期”“仅看含附件”；排序：最近修改/标题 A–Z/创建时间 + 升降序；树形分组 BottomSheet；FlatList 虚拟化（`removeClippedSubviews`、分批渲染）；WebDAV 下拉刷新 `RefreshControl`；收藏/收藏取消；TOTP 实时行（`TotpCard compact`）；长按快捷动作（编辑/克隆/收藏/删除/进入批量选择）；批量移动/删除/回收站永久删除；FAB 新建；空状态与首次创建引导；Autofill 待保存项的新建/更新提示；Autofill 挑选模式标识；宽屏选中条目 | `entries`（仅摘要）、`groups`、`vaultMeta`、`securityPrefs.readOnlyMode`、`backgroundSyncing`、`syncMeta`、`copySensitive`、`batchMove/Delete`、`deleteEntry/restoreEntry/emptyRecycleBin`、`computeTotp`、`toggleFavoriteEntry`、`cloneEntry` | `VaultListRoute` + `VaultListViewModel`（检索/排序/分组/分页可在 Rust 或 ViewModel 计算） |
| 3 | `EntryDetailScreen.tsx`（路由 `detail`，移动端压栈 / 宽屏嵌入） | 只读模式徽标；返回/编辑/收藏/恢复回收站条目/删除（移入回收站或永久删除 + ConfirmSheet）；密码明文 20 秒倒计时、显示/隐藏、末尾 5 秒再显提示、一键复制整行；分色等宽 `PasswordText` + 全屏大字入口；URL 安全打开（仅 http/https）；TOTP 卡；自定义字段（受保护字段按需显隐/复制，过滤内部 TOTP 键）；备注复制；附件列表（图片/文本内存预览，经 `BottomSheet`，受 `FLAG_SECURE` 保护；其余导出）；历史版本展开（懒加载历史详情、密码默认掩码、变更字段提示、历史自定义字段复制、恢复/删除单条、清空历史）；克隆/收藏等长按动作在列表页；移入回收站 Undo Snackbar | `getEntryDetail`（无密摘要）、`readEntryField`、`readEntryTotp`、`readEntryAttachmentBytes`、`readHistoryEntry`、`restore/deleteHistory`、`restoreEntry/deleteEntry`、`copySensitive`、`toggleFavorite`、`SecurityPreferences`、SAF 附件导出、Rust 单字段读取 | `EntryDetailRoute` + `EntryDetailViewModel`；附件/历史懒加载不可在 Composable 内直调 FFI |
| 4 | `EntryEditorScreen.tsx`（路由 `editor`，新建/编辑） | 新建模板 5 类（网站登录/银行卡/安全笔记/Wi-Fi/软件·API 密钥，标准 KDBX 字段）；分组选择 BottomSheet；标题/用户名/密码/URL/备注/标签（联想）/到期日（年月日）/图标选择器/收藏；内嵌 `GeneratorSheet`（确认填入才替换）；TOTP 渐进披露：手动 URI/Base32/Base64/Hex/UTF-8、算法/位数/周期/Steam、实时预览、二维码相机扫描（原生 `QrScannerActivity`）、相册识图、Google 迁移码多账号选择；URL/Android 应用包（已安装应用列表 → `KP2A_URL_*`/`androidapp://`）；现有自定义字段增删改与保护开关；附件：现有删除 + 新建态内存暂存（落库后写入）；未保存脏状态离开防呆；保存/取消；Autofill 待保存预填；只读模式拦截 | `upsertEntry`、`addAttachment/removeAttachment`、`readEntryField/readEntryTotp`、`groups`、`tags`、`getEntryDetail`、`parseTotpInput`/`formatTotpUri`（→ Rust）、QR 原生桥（→ Kotlin）、`listInstalledApps`、密码生成器（→ Rust 随机源）、SAF 附件选择、`runWithAutoLockSuspended` | `EntryEditorRoute` + `EntryEditorViewModel` |
| 5 | `GeneratorScreen.tsx`（主 Tab 生成器） | 共享 `PasswordGeneratorPanel`：密码/词组/PIN 三模式；密码长度/大小写/数字/符号/排除易混淆/最后字符集防锁死、场景快捷预设；词组词数/分隔符/首字母大写/包含数字；PIN 长度；实时强度仪（分数/熵/等级/提示）；分色预览、一键敏感复制；用此密码新建条目；生成器偏好持久化 | `generatorPrefs`、`generatePassword/Passphrase/Pin`、`evaluatePasswordStrength`、`copySensitive`、`updateGeneratorPrefs`、`theme tokens` | 主 Tab `GeneratorRoute` + `GeneratorViewModel`（与 `EntryEditor` 共享生成器 Composable） |
| 6 | `SettingsScreen.tsx`（主 Tab 设置） | 五组：① 解锁与自动填充（生物识别开关/StrongBox badge/更新快捷解锁凭证；系统自动填充状态与跳转设置；允许自动填充同步；填充后自动复制 2FA；自定义受信任浏览器增删）；② 隐私与自动锁定（切后台超时单选：0/1/5/15/30 分钟/-1；熄屏立即锁定；剪贴板自动清除：15/30/60 秒/不清除；禁截屏；只读模式）；③ 当前密码库与多库管理（库信息编辑 BottomSheet；主密码与密钥文件；加密设置；导出加密备份（需验证主密码）；SAF 写前备份列表/另存/恢复；导入外部文件（JSON/CSV/XML 预览+导入）/合并外部 `.kdbx`；已配置库列表默认/当前 badge、编辑/设默认/移除、立即锁定）；④ 外观与交互（主题 system/light/dark、语言 zh-CN/en、触觉反馈）；⑤ 关于与诊断（版本、性能诊断入口）；全部确认抽屉 | `profiles/default/active`、`biometricCapability`、`autofillEnabled`、`securityPrefs`、`updateSecurityPrefs`、`setThemeMode/setLanguage`、`exportVaultBackup`、`listSafBackups/restoreSafBackup/exportSafBackup`、`parseExternalImport/importExternalEntries`、`mergeExternalKdbx`、`enable/disableBiometricForActiveVault`、`updateProfile/removeProfile/lockVault`、`updateVaultMetadata`、版本号 | 主 Tab `SettingsRoute` + `SettingsViewModel` |
| 7 | `SourceSetupScreen.tsx`（路由 `source-setup`；支持添加/编辑） | Tabs：WebDAV / 本地文件 / 新建；WebDAV 字段（名称、地址、用户名、密码、允许 HTTP、测试连接实时诊断 401/404/TLS/路径、硬件缓存凭据提示）；内嵌全屏目录浏览器（面包屑、返回上一级、目录/.kdbx/.keyx 列表，选择数据库或远程密钥）；本地 SAF 选 `.kdbx`；新建库（名称、主密码/确认/允许空密码、生成 `.keyx`、提示主密码不可找回）；密钥文件来源（无 / WebDAV 远程 / 本地 SAF；远程可复用库认证或独立用户名密码/允许 HTTP）；编辑已有 profile（WebDAV 密码留空保留、地址/账号/密钥来源更新）；常见 WebDAV 配置帮助抽屉；错误提示；测试/提交 loading | `addWebDavVault/addLocalSafVault/createNewLocalVault/updateProfile`、`browseWebDavDirectory`、`testWebDavConnection`、`profileStore`、SAF pick/create、Keystore 封包、`generateKeyFileV2`（→ Rust）、`syncWebDavInBackground` | `SourceSetupRoute` + `ProfilesViewModel` |
| 8 | `ConflictResolveScreen.tsx`（路由 `conflict`） | 读取 `activeConflict` 与三向差异摘要（本地/远端新增、修改、删除、并发修改，仅标题与数量）；无冲突空态；主推荐“智能合并双方变更（推荐）”（旧版自动进 History）；次推荐“先备份本地副本，再采用远端”；折叠高级覆盖：采用远端（放弃本地修改）、保留本地强制覆盖远端（均二次确认）；技术详情折叠（SHA-256 摘要）；忙碌/错误态 | `activeProfile`、`conflict`、`summarizeConflict`、`resolveConflict`、`buildConflictEntryDiff`（→ Rust 同步/合并内核）、WebDAV 传输 Kotlin、同步状态机 Rust | `ConflictRoute` + `SyncViewModel` |
| 9 | `GroupManagerScreen.tsx`（路由 `group-manager`） | 分组列表（层级/图标/备注/编辑/删除）；新建分组表单（名称、所属父分组 BottomSheet、备注）；编辑分组；选择父分组（任意层级、递归显示）；删除分组 ConfirmSheet（移入回收站）；只读模式禁用新增/编辑/删除；错误/空态/48dp 触控 | `groups`、`upsertGroup`、`deleteGroup`、`securityPrefs.readOnlyMode`、`showToast` | `GroupManagerRoute` + `VaultListViewModel` 或独立 `GroupsViewModel`（领域同组） |
| 10 | `ChangePasswordScreen.tsx`（路由 `change-password`） | 修改主密码/密钥文件：当前主密码强制验证（有主密码时，供 `verifyCurrentMasterPassword`）；密钥文件动作 保持不变/选择本地/生成新 `.keyx`/移除；仅密钥解锁勾选；新主密码/确认（或保留当前）；至少保留一项凭据；防呆校验（移除密钥文件后必须非空密码、不能同时移除主密码与密钥文件）；易记 6 词主密码生成与预览；危险警告；变更后重加密整库并刷新生物识别凭证与同步 | `verifyCurrentMasterPassword`、`changeVaultCredentials`、`generatePassphrase`、`generateKeyFileV2`、SAF create/pick、`profileStore`、Keystore 重新封包、Rust 密码学/重加密 | `ChangePasswordRoute` + `UnlockViewModel`（凭据变更子域）或 `ProfilesViewModel` |
| 11 | `CryptoSettingsScreen.tsx`（路由 `crypto-settings`） | 当前版本/算法/KDF 摘要；KDBX 3.1 提示与“一键无损升级至 KDBX 4.1（ChaCha20 + Argon2id 64 MiB/3）”；加密算法切换 AES-256/ChaCha20/Twofish（3.1 仅 AES-256/Twofish）；KDF 预设三档（极速兼容 Argon2id 16 MiB/2；平衡安全 64 MiB/3；高强防护 128 MiB/4，均并行 2）；专家自定义：KDF Argon2id/Argon2d/AES-KDF、AES-KDF 轮数 1,000–10,000,000、Argon2 内存 8–256 MiB/迭代/并行度；校验、高耗预警、应用确认抽屉（重新加密开销提示） | `getVaultCryptoSettings`、`updateVaultCryptoSettings`（触发 Rust 重加密/3.1→4.1 升级）、`vaultMeta` | `CryptoSettingsRoute` + `SettingsViewModel`（或 `VaultSettingsViewModel`） |
| 12 | `DiagnosticsScreen.tsx`（路由 `diagnostics`） | 解锁分段诊断：KDF/解密负载/XML 解析/总计毫秒与占比、数据库大小、算法/KDF 标识、原生加速状态、KDF 缓存命中（生物识别 StrongBox/TEE 0ms 派生键）、同步状态/冲突/来源；无诊断数据空态 | `vaultMeta.lastUnlockTiming`（由 Rust 解锁返回）、`activeProfile`、`vaultMeta.format`、`conflict` | `DiagnosticsRoute` + `SettingsViewModel`；文案由“纯 JS 回退”改为 Rust/原生状态 |
| 13 | `LargeTypeScreen.tsx`（路由 `large-type`） | 密码按 4 字符分组排布并标号；字母/数字/符号语义分色与底部图例；30 秒自动关闭倒计时；复制密码；关闭按钮；完整受 `FLAG_SECURE` 保护（宿主树内） | `getEntryDetail`、`readEntryField`、`copySensitive`、主题 tokens、`vaultRevision` | `LargeTypeRoute` + `EntryDetailViewModel`（字段按需读取） |

### 3.3 17 个现有组件去向

| 现有组件 | 职责 | Compose 目标 |
|---|---|---|
| `Primitives.tsx` | Button/SurfaceCard/FormField/SwitchRow/SearchBar/FilterChip/SectionHeader/AlertBanner/Badge/EmptyState/MetricRow 等基础原语 | `ui/components/primitives/`（Compose Foundation 自建，不套默认模板） |
| `BottomSheet.tsx` | 宿主树内嵌 BottomSheet、Retain/拖拽关闭、返回键/键盘避让、Reduce Motion | `ZvBottomSheet`（`Dialog` 注意 `FLAG_SECURE` 覆盖与安全窗口要求，优先宿主内嵌层） |
| `ConfirmSheet.tsx` | 高危二次确认（无原生 `Alert.alert`） | `ZvConfirmSheet` |
| `Snackbar.tsx` | 语义图标/操作/倒计时/无障碍 live region | `ZvSnackbar`（SnackbarHost 自建样式） |
| `BrandLogo.tsx`、`Icon.tsx` | 同源盾锁矢量 Logo；49 枚 24×24 1.75 描边语义图标 | Compose `ImageVector`/`Canvas` Path；保留 48dp 触控与 `accessibilityElementsHidden` 等价语义 |
| `PasswordText.tsx` | 语义分色等宽密码（数字/符号 token、分块编号、`tabular-nums`） | `PasswordText` Composable（支持单行/多行/大字分块） |
| `EntryAvatar.tsx` | KeePass iconId 矢量或标题哈希 6 色首字母头像、过期角标 | `EntryAvatar` Composable（相同哈希与色板保证视觉一致） |
| `TotpCard.tsx` | 共享 250ms 时钟、周期边界重算 HMAC、倒计时环、≤5s 预显下一码、紧凑模式 | `TotpCard`（ViewModel/本地时钟订阅，避免每卡独立计时器；FFI 只在周期边界算码） |
| `StrengthMeter.tsx` | 五段强度条、文本等级、熵值胶囊 | `StrengthMeter`（消费 Rust `PasswordStrengthReport`） |
| `PasswordGeneratorPanel.tsx`、`GeneratorSheet.tsx` | 共享生成器面板（密码/词组/PIN、预设、偏好同步、确认填入） | `PasswordGeneratorPanel` + `GeneratorSheet`（共享 `GeneratorViewModel`/状态） |
| `ProfileSwitcherSheet.tsx` | 多库快切/设默认/新增 | `ProfileSwitcherSheet`（`UnlockViewModel`） |
| `SafeLayout.tsx`、`useKeyboardPadding.ts` | 安全区/刘海/状态栏/导航栏/输入法避让 | `WindowInsets`（`systemBars`/`displayCutout`/`ime` + `imePadding()`） |
| `SettingRow.tsx`、`SliderRow.tsx` | 设置行、单选 picker 行；滑块+步进双控（48dp、TalkBack adjustable） | `SettingRow`、`ZvSliderRow`（Compose `Slider` 自封装步进双控与无障碍） |

### 3.4 `VaultCoordinator` 拆解方案（单向数据流）

当前 `VaultCoordinator.tsx` 94 个成员覆盖全局一切状态与操作（`:171-289`），`value` 未 memo（`:2833-2930`）。目标拆分：

| 目标组件 | 承载职责（从 `VaultCoordinator` 拆出） | 依赖 |
|---|---|---|
| `VaultSessionRepository`（应用单例/`SessionHolder`） | 持有 Rust `VaultSession` 不透明对象（`AtomicReference`/互斥）、解锁/锁库、按需字段读取、锁库事件广播；不依赖任何 UI 框架，Autofill/Passkey/Compose 共用 | `vault-ffi`、`KeystoreVaultManager` |
| `ProfileRepository` | `profiles.json` v0/v1 读取、迁移、备份/损坏隔离、默认库/当前库、删除档案时清理缓存/信封/Keystore 别名 | `ProfileStoreV1`（Kotlin 文件 I/O/Rust JSON 可选） |
| `ProfilesViewModel` | 来源配置、WebDAV 目录浏览/连接测试、本地 SAF 选择、新建库、编辑/切换/删除/默认库 | `ProfileRepository`、`SafDocumentStore`、`WebDavTransport`、Rust 会话创建 |
| `UnlockViewModel` | 解锁页状态、自动生物识别 Nonce、WebDAV/远程密钥补全、锁库、生物识别开关与快捷解锁凭证刷新、修改主密码/密钥文件 | `VaultSessionRepository`、`KeystoreVaultManager`、`ProfileRepository` |
| `VaultListViewModel` | 条目摘要投影、搜索/筛选/排序、分组树、批量操作、收藏、回收站、2FA 实时视图、Autofill 待保存处理、同步触发入口 | Rust `VaultSession`、`SyncRepository`、`AutofillIntake` |
| `EntryDetailViewModel` | 条目详情加载、单字段按需读取、TOTP 配置/周期计算、历史懒加载、附件预览/导出、恢复/删除/清空历史、全屏大字状态 | Rust `VaultSession`、`SafDocumentStore` |
| `EntryEditorViewModel` | 编辑表单状态、模板、自定义字段、附件暂存/落库、TOTP 解析/迁移/扫码结果、保存事务、脏状态守卫、生成器联动 | Rust `VaultSession`、`GeneratorViewModel`、`QrScanner`、`SafDocumentStore` |
| `SyncViewModel` | WebDAV 后台/手动同步、冲突三向 diff、冲突解决、同步状态与错误、解锁后热刷新协调 | `SyncRepository`（Rust 状态机 + Kotlin `WebDavTransport`）、`VaultSessionRepository` |
| `SettingsViewModel` | 安全偏好、主题/语言、自动填充/受信任浏览器、SAF 备份列表与恢复/导出、导入/合并外部 KDBX、加密设置与 3.1→4.1 升级、诊断投影、应用信息 | `ProfileRepository`、Rust `VaultSession`、`SafDocumentStore`、`KeystoreVaultManager` |
| `GeneratorViewModel` | 生成器偏好、生成/评估、用此密码新建条目事件 | Rust 生成器/随机源、`ProfileRepository` |
| `autofill/AutofillSessionQuery`（非 ViewModel） | 提供 `queryCandidates(targetPackage, webDomain, webScheme)` / `getEntryForFill(entryId)`；若会话已锁返回 `NeedsAuthentication`；为未来 `CredentialProviderService`（Passkey）复用同一只读查询边界，禁止“单向快照模型” | `VaultSessionRepository`、`ZeroVaultAutofillService` |

- 单向数据流：Repository 暴露 `Flow`/挂起函数；ViewModel 持有 `StateFlow<UiState>`（`sealed interface` 明确 Loading/Empty/Content/Error/Locked）；Composable 只收集状态并发送事件。
- FFI 线程纪律：所有 UniFFI 调用在 `Dispatchers.IO`/专用单线程执行器上由 Repository 发起并 `withContext` 回传结果；Composable 重组、`remember` 计算、`LazyColumn` item 渲染回调中**零 FFI 调用**；滚动列表只绑定已加载的 `EntrySummary`。
- 密码/受保护字段：ViewModel 不永久持有明文；详情展示使用瞬时 `String` 状态并在超时/隐藏/离开页面时清理；复制走原生剪贴板敏感标记；日志/崩溃上报永不记录字段值。
- 大库性能：1000+ 条目列表使用稳定 key、`contentType`、固定高度/预取；Rust 侧维护 UUID 索引与模糊/全文索引，搜索在 Rust 执行并返回分页摘要；TOTP 只对可见行按周期边界计算。

---

## 4. 旧私有存储 Schema 完整定义（原位兼容基线）

### 4.1 沙盒目录、编码与原子写规则

- 根目录：`filesDir/zerovault/`（`SafStorageModule.kt:187-194`，`SANDBOX_ROOT_DIR = "zerovault"`）。所有相对路径经规范化、拒绝 `..` 与绝对路径、校验 `canonicalFile` 必须位于根内。
- 私有文件读取/写入经过 `SafStorageModule.readPrivateFileBase64` / `writePrivateFileBase64`（`SafStorageModule.kt:416-445`）：
  - **磁盘真实内容是原始字节**；Base64 仅是旧 RN Bridge 传输编码。`profiles.json`、`settings.json`、`sealed/*.json` 在磁盘上都是 UTF-8 JSON 字节（`profiles.json` / `settings.json` 使用 2 空格缩进 `JSON.stringify(..., null, 2)`；`sealed/*.json` 使用紧凑 `JSON.stringify(sealed)`）。
  - 单文件上限 64 MiB（`MAX_FILE_BYTES`）；读取/写入均校验。
  - 写入原子性：同目录临时文件（`<name>.*.tmp`）→ 写入/`flush`/`fsync` → API 26+ `ATOMIC_MOVE|REPLACE_EXISTING`，不支持时回退 `REPLACE_EXISTING`/`renameTo`/`copyTo+delete`（`SafStorageModule.kt:223-255`）。重建核心时应保留“临时文件 + fsync + 原子替换”的语义，并在 Android 上优先 `Os.replace`/`FileChannel.force(true)`。
  - 写前父目录自动创建；`resolveSafePrivateFile` 对不存在路径也返回 canonical 文件对象。

| 磁盘相对路径 | 命名规则 | 格式 | 生产者/消费者 | 删除时机 |
|---|---|---|---|---|
| `profiles.json` | 固定 | UTF-8 JSON（当前为 **数组**，无 `schemaVersion`） | `VaultProfileStore` ↔ `VaultCoordinator` | 不删（随档案更新） |
| `settings.json` | 固定 | UTF-8 JSON 对象（无 `schemaVersion`） | `VaultProfileStore` ↔ 偏好协调器 | 不删 |
| `vaults/<vaultId>.kdbx` | `<profile.id>`（16 位小写 hex） | 原始 KDBX 加密工作副本（二进制） | `writeCachedVaultBytes` / 原生直读缓存路径 | `deleteProfile` |
| `sealed/<vaultId>.bio.json` | 紧凑 JSON | `SealedPayload`（生物识别 v2/v1 信封） | `enableBiometricUnlock` / `unsealBiometricUnlock` | `deleteProfile` / 关闭生物识别 |
| `sealed/<vaultId>.webdav.json` | 紧凑 JSON | `SealedPayload`（设备密钥信封） | `saveSealedWebDavSecrets` / `loadSealedWebDavSecrets` | `deleteProfile` |
| `sealed/<vaultId>.rkey.json` | 紧凑 JSON | `SealedPayload`（设备密钥信封） | `saveSealedRemoteKeyFile` / `loadSealedRemoteKeyFile` | `deleteProfile` |
| `backups/saf_<uriHash16>.bak.kdbx` | `<first 8 bytes SHA-256(uri.toString()) 的 hex>` | 原始旧 SAF 文档字节（KDBX 密文） | `backupSafDocumentBeforeWrite`（写前覆盖） | 手动删除/恢复流程未自动清理 |

### 4.2 `profiles.json`（legacy v0，根为数组 `VaultProfile[]`）

定义来源：`src/storage/types.ts:28-75`、`src/storage/profile-store.ts:37-42,109-160`、`src/app/state/VaultCoordinator.tsx`。字段均为可选/必填如下（`?` 表示旧数据可能缺失）：

| 字段 | 类型 | 语义与约束 |
|---|---|---|
| `id` | `string` | 档案 ID；新档案由 8 字节安全随机数的 hex（16 位小写）生成；关联所有私有文件名与 Keystore 别名 |
| `name` | `string` | 显示名（可编辑） |
| `sourceKind` | `'local-saf' \| 'webdav'` | 数据来源类型 |
| `localSafUri?` | `string` | 本地 SAF `content://` 持久化 URI（`local-saf` 使用） |
| `localFileName?` | `string` | 本地文件名显示用 |
| `webdav?` | `WebDavEndpointConfig` | WebDAV 端点（`webdav` 使用） |
| `keyFileSource` | `KeyFileSourceConfig` | 密钥文件来源联合类型（见下） |
| `lastPasswordMode` | `'password' \| 'empty-password' \| 'no-password'` | 上次成功解锁的密码组件语义，决定下次预填/自动直解行为 |
| `biometricEnabled` | `boolean` | 是否已启用生物识别快捷解锁 |
| `biometricStrongBox?` | `boolean` | 上次绑定是否使用 StrongBox（展示/判断用，不参与解封解密） |
| `isDefault?` | `boolean` | 是否默认库；无任何 `isDefault: true` 时取数组首项 |
| `hasCachedWebDavPassword` | `boolean` | 是否已有 `sealed/<id>.webdav.json` 缓存（旧档案可能缺省需默认 false） |
| `hasCachedRemoteKeyFile` | `boolean` | 是否已有 `sealed/<id>.rkey.json` 缓存 |
| `syncMeta` | `VaultSyncMeta` | 同步状态与基线（见下） |
| `createdAt` | `string` | ISO-8601 时间 |
| `lastOpenedAt` | `string \| null` | 上次打开 ISO 时间 |

**`WebDavEndpointConfig`**（`src/storage/types.ts:18-27`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `url` | `string` | WebDAV 文件完整地址；请求时由 URL 校验逻辑强制 HTTPS（除非显式 `allowInsecureHttp`）、拒绝内嵌凭据/查询/片段 |
| `username` | `string` | Basic Auth 用户名（非秘密） |
| `allowInsecureHttp?` | `boolean` | 是否允许局域网明文 HTTP；默认 false |
| `customHeaders?` | `Record<string, string>` | **当前已定义但未接线**（全仓无消费点）；后续若启用必须确保不含秘密或走封包 |
| `timeoutMs?` | `number` | **当前已定义但未接线**（协调器写死 10/12/15s） |

**`KeyFileSourceConfig`**（`src/storage/types.ts:29-39`）：

| 变体 | 字段 | 说明 |
|---|---|---|
| `none` | — | 不使用密钥文件 |
| `local-saf` | `uri: string`、`displayName: string` | 本地 SAF 持久 URI |
| `webdav` | `url: string`、`displayName: string`、`useSameAuthAsVault: boolean`、`username?: string`、`allowInsecureHttp?: boolean` | 远程密钥文件；`username` 仅独立认证时使用，密码由 `sealed/<id>.webdav.json` 中的 `remoteKeyPassword` 提供（外部认证复用库密码） |

**`VaultSyncMeta`**（`src/storage/types.ts:41-52`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `baseHash` | `string \| null` | 上次对齐时密文 SHA-256 hex |
| `baseEtag` | `string \| null` | 上次成功写入/读取的强 ETag |
| `localHash` | `string \| null` | 本地离线工作副本当前 SHA-256 hex |
| `lastSyncedAt` | `string \| null` | 上次同步 ISO 时间 |
| `state` | `'clean' \| 'dirty' \| 'offline-dirty' \| 'remote-ahead' \| 'conflict' \| 'unknown'` | 同步状态机状态 |
| `baseEntryIndex?` | `Record<string, string>` | 三向冲突基线：UUID → 无密摘要指纹 JSON（`conflict-diff.ts:9-34`，含 `groupId/title/username/url/iconId/tags/hasPassword/hasTotp/hasAttachments/expires/expiryTime/recycled/modifiedAt`） |

**旧版读写行为（必须兼容/避免延续的缺陷）**：
- `listProfiles()` 读取缺失文件返回 `[]`；JSON 解析失败或根不是数组时**静默返回 `[]`**（`profile-store.ts:125-134`）。
- `upsertProfile()`：已存在则原地替换，不存在则 `[new, ...old]` 前置插入；写回全量数组（`profile-store.ts:142-147`）。
- `deleteProfile()` 写回剩余数组，并删除 `vaults/<id>.kdbx`、`sealed/<id>.bio.json`、`sealed/<id>.webdav.json`、`sealed/<id>.rkey.json` 以及 3 个 Keystore 别名（`vault_<id>` bio、`webdav_<id>` device、`rkey_<id>` device）（`profile-store.ts:149-160`）。
- 档案 `isDefault` 由设置操作更新；`defaultProfile = profiles.find(isDefault) ?? profiles[0]`。

### 4.3 `settings.json`（legacy v0，根为对象 `PersistedAppPreferences`）

定义来源：`src/storage/types.ts:124-143`、`src/security/session-guard.ts:9-34`、`src/security/generator.ts:42-102`、`src/app/state/VaultCoordinator.tsx:540-658`。

| 字段 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `schemaVersion` | **当前不存在** | — | 本次重构新增显式版本字段（见 §4.7） |
| `autoLockTimeoutMs?` | `0 \| 60000 \| 300000 \| 900000 \| 1800000 \| -1` | `300000` | 切后台自动锁库；`0` 立即锁，`-1` 仅手动 |
| `lockOnScreenOff?` | `boolean` | `true` | 熄屏/锁屏立即锁定 |
| `readOnlyMode?` | `boolean` | `false` | 只读防误改模式 |
| `clipboardClearMs?` | `number` | `30000` | 敏感剪贴板自动清除毫秒（选项 15000/30000/60000/0） |
| `secureScreenEnabled?` | `boolean` | `true` | 全局 `FLAG_SECURE` |
| `autofillSyncEnabled?` | `boolean` | `true` | 解锁后同步系统自动填充会话（新架构废弃整库推送，改为会话查询策略开关） |
| `autofillCopyTotpEnabled?` | `boolean` | `true` | 填充后自动复制 2FA 验证码 |
| `customTrustedBrowsers?` | `string[]` | `[]` | 自定义受信任浏览器包名列表（现仅校验“已安装”，P0 修复需改签名校验，见 §6） |
| `hapticsEnabled?` | `boolean` | `true` | 触觉反馈 |
| `themeMode?` | `'system' \| 'light' \| 'dark'` | `'system'` | 主题模式 |
| `language?` | `'zh-CN' \| 'en'` | `'zh-CN'` | 界面语言 |
| `lastBackupAt?` | `string` | 缺失/`undefined` | 上次导出加密备份 ISO 时间（由备份成功写入） |
| `generatorPrefs?` | `GeneratorPreferences` | 见下 | 仅非敏感生成偏好，不保存生成历史 |

**`GeneratorPreferences` 默认值**（`src/security/generator.ts:42-102`）：
- `mode = 'password'`
- `password = { length: 20, uppercase: true, lowercase: true, digits: true, symbols: true, excludeAmbiguous: true }`
- `passphrase = { wordCount: 6, separator: '-', capitalize: true, includeNumber: true }`
- `pinLength = 6`

**加载/保存行为**：
- `loadAppPreferences()`：文件不存在或 `JSON.parse` 失败或非对象 → 返回 `{}`（**静默吞错**，P0 修复目标）；读取后协调器逐项类型检查并填默认；`generatorPrefs` 是分别与默认 `password`/`passphrase` 合并的浅合并；`customTrustedBrowsers` 过滤非字符串/空白。
- `persistPrefsSnapshot()` 每次安全偏好、生成器偏好、主题、语言或备份时间变化时写全量快照：`{ ...securityPrefsRef.current, generatorPrefs, themeMode, language, lastBackupAt? }`（`VaultCoordinator.tsx:408-418`）；写失败被 `.catch(() => {})` 吞掉。
- JSON 使用 `JSON.stringify(prefs, null, 2)` + UTF-8，原子写入。

### 4.4 `sealed/*.json` 信封与内部明文结构

`SealedPayload`（`src/native/types.ts:13-19`）：
```json
// 生物识别信封（当前 v2，紧凑 JSON，UTF-8 原始文件）
{ "ivB64": "...", "ciphertextB64": "...", "strongBox": true, "keyAlias": "zv_bio_vault_<id>_v<epochMs>", "version": 2 }

// 设备密钥信封（当前 v2，紧凑 JSON，UTF-8 原始文件）
{ "ivB64": "...", "ciphertextB64": "...", "version": 2 }
```
- `ivB64`：12 字节随机 IV 的 Base64（`NO_WRAP`）；`ciphertextB64`：AES-256-GCM 密文+128-bit tag 的 Base64；`keyAlias`/`strongBox` 在旧 v1 信封中可缺失（`SealedPayload` 中均为可选字段）；`version` 仅信息字段，当前解封不强制校验（新实现必须兼容缺失/未知版本策略见 §4.7）。
- GCM 加密前 `plaintextB64` 先以 `Base64.decode(..., NO_WRAP)` 还原为原始字节；明文载荷如下：

| 文件 | Keystore 别名（当前） | 内部明文（GCM 解密后字节，解密返回其 Base64，再解码） |
|---|---|---|
| `sealed/<id>.bio.json` | 信封 `keyAlias`（v2 为 `zv_bio_vault_<id>_v<epochMs>`；v1 缺失时回退 `vault_<id>` → sanitize 为 `zv_bio_vault_<id>`） | `UTF-8(JSON.stringify(BiometricUnlockSecret))` |
| `sealed/<id>.webdav.json` | 由 `vaultId` 推导：`sanitize("zv_dev_", "webdav_"+id)` = `zv_dev_webdav_<id>` | `UTF-8(JSON.stringify({ vaultPassword?: string, remoteKeyPassword?: string }))` |
| `sealed/<id>.rkey.json` | 由 `vaultId` 推导：`sanitize("zv_dev_", "rkey_"+id)` = `zv_dev_rkey_<id>` | **原始 `keyFileBytes` 字节**（旧 `saveSealedRemoteKeyFile` 先把 Base64 传给 `sealDeviceSecret`，旧 Kotlin 在加密前 `Base64.decode`；零字节密钥文件合法，解密后不再做 UTF-8/Base64 二次解码） |

**`BiometricUnlockSecret`**（`src/storage/types.ts:96-105`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `password` | `string \| null` | 主密码；`null` = 无密码组件（仅密钥文件），`""` = 显式空密码组件 |
| `keyFileB64?` | `string` | 密钥文件原始字节的 Base64（若绑定密钥文件） |
| `webdavPassword?` | `string` | WebDAV 密码（若输入/缓存） |
| `remoteKeyWebdavPassword?` | `string` | 独立远程密钥 WebDAV 密码 |
| `cachedKdfFingerprint?` | `string` | KDF 参数+盐指纹（来自旧 TS `computeKdfFingerprint`）；绑定 0ms KDF 缓存 |
| `cachedTransformedKeyB64?` | `string` | 32 字节 `transformedKey` 的 Base64；仅与指纹一致时跳过 KDF，否则透明回退完整 KDF |

**信封读写函数**（`src/storage/profile-store.ts:181-267`）：`enableBiometricUnlock` / `unsealBiometricUnlock` / `disableBiometricUnlock` / `saveSealedWebDavSecrets` / `loadSealedWebDavSecrets` / `saveSealedRemoteKeyFile` / `loadSealedRemoteKeyFile`。当前 `unseal*` 直接 `JSON.parse`，缺少类型校验与统一错误码（新实现需补齐）。

### 4.5 Android Keystore 别名、算法与 AAD（v1/v2 兼容矩阵）

来源：`android/app/src/main/java/com/zerovault/app/security/BiometricKeystoreModule.kt`、`android/app/src/test/java/com/zerovault/app/security/BiometricAliasPolicyTest.kt`。

**通用规格**
- Provider：`AndroidKeyStore`；算法 `AES/GCM/NoPadding`；密钥 256-bit；`setRandomizedEncryptionRequired(true)`；GCM tag 128-bit；IV 12 字节强制校验。
- 别名清洗 `sanitizeAlias(prefix, alias)`：`trim` 后非空且长度 ≤96；不在 `[a-zA-Z0-9._-]` 的字符替换为 `_`；发生替换时追加 `_` + 原始值的 SHA-256 前 4 字节 hex（8 位）；最后拼接前缀 `zv_bio_` 或 `zv_dev_`。

| 项目 | 生物识别密钥（`zv_bio_`） | 设备密钥（`zv_dev_`） |
|---|---|---|
| 逻辑短名 | `vault_<vaultId>` | `webdav_<vaultId>`、`rkey_<vaultId>` |
| 完整基础别名 | `sanitize("zv_bio_", "vault_"+id)` → `zv_bio_vault_<id>` | `sanitize("zv_dev_", "webdav_"+id)` → `zv_dev_webdav_<id>`；`zv_dev_rkey_<id>` |
| 版本化别名 | 每次封包生成 `zv_bio_<...>_v<System.currentTimeMillis()>`（毫秒时间戳），存入信封 `keyAlias`；成功后清理同基础前缀旧别名（存在异步竞态，阶段 2 修复） | 无版本化别名；使用固定别名；回退重建前会删除旧别名（存在竞态，阶段 2 修复） |
| v2 AAD | `fullAlias` 的 UTF-8 字节；**在 `onAuthenticationSucceeded` 内 `updateAAD` 后 `doFinal`**（认证前严禁 updateAAD，防 `IllegalBlockSizeException`/Keymaster 失效） | `fullAlias` 的 UTF-8 字节；seal 时 `updateAAD`；unseal 先带 AAD，任意 `GeneralSecurityException` 回退无 AAD（兼容旧 v1 信封） |
| 旧 v1 兼容判定 | 信封无 `keyAlias` → 回退短名 `vault_<id>` → `sanitize` 得 `zv_bio_vault_<id>`（无 `_v<数字>` 后缀）；`BiometricAliasPolicy.isVersionedAadAlias` 仅用正则 `^zv_bio_.+_v\d{10,}$` 判定使用 AAD，**禁止 `contains("_v")`**（旧别名 `zv_bio_vault_*` 含 `_vault_`） | 信封无版本字段也按无 AAD 解封回退；旧设备密钥别名同名 `zv_dev_*` |
| 用户认证要求 | `setUserAuthenticationRequired(true)`、`setInvalidatedByBiometricEnrollment(true)`；API 30+ `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)`；仅 `BIOMETRIC_STRONG`（无设备凭据回退）；`BiometricPrompt` + `CryptoObject(cipher)` | `requireBiometric=false`；API 28+ 且设备有安全锁屏时 `setUnlockedDeviceRequired(true)`（失败回退去掉该标志）；无用户认证；设备解锁态即可解封 |
| StrongBox | API 28+ 且设备声明 `FEATURE_STRONGBOX_KEYSTORE` 时优先 `setIsStrongBoxBacked(true)`，捕获 `StrongBoxUnavailableException`/`ProviderException` 回退 TEE；`strongBox` 写入信封 | 优先 StrongBox，失败回退 TEE；特殊 ROM 异常时重建无 StrongBox/无 unlockedDeviceRequired 的密钥 |
| 解锁入口 | `unsealWithBiometric`：若传入别名以 `zv_bio_` 开头则用正则 `^zv_bio_[a-zA-Z0-9._-]{1,128}$` 校验，否则 sanitize 短名 | `unsealDeviceSecret` 由调用方传短名（`webdav_<id>`/`rkey_<id>`） |
| 删除 / 存在检查 | `deleteKey(alias, biometric=true)`：短名会清理同基础前缀全部版本；若调用方传完整版本化别名，当前仅删精确别名（旧版本可能残留，新实现修复为按基础前缀清理） | `deleteKey(alias, false)` 删精确 `zv_dev_...` |
| 其他约束 | `promptInFlight` 全局单飞防并发弹窗；Activity 销毁/生命周期观察者清零 `plaintext` ByteArray 并删临时别名 | 无并发互斥、无输入大小上限（阶段 2 补齐）；所有失败统一映射中文提示 |

**关键迁移含义**：迁移到 `KeystoreVaultManager` 时不得修改前缀、sanitizer 算法、AAD 规则、别名版本正则、GCM IV/tag 规格与信封字段名；必须同时支持“旧 v1 无 AAD”与“v2 带 AAD 版本化别名”解封。Keystore 密钥不可导出，只能依赖同包名+同签名升级后的旧别名继续生效。

### 4.6 离线工作副本与 SAF 备份

- `vaults/<id>.kdbx`：`writeCachedVaultBytes` 写入加密工作副本（`profile-store.ts:172-178`）；本身为 KDBX 密文，不含明文；上限 64 MiB；Kotlin 传入经 `canonicalPath` 校验的沙盒路径，由 Rust `std::fs` 直接读取与原子替换，不再整文件 Base64（外部 SAF 文档由 Kotlin 64KB 分块流式读写）。
- `backups/saf_<uriHash16>.bak.kdbx`：`SafStorageModule.backupSafDocumentBeforeWrite` 在写外部 SAF 文档前读取当前文档内容写入该路径；哈希计算为 `SHA-256(uri.toString().toByteArray()).take(8).joinToString("") { "%02x".format(it) }`（`SafStorageModule.kt:261-274`）。当前每个 URI 只保留一个覆盖式快照，**但设置页 UI 文案写着“每次本地写回前自动保留最近 5 份原始快照”**（`SettingsScreen.tsx:809`），属于文案与实现不一致。**已确认**：保持每 URI 单槽覆盖语义，不扩展 5 份轮转；阶段 2/3 同步修正设置页文案（不改变备份文件名/恢复行为）。

### 4.7 `schemaVersion` 与防丢失迁移设计（阶段 2 实施）

**目标原则**
1. 读取缺失 `schemaVersion` 的旧文件视为 **legacy v0**，原位兼容；显式版本字段写入新文件。
2. 解析/类型校验失败时**禁止静默返回 `{}`/`[]` 或覆盖写回**：先将损坏文件复制/移动到隔离备份（如 `corrupt/<name>.<timestamp>.bak`，保留原始字节并同步 fsync），向上抛出可定位错误，由 UI 提示用户选择恢复/导出；`schemaVersion` 高于当前支持版本时 fail-closed，不降级写入。
3. 迁移写新格式前先做原文件备份（如 `profiles.json.bak.v0.<ts>`），再原子写新文件；任何一步失败保留旧文件。
4. 未知字段策略：新读者对未知字段默认保留或仅在新版本明确允许时丢弃；避免旧 RN/回滚写入导致字段丢失。

**已确认的 v1 形状（项目负责人已确认；阶段 2/3 实施）**
- `settings.json`：根仍为对象，新增 `"schemaVersion": 1`；保留现有平铺字段；自定义受信任浏览器改为持久化签名 SHA-256 指纹（`trustedBrowserFingerprints` 映射或等价结构），旧 `customTrustedBrowsers` 包名记录升级后标记为“待重新确认签名”，不自动放行（fail-closed，见 §6 F5）。
- `profiles.json`：旧 v0 根为数组；v1 改为对象信封：
  ```json
  { "schemaVersion": 1, "profiles": [ /* VaultProfile 数组 */ ] }
  ```
  新读取器同时接受旧数组（v0）与对象信封（v1）；迁移前备份旧文件，阶段 2 的 PoC/迁移测试在副本目录验证；阶段 3/4 新 Compose App 成为唯一写入者后正式写 v1。**接受单向升级**：升级后旧 RN APK 不再读新文件；损坏/未知版本按本节原则 fail-closed，不静默回退。
- 版本门禁：`versionCode`/`versionName` 单一事实源迁移（现由 `package.json#version` + `src/app/version.ts` + `verify-version.mts` 校验；阶段 4 删除 TS 后改由 Gradle/版本属性文件统一并更新门禁，见 §5.4）。

### 4.8 当前私有存储相关偏差/风险（迁移前必须处理或明确）

1. `profiles.json` / `settings.json` 解析失败静默 `[]` / `{}`（`profile-store.ts:109-138`）——P0，按 §4.7 修复。
2. `persistPrefsSnapshot` 与 `loadAppPreferences` 多处 `.catch(() => {})` 吞错（`VaultCoordinator.tsx:408-418,548`）——新仓库层必须上抛并记录（不写敏感内容）。
3. `sealed/*.json` `unseal*` 的 `JSON.parse` 无 schema 校验；缺文件时 bio 抛 `not-found`，device 返回 `null`（语义需保持并文档化）。
4. `deleteKey` 传完整 `zv_bio_*_v...` 别名时旧版本别名可能残留（`BiometricKeystoreModule.kt:571-589` 及 `profile-store` 调用路径）；`KeystoreVaultManager` 应按基础前缀清理全部版本。
5. `backups` 单槽覆盖 vs UI “最近 5 份”文案不一致（`SafStorageModule.kt:261-274`｜`SettingsScreen.tsx:809`）。
6. `settings.json` 数字范围未校验（`clipboardClearMs`、`generatorPrefs` 等由消费处兜底）；新 schema 解析器应做类型/上下界约束并对非法值明确报错或安全默认，不能把非法数据写回。
7. `WebDavEndpointConfig.customHeaders` / `timeoutMs` 字段存在但未接线（`storage/types.ts:24-26`）；迁移时决定移除或正式实现（需注意自定义头绝不能序列化秘密）。

---

## 5. 签名与发布流水线核查

### 5.1 当前签名配置（`android/app/build.gradle:103-138,177-190`）

| 配置项 | 当前行为 |
|---|---|
| 应用身份 | `namespace`/`applicationId = com.zerovault.app`；`versionCode 11`、`versionName 0.7.0`（`:81-87`） |
| Debug 签名 | 固定 `storeFile file('debug.keystore')`、`storePassword 'android'`、`keyAlias 'androiddebugkey'`、`keyPassword 'android'`；`android/app/debug.keystore` **已提交到 Git**（`.gitignore:22-23` 显式放行 `!android/app/debug.keystore`，`git ls-files` 存在） |
| Release 正式签名 | 环境变量 `ZEROVAULT_RELEASE_STORE_FILE`、`ZEROVAULT_RELEASE_STORE_PASSWORD`、`ZEROVAULT_RELEASE_KEY_ALIAS`、`ZEROVAULT_RELEASE_KEY_PASSWORD`；设置了 `STORE_FILE` 但缺其余任一变量则抛 `GradleException`（`:111-123`） |
| Release debug 回退 | 未设置 `STORE_FILE` 且 `-PzerovaultAllowDebugReleaseSign=true` 时使用 `debug.keystore`（`:124-130`） |
| 静默默认 | 未设置环境变量且未传该属性时，`signingConfigs.release` 仍把 `storeFile` 指向 `debug.keystore`（`:130-136`），仅靠 `taskGraph.whenReady` 门禁在 `assembleRelease`/`bundleRelease` 任务名出现时抛错（`:177-190`） |
| 门禁弱点 | ① 仅精确匹配任务名 `assembleRelease`/`bundleRelease`，其他变体/自定义任务链可绕过；② 属性开关允许生成 debug 签名正式 APK；③ `debug.keystore` 公开入库，debug-fallback Release 不具备发布签名机密性且他人可同签名伪造“升级包”；④ `tools/verify-version.mts` 只校验 `versionName`/CHANGELOG/`src/app/version.ts`，**不校验 `versionCode` 递增** |

### 5.2 `.github/workflows/release-apk.yml` 核查

- 触发：push tag `v*` 或 `workflow_dispatch`（`release-apk.yml:5-13`）。
- 流程：checkout → Node 22 / Bun 1.4.5 / Java 21 → `bun install --frozen-lockfile`（`:36-50`）→ `bun run verify:all`（`:50`）→ 校验 tag 与 `package.json#version` 一致（push 时，`:52-74`）→ 安装 Android SDK 组件 → 准备签名 keystore：
  - 若 `secrets.ANDROID_KEYSTORE_BASE64` 非空：解码到 `$RUNNER_TEMP/zerovault-release.keystore`，`signed_mode=release`；
  - 否则：`signed_mode=debug-fallback`、`store_file=`，**不失败继续**（`:88-101`）。
- 构建：`signed_mode=release` → `./gradlew :app:assembleRelease`；否则 → `./gradlew :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true`（`:103-117`）。
- 清理临时 keystore（`if: always()`）、复制 APK、生成 `SHA256SUMS.txt`、提取 `CHANGELOG.md` release notes；若 `SIGNED_MODE != release` 则追加“使用项目开发签名构建”说明（`:119-157`）；`gh release create/upload/edit`（`:163-173`）。
- 缺失环节：未用 `apksigner verify --print-certs` 校验产物最终签名；未禁止 tag 发布 debug-fallback；未校验 `versionCode`；CI 不构建 Release（`.github/workflows/ci.yml` 只做 JS 门禁与 Kotlin 编译/JVM 单测，且尚无 Rust `cargo` job）。
- **实际签名状态核查（阶段 0 只读）**：`gh secret list -R zerobiubiu/ZeroVault` 输出为空、退出码 0（仓库当前未配置 Actions Secrets）；`gh release list` 仅存在历史 `v0.1.3`，`docs/changes/0005-open-source-and-release-ci.md:34` 明确记载该版本使用开发签名回退；README 亦说明未配置 Secrets 时默认回退开发签名。因此按“当前 GitHub Secrets 尚未配置正式签名，历史公开包为 debug 签名”分支处理。

### 5.3 覆盖安装升级边界（必须向用户明确的风险）

| 场景 | 结果 |
|---|---|
| 同 `applicationId=com.zerovault.app` + **同签名证书**（debug→同 debug keystore，或 official→同 official keystore） | 可覆盖安装；私有目录、Keystore 别名（`zv_bio_*`/`zv_dev_*`）、SAF `takePersistableUriPermission` 授权、`profiles.json` 等继续可用（前提是代码不改变别名/路径语义） |
| 同包名但**签名证书不同**（典型：已安装 `debug-fallback` 公测包，后续切正式签名 Secrets 后发布 official 包） | Android 拒绝覆盖安装；用户必须先卸载旧包或无法升级。卸载会清除应用私有目录（`profiles.json`、`vaults/` 缓存、`sealed/` 信封、`backups/`）与 Keystore 密钥；外部 SAF/WebDAV 中的 `.kdbx` 凭据文件本身仍在，但需重新选择本地文件、重新输入 WebDAV/远程密钥凭据并重新启用生物识别。**不得用“直接覆盖升级”假设处理** |
| 不同 `applicationId` | 视为新应用；所有私有数据、SAF 持久授权、Keystore 别名不可用 |
| 旧版已启用生物识别的用户 | 新版本必须读取旧别名 v1（无 AAD）与 v2（带 AAD 版本化别名）；否则用户被降级为重输主密码并重新绑定生物识别（数据仍在，但体验/信任受损） |

**结论（已确认）**：当前 GitHub Actions Secrets 未配置正式签名（只读核查见 §5.2），历史公开包 `v0.1.3` 为 debug 签名。因此：
1. **收紧发布门禁**：`release-apk.yml` 的 tag 发布必须要求 4 个正式签名 Secrets（`ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`），缺失任意一项必须直接失败，删除 tag 发布的 `debug-fallback` 路径；构建后运行 `apksigner verify --print-certs` 并断言签名证书并非仓库 `debug.keystore` 的 `androiddebugkey` 证书（与固定正式证书 SHA-256 比对）；
2. 将 `android/app/debug.keystore` 从 Release 默认路径彻底隔离（不再允许 Release 构建指向它），并处理公开 keystore 的仓库卫生（移出 Git/每机生成；仅影响开发调试构建，非正式用户）；
3. **升级公告**：因历史公开包为 debug 签名，后续正式签名版本无法覆盖安装；发布正式版前必须在 README/Release Notes 明确公告“需先导出 `.kdbx` 备份并保存外部来源信息，卸载旧 debug 签名版后重装，重新配置本地 SAF/WebDAV/远程密钥并重新启用生物识别”，不得声称老用户可直接无损覆盖升级；
4. 正式签名 Secrets 固定为 4 项并妥善离线备份 keystore；所有后续 Release（含 Compose+Rust 迁移版本）使用同一正式证书，锁定 `applicationId` 不变。

### 5.4 CI、版本与规则门禁的迁移后调整（阶段 4 必须完成）

- 当前 `tools/verify-version.mts` 依赖 `package.json#version` 与 `src/app/version.ts`（后者属于将删除的 TS 代码）；当前 `verify:all` 依赖 Bun/TS/Vitest。阶段 4 需要：
  - 将版本单一事实源迁移到 Gradle/`version.properties`（或 `android/app/build.gradle` `versionName`+`versionCode`）并重写版本门禁（Kotlin Gradle task 或 Rust bin），同时校验 `CHANGELOG.md` 与 `versionCode` 单调递增；
  - 设计令牌生成/对比度门禁迁移为 Gradle/Kotlin 任务或 Rust 工具（保留 80 组对比度检查，避免保留 Node 工具链只为生成物）；
  - GitHub Actions 新 CI 覆盖：`cargo fmt --check`（建议）、`cargo clippy --workspace --all-targets -- -D warnings`、`cargo test --workspace`（含真实 KDF 档位/语料）、Rust Android 目标交叉编译（至少 `aarch64-linux-android`，必要时 4 ABI）、Gradle 单测 + Lint + Compose 构建、Release APK 构建与签名校验；
  - 更新 `AGENTS.md`、`README.md`、`docs/architecture/*`、`docs/decisions/*`（新增替代 ADR-0001 的决策记录）、`docs/README.md` 与 `docs/changes/` 变更记录（当前 AGENTS 约定 Bun 唯一包管理器、Vitest 测试、根 `src/` 规则在阶段 4 完成后失效）。

---

## 6. P0/P1 缺陷修复清单与阶段归属（禁止带病迁移）

| ID | 缺陷/修复项 | 现状证据 | 目标行为 | 归属阶段 | 验证方式 |
|---|---|---|---|---|---|
| F1 | 旧私有文件原位兼容 + JSON schemaVersion + 禁止静默回退 | `profile-store.ts:109-138` 解析失败 `{}`/`[]`；无版本字段 | 原位读取 6 类文件；加 `schemaVersion`；损坏先隔离备份并报错；迁移前备份；未知版本 fail-closed | 阶段 2（读取兼容探针在阶段 2；v1 写入可在阶段 3/4 启用） | 合成旧版数据升级测试 + 损坏文件测试 + 覆盖安装测试 |
| F2 | 正式签名锁定、移除 release debug-fallback 隐患 | `.github/workflows/release-apk.yml:88-117`；`build.gradle:103-138,177-190`；`debug.keystore` 入库；`gh secret list` 为空；历史包 `v0.1.3` 为 debug 签名 | tag 发布缺少 4 个正式 Secrets 直接失败（无 debug-fallback）；构建后 `apksigner verify --print-certs` 断言非 debug 指纹；隔离公开 debug key；发布公告注明老 debug 包需导出 `.kdbx` 后卸载重装/重配 | 阶段 2（提前立项）/阶段 4（CI 收口） | workflow 负例：缺 Secrets 必失败；APK 证书指纹断言非 debug；文档公告核对 |
| F3 | Autofill 开启 Inline 建议 | `autofill_service_config.xml:2-3` 缺 `supportsInlineSuggestions=true` | 补齐属性，Android 11+ 真正收到 `InlineSuggestionsRequest`；验证 API 26–36 兼容 | 阶段 2 | API 30+ 模拟器/真机 `InlinePresentation` 渲染与回填 |
| F4 | PSL 匹配替换手写表 | `AutofillSecurityMatcher.kt:20-73` 等手写不完整（如缺 `com.ph`） | Rust 采用标准 PSL crate 数据；跨站/公共后缀/共享托管/降级规则回归 | 阶段 1（Rust 规则）+ 阶段 2（Kotlin 接入） | PSL 规则单测 + 反例集（`com.ph`、`github.io`、`http` 降级） |
| F5 | 自定义受信任浏览器签名校验 + 清理异常摘要 | `AutofillSecurityMatcher.kt:290-305` 仅查已安装；内置列表含 40 位摘要 | 按 fail-closed 执行：添加时采集并持久化签名证书 SHA-256 指纹，每次填充校验；清理异常摘要；旧 `customTrustedBrowsers` 包名记录升级后标记“待重新确认签名”，不自动放行 | 阶段 2 | 伪造同包名不同签名测试；既有设置迁移测试；旧条目不自动放行测试 |
| F6 | 废弃解锁后 60ms 全量明文推送到 `AutofillSessionStore` | `VaultCoordinator.tsx:459-481`；`AutofillSessionStore.kt:10-42,230-292`；`SafStorageModule.kt:671-704` | `ZeroVaultAutofillService` 直接向进程内 `VaultSessionRepository`/Rust 查询；锁态走原生解锁 Activity；不阻塞系统回调；预留 Passkey 查询边界 | 阶段 2 | 锁态/解锁态 Autofill 端到端测试（不启动 RN 组件）；并发/进程死亡/超时/熄屏；无全量快照 |
| F7 | `mergeWith` 附件变更、非 String 字段/History/CustomData、远端组墓碑 | `vault.ts:1466-1509,1551-1628` | 合并语义完整且可回滚；旧版归档 History；冲突策略明确并可测 | 阶段 1 | merge 专项语料（附件-only、组墓碑、组元数据、历史附件、并发同时间戳） |
| F8 | 永久删除未清理 KDBX4 `binaries4` 孤儿附件 | `vault.ts:1026-1081,1200-1215,1728` 附近 | 删除/清空回收站时回收无引用 BINARY 实体并重映射 Ref | 阶段 1 | 删除后附件表与序列化体积回归测试 |
| F9 | `upgradeKdbx31To41` 遗漏 History 附件 Ref 重映射 | `vault.ts:1379-1391` | History 内附件 Ref 全量重映射，往返验证 | 阶段 1 | 3.1 带历史附件→4.1 升级语料 |
| F10 | 保留未知外层头字段与 VariantDictionary 未知类型容错；校验 64 MiB / KDF 参数边界；修复极大时间戳异常 | `header.ts:105-149,257-315,418-480`、`vault.ts:1676-1781,2198-2222`、`xml.ts:259-267` | 未知头/未知 VD 类型按规范容错保留/明确拒绝策略；加载与保存一致执行资源上限；`createVault` 校验参数；时间解析返回受控错误 | 阶段 1 | 畸形/超限/未来字段/极端时间戳语料；保存-加载闭环 |
| F11 | UUID 索引，消除递归全树扫描与 O(N²) 合并；避免不必要全库深拷贝保存 | `vault.ts:366-402,1525-1665,1676-1940` | Rust 维护 UUID/索引；合并近线性；保存不做无意义全库 clone；分页查询 | 阶段 1 | 1000+ 条目基准、合并复杂度、内存峰值测量 |
| F12 | SAF 写前备份失败必须中止写入；外部写原子语义；消除 64 MiB Base64 桥 | `SafStorageModule.kt:261-274,337-414,416-445` | 备份失败/无法读取现有内容时报错终止；私有沙盒文件传规范化路径给 Rust `std::fs` 原子读写；外部 SAF `content://` 文档由 Kotlin 按 64KB 分块流式读取/写入，避免非 seekable 云 Provider `fd` 与整文件 Base64/String 峰值 | 阶段 2 | 模拟 Provider 失败/截断/云盘分块流式/大文件 OOM 测试；备份失败不破坏原文件 |
| F13 | `screenOffLockedFlag` 残留误锁；锁屏/超时立即原生擦除会话；剪贴板代次竞态 | `SafStorageModule.kt:94-100,557-565`；`VaultCoordinator.tsx:674-679` | 熄屏/超时/锁屏直接调用 Kotlin 原生 → Rust `lock()` 清零；标志按会话消费或移除；剪贴板代次判断改为严格不等与自身事件去抖 | 阶段 2 | 熄屏/锁屏/后台超时/多 Activity 仪器化测试；剪贴板后台清除测试 |
| F14 | Argon2 OOM 回退与自研 C | `NativeCryptoModule.kt:122-171`；`argon2_jni.c` | Rust `argon2` crate 替代 C；明确内存上限与错误码，不二次放大 OOM；删除 BC | 阶段 1（核心）/阶段 4（清场删除） | 低内存参数/超限/真实参数解锁测试；RFC 9106 向量 |
| F15 | 旧版 `src/storage` WebDAV 状态机/Etags 迁移与 safety | `sync-engine.ts`、`webdav.ts` 语义完整但旧实现需保留安全边界 | Rust 负责 URL/ETag/条件写/冲突状态机；Kotlin OkHttp 只做传输；保留禁重定向/跨源/强 ETag/HEAD 探测 | 阶段 1/2 | 原 `tests/storage` 对应语料/场景（304/412/无 ETag/跨源 PROPFIND）移植 + 传输集成测试 |
| F16 | 正式签名与版本门禁/CI 重建 | §5.4 | Rust + Gradle CI 全链路；版本单一事实源；移除 Bun/TS 工具链；构建产物度量报告 | 阶段 4 | CI 实跑全绿；APK 体积/冷启动/解密耗时对比报告 |

---

## 7. 阶段 0 基准语料库方案与实际执行记录（已导出，等待最终验收）

### 7.1 仓库可行性与旧 TS 引擎限制（已核实）

1. **旧 TS fallback 不支持 Twofish**：`src/kdbx/crypto-fallback.ts:31-138` 未实现 `twofishCbcEncrypt/Decrypt`（`CryptoProvider` 可选方法，`vault.ts:152-180`），因此纯 JS/Node 语料导出脚本只覆盖 AES/ChaCha20；Twofish 夹具（F10/F11）与独立互操作样本（F15）按 §9 决策 1 通过 `external/` 对接外部 KeePass/KeePassXC 与旧 Kotlin 校验路径，不给旧 TS 引入新依赖。
2. **阶段 0 执行前仓库没有 KDBX 外部夹具**：`tests/` 仅 9 个 `.ts` 测试文件，全部是自环回合成库；阶段 0 新建 `rust/vault-core/tests/fixtures/kdbx/external/` 仅含样本说明与待补登记，不伪造外部样本。
3. **`.gitignore` 原禁止 `*.kdbx` / `*.key` / `*.keyx`**：阶段 0 已添加带 `!` 的精准例外，仅放行 `rust/vault-core/tests/fixtures/kdbx/**/synthetic-*.kdbx|key|keyx`（含 `external/` 子目录）；其他命名的 KDBX/密钥文件仍保持忽略，已用 `git check-ignore -v` 正反例验证。
4. **旧测试 KDF 参数过低**：`FAST_KDBX4 = { kdfIterations: 1, kdfMemoryKiB: 1024, kdfParallelism: 1 }`、`FAST_KDBX3 = { aesRounds: 200 }`（`tests/kdbx/vault.test.ts:12-16`），不可作为生产参数性能/兼容证据；新语料包含真实生产预设档位（Argon2id 16 MiB/2、64 MiB/3 等）。
5. 旧引擎 API 足以导出语义基线：`VaultModel`（`src/kdbx/types.ts:288-344`）提供 `listGroups/listEntries/getEntry/readField/readAttachment/readHistoryEntry/listDeletedObjects/getCryptoSettings` 等；旧 `createVault` 接受 `version/cipher/kdf/kdfIterations/kdfMemoryKiB/kdfParallelism/aesRounds`（`:181-193`）。
6. 旧 TS `createVault` 的随机盐/IV/seed 来自 `crypto.randomBytes`，时间来自 `new Date()`；导出脚本使用**确定性 `CryptoProvider` wrapper（保留真实 @noble/@xmldom/pako 算法，仅替换 `randomBytes` 为每夹具固定 seed 的 SHA-256 计数器流）与固定系统虚拟时钟 `2026-01-01T00:00:00.000Z`**实现字节可复现，无需改动业务代码。实际执行结果见 §7.6。

### 7.2 夹具矩阵（≥12 组；含真实 KDF 档位与 Twofish 外部来源）

| ID | KDBX 版本 | Cipher | KDF（生产档位/专项） | 凭据边界 | 结构特性 | 生成来源 |
|---|---|---|---|---|---|---|
| F01 | 4.1 | AES-256-CBC | Argon2id 16 MiB / 2 / p2（极速预设） | 密码 + XML v2 密钥文件 | gzip；多级分组、受保护/非保护自定义字段、附件、History、回收站+墓碑、REF、多 URL、TOTP（含 Steam） | TS 导出脚本 |
| F02 | 4.1 | ChaCha20 | Argon2d 16 MiB / 2 / p2 | `password: null` + XML v2 密钥文件 | gzip；基础条目 | TS 导出脚本 |
| F03 | 4.1 | AES-256-CBC | AES-KDF 60000 轮 | `password: ""` + 32B 原始密钥文件 | gzip；基础条目 | TS 导出脚本 |
| F04 | 4.1 | ChaCha20 | Argon2id 64 MiB / 3 / p2（平衡预设） | 仅密码 | **无压缩**；Unicode/XML 特殊字符（`& < >`、emoji）、60 个受保护字段、TOTP 多格式 | TS 导出脚本 |
| F05 | 4.0 | AES-256-CBC | AES-KDF 60000 轮 | `password: null` + 64B Hex 密钥文件 | gzip；基础条目 | TS 导出脚本 |
| F06 | 4.0 | ChaCha20 | Argon2d 16 MiB / 2 / p2 | `password: ""` | gzip；基础条目 | TS 导出脚本 |
| F07 | 3.1 | AES-256-CBC | AES-KDF 60000 轮 | 密码 + XML v1 密钥文件 | Salsa20；KDBX3 附件/History | TS 导出脚本 |
| F08 | 3.1 | AES-256-CBC | AES-KDF 100000 轮 | `password: null` + **0 字节二进制**密钥文件 | gzip；基础条目 | TS 导出脚本 |
| F09 | 3.1 | AES-256-CBC | AES-KDF 60000 轮 | 显式空密码 `""` | gzip；基础条目 | TS 导出脚本 |
| F10 | 4.1 | **Twofish-CBC** | Argon2id 16 MiB / 2 / p2 | 仅密码 | gzip；基础条目 | 外部 KeePass/KeePassXC 与旧 Kotlin 校验（`external-pending`，待补） |
| F11 | 4.0 | **Twofish-CBC** | AES-KDF 60000 轮 | 密码 + 32B 密钥文件 | gzip；基础条目 | 外部 KeePass/KeePassXC 与旧 Kotlin 校验（`external-pending`，待补） |
| F12a | 4.1 | AES-256-CBC | Argon2id 16 MiB / 2 / p2 | 密码 | 仅附件变更合并场景（base/local/remote） | TS 导出脚本（已生成） |
| F12b | 4.1 | AES-256-CBC | Argon2id 16 MiB / 2 / p2 | 密码 | 远端组墓碑合并场景（base/local/remote） | TS 导出脚本（已生成） |
| F12c | 4.1 | AES-256-CBC | Argon2id 16 MiB / 2 / p2 | 密码 | 远端组元数据变更合并场景（base/local/remote） | TS 导出脚本（已生成） |
| F12d | 3.1 | AES-256-CBC | AES-KDF 60000 轮 | 密码 | KDBX 3.1 History 附件升级（3.1→4.1）缺陷夹具 | TS 导出脚本（已生成） |
| F13 | 4.1 | AES-256-CBC | Argon2id 64 MiB / 3 / p2 | 密码 | 1000+ 条目/大量标签与搜索词的大库性能夹具（不入库大二进制，运行时生成） | 阶段 1 Rust 测试运行时生成 |
| F14 | 4.1 | AES-256-CBC | 继承 F01 | 继承 F01 | 派生篡改/畸形族 a–h：密文/头哈希/头 HMAC 篡改、截断、非法压缩标记、超限 KDF 内存、压缩炸弹、未知外层头字段 | 派生脚本（已生成） |
| F15 | 4.1 / 4.0 / 3.1 | 混合 | 生产档位 | 混合 | 外部独立 KeePass 客户端生成的至少 2–3 份互操作样本（不依赖本仓库编码器） | KeePass 2.x / KeePassXC（`external-pending`，待补） |

说明：KDBX 3.1 规范只纳入 AES-256/Twofish（ChaCha20 为 KDBX 4 起算法，避免非法组合）；Argon2id 128 MiB/4（高强预设）可作为性能专项额外生成。所有夹具均为**明确标注的合成数据**（`SYNTHETIC-TEST-ONLY-...` 凭据），不包含任何真实密码库或密钥。阶段 0 实际已生成 F01–F09（9 份单库 + 6 份密钥文件）、F12a–F12d（10 份 `.kdbx`）、F14a–F14h（8 份 `.kdbx`）；F10/F11/F15 待外部样本补入，F13 待阶段 1 运行时生成。

### 7.3 确定性导出脚本（已实现并执行）

- 实际路径：`tools/fixtures/export-kdbx-fixtures.mts`（仅测试工具，不进入应用 bundle；阶段 4 删除 TS/Bun 工具链后，由已入库夹具与 Rust 测试独立运行）。
- 实现方式（不改业务代码）：
  1. 包装 `createFallbackCryptoProvider()`：保留真实 `@noble`/`@xmldom`/`pako` 算法实现，仅将 `randomBytes(n)` 替换为基于每夹具固定 seed 的 SHA-256 计数器流（`zerovault-stage0-fixture-v1|<seed>|<counter>`），这是确定性测试夹具，不是 Mock 加密算法；
  2. 用受控 `FixedDate` 固定虚拟时钟（起点 `2026-01-01T00:00:00.000Z`）并固定 `TZ=UTC`，使 `createdAt/History/ExpiryTime/DeletedObjects` 可复现；
  3. 按 §7.2 矩阵调用旧 TS `createVault`/`upsertGroup`/`upsertEntry`/`addAttachment`/`deleteEntry`/`deleteGroup`/`emptyRecycleBin` 等真实引擎接口写出 `synthetic-*.kdbx` 与密钥文件；F12a/b/c 另保存 `base/local/remote` 三份库，F12d 构造 KDBX 3.1 History 附件缺陷夹具，F14a–h 从 F01 派生篡改/畸形夹具（含重新计算合法头哈希/HMAC 与加密路径的未知字段、压缩炸弹样本）；
  4. 用旧 TS `loadVault` 读取每个夹具并导出语义基准 JSON（§7.4）；F14 负例捕获实际 `VaultError.code`，F14h 额外验证旧引擎读入但写回丢弃未知外层头字段 `0x7f`；
  5. 生成 `manifest.json`（`schemaVersion`、`deterministicClock`、`randomPolicy`、`gitIgnoreException`、`counts`、`fixtures`、`files`；fixture 记录格式/KDF/凭据、文件大小与 SHA-256、语义基准摘要与预期结果）；`intentional-divergences.json` 记录 D01–D07 草案（D01/D02/D03/D06 有实际旧引擎观察值，D04 为夹具构造+旧代码路径记录，D05/D07 留给阶段 1 单元测试）。
- 外部来源夹具：`external/README.md` 记录 F10/F11/F15 的样本要求、合成凭据约定与验证流程；当前状态 `external-pending`，未伪造文件；阶段 1 Rust 必须能打开补入后的外部样本。
- **有意行为修复的基准策略**：旧 TS 引擎存在 §6 中已知缺陷（合并附件/非 String 字段/组墓碑/组元数据、孤儿 `binaries4`、升级 History Ref 等）。对这些点不把旧错误行为当正确基准，差异记录在 `intentional-divergences.json`（fixtureId → 缺陷 ID → 旧输出观察 → 规范期望值 → 验证方式）；其余全部要求语义 diff = 0。此清单需随阶段 0 验收确认。

### 7.4 语义基准 JSON 实际结构

- 常规夹具（F01–F09 与 F12d 等）：顶层包含 `schemaVersion`、`fixtureId`、`synthetic: true`、`source`、`fixtureFile`、`credentials`、`semantic`（必要时附 `featureNotes` 或 F12d 的 `preUpgradeConstructedState` 等）。`semantic` 由旧 `VaultModel` 导出：`name`、`description`、`format`、`cryptoSettings`、`recycleBinEnabled`、`recycleBinId`、`groups`、`entries`、`deletedObjects`、`autofill`；条目含 `summary`（UUID/分组路径/标题/用户名/URL/标签/过期/回收站/时间戳等）、`fields`、`customFields`、`notes`、`attachments`（id/name/size/sha256）、`history`、`totp`（解析后的算法/编码/码值，解析失败为 null）。
- F12a/b/c（合并场景）：顶层含 `familyId`、`defectIds`、`description`、`credentials`、`files`（base/local/remote 文件摘要）、`ids`、`states`（base/local/remote 状态）、`oldEngineMerge`（实际旧引擎合并报告与合并后状态/附件/分组观察）与 `expectedNewBehavior`（阶段 1 必须满足的规范断言）；F12d 另含 `oldEngineUpgradeBehavior` 与 `expectedNewBehavior`。
- F14a–g（负例族）：顶层含 `familyId`、`outcome: "error"`、`expectedError` 与 `actualOldEngineError`（实际 `VaultError.name/code/message`）；F14h 含 `outcome: "ok"`、`unknownHeaderField`、`oldEnginePreservedUnknownHeaderOnWrite: false` 与加载后的 `semantic`。
- 凭证描述字段为 `{ passwordMode: "password|empty-password|no-password", password, keyFile }`；所有密码均为显式 `SYNTHETIC-TEST-ONLY-...` 合成值。时间在固定虚拟时钟下写出 ISO，比较时规范化到毫秒 UTC。

### 7.5 外部 KeePass 样本与测试入口（外部样本待补）

- 实际目录：`rust/vault-core/tests/fixtures/kdbx/external/`，说明见 `external/README.md` 与上级 `README.md`；F10/F11/F15 当前标记 `external-pending`，不得伪造或跳过校验。
- 待补外部样本：F10（4.1 Twofish-CBC Argon2id 16 MiB/2/p2，仅密码）、F11（4.0 Twofish-CBC AES-KDF 60000 轮，密码+32B 密钥文件）、F15（KeePass 2.x/KeePassXC 生成的 2–3 份独立互操作样本）；补入后在 `external/samples.json` 登记生成器/版本/合成凭据等，并由旧 Kotlin/BouncyCastle 校验路径验证。
- F13（1000+ 条目大库）不入库大二进制，由阶段 1 Rust 测试代码运行时按需生成。
- 测试入口（阶段 1 实现）：旧 TS 侧 `tests/kdbx/fixtures.test.ts` 核对语料语义基准与旧引擎往返；Rust 侧 `rust/vault-core/tests/fixtures.rs` 读取已入库夹具与外样本并断言语义/错误码/写回互操作；阶段 2 Android 侧从旧测试设备/合成目录验证旧私有文件与 Keystore 信封升级读取。

### 7.6 实际执行命令与验证结果（2026-12-18）

```bash
# 导出（重复执行两次并对全部文件 sha256sum 比对）
bun tools/fixtures/export-kdbx-fixtures.mts --out rust/vault-core/tests/fixtures/kdbx
diff -u /tmp/fx-hash1.txt /tmp/fx-hash2.txt   # 无输出 = 两次输出逐文件 SHA-256 一致

# 静态检查与既有测试
bun run check                                  # tsc --noEmit 通过
bun run test                                   # 9 个测试文件 / 44 个用例全部通过

# 忽略规则正反例
git check-ignore -v rust/vault-core/tests/fixtures/kdbx/synthetic-f01-kdbx41-aes-argon2id-full.kdbx
git check-ignore -v rust/vault-core/tests/fixtures/kdbx/synthetic-f01-keyfile-v2.keyx
git check-ignore -v rust/vault-core/tests/fixtures/kdbx/external/synthetic-f10-test.kdbx
git check-ignore -v rust/vault-core/tests/fixtures/kdbx/real-not-allowed.kdbx  # 命中 *.kdbx（验证后已删除临时文件）
```

**生成清单（`rust/vault-core/tests/fixtures/kdbx/`）**：
- `synthetic-*` 共 54 个文件、222,180 字节：27 个 `.kdbx` + 6 个密钥文件（F01/F02/F03/F05/F07/F08）+ 21 个 `.semantic.json`（F01–F09、F12a–F12d、F14a–F14h）。
- `manifest.json`：`schemaVersion=1`、`fixtureRoot`、`deterministicClock`（`baseIso=2026-01-01T00:00:00.000Z`）、`randomPolicy`、`gitIgnoreException`、`counts={committedSyntheticKdbx:27, committedKeyFiles:6, committedSemanticJson:21, externalPending:3, runtimeGenerated:1}`、`fixtures`（F01–F15 共 18 项）、`files`（54 项文件大小/SHA-256）。
- `intentional-divergences.json`：`schemaVersion=1`、`status="draft-for-stage-1"`，D01–D07 草案；F12a 旧引擎 `updatedEntries=0` 且附件仍为旧哈希，F12b 远端已删组仍存在，F12c 组元数据未应用，F12d 升级前 History Ref 与当前 Ref 均为 `1`。
- `external/README.md`：记录 F10/F11/F15 待补样本、`samples.json` 登记字段与验证流程；F13 不入库，阶段 1 运行时生成。
- F14 实际错误码：F14a/b `INTEGRITY_FAILURE`、F14c `INVALID_CREDENTIALS`、F14d `INVALID_FILE`、F14e `UNSUPPORTED_ALGORITHM`、F14f/g `RESOURCE_LIMIT`；F14h 旧引擎读取成功但写回丢弃未知外层头字段（`oldEnginePreservedUnknownHeaderOnWrite=false`）。
- 未改动 `src/`、`android/` 业务代码；新增 `tools/fixtures/export-kdbx-fixtures.mts`、夹具目录与 `.gitignore` 精准例外，更新本蓝图与文档索引。
- 已知限制：F10/F11/F15 外部样本与 `external/samples.json` 待补；F13 待阶段 1 运行时生成；阶段 1 Rust 全量门禁尚未执行（尚未进入阶段 1）。

---

## 8. 阶段 1–4 蓝图与门禁（执行摘要）

### 8.1 阶段 1：Rust 核心与 UniFFI 管线

- 建立 `rust/Cargo.toml` workspace（`vault-core`、`vault-ffi`）与 Release profile（`lto=true`、`opt-level="z"`、`strip=true`、`codegen-units=1`）；固定 Rust 工具链与 `Cargo.lock`。
- `vault-core`：按 §2.2 实现全部 KDBX/crypto/业务域；引入真实生产参数测试与标准向量（Argon2 RFC 9106、HMAC-SHA256/HMAC-SHA1 TOTP RFC 6238、AES-CBC/GCM 已知向量、gzip/XML 边界、PSL 数据测试）；采用 `zeroize`/`secrecy`，所有秘密结构实现 `ZeroizeOnDrop`，测试验证 lock/错误路径清零。
- UniFFI 接口先定型粗粒度 DTO 与错误枚举、会话句柄、私有路径/64KB 分块流式协议（见 §2.2）；使用 `cargo expand`/绑定生成验证 Kotlin API；优先 `cargo-ndk` + `uniffi-bindgen` + Gradle `Exec` 任务，若限时尝试 Gobley 不兼容则立即切回。
- **0ms 生物识别缓存兼容**：在 `vault-core` 中对齐旧 TS `computeKdfFingerprint` 的精确拼接与 `hex(SHA-256(meta || salt))` 算法（§2.2），并用旧版 `sealed/*.bio.json` 格式夹具验证：`cachedKdfFingerprint` 匹配且 `cachedTransformedKeyB64` 为 32 字节时跳过 KDF（KDF 调用次数 = 0），盐/参数变更或缓存篡改时透明回退完整 KDF。
- 修复 §6 的 F7–F11、F14 及全部 KDBX 语义缺陷；旧引擎作为对照生成语料与基准，除 `intentional-divergences.json` 外语义 diff = 0。
- **门禁**：`cargo clippy --workspace --all-targets -- -D warnings` 零警告；`cargo test --workspace` 全绿；所有语料 diff = 0；Rust 写出的 `.kdbx` 可被旧 TS 引擎打开（Twofish 按确认后的独立校验方式）；生成 Kotlin 绑定可被 Android 库编译。

### 8.2 阶段 2：Kotlin 原生系统层解耦与原位继承 PoC

- 新建原生模块并与 `vault-ffi` 接通：`VaultSessionRepository`/`SessionHolder`（持有解锁对象、lock 清零、并发互斥）、`KeystoreVaultManager`、`SafDocumentStore`、`ProfileStoreV1`、`WebDavTransport`、`Autofill` 直连、QR、剪贴板/熄屏/FLAG_SECURE 控制器；清理旧 RN 胶水（保留旧 RN 壳可在阶段 3 前对照运行，不发布带双写冲突的混合格式）。
- 实现 §4.7 版本化迁移（旧 v0 读兼容、损坏隔离、备份原子写）；`profiles.json` 读取器同时兼容旧数组 v0 与对象信封 v1，阶段 2 副本目录验证迁移，阶段 3/4 Compose 成为唯一写入者后启用 v1 写入（接受单向升级）。
- 落地 §6 系统类 F1–F6、F12、F13；Autofill 认证 Activity 使用原生 UI（Compose 或原生组件）+ Rust 会话解锁，不启动 RN；`AutofillService.onFillRequest` 在后台线程查询 Rust 候选，避免主线程阻塞；补齐 Inline XML 属性与 PSL/签名校验；预留 `SessionQuery` 给未来 `CredentialProviderService`。
- WebDAV：Kotlin OkHttp 按 64KB 分块流式传输 + Rust 同步状态机/ETag 决策；SAF 外部写入备份失败必须中止；私有沙盒文件传规范化路径给 Rust `std::fs` 直接读写/原子替换，外部 SAF 文档由 Kotlin 64KB 分块桥接。
- **门禁**：`./gradlew testDebugUnitTest` 全绿（新增 Kotlin 单测覆盖新管理器/迁移/分块流式读写）；在模拟器/真机验证锁态 Autofill 无 RN 组件直接拉起原生解锁并回填；旧版私有数据、Keystore v1/v2 信封与 SAF URI 覆盖升级原位读取通过；建议同步添加 Android 仪器化回归（Keystore/Biometric、SAF、Autofill），弥补旧仓空白。

### 8.3 阶段 3：Jetpack Compose UI 全量重构

- 搭建 Compose 工程：Design Token（来自 `design-tokens.json` 生成 Kotlin；对比度门禁保留 80 组）、字体/尺寸/圆角/动效、48dp 触控、i18n（`zh-CN`/`en`）；`MainActivity` 单 Activity + 导航图 + 分层 ViewModel（§3.4）。
- **强制按 5 个垂直切片逐片交付**（每片完成后必须通过编译 + 单元测试 + 该切片对应界面/交互冒烟验证，才可进入下一片，禁止一次性大改）：
  1. 档案管理 / 解锁（`UnlockScreen` + `SourceSetupScreen` 核心建库/WebDAV 流程）
  2. 主列表 / 分组 / 即时搜索 / 回收站 / 2FA 实时
  3. 条目详情（TOTP、复制、附件内存预览/导出、历史）
  4. 条目编辑 / 密码生成器 / 离线扫码 / TOTP 导入
  5. 数据源配置（WebDAV 目录浏览器/测试连接/编辑）、冲突处理、导入器与合并、设置、修改主密码/密钥、加密设置、诊断、大字页（全部 13 屏闭环）
  每片验收记录（实际编译/单测命令与结果、功能勾选）先写入本文件 §0/切片清单，再开始下一片。
- 保留安全语义：默认 `FLAG_SECURE`；宿主内安全确认/弹层（避免独立安全窗口泄露）；剪贴板敏感标记与清除；只读模式；附件预览内存化且关闭/后台归零；密码显示倒计时与自动隐藏；线程纪律（无 Composable/列表回调内 FFI）。
- **门禁**：13 屏功能对齐清单全部勾选（含 17 组件等价交互、宽屏 Master-Detail、旋转/深浅色/系统字号/键盘/预测性返回）；进程回收（`SavedStateHandle`/重新解锁）与配置变更健壮；1000+ 条目列表滑动无掉帧且性能剖析中 Composable 重组/列表 item 无 FFI 调用；`./gradlew testDebugUnitTest` + Compose UI 测试/必要仪器化测试通过。

### 8.4 阶段 4：彻底清场、包体瘦身与全量验收

- 删除 `src/`、`tests/` 旧 TS 运行时依赖（在保留语料/基准迁移到 Rust 测试树或独立 fixtures 后）、`index.js`、Metro/Babel/TS 配置、`package.json`/`bun.lock`/`node_modules`、`docs` 中失效的 TS 引用；删除 `NativeCryptoModule.kt`、`Kdbx4NativePayload.kt`、`NativeArgon2.kt`、`argon2_jni.c`、RN `OnLoad.cpp`/旧 CMake 链、BouncyCastle 依赖（如尚未删除）与 `Cross` 兼容模块。
- 收紧 `proguard-rules.pro`：移除 BouncyCastle keep-all、收敛 CameraX/ZXing 规则、保留 Compose/Rust JNI/UniFFI 生成的正确 keep；启用 ABI 分包（`arm64-v8a` 主包/按需拆分），验证 R8 混淆下全功能可用。
- 更新 CI 与门禁（§5.4）；添加 `apksigner verify --print-certs` 签名断言；更新 AGENTS.md/README/架构文档/新增 ADR 与 CHANGELOG。
- **门禁**：Rust（clippy/test/Android 目标构建）+ Android（Gradle 单测、Lint、Compose 测试、assembleRelease）全套 CI 通过；输出重构前后 **APK 体积、冷启动耗时、KDBX 解锁/解密耗时**对比报告；全量 13 屏手工/仪器化验收与旧数据覆盖升级验收结论。

---

## 9. 已确认决策记录（阶段 0）

项目负责人已确认以下决策，作为阶段 0–4 的执行基线（取代原“待确认事项”）：

1. **Twofish 基准来源**：按建议执行。TS 导出脚本覆盖全部 AES/ChaCha20 语料；F10/F11 Twofish 夹具与 F15 独立互操作样本通过 `external/` 目录对接外部 KeePass/KeePassXC 样本与旧 Kotlin 校验路径，**不给旧 TS 引入新依赖**。Rust 写出的 Twofish `.kdbx` 由外部 KeePass 客户端 + 旧 Kotlin 解密路径双重验证。
2. **夹具存放策略（修订）**：考虑到阶段 4 会删除 TS/Bun 工具链，改为将小型合成夹具入库：
   - 在 `.gitignore` 为共享目录 `rust/vault-core/tests/fixtures/kdbx/` 添加精准例外，仅放行文件名以 `synthetic-` 开头的 `.kdbx`/`.key`/`.keyx` 合成夹具（覆盖 `external/` 子目录）；
   - F01–F12、F14 的小体量合成 `.kdbx`/密钥文件与语义基准 JSON、`manifest.json`、`intentional-divergences.json` 一并入库（已确认不含真实凭据，全部显式标注合成）；
   - **仅 F13（1000+ 条目大库）不入库大二进制**，改为在 Rust 阶段由测试代码运行时按需生成。
3. **`profiles.json` v1**：读取器同时兼容旧数组 v0 与对象信封 v1（`{"schemaVersion":1,"profiles":[...]}`）；迁移前备份旧文件；阶段 2 副本目录验证；阶段 3/4 新 Compose App 接管写入后正式切 v1，**接受单向升级**（升级后旧 RN APK 不再读取新文件）。
4. **正式签名与 `debug-fallback`**：按“当前 GitHub Actions Secrets 未配置正式签名、历史公开包为 debug 签名”实际情况执行（阶段 0 只读核查：`gh secret list -R zerobiubiu/ZeroVault` 为空，`gh release list` 仅历史 `v0.1.3`，`docs/changes/0005:34` 记载其使用开发签名回退）。收紧发布门禁：tag 发布缺少任一正式签名 Secrets 直接失败，删除 tag 的 debug 回退路径；构建后增加 `apksigner verify --print-certs` 断言证书非仓库 `debug.keystore`（与固定正式证书 SHA-256 比对）；后续正式版发布公告注明现有 debug 签名包用户需先导出 `.kdbx` 备份、卸载旧版重装、重新配置来源并重新启用生物识别。
5. **SAF 写前备份轮转**：保持每 URI 单槽覆盖，不扩展 5 份轮转；阶段 2/3 同步修正设置页“最近 5 份”文案。
6. **自定义受信任浏览器**：按 fail-closed 执行——持久化签名证书 SHA-256 指纹，每次填充校验；旧 `customTrustedBrowsers` 包名记录升级后标记为“待重新确认签名”，不自动放行；同步纳入 `settings.json` schemaVersion。
7. **补充架构约束（已写入 §2.2/§4/§8）**：
   - **I/O 边界简化**：应用私有沙盒文件直接向 Rust 传经 `canonicalPath` 校验的路径，由 Rust `std::fs` 读写与原子替换，不折腾跨界 `fd`；外部 SAF `content://` 文档统一由 Kotlin 按 64KB 分块流式拷贝/桥接，避免非 seekable 云 Provider `fd` 与 Base64 整文件峰值。
   - **构建管线止损**：Gradle 9.4.1 + AGP 9.2.1 下阶段 1 优先 `cargo-ndk` + `uniffi-bindgen` + Gradle `Exec` 任务；若尝试 Gobley 限时快速验证，不兼容立即切回，不消耗时间。
   - **0ms 生物识别缓存兼容**：阶段 1 `vault-core` 对齐旧 TS `computeKdfFingerprint` 算法（`meta` 管道拼接 + `hex(SHA-256(meta || salt))`），确保老用户 `cachedTransformedKeyB64` 覆盖升级后直接命中，不回退慢解。
   - **阶段 3 切片交付**：严格按 §8.3 的 5 个垂直切片逐片交付并跑通编译、单测与对应冒烟后再进入下一片，禁止一次性大改。
8. **阶段 0 验收**：蓝图与语料库产出后由项目负责人进行最终验收，确认后才能进入阶段 1。

---

## 10. 阶段 1 实际执行与验证记录（2026-12-18，已验收）

### 10.1 交付范围

- **Rust workspace**（`rust/`）：`Cargo.toml` 固定 release profile（`lto=true`、`opt-level="z"`、`strip=true`、`codegen-units=1`、`panic="abort"`），`Cargo.lock` 已锁定；成员为 `vault-core`（纯 Rust、无 Android/JNI 依赖）、`vault-ffi`（UniFFI 桥接与流式接口）、`uniffi-bindgen`（本地绑定生成入口）。
- **`vault-core`**：KDBX 3.1/4.0/4.1 读写（AES-256-CBC / ChaCha20 / Twofish-CBC；AES-KDF / Argon2d/id v0x10/v0x13；gzip/none；Salsa20/ChaCha20 内层流）、凭据语义（`None` / `Some("")`、XML KeyFile v1/v2、32B 原始、64B Hex、0 字节二进制）、UUID 索引、分组/条目 CRUD、附件/历史/回收站/墓碑、`{REF:...}` 防循环、搜索索引、多端合并、KDBX 3.1→4.1 升级、TOTP/Steam/Google 迁移码、导入器（XXE 防护）、密码/词组/PIN 生成器、标准 PSL、WebDAV 同步状态机；补齐 F7–F11、F14 修复；`zeroize` 擦除与 `lock()` 并发互斥；`computeKdfFingerprint` 对齐旧 TS（差分 9/9，见 §10.3）。
- **`vault-ffi`**：不透明 `VaultSession`（UniFFI Object），按需单字段读取、最小无密摘要、附件 64KB 分块读取、Autofill/Passkey 共用 `query_entries`（域名/包名/文本）、解锁耗时诊断、`create_vault_session`、`save_to_private`（组件级 canonical 路径校验 + 同目录临时文件 + `sync_all` + 原子 rename）、`begin_external_save` / `begin_external_unlock` 64KB 分块流（单次与总量上限、中止清零）、`export_biometric_kdf_cache`、统一结构化 `FfiError`（Kotlin `detail` 字段避免与 `Throwable.message` 冲突）；`uniffi.toml` 启用 Android cleaner。
- **Android Gradle 接入**（`android/app/build.gradle`）：新增 `cargoBuildRust`（`cargo-ndk` 构建 `arm64-v8a` / `armeabi-v7a` / `x86` / `x86_64` 四 ABI，`-PzerovaultRustAbis` 可覆盖）、`cargoBuildRustHost`、`generateUniffiBindings` 三个 `Exec` 任务；`preBuild` 依赖前两者与绑定生成；接入生成 Kotlin 源集与 `jniLibs`；加入 `net.java.dev.jna:jna:5.15.0@aar`。未修改任何现有 `src/` 或 `android/` 业务逻辑代码。
- **夹具薄记**：阶段 0 的合成夹具与语义基准保持入库；新增脚本 `tools/fixtures/verify-kdf-fingerprints.mts`、`tools/fixtures/verify-ts-interop.mts`；`.gitignore` 增补 `rust/target/`。

### 10.2 环境与依赖

- Windows（Git Bash），`rustc 1.99.1` / `cargo 1.99.1` / `rustup 1.29.3`；经项目负责人同意安装 `cargo-ndk 4.1.2` 与 Android targets：`aarch64-linux-android`、`armv7-linux-androideabi`、`i686-linux-android`、`x86_64-linux-android`。
- Android：Gradle 9.4.1、AGP 9.2.1、Kotlin 2.2.0、compileSdk 37 / minSdk 24 / targetSdk 36、NDK `27.1.12297006`；构建使用命令级 `JAVA_HOME` / `ANDROID_HOME`，未改系统环境变量。
- Bun 1.4.5 / TypeScript 6.0.3 / Vitest 5.1.1。

### 10.3 实际验证命令与结果

1. **Rust 格式与 Clippy**
   - `cd rust && cargo fmt --all -- --check` → 通过（无 diff）。
   - `cd rust && cargo clippy --workspace --all-targets -- -D warnings` → `Finished dev profile`，0 警告、exit 0。
2. **Rust 全量测试**
   - `cd rust && cargo test --workspace` → 全部通过（28/28）：`tests/domain.rs` 9、`tests/fixtures.rs` 6（F01–F09 语义基线、F12a–d 缺陷修复断言、F14a–h 负例与未知外层头保留、F7/F8/F9/F14 专项、F10/F11/F15 `external-pending` 显式提醒测试）、`tests/safety_ops.rs` 6（凭据语义/KeyFile、标准向量、锁与并发清零、孤儿附件回收、资源上限/极大时间戳）、`tests/scale.rs` 1（运行时生成 F13 1200 条目创建/搜索/合并/往返）、`vault-ffi/tests/ffi_session.rs` 6（F01 FFI 会话、按需读取与 TOTP、附件多块、路径校验/原子写、外部流式往返、并发锁定）。
   - 说明：`KDF` 差分与互操作脚本实际运行见下；F10/F11/F15 外部样本仍为 `external-pending`，测试 `external_pending_samples_are_explicitly_tracked` 遍历 manifest 断言其未补入并输出提醒（`cargo test ... -- --nocapture` 可见），未伪造（见 10.4）。
3. **旧 TS 引擎 / 差分互操作**
   - `bun run verify:all` → 版本一致性 `0.7.0` 通过；设计令牌 80 组对比度最低 `5.37:1` 通过；`tsc --noEmit` 通过；Vitest `Test Files 9 passed (9)`、`Tests 44 passed (44)`。
   - `bun tools/fixtures/verify-kdf-fingerprints.mts` → `KDF fingerprint + transformedKey 差分一致：9/9（指纹与 32B 派生键逐字节相同）`。
   - `bun tools/fixtures/verify-ts-interop.mts` → `双向互操作通过：9 份（F01–F09，AES/ChaCha20 × KDBX 3.1/4.0/4.1）`，每份 Rust 写出 `.kdbx` 经旧 TS `loadVault` 打开且语义 `diff = 0`；脚本同时提示 F10/F11/F15 `external-pending`。
4. **Android 交叉编译与 Kotlin 绑定**
   - 命令（android 目录）：`JAVA_HOME="C:\Program Files\Android\Android Studio\jbr" ANDROID_HOME="C:\Users\root\AppData\Local\Android\Sdk" cmd.exe /c "gradlew.bat :app:compileDebugKotlin --console=plain"`。
   - 首次完整执行：`cargo-ndk` 编译四 ABI 成功（`Finished release profile`），`generateUniffiBindings` 生成 `uniffi.vault_ffi` Kotlin 绑定（4135 行），Gradle `BUILD SUCCESSFUL in 3m 8s`。
   - 删除 Kotlin 编译输出后强制复跑：`> Task :app:cargoBuildRust UP-TO-DATE`、`:app:cargoBuildRustHost UP-TO-DATE`、`:app:generateUniffiBindings UP-TO-DATE`、`:app:compileDebugKotlin` 实际执行，`BUILD SUCCESSFUL in 19s`；仅输出原有 `MainActivity.kt` / `ZeroVaultPackage.kt` 的 RN 弃用提示（与本次改动无关）。
   - 产物（`android/app/build/rustJniLibs/`，release + strip）：`arm64-v8a/libvault_ffi.so` **1,429,960 B**（1.4 MiB）、`armeabi-v7a/libvault_ffi.so` **1,047,712 B**（1024 KiB）、`x86/libvault_ffi.so` **1,752,476 B**（1.7 MiB）、`x86_64/libvault_ffi.so` **1,718,288 B**（1.7 MiB）。四者均为 ELF stripped 动态库，架构分别确认 aarch64/ARM/x86/x86-64。
5. **未改动声明**：`src/` 与 `android/app/src/main/java/**` 等现有业务代码零改动；仅新增 `rust/`、夹具校验脚本、Gradle 构建接入、`.gitignore` 与文档。

### 10.4 已知限制与待补项

- **F10/F11（Twofish 外部夹具）与 F15（独立 KeePass/KeePassXC 互操作样本）仍为 `external-pending`**：`tests/fixtures.rs::external_pending_samples_are_explicitly_tracked` 在测试侧显式校验并输出补齐提醒；`external/` 未伪造文件；Rust Twofish-CBC 往返与原语零向量已在 `tests/safety_ops.rs` 覆盖，外部客户端样本补齐后需按 `external/README.md` 回填 `external/samples.json` 并验证。
- 阶段 1 验证范围为 Rust 单测/差分/旧 TS 互操作与 Android **编译闭环**；尚未在 Android 模拟器/真机运行 Rust 库（属于阶段 2 原生解耦与回填验证范围）。
- 阶段 1 已由项目负责人验收通过（2026-12-18），阶段 2 已启动并完成实现与门禁实跑；阶段 4 前不删除旧 `src/` 或 `android/` 业务代码。

---

## 11. 阶段 2 实际执行与验证记录（2026-12-18，等待验收）

### 11.1 交付范围

- **原生会话层**：`android/app/src/main/java/com/zerovault/app/core/` 新增 `VaultSessionRepository`、`SessionHolder`（读写锁互斥、`lock()` 立即清空 UniFFI `VaultSession`、锁后统一 `VaultLockedException`）、`NativeCoreProvider`、`ByteEncoding`。私有沙盒文件由 Rust `std::fs` 按规范化路径原子写；外部 `content://` SAF 流按 64KB 分块通过 `ExternalUnlockBuilder`/`ExternalSaveStream` 桥接。
- **原生自动锁库与熄屏**：新增 `AndroidScreenOffLockGuard`/`ScreenOffLockController` 与 `AndroidNativeSessionAutoLockGuard`/`NativeSessionAutoLockController`；`MainApplication` 在 Activity 前后台切换时按 `settings.json#autoLockTimeoutMs` 直接调用 Kotlin→Rust `lock()` 并清空旧 Autofill 快照，不等待 RN 回前台；修复 `screenOffLockedFlag` 残留与并发清理竞态。
- **Keystore 原位兼容**：新增 `KeystoreVaultManager`、`KeystoreAliasPolicy`、`KeystoreEnvelope`、`SealedVaultStore`；`BiometricKeystoreModule` 改为薄 RN 兼容层。保留 `zv_bio_*` v1（无 AAD）/v2（版本化别名 + AAD）、`zv_dev_*` 设备密钥、StrongBox 优先/TEE 回退、Class 3 `BiometricPrompt` `CryptoObject` 与 `promptInFlight` 单飞；修复旧别名清理竞态。
- **版本化存储与迁移**：新增 `PrivateFileStore`、`ProfileStoreV1`、`SettingsStoreV1`；原位兼容 `profiles.json` v0 数组/v1 信封、`settings.json` v0/v1 与 `sealed/*.json` 信封；损坏文件先隔离到 `corrupt/` 再抛 `StoreCorruptionException`，未知高版本 fail-closed；迁移前写 `.bak.v0.*` 备份；`customTrustedBrowsers` 旧包名只转为「待重新确认签名」。新增 `TrustedBrowserSettingsBootstrap` 接入启动期加载。
- **SAF 与剪贴板修复**：新增 `SafDocumentStore`（外部写前备份失败抛 `SafBackupException` 并中止写；64KB 分块流式读写；私有单槽备份路径 `backups/saf_<hash>.bak.kdbx`）；`SafStorageModule` 改为委托新实现；新增 `ClipboardGuard`/`AndroidClipboardPort`，修复剪贴板代次竞态并保留 Android 13+ `EXTRA_IS_SENSITIVE` 与后台定时清除。
- **Autofill 原生化**：`autofill_service_config.xml` 补齐 `android:supportsInlineSuggestions="true"`；`AutofillSecurityMatcher` 改用 Rust `psl` 域名匹配并校验包名 + 安装签名 SHA-256 指纹，内置异常摘要清理，旧自定义浏览器 fail-closed；新增 `AutofillSessionQuery` 抽象（Autofill/未来 Passkey 共用）与 `NativeAutofillSessionQuery`；`ZeroVaultAutofillService` 在 IO 协程直接查询 Rust `VaultSessionRepository`，不再依赖解锁后 60ms 全量明文快照；`AutofillAuthActivity` 改为原生 View 解锁页（不拉起 `MainActivity`/RN），解锁后按需读取字段并构建 `Dataset`/`FillResponse`。
- **WebDAV 与 QR**：新增 `WebDavTransport`（Kotlin OkHttp，方法白名单 GET/PUT/HEAD/PROPFIND、禁重定向、HTTPS MODERN_TLS/显式局域网 HTTP、64KB 流式请求/响应、64 MiB 上限与取消）、`WebDavSyncClient`（驱动 `vault-ffi` 分步同步会话）与 `vault-ffi/src/sync.rs`（pull/push/resolve 状态机 DTO 桥接）；`WebDavNativeModule` 缩为 RN 兼容薄层；`QrCodeDecoder`/`QrScannerActivity` 复用 Y 平面/旋转缓冲并限制相册图片降采样。
- **仪器化测试补缺**：新增 `android/app/src/androidTest/java/com/zerovault/app/Stage2NativeInstrumentedTest.kt`（5 例），覆盖 Android Keystore v1/v2 信封与旧配置读取、MediaStore SAF 分块备份写入、原生 FFI 解锁/锁库、原生 Autofill 解锁页不启动 `MainActivity`、原生 Dataset 构建。
- **阶段 2 复核修正**：`SealedVaultStore.loadRemoteKeyFile` 直接返回旧 `sealed/<id>.rkey.json` 解密后的原始 `keyFileBytes`（含零字节，不再二次 UTF-8/Base64 解码）；`AutofillAuthActivity` 读取旧 `keyFileSource.kind`（兼容 `type`）；`SafDocumentStore.unlockExternalVault` 使用 `use` 关闭 SAF 输入流；`VaultSessionRepository` 增加锁库代次（epoch）拒绝解锁期间锁库后的迟到 bind；`PrivateFileStore` 在 API 26+ 使用 NIO、API 24/25 使用 `File.renameTo` 回退；`WebDavSyncClient` 为请求生成可取消 `requestId` 并提供 `cancelAll()`。

### 11.2 环境与设备

- Windows（Git Bash），`rustc/cargo 1.99.1`、`cargo-ndk 4.1.2`；Android Gradle 9.4.1、AGP 9.2.1、Kotlin 2.2.0，compileSdk 37 / minSdk 24 / targetSdk 36；Bun 1.4.5 / TypeScript 6.0.3 / Vitest 5.1.1。
- 仪器化设备：`Agent_ATD_37`（Android 17 / API 37，x86_64，ATD 镜像），以 `-no-window -no-audio -no-snapshot-save -no-boot-anim -gpu swiftshader_indirect` 无头静默启动，使用 `ANDROID_SERIAL=emulator-5554`；未触碰通过无线调试连接的实体设备。

### 11.3 实际验证命令与结果

1. **Rust 格式、静态检查与全量单测**
   - `cd rust && cargo fmt --all -- --check` → 通过。
   - `cd rust && cargo clippy --workspace --all-targets -- -D warnings` → `Finished ...`，0 警告，exit 0（新 `sync.rs` 的 9 参数 FFI 入口按现有 `vault-core` 约定加 `#[allow(clippy::too_many_arguments)]`）。
   - `cd rust && cargo test --workspace` → **31/31 通过**：`domain.rs` 9、`fixtures.rs` 6、`safety_ops.rs` 6、`scale.rs` 1、`ffi_session.rs` 6、`sync_session.rs` 3（新增 pull/push/冲突 resolve 分步 DTO 测试）。
2. **旧 TS 引擎与设计/版本门禁**
   - `bun run verify:all` → 版本 `0.7.0` 通过；设计令牌 80 组对比度最低 `5.37:1` 通过；`tsc --noEmit` 通过；Vitest `9 passed (9)`、`44 passed (44)`。
3. **Android JVM 单测**
   - 命令（`android/` 目录，命令级注入 `JAVA_HOME`、`ANDROID_HOME`、`ANDROID_SERIAL`）：`cmd.exe /c "gradlew.bat :app:testDebugUnitTest --console=plain"` → `BUILD SUCCESSFUL`。
   - 结果：16 个测试类 XML 汇总 **50 tests / 0 failures / 0 errors / 0 skipped**；新增覆盖：`AutofillStage2Test`（F01 FFI 按需查询、浏览器签名 fail-closed/旧设置迁移）、`WebDavSyncClientTest`（真实 UniFFI 分步同步 + FakeTransport）、`NativeSessionAutoLockControllerTest`（自动锁库 0/超时/回前台取消）、`ProfileStoreV1Test`、`SafDocumentStoreTest`、`ClipboardGuardAndScreenOffTest`、`SealedVaultStoreTest`（原始 rkey 字节）、`VaultSessionRepositoryTest`（锁库代次与解锁中锁库竞态）。
4. **Android 仪器化测试**
   - 命令（`android/` 目录）：`cmd.exe /c "gradlew.bat :app:connectedDebugAndroidTest --console=plain"` → `Starting 5 tests on Agent_ATD_37(AVD) - 17`、`Finished 5 tests`、`BUILD SUCCESSFUL`。
   - 结果 XML：`tests="5" failures="0" errors="0" skipped="0"`；用例：`legacyProfilesSettingsAndSealedKeystoreEnvelopesReadInPlace`、`safContentResolverStreamsExternalDocumentWithBackupAndChunking`、`nativeRepositoryUnlocksPrivateVaultAndLocksOnDevice`、`nativeAutofillBuildsDatasetFromOnDemandEntry`、`nativeAutofillAuthActivityUnlocksWithoutStartingRnMainActivity`。
   - 多 ABI Rust `.so` 重新构建产物（`android/app/build/rustJniLibs/`）：`arm64-v8a` 1,472,064 B、`armeabi-v7a` 1,077,360 B、`x86` 1,807,684 B、`x86_64` 1,770,208 B。

### 11.4 已知限制与残余风险

- **F10/F11/F15 外部样本仍为 `external-pending`**：不伪造外部 KeePassXC/KeePass 样本；补齐后按 `external/README.md` 登记并重跑 Rust/旧 Kotlin 互操作。
- **Autofill 回填边界**：仪器化已证明原生 `AutofillAuthActivity` 可解锁 Rust 会话且不启动 RN `MainActivity`，并用真实 `AutofillId` 构建 `Dataset`；尚未在第三方浏览器/真实输入法候选条上自动完成点击候选→解锁→系统回填的端到端 UI 脚本（依赖后续 Compose/真机验收环境），不得将静态 Dataset 断言等同于系统级回填。**因此阶段 2 状态如实记为「部分通过，等待验收」，不宣称门禁全通过。**
- **硬件能力覆盖**：模拟器覆盖 Android Keystore v1/v2 真实信封读写；StrongBox/TEE 硬件差异、`BiometricPrompt` 真实指纹交互与 OEM Keymaster 回退需真机补充。外部云盘 SAF Provider 的分块流/失败注入只通过 FakeBackend 与 MediaStore 验证，未覆盖所有厂商 Provider。
- **范围纪律**：旧 RN 壳与旧 TS 引擎保留作差分/兼容对照；阶段 3 的 Compose 13 屏与 5 个垂直切片尚未开始，阶段 4 清理与签名收口尚未开始。

### 11.5 后续建议

1. 先补系统 Autofill 候选点击→原生解锁→系统回填的端到端仪器化/手工脚本（或由负责人明确接受 PoC 范围），再请负责人验收阶段 2；验收后按 §8.3 的 5 个垂直切片开始阶段 3，并为每片记录编译/单测/界面冒烟证据。
2. 在真机或具备浏览器的模拟器上补系统 Autofill 端到端验证；补 `external/` 的 F10/F11/F15 样本。
3. 阶段 3/4 接管设置页时同步修正 SAF 备份轮转文案为单槽覆盖，并把 `SettingsStoreV1` v1 写入设为唯一路径（阶段 2 只在副本目录验证迁移）。

---

## 附：阶段 0 核查证据索引

- 私有存储路径/读写：`src/storage/profile-store.ts:37-42,90-270`；`android/app/src/main/java/com/zerovault/app/storage/SafStorageModule.kt:67-71,187-194,223-274,416-455`。
- 类型定义：`src/storage/types.ts:1-143`；`src/native/types.ts:13-19,116-135`；`src/security/session-guard.ts:9-34`；`src/security/generator.ts:42-102`。
- Keystore/别名/信封：`android/app/src/main/java/com/zerovault/app/security/BiometricKeystoreModule.kt:45-53,62-190,234-568,570-643`；`docs/changes/0009-fix-biometric-keystore-illegal-block-size.md`。
- 路由与 13 屏：`src/app/App.tsx:48-52,104,134-184,206-380`；`src/app/state/RouteStack.tsx:15-31`；`src/app/screens/*.tsx`；`src/app/components/*.tsx`。
- 签名与发布：`android/app/build.gradle:81-87,103-138,177-190`；`.github/workflows/release-apk.yml:5-13,52-74,88-157`；`.github/workflows/ci.yml:1-81`；`tools/verify-version.mts:1-56`；`docs/changes/0005-open-source-and-release-ci.md:18,34`。
- KDBX 限制与测试基线：`src/kdbx/crypto-fallback.ts:31-138`；`src/kdbx/vault.ts:152-180,366-402,1466-1665,1676-1940`；`src/kdbx/header.ts:105-149,229-315,418-480`；`src/kdbx/types.ts:181-193,288-344`；`tests/kdbx/vault.test.ts:12-16`。
- 当前设计/审计记录：`docs/changes/0017-ui-ux-polish-autofill-sync-and-feature-expansion.md:68,73,75`；`docs/decisions/0001-tech-stack-and-security-boundary.md:15-39`。

---

## 12. 阶段 3 实际执行与验证记录（2026-12-18）

### 12.1 交付范围

- **Compose 主题与设计令牌**：`android/tokens.gradle` 继续从 `design-tokens.json` 生成 Compose 令牌；`ui/theme/ZvTheme.kt` 提供深浅色语义色、排版、形状与 `LocalZvColors`；`ContrastTokenTest` 保持 80 组 WCAG AA 校验（最低 5.37:1）。
- **13 屏与分层 ViewModel**：
  - `MainActivity.kt` 单 Activity Compose 宿主；`ProfileRepository` / `VaultGateway` / `ProfilesViewModel` 承载档案与解锁状态，`OpenVault` 提供按需 FFI 读取。
  - `UnlockScreen.kt`（首屏档案选择、解锁、生物识别与密钥文件、建库与来源进入）、`SourceScreen.kt`（本地 SAF / WebDAV 来源配置与测试连接）、`VaultScreens.kt`（主页列表、分组抽屉、筛选/搜索、回收站、实时 TOTP、详情、大字模式、冲突入口）、`VaultForms.kt`（条目编辑、密码生成器、模板与自定义字段、TOTP 导入）、`VaultForms2.kt`（设置、分组管理、WebDAV 冲突解决、修改主密码、加密参数、诊断、导入器、只读/自动锁选项）。
  - `ui/components/Components.kt` 与 `Navigation.kt` 提供按钮、输入框、行、卡片、头像、PasswordGlyphs、开关、芯片、滑块、Sheet、Banner、空态、Page 顶栏、Chips、Feedback 与 Confirm；`EntryProjection.kt` 将 FFI 摘要投影为 `EntryRow`，列表路径不展开字段。
- **旧协调器去除**：`VaultCoordinator.tsx` 不再存在；状态按领域拆分为 `ProfilesViewModel`、`UnlockViewModel`、`VaultListModel`、`DetailModel`、`EditorModel`、`GeneratorModel`、`SyncModel`、`SettingsModel`、`GroupModel` 等 ViewModel，Composable 重组路径不调用 FFI。
- **系统能力保留**：`AutofillAuthActivity` 原生 View 解锁页、`ZeroVaultAutofillService`、`QrScannerActivity`/`QrCodeDecoder`、`SafDocumentStore`、`WebDavTransport`/`WebDavSyncClient`、`KeystoreVaultManager` 与 `SealedVaultStore` 均保持 Android 原生/Kotlin；设置页写前备份文案已统一为单槽覆盖。

### 12.2 实际验证命令与结果

- `./gradlew :app:compileDebugKotlin --console=plain`（`-PzerovaultRustAbis=x86_64`）→ `BUILD SUCCESSFUL`。
- `./gradlew :app:testDebugUnitTest --console=plain` → **52 tests / 0 failures / 0 errors**（16 个测试类 XML 汇总；旧 RN 专属加密测试已随旧实现删除）。
- `./gradlew :app:connectedDebugAndroidTest --console=plain`（`ANDROID_SERIAL=emulator-5570`，API 37）→ **Starting 5 tests / Finished 5 tests / BUILD SUCCESSFUL**（`Stage2NativeInstrumentedTest`：旧配置与 Keystore 信封读取、SAF 分块备份、原生仓库解锁/锁库、原生 Autofill 不启动 RN、原生 Dataset）。
- 真机（模拟器）Debug APK 安装冒烟：`pm clear com.zerovault.app` 后启动进入首屏；通过 Compose 建库表单输入档案名与主密码确认，成功创建并自动解锁进入主页；可见分组筛选、排序、回收站/过期/附件/2FA 标签、空态、新建条目入口与底部三栏导航。**未声称**逐屏 13 页人工矩阵已全部完成。

### 12.3 残余限制

- 旋转/深浅色/进程回收全套矩阵、13 屏逐屏交互未在真机自动化覆盖；代码与单测编译成立，千条规模由 Rust `scale.rs` 与 F13 运行时生成用例覆盖，未做真机 1000 条滑动帧率采样。
- 系统级 Autofill 候选点击→解锁→回填仍未在真实浏览器/输入法宿主上自动化（与 §11.4 相同）。

---

## 13. 阶段 4 实际执行与验证记录（2026-12-18）

### 13.1 清场与构建收口

- 删除：`src/`、`tests/`、`tools/`、`node_modules/`、`package.json`、`bun.lock`、`app.json`、`babel.config.js`、`metro.config.js`、`index.js`、`tsconfig.json`、`vitest.config.mts`、`.prettierrc.js`、`.watchmanconfig`；Android 侧删除 `cpp/`（`argon2_jni.c`、`OnLoad.cpp`、`CMakeLists.txt`）、`ZeroVaultPackage.kt`、`crypto/`、`NativeCryptoModule`/`WebDavNativeModule`/`SafStorageModule`/`BiometricKeystoreModule`/`QrScannerModule` 旧 RN 胶水。
- `android/settings.gradle`、`android/build.gradle`、`android/app/build.gradle` 去掉 React Native Gradle plugin 与 `react-native`/Hermes/`org.bouncycastle:bcprov-jdk18on` 依赖，保留 Compose、CameraX/ZXing、OkHttp、JNA；`android.builtInKotlin=false` / `android.newDsl=false` 保留为 AGP 9.2.1 兼容项。
- `android/app/build.gradle` 继续以 `cargo-ndk` + `uniffi-bindgen` Gradle Exec 任务构建 Rust 绑定；Release profile 固定 `lto = true`、`opt-level = "z"`、`strip = true`、`codegen-units = 1`；AOSP `androidx.compose` UI 测试依赖已移除，仅保留运行依赖。
- `proguard-rules.pro` 删除 BouncyCastle keep-all 与 RN keep 规则，保留应用组件、Autofill、UniFFI、JNA、CameraX/ZXing 所需 keep，R8 release 通过。
- `release-apk.yml` 移除 Node/Bun 安装与 `bun run verify:all`；缺任一正式签名 Secret 直接失败；构建后使用 `apksigner verify --print-certs` 断言非 debug 证书并可选校验 `ANDROID_CERT_SHA256`；无 Secrets 的 Release 构建仅产出未签名 APK（不再有 `-PzerovaultAllowDebugReleaseSign` 或 `debug.keystore` 回退），`android/app/debug.keystore` 已从 Git 与 `.gitignore` 例外移除；工作流校验 tag 与 `versionName` 一致，并遍历历史 tag 断言 `versionCode` 单调递增。
- `ci.yml` 改为 Rust `fmt/clippy/test` + Android `:app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`；`:app:verifyVersion` 解析 `build.gradle` 的 `versionName`/`versionCode` 并断言 `CHANGELOG.md` 存在对应 `## [version]` 标题。
- UI 缺陷修补：`DetailScreen` 的 URL 打开改为真实 `ACTION_VIEW`（仅 http/https）；受保护自定义字段支持 20 秒显式读取与复制；设置页补生物识别开启/关闭（当前主密码验证 + Keystore 封装）、受信任浏览器指纹/待确认清理、本地 `backups/` 列表；冲突页支持输入主密码后按条目对比本地与远端差异（`conflictTitleDiff`）；编辑页清空密码/2FA 显式提交空串、读取失败传 null 保留旧值，删除自定义字段提交 `value=null` 删除 patch，已有受保护字段不发 patch 原样保留；历史版本读取默认隐藏受保护自定义字段（`read_history(..., reveal=false)` 返回 `value=None`），显式揭示时才返回明文。
- 文档同步：`AGENTS.md`、`README.md`、`DESIGN.md`、`docs/README.md`、`docs/changes/README.md`、`docs/decisions/README.md`、`docs/architecture/`（新增 0002 当前架构并将 0001/旧排查标为已过期）、`docs/decisions/0001` 标注替代文档、`docs/troubleshooting/0001` 标为历史；新增 ADR-0002 与变更记录 0020。

### 13.2 实际验证命令与结果

- `cd rust && cargo fmt --all -- --check` → 通过。
- `cd rust && cargo clippy --workspace --all-targets -- -D warnings` → 0 警告，exit 0。
- `cd rust && cargo test --workspace` → **34/34 通过**（`domain.rs` 9、`fixtures.rs` 6、`safety_ops.rs` 8、`scale.rs` 1、`session_reload.rs` 1、`ffi_session.rs` 6、`sync_session.rs` 3；F10/F11/F15 仍为 `external-pending` 并显式提醒）。
- `./gradlew :app:testDebugUnitTest --console=plain` → 52/52 通过（清场后旧 RN 加密测试已移除，新增/保留原生 JVM 测试全部通过）。
- `./gradlew :app:connectedDebugAndroidTest --console=plain` → 7/7 通过（`emulator-5554` / API 37）；其中 Autofill 原生 UI 测试已改用 `cacheDir` 临时根目录并校验真实 `profiles.json` 哨兵前后一致。
- `./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a --console=plain` → **BUILD SUCCESSFUL**；`verifyVersion` 输出 `Version gate OK: 0.8.0 (12)`；`lintDebug` 0 errors（保留 27 warnings，主要是依赖/JNA 16KB 对齐与既有 Compose 建议）；R8/LintVital 与资源优化通过。
  - 未签名产物（clean 重建）：`android/app/build/outputs/apk/release/app-release-unsigned.apk` **4,937,403 B（约 4.71 MiB）**，真实 arm64-v8a 单 ABI；`cargoBuildRust` 构建前清空 `rustJniLibs`，`ndk.abiFilters` 限制 JNA/AndroidX 等全部原生库，APK 仅含 `arm64-v8a` 的 5 个 `.so`。旧版 v0.7.0 universal RN Release 基线 **62,342,375 B（约 59.5 MiB）**，体积下降约 **92.1%**。
  - 正式签名环境变量路径另以本地临时密钥实跑 `assembleRelease -PzerovaultRustAbis=x86_64`：产物 `app-release.apk` **11,389,732 B**（仅用于验证签名链路/模拟器冷启动），`apksigner verify --print-certs` 输出 `CN=ZeroVault Local Test`（非 debug 证书），证明环境变量签名路径生效；不提交该临时密钥。
- **界面冒烟补充（模拟器 debug 包）**：解锁后列表/搜索（命中与无结果）/详情正常；修复 TabBar 被全高内容挤出（外层改为 `weight(1f)` 容器）后可切换生成器与设置页；生成器显示密码/词组/PIN 分区，设置页显示外观/自动锁定/生物识别/受信任浏览器/备份区；编辑器有「扫描二维码导入 2FA」与自定义字段编辑（含受保护开关，保存时保留已有受保护字段），历史版本可「显示历史密码」并展示明文；实测创建分组 Work、把 GitHub 条目归入 Work、移入回收站并在回收站筛选恢复、TOTP 显示 375480/182323 等实时码、历史快照查看、全屏大字显示明文密码与 30 秒倒计时；emulator-5554 无头实测改密（Secret123! → NewSecret123!，重启后新密码解锁成功）与诊断页（重新解锁后 KDF 36 ms / 总 37 ms / 文件 885 B / ARGON2ID）；受保护字段 vault-pin=9999 新增/显示/编辑保留/清空密码与 2FA 后仍存在均验证通过；旋转横屏 Master-Detail、进程回收后重新解锁、ChaCha20 切换并重启解锁、CSV 导入 1 条、导出 1,352 B KDBX、1000 条目大库 6 次滑动均实测；附件崩溃根因（`VaultRoute` 未可保存导致 `rememberSaveable` Parcel 异常）已改用剥离 `Editor.prefill` 的自定义 `listSaver` 并新增 `VaultRouteSerializationTest`，附件选择→待保存→保存→文本预览实测通过；QR 相册选图在 ATD 上被 `image/*` 过滤为空（MediaStore 已有记录），未完成选图返回链路。
- **冷启动实测（同一模拟器 emulator-5570 / API 37，清空应用数据后 `pm clear` + `am force-stop` + `am start -W`，3 次）**：
  - 旧版 v0.7.0 Release APK：`TotalTime = 509 / 390 / 417 ms`（WaitTime 518/404/420）。
  - 新版 v0.8.0 Release（x86_64 临时签名）：`TotalTime = 598 / 637 / 540 ms`（WaitTime 612/643/544）；新版 Compose debug 包因调试构建约 1528–1857 ms，不作为发布性能结论。
  - 结论：APK 体积显著下降，但新版 Release 冷启动较旧 RN 包慢约 150 ms；降至旧基线或更低需后续启动分析/优化（例如延后非首屏初始化），不虚报为已优化。
- 升级/覆盖安装验证：旧版 debug 签名包与新版本地测试证书互不覆盖，卸载重装后数据清空；正式签名 Secrets 未配置，未伪造真实覆盖安装通过。
- `git status` 检查：全仓无旧 `src/`、`node_modules/`、`cpp/` 与新机不存在的 Bun 文件；`rust/target`、`android/**/build` 等构建产物未入库（`.gitignore` 已覆盖）；旧 `android/app/debug.keystore` 已删除（仅保留用户目录默认 debug keystore 供 debug 构建）。

### 13.3 遗留项与风险

1. **正式签名与发布策略**：GitHub Actions 正式签名 Secrets 已于 2026-12-19 配置（`ANDROID_KEYSTORE_BASE64` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD` / `ANDROID_CERT_SHA256`，密钥库保存在仓库外 `ZeroVault-signing/`，不得入库）。按负责人决策，v0.8.0 作为全新正式签名 App 发布，不考虑旧版调试签名包覆盖升级；Release Notes 需明确提示旧版用户导出 `.kdbx` 后卸载重装。自 0.8.0 起后续版本沿用同一正式证书，可覆盖升级并保留应用数据。
2. **外部互操作样本**：`rust/vault-core/tests/fixtures/kdbx/external/` 仍为 `external-pending`（F10/F11/F15），需引入独立 KeePassXC/KeePass 生成的样本后按 README 回填并复跑 Rust 测试。
3. **系统级设备矩阵**：系统 Autofill 已用独立包名宿主完成候选点击→原生解锁→真实回填；AndroidClipboardPort 在前台 Activity 仪器化验证 API 33+ EXTRA_IS_SENSITIVE 与清除；仍待 StrongBox/TEE 真机生物识别、外部云盘 SAF Provider、13 屏逐屏深浅色与千条真机滑动帧率实测（ATD gfxinfo 无帧数据）；3.2/3.3 已冒烟，3.5 已冒烟设置/改密（重启新密码解锁）/加密页/诊断页/CSV 导入/备份导出/ChaCha20 切换；3.4 仍待验证 QR 相册 UI 选图（content URI 解码已通过仪器化）；其余为真机矩阵。
4. **性能与冷启动**：同模拟器 Release `am start -W` 实测旧 v0.7.0 390–509 ms、新 v0.8.0 540–637 ms，冷启动回退约 150 ms；解锁 KDF/解密耗时未在设备上重新采样，不能宣称对齐旧诊断基线（旧 104–116 ms 使用应用内诊断口径，与新 `am start -W` 非同口径）。真实 arm64 APK 体积下降约 92.1% 已验证。
