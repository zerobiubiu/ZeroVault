# ZeroVault 文档中心

本文件是 ZeroVault 项目文档体系的唯一入口，包含全库文档索引、文档规范与维护要求。

## 文档索引

### 架构设计 (`docs/architecture/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [架构目录索引](architecture/README.md) | 索引 | 有效 | 架构文档清单、代码入口与依赖地图 |
| [0002-当前系统架构（Jetpack Compose + Rust Core）](architecture/0002-current-architecture.md) | 架构说明 | 有效 | 当前 Compose UI + Kotlin 系统层 + Rust `vault-core`/`vault-ffi` 分层、规则归属、依赖方向、构建签名与残余风险 |
| [0001-系统架构与十步规划](architecture/0001-system-architecture.md) | 架构说明 | 已过期（历史） | v0.7.0 及之前 React Native + TypeScript 架构；由 0002 替代 |

### 架构重构 (`docs/refactor/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [重构蓝图目录索引](refactor/README.md) | 索引 | 有效 | 持续维护的重构蓝图与阶段进度索引 |
| [Compose + Rust Core (UniFFI) 重构迁移蓝图](refactor/compose-rust-migration.md) | 重构蓝图 / 进度清单 | 有效（阶段 0/1 已验收；阶段 2 部分通过待验收；阶段 3/4 已实现，待逐屏验收） | 13 屏功能映射、17 组件去向、旧私有存储/Keystore v1/v2 信封规范、签名升级边界、P0/P1 修复阶段归属、基准语料方案与实际执行记录、阶段 0–4 门禁与各阶段验证记录 |

### 产品与 UI/UX 设计 (`docs/design/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [设计方案目录索引](design/README.md) | 索引 | 有效 | UI/UX 演进方案、人机交互审计与关联设计/源码入口 |
| [0001-现代化整体设计与人机交互优化方案](design/0001-modern-ui-ux-optimization-plan.md) | 设计方案 | 已执行 | 基于 v0.3.1 的 Refactoring UI / Norman / Nielsen 审计、设计系统 2.0、导航栈、全界面重构蓝图与分阶段路线（0.4.0 全量落地） |
| [0002-UI/UX 深度精修与全功能演进执行方案](design/0002-ui-ux-polish-and-feature-roadmap.md) | 设计方案 | 已执行 | 基于 v0.4.1 审计的 Phase 1（UI/UX 精修）、Phase 2（Autofill/同步/底层释放）与 Phase 3（导入/检索/安全策略）路线（已于 0.7.0 全量落地） |

