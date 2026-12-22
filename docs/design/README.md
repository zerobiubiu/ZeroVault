# 设计方案目录索引

本目录维护 ZeroVault 的产品交互规划、人机交互（HCI）审计、界面改版蓝图与设计系统演进方案。视觉令牌事实来源位于根目录 [DESIGN.md](../../DESIGN.md) 与 [design-tokens.json](../../design-tokens.json)，产品定位与约束位于 [PRODUCT.md](../../PRODUCT.md)。

## 文档清单

| 编号 / 文件 | 类型 | 状态 | 阅读顺序 | 说明 |
| --- | --- | --- | --- | --- |
| [0001-modern-ui-ux-optimization-plan.md](0001-modern-ui-ux-optimization-plan.md) | 设计方案 | 已执行（历史，RN 时代） | 1 | 基于 v0.3.1 的 UI/UX 现代化方案（设计系统 2.0，已于 0.4.0 落地；架构已由 Compose 替代） |
| [0002-ui-ux-polish-and-feature-roadmap.md](0002-ui-ux-polish-and-feature-roadmap.md) | 设计方案 | 已执行（历史，RN 时代） | 2 | 基于 v0.4.1 的精修与功能演进方案（设计系统 2.1，已于 0.7.0 落地；架构已由 Compose 替代） |

## 关联代码与规范入口

| 关联区域 | 路径 | 说明 |
| --- | --- | --- |
| 产品事实与约束 | [PRODUCT.md](../../PRODUCT.md) | 目标用户、平台边界、安全红线与无障碍要求 |
| 设计系统手册 | [DESIGN.md](../../DESIGN.md) | 设计系统 3.0「精密金库」规范、三套主题与组件契约 |
| 设计令牌事实来源 | [design-tokens.json](../../design-tokens.json) | 原始色阶、浅/深/纯黑三套语义色、扫码令牌与排版尺寸源数据 |
| 令牌生成任务 | [android/tokens.gradle](../../android/tokens.gradle) | `preBuild` 生成 `ZvTokens.kt`（Compose `ZvColors` + 原生 View `ZvColorInts` / `ZvScannerColors`） |
| 对比度门禁 | [ContrastTokenTest.kt](../../android/app/src/test/java/com/zerovault/app/ui/ContrastTokenTest.kt) | 校验浅/深/纯黑 126 组语义与头像配对（WCAG AA ≥ 4.5:1） |
| 主题与基础组件 | [android/app/src/main/java/com/zerovault/app/ui/](../../android/app/src/main/java/com/zerovault/app/ui/) | `theme/ZvTheme.kt`、`components/` 与 13 个 Compose 业务界面 |
| 原生交互界面 | [android/app/src/main/java/com/zerovault/app/](../../android/app/src/main/java/com/zerovault/app/) | 离线 2FA 扫码页（`qr/QrScannerActivity.kt`）与自动填充认证页（`autofill/AutofillAuthActivity.kt`） |

## 废弃与替代关系

当前视觉与交互规范以设计系统 3.0（[DESIGN.md](../../DESIGN.md)）及变更记录 `0029` 为准；`0001` / `0002` 仅作历史演进参考。
