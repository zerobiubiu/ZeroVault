# 0010 - 0.3.1 WebDAV 密码库秒开、解锁页预拉取与后台静默同步

- **状态**：已执行
- **影响范围**：`src/storage/webdav.ts`、`src/storage/sync-engine.ts`、`src/app/state/VaultCoordinator.tsx`、`src/app/screens/VaultListScreen.tsx`、`tests/storage/sync-engine.test.ts`
- **前置文档**：[0009-fix-biometric-keystore-illegal-block-size.md](0009-fix-biometric-keystore-illegal-block-size.md)
- **替代文档**：无
- **生效版本**：`0.3.1`（`versionCode 8`）

## 背景

此前 WebDAV 密码库在解锁时存在三个导致明显卡顿的阻塞点：

1. `loadVaultBytesForProfile` 每次解锁都在前台阻塞等待 `pullWebDavVault` 完成 HTTPS 请求（默认超时 25~50 秒），即便本地已有离线加密 `.kdbx` 缓存；
2. `resolveKeyFileForProfile` 每次都优先发起不带 ETag 的远程 `.key` 全量 `GET` 下载，失败才回退本地 Android Keystore 缓存；
3. 部分 WebDAV 服务端（如坚果云部分节点）忽略 `If-None-Match`，导致无变化时也反复下载整份 `.kdbx`。

同时，如果简单关闭解锁前同步，又会导致跨端修改后的短时间数据不够新。

## 方案

采用「**解锁页提前预拉取 + 本地缓存秒开 + 解锁后后台无感热刷新 + 轻量 `HEAD` ETag 预检**」五段式同步架构，兼顾解锁速度与数据实时性：

1. **轻量 `HEAD` ETag 预检**：在 [webdav.ts](../../src/storage/webdav.ts) 新增 `WebDavClient.probeEtag()`，[sync-engine.ts](../../src/storage/sync-engine.ts) 的 `pullWebDavVault` 在持有基准 `baseEtag` 且已有本地副本时先走 0 字节 `HEAD` 探测；ETag 一致直接返回 `up-to-date` / `local-ahead` 跳过整库下载；遇 405/501 或无 ETag 自动回退 `GET + If-None-Match`；支持按调用场景传入 `timeoutMs`。
2. **解锁页自动预拉取（Prefetch）**：打开解锁页且已缓存 WebDAV 凭据时，趁用户输入主密码或验证指纹的 1~3 秒空档，提前在后台静默检查并拉取最新加密 `.kdbx` 副本（并发去重 + 10 秒冷却）。
3. **本地缓存秒开 + 远程密钥缓存优先**：
   - `loadVaultBytesForProfile` 只要本地已有离线加密 `.kdbx` 缓存，立即返回解密进主界面（0 网络等待）；仅在无缓存时同步拉取初始副本；
   - `resolveKeyFileForProfile` 改为优先毫秒级读取本地 Android Keystore 加密缓存的 `.key`；仅当本地无缓存，或用缓存密钥解密失败时自动回源拉取一次最新远程 `.key` 重试。
4. **解锁后后台同步与并发安全热刷新**：
   - 进主界面后自动接续或发起 `syncWebDavInBackground`（10 秒超时），列表顶栏原有同步徽标展示轻量「同步中…」状态；
   - 远端有更新（`fast-forward`）且期间未发生新的本地修改时，后台自动用当前会话凭据解密并原子热刷新内存密码库；若期间用户已修改本地，交由保存流程与冲突机制处理，绝不覆盖本地编辑；
   - 本地有未上传离线修改（`local-ahead`）时自动推送；双端冲突时弹出冲突解决页。
5. **回前台自动静默刷新**：App 切回前台且未触发超时锁库时，若距上次同步已超过 30 秒，静默检查一次远端更新。

## 实施清单

| 文件 | 变更内容 |
| --- | --- |
| `src/storage/webdav.ts` | 新增 `WebDavClient.probeEtag()` 轻量 `HEAD` 探测方法 |
| `src/storage/sync-engine.ts` | `pullWebDavVault` 支持 `timeoutMs` 与前置 `HEAD` ETag 零下载命中 |
| `src/app/state/VaultCoordinator.tsx` | 实现 `syncWebDavInBackground`、解锁页自动预拉取、缓存秒开、远程 `.key` 缓存优先与失败回源重试、并发版本保护及回前台 30 秒静默刷新 |
| `src/app/screens/VaultListScreen.tsx` | 接入 `backgroundSyncing`，后台同步时顶栏徽标显示「同步中…」 |
| `tests/storage/sync-engine.test.ts` | 新增 `HEAD` 命中 ETag 跳过整库 `GET` 与 ETag 变化后再拉取的单元测试 |
| `CHANGELOG.md` | 在 `0.3.1` 下补录 WebDAV 秒开与后台同步优化说明 |
| `docs/changes/0010-webdav-instant-unlock-and-background-sync.md`、`docs/changes/README.md`、`docs/README.md` | 本次变更记录与索引更新 |

## 执行验证记录

- **执行环境**：Windows 11、Bun、Vitest、Android SDK (`platforms;android-37.0` / `ndk;27.1.12297006` / `cmake;3.22.1`)、Android Studio JBR (OpenJDK 25.0.4)
- **验证命令 1**：`bun run verify:all`
  - **实际输出**：
    - `verify:version` 通过（`0.3.1`）
    - `verify:contrast` 通过（42 组配对最低 `6.11:1`）
    - `tsc --noEmit` 通过（0 错误）
    - Vitest 通过（7 个测试文件、32 个用例全部通过，含新增 `HEAD` 预检单测）
- **验证命令 2**：`$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"; $env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"; Set-Location android; .\gradlew.bat :app:testDebugUnitTest :app:assembleRelease -PzerovaultAllowDebugReleaseSign=true --console=plain`
  - **实际输出**：`BUILD SUCCESSFUL in 30s`（Android 原生单测与 Release APK `android/app/build/outputs/apk/release/app-release.apk` 全部构建通过）
- **验证结论**：静态检查、单元测试、原生单元测试与 Release APK 构建全部通过。
- **已知限制**：本机未连坚果云真实账号与 Android 真机，真机解锁体感速度与后台热刷新效果需安装新版 APK 实测确认。

## 后续验证建议

1. 覆盖安装 `android/app/build/outputs/apk/release/app-release.apk`，验证生物识别/主密码解锁是否瞬间进入密码列表且顶栏短暂显示「同步中…」后变为「已同步」。
2. 在电脑端修改一条密码并同步到坚果云后，手机端打开 ZeroVault 解锁，观察解锁后 1~3 秒内是否自动弹出「已同步远端最新变更」并刷新列表内容。
