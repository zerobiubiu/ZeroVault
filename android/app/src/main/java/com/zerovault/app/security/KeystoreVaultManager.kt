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
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.zerovault.app.core.ByteEncoding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.security.ProviderException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class KeystoreOperationException(
  val code: String,
  message: String,
  cause: Throwable? = null,
) : Exception(message, cause)

/**
 * 纯 Kotlin 硬件密钥与生物识别 Keystore 管理器（去 RN 胶水）：
 * - 保留旧别名/前缀/sanitize/AAD 规则与 StrongBox→TEE 回退；
 * - 生物识别密钥绑定 Class 3 BiometricPrompt CryptoObject，AAD 仅在认证成功后写入；
 * - 设备密钥 API 28+ 支持 unlockedDeviceRequired 并在 OEM 异常时回退标准 TEE；
 * - 别名删除按基础前缀清理全部历史版本；并发密钥创建/回退在进程内加锁。
 */
class KeystoreVaultManager(private val context: Context) : KeystoreSecretDecryptor {
  companion object {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
  }

  private val keyStoreLock = Any()
  private val promptInFlight = AtomicBoolean(false)

  fun capability(): KeystoreCapability {
    val status = BiometricManager.from(context)
      .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
    return KeystoreCapability(
      available = status == BiometricManager.BIOMETRIC_SUCCESS,
      strongBoxSupported = hasStrongBoxHardware(),
      statusCode = status,
    )
  }

