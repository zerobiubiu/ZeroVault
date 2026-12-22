package com.zerovault.app.autofill

import android.app.AlertDialog
import android.app.assist.AssistStructure
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.autofill.AutofillManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.fragment.app.FragmentActivity
import com.zerovault.app.R
import com.zerovault.app.core.ByteEncoding
import com.zerovault.app.core.NativeCoreProvider
import com.zerovault.app.core.VaultSessionRepository
import com.zerovault.app.core.VaultUnlockCredentials
import com.zerovault.app.security.KeystoreAliasPolicy
import com.zerovault.app.security.KeystoreEnvelope
import com.zerovault.app.security.KeystoreVaultManager
import com.zerovault.app.security.SealedVaultStore
import com.zerovault.app.storage.PrivateFileStore
import com.zerovault.app.storage.ProfileStoreV1
import com.zerovault.app.storage.SettingsStoreV1
import com.zerovault.app.ui.theme.DarkColorInts
import com.zerovault.app.ui.theme.LightColorInts
import com.zerovault.app.ui.theme.OledColorInts
import com.zerovault.app.ui.theme.ZvColorInts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uniffi.vault_ffi.FfiException
import uniffi.vault_ffi.FfiPrecomputedKey
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 自动填充锁定态原生认证与回填页（彻底脱离 Compose/MainActivity）：
 * - 共享 design-tokens.json 生成的 ZvColorInts（自动适配浅色/深色/纯黑 OLED）；
 * - 直接调用 Rust VaultSessionRepository.unlockPrivate，0ms KDF 缓存指纹命中由 Rust 校验；
 * - 解锁后通过 NativeAutofillSessionQuery 按需读取字段并构建 FillResponse/Dataset 回填；
 * - 全程受 FLAG_SECURE 保护。
 */
@RequiresApi(Build.VERSION_CODES.O)
class AutofillAuthActivity : FragmentActivity() {

