package com.zerovault.app.storage

import android.annotation.SuppressLint
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * 应用私有沙盒文件存储（纯 JVM 可测试）：
 * - 根目录固定为 filesDir/zerovault（测试可指向临时目录）；
 * - 所有相对路径经 canonical 校验，拒绝 ..、绝对路径、盘符与越界符号链接；
 * - 写入采用同目录唯一临时文件 + fsync + 原子替换；
 * - 单文件硬上限 64 MiB。
 */
open class PrivateFileStore(
  rootDir: File,
  private val maxFileBytes: Int = MAX_FILE_BYTES,
) {
  val root: File = rootDir.absoluteFile.also { if (!it.exists()) it.mkdirs() }.canonicalFile
  private val rootPath: String = root.path + File.separator

  fun resolve(relativePath: String, createParents: Boolean = false): File {
    val normalized = normalizeRelativePath(relativePath)
    val target = File(root, normalized).canonicalFile
    if (!target.path.startsWith(rootPath)) {
      throw PathEscapeException("沙盒路径越界：$relativePath")
    }
    if (target == root) throw PathEscapeException("沙盒路径不得指向根目录")
    if (createParents) {
      val parent = target.parentFile ?: throw PathEscapeException("沙盒路径缺少父目录")
      if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
        throw IOException("创建沙盒目录失败：${parent.path}")
      }
      val canonicalParent = parent.canonicalFile
      if (canonicalParent != root && !canonicalParent.path.startsWith(rootPath)) {
        throw PathEscapeException("沙盒父目录越界：$relativePath")
      }
    }
    return target
  }

  fun exists(relativePath: String): Boolean {
    val file = resolve(relativePath)
    return file.exists()
  }

  /** 文件不存在返回 null；超过上限或读取失败抛异常，由调用方决定是否隔离。 */
  fun readBytes(relativePath: String): ByteArray? {
    val file = resolve(relativePath)
    if (!file.exists()) return null
    if (!file.isFile) throw IOException("沙盒目标不是普通文件：$relativePath")
    val length = file.length()
    if (length > maxFileBytes) {
      throw FileTooLargeException("沙盒文件超过 ${maxFileBytes / (1024 * 1024)} MiB 安全上限：$relativePath")
    }
    val bytes = file.readBytes()
    if (bytes.size > maxFileBytes) {
      throw FileTooLargeException("沙盒文件超过 ${maxFileBytes / (1024 * 1024)} MiB 安全上限：$relativePath")
    }
    return bytes
  }

  fun writeAtomic(relativePath: String, bytes: ByteArray) {
    writeAtomicStream(relativePath) { it.write(bytes) }
  }

  /** 流式原子写：临时文件 + flush/fsync + 原子替换，不要求调用方先拼出完整 ByteArray。 */
  fun writeAtomicStream(relativePath: String, writer: (java.io.OutputStream) -> Unit) {
    val target = resolve(relativePath, createParents = true)
    val parent = target.parentFile ?: throw PathEscapeException("沙盒路径缺少父目录")
    val tmp = File(parent, ".${target.name}.${UUID.randomUUID()}.tmp")
    try {
      FileOutputStream(tmp).use { fos ->
        writer(fos)
        fos.flush()
        try {
          fos.fd.sync()
        } catch (_: IOException) {
          // 部分虚拟文件系统不支持 fsync，保留原子替换语义
        }
      }
      moveAtomic(tmp, target)
      syncDirectory(parent)
    } finally {
      if (tmp.exists()) tmp.delete()
    }
  }

  @SuppressLint("NewApi")
  private fun moveAtomic(tmp: File, target: File) {
    if (supportsNioFileOperations()) {
      try {
        NioFileOps.moveAtomic(tmp, target)
        return
      } catch (_: Exception) {
        // NIO 失败时继续走同目录 renameTo 安全回退
      }
    }
    // Android 7.x（API 24/25）与部分虚拟文件系统：同目录 File.renameTo 走 POSIX rename，
    // 目标已存在时原子替换；绝不在失败时先删除目标文件。
    if (!tmp.renameTo(target)) {
      throw IOException("原子替换失败：${target.path}")
    }
  }

  fun delete(relativePath: String): Boolean {
    val file = resolve(relativePath)
    return file.exists() && file.delete()
  }

  /** 保留损坏文件原始字节到 corrupt/<name>.<timestamp>.bak 并 fsync，绝不覆盖原文件。 */
  fun quarantineCorrupt(relativePath: String, originalBytes: ByteArray): String {
    val normalized = normalizeRelativePath(relativePath)
    val safeName = normalized.replace('/', '_').replace('\\', '_')
    val base = "corrupt/$safeName.${System.currentTimeMillis()}.bak"
    var candidate = base
    var suffix = 0
    while (exists(candidate)) {
      suffix += 1
      candidate = "corrupt/$safeName.${System.currentTimeMillis()}.$suffix.bak"
    }
    writeAtomic(candidate, originalBytes)
    return candidate
  }

  private fun normalizeRelativePath(relativePath: String): String {
    val trimmed = relativePath.trim()
    if (trimmed.isEmpty()) throw PathEscapeException("沙盒相对路径不能为空")
    if (File(trimmed).isAbsolute || trimmed.startsWith("/") || trimmed.startsWith("\\")) {
      throw PathEscapeException("沙盒路径必须是相对路径：$relativePath")
    }
    if (Regex("^[A-Za-z]:").containsMatchIn(trimmed)) {
      throw PathEscapeException("沙盒路径不得包含盘符：$relativePath")
    }
    val parts = trimmed.replace('\\', '/').split('/')
    val clean = ArrayList<String>()
    for (part in parts) {
      when (part) {
        "", "." -> Unit
        ".." -> throw PathEscapeException("沙盒路径不得包含 ..：$relativePath")
        else -> clean.add(part)
      }
    }
    if (clean.isEmpty()) throw PathEscapeException("沙盒路径不能指向根目录：$relativePath")
    return clean.joinToString(File.separator)
  }

  @SuppressLint("NewApi")
  private fun syncDirectory(dir: File) {
    if (!supportsNioFileOperations()) return
    try {
      NioFileOps.syncDirectory(dir)
    } catch (_: Exception) {
      // 目录 fsync 在部分平台不支持，忽略
    }
  }

  private fun supportsNioFileOperations(): Boolean {
    return try {
      val sdk = Build.VERSION.SDK_INT
      // JVM 单测默认 SDK_INT=0；Android API 26+ 才使用 java.nio.file。
      sdk == 0 || sdk >= Build.VERSION_CODES.O
    } catch (_: Throwable) {
      true
    }
  }

  companion object {
    const val MAX_FILE_BYTES: Int = 64 * 1024 * 1024
  }
}

class PathEscapeException(message: String) : IllegalArgumentException(message)

class FileTooLargeException(message: String) : IOException(message)
