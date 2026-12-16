# ZeroVault UI/UX 深度精修与全功能演进执行方案（`v0.5.0` → `v0.7.0`）

- **状态**：已执行
- **影响范围**：`design-tokens.json`、`DESIGN.md`、`tools/generate-and-verify-tokens.mts`、`src/theme/`、`src/kdbx/`、`src/storage/`、`src/security/`、`src/native/`、`src/app/`、`src/i18n/`、`android/`、`tests/`
- **前置文档**：[0001-modern-ui-ux-optimization-plan.md](0001-modern-ui-ux-optimization-plan.md)、[0001-system-architecture.md](../architecture/0001-system-architecture.md)、[0001-tech-stack-and-security-boundary.md](../decisions/0001-tech-stack-and-security-boundary.md)、[DESIGN.md](../../DESIGN.md)
- **替代文档**：无
- **生效版本**：`0.5.0`（Phase 1）、`0.6.0`（Phase 2）、`0.7.0`（Phase 3）

---

## 1. 背景与目标

截至 `v0.4.1`，ZeroVault 已完成设计系统 2.0 搭建与核心安全底座建设，但基于全仓源码级审计发现：

1. **UI/UX 与人机交互（当前 Refactoring UI 6/10 → 目标 10/10）**：路由压栈直接卸载底层列表导致返回丢失搜索/筛选与滚动位置；默认 `iconId === 0` 被映射为钥匙图标导致 6 色确定性首字母头像几乎失效；暗色模式 `surfaceSunken` 最亮且三层灰阶塌缩；列表筛选条窄屏溢出且本地库误报「尚未同步」；`BottomSheet` 缺下拉手势且 5 处高危确认仍用原生 `Alert.alert`；详情页双标题/密码区挤压/备注不可复制；`TotpCard` 高频无效重绘与双边框嵌套；`SliderRow` 易断触；原生扫码与 Autofill 项缺 `dp` 换算与规范适配。
2. **功能全面性与核心闭环**：Android 11+ Autofill 缺失 `<queries>` 包可见性声明、不支持多 URL 与搜索直接回填、导出遗漏旧格式 TOTP / `{REF:...}` 与 Steam 5 位码；KDBX 智能合并缺 `<DeletedObjects>` 墓碑且冲突页缺真三向 Diff；本地 SAF 缺写前外部变更检测；多处底层已有能力（SAF 备份恢复、库名编辑、子分组、更换密钥文件、手动合并、Twofish）未暴露至 UI；缺少外部数据导入、收藏/克隆/批量/全文备注搜索、熄屏即锁、`.kdbx` 系统关联、附件内存安全预览与国际化。

---

## 2. 不可突破的红线

- 自主实现 KDBX 3.1/4.0/4.1，绝不引入 `kdbxweb` 或 GMS；
- 严格零明文落盘与 UI 状态最小化；
- 所有敏感弹窗/确认框/附件预览均在宿主视图树内渲染，100% 受 `FLAG_SECURE` 保护；
- 坚持三栏导航（密码库 / 生成器 / 设置），不恢复 `v0.1.3` 裁剪的 Watchtower；
- 严守按职责分目录与无循环依赖，不新建通用 `utils/`/`common/` 杂烩目录。

---

## 3. 分阶段里程碑规划

### Phase 1（`v0.5.0`）：UI/UX 深度精修与交互质变

