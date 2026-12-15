package com.zerovault.app.security

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.ProviderException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 生物识别 Keystore 别名策略（抽离为纯函数便于 JVM 单元测试覆盖防回归）。
 */
internal object BiometricAliasPolicy {
  private val VERSIONED_ALIAS_REGEX = Regex("^zv_bio_.+_v\\d{10,}$")

  /**
   * 仅将带时间戳版本后缀（`_v<10+位数字>`）的密钥识别为启用 GCM AAD 的 v2 密钥；
   * 严禁使用 `contains("_v")`，否则会误命中旧版 0.1.3 别名 `zv_bio_vault_<id>` 中的 `_vault_`。
   */
  fun isVersionedAadAlias(fullAlias: String): Boolean = VERSIONED_ALIAS_REGEX.matches(fullAlias)
}

/**
 * ZeroVault 硬件安全与生物识别模块：
 * - 基于 Android Keystore（优先 StrongBox，回退 TEE）生成不可导出 AES-256-GCM 密钥；
 * - 生物识别密钥强制绑定 BiometricPrompt CryptoObject（BIOMETRIC_STRONG Class 3）并在生物特征变更时自动吊销；
 * - 设备密钥在 API 28+ 启用 setUnlockedDeviceRequired(true)，仅在设备解锁态允许访问；
 * - 支持版本化重绑防取消损坏旧密钥、GCM 12B IV 严格校验、AAD 上下文绑定与后台线程异步执行。
 */
