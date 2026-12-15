# 变更日志

本文件遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 与语义化版本规范，版本号以根 `package.json#version` 为单一事实来源。

## [0.3.0] - 未发布（开发中）

### 新增与性能升级

- **原生 NDK C/JNI 多线程 `libargon2`**：内置零依赖 RFC 9106（BLAKE2b + Argon2d / Argon2id v1.0 & v1.3）C 实现与 `pthread` 多线程并行，内存块全部分配于原生堆（支持高达 512 MiB 且彻底规避 JVM Heap OOM），计算后立即执行防优化清零；JVM 测试或非原生环境无缝回退 BouncyCastle。
- **Android 11+ Inline Autofill 与无缝认证回填**：`ZeroVaultAutofillService` 接入 `androidx.autofill` `InlineSuggestionUi`，在 Gboard/系统输入法候选条直接渲染解锁提示与匹配凭据；`AutofillAuthActivity` 补齐 `EXTRA_AUTHENTICATION_RESULT` 回填闭环，解锁后自动回填原表单。
- **R8 混淆压缩与工程化门禁**：Release 构建正式启用 `minifyEnabled true` 与 `shrinkResources true` 并配置完整 `proguard-rules.pro`；支持 `-PzerovaultSplitAbi=true` 按 ABI 拆包；扩充 Android JVM 单元测试（Argon2 交叉向量、ChaCha20/Twofish 往返、Autofill 防钓鱼与 TTL）并纳入 `.github/workflows/ci.yml` 自动校验。

## [0.2.0] - 未发布（开发中）

### 新增

- **WebDAV 条目级智能三向合并**：在 KDBX 引擎中实现 `mergeWith()`，按 UUID 与 `LastModificationTime` 自动对齐双端分组、条目、受保护字段与附件，较旧或冲突版本无损归档入 `History`；冲突解决页首选「智能合并双方变更（推荐）」。
- **KDBX 功能完整闭环**：
  - 支持在设置页在线修改主密码、调整加密算法（AES-256-CBC / ChaCha20）与 KDF 参数（Argon2id / Argon2d / AES-KDF 内存、迭代、并行度与轮数）及一键导出加密 `.kdbx` 备份。
  - 新增完整分组管理面板（新建 / 重命名 / 删除）、列表排序（最近修改 / 标题 A-Z / 创建时间）与回收站一键清空。
  - 新增条目附件完整闭环（编辑页通过 SAF 添加/删除附件并自动回收孤立实体；详情页支持导出附件）与历史快照展开查看/复制/一键无损恢复。
  - 扩展 TOTP 支持 Steam Guard 5 位字母数字验证码（`encoder=steam`）与 `TimeOtp-Secret-Base64`/`UTF8`，并实现 KeePass 标准字段引用 `{REF:<Wanted>@<SearchIn>:<Text>}` 自动解析。
- **高熵密码生成器与精准强度评估**：升级词表至 1,296 词 EFF 风格高熵词表（$6^4$ 空间，每词 10.34 bit 熵），词组模式独立计算真实信息熵，增强 l33t 变形弱口令/年份/重复片段检测，并新增纯内存会话级生成历史。

## [0.1.4] - 未发布（开发中）

### 安全加固与修复

