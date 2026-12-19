# 外部 KDBX 互操作样本目录（F10 / F11 / F15）

旧 TS fallback 不支持 Twofish-CBC，因此以下两份 Twofish 夹具与独立互操作样本不在阶段 0 的 TS 导出脚本中生成。按项目负责人确认决策，本目录用于对接 **外部 KeePass 2.x / KeePassXC 生成的合成样本** 与 **旧 Kotlin/BouncyCastle 校验路径**；不得给旧 TS 引入第三方 Twofish 依赖。

## 待补充样本（当前状态：external-pending）

| ID | 目标文件（必须以 `synthetic-` 开头） | 内容要求 | 合成凭据约定 |
|---|---|---|---|
| F10 | `synthetic-f10-kdbx41-twofish-argon2id-password.kdbx` | KDBX 4.1 / Twofish-CBC / Argon2id 16 MiB / 2 次 / 并行 2 / gzip；基础分组与条目；合成内容 | 仅密码：`SYNTHETIC-TEST-ONLY-F10-PASSWORD`（可在 `samples.json` 登记实际合成值） |
| F11 | `synthetic-f11-kdbx40-twofish-aeskdf-password-keyfile.kdbx` + `synthetic-f11-keyfile-raw32.keyx` | KDBX 4.0 / Twofish-CBC / AES-KDF 60000 轮 / gzip；32 字节原始密钥文件（内容为合成字节，如 0x00..0x1f） | 密码：`SYNTHETIC-TEST-ONLY-F11-PASSWORD` + 上述 32B 密钥文件 |
| F15 | `synthetic-f15-<client>-<version>-<combo>.kdbx`（至少 2–3 份） | 由独立 KeePass 2.x / KeePassXC 生成的真实格式互操作样本，覆盖至少 2 种版本/算法组合（如 4.1 AES/Argon2id、4.0 ChaCha20/AES-KDF、3.1 AES-KDF） | 每份在 `external/samples.json` 登记合成密码；所有内容必须为合成测试数据 |

## 生成与验证流程

1. 使用受控版本的 KeePass 2.x / KeePassXC 创建新库（**禁止打开或复用任何真实库**），密码使用上表合成值，仅录入明显合成条目。
2. 将文件放入本目录，文件名必须以 `synthetic-` 开头（`.gitignore` 仅放行 `rust/vault-core/tests/fixtures/kdbx/**/synthetic-*.{kdbx,key,keyx}`）。
3. 在 `external/samples.json` 登记：`fixtureId`、`file`、`keyFile`（如有）、`generator`（客户端与版本）、`createdDate`（仅信息）、`kdbxVersion`、`cipher`、`kdf`、`syntheticPassword`、`notes`。
4. 运行旧 Kotlin/BouncyCastle 校验路径（阶段 1 保留的旧原生代码或在带 BouncyCastle 的 JVM 测试中复用旧 `NativeCryptoModule` 逻辑）确认可以解密并读取 F10/F11；或由 KeePass 客户端 + 旧 Kotlin 双重验证。
5. 阶段 1 由 Rust 测试读取这些外部样本，并生成同结构的 `external/<filename>.semantic.json` 语义基准后，回填 `manifest.json` 中 F10/F11/F15 的 `status` 为 `external-verified` 并补入文件哈希。**外部样本未补齐前，manifest 保持 `external-pending`，不得伪造文件或跳过校验。**
