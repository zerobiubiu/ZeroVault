package com.zerovault.app.autofill

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import com.zerovault.app.R

/**
 * ZeroVault Android 系统级自动填充服务（API 26+）：
 * - 仅对通过包名 + 签名白名单校验的受信任浏览器采信 webDomain/webScheme；
 * - 过滤不可见（蜜罐）输入框，隔离跨源 iframe 混合表单；
 * - 响应 cancellationSignal；保存凭据时不裁剪密码首尾空格。
 */
@RequiresApi(Build.VERSION_CODES.O)
class ZeroVaultAutofillService : AutofillService() {

  private data class ParsedForm(
    val packageName: String?,
    val webDomain: String?,
    val webScheme: String?,
    val crossOriginConflict: Boolean,
    val usernameIds: MutableList<AutofillId> = mutableListOf(),
    val passwordIds: MutableList<AutofillId> = mutableListOf(),
  ) {
    fun hasFillableFields(): Boolean = !crossOriginConflict && (usernameIds.isNotEmpty() || passwordIds.isNotEmpty())
  }

  override fun onFillRequest(
    request: FillRequest,
    cancellationSignal: CancellationSignal,
    callback: FillCallback,
  ) {
    if (cancellationSignal.isCanceled) return

    val latestContext = request.fillContexts.lastOrNull()
    val structure = latestContext?.structure
    if (structure == null) {
      callback.onSuccess(null)
      return
    }

    val targetPkg = structure.activityComponent?.packageName
    // 禁止对 ZeroVault 自身触发系统自动填充
    if (targetPkg == packageName) {
      callback.onSuccess(null)
      return
    }

    val trustedBrowser = AutofillSecurityMatcher.isTrustedBrowser(this, targetPkg)
    val form = parseStructure(structure, targetPkg, trustedBrowser, cancellationSignal)
    if (cancellationSignal.isCanceled) return
    if (!form.hasFillableFields()) {
      callback.onSuccess(null)
      return
    }

    val responseBuilder = FillResponse.Builder()
    val allIds = (form.usernameIds + form.passwordIds).toTypedArray()

    if (!AutofillSessionStore.isUnlocked()) {
      val authIntent = Intent(this, AutofillAuthActivity::class.java).apply {
        putExtra(AutofillAuthActivity.EXTRA_TARGET_PACKAGE, form.packageName)
        putExtra(AutofillAuthActivity.EXTRA_TARGET_DOMAIN, form.webDomain)
      }
      val flags = PendingIntent.FLAG_UPDATE_CURRENT or
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
      val sender = PendingIntent.getActivity(this, 1001, authIntent, flags).intentSender
      val presentation = buildRowPresentation("解锁 ZeroVault 以填充密码", form.webDomain ?: form.packageName ?: "点击验证身份")
      responseBuilder.setAuthentication(allIds, sender, presentation)
      callback.onSuccess(responseBuilder.build())
      return
    }

    val matches = AutofillSessionStore.findMatches(form.packageName, form.webDomain, form.webScheme)
    for (entry in matches) {
      if (cancellationSignal.isCanceled) return
      val subtitle = if (entry.username.isNotBlank()) entry.username else entry.url
      val presentation = buildRowPresentation(entry.title.ifBlank { "ZeroVault 凭据" }, subtitle)
      val datasetBuilder = Dataset.Builder(presentation)
      var attached = false

      for (uid in form.usernameIds) {
        if (entry.username.isNotEmpty()) {
          datasetBuilder.setValue(uid, AutofillValue.forText(entry.username), presentation)
          attached = true
        }
      }
      for (pid in form.passwordIds) {
        if (entry.password.isNotEmpty()) {
          datasetBuilder.setValue(pid, AutofillValue.forText(entry.password), presentation)
          attached = true
        }
      }
      if (attached) {
        responseBuilder.addDataset(datasetBuilder.build())
      }
    }

    // 注册保存凭据监听：优先仅将密码框设为必填，账号框设为可选，避免单密码修改页无法触发保存
    val saveType = when {
      form.usernameIds.isNotEmpty() && form.passwordIds.isNotEmpty() ->
        SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
      form.passwordIds.isNotEmpty() -> SaveInfo.SAVE_DATA_TYPE_PASSWORD
      else -> 0
    }
    if (saveType != 0 && form.passwordIds.isNotEmpty()) {
      val saveBuilder = SaveInfo.Builder(saveType, form.passwordIds.toTypedArray())
      if (form.usernameIds.isNotEmpty()) {
        saveBuilder.setOptionalIds(form.usernameIds.toTypedArray())
      }
      responseBuilder.setSaveInfo(saveBuilder.build())
    }

    if (matches.isEmpty() && saveType == 0) {
      callback.onSuccess(null)
    } else {
      callback.onSuccess(responseBuilder.build())
    }
  }

