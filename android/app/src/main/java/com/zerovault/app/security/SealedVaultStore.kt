package com.zerovault.app.security

import com.zerovault.app.core.ByteEncoding
import com.zerovault.app.storage.PrivateFileStore
import org.json.JSONObject
import java.io.IOException

/** 可注入的密钥解封器：Android 侧由 KeystoreVaultManager 实现，JVM 单测注入假实现。 */
fun interface KeystoreSecretDecryptor {
  fun decrypt(fullAlias: String, iv: ByteArray, ciphertext: ByteArray, useAad: Boolean): ByteArray
}

class SealedStoreNotFoundException(path: String) : IOException("封包文件不存在：$path")

class SealedPayloadValidationException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** 旧 sealed/<id>.bio.json 解密后的 BiometricUnlockSecret 语义（password=null 与 "" 严格区分）。 */
data class BiometricUnlockSecret(
  val password: String?,
  val keyFileBytes: ByteArray? = null,
  val webdavPassword: String? = null,
  val remoteKeyWebdavPassword: String? = null,
  val cachedKdfFingerprint: String? = null,
  val cachedTransformedKey: ByteArray? = null,
)

data class WebDavSecrets(
  val vaultPassword: String? = null,
  val remoteKeyPassword: String? = null,
)

/**
 * 旧私有 sealed/ 目录下 JSON 信封原位兼容读取：
 * - 读取 `sealed/<id>.bio.json`（v1 无 keyAlias/无 AAD、v2 版本化 keyAlias + AAD）；
 * - 读取 `sealed/<id>.webdav.json` 与 `sealed/<id>.rkey.json`（`zv_dev_*` 设备密钥，先 AAD 后兼容无 AAD）；
 * - 缺失 bio 文件按旧语义抛 SealedStoreNotFoundException，设备封包缺失返回 null；
 * - 解密后临时明文字节使用后清零。
 */
