package com.zerovault.app

import android.os.Bundle
import androidx.activity.ComponentActivity

/** 仅 debug 构建的空白前台 Activity，用于验证 Android 13+ 剪贴板敏感标记与清除行为。 */
class ClipboardProbeActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(android.view.View(this))
  }
}
