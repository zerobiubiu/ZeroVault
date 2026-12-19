package com.zerovault.app.security

import com.zerovault.app.core.ByteEncoding
import org.json.JSONObject

class SealedPayloadFormatException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/**
 * sealed/ 目录下的 JSON 信封（紧凑 JSON）：
 * v1 生物识别信封可缺 keyAlias/strongBox（旧别名 `zv_bio_vault_<id>` 无 AAD）；
 * v2 写入版本化别名 `zv_bio_..._v<epochMs>` 并启用 AAD。
 */
data class KeystoreEnvelope(
  val ivB64: String,
  val ciphertextB64: String,
  val strongBox: Boolean? = null,
  val keyAlias: String? = null,
  val version: Int? = null,
) {
  fun ivBytes(): ByteArray = decodeRequired(ivB64, "ivB64", GCM_IV_BYTES)

  fun ciphertextBytes(): ByteArray = decodeRequired(ciphertextB64, "ciphertextB64", null)

  fun toJsonObject(): JSONObject = JSONObject().apply {
    put("ivB64", ivB64)
    put("ciphertextB64", ciphertextB64)
    if (strongBox != null) put("strongBox", strongBox)
    if (!keyAlias.isNullOrBlank()) put("keyAlias", keyAlias)
    if (version != null) put("version", version)
  }

  fun toJsonBytes(): ByteArray = toJsonObject().toString().toByteArray(Charsets.UTF_8)

  private fun decodeRequired(value: String, field: String, expectedLength: Int?): ByteArray {
    val decoded = try {
      ByteEncoding.base64Decode(value)
    } catch (t: Throwable) {
      throw SealedPayloadFormatException("$field 不是合法 Base64", t)
    }
    if (decoded.isEmpty()) throw SealedPayloadFormatException("$field 不能为空")
    if (expectedLength != null && decoded.size != expectedLength) {
      throw SealedPayloadFormatException("$field 长度必须为 $expectedLength 字节")
    }
    return decoded
  }

  companion object {
    const val GCM_IV_BYTES = 12

    fun parse(bytes: ByteArray): KeystoreEnvelope {
      val text = try {
        ByteEncoding.decodeUtf8Strict(bytes)
      } catch (t: Throwable) {
        throw SealedPayloadFormatException("信封不是合法 UTF-8", t)
      }
      val obj = try {
        JSONObject(text)
      } catch (t: Throwable) {
        throw SealedPayloadFormatException("信封 JSON 解析失败", t)
      }
      val iv = obj.optString("ivB64", "")
      val cipher = obj.optString("ciphertextB64", "")
      if (iv.isBlank() || cipher.isBlank()) {
        throw SealedPayloadFormatException("信封缺少 ivB64 或 ciphertextB64")
      }
      val strongBox = if (obj.has("strongBox") && !obj.isNull("strongBox")) {
        val raw = obj.opt("strongBox")
        if (raw !is Boolean) throw SealedPayloadFormatException("strongBox 必须为布尔值")
        raw
      } else null
      val keyAlias = if (obj.has("keyAlias") && !obj.isNull("keyAlias")) obj.optString("keyAlias").takeIf { it.isNotBlank() } else null
      val version = if (obj.has("version") && !obj.isNull("version")) {
        val raw = obj.opt("version")
        if (raw !is Number || raw.toDouble() != raw.toInt().toDouble()) {
          throw SealedPayloadFormatException("version 必须为整数")
        }
        raw.toInt()
      } else null
      val envelope = KeystoreEnvelope(iv, cipher, strongBox, keyAlias, version)
      // 立即校验 Base64 与 12 字节 IV，确保旧 v1/v2 信封格式在读取时即受控验证
      envelope.ivBytes()
      envelope.ciphertextBytes()
      return envelope
    }
  }
}
