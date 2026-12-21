# 0022 - WebDAV 目录浏览器与文件选择流程

- **状态**：已实现（待发布）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/ui/SourceScreen.kt`（WebDAV 来源配置、远程密钥文件配置）
- **前置文档**：`docs/changes/0021-ui-alignment-and-layout-fixes.md`
- **生效版本**：`0.8.0` 后续修复（未递增版本号）

## 背景

用户反馈新版 Compose 来源配置页在连接 WebDAV 时要求直接填写密码数据库文件 URL，无法像旧版一样输入 WebDAV 服务器地址与账号密码后浏览服务器目录选择 `.kdbx` 文件；远程密钥文件（WebDAV KeyFile）也存在同样问题。旧版 React Native 已有目录浏览器，重构为 Compose 时退化为直接输入文件 URL。

## 方案

- **服务器地址与文件 URL 分离**：
  - 新建 WebDAV 来源时输入“WebDAV 服务器地址”（默认 `https://`）、用户名、密码与是否允许局域网 HTTP；密码数据库文件 URL 不再手工填写，改为“浏览并选择 `.kdbx` 文件”。
  - 编辑已有 WebDAV 来源时从已存 `webdav.url` 推导服务器目录，展示已选文件名与完整 URL，可“重新选择数据库文件”。
  - 提交时仍将选中文件的完整 URL 写入既有 `webdav.url` 字段，保持同步/Keystore/旧数据兼容；服务器地址字段仅用于浏览与测试连接。
  - 修改服务器地址会清空已选文件，强制重新浏览选择；测试连接改用 `DavAccess.browse`（PROPFIND 目录列表）验证真实浏览能力，避免目录 HEAD 301/404 被重定向保护拦截；编辑模式密码留空时回退 `profiles.webSecrets(editing)` 的已封存凭据。
- **内嵌全屏 WebDAV 目录浏览器**：
  - 复用 `DavAccess.browse`（PROPFIND + Rust `parseWebdavDirectory`），在应用内显示全屏浏览器（不离开安全窗口，返回键先关闭浏览器）。
  - 顶部显示当前目录 URL、可横向滚动的面包屑（根目录 / 各级目录）与“上一级”；支持加载中、读取失败、空目录状态。
  - 目录优先排序，其后是匹配扩展名的文件（库为 `.kdbx`，密钥为 `.keyx` / `.key`），其余文件排在后面；显示目录/文件类型、大小与 KDBX/密钥/选择标记。
  - 点击目录继续进入，点击文件回填选中 URL 并返回配置页；新建时若名称为空则自动用 `.kdbx` 文件名填充库名称。
- **远程密钥文件（WebDAV KeyFile）**：
  - 支持“沿用同源密码库账号”（使用密码库服务器地址与凭据浏览并选择密钥文件，浏览前经 `DavAccess.keyEndpoint` 校验同源，拒绝向跨源主机发送密码库凭据）或“独立账号”（独立密钥服务器地址、账号、密码、HTTP 开关）。
  - 通过同一目录浏览器选择密钥文件，展示已选文件名与完整 URL；切换“沿用同源账号”会清空旧选择，避免跨源密钥 URL。
  - 提交时保持 `keyEndpoint` 同源校验与 `useSameAuthAsVault` 语义。
- **校验**：
  - WebDAV 库必须选择合法服务器地址与已选 `.kdbx` 文件；WebDAV 密钥必须选择合法服务器地址与已选密钥文件；不再允许仅填写服务器地址直接提交。
  - 原有本地 SAF 密钥、仅密钥解锁、空密码确认等校验保持不变。
- 文案全部通过 `tr(zh, en)` 本地化；浏览错误复用 `DavAccess` / Rust 的中文错误映射。

## 实施文件

- `android/app/src/main/java/com/zerovault/app/ui/SourceScreen.kt`
- `docs/changes/0022-webdav-directory-browser.md`
- `docs/README.md`、`docs/changes/README.md`（索引同步）

## 执行验证记录

- 执行环境：Windows Git Bash；Android SDK 37 / build-tools 37.0.0；完整系统镜像模拟器 `ZV_Review`（API 37 / x86_64 / 1080×2400）。
- 端到端 WebDAV 模拟服务：本机 Java `com.sun.net.httpserver`（模拟器经 `10.0.2.2:8766` 访问；Basic 认证 `user:pass`，无认证返回 401；实现 HEAD/GET/PROPFIND 207；测试连接与目录浏览均走 PROPFIND）：
  - `/dav/` 列出 `keys/` 目录、`vault.kdbx`（由 Rust 生成，密码 `Review123!`）、`readme.txt`；
  - `/dav/keys/` 列出 `test.keyx`（32 字节合成密钥）。
- 模拟器实测流程：
  1. 连接 WebDAV → 填写 `DAVVault`、服务器地址 `http://10.0.2.2:8766/dav/`、`user` / `pass`、开启允许局域网 HTTP → 测试连接走 PROPFIND 返回成功提示。
  2. 点击“浏览并选择 .kdbx 文件” → 根目录显示 `keys/`（目录）、`vault.kdbx`（1015 B，KDBX）、`readme.txt`（12 B，选择）；进入 `keys/` 显示 `test.keyx`（32 B）；返回上一级并选择 `vault.kdbx`。
  3. 配置页显示已选 `vault.kdbx` 与完整 URL `http://10.0.2.2:8766/dav/vault.kdbx`；切换密钥文件为 WebDAV（沿用同源账号）→ 浏览并选择 `test.keyx` → 配置页显示已选 `test.keyx` 与完整 URL。
  4. 切回密钥“无”，填写主密码 `Review123!`，点击“保存并解锁” → 成功打开 WebDAV 密码库，列表显示条目 `WebDAV Entry / dav-user`。
  5. 锁库后进入“编辑来源” → 服务器地址自动推导为 `http://10.0.2.2:8766/dav/`，已选文件保持 `vault.kdbx`；密码留空点击“测试连接”复用已封存凭据并经 PROPFIND 返回成功提示。
- Android 门禁：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a` → `BUILD SUCCESSFUL`；JVM **52/52**；`lintDebug` **0 errors / 28 warnings**。
- 并排对照包：用正式签名密钥重建 `com.zerovault.app.compare`（`ZeroVault 0.8`）并安装到真机 `BRT-AN00`（见最终回复的安装结果）。
- 说明：源码修改保留在工作区，未提交、未打新 tag。

## 后续验证建议

1. 在真机解锁后使用实际 WebDAV/NAS（含自签名 CA、WebDAV 重定向场景）验证浏览与选文件。
2. 若确认交互通过，再递增版本号、提交并发布新的正式签名版本。
3. 可补充 WebDAV 浏览的 Compose UI 自动化测试（模拟 PROPFIND 响应）防止目录排序/面包屑回退。
