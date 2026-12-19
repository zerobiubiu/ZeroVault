package com.zerovault.app.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uniffi.vault_ffi.FfiEntryQuery
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VaultSessionRepositoryTest {
  @Suppress("unused")
  private val maxChunkForTest = VaultSessionRepository.MAX_CHUNK_BYTES
  private val tempDirs = mutableListOf<File>()

  private fun fixtureDir(): File {
    val root = File(System.getProperty("zerovault.repo.root") ?: "../..")
    return File(root, "rust/vault-core/tests/fixtures/kdbx")
  }

  private fun newTempRoot(): File {
    val dir = Files.createTempDirectory("zv-repo-test").toFile()
    tempDirs.add(dir)
    return dir
  }

  private fun prepareF01(root: File): Pair<String, ByteArray> {
    val fixtures = fixtureDir()
    val vaultFile = File(fixtures, "synthetic-f01-kdbx41-aes-argon2id-full.kdbx")
    val keyFile = File(fixtures, "synthetic-f01-keyfile-v2.keyx").readBytes()
    val target = File(root, "vaults/f01.kdbx")
    target.parentFile?.mkdirs()
    vaultFile.copyTo(target, overwrite = true)
    return "vaults/f01.kdbx" to keyFile
  }

  private fun f01Creds(keyFile: ByteArray) = VaultUnlockCredentials(
    password = "SYNTHETIC-TEST-ONLY-F01-MASTER-PASSWORD",
    keyFile = keyFile,
  )

  @After
  fun cleanup() {
    tempDirs.forEach { it.deleteRecursively() }
  }

  @Test
  fun unlockPrivate_queryLazyFields_totpAndLockSemantics() = runBlocking {
    val root = newTempRoot()
    val (relative, keyFile) = prepareF01(root)
    val repository = VaultSessionRepository(root)
    assertTrue(repository.isLocked())
    val timing = repository.unlockPrivate(relative, f01Creds(keyFile))
    assertEquals(2437uL, timing?.fileBytes)
    assertFalse(repository.isLocked())

    val matches = repository.queryEntries(
      FfiEntryQuery(
        text = null,
        targetPackage = "com.example.synthetic.app",
        targetWebDomain = null,
        targetWebScheme = null,
        includeRecycled = false,
      ),
    )
    assertEquals(1, matches.size)
    val primary = matches[0].summary
    assertEquals("Primary Synthetic Entry", primary.title)
    assertEquals("SYNTHETIC-TEST-ONLY-F01-PRIMARY", repository.readField(primary.id, "Password"))

    val all = repository.listEntries(includeRecycled = false)
    val rich = all.first { it.title == "Rich Synthetic Entry" }
    val totp = repository.readTotp(rich.id, 1_767_225_600_000L)
    assertEquals("260025", totp?.code)
    assertEquals(30u, totp?.period)

    repository.lock()
    assertTrue(repository.isLocked())
    try {
      repository.readField(primary.id, "Password")
      fail("锁库后读取必须失败")
    } catch (_: VaultLockedException) {
      // 预期
    }
    try {
      repository.queryEntries(FfiEntryQuery(null, null, null, null, false))
      fail("锁库后查询必须失败")
    } catch (_: VaultLockedException) {
      // 预期
    }
    // 可重新解锁
    repository.unlockPrivate(relative, f01Creds(keyFile))
    assertFalse(repository.isLocked())
    repository.lock()
  }

  @Test
  fun unlockExternalStreamAndSaveRoundTripWithChunkBound() = runBlocking {
    val root = newTempRoot()
    val (relative, keyFile) = prepareF01(root)
    val base = VaultSessionRepository(root)
    base.unlockPrivate(relative, f01Creds(keyFile))
    val externalBytes = ByteArrayOutputStream()
    base.saveToExternalStream(externalBytes)
    val saved = externalBytes.toByteArray()
    assertEquals(0x03, saved[0].toInt() and 0xff)
    assertEquals(0xd9, saved[1].toInt() and 0xff)

    val maxRequested = AtomicInteger(0)
    val stream = object : InputStream() {
      private val delegate = ByteArrayInputStream(saved)
      override fun read(): Int = delegate.read()
      override fun read(b: ByteArray, off: Int, len: Int): Int {
        maxRequested.accumulateAndGet(len, ::maxOf)
        return delegate.read(b, off, len)
      }
    }
    val externalRoot = newTempRoot()
    val externalRepository = VaultSessionRepository(externalRoot)
    externalRepository.unlockExternalStream(stream, f01Creds(keyFile))
    assertTrue("分块读取不得超过 64KB", maxRequested.get() <= 64 * 1024)
    assertFalse(externalRepository.isLocked())
    assertEquals("SYNTHETIC F01 Full Feature Vault", externalRepository.vaultInfo().name)
    externalRepository.lock()
  }

  @Test
  fun concurrentReadsAndLockNeverPanicAndAllPostLockAccessIsRejected() = runBlocking {
    val root = newTempRoot()
    val (relative, keyFile) = prepareF01(root)
    val repository = VaultSessionRepository(root)
    repository.unlockPrivate(relative, f01Creds(keyFile))
    val entryId = repository.listEntries(false).first().id
    val pool = Executors.newFixedThreadPool(4)
    val started = CountDownLatch(2)
    val lockedRejections = AtomicInteger(0)
    val unexpected = AtomicInteger(0)
    val reader = pool.submit {
      started.countDown()
      repeat(80) {
        try {
          runBlocking { repository.readField(entryId, "Title") }
        } catch (_: VaultLockedException) {
          lockedRejections.incrementAndGet()
        } catch (_: Throwable) {
          unexpected.incrementAndGet()
        }
      }
    }
    val locker = pool.submit {
      started.countDown()
      repository.lock()
    }
    started.await(5, TimeUnit.SECONDS)
    reader.get(10, TimeUnit.SECONDS)
    locker.get(10, TimeUnit.SECONDS)
    pool.shutdownNow()
    assertEquals(0, unexpected.get())
    assertTrue(repository.isLocked())
    assertTrue(lockedRejections.get() <= 80)
    try {
      repository.readField(entryId, "Title")
      fail("锁库后必须拒绝访问")
    } catch (_: VaultLockedException) {
      // 预期
    }
  }

  @Test
  fun lockDuringExternalUnlockRejectsLateBindAndKeepsRepositoryLocked() = runBlocking {
    val fixtures = fixtureDir()
    val vaultBytes = File(fixtures, "synthetic-f01-kdbx41-aes-argon2id-full.kdbx").readBytes()
    val keyFile = File(fixtures, "synthetic-f01-keyfile-v2.keyx").readBytes()
    val repository = VaultSessionRepository(newTempRoot())
    val readStarted = CountDownLatch(1)
    val releaseRead = CountDownLatch(1)
    val delayed = object : InputStream() {
      private val delegate = ByteArrayInputStream(vaultBytes)
      private var firstRead = true

      override fun read(): Int = delegate.read()

      override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (firstRead) {
          firstRead = false
          readStarted.countDown()
          releaseRead.await(5, TimeUnit.SECONDS)
        }
        return delegate.read(b, off, len)
      }
    }
    val unlock = async(Dispatchers.Default) {
      runCatching { repository.unlockExternalStream(delayed, f01Creds(keyFile)) }
    }
    assertTrue("解锁应已进入流式读取", readStarted.await(5, TimeUnit.SECONDS))
    repository.lock()
    releaseRead.countDown()
    val result = unlock.await()
    assertTrue("锁库后完成的解锁必须失败", result.isFailure)
    assertTrue(result.exceptionOrNull() is VaultLockedException)
    assertTrue("延迟解锁不得重新绑定会话", repository.isLocked())
  }
}
