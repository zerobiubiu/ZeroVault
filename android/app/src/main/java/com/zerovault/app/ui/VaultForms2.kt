package com.zerovault.app.ui

import android.net.Uri
import androidx.fragment.app.FragmentActivity
import com.zerovault.app.security.BiometricUnlockSecret
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zerovault.app.network.WebDavSyncClient
import com.zerovault.app.ui.app.*
import com.zerovault.app.ui.components.*
import com.zerovault.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uniffi.vault_ffi.*
import java.io.ByteArrayOutputStream

internal class SettingsModel(val root: ProfilesViewModel, val vault: OpenVault) : ViewModel() {
  val settings = root.gateway.profiles.settings
  val profile = MutableStateFlow(vault.profile)
  val crypto = MutableStateFlow<FfiCryptoSettings?>(null)
  val timing = MutableStateFlow<FfiUnlockTiming?>(null)
  val info = MutableStateFlow<FfiVaultInfo?>(null)
  val backups = MutableStateFlow<List<String>>(emptyList())
  val busy = MutableStateFlow(false)
  val error = MutableStateFlow<String?>(null)
  val message = MutableStateFlow<String?>(null)

  private fun msg(zh: String, en: String): String =
    if (settings.value.optString("language") == "en") en else zh

  init {
    viewModelScope.launch { vault.profiles.all.collect { all -> profile.value = all.firstOrNull { it.getString("id") == vault.id } ?: profile.value } }
  }

  fun update(edit: (JSONObject) -> Unit) {
    try { root.gateway.profiles.updateSettings(edit) }
    catch (e: Exception) { error.value = e.explain() }
  }

