package com.zerovault.app.autofill

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.graphics.drawable.Icon as AndroidIcon
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.RemoteViews
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import com.zerovault.app.R
import com.zerovault.app.core.NativeCoreProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ZeroVault Android 系统级自动填充服务（API 26+，支持 Android 11+ Inline Suggestions）：
 * - 后台协程直接查询进程内 Rust VaultSession，绝不在系统回调线程阻塞或读取全库快照；
 * - 仅对通过包名 + 签名 SHA-256 指纹白名单校验的受信任浏览器采信 webDomain/webScheme；
 * - 过滤不可见（蜜罐）输入框，隔离跨源 iframe 混合表单；
 * - 锁态回填由原生 AutofillAuthActivity 完成，不拉起任何 React Native 组件。
 */
@RequiresApi(Build.VERSION_CODES.O)
class ZeroVaultAutofillService : AutofillService() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  internal data class ParsedForm(
    val packageName: String?,
    val webDomain: String?,
    val webScheme: String?,
    val crossOriginConflict: Boolean,
    val usernameIds: MutableList<AutofillId> = mutableListOf(),
    val passwordIds: MutableList<AutofillId> = mutableListOf(),
    val otpIds: MutableList<AutofillId> = mutableListOf(),
  ) {
    fun hasFillableFields(): Boolean = !crossOriginConflict &&
      (usernameIds.isNotEmpty() || passwordIds.isNotEmpty() || otpIds.isNotEmpty())
  }

  companion object {
    internal fun parseStructureStatic(
      structure: AssistStructure,
      packageName: String?,
      trustedBrowser: Boolean,
      cancellationSignal: CancellationSignal?,
    ): ParsedForm {
      val seenOrigins = linkedSetOf<Pair<String?, String>>()
      val usernameIds = mutableListOf<AutofillId>()
      val passwordIds = mutableListOf<AutofillId>()
      val otpIds = mutableListOf<AutofillId>()

      fun traverse(
        node: AssistStructure.ViewNode,
        inheritedDomain: String?,
        inheritedScheme: String?,
        ancestorVisible: Boolean,
      ) {
        if (cancellationSignal?.isCanceled == true) return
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
        if (isVisible && autofillId != null && node.autofillType == View.AUTOFILL_TYPE_TEXT) {
          val hints = node.autofillHints?.map { it.lowercase() }.orEmpty()
          val idEntry = node.idEntry?.lowercase() ?: ""
          val hintText = node.hint?.lowercase() ?: ""
          val inputType = node.inputType
          val isPasswordInput = isPasswordInputTypeStatic(inputType)

          val isOtpField = hints.any {
            it.contains("smsotp") ||
              it.contains("otp") ||
              it.contains("2fa") ||
              it.contains("onetimecode")
          } ||
            idEntry.contains("otp") ||
            idEntry.contains("totp") ||
            idEntry.contains("2fa") ||
            idEntry.contains("verify_code") ||
            idEntry.contains("captcha_otp") ||
            hintText.contains("验证码") ||
            hintText.contains("动态码") ||
            hintText.contains("两步") ||
            hintText.contains("二次验证") ||
            hintText.contains("2fa") ||
            hintText.contains("one-time")

          var matched = false
          when {
            isOtpField -> {
              otpIds.add(autofillId)
              matched = true
            }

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
        otpIds = otpIds,
      )
    }

    /** 锁态响应：仅返回认证入口 PendingIntent，认证完成后由原生 Activity 返回 FillResponse。 */
    internal fun buildLockedFillResponse(
      context: Context,
      form: ParsedForm,
      inlineRequest: InlineSuggestionsRequest? = null,
    ): FillResponse {
      val responseBuilder = FillResponse.Builder()
      val allIds = (form.usernameIds + form.passwordIds + form.otpIds).toTypedArray()
      val authIntent = Intent(context, AutofillAuthActivity::class.java).apply {
        putExtra(AutofillAuthActivity.EXTRA_TARGET_PACKAGE, form.packageName)
        putExtra(AutofillAuthActivity.EXTRA_TARGET_DOMAIN, form.webDomain)
      }
      val flags = PendingIntent.FLAG_UPDATE_CURRENT or
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
      val sender = PendingIntent.getActivity(context, 1001, authIntent, flags).intentSender
      val title = "解锁 ZeroVault"
      val subtitle = form.webDomain ?: form.packageName ?: "验证身份以自动填充"
      val presentation = buildRowPresentationStatic(context, title, subtitle)

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        inlineRequest != null &&
        inlineRequest.inlinePresentationSpecs.isNotEmpty()
      ) {
        val inlineAuth = buildInlinePresentationStatic(
          context,
          inlineRequest.inlinePresentationSpecs[0],
          title,
          subtitle,
          requestCode = 1999,
        )
        if (inlineAuth != null) {
          @Suppress("DEPRECATION")
          responseBuilder.setAuthentication(allIds, sender, presentation, inlineAuth)
        } else {
          @Suppress("DEPRECATION")
          responseBuilder.setAuthentication(allIds, sender, presentation)
        }
      } else {
        @Suppress("DEPRECATION")
        responseBuilder.setAuthentication(allIds, sender, presentation)
      }
      if (form.passwordIds.isNotEmpty()) {
        val saveType = if (form.usernameIds.isNotEmpty()) {
          SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
        } else {
          SaveInfo.SAVE_DATA_TYPE_PASSWORD
        }
        val saveBuilder = SaveInfo.Builder(saveType, form.passwordIds.toTypedArray())
        if (form.usernameIds.isNotEmpty()) {
          saveBuilder.setOptionalIds(form.usernameIds.toTypedArray())
        }
        responseBuilder.setSaveInfo(saveBuilder.build())
      }
      return responseBuilder.build()
    }

    /**
     * 已解锁响应：使用按需读取的字段集合组装 Dataset（≤6 条内联候选），并保留显式搜索入口。
     */
    internal fun buildUnlockedFillResponse(
      context: Context,
      form: ParsedForm,
      entries: List<AutofillFillEntry>,
      inlineRequest: InlineSuggestionsRequest? = null,
      cancellationSignal: CancellationSignal? = null,
    ): FillResponse? {
      if (!form.hasFillableFields()) return null
      val responseBuilder = FillResponse.Builder()
      val inlineSpecs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && inlineRequest != null) {
        inlineRequest.inlinePresentationSpecs
      } else {
        emptyList()
      }
      val maxInline = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && inlineRequest != null) {
        inlineRequest.maxSuggestionCount
      } else {
        0
      }

      val copyTotpEnabled = AutofillSessionStore.isCopyTotpEnabled()
      var addedAnyRow = false

      entries.forEachIndexed { idx, entry ->
        if (cancellationSignal?.isCanceled == true) return null
        val title = entry.title.ifBlank { "ZeroVault 凭据" }
        val hasTotpCode = !entry.totpCode.isNullOrBlank()
        val entryHasTotp = copyTotpEnabled && hasTotpCode
        val otpFillCode = if (form.otpIds.isNotEmpty() && hasTotpCode) entry.totpCode else null
        val baseSubtitle = if (entry.username.isNotBlank()) entry.username else entry.url
        val subtitle = if (entryHasTotp) "${baseSubtitle.ifBlank { "凭据" }} · 自动复制 2FA" else baseSubtitle
        val presentation = buildRowPresentationStatic(context, title, subtitle)
        val inlinePresentation = if (
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
          idx < maxInline &&
          inlineSpecs.isNotEmpty()
        ) {
          val spec = inlineSpecs[idx.coerceAtMost(inlineSpecs.lastIndex)]
          buildInlinePresentationStatic(context, spec, title, subtitle, requestCode = 2000 + idx)
        } else {
          null
        }

        @Suppress("DEPRECATION")
        val datasetBuilder = Dataset.Builder(presentation)
        var attached = false
        for (uid in form.usernameIds) {
          if (entry.username.isNotEmpty()) {
            setDatasetValue(datasetBuilder, uid, entry.username, presentation, inlinePresentation)
            attached = true
          }
        }
        for (pid in form.passwordIds) {
          if (entry.password.isNotEmpty()) {
            setDatasetValue(datasetBuilder, pid, entry.password, presentation, inlinePresentation)
            attached = true
          }
        }
        if (otpFillCode != null) {
          for (oid in form.otpIds) {
            setDatasetValue(datasetBuilder, oid, otpFillCode, presentation, inlinePresentation)
            attached = true
          }
        }
        if (attached) {
          if (entryHasTotp) {
            val copyIntent = Intent(context, AutofillAuthActivity::class.java).apply {
              putExtra(AutofillAuthActivity.EXTRA_TARGET_PACKAGE, form.packageName)
              putExtra(AutofillAuthActivity.EXTRA_TARGET_DOMAIN, form.webDomain)
              putExtra(AutofillAuthActivity.EXTRA_COPY_TOTP_ENTRY_ID, entry.id)
            }
            val copyFlags = PendingIntent.FLAG_UPDATE_CURRENT or
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            datasetBuilder.setAuthentication(
              PendingIntent.getActivity(context, 4000 + idx, copyIntent, copyFlags).intentSender,
            )
          }
          responseBuilder.addDataset(datasetBuilder.build())
          addedAnyRow = true
        }
      }

      // 搜索入口使用 dataset 级认证而不是 response 级 authentication：
      // 后者会让框架把整个响应当作待认证并隐藏已有候选 dataset。
      if (form.hasFillableFields()) {
        val searchIntent = Intent(context, AutofillAuthActivity::class.java).apply {
          putExtra(AutofillAuthActivity.EXTRA_OPEN_SEARCH, true)
          putExtra(AutofillAuthActivity.EXTRA_PICK_MODE, true)
          putExtra(AutofillAuthActivity.EXTRA_TARGET_PACKAGE, form.packageName)
          putExtra(AutofillAuthActivity.EXTRA_TARGET_DOMAIN, form.webDomain)
        }
        val searchFlags = PendingIntent.FLAG_UPDATE_CURRENT or
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val searchSender = PendingIntent.getActivity(context, 1099, searchIntent, searchFlags).intentSender
        val title = "在 ZeroVault 中搜索其他凭据…"
        val subtitle = form.webDomain ?: form.packageName ?: "打开密码库手动搜索"
        val presentation = buildRowPresentationStatic(context, title, subtitle)
        val searchBuilder = Dataset.Builder(presentation)
        val allIds = form.usernameIds + form.passwordIds + form.otpIds
        for (id in allIds) {
          @Suppress("DEPRECATION")
          searchBuilder.setValue(id, null, presentation)
        }
        searchBuilder.setAuthentication(searchSender)
        responseBuilder.addDataset(searchBuilder.build())
        addedAnyRow = true
      }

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

      return if (!addedAnyRow && saveType == 0) null else responseBuilder.build()
    }

    internal fun buildDatasetForEntry(
      context: Context,
      form: ParsedForm,
      entry: AutofillFillEntry,
    ): Dataset? {
      val title = entry.title.ifBlank { "ZeroVault 凭据" }
      val subtitle = if (entry.username.isNotBlank()) entry.username else entry.url
      val presentation = buildRowPresentationStatic(context, title, subtitle)
      val totpCode = if (form.otpIds.isNotEmpty()) entry.totpCode else null
      @Suppress("DEPRECATION")
      val builder = Dataset.Builder(presentation)
      var attached = false
      for (uid in form.usernameIds) {
        if (entry.username.isNotEmpty()) {
          @Suppress("DEPRECATION")
          builder.setValue(uid, AutofillValue.forText(entry.username), presentation)
          attached = true
        }
      }
      for (pid in form.passwordIds) {
        if (entry.password.isNotEmpty()) {
          @Suppress("DEPRECATION")
          builder.setValue(pid, AutofillValue.forText(entry.password), presentation)
          attached = true
        }
      }
      if (!totpCode.isNullOrEmpty()) {
        for (oid in form.otpIds) {
          @Suppress("DEPRECATION")
          builder.setValue(oid, AutofillValue.forText(totpCode), presentation)
          attached = true
        }
      }
      return if (attached) builder.build() else null
    }

    @Suppress("DEPRECATION")
    private fun setDatasetValue(
      builder: Dataset.Builder,
      id: AutofillId,
      value: String,
      presentation: RemoteViews,
      inlinePresentation: InlinePresentation?,
    ) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && inlinePresentation != null) {
        builder.setValue(id, AutofillValue.forText(value), presentation, inlinePresentation)
      } else {
        builder.setValue(id, AutofillValue.forText(value), presentation)
      }
    }

    internal fun buildRowPresentationStatic(context: Context, title: String, subtitle: String): RemoteViews {
      return RemoteViews(context.packageName, R.layout.autofill_suggestion_item).apply {
        setTextViewText(R.id.autofill_title, title)
        if (subtitle.isBlank()) {
          setViewVisibility(R.id.autofill_subtitle, View.GONE)
        } else {
          setViewVisibility(R.id.autofill_subtitle, View.VISIBLE)
          setTextViewText(R.id.autofill_subtitle, subtitle)
        }
      }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    @SuppressLint("RestrictedApi")
    internal fun buildInlinePresentationStatic(
      context: Context,
      spec: InlinePresentationSpec,
      title: String,
      subtitle: String,
      requestCode: Int,
    ): InlinePresentation? {
      return try {
        val styles = UiVersions.getVersions(spec.style)
        if (!styles.contains(UiVersions.INLINE_UI_VERSION_1)) return null
        val attributionIntent = PendingIntent.getActivity(
          context,
          requestCode,
          Intent(context, AutofillAuthActivity::class.java),
          PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val contentBuilder = InlineSuggestionUi.newContentBuilder(attributionIntent)
          .setTitle(title)
        if (subtitle.isNotBlank()) {
          contentBuilder.setSubtitle(subtitle)
        }
        try {
          contentBuilder.setStartIcon(AndroidIcon.createWithResource(context, R.drawable.ic_zerovault_shield))
        } catch (_: Exception) {
          // 部分厂商输入法不支持起始图标时自动降级为纯文本卡片
        }
        contentBuilder.setContentDescription("$title $subtitle")
        InlinePresentation(contentBuilder.build().slice, spec, false)
      } catch (_: Exception) {
        null
      }
    }

    private fun isPasswordInputTypeStatic(inputType: Int): Boolean {
      val variation = inputType and InputType.TYPE_MASK_VARIATION
      val cls = inputType and InputType.TYPE_MASK_CLASS
      return (cls == InputType.TYPE_CLASS_TEXT && (
        variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
          variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
          variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }
  }

  override fun onDestroy() {
    serviceScope.cancel()
    super.onDestroy()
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
    if (targetPkg == null || targetPkg == packageName || !AutofillSessionStore.enabled) {
      callback.onSuccess(null)
      return
    }
    val trustedBrowser = AutofillSecurityMatcher.isTrustedBrowser(this, targetPkg)
    val form = parseStructureStatic(structure, targetPkg, trustedBrowser, cancellationSignal)
    if (cancellationSignal.isCanceled) return
    if (!form.hasFillableFields()) {
      callback.onSuccess(null)
      return
    }
    val inlineRequest = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      request.inlineSuggestionsRequest
    } else {
      null
    }
    val query = NativeAutofillSessionQuery(NativeCoreProvider.repository(this))
    serviceScope.launch {
      if (cancellationSignal.isCanceled) return@launch
      val result = withContext(Dispatchers.IO) {
        query.queryCandidates(form.packageName, form.webDomain, form.webScheme)
      }
      if (cancellationSignal.isCanceled) return@launch
      when (result) {
        AutofillQueryResult.Locked -> {
          callback.onSuccess(buildLockedFillResponse(this@ZeroVaultAutofillService, form, inlineRequest))
        }
        is AutofillQueryResult.Failed -> {
          callback.onSuccess(null)
        }
        is AutofillQueryResult.Candidates -> {
          val entries = withContext(Dispatchers.IO) {
            result.entries.mapNotNull { query.readFillEntry(it.id) }
          }
          if (cancellationSignal.isCanceled) return@launch
          val response = buildUnlockedFillResponse(
            this@ZeroVaultAutofillService,
            form,
            entries,
            inlineRequest,
            cancellationSignal,
          )
          if (!cancellationSignal.isCanceled) {
            callback.onSuccess(response)
          }
        }
      }
    }
  }

  override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
    if (!AutofillSessionStore.enabled) {
      callback.onFailure("已关闭自动填充")
      return
    }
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
        if (
          isPasswordInputTypeStatic(node.inputType) ||
          hints.any { it.contains("password") } ||
          idEntry.contains("password")
        ) {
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
}
