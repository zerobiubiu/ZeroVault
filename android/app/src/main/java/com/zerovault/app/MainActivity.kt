package com.zerovault.app

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.core.view.WindowCompat
import com.facebook.react.ReactActivity
import com.facebook.react.ReactActivityDelegate
import com.facebook.react.defaults.DefaultNewArchitectureEntryPoint.fabricEnabled
import com.facebook.react.defaults.DefaultReactActivityDelegate
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ReactActivity() {

  companion object {
    const val EXTRA_OPEN_SEARCH = "com.zerovault.app.extra.OPEN_SEARCH"
    const val EXTRA_AUTOFILL_PICK_MODE = "zv_autofill_pick_mode"
    const val EXTRA_TARGET_PACKAGE = "zv_autofill_target_pkg"
    const val EXTRA_TARGET_DOMAIN = "zv_autofill_target_domain"

    private val pendingSearchRequest = AtomicBoolean(false)

    @Volatile
    private var pendingAutofillPick: Pair<String?, String?>? = null

    @Volatile
    private var pendingOpenUri: Pair<String, String>? = null

    fun consumeOpenSearchRequest(): Boolean = pendingSearchRequest.getAndSet(false)

    fun consumeAutofillPickRequest(): Pair<String?, String?>? {
      val current = pendingAutofillPick
      pendingAutofillPick = null
      return current
    }

    fun consumePendingOpenUri(): Pair<String, String>? {
      val current = pendingOpenUri
      pendingOpenUri = null
      return current
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    captureIntentFlags(intent)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(null)
    captureIntentFlags(intent)
    // 统一启用 Edge-to-Edge 并精确上报状态栏、刘海屏、挖孔屏及手势导航栏安全区
    WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      window.attributes = window.attributes.apply {
        layoutInDisplayCutoutMode =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
          } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
          }
      }
    }
    @Suppress("DEPRECATION")
    window.statusBarColor = Color.TRANSPARENT
    @Suppress("DEPRECATION")
    window.navigationBarColor = Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      // 关闭三键导航栏对比度蒙层，避免透明导航栏出现灰底
      window.isNavigationBarContrastEnforced = false
    }
    // 默认开启防截屏与最近任务缩略图隐藏，防止敏感密码外泄
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
  }

  private fun captureIntentFlags(intent: Intent?) {
    if (intent == null) return
    if (intent.getBooleanExtra(EXTRA_OPEN_SEARCH, false)) {
      pendingSearchRequest.set(true)
    }
    if (intent.getBooleanExtra(EXTRA_AUTOFILL_PICK_MODE, false)) {
      pendingAutofillPick =
        intent.getStringExtra(EXTRA_TARGET_PACKAGE) to intent.getStringExtra(EXTRA_TARGET_DOMAIN)
    }
    if (intent.action == Intent.ACTION_VIEW && intent.data != null) {
      val uri = intent.data!!
      var displayName = uri.lastPathSegment ?: "external.kdbx"
      try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
          if (cursor.moveToFirst()) {
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0) {
              cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
            }
          }
        }
      } catch (_: Exception) {
        // 无法查询显示名时回退为路径段或默认名
      }
      pendingOpenUri = uri.toString() to displayName
      try {
        contentResolver.takePersistableUriPermission(
          uri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
      } catch (_: Exception) {
        try {
          contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
          // 临时 URI 不支持持久授权，忽略
        }
      }
    }
  }

  override fun getMainComponentName(): String = "ZeroVault"

  override fun createReactActivityDelegate(): ReactActivityDelegate =
      DefaultReactActivityDelegate(this, mainComponentName, fabricEnabled)
}
