package com.zerovault.app.autofill

import com.zerovault.app.core.ByteEncoding
import com.zerovault.app.core.VaultSessionRepository
import com.zerovault.app.core.VaultUnlockCredentials
import com.zerovault.app.storage.PrivateFileStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AutofillStage2Test {
  private val tempDirs = mutableListOf<File>()

  private fun fixtureDir(): File =
    File(File(System.getProperty("zerovault.repo.root") ?: "../.."), "rust/vault-core/tests/fixtures/kdbx")

  private fun newTempRoot(): File {
    val dir = Files.createTempDirectory("zv-autofill-test").toFile()
    tempDirs.add(dir)
    return dir
  }

  private fun prepareF01(root: File): Pair<String, ByteArray> {
    val fixtures = fixtureDir()
    val keyFile = File(fixtures, "synthetic-f01-keyfile-v2.keyx").readBytes()
    val target = File(root, "vaults/f01.kdbx")
    target.parentFile?.mkdirs()
    File(fixtures, "synthetic-f01-kdbx41-aes-argon2id-full.kdbx").copyTo(target, overwrite = true)
    return "vaults/f01.kdbx" to keyFile
  }

  private fun f01Creds(keyFile: ByteArray) = VaultUnlockCredentials(
    "SYNTHETIC-TEST-ONLY-F01-MASTER-PASSWORD",
    keyFile,
  )

  @After
  fun cleanup() {
    AutofillSecurityMatcher.setTrustedBrowserFingerprints(emptyMap())
    AutofillSecurityMatcher.setPendingTrustedBrowsers(emptyList())
    tempDirs.forEach { it.deleteRecursively() }
  }

  @Test
  fun builtInFingerprintsAreAllValidSha256AndCustomBrowsersAreFailClosed() {
    val all = AutofillSecurityMatcher.allBuiltInFingerprints()
    assertTrue(all.isNotEmpty())
    for ((pkg, digests) in all) {
      assertTrue("包名不应为空", pkg.isNotBlank())
      assertTrue("每个内置浏览器至少一枚有效指纹", digests.isNotEmpty())
      for (digest in digests) {
        assertTrue("异常指纹（$pkg=$digest）应被清理", ByteEncoding.isSha256Hex(digest))
      }
    }
    assertFalse(all["com.android.chrome"]!!.contains("38918a453d07199354f8b19af05ec6562ced5788"))

    val chromeDigest = all["com.android.chrome"]!!.first()
    assertTrue(AutofillSecurityMatcher.isPackageSignatureTrusted("com.android.chrome", listOf(chromeDigest)))
    assertFalse(AutofillSecurityMatcher.isPackageSignatureTrusted("com.android.chrome", listOf("b".repeat(64))))

    // 旧包名列表仅标记待重新确认签名，不自动放行
    @Suppress("DEPRECATION")
    AutofillSecurityMatcher.setCustomTrustedBrowsers(listOf("com.example.legacy"))
    assertTrue(AutofillSecurityMatcher.pendingTrustedBrowsers().contains("com.example.legacy"))
    assertFalse(
      AutofillSecurityMatcher.isPackageSignatureTrusted("com.example.legacy", listOf("c".repeat(64))),
    )

    val customDigest = "d".repeat(64)
    AutofillSecurityMatcher.setTrustedBrowserFingerprints(mapOf("com.example.custom" to listOf(customDigest)))
    assertTrue(AutofillSecurityMatcher.isPackageSignatureTrusted("com.example.custom", listOf(customDigest)))
    assertFalse(AutofillSecurityMatcher.isPackageSignatureTrusted("com.example.custom", listOf("e".repeat(64))))
  }

  @Test
  fun startupBootstrapMapsLegacyPackagesToPendingAndLoadsOnlyV1Fingerprints() {
    val root = newTempRoot()
    val store = PrivateFileStore(root)
    store.writeAtomic(
      "settings.json",
      """{"customTrustedBrowsers":["com.example.legacy.browser"]}""".toByteArray(),
    )
    TrustedBrowserSettingsBootstrap.apply(store)
    assertTrue(AutofillSecurityMatcher.pendingTrustedBrowsers().contains("com.example.legacy.browser"))
    assertFalse(
      AutofillSecurityMatcher.isPackageSignatureTrusted(
        "com.example.legacy.browser",
        listOf("a".repeat(64)),
      ),
    )

    val digest = "b".repeat(64)
    store.writeAtomic(
      "settings.json",
      """{"schemaVersion":1,"trustedBrowserFingerprints":{"com.example.custom.browser":["$digest"]}}""".toByteArray(),
    )
    TrustedBrowserSettingsBootstrap.apply(store)
    assertTrue(
      AutofillSecurityMatcher.isPackageSignatureTrusted(
        "com.example.custom.browser",
        listOf(digest),
      ),
    )
    assertFalse(
      AutofillSecurityMatcher.isPackageSignatureTrusted(
        "com.example.custom.browser",
        listOf("c".repeat(64)),
      ),
    )
    assertTrue(AutofillSecurityMatcher.pendingTrustedBrowsers().isEmpty())
  }

  @Test
  fun nativeQueryReturnsMinimalSummaryAndReadsPasswordsOnDemand() = runBlocking {
    val root = newTempRoot()
    val (relative, keyFile) = prepareF01(root)
    val repository = VaultSessionRepository(root)
    repository.unlockPrivate(relative, f01Creds(keyFile))
    val query = NativeAutofillSessionQuery(repository)

    val result = query.queryCandidates("com.example.synthetic.app", null, null)
    assertTrue(result is AutofillQueryResult.Candidates)
    val candidates = (result as AutofillQueryResult.Candidates).entries
    assertEquals(1, candidates.size)
    val primary = candidates[0]
    assertEquals("Primary Synthetic Entry", primary.title)
    assertEquals("primary-user", primary.username)
    assertTrue(primary.id.isNotBlank())
    // 摘要对象不含密码字段（类型层保证）；填充时按需读取
    val fill = query.readFillEntry(primary.id)
    assertNotNull(fill)
    assertEquals("SYNTHETIC-TEST-ONLY-F01-PRIMARY", fill!!.password)

    val steamSearch = query.searchCandidates("Steam", 10)
    assertEquals(1, steamSearch.size)
    assertEquals("Steam Synthetic Entry", steamSearch[0].title)
    val richCandidate = query.searchCandidates("Rich", 10).firstOrNull()
    assertNotNull(richCandidate)
    val richFill = query.readFillEntry(richCandidate!!.id)
    assertEquals("260025", repository.readTotp(richCandidate.id, 1_767_225_600_000L)?.code)
    val liveTotp = query.readTotpCode(richCandidate.id)
    assertNotNull(liveTotp)
    assertEquals(6, liveTotp!!.length)
    assertEquals("rich-user", richFill?.username)

    repository.lock()
    assertEquals(AutofillQueryResult.Locked, query.queryCandidates("com.example.synthetic.app", null, null))
    assertNull(query.readFillEntry(primary.id))
    assertNull(query.readTotpCode(richCandidate.id))
  }
}
