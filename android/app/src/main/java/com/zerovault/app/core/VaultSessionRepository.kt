package com.zerovault.app.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.vault_ffi.ExternalSaveStream
import uniffi.vault_ffi.ExternalUnlockBuilder
import uniffi.vault_ffi.FfiAttachmentChunk
import uniffi.vault_ffi.FfiCreateOptions
import uniffi.vault_ffi.FfiCredentials
import uniffi.vault_ffi.FfiEntryMatch
import uniffi.vault_ffi.FfiEntryQuery
import uniffi.vault_ffi.FfiEntrySummary
import uniffi.vault_ffi.FfiGroup
import uniffi.vault_ffi.FfiPrecomputedKey
import uniffi.vault_ffi.FfiTotpCode
import uniffi.vault_ffi.FfiUnlockTiming
import uniffi.vault_ffi.FfiVaultInfo
import uniffi.vault_ffi.FfiWriteReceipt
import uniffi.vault_ffi.VaultSession
import uniffi.vault_ffi.beginExternalUnlock
import uniffi.vault_ffi.createVaultSession
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.locks.ReentrantReadWriteLock

/** 会话已锁定或尚未解锁时抛出；与 FFI 的 Locked 错误对应，但不依赖错误文案判断。 */
class VaultLockedException(message: String = "密码库已锁定，请先完成原生解锁。") : IllegalStateException(message)

/** 解锁凭据输入：password=null 表示无密码组件，"" 表示显式空密码组件。 */
class VaultUnlockCredentials(
  val password: String?,
  val keyFile: ByteArray? = null,
) {
  internal fun toFfi(): FfiCredentials = FfiCredentials(password = password, keyFile = keyFile)
}

/**
 * 应用进程内 Rust `VaultSession` 的唯一持有者。
 * - 所有 FFI 调用都在协程 IO 调度器执行，避免阻塞系统回调/UI 线程；
 * - lock() 与读取通过读写锁互斥，锁库后任何延迟访问统一抛出 VaultLockedException；
 * - 完整数据库树常驻 Rust 侧，本层只返回最小摘要/按需字段。
 */
