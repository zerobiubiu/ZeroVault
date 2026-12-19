package com.zerovault.app.storage

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProfileStoreV1Test {
  private val tempDirs = mutableListOf<File>()

  private fun newStore(): Pair<PrivateFileStore, File> {
    val dir = Files.createTempDirectory("zv-profile-test").toFile()
    tempDirs.add(dir)
    return PrivateFileStore(dir) to dir
  }

  @After
  fun cleanup() {
    tempDirs.forEach { it.deleteRecursively() }
  }

  @Test
  fun readsLegacyArrayAndMigratesWithBackupAndIdempotency() {
    val (store, dir) = newStore()
    val legacy = """
      [
        {"id":"id-main","name":"Primary Vault","sourceKind":"local-saf","isDefault":true,"lastPasswordMode":"password","keyFileSource":{"kind":"none"}},
        {"id":"id-second","name":"Second Vault","sourceKind":"webdav","lastPasswordMode":"empty-password","keyFileSource":{"kind":"none"},"unknownFutureField":{"a":1}}
      ]
    """.trimIndent().toByteArray()
    store.writeAtomic("profiles.json", legacy)

    val manager = ProfileStoreV1(store)
    val loaded = manager.loadProfiles()
    assertEquals(0, loaded.schemaVersion)
    assertEquals(2, loaded.profiles.size)
    assertEquals("id-main", manager.defaultProfile()?.getString("id"))

    val report = manager.migrateToV1(clockMs = 123456789L)
    assertTrue(report.migrated)
    assertEquals("profiles.json.bak.v0.123456789", report.backupPath)
    assertEquals(legacy.toList(), File(dir, "profiles.json.bak.v0.123456789").readBytes().toList())

    val migratedText = File(dir, "profiles.json").readText()
    val envelope = JSONObject(migratedText)
    assertEquals(1, envelope.getInt("schemaVersion"))
    assertEquals(2, envelope.getJSONArray("profiles").length())
    assertTrue(migratedText.contains("unknownFutureField"))

    val reloaded = manager.loadProfiles()
    assertEquals(1, reloaded.schemaVersion)
    assertEquals(2, reloaded.profiles.size)
    val secondReport = manager.migrateToV1(clockMs = 111L)
    assertFalse(secondReport.migrated)
    assertNull(secondReport.backupPath)
  }

  @Test
  fun corruptProfilesQuarantinedAndNeverSilentlyEmpty() {
    val (store, dir) = newStore()
    val corrupt = "{this is not json".toByteArray()
    store.writeAtomic("profiles.json", corrupt)
    val manager = ProfileStoreV1(store)
    try {
      manager.loadProfiles()
      fail("损坏 profiles.json 必须抛错而不是返回空数组")
    } catch (e: StoreCorruptionException) {
      assertNotNull(e.quarantinePath)
      val quarantined = File(dir, e.quarantinePath!!)
      assertTrue(quarantined.exists())
      assertEquals(corrupt.toList(), quarantined.readBytes().toList())
      assertEquals(corrupt.toList(), File(dir, "profiles.json").readBytes().toList())
    }
  }

  @Test
  fun futureSchemaVersionFailsClosedWithoutOverwrite() {
    val (store, dir) = newStore()
    val future = """{"schemaVersion":2,"profiles":[]}""".toByteArray()
    store.writeAtomic("profiles.json", future)
    val manager = ProfileStoreV1(store)
    try {
      manager.loadProfiles()
      fail("未来版本 schemaVersion 必须拒绝")
    } catch (_: UnsupportedSchemaVersionException) {
      // 预期
    }
    assertEquals(future.toList(), File(dir, "profiles.json").readBytes().toList())
  }

  @Test
  fun privateFileStoreRejectsTraversalAndAbsolutePaths() {
    val (store, _) = newStore()
    for (bad in listOf("../escape.json", "/etc/passwd", "a/../../b", "", "C:\\Windows\\x")) {
      try {
        store.resolve(bad)
        fail("非法路径必须被拒绝：$bad")
      } catch (_: IllegalArgumentException) {
        // 预期
      }
    }
    store.writeAtomic("nested/file.txt", "ok".toByteArray())
    assertEquals("ok", store.readBytes("nested/file.txt")?.let { String(it) })
  }

  @Test
  fun settingsLegacyTrustedBrowsersBecomePendingAndFingerprintSettingsOnlyTrustExactSignature() {
    val (store, dir) = newStore()
    val legacy = """
      {
        "autoLockTimeoutMs": 300000,
        "lockOnScreenOff": true,
        "customTrustedBrowsers": ["com.example.legacy", "com.example.second"],
        "clipboardClearMs": 30000
      }
    """.trimIndent().toByteArray()
    store.writeAtomic("settings.json", legacy)
    val settings = SettingsStoreV1(store)
    val loaded = settings.loadSettings()
    assertEquals(0, loaded.schemaVersion)
    val before = settings.trustedBrowsersConfig(loaded)
    assertTrue(before.fingerprints.isEmpty())
    assertEquals(setOf("com.example.legacy", "com.example.second"), before.pendingPackages)

    val report = settings.migrateToV1(clockMs = 42L)
    assertTrue(report.migrated)
    assertEquals("settings.json.bak.v0.42", report.backupPath)
    assertEquals(legacy.toList(), File(dir, "settings.json.bak.v0.42").readBytes().toList())
    val migratedObj = JSONObject(File(dir, "settings.json").readText())
    assertEquals(1, migratedObj.getInt("schemaVersion"))
    assertFalse(migratedObj.has("customTrustedBrowsers"))
    val pending = migratedObj.getJSONObject("pendingTrustedBrowserConfirmations")
    assertEquals("待重新确认签名", pending.getString("com.example.legacy"))
    assertEquals("待重新确认签名", pending.getString("com.example.second"))

    val reloaded = settings.loadSettings()
    val config = settings.trustedBrowsersConfig(reloaded)
    assertTrue(config.fingerprints.isEmpty())
    assertEquals(setOf("com.example.legacy", "com.example.second"), config.pendingPackages)

    val digest = "a".repeat(64)
    val v1 = JSONObject().apply {
      put("schemaVersion", 1)
      put("trustedBrowserFingerprints", JSONObject().apply { put("com.example.custom", JSONArray().put(digest)) })
    }
    store.writeAtomic("settings.json", v1.toString().toByteArray())
    val fpConfig = settings.trustedBrowsersConfig(settings.loadSettings())
    assertEquals(setOf(digest), fpConfig.fingerprints["com.example.custom"])
    assertTrue(fpConfig.pendingPackages.isEmpty())
  }

  @Test
  fun settingsCorruptionAndInvalidTypesFailClosed() {
    val (store, dir) = newStore()
    val corrupt = "not-json".toByteArray()
    store.writeAtomic("settings.json", corrupt)
    val settings = SettingsStoreV1(store)
    try {
      settings.loadSettings()
      fail("损坏 settings.json 必须抛错")
    } catch (e: StoreCorruptionException) {
      assertNotNull(e.quarantinePath)
      assertEquals(corrupt.toList(), File(dir, e.quarantinePath!!).readBytes().toList())
    }

    val invalid = JSONObject().apply {
      put("schemaVersion", 1)
      put("autoLockTimeoutMs", 12345)
    }
    store.writeAtomic("settings.json", invalid.toString().toByteArray())
    try {
      settings.loadSettings()
      fail("非法 autoLockTimeoutMs 必须拒绝")
    } catch (_: SettingsValidationException) {
      // 预期
    }

    val future = JSONObject().apply { put("schemaVersion", 2) }
    store.writeAtomic("settings.json", future.toString().toByteArray())
    try {
      settings.loadSettings()
      fail("未来 schemaVersion 必须拒绝")
    } catch (_: UnsupportedSchemaVersionException) {
      // 预期
    }
  }
}
