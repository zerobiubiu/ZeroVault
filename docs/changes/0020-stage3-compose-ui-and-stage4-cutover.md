# 0020 - 阶段 3 Compose UI 与阶段 4 清场收口（v0.8.0）

- **状态**：已实现，待负责人验收（自动门禁通过；逐屏冒烟与环境矩阵见蓝图 §12.3/§13.3）
- **生效版本**：`0.8.0`（`versionCode 12`，`com.zerovault.app`；版本源 `android/app/build.gradle`）
- **前置文档**：[0018 阶段 1 Rust Core](0018-stage1-rust-core-and-uniffi.md)、[0019 阶段 2 原生系统层](0019-stage2-native-android-decoupling.md)、[重构蓝图 §12–§13](../refactor/compose-rust-migration.md)
- **替代文档**：无

## 背景

阶段 1/2 已建立 Rust `vault-core`/`vault-ffi`、UniFFI Gradle 管线与 Kotlin 原生系统层；阶段 3 需要用 Jetpack Compose 全面替换 React Native UI 与 `VaultCoordinator`，阶段 4 按蓝图清场旧 RN/JS/TS/Bun、`argon2_jni.c`、BouncyCastle 并收紧 R8/ABI、CI 与发布签名门禁。

## 方案

- **Compose UI**：`android/tokens.gradle` 从 `design-tokens.json` 生成 Compose 令牌；`ui/theme/ZvTheme.kt` 提供深浅色语义令牌；`UnlockScreen.kt`、`SourceScreen.kt`、`VaultScreens.kt`、`VaultForms.kt`、`VaultForms2.kt` 落地 13 屏；`ProfilesViewModel`/`VaultGateway`/`OpenVault` 与各领域 ViewModel 替代 2,937 行 `VaultCoordinator.tsx`；列表仅消费最小摘要，按需读取字段。
- **系统层**：保留并去 RN 化的 `KeystoreVaultManager`/`SealedVaultStore`、`SafDocumentStore`、`WebDavTransport`/`WebDavSyncClient`、`ZeroVaultAutofillService`/`AutofillAuthActivity`、`QrScannerActivity`；锁屏/超时直接通知 Rust 擦除 `VaultSession`；剪贴板代次与 `EXTRA_IS_SENSITIVE` 修复保留。
- **清场与构建**：删除 `src/`、`tests/`、`tools/`、`node_modules/`、`package.json`/`bun.lock`、RN/Babel/Metro/TS/Vitest 配置；删除 `android/app/src/main/cpp/*`、旧 RN 模块与 BouncyCastle 依赖；`android/*.gradle` 改为纯 AGP/Kotlin/Compose + Rust `cargo-ndk`/UniFFI 任务；Release ProGuard 收敛到应用组件、Autofill、UniFFI、JNA、CameraX/ZXing；Release profile 固定 `lto/opt-level=z/strip/codegen-units=1`。
- **CI/发布**：`ci.yml` 增加 Rust fmt/clippy/test 与 Android `:app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`；`release-apk.yml` 删除 Bun 校验，改为 Rust 测试 + Gradle release，缺少 `ANDROID_KEYSTORE_BASE64`/`ANDROID_KEYSTORE_PASSWORD`/`ANDROID_KEY_ALIAS`/`ANDROID_KEY_PASSWORD` 直接失败，校验 tag↔versionName 与历史 tag 的 versionCode 单调递增，并用 `apksigner verify --print-certs` 断言非 debug 与可选 `ANDROID_CERT_SHA256`。
- **签名隔离**：删除 `android/app/debug.keystore`（从 Git 与 `.gitignore` 例外移除）及 `-PzerovaultAllowDebugReleaseSign` 回退；Release 仅在 4 个环境变量齐全时签名，否则产出 unsigned R8 包；生成 release signingConfig 时缺任一密码/别名立即失败。
- **UI 缺陷修补**：详情页 URL 真实 `ACTION_VIEW`（仅 http/https）；受保护自定义字段 20 秒显式显示与复制；设置页补生物识别开启/关闭（主密码验证）、受信任浏览器指纹/待确认清理、本地 `backups/` 列表；冲突页补按条目差异对比（`conflictTitleDiff`，需重新输入主密码验证远端密文）。
- **文档/版本**：版本单一来源改为 `android/app/build.gradle`；新增 ADR-0002、当前架构 `docs/architecture/0002-current-architecture.md`，将 `docs/architecture/0001`、`docs/troubleshooting/0001` 标为已过期，`docs/decisions/0001` 标注替代文档；更新 `AGENTS.md`、`README.md`、`DESIGN.md`、`docs/README.md`、`docs/changes/README.md`、`docs/decisions/README.md`。

