package com.zerovault.app.storage

import java.util.concurrent.atomic.AtomicBoolean

/**
 * 熄屏/锁屏即时锁库控制器（F13）：
 * - 熄屏广播到来时立刻调用原生 Rust VaultSession.lock() 清零内存，不等回前台；
 * - 仅当熄屏前存在活跃会话时才记录一次性 legacy 锁库事件，避免无会话时残留标志导致后续误锁；
 * - 新会话解锁/重新配置时必须调用 onSessionUnlocked()/configure 清理残留事件。
 */
class ScreenOffLockController(
  private val lockNativeSession: () -> Unit,
  private val clearAutofillSession: () -> Unit = {},
  private val hasActiveSession: () -> Boolean = { true },
  private val onAfterLock: (() -> Unit)? = null,
) {
  private val pendingLegacyLock = AtomicBoolean(false)

  @Volatile
  private var enabled: Boolean = false

  @Synchronized
  fun configure(enabled: Boolean) {
    this.enabled = enabled
    if (!enabled) pendingLegacyLock.set(false)
  }

  fun isEnabled(): Boolean = enabled

  /** 由 BroadcastReceiver.ACTION_SCREEN_OFF 调用；返回是否执行了锁库。可重复调用且幂等。 */
  @Synchronized
  fun onScreenOff(): Boolean {
    if (!enabled) return false
    val active = try {
      hasActiveSession()
    } catch (_: Throwable) {
      false
    }
    try {
      lockNativeSession()
    } finally {
      try {
        clearAutofillSession()
      } finally {
        if (active) pendingLegacyLock.set(true)
        onAfterLock?.invoke()
      }
    }
    return true
  }

  fun onSessionUnlocked() {
    pendingLegacyLock.set(false)
  }

  /** 旧 RN 协调器一次性消费熄屏事件。 */
  fun consumeLegacyLockEvent(): Boolean = pendingLegacyLock.getAndSet(false)

  fun clearLegacyLockEvent() {
    pendingLegacyLock.set(false)
  }
}
