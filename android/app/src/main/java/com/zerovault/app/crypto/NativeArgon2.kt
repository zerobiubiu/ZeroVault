package com.zerovault.app.crypto

/**
 * 原生 NDK C/JNI 多线程 Argon2 桥接：
 * - Android 设备运行态自动加载 libzerovault_argon2.so（支持原生堆分配与 pthread 多线程加速）；
 * - JVM 单测或非原生环境安全标记不可用并由 NativeCryptoModule 自动回退至 BouncyCastle。
 */
object NativeArgon2 {
  const val TYPE_D = 0
  const val TYPE_ID = 2

  @Volatile
  private var loaded: Boolean = false

  init {
    loaded = try {
      System.loadLibrary("zerovault_argon2")
      true
    } catch (_: UnsatisfiedLinkError) {
      false
    } catch (_: SecurityException) {
      false
    }
  }

  fun isAvailable(): Boolean = loaded

  fun derive(
    type: Int,
    version: Int,
    iterations: Int,
    memoryKiB: Int,
    parallelism: Int,
    password: ByteArray,
    salt: ByteArray,
    hashLength: Int,
  ): ByteArray? {
    if (!loaded) return null
    return nativeDerive(type, version, iterations, memoryKiB, parallelism, password, salt, hashLength)
  }

  @JvmStatic
  private external fun nativeDerive(
    type: Int,
    version: Int,
    iterations: Int,
    memoryKiB: Int,
    parallelism: Int,
    password: ByteArray,
    salt: ByteArray,
    hashLength: Int,
  ): ByteArray?
}
