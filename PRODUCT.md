# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

使用 Android 手机或平板管理 KeePass（`.kdbx`）密码库的注重隐私与离线掌控权的用户；日常高频场景包括解锁并查找账号密码、查看与复制 2FA 验证码、系统表单自动填充、生成高熵密码/词组、以及通过本地 SAF 或自建 WebDAV 多端同步与解决冲突。

## Product Purpose

ZeroVault 是一款开源、本地优先的 Android KeePass 密码管理器，让用户在不信任第三方云托管的前提下，安全地离线保管、快速取用并可靠同步 `.kdbx` 密码库。

## Positioning

由自主实现的 Rust `vault-core` 直接负责 KDBX 3.1 / 4.0 / 4.1 协议解析、密码学原语调度与业务域逻辑，通过 UniFFI 暴露最小 DTO 给 Jetpack Compose 界面；严格区分「无密码组件」与「显式空密码组件」，全程零明文落盘，结合 Android Keystore 硬件加密、原生 Autofill 隔离与强 ETag 冲突显式决策。

## Operating Context

- 单手竖屏手机操作为主，兼顾 `>= 768dp` 平板/折叠屏双栏浏览与 `font_scale 1.3+` 大字号。
- 日常高频在昏暗室内或室外通勤等不同光线环境下取密，需要清晰可读的浅色、深色与纯黑 OLED 主题。
- 核心三栏结构固定为「密码库 / 生成器 / 设置」（不再恢复已移除的 Watchtower）。

## Capabilities and Constraints

- 严格保持 `com.zerovault.app`、旧私有目录、Keystore v1/v2 信封与 SAF URI 原位兼容。
- 界面状态最小化：列表只持有 `EntryRow` 摘要，密码/受保护自定义字段/附件字节按需读取并限时隐藏。
- 默认开启 `FLAG_SECURE`；所有弹层、抽屉、目录浏览器与预览必须在宿主 Activity 视图树内渲染。
- `RootStage.Unlock` 属于安全边界，锁定/解锁瞬间销毁旧敏感树，禁止退出动画驻留内存。
- `AutofillAuthActivity` 使用原生 Android View 直连 Rust 会话，不启动 Compose 主界面。
- 设计令牌唯一事实来源为根目录 `design-tokens.json`，经 `android/tokens.gradle` 生成 Kotlin 令牌。
- 文档、变更记录与新增注释一律使用简体中文；界面保持中英文（`zh-CN` / `en`）双语支持。

## Brand Commitments

- 产品名称：`ZeroVault`；保留几何盾锁品牌标志与深海青蓝品牌基因。
- 面向用户的文案使用平实人话，禁止把工程术语（如 `FLAG_SECURE`、`KDF`、`StrongBox`、`SHA-256`）当作主文案。

## Product Principles

1. **取密极快、风险明确**：高频查看与复制最短路径可达，破坏性或不可逆操作必须显式二次确认。
2. **默认零信任、状态可感知**：锁定、只读、同步中、待上传、冲突、过期与 2FA 剩余时间均须清晰可辨。
3. **跨端视觉一致**：主 Compose 界面与原生自动填充/扫码页面共享同一套设计令牌与深浅主题语义。
4. **隐私不独靠颜色**：所有状态与字符歧义（`0/O`、`1/l/I`）同时依赖形状、文字、等宽分色与图标表达。

## Accessibility & Inclusion

- 全部可交互控件实际触控热区 `>= 48×48dp`，相邻控件间距 `>= 8dp`。
- 三套主题（浅色/深色/纯黑 OLED）语义文本配对全部满足 WCAG AA `>= 4.5:1`，由 `ContrastTokenTest` 自动门禁校验。
- 掩码密码朗读为「密码，已隐藏」；遵循系统 Reduce Motion 降级动效；支持 `1.3×` 及以上系统字体缩放不裁切。
