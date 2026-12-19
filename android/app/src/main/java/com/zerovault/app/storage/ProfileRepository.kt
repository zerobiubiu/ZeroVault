package com.zerovault.app.storage

import android.content.Context
import android.net.Uri
import androidx.fragment.app.FragmentActivity
import com.zerovault.app.MainApplication
import com.zerovault.app.autofill.AutofillSessionStore
import com.zerovault.app.autofill.TrustedBrowserSettingsBootstrap
import com.zerovault.app.core.ByteEncoding
import com.zerovault.app.network.DavAccess
import com.zerovault.app.security.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import uniffi.vault_ffi.FfiException
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID

/** 档案和偏好的唯一写入所有者，发布的是深拷贝；密钥明文只经过瞬时局部变量。 */
class ProfileRepository(
  val files: PrivateFileStore,
  private val keys: KeystoreVaultManager,
  private val appContext: Context? = null,
) {
  private val profilesStore = ProfileStoreV1(files)
  private val settingsStore = SettingsStoreV1(files)
  private val dav = DavAccess()
  private val sealed = SealedVaultStore(files, keys)
  private val lock = Any()
  private val _all = MutableStateFlow<List<JSONObject>>(emptyList())
  private val _settings = MutableStateFlow(JSONObject())
  val all: StateFlow<List<JSONObject>> = _all
  val settings: StateFlow<JSONObject> = _settings

  fun load() = synchronized(lock) {
    // 坏文件隔离后仍抛错，不静默返回空列表；重复迁移幂等。
    profilesStore.migrateToV1()
    settingsStore.migrateToV1()
    _all.value = profilesStore.loadProfiles().profiles.map(::copy)
    _settings.value = copy(settingsStore.loadSettings().json)
    applyPreferences()
  }

  fun upsert(profile: JSONObject) = synchronized(lock) {
    val list = _all.value.map(::copy).toMutableList()
    val index = list.indexOfFirst { it.getString("id") == profile.getString("id") }
    if (index >= 0) list[index] = copy(profile) else list.add(copy(profile))
    profilesStore.saveV1(list)
    _all.value = list
  }

  fun update(id: String, edit: (JSONObject) -> Unit): JSONObject = synchronized(lock) {
    val next = copy(_all.value.first { it.getString("id") == id })
    edit(next)
    upsert(next)
    next
  }

  fun setDefault(id: String) = synchronized(lock) {
    val list = _all.value.map { copy(it).put("isDefault", it.getString("id") == id) }
    profilesStore.saveV1(list)
    _all.value = list
  }

  fun remove(id: String) {
    synchronized(lock) {
    if (_all.value.none { it.getString("id") == id }) return
    val wasDefault = _all.value.first { it.getString("id") == id }.optBoolean("isDefault")
    val next = _all.value.filterNot { it.getString("id") == id }.map(::copy).toMutableList()
    if (wasDefault && next.isNotEmpty()) next[0] = copy(next[0]).put("isDefault", true)
    profilesStore.saveV1(next)
    _all.value = next
    for (name in listOf("bio.json", "webdav.json", "rkey.json")) files.delete("sealed/$id.$name")
    files.delete("vaults/$id.kdbx")
    runCatching { keys.cleanupBiometricAliases(KeystoreAliasPolicy.legacyBiometricAlias(id)) }
    runCatching { keys.deleteKey("webdav_$id", false) }
    runCatching { keys.deleteKey("rkey_$id", false) }
    }
  }

  fun updateSettings(edit: (JSONObject) -> Unit) = synchronized(lock) {
    val next = copy(_settings.value)
    edit(next)
    settingsStore.saveV1(next)
    _settings.value = next
    applyPreferences()
  }

  fun applyPreferences() {
    val s = _settings.value
    MainApplication.setSecureScreenEnabled(s.optBoolean("secureScreenEnabled", true))
    AndroidScreenOffLockGuard.configure(s.optBoolean("lockOnScreenOff", true))
    AutofillSessionStore.configurePrefs(
      s.optLong("clipboardClearMs", 30000),
      s.optBoolean("autofillCopyTotpEnabled", true),
      s.optBoolean("autofillSyncEnabled", true),
    )
    AutofillSessionStore.configureAutoLock(s.optLong("autoLockTimeoutMs", 300000))
    TrustedBrowserSettingsBootstrap.apply(settingsStore, settingsStore.loadSettings())
  }

  fun create(name: String, webdav: JSONObject?, uri: String?, keySource: JSONObject, password: String?): JSONObject {
    val id = UUID.randomUUID().toString().replace("-", "")
    val now = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
      timeZone = java.util.TimeZone.getTimeZone("UTC")
    }.format(java.util.Date())
    val result = JSONObject()
    result.put("id", id)
    result.put("name", name.trim().ifEmpty { "ZeroVault" })
    result.put("sourceKind", if (webdav != null) "webdav" else "local-saf")
    result.put("keyFileSource", copy(keySource))
    result.put("lastPasswordMode", when (password) { null -> "no-password"; "" -> "empty-password"; else -> "password" })
    result.put("biometricEnabled", false)
    result.put("isDefault", _all.value.isEmpty())
    result.put("hasCachedWebDavPassword", false)
    result.put("hasCachedRemoteKeyFile", false)
    result.put("syncMeta", JSONObject().put("baseHash", JSONObject.NULL).put("baseEtag", JSONObject.NULL)
      .put("localHash", JSONObject.NULL).put("lastSyncedAt", JSONObject.NULL).put("state", "unknown"))
    result.put("createdAt", now)
    result.put("lastOpenedAt", JSONObject.NULL)
    if (webdav != null) result.put("webdav", copy(webdav))
    if (!uri.isNullOrBlank()) {
      result.put("localSafUri", uri)
      result.put("localFileName", "${name.trim().ifEmpty { "ZeroVault" }}.kdbx")
    }
    return result
  }

  fun keyFile(profile: JSONObject, supplied: WebDavSecrets? = null): ByteArray? {
    val source = profile.optJSONObject("keyFileSource") ?: return null
    return when (val kind = source.optString("kind", source.optString("type", "none"))) {
      "", "none" -> null
      "local-saf" -> {
        val uri = source.optString("uri")
        require(uri.startsWith("content://", true)) { "密钥文件来源必须是持久化文件 URI" }
        val context = requireNotNull(appContext) { "密钥文件读取缺少应用上下文" }
        val input = context.contentResolver.openInputStream(Uri.parse(uri)) ?: error("无法读取密钥文件，请重新授权")
        input.use {
          val out = ByteArrayOutputStream()
          val data = ByteArray(CHUNK)
          while (true) {
            val n = it.read(data)
            if (n < 0) break
            if (n == 0) continue
            out.write(data, 0, n)
            if (out.size() > DavAccess.MAX_KEY_FILE_BYTES) error("密钥文件超过 16 MiB")
          }
          out.toByteArray()
        }
      }
      "webdav" -> {
        val id = profile.getString("id")
        val vault = profile.optJSONObject("webdav")
        val endpoint = dav.keyEndpoint(source, vault)
        val same = source.optBoolean("useSameAuthAsVault") && vault != null &&
          endpoint.optString("url") == vault.optString("url") && endpoint.optString("username") == vault.optString("username")
        val existing = if (supplied?.remoteKeyPassword != null) null
        else runCatching { sealed.loadRemoteKeyFile(id) }.getOrNull()
        if (existing != null) return existing
        val pass = if (same) supplied?.vaultPassword ?: webSecrets(profile).vaultPassword
        else supplied?.remoteKeyPassword
        val data = dav.getKey(endpoint, pass)
        try {
          val envelope = keys.sealDevicePayload(KeystoreAliasPolicy.deviceAlias("rkey", id), data)
          sealed.writeEnvelope("sealed/$id.rkey.json", envelope)
          profile.put("hasCachedRemoteKeyFile", true)
        } catch (t: Throwable) { data.fill(0); throw t }
        data
      }
      else -> error("不支持的密钥文件来源")
    }
  }

  fun webSecrets(profile: JSONObject): WebDavSecrets {
    val id = profile.getString("id")
    return try {
      sealed.loadWebDavSecrets(id) ?: WebDavSecrets()
    } catch (t: SealedStoreNotFoundException) { WebDavSecrets() }
  }

  fun cacheWebSecrets(profile: JSONObject, secrets: WebDavSecrets) {
    val id = profile.getString("id")
    if (secrets.vaultPassword == null && secrets.remoteKeyPassword == null) {
      files.delete("sealed/$id.webdav.json")
      profile.put("hasCachedWebDavPassword", false)
      return
    }
    val json = JSONObject()
    if (secrets.vaultPassword != null) json.put("vaultPassword", secrets.vaultPassword)
    if (secrets.remoteKeyPassword != null) json.put("remoteKeyPassword", secrets.remoteKeyPassword)
    val plain = json.toString().toByteArray(Charsets.UTF_8)
    try {
      val envelope = keys.sealDevicePayload(KeystoreAliasPolicy.deviceAlias("webdav", id), plain)
      sealed.writeEnvelope("sealed/$id.webdav.json", envelope)
      profile.put("hasCachedWebDavPassword", secrets.vaultPassword != null)
    } finally { plain.fill(0) }
  }

  suspend fun biometric(activity: FragmentActivity, profile: JSONObject): BiometricUnlockSecret {
    val id = profile.getString("id")
    val data = files.readBytes("sealed/$id.bio.json") ?: error("未启用生物识别，请使用主密码解锁")
    val env = KeystoreEnvelope.parse(data)
    val alias = env.keyAlias?.takeIf { it.isNotBlank() }?.let(KeystoreAliasPolicy::validateFullBiometricAlias)
      ?: KeystoreAliasPolicy.legacyBiometricAlias(id)
    val plain = keys.unsealWithBiometric(activity, alias, env, profile.optString("name"), "验证身份以解锁密码库")
    return try { SealedVaultStore.parseBiometricSecret(JSONObject(ByteEncoding.decodeUtf8Strict(plain))) }
    finally { plain.fill(0) }
  }

  suspend fun enableBiometric(activity: FragmentActivity, profile: JSONObject, secret: BiometricUnlockSecret) {
    val id = profile.getString("id")
    val plain = SealedVaultStore.encodeBiometricSecretJson(secret).toByteArray(Charsets.UTF_8)
    try {
      val env = keys.sealWithBiometric(activity, KeystoreAliasPolicy.legacyBiometricAlias(id), plain, "开启快捷解锁", "验证后保存解锁凭据")
      synchronized(lock) {
        // 封包与档案顺序保存；旧别名只在成功提交后清理。
        sealed.writeEnvelope("sealed/$id.bio.json", env)
        update(id) { it.put("biometricEnabled", true).put("biometricStrongBox", env.strongBox == true) }
      }
    } finally { plain.fill(0) }
  }

  fun disableBiometric(id: String) {
    if (_all.value.none { it.getString("id") == id }) return
    update(id) { it.put("biometricEnabled", false) }
    files.delete("sealed/$id.bio.json")
    runCatching { keys.cleanupBiometricAliases(KeystoreAliasPolicy.legacyBiometricAlias(id)) }
  }

  private fun digest(value: String): String =
    ByteEncoding.toHex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))

  private fun copy(value: JSONObject) = JSONObject(value.toString())

  private companion object { const val CHUNK = 64 * 1024 }
}
