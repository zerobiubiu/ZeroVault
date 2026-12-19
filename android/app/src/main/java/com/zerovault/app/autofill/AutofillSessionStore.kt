package com.zerovault.app.autofill

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

data class AutofillEntryRecord(
  val id: String,
  val title: String,
  val username: String,
  val password: String,
  val url: String,
  val totpUri: String = "",
  val additionalUrls: List<String> = emptyList(),
)

data class PendingAutofillSave(
  val packageName: String,
  val webDomain: String?,
  val username: String,
  val password: String,
  val capturedAt: Long,
)

/**
 * 进程内纯内存自动填充会话缓存：
 * - 绝不持久化到磁盘；
 * - 使用单调时钟（elapsedRealtime）严格执行后台自动锁定超时，即使 App 未再回到前台也会到期自动清空；
 * - 锁库与清空操作同步清除 pendingSave，杜绝明文凭据残留。
 */
object AutofillSessionStore {
  private const val PENDING_SAVE_RETENTION_MS = 5 * 60 * 1000L

  private val lock = ReentrantReadWriteLock()
  private var activeVaultId: String? = null
  private var entries: List<AutofillEntryRecord> = emptyList()
  private var pendingSave: PendingAutofillSave? = null
  private val unlockListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
  private val pickListeners = java.util.concurrent.CopyOnWriteArraySet<(AutofillEntryRecord) -> Unit>()

  fun addUnlockListener(listener: () -> Unit) {
    unlockListeners.add(listener)
  }

  fun removeUnlockListener(listener: () -> Unit) {
    unlockListeners.remove(listener)
  }

  fun addPickListener(listener: (AutofillEntryRecord) -> Unit) {
    pickListeners.add(listener)
  }

  fun removePickListener(listener: (AutofillEntryRecord) -> Unit) {
    pickListeners.remove(listener)
  }

  fun deliverPickedEntry(entryId: String): Boolean {
    val entry: AutofillEntryRecord? = lock.write {
      if (purgeIfExpiredLocked()) null else entries.firstOrNull { it.id == entryId }
    }
    if (entry == null) return false
    for (listener in pickListeners) {
      try {
        listener(entry)
      } catch (_: Exception) {
        // 忽略单个监听器异常
      }
    }
    return true
  }

  /** 默认切后台 5 分钟超时自动清空；-1 表示仅手动锁库；0 表示切后台立即清空 */
  private var autoLockTimeoutMs: Long = 300_000L
  private var backgroundedAtElapsedMs: Long? = null
  private var expiresAtElapsedMs: Long? = null
  private var clipboardClearMs: Long = 30_000L
  private var copyTotpEnabled: Boolean = true

  /** 可替换的单调时钟与后台调度器（供 JVM 单元测试注入） */
  internal var elapsedClock: () -> Long = { SystemClock.elapsedRealtime() }
  internal var clearScheduler: ((delayMs: Long, action: () -> Unit) -> Unit)? = null
  internal var cancelScheduledClear: (() -> Unit)? = null

  private val mainHandler: Handler? by lazy {
    try {
      Looper.getMainLooper()?.let { Handler(it) }
    } catch (_: Throwable) {
      null
    }
  }
  private var pendingClearRunnable: Runnable? = null

  private fun cancelTimerLocked() {
    cancelScheduledClear?.invoke()
    pendingClearRunnable?.let { mainHandler?.removeCallbacks(it) }
    pendingClearRunnable = null
  }

  private fun scheduleTimerLocked(delayMs: Long) {
    cancelTimerLocked()
    val custom = clearScheduler
    if (custom != null) {
      custom(delayMs) { expireAfterTimeout() }
      return
    }
    val handler = mainHandler ?: return
    val task = Runnable { expireAfterTimeout() }
    pendingClearRunnable = task
    handler.postDelayed(task, delayMs.coerceAtLeast(0L))
  }

  private fun isExpiredLocked(nowElapsedMs: Long): Boolean {
    val exp = expiresAtElapsedMs ?: return false
    return nowElapsedMs >= exp
  }

  private fun expireAfterTimeout() {
    lock.write {
      clearLocked(preserveRecentPendingSave = true)
    }
  }

  private fun purgeIfExpiredLocked(): Boolean {
    if (activeVaultId == null) return true
    if (isExpiredLocked(elapsedClock())) {
      clearLocked(preserveRecentPendingSave = true)
      return true
    }
    return false
  }