  fun hasStrongBoxHardware(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
      context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

  /** 按旧规则解密任意信封内容；useAad 决定是否执行 AAD 绑定。 */
  override fun decrypt(fullAlias: String, iv: ByteArray, ciphertext: ByteArray, useAad: Boolean): ByteArray {
    require(iv.size == GCM_IV_BYTES) { "GCM IV 必须为 12 字节" }
    val secretKey = loadKeyStore().getKey(fullAlias, null) as? SecretKey
      ?: throw KeystoreOperationException("KEY_NOT_FOUND", "Keystore 密钥不存在：$fullAlias")
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
    if (useAad) cipher.updateAAD(fullAlias.toByteArray(Charsets.UTF_8))
    return try {
      cipher.doFinal(ciphertext)
    } catch (e: KeyPermanentlyInvalidatedException) {
      deleteAliasSilently(fullAlias)
      throw KeystoreOperationException(
        "KEY_INVALIDATED",
        "系统生物特征已变更，硬件密钥已自动吊销，请使用主密码重新绑定",
        e,
      )
    } catch (e: AEADBadTagException) {
      throw KeystoreOperationException("AEAD_BAD_TAG", "硬件密文完整性校验失败", e)
    }
  }

  /** 设备密钥加密（sealed/webdav、rkey 与设备级封包）：使用 AAD 的 v2 格式。 */
  fun sealDevicePayload(alias: String, plaintext: ByteArray): KeystoreEnvelope {
    val fullAlias = KeystoreAliasPolicy.resolveFullDeviceAlias(alias)
    val (iv, ciphertext) = synchronized(keyStoreLock) {
      try {
        val key = getOrCreateDeviceKeyLocked(fullAlias)
        encryptWithDeviceKey(key, fullAlias, plaintext)
      } catch (e: Exception) {
        if (e is IllegalBlockSizeException || e is UserNotAuthenticatedException || e is ProviderException) {
          val fallback = createHardwareAesKeyLocked(
            fullAlias = fullAlias,
            requireBiometric = false,
            allowUnlockedDeviceFlag = false,
            allowStrongBox = false,
          ).first
          encryptWithDeviceKey(fallback, fullAlias, plaintext)
        } else {
          throw KeystoreOperationException("DEVICE_SEAL_FAILED", "设备硬件封包失败：${e.message}", e)
        }
      }
    }
    return KeystoreEnvelope(
      ivB64 = ByteEncoding.base64Encode(iv),
      ciphertextB64 = ByteEncoding.base64Encode(ciphertext),
      version = 2,
    )
  }

  /** 设备密钥解封：兼容 v2（带 AAD）与旧 v1（无 AAD）信封。 */
  fun unsealDevicePayload(alias: String, envelope: KeystoreEnvelope): ByteArray {
    val fullAlias = KeystoreAliasPolicy.resolveFullDeviceAlias(alias)
    val iv = envelope.ivBytes()
    val ciphertext = envelope.ciphertextBytes()
    return try {
      decrypt(fullAlias, iv, ciphertext, useAad = true)
    } catch (_: Exception) {
      decrypt(fullAlias, iv, ciphertext, useAad = false)
    }
  }

  /** 生物识别封包：生成版本化临时别名，认证成功后写入 AAD 并清理旧版本。 */
  suspend fun sealWithBiometric(
    activity: FragmentActivity,
    alias: String,
    plaintext: ByteArray,
    title: String,
    subtitle: String,
  ): KeystoreEnvelope {
    if (activity.isFinishing || activity.isDestroyed) {
      plaintext.fill(0)
      throw KeystoreOperationException("BIOMETRIC_NO_ACTIVITY", "当前没有可用于生物识别的 Activity")
    }
    if (!promptInFlight.compareAndSet(false, true)) {
      plaintext.fill(0)
      throw KeystoreOperationException("BIOMETRIC_BUSY", "已有正在进行的生物认证弹窗")
    }
    val baseFullAlias = if (alias.startsWith(KeystoreAliasPolicy.BIOMETRIC_PREFIX)) {
      KeystoreAliasPolicy.baseBiometricAlias(alias)
    } else {
      KeystoreAliasPolicy.sanitizeAlias(KeystoreAliasPolicy.BIOMETRIC_PREFIX, alias)
    }
    val newAlias = "${baseFullAlias}_v${System.currentTimeMillis()}"
    var staged = true
    try {
      val (secretKey, strongBox) = synchronized(keyStoreLock) {
        createHardwareAesKeyLocked(newAlias, requireBiometric = true)
      }
      val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
      cipher.init(Cipher.ENCRYPT_MODE, secretKey)
      val authed = authenticateWithPrompt(activity, cipher, title, subtitle)
      val iv = authed.iv
      val ciphertext = try {
        authed.updateAAD(newAlias.toByteArray(Charsets.UTF_8))
        authed.doFinal(plaintext)
      } catch (e: Exception) {
        throw KeystoreOperationException("BIOMETRIC_SEAL_FAILED", "生物识别硬件封包失败：${e.message}", e)
      }
      staged = false
      synchronized(keyStoreLock) {
        cleanupOldBiometricAliasesLocked(baseFullAlias, keepAlias = newAlias)
      }
      return KeystoreEnvelope(
        ivB64 = ByteEncoding.base64Encode(iv),
        ciphertextB64 = ByteEncoding.base64Encode(ciphertext),
        strongBox = strongBox,
        keyAlias = newAlias,
        version = 2,
      )
    } finally {
      plaintext.fill(0)
      if (staged) deleteAliasSilently(newAlias)
      promptInFlight.set(false)
    }
  }

  /** 生物识别解封：按别名版本决定是否使用 AAD；支持旧 v1（无 AAD）信封。 */
  suspend fun unsealWithBiometric(
    activity: FragmentActivity,
    fullAlias: String,
    envelope: KeystoreEnvelope,
    title: String,
    subtitle: String,
  ): ByteArray {
    if (activity.isFinishing || activity.isDestroyed) {
      throw KeystoreOperationException("BIOMETRIC_NO_ACTIVITY", "当前没有可用于生物识别的 Activity")
    }
    if (!promptInFlight.compareAndSet(false, true)) {
      throw KeystoreOperationException("BIOMETRIC_BUSY", "已有正在进行的生物认证弹窗")
    }
    try {
      val safeAlias = if (fullAlias.startsWith(KeystoreAliasPolicy.BIOMETRIC_PREFIX)) {
        KeystoreAliasPolicy.validateFullBiometricAlias(fullAlias)
      } else {
        KeystoreAliasPolicy.sanitizeAlias(KeystoreAliasPolicy.BIOMETRIC_PREFIX, fullAlias)
      }
      val secretKey = loadKeyStore().getKey(safeAlias, null) as? SecretKey
        ?: throw KeystoreOperationException("KEY_NOT_FOUND", "硬件生物识别密钥不存在，请使用主密码重新解锁")
      val iv = envelope.ivBytes()
      val ciphertext = envelope.ciphertextBytes()
      val useAad = KeystoreAliasPolicy.isVersionedAadAlias(safeAlias)
      val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
      cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
      val authed = authenticateWithPrompt(activity, cipher, title, subtitle)
      return try {
        if (useAad) authed.updateAAD(safeAlias.toByteArray(Charsets.UTF_8))
        authed.doFinal(ciphertext)
      } catch (e: Exception) {
        throw KeystoreOperationException("BIOMETRIC_UNSEAL_FAILED", "生物识别硬件解封失败：${e.message}", e)
      }
    } finally {
      promptInFlight.set(false)
    }
  }

  /** 删除密钥：生物识别按基础前缀清理全部版本；设备密钥精确删除。 */
  fun deleteKey(alias: String, biometric: Boolean) {
    synchronized(keyStoreLock) {
      val keyStore = loadKeyStore()
      val existing = allAliases(keyStore)
      val targets = if (biometric) {
        KeystoreAliasPolicy.matchingBiometricAliases(alias, existing)
      } else {
        KeystoreAliasPolicy.matchingDeviceAliases(alias, existing)
      }
      for (target in targets) {
        try {
          if (keyStore.containsAlias(target)) keyStore.deleteEntry(target)
        } catch (_: Exception) {
          // 单个别名清理失败不阻断其它版本
        }
      }
    }
  }

  fun hasKey(alias: String, biometric: Boolean): Boolean {
    val existing = synchronized(keyStoreLock) { allAliases(loadKeyStore()) }
    return if (biometric) {
      KeystoreAliasPolicy.matchingBiometricAliases(alias, existing).isNotEmpty()
    } else {
      KeystoreAliasPolicy.matchingDeviceAliases(alias, existing).isNotEmpty()
    }
  }

  /** 给 RN 桥接模块复用的共享别名/清理辅助。 */
  fun cleanupBiometricAliases(alias: String) {
    synchronized(keyStoreLock) {
      val base = KeystoreAliasPolicy.baseBiometricAlias(alias)
      cleanupOldBiometricAliasesLocked(base, keepAlias = null)
    }
  }

  private fun encryptWithDeviceKey(key: SecretKey, fullAlias: String, plaintext: ByteArray): Pair<ByteArray, ByteArray> {
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, key)
    cipher.updateAAD(fullAlias.toByteArray(Charsets.UTF_8))
    return cipher.iv to cipher.doFinal(plaintext)
  }

