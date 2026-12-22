package com.zerovault.app.storage

import com.zerovault.app.core.ByteEncoding
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

class SettingsValidationException(message: String) : IllegalArgumentException(message)

data class LoadedSettings(
  val schemaVersion: Int,
  val json: JSONObject,
  val rawBytes: ByteArray?,
)

data class TrustedBrowsersConfig(
  val fingerprints: Map<String, Set<String>>,
  val pendingPackages: Set<String>,
)

data class SettingsMigrationReport(
  val migrated: Boolean,
  val backupPath: String?,
  val schemaVersion: Int,
  val pendingPackages: Set<String>,
)

/**
 * settings.json 版本化迁移与 fail-closed 读取：
 * - v0 缺失 schemaVersion；v1 显式 schemaVersion=1；
 * - 旧 customTrustedBrowsers 包名一律转为「待重新确认签名」，绝不自动放行；
 * - 损坏 JSON 先隔离备份再抛错；非法字段类型/越界明确拒绝，不静默写回。
 */
class SettingsStoreV1(private val store: PrivateFileStore) {
  companion object {
    const val FILE_NAME = "settings.json"
    const val CURRENT_VERSION = 1
    const val PENDING_CONFIRMATION = "待重新确认签名"
    private val ALLOWED_AUTO_LOCK_MS = setOf(0L, 60_000L, 300_000L, 900_000L, 1_800_000L, -1L)
  }

  fun loadSettings(): LoadedSettings {
    val bytes = store.readBytes(FILE_NAME) ?: return LoadedSettings(0, JSONObject(), null)
    val text = try {
      ByteEncoding.decodeUtf8Strict(bytes)
    } catch (t: Throwable) {
      throw corrupt(bytes, "settings.json 不是合法 UTF-8：${t.message}", t)
    }
    if (text.isBlank()) throw corrupt(bytes, "settings.json 为空文件", null)
    val root = try {
       val reader = JSONTokener(text)
       val value = reader.nextValue()
       if (value !is JSONObject || reader.nextClean() != '\u0000') throw JSONException("根节点必须是单个对象")
       value
     } catch (t: Exception) {
       throw corrupt(bytes, "settings.json 解析失败", t)
     }
     try {
       val version = readSchemaVersion(root)
       validate(root, version)
       return LoadedSettings(version, root, bytes)
     } catch (e: SettingsValidationException) {
       try {
         store.quarantineCorrupt(FILE_NAME, bytes)
       } catch (backupError: Exception) {
         e.addSuppressed(backupError)
       }
       throw e
     }
  }

  /** 受信任浏览器：v0 旧包名一律进入 pending；只有 v1 持久化指纹才允许放行。 */
  fun trustedBrowsersConfig(loaded: LoadedSettings = loadSettings()): TrustedBrowsersConfig {
    val fingerprints = LinkedHashMap<String, Set<String>>()
    val pending = LinkedHashSet<String>()

    fun addPending(pkg: String) {
      val normalized = pkg.trim().lowercase()
      if (normalized.isNotEmpty()) pending.add(normalized)
    }

    val pendingObj = loaded.json.optJSONObject("pendingTrustedBrowserConfirmations")
    if (pendingObj != null) {
      val keys = pendingObj.keys()
      while (keys.hasNext()) addPending(keys.next())
    }
    val legacy = loaded.json.optJSONArray("customTrustedBrowsers")
    if (legacy != null) {
      for (i in 0 until legacy.length()) {
        val pkg = legacy.optString(i, "")
        if (pkg.isNotBlank()) addPending(pkg)
      }
    }
     val fpObj = loaded.json.optJSONObject("trustedBrowserFingerprints")
     if (loaded.schemaVersion < CURRENT_VERSION) {
       // 旧文件中的同名扩展字段也没有经过签名确认，升级版本号不能把它变成授权。
       fpObj?.keys()?.forEach { addPending(it) }
     } else {
      if (fpObj != null) {
        val keys = fpObj.keys()
        while (keys.hasNext()) {
          val rawKey = keys.next()
          val pkg = rawKey.trim().lowercase()
          val arr = fpObj.optJSONArray(rawKey) ?: continue
          val digests = LinkedHashSet<String>()
          for (i in 0 until arr.length()) {
            val digest = arr.optString(i, "").trim().lowercase()
            if (ByteEncoding.isSha256Hex(digest)) digests.add(digest)
          }
          if (pkg.isNotEmpty() && digests.isNotEmpty()) {
            fingerprints[pkg] = digests
            pending.remove(pkg)
          }
        }
      }
    }
    return TrustedBrowsersConfig(fingerprints, pending)
  }

