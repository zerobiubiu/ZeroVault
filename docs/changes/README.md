# 变更记录索引

本目录保存不可变的源码变更随行记录。定稿后不重写，后续变更另建新文档并标注替代关系。

## 变更清单

| 编号 / 文件 | 状态 | 生效版本 | 概览 |
| --- | --- | --- | --- |
| [0001-initial-release.md](0001-initial-release.md) | 已执行 | `0.1.0` | ZeroVault 首期完整实现、全量单测与 Android Debug APK 编译验收记录 |
| [0002-android-runtime-fixes.md](0002-android-runtime-fixes.md) | 已执行 | `0.1.1` | Hermes TextEncoder/TextDecoder 与 URL 兼容修复、原生 OkHttp WebDAV 及独立 Release APK 实机启动验收 |
| [0003-ui-polish-logo-cutout-autounlock.md](0003-ui-polish-logo-cutout-autounlock.md) | 已执行 | `0.1.2` | 原创几何盾锁 Logo、异形屏/状态栏安全区、启动自动唤起默认库解锁与全页 UI 布局文案重构 |
| [0004-remove-watchtower.md](0004-remove-watchtower.md) | 已执行 | `0.1.3` | 移除安全体检（Watchtower）模块与导航入口，精简为三栏并构建 0.1.3 Release APK |
| [0005-open-source-and-release-ci.md](0005-open-source-and-release-ci.md) | 已执行 | `0.1.3` | MIT 开源协议、安全 CI 工作流及 GitHub Release 自动打包发布 APK |
| [0006-security-and-stability-hardening.md](0006-security-and-stability-hardening.md) | 已执行 | `0.1.4` | 全量 Critical/High/Medium 安全与稳定性修复（Autofill 防钓鱼与后台锁库、SAF 写前备份、剪贴板后台清除、KDBX O(N) 优化与偏好持久化） |
| [0007-kdbx-merge-full-features-generator.md](0007-kdbx-merge-full-features-generator.md) | 已执行 | `0.2.0` | 条目级智能合并、主密码与 KDF 参数在线调整、分组/附件/历史闭环、Steam TOTP/字段引用及 1,296 词高熵生成器 |
| [0008-ndk-argon2-inline-autofill-r8-ci.md](0008-ndk-argon2-inline-autofill-r8-ci.md) | 已执行 | `0.3.0` | 原生 NDK C/JNI 多线程 libargon2、Android 11+ Inline Autofill 与认证回填、R8 混淆压缩及 CI 原生测试门禁 |
| [0009-fix-biometric-keystore-illegal-block-size.md](0009-fix-biometric-keystore-illegal-block-size.md) | 已执行 | `0.3.1` | 修复 Keystore 生物识别认证前调用 `updateAAD` 触发 `IllegalBlockSizeException` 及设备密钥 OEM 兼容回退 |
| [0010-webdav-instant-unlock-and-background-sync.md](0010-webdav-instant-unlock-and-background-sync.md) | 已执行 | `0.3.1` | WebDAV 解锁页提前预拉取、本地缓存秒开、远程密钥缓存优先、`HEAD` ETag 预检与后台热刷新同步 |
| [0011-2fa-qr-import-and-multi-encoding.md](0011-2fa-qr-import-and-multi-encoding.md) | 已执行 | `0.3.1` | 离线 CameraX+ZXing 扫码与相册识图、Base32/32位Hex/Base64/UTF-8 与 Google Authenticator 迁移码解析及实时预览 |
| [0012-kdbx-unlock-performance-neon-native-pipeline-biometric-kdf-cache.md](0012-kdbx-unlock-performance-neon-native-pipeline-biometric-kdf-cache.md) | 已执行 | `0.3.1` | ARMv8 NEON Argon2 持久化线程池、KDBX 4.x 原生 HMAC/解密/Gzip/UTF-8 管线、StrongBox 0ms KDF 硬件缓存与单遍摘要扫描 |
| [0013-zero-copy-native-kdbx-cache-and-autofill-on-unlock.md](0013-zero-copy-native-kdbx-cache-and-autofill-on-unlock.md) | 已执行 | `0.3.1` | 原生零拷贝直读私有缓存与硬件 SHA-256（消灭整库 Base64 往返）、单遍 O(N) 延迟 Autofill 同步与 40ms 快速唤起 |
| [0014-modern-ui-ux-redesign.md](0014-modern-ui-ux-redesign.md) | 已执行 | `0.4.0` | 执行设计文档 0001 全四阶段：设计系统 2.0、矢量图标、统一路由栈、全界面重构、触觉/自动填充/扫码原生融合与宽屏 Master-Detail 适配 |
| [0015-fix-borderless-ripple-background.md](0015-fix-borderless-ripple-background.md) | 已执行 | `0.4.0` | 修复 borderless 波纹覆盖 Pressable 背景色导致新建 FAB 模糊、选中筛选胶囊不可见 |
| [0016-fix-cold-start-profiles-and-native-prefs-bridge.md](0016-fix-cold-start-profiles-and-native-prefs-bridge.md) | 已执行 | `0.4.1` | 修复原生偏好桥参数错配导致冷启动已有连接消失、重配后出现两个连接 |
| [0017-ui-ux-polish-autofill-sync-and-feature-expansion.md](0017-ui-ux-polish-autofill-sync-and-feature-expansion.md) | 已执行 | `0.7.0` | 全量落地设计方案 0002（Phase 1 设计系统 2.1 与全端 UI 精修、Phase 2 Autofill/墓碑同步与底层释放、Phase 3 导入/批量/安全策略/国际化） |
| [0018-stage1-rust-core-and-uniffi.md](0018-stage1-rust-core-and-uniffi.md) | 已执行（阶段 1 已验收） | `0.7.0`（未递增） | 阶段 1：`rust/vault-core` + `rust/vault-ffi`、KDBX/安全/业务域核心、UniFFI Android 绑定与 `cargo-ndk` 4 ABI Gradle 接入 |
| [0019-stage2-native-android-decoupling.md](0019-stage2-native-android-decoupling.md) | 已执行（自动测试通过；系统级回填待补，待验收） | `0.7.0`（未递增） | 阶段 2：原生 Kotlin 系统层解耦与原位继承 PoC（会话/Keystore/迁移/SAF/Autofill/WebDAV/QR、复核修正与 JVM+仪器化验证） |
| [0020-stage3-compose-ui-and-stage4-cutover.md](0020-stage3-compose-ui-and-stage4-cutover.md) | 已实现，待负责人验收 | `0.8.0` | 阶段 3 Compose 13 屏与领域 ViewModel；阶段 4 清除 RN/JS/TS/C 旧代码与 BouncyCastle、R8/ABI、CI 与强制正式签名门禁、体积与验证记录 |
| [0021-ui-alignment-and-layout-fixes.md](0021-ui-alignment-and-layout-fixes.md) | 已实现（待发布） | `0.8.0`（未递增） | 修复 Compose UI 双重水平缩进、列表贴边/孤立按钮、重复页头、隐藏分隔线、Toast 遮挡与图标语义，并完成模拟器逐屏截图与门禁验证 |
| [0022-webdav-directory-browser.md](0022-webdav-directory-browser.md) | 已实现（待发布） | `0.8.0`（未递增） | WebDAV 来源改为服务器地址+账号密码后浏览目录选择 .kdbx 与密钥文件，含面包屑/上级导航/同源校验与模拟 WebDAV 端到端验证 |
| [0023-webdav-error-mapping-and-shared-key-auth.md](0023-webdav-error-mapping-and-shared-key-auth.md) | 已实现（待发布） | `0.8.0`（未递增） | 修正 WebDAV/SafBackup/SSL/网络异常映射顺序并修复同源 WebDAV 密钥文件复用空密码导致 401 的缺陷 |
| [0024-modern-ui-visual-refresh.md](0024-modern-ui-visual-refresh.md) | 已实现（待发布） | `0.8.0`（未递增） | 设计系统 2.2 视觉焕新：圆角/表面色、Rounded 图标、胶囊按钮、悬浮 Dock、卡片列表与分组设置、分段控件与强度条，80 组对比度门禁 + 55 项 JVM 单测 + 模拟器逐屏截图验收 |
| [0025-generator-slider-and-ux-redesign.md](0025-generator-slider-and-ux-redesign.md) | 已实现（待发布） | `0.8.0`（未递增） | 生成器滑块支持真实拖拽并修复手势重启/坐标偏移；状态机取消旧任务；结果卡固定高度、操作前置、重新生成与快捷预设；三模式拖拽与预设实测 + Android 门禁通过 |
| [0026-dynamic-ui-interactions.md](0026-dynamic-ui-interactions.md) | 已实现（待发布） | `0.8.0`（未递增） | 动态交互重构：悬浮 Dock 拖动切换与滚动收起、动态搜索、折叠标题、生成器固定分段拖动、根/Tab/路由/弹层平顺过渡、ZvHaptics 分级触觉与模拟器全流程验证 |
| [0027-list-toolbar-fab-and-system-bar.md](0027-list-toolbar-fab-and-system-bar.md) | 已实现（待发布） | `0.9.1` | 新建按钮缩放显隐、单行分类/分组/排序工具栏（分类下拉面板、无横向滚动）、分类空态修正、底部系统横条适配 |
| [0028-overall-design-consistency.md](0028-overall-design-consistency.md) | 已实现（待发布） | `0.9.1` | 全站视觉与对齐一致性：卡片表面/描边次级按钮/填充输入/16dp 栅格/选项换行/键值行/空态图标 |
| [0029-precision-vault-design-system-redesign.md](0029-precision-vault-design-system-redesign.md) | 已实现（待发布） | `0.9.1`（未递增） | 设计语言 3.0「精密金库」重构：126 组浅/深/纯黑 OLED 对比度、去白卡投影、M3 桥接、NavRail 宽屏、原生 Autofill/QR 同源令牌与体验断层全量修复 |
| [0030-fix-dock-fab-collapse-conflict.md](0030-fix-dock-fab-collapse-conflict.md) | 已实现（待发布） | `0.9.1`（未递增） | 修复滚动收起时 `bottomChromeHeight` 瞬变导致新建 FAB 瞬移撞上 Dock 及列表底部留白抖动 |
