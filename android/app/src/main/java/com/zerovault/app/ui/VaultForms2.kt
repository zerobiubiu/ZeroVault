package com.zerovault.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zerovault.app.network.WebDavSyncClient
import com.zerovault.app.security.BiometricUnlockSecret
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class BackupEntryInfo(val name: String, val sizeBytes: Long, val modifiedAt: Long)

internal class SettingsModel(val root: ProfilesViewModel, val vault: OpenVault) : ViewModel() {
  val settings = root.gateway.profiles.settings
  val profile = MutableStateFlow(vault.profile)
  val crypto = MutableStateFlow<FfiCryptoSettings?>(null)
  val timing = MutableStateFlow<FfiUnlockTiming?>(null)
  val info = MutableStateFlow<FfiVaultInfo?>(null)
  val backups = MutableStateFlow<List<BackupEntryInfo>>(emptyList())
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
    val dir = File(vault.gateway.files.root, "backups")
    backups.value = dir.listFiles()?.filter { it.isFile }
      ?.map { BackupEntryInfo(it.name, it.length(), it.lastModified()) }
      ?.sortedByDescending { it.modifiedAt }
      ?: emptyList()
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

  private fun saveMeta(m: FfiSyncMeta) {
    vault.profiles.update(vault.id) {
      it.put("syncMeta", metaJson(m))
    }
  }

  private fun endpoint(profile: JSONObject): JSONObject =
    profile.optJSONObject("webdav") ?: error(msg("当前库不是 WebDAV 来源", "This vault is not a WebDAV source"))

  private fun client(web: JSONObject) = WebDavSyncClient(vault.gateway.dav.transport, web.optInt("timeoutMs", 15000))

  fun pull() {
    if (busy.value) return
    busy.value = true; error.value = null
    viewModelScope.launch {
      try {
        val profile = vault.profile
        val rawWeb = endpoint(profile)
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
            saveMeta(outcome.syncMeta)
            message.value = msg("已同步远端更新", "Remote updates synced")
          }
          FfiPullOutcomeKind.CONFLICT -> {
            val bytes = outcome.remoteBytes ?: error(msg("远端没有返回冲突副本", "Remote returned no conflict copy"))
            conflict.value = ConflictRemote(bytes, outcome.remoteHash ?: "", outcome.remoteEtag)
            saveMeta(outcome.syncMeta)
            message.value = msg("发现远端冲突，请处理", "Remote conflict detected; resolve it below")
          }
          FfiPullOutcomeKind.LOCAL_AHEAD -> {
            saveMeta(outcome.syncMeta)
            message.value = msg("本地领先远端，可稍后上传", "Local copy is ahead; upload later")
          }
          FfiPullOutcomeKind.UP_TO_DATE -> { saveMeta(outcome.syncMeta); message.value = msg("已是最新", "Already up to date") }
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
        val rawWeb = endpoint(profile)
        val web = JSONObject(rawWeb.toString()).put("url", vault.gateway.dav.validate(rawWeb))
        val allow = web.optBoolean("allowInsecureHttp", false)
        val bytes = vault.gateway.files.readBytes(vault.path) ?: error(msg("没有本地副本", "No local copy"))
        val pass = vault.gateway.profiles.webSecrets(profile).vaultPassword
        val outcome = withContext(Dispatchers.IO) {
          client(web).push(web.getString("url"), bytes, meta(profile), allow, force, vault.gateway.dav.headers(web, pass))
        }
        saveMeta(outcome.syncMeta)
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
        val rawWeb = endpoint(profile)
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
        saveMeta(outcome.syncMeta)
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
  "dirty", "offline-dirty" -> tr("待上传", "Pending")
  "conflict" -> tr("冲突", "Conflict")
  else -> tr("未知", "Unknown")
}

private fun syncStateTone(state: String): ZvTone = when (state) {
  "clean" -> ZvTone.Success
  "dirty", "offline-dirty" -> ZvTone.Warning
  "conflict" -> ZvTone.Danger
  else -> ZvTone.Neutral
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

private fun formatBytes(bytes: Long): String = when {
  bytes < 1024 -> "$bytes B"
  bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
  else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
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
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0.9.1"
  }
  val busy by model.busy.collectAsStateWithLifecycle()
  val backups by model.backups.collectAsStateWithLifecycle()
  val profile by model.profile.collectAsStateWithLifecycle()
  var bioPassword by remember { mutableStateOf("") }
  var confirmResetBrowsers by remember { mutableStateOf(false) }
  val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> uri?.let(model::export) }
  val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { model.import(it, FfiImportHint.AUTO) } }
  LaunchedEffect(message) {
    message?.let {
      onToast(it)
      model.message.value = null
    }
  }
  LaunchedEffect(Unit) { model.refreshBackups() }