  fun loadCrypto() {
    viewModelScope.launch {
      try {
        crypto.value = vault.read { it.cryptoSettings() }
        timing.value = vault.read { it.unlockTiming() }
        info.value = vault.read { it.vaultInfo() }
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun refreshBackups() {
    val dir = java.io.File(vault.gateway.files.root, "backups")
    backups.value = dir.listFiles()?.filter { it.isFile }?.map { it.name }?.sorted() ?: emptyList()
  }

  fun enableBiometric(activity: FragmentActivity, currentPassword: String) {
    viewModelScope.launch {
      busy.value = true; error.value = null
      val key = vault.gateway.profiles.keyFile(vault.profile)
      try {
        val mode = vault.profile.optString("lastPasswordMode")
        val password = when (mode) {
          "no-password" -> null
          "empty-password" -> ""
          else -> currentPassword
        }
        if (mode == "password" && password.isNullOrEmpty()) error(msg("请输入当前主密码", "Enter your current master password"))
        else {
          val ok = vault.read { it.credentialsMatch(FfiCredentials(password, key), null) }
          if (!ok) error(msg("当前主密码不正确", "Current master password is incorrect"))
          else {
            root.gateway.profiles.enableBiometric(activity, vault.profile, BiometricUnlockSecret(password, key))
            message.value = msg("已开启生物识别快捷解锁", "Biometric quick unlock enabled")
          }
        }
      } catch (e: Exception) { error.value = e.explain() } finally {
        key?.fill(0)
        busy.value = false
      }
    }
  }

  fun disableBiometric() {
    try {
      root.gateway.profiles.disableBiometric(vault.id)
      message.value = msg("已关闭生物识别快捷解锁", "Biometric quick unlock disabled")
    } catch (e: Exception) { error.value = e.explain() }
  }

  fun resetTrustedBrowsers() {
    try {
      root.gateway.profiles.updateSettings { s ->
        s.put("trustedBrowserFingerprints", JSONObject())
        s.put("pendingTrustedBrowserConfirmations", JSONObject())
        s.remove("customTrustedBrowsers")
      }
      message.value = msg("已清除受信任浏览器指纹与待确认记录", "Trusted browser fingerprints and pending confirmations cleared")
    } catch (e: Exception) { error.value = e.explain() }
  }

  fun updateCrypto(patch: FfiCryptoPatch) {
    viewModelScope.launch {
      busy.value = true; error.value = null
      try {
        vault.edit { it.updateCryptoSettings(patch) }
        message.value = msg("加密设置已更新并重新加密", "Encryption settings updated and vault re-encrypted")
        loadCrypto()
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }

  fun export(uri: Uri) {
    viewModelScope.launch {
      busy.value = true
      try {
        val bytes = vault.snapshotBytes()
        withContext(Dispatchers.IO) {
          root.gateway.app.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error(msg("无法写入备份文件", "Unable to write backup file"))
        }
        message.value = msg("加密备份已导出", "Encrypted backup exported")
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }

  fun import(uri: Uri, hint: FfiImportHint) {
    viewModelScope.launch {
      busy.value = true; error.value = null
      try {
        val text = withContext(Dispatchers.IO) {
          val input = root.gateway.app.contentResolver.openInputStream(uri) ?: error(msg("无法读取导入文件", "Unable to read import file"))
          input.use { stream ->
            val out = ByteArrayOutputStream(); val buffer = ByteArray(8192); var total = 0
            while (true) {
              val n = stream.read(buffer); if (n < 0) break
              total += n; if (total > 64 * 1024 * 1024) error(msg("导入文件超过 64 MiB", "Import file exceeds 64 MiB"))
              out.write(buffer, 0, n)
            }
            out.toByteArray().toString(Charsets.UTF_8)
          }
        }
        val report = vault.edit { it.importText(text, hint) }
        message.value = msg("已导入 ${report.imported} 条，跳过 ${report.skipped} 条", "Imported ${report.imported}, skipped ${report.skipped}")
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }

  fun changeCredentials(current: String, next: String?) {
    viewModelScope.launch {
      busy.value = true; error.value = null
      try {
        val key = root.gateway.profiles.keyFile(vault.profile)
        val ok = vault.read { it.credentialsMatch(FfiCredentials(current, key), null) }
        if (!ok) error(msg("当前主密码不正确", "Current master password is incorrect"))
        else {
          vault.edit { it.changeCredentials(FfiCredentials(next, key)) }
          key?.fill(0)
          vault.profiles.update(vault.id) { it.put("lastPasswordMode", passwordMode(next)) }
          message.value = msg("凭据已更新并重新加密", "Credentials updated and vault re-encrypted")
        }
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }
}

internal data class ConflictRemote(val bytes: ByteArray, val hash: String, val etag: String?)

internal class SyncModel(private val vault: OpenVault) : ViewModel() {
  val busy = MutableStateFlow(false)
  val error = MutableStateFlow<String?>(null)
  val message = MutableStateFlow<String?>(null)
  val conflict = MutableStateFlow<ConflictRemote?>(null)
  val diff = MutableStateFlow<FfiConflictDiff?>(null)

  private fun msg(zh: String, en: String): String =
    if (vault.profiles.settings.value.optString("language") == "en") en else zh

  private fun meta(profile: JSONObject): FfiSyncMeta {
    val m = profile.optJSONObject("syncMeta") ?: JSONObject()
    val state = when (m.optString("state")) {
      "clean" -> FfiSyncState.CLEAN
      "dirty", "offline-dirty" -> FfiSyncState.DIRTY
      "conflict" -> FfiSyncState.CONFLICT
      else -> FfiSyncState.UNKNOWN
    }
    fun opt(key: String) = m.optString(key).takeIf { it.isNotBlank() && it != "null" }
    return FfiSyncMeta(opt("baseHash"), opt("baseEtag"), opt("localHash"), opt("lastSyncedAt"), state)
  }

  private fun saveMeta(profile: JSONObject, m: FfiSyncMeta) {
    vault.profiles.update(vault.id) {
      it.put("syncMeta", JSONObject().put("baseHash", m.baseHash ?: JSONObject.NULL).put("baseEtag", m.baseEtag ?: JSONObject.NULL)
        .put("localHash", m.localHash ?: JSONObject.NULL).put("lastSyncedAt", m.lastSyncedAt ?: JSONObject.NULL)
        .put("state", m.state.name.lowercase()))
    }
  }

  private fun endpoint(profile: JSONObject): Pair<JSONObject, JSONObject> {
    val web = profile.optJSONObject("webdav") ?: error(msg("当前库不是 WebDAV 来源", "This vault is not a WebDAV source"))
    return web to JSONObject(web.toString())
  }

  private fun client(web: JSONObject) = WebDavSyncClient(vault.gateway.dav.transport, web.optInt("timeoutMs", 15000))

  fun pull() {
    if (busy.value) return
    busy.value = true; error.value = null
    viewModelScope.launch {
      try {
        val profile = vault.profile
        val (rawWeb, _) = endpoint(profile)
        val web = JSONObject(rawWeb.toString()).put("url", vault.gateway.dav.validate(rawWeb))
        val allow = web.optBoolean("allowInsecureHttp", false)
        val meta = meta(profile)
        val local = vault.gateway.files.readBytes(vault.path)
        val pass = vault.gateway.profiles.webSecrets(profile).vaultPassword
        val outcome = withContext(Dispatchers.IO) {
          client(web).pull(web.getString("url"), meta, local, null, allow, vault.gateway.dav.headers(web, pass))
        }
        when (outcome.kind) {
          FfiPullOutcomeKind.FAST_FORWARD -> {
            val bytes = outcome.remoteBytes ?: error(msg("远端没有返回数据", "Remote returned no data"))
            vault.gateway.files.writeAtomic(vault.path, bytes)
            vault.read { it.reloadPrivate(vault.gateway.files.root.path, vault.path) }
            saveMeta(profile, outcome.syncMeta)
            message.value = msg("已同步远端更新", "Remote updates synced")
          }
          FfiPullOutcomeKind.CONFLICT -> {
            val bytes = outcome.remoteBytes ?: error(msg("远端没有返回冲突副本", "Remote returned no conflict copy"))
            conflict.value = ConflictRemote(bytes, outcome.remoteHash ?: "", outcome.remoteEtag)
            vault.profiles.update(vault.id) { it.put("syncMeta", metaJson(outcome.syncMeta)) }
            message.value = msg("发现远端冲突，请处理", "Remote conflict detected; resolve it below")
          }
          FfiPullOutcomeKind.LOCAL_AHEAD -> {
            saveMeta(profile, outcome.syncMeta)
            message.value = msg("本地领先远端，可稍后上传", "Local copy is ahead; upload later")
          }
          FfiPullOutcomeKind.UP_TO_DATE -> { saveMeta(profile, outcome.syncMeta); message.value = msg("已是最新", "Already up to date") }
        }
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }

  fun push(force: Boolean = false) {
    if (busy.value) return
    busy.value = true; error.value = null
    viewModelScope.launch {
      try {
        val profile = vault.profile
        val (rawWeb, _) = endpoint(profile)
        val web = JSONObject(rawWeb.toString()).put("url", vault.gateway.dav.validate(rawWeb))
        val allow = web.optBoolean("allowInsecureHttp", false)
        val bytes = vault.gateway.files.readBytes(vault.path) ?: error(msg("没有本地副本", "No local copy"))
        val pass = vault.gateway.profiles.webSecrets(profile).vaultPassword
        val outcome = withContext(Dispatchers.IO) {
          client(web).push(web.getString("url"), bytes, meta(profile), allow, force, vault.gateway.dav.headers(web, pass))
        }
        saveMeta(profile, outcome.syncMeta)
        if (outcome.conflict) {
          val remote = outcome.remoteBytes ?: error(msg("远端冲突副本缺失", "Remote conflict copy missing"))
          conflict.value = ConflictRemote(remote, outcome.remoteHash ?: "", outcome.remoteEtag)
          message.value = msg("远端已变化，请选择冲突处理方式", "Remote changed; choose how to resolve")
        } else message.value = msg("已上传到远端", "Uploaded to remote")
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }

  fun compare(currentPassword: String) {
    val remote = conflict.value ?: return
    if (busy.value) return
    busy.value = true; error.value = null
    viewModelScope.launch {
      val key = vault.gateway.profiles.keyFile(vault.profile)
      try {
        val local = vault.read { it.listEntries(false) }
        val remoteEntries = withContext(Dispatchers.IO) {
          val password = when (vault.profile.optString("lastPasswordMode")) {
            "no-password" -> null
            "empty-password" -> ""
            else -> currentPassword
          }
          val builder = beginExternalUnlock(FfiCredentials(password, key), null)
          try {
            var offset = 0
            while (offset < remote.bytes.size) {
              val end = minOf(offset + 65_536, remote.bytes.size)
              builder.pushChunk(remote.bytes.copyOfRange(offset, end))
              offset = end
            }
            val session = builder.finish()
            try { session.listEntries(false) } finally { session.lock() }
          } catch (t: Throwable) {
            runCatching { builder.abort() }
            throw t
          }
        }
        diff.value = conflictTitleDiff(local, remoteEntries)
      } catch (e: Exception) { error.value = e.explain() } finally {
        key?.fill(0)
        busy.value = false
      }
    }
  }

  fun resolve(useRemote: Boolean, merge: Boolean, currentPassword: String = "", forceLocal: Boolean = false) {
    if (busy.value) return
    busy.value = true; error.value = null
    viewModelScope.launch {
      try {
        val profile = vault.profile
        val remote = conflict.value ?: error(msg("没有待处理的冲突", "No pending conflict"))
        val (rawWeb, _) = endpoint(profile)
        val web = JSONObject(rawWeb.toString()).put("url", vault.gateway.dav.validate(rawWeb))
        val allow = web.optBoolean("allowInsecureHttp", false)
        val local = vault.gateway.files.readBytes(vault.path) ?: error(msg("没有本地副本", "No local copy"))
        val pass = vault.gateway.profiles.webSecrets(profile).vaultPassword
        val headers = vault.gateway.dav.headers(web, pass)
        val resolution = when {
          useRemote -> FfiConflictResolution.SAVE_LOCAL_RECOVERY_THEN_USE_REMOTE
          forceLocal -> FfiConflictResolution.KEEP_LOCAL_OVERWRITE_REMOTE
          else -> FfiConflictResolution.MERGE_LOCAL_AND_REMOTE
        }
        var merged: ByteArray? = null
        if (merge) {
          val key = vault.gateway.profiles.keyFile(profile)
          vault.mergeRemote(currentPassword.ifEmpty { null }, key, remote.bytes)
          key?.fill(0)
          merged = vault.snapshotBytes()
        }
        val outcome = withContext(Dispatchers.IO) {
          client(web).resolve(resolution, web.getString("url"), local, remote.bytes, remote.hash, remote.etag, meta(profile), allow, merged, headers)
        }
        vault.gateway.files.writeAtomic(vault.path, outcome.activeBytes)
        vault.read { it.reloadPrivate(vault.gateway.files.root.path, vault.path) }
        outcome.recoveryCopy?.let { vault.gateway.files.writeAtomic("backups/conflict-${vault.id}.bak.kdbx", it) }
        saveMeta(profile, outcome.syncMeta)
        conflict.value = null
        message.value = msg("冲突已处理", "Conflict resolved")
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }

  private fun metaJson(m: FfiSyncMeta) = JSONObject().put("baseHash", m.baseHash ?: JSONObject.NULL).put("baseEtag", m.baseEtag ?: JSONObject.NULL)
    .put("localHash", m.localHash ?: JSONObject.NULL).put("lastSyncedAt", m.lastSyncedAt ?: JSONObject.NULL).put("state", m.state.name.lowercase())
}

@Composable
private fun syncStateLabel(state: String): String = when (state) {
  "clean" -> tr("已同步", "Clean")
  "dirty", "offline-dirty" -> tr("待上传", "Pending upload")
  "conflict" -> tr("冲突", "Conflict")
  else -> tr("未知", "Unknown")
}

private fun versionLabel(version: FfiKdbxVersion): String = when (version) {
  FfiKdbxVersion.KDBX31 -> "KDBX 3.1"
  FfiKdbxVersion.KDBX40 -> "KDBX 4.0"
  FfiKdbxVersion.KDBX41 -> "KDBX 4.1"
}

private fun cipherLabel(cipher: FfiCipher): String = when (cipher) {
  FfiCipher.AES256_CBC -> "AES-256-CBC"
  FfiCipher.CHA_CHA20 -> "ChaCha20"
  FfiCipher.TWOFISH_CBC -> "Twofish-CBC"
}

private fun kdfLabel(kdf: FfiKdfType): String = when (kdf) {
  FfiKdfType.AES_KDF -> "AES-KDF"
  FfiKdfType.ARGON2D -> "Argon2d"
  FfiKdfType.ARGON2_ID -> "Argon2id"
}

@Composable
private fun localizedKdfSummary(raw: String): String {
  var text = raw.replace("ARGON2ID", "Argon2id").replace("ARGON2D", "Argon2d")
  if (LocalLanguage.current == "en") {
    text = text.replace("轮", " rounds").replace("次", " rounds").replace("线程", " threads")
  }
  return text
}

@Composable
internal fun SettingsScreen(root: ProfilesViewModel, vault: OpenVault, onPush: (VaultRoute) -> Unit, onToast: (String) -> Unit) {
  val model = scoped(vault.id) { SettingsModel(root, vault) }
  val settings by model.settings.collectAsStateWithLifecycle()
  val message by model.message.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val activity = context as? FragmentActivity
  val versionName = remember(context) {
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0.9.0"
  }
  val busy by model.busy.collectAsStateWithLifecycle()
  val backups by model.backups.collectAsStateWithLifecycle()
  val profile by model.profile.collectAsStateWithLifecycle()
  var bioPassword by remember { mutableStateOf("") }
  val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> uri?.let(model::export) }
  val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.import(it, FfiImportHint.AUTO) } }
  LaunchedEffect(message) {
    message?.let {
      onToast(it)
      model.message.value = null
    }
  }
  LaunchedEffect(Unit) { model.refreshBackups() }
  Page(tr("设置", "Settings"), actions = {
    ZvIconButton(ZvIcons.Lock, tr("锁定密码库", "Lock vault"), { root.lock() })
  }, bottomInset = 108.dp) {
    val c = zvColors()
    if (error != null) ZvBanner(error!!, true)
    ZvSectionTitle(tr("外观与语言", "Appearance & language"))
    ZvCard(spacing = 16.dp) {
      Text(tr("界面语言", "Language"), color = c.textSecondary, style = ZvType.label)
      ChipsWrap {
        ZvChip("中文", settings.optString("language", "zh-CN") == "zh-CN", horizontalPadding = 12.dp) { model.update { it.put("language", "zh-CN") } }
        ZvChip("English", settings.optString("language") == "en", horizontalPadding = 12.dp) { model.update { it.put("language", "en") } }
      }
      Text(tr("外观主题", "Theme"), color = c.textSecondary, style = ZvType.label)
      ChipsWrap {
        listOf("system" to tr("跟随系统", "System"), "light" to tr("浅色", "Light"), "dark" to tr("深色", "Dark")).forEach { (id, label) ->
          ZvChip(label, settings.optString("themeMode", "system") == id, horizontalPadding = 12.dp) { model.update { it.put("themeMode", id) } }
        }
      }
    }
    ZvSectionTitle(tr("隐私与自动锁定", "Privacy & auto-lock"))
    ZvCard(spacing = 0.dp) {
      ZvSwitch(tr("禁止截屏", "Block screenshots"), settings.optBoolean("secureScreenEnabled", true)) { v -> model.update { it.put("secureScreenEnabled", v) } }
      ZvDivider()
      ZvSwitch(tr("熄屏立即锁定", "Lock on screen off"), settings.optBoolean("lockOnScreenOff", true)) { v -> model.update { it.put("lockOnScreenOff", v) } }
      ZvDivider()
      ZvSwitch(tr("只读模式", "Read-only mode"), settings.optBoolean("readOnlyMode", false)) { v -> model.update { it.put("readOnlyMode", v) } }
      ZvDivider()
      ZvSwitch(tr("允许自动填充", "Allow Autofill"), settings.optBoolean("autofillSyncEnabled", true)) { v -> model.update { it.put("autofillSyncEnabled", v) } }
      ZvDivider()
      ZvSwitch(tr("填充后复制 2FA 码", "Copy 2FA after fill"), settings.optBoolean("autofillCopyTotpEnabled", true)) { v -> model.update { it.put("autofillCopyTotpEnabled", v) } }
    }
    ZvSectionTitle(tr("切后台自动锁定", "Auto-lock after background"))
    ZvCard(spacing = 12.dp) {
      Text(tr("离开应用后自动锁定时间", "Lock after leaving the app"), color = c.textSecondary, style = ZvType.label)
      ChipsWrap {
        listOf(0L to tr("立即", "Immediately"), 60_000L to "1 min", 300_000L to "5 min", 900_000L to "15 min", -1L to tr("从不", "Never")).forEach { (ms, label) ->
          ZvChip(label, settings.optLong("autoLockTimeoutMs", 300000L) == ms, horizontalPadding = 10.dp) { model.update { it.put("autoLockTimeoutMs", ms) } }
        }
      }
    }
    ZvSectionTitle(tr("生物识别与快捷解锁", "Biometrics & quick unlock"))
    ZvCard(spacing = 12.dp) {
      ZvSwitch(tr("生物识别快捷解锁", "Biometric quick unlock"), profile.optBoolean("biometricEnabled", false), enabled = false) {}
      if (!profile.optBoolean("biometricEnabled", false)) {
        ZvField(tr("当前主密码（开启生物识别需验证）", "Current master password (required to enable)"), bioPassword, { bioPassword = it }, true)
        ZvButton(tr("开启生物识别快捷解锁", "Enable biometric unlock"), {
          if (activity == null) model.error.value = "当前界面不支持生物识别"
          else model.enableBiometric(activity, bioPassword)
        }, enabled = !busy && activity != null, icon = ZvIcons.Fingerprint)
      } else {
        ZvButton(tr("关闭并清除生物识别密钥", "Disable and clear biometric key"), { model.disableBiometric() }, secondary = true, danger = true, icon = ZvIcons.Security)
      }
    }
    ZvSectionTitle(tr("受信任浏览器", "Trusted browsers"))
    val pendingBrowsers = settings.optJSONObject("pendingTrustedBrowserConfirmations")?.length() ?: 0
    val trustedBrowsers = settings.optJSONObject("trustedBrowserFingerprints")?.length() ?: 0
    ZvCard(spacing = 12.dp) {
      ZvRow(
        tr("已确认指纹包名：$trustedBrowsers · 待重新确认：$pendingBrowsers", "Confirmed packages: $trustedBrowsers · Pending: $pendingBrowsers"),
        null, showChevron = false, icon = ZvIcons.Security,
      )
      ZvButton(tr("清除受信任浏览器指纹与待确认项", "Clear trusted browser fingerprints"), { model.resetTrustedBrowsers() }, secondary = true, icon = ZvIcons.Security)
    }
    ZvSectionTitle(tr("本地备份", "Local backups"))
    ZvCard(spacing = 12.dp) {
      Text(
        if (backups.isEmpty()) tr("暂无本地备份文件。", "No local backups yet.") else backups.joinToString("\n"),
        color = c.textSecondary, style = ZvType.meta,
      )
      ZvButton(tr("刷新备份列表", "Refresh backups"), { model.refreshBackups() }, secondary = true, icon = ZvIcons.Refresh)
    }
    ZvSectionTitle(tr("当前密码库", "Current vault"))
    ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = 16.dp)) {
      ZvRow(tr("编辑来源", "Edit source"), profile.getString("name"), icon = ZvIcons.Edit) {
        root.source(Source(if (profile.has("webdav")) "webdav" else "local", editId = profile.getString("id")))
      }
      ZvDivider()
      ZvRow(tr("修改主密码与密钥文件", "Change password & key file"), null, icon = ZvIcons.Key) { onPush(VaultRoute.ChangePassword) }
      ZvDivider()
      ZvRow(tr("加密设置", "Encryption settings"), null, icon = ZvIcons.Security) { onPush(VaultRoute.Crypto) }
      ZvDivider()
      ZvRow(tr("解锁诊断", "Unlock diagnostics"), null, icon = ZvIcons.Timer) { onPush(VaultRoute.Diagnostics) }
      ZvDivider()
      ZvRow(tr("分组管理", "Groups"), null, icon = ZvIcons.Folder) { onPush(VaultRoute.Groups) }
      ZvDivider()
      ZvRow(tr("同步与冲突", "Sync & conflicts"), syncStateLabel(profile.optJSONObject("syncMeta")?.optString("state") ?: "unknown"), icon = ZvIcons.Sync) { onPush(VaultRoute.Conflict) }
      ZvDivider()
      ZvRow(tr("导出加密备份", "Export encrypted backup"), null, icon = ZvIcons.Download) { export.launch("${profile.optString("name")}.kdbx") }
      ZvDivider()
      ZvRow(tr("导入 JSON / CSV / XML", "Import JSON / CSV / XML"), tr("导入前预览并写入当前库", "Preview and import into this vault"), icon = ZvIcons.Upload) { import.launch(arrayOf("*/*")) }
      ZvDivider()
      ZvRow(tr("添加或切换密码库", "Add or switch vault"), null, icon = ZvIcons.Vault) { root.lock() }
    }
    ZvSectionTitle(tr("关于", "About"))
    ZvCard(spacing = 8.dp) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BrandMark(42)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text("ZeroVault", color = c.text, style = ZvType.bodyStrong)
          Text(tr("版本 $versionName", "Version $versionName"), color = c.textMuted, style = ZvType.caption)
        }
      }
      Text(
        tr("文档库始终在本机加密，云端只保存 KDBX 密文。", "Vaults stay encrypted locally; the cloud only stores KDBX ciphertext."),
        color = c.textMuted, style = ZvType.meta,
      )
      Text(tr("写前备份按每个外部文件保留一份。", "One pre-write backup is kept per external file."), color = c.textMuted, style = ZvType.meta)
    }
  }
}


@Composable
internal fun GroupScreen(root: ProfilesViewModel, vault: OpenVault, onBack: () -> Unit) {
  val model = scoped(vault.id) { GroupModel(vault) }
  val groups by model.groups.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  var name by remember { mutableStateOf("") }
  Page(tr("分组管理", "Groups"), onBack) {
    if (error != null) ZvBanner(error!!, true)
    if (groups.isEmpty()) ZvEmpty(tr("还没有分组", "No groups yet"), tr("创建分组来整理密码条目。", "Create a group to organize entries."), icon = ZvIcons.Folder)
    else ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = 16.dp)) {
      groups.forEachIndexed { index, group ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          Box(Modifier.weight(1f)) {
            ZvRow(group.name, group.path.takeIf { it != group.name }, showChevron = false, icon = ZvIcons.Folder)
          }
          ZvIconButton(ZvIcons.Delete, tr("删除分组", "Delete group"), { model.delete(group.id) })
        }
        if (index < groups.lastIndex) ZvDivider()
      }
    }
    ZvSectionTitle(tr("新建分组", "New group"))
    ZvCard {
      ZvField(tr("新分组名称", "New group name"), name, { name = it })
      ZvButton(tr("新建分组", "Create group"), { model.add(name); name = "" }, enabled = name.isNotBlank() && !vault.readOnly, icon = ZvIcons.Add)
    }
  }
}

internal class GroupModel(private val vault: OpenVault) : ViewModel() {
  val groups = MutableStateFlow<List<FfiGroup>>(emptyList())
  val error = MutableStateFlow<String?>(null)
  init { load() }
  fun load() { viewModelScope.launch { try { groups.value = vault.read { it.listGroups() } } catch (e: Exception) { error.value = e.explain() } } }
  fun add(name: String) { viewModelScope.launch { try { vault.edit { it.upsertGroup(FfiGroupInput(null, null, name.trim(), null, null)) }; load() } catch (e: Exception) { error.value = e.explain() } } }
  fun delete(id: String) { viewModelScope.launch { try { vault.edit { it.deleteGroup(id, false) }; load() } catch (e: Exception) { error.value = e.explain() } } }
}

@Composable
internal fun ConflictScreen(root: ProfilesViewModel, vault: OpenVault, onBack: () -> Unit) {
  val model = scoped(vault.id) { SyncModel(vault) }
  val conflict by model.conflict.collectAsStateWithLifecycle()
  val busy by model.busy.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  val message by model.message.collectAsStateWithLifecycle()
  val profiles by vault.profiles.all.collectAsStateWithLifecycle()
  val profile = profiles.firstOrNull { it.getString("id") == vault.id }
  var password by remember { mutableStateOf("") }
  Page(tr("同步与冲突", "Sync & conflicts"), onBack) {
    val c = zvColors()
    if (error != null) ZvBanner(error!!, true)
    message?.let { ZvBanner(it) }
    val syncState = profile?.optJSONObject("syncMeta")?.optString("state") ?: "unknown"
    ZvBadge(tr("同步状态：${syncStateLabel(syncState)}", "Sync state: ${syncStateLabel(syncState)}"), icon = ZvIcons.Sync)
    ZvCard {
      ZvButton(tr("从远端拉取", "Pull from server"), { model.pull() }, enabled = !busy, icon = ZvIcons.Download)
      ZvButton(tr("上传本地副本", "Upload local copy"), { model.push() }, enabled = !busy, secondary = true, icon = ZvIcons.Upload)
    }
    if (conflict != null) {
      ZvSectionTitle(tr("冲突处理", "Resolve conflict"))
      ZvCard {
        Text(tr("发现远端副本与本地不同。", "The remote copy differs from the local copy."), style = ZvType.bodyStrong, color = c.text)
        Text(tr("智能合并会把较旧内容放进历史快照。", "Smart merge preserves older content in history."), color = c.textMuted, style = ZvType.meta)
        ZvField(tr("解锁当前库的主密码（合并需要）", "Current master password (for merge)"), password, { password = it }, true)
        ZvButton(tr("对比本地与远端条目差异", "Compare local and remote entries"), { model.compare(password) }, enabled = !busy, secondary = true, icon = ZvIcons.Sync)
        model.diff.collectAsStateWithLifecycle().value?.let { d ->
          Column(
            Modifier.fillMaxWidth().clip(ZvShape.control).background(c.surfaceNested).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Text(tr("三向差异摘要", "Three-way diff summary"), style = ZvType.label, color = c.text)
            listOf(
              tr("本地新增", "Local added") to d.localAdded,
              tr("本地修改", "Local modified") to d.localModified,
              tr("本地删除", "Local deleted") to d.localDeleted,
              tr("远端新增", "Remote added") to d.remoteAdded,
              tr("远端修改", "Remote modified") to d.remoteModified,
              tr("远端删除", "Remote deleted") to d.remoteDeleted,
              tr("双方并发修改", "Concurrently modified") to d.concurrentModified,
            ).filter { it.second.isNotEmpty() }.forEach { (label, items) ->
              Text("$label (${items.size})", color = c.textSecondary, style = ZvType.meta)
              Text(items.joinToString("、"), color = c.text, style = ZvType.caption)
            }
          }
        }
        ZvButton(tr("智能合并双方变更（推荐）", "Merge both sides (recommended)"), { model.resolve(useRemote = false, merge = true, currentPassword = password) }, enabled = !busy, icon = ZvIcons.Sync)
        ZvButton(tr("先备份本地再采用远端", "Save local copy, then use remote"), { model.resolve(useRemote = true, merge = false) }, enabled = !busy, secondary = true)
        ZvButton(tr("保留本地强制覆盖远端", "Keep local and overwrite remote"), { model.resolve(useRemote = false, merge = false, forceLocal = true) }, enabled = !busy, danger = true, secondary = true)
      }
    }
  }
}

@Composable
internal fun ChangePasswordScreen(root: ProfilesViewModel, vault: OpenVault, onBack: () -> Unit) {
  val model = scoped(vault.id) { SettingsModel(root, vault) }
  val error by model.error.collectAsStateWithLifecycle()
  val message by model.message.collectAsStateWithLifecycle()
  var current by remember { mutableStateOf("") }
  var next by remember { mutableStateOf("") }
  var repeat by remember { mutableStateOf("") }
  var generated by remember { mutableStateOf<String?>(null) }
  val mismatchMessage = tr("两次输入的新主密码不一致", "The new passwords do not match")
  LaunchedEffect(next) { if (generated != null && generated != next) generated = null }
  Page(tr("修改主密码", "Change master password"), onBack) {
    val c = zvColors()
    if (error != null) ZvBanner(error!!, true)
    message?.let { ZvBanner(it) }
    ZvCard {
      ZvField(tr("当前主密码", "Current master password"), current, { current = it }, secret = true)
      ZvField(tr("新主密码（留空则保持）", "New master password (blank keeps)"), next, { next = it }, secret = true)
      ZvField(tr("确认新主密码", "Confirm new password"), repeat, { repeat = it }, secret = true)
      ZvButton(tr("生成新主密码", "Generate new password"), {
        val value = uniffi.vault_ffi.generatePassphrase(FfiPassphraseOptions(6u, "-", true, true))
        next = value
        repeat = value
        generated = value
      }, secondary = true, icon = ZvIcons.AutoAwesome)
    }
    generated?.let { value ->
      ZvCard {
        Text(tr("已生成新主密码，请先保存再应用。", "New password generated. Save it before applying."),
          color = c.textSecondary, style = ZvType.meta)
        PasswordGlyphs(value, false)
        ZvButton(tr("复制新主密码", "Copy new password"), { vault.copy(value, "新主密码") }, secondary = true, icon = ZvIcons.Copy)
      }
    }
    ZvButton(tr("重新加密并保存", "Re-encrypt and save"), {
      if (next != repeat) model.error.value = mismatchMessage
      else model.changeCredentials(current, next.ifEmpty { current })
    }, enabled = current.isNotEmpty(), icon = ZvIcons.Security)
    Text(tr("密钥文件与主密码都丢失时无法恢复密码库。", "A lost password and key file cannot be recovered."), color = c.warning, style = ZvType.meta)
  }
}

@Composable
internal fun CryptoScreen(root: ProfilesViewModel, vault: OpenVault, onBack: () -> Unit) {
  val model = scoped(vault.id) { SettingsModel(root, vault) }
  val crypto by model.crypto.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  val busy by model.busy.collectAsStateWithLifecycle()
  LaunchedEffect(Unit) { model.loadCrypto() }
  Page(tr("加密设置", "Encryption settings"), onBack) {
    if (error != null) ZvBanner(error!!, true)
    crypto?.let { c ->
      val rows = listOf(
        tr("KDBX 版本", "KDBX version") to versionLabel(c.version),
        tr("外层加密", "Cipher") to cipherLabel(c.cipher),
        tr("密钥派生", "KDF") to kdfLabel(c.kdf),
        tr("KDF 参数", "KDF parameters") to listOfNotNull(
          c.kdfIterations?.let { tr("${it} 次", "$it rounds") },
          c.kdfMemoryKib?.let { "$it KiB" },
          c.kdfParallelism?.let { tr("${it} 线程", "$it threads") },
          c.aesRounds?.let { tr("${it} 轮 AES", "$it AES rounds") },
        ).joinToString(" / "),
      )
      ZvCard(spacing = 0.dp) {
        rows.forEachIndexed { index, (label, value) ->
          ZvRow(label, null, value, showChevron = false)
          if (index < rows.lastIndex) ZvDivider()
        }
      }
      if (c.version != FfiKdbxVersion.KDBX41) ZvButton(tr("升级到 KDBX 4.1（ChaCha20 + Argon2id）", "Upgrade to KDBX 4.1"), {
        model.updateCrypto(FfiCryptoPatch(FfiKdbxVersion.KDBX41, FfiCipher.CHA_CHA20, FfiKdfType.ARGON2_ID, 3uL, 65536uL, 2u, null))
      }, enabled = !busy)
      ZvButton(tr("切换为 AES-256-CBC + Argon2id 平衡档", "Use AES-256-CBC + Argon2id balanced"), {
        model.updateCrypto(FfiCryptoPatch(FfiKdbxVersion.KDBX41, FfiCipher.AES256_CBC, FfiKdfType.ARGON2_ID, 3uL, 65536uL, 2u, null))
      }, secondary = true, enabled = !busy)
      ZvButton(tr("切换为 ChaCha20 + Argon2id 平衡档", "Use ChaCha20 + Argon2id balanced"), {
        model.updateCrypto(FfiCryptoPatch(FfiKdbxVersion.KDBX41, FfiCipher.CHA_CHA20, FfiKdfType.ARGON2_ID, 3uL, 65536uL, 2u, null))
      }, secondary = true, enabled = !busy)
      Text(tr("调整加密会重新加密整库，耗时取决于 KDF 参数。", "Changing settings re-encrypts the whole vault."), color = zvColors().textMuted, style = ZvType.meta)
    } ?: Text(tr("读取中…", "Loading…"), color = zvColors().textMuted)
  }
}

@Composable
internal fun DiagnosticsScreen(root: ProfilesViewModel, vault: OpenVault, onBack: () -> Unit) {
  val model = scoped(vault.id) { SettingsModel(root, vault) }
  val timing by model.timing.collectAsStateWithLifecycle()
  val info by model.info.collectAsStateWithLifecycle()
  LaunchedEffect(Unit) { model.loadCrypto() }
  Page(tr("解锁诊断", "Unlock diagnostics"), onBack) {
    val t = timing
    if (t == null) Text(tr("没有可显示的诊断数据", "No diagnostics available"), color = zvColors().textMuted)
    else {
      val rows = buildList {
        add(tr("KDF 耗时", "KDF") to "${t.kdfMs} ms")
        add(tr("解密耗时", "Decrypt") to "${t.payloadMs} ms")
        add(tr("XML 解析", "XML") to "${t.xmlMs} ms")
        add(tr("总耗时", "Total") to "${t.totalMs} ms")
        add(tr("文件大小", "File size") to "${t.fileBytes} bytes")
        add(tr("KDF 参数", "KDF parameters") to localizedKdfSummary(t.kdfSummary))
        add(tr("KDF 缓存命中", "KDF cache hit") to if (t.kdfCacheHit) tr("是", "Yes") else tr("否", "No"))
        info?.let { i -> add(tr("格式", "Format") to "${versionLabel(i.version)} / ${cipherLabel(i.cipher)} / ${kdfLabel(i.kdf)}") }
      }
      ZvCard(spacing = 0.dp) {
        rows.forEachIndexed { index, (label, value) ->
          ZvRow(label, null, value, showChevron = false)
          if (index < rows.lastIndex) ZvDivider()
        }
      }
    }
  }
}

@Composable
internal fun VaultRouteScreen(
  root: ProfilesViewModel, vault: OpenVault, listModel: VaultListModel, route: VaultRoute,
  onBack: () -> Unit, onPush: (VaultRoute) -> Unit, onToast: (String) -> Unit, onEntrySaved: (String) -> Unit,
) {
  when (route) {
    is VaultRoute.Detail -> DetailScreen(vault, route.id, false, onBack, { onPush(VaultRoute.Editor(route.id)) }, { onPush(VaultRoute.Large(route.id)) }, { listModel.refresh() })
    is VaultRoute.Editor -> EditorScreen(vault, route.id, route.prefill, onBack, onEntrySaved)
    VaultRoute.Groups -> GroupScreen(root, vault, onBack)
    VaultRoute.Conflict -> ConflictScreen(root, vault, onBack)
    is VaultRoute.Large -> LargeScreen(vault, route.id, onBack)
    VaultRoute.ChangePassword -> ChangePasswordScreen(root, vault, onBack)
    VaultRoute.Crypto -> CryptoScreen(root, vault, onBack)
    VaultRoute.Diagnostics -> DiagnosticsScreen(root, vault, onBack)
  }
}