class VaultSessionRepository(
  rootDir: File,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  private val appRoot: File = rootDir.absoluteFile
  private val holder = SessionHolder(appRoot)
  private val lockListeners = CopyOnWriteArraySet<() -> Unit>()
  private val unlockListeners = CopyOnWriteArraySet<() -> Unit>()

  init {
    if (!appRoot.exists()) appRoot.mkdirs()
  }

  fun rootDir(): File = appRoot

  fun isLocked(): Boolean = holder.isLocked()

  fun addLockListener(listener: () -> Unit) {
    lockListeners.add(listener)
  }

  fun removeLockListener(listener: () -> Unit) {
    lockListeners.remove(listener)
  }

  fun addUnlockListener(listener: () -> Unit) {
    unlockListeners.add(listener)
  }

  fun removeUnlockListener(listener: () -> Unit) {
    unlockListeners.remove(listener)
  }

  /**
   * 私有沙盒 `.kdbx` 原位解锁：路径由 Rust 校验（拒绝 ../绝对路径/符号链接越界），
   * Rust 直接以 std::fs 读取文件，不经 Kotlin 整文件 Base64。
   */
  suspend fun unlockPrivate(
    relativePath: String,
    credentials: VaultUnlockCredentials,
    precomputedKey: FfiPrecomputedKey? = null,
  ): FfiUnlockTiming? {
    val expectedEpoch = holder.currentEpoch()
    return withContext(ioDispatcher) {
      val session = VaultSession.unlockPrivate(
        appRoot.absolutePath,
        relativePath,
        credentials.toFfi(),
        precomputedKey,
      )
      val timing = runCatching { session.unlockTiming() }.getOrNull()
      if (!holder.bind(session, expectedEpoch)) {
        throw VaultLockedException("密码库在解锁期间已锁定。")
      }
      notifyUnlockedIfCurrent(expectedEpoch)
      timing
    }
  }

  /**
   * 外部 SAF 文档分块解锁：流式读取 ≤64KB 分块推送给 Rust，不把整文件转成 Base64/String。
   */
  suspend fun unlockExternalStream(
    input: InputStream,
    credentials: VaultUnlockCredentials,
    precomputedKey: FfiPrecomputedKey? = null,
  ): FfiUnlockTiming? {
    val expectedEpoch = holder.currentEpoch()
    return withContext(ioDispatcher) {
      val builder: ExternalUnlockBuilder = beginExternalUnlock(credentials.toFfi(), precomputedKey)
      try {
        val buffer = ByteArray(MAX_CHUNK_BYTES)
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          if (read > 0) builder.pushChunk(buffer.copyOf(read))
        }
        if (holder.currentEpoch() != expectedEpoch) {
          throw VaultLockedException("密码库在解锁期间已锁定。")
        }
        val session = builder.finish()
        val timing = runCatching { session.unlockTiming() }.getOrNull()
        if (!holder.bind(session, expectedEpoch)) {
          throw VaultLockedException("密码库在解锁期间已锁定。")
        }
        notifyUnlockedIfCurrent(expectedEpoch)
        timing
      } catch (t: Throwable) {
        try {
          builder.abort()
        } catch (_: Throwable) {
          // 已结束/已中止时忽略二次清理异常
        }
        throw t
      }
    }
  }

  suspend fun createSession(
    credentials: VaultUnlockCredentials,
    options: FfiCreateOptions,
  ): FfiVaultInfo {
    val expectedEpoch = holder.currentEpoch()
    return withContext(ioDispatcher) {
      val session = createVaultSession(credentials.toFfi(), options)
      val info = try {
        session.vaultInfo()
      } catch (t: Throwable) {
        disposeDetached(session)
        throw t
      }
      if (!holder.bind(session, expectedEpoch)) {
        throw VaultLockedException("密码库在创建期间已锁定。")
      }
      notifyUnlockedIfCurrent(expectedEpoch)
      info
    }
  }

  suspend fun listEntries(includeRecycled: Boolean = false): List<FfiEntrySummary> =
    withContext(ioDispatcher) { withSession { it.listEntries(includeRecycled) } }

  suspend fun listGroups(): List<FfiGroup> =
    withContext(ioDispatcher) { withSession { it.listGroups() } }

  /** 仅按需返回无密摘要；Autofill/Passkey 共用此只读查询边界。 */
  suspend fun queryEntries(query: FfiEntryQuery): List<FfiEntryMatch> =
    withContext(ioDispatcher) { withSession { it.queryEntries(query) } }

  suspend fun readField(entryId: String, fieldKey: String): String =
    withContext(ioDispatcher) { withSession { it.readField(entryId, fieldKey) } }

  suspend fun readTotp(entryId: String, timestampMs: Long? = null): FfiTotpCode? =
    withContext(ioDispatcher) { withSession { it.readTotp(entryId, timestampMs) } }

  suspend fun attachmentInfo(entryId: String) =
    withContext(ioDispatcher) { withSession { it.attachmentInfo(entryId) } }

  suspend fun readAttachmentChunk(
    entryId: String,
    attachmentId: String,
    offset: ULong,
    maxLen: UInt = MAX_CHUNK_BYTES.toUInt(),
  ): FfiAttachmentChunk = withContext(ioDispatcher) {
    withSession { it.readAttachmentChunk(entryId, attachmentId, offset, maxLen) }
  }

  suspend fun vaultInfo(): FfiVaultInfo =
    withContext(ioDispatcher) { withSession { it.vaultInfo() } }

  suspend fun unlockTiming(): FfiUnlockTiming? =
    withContext(ioDispatcher) { withSession { it.unlockTiming() } }

  suspend fun exportBiometricKdfCache(): FfiPrecomputedKey? =
    withContext(ioDispatcher) { withSession { it.exportBiometricKdfCache() } }

  /** 私有沙盒序列化写出：由 Rust 执行同目录临时文件 + fsync + 原子重命名。 */
  suspend fun saveToPrivate(relativePath: String): FfiWriteReceipt =
    withContext(ioDispatcher) {
      withSession { it.saveToPrivate(appRoot.absolutePath, relativePath) }
    }

  /** 外部 SAF 保存流：逐块取 ≤64KB 密文字节写入输出流，不跨桥整文件。 */
  suspend fun saveToExternalStream(output: OutputStream): Long = withContext(ioDispatcher) {
    withSession { session ->
      val stream: ExternalSaveStream = session.beginExternalSave()
      try {
        while (true) {
          val chunk = stream.nextChunk() ?: break
          if (chunk.isNotEmpty()) output.write(chunk)
        }
        output.flush()
        stream.totalSize().toLong()
      } catch (t: Throwable) {
        try {
          stream.abort()
        } catch (_: Throwable) {
          // 忽略二次中止异常
        }
        throw t
      } finally {
        try {
          stream.close()
        } catch (_: Throwable) {
          // 流已结束/释放时忽略关闭异常
        }
      }
    }
  }

  /** 立即擦除 Rust 会话内存并拒绝后续访问；可重复调用。 */
  fun lock() {
    val wasUnlocked = holder.clearAndLock()
    if (wasUnlocked) {
      for (listener in lockListeners) {
        try {
          listener()
        } catch (_: Throwable) {
          // 单个监听器异常不影响其余锁库通知
        }
      }
    }
  }

  // 在网络、系统选择器或认证开始前取票，不能等 KDF 完成才检查锁屏。
  internal fun epoch(): Long = holder.currentEpoch()

  internal fun bindPrepared(session: VaultSession, ticket: Long, publish: () -> Unit) {
    if (!holder.bind(session, ticket, publish)) throw VaultLockedException()
    notifyUnlocked()
  }

  internal suspend fun <T> sessionIo(ticket: Long, block: (VaultSession) -> T): T =
    withContext(ioDispatcher) { holder.useFor(ticket, block) }

  private fun <T> withSession(block: (VaultSession) -> T): T = holder.use(block)

  private fun notifyUnlocked() {
    for (listener in unlockListeners) {
      try {
        listener()
      } catch (_: Throwable) {
        // 单个监听器异常不影响其余解锁通知
      }
    }
  }

  private fun notifyUnlockedIfCurrent(expectedEpoch: Long) {
    if (holder.isCurrent(expectedEpoch + 1)) notifyUnlocked()
  }

  private fun disposeDetached(session: VaultSession) {
    try {
      session.lock()
    } catch (_: Throwable) {
      // 未绑定会话已失效时仍继续关闭 FFI 句柄
    }
    try {
      session.close()
    } catch (_: Throwable) {
      // 忽略句柄释放异常
    }
  }

  private class SessionHolder(private val appRoot: File) {
    private val rwLock = ReentrantReadWriteLock()
    private var session: VaultSession? = null
    private var lockEpoch: Long = 0L

    fun currentEpoch(): Long {
      val read = rwLock.readLock()
      read.lock()
      try {
        return lockEpoch
      } finally {
        read.unlock()
      }
    }

    fun isCurrent(expectedEpoch: Long): Boolean {
      val read = rwLock.readLock()
      read.lock()
      try {
        return lockEpoch == expectedEpoch && session != null
      } finally {
        read.unlock()
      }
    }

    /**
     * 仅当解锁开始后未发生 lock()（代次一致）才绑定新会话；
     * 拒绝时在锁外立即 lock()+close() 未绑定会话，避免锁库后被延迟解锁重新置为解锁态。
     */
    fun bind(newSession: VaultSession, expectedEpoch: Long, publish: (() -> Unit)? = null): Boolean {
      var previous: VaultSession? = null
      var accepted = false
      val write = rwLock.writeLock()
      write.lock()
      try {
        if (lockEpoch == expectedEpoch) {
          previous = session
          session = newSession
          lockEpoch++
          publish?.invoke()
          accepted = true
        }
      } finally {
        write.unlock()
      }
      if (accepted) {
        previous?.let { dispose(it, lockFirst = true) }
      } else {
        dispose(newSession, lockFirst = true)
      }
      return accepted
    }

    fun clearAndLock(): Boolean {
      val current: VaultSession?
      val write = rwLock.writeLock()
      write.lock()
      try {
        lockEpoch += 1L
        current = session
        session = null
      } finally {
        write.unlock()
      }
      current?.let { dispose(it, lockFirst = true) }
      return current != null
    }

    fun <T> useFor(expectedEpoch: Long, block: (VaultSession) -> T): T {
      val read = rwLock.readLock()
      read.lock()
      try {
        if (lockEpoch != expectedEpoch) throw VaultLockedException()
        val current = session ?: throw VaultLockedException()
        return block(current)
      } finally {
        read.unlock()
      }
    }

    fun <T> use(block: (VaultSession) -> T): T {
      val read = rwLock.readLock()
      read.lock()
      try {
        val current = session ?: throw VaultLockedException()
        return block(current)
      } finally {
        read.unlock()
      }
    }

    fun isLocked(): Boolean {
      val read = rwLock.readLock()
      read.lock()
      try {
        return session == null
      } finally {
        read.unlock()
      }
    }

    private fun dispose(session: VaultSession, lockFirst: Boolean) {
      if (lockFirst) {
        try {
          session.lock()
        } catch (_: Throwable) {
          // 会话可能已锁定或对象已失效，继续释放本地句柄
        }
      }
      try {
        session.close()
      } catch (_: Throwable) {
        // 忽略句柄释放异常
      }
    }
  }

  companion object {
    const val MAX_CHUNK_BYTES: Int = 64 * 1024

    @Suppress("unused")
    private fun checkRoot(root: File): Boolean = root.isDirectory
  }
}
