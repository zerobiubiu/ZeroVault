package com.zerovault.app.storage

import com.zerovault.app.core.VaultSessionRepository
import com.zerovault.app.core.VaultUnlockCredentials
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files

class SafDocumentStoreTest {
  private val tempDirs = mutableListOf<File>()

  private class FakeSafBackend(initial: Map<String, ByteArray>) : SafStreamBackend {
    val docs = LinkedHashMap<String, ByteArray>()
    var failInput = false
    var openOutputCalls = 0

    init {
      docs.putAll(initial)
    }

    override fun openInput(uriString: String): InputStream {
      if (failInput) throw IOException("模拟 Provider 无法读取现有文档")
      val bytes = docs[uriString] ?: throw IOException("missing $uriString")
      return ByteArrayInputStream(bytes)
    }

    override fun openOutput(uriString: String): OutputStream {
      openOutputCalls += 1
      return object : ByteArrayOutputStream() {
        override fun close() {
          super.close()
          docs[uriString] = toByteArray()
        }
      }
    }
  }

  private fun newTempRoot(): File {
    val dir = Files.createTempDirectory("zv-saf-test").toFile()
    tempDirs.add(dir)
    return dir
  }

  private fun fixtureDir(): File =
    File(File(System.getProperty("zerovault.repo.root") ?: "../.."), "rust/vault-core/tests/fixtures/kdbx")

  @After
  fun cleanup() {
    tempDirs.forEach { it.deleteRecursively() }
  }

  @Test
  fun streamChunksAreAtMost64KiBAndBackupFailureAbortsWrite() {
    val root = newTempRoot()
    val store = PrivateFileStore(root)
    val payload = ByteArray(150_000) { (it * 13).toByte() }
    val backend = FakeSafBackend(mapOf("content://test/doc" to payload))
    val saf = SafDocumentStore(store, backend)

    val sizes = mutableListOf<Int>()
    val total = saf.streamExternalChunks("content://test/doc") { _, len -> sizes.add(len) }
    assertEquals(payload.size.toLong(), total)
    assertEquals(listOf(65536, 65536, 18928), sizes)

    // 写前备份失败：必须抛错，且绝不打开输出流覆盖原文件
    backend.failInput = true
    try {
      saf.writeExternalStream("content://test/doc") { it.write(byteArrayOf(1, 2, 3)) }
      fail("备份失败必须中止写入")
    } catch (_: SafBackupException) {
      // 预期
    }
    assertEquals(0, backend.openOutputCalls)
    assertEquals(payload.toList(), backend.docs["content://test/doc"]!!.toList())
  }

  @Test
  fun concurrentProviderChangeKeepsBothCopiesAndThePreviousBackup() {
    val store = PrivateFileStore(newTempRoot())
    val uri = "content://test/edited"
    val original = ByteArray(100_000) { it.toByte() }
    val backend = FakeSafBackend(mapOf(uri to original))
    val saf = SafDocumentStore(store, backend)
    val expected = saf.importCopy(uri, "vaults/local")
    val edited = byteArrayOf(7, 8, 9)
    store.writeAtomic("vaults/local", edited)
    saf.publish(uri, "vaults/local", expected)
    val remote = byteArrayOf(3, 1, 4)
    backend.docs[uri] = remote
    org.junit.Assert.assertThrows(SafBackupException::class.java) { saf.publish(uri, "vaults/local", expected) }
    assertEquals(1, backend.openOutputCalls)
    org.junit.Assert.assertArrayEquals(original, store.readBytes(saf.backupPathForUri(uri)))
    org.junit.Assert.assertArrayEquals(remote, backend.docs[uri])
    org.junit.Assert.assertArrayEquals(edited, store.readBytes("vaults/local"))
  }

  @Test
  fun externalWriteBacksUpOldDocumentAndStreamsOutput() {
    val root = newTempRoot()
    val store = PrivateFileStore(root)
    val old = "OLD-SAF-CONTENT".toByteArray()
    val backend = FakeSafBackend(mapOf("content://test/doc" to old))
    val saf = SafDocumentStore(store, backend)
    val newData = ByteArray(200_000) { (it * 7 + 1).toByte() }
    saf.writeExternalStream("content://test/doc") { out -> out.write(newData) }
    assertEquals(1, backend.openOutputCalls)
    assertEquals(newData.toList(), backend.docs["content://test/doc"]!!.toList())
    val backupPath = saf.backupPathForUri("content://test/doc")
    assertEquals(old.toList(), store.readBytes(backupPath)!!.toList())
  }

  @Test
  fun rustSessionExternalUnlockAndSaveRoundTripUsesChunkedStreams() = runBlocking {
    val root = newTempRoot()
    val fixtures = fixtureDir()
    val vaultBytes = File(fixtures, "synthetic-f01-kdbx41-aes-argon2id-full.kdbx").readBytes()
    val keyFile = File(fixtures, "synthetic-f01-keyfile-v2.keyx").readBytes()
    val creds = VaultUnlockCredentials("SYNTHETIC-TEST-ONLY-F01-MASTER-PASSWORD", keyFile)

    val privateStore = PrivateFileStore(File(root, "private"))
    val backend = FakeSafBackend(mapOf("content://nas/f01.kdbx" to vaultBytes))
    val saf = SafDocumentStore(privateStore, backend)
    val repo1 = VaultSessionRepository(File(root, "app1"))
    saf.unlockExternalVault(repo1, "content://nas/f01.kdbx", creds)
    assertFalse(repo1.isLocked())
    val savedBytes = saf.saveSessionToExternal(repo1, "content://nas/f01.kdbx")
    assertTrue(savedBytes > 1000)
    assertTrue(File(root, "app1").exists())
    // 备份必须等于第一次写入前的旧 KDBX
    val backup = privateStore.readBytes(saf.backupPathForUri("content://nas/f01.kdbx"))!!
    assertEquals(vaultBytes.toList(), backup.toList())
    // 外部文档已更新为 Rust 重新加密内容，并可被新的会话流式解锁
    val updated = backend.docs["content://nas/f01.kdbx"]!!
    assertEquals(savedBytes, updated.size.toLong())
    assertFalse(updated.contentEquals(vaultBytes))

    val repo2 = VaultSessionRepository(File(root, "app2"))
    saf.unlockExternalVault(repo2, "content://nas/f01.kdbx", creds)
    assertEquals("SYNTHETIC F01 Full Feature Vault", repo2.vaultInfo().name)
    repo1.lock()
    repo2.lock()

    // 备份失败场景下 saveSessionToExternal 也不得写入
    val unlockBackend = FakeSafBackend(mapOf("content://nas/f01.kdbx" to updated))
    val unlockSaf = SafDocumentStore(privateStore, unlockBackend)
    val repo3 = VaultSessionRepository(File(root, "app3"))
    unlockSaf.unlockExternalVault(repo3, "content://nas/f01.kdbx", creds).let { }
    val failBackend = FakeSafBackend(mapOf("content://nas/f01.kdbx" to updated))
    failBackend.failInput = true
    val failSaf = SafDocumentStore(privateStore, failBackend)
    try {
      failSaf.saveSessionToExternal(repo3, "content://nas/f01.kdbx")
      fail("备份失败必须中止保存")
    } catch (_: SafBackupException) {
      // 预期
    }
    assertEquals(0, failBackend.openOutputCalls)
    assertEquals(updated.toList(), failBackend.docs["content://nas/f01.kdbx"]!!.toList())
    repo3.lock()
  }
}
