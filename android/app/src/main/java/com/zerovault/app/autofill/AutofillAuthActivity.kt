package com.zerovault.app.autofill

import android.app.Activity
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.autofill.AutofillManager
import com.zerovault.app.MainActivity
import com.zerovault.app.MainApplication

/**
 * 自动填充锁定态认证中转与回填闭环页：
 * - 统一施加 FLAG_SECURE 防止认证过程被截屏；
 * - 监听 AutofillSessionStore 解锁事件：当用户在拉起的 MainActivity 中完成生物识别或主密码解锁后，
 *   立即根据系统注入的 EXTRA_ASSIST_STRUCTURE 构建匹配 FillResponse 并通过 EXTRA_AUTHENTICATION_RESULT 无缝回填。
 */
class AutofillAuthActivity : Activity() {

  companion object {
    const val EXTRA_TARGET_PACKAGE = "zv_autofill_target_pkg"
    const val EXTRA_TARGET_DOMAIN = "zv_autofill_target_domain"
  }

  private var assistStructure: AssistStructure? = null
  private var launchedMain = false
  private var completed = false

  private val unlockListener: () -> Unit = {
    runOnUiThread {
      if (!completed && !isFinishing && !isDestroyed) {
        deliverAutofillResultIfReady()
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (MainApplication.isSecureScreenEnabled()) {
      window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      @Suppress("DEPRECATION")
      assistStructure = intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE)
    }

    if (AutofillSessionStore.isUnlocked()) {
      deliverAutofillResultIfReady()
      return
    }

    AutofillSessionStore.addUnlockListener(unlockListener)
    launchedMain = true
    val mainIntent = Intent(this, MainActivity::class.java).apply {
      addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
      putExtra(EXTRA_TARGET_PACKAGE, intent.getStringExtra(EXTRA_TARGET_PACKAGE))
      putExtra(EXTRA_TARGET_DOMAIN, intent.getStringExtra(EXTRA_TARGET_DOMAIN))
    }
    startActivity(mainIntent)
  }

  override fun onResume() {
    super.onResume()
    if (completed) return
    if (AutofillSessionStore.isUnlocked()) {
      deliverAutofillResultIfReady()
    } else if (launchedMain) {
      // 用户从主界面返回但仍未解锁：取消本次自动填充认证
      finishCanceled()
    }
  }

  override fun onDestroy() {
    AutofillSessionStore.removeUnlockListener(unlockListener)
    super.onDestroy()
  }

  private fun deliverAutofillResultIfReady() {
    if (completed) return
    completed = true
    AutofillSessionStore.removeUnlockListener(unlockListener)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val structure = assistStructure
      if (structure != null) {
        val targetPkg = structure.activityComponent?.packageName
        val trustedBrowser = AutofillSecurityMatcher.isTrustedBrowser(this, targetPkg)
        val form = ZeroVaultAutofillService.parseStructureStatic(structure, targetPkg, trustedBrowser, null)
        if (form.hasFillableFields()) {
          val response = ZeroVaultAutofillService.buildUnlockedFillResponse(this, form, null, null)
          if (response != null) {
            val resultIntent = Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, response)
            setResult(RESULT_OK, resultIntent)
            finish()
            return
          }
        }
      }
    }
    setResult(RESULT_CANCELED)
    finish()
  }

  private fun finishCanceled() {
    if (completed) return
    completed = true
    AutofillSessionStore.removeUnlockListener(unlockListener)
    setResult(RESULT_CANCELED)
    finish()
  }
}
