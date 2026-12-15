package com.zerovault.app.crypto

import android.util.Base64
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.engines.TwofishEngine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.modes.CBCBlockCipher
import org.bouncycastle.crypto.paddings.PKCS7Padding
import org.bouncycastle.crypto.paddings.PaddedBufferedBlockCipher
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * ZeroVault 原生密码学加速模块：
 * - 全部参数与 Base64 解码均位于 try/finally 内，防止异常导致 Promise 挂起或敏感字节未清零；
 * - 强制实施 Argon2 / AES-KDF / 对称加密参数上下界校验并显式捕获 OutOfMemoryError；
 * - AES-KDF 支持协程取消检查，模块销毁时主动取消后台计算。
 */
class NativeCryptoModule(reactContext: ReactApplicationContext) :
  ReactContextBaseJavaModule(reactContext) {

  companion object {
    private const val MAX_RANDOM_BYTES = 1024 * 1024
    private const val MAX_ARGON2_MEMORY_KIB_NATIVE = 512 * 1024 // 原生 NDK 堆上限 512 MiB
    private const val MAX_ARGON2_MEMORY_KIB_JVM = 256 * 1024 // JVM 回退上限 256 MiB
    private const val MAX_ARGON2_ITERATIONS = 1000
    private const val MAX_ARGON2_PARALLELISM = 64
    private const val MAX_AES_KDF_ROUNDS = 100_000_000L
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val secureRandom = SecureRandom()

  private fun resolveSandboxFile(relativePath: String): File {
    val normalized = relativePath.trim().replace('\\', '/')
    require(normalized.isNotEmpty() && !normalized.startsWith("/") && !normalized.contains("..")) {
      "非法沙盒文件路径"
    }
    val root = File(reactApplicationContext.filesDir, "zerovault").canonicalFile
    val target = File(root, normalized).canonicalFile
    require(target.path.startsWith(root.path + File.separator)) {
      "检测到路径穿越，已拒绝访问"
    }
    return target
  }

  override fun getName(): String = "ZeroVaultCrypto"

  override fun invalidate() {
    scope.cancel()
    super.invalidate()
  }

  private fun decodeB64(str: String): ByteArray = Base64.decode(str, Base64.NO_WRAP)
  private fun encodeB64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

  @ReactMethod
  fun randomBytes(length: Int, promise: Promise) {
    if (length < 0 || length > MAX_RANDOM_BYTES) {
      promise.reject("CRYPTO_INVALID_ARG", "随机字节长度超出允许范围")
      return
    }
    var buf: ByteArray? = null
    try {
      buf = ByteArray(length)
      secureRandom.nextBytes(buf)
      promise.resolve(encodeB64(buf))
    } catch (e: Exception) {
      promise.reject("CRYPTO_RANDOM_FAILED", e.message, e)
    } finally {
      buf?.fill(0)
    }
  }

  @ReactMethod(isBlockingSynchronousMethod = true)
  fun randomBytesSync(length: Int): String {
    require(length in 0..MAX_RANDOM_BYTES) { "随机字节长度超出允许范围" }
    val buf = ByteArray(length)
    try {
      secureRandom.nextBytes(buf)
      return encodeB64(buf)
    } finally {
      buf.fill(0)
    }
  }

  @ReactMethod
  fun argon2(
    variant: String,
    passwordB64: String,
    saltB64: String,
    iterations: Int,
    memoryKiB: Int,
    parallelism: Int,
    version: Int,
    hashLength: Int,
    promise: Promise,
  ) {
    scope.launch {
      var password: ByteArray? = null
      var salt: ByteArray? = null
      var output: ByteArray? = null
      try {
        val useNative = NativeArgon2.isAvailable()
        val maxMemKiB = if (useNative) MAX_ARGON2_MEMORY_KIB_NATIVE else MAX_ARGON2_MEMORY_KIB_JVM
        require(iterations in 1..MAX_ARGON2_ITERATIONS) { "Argon2 迭代次数超出安全上限: $iterations" }
        require(memoryKiB in 8..maxMemKiB) { "Argon2 内存参数超出安全上限 (${memoryKiB} KiB)" }
        require(parallelism in 1..MAX_ARGON2_PARALLELISM) { "Argon2 并行度参数无效: $parallelism" }
        require(hashLength in 16..1024) { "Argon2 输出长度无效: $hashLength" }
        val bcVersion = when (version) {
          0x10 -> Argon2Parameters.ARGON2_VERSION_10
          0x13 -> Argon2Parameters.ARGON2_VERSION_13
          else -> throw IllegalArgumentException("不支持的 Argon2 版本号: 0x${version.toString(16)}")
        }
        val (bcType, nativeType) = when (variant) {
          "argon2d" -> Argon2Parameters.ARGON2_d to NativeArgon2.TYPE_D
          "argon2id" -> Argon2Parameters.ARGON2_id to NativeArgon2.TYPE_ID
          else -> throw IllegalArgumentException("不支持的 Argon2 变体: $variant")
        }

        password = decodeB64(passwordB64)
        salt = decodeB64(saltB64)
        require(salt.size >= 8) { "Argon2 Salt 长度不足 8 字节" }

        if (useNative) {
          val nativeOut = NativeArgon2.derive(
            type = nativeType,
            version = version,
            iterations = iterations,
            memoryKiB = memoryKiB,
            parallelism = parallelism,
            password = password,
            salt = salt,
            hashLength = hashLength,
          )
          if (nativeOut != null) {
            output = nativeOut
            promise.resolve(encodeB64(nativeOut))
            return@launch
          }
        }

        output = ByteArray(hashLength)
        val params = Argon2Parameters.Builder(bcType)
          .withVersion(bcVersion)
          .withIterations(iterations)
          .withMemoryAsKB(memoryKiB)
          .withParallelism(parallelism)
          .withSalt(salt)
          .build()
        val generator = Argon2BytesGenerator()
        generator.init(params)
        generator.generateBytes(password, output)
        promise.resolve(encodeB64(output))
      } catch (oom: OutOfMemoryError) {
        promise.reject("CRYPTO_ARGON2_OOM", "设备可用内存不足，无法完成当前 Argon2 参数（${memoryKiB} KiB）派生", oom)
      } catch (e: Exception) {
        promise.reject("CRYPTO_ARGON2_FAILED", e.message, e)
      } finally {
        password?.fill(0)
        salt?.fill(0)
        output?.fill(0)
      }
    }
  }

  @ReactMethod
  fun aesKdf(seedB64: String, keyB64: String, roundsStr: String, promise: Promise) {
    scope.launch {
      var seed: ByteArray? = null
      var current: ByteArray? = null
      var scratch: ByteArray? = null
      var digest: ByteArray? = null
      try {
        seed = decodeB64(seedB64)
        current = decodeB64(keyB64)
        val rounds = roundsStr.toLong()
        if (seed.size != 32 || current.size != 32 || rounds < 0L || rounds > MAX_AES_KDF_ROUNDS) {
          throw IllegalArgumentException("AES-KDF 参数不合法")
        }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(seed, "AES"))
        scratch = ByteArray(32)
        for (i in 0L until rounds) {
          if ((i and 0xFFFL) == 0L) {
            coroutineContext.ensureActive()
          }
          cipher.update(current, 0, 32, scratch, 0)
          System.arraycopy(scratch, 0, current, 0, 32)
        }
        digest = MessageDigest.getInstance("SHA-256").digest(current)
        promise.resolve(encodeB64(digest))
      } catch (oom: OutOfMemoryError) {
        promise.reject("CRYPTO_AES_KDF_OOM", "内存不足，AES-KDF 执行失败", oom)
      } catch (e: Exception) {
        promise.reject("CRYPTO_AES_KDF_FAILED", e.message, e)
      } finally {
        seed?.fill(0)
        current?.fill(0)
        scratch?.fill(0)
        digest?.fill(0)
      }
    }
  }

  @ReactMethod
  fun aesCbcEncrypt(keyB64: String, ivB64: String, plaintextB64: String, promise: Promise) {
    scope.launch {
      var key: ByteArray? = null
      var iv: ByteArray? = null
      var plain: ByteArray? = null
      var out: ByteArray? = null
      try {
        key = decodeB64(keyB64)
        iv = decodeB64(ivB64)
        plain = decodeB64(plaintextB64)
        require(key.size == 32 && iv.size == 16) { "AES-256-CBC 密钥必须为 32 字节、IV 必须为 16 字节" }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        out = cipher.doFinal(plain)
        promise.resolve(encodeB64(out))
      } catch (oom: OutOfMemoryError) {
        promise.reject("CRYPTO_AES_OOM", "内存不足，AES 加密失败", oom)
      } catch (e: Exception) {
        promise.reject("CRYPTO_AES_ENCRYPT_FAILED", e.message, e)
      } finally {
        key?.fill(0)
        iv?.fill(0)
        plain?.fill(0)
        out?.fill(0)
      }
    }
  }

  @ReactMethod
  fun aesCbcDecrypt(keyB64: String, ivB64: String, ciphertextB64: String, promise: Promise) {
    scope.launch {
      var key: ByteArray? = null
      var iv: ByteArray? = null
      var cipherBytes: ByteArray? = null
      var out: ByteArray? = null
      try {
        key = decodeB64(keyB64)
        iv = decodeB64(ivB64)
        cipherBytes = decodeB64(ciphertextB64)
        require(key.size == 32 && iv.size == 16) { "AES-256-CBC 密钥必须为 32 字节、IV 必须为 16 字节" }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        out = cipher.doFinal(cipherBytes)
        promise.resolve(encodeB64(out))
      } catch (oom: OutOfMemoryError) {
        promise.reject("CRYPTO_AES_OOM", "内存不足，AES 解密失败", oom)
      } catch (e: Exception) {
        promise.reject("CRYPTO_AES_DECRYPT_FAILED", e.message, e)
      } finally {
        key?.fill(0)
        iv?.fill(0)
        cipherBytes?.fill(0)
        out?.fill(0)
      }
    }
  }

  @ReactMethod
  fun chacha20(keyB64: String, nonceB64: String, dataB64: String, promise: Promise) {
    scope.launch {
      var key: ByteArray? = null
      var nonce: ByteArray? = null
      var input: ByteArray? = null
      var out: ByteArray? = null
      try {
        key = decodeB64(keyB64)
        nonce = decodeB64(nonceB64)
        input = decodeB64(dataB64)
        require(key.size == 32 && nonce.size == 12) { "ChaCha20 密钥必须为 32 字节、Nonce 必须为 12 字节" }
        out = ByteArray(input.size)
        val engine = ChaCha7539Engine()
        engine.init(true, ParametersWithIV(KeyParameter(key), nonce))
        engine.processBytes(input, 0, input.size, out, 0)
        promise.resolve(encodeB64(out))
      } catch (oom: OutOfMemoryError) {
        promise.reject("CRYPTO_CHACHA20_OOM", "内存不足，ChaCha20 运算失败", oom)
      } catch (e: Exception) {
        promise.reject("CRYPTO_CHACHA20_FAILED", e.message, e)
      } finally {
        key?.fill(0)
        nonce?.fill(0)
        input?.fill(0)
        out?.fill(0)
      }
    }
  }

  @ReactMethod
  fun twofishCbcCrypt(
    encrypt: Boolean,
    keyB64: String,
    ivB64: String,
    dataB64: String,
    promise: Promise,
  ) {
    scope.launch {
      var key: ByteArray? = null
      var iv: ByteArray? = null
      var input: ByteArray? = null
      var buffer: ByteArray? = null
      var trimmed: ByteArray? = null
      try {
        key = decodeB64(keyB64)
        iv = decodeB64(ivB64)
        input = decodeB64(dataB64)
        require(key.size == 32 && iv.size == 16) { "Twofish-CBC 密钥必须为 32 字节、IV 必须为 16 字节" }
        val cipher = PaddedBufferedBlockCipher(CBCBlockCipher.newInstance(TwofishEngine()), PKCS7Padding())
        cipher.init(encrypt, ParametersWithIV(KeyParameter(key), iv))
        buffer = ByteArray(cipher.getOutputSize(input.size))
        var len = cipher.processBytes(input, 0, input.size, buffer, 0)
        len += cipher.doFinal(buffer, len)
        trimmed = buffer.copyOf(len)
        promise.resolve(encodeB64(trimmed))
      } catch (oom: OutOfMemoryError) {
        promise.reject("CRYPTO_TWOFISH_OOM", "内存不足，Twofish 运算失败", oom)
      } catch (e: Exception) {
        promise.reject("CRYPTO_TWOFISH_FAILED", e.message, e)
      } finally {
        key?.fill(0)
        iv?.fill(0)
        input?.fill(0)
        buffer?.fill(0)
        trimmed?.fill(0)
      }
    }
  }

  @ReactMethod
  fun decryptKdbx4Payload(
    cipherName: String,
    compressed: Boolean,
    masterKeyB64: String,
    ivB64: String,
    hmacKeyBaseB64: String,
    hmacStreamB64: String,
    maxPlainBytes: Int,
    promise: Promise,
  ) {
    scope.launch {
      var masterKey: ByteArray? = null
      var iv: ByteArray? = null
      var hmacKeyBase: ByteArray? = null
      var hmacStream: ByteArray? = null
      var innerHeader: ByteArray? = null
      try {
        val safeMax = maxPlainBytes.coerceIn(1024 * 1024, 64 * 1024 * 1024)
        masterKey = decodeB64(masterKeyB64)
        iv = decodeB64(ivB64)
        hmacKeyBase = decodeB64(hmacKeyBaseB64)
        hmacStream = decodeB64(hmacStreamB64)
        val unpacked = Kdbx4NativePayload.decryptAndUnpack(
          cipherName = cipherName,
          compressed = compressed,
          masterKey = masterKey,
          iv = iv,
          hmacKeyBase = hmacKeyBase,
          hmacStreamBytes = hmacStream,
          maxPlainBytes = safeMax,
        )
        innerHeader = unpacked.innerHeaderBytes
        val result = Arguments.createMap().apply {
          putString("innerHeaderB64", encodeB64(unpacked.innerHeaderBytes))
          putString("xmlText", unpacked.xmlText)
        }
        promise.resolve(result)
      } catch (oom: OutOfMemoryError) {
        promise.reject("CRYPTO_KDBX4_OOM", "设备内存不足，无法解压当前密码库", oom)
      } catch (sec: SecurityException) {
        promise.reject("INTEGRITY_FAILURE", sec.message ?: "HMAC 密文块完整性校验失败", sec)
      } catch (e: Exception) {
        promise.reject("CRYPTO_KDBX4_DECRYPT_FAILED", e.message ?: "KDBX 4.x 原生解密失败", e)
      } finally {
        masterKey?.fill(0)
        iv?.fill(0)
        hmacKeyBase?.fill(0)
        hmacStream?.fill(0)
        innerHeader?.fill(0)
      }
    }
  }

  @ReactMethod
  fun readPrivateKdbxHeaderAndHash(relativePath: String, promise: Promise) {
    scope.launch {
      try {
        val file = resolveSandboxFile(relativePath)
        if (!file.exists() || !file.isFile) {
          promise.resolve(null)
          return@launch
        }
        val length = file.length()
        if (length <= 0L || length > 64L * 1024L * 1024L) {
          promise.reject("CRYPTO_INVALID_FILE", "缓存文件大小异常")
          return@launch
        }
        val bytes = file.readBytes()
        val sha256Hex = Kdbx4NativePayload.sha256Hex(bytes)
        val probe = Kdbx4NativePayload.probeOuterHeader(bytes)
        val result = Arguments.createMap().apply {
          putInt("fileSize", bytes.size)
          putString("sha256Hex", sha256Hex)
          putInt("major", probe?.major ?: 0)
          putInt("payloadOffset", probe?.payloadOffset ?: 0)
          if (probe != null) {
            putString("headerAndCheckB64", encodeB64(probe.headerAndCheckBytes))
          } else {
            putNull("headerAndCheckB64")
          }
        }
        promise.resolve(result)
      } catch (e: Exception) {
        promise.reject("CRYPTO_PROBE_FAILED", e.message ?: "原生读取 KDBX 文件头失败", e)
      }
    }
  }

  @ReactMethod
  fun decryptKdbx4FromPrivateFile(
    relativePath: String,
    payloadStreamOffset: Int,
    cipherName: String,
    compressed: Boolean,
    masterKeyB64: String,
    ivB64: String,
    hmacKeyBaseB64: String,
    maxPlainBytes: Int,
    promise: Promise,
  ) {
    scope.launch {
      var masterKey: ByteArray? = null
      var iv: ByteArray? = null
      var hmacKeyBase: ByteArray? = null
      var innerHeader: ByteArray? = null
      try {
        val file = resolveSandboxFile(relativePath)
        if (!file.exists() || !file.isFile) {
          promise.reject("CRYPTO_FILE_NOT_FOUND", "本地缓存密码库文件不存在")
          return@launch
        }
        val fileBytes = file.readBytes()
        require(payloadStreamOffset in 1..fileBytes.size) { "KDBX 4.x 密文偏移无效" }
        val hmacStream = fileBytes.copyOfRange(payloadStreamOffset, fileBytes.size)
        val safeMax = maxPlainBytes.coerceIn(1024 * 1024, 64 * 1024 * 1024)
        masterKey = decodeB64(masterKeyB64)
        iv = decodeB64(ivB64)
        hmacKeyBase = decodeB64(hmacKeyBaseB64)
        val unpacked = Kdbx4NativePayload.decryptAndUnpack(
          cipherName = cipherName,
          compressed = compressed,
          masterKey = masterKey,
          iv = iv,
          hmacKeyBase = hmacKeyBase,
          hmacStreamBytes = hmacStream,
          maxPlainBytes = safeMax,
        )
        innerHeader = unpacked.innerHeaderBytes
        val result = Arguments.createMap().apply {
          putString("innerHeaderB64", encodeB64(unpacked.innerHeaderBytes))
          putString("xmlText", unpacked.xmlText)
        }
        promise.resolve(result)
      } catch (oom: OutOfMemoryError) {
        promise.reject("CRYPTO_KDBX4_OOM", "设备内存不足，无法解压当前密码库", oom)
      } catch (sec: SecurityException) {
        promise.reject("INTEGRITY_FAILURE", sec.message ?: "HMAC 密文块完整性校验失败", sec)
      } catch (e: Exception) {
        promise.reject("CRYPTO_KDBX4_DECRYPT_FAILED", e.message ?: "KDBX 4.x 原生直读解密失败", e)
      } finally {
        masterKey?.fill(0)
        iv?.fill(0)
        hmacKeyBase?.fill(0)
        innerHeader?.fill(0)
      }
    }
  }

  @ReactMethod(isBlockingSynchronousMethod = true)
  fun getArgon2BackendSync(): String = if (NativeArgon2.isAvailable()) "ndk-c-neon" else "bouncycastle-jvm"
}
