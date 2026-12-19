package com.zerovault.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import com.zerovault.app.autofill.AutofillSessionStore
import com.zerovault.app.autofill.TrustedBrowserSettingsBootstrap
import com.zerovault.app.core.NativeCoreProvider
import com.zerovault.app.storage.AndroidNativeSessionAutoLockGuard
import com.zerovault.app.storage.AndroidScreenOffLockGuard
import com.zerovault.app.storage.PrivateFileStore
import java.io.File
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainApplication : Application() {
  companion object {
    private val secureScreenFlag = AtomicBoolean(true)
    private val startedActivities = AtomicInteger(0)
    private val activeActivities = Collections.synchronizedSet(mutableSetOf<WeakReference<Activity>>())

    fun isSecureScreenEnabled(): Boolean = secureScreenFlag.get()

    fun setSecureScreenEnabled(enabled: Boolean) {
      secureScreenFlag.set(enabled)
      val snapshot = synchronized(activeActivities) { activeActivities.mapNotNull { it.get() } }
      for (activity in snapshot) {
        if (!activity.isFinishing && !activity.isDestroyed) {
          activity.runOnUiThread {
            if (enabled) activity.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
          }
        }
      }
    }
  }

  override fun onCreate() {
    super.onCreate()
    val nativeRepository = NativeCoreProvider.repository(this)
    nativeRepository.addUnlockListener { AndroidScreenOffLockGuard.onSessionUnlocked() }
    AndroidNativeSessionAutoLockGuard.install(this)
    AndroidScreenOffLockGuard.install(this)
    try {
      TrustedBrowserSettingsBootstrap.apply(PrivateFileStore(File(filesDir, "zerovault")))
    } catch (_: Exception) {
      AutofillSessionStore.configurePrefs(30000, false, false)
    }
    registerActivityLifecycleCallbacks(
      object : ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
          activeActivities.add(WeakReference(activity))
          if (secureScreenFlag.get()) activity.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
          else activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        override fun onActivityStarted(activity: Activity) {
          if (startedActivities.getAndIncrement() == 0) {
            AndroidNativeSessionAutoLockGuard.onAppForegrounded()
            AutofillSessionStore.onAppForegrounded()
          }
        }
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {
          val remaining = startedActivities.decrementAndGet().coerceAtLeast(0)
          if (remaining == 0 && !activity.isChangingConfigurations) {
            AndroidNativeSessionAutoLockGuard.onAppBackgrounded(this@MainApplication)
            AutofillSessionStore.onAppBackgrounded()
          }
        }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {
          synchronized(activeActivities) { activeActivities.removeAll { it.get() == null || it.get() === activity } }
        }
      },
    )
  }
}