  // 5 组内聚设置结构（替换原先 9 张碎卡）
  Page(tr("设置", "Settings"), actions = {
    ZvIconButton(ZvIcons.Lock, tr("锁定密码库", "Lock vault"), { root.lock() })
  }) {
    val c = zvColors()
    if (error != null) ZvBanner(error!!, tone = ZvTone.Danger)

    // 1. 外观与语言
    ZvSectionTitle(tr("外观与语言", "Appearance & language"))
    ZvCard(spacing = ZvSpace.s3) {
      Text(tr("界面语言", "Language"), color = c.textSecondary, style = ZvType.label)
      ZvSegmented(
        listOf("zh-CN" to "中文", "en" to "English"),
        settings.optString("language", "zh-CN"),
      ) { id -> model.update { it.put("language", id) } }
      Text(tr("外观主题", "Theme"), color = c.textSecondary, style = ZvType.label)
      ZvSegmented(
        listOf(
          "system" to tr("跟随", "System"),
          "light" to tr("浅色", "Light"),
          "dark" to tr("深色", "Dark"),
          "oled" to tr("纯黑", "OLED"),
        ),
        settings.optString("themeMode", "system"),
      ) { id -> model.update { it.put("themeMode", id) } }
    }

    // 2. 安全与自动锁定（合并隐私开关、超时、生物识别）
    val bioEnabled = profile.optBoolean("biometricEnabled", false)
    ZvSectionTitle(tr("安全与锁定", "Security & auto-lock"))
    ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
      ZvSwitch(tr("禁止截屏", "Block screenshots"), settings.optBoolean("secureScreenEnabled", true)) { v -> model.update { it.put("secureScreenEnabled", v) } }
      ZvDivider()
      ZvSwitch(tr("熄屏立即锁定", "Lock on screen off"), settings.optBoolean("lockOnScreenOff", true)) { v -> model.update { it.put("lockOnScreenOff", v) } }
      ZvDivider()
      ZvSwitch(tr("只读模式", "Read-only mode"), settings.optBoolean("readOnlyMode", false)) { v -> model.update { it.put("readOnlyMode", v) } }
      ZvDivider()
      Column(Modifier.fillMaxWidth().padding(vertical = ZvSpace.s3), verticalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
        Text(tr("切后台自动锁定", "Lock after background"), color = c.text, style = ZvType.bodyStrong)
        ChipsWrap {
          listOf(0L to tr("立即", "Now"), 60_000L to "1m", 300_000L to "5m", 900_000L to "15m", -1L to tr("从不", "Never")).forEach { (ms, label) ->
            ZvChip(label, settings.optLong("autoLockTimeoutMs", 300000L) == ms, horizontalPadding = ZvSpace.s3) {
              model.update { it.put("autoLockTimeoutMs", ms) }
            }
          }
        }
      }
      ZvDivider()
      Column(Modifier.fillMaxWidth().padding(vertical = ZvSpace.s3), verticalArrangement = Arrangement.spacedBy(ZvSpace.s3)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
          Text(tr("生物识别快捷解锁", "Biometric unlock"), color = c.text, style = ZvType.bodyStrong, modifier = Modifier.weight(1f))
          ZvBadge(
            if (bioEnabled) tr("已开启", "Enabled") else tr("未开启", "Off"),
            tone = if (bioEnabled) ZvTone.Success else ZvTone.Neutral,
            icon = if (bioEnabled) ZvIcons.VerifiedUser else null,
          )
        }
        if (!bioEnabled) {
          ZvField(tr("验证当前主密码以开启", "Current master password"), bioPassword, { bioPassword = it }, secret = true)
          ZvButton(tr("开启生物识别", "Enable biometrics"), {
            if (activity == null) model.error.value = "当前界面不支持生物识别"
            else model.enableBiometric(activity, bioPassword)
          }, enabled = !busy && activity != null, tonal = true, icon = ZvIcons.Fingerprint)
        } else {
          ZvButton(tr("关闭并清除密钥", "Disable & clear key"), { model.disableBiometric() }, secondary = true, danger = true, icon = ZvIcons.Security)
        }
      }
    }

    // 3. 自动填充与受信任浏览器
    val pendingBrowsers = settings.optJSONObject("pendingTrustedBrowserConfirmations")?.length() ?: 0
    val trustedBrowsers = settings.optJSONObject("trustedBrowserFingerprints")?.length() ?: 0
    ZvSectionTitle(tr("自动填充与浏览器", "Autofill & browsers"))
    ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
      ZvSwitch(tr("允许自动填充", "Allow Autofill"), settings.optBoolean("autofillSyncEnabled", true)) { v -> model.update { it.put("autofillSyncEnabled", v) } }
      ZvDivider()
      ZvSwitch(tr("填充后复制 2FA 码", "Copy 2FA after fill"), settings.optBoolean("autofillCopyTotpEnabled", true)) { v -> model.update { it.put("autofillCopyTotpEnabled", v) } }
      ZvDivider()
      ZvKvRow(
        label = tr("已信任浏览器指纹", "Trusted browsers"),
        value = "$trustedBrowsers",
        mono = false,
      )
      if (pendingBrowsers > 0) {
        ZvDivider()
        ZvKvRow(
          label = tr("待重新确认", "Pending review"),
          value = "$pendingBrowsers",
          valueColor = c.warning,
        )
      }
      if (trustedBrowsers > 0 || pendingBrowsers > 0) {
        Box(Modifier.padding(bottom = ZvSpace.s3, top = ZvSpace.s1)) {
          ZvButton(tr("清除浏览器信任记录", "Clear browser trust"), { confirmResetBrowsers = true }, secondary = true, icon = ZvIcons.Security)
        }
      }
    }

    // 4. 密码库、同步与备份
    val syncState = profile.optJSONObject("syncMeta")?.optString("state") ?: "unknown"
    ZvSectionTitle(tr("当前密码库", "Current vault"))
    ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
      ZvRow(tr("编辑来源", "Edit source"), trailing = profile.getString("name"), icon = ZvIcons.Edit) {
        root.source(Source(if (profile.has("webdav")) "webdav" else "local", editId = profile.getString("id")))
      }
      ZvDivider(startIndent = 48.dp)
      ZvRow(tr("修改主密码与密钥文件", "Change credentials"), icon = ZvIcons.Key) { onPush(VaultRoute.ChangePassword) }
      ZvDivider(startIndent = 48.dp)
      ZvRow(tr("加密参数", "Encryption settings"), icon = ZvIcons.Security) { onPush(VaultRoute.Crypto) }
      ZvDivider(startIndent = 48.dp)
      ZvRow(tr("解锁诊断", "Unlock diagnostics"), icon = ZvIcons.Timer) { onPush(VaultRoute.Diagnostics) }
      ZvDivider(startIndent = 48.dp)
      ZvRow(tr("分组管理", "Groups"), icon = ZvIcons.Folder) { onPush(VaultRoute.Groups) }
      ZvDivider(startIndent = 48.dp)
      ZvRow(
        tr("同步与冲突", "Sync & conflicts"),
        icon = ZvIcons.Sync,
        trailingBadge = { ZvBadge(syncStateLabel(syncState), tone = syncStateTone(syncState)) },
      ) { onPush(VaultRoute.Conflict) }
      ZvDivider(startIndent = 48.dp)
      ZvRow(tr("导出加密备份", "Export backup"), icon = ZvIcons.Download) { export.launch("${profile.optString("name")}.kdbx") }
      ZvDivider(startIndent = 48.dp)
      ZvRow(tr("导入 JSON / CSV / XML", "Import data"), tr("兼容 Bitwarden / Chrome / KeePass", "Bitwarden / Chrome / KeePass"), icon = ZvIcons.Upload) { import.launch(arrayOf("*/*")) }
      ZvDivider(startIndent = 48.dp)
      ZvRow(tr("锁定并切换密码库", "Lock & switch vault"), icon = ZvIcons.Vault) { root.lock() }
    }

    // 写前备份列表（结构化体积与日期）
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    ZvSectionTitle(tr("本地写前备份", "Pre-write backups"), "${backups.size}")
    ZvCard(spacing = ZvSpace.s2) {
      if (backups.isEmpty()) {
        Text(tr("暂无本地写前备份。", "No local backups yet."), color = c.textMuted, style = ZvType.meta)
      } else {
        backups.forEachIndexed { index, b ->
          ZvKvRow(
            label = b.name,
            value = "${formatBytes(b.sizeBytes)} · ${formatter.format(Date(b.modifiedAt))}",
            stacked = true,
            mono = true,
          )
          if (index < backups.lastIndex) ZvDivider()
        }
      }
      ZvButton(tr("刷新备份列表", "Refresh backups"), { model.refreshBackups() }, secondary = true, icon = ZvIcons.Refresh)
    }

    // 5. 关于
    ZvSectionTitle(tr("关于", "About"))
    ZvCard(spacing = ZvSpace.s2) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZvSpace.s3)) {
        BrandMark(38)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text("ZeroVault", color = c.text, style = ZvType.bodyStrong)
          Text(tr("版本 $versionName", "Version $versionName"), color = c.textMuted, style = ZvType.numericCaption)
        }
      }
      Text(
        tr("密码库始终在本机加密，云端仅保存 KDBX 密文；每个外部文件保留一份写前备份。", "Vaults stay encrypted on device; cloud stores only KDBX ciphertext."),
        color = c.textMuted, style = ZvType.caption,
      )
    }
  }

  if (confirmResetBrowsers) {
    Confirm(
      title = tr("清除受信任浏览器记录？", "Clear trusted browsers?"),
      message = tr("下次在浏览器自动填充时需要重新核验签名指纹。", "Browsers will require fingerprint confirmation again."),
      confirmLabel = tr("确认清除", "Clear"),
      danger = true,
      cancel = { confirmResetBrowsers = false },
      accept = {
        confirmResetBrowsers = false
        model.resetTrustedBrowsers()
      },
    )
  }
}

