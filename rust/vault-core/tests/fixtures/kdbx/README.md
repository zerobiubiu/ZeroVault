# ZeroVault KDBX 基准语料（阶段 0/1 共享）

本目录存放由阶段 0 确定性导出脚本生成的**合成** KDBX 测试夹具与语义基准 JSON。
- **仅包含明确合成的测试数据**（密码/字段/密钥文件均为 `SYNTHETIC-TEST-ONLY-...`），禁止放入任何真实密码库、真实密钥文件或真实凭据。
- 生成脚本：`tools/fixtures/export-kdbx-fixtures.mts`（阶段 0/1 保留，阶段 4 删除 TS/Bun 工具链后，本目录夹具继续供 Rust 测试使用）。
- 重新生成：
  ```bash
  bun tools/fixtures/export-kdbx-fixtures.mts --out rust/vault-core/tests/fixtures/kdbx
  ```
- 清单文件：`manifest.json`（文件/哈希/合成凭据/格式/KDF/预期结果）、`intentional-divergences.json`（相对旧 TS 引擎的有意行为修复草案）。
- 语义基准：`synthetic-*.semantic.json` 为旧 TS 引擎读取夹具后导出的基准；F14 负例记录实际 `VaultError.code`。
- F10/F11（Twofish）与 F15 外部互操作样本：见 `external/README.md`（当前 `external-pending`，不伪造外部文件）。
- F13（1000+ 条目大库）：不入库大二进制，由 Rust 阶段测试代码运行时按需生成。
- F12 合并/升级场景：F12a/b/c 为 base/local/remote 三份合成库，F12d 为 KDBX 3.1 History 附件升级缺陷夹具；预期修复行为见对应 `synthetic-f12*.semantic.json` 与 `intentional-divergences.json`。
- 时间戳与文件字节由固定虚拟时钟（`2026-01-01T00:00:00.000Z` 起步）与每夹具固定 seed 的 SHA-256 随机流决定，重复运行应得到相同 SHA-256。
- `.gitignore` 仅通过精准例外放行本目录（含 `external/`）下文件名以 `synthetic-` 开头的 `.kdbx`/`.key`/`.keyx` 文件。