class BiometricKeystoreModule(private val reactContext: ReactApplicationContext) :
  ReactContextBaseJavaModule(reactContext) {

  companion object {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private const val BIOMETRIC_PREFIX = "zv_bio_"
    private const val DEVICE_PREFIX = "zv_dev_"
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val promptInFlight = AtomicBoolean(false)

  override fun getName(): String = "ZeroVaultBiometric"

  override fun invalidate() {
    scope.cancel()
    super.invalidate()
  }

  private fun sanitizeAlias(prefix: String, alias: String): String {
    val trimmed = alias.trim()
    require(trimmed.isNotEmpty() && trimmed.length <= 96) { "Keystore 别名非法" }
    val clean = trimmed.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    // 仅当发生字符替换时附加短哈希避免碰撞，正常字母数字别名保持兼容
    val suffix = if (clean == trimmed) {
      clean
    } else {
      val hash = MessageDigest.getInstance("SHA-256")
        .digest(trimmed.toByteArray(Charsets.UTF_8))
        .take(4)
        .joinToString("") { "%02x".format(it) }
      "${clean.take(72)}_$hash"
    }
    return "$prefix$suffix"
  }

  private fun hasStrongBoxHardware(): Boolean {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
      reactContext.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
  }

  private fun loadKeyStore(): KeyStore {
    return KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
  }

  private fun isDeviceKeyguardSecure(): Boolean {
    return try {
      val km = reactContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
      km?.isDeviceSecure == true
    } catch (_: Exception) {
      false
    }
  }

  private fun createHardwareAesKey(
    fullAlias: String,
    requireBiometric: Boolean,
    allowUnlockedDeviceFlag: Boolean = true,
    allowStrongBox: Boolean = true,
  ): Pair<SecretKey, Boolean> {
    val keyStore = loadKeyStore()
    if (keyStore.containsAlias(fullAlias)) {
      keyStore.deleteEntry(fullAlias)
    }

    fun buildSpec(useStrongBox: Boolean): KeyGenParameterSpec {
      val builder = KeyGenParameterSpec.Builder(
        fullAlias,
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
      )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .setRandomizedEncryptionRequired(true)

      if (requireBiometric) {
        builder.setUserAuthenticationRequired(true)
        builder.setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        }
      } else if (allowUnlockedDeviceFlag && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && isDeviceKeyguardSecure()) {
        // 仅在设备已启用系统锁屏保护时要求解锁态访问，避免无锁屏设备触发 Keymaster 异常
        builder.setUnlockedDeviceRequired(true)
      }

      if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        builder.setIsStrongBoxBacked(true)
      }
      return builder.build()
    }

    val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    if (allowStrongBox && hasStrongBoxHardware()) {
      try {
        keyGen.init(buildSpec(useStrongBox = true))
        return keyGen.generateKey() to true
      } catch (_: StrongBoxUnavailableException) {
        // StrongBox 不可用或配额受限，安全回退 TEE
      } catch (_: ProviderException) {
        // 部分 OEM StrongBox Provider 异常，回退 TEE
      }
    }
    keyGen.init(buildSpec(useStrongBox = false))
    return keyGen.generateKey() to false
  }

  private fun formatCryptoFailureMessage(err: Throwable, fallback: String): String {
    val causeText = generateSequence(err) { it.cause }
      .mapNotNull { it.message?.takeIf { m -> m.isNotBlank() } }
      .joinToString(" | ")
    val lower = causeText.lowercase()
    return when {
      err is KeyPermanentlyInvalidatedException || lower.contains("permanently invalidated") ->
        "系统生物特征已变更，硬件密钥已自动吊销，请改用主密码解锁并在设置中重新启用生物识别。"
      err is UserNotAuthenticatedException || lower.contains("not authenticated") || lower.contains("device locked") ->
        "硬件密钥尚未通过当前生物识别授权（可能是系统安全芯片会话过期），请改用主密码解锁并在设置中重新开启生物识别。"
      err is IllegalBlockSizeException ->
        "硬件安全芯片加解密校验失败（Keystore 会话不可用），请改用主密码解锁并在设置中重新开启生物识别。"
      err is AEADBadTagException || lower.contains("verification_failed") || lower.contains("mac verification failed") ->
        "硬件密文完整性校验失败（密钥与封包版本不匹配），请改用主密码解锁并在设置中重新开启生物识别。"
      causeText.isNotBlank() -> "$fallback：$causeText"
      else -> fallback
    }
  }

  private fun getOrCreateDeviceKey(fullAlias: String): SecretKey {
    val keyStore = loadKeyStore()
    val existing = keyStore.getKey(fullAlias, null) as? SecretKey
    if (existing != null) return existing
    return createHardwareAesKey(fullAlias, requireBiometric = false).first
  }

  private fun mapBiometricErrorCode(errorCode: Int): String = when (errorCode) {
    BiometricPrompt.ERROR_USER_CANCELED,
    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
    BiometricPrompt.ERROR_CANCELED,
    -> "BIOMETRIC_CANCELED"

    BiometricPrompt.ERROR_LOCKOUT,
    BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
    -> "BIOMETRIC_LOCKOUT"

    else -> "BIOMETRIC_AUTH_ERROR"
  }

  @ReactMethod
  fun getCapability(promise: Promise) {
    try {
      val manager = BiometricManager.from(reactContext)
      val status = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
      val hardwarePresent = status != BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE &&
        status != BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED
      val enrolled = status == BiometricManager.BIOMETRIC_SUCCESS ||
        status == BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE
      val result = Arguments.createMap().apply {
        putBoolean("available", status == BiometricManager.BIOMETRIC_SUCCESS)
        putBoolean("hardwarePresent", hardwarePresent)
        putBoolean("enrolled", enrolled)
        putBoolean("strongBoxSupported", hasStrongBoxHardware())
        putInt("statusCode", status)
      }
      promise.resolve(result)
    } catch (e: Exception) {
      promise.reject("BIOMETRIC_CAPABILITY_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun sealWithBiometric(
    alias: String,
    plaintextB64: String,
    title: String,
    subtitle: String,
    promise: Promise,
  ) {
    val activity = reactContext.currentActivity as? FragmentActivity
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
      promise.reject("BIOMETRIC_NO_ACTIVITY", "当前没有可见的 Activity 用于展示生物认证弹窗")
      return
    }
    if (!promptInFlight.compareAndSet(false, true)) {
      promise.reject("BIOMETRIC_BUSY", "已有正在进行的生物认证弹窗")
      return
    }

    scope.launch {
      var plaintext: ByteArray? = null
      var stagedAlias: String? = null
      val settled = AtomicBoolean(false)

      fun finishResolve(value: Any?) {
        if (settled.compareAndSet(false, true)) {
          promptInFlight.set(false)
          promise.resolve(value)
        }
      }

      fun finishReject(code: String, message: String?, err: Throwable? = null) {
        if (settled.compareAndSet(false, true)) {
          promptInFlight.set(false)
          if (err != null) promise.reject(code, message, err) else promise.reject(code, message)
        }
      }

      try {
        val baseFullAlias = sanitizeAlias(BIOMETRIC_PREFIX, alias)
        // 使用版本化临时别名，避免用户取消认证时提前销毁旧生物密钥
        val newAlias = "${baseFullAlias}_v${System.currentTimeMillis()}"
        stagedAlias = newAlias
        plaintext = Base64.decode(plaintextB64, Base64.NO_WRAP)

        val (secretKey, strongBox) = createHardwareAesKey(newAlias, requireBiometric = true)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        // 关键约束：BiometricPrompt 认证完成前只能执行 cipher.init，严禁提前调用 updateAAD，否则 Keymaster 会抛 IllegalBlockSizeException
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)

        withContext(Dispatchers.Main) {
          if (activity.isFinishing || activity.isDestroyed) {
            plaintext?.fill(0)
            deleteAliasSilently(newAlias)
            finishReject("BIOMETRIC_NO_ACTIVITY", "认证窗口已关闭")
            return@withContext
          }

          val lifecycleObserver = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
              plaintext?.fill(0)
              deleteAliasSilently(newAlias)
              finishReject("BIOMETRIC_CANCELED", "认证页面已销毁")
            }
          }
          activity.lifecycle.addObserver(lifecycleObserver)

          val executor = ContextCompat.getMainExecutor(activity)
          val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
              override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                activity.lifecycle.removeObserver(lifecycleObserver)
                try {
                  val authedCipher = result.cryptoObject?.cipher
                    ?: throw IllegalStateException("系统未返回硬件认证后的 CryptoObject")
                  val plainBytes = plaintext ?: throw IllegalStateException("明文缓冲已释放")
                  // 在硬件生物识别授权完成后再写入 AAD 并执行 doFinal
                  authedCipher.updateAAD(newAlias.toByteArray(Charsets.UTF_8))
                  val ciphertext = authedCipher.doFinal(plainBytes)
                  val iv = authedCipher.iv
                  val payload = Arguments.createMap().apply {
                    putString("ivB64", Base64.encodeToString(iv, Base64.NO_WRAP))
                    putString("ciphertextB64", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                    putBoolean("strongBox", strongBox)
                    putString("keyAlias", newAlias)
                    putInt("version", 2)
                  }
                  // 加密成功后异步清理同前缀旧别名
                  scope.launch { cleanupOldBiometricAliases(baseFullAlias, keepAlias = newAlias) }
                  finishResolve(payload)
                } catch (e: Exception) {
                  scope.launch { deleteAliasSilently(newAlias) }
                  finishReject(
                    "BIOMETRIC_SEAL_FAILED",
                    formatCryptoFailureMessage(e, "生物识别硬件封包失败"),
                    e,
                  )
                } finally {
                  plaintext?.fill(0)
                }
              }

              override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                activity.lifecycle.removeObserver(lifecycleObserver)
                plaintext?.fill(0)
                scope.launch { deleteAliasSilently(newAlias) }
                finishReject(mapBiometricErrorCode(errorCode), errString.toString())
              }
            },
          )

          val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("取消")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

          prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        }
      } catch (e: Exception) {
        plaintext?.fill(0)
        stagedAlias?.let { deleteAliasSilently(it) }
        finishReject("BIOMETRIC_INIT_ERROR", formatCryptoFailureMessage(e, "生物识别初始化失败"), e)
      }
    }
  }

  @ReactMethod
  fun unsealWithBiometric(
    alias: String,
    ivB64: String,
    ciphertextB64: String,
    title: String,
    subtitle: String,
    promise: Promise,
  ) {
    val activity = reactContext.currentActivity as? FragmentActivity
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
      promise.reject("BIOMETRIC_NO_ACTIVITY", "当前没有可见的 Activity 用于展示生物认证弹窗")
      return
    }
    if (!promptInFlight.compareAndSet(false, true)) {
      promise.reject("BIOMETRIC_BUSY", "已有正在进行的生物认证弹窗")
      return
    }

    scope.launch {
      val settled = AtomicBoolean(false)

      fun finishResolve(value: Any?) {
        if (settled.compareAndSet(false, true)) {
          promptInFlight.set(false)
          promise.resolve(value)
        }
      }

      fun finishReject(code: String, message: String?, err: Throwable? = null) {
        if (settled.compareAndSet(false, true)) {
          promptInFlight.set(false)
          if (err != null) promise.reject(code, message, err) else promise.reject(code, message)
        }
      }

      try {
        // 兼容直接传入完整版本化别名（zv_bio_...）或原始短别名
        val fullAlias = if (alias.startsWith(BIOMETRIC_PREFIX)) {
          require(alias.matches(Regex("^zv_bio_[a-zA-Z0-9._-]{1,128}$"))) { "Keystore 别名非法" }
          alias
        } else {
          sanitizeAlias(BIOMETRIC_PREFIX, alias)
        }
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        require(iv.size == GCM_IV_BYTES) { "GCM IV 长度无效" }
        val ciphertext = Base64.decode(ciphertextB64, Base64.NO_WRAP)

        val keyStore = loadKeyStore()
        val secretKey = keyStore.getKey(fullAlias, null) as? SecretKey
        if (secretKey == null) {
          finishReject("KEY_NOT_FOUND", "硬件生物识别密钥不存在，请使用主密码重新解锁")
          return@launch
        }

        val useAad = BiometricAliasPolicy.isVersionedAadAlias(fullAlias)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        try {
          // 认证完成前严禁调用 updateAAD，必须留待 onAuthenticationSucceeded 内执行
          cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        } catch (invalidated: KeyPermanentlyInvalidatedException) {
          keyStore.deleteEntry(fullAlias)
          finishReject("KEY_INVALIDATED", "系统生物特征已变更，硬件密钥已自动吊销，请使用主密码重新绑定", invalidated)
          return@launch
        }

        withContext(Dispatchers.Main) {
          if (activity.isFinishing || activity.isDestroyed) {
            finishReject("BIOMETRIC_NO_ACTIVITY", "认证窗口已关闭")
            return@withContext
          }

          val lifecycleObserver = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
              finishReject("BIOMETRIC_CANCELED", "认证页面已销毁")
            }
          }
          activity.lifecycle.addObserver(lifecycleObserver)

          val executor = ContextCompat.getMainExecutor(activity)
          val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
              override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                activity.lifecycle.removeObserver(lifecycleObserver)
                var plain: ByteArray? = null
                try {
                  val authedCipher = result.cryptoObject?.cipher
                    ?: throw IllegalStateException("系统未返回硬件认证后的 CryptoObject")
                  if (useAad) {
                    authedCipher.updateAAD(fullAlias.toByteArray(Charsets.UTF_8))
                  }
                  plain = authedCipher.doFinal(ciphertext)
                  finishResolve(Base64.encodeToString(plain, Base64.NO_WRAP))
                } catch (e: Exception) {
                  finishReject(
                    "BIOMETRIC_UNSEAL_FAILED",
                    formatCryptoFailureMessage(e, "生物识别硬件解封失败"),
                    e,
                  )
                } finally {
                  plain?.fill(0)
                }
              }

              override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                activity.lifecycle.removeObserver(lifecycleObserver)
                finishReject(mapBiometricErrorCode(errorCode), errString.toString())
              }
            },
          )

          val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("改用主密码")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()

          prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        }
      } catch (e: Exception) {
        finishReject("BIOMETRIC_UNSEAL_INIT_ERROR", formatCryptoFailureMessage(e, "生物识别解封初始化失败"), e)
      }
    }
  }

  @ReactMethod
  fun sealDeviceSecret(alias: String, plaintextB64: String, promise: Promise) {
    scope.launch {
      var plain: ByteArray? = null
      try {
        plain = Base64.decode(plaintextB64, Base64.NO_WRAP)
        val fullAlias = sanitizeAlias(DEVICE_PREFIX, alias)
        val (ivBytes, encrypted) = try {
          val key = getOrCreateDeviceKey(fullAlias)
          val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
          cipher.init(Cipher.ENCRYPT_MODE, key)
          cipher.updateAAD(fullAlias.toByteArray(Charsets.UTF_8))
          cipher.iv to cipher.doFinal(plain)
        } catch (e: Exception) {
          if (e is IllegalBlockSizeException || e is UserNotAuthenticatedException || e is ProviderException) {
            // 部分 ROM 对 setUnlockedDeviceRequired / StrongBox 存在兼容缺陷，安全回退至标准 TEE 设备密钥
            val (fallbackKey, _) = createHardwareAesKey(
              fullAlias = fullAlias,
              requireBiometric = false,
              allowUnlockedDeviceFlag = false,
              allowStrongBox = false,
            )
            val fallbackCipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            fallbackCipher.init(Cipher.ENCRYPT_MODE, fallbackKey)
            fallbackCipher.updateAAD(fullAlias.toByteArray(Charsets.UTF_8))
            fallbackCipher.iv to fallbackCipher.doFinal(plain)
          } else {
            throw e
          }
        }
        val out = Arguments.createMap().apply {
          putString("ivB64", Base64.encodeToString(ivBytes, Base64.NO_WRAP))
          putString("ciphertextB64", Base64.encodeToString(encrypted, Base64.NO_WRAP))
          putInt("version", 2)
        }
        promise.resolve(out)
      } catch (e: Exception) {
        promise.reject("DEVICE_SEAL_FAILED", formatCryptoFailureMessage(e, "设备硬件封包失败"), e)
      } finally {
        plain?.fill(0)
      }
    }
  }

  @ReactMethod
  fun unsealDeviceSecret(alias: String, ivB64: String, ciphertextB64: String, promise: Promise) {
    scope.launch {
      var plain: ByteArray? = null
      try {
        val fullAlias = sanitizeAlias(DEVICE_PREFIX, alias)
        val keyStore = loadKeyStore()
        val key = keyStore.getKey(fullAlias, null) as? SecretKey
        if (key == null) {
          promise.reject("KEY_NOT_FOUND", "设备 Keystore 密钥不存在")
          return@launch
        }
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        require(iv.size == GCM_IV_BYTES) { "GCM IV 长度无效" }
        val ciphertext = Base64.decode(ciphertextB64, Base64.NO_WRAP)

        // 先按 v2（带 AAD）解封，若为旧版 v1 信封或厂商 Keymaster 差异则兼容回退无 AAD 解封
        plain = try {
          val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
          cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
          cipher.updateAAD(fullAlias.toByteArray(Charsets.UTF_8))
          cipher.doFinal(ciphertext)
        } catch (_: GeneralSecurityException) {
          val legacyCipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
          legacyCipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
          legacyCipher.doFinal(ciphertext)
        }
        promise.resolve(Base64.encodeToString(plain, Base64.NO_WRAP))
      } catch (e: Exception) {
        promise.reject("DEVICE_UNSEAL_FAILED", formatCryptoFailureMessage(e, "设备硬件解封失败"), e)
      } finally {
        plain?.fill(0)
      }
    }
  }

  @ReactMethod
  fun deleteKey(alias: String, biometric: Boolean, promise: Promise) {
    scope.launch {
      try {
        val prefix = if (biometric) BIOMETRIC_PREFIX else DEVICE_PREFIX
        val fullAlias = if (alias.startsWith(prefix)) alias else sanitizeAlias(prefix, alias)
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(fullAlias)) {
          keyStore.deleteEntry(fullAlias)
        }
        if (biometric && !alias.startsWith(prefix)) {
          cleanupOldBiometricAliases(fullAlias, keepAlias = null)
        }
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("KEYSTORE_DELETE_FAILED", e.message, e)
      }
    }
  }

  @ReactMethod
  fun hasKey(alias: String, biometric: Boolean, promise: Promise) {
    scope.launch {
      try {
        val prefix = if (biometric) BIOMETRIC_PREFIX else DEVICE_PREFIX
        val fullAlias = if (alias.startsWith(prefix)) alias else sanitizeAlias(prefix, alias)
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(fullAlias)) {
          promise.resolve(true)
          return@launch
        }
        val aliases = keyStore.aliases()
        while (aliases.hasMoreElements()) {
          val name = aliases.nextElement()
          if (name.startsWith("${fullAlias}_v")) {
            promise.resolve(true)
            return@launch
          }
        }
        promise.resolve(false)
      } catch (e: Exception) {
        promise.reject("KEYSTORE_CHECK_FAILED", e.message, e)
      }
    }
  }

  private fun deleteAliasSilently(fullAlias: String) {
    try {
      val ks = loadKeyStore()
      if (ks.containsAlias(fullAlias)) ks.deleteEntry(fullAlias)
    } catch (_: Exception) {
      // 忽略清理异常
    }
  }

  private fun cleanupOldBiometricAliases(baseFullAlias: String, keepAlias: String?) {
    try {
      val ks = loadKeyStore()
      val toDelete = mutableListOf<String>()
      val aliases = ks.aliases()
      while (aliases.hasMoreElements()) {
        val name = aliases.nextElement()
        if ((name == baseFullAlias || name.startsWith("${baseFullAlias}_v")) && name != keepAlias) {
          toDelete.add(name)
        }
      }
      for (old in toDelete) {
        ks.deleteEntry(old)
      }
    } catch (_: Exception) {
      // 忽略旧别名清理异常
    }
  }
}