## 实施文件清单

- 新增：`android/tokens.gradle`、`android/app/src/main/java/com/zerovault/app/ui/**`（`ZeroVaultApp.kt`、`UnlockScreen.kt`、`SourceScreen.kt`、`VaultScreens.kt`、`VaultForms.kt`、`VaultForms2.kt`、`ui/theme/ZvTheme.kt`、`ui/components/*`、`ui/app/*`、`ui/model/EntryProjection.kt`）、`docs/decisions/0002-compose-rust-core.md`、本记录。
- 修改：`android/app/src/main/java/com/zerovault/app/MainActivity.kt`、`MainApplication.kt`、`android/app/src/main/java/com/zerovault/app/{autofill,qr}/*`（去 RN/原生对齐）、`android/app/src/main/res/values*/styles.xml`、`android/app/build.gradle`、`android/build.gradle`、`android/settings.gradle`、`android/gradle.properties`、`android/app/proguard-rules.pro`、`.github/workflows/*.yml`、`AGENTS.md`、`README.md`、`DESIGN.md`、`CHANGELOG.md`、`docs/README.md`、`docs/refactor/compose-rust-migration.md`、`docs/*/README.md`。
- 删除：旧 `src/`、`tests/`、`tools/`、`node_modules/`、`package.json`/`bun.lock` 及 RN/JS 工程文件；`android/app/src/main/cpp/**`、`crypto/**`、`ZeroVaultPackage.kt`、旧 RN `*Module.kt` 与对应旧测试。

## 执行验证记录

