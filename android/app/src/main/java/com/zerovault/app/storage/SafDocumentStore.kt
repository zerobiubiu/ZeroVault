package com.zerovault.app.storage

import android.content.Context
import android.net.Uri
import com.zerovault.app.core.ByteEncoding
import com.zerovault.app.core.VaultSessionRepository
import com.zerovault.app.core.VaultUnlockCredentials
import uniffi.vault_ffi.FfiPrecomputedKey
import uniffi.vault_ffi.FfiUnlockTiming
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

class SafBackupException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** SAF 流式后端：可注入 fake 做纯 JVM 测试；Android 实现基于 ContentResolver。 */
interface SafStreamBackend {
  fun openInput(uriString: String): InputStream
  fun openOutput(uriString: String): OutputStream
}

class ContentResolverSafBackend(context: Context) : SafStreamBackend {
  private val resolver = context.applicationContext.contentResolver

  override fun openInput(uriString: String): InputStream {
    val uri = Uri.parse(uriString)
    return resolver.openInputStream(uri) ?: throw IOException("无法打开 SAF 输入流：$uriString")
  }

  override fun openOutput(uriString: String): OutputStream {
    val uri = Uri.parse(uriString)
    return try {
      resolver.openOutputStream(uri, "wt")
    } catch (_: Exception) {
      resolver.openOutputStream(uri, "w")
    } ?: throw IOException("无法打开 SAF 输出流：$uriString")
  }
}

/**
 * 外部 SAF 文档与私有沙盒的流式边界（阶段 2，F12）：
 * - 外部文档按 64KB 分块读写，不把 ≤64 MiB 整个文件转 Base64/String；
 * - 外部写前备份失败（无法读取现有内容、超限、私有备份写失败）必须中止写入并抛 SafBackupException；
 * - 备份采用私有单槽 backups/saf_<uriHash16>.bak.kdbx，流式原子写盘。
 */
class SafDocumentStore(
  private val privateStore: PrivateFileStore,
  private val backend: SafStreamBackend,
  private val maxFileBytes: Long = PrivateFileStore.MAX_FILE_BYTES.toLong(),
) {
  fun openExternalInput(uriString: String): InputStream {
    validateContentUri(uriString)
    return backend.openInput(uriString)
  }

  /** 将外部 SAF 输入流按 ≤64KB 分块交给回调，同时强制 64 MiB 上限。 */
  fun streamExternalChunks(uriString: String, onChunk: (ByteArray, Int) -> Unit): Long {
    val input = openExternalInput(uriString)
    return input.use { stream -> streamChunks(stream, onChunk) }
  }

  fun streamChunks(input: InputStream, onChunk: (ByteArray, Int) -> Unit): Long {
    val buffer = ByteArray(CHUNK_SIZE)
    var total = 0L
    while (true) {
      val read = input.read(buffer, 0, CHUNK_SIZE)
      if (read < 0) break
      if (read == 0) continue
      total += read
      if (total > maxFileBytes) {
        throw FileTooLargeException("外部 SAF 文档超过 ${maxFileBytes / (1024 * 1024)} MiB 安全上限")
      }
      onChunk(buffer, read)
    }
    return total
  }

  /**
   * 写前备份：先完整读取旧内容并原子写入私有备份；任一步失败都抛 SafBackupException，
   * 调用方必须在打开输出流/truncate 之前调用，确保原文件不被破坏。
   */
  fun backupSafDocumentBeforeWrite(uriString: String, expectedHash: String? = null): String {
    validateContentUri(uriString)
    val backupRelative = backupRelativePath(uriString)
    try {
      val digest = expectedHash?.let { MessageDigest.getInstance("SHA-256") }
      privateStore.writeAtomicStream(backupRelative) { output ->
        streamExternalChunks(uriString) { bytes, count ->
          digest?.update(bytes, 0, count)
          output.write(bytes, 0, count)
        }
        if (digest != null && ByteEncoding.toHex(digest.digest()) != expectedHash) {
          throw SafBackupException("外部文件已变化，未覆盖原件。请先合并或另存本地副本。")
        }
      }
      return backupRelative
    } catch (t: Throwable) {
      if (t is SafBackupException) throw t
      throw SafBackupException("写前备份失败，已中止外部写入：${t.message}", t)
    }
  }

  /** 外部写事务：先备份成功，再打开输出流执行写入。备份失败时不会打开 OutputStream。 */
  fun writeExternalStream(uriString: String, writer: (OutputStream) -> Unit) {
    validateContentUri(uriString)
    backupSafDocumentBeforeWrite(uriString)
    val output = try {
      backend.openOutput(uriString)
    } catch (t: Throwable) {
      throw IOException("无法打开 SAF 输出流：${t.message}", t)
    }
    output.use { out ->
      writer(out)
      out.flush()
    }
  }

  /** 同一密文只序列化一次，备份完成前绝不开启截断写。 */
  fun publish(uri: String, path: String, expectedHash: String) {
    val source = privateStore.resolve(path)
    source.inputStream().use { input ->
      backupSafDocumentBeforeWrite(uri, expectedHash)
      backend.openOutput(uri).use { out -> input.copyTo(out, CHUNK_SIZE) }
    }
  }

  fun importCopy(uri: String, path: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
    privateStore.writeAtomicStream(path) { out ->
      streamExternalChunks(uri) { data, size ->
        hash.update(data, 0, size)
        out.write(data, 0, size)
      }
    }
    return ByteEncoding.toHex(hash.digest())
  }

  /** 外部 SAF 文档分块解锁：直接把输入流按 64KB 交给 Rust ExternalUnlockBuilder。 */
  suspend fun unlockExternalVault(
    repository: VaultSessionRepository,
    uriString: String,
    credentials: VaultUnlockCredentials,
    precomputedKey: FfiPrecomputedKey? = null,
  ): FfiUnlockTiming? {
    validateContentUri(uriString)
    return backend.openInput(uriString).use { input ->
      repository.unlockExternalStream(input, credentials, precomputedKey)
    }
  }

  /**
   * 外部 SAF 保存：先完整备份旧文档（失败即中止），再以 ≤64KB 分块把 Rust ExternalSaveStream 写入输出流。
   * 不跨桥传输整文件 Base64，也不在内存中保留整文件密文。
   */
  suspend fun saveSessionToExternal(repository: VaultSessionRepository, uriString: String): Long {
    validateContentUri(uriString)
    backupSafDocumentBeforeWrite(uriString)
    val output = try {
      backend.openOutput(uriString)
    } catch (t: Throwable) {
      throw IOException("无法打开 SAF 输出流：${t.message}", t)
    }
    output.use { out ->
      return repository.saveToExternalStream(out)
    }
  }

  fun backupPathForUri(uriString: String): String = backupRelativePath(uriString)

  private fun backupRelativePath(uriString: String): String {
    val hash = MessageDigest.getInstance("SHA-256")
      .digest(uriString.toByteArray(Charsets.UTF_8))
      .take(8)
      .joinToString("") { "%02x".format(it) }
    return "backups/saf_${hash}.bak.kdbx"
  }

  private fun validateContentUri(uriString: String) {
    if (!uriString.startsWith("content://", ignoreCase = true)) {
      throw SecurityException("SAF 操作仅允许 content:// URI，已拒绝：$uriString")
    }
  }

  companion object {
    const val CHUNK_SIZE = 64 * 1024
  }
}