### 架构决策 (`docs/decisions/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [决策目录索引](decisions/README.md) | 索引 | 有效 | 架构决策记录（ADR）清单与演进关系 |
| [0001-技术栈与安全边界决策](decisions/0001-tech-stack-and-security-boundary.md) | 架构决策 | 已执行（运行时路线由 ADR-0002 替代） | React Native 裸工程、自主 KDBX + 原生加密、Keystore 硬件生物识别与 WebDAV 安全边界 |
| [0002-Jetpack Compose + Rust Core（UniFFI）](decisions/0002-compose-rust-core.md) | 架构决策 | 已执行 | Android 原生 Compose、Rust `vault-core`/`vault-ffi`、原位兼容、R8/ABI 与 CI 签名门禁 |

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
| [0014-0.4.0 现代化 UI/UX 整体重构与原生体验融合](changes/0014-modern-ui-ux-redesign.md) | 变更记录 | 已执行 | 设计系统 2.0（70 组对比度）、矢量图标与基础原语升级、统一路由栈与 48dp 触控、全界面重构、触觉/Autofill/扫码原生融合 |
| [0015-0.4.0 修复 borderless 波纹导致按钮背景丢失](changes/0015-fix-borderless-ripple-background.md) | 变更记录 | 已执行 | 移除自绘背景 Pressable 的 borderless 波纹，恢复新建 FAB 与筛选胶囊实心背景 |
| [0016-0.4.1 修复冷启动已有连接消失与重复配置](changes/0016-fix-cold-start-profiles-and-native-prefs-bridge.md) | 变更记录 | 已执行 | 修正原生偏好桥参数签名与初始化顺序，冷启动保留既有 WebDAV / 本地连接 |
| [0017-0.7.0 UI/UX 深度精修、自动填充与同步闭环及全功能扩展](changes/0017-ui-ux-polish-autofill-sync-and-feature-expansion.md) | 变更记录 | 已执行 | 全量落地设计方案 0002 三阶段：设计系统 2.1 与全端精修、Autofill/墓碑同步闭环、数据导入/批量管理/内存附件预览/熄屏即锁/国际化 |
| [0018-阶段 1 Rust Core（vault-core/vault-ffi）与 UniFFI 管线](changes/0018-stage1-rust-core-and-uniffi.md) | 变更记录 | 已执行（阶段 1 已验收） | Rust workspace 实现 KDBX/安全/业务域核心与 F7–F11/F14 修复、UniFFI 契约与 64KB 流式接口、Android cargo-ndk 4 ABI 与 Kotlin 绑定编译闭环 |
| [0019-阶段 2 Kotlin 原生系统层解耦与原位继承 PoC](changes/0019-stage2-native-android-decoupling.md) | 变更记录 | 已执行（自动测试通过；系统级回填待补，待验收） | 原生会话/自动锁库、Keystore 原位兼容、schemaVersion 迁移、SAF 分块与备份中止、Autofill 直连 Rust、WebDAV 分步同步、QR 缓冲优化、复核修正及 50 单测/5 仪器化测试 |
| [0020-阶段 3 Compose UI 与阶段 4 清场收口](changes/0020-stage3-compose-ui-and-stage4-cutover.md) | 变更记录 | 已实现，待负责人验收 | Compose 13 屏与领域 ViewModel、彻底移除 RN/JS/TS/C 旧代码与 BouncyCastle、R8/ABI（真 arm64 过滤）、CI/签名门禁、52 单测/7 仪器化与 4.94 MB arm64 Release 验证 |
| [0021-Compose UI 对齐、间距与视觉层级修复](changes/0021-ui-alignment-and-layout-fixes.md) | 变更记录 | 已实现（待发布） | 统一 16dp 栅格、修复双重缩进/隐藏分隔线/重复页头/孤立按钮、收紧 Chips 与列表入口、Toast 自动消失与图标语义修正 |
| [0022-WebDAV 目录浏览器与文件选择流程](changes/0022-webdav-directory-browser.md) | 变更记录 | 已实现（待发布） | WebDAV 服务器地址与文件 URL 分离，新增内嵌目录浏览器选择 .kdbx 与远程密钥文件、面包屑/上级导航、同源/独立密钥凭据与缓存凭据回退 |
| [0023-WebDAV 错误提示映射与同源密钥认证修复](changes/0023-webdav-error-mapping-and-shared-key-auth.md) | 变更记录 | 已实现（待发布） | 修正 IOException 子类映射顺序，显示真实 WebDAV 认证/重定向/TLS/HTTP/网络错误；修复同源 WebDAV 密钥文件误用空密码的 401 问题 |
| [0024-Compose UI 现代视觉体系焕新（设计系统 2.2）](changes/0024-modern-ui-visual-refresh.md) | 变更记录 | 已实现（待发布） | 设计系统 2.2、Material Rounded 图标、胶囊按钮、悬浮 Dock、卡片列表/详情/设置/表单、分段控件与强度条，完成对比度门禁、55 项 JVM 单测与模拟器逐屏视觉验收 |
| [0025-生成器滑块拖拽修复与交互重构](changes/0025-generator-slider-and-ux-redesign.md) | 变更记录 | 已实现（待发布） | 重写滑块为按下即更新、持续拖拽、拇指行程对齐与 48dp 步进按钮；生成器增加取消旧任务、固定预览高度、重新生成、快捷预设与操作前置 |
| [0026-Compose 动态交互重构（悬浮 Dock / 动态搜索 / 折叠标题 / 触觉）](changes/0026-dynamic-ui-interactions.md) | 变更记录 | 已实现（待发布） | 悬浮透明 Dock 支持按住拖动切换与滚动隐藏；搜索默认折叠、点击/顶部下拉展开；标题随滚动收起；分段控件支持拖动与固定头；根/标签/路由/弹层平顺过渡；全控件分级触觉 |
| [0027-首页列表单行工具栏、新建按钮缩放显隐与底部系统横条优化](changes/0027-list-toolbar-fab-and-system-bar.md) | 变更记录 | 已实现（待发布） | 新建 FAB 缩放/淡出显隐；分类下拉胶囊/分组/排序/刷新压缩单行不横滚；分类空态修正；关闭系统栏强制对比遮罩并增加页面底部渐隐与安全留白 |
| [0028-整体设计风格、对齐与一致性打磨](changes/0028-overall-design-consistency.md) | 变更记录 | 已实现（待发布） | 统一卡片表面/描边次级按钮/填充输入框/16dp 栅格/多选项换行/右对齐键值行/语义空态图标；浅色、深色与 1.3 字体缩放逐屏验证 |
| [0029-设计语言 3.0「精密金库」重构与体验断层修复](changes/0029-precision-vault-design-system-redesign.md) | 变更记录 | 已实现（待发布） | 重塑精密金库设计语言（浅/深/纯黑 OLED 126 组对比度）、M3 桥接、宽屏 NavRail、原生 Autofill/QR 同源令牌、详情分色/星标/实时 2FA/二次确认/prefill 等全量修复与模拟器验收 |
| [0030-修复滑动收起时 Dock 与新建 FAB 动画冲突](changes/0030-fix-dock-fab-collapse-conflict.md) | 变更记录 | 已实现（待发布） | 稳定 `bottomChromeHeight` 消除 FAB 瞬移撞击 Dock 与列表底部留白抖动，收紧 FAB 退出缓动并真机覆盖安装 |

