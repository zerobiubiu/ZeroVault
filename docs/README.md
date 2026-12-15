# ZeroVault 文档中心

本文件是 ZeroVault 项目文档体系的唯一入口，包含全库文档索引、文档规范与维护要求。

## 文档索引

### 架构设计 (`docs/architecture/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [架构目录索引](architecture/README.md) | 索引 | 有效 | 架构文档清单、代码入口与依赖地图 |
| [0001-系统架构与十步规划](architecture/0001-system-architecture.md) | 架构说明 | 有效 | 范围、用例、规则归属、职责划分、依赖边界与变更局部性模拟 |

### 架构决策 (`docs/decisions/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [决策目录索引](decisions/README.md) | 索引 | 有效 | 架构决策记录（ADR）清单与演进关系 |
| [0001-技术栈与安全边界决策](decisions/0001-tech-stack-and-security-boundary.md) | 架构决策 | 已执行 | React Native 裸工程、自主 KDBX + 原生加密、Keystore 硬件生物识别与 WebDAV 安全边界 |

### 变更记录 (`docs/changes/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [变更目录索引](changes/README.md) | 索引 | 有效 | 源码变更随行记录清单 |
| [0001-0.1.0 初始完整架构与核心能力交付](changes/0001-initial-release.md) | 变更记录 | 已执行 | KDBX 引擎、Android 硬件安全与 Autofill、WebDAV 同步、Keyguard 风格 UI 与构建验收 |
| [0002-0.1.1 真机 Hermes 运行时兼容与独立 Release APK](changes/0002-android-runtime-fixes.md) | 变更记录 | 已执行 | 纯 TS UTF-8、原生 OkHttp WebDAV、Release APK 内嵌 Bundle 与模拟器冷启动实测 |
| [0003-0.1.2 异形屏适配、App Logo、默认库自动解锁与文案精简](changes/0003-ui-polish-logo-cutout-autounlock.md) | 变更记录 | 已执行 | 原创盾锁图标、DisplayCutout 三层安全区、启动自动解锁默认库与全页 UI 规整精简 |
| [0004-0.1.3 移除安全体检（Watchtower）模块](changes/0004-remove-watchtower.md) | 变更记录 | 已执行 | 移除安全体检引擎、页面与导航，精简为密码库/生成器/设置三栏 |
| [0005-MIT 开源与 GitHub Actions APK 自动发布](changes/0005-open-source-and-release-ci.md) | 变更记录 | 已执行 | 添加 MIT 协议、安全 CI 门禁与 v* 标签自动构建发布 Android Release APK |
| [0006-0.1.4 全量安全加固与稳定性缺陷修复](changes/0006-security-and-stability-hardening.md) | 变更记录 | 已执行 | Autofill 防钓鱼与后台 TTL 锁库、SAF 写前备份、剪贴板后台清除、KDBX O(N) 流加密与设置持久化 |
| [0007-0.2.0 条目级智能合并、KDBX 功能闭环与 1,296 词高熵生成器](changes/0007-kdbx-merge-full-features-generator.md) | 变更记录 | 已执行 | KDBX 条目级合并、主密码/KDF 参数调整、分组/附件/历史管理、Steam TOTP、字段引用与 1,296 词表 |
| [0008-0.3.0 原生 NDK 多线程 Argon2、Inline Autofill、R8 混淆压缩与 CI 门禁](changes/0008-ndk-argon2-inline-autofill-r8-ci.md) | 变更记录 | 已执行 | 原生 NDK C/JNI 多线程 libargon2、Android 11+ Inline Autofill、R8 混淆压缩与 CI 原生测试门禁 |
| [0009-0.3.1 修复 Keystore 生物识别解锁报错 IllegalBlockSizeException](changes/0009-fix-biometric-keystore-illegal-block-size.md) | 变更记录 | 已执行 | 修复生物识别认证前调用 `updateAAD` 导致 `IllegalBlockSizeException` 及设备密钥 OEM 兼容回退 |
| [0010-0.3.1 WebDAV 秒开、预拉取与后台静默同步](changes/0010-webdav-instant-unlock-and-background-sync.md) | 变更记录 | 已执行 | 解锁页预拉取、缓存秒开、远程密钥缓存优先、`HEAD` ETag 预检与后台无感热刷新 |
| [0011-0.3.1 2FA 离线二维码导入与多编码解析](changes/0011-2fa-qr-import-and-multi-encoding.md) | 变更记录 | 已执行 | 离线 CameraX+ZXing 扫码/相册识图、Base32/32位Hex/Base64/UTF-8、Google 迁移码与实时预览 |
| [0012-0.3.1 KDBX 解锁全链路极速优化](changes/0012-kdbx-unlock-performance-neon-native-pipeline-biometric-kdf-cache.md) | 变更记录 | 已执行 | ARMv8 NEON Argon2 持久化线程池、KDBX 4.x 原生解密解压管线、StrongBox 0ms KDF 缓存与单遍摘要扫描 |
| [0013-0.3.1 零拷贝原生直读缓存与 O(N) 延迟 Autofill 同步](changes/0013-zero-copy-native-kdbx-cache-and-autofill-on-unlock.md) | 变更记录 | 已执行 | 消除 661KB+ 整库 Base64 跨桥往返与纯 JS SHA-256、修复 Autofill O(N²) 同步阻塞并延后首帧后执行 |

