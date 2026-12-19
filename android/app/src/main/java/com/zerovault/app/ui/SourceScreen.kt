package com.zerovault.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zerovault.app.security.WebDavSecrets
import com.zerovault.app.ui.app.*
import com.zerovault.app.ui.components.*
import com.zerovault.app.ui.theme.*
import org.json.JSONObject
import uniffi.vault_ffi.*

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
  val saved = remember(editing) { editing?.let { JSONObject(it.toString()) } }
  val endpoint = editing?.optJSONObject("webdav")
  val key = editing?.optJSONObject("keyFileSource")
  var tab by remember { mutableStateOf(request.tab) }
  var name by remember { mutableStateOf(editing?.optString("name") ?: request.uri?.substringAfterLast('/')?.removeSuffix(".kdbx") ?: "") }
  var file by remember { mutableStateOf(request.uri ?: editing?.optString("localSafUri").orEmpty()) }
  var fileName by remember { mutableStateOf(editing?.optString("localFileName").orEmpty()) }
  var address by remember { mutableStateOf(endpoint?.optString("url") ?: "https://") }
  var account by remember { mutableStateOf(endpoint?.optString("username").orEmpty()) }
  var webPass by remember { mutableStateOf("") }
  var allow by remember { mutableStateOf(endpoint?.optBoolean("allowInsecureHttp") ?: false) }
  var cache by remember { mutableStateOf(true) }
  var keyMode by remember { mutableStateOf(key?.optString("kind", key.optString("type", "none")) ?: "none") }
  var keyUri by remember { mutableStateOf(key?.optString("uri").orEmpty()) }
  var keyName by remember { mutableStateOf(key?.optString("displayName").orEmpty()) }
  var keyAddress by remember { mutableStateOf(key?.optString("url") ?: "https://") }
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
  val remote = tab == "webdav"
  val create = tab == "create"
  val shared = remote && reuse
  val close = { root.source(null) }
  BackHandler { if (!progress.busy) close() }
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
        .put("username", if (shared) null else keyAccount).put("useSameAuthAsVault", shared).put("allowInsecureHttp", keyHttp)
    }
    return obj
  }
  fun canConnect(value: String): Boolean = value.startsWith("https://", true) || value.startsWith("http://", true)
  fun validate(): Boolean {
    val why = when {
      name.isBlank() -> "请填写名称"
      remote && !canConnect(address) -> "请填写合法的 WebDAV 地址"
      !remote && !create && file.isBlank() && editing == null -> "请选择 .kdbx 文件"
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
  Page(if (editing == null) tr("配置密码库", "Set up vault") else tr("编辑来源", "Edit source"), if (!progress.busy) close else null) {
    if (editing == null) Chips {
      listOf("local" to tr("本地文件", "Local file"), "webdav" to "WebDAV", "create" to tr("新建", "Create")).forEach { (id, label) ->
        ZvChip(label, tab == id) { tab = id; status = "" }
      }
    }
    ZvField(tr("名称", "Vault name"), name, { name = it })
    if (remote) {
      ZvField(tr("服务器地址", "Server URL"), address, { address = it })
      ZvField(tr("用户名", "Username"), account, { account = it })
      ZvField(if (editing == null) tr("WebDAV 密码", "WebDAV password") else tr("密码（留空保留原账号凭据）", "Password (blank keeps current credentials)"), webPass, { webPass = it }, true)
      ZvSwitch(tr("允许局域网明文 HTTP", "Allow local HTTP"), allow) { allow = it }
      ZvButton(tr("测试连接", "Test connection"), { vm.runIo({ status = it }) { g.dav.test(web(), webPass) } }, secondary = true)
      if (status.isNotEmpty()) Text(status, color = zvColors().textSecondary)
    } else if (!create) {
      if (file.isNotEmpty()) Text(fileName.ifBlank { file.substringAfterLast('/') }, color = zvColors().textSecondary)
      ZvButton(tr("选择 .kdbx 文件", "Choose .kdbx file"), { choose.launch(arrayOf("*/*")) }, secondary = true)
    } else Chips {
      listOf(FfiKdbxVersion.KDBX41 to "4.1", FfiKdbxVersion.KDBX40 to "4.0", FfiKdbxVersion.KDBX31 to "3.1").forEach { (v, label) ->
        ZvChip("KDBX $label", format == v) { format = v }
      }
    }
    Text(tr("密钥文件", "Key file"), color = zvColors().textSecondary, style = ZvType.section)
    Chips {
      listOf("none" to tr("无", "None"), "local-saf" to tr("本地", "Local"), "webdav" to "WebDAV").forEach { (id, label) ->
        ZvChip(label, keyMode == id) { keyMode = id; if (id == "none") keyOnly = false }
      }
    }
    if (keyMode == "local-saf") {
      ZvButton(keyName.ifBlank { tr("选择密钥文件", "Choose key file") }, { chooseKey.launch(arrayOf("*/*")) }, secondary = true)
      if (create) ZvButton(tr("生成并另存 .keyx", "Generate .keyx"), { saveKey.launch("${name.ifBlank { "ZeroVault" }}.keyx") }, secondary = true)
    }
    if (keyMode == "webdav") {
      ZvField(tr("密钥文件地址", "Key file URL"), keyAddress, { keyAddress = it })
      if (remote) ZvSwitch(tr("沿用同源密码库账号", "Use same-origin vault credentials"), reuse) { reuse = it }
      if (!shared) {
        ZvField(tr("独立账号", "Key file account"), keyAccount, { keyAccount = it })
        ZvField(tr("独立密码", "Key file password"), keyPass, { keyPass = it }, true)
      }
      ZvSwitch(tr("允许密钥文件通过局域网 HTTP 传输", "Allow local HTTP for key file"), keyHttp) { keyHttp = it }
    }
    if (remote || keyMode == "webdav") ZvSwitch(tr("使用设备密钥保存服务器凭据", "Seal server credentials on this device"), cache) { cache = it }
    if (editing == null) {
      if (keyMode != "none") ZvSwitch(tr("仅使用密钥文件", "Key file only"), keyOnly) { keyOnly = it }
      if (!keyOnly) {
        ZvField(tr("主密码", "Master password"), password, { password = it }, true)
        if (create) {
          ZvField(tr("确认主密码", "Confirm password"), repeat, { repeat = it }, true)
          if (password.isEmpty()) ZvSwitch(tr("允许显式空密码", "Allow empty password"), empty) { empty = it }
          ZvButton(tr("生成六词主密码", "Generate six words"), { vm.runIo({ password = it; repeat = it; status = it }) { generatePassphrase(FfiPassphraseOptions(6u, "-", true, true)) } }, secondary = true)
          if (status.isNotBlank()) PasswordGlyphs(status, false)
          Text(tr("主密码无法找回，请妥善保存。", "A lost master password cannot be recovered."), color = zvColors().warning, style = ZvType.meta)
        }
      }
    }
    Feedback(progress)
    if (create) {
      ZvButton(tr("创建并另存 .kdbx", "Create .kdbx file"), { if (validate()) save.launch("${name.ifBlank { "ZeroVault" }}.kdbx") }, enabled = !progress.busy)
      ZvButton(tr("仅在本机创建", "Create on this device only"), { submit() }, enabled = !progress.busy, secondary = true)
      Text(tr("仅在本机创建的库会随应用卸载而删除，请及时导出备份。", "Uninstalling deletes device-only vaults. Export a backup."), color = zvColors().textMuted, style = ZvType.meta)
    } else ZvButton(if (editing == null) tr("保存并解锁", "Save and unlock") else tr("保存来源", "Save source"), { submit() }, enabled = !progress.busy)
  }
}
