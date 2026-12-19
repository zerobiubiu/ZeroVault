package com.zerovault.app.security

import com.zerovault.app.core.ByteEncoding
import com.zerovault.app.storage.PrivateFileStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SealedVaultStoreTest {
  private val tempDirs = mutableListOf<File>()
  private val iv = ByteArray(12) { (it + 1).toByte() }
  private val cipher = ByteArray(32) { (it * 3 + 5).toByte() }

  private fun newStore(): PrivateFileStore {
    val dir = Files.createTempDirectory("zv-sealed-test").toFile()
    tempDirs.add(dir)
    return PrivateFileStore(dir)
  }

  @After
  fun cleanup() {
    tempDirs.forEach { it.deleteRecursively() }
  }

  private fun envelopeBytes(
    keyAlias: String? = null,
    strongBox: Boolean? = null,
    version: Int? = null,
  ): ByteArray {
    val obj = JSONObject().apply {
      put("ivB64", ByteEncoding.base64Encode(iv))
      put("ciphertextB64", ByteEncoding.base64Encode(cipher))
      if (strongBox != null) put("strongBox", strongBox)
      if (keyAlias != null) put("keyAlias", keyAlias)
      if (version != null) put("version", version)
    }
    return obj.toString().toByteArray(Charsets.UTF_8)
  }

  @Test
  fun aliasPolicyPreservesLegacySanitizeAndCleansAllVersions() {
    assertEquals("zv_bio_vault_abc", KeystoreAliasPolicy.legacyBiometricAlias("abc"))
    assertFalse(KeystoreAliasPolicy.isVersionedAadAlias("zv_bio_vault_v1"))
    assertTrue(KeystoreAliasPolicy.isVersionedAadAlias("zv_bio_vault_abc_v1700000000000"))
    assertEquals("zv_bio_vault_abc", KeystoreAliasPolicy.baseBiometricAlias("zv_bio_vault_abc_v1700000000000"))
    assertEquals("zv_dev_webdav_abc", KeystoreAliasPolicy.deviceAlias("webdav", "abc"))
    assertEquals("zv_dev_rkey_abc", KeystoreAliasPolicy.deviceAlias("rkey", "abc"))

    val sanitized = KeystoreAliasPolicy.sanitizeAlias("zv_bio_", "vault_a/b")
    assertTrue(sanitized.startsWith("zv_bio_vault_a_b_"))
    assertEquals(8, sanitized.substringAfterLast('_').length)
    // 同一输入结果稳定；纯合法输入不追加 hash
    assertEquals(sanitized, KeystoreAliasPolicy.sanitizeAlias("zv_bio_", "vault_a/b"))
    assertEquals("zv_bio_vault_a.b-c_d", KeystoreAliasPolicy.sanitizeAlias("zv_bio_", "vault_a.b-c_d"))

    val existing = listOf(
      "zv_bio_vault_abc",
      "zv_bio_vault_abc_v1700000000000",
      "zv_bio_vault_abc_v1799999999999",
      "zv_bio_vault_other",
    )
    assertEquals(
      setOf("zv_bio_vault_abc", "zv_bio_vault_abc_v1700000000000", "zv_bio_vault_abc_v1799999999999"),
      KeystoreAliasPolicy.matchingBiometricAliases("zv_bio_vault_abc_v1700000000000", existing).toSet(),
    )
    assertEquals(
      listOf("zv_dev_webdav_abc"),
      KeystoreAliasPolicy.matchingDeviceAliases("webdav_abc", listOf("zv_dev_webdav_abc", "zv_dev_rkey_abc")),
    )
  }

  @Test
  fun envelopeRoundTripAndValidation() {
    val v1 = KeystoreEnvelope(
      ivB64 = ByteEncoding.base64Encode(iv),
      ciphertextB64 = ByteEncoding.base64Encode(cipher),
      strongBox = false,
      keyAlias = null,
      version = 1,
    )
    val parsed = KeystoreEnvelope.parse(v1.toJsonBytes())
    assertEquals(v1.ivB64, parsed.ivB64)
    assertEquals(v1.ciphertextB64, parsed.ciphertextB64)
    assertEquals(false, parsed.strongBox)
    assertNull(parsed.keyAlias)
    assertEquals(1, parsed.version)
    assertArrayEquals(iv, parsed.ivBytes())

    val v2 = KeystoreEnvelope.parse(envelopeBytes("zv_bio_vault_x_v1700000000000", true, 2))
    assertEquals("zv_bio_vault_x_v1700000000000", v2.keyAlias)
    assertEquals(true, v2.strongBox)
    assertEquals(2, v2.version)

    for (bad in listOf(
      "{}".toByteArray(),
      """{"ivB64":"AA==","ciphertextB64":"AA=="}""".toByteArray(), // IV 非 12 字节
      """{"ivB64":"not-base64","ciphertextB64":"AA=="}""".toByteArray(),
      """{"ivB64":"${ByteEncoding.base64Encode(iv)}","ciphertextB64":""}""".toByteArray(),
    )) {
      try {
        KeystoreEnvelope.parse(bad)
        fail("非法信封必须拒绝：${String(bad)}")
      } catch (_: SealedPayloadFormatException) {
        // 预期
      }
    }
  }

  @Test
  fun readsLegacyV1BiometricEnvelopeWithoutAadAndV2WithAad() {
    val store = newStore()
    val keyFile = byteArrayOf(1, 2, 3, 4)
    val cachedKey = ByteArray(32) { (it + 7).toByte() }
    val v1Secret = BiometricUnlockSecret(
      password = "",
      keyFileBytes = keyFile,
      webdavPassword = "wd-pass",
      remoteKeyWebdavPassword = "rk-pass",
      cachedKdfFingerprint = "f".repeat(64),
      cachedTransformedKey = cachedKey,
    )
    val v1Plain = SealedVaultStore.encodeBiometricSecretJson(v1Secret).toByteArray(Charsets.UTF_8)
    val v2Secret = BiometricUnlockSecret(password = null)
    val v2Plain = SealedVaultStore.encodeBiometricSecretJson(v2Secret).toByteArray(Charsets.UTF_8)

    store.writeAtomic("sealed/v1.bio.json", envelopeBytes(version = 1))
    store.writeAtomic(
      "sealed/v2.bio.json",
      envelopeBytes("zv_bio_vault_v2_v1700000000000", strongBox = true, version = 2),
    )

    val calls = mutableListOf<Triple<String, Boolean, String>>()
    val decryptor = KeystoreSecretDecryptor { alias, actualIv, actualCipher, useAad ->
      assertArrayEquals(iv, actualIv)
      assertArrayEquals(cipher, actualCipher)
      calls.add(Triple(alias, useAad, alias))
      if (alias == "zv_bio_vault_v1") v1Plain else v2Plain
    }
    val sealed = SealedVaultStore(store, decryptor)

    val loadedV1 = sealed.loadBiometricSecret("v1")
    assertEquals("", loadedV1.password)
    assertArrayEquals(keyFile, loadedV1.keyFileBytes)
    assertEquals("wd-pass", loadedV1.webdavPassword)
    assertEquals("rk-pass", loadedV1.remoteKeyWebdavPassword)
    assertEquals("f".repeat(64), loadedV1.cachedKdfFingerprint)
    assertArrayEquals(cachedKey, loadedV1.cachedTransformedKey)
    assertEquals("zv_bio_vault_v1", calls[0].first)
    assertFalse(calls[0].second)

    val loadedV2 = sealed.loadBiometricSecret("v2")
    assertNull(loadedV2.password)
    assertEquals("zv_bio_vault_v2_v1700000000000", calls[1].first)
    assertTrue(calls[1].second)

    try {
      sealed.loadBiometricSecret("missing")
      fail("缺失 bio 封包应按旧语义抛错")
    } catch (_: SealedStoreNotFoundException) {
      // 预期
    }
  }

  @Test
  fun readsDeviceWebDavAndRemoteKeyEnvelopesWithLegacyAadFallback() {
    val store = newStore()
    store.writeAtomic("sealed/vault1.webdav.json", envelopeBytes(version = 2))
    store.writeAtomic("sealed/vault1.rkey.json", envelopeBytes(version = 2))

    val keyBytes = ByteArray(32) { (it * 5).toByte() }
    val webdavPlain = """{"vaultPassword":"vault-pass","remoteKeyPassword":"key-pass"}""".toByteArray()
    val rkeyPlain = keyBytes.copyOf()
    val webdavAliases = mutableListOf<Pair<String, Boolean>>()
    val decryptor = KeystoreSecretDecryptor { alias, _, _, useAad ->
      if (alias.contains("webdav")) {
        webdavAliases.add(alias to useAad)
        // 模拟旧 v1 设备封包无 AAD：首次 AAD 解封必须失败并触发透明回退
        if (useAad) throw IllegalStateException("v1 no-aad envelope")
        webdavPlain
      } else {
        assertEquals("zv_dev_rkey_vault1", alias)
        assertTrue(useAad)
        rkeyPlain
      }
    }
    val sealed = SealedVaultStore(store, decryptor)
    val webdav = sealed.loadWebDavSecrets("vault1")
    assertNotNull(webdav)
    assertEquals("vault-pass", webdav!!.vaultPassword)
    assertEquals("key-pass", webdav.remoteKeyPassword)
    assertEquals(listOf("zv_dev_webdav_vault1" to true, "zv_dev_webdav_vault1" to false), webdavAliases)

    val remoteKey = sealed.loadRemoteKeyFile("vault1")
    assertArrayEquals(keyBytes, remoteKey)

    assertNull(sealed.loadWebDavSecrets("missing-vault"))
    assertNull(sealed.loadRemoteKeyFile("missing-vault"))
  }
}
