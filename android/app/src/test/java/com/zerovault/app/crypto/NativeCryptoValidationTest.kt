package com.zerovault.app.crypto

import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.engines.TwofishEngine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.modes.CBCBlockCipher
import org.bouncycastle.crypto.paddings.PKCS7Padding
import org.bouncycastle.crypto.paddings.PaddedBufferedBlockCipher
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 原生密码学算法测试向量（与 @noble/hashes 及 C/JNI libargon2 交叉对齐）。
 */
class NativeCryptoValidationTest {

  private fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

  private fun runBcArgon2(
    type: Int,
    version: Int,
    iterations: Int,
    memoryKiB: Int,
    parallelism: Int,
    pwd: ByteArray,
    salt: ByteArray,
  ): String {
    val out = ByteArray(32)
    val params = Argon2Parameters.Builder(type)
      .withVersion(version)
      .withIterations(iterations)
      .withMemoryAsKB(memoryKiB)
      .withParallelism(parallelism)
      .withSalt(salt)
      .build()
    val gen = Argon2BytesGenerator()
    gen.init(params)
    gen.generateBytes(pwd, out)
    return toHex(out)
  }

  @Test
  fun argon2VectorsMatchCrossPlatformExpectations() {
    val pwd = "ZeroVault-Master#2026".toByteArray(Charsets.UTF_8)
    val salt = "0123456789abcdef".toByteArray(Charsets.UTF_8)

    assertEquals(
      "5b1f27b03bcfc1b3898834e97d9223db3faeaf0d2dabea9ea6efe79bd5b4d483",
      runBcArgon2(Argon2Parameters.ARGON2_id, Argon2Parameters.ARGON2_VERSION_13, 2, 1024, 2, pwd, salt),
    )
    assertEquals(
      "372f49556a029a284d498a04cd991985c773dd23d08a9b2fd08236c19f2a40ac",
      runBcArgon2(Argon2Parameters.ARGON2_d, Argon2Parameters.ARGON2_VERSION_13, 3, 2048, 4, pwd, salt),
    )
    assertEquals(
      "840369ef824c1e4ea9fa5e0902cdc8b1f9c95141e15771d897658672cf7d51d7",
      runBcArgon2(Argon2Parameters.ARGON2_id, Argon2Parameters.ARGON2_VERSION_10, 2, 512, 2, pwd, salt),
    )
    assertEquals(
      "88e39eccc975ab48fa958a413a49e360cdb100b13373775e244e65ddb0606acd",
      runBcArgon2(Argon2Parameters.ARGON2_d, Argon2Parameters.ARGON2_VERSION_10, 2, 512, 1, pwd, salt),
    )
  }

  @Test
  fun chacha20AndTwofishCbcRoundTrip() {
    val key = ByteArray(32) { (it * 7 + 3).toByte() }
    val nonce = ByteArray(12) { (it + 11).toByte() }
    val iv = ByteArray(16) { (it + 21).toByte() }
    val plaintext = "ZeroVault-KDBX-Payload-测试明文".toByteArray(Charsets.UTF_8)

    // ChaCha20 加密再解密还原
    val enc = ByteArray(plaintext.size)
    val dec = ByteArray(plaintext.size)
    ChaCha7539Engine().apply {
      init(true, ParametersWithIV(KeyParameter(key), nonce))
      processBytes(plaintext, 0, plaintext.size, enc, 0)
    }
    ChaCha7539Engine().apply {
      init(true, ParametersWithIV(KeyParameter(key), nonce))
      processBytes(enc, 0, enc.size, dec, 0)
    }
    assertArrayEquals(plaintext, dec)

    // Twofish-CBC 加密再解密还原
    val encCipher = PaddedBufferedBlockCipher(CBCBlockCipher.newInstance(TwofishEngine()), PKCS7Padding())
    encCipher.init(true, ParametersWithIV(KeyParameter(key), iv))
    val tfEncBuf = ByteArray(encCipher.getOutputSize(plaintext.size))
    var len = encCipher.processBytes(plaintext, 0, plaintext.size, tfEncBuf, 0)
    len += encCipher.doFinal(tfEncBuf, len)
    val tfCiphertext = tfEncBuf.copyOf(len)

    val decCipher = PaddedBufferedBlockCipher(CBCBlockCipher.newInstance(TwofishEngine()), PKCS7Padding())
    decCipher.init(false, ParametersWithIV(KeyParameter(key), iv))
    val tfDecBuf = ByteArray(decCipher.getOutputSize(tfCiphertext.size))
    var dlen = decCipher.processBytes(tfCiphertext, 0, tfCiphertext.size, tfDecBuf, 0)
    dlen += decCipher.doFinal(tfDecBuf, dlen)
    assertArrayEquals(plaintext, tfDecBuf.copyOf(dlen))
  }
}
