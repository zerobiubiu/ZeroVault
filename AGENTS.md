# ZeroVault 项目协作规则

## Git 与版本
- 已授权初始化 Git；未经用户明确要求，不提交、不打标签、不推送，不改写历史。
- 不运行破坏性 Git 操作（`reset --hard`、`push --force` 等）；尊重未提交改动。
- 严格保护根目录 `.markindex/`，不得修改、清理、删除或提交它。
- 版本号单一事实来源：`android/app/build.gradle` 的 `versionName` / `versionCode`；同步维护 `CHANGELOG.md`。当前开发版本 `0.8.0`（`versionCode 12`）。
- 仅在应用行为变更时递增版本号；纯文档、注释、`AGENTS.md` 变更不递增。

## 构建与本地工具
- 本项目为 Android Jetpack Compose + Rust 核心（UniFFI），不再使用 Node/Bun/React Native 构建；根目录没有 `package.json`。
- Android 构建统一使用 `android/gradlew`；Rust 使用 `rust/Cargo.toml` workspace。禁止未经用户确认安装全局工具、JDK 或 Android SDK 组件；通过命令级环境变量注入本机既有 Android SDK / JBR 路径。
- JVM 单测使用 `android/gradlew :app:testDebugUnitTest`；Rust 测试使用 `cargo test --workspace`；clippy 与 fmt 作为提交前门禁。
- 设计令牌唯一事实来源是根目录 `design-tokens.json`，通过 `android/tokens.gradle` 生成 Compose 令牌；不得在组件内硬编码颜色。

## 架构与安全硬约束
- **Rust KDBX 核心**：`rust/vault-core/` 自主实现 KDBX 3.1 / 4.0 / 4.1 协议、密码学与业务域，绝不引入或包装完整第三方 KDBX 库；不得手写底层密码学原语。`rust/vault-ffi/` 只暴露粗粒度本地 RPC 与最小 DTO。
- **凭据语义**：严格区分 `password: null`（无密码组件，仅密钥文件）与 `password: ""`（显式空密码组件）；零字节密钥文件视为合法任意二进制文件。
- **零明文落盘**：主密码、解锁派生复合密钥、远程密钥文件明文、WebDAV 密码不得以明文写入任何本地文件、偏好或日志。持久缓存的远程密钥与 WebDAV 凭据必须经 Android Keystore 硬件密钥加密封包；`SealedVaultStore` 保持旧 v1/v2 信封原位兼容。
- **界面状态最小化**：UI 列表只保存 `EntryRow` 摘要；密码、受保护自定义字段、附件字节仅在展示、复制或自动填充时按需读取，绝不把整库明文树导出到 Kotlin/JVM 堆。
- **同步与冲突边界**：本地 SAF 文件与 WebDAV 来源独立管理，不静默覆盖冲突；WebDAV 回写须校验版本（强 ETag `If-Match` 或内容哈希比对），发生冲突时必须由用户显式选择保留本地、采用远程、另存副本或智能合并。SAF 写前备份失败必须中止写入。
- **Android 隐私与防护**：默认开启 `FLAG_SECURE`；复制敏感字段须设置 Android 13+ `EXTRA_IS_SENSITIVE` 标记并支持自动清除；锁库/熄屏/超时直接由 Kotlin 原生层通知 Rust 擦除 `VaultSession`；XML 解析必须禁用外部实体（防 XXE）。
- **Autofill**：锁态认证页 `AutofillAuthActivity` 直接使用原生 UI 与 Rust 会话，不启动 Compose 主界面或任何旧 RN 组件；自定义受信任浏览器按签名 SHA-256 指纹 fail-closed。

## 目录与文档规范
- 按职责组织源码：`rust/vault-core/`、`rust/vault-ffi/`、`android/app/src/main/java/com/zerovault/app/{core,security,storage,network,autofill,qr,ui}/`；Android 测试集中在 `android/app/src/test/` 与 `android/app/src/androidTest/`。禁止新建通用 `utils/`、`helpers/`、`common/` 大杂烩目录，禁止循环依赖。
- 全部文档与新增注释使用简体中文。
- 源码变更须同步在 `docs/changes/` 编写不可变变更记录并更新 `docs/README.md` 索引；未执行或失败的验证不得写为已通过。
- 禁止将真实 `.kdbx` 数据库、真实密钥文件、口令或 WebDAV 凭据提交入库；测试仅使用明确标注的合成数据。`rust/vault-core/tests/fixtures/kdbx/` 只允许保留合成夹具与外部说明。