### 问题排查 (`docs/troubleshooting/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [排查目录索引](troubleshooting/README.md) | 索引 | 有效 | 长期可复现环境、构建与安全问题的排查记录 |
| [0001-真机安装 Debug APK 报错与 Hermes 运行时排查](troubleshooting/0001-android-release-and-hermes-runtime.md) | 排查记录 | 已执行 | Debug APK 缺 JS Bundle、Hermes 缺 TextEncoder/TextDecoder 及 URL/fetch 兼容根因与修复 |

### 文档视觉资源 (`docs/assets/`)

- [hero-banner.svg](assets/hero-banner.svg)：README 顶部品牌横幅矢量图
- [security-architecture.svg](assets/security-architecture.svg)：分层架构与 Android 硬件安全边界示意图
- [ui-overview.svg](assets/ui-overview.svg)：核心界面布局结构矢量示意图

### 根目录核心文档

- [AGENTS.md](../AGENTS.md)：项目级执行规则（Git、版本、Bun、安全约束）
- [CHANGELOG.md](../CHANGELOG.md)：语义化版本变更日志
- [DESIGN.md](../DESIGN.md)：视觉规范与双层设计令牌手册

## 文档规范

1. **存放与命名**：全部项目文档统一归档于 `docs/` 下对应类型子目录（`architecture/`、`decisions/`、`changes/`、`troubleshooting/`），不混放业务代码。
2. **局部编号**：每个分类子目录内独立从 `0001-` 递增编号；持续维护的现状文档与目录索引使用固定文件名（如 `README.md`）。
3. **元数据**：编号文档头部必须声明 `状态`、`影响范围`、`前置文档`、`替代文档`、`生效版本`。
4. **状态枚举**：`已执行`（定稿，不可修改）/ `有效`（持续维护的现状文档）/ `待执行` / `参考` / `已过期` / `已废弃`。
5. **治理分类**：区分「现状文档」（可随架构演进更新）与「不可变变更文档」（定稿后不重写，后续变更另建文档并标注替代关系）。
6. **语言**：全部文档与代码注释一律使用简体中文。

## 维护要求

- 凡改动源码（功能、修复、优化、模块增删），在交付回复前须同步在 `docs/changes/` 写入变更文档（含背景、方案、实施文件清单、执行验证记录、后续验证建议），并回填本文件及对应子目录 `README.md` 的索引。
- 变更文档中的验证记录必须基于真实执行结果，如实标注环境、命令、实际输出、结论与已知限制。
