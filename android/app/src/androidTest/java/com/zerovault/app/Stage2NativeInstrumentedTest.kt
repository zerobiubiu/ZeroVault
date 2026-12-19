package com.zerovault.app

import android.app.Activity
import android.app.assist.AssistStructure
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.widget.Button
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.zerovault.app.autofill.AutofillAuthActivity
import com.zerovault.app.autofill.AutofillFillEntry
import com.zerovault.app.autofill.ZeroVaultAutofillService
import com.zerovault.app.core.ByteEncoding
import com.zerovault.app.core.NativeCoreProvider
import com.zerovault.app.core.VaultSessionRepository
import com.zerovault.app.core.VaultUnlockCredentials
import com.zerovault.app.security.KeystoreAliasPolicy
import com.zerovault.app.security.KeystoreEnvelope
import com.zerovault.app.security.KeystoreVaultManager
import com.zerovault.app.security.SealedVaultStore
import com.zerovault.app.storage.AndroidClipboardPort
import com.zerovault.app.storage.ContentResolverSafBackend
import com.zerovault.app.storage.PrivateFileStore
import com.zerovault.app.storage.ProfileStoreV1
import com.zerovault.app.storage.SafDocumentStore
import com.zerovault.app.storage.SettingsStoreV1
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.vault_ffi.FfiCipher
import uniffi.vault_ffi.FfiCreateOptions
import uniffi.vault_ffi.FfiKdbxVersion
import uniffi.vault_ffi.FfiKdfType
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 阶段 2 设备侧 PoC 验证：
 * 1) 旧版 profiles/settings/sealed 信封与 AndroidKeystore v1(无 AAD)/v2(带 AAD) 原位读取；
 * 2) 真实 Android 运行时 UniFFI 解锁、按需字段与锁库；
 * 3) 锁态 AutofillAuthActivity 使用原生 View 解锁且不启动 MainActivity/RN。
 */
