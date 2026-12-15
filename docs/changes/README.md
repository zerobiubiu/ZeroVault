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