- **Autofill 防钓鱼与后台自动锁库**：移除高危包名末段模糊标题匹配，新增内置 PSL（Public Suffix List）严格 eTLD+1 校验、共享托管域隔离、协议降级拦截（禁止向 `http://` 填 `https://` 凭据）、跨源 iframe 隔离与受信任主流浏览器包名+签名证书白名单；`AutofillSessionStore` 新增基于单调时钟的原生后台 TTL 定时清空并同步清除 `pendingSave`；过滤不可见输入框、响应 `cancellationSignal`、保留密码首尾空格并适配深浅色弹窗文字。
- **SAF 写盘保护与异步 I/O**：外部 SAF `.kdbx` 写入前自动保留私有目录恢复备份，优先 `openFileDescriptor` 截断并 `fd.sync()` 刷盘；全部 SAF/沙盒文件读写切入 `Dispatchers.IO` 协程、限制 64 MiB 安全上限、强制 `content://` 校验并采用唯一临时文件原子替换；修复 `pendingPromise` 异常泄漏致 `SAF_BUSY` 死锁。
- **硬件 Keystore、剪贴板与防截屏**：`BiometricKeystoreModule` 改为版本化别名防重绑取消损坏旧密钥，启用 GCM 12B IV 校验、AAD 上下文绑定、后台 IO 线程及设备密钥 `setUnlockedDeviceRequired(true)`；剪贴板改用 `OnPrimaryClipChangedListener` 代次机制彻底解决 Android 10+ 后台清除失效与明文闭包驻留，API 24+ 统一写入敏感标记；全局 `ActivityLifecycleCallbacks` 统一覆盖 `MainActivity` 与 `AutofillAuthActivity` 的 `FLAG_SECURE`；新增 `data_extraction_rules.xml` 与 `network_security_config.xml` 阻断 Android 12+ D2D 备份并修复 Release 局域网 HTTP 冲突。
- **KDBX、WebDAV 同步与状态稳定性**：将 `ProtectedStreamProcessor` 从 $O(N^2)$ 优化为 $O(N)$ 单次密钥流生成；补齐外层头/VariantDictionary 字段长度校验、永久删除/历史裁剪槽位清零、孤立附件实体回收、XML 注释密钥文件兼容与含 `&` 库名无损保留；修复 `persistVaultMutation` 异常锁死主会话、`resolveConflict` 误覆写缓存、WebDAV `PROPFIND` 跨源 `href` 拦截与 `PUT` 无 ETag 自动 `HEAD` 补采；持久化安全偏好与深浅色主题，修复 TOTP 兼容编辑、自定义字段重命名与分组递归筛选，并将 App 版本展示纳入 `verify:version` 单一事实来源门禁。

## [0.1.3] - 未发布（开发中）

### 移除

- 移除安全体检（Watchtower）引擎模块、底部导航入口及相关界面与测试，底部主导航精简为「密码库 / 生成器 / 设置」。

## [0.1.2] - 未发布（开发中）

### 变更与优化

- 新增 ZeroVault 原创几何盾锁 App Logo（Android Adaptive 矢量图标、5 套密度 PNG 图标及 App 内 `BrandLogo` 组件）。
- 完整适配异形屏、刘海屏、挖孔屏与底部手势栏：新增原生 `DisplayCutout` 窗口模式、`getSystemInsetsSync()` 同步安全区读取、状态栏/导航栏图标深浅色同步及统一 `ScreenHeader` 安全隔离层，确保全部页面与弹窗内容不越过系统顶部状态栏。
- 新增启动默认密码库（`isDefault`）配置：打开 App 或超时锁库回前台时自动唤起默认库生物识别弹窗（或无密码直解 / 自动聚焦密码框）。
- 按高信息密度极简规范完成全部 9 个界面的布局规整与文案精简。

## [0.1.1] - 未发布（开发中）

### 修复

- 彻底消除 React Native Hermes 缺少全局 `TextEncoder` / `TextDecoder` 导致的真机启动即崩问题（纯 TypeScript 严格 RFC 3629 UTF-8 编解码 + 入口自动 polyfill）。
- 消除 `totp.ts`、`webdav.ts`、`watchtower.ts` 对 React Native 残缺版 `URL.js` 的隐式依赖，改用严格 RFC 3986 解析。
- 新增 Android 原生 OkHttp WebDAV 模块（`WebDavNativeModule.kt`），原生支持 `GET`/`PUT`/`HEAD`/`PROPFIND`、禁用重定向与原始二进制字节传输。
- 新增根级 `AppErrorBoundary`，并通过 `assembleRelease` 构建内置完整 Hermes JS Bundle 的独立真机安装包（`app-release.apk`），解决 `app-debug.apk` 无内嵌 bundle 脱离 Metro 报 `Unable to load script` 的问题。

## [0.1.0] - 未发布（开发中）

### 新增

- 初始化 ZeroVault 项目架构、协作规范（`AGENTS.md`）与文档体系（`docs/`）。
- 规划并构建 React Native 0.88 Android 裸工程与 Kotlin 原生安全基座。
- 自主实现 KDBX 3.1 / 4.0 / 4.1 协议引擎（严格区分空密码与无密码组件、支持密钥文件与 TOTP）。
- 实现本地 SAF 与 WebDAV（含远程数据库与远程密钥文件）多库同步及冲突处理引擎。
- 实现 Android Keystore + BiometricPrompt 硬件级生物识别解锁、原生密码学加速、`FLAG_SECURE`、敏感剪贴板与系统自动填充服务（AutofillService）。
- 构建 Keyguard 风格商业界面、密码/词组生成器与 Watchtower 安全体检。