@RunWith(AndroidJUnit4::class)
class Stage2NativeInstrumentedTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val suffix = System.nanoTime().toString()

  @Test
  fun legacyProfilesSettingsAndSealedKeystoreEnvelopesReadInPlace() {
    val root = File(context.cacheDir, "stage2-legacy-$suffix")
    val store = PrivateFileStore(root)
    val profilesV0 = """
      [{"id":"stage2id","name":"Stage 2 Legacy","sourceKind":"local-saf","isDefault":true,"lastPasswordMode":"password","keyFileSource":{"type":"none"}}]
    """.trimIndent().toByteArray()
    store.writeAtomic("profiles.json", profilesV0)
    val profiles = ProfileStoreV1(store)
    assertEquals(0, profiles.loadProfiles().schemaVersion)
    val migrated = profiles.migrateToV1(clockMs = 1000L)
    assertTrue(migrated.migrated)
    assertTrue(store.exists("profiles.json.bak.v0.1000"))
    assertEquals(1, profiles.loadProfiles().schemaVersion)

    val settingsV0 = """{"autoLockTimeoutMs":300000,"customTrustedBrowsers":["com.example.legacy"]}""".toByteArray()
    store.writeAtomic("settings.json", settingsV0)
    val settings = SettingsStoreV1(store)
    val settingsMigrated = settings.migrateToV1(clockMs = 2000L)
    assertTrue(settingsMigrated.migrated)
    assertTrue(store.exists("settings.json.bak.v0.2000"))
    val settingsConfig = settings.trustedBrowsersConfig(settings.loadSettings())
    assertTrue(settingsConfig.fingerprints.isEmpty())
    assertEquals(setOf("com.example.legacy"), settingsConfig.pendingPackages)

    // 真实 AndroidKeystore v2 设备封包读取（KeystoreVaultManager 加密 → SealedVaultStore 解密）
    val manager = KeystoreVaultManager(context)
    val vaultId = "stage2v2${suffix.takeLast(6)}"
    val webdavSecret = """{"vaultPassword":"real-keystore-pass","remoteKeyPassword":"rk-pass"}""".toByteArray()
    val envelopeV2 = manager.sealDevicePayload("webdav_$vaultId", webdavSecret)
    store.writeAtomic("sealed/$vaultId.webdav.json", envelopeV2.toJsonBytes())
    val sealed = SealedVaultStore(store, manager)
    val loaded = sealed.loadWebDavSecrets(vaultId)
    assertNotNull(loaded)
    assertEquals("real-keystore-pass", loaded!!.vaultPassword)
    assertEquals("rk-pass", loaded.remoteKeyPassword)
    manager.deleteKey("webdav_$vaultId", biometric = false)
    assertFalse(manager.hasKey("webdav_$vaultId", biometric = false))

    // 真实 AndroidKeystore v1 设备封包（无 AAD）原位读取回退兼容
    val legacyId = "stage2v1${suffix.takeLast(6)}"
    val legacyAlias = KeystoreAliasPolicy.deviceAlias("webdav", legacyId)
    val legacyKey = createLegacyDeviceKey(legacyAlias)
    val legacyPlain = """{"vaultPassword":"legacy-v1-pass"}""".toByteArray()
    val legacyCipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, legacyKey) }
    val legacyIv = legacyCipher.iv
    val legacyCt = legacyCipher.doFinal(legacyPlain)
    val legacyEnvelope = KeystoreEnvelope(
      ivB64 = Base64.encodeToString(legacyIv, Base64.NO_WRAP),
      ciphertextB64 = Base64.encodeToString(legacyCt, Base64.NO_WRAP),
      version = 1,
    )
    store.writeAtomic("sealed/$legacyId.webdav.json", legacyEnvelope.toJsonBytes())
    val legacyLoaded = sealed.loadWebDavSecrets(legacyId)
    assertNotNull(legacyLoaded)
    assertEquals("legacy-v1-pass", legacyLoaded!!.vaultPassword)
    manager.deleteKey("webdav_$legacyId", biometric = false)
    root.deleteRecursively()
  }

  private fun createLegacyDeviceKey(fullAlias: String): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    if (ks.containsAlias(fullAlias)) ks.deleteEntry(fullAlias)
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    gen.init(
      KeyGenParameterSpec.Builder(fullAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build(),
    )
    return gen.generateKey()
  }

  @Test
  fun safContentResolverStreamsExternalDocumentWithBackupAndChunking() {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, "zv-stage2-$suffix.bin")
      put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
      put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    assertNotNull("模拟器 MediaStore 必须可创建测试文档", uri)
    try {
      val oldBytes = "OLD-SAF-DOCUMENT".toByteArray()
      resolver.openOutputStream(uri!!)!!.use { it.write(oldBytes) }
      val store = PrivateFileStore(File(context.cacheDir, "saf-uri-$suffix"))
      val saf = SafDocumentStore(store, ContentResolverSafBackend(context))

      val chunkSizes = mutableListOf<Int>()
      val streamedOld = java.io.ByteArrayOutputStream()
      saf.streamExternalChunks(uri.toString()) { chunk, len ->
        chunkSizes.add(len)
        streamedOld.write(chunk, 0, len)
      }
      assertEquals(oldBytes.toList(), streamedOld.toByteArray().toList())
      assertTrue(chunkSizes.all { it <= SafDocumentStore.CHUNK_SIZE })

      val newBytes = ByteArray(150_000) { (it * 17 + 3).toByte() }
      saf.writeExternalStream(uri.toString()) { it.write(newBytes) }
      val backup = store.readBytes(saf.backupPathForUri(uri.toString()))!!
      assertEquals(oldBytes.toList(), backup.toList())
      val readBack = java.io.ByteArrayOutputStream()
      val total = saf.streamExternalChunks(uri.toString()) { chunk, len -> readBack.write(chunk, 0, len) }
      assertEquals(newBytes.size.toLong(), total)
      assertEquals(newBytes.toList(), readBack.toByteArray().toList())
    } finally {
      try {
        resolver.delete(uri!!, null, null)
      } catch (_: Throwable) {
        // 清理测试文档失败不影响验证
      }
    }
  }

  @Test
  fun nativeRepositoryUnlocksPrivateVaultAndLocksOnDevice() {
    runBlocking {
    val root = File(context.cacheDir, "stage2-repo-$suffix")
    val repository = VaultSessionRepository(root)
    val creds = VaultUnlockCredentials("stage2-device-password", null)
    repository.createSession(
      creds,
      FfiCreateOptions(
        name = "Stage2 Device Vault",
        description = "instrumented",
        version = FfiKdbxVersion.KDBX41,
        cipher = FfiCipher.AES256_CBC,
        kdf = FfiKdfType.AES_KDF,
        kdfIterations = null,
        kdfMemoryKib = null,
        kdfParallelism = null,
        aesRounds = 1000uL,
      ),
    )
    val receipt = repository.saveToPrivate("vaults/stage2-device.kdbx")
    assertTrue(receipt.bytesWritten > 0uL)
    repository.lock()
    assertTrue(repository.isLocked())

    val fresh = VaultSessionRepository(root)
    fresh.unlockPrivate("vaults/stage2-device.kdbx", creds)
    assertEquals("Stage2 Device Vault", fresh.vaultInfo().name)
    fresh.lock()
    try {
      fresh.listEntries(false)
      throw AssertionError("锁库后访问必须失败")
    } catch (_: Exception) {
      // 预期 VaultLockedException
    }
    root.deleteRecursively()
    }
  }

  @Test
  fun nativeAutofillBuildsDatasetFromOnDemandEntry() {
    val username = EditText(context)
    val password = EditText(context)
    val usernameId = AutofillId.create(username, 0)
    val passwordId = AutofillId.create(password, 0)
    val form = ZeroVaultAutofillService.ParsedForm(
      packageName = "com.example.synthetic.app",
      webDomain = null,
      webScheme = null,
      crossOriginConflict = false,
      usernameIds = mutableListOf(usernameId),
      passwordIds = mutableListOf(passwordId),
      otpIds = mutableListOf(),
    )
    val dataset = ZeroVaultAutofillService.buildDatasetForEntry(
      context,
      form,
      AutofillFillEntry(
        id = "entry-1",
        title = "Synthetic Entry",
        username = "demo-user",
        password = "demo-password",
        url = "https://example.test",
        totpCode = null,
      ),
    )
    assertNotNull("已解锁后必须能构建原生 Dataset 回填", dataset)
  }

  @Test
  fun nativeAutofillAuthActivityUnlocksWithoutStartingRnMainActivity() {
    val root = File(context.cacheDir, "stage2-autofill-ui-$suffix")
    root.deleteRecursively()
    val realProfiles = File(context.filesDir, "zerovault/profiles.json")
    val realProfilesBefore = if (realProfiles.exists()) realProfiles.readBytes() else null
    val store = PrivateFileStore(root)
    val vaultId = "stage2ui${suffix.takeLast(6)}"
    val profileArray = JSONArray().put(
      JSONObject().apply {
        put("id", vaultId)
        put("name", "Stage2 Native UI Vault")
        put("sourceKind", "local-saf")
        put("isDefault", true)
        put("lastPasswordMode", "password")
        put("keyFileSource", JSONObject().put("kind", "none"))
      },
    )
    store.writeAtomic("profiles.json", profileArray.toString().toByteArray())

    val repository = VaultSessionRepository(root)
    runBlocking {
      repository.createSession(
        VaultUnlockCredentials("stage2-ui-password", null),
        FfiCreateOptions(
          name = "Stage2 Native UI Vault",
          description = "ui-test",
          version = FfiKdbxVersion.KDBX41,
          cipher = FfiCipher.AES256_CBC,
          kdf = FfiKdfType.AES_KDF,
          kdfIterations = null,
          kdfMemoryKib = null,
          kdfParallelism = null,
          aesRounds = 1000uL,
        ),
      )
      repository.saveToPrivate("vaults/$vaultId.kdbx")
      repository.lock()
    }
    NativeCoreProvider.resetForTests(repository)

    val scenario = ActivityScenario.launch(AutofillAuthActivity::class.java)
    try {
      scenario.onActivity { activity ->
        val passwordField = findViews(activity.window.decorView, EditText::class.java).firstOrNull()
        assertNotNull("原生解锁页必须包含密码输入框", passwordField)
        val unlockButton = findViews(activity.window.decorView, Button::class.java)
          .firstOrNull { it.text.toString() == "解锁并填充" }
        assertNotNull("原生解锁页必须包含解锁按钮", unlockButton)
        passwordField!!.setText("stage2-ui-password")
        unlockButton!!.performClick()
      }
      val deadline = System.currentTimeMillis() + 15_000
      while (repository.isLocked() && System.currentTimeMillis() < deadline) {
        Thread.sleep(50)
      }
      assertFalse("原生 Activity 应完成 Rust 会话解锁", repository.isLocked())
      // 确认没有启动 React Native MainActivity
      val resumed = ArrayList<Activity>()
      InstrumentationRegistry.getInstrumentation().runOnMainSync {
        resumed.addAll(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED))
        resumed.addAll(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.STARTED))
      }
      assertFalse(
        "锁态 Autofill 原生解锁不得启动 MainActivity",
        resumed.any { it is MainActivity },
      )
    } finally {
      try {
        scenario.close()
      } catch (_: Throwable) {
        // Activity 可能已因无表单自动结束
      }
      repository.lock()
      NativeCoreProvider.resetForTests(null)
      root.deleteRecursively()
      val realProfilesAfter = if (realProfiles.exists()) realProfiles.readBytes() else null
      assertTrue(
        "仪器化测试不得改动真实 profiles.json",
        realProfilesBefore.contentEquals(realProfilesAfter),
      )
    }
  }

  @Test
  fun androidClipboardPortMarksSensitiveAndClearsInForegroundActivity() {
    val scenario = ActivityScenario.launch(ClipboardProbeActivity::class.java)
    try {
      Thread.sleep(300)
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      scenario.onActivity { activity ->
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val port = AndroidClipboardPort(activity)
        port.setSensitive("SYNTHETIC-CLIPBOARD-SECRET", "ZeroVault")
        val clip = clipboard.primaryClip
        assertNotNull("敏感复制后剪贴板应有内容", clip)
        assertEquals("SYNTHETIC-CLIPBOARD-SECRET", clip!!.getItemAt(0).text.toString())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          assertEquals(
            "API 33+ 必须设置 EXTRA_IS_SENSITIVE",
            true,
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false),
          )
        }
        port.clear()
        val after = clipboard.primaryClip
        assertTrue(
          "清除后剪贴板应为空或空文本",
          after == null || after.itemCount == 0 || after.getItemAt(0).text.isNullOrEmpty(),
        )
      }
    } finally {
      scenario.close()
    }
  }

  private fun <T : View> findViews(root: View, clazz: Class<T>): List<T> {
    val result = ArrayList<T>()
    fun walk(view: View) {
      if (clazz.isInstance(view)) {
        val cast = clazz.cast(view)
        if (cast != null) result.add(cast)
      }
      if (view is ViewGroup) {
        for (i in 0 until view.childCount) walk(view.getChildAt(i))
      }
    }
    walk(root)
    return result
  }
}
