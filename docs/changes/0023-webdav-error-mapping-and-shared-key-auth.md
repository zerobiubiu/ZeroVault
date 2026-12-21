# 0023 - WebDAV 错误提示映射与同源密钥认证修复

- **状态**：已实现（待发布）
- **影响范围**：`android/app/src/main/java/com/zerovault/app/ui/app/ProfilesViewModel.kt`、`android/app/src/main/java/com/zerovault/app/storage/ProfileRepository.kt`
- **前置文档**：`docs/changes/0022-webdav-directory-browser.md`
- **生效版本**：`0.8.0` 后续修复（未递增版本号）

## 背景

用户连接 WebDAV 时界面只显示「文件读写失败，请检查存储空间与文件权限」，无法判断真实原因。排查发现两处问题：

1. **异常映射顺序错误**：`WebDavTransportException`、`SafBackupException` 均继承 `IOException`，`javax.net.ssl.SSLException` 也继承 `IOException`；`Exception.explain()` 把 `is java.io.IOException` 放在这些具体子类之前，导致所有 WebDAV 认证失败、重定向拦截、HTTP 错误、TLS 校验失败与网络错误都被统一吞成「文件读写失败」。
2. **同源 WebDAV 密钥文件未复用密码库密码**：`ProfileRepository.keyFile()` 用 `endpoint.url == vault.url` 判断是否复用密码库凭据；密钥文件与密码库通常不是同一个文件 URL，导致 `useSameAuthAsVault=true` 时误走独立密码分支，传入空密码，向 WebDAV 请求密钥文件时得到 401，进而被上述错误映射显示为文件读写失败。

## 方案

- `ProfilesViewModel.Exception.explain()` 将具体子类移到 `IOException` 之前：
  - `WebDavTransportException` → 直接展示其具体消息（认证失败/重定向/HTTP 状态/TLS/网络/超时/安全上限等）；
  - `SSLException`、`UnknownHostException`、`ConnectException`、`NoRouteToHostException`、`SocketTimeoutException`、`InterruptedIOException` → 对应网络/TLS 友好提示；
  - `SafBackupException` → 展示其外部文件写前备份失败消息；
  - 其余普通 `IOException` 才回退为文件读写/存储空间提示。
- `ProfileRepository.keyFile()` 的同源判定改为 `source.useSameAuthAsVault && vault != null`（`DavAccess.keyEndpoint()` 已校验同源并继承密码库用户名）；同源密钥文件复用 `supplied.vaultPassword` 或已封存的 `webSecrets(profile).vaultPassword`，独立密钥仍使用 `remoteKeyPassword`。

## 实施文件

- `android/app/src/main/java/com/zerovault/app/ui/app/ProfilesViewModel.kt`
- `android/app/src/main/java/com/zerovault/app/storage/ProfileRepository.kt`
- `docs/changes/0023-webdav-error-mapping-and-shared-key-auth.md`
- `docs/README.md`、`docs/changes/README.md`（索引同步）

## 执行验证记录

- 代码路径核对：`WebDavTransport.kt:21` 的 `WebDavTransportException : IOException`、`SafDocumentStore.kt:15` 的 `SafBackupException : IOException` 均已排在 `java.io.IOException` 分支之前；`WebDavTransportException.message` 原样展示。
- 新增 JVM 单测 `android/app/src/test/java/com/zerovault/app/ui/app/ErrorExplainTest.kt`（3 项）：
  - `WebDavTransportException("AUTH_FAILED", message).explain()` 返回原消息而非文件读写错误；
  - `SafBackupException(message).explain()` 返回原消息；
  - `SSLHandshakeException` / `UnknownHostException` / `ConnectException` / `SocketTimeoutException` 分别返回证书/域名/连接/超时提示，不再落入文件读写错误。
- 共享 WebDAV 密钥文件端到端复测（模拟器 `ZV_Review` + 本机 Java mock `10.0.2.2:8767`，Basic 认证 `user:pass`，KDBX 由 Rust 生成并使用 32 字节 `test.keyx` 作为密钥文件）：
  - 配置 `http://10.0.2.2:8767/dav/` + `user`/`pass` + 允许 HTTP；浏览选择 `vault.kdbx`；密钥选择 WebDAV 并保持“沿用同源密码库账号”，浏览 `keys/test.keyx` 并选择；填写主密码 `Review123!` 保存并解锁成功，列表显示 `Keyfile Entry / key-user`。
  - 服务端请求日志确认：`PROPFIND /dav/`、`PROPFIND /dav/keys/`、`GET /dav/keys/test.keyx auth=true status=200`、`GET /dav/vault.kdbx auth=true status=200`；无 401，证明 `useSameAuthAsVault` 分支正确复用密码库凭据。
- Android 门禁：`./gradlew :app:verifyVersion :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PzerovaultRustAbis=arm64-v8a` → `BUILD SUCCESSFUL`；JVM **55/55**（含新增 3 项 `ErrorExplainTest`）；`lintDebug` **0 errors / 28 warnings**。
- 并排对照包：用正式签名密钥重建 `com.zerovault.app.compare` 并覆盖安装到真机 `BRT-AN00`（`versionCode=12`，正式证书 SHA-256 `27550bdf…13d3561`）。
- 说明：未在真机复现用户的具体 WebDAV 服务器错误；修复后用户重试将看到真实错误原因（如认证失败 HTTP 401、重定向拦截、证书校验失败、404、超时等），便于继续定位。源码修改保留在工作区，未提交、未打新 tag。

## 后续验证建议

1. 用户在真机重新连接原 WebDAV 服务器，记录新的具体错误提示（若为 401 检查应用专用密码；若为 404/重定向检查服务器地址与最终直连路径；若为 TLS 检查证书链）。
2. 若仍为文件读写失败，则确属本地文件或 SAF 写入问题，再进一步检查存储权限与剩余空间。
3. 可将共享 WebDAV 密钥文件的模拟服务器流程固化为可重复的集成测试脚本。
