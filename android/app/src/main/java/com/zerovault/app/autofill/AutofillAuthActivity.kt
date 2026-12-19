package com.zerovault.app.autofill

import android.app.AlertDialog
import android.app.assist.AssistStructure
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.autofill.AutofillManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.fragment.app.FragmentActivity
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
 * 自动填充锁定态原生认证与回填页（阶段 2，彻底脱离 RN/MainActivity）：
 * - 程序化原生 UI 输入主密码或使用生物识别硬件解封旧 sealed 信封；
 * - 直接调用 Rust VaultSessionRepository.unlockPrivate，0ms KDF 缓存指纹命中由 Rust 校验；
 * - 解锁后通过 NativeAutofillSessionQuery 按需读取字段并构建 FillResponse/Dataset 回填；
 * - 搜索/选择凭据使用原生列表对话框，不拉起任何 React Native 组件。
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
  private var assistStructure: AssistStructure? = null
  private var completed = false
  private var passwordInput: EditText? = null
  private var statusView: TextView? = null
  private var actionButton: Button? = null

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

  private fun showUnlockUi(copyTotpEntryId: String?, pickMode: Boolean) {
    val profile = try {
      ProfileStoreV1(privateStore).defaultProfile()
    } catch (t: Throwable) {
      showFatalUi("档案配置损坏：${t.message}")
      return
    }
    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(dp(24), dp(28), dp(24), dp(24))
      setBackgroundColor(Color.WHITE)
    }
    val title = TextView(this).apply {
      text = "解锁 ZeroVault"
      textSize = 20f
      setTextColor(Color.BLACK)
      gravity = Gravity.CENTER
    }
    root.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val subtitle = TextView(this).apply {
      text = profile?.optString("name", "")?.takeIf { it.isNotBlank() } ?: "默认密码库"
      textSize = 14f
      setTextColor(Color.DKGRAY)
      gravity = Gravity.CENTER
      setPadding(0, dp(6), 0, dp(16))
    }
    root.addView(subtitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    if (profile == null) {
      val error = TextView(this).apply {
        text = "未找到密码库档案，请先在 ZeroVault 中完成配置。"
        setTextColor(Color.RED)
        setPadding(0, dp(8), 0, dp(16))
      }
      root.addView(error)
      val cancel = Button(this).apply { text = "关闭"; setOnClickListener { finishCanceled() } }
      root.addView(cancel)
      setContentView(root)
      return
    }

    val passwordMode = profile.optString("lastPasswordMode", "password")
    val input = EditText(this).apply {
      hint = if (passwordMode == "empty-password") "此档案使用显式空密码，直接解锁" else "请输入主密码"
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
      isSingleLine = true
      visibility = if (passwordMode == "password") View.VISIBLE else View.GONE
    }
    passwordInput = input
    root.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val status = TextView(this).apply {
      text = "解锁后立即回填当前表单，全程不启动主界面。"
      textSize = 13f
      setTextColor(Color.DKGRAY)
      setPadding(0, dp(8), 0, dp(12))
    }
    statusView = status
    root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val unlockButton = Button(this).apply {
      text = "解锁并填充"
    }
    actionButton = unlockButton
    unlockButton.setOnClickListener {
      if (unlockButton.isEnabled) {
        val password = when (passwordMode) {
          "no-password" -> null
          "empty-password" -> ""
          else -> input.text.toString()
        }
        startPasswordUnlock(profile, password, copyTotpEntryId, pickMode)
      }
    }
    root.addView(unlockButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

    val hasBiometricSealed = profile.optBoolean("biometricEnabled", false) &&
      privateStore.exists("sealed/${profile.optString("id")}.bio.json")
    if (hasBiometricSealed) {
      val bioButton = Button(this).apply { text = "使用生物识别解锁" }
      bioButton.setOnClickListener {
        if (unlockButton.isEnabled) startBiometricUnlock(profile, copyTotpEntryId, pickMode)
      }
      root.addView(bioButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    val cancelButton = Button(this).apply {
      text = "取消"
      setOnClickListener { finishCanceled() }
    }
    root.addView(cancelButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    setContentView(root)
  }

  private fun showFatalUi(message: String) {
    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(dp(24), dp(24), dp(24), dp(24))
      setBackgroundColor(Color.WHITE)
    }
    root.addView(TextView(this).apply {
      text = message
      textSize = 16f
      setTextColor(Color.BLACK)
    })
    root.addView(Button(this).apply {
      text = "关闭"
      setOnClickListener { finishCanceled() }
    })
    setContentView(root)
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
        status?.text = friendlyError(t)
        button?.isEnabled = true
      } finally {
        keyFile?.fill(0)
      }
    }
  }

  private fun startBiometricUnlock(profile: JSONObject, copyTotpEntryId: String?, pickMode: Boolean) {
    val status = statusView
    val button = actionButton
    button?.isEnabled = false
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
        status?.text = friendlyError(t)
        button?.isEnabled = true
      }
    }
  }

  private fun loadKeyFile(profile: JSONObject, vaultId: String): ByteArray? {
    val source = profile.optJSONObject("keyFileSource") ?: return null
    // 旧版 profiles.json 的判别字段是 kind；兼容早期/测试数据里的 type。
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
          AutofillQueryResult.Locked -> {
            showUnlockUi(copyTotpEntryId, pickMode)
          }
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
      val dialog = AlertDialog.Builder(this@AutofillAuthActivity)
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

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
