package com.zerovault.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import com.facebook.react.PackageList
import com.facebook.react.ReactApplication
import com.facebook.react.ReactHost
import com.facebook.react.ReactNativeApplicationEntryPoint.loadReactNative
import com.facebook.react.defaults.DefaultReactHost.getDefaultReactHost
import com.zerovault.app.autofill.AutofillSessionStore
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainApplication : Application(), ReactApplication {

  companion object {
    private val secureScreenFlag = AtomicBoolean(true)
    private val startedActivities = AtomicInteger(0)
    private val activeActivities = Collections.synchronizedSet(mutableSetOf<WeakReference<Activity>>())

    fun isSecureScreenEnabled(): Boolean = secureScreenFlag.get()

    fun setSecureScreenEnabled(enabled: Boolean) {
      secureScreenFlag.set(enabled)
      val snapshot = synchronized(activeActivities) {
        activeActivities.mapNotNull { it.get() }
      }
      for (activity in snapshot) {
        if (!activity.isFinishing && !activity.isDestroyed) {
          activity.runOnUiThread {
            if (enabled) {
              activity.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
              activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
          }
        }
      }
    }
  }

  override val reactHost: ReactHost by lazy {
    getDefaultReactHost(
      context = applicationContext,
      packageList =
        PackageList(this).packages.apply {
          add(ZeroVaultPackage())
        },
    )
  }

  override fun onCreate() {
    super.onCreate()
    registerActivityLifecycleCallbacks(
      object : ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
          activeActivities.add(WeakReference(activity))
          if (secureScreenFlag.get()) {
            activity.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
          } else {
            activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
          }
        }

        override fun onActivityStarted(activity: Activity) {
          val prev = startedActivities.getAndIncrement()
          if (prev == 0) {
            AutofillSessionStore.onAppForegrounded()
          }
        }

        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}

        override fun onActivityStopped(activity: Activity) {
          val remaining = startedActivities.decrementAndGet().coerceAtLeast(0)
          if (remaining == 0 && !activity.isChangingConfigurations) {
            AutofillSessionStore.onAppBackgrounded()
          }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

        override fun onActivityDestroyed(activity: Activity) {
          synchronized(activeActivities) {
            activeActivities.removeAll { it.get() == null || it.get() === activity }
          }
        }
      },
    )
    loadReactNative(this)
  }
}