- **1A 设计系统 2.1**：修复暗色表面阶梯（`surfaceSunken < background < surface < surfaceRaised < surfaceNested`）与三层文字灰阶（`50/300/400`），新增 `dangerPressed`/`dangerRipple`/`surfaceNested`/`switchThumb` 令牌并过对比度门禁；激活 `EntryAvatar` 默认 `iconId:0` 确定性 6 色首字母头像；补齐 `minus` 图标。
- **1B 导航与交互原语**：`App.tsx` 主 Tab 叠层保活 + 路由轻量过渡动画；`BottomSheet` 真实 `PanResponder` 下滑关闭 + 状态栏协调；统一安全 `ConfirmSheet` 替换全部 5 处 `Alert.alert`；统一键盘避让与 `FormField.error` 行内报错/滚回；修复 `SliderRow` 防抢手势与轨道精度；`Snackbar` 动效与 FAB 避让；清零全仓阶梯外魔法数。
- **1C 核心高频页面精修**：`VaultListScreen` 横向筛选条/活跃清除胶囊/本地库副标题修复/左对齐长按菜单/`FlatList` 性能优化；`EntryDetailScreen` 滚动吸顶标题/密码独占整行/备注一键复制/加密字段 20s 自动隐藏/消除无条件明文读取；`UnlockScreen` 去重双 Logo；`EntryEditorScreen` 模板切换修复/树形分组抽屉/自定义字段 `FormField`；`TotpCard` 周期边界计算+共享时钟+去嵌套双边框；抽离 `PasswordGeneratorPanel` 统一生成器；`SettingsScreen` 第 3 组改 `SettingRow` 去工程术语；`ConflictResolveScreen` 加载态与完整列表展开；`DiagnosticsScreen` 耗时比例条；统一顶栏返回/关闭范式。
- **1D A11y、大字号与原生打磨**：固定图形容器禁缩放保护；补齐全部 48dp 热区与 TalkBack 语义；`QrScannerActivity` `dp` 换算、Edge-to-Edge、点按对焦、双指缩放、波纹与权限跳转；`autofill_suggestion_item.xml` 4/8dp 规范、空副标题隐藏与高对比盾标；`MainActivity` 统一导航栏透明与状态栏控制。

### Phase 2（`v0.6.0`）：Autofill 闭环、多端同步安全与底层能力释放

- **2A Autofill 全链路闭环**：`AndroidManifest.xml` `<queries>` + 国产浏览器签名与用户自定义受信任浏览器；多 URL（`KP2A_URL*`）与“网址+App 包名”共存；搜索选定条目直接回填原 App（可选自动绑定）；导出全量 TOTP 键、Steam 5 位码、`{REF:...}` 展开与独立 OTP 框识别；锁态 `SaveInfo`、待保存防丢与更新已有条目。
- **2B 多端同步与墓碑加固**：KDBX `<DeletedObjects>` 写入与 `mergeWith` 消费防复活；真三向冲突 Diff；本地 SAF 写前外部哈希检测与冲突引导；Release 信任用户 CA 证书 + 自定义 WebDAV 请求头/超时 + 网络恢复补推。
- **2C 底层能力释放与修复**：Profile 可编辑；SAF 自动备份查看/恢复/导出；`updateMetadata` 库名与描述编辑；子分组创建/层级/备注与删除 Undo；`ChangePasswordScreen` 支持密钥文件绑定/更换/解绑与高危操作二次验证；`CryptoSettingsScreen` 恢复 Twofish 与 KDBX 3.1→4.1 升级；手动合并外部 `.kdbx`；修复 `exportVaultBackup` 走 `fork()` 与 `resolveConflict` 刷新哈希；回收站撤销恢复回原分组与长按恢复/永删。

### Phase 3（`v0.7.0`）：迁移导入、高频检索管理与生态进阶

- **3A 迁移导入与系统关联**：自主纯 TS 解析器支持 Bitwarden JSON / Chrome & 通用 CSV / KeePass 2.x XML 导入预览；注册 `.kdbx` `ACTION_VIEW` 系统关联。
- **3B 高频条目管理与检索**：收藏/置顶、条目克隆、批量多选（移动/打标/删除）、搜索覆盖备注与非加密自定义字段 + 独立标签筛选与关键词高亮、KeePass 标准图标选择器与 `<CustomIcons>` 渲染、原生已安装 App 选择器快捷生成 `androidapp://`。
- **3C 安全策略与生态进阶**：独立「熄屏/锁屏即锁」（`ACTION_SCREEN_OFF`）、只读模式、硬件加密 PIN 速解；宿主内纯内存图片/文本附件安全预览；历史自定义字段/TOTP 查看与清理；2FA 导出二维码与 HOTP；生成器自定义符号集与会话临时历史；轻量 `src/i18n/` 中英双语支持。

---

## 4. 验证门禁要求

每阶段完成后均需通过：
1. `bun run verify:all`（版本号一致性 + 设计令牌对比度门禁 + TypeScript 严格检查 + Vitest 全量单测）；
2. Android 端 `./gradlew testDebugUnitTest` 原生单测门禁；
3. 同步更新 `package.json`、`android/app/build.gradle`、`src/app/version.ts`、`CHANGELOG.md`、`docs/changes/` 与 `docs/README.md`。