- 执行环境：Windows Git Bash；Rust `1.99.1` / `cargo-ndk 4.1.2`；JDK 21；Android SDK 37 / build-tools 37.0.0 / NDK 27.1.12297006；Gradle 9.4.1 / AGP 9.2.1 / Kotlin 2.2.0；模拟器 API 37（`emulator-5570`）。
- `cd rust && cargo fmt --all -- --check` → 通过。
- `cd rust && cargo clippy --workspace --all-targets -- -D warnings` → 0 警告。
- `cd rust && cargo test --workspace` → **34/34 通过**（含 F01–F09、F12a–d、F13 运行时大库、F14a–h、TOTP/PSL/导入器/同步、`session_reload`、受保护字段保留与空值清除回归；F10/F11/F15 为 `external-pending`）。
- `./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a --console=plain` → **BUILD SUCCESSFUL**；`Version gate OK: 0.8.0 (12)`；`lintDebug` 0 errors（27 warnings 为依赖/JNA 16KB 对齐及既有 Compose 建议）；`testDebugUnitTest` **52 tests / 0 failures / 0 errors**。
- `./gradlew :app:connectedDebugAndroidTest --console=plain` → **7/7 通过**（旧配置/Keystore 信封、SAF 分块备份、原生会话解锁/锁库、原生 Autofill 不启动 RN、Dataset 构建、content URI 二维码图片解码、前台 Activity 敏感剪贴板标记与清除）。
- 仪器化测试隔离修复：`nativeAutofillAuthActivityUnlocksWithoutStartingRnMainActivity` 不再使用真实 `filesDir/zerovault`，改为 `cacheDir/stage2-autofill-ui-$suffix` 临时根目录，并在 finally 断言真实 `filesDir/zerovault/profiles.json` 前后字节不变（哨兵断言通过）；`AutofillAuthActivity` 改从注入 `repository.rootDir()` 读取档案，避免测试/运行态数据串写。
- 编辑保存语义修复：清空密码/2FA 时提交显式空字符串以清空旧值（读取失败时传 null 保留旧值，避免误清）；删除自定义字段生成 `value=null` 的删除 patch；既有受保护字段不进入 patch 列表、保存时保持原值。新增 `EntryProjectionTest` 2 项与 Rust `safety_ops::empty_password_and_totp_clear_fields_while_none_preserves` 回归测试。
- 13 屏验收边界：3.1 完成建库/解锁/主页冒烟；3.2 完成列表、搜索（命中/无结果）、分组创建与条目归属、移入回收站/回收站筛选/恢复、实时 TOTP 码（375480 等）冒烟；3.3–3.5 完成详情、历史版本查看、全屏大字、编辑器、生成器、设置页部分冒烟；受保护字段/附件/QR 实扫/WebDAV 冲突/导入/改密/加密切换/诊断等仍未逐项人工验证，对应切片清单保持未勾选。
- 未签名 Release 产物（clean 重建）：`app-release-unsigned.apk` **4,937,403 B（约 4.71 MiB）**，真实 arm64-v8a；`cargoBuildRust` 构建前清空 `rustJniLibs`，并用 `ndk.abiFilters` 将全部原生库限定为指定 ABI，APK 仅含 `arm64-v8a` 的 5 个 `.so`（含 `libvault_ffi.so`）；旧 RN universal Release **62,342,375 B**，体积下降约 **92.1%**。
- 环境变量签名路径另以本地临时非 debug 密钥构建 x86_64 Release（`11,389,732 B`，修复 ABI 过滤前的 4 ABI 残留产物，仅用于签名链路/冷启动采样），`apksigner verify --print-certs` 输出 `CN=ZeroVault Local Test`；临时密钥不提交。
- 冷启动（同一模拟器 emulator-5570 / API 37，清数据 + 3 次 `am start -W`）：旧 v0.7.0 Release 390–509 ms；新 v0.8.0 Release 540–637 ms（回退约 150 ms，如实记录）；debug 包 1528–1857 ms 不作发布性能结论。
- 真机/模拟器冒烟：清空应用数据后启动首屏；Compose 建库表单填写档案与主密码并确认，成功创建并自动解锁进入主页（筛选/排序/回收站/2FA 等入口可见）。
- 模拟器界面冒烟补充：解锁后主页列表/搜索（匹配与无结果）/详情页显示正常；底部三栏此前被全高列表挤出，已用 `Box(weight(1f))` 修复布局，修复后可切换生成器（实时密码/词组/PIN 分区）与设置页（外观/自动锁定/生物识别/受信任浏览器/备份区入口可见）；编辑器补充「扫描二维码导入 2FA」入口、自定义字段新增/删除与受保护开关（受保护字段编辑页不展开、保存时原样保留，详情页 20 秒按需显示）；历史版本卡片补充「显示历史密码」动作；分组创建（Work）、条目归属切换、回收站移入/筛选/恢复、实时 TOTP（375480/182323 等）与全屏大字（P@ssw0rd!23，倒计时）实测正常。
- 设置/安全页冒烟（emulator-5554 无头）：设置页显示外观/自动锁定/生物识别/受信任浏览器/备份区；加密设置页显示 KDBX41/AES256_CBC/ARGON2_ID 与 KDF 参数；修改主密码页将 Secret123! 改为 NewSecret123! 后提示「凭据已更新并重新加密」，force-stop 重启后新密码解锁成功；解锁诊断页显示 KDF 36 ms、解密 0 ms、XML 0 ms、总计 37 ms、文件 885 B、ARGON2ID 16MiB/2次/2线程与 KDF 缓存未命中（重新解锁后诊断数据可见）。
- 受保护字段与清空语义 UI 冒烟（emulator-5554）：新建条目 Bank（密码 OldPass!23 + TOTP JBSWY3DP…），在编辑页新增受保护自定义字段 vault-pin=9999；详情页显示「受保护字段（显示 20 秒）」并可点「显示」呈现 9999、隐藏与复制；再次编辑时页面提示「受保护字段（不在编辑页展开，保持不变）：otp、vault-pin」，直接保存后字段仍在且可再次揭示；清空密码与 2FA 输入后保存，详情页 2FA 行消失、密码保持空隐藏，受保护字段未受影响；历史版本「显示历史密码」现显示 OldPass!23 并提供「复制历史密码」按钮（修复此前仅有状态文案不显示明文的问题）。
- 高级流程与配置矩阵冒烟（emulator-5554 无头）：
  - 旋转：`user_rotation=1` 后横屏进入 Master-Detail 布局并显示「选择条目查看详情」，恢复竖屏后列表正常。
  - 进程回收：在 SAF 文件选择器期间应用进程被系统回收，重新拉起回到解锁页且数据保留，使用主密码重新解锁成功。
  - 加密切换：加密设置页切换到 `CHA_CHA20 + ARGON2_ID (3 次 / 65536 KiB / 2 线程)`，`force-stop` 重启并解锁后加密页仍显示 `CHA_CHA20`，写回与重新解锁通过。
  - 导入/导出：通过 SAF 选择 `/sdcard/Download/import.csv` 成功提示「已导入 1 条，跳过 0 条」，列表出现 `Imported Bank`；通过系统 CreateDocument 导出 `SmokeVault.kdbx`（1,352 B，头部魔数 `03 d9 a2 9a`）并提示「加密备份已导出」。
  - 千条大库：运行时生成 1000 条目 `large-1000.kdbx`（42.58 KiB），经 SAF 添加来源并解锁进入列表，连续 6 次滑动列表正常更新无崩溃（ATD 上 `dumpsys gfxinfo` 返回 0 frames，未取得有效帧率统计，不声称“无掉帧”结论）。
  - 附件选择崩溃定位与修复：`logcat` 捕获 `FATAL EXCEPTION: java.lang.IllegalArgumentException: Parcel: unknown type for value Editor(id=null, prefill=)`，根因为 `VaultHomeContent` 将 `List<VaultRoute>` 放入 `rememberSaveable` 而 `VaultRoute` 未实现 Serializable，退后台/启动文件选择器触发 `onSaveInstanceState` 崩溃。修复为自定义 `listSaver` 路由编码（`encodeVaultRoute`/`decodeVaultRoute`）：保存时剥离 `Editor.prefill` 明文密码，恢复时 `prefill` 强制为空，同时保留 Detail/Editor/Groups/Conflict/Large/ChangePassword/Crypto/Diagnostics 路由；新增 `VaultRouteSerializationTest` 覆盖 9 种路由往返且断言编码结果不含 prefill 密钥。
  - 修复后实测附件链路：编辑页 `添加附件` → SAF 选择 `note.txt` → 返回编辑页显示「待保存附件：msf:20（17 字节）」→ 保存后详情显示附件 `msf:20`/`17 B` → 点击「预览」显示 `hello attachment`；随后补充 `OpenableColumns.DISPLAY_NAME` 读取真实文件名并重测：SAF 选择 `note.txt` 后显示「待保存附件：note.txt（17 字节）」，保存后详情新增 `note.txt`/`17 B`/「预览」条目，原旧条目 `msf:20` 保留。
  - QR 扫码尝试：编辑器「扫描二维码导入 2FA」可拉起 `QrScannerActivity` 并请求相机权限，headless 无相机提示「无法打开相机」；相册选择器在 ATD 上按 `image/*` 过滤未展示已写入 MediaStore 的 `qr-demo.png`，未完成相册选图返回链路；解码核心由 `QrCodeDecoderTest` 覆盖标准/反色/旋转 YUV 帧。
  - QR 图片解码修复：新增 `QrImageDecodeInstrumentedTest` 用 debug FileProvider 将 ZXing 生成 PNG 暴露为 `content://` URI，实跑发现 `QrCodeDecoder.decodeImageUri` 的 `openInputStream()?.use { decodeStream(inJustDecodeBounds=true) } ?: throw` 因 decodeStream 在仅测宽高时返回 null 而恒抛「无法读取所选图片文件」；修复为先判空流再 `use`，仪器化测试通过并从 content URI 解码出 otpauth URI（connected 7/7）。
  - 系统 Autofill 端到端验证：启用 `autofill_service=com.zerovault.app/.autofill.ZeroVaultAutofillService`，安装独立包名宿主 `com.example.zvhost`（临时测试 APK，不在仓库），vault 内建 `androidapp://com.example.zvhost` 条目并锁库。实测：宿主用户名框触发系统 Autofill 弹出「解锁 ZeroVault | com.example.zvhost」→ 点击进入原生 `AutofillAuthActivity`（未启动 MainActivity）→ 输入主密码并「解锁并填充」→ 系统弹出候选 dataset「AutofillDemo | autofill-user」以及搜索入口 dataset「在 ZeroVault 中搜索其他凭据…」→ 点击候选后宿主用户名填入 `autofill-user`、密码框填入 15 位密文（`AutofillPass!23`），`dumpsys autofill` 记录请求与 13/15 字符 fieldValues。
  - Autofill 修复：此前 `buildUnlockedFillResponse` 在 `addDataset` 后又无条件 `responseBuilder.setAuthentication(searchSender...)`，导致框架把响应当作待认证并隐藏候选 dataset（只显示「搜索其他凭据」）。修复为搜索入口使用普通 Dataset（`setValue(..., null, presentation)` + dataset 级 `setAuthentication(searchSender)`）；重跑宿主验证候选 dataset 与搜索入口 dataset 同时可见，点击候选成功回填。
