package com.zerovault.app.storage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.zerovault.app.autofill.AutofillSessionStore
import com.zerovault.app.core.NativeCoreProvider
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进程级熄屏锁库守卫：应用启动即注册 ACTION_SCREEN_OFF，
 * 熄屏时立即调用 Rust VaultSession.lock() 并清空 legacy Autofill 会话，
 * 不等待 RN 壳回到前台；旧设置可通过 configure(false) 关闭。
 */
object AndroidScreenOffLockGuard {
  private val installed = AtomicBoolean(false)
  private val receiverRegistered = AtomicBoolean(false)

  @Volatile
  private var appContext: Context? = null

  private val controller: ScreenOffLockController by lazy {
    ScreenOffLockController(
      lockNativeSession = { appContext?.let { NativeCoreProvider.repository(it).lock() } },
      clearAutofillSession = { AutofillSessionStore.clear() },
      hasActiveSession = {
        val repoUnlocked = appContext?.let { !NativeCoreProvider.repository(it).isLocked() } ?: false
        repoUnlocked || AutofillSessionStore.isUnlocked()
      },
    )
  }

  private val screenOffReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      if (intent?.action != Intent.ACTION_SCREEN_OFF) return
      controller.onScreenOff()
    }
  }

  fun install(context: Context) {
    appContext = context.applicationContext
    if (installed.compareAndSet(false, true)) {
      controller.configure(true)
    }
    if (receiverRegistered.compareAndSet(false, true)) {
      try {
        ContextCompat.registerReceiver(
          context.applicationContext,
          screenOffReceiver,
          IntentFilter(Intent.ACTION_SCREEN_OFF),
          ContextCompat.RECEIVER_NOT_EXPORTED,
        )
      } catch (_: Exception) {
        receiverRegistered.set(false)
      }
    }
  }

  fun configure(enabled: Boolean) {
    val context = appContext
    if (enabled && context != null) install(context)
    controller.configure(enabled)
  }

  fun onSessionUnlocked() {
    controller.onSessionUnlocked()
  }

  fun consumeLegacyLockEvent(): Boolean = controller.consumeLegacyLockEvent()

  fun clearLegacyLockEvent() {
    controller.clearLegacyLockEvent()
  }
}