  private fun clearLocked(preserveRecentPendingSave: Boolean = false) {
    cancelTimerLocked()
    activeVaultId = null
    entries = emptyList()
    val currentPending = pendingSave
    pendingSave = if (
      preserveRecentPendingSave &&
      currentPending != null &&
      System.currentTimeMillis() - currentPending.capturedAt in 0..PENDING_SAVE_RETENTION_MS
    ) {
      currentPending
    } else {
      null
    }
    backgroundedAtElapsedMs = null
    expiresAtElapsedMs = null
  }

  @Volatile var enabled = true
    private set

  fun configurePrefs(clipboardClearAfterMs: Long, copyTotp: Boolean, allowFill: Boolean = true) {
    lock.write {
      enabled = allowFill
      if (!allowFill) pendingSave = null
      clipboardClearMs = clipboardClearAfterMs.coerceAtLeast(0L)
      copyTotpEnabled = copyTotp
    }
  }

  fun clipboardClearAfterMs(): Long = lock.read { clipboardClearMs }

  fun isCopyTotpEnabled(): Boolean = lock.read { copyTotpEnabled }

  fun findEntryById(id: String): AutofillEntryRecord? {
    return lock.write {
      if (purgeIfExpiredLocked()) return null
      entries.firstOrNull { it.id == id }
    }
  }

  fun configureAutoLock(timeoutMs: Long) {
    lock.write {
      autoLockTimeoutMs = timeoutMs
      val bgAt = backgroundedAtElapsedMs
      if (activeVaultId != null && bgAt != null) {
        if (timeoutMs < 0L) {
          expiresAtElapsedMs = null
          cancelTimerLocked()
        } else if (timeoutMs == 0L) {
          clearLocked(preserveRecentPendingSave = true)
        } else {
          val now = elapsedClock()
          val exp = bgAt + timeoutMs
          if (now >= exp) {
            clearLocked(preserveRecentPendingSave = true)
          } else {
            expiresAtElapsedMs = exp
            scheduleTimerLocked(exp - now)
          }
        }
      }
    }
  }

  fun onAppBackgrounded() {
    lock.write {
      if (activeVaultId == null) return
      val now = elapsedClock()
      backgroundedAtElapsedMs = now
      when {
        autoLockTimeoutMs < 0L -> {
          expiresAtElapsedMs = null
          cancelTimerLocked()
        }
        autoLockTimeoutMs == 0L -> {
          clearLocked(preserveRecentPendingSave = true)
        }
        else -> {
          expiresAtElapsedMs = now + autoLockTimeoutMs
          scheduleTimerLocked(autoLockTimeoutMs)
        }
      }
    }
  }

  fun onAppForegrounded(): Boolean = lock.write {
    val expired = purgeIfExpiredLocked()
    if (!expired) {
      backgroundedAtElapsedMs = null
      expiresAtElapsedMs = null
      cancelTimerLocked()
    }
    expired
  }

  fun isUnlocked(): Boolean = lock.write {
    !purgeIfExpiredLocked()
  }

  fun update(vaultId: String, records: List<AutofillEntryRecord>) {
    lock.write {
      activeVaultId = vaultId
      entries = records.toList()
      // 若当前正处于后台（极少见），仍遵循原过期时间；前台更新则刷新活跃状态
      if (backgroundedAtElapsedMs == null) {
        expiresAtElapsedMs = null
        cancelTimerLocked()
      }
    }
    for (listener in unlockListeners) {
      try {
        listener()
      } catch (_: Exception) {
        // 忽略单个监听器异常
      }
    }
  }

  fun clear() {
    lock.write {
      clearLocked()
    }
  }

  fun recordPendingSave(item: PendingAutofillSave) {
    lock.write {
      pendingSave = item
    }
  }

  fun consumePendingSave(): PendingAutofillSave? = lock.write {
    val current = pendingSave
    pendingSave = null
    current?.takeIf {
      System.currentTimeMillis() - it.capturedAt in 0..PENDING_SAVE_RETENTION_MS
    }
  }

  /**
   * 使用严格防钓鱼匹配规则检索候选凭据：
   * 仅按可信浏览器上报的 eTLD+1 域名或严格相等的 androidapp://<packageName> 匹配。
   */
  fun findMatches(
    packageName: String?,
    webDomain: String?,
    webScheme: String? = null,
  ): List<AutofillEntryRecord> {
    val snapshot = lock.write {
      if (purgeIfExpiredLocked()) return emptyList()
      entries
    }

    val exact = mutableListOf<AutofillEntryRecord>()
    val secondary = mutableListOf<AutofillEntryRecord>()

    for (item in snapshot) {
      when (AutofillSecurityMatcher.matchScore(item, packageName, webDomain, webScheme)) {
        2 -> exact.add(item)
        1 -> secondary.add(item)
      }
    }
    return (exact + secondary).take(6)
  }
}
