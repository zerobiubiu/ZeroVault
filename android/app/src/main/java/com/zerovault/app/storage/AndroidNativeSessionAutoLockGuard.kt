package com.zerovault.app.storage

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.zerovault.app.autofill.AutofillSessionStore
import com.zerovault.app.core.NativeCoreProvider
import java.io.File

/**
 * 进程级原生自动锁库守卫：在 Activity 全部退后台时按 settings.json 的 autoLockTimeoutMs
 * 调度 Rust VaultSession.lock()，不等待 React Native 协调器。
 */
object AndroidNativeSessionAutoLockGuard {
  private const val DEFAULT_AUTO_LOCK_TIMEOUT_MS = 300_000L

  private val mainHandler = Handler(Looper.getMainLooper())
  private var appContext: Context? = null
  private var controller: NativeSessionAutoLockController? = null

  @Synchronized
  fun install(context: Context) {
    val applicationContext = context.applicationContext
    appContext = applicationContext
    if (controller != null) return
    controller = NativeSessionAutoLockController(
      lockSession = {
        val ctx = appContext
        if (ctx != null) {
          try {
            NativeCoreProvider.repository(ctx).lock()
          } catch (_: Throwable) {
            // 会话未初始化或被并发锁定：继续清理旧 Autofill 缓存
          }
          AutofillSessionStore.clear()
        }
      },
      schedule = { delayMs, action ->
        val runnable = Runnable { action() }
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
        val cancel = { mainHandler.removeCallbacks(runnable) }
        cancel
      },
    )
  }

  fun onAppBackgrounded(context: Context) {
    val ctx = appContext ?: context.applicationContext
    if (appContext == null) install(ctx)
    val timeoutMs = readAutoLockTimeoutMs(ctx)
    controller?.onAppBackgrounded(timeoutMs)
  }

  fun onAppForegrounded() {
    controller?.onAppForegrounded()
  }

  /** 仅测试/显式锁库时使用：立即取消待执行任务并调用原生锁库。 */
  @Synchronized
  fun resetForTests() {
    controller?.onAppForegrounded()
    controller = null
    appContext = null
  }

  private fun readAutoLockTimeoutMs(context: Context): Long {
    return try {
      val store = PrivateFileStore(File(context.filesDir, "zerovault"))
      val settings = SettingsStoreV1(store).loadSettings().json
      settings.optLong("autoLockTimeoutMs", DEFAULT_AUTO_LOCK_TIMEOUT_MS)
    } catch (_: Throwable) {
      // 配置损坏或不可读时使用零泄露默认值，不跳过锁库
      DEFAULT_AUTO_LOCK_TIMEOUT_MS
    }
  }
}
