# 设计方案目录索引

本目录维护 ZeroVault 的产品交互规划、人机交互（HCI）审计、界面改版蓝图与设计系统演进方案。视觉令牌事实来源仍位于根目录 [DESIGN.md](../../DESIGN.md) 与 [design-tokens.json](../../design-tokens.json)。

## 文档清单

| 编号 / 文件 | 类型 | 状态 | 阅读顺序 | 说明 |
| --- | --- | --- | --- | --- |
| [0001-modern-ui-ux-optimization-plan.md](0001-modern-ui-ux-optimization-plan.md) | 设计方案 | 已执行 | 1 | 基于 v0.3.1 源码与人机交互指南的整体设计与 UI/UX 现代化优化方案（含诊断评分、设计系统 2.0、导航栈、全界面蓝图与分阶段落地路线，已于 0.4.0 全量落地） |
| [0002-ui-ux-polish-and-feature-roadmap.md](0002-ui-ux-polish-and-feature-roadmap.md) | 设计方案 | 已执行 | 2 | 基于 v0.4.1 深度审计的 UI/UX 精修与全功能分阶段演进方案（Phase 1 / Phase 2 / Phase 3，已于 0.7.0 全量落地） |

## 关联代码与规范入口

| 关联区域 | 路径 | 说明 |
| --- | --- | --- |
| 设计系统手册 | [DESIGN.md](../../DESIGN.md) | 视觉个性、双层令牌规范与缺失处理约定 |
| 设计令牌事实来源 | [design-tokens.json](../../design-tokens.json) | 原始色阶与深浅双色语义令牌源数据 |
| 令牌生成与对比度门禁 | [tools/generate-and-verify-tokens.mts](../../tools/generate-and-verify-tokens.mts) | 自动生成 `src/theme/tokens.ts` 并执行 WCAG AA 对比度校验 |
| 主题上下文 | [src/theme/theme-context.tsx](../../src/theme/theme-context.tsx) | 深浅色主题切换与令牌分发 |
| 业务界面与原语 | [src/app/](../../src/app/) | 8 大 React Native 业务页面与基础 UI 原语 |
| 原生交互界面 | [android/app/src/main/java/com/zerovault/app/](../../android/app/src/main/java/com/zerovault/app/) | 离线 2FA 扫码页（`qr/QrScannerActivity.kt`）与自动填充界面（`autofill/`） |

## 废弃与替代关系

当前暂无已废弃或被替代的设计文档。