@Composable
internal fun GroupScreen(root: ProfilesViewModel, vault: OpenVault, onBack: () -> Unit) {
  val model = scoped(vault.id) { GroupModel(vault) }
  val groups by model.groups.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  var name by remember { mutableStateOf("") }
  var pendingDelete by remember { mutableStateOf<FfiGroup?>(null) }
  Page(tr("分组管理", "Groups"), onBack) {
    val c = zvColors()
    if (error != null) ZvBanner(error!!, tone = ZvTone.Danger)
    if (groups.isEmpty()) ZvEmpty(tr("还没有分组", "No groups yet"), tr("创建分组来整理密码条目。", "Create a group to organize entries."), icon = ZvIcons.Folder)
    else ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
      groups.forEachIndexed { index, group ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZvSpace.s1)) {
          Box(Modifier.weight(1f)) {
            ZvRow(group.name, group.path.takeIf { it != group.name }, showChevron = false, icon = ZvIcons.Folder)
          }
          ZvIconButton(
            ZvIcons.Delete,
            tr("删除分组", "Delete group"),
            onClick = { pendingDelete = group },
            enabled = !vault.readOnly,
            outlined = false,
            tint = c.danger,
          )
        }
        if (index < groups.lastIndex) ZvDivider(startIndent = 48.dp)
      }
    }
    ZvSectionTitle(tr("新建分组", "New group"))
    ZvCard {
      ZvField(tr("新分组名称", "New group name"), name, { name = it })
      ZvButton(tr("新建分组", "Create group"), { model.add(name); name = "" }, enabled = name.isNotBlank() && !vault.readOnly, icon = ZvIcons.Add)
    }
  }
  pendingDelete?.let { group ->
    Confirm(
      title = tr("删除分组「${group.name}」？", "Delete group \"${group.name}\"?"),
      message = tr("分组及其关联项将按回收规则移出活动列表。", "The group will be moved to trash."),
      confirmLabel = tr("删除分组", "Delete"),
      danger = true,
      cancel = { pendingDelete = null },
      accept = {
        pendingDelete = null
        model.delete(group.id)
      },
    )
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
  var confirmForceOverwrite by remember { mutableStateOf(false) }

  Page(tr("同步与冲突", "Sync & conflicts"), onBack) {
    val c = zvColors()
    if (error != null) ZvBanner(error!!, tone = ZvTone.Danger)
    message?.let { ZvBanner(it, tone = ZvTone.Info) }
    val syncState = profile?.optJSONObject("syncMeta")?.optString("state") ?: "unknown"
    ZvCard {
      ZvKvRow(label = tr("当前状态", "Sync state"), value = syncStateLabel(syncState), valueColor = when (syncStateTone(syncState)) {
        ZvTone.Success -> c.success
        ZvTone.Warning -> c.warning
        ZvTone.Danger -> c.danger
        else -> c.textSecondary
      })
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
        ZvButton(tr("拉取远端", "Pull"), { model.pull() }, Modifier.weight(1f), enabled = !busy, icon = ZvIcons.Download)
        ZvButton(tr("上传本地", "Push"), { model.push() }, Modifier.weight(1f), enabled = !busy, secondary = true, icon = ZvIcons.Upload)
      }
    }
    if (conflict != null) {
      ZvSectionTitle(tr("冲突处理", "Resolve conflict"))
      ZvCard(borderColor = c.danger) {
        Text(tr("检测到远端与本地副本内容不一致。", "The remote copy differs from local."), style = ZvType.bodyStrong, color = c.text)
        Text(tr("推荐智能合并：双方较旧版本都会自动保留在历史记录。", "Smart merge preserves older versions in entry history."), color = c.textMuted, style = ZvType.meta)
        ZvField(tr("当前主密码（合并需要）", "Current master password"), password, { password = it }, secret = true, leadingIcon = ZvIcons.Key)
        ZvButton(tr("对比条目差异", "Compare entries"), { model.compare(password) }, enabled = !busy, secondary = true, icon = ZvIcons.Sync)
        model.diff.collectAsStateWithLifecycle().value?.let { d ->
          Column(
            Modifier.fillMaxWidth().clip(ZvShape.control).background(c.surfaceNested).padding(ZvSpace.s3),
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
              tr("并发修改", "Concurrent") to d.concurrentModified,
            ).filter { it.second.isNotEmpty() }.forEach { (label, items) ->
              Text("$label (${items.size})", color = c.textSecondary, style = ZvType.numericCaption)
              Text(items.joinToString("、"), color = c.text, style = ZvType.meta)
            }
          }
        }
        ZvButton(tr("智能合并双方变更（推荐）", "Merge both sides (recommended)"), { model.resolve(useRemote = false, merge = true, currentPassword = password) }, enabled = !busy, icon = ZvIcons.Sync)
        ZvButton(tr("先备份本地再采用远端", "Backup local & use remote"), { model.resolve(useRemote = true, merge = false) }, enabled = !busy, secondary = true)
        ZvButton(tr("保留本地覆盖远端", "Overwrite remote with local"), { confirmForceOverwrite = true }, enabled = !busy, danger = true, secondary = true)
      }
    }
  }
  if (confirmForceOverwrite) {
    Confirm(
      title = tr("确定覆盖远端副本？", "Overwrite remote copy?"),
      message = tr("远端尚未合并的改动将会丢失。", "Unmerged changes on the server will be lost."),
      confirmLabel = tr("强制覆盖", "Overwrite"),
      danger = true,
      cancel = { confirmForceOverwrite = false },
      accept = {
        confirmForceOverwrite = false
        model.resolve(useRemote = false, merge = false, forceLocal = true)
      },
    )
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
    if (error != null) ZvBanner(error!!, tone = ZvTone.Danger)
    message?.let { ZvBanner(it, tone = ZvTone.Success) }
    ZvCard {
      ZvField(tr("当前主密码", "Current master password"), current, { current = it }, secret = true, leadingIcon = ZvIcons.Key)
      ZvField(tr("新主密码（留空则保持）", "New master password (blank keeps)"), next, { next = it }, secret = true, leadingIcon = ZvIcons.Key)
      ZvField(tr("确认新主密码", "Confirm new password"), repeat, { repeat = it }, secret = true, leadingIcon = ZvIcons.Key)
      ZvButton(tr("生成六词新主密码", "Generate passphrase"), {
        val value = generatePassphrase(FfiPassphraseOptions(6u, "-", true, true))
        next = value
        repeat = value
        generated = value
      }, secondary = true, icon = ZvIcons.AutoAwesome)
    }
    generated?.let { value ->
      ZvCard {
        Text(tr("已生成新主密码，请妥善记录后再应用。", "Save this passphrase before applying."), color = c.textSecondary, style = ZvType.meta)
        Box(Modifier.fillMaxWidth().clip(ZvShape.control).background(c.surfaceNested).padding(ZvSpace.s3)) {
          PasswordGlyphs(value, masked = false, style = ZvType.mono)
        }
        ZvButton(tr("复制新主密码", "Copy passphrase"), { vault.copy(value, "新主密码") }, tonal = true, icon = ZvIcons.Copy)
      }
    }
    ZvButton(tr("重新加密并保存", "Re-encrypt and save"), {
      if (next != repeat) model.error.value = mismatchMessage
      else model.changeCredentials(current, next.ifEmpty { current })
    }, enabled = current.isNotEmpty(), icon = ZvIcons.Security)
    ZvBanner(tr("密钥文件与主密码同时丢失时无法恢复密码库。", "A lost password and key file cannot be recovered."), tone = ZvTone.Warning)
  }
}

