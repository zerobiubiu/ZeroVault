# 0030 - 修复密码库页滑动收起时 Dock 与新建 FAB 动画冲突

- **状态**：已实现（待发布）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/ui/VaultScreens.kt`
- **前置文档**：`docs/changes/0029-precision-vault-design-system-redesign.md`
- **生效版本**：`0.9.1`（`versionCode 14`，未递增）

## 背景

在密码库列表页向上滑动（浏览下方内容触发收起）时，底部悬浮 Dock 栏与「新建」悬浮按钮（`HideableFab`）的退出动画发生明显位移冲突与重叠。

根因位于 `VaultScreens.kt`：

- `dockOffset` 通过弹簧动画从 `0.dp` 平滑滑向 `140.dp`；
- 但 `bottomChromeHeight` 原先写作 `if (dockVisible) 80.dp else 0.dp`，在 `dockVisible` 翻转为 `false` 的同一帧瞬间从 `80.dp` 跳变为 `0.dp`；
- 导致消费 `LocalZvBottomChromeHeight` 的 `HideableFab`（`bottom = bottomChrome + 16.dp`）在原地缩放淡出期间被瞬间向下瞬移 `80.dp`，直接撞上仍在下滑中的 Dock，同时导致列表 `contentPadding.bottom` 以及设置/生成器页底部留白在滚动中突变抖动。

## 方案

1. 将 `bottomChromeHeight` 改为仅依赖布局模式：`if (!wide && stack.isEmpty()) 80.dp else 0.dp`，不再随 `dockVisible` 瞬时跳变。
   - `HideableFab` 收起/恢复时始终锚定在 Dock 原位上方（`96.dp` + 导航栏安全区），原地缩放淡出/淡入，Dock 独立平滑下滑/上浮，互不碰撞。
   - `LazyColumn`、`Page` 与 `GeneratorScreen` 底部留白保持稳定，消除滚动期高度跳动。
   - `toastBottomOffset` 仍保留独立 `animateDpAsState`（`96.dp ↔ 20.dp`），随 Dock 同步平滑升降。
2. 将 `HideableFab` 的退出动画从弹簧 `scaleOut` 收紧为 `tween(110/130ms, FastOutSlowInEasing)`，使按钮干脆退场不拖尾。

## 实施文件清单

- 修改：`android/app/src/main/java/com/zerovault/app/ui/VaultScreens.kt`
- 新增：`docs/changes/0030-fix-dock-fab-collapse-conflict.md`
- 更新：`docs/changes/README.md`、`docs/README.md`

## 执行验证记录

- **执行环境**：Windows，JBR（`C:\Program Files\Android\Android Studio\jbr`），Android SDK（`C:\Users\root\AppData\Local\Android\Sdk`），`cargo-ndk` arm64-v8a，Honor `BRT-AN00` 无线调试。
- **验证命令**：内存加载 `C:\Users\root\.dev\ZeroVault-signing\keystore.properties` 至 `ZEROVAULT_RELEASE_*` 后执行 `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a --console=plain`（未回显任何密钥值）。
- **实际输出**：
  - `BUILD SUCCESSFUL in 1m 10s`；JVM 单测 **55 通过 / 0 失败 / 0 跳过**；Lint **0 errors, 30 warnings**。
  - 签名产物：`android/app/build/outputs/apk/release/app-release.apk`，`5,130,131` 字节，SHA-256 `3a722a241453cebc8b8a96a05866adc9fb896f63514c9874ba95c1ba6d9b5696`。
  - `apksigner verify --print-certs` 通过，证书 SHA-256 `27550bdf7f8bf2e3909f8281aadba85623f951f015392b1d3f080a34913d3561`。
  - `adb -s adb-A7UX6R6924019608-oe39Uq._adb-tls-connect._tcp install -r` 返回 `Success`；`versionName=0.9.1 / versionCode=14`；`firstInstallTime=2026-12-21 23:30:29` 不变，`lastUpdateTime=2026-12-22 20:32:49`。
- **已知限制**：尚未由我在真机上目测录屏逐帧确认滑动手感，待你在 `BRT-AN00` 上实操核对；未重跑 Rust 与 `connectedDebugAndroidTest`（本轮仅改动 Compose 动画 2 处）。

## 后续验证建议

在真机密码库页快速上下滑动及反复打断反向滚动，确认 Dock 下滑与「新建」原地缩小淡出衔接自然，且滑到底部时末项不被遮挡。
