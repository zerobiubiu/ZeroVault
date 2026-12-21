# 0025 - 生成器滑块拖拽修复与交互重构

- **状态**：已实现（待发布）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/ui/components/Components.kt`、`android/app/src/main/java/com/zerovault/app/ui/VaultForms.kt`
- **前置文档**：`docs/changes/0024-modern-ui-visual-refresh.md`
- **生效版本**：`0.8.0`（未递增）

## 背景

用户反馈密码生成器的位数/长度滑块「根本不能拖，只能点，很难用」，要求按基本设计逻辑与人机交互重新设计生成器。

## 根因

1. `ZvSliderRow` 的指针处理只调用了 `detectTapGestures`，没有任何拖拽手势；滑动时手势被取消，值不变。
2. `pointerInput(value, range, step)` 把当前 `value` 作为 key，拖动过程中每次值变化都会重启手势协程，即使加上拖拽也会被反复打断。
3. 触摸坐标按整个控件宽度换算，未扣除滑块拇指半径与可移动行程，轨道两端点击位置与视觉不一致。
4. 加减步进按钮仅 44dp，低于 48dp 触控底线。
5. 生成器缺少显式「重新生成」动作；快速拖动时多个 `generate` 协程并发写回，可能出现旧结果覆盖新结果。
6. 预览密码随位数增加从 1 行变 2–3 行，会推动下方滑块位置，拖动时滑块在手指下跳动。
7. 主操作按钮位于选项卡片之后，首屏被底部悬浮 Dock 截断，需要滚动才能看到。

## 方案

### 1. 滑块重写（`Components.kt`）

- 使用 `awaitEachGesture` + `awaitFirstDown` + `drag`：按下即更新、移动持续更新、抬手结束；全程消费事件避免父滚动容器抢手势。
- `pointerInput(first, last, safeStep)` 只依赖范围与步长，拖动中不重启；`onChange` 通过 `rememberUpdatedState` 读取最新回调。
- 坐标换算：`usable = width - 2 × thumbRadius`，`fraction = (x - thumbRadius) / usable`，按 `step` 四舍五入对齐并 clamp 到 `[first, last]`；与视觉轨道（左右各 12dp 内缩）和 24dp 拇指行程一致。
- 视觉与可访问性：8dp 轨道、24dp 带投影拇指、48dp 触摸高度；`progressBarRangeInfo` + `stateDescription` + `setProgress` 支持 TalkBack 调节；`unit` 参数显示「20 位 / 6 词」。
- 步进按钮外圈 48dp 可点区域 + 40dp tonal 圆形视觉，满足 48dp 触控底线。

### 2. 生成器状态机（`GeneratorModel`）

- 每次生成先取消上一个 `generateJob`；`CancellationException` 重新抛出；写回前用 `isActive` 防止已取消任务覆盖新结果。
- 密码生成与强度评估一起放进 `Dispatchers.IO`，减少主线程工作。
- 生成失败时清空旧密码与强度报告并显示错误，避免继续复制过期结果。

### 3. 生成器页面重排（`GeneratorScreen`）

- 模式分段：密码 / 词组 / PIN。
- 结果卡片：标题「生成结果」+ 长度摘要徽标（如 `20 位`）、固定最小高度 44dp 的单行横向滚动密码预览区（`PasswordGlyphs(..., singleLine = true)`，任意长度都不换行，保证卡片高度恒定，滑块与选项卡全程不位移；重新生成时滚动位置归零）、强度标签 + 熵值 + 线性强度条。
- 结果操作前置到选项之前：`重新生成` + `复制` 并排 tonal 按钮，主按钮 `用此密码新建条目`；空结果时禁用复制/使用。
- 选项卡片：带单位与加减按钮的滑块、快捷预设胶囊（密码 `12/16/20/24/32/48`、词组 `4/5/6/8/10/12`、PIN `4/6/8/12/16`）、字符集胶囊（A-Z / a-z / 0-9 / !@# / 排除易混淆），每类带小标题。

## 实施文件清单

- `android/app/src/main/java/com/zerovault/app/ui/components/Components.kt`：重写 `ZvSliderRow` 与 `ZvStepButton`，新增手势/取整导入；`PasswordGlyphs` 新增 `singleLine` 单行横向滚动模式。
- `android/app/src/main/java/com/zerovault/app/ui/VaultForms.kt`：`GeneratorModel` 并发取消与错误处理；`GeneratorScreen` 结果卡、操作前置、单行固定高度预览、预设与选项分组。

## 执行验证记录

- 模拟器实测（`ZV_Review` 1080×2400，x86_64 debug 包）：
  - 密码模式：初始 `20 位`；横向拖动 `300→800` 后变为 `52 位`；同一 y 坐标反向拖动 `800→250` 后变为 `18 位`；拖动前后 SeekBar 边界保持 `[84,1771][996,1897]`，确认预览高度稳定、滑块不跳动。
  - 全量程复测（单行预览版）：SeekBar 边界 `[84,1614][996,1740]`；密码拖动到右端 `64 位`、点击左端 `8 位`；词组拖动 `4 词 ↔ 12 词`；PIN 拖动 `4 位 ↔ 16 位`；三种模式与全程拖动前后 SeekBar 边界均保持 `[84,1614][996,1740]`，无任何纵向位移。
  - 点击轨道中点：`36 位`；点击预设 `32`：`32 位`；点击「重新生成」后密码由 `@Vm#U%ACa{&B^994A6n_{j(6*QbW2Sic` 变为 `ujA/6GRHWS9%a,.Xx4*Z#baY+a3L!i][`。
  - 词组模式：初始 `6 词`，拖动后 `11 词`；PIN 模式：初始 `6 位`，拖动后 `13 位`。
  - 截图确认：首屏完整显示结果卡、重新生成/复制、主操作按钮与选项卡片（含滑块、预设、字符集标题），无被底部 Dock 截断的主按钮；密码超长时单行横向滚动，不换行、不顶动下方内容。
  - 视觉修正：结果卡预览由「固定 104dp 三行」改为单行横向滚动（最小高度 44dp），避免词组 12 词等超长内容超过三行后仍撑高卡片；操作按钮组移动到选项卡片之前，主 CTA 首屏可见。
- Android 门禁：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a` → **BUILD SUCCESSFUL**；JVM **55/55**；lint **0 errors / 28 warnings**。
- 对照包（`com.zerovault.app.compare`，`0.8.0` / `versionCode=12`，正式证书 `CN=ZeroVault`）：**5,016,735 B**，SHA-256 `3fffd11dae525ff4c923d5a0caba1fdae1cb363043e0221be6a876a524876493`；已 `adb install -r` 覆盖安装到真机 `BRT-AN00`（`Success`，`lastUpdateTime=2026-12-21 21:46:02`），设备内 APK 与本地哈希一致；路径 `C:/Users/root/.dev/ZeroVault-compare/ZeroVault-0.8.0-compare-arm64.apk`。

## 后续验证建议

1. 真机长按拖动与快速往返拖动，确认触控采样与帧率正常。
2. TalkBack 下使用音量键/滑动调节滑块，确认读数与生成结果同步。
3. 大字体/窄屏下确认预设与字符集胶囊可横向滚动。