@Composable
internal fun CryptoScreen(root: ProfilesViewModel, vault: OpenVault, onBack: () -> Unit) {
  val model = scoped(vault.id) { SettingsModel(root, vault) }
  val crypto by model.crypto.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  val busy by model.busy.collectAsStateWithLifecycle()
  LaunchedEffect(Unit) { model.loadCrypto() }
  Page(tr("加密参数", "Encryption settings"), onBack) {
    if (error != null) ZvBanner(error!!, tone = ZvTone.Danger)
    crypto?.let { c ->
      val rows = listOf(
        tr("格式版本", "KDBX version") to versionLabel(c.version),
        tr("外层加密", "Cipher") to cipherLabel(c.cipher),
        tr("密钥派生", "KDF") to kdfLabel(c.kdf),
        tr("派生参数", "Parameters") to listOfNotNull(
          c.kdfIterations?.let { tr("${it} 次", "$it rounds") },
          c.kdfMemoryKib?.let { "$it KiB" },
          c.kdfParallelism?.let { tr("${it} 线程", "$it threads") },
          c.aesRounds?.let { tr("${it} 轮 AES", "$it AES rounds") },
        ).joinToString(" · "),
      )
      ZvSectionTitle(tr("当前配置", "Active profile"))
      ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
        rows.forEachIndexed { index, (label, value) ->
          ZvKvRow(label, value, mono = index == 3)
          if (index < rows.lastIndex) ZvDivider()
        }
      }
      ZvSectionTitle(tr("推荐预设档位", "Recommended presets"))
      val isChaCha41 = c.version == FfiKdbxVersion.KDBX41 && c.cipher == FfiCipher.CHA_CHA20 && c.kdf == FfiKdfType.ARGON2_ID
      val isAes41 = c.version == FfiKdbxVersion.KDBX41 && c.cipher == FfiCipher.AES256_CBC && c.kdf == FfiKdfType.ARGON2_ID
      ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
        ZvRow(
          "ChaCha20 + Argon2id",
          tr("KDBX 4.1 · 平衡档（移动端推荐）", "KDBX 4.1 · Balanced (recommended)"),
          trailingBadge = if (isChaCha41) ({ ZvBadge(tr("当前", "Active"), tone = ZvTone.Success) }) else null,
          showChevron = !isChaCha41,
          icon = ZvIcons.Security,
          onClick = if (!busy && !isChaCha41) {
            { model.updateCrypto(FfiCryptoPatch(FfiKdbxVersion.KDBX41, FfiCipher.CHA_CHA20, FfiKdfType.ARGON2_ID, 3uL, 65536uL, 2u, null)) }
          } else null,
        )
        ZvDivider(startIndent = 48.dp)
        ZvRow(
          "AES-256-CBC + Argon2id",
          tr("KDBX 4.1 · 平衡档（通用兼容）", "KDBX 4.1 · Balanced (wide compatibility)"),
          trailingBadge = if (isAes41) ({ ZvBadge(tr("当前", "Active"), tone = ZvTone.Success) }) else null,
          showChevron = !isAes41,
          icon = ZvIcons.Shield,
          onClick = if (!busy && !isAes41) {
            { model.updateCrypto(FfiCryptoPatch(FfiKdbxVersion.KDBX41, FfiCipher.AES256_CBC, FfiKdfType.ARGON2_ID, 3uL, 65536uL, 2u, null)) }
          } else null,
        )
      }
      Text(tr("调整加密参数会重新加密整个密码库，耗时取决于参数强度。", "Changing settings re-encrypts the entire vault."), color = zvColors().textMuted, style = ZvType.caption)
    } ?: Text(tr("读取中…", "Loading…"), color = zvColors().textMuted, style = ZvType.meta)
  }
}