### 问题排查 (`docs/troubleshooting/`)

| 文档 | 类型 | 状态 | 概览 |
| --- | --- | --- | --- |
| [排查目录索引](troubleshooting/README.md) | 索引 | 有效 | 长期可复现环境、构建与安全问题的排查记录 |
| [0001-真机安装 Debug APK 报错与 Hermes 运行时排查](troubleshooting/0001-android-release-and-hermes-runtime.md) | 排查记录 | 已过期（历史；RN/Hermes 已移除） | Debug APK 缺 JS Bundle、Hermes 缺 TextEncoder/TextDecoder 及 URL/fetch 兼容根因与修复 |

### 文档视觉资源 (`docs/assets/`)

- [hero-banner.svg](assets/hero-banner.svg)：README 顶部品牌横幅矢量图
- [security-architecture.svg](assets/security-architecture.svg)：分层架构与 Android 硬件安全边界示意图
- [ui-overview.svg](assets/ui-overview.svg)：核心界面布局结构矢量示意图

### 根目录核心文档

- [AGENTS.md](../AGENTS.md)：项目级执行规则（Git、版本、Gradle/Rust、安全约束）
- [CHANGELOG.md](../CHANGELOG.md)：语义化版本变更日志
- [DESIGN.md](../DESIGN.md)：视觉规范与双层设计令牌手册

## 文档规范

1. **存放与命名**：全部项目文档统一归档于 `docs/` 下对应类型子目录（`architecture/`、`refactor/`、`design/`、`decisions/`、`changes/`、`troubleshooting/`），不混放业务代码。
2. **局部编号**：每个分类子目录内独立从 `0001-` 递增编号；持续维护的现状文档与目录索引使用固定文件名（如 `README.md`）。
3. **元数据**：编号文档头部必须声明 `状态`、`影响范围`、`前置文档`、`替代文档`、`生效版本`。
4. **状态枚举**：`已执行`（定稿，不可修改）/ `有效`（持续维护的现状文档）/ `待执行` / `参考` / `已过期` / `已废弃`。
5. **治理分类**：区分「现状文档」（可随架构演进更新）与「不可变变更文档」（定稿后不重写，后续变更另建文档并标注替代关系）。
6. **语言**：全部文档与代码注释一律使用简体中文。

## 维护要求

- 凡改动源码（功能、修复、优化、模块增删），在交付回复前须同步在 `docs/changes/` 写入变更文档（含背景、方案、实施文件清单、执行验证记录、后续验证建议），并回填本文件及对应子目录 `README.md` 的索引。
- 变更文档中的验证记录必须基于真实执行结果，如实标注环境、命令、实际输出、结论与已知限制。