- 13 屏与矩阵补充：13 个页面均已渲染冒烟（含 Settings → 同步与冲突页显示 clean 状态与拉取/上传按钮）；`cmd uimode night yes/no` 深色切换无崩溃；旋转横屏 Master-Detail、进程回收后重新解锁、1000 条目大库列表滑动无崩溃均已实测。ATD `gfxinfo` 无帧数据，不虚报帧率；WebDAV 真实冲突端到端：本机 Java mock（10.0.2.2:8765，HEAD/GET/PUT/PROPFIND + ETag）托管 base.kdbx，App 建立 WebDAV 档案并新增 LocalOnly，远端替换为 remote.kdbx 后点「从远端拉取」进入 conflict；差异摘要显示本地新增 Shared/LocalOnly、远端新增 Shared/RemoteOnly；点「智能合并双方变更」后提示「冲突已处理」且状态回 clean，服务端文件更新为 1,191 B 新 ETag，合并后列表含 LocalOnly、RemoteOnly 与两版 Shared。
- 整包覆盖升级实测（emulator-5554 / API 37）：安装旧 v0.7.0（`versionCode 11`，证书为历史仓库 debug 证书 SHA-256 `fac61745dc0903786fb9ede62a962b399f7348f0bb6f899b8332667591033b9c`），通过旧 UI 创建本地密码库并新增条目 `LegacyEntry / legacy-user / LegacySecret`（落盘 `LegacyVault.kdbx`）。以同一历史 debug 证书对 x86_64 Release 0.8.0 临时签名（仅作升级验证，不入库）后 `adb install -r` 返回 `Success`；`versionName=0.8.0`、`versionCode=12`，`firstInstallTime` 保持旧值；启动即进入旧档案解锁页，用旧主密码 `Legacy123!` 解锁成功，列表显示 `LegacyEntry / legacy-user`，详情页揭示 `LegacySecret`。结论：同一签名证书下覆盖升级成立且旧 profiles/SAF 档案/库数据原位保留并可用；若正式包换用新正式证书，旧 debug 签名包无法覆盖安装，需先导出 `.kdbx`、卸载重装并重新配置生物识别/WebDAV 凭据。
- 已知限制：F10/F11/F15 外部样本未补齐；StrongBox/TEE 真机生物识别、外部云盘 SAF Provider 待真机环境；千条滑动无有效帧率数据；QR 相册选图 UI/相机实扫未在设备完成（content URI 解码已有仪器化测试）。GitHub 正式签名 Secrets 已配置（`ANDROID_KEYSTORE_BASE64` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD` / `ANDROID_CERT_SHA256`，密钥库保存在仓库外）；0.8.0 作为全新正式签名 App 发布，旧版调试签名包不提供覆盖升级。

## 后续验证建议

1. 正式签名 Secrets 已配置；通过 v0.8.0 tag 发布流程验证签名、证书指纹断言与 Release 资产发布。
2. 补充 `external/` 的 F10/F11/F15 样本并复跑 Rust 与旧 Kotlin 互操作。
3. 在真实浏览器/输入法宿主补测 Autofill（本机已用独立包名宿主验证系统全链路）；用真机采样 0.8.0 冷启动/解锁耗时与 1000+ 条目滚动帧率，补齐 13 屏矩阵。