@Composable
internal fun DiagnosticsScreen(root: ProfilesViewModel, vault: OpenVault, onBack: () -> Unit) {
  val model = scoped(vault.id) { SettingsModel(root, vault) }
  val timing by model.timing.collectAsStateWithLifecycle()
  val info by model.info.collectAsStateWithLifecycle()
  LaunchedEffect(Unit) { model.loadCrypto() }
  Page(tr("解锁诊断", "Unlock diagnostics"), onBack) {
    val c = zvColors()
    val t = timing
    if (t == null) {
      ZvEmpty(tr("没有可显示的诊断数据", "No diagnostics available"), icon = ZvIcons.Timer)
    } else {
      val total = t.totalMs.toFloat().coerceAtLeast(1f)
      val kdfFrac = (t.kdfMs.toFloat() / total).coerceAtLeast(0.02f)
      val payFrac = (t.payloadMs.toFloat() / total).coerceAtLeast(0.02f)
      val xmlFrac = (t.xmlMs.toFloat() / total).coerceAtLeast(0.02f)
      ZvSectionTitle(tr("耗时分布", "Timing breakdown"))
      ZvCard(spacing = ZvSpace.s3) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
          Text("${t.totalMs} ms", color = c.text, style = ZvType.monoHero, modifier = Modifier.weight(1f))
          ZvBadge(
            if (t.kdfCacheHit) tr("缓存命中", "Cache hit") else tr("完整派生", "Full KDF"),
            tone = if (t.kdfCacheHit) ZvTone.Success else ZvTone.Neutral,
          )
        }
        Row(Modifier.fillMaxWidth().height(8.dp).clip(ZvShape.pill).background(c.surfaceSunken), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
          Box(Modifier.weight(kdfFrac).fillMaxHeight().background(c.action))
          Box(Modifier.weight(payFrac).fillMaxHeight().background(c.info))
          Box(Modifier.weight(xmlFrac).fillMaxHeight().background(c.success))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(ZvSpace.s3)) {
          TimingLegend(c.action, "KDF ${t.kdfMs}ms")
          TimingLegend(c.info, tr("解密 ${t.payloadMs}ms", "Decrypt ${t.payloadMs}ms"))
          TimingLegend(c.success, "XML ${t.xmlMs}ms")
        }
      }
      ZvSectionTitle(tr("参数与规模", "Details"))
      val rows = buildList {
        add(tr("文件大小", "File size") to "${formatBytes(t.fileBytes.toLong())} (${t.fileBytes} B)")
        add(tr("派生参数", "KDF parameters") to localizedKdfSummary(t.kdfSummary))
        info?.let { i -> add(tr("格式", "Format") to "${versionLabel(i.version)} / ${cipherLabel(i.cipher)} / ${kdfLabel(i.kdf)}") }
      }
      ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
        rows.forEachIndexed { index, (label, value) ->
          ZvKvRow(label, value, stacked = index > 0, mono = true)
          if (index < rows.lastIndex) ZvDivider()
        }
      }
    }
  }
}

@Composable
private fun TimingLegend(color: androidx.compose.ui.graphics.Color, label: String) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
    Box(Modifier.size(7.dp).clip(CircleShape).background(color))
    Text(label, color = zvColors().textMuted, style = ZvType.numericCaption)
  }
}
