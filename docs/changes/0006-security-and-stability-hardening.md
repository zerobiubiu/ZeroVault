# 0006 - 0.1.4 全量安全加固与稳定性缺陷修复

- **状态**：已执行
- **影响范围**：`android/`、`src/kdbx/`、`src/storage/`、`src/security/`、`src/native/`、`src/theme/`、`src/app/`、`tools/`、`tests/`、`.github/workflows/`
- **前置文档**：[0005-open-source-and-release-ci.md](0005-open-source-and-release-ci.md)
- **替代文档**：无
- **生效版本**：`0.1.4`（Android `versionCode 5`）

---

## 1. 背景

针对 ZeroVault 0.1.3 全库静态安全与质量审计暴露的全部 Critical、High 与 Medium 缺陷进行系统性修复，重点消除 Autofill 钓鱼风险与后台永不锁库、SAF 直接截断写盘损坏、Android 10+ 剪贴板后台清除失效、KDBX 受保护字段 $O(N^2)$ 性能退化、编辑异常锁死主会话及安全设置重启丢失等问题。

## 2. 方案与实施清单

### 2.1 Android 原生安全与稳定性
- **Autofill 防钓鱼与原生后台自动锁库**：
  - 新增 `android/app/src/main/java/com/zerovault/app/autofill/AutofillSecurityMatcher.kt`：彻底删除高危 `pkgLeaf` 标题模糊匹配，包名仅允许严格相等 `androidapp://<pkg>`；内置公共后缀（PSL）与共享托管域规则，阻止单标签 TLD、公共后缀与跨子域匹配；阻止向 `http://` 页面填充 `https://` 凭据；新增主流浏览器包名 + 签名证书 SHA-256 白名单。
  - 重构 `AutofillSessionStore.kt`：接入单调时钟（`elapsedRealtime`）与后台定时器，应用切后台超期后即使未回前台也自动清空并同步清除 `pendingSave`。
  - 重构 `ZeroVaultAutofillService.kt`：过滤不可见视图、检测跨源 iframe 混合表单、响应 `cancellationSignal`、保留密码首尾空格；`autofill_suggestion_item.xml` 改用系统语义文本色适配深浅色模式。
  - 更新 `MainApplication.kt` 与 `AutofillAuthActivity.kt`：全局 `ActivityLifecycleCallbacks` 统一管控全部 Activity 的 `FLAG_SECURE` 并驱动前后台切换锁库事件。
- **SAF 写盘保护、异步 I/O 与剪贴板后台清除**：
  - 重构 `SafStorageModule.kt`：SAF 外部写入前在私有目录 `backups/` 自动留存加密恢复备份，优先 `openFileDescriptor` 截断并 `fd.sync()` 刷盘；全部 SAF/沙盒 I/O 切入 `Dispatchers.IO` 协程、强校 `content://` 与 64 MiB 上限、唯一临时文件原子替换；`pendingPromise` 改 `AtomicReference` 杜绝 `SAF_BUSY` 死锁；剪贴板改 `OnPrimaryClipChangedListener` 代次机制绕开 Android 10+ 后台禁读且不留明文快照，API 24+ 写入敏感标记；新增单调时钟与 Autofill 超时配置桥接。
- **硬件 Keystore、原生密码学与 WebDAV 网络层**：
  - 重构 `BiometricKeystoreModule.kt`：生物识别重绑使用版本化别名，加密成功后再删旧密钥；后台 IO 线程执行 Keystore 操作、12B IV 校验、v2 信封 AAD 绑定、`LifecycleObserver` 防销毁泄漏与设备密钥 `setUnlockedDeviceRequired(true)`。
  - 重构 `NativeCryptoModule.kt`：解码与分配全入 `try/finally`，显式捕获 `OutOfMemoryError`、严格校验 Argon2/对称加密参数上下界、`aesKdf` 定期 `ensureActive()`。
  - 重构 `WebDavNativeModule.kt`：方法白名单、原生 HTTPS/`MODERN_TLS` 校验、64 MiB 流式响应体上限、`callTimeout`、多值响应头合并与按 `requestId` 取消。
  - 新增 `res/xml/data_extraction_rules.xml` 与 `res/xml/network_security_config.xml`，更新 `AndroidManifest.xml` 与 `android/app/build.gradle`（显式声明 OkHttp、新增 Release 签名门禁、`versionCode 5` / `versionName "0.1.4"`）及 `.github/workflows/release-apk.yml`。

### 2.2 KDBX、WebDAV 同步、安全与界面状态修复
- `src/kdbx/xml.ts`：`ProtectedStreamProcessor` 改为两趟 $O(N)$ 单次密钥流生成，消除大库 $O(N^2)$ 卡顿与内存膨胀。
- `src/kdbx/header.ts`、`binary.ts`、`credentials.ts`、`vault.ts`、`types.ts`、`index.ts`：补齐外层/内层头与 `VariantDictionary` 长度及下界校验、KDBX 3.1 块流上限、XML 注释 KeyFile 兼容、含 `&` 库名 DOM 写入、永久删除/历史裁剪槽位清零、孤立附件实体回收与索引重排，并经模块门面导出 `parseSafeXml`。
- `src/storage/webdav.ts`、`sync-engine.ts`、`profile-store.ts`、`types.ts`：`PROPFIND` 拦截跨源 `href` 与非 2xx `propstat`；`PUT` 无 ETag 自动 `HEAD` 补采；412 重拉缺失显式报错；持久化非秘密偏好 `settings.json`；Android 宿主原生缺失拒绝静默降级内存存储。
- `src/security/generator.ts`、`session-guard.ts`：默认改用运行时密码学提供者、批量随机池与 `NaN` 长度防护；`shouldAutoLock` 防时钟回拨并接入单调时钟。
- `src/app/`、`src/theme/theme-context.tsx`、`tools/verify-version.mts`：修复 `persistVaultMutation` 异常锁死主会话、`resolveConflict` 误覆写本地缓存、`unlockVault` 缓存标记回写；持久化安全偏好与主题；修复详情页同步刷新、TOTP 兼容编辑与旧键清理、自定义字段改名、回收站禁用提示、分组递归筛选及版本展示单一事实来源校验。

## 3. 执行验证记录

- **执行环境**：Windows + Bun 1.4.5 + OpenJDK 25.0.4 + Android SDK 37.0 / NDK 27.1.12297006
- **验证命令与实际输出**：
  1. `bun run verify:all`
     - `版本一致性门禁通过：0.1.4`
     - `设计令牌生成并校验通过：共 42 组深浅色文本配对，最低对比度 6.11:1 (>= 4.5:1)。`
     - `tsc --noEmit -p tsconfig.json`：零错误通过
     - `vitest run`：`Test Files 7 passed (7)`, `Tests 28 passed (28)`
  2. `.\gradlew.bat :app:testDebugUnitTest :app:compileDebugKotlin --console=plain`
     - `BUILD SUCCESSFUL in 1m 24s`（`AutofillSecurityMatcherTest` 等 JVM 单元测试与全部 Kotlin 源码编译通过）
- **验证结论**：通过。
- **已知限制**：本回合未在实体 Android 手机上执行交互式 `BiometricPrompt` 与真机剪贴板/Autofill 端到端验证。

## 4. 后续验证建议

- 在真机上验证开启「允许 HTTP」连接局域网 WebDAV、开启生物识别与未开启生物识别时的锁屏保护表现，以及 Android 10+ 后台剪贴板 30 秒自动清空。
