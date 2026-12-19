package com.zerovault.app.storage

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 剪贴板端口（便于 JVM 单测精确复现代次竞态）。 */
interface ClipboardPort {
  fun setSensitive(text: String, label: String)
  fun clear()
  fun addListener(listener: () -> Unit)
  fun removeListener(listener: () -> Unit)
}

fun interface ClearScheduler {
  fun schedule(delayMs: Long, action: () -> Unit): () -> Unit
}

/**
 * 敏感剪贴板定时清除守卫（F13 修复）：
 * - 设置剪贴板前记录外部代次 before，监听器只在真实剪贴板变化时递增；
 * - 清除任务仅在 generation == before + 1（只发生本次自己写入对应的那一次变化）时清空；
 * - 用户随后复制任何内容都会使代次 >= before + 2，绝不误清用户新剪贴板；
 * - 同一时间仅保留一个待执行清除任务，新的敏感复制自动取消前一个任务。
 */
class ClipboardGuard(
  private val port: ClipboardPort,
  private val scheduler: ClearScheduler,
) {
  private val generation = AtomicLong(0L)
  private val registered = AtomicBoolean(false)
  private val listener: () -> Unit = { generation.incrementAndGet() }
  private var cancelPending: (() -> Unit)? = null

  @Synchronized
  fun copySensitive(text: String, label: String, clearAfterMs: Long): Boolean {
    return try {
      ensureListener()
      cancelPending?.invoke()
      cancelPending = null
      val before = generation.get()
      port.setSensitive(text, label)
      if (clearAfterMs > 0L) {
        cancelPending = scheduler.schedule(clearAfterMs) {
          synchronized(this) {
            cancelPending = null
            if (generation.get() == before + 1L) {
              try {
                port.clear()
              } catch (_: Throwable) {
                // 忽略后台清理异常
              }
            }
          }
        }
      }
      true
    } catch (_: Throwable) {
      false
    }
  }

  @Synchronized
  fun destroy() {
    cancelPending?.invoke()
    cancelPending = null
    if (registered.compareAndSet(true, false)) {
      try {
        port.removeListener(listener)
      } catch (_: Throwable) {
        // 忽略反注册异常
      }
    }
  }

  private fun ensureListener() {
    if (registered.compareAndSet(false, true)) {
      port.addListener(listener)
    }
  }
}

/** Android ClipboardManager 端口：写入 API 33 EXTRA_IS_SENSITIVE，历史版本写兼容 key。 */
class AndroidClipboardPort(context: Context) : ClipboardPort {
  private val appContext = context.applicationContext
  private val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
  private val listeners = java.util.concurrent.ConcurrentHashMap<() -> Unit, ClipboardManager.OnPrimaryClipChangedListener>()

  override fun setSensitive(text: String, label: String) {
    val clip = ClipData.newPlainText(label, text)
    clip.description.extras = PersistableBundle().apply {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
      } else {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
      }
    }
    clipboard.setPrimaryClip(clip)
  }

  override fun clear() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      clipboard.clearPrimaryClip()
    } else {
      clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
    }
  }

  override fun addListener(listener: () -> Unit) {
    if (listeners.containsKey(listener)) return
    val platform = ClipboardManager.OnPrimaryClipChangedListener { listener() }
    listeners[listener] = platform
    clipboard.addPrimaryClipChangedListener(platform)
  }

  override fun removeListener(listener: () -> Unit) {
    val platform = listeners.remove(listener) ?: return
    try {
      clipboard.removePrimaryClipChangedListener(platform)
    } catch (_: Throwable) {
      // 忽略反注册异常
    }
  }
}

class MainHandlerClearScheduler : ClearScheduler {
  private val handler = Handler(Looper.getMainLooper())
  override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
    val runnable = Runnable { action() }
    handler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    return { handler.removeCallbacks(runnable) }
  }
}
