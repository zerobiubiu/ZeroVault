# 架构重构目录索引 (`docs/refactor/`)

本目录存放 ZeroVault 长期架构重构的**持续维护蓝图、阶段进度清单与兼容迁移规范**，不同于 `docs/changes/` 的不可变变更记录。任何阶段开始前必须先更新蓝图中的第 0 节进度清单；门禁全部通过并经项目负责人确认后才能进入下一阶段。

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [Compose + Rust Core (UniFFI) 重构迁移蓝图](compose-rust-migration.md) | 重构蓝图 / 进度清单 | 有效（阶段 0/1 已验收；阶段 2 部分通过待验收；阶段 3/4 已实现，待逐屏验收） | 13 屏功能映射、17 组件去向、旧私有 JSON/Keystore v1/v2 信封规范、签名升级边界、P0/P1 修复阶段归属、基准语料方案与实际执行记录、阶段 0–4 门禁与各阶段验证记录 |

## 相关代码与配置

- 当前架构与安全边界：[architecture/0001-system-architecture.md](../architecture/0001-system-architecture.md)、[decisions/0002-compose-rust-core.md](../decisions/0002-compose-rust-core.md)
- 构建/发布：`../../android/app/build.gradle`、`../../.github/workflows/release-apk.yml`、`../../.github/workflows/ci.yml`
- 当前私有存储与 Keystore：`../../android/app/src/main/java/com/zerovault/app/storage/`、`../../android/app/src/main/java/com/zerovault/app/security/`
- 当前 UI/状态：`../../android/app/src/main/java/com/zerovault/app/ui/`
- Rust 核心与 UniFFI：`../../rust/Cargo.toml`、`../../rust/vault-core/`、`../../rust/vault-ffi/`

## 维护约定

1. 阶段状态/门禁记录只写实际执行过的命令与结果。
2. 本目录文档随迁移演进持续更新；正式完成后的架构现状另写入 `docs/architecture/`，决策另建 ADR 替代 ADR-0001。
3. 阶段 0 基准语料已入库：产物见 `../../rust/vault-core/tests/fixtures/kdbx/`（`manifest.json`、`intentional-divergences.json`、`external/README.md`）；旧 TS 导出脚本已随阶段 4 清场删除。
4. 阶段 1 Rust 核心与 UniFFI 管线已验收：`../../rust/`（`vault-core`、`vault-ffi`、`uniffi-bindgen`）；验证记录见蓝图 §10。
5. 阶段 2 Kotlin 原生系统层自动测试通过（清场后 JVM 52/52、模拟器仪器化 7/7、Rust 34/34）；独立包名宿主已验证锁态 Autofill→原生解锁→候选回填全链路，记录见蓝图 §11/§13 与 `docs/changes/0020`。阶段 3/4 已实现，逐屏冒烟与外部环境项待补，记录见蓝图 §12–§13 与 `../../docs/changes/0020-stage3-compose-ui-and-stage4-cutover.md`。