  override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
    val structure = request.fillContexts.lastOrNull()?.structure
    if (structure == null) {
      callback.onFailure("未检测到可保存的表单内容")
      return
    }
    val targetPkg = structure.activityComponent?.packageName ?: "unknown"
    val trustedBrowser = AutofillSecurityMatcher.isTrustedBrowser(this, targetPkg)
    val extracted = extractSubmittedCredentials(structure, trustedBrowser)
    if (extracted.second.isBlank() && extracted.third.isEmpty()) {
      callback.onFailure("未发现有效账号或密码字段")
      return
    }
    AutofillSessionStore.recordPendingSave(
      PendingAutofillSave(
        packageName = targetPkg,
        webDomain = extracted.first,
        username = extracted.second,
        password = extracted.third,
        capturedAt = System.currentTimeMillis(),
      ),
    )
    callback.onSuccess()
  }

  private fun buildRowPresentation(title: String, subtitle: String): RemoteViews {
    return RemoteViews(packageName, R.layout.autofill_suggestion_item).apply {
      setTextViewText(R.id.autofill_title, title)
      setTextViewText(R.id.autofill_subtitle, subtitle)
    }
  }

  private fun parseStructure(
    structure: AssistStructure,
    packageName: String?,
    trustedBrowser: Boolean,
    cancellationSignal: CancellationSignal,
  ): ParsedForm {
    val seenOrigins = linkedSetOf<Pair<String?, String>>()
    val usernameIds = mutableListOf<AutofillId>()
    val passwordIds = mutableListOf<AutofillId>()

    fun traverse(
      node: AssistStructure.ViewNode,
      inheritedDomain: String?,
      inheritedScheme: String?,
      ancestorVisible: Boolean,
    ) {
      if (cancellationSignal.isCanceled) return
      val isVisible = ancestorVisible && node.visibility == View.VISIBLE

      val nodeDomain = if (trustedBrowser && !node.webDomain.isNullOrBlank()) {
        node.webDomain?.trim()?.lowercase()
      } else {
        inheritedDomain
      }
      val nodeScheme = if (trustedBrowser && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !node.webScheme.isNullOrBlank()) {
        node.webScheme?.trim()?.lowercase()
      } else {
        inheritedScheme
      }

      val autofillId = node.autofillId
      // 严格过滤不可见视图，防范页面隐藏蜜罐字段套取自动填充凭据
      if (isVisible && autofillId != null && node.autofillType == View.AUTOFILL_TYPE_TEXT) {
        val hints = node.autofillHints?.map { it.lowercase() }.orEmpty()
        val idEntry = node.idEntry?.lowercase() ?: ""
        val hintText = node.hint?.lowercase() ?: ""
        val inputType = node.inputType
        val isPasswordInput = isPasswordInputType(inputType)

        var matched = false
        when {
          hints.any { it.contains("password") } ||
            isPasswordInput ||
            idEntry.contains("password") ||
            idEntry.contains("passwd") ||
            hintText.contains("密码") ||
            hintText.contains("password") -> {
            passwordIds.add(autofillId)
            matched = true
          }

          hints.any { it.contains("username") || it.contains("email") } ||
            idEntry.contains("username") ||
            idEntry.contains("email") ||
            idEntry.contains("account") ||
            idEntry.contains("login") ||
            hintText.contains("账号") ||
            hintText.contains("用户名") ||
            hintText.contains("邮箱") ||
            hintText.contains("email") -> {
            usernameIds.add(autofillId)
            matched = true
          }
        }

        if (matched && trustedBrowser && nodeDomain != null) {
          seenOrigins.add(nodeScheme to nodeDomain)
        }
      }

      for (i in 0 until node.childCount) {
        traverse(node.getChildAt(i), nodeDomain, nodeScheme, isVisible)
      }
    }

    for (i in 0 until structure.windowNodeCount) {
      traverse(structure.getWindowNodeAt(i).rootViewNode, null, null, true)
    }

    // 若同一页面内可填充字段跨越多个不同 web origin（典型跨源 iframe 劫持），拒绝自动填充
    val distinctDomains = seenOrigins.map { it.second }.toSet()
    val crossOriginConflict = distinctDomains.size > 1
    val primaryOrigin = seenOrigins.firstOrNull()

    return ParsedForm(
      packageName = packageName,
      webDomain = if (crossOriginConflict) null else primaryOrigin?.second,
      webScheme = if (crossOriginConflict) null else primaryOrigin?.first,
      crossOriginConflict = crossOriginConflict,
      usernameIds = usernameIds,
      passwordIds = passwordIds,
    )
  }

  private fun extractSubmittedCredentials(
    structure: AssistStructure,
    trustedBrowser: Boolean,
  ): Triple<String?, String, String> {
    var domain: String? = null
    var username = ""
    var password = ""

    fun traverse(node: AssistStructure.ViewNode, inheritedDomain: String?, ancestorVisible: Boolean) {
      val isVisible = ancestorVisible && node.visibility == View.VISIBLE
      val currentDomain = if (trustedBrowser && !node.webDomain.isNullOrBlank()) {
        node.webDomain?.trim()?.lowercase()
      } else {
        inheritedDomain
      }

      val rawValue = node.autofillValue?.takeIf { it.isText }?.textValue?.toString()
      if (isVisible && !rawValue.isNullOrEmpty()) {
        val hints = node.autofillHints?.map { it.lowercase() }.orEmpty()
        val idEntry = node.idEntry?.lowercase() ?: ""
        if (isPasswordInputType(node.inputType) || hints.any { it.contains("password") } || idEntry.contains("password")) {
          // 保留密码原样（绝不 .trim() 截断合法首尾空格）
          if (password.isEmpty()) {
            password = rawValue
            if (domain == null && currentDomain != null) domain = currentDomain
          }
        } else if (
          hints.any { it.contains("username") || it.contains("email") } ||
          idEntry.contains("username") ||
          idEntry.contains("email") ||
          idEntry.contains("login")
        ) {
          val trimmedUser = rawValue.trim()
          if (username.isEmpty() && trimmedUser.isNotEmpty()) {
            username = trimmedUser
            if (domain == null && currentDomain != null) domain = currentDomain
          }
        }
      }
      for (i in 0 until node.childCount) {
        traverse(node.getChildAt(i), currentDomain, isVisible)
      }
    }

    for (i in 0 until structure.windowNodeCount) {
      traverse(structure.getWindowNodeAt(i).rootViewNode, null, true)
    }
    return Triple(domain, username, password)
  }

  private fun isPasswordInputType(inputType: Int): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    val cls = inputType and InputType.TYPE_MASK_CLASS
    return (cls == InputType.TYPE_CLASS_TEXT && (
      variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
        variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
        variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
      )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
  }
}