   fun migrateToV1(clockMs: Long = System.currentTimeMillis()): SettingsMigrationReport {
     val (loaded, backup) = loadMigrated(clockMs)
     return SettingsMigrationReport(backup != null, backup, loaded.schemaVersion, trustedBrowsersConfig(loaded).pendingPackages)
   }
 
   internal fun loadMigrated(clockMs: Long = System.currentTimeMillis()): Pair<LoadedSettings, String?> {
     val loaded = loadSettings()
     val raw = loaded.rawBytes
     if (raw == null || loaded.schemaVersion == CURRENT_VERSION) return loaded to null
    val backupPath = "$FILE_NAME.bak.v0.$clockMs"
    store.writeAtomic(backupPath, raw)

    val config = trustedBrowsersConfig(loaded)
     val next = loaded.json
     next.remove("customTrustedBrowsers")
     next.put("trustedBrowserFingerprints", JSONObject())
    if (config.pendingPackages.isNotEmpty()) {
      val pendingObj = JSONObject()
      for (pkg in config.pendingPackages) pendingObj.put(pkg, PENDING_CONFIRMATION)
      next.put("pendingTrustedBrowserConfirmations", pendingObj)
    }
    next.put("schemaVersion", CURRENT_VERSION)
    validate(next, CURRENT_VERSION)
     val migrated = next.toString(2).toByteArray(Charsets.UTF_8)
     store.writeAtomic(FILE_NAME, migrated)
     return LoadedSettings(CURRENT_VERSION, next, migrated) to backupPath
  }

   /** 校验失败不落盘。 */
   fun saveV1(root: JSONObject) {
     val next = if (readSchemaVersion(root) == CURRENT_VERSION) root
     else JSONObject(root.toString()).put("schemaVersion", CURRENT_VERSION)
    validate(next, CURRENT_VERSION)
    store.writeAtomic(FILE_NAME, next.toString(2).toByteArray(Charsets.UTF_8))
  }

  private fun readSchemaVersion(root: JSONObject): Int {
    if (!root.has("schemaVersion")) return 0
    val raw = root.opt("schemaVersion")
    if (raw !is Number || raw.toDouble() != raw.toInt().toDouble()) {
      throw SettingsValidationException("schemaVersion 必须为整数")
    }
    val version = raw.toInt()
    if (version > CURRENT_VERSION) throw UnsupportedSchemaVersionException(FILE_NAME, version)
    if (version < 0) throw SettingsValidationException("schemaVersion 非法：$version")
    return version
  }

