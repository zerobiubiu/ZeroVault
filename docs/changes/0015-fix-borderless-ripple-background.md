# 0015 - 0.4.0 修复 borderless 波纹导致自绘背景按钮背景丢失（新建 FAB / 筛选胶囊）

- **状态**：已执行
- **影响范围**：`src/app/components/Primitives.tsx`、`src/app/components/SliderRow.tsx`、`src/app/screens/VaultListScreen.tsx`、`src/app/screens/EntryDetailScreen.tsx`、`CHANGELOG.md`、`docs/`
- **前置文档**：[0014-modern-ui-ux-redesign.md](0014-modern-ui-ux-redesign.md)
- **替代文档**：无
- **生效版本**：`0.4.0`（同一未发布版本内回归修复）

## 背景

0.4.0 重构后，底部悬浮「新建」按钮在真机上只剩一圈模糊灰色阴影与白色文字，选中的筛选胶囊（如「全部 1」）同样看不到背景色。

## 根因

`Pressable` 同时设置了 `android_ripple={{ borderless: true }}` 与自身 `backgroundColor`。在 Android Fabric 下，无边界 `RippleDrawable` 作为原生背景时会覆盖样式背景色，视图背景变为透明，仅剩 `elevation` 阴影，视觉上表现为模糊的灰色药丸。

## 方案

移除所有「自身带 `backgroundColor`」的 Pressable 的 `borderless: true`，改用有边界波纹（透明图标按钮仍保留无边界波纹）：

- `VaultListScreen` 悬浮「新建」按钮与顶栏同步状态按钮；
- `Primitives.FilterChip`（全部筛选胶囊）；
- `SliderRow` 减少 / 增加步进按钮；
- `EntryDetailScreen` `ActionIconButton`（激活态带底色）。

## 执行验证记录

- **执行环境**：Windows 11 x64、Bun 1.4.5、Android SDK（`Medium_Phone_API_37.0` 无头模拟器）、Android Studio JBR。
- **验证命令 1**：`bun run verify:all`
  - **实际输出**：版本 `0.4.0` 一致、70 组对比度通过、`tsc --noEmit` 0 错误、Vitest 8 文件 38 用例通过。
- **验证命令 2**：`cd android && ./gradlew :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --no-daemon --console=plain`
  - **实际输出**：`BUILD SUCCESSFUL in 24s`。
- **验证命令 3**：`adb -s emulator-5554 install -r android/app/build/outputs/apk/release/app-release.apk` 后于模拟器创建测试库与条目，临时关闭防截屏后 `screencap` 目视核对。
  - **结果**：悬浮「+ 新建」按钮恢复实心金库蓝背景与清晰白字；「全部 1」筛选胶囊恢复实心选中态与勾选图标；无模糊阴影残留。
- **已知限制**：仅在无头模拟器（Android 17 镜像）验证，真机 OEM 渲染未复核。
