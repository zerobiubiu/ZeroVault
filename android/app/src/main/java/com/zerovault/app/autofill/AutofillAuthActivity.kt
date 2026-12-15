package com.zerovault.app.autofill

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import com.zerovault.app.MainActivity
import com.zerovault.app.MainApplication

/**
 * 自动填充锁定态认证中转页：
 * - 统一施加 FLAG_SECURE 防止认证跳转过程被截屏；
 * - 启动主应用完成身份验证，解锁后返回原应用即可触发自动填充建议。
 */
class AutofillAuthActivity : Activity() {

  companion object {
    const val EXTRA_TARGET_PACKAGE = "zv_autofill_target_pkg"
    const val EXTRA_TARGET_DOMAIN = "zv_autofill_target_domain"
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (MainApplication.isSecureScreenEnabled()) {
      window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    val mainIntent = Intent(this, MainActivity::class.java).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      putExtra(EXTRA_TARGET_PACKAGE, intent.getStringExtra(EXTRA_TARGET_PACKAGE))
      putExtra(EXTRA_TARGET_DOMAIN, intent.getStringExtra(EXTRA_TARGET_DOMAIN))
    }
    startActivity(mainIntent)
    setResult(RESULT_CANCELED)
    finish()
  }
}