  private fun validate(root: JSONObject, version: Int) {
    val boolFields = listOf(
      "lockOnScreenOff", "readOnlyMode", "secureScreenEnabled",
      "autofillSyncEnabled", "autofillCopyTotpEnabled", "hapticsEnabled",
    )
    for (field in boolFields) {
      if (root.has(field) && root.opt(field) !is Boolean) {
        throw SettingsValidationException("$field 必须为布尔值")
      }
    }
    if (root.has("autoLockTimeoutMs")) {
      val value = integerValue(root, "autoLockTimeoutMs")
      if (value !in ALLOWED_AUTO_LOCK_MS) {
        throw SettingsValidationException("autoLockTimeoutMs 非法：$value")
      }
    }
    if (root.has("clipboardClearMs")) {
      val value = integerValue(root, "clipboardClearMs")
      if (value !in 0..3_600_000) throw SettingsValidationException("clipboardClearMs 越界：$value")
    }
    if (root.has("themeMode")) {
      val mode = root.opt("themeMode")
      if (mode !is String || mode !in setOf("system", "light", "dark", "oled")) {
        throw SettingsValidationException("themeMode 非法")
      }
    }
    if (root.has("language")) {
      val lang = root.opt("language")
      if (lang !is String || lang !in setOf("zh-CN", "en")) {
        throw SettingsValidationException("language 非法")
      }
    }
    if (root.has("lastBackupAt")) {
      val value = root.opt("lastBackupAt")
      if (value != null && value !== JSONObject.NULL && value !is String) {
        throw SettingsValidationException("lastBackupAt 必须为 ISO 字符串")
      }
    }
    if (root.has("customTrustedBrowsers")) {
      val arr = root.opt("customTrustedBrowsers")
      if (arr !is JSONArray) throw SettingsValidationException("customTrustedBrowsers 必须为字符串数组")
      for (i in 0 until arr.length()) {
        if (arr.opt(i) !is String) throw SettingsValidationException("customTrustedBrowsers[$i] 必须为字符串")
      }
    }
    if (root.has("trustedBrowserFingerprints")) {
      val obj = root.opt("trustedBrowserFingerprints")
      if (obj !is JSONObject) throw SettingsValidationException("trustedBrowserFingerprints 必须为对象")
      val keys = obj.keys()
      while (keys.hasNext()) {
        val pkg = keys.next()
        val arr = obj.opt(pkg)
        if (pkg.isBlank() || arr !is JSONArray) {
          throw SettingsValidationException("trustedBrowserFingerprints.$pkg 必须为 SHA-256 数组")
        }
        for (i in 0 until arr.length()) {
          val digest = arr.opt(i) as? String
          if (digest == null || !ByteEncoding.isSha256Hex(digest.lowercase())) {
            throw SettingsValidationException("trustedBrowserFingerprints.$pkg[$i] 非法 SHA-256 指纹")
          }
        }
      }
    }
    if (root.has("pendingTrustedBrowserConfirmations")) {
      val obj = root.opt("pendingTrustedBrowserConfirmations")
      if (obj !is JSONObject) throw SettingsValidationException("pendingTrustedBrowserConfirmations 必须为对象")
      val keys = obj.keys()
      while (keys.hasNext()) {
        val key = keys.next()
        if (obj.opt(key) !is String) throw SettingsValidationException("pendingTrustedBrowserConfirmations.$key 必须为字符串状态")
      }
    }
    if (root.has("generatorPrefs")) {
      val prefs = root.opt("generatorPrefs")
      if (prefs !is JSONObject) throw SettingsValidationException("generatorPrefs 必须为对象")
       validateGenerator(prefs)
    }
    if (version == 0 && root.has("schemaVersion")) {
      throw SettingsValidationException("schemaVersion 不应为 0")
    }
  }

   private fun validateGenerator(prefs: JSONObject) {
     fun bounded(data: JSONObject, key: String, range: LongRange) {
       if (data.has(key) && integerValue(data, key) !in range) throw SettingsValidationException("generatorPrefs.$key 越界")
     }
     fun section(name: String, vararg switches: String): JSONObject? {
       if (!prefs.has(name)) return null
       val options = prefs.optJSONObject(name) ?: throw SettingsValidationException("generatorPrefs.$name 必须为对象")
       for (key in switches) {
         if (options.has(key) && options.opt(key) !is Boolean) throw SettingsValidationException("generatorPrefs.$name.$key 必须为布尔值")
       }
       return options
     }
     if (prefs.has("mode") && prefs.opt("mode") !in listOf("password", "passphrase", "pin")) {
       throw SettingsValidationException("generatorPrefs.mode 非法")
     }
     bounded(prefs, "pinLength", 4L..16L)
     section("password", "uppercase", "lowercase", "digits", "symbols", "excludeAmbiguous")?.let {
       bounded(it, "length", 4L..128L)
     }
     section("passphrase", "capitalize", "includeNumber")?.let {
       bounded(it, "wordCount", 3L..12L)
       if (it.has("separator") && it.opt("separator") !is String) throw SettingsValidationException("generatorPrefs.passphrase.separator 必须为字符串")
     }
   }
 
  private fun integerValue(root: JSONObject, field: String): Long {
    val raw = root.opt(field)
    if (raw !is Number || raw.toDouble() != raw.toLong().toDouble()) {
      throw SettingsValidationException("$field 必须为整数")
    }
    return raw.toLong()
  }

  private fun corrupt(bytes: ByteArray, message: String, cause: Throwable?): StoreCorruptionException {
    val quarantine = try {
      store.quarantineCorrupt(FILE_NAME, bytes)
    } catch (_: Throwable) {
      null
    }
    return StoreCorruptionException(quarantine, message, cause)
  }
}
