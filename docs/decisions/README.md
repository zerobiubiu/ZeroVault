# 架构决策记录（ADR）索引

本目录记录 ZeroVault 的关键架构决策、备选方案、取舍理由及重审条件。

## 决策清单

| 编号 / 文件 | 状态 | 生效版本 | 主题 |
| --- | --- | --- | --- |
| [0001-tech-stack-and-security-boundary.md](0001-tech-stack-and-security-boundary.md) | 已执行（运行时路线由 ADR-0002 替代） | `0.1.0` | React Native 裸工程、自主 KDBX + 原生加密、Keystore 生物识别与 WebDAV 安全边界 |
| [0002-compose-rust-core.md](0002-compose-rust-core.md) | 已执行 | `0.8.0` | Jetpack Compose + Rust `vault-core`/`vault-ffi`（UniFFI）、原位兼容、R8/ABI 与发布签名门禁 |
