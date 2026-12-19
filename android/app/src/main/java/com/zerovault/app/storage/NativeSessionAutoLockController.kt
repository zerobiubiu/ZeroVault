package com.zerovault.app.storage

/**
 * 应用退后台后的原生自动锁库控制器（F13）：
 * - timeoutMs < 0：仅手动锁库；0：立即原生锁库；>0：延迟到期后直接调用 Kotlin→Rust lock()；
 * - 回前台/重新进入 Activity 时取消未到期任务；使用 generation 丢弃过期的异步回调；
 * - 不依赖 React Native 协调器，即使 RN 尚未回到前台也会及时擦除 Rust 会话内存。
 */
class NativeSessionAutoLockController(
  private val lockSession: () -> Unit,
  private val schedule: (delayMs: Long, action: () -> Unit) -> () -> Unit,
) {
  private var cancelPending: (() -> Unit)? = null
  private var generation: Long = 0L

  @Synchronized
  fun onAppBackgrounded(timeoutMs: Long) {
    cancelPending?.invoke()
    cancelPending = null
    when {
      timeoutMs < 0L -> Unit
      timeoutMs == 0L -> {
        generation += 1
        lockSession()
      }
      else -> {
        val token = ++generation
        cancelPending = schedule(timeoutMs) {
          var shouldLock = false
          synchronized(this) {
            if (token == generation) {
              cancelPending = null
              shouldLock = true
            }
          }
          if (shouldLock) lockSession()
        }
      }
    }
  }

  @Synchronized
  fun onAppForegrounded() {
    generation += 1
    cancelPending?.invoke()
    cancelPending = null
  }

  @Synchronized
  fun hasPendingLock(): Boolean = cancelPending != null
}
