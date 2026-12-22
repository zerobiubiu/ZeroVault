package com.zerovault.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zerovault.app.security.WebDavSecrets
import com.zerovault.app.ui.app.*
import com.zerovault.app.ui.components.*
import com.zerovault.app.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uniffi.vault_ffi.*
import java.util.Locale

private enum class DavBrowserTarget { Vault, KeyFile }

private data class DavBrowserAuth(val username: String, val password: String, val allowHttp: Boolean)

private fun directoryUrl(raw: String): String {
  val trimmed = raw.trim()
  if (trimmed.isEmpty()) return trimmed
  return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
}

private fun stripFileNameToDir(raw: String): String {
  val trimmed = raw.trim()
  if (trimmed.isEmpty() || Regex("^https?://?$", RegexOption.IGNORE_CASE).matches(trimmed)) return trimmed
  if (trimmed.endsWith("/")) return trimmed
  val last = trimmed.substringAfterLast('/')
  return if (last.contains('.')) trimmed.substringBeforeLast('/', "") + "/" else "$trimmed/"
}

private fun parentDirectoryUrl(url: String): String? {
  val match = Regex("^(https?://[^/]+)(/.*)?$", RegexOption.IGNORE_CASE).matchEntire(url.trim()) ?: return null
  val origin = match.groupValues[1]
  val path = match.groupValues[2].ifEmpty { "/" }
  val trimmed = path.trimEnd('/')
  if (trimmed.isEmpty()) return null
  val index = trimmed.lastIndexOf('/')
  val parentPath = if (index <= 0) "/" else trimmed.substring(0, index + 1)
  if (parentPath == path) return null
  return origin + parentPath
}

private fun breadcrumb(url: String): Pair<String, List<String>> {
  val match = Regex("^(https?://[^/]+)(/.*)?$", RegexOption.IGNORE_CASE).matchEntire(url.trim())
  val origin = match?.groupValues?.get(1) ?: url.trim()
  val path = match?.groupValues?.get(2).orEmpty().ifEmpty { "/" }
  return origin to path.split('/').filter { it.isNotBlank() }
}

private fun matchesDavTarget(name: String, target: DavBrowserTarget): Boolean =
  if (target == DavBrowserTarget.Vault) name.endsWith(".kdbx", ignoreCase = true)
  else name.endsWith(".keyx", ignoreCase = true) || name.endsWith(".key", ignoreCase = true)

private fun formatFileSize(bytes: Long): String = when {
  bytes < 1024 -> "$bytes B"
  bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
  else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
}

internal class SourceModel(val gateway: VaultGateway) : OperationModel() {
  fun imported(uri: Uri, writable: Boolean, done: (String) -> Unit) = runIo(done) {
    val resolver = gateway.app.contentResolver
    val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    try { resolver.takePersistableUriPermission(uri, if (writable) read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION else read) }
    catch (_: SecurityException) { resolver.takePersistableUriPermission(uri, read) }
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
      if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty()
  }

  fun generateKey(uri: Uri, done: (String) -> Unit) = runIo(done) {
    val resolver = gateway.app.contentResolver
    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val key = generateKeyfileV2Bytes()
    try {
      gateway.saf.writeExternalStream(uri.toString()) { it.write(key) }
    } finally { key.fill(0) }
    uri.toString()
  }
}

