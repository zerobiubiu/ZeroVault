# 0007 - 0.2.0 条目级智能合并、KDBX 功能闭环与 1,296 词高熵生成器

- **状态**：已执行
- **影响范围**：`src/kdbx/`、`src/storage/`、`src/security/`、`src/app/`、`tests/`、`package.json`、`android/app/build.gradle`
- **前置文档**：[0006-security-and-stability-hardening.md](0006-security-and-stability-hardening.md)
- **替代文档**：无
- **生效版本**：`0.2.0`（Android `versionCode 6`）

---

## 1. 背景

在 0.1.4 完成全量安全与稳定性加固后，0.2.0 聚焦补齐密码管理器核心业务闭环：将 WebDAV 冲突处理从整库覆盖升级为条目级智能合并，补齐主密码/KDF 参数调整、分组管理、附件与历史版本操作、Steam/Base64/UTF-8 TOTP、KeePass 字段引用及高熵词表生成器。

## 2. 方案与实施清单

- **KDBX 协议与内核能力升级（`src/kdbx/`）**：
  - `src/kdbx/vault.ts`、`src/kdbx/types.ts`：
    - 实现 `mergeWith(other)` 条目级与分组级智能三向合并：按 UUID 合并新增分组、新增条目（含附件与受保护字段）；双方修改同一条目时按 `LastModificationTime` 保留较新版本并将旧版/冲突版无损归档至 `History`。
    - 实现 KeePass 标准字段引用 `{REF:<Wanted>@<SearchIn>:<Text>}` 解析（防循环最大深度 4）。
    - 新增 `readHistoryEntry`、`restoreHistorySnapshot`、`emptyRecycleBin`、`getCryptoSettings`、`updateCryptoSettings`。
  - `src/kdbx/totp.ts`：新增 Steam Guard 5 位字母数字验证码（`encoder=steam`）与 `TimeOtp-Secret-Base64`/`TimeOtp-Secret-UTF8` 兼容支持。
- **WebDAV 同步冲突合并（`src/storage/`）**：
  - `src/storage/types.ts`、`src/storage/sync-engine.ts`：新增 `merge-local-and-remote` 冲突策略，合并完成后带 `If-Match` 条件推送并自动补采 ETag。
- **高熵生成器与精准评估（`src/security/`）**：
  - 新增 `src/security/wordlist.ts`：1,296 词（$6^4$ 空间，每词 10.34 bit）EFF 风格高熵无重复词表。
  - 更新 `src/security/generator.ts`：默认 6 词，新增 `evaluatePassphraseStrength` 独立计算真实词组熵；增强 l33t 变形弱口令、年份与重复片段识别。
- **界面完整闭环（`src/app/`）**：
  - `VaultCoordinator.tsx`：接入条目合并、分组删除、回收站清空、历史读取/恢复、附件上传/删除/导出、主密码与加密参数在线调整（改主密码自动吊销旧生物识别封包）及加密 `.kdbx` 备份导出。
  - `ConflictResolveScreen.tsx`：首选「智能合并双方变更（推荐）」。
  - `VaultListScreen.tsx`：新增排序切换、回收站一键清空与内嵌 `FLAG_SECURE` 分组管理面板。
  - `EntryDetailScreen.tsx` / `EntryEditorScreen.tsx`：新增附件 SAF 上传/删除/导出与历史快照展开/复制/无损恢复。
  - `SettingsScreen.tsx`：新增主密码修改、加密算法/KDF 参数面板与加密备份导出。
  - `GeneratorScreen.tsx` / `StrengthMeter.tsx`：词组模式展示真实熵，新增会话纯内存生成历史。

## 3. 执行验证记录

- **执行环境**：Windows + Bun 1.4.5
- **验证命令与实际输出**：
  - `bun run verify:all`
    - `版本一致性门禁通过：0.2.0`
    - `设计令牌生成并校验通过：共 42 组深浅色文本配对，最低对比度 6.11:1 (>= 4.5:1)。`
    - `tsc --noEmit -p tsconfig.json`：零错误通过
    - `vitest run`：`Test Files 7 passed (7)`, `Tests 31 passed (31)`
- **验证结论**：通过（本版本未改动 Kotlin 原生源码，仅更新 `android/app/build.gradle` 版本号）。
- **已知限制**：新增 UI 面板（分组管理、主密码/KDF 调整、附件导出）尚未在真机完成交互式手测。

## 4. 后续验证建议

- 在真机验证多设备同时编辑不同条目与同一条目后的 WebDAV 智能合并，以及修改主密码后重新绑定生物识别流程。