  private fun loadKeyStore(): KeyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }

  private fun allAliases(keyStore: KeyStore): List<String> {
    val out = ArrayList<String>()
    val aliases = keyStore.aliases()
    while (aliases.hasMoreElements()) out.add(aliases.nextElement())
    return out
  }

  private fun isDeviceKeyguardSecure(): Boolean {
    return try {
      val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
      km?.isDeviceSecure == true
    } catch (_: Exception) {
      false
    }
  }

  private fun createHardwareAesKeyLocked(
    fullAlias: String,
    requireBiometric: Boolean,
    allowUnlockedDeviceFlag: Boolean = true,
    allowStrongBox: Boolean = true,
  ): Pair<SecretKey, Boolean> {
    val keyStore = loadKeyStore()
    if (keyStore.containsAlias(fullAlias)) keyStore.deleteEntry(fullAlias)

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
        // 回退 TEE
      } catch (_: ProviderException) {
        // 部分 OEM StrongBox 异常，回退 TEE
      }
    }
    keyGen.init(buildSpec(useStrongBox = false))
    return keyGen.generateKey() to false
  }

  private fun getOrCreateDeviceKeyLocked(fullAlias: String): SecretKey {
    val existing = loadKeyStore().getKey(fullAlias, null) as? SecretKey
    if (existing != null) return existing
    return createHardwareAesKeyLocked(fullAlias, requireBiometric = false).first
  }

  private fun cleanupOldBiometricAliasesLocked(baseFullAlias: String, keepAlias: String?) {
    try {
      val keyStore = loadKeyStore()
      for (name in allAliases(keyStore)) {
        if ((name == baseFullAlias || name.startsWith("${baseFullAlias}_v")) && name != keepAlias) {
          try {
            keyStore.deleteEntry(name)
          } catch (_: Exception) {
            // 忽略单个旧别名清理异常
          }
        }
      }
    } catch (_: Exception) {
      // 忽略清理异常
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

  private suspend fun authenticateWithPrompt(
    activity: FragmentActivity,
    cipher: Cipher,
    title: String,
    subtitle: String,
  ): Cipher = withContext(Dispatchers.Main.immediate) {
    suspendCancellableCoroutine { continuation ->
      if (activity.isFinishing || activity.isDestroyed) {
        continuation.resumeWithException(KeystoreOperationException("BIOMETRIC_NO_ACTIVITY", "认证页面已关闭"))
        return@suspendCancellableCoroutine
      }
      var settled = false
      val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
          if (!settled) {
            settled = true
            continuation.resumeWithException(KeystoreOperationException("BIOMETRIC_CANCELED", "认证页面已销毁"))
          }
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
            if (settled) return
            settled = true
            val authedCipher = result.cryptoObject?.cipher
            if (authedCipher == null) {
              continuation.resumeWithException(
                KeystoreOperationException("BIOMETRIC_NO_CIPHER", "系统未返回硬件认证后的 CryptoObject"),
              )
            } else {
              continuation.resume(authedCipher)
            }
          }

          override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            activity.lifecycle.removeObserver(lifecycleObserver)
            if (settled) return
            settled = true
            val code = when (errorCode) {
              BiometricPrompt.ERROR_USER_CANCELED,
              BiometricPrompt.ERROR_NEGATIVE_BUTTON,
              BiometricPrompt.ERROR_CANCELED,
              -> "BIOMETRIC_CANCELED"
              BiometricPrompt.ERROR_LOCKOUT,
              BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
              -> "BIOMETRIC_LOCKOUT"
              else -> "BIOMETRIC_AUTH_ERROR"
            }
            continuation.resumeWithException(KeystoreOperationException(code, errString.toString()))
          }
        },
      )
      continuation.invokeOnCancellation {
        activity.lifecycle.removeObserver(lifecycleObserver)
      }
      val info = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setNegativeButtonText("改用主密码")
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .build()
      prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }
  }
}

data class KeystoreCapability(
  val available: Boolean,
  val strongBoxSupported: Boolean,
  val statusCode: Int,
)