  companion object {
    const val EXTRA_TARGET_PACKAGE = "zv_autofill_target_pkg"
    const val EXTRA_TARGET_DOMAIN = "zv_autofill_target_domain"
    const val EXTRA_COPY_TOTP_ENTRY_ID = "zv_autofill_copy_totp_entry_id"
    const val EXTRA_OPEN_SEARCH = "zv_autofill_open_search"
    const val EXTRA_PICK_MODE = "zv_autofill_pick_mode"
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private lateinit var repository: VaultSessionRepository
  private lateinit var query: NativeAutofillSessionQuery
  private lateinit var privateStore: PrivateFileStore
  private lateinit var keystoreManager: KeystoreVaultManager
  private lateinit var tokens: ZvColorInts
  private var assistStructure: AssistStructure? = null
  private var completed = false
  private var passwordInput: EditText? = null
  private var statusView: TextView? = null
  private var actionButton: TextView? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() { finishCanceled() }
    })

    repository = NativeCoreProvider.repository(this)
    query = NativeAutofillSessionQuery(repository)
    privateStore = PrivateFileStore(repository.rootDir())
    keystoreManager = KeystoreVaultManager(this)
    tokens = resolveTokens()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      @Suppress("DEPRECATION")
      assistStructure = intent.getParcelableExtra(AutofillManager.EXTRA_ASSIST_STRUCTURE)
    }
    val copyTotpEntryId = intent.getStringExtra(EXTRA_COPY_TOTP_ENTRY_ID)
    val pickMode = intent.getBooleanExtra(EXTRA_PICK_MODE, false) ||
      intent.getBooleanExtra(EXTRA_OPEN_SEARCH, false)

    if (query.isUnlocked()) {
      handleUnlocked(copyTotpEntryId, pickMode)
      return
    }
    showUnlockUi(copyTotpEntryId, pickMode)
  }

  override fun onDestroy() {
    scope.cancel()
    passwordInput?.setText("")
    super.onDestroy()
  }

  private fun resolveTokens(): ZvColorInts {
    val themeMode = runCatching { SettingsStoreV1(privateStore).loadSettings().json.optString("themeMode", "system") }.getOrDefault("system")
    val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    return when (themeMode) {
      "light" -> LightColorInts
      "dark" -> DarkColorInts
      "oled" -> OledColorInts
      else -> if (systemDark) DarkColorInts else LightColorInts
    }
  }

  private fun makeRoundedBg(fill: Int, stroke: Int = Color.TRANSPARENT, strokeDp: Float = 1f, radiusDp: Int = 16): GradientDrawable =
    GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dpF(radiusDp.toFloat())
      setColor(fill)
      if (stroke != Color.TRANSPARENT) setStroke(dpF(strokeDp).toInt().coerceAtLeast(1), stroke)
    }

  private fun makeCapsuleButton(label: String, bg: Int, fg: Int, stroke: Int = Color.TRANSPARENT): TextView {
    val shape = makeRoundedBg(bg, stroke, 1f, 999)
    val ripple = RippleDrawable(ColorStateList.valueOf(tokens.ripple), shape, shape)
    return TextView(this).apply {
      text = label
      setTextColor(fg)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
      gravity = Gravity.CENTER
      minHeight = dp(48)
      setPadding(dp(20), dp(12), dp(20), dp(12))
      background = ripple
      isClickable = true
      isFocusable = true
    }
  }

  private fun buildCardShell(): Pair<FrameLayout, LinearLayout> {
    val backdrop = FrameLayout(this).apply {
      setBackgroundColor(tokens.scrim)
      setPadding(dp(20), dp(24), dp(20), dp(24))
      setOnClickListener { finishCanceled() }
    }
    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      background = makeRoundedBg(tokens.surface, tokens.border, 1f, 20)
      setPadding(dp(20), dp(24), dp(20), dp(20))
      isClickable = true
      layoutParams = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        Gravity.CENTER,
      )
    }
    backdrop.addView(card)
    return backdrop to card
  }

  private fun showUnlockUi(copyTotpEntryId: String?, pickMode: Boolean) {
    val profile = try {
      ProfileStoreV1(privateStore).defaultProfile()
    } catch (t: Throwable) {
      showFatalUi("档案配置损坏：${t.message}")
      return
    }
    val (backdrop, card) = buildCardShell()

    val iconWrap = FrameLayout(this).apply {
      background = makeRoundedBg(tokens.actionSubtle, tokens.borderSubtle, 1f, 14)
      layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(12) }
    }
    val shield = ImageView(this).apply {
      setImageResource(R.drawable.ic_zerovault_shield)
      contentDescription = null
      layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
    }
    iconWrap.addView(shield)
    card.addView(iconWrap)

    val title = TextView(this).apply {
      text = "解锁 ZeroVault"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
      setTypeface(Typeface.DEFAULT, Typeface.BOLD)
      setTextColor(tokens.text)
      gravity = Gravity.CENTER
    }
    card.addView(title, matchWrap())

    val subtitle = TextView(this).apply {
      text = profile?.optString("name", "")?.takeIf { it.isNotBlank() } ?: "默认密码库"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
      setTextColor(tokens.textMuted)
      gravity = Gravity.CENTER
      setPadding(0, dp(4), 0, dp(16))
    }
    card.addView(subtitle, matchWrap())

    if (profile == null) {
      val error = TextView(this).apply {
        text = "未找到密码库档案，请先在 ZeroVault 中完成配置。"
        setTextColor(tokens.dangerSubtleText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        background = makeRoundedBg(tokens.dangerSubtle, tokens.dangerSubtle, 1f, 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
      }
      card.addView(error, matchWrap(bottomMargin = dp(16)))
      val closeBtn = makeCapsuleButton("关闭", tokens.surface, tokens.text, tokens.borderStrong)
      closeBtn.setOnClickListener { finishCanceled() }
      card.addView(closeBtn, matchWrap())
      setContentView(backdrop)
      return
    }

    val passwordMode = profile.optString("lastPasswordMode", "password")
    val inputBg = StateListDrawable().apply {
      addState(intArrayOf(android.R.attr.state_focused), makeRoundedBg(tokens.surfaceNested, tokens.focusRing, 1.5f, 12))
      addState(intArrayOf(), makeRoundedBg(tokens.surfaceNested, tokens.borderSubtle, 1f, 12))
    }
    val input = EditText(this).apply {
      hint = if (passwordMode == "empty-password") "此档案使用显式空密码，直接解锁" else "请输入主密码"
      setHintTextColor(tokens.textMuted)
      setTextColor(tokens.text)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      typeface = Typeface.MONOSPACE
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      isSingleLine = true
      imeOptions = EditorInfo.IME_ACTION_DONE
      minHeight = dp(52)
      setPadding(dp(14), dp(12), dp(14), dp(12))
      background = inputBg
      visibility = if (passwordMode == "password") View.VISIBLE else View.GONE
    }
    passwordInput = input
    card.addView(input, matchWrap(bottomMargin = dp(10)))

    val status = TextView(this).apply {
      text = "解锁后立即回填当前表单，不启动主界面。"
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
      setTextColor(tokens.textSecondary)
      gravity = Gravity.START
    }
    statusView = status
    card.addView(status, matchWrap(bottomMargin = dp(16)))

    val unlockButton = makeCapsuleButton("解锁并填充", tokens.action, tokens.actionText)
    actionButton = unlockButton
    val triggerPasswordUnlock = {
      if (unlockButton.isEnabled) {
        val password = when (passwordMode) {
          "no-password" -> null
          "empty-password" -> ""
          else -> input.text.toString()
        }
        startPasswordUnlock(profile, password, copyTotpEntryId, pickMode)
      }
    }
    unlockButton.setOnClickListener { triggerPasswordUnlock() }
    input.setOnEditorActionListener { _, actionId, _ ->
      if (actionId == EditorInfo.IME_ACTION_DONE) {
        triggerPasswordUnlock()
        true
      } else false
    }
    card.addView(unlockButton, matchWrap(bottomMargin = dp(10)))

    val hasBiometricSealed = profile.optBoolean("biometricEnabled", false) &&
      privateStore.exists("sealed/${profile.optString("id")}.bio.json")
    if (hasBiometricSealed) {
      val bioButton = makeCapsuleButton("使用生物识别解锁", tokens.actionSubtle, tokens.actionSubtleText)
      bioButton.setOnClickListener {
        if (unlockButton.isEnabled) startBiometricUnlock(profile, copyTotpEntryId, pickMode)
      }
      card.addView(bioButton, matchWrap(bottomMargin = dp(10)))
    }

    val cancelButton = makeCapsuleButton("取消", tokens.surface, tokens.textSecondary, tokens.borderStrong)
    cancelButton.setOnClickListener { finishCanceled() }
    card.addView(cancelButton, matchWrap())
    setContentView(backdrop)
  }

  private fun showFatalUi(message: String) {
    val (backdrop, card) = buildCardShell()
    card.addView(TextView(this).apply {
      text = message
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      setTextColor(tokens.dangerSubtleText)
      background = makeRoundedBg(tokens.dangerSubtle, tokens.dangerSubtle, 1f, 12)
      setPadding(dp(12), dp(12), dp(12), dp(12))
    }, matchWrap(bottomMargin = dp(16)))
    val closeBtn = makeCapsuleButton("关闭", tokens.surface, tokens.text, tokens.borderStrong)
    closeBtn.setOnClickListener { finishCanceled() }
    card.addView(closeBtn, matchWrap())
    setContentView(backdrop)
  }

  private fun startPasswordUnlock(
    profile: JSONObject,
    password: String?,
    copyTotpEntryId: String?,
    pickMode: Boolean,
  ) {
    val status = statusView
    val button = actionButton
    button?.isEnabled = false
    button?.alpha = 0.55f
    status?.setTextColor(tokens.action)
    status?.text = "正在解锁…"
    scope.launch {
      var keyFile: ByteArray? = null
      try {
        val vaultId = profile.optString("id")
        keyFile = withContext(Dispatchers.IO) { loadKeyFile(profile, vaultId) }
        withContext(Dispatchers.IO) {
          repository.unlockPrivate(
            "vaults/$vaultId.kdbx",
            VaultUnlockCredentials(password = password, keyFile = keyFile),
          )
        }
        passwordInput?.setText("")
        handleUnlocked(copyTotpEntryId, pickMode)
      } catch (t: Throwable) {
        status?.setTextColor(tokens.danger)
        status?.text = friendlyError(t)
        button?.isEnabled = true
        button?.alpha = 1f
      } finally {
        keyFile?.fill(0)
      }
    }
  }

  private fun startBiometricUnlock(profile: JSONObject, copyTotpEntryId: String?, pickMode: Boolean) {
    val status = statusView
    val button = actionButton
    button?.isEnabled = false
    button?.alpha = 0.55f
    status?.setTextColor(tokens.action)
    status?.text = "等待生物识别验证…"
    scope.launch {
      try {
        val vaultId = profile.optString("id")
        val bytes = withContext(Dispatchers.IO) {
          privateStore.readBytes("sealed/$vaultId.bio.json")
        } ?: throw IllegalStateException("未找到生物识别封包，请使用主密码解锁")
        val envelope = KeystoreEnvelope.parse(bytes)
        val fullAlias = envelope.keyAlias?.takeIf { it.isNotBlank() }?.let {
          KeystoreAliasPolicy.validateFullBiometricAlias(it)
        } ?: KeystoreAliasPolicy.legacyBiometricAlias(vaultId)
        val plain = keystoreManager.unsealWithBiometric(
          this@AutofillAuthActivity,
          fullAlias,
          envelope,
          "解锁 ZeroVault",
          "验证指纹以解锁并自动填充",
        )
        val secret = try {
          SealedVaultStore.parseBiometricSecret(JSONObject(ByteEncoding.decodeUtf8Strict(plain)))
        } finally {
          plain.fill(0)
        }
        val keyFile = secret.keyFileBytes ?: withContext(Dispatchers.IO) { loadKeyFile(profile, vaultId) }
        val precomputed = if (secret.cachedKdfFingerprint != null && secret.cachedTransformedKey?.size == 32) {
          FfiPrecomputedKey(secret.cachedKdfFingerprint, secret.cachedTransformedKey!!)
        } else {
          null
        }
        try {
          withContext(Dispatchers.IO) {
            repository.unlockPrivate(
              "vaults/$vaultId.kdbx",
              VaultUnlockCredentials(password = secret.password, keyFile = keyFile),
              precomputed,
            )
          }
        } finally {
          keyFile?.fill(0)
          secret.cachedTransformedKey?.fill(0)
        }
        handleUnlocked(copyTotpEntryId, pickMode)
      } catch (t: Throwable) {
        status?.setTextColor(tokens.danger)
        status?.text = friendlyError(t)
        button?.isEnabled = true
        button?.alpha = 1f
      }
    }
  }

  private fun loadKeyFile(profile: JSONObject, vaultId: String): ByteArray? {
    val source = profile.optJSONObject("keyFileSource") ?: return null
    val sourceKind = source.optString("kind", "").trim().ifEmpty {
      source.optString("type", "none").trim()
    }.ifEmpty { "none" }
    return when (val type = sourceKind) {
      "none", "" -> null
      "local-saf" -> {
        val uriString = source.optString("uri", "")
        if (uriString.isBlank()) throw IllegalStateException("本地密钥文件 URI 缺失")
        val uri = Uri.parse(uriString)
        if (uri.scheme != "content") throw SecurityException("密钥文件仅允许 content:// 持久 URI")
        contentResolver.openInputStream(uri)?.use { readBounded(it, 1024 * 1024) }
          ?: throw IllegalStateException("无法读取本地密钥文件，请重新授权")
      }
      "webdav" -> {
        val sealedStore = SealedVaultStore(privateStore, keystoreManager)
        sealedStore.loadRemoteKeyFile(vaultId)
          ?: throw IllegalStateException("远程密钥文件封包未缓存，请先在 ZeroVault 中解锁一次")
      }
      else -> throw IllegalStateException("不支持的密钥文件来源：$type")
    }
  }

  private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    input.use { stream ->
      while (true) {
        val read = stream.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw IllegalStateException("密钥文件体积过大")
        out.write(buffer, 0, read)
      }
    }
    return out.toByteArray()
  }

  private fun buildParsedForm(): ZeroVaultAutofillService.ParsedForm? {
    val structure = assistStructure ?: return null
    val targetPkg = structure.activityComponent?.packageName
      ?: intent.getStringExtra(EXTRA_TARGET_PACKAGE)
    val trustedBrowser = AutofillSecurityMatcher.isTrustedBrowser(this, targetPkg)
    return ZeroVaultAutofillService.parseStructureStatic(structure, targetPkg, trustedBrowser, null)
  }

  private fun handleUnlocked(copyTotpEntryId: String?, pickMode: Boolean) {
    if (pickMode && copyTotpEntryId == null) {
      showCandidatePicker()
      return
    }
    scope.launch {
      try {
        if (copyTotpEntryId != null) {
          val fill = withContext(Dispatchers.IO) { query.readFillEntry(copyTotpEntryId) }
          val code = withContext(Dispatchers.IO) { query.readTotpCode(copyTotpEntryId) } ?: fill?.totpCode
          if (!code.isNullOrBlank()) {
            AutofillClipboard.copySensitive(
              this@AutofillAuthActivity,
              code,
              "ZeroVault 2FA",
              AutofillSessionStore.clipboardClearAfterMs(),
            )
          }
          val form = buildParsedForm()
          if (fill != null && form != null) {
            val dataset = ZeroVaultAutofillService.buildDatasetForEntry(this@AutofillAuthActivity, form, fill)
            if (dataset != null) {
              deliverDataset(dataset)
              return@launch
            }
          }
          finishCanceled()
          return@launch
        }

        val form = buildParsedForm()
        if (form == null) {
          finishCanceled()
          return@launch
        }
        val result = withContext(Dispatchers.IO) {
          query.queryCandidates(form.packageName, form.webDomain, form.webScheme)
        }
        when (result) {
          is AutofillQueryResult.Candidates -> {
            val fills = withContext(Dispatchers.IO) {
              result.entries.mapNotNull { query.readFillEntry(it.id) }
            }
            val response = ZeroVaultAutofillService.buildUnlockedFillResponse(
              this@AutofillAuthActivity,
              form,
              fills,
              null,
              null,
            )
            if (response != null) {
              deliverResponse(response)
            } else {
              finishCanceled()
            }
          }
          AutofillQueryResult.Locked -> showUnlockUi(copyTotpEntryId, pickMode)
          is AutofillQueryResult.Failed -> finishCanceled()
        }
      } catch (_: Throwable) {
        finishCanceled()
      }
    }
  }

  private fun showCandidatePicker() {
    val status = statusView
    status?.text = "正在加载凭据列表…"
    scope.launch {
      val candidates = withContext(Dispatchers.IO) { query.searchCandidates(null, 50) }
      if (candidates.isEmpty()) {
        Toast.makeText(this@AutofillAuthActivity, "没有可选择的凭据", Toast.LENGTH_SHORT).show()
        finishCanceled()
        return@launch
      }
      val labels = candidates.map { candidate ->
        val title = candidate.title.ifBlank { "未命名条目" }
        if (candidate.username.isBlank()) title else "$title · ${candidate.username}"
      }.toTypedArray()
      val dialogTheme = if (tokens.isDark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
      val dialog = AlertDialog.Builder(this@AutofillAuthActivity, dialogTheme)
        .setTitle("选择要填充的凭据")
        .setItems(labels) { _, which ->
          val candidate = candidates[which]
          scope.launch {
            val fill = withContext(Dispatchers.IO) { query.readFillEntry(candidate.id) }
            val form = buildParsedForm()
            if (fill != null && form != null) {
              val dataset = ZeroVaultAutofillService.buildDatasetForEntry(this@AutofillAuthActivity, form, fill)
              if (dataset != null) {
                deliverDataset(dataset)
                return@launch
              }
            }
            finishCanceled()
          }
        }
        .setNegativeButton("取消") { _, _ -> finishCanceled() }
        .setOnCancelListener { finishCanceled() }
        .create()
      dialog.show()
    }
  }

  private fun deliverResponse(response: android.service.autofill.FillResponse) {
    if (completed) return
    completed = true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, response))
    } else {
      setResult(RESULT_CANCELED)
    }
    finish()
  }

  private fun deliverDataset(dataset: android.service.autofill.Dataset) {
    if (completed) return
    completed = true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset))
    } else {
      setResult(RESULT_CANCELED)
    }
    finish()
  }

  private fun finishCanceled() {
    if (completed) return
    completed = true
    setResult(RESULT_CANCELED)
    finish()
  }

  private fun friendlyError(t: Throwable): String = when (t) {
    is FfiException.InvalidCredentials -> "主密码或密钥文件不正确，请重试"
    is FfiException.Locked -> "密码库已锁定，请重试"
    is FfiException.InvalidKeyfile -> "密钥文件格式无效或校验失败"
    is FfiException.ResourceLimit -> "资源超出安全上限"
    else -> t.message?.takeIf { it.isNotBlank() } ?: "解锁失败，请重试"
  }

  private fun matchWrap(bottomMargin: Int = 0) =
    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
      this.bottomMargin = bottomMargin
    }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
  private fun dpF(value: Float): Float = value * resources.displayMetrics.density
}
