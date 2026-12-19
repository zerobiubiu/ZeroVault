package com.zerovault.app.storage

import com.zerovault.app.core.ByteEncoding
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
 import org.json.JSONTokener
import java.io.IOException

class StoreCorruptionException(
  val quarantinePath: String?,
  message: String,
  cause: Throwable? = null,
) : IOException(message, cause)

class UnsupportedSchemaVersionException(
  val file: String,
  val schemaVersion: Int,
) : IllegalStateException("$file 的 schemaVersion=$schemaVersion 高于当前支持版本 1，拒绝降级写入")

data class LoadedProfiles(
  val schemaVersion: Int,
  val profiles: List<JSONObject>,
  val envelopeExtras: JSONObject? = null,
)

data class ProfileMigrationReport(
  val migrated: Boolean,
  val backupPath: String?,
  val schemaVersion: Int,
  val profileCount: Int,
)

/**
 * 旧版 profiles.json（v0 数组）与 v1 信封兼容读取器 + 显式迁移。
 * 解析失败绝不静默回退 []：先隔离保存原始字节并抛出 StoreCorruptionException。
 */
class ProfileStoreV1(private val store: PrivateFileStore) {
  companion object {
    const val FILE_NAME = "profiles.json"
    const val CURRENT_VERSION = 1
     // 旧版使用 16 位 hex，早期原生档案也有 UUID。拒绝路径分隔符和会与版本化别名冲突的后缀。
     private val SAFE_ID = Regex("[A-Za-z0-9._-]{1,89}")
     private val VERSION_SUFFIX = Regex("_v\\d{10,}$")
 
     internal fun checkedId(id: String): String {
       require(SAFE_ID.matches(id) && id != "." && id != ".." && !VERSION_SUFFIX.containsMatchIn(id)) {
         "密码库档案 ID 非法"
       }
       return id
     }
  }

   fun loadProfiles(): LoadedProfiles = store.readBytes(FILE_NAME)?.let(::parse) ?: LoadedProfiles(0, emptyList())
 
   private fun parse(bytes: ByteArray): LoadedProfiles {
    val text = try {
      ByteEncoding.decodeUtf8Strict(bytes)
    } catch (t: Throwable) {
      throw corrupt(bytes, "profiles.json 不是合法 UTF-8：${t.message}", t)
    }
     return try {
       val reader = JSONTokener(text)
       val root = reader.nextValue()
       if (reader.nextClean() != '\u0000') throw JSONException("档案后存在多余内容")
       when (root) {
         is JSONArray -> LoadedProfiles(0, parseProfileArray(root))
         is JSONObject -> parseEnvelope(root)
        else -> throw JSONException("根节点必须是数组或对象")
      }
    } catch (e: UnsupportedSchemaVersionException) {
      throw e
     } catch (t: Exception) {
       throw corrupt(bytes, "profiles.json 解析失败", t)
    }
  }

  /** 默认档案：isDefault=true 优先，否则第一项；供原生 Autofill 解锁定位。 */
  fun defaultProfile(): JSONObject? {
    val profiles = loadProfiles().profiles
    return profiles.firstOrNull { it.optBoolean("isDefault", false) } ?: profiles.firstOrNull()
  }

   fun migrateToV1(clockMs: Long = System.currentTimeMillis()): ProfileMigrationReport {
     val (loaded, backup) = loadMigrated(clockMs)
     return ProfileMigrationReport(backup != null, backup, loaded.schemaVersion, loaded.profiles.size)
   }
 
   /** 解析、备份和迁移共用同一份原始字节，避免两次读取拿到不同版本。 */
   internal fun loadMigrated(clockMs: Long = System.currentTimeMillis()): Pair<LoadedProfiles, String?> {
     val raw = store.readBytes(FILE_NAME) ?: return LoadedProfiles(0, emptyList()) to null
     val loaded = parse(raw)
     if (loaded.schemaVersion == CURRENT_VERSION) return loaded to null
     val backup = "$FILE_NAME.bak.v0.$clockMs"
     store.writeAtomic(backup, raw)
     saveV1(loaded.profiles, loaded.envelopeExtras)
     return loaded.copy(schemaVersion = CURRENT_VERSION) to backup
   }
 
  fun saveV1(profiles: List<JSONObject>, extras: JSONObject? = null) {
    val envelope = JSONObject()
    envelope.put("schemaVersion", CURRENT_VERSION)
    envelope.put("profiles", JSONArray(profiles))
    extras?.let {
      val keys = it.keys()
      while (keys.hasNext()) {
        val key = keys.next()
        if (key != "schemaVersion" && key != "profiles") envelope.put(key, it.get(key))
      }
    }
    store.writeAtomic(FILE_NAME, envelope.toString(2).toByteArray(Charsets.UTF_8))
  }

  private fun parseEnvelope(root: JSONObject): LoadedProfiles {
    if (!root.has("schemaVersion")) {
      throw JSONException("对象信封缺少 schemaVersion")
    }
    val versionValue = root.opt("schemaVersion")
    if (versionValue !is Number || versionValue.toDouble() != versionValue.toInt().toDouble()) {
      throw JSONException("schemaVersion 必须为整数")
    }
    val version = versionValue.toInt()
    if (version > CURRENT_VERSION) throw UnsupportedSchemaVersionException(FILE_NAME, version)
    if (version != CURRENT_VERSION) throw JSONException("不支持的 profiles.json schemaVersion=$version")
    val array = root.opt("profiles")
    if (array !is JSONArray) throw JSONException("v1 信封缺少 profiles 数组")
    val profiles = parseProfileArray(array)
    val extras = JSONObject()
    val keys = root.keys()
    while (keys.hasNext()) {
      val key = keys.next()
      if (key != "schemaVersion" && key != "profiles") extras.put(key, root.get(key))
    }
    return LoadedProfiles(version, profiles, extras.takeIf { it.length() > 0 })
  }

  private fun parseProfileArray(array: JSONArray): List<JSONObject> {
    val result = ArrayList<JSONObject>(array.length())
     val seen = HashSet<String>()
    for (i in 0 until array.length()) {
      val item = array.opt(i)
      if (item !is JSONObject) throw JSONException("profiles[$i] 必须是对象")
       val id = item.opt("id") as? String ?: throw JSONException("profiles[$i] 缺少有效 id")
       if (!seen.add(checkedId(id))) throw JSONException("profiles[$i] 档案 ID 重复")
      result.add(item)
    }
    return result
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