class SealedVaultStore(
  private val store: PrivateFileStore,
  private val decryptor: KeystoreSecretDecryptor,
) {
  fun writeEnvelope(relativePath: String, envelope: KeystoreEnvelope) {
    store.writeAtomic(relativePath, envelope.toJsonBytes())
  }

  fun loadBiometricSecret(vaultId: String): BiometricUnlockSecret {
    val path = "sealed/$vaultId.bio.json"
    val envelope = readEnvelope(path) ?: throw SealedStoreNotFoundException(path)
    val fullAlias = envelope.keyAlias?.takeIf { it.isNotBlank() }?.let {
      KeystoreAliasPolicy.validateFullBiometricAlias(it)
    } ?: KeystoreAliasPolicy.legacyBiometricAlias(vaultId)
    val useAad = KeystoreAliasPolicy.isVersionedAadAlias(fullAlias)
    val plain = decryptEnvelope(envelope, fullAlias, useAad)
    try {
      val text = ByteEncoding.decodeUtf8Strict(plain)
      return parseBiometricSecret(JSONObject(text))
    } catch (t: SealedPayloadValidationException) {
      throw t
    } catch (t: Throwable) {
      throw SealedPayloadValidationException("生物识别解锁明文载荷无效：${t.message}")
    } finally {
      plain.fill(0)
    }
  }

  fun loadWebDavSecrets(vaultId: String): WebDavSecrets? {
    val envelope = readEnvelope("sealed/$vaultId.webdav.json") ?: return null
    val alias = KeystoreAliasPolicy.deviceAlias("webdav", vaultId)
    val plain = decryptDeviceEnvelope(envelope, alias)
    try {
      val obj = JSONObject(ByteEncoding.decodeUtf8Strict(plain))
      return WebDavSecrets(
        vaultPassword = optionalString(obj, "vaultPassword"),
        remoteKeyPassword = optionalString(obj, "remoteKeyPassword"),
      )
    } catch (t: Throwable) {
      throw SealedPayloadValidationException("WebDAV 凭据封包明文无效：${t.message}")
    } finally {
      plain.fill(0)
    }
  }

  fun loadRemoteKeyFile(vaultId: String): ByteArray? {
    val envelope = readEnvelope("sealed/$vaultId.rkey.json") ?: return null
    val alias = KeystoreAliasPolicy.deviceAlias("rkey", vaultId)
    val plain = decryptDeviceEnvelope(envelope, alias)
    try {
      // 旧 saveSealedRemoteKeyFile 先把密钥文件字节 Base64 编码后交给 sealDeviceSecret，
      // 而 sealDeviceSecret 在加密前已 Base64.decode；因此 GCM 明文就是原始 keyFileBytes。
      // 零字节密钥文件同样合法，直接保留空字节数组而不是做 UTF-8/Base64 二次解码。
      return plain.copyOf()
    } catch (t: Throwable) {
      throw SealedPayloadValidationException("远程密钥封包明文无效：${t.message}", t)
    } finally {
      plain.fill(0)
    }
  }

  private fun readEnvelope(path: String): KeystoreEnvelope? {
    val bytes = store.readBytes(path) ?: return null
    return try {
      KeystoreEnvelope.parse(bytes)
    } catch (t: Throwable) {
      throw SealedPayloadFormatException("$path 信封损坏：${t.message}", t)
    }
  }

  private fun decryptEnvelope(envelope: KeystoreEnvelope, fullAlias: String, useAad: Boolean): ByteArray {
    val iv = envelope.ivBytes()
    val ciphertext = envelope.ciphertextBytes()
    return decryptor.decrypt(fullAlias, iv, ciphertext, useAad)
  }

  private fun decryptDeviceEnvelope(envelope: KeystoreEnvelope, fullAlias: String): ByteArray {
    val iv = envelope.ivBytes()
    val ciphertext = envelope.ciphertextBytes()
    return try {
      decryptor.decrypt(fullAlias, iv, ciphertext, useAad = true)
    } catch (_: Exception) {
      // 旧 v1 设备封包无 AAD；或个别 OEM 芯片 AAD 差异，兼容透明回退
      decryptor.decrypt(fullAlias, iv, ciphertext, useAad = false)
    }
  }

  companion object {
    fun parseBiometricSecret(obj: JSONObject): BiometricUnlockSecret {
      if (!obj.has("password")) throw SealedPayloadValidationException("BiometricUnlockSecret 缺少 password 字段")
      val password = when (val raw = obj.opt("password")) {
        null, JSONObject.NULL -> null
        is String -> raw
        else -> throw SealedPayloadValidationException("password 必须为字符串或 null")
      }
      val keyFileBytes = decodeOptionalBase64(obj, "keyFileB64")
      val cachedKey = decodeOptionalBase64(obj, "cachedTransformedKeyB64")
      if (cachedKey != null && cachedKey.size != 32) {
        cachedKey.fill(0)
        throw SealedPayloadValidationException("cachedTransformedKeyB64 必须为 32 字节")
      }
      val fingerprint = optionalString(obj, "cachedKdfFingerprint")
      return BiometricUnlockSecret(
        password = password,
        keyFileBytes = keyFileBytes,
        webdavPassword = optionalString(obj, "webdavPassword"),
        remoteKeyWebdavPassword = optionalString(obj, "remoteKeyWebdavPassword"),
        cachedKdfFingerprint = fingerprint,
        cachedTransformedKey = cachedKey,
      )
    }

    fun encodeBiometricSecretJson(secret: BiometricUnlockSecret): String {
      val obj = JSONObject()
      obj.put("password", secret.password ?: JSONObject.NULL)
      secret.keyFileBytes?.let { obj.put("keyFileB64", ByteEncoding.base64Encode(it)) }
      secret.webdavPassword?.let { obj.put("webdavPassword", it) }
      secret.remoteKeyWebdavPassword?.let { obj.put("remoteKeyWebdavPassword", it) }
      secret.cachedKdfFingerprint?.let { obj.put("cachedKdfFingerprint", it) }
      secret.cachedTransformedKey?.let { obj.put("cachedTransformedKeyB64", ByteEncoding.base64Encode(it)) }
      return obj.toString()
    }

    private fun optionalString(obj: JSONObject, key: String): String? {
      if (!obj.has(key) || obj.isNull(key)) return null
      val raw = obj.opt(key)
      if (raw !is String) throw SealedPayloadValidationException("$key 必须为字符串")
      return raw
    }

    private fun decodeOptionalBase64(obj: JSONObject, key: String): ByteArray? {
      val text = optionalString(obj, key) ?: return null
      if (text.isEmpty()) return null
      return try {
        ByteEncoding.base64Decode(text)
      } catch (t: Throwable) {
        throw SealedPayloadValidationException("$key 不是合法 Base64", t)
      }
    }
  }
}