@Composable
internal fun SourceScreen(root: ProfilesViewModel, request: Source) {
  val g = root.gateway
  val vm = scoped(request) { SourceModel(g) }
  val progress by vm.status.collectAsStateWithLifecycle()
  val editing = remember(request) { g.profiles.all.value.find { it.getString("id") == request.editId } }
  val endpoint = editing?.optJSONObject("webdav")
  val key = editing?.optJSONObject("keyFileSource")
  var tab by remember { mutableStateOf(request.tab) }
  var name by remember { mutableStateOf(editing?.optString("name") ?: request.uri?.substringAfterLast('/')?.removeSuffix(".kdbx") ?: "") }
  var file by remember { mutableStateOf(request.uri ?: editing?.optString("localSafUri").orEmpty()) }
  var fileName by remember { mutableStateOf(editing?.optString("localFileName").orEmpty()) }
  var address by remember { mutableStateOf(endpoint?.optString("url").orEmpty()) }
  var serverUrl by remember {
    mutableStateOf(endpoint?.optString("url")?.let(::stripFileNameToDir)?.ifBlank { "https://" } ?: "https://")
  }
  var account by remember { mutableStateOf(endpoint?.optString("username").orEmpty()) }
  var webPass by remember { mutableStateOf("") }
  var allow by remember { mutableStateOf(endpoint?.optBoolean("allowInsecureHttp") ?: false) }
  var cache by remember { mutableStateOf(true) }
  var keyMode by remember { mutableStateOf(key?.optString("kind", key.optString("type", "none")) ?: "none") }
  var keyUri by remember { mutableStateOf(key?.optString("uri").orEmpty()) }
  var keyName by remember { mutableStateOf(key?.optString("displayName").orEmpty()) }
  var keyAddress by remember { mutableStateOf(key?.optString("url").orEmpty()) }
  var keyServerUrl by remember {
    mutableStateOf(key?.optString("url")?.let(::stripFileNameToDir)?.ifBlank { "https://" } ?: "https://")
  }
  var keyAccount by remember { mutableStateOf(key?.optString("username").orEmpty()) }
  var keyPass by remember { mutableStateOf("") }
  var keyHttp by remember { mutableStateOf(key?.optBoolean("allowInsecureHttp") ?: false) }
  var reuse by remember { mutableStateOf(key?.optBoolean("useSameAuthAsVault") ?: true) }
  var password by remember { mutableStateOf("") }
  var repeat by remember { mutableStateOf("") }
  var keyOnly by remember { mutableStateOf(editing?.optString("lastPasswordMode") == "no-password") }
  var empty by remember { mutableStateOf(false) }
  var format by remember { mutableStateOf(FfiKdbxVersion.KDBX41) }
  var status by remember { mutableStateOf("") }

  var browserTarget by remember { mutableStateOf<DavBrowserTarget?>(null) }
  var browserUrl by remember { mutableStateOf("") }
  var browserItems by remember { mutableStateOf<List<FfiWebDavItem>>(emptyList()) }
  var browserLoading by remember { mutableStateOf(false) }
  var browserError by remember { mutableStateOf<String?>(null) }
  var browseJob by remember { mutableStateOf<Job?>(null) }
  val scope = rememberCoroutineScope()
  DisposableEffect(Unit) { onDispose { browseJob?.cancel() } }

  val remote = tab == "webdav"
  val create = tab == "create"
  val shared = remote && reuse
  val close = { root.source(null) }
  val invalidServerMessage = tr("请先填写合法的 WebDAV 服务器地址", "Enter a valid WebDAV server URL first")
  val vaultFileRequiredMessage = tr("请浏览并选择 WebDAV 中的密码数据库文件", "Browse and select a vault file on the WebDAV server")
  val keyServerRequiredMessage = tr("请填写合法的密钥文件服务器地址", "Enter a valid key file server URL")
  val keyFileRequiredMessage = tr("请浏览并选择 WebDAV 中的密钥文件", "Browse and select a key file on the WebDAV server")
  val testSuccessMessage = tr("连接成功，可浏览服务器目录", "Connected; directory listing works")

  fun canConnect(value: String): Boolean =
    Regex("^https?://[^/\\s]+", RegexOption.IGNORE_CASE).containsMatchIn(value.trim())

  fun cachedSecrets(): WebDavSecrets? = editing?.let { runCatching { g.profiles.webSecrets(it) }.getOrNull() }

  fun browserAuth(target: DavBrowserTarget): DavBrowserAuth {
    val cached = cachedSecrets()
    return if (target == DavBrowserTarget.Vault || shared) {
      DavBrowserAuth(account, webPass.ifEmpty { cached?.vaultPassword.orEmpty() }, allow)
    } else {
      DavBrowserAuth(keyAccount, keyPass.ifEmpty { cached?.remoteKeyPassword.orEmpty() }, keyHttp)
    }
  }

  fun loadDirectory(target: DavBrowserTarget, rawUrl: String) {
    val dir = directoryUrl(rawUrl)
    browseJob?.cancel()
    browserUrl = dir
    browserItems = emptyList()
    browserError = null
    if (!canConnect(dir)) {
      browserLoading = false
      browserError = invalidServerMessage
      return
    }
    browserLoading = true
    browseJob = scope.launch {
      try {
        val auth = browserAuth(target)
        val endpointObj = if (target == DavBrowserTarget.KeyFile && shared) {
          val source = JSONObject().put("url", dir).put("useSameAuthAsVault", true).put("allowInsecureHttp", allow)
          val vaultEndpoint = JSONObject().put("url", address.ifBlank { directoryUrl(serverUrl) })
            .put("username", account).put("allowInsecureHttp", allow)
          g.dav.keyEndpoint(source, vaultEndpoint).put("timeoutMs", 25_000)
        } else {
          JSONObject().put("url", dir).put("username", auth.username)
            .put("allowInsecureHttp", auth.allowHttp).put("timeoutMs", 25_000)
        }
        val items = withContext(Dispatchers.IO) { g.dav.browse(endpointObj, auth.password) }
        if (browserTarget == target && browserUrl == dir) {
          browserItems = items
          browserError = null
          browserLoading = false
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (browserTarget == target && browserUrl == dir) {
          browserItems = emptyList()
          browserError = e.explain()
          browserLoading = false
        }
      }
    }
  }

  fun openBrowser(target: DavBrowserTarget, startUrl: String) {
    browserTarget = target
    browserItems = emptyList()
    browserError = null
    browserLoading = false
    loadDirectory(target, directoryUrl(stripFileNameToDir(startUrl)))
  }

  fun closeBrowser() {
    browseJob?.cancel()
    browseJob = null
    browserTarget = null
    browserItems = emptyList()
    browserError = null
    browserLoading = false
  }

  BackHandler {
    if (browserTarget != null) closeBrowser()
    else if (!progress.busy) close()
  }
  val choose = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let {
    vm.imported(it, true) { label -> file = uri.toString(); fileName = label; if (name.isBlank()) name = label.removeSuffix(".kdbx") }
  } }
  val chooseKey = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let {
    vm.imported(it, false) { label -> keyUri = uri.toString(); keyName = label }
  } }
  val saveKey = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri -> uri?.let {
    vm.generateKey(it) { value -> keyUri = value; keyName = uri.lastPathSegment.orEmpty() }
  } }
  fun web() = JSONObject(endpoint?.toString() ?: "{}").put("url", address.trim()).put("username", account).put("allowInsecureHttp", allow)
  fun keySource(): JSONObject {
    val obj = JSONObject().put("kind", keyMode)
    when (keyMode) {
      "local-saf" -> obj.put("uri", keyUri).put("displayName", keyName)
      "webdav" -> obj.put("url", keyAddress.trim()).put("displayName", keyAddress.substringAfterLast('/'))
        .put("username", if (shared) null else keyAccount).put("useSameAuthAsVault", shared)
        .put("allowInsecureHttp", if (shared) allow else keyHttp)
    }
    return obj
  }
  fun validate(): Boolean {
    val why = when {
      name.isBlank() -> "请填写名称"
      remote && !canConnect(serverUrl) -> invalidServerMessage
      remote && !canConnect(address) -> vaultFileRequiredMessage
      !remote && !create && file.isBlank() && editing == null -> "请选择 .kdbx 文件"
      keyMode == "webdav" && !shared && !canConnect(keyServerUrl) -> keyServerRequiredMessage
      keyMode == "webdav" && !canConnect(keyAddress) -> keyFileRequiredMessage
      keyMode == "local-saf" && keyUri.isBlank() -> "请选择密钥文件"
      !create && keyMode == "local-saf" && keyUri == file -> "密钥文件与密码库不能是同一文件"
      keyOnly && keyMode == "none" -> "仅密钥解锁必须选择密钥文件"
      create && !keyOnly && !empty && password.isEmpty() -> "请填写主密码，或明确允许空密码"
      create && !keyOnly && password != repeat -> "两次输入的主密码不一致"
      else -> return true
    }
    vm.fail(why); return false
  }
  fun submit(destination: Uri? = null) {
    if (!validate() || progress.busy) return
    val ticket = g.sessions.epoch()
    val chosen = destination?.toString() ?: if (create || remote) null else file.ifBlank { null }
    val web = if (remote) web() else null
    val master = if (keyOnly) null else password
    val nextKey = keySource()
    val title = name.trim().ifBlank { "ZeroVault" }
    val supplied = WebDavSecrets(webPass.takeIf { remote && (editing == null || it.isNotEmpty()) }, keyPass.takeIf { keyMode == "webdav" && !shared && it.isNotEmpty() })
    vm.runIo({ close() }) {
      if (destination != null) g.app.contentResolver.takePersistableUriPermission(destination, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
      if (web != null) web.put("url", g.dav.validate(web))
      if (keyMode == "webdav") g.dav.keyEndpoint(nextKey, web)
      val p = if (editing == null) g.profiles.create(title, web, chosen, nextKey, master) else JSONObject(editing.toString()).apply {
        put("name", title); put("webdav", web); put("localSafUri", chosen); put("keyFileSource", nextKey)
        if (web?.optString("url") != endpoint?.optString("url") || chosen.orEmpty() != editing.optString("localSafUri")) {
          put("syncMeta", JSONObject().put("state", "unknown"))
        }
      }
      if (chosen != null) p.put("localFileName", fileName.ifBlank { "$title.kdbx" })
      if (editing != null) {
        val old = g.profiles.webSecrets(p)
        g.profiles.cacheWebSecrets(p, if (cache) WebDavSecrets(supplied.vaultPassword ?: old.vaultPassword, supplied.remoteKeyPassword ?: old.remoteKeyPassword) else WebDavSecrets())
        if (nextKey.toString() != key?.toString()) {
          g.profiles.disableBiometric(p.getString("id"))
          p.put("biometricEnabled", false).put("hasCachedRemoteKeyFile", false)
          g.files.delete("sealed/${p.getString("id")}.rkey.json")
        }
        g.profiles.upsert(p)
      } else {
        g.open(p, master, ticket, if (create) format else null, supplied = supplied, cache = cache && (remote || keyMode == "webdav"))
      }
    }
  }
  val save = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { it?.let { uri -> submit(uri) } }

  if (browserTarget != null) {
    val target = browserTarget!!
    val parent = remember(browserUrl) { parentDirectoryUrl(browserUrl) }
    val crumbs = remember(browserUrl) { breadcrumb(browserUrl) }
    val sorted = remember(browserItems, target) {
      browserItems.sortedWith(
        compareBy<FfiWebDavItem> { if (it.isDirectory) 0 else 1 }
          .thenBy { if (!it.isDirectory && matchesDavTarget(it.name, target)) 0 else 1 }
          .thenBy { it.name.lowercase() },
      )
    }
    val c = zvColors()
    val strokePx = with(LocalDensity.current) { ZvBorderWidth.hairline.toPx() }
    PageFixed(
      title = if (target == DavBrowserTarget.Vault) tr("选择数据库文件", "Select vault file") else tr("选择密钥文件", "Select key file"),
      back = { closeBrowser() },
    ) {
      Column(Modifier.fillMaxWidth().padding(horizontal = ZvSpace.s4, vertical = ZvSpace.s2), verticalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
        Text(browserUrl, color = c.textMuted, style = ZvType.mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Chips {
          ZvChip(tr("上一级", "Up"), false, enabled = parent != null && !browserLoading, horizontalPadding = ZvSpace.s3) {
            parent?.let { loadDirectory(target, it) }
          }
          ZvChip(tr("根目录", "Root"), crumbs.second.isEmpty(), horizontalPadding = ZvSpace.s3) {
            if (!browserLoading) loadDirectory(target, "${crumbs.first}/")
          }
          crumbs.second.forEachIndexed { index, segment ->
            val crumbUrl = "${crumbs.first}/" + crumbs.second.take(index + 1).joinToString("/") + "/"
            ZvChip(Uri.decode(segment), index == crumbs.second.lastIndex, horizontalPadding = ZvSpace.s3) {
              if (!browserLoading) loadDirectory(target, crumbUrl)
            }
          }
        }
        if (browserLoading) ZvBanner(tr("正在读取目录…", "Loading directory…"), tone = ZvTone.Info)
        browserError?.let { ZvBanner(it, tone = ZvTone.Danger) }
      }
      if (!browserLoading && browserError == null && sorted.isEmpty()) {
        ZvEmpty(
          tr("此目录下没有可浏览的文件", "No files in this directory"),
          tr("返回上一级或检查目录地址。", "Go up a folder or check the directory URL."),
          icon = ZvIcons.FolderOpen,
        )
      } else {
        LazyColumn(
          Modifier.weight(1f).fillMaxWidth(),
          contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s2),
        ) {
          itemsIndexed(sorted, key = { _, it -> it.url }) { index, item ->
            val first = index == 0
            val last = index == sorted.lastIndex
            val displayName = item.name.ifBlank { Uri.decode(item.url.substringAfterLast('/')).ifBlank { item.url } }
            val matches = !item.isDirectory && matchesDavTarget(displayName, target)
            val subtitle = if (item.isDirectory) tr("目录", "Folder")
              else item.size?.let { formatFileSize(it.toLong()) } ?: tr("文件", "File")
            val rowShape = when {
              first && last -> ZvShape.card
              first -> androidx.compose.foundation.shape.RoundedCornerShape(topStart = ZvRadius.lg, topEnd = ZvRadius.lg)
              last -> androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = ZvRadius.lg, bottomEnd = ZvRadius.lg)
              else -> androidx.compose.ui.graphics.RectangleShape
            }
            val borderCol = c.borderSubtle
            Column(
              Modifier.fillMaxWidth().clip(rowShape).background(c.surface).drawBehind {
                drawLine(borderCol, Offset(strokePx / 2f, 0f), Offset(strokePx / 2f, size.height), strokePx)
                drawLine(borderCol, Offset(size.width - strokePx / 2f, 0f), Offset(size.width - strokePx / 2f, size.height), strokePx)
                if (first) drawLine(borderCol, Offset(0f, strokePx / 2f), Offset(size.width, strokePx / 2f), strokePx)
                if (last) drawLine(borderCol, Offset(0f, size.height - strokePx / 2f), Offset(size.width, size.height - strokePx / 2f), strokePx)
              },
            ) {
              Box(Modifier.padding(horizontal = ZvSpace.s4)) {
                ZvRow(
                  displayName,
                  subtitle,
                  showChevron = item.isDirectory,
                  icon = if (item.isDirectory) ZvIcons.Folder else ZvIcons.File,
                  trailingBadge = if (matches) ({
                    ZvBadge(if (target == DavBrowserTarget.Vault) "KDBX" else tr("密钥", "Key"), tone = ZvTone.Accent)
                  }) else null,
                ) {
                  if (!browserLoading) {
                    if (item.isDirectory) loadDirectory(target, item.url)
                    else {
                      if (target == DavBrowserTarget.Vault) {
                        address = item.url
                        if (name.isBlank()) name = displayName.removeSuffix(".kdbx").removeSuffix(".KDBX")
                      } else keyAddress = item.url
                      status = ""
                      closeBrowser()
                    }
                  }
                }
              }
              if (!last) ZvDivider(startIndent = 64.dp)
            }
          }
        }
      }
    }
    return
  }

  Page(if (editing == null) tr("配置密码库", "Set up vault") else tr("编辑来源", "Edit source"), if (!progress.busy) close else null) {
    val c = zvColors()
    if (editing == null) {
      ZvSegmented(
        listOf("local" to tr("本地文件", "Local file"), "webdav" to "WebDAV", "create" to tr("新建", "Create")),
        tab,
      ) { tab = it; status = "" }
    }
    ZvSectionTitle(tr("基础信息", "Basics"))
    ZvCard {
      ZvField(tr("名称", "Vault name"), name, { name = it })
      if (remote) {
        ZvField(tr("WebDAV 服务器地址", "WebDAV server URL"), serverUrl, { v ->
          serverUrl = v
          val base = directoryUrl(stripFileNameToDir(v))
          if (address.isNotBlank() && base != stripFileNameToDir(address)) address = ""
          if (shared && keyAddress.isNotBlank() && base != stripFileNameToDir(keyAddress)) keyAddress = ""
        }, hint = "https://dav.example.com/dav/", leadingIcon = ZvIcons.Cloud)
        ZvField(tr("用户名", "Username"), account, { account = it }, leadingIcon = ZvIcons.Person)
        ZvField(
          if (editing == null) tr("WebDAV 密码", "WebDAV password") else tr("密码（留空保留原凭据）", "Password (blank keeps)"),
          webPass, { webPass = it }, secret = true, leadingIcon = ZvIcons.Key,
        )
        ZvSwitch(tr("允许局域网明文 HTTP", "Allow local HTTP"), allow) { allow = it }
        ZvButton(tr("测试连接", "Test connection"), {
          val testUrl = directoryUrl(stripFileNameToDir(serverUrl))
          if (!canConnect(testUrl)) vm.fail(invalidServerMessage)
          else {
            val pass = webPass.ifEmpty { cachedSecrets()?.vaultPassword.orEmpty() }
            vm.runIo({ status = it }) {
              g.dav.browse(JSONObject().put("url", testUrl).put("username", account)
                .put("allowInsecureHttp", allow).put("timeoutMs", 25_000), pass)
              testSuccessMessage
            }
          }
        }, secondary = true, icon = ZvIcons.Sync)
        if (status.isNotEmpty()) ZvBanner(status, tone = ZvTone.Success)
        ZvDivider()
        ZvKvRow(
          label = tr("已选数据库文件", "Vault file"),
          value = if (address.isNotBlank()) address else tr("尚未选择", "Not selected"),
          stacked = true,
          mono = address.isNotBlank(),
          valueColor = if (address.isNotBlank()) c.text else c.textMuted,
        )
        ZvButton(
          if (address.isBlank()) tr("浏览并选择 .kdbx 文件", "Browse for .kdbx") else tr("更换数据库文件", "Change vault file"),
          { openBrowser(DavBrowserTarget.Vault, address.ifBlank { serverUrl }) },
          tonal = true, icon = ZvIcons.FolderOpen,
        )
      } else if (!create) {
        if (file.isNotEmpty()) {
          ZvKvRow(tr("数据库文件", "Vault file"), fileName.ifBlank { file.substringAfterLast('/') }, stacked = true)
        }
        ZvButton(tr("选择 .kdbx 文件", "Choose .kdbx file"), { choose.launch(arrayOf("*/*")) }, tonal = true, icon = ZvIcons.FolderOpen)
      } else {
        Text(tr("KDBX 格式版本", "KDBX version"), color = c.textSecondary, style = ZvType.label)
        ZvSegmented(
          listOf(FfiKdbxVersion.KDBX41.name to "4.1", FfiKdbxVersion.KDBX40.name to "4.0", FfiKdbxVersion.KDBX31.name to "3.1"),
          format.name,
        ) { id -> format = FfiKdbxVersion.valueOf(id) }
      }
    }
    ZvSectionTitle(tr("密钥文件", "Key file"))
    ZvCard {
      ZvSegmented(
        listOf("none" to tr("无", "None"), "local-saf" to tr("本地", "Local"), "webdav" to "WebDAV"),
        keyMode,
      ) { id -> keyMode = id; if (id == "none") keyOnly = false }
      if (keyMode == "local-saf") {
        if (keyName.isNotBlank()) ZvKvRow(tr("已选密钥文件", "Selected key file"), keyName, stacked = true)
        ZvButton(keyName.ifBlank { tr("选择密钥文件", "Choose key file") }, { chooseKey.launch(arrayOf("*/*")) }, secondary = true, icon = ZvIcons.Key)
        if (create) ZvButton(tr("生成并另存 .keyx", "Generate .keyx"), { saveKey.launch("${name.ifBlank { "ZeroVault" }}.keyx") }, tonal = true, icon = ZvIcons.Key)
      }
      if (keyMode == "webdav") {
        if (remote) ZvSwitch(tr("沿用密码库服务器账号", "Use vault credentials"), reuse) {
          reuse = it; keyAddress = ""; status = ""
        }
        if (!shared) {
          ZvField(tr("密钥文件服务器地址", "Key server URL"), keyServerUrl, { v ->
            keyServerUrl = v
            if (keyAddress.isNotBlank() && directoryUrl(stripFileNameToDir(v)) != stripFileNameToDir(keyAddress)) keyAddress = ""
          }, hint = "https://dav.example.com/dav/", leadingIcon = ZvIcons.Cloud)
          ZvField(tr("独立账号", "Key file account"), keyAccount, { keyAccount = it }, leadingIcon = ZvIcons.Person)
          ZvField(tr("独立密码", "Key file password"), keyPass, { keyPass = it }, secret = true, leadingIcon = ZvIcons.Key)
          ZvSwitch(tr("允许密钥文件通过 HTTP", "Allow HTTP for key file"), keyHttp) { keyHttp = it }
        }
        ZvKvRow(
          label = tr("已选密钥文件", "Selected key file"),
          value = if (keyAddress.isNotBlank()) keyAddress else tr("尚未选择", "Not selected"),
          stacked = true,
          mono = keyAddress.isNotBlank(),
          valueColor = if (keyAddress.isNotBlank()) c.text else c.textMuted,
        )
        ZvButton(
          if (keyAddress.isBlank()) tr("浏览并选择密钥文件", "Browse for key file") else tr("更换密钥文件", "Change key file"),
          { openBrowser(DavBrowserTarget.KeyFile, keyAddress.ifBlank { if (shared) serverUrl else keyServerUrl }) },
          tonal = true, icon = ZvIcons.Cloud,
        )
      }
      if (remote || keyMode == "webdav") ZvSwitch(tr("使用设备密钥保存服务器凭据", "Seal server credentials on device"), cache) { cache = it }
    }
    if (editing == null) {
      ZvSectionTitle(tr("主密码与解锁", "Master password & unlock"))
      ZvCard {
        if (keyMode != "none") ZvSwitch(tr("仅使用密钥文件", "Key file only"), keyOnly) { keyOnly = it }
        if (!keyOnly) {
          ZvField(tr("主密码", "Master password"), password, { password = it }, secret = true, leadingIcon = ZvIcons.Key)
          if (create) {
            ZvField(tr("确认主密码", "Confirm password"), repeat, { repeat = it }, secret = true, leadingIcon = ZvIcons.Key)
            if (password.isEmpty()) ZvSwitch(tr("允许显式空密码", "Allow empty password"), empty) { empty = it }
            ZvButton(tr("生成六词主密码", "Generate six words"), {
              vm.runIo({ password = it; repeat = it; status = it }) { generatePassphrase(FfiPassphraseOptions(6u, "-", true, true)) }
            }, secondary = true, icon = ZvIcons.AutoAwesome)
            if (status.isNotBlank()) {
              Box(Modifier.fillMaxWidth().clip(ZvShape.control).background(c.surfaceNested).padding(ZvSpace.s3)) {
                PasswordGlyphs(status, masked = false, style = ZvType.mono)
              }
            }
            ZvBanner(tr("主密码无法找回，请妥善保存。", "A lost master password cannot be recovered."), tone = ZvTone.Warning)
          }
        }
      }
    }
    Feedback(progress)
    if (create) {
      ZvButton(tr("创建并另存 .kdbx", "Create .kdbx file"), { if (validate()) save.launch("${name.ifBlank { "ZeroVault" }}.kdbx") }, enabled = !progress.busy, icon = ZvIcons.Add)
      ZvButton(tr("仅在本机创建", "Create on this device only"), { submit() }, enabled = !progress.busy, secondary = true)
      Text(tr("仅在本机创建的库会随卸载删除，请及时导出备份。", "Uninstalling deletes device-only vaults. Export a backup."), color = c.textMuted, style = ZvType.caption)
    } else {
      ZvButton(
        if (editing == null) tr("保存并解锁", "Save and unlock") else tr("保存来源", "Save source"),
        { submit() }, enabled = !progress.busy, icon = ZvIcons.Check,
      )
    }
  }
}
