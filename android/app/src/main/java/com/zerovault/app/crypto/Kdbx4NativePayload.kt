package com.zerovault.app.crypto

import org.bouncycastle.crypto.engines.ChaCha7539Engine
import org.bouncycastle.crypto.engines.TwofishEngine
import org.bouncycastle.crypto.modes.CBCBlockCipher
import org.bouncycastle.crypto.paddings.PKCS7Padding
import org.bouncycastle.crypto.paddings.PaddedBufferedBlockCipher
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * KDBX 4.x 原生热路径加速：
 * 在单次原生后台调用内完成 HMAC-SHA256 块流校验、对称解密、Gzip 解压、内层头切分与严格 UTF-8 解码，
 * 彻底绕开 Hermes 纯 JS 解释器在 Base64 / HMAC / pako / 逐字符 UTF-8 上的性能瓶颈。
 */
internal object Kdbx4NativePayload {
  private const val MAX_BLOCKS = 100_000

  data class DecryptedKdbx4Result(
    val innerHeaderBytes: ByteArray,
    val xmlText: String,
  )

  data class KdbxHeaderProbe(
    val major: Int,
    val payloadOffset: Int,
    val headerAndCheckBytes: ByteArray,
  )

  private fun readU16Le(src: ByteArray, offset: Int): Int {
    return (src[offset].toInt() and 0xff) or ((src[offset + 1].toInt() and 0xff) shl 8)
  }

  /**
   * 快速定位 KDBX 3.1 / 4.x 外层头边界，仅提取头部字节（通常 < 1 KiB），
   * 避免将整份 .kdbx 通过 Base64 跨 RN Bridge 传输至 JS 线程。
   */
  fun probeOuterHeader(fileBytes: ByteArray): KdbxHeaderProbe? {
    if (fileBytes.size < 12) return null
    val sig1 = readU32Le(fileBytes, 0)
    val sig2 = readU32Le(fileBytes, 4)
    if (sig1 != 0x9aa2d903L || sig2 != 0xb54bfb67L) return null
    val major = readU16Le(fileBytes, 10)
    val isKdbx4 = major >= 4
    var pos = 12
    val lenFieldBytes = if (isKdbx4) 4 else 2

    while (true) {
      if (pos + 1 + lenFieldBytes > fileBytes.size) return null
      val id = fileBytes[pos].toInt() and 0xff
      val fieldLen = if (isKdbx4) readU32Le(fileBytes, pos + 1) else readU16Le(fileBytes, pos + 1).toLong()
      pos += 1 + lenFieldBytes
      if (fieldLen < 0L || pos + fieldLen > fileBytes.size) return null
      pos += fieldLen.toInt()
      if (id == 0) break
    }

    val endForCheck = if (isKdbx4) minOf(fileBytes.size, pos + 64) else pos
    return KdbxHeaderProbe(
      major = major,
      payloadOffset = pos,
      headerAndCheckBytes = fileBytes.copyOfRange(0, endForCheck),
    )
  }

  fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val hexChars = "0123456789abcdef"
    val out = CharArray(digest.size * 2)
    for (i in digest.indices) {
      val v = digest[i].toInt() and 0xff
      out[i * 2] = hexChars[v ushr 4]
      out[i * 2 + 1] = hexChars[v and 0x0f]
    }
    return String(out)
  }

  private fun putU64Le(dst: ByteArray, offset: Int, value: Long) {
    dst[offset + 0] = (value and 0xffL).toByte()
    dst[offset + 1] = ((value ushr 8) and 0xffL).toByte()
    dst[offset + 2] = ((value ushr 16) and 0xffL).toByte()
    dst[offset + 3] = ((value ushr 24) and 0xffL).toByte()
    dst[offset + 4] = ((value ushr 32) and 0xffL).toByte()
    dst[offset + 5] = ((value ushr 40) and 0xffL).toByte()
    dst[offset + 6] = ((value ushr 48) and 0xffL).toByte()
    dst[offset + 7] = ((value ushr 56) and 0xffL).toByte()
  }

  private fun putU32Le(dst: ByteArray, offset: Int, value: Int) {
    dst[offset + 0] = (value and 0xff).toByte()
    dst[offset + 1] = ((value ushr 8) and 0xff).toByte()
    dst[offset + 2] = ((value ushr 16) and 0xff).toByte()
    dst[offset + 3] = ((value ushr 24) and 0xff).toByte()
  }

  private fun readU32Le(src: ByteArray, offset: Int): Long {
    return ((src[offset].toLong() and 0xffL)) or
      ((src[offset + 1].toLong() and 0xffL) shl 8) or
      ((src[offset + 2].toLong() and 0xffL) shl 16) or
      ((src[offset + 3].toLong() and 0xffL) shl 24)
  }

  fun readHmacBlockStream(streamBytes: ByteArray, hmacKeyBase: ByteArray, maxPayloadBytes: Int): ByteArray {
    val sha512 = MessageDigest.getInstance("SHA-512")
    val mac = Mac.getInstance("HmacSHA256")
    val out = ByteArrayOutputStream(minOf(streamBytes.size, maxPayloadBytes))
    val idxBuf = ByteArray(8)
    val lenBuf = ByteArray(4)

    var pos = 0
    var blockIndex = 0L
    var totalBytes = 0

    while (true) {
      if (blockIndex > MAX_BLOCKS.toLong()) {
        throw IllegalArgumentException("HMAC 块流块数超过安全上限")
      }
      if (pos + 36 > streamBytes.size) {
        throw IllegalArgumentException("KDBX HMAC 块流意外截断")
      }
      val storedHmac = streamBytes.copyOfRange(pos, pos + 32)
      pos += 32
      val blockSizeLong = readU32Le(streamBytes, pos)
      pos += 4
      if (blockSizeLong < 0L || blockSizeLong > maxPayloadBytes.toLong() || pos + blockSizeLong > streamBytes.size) {
        throw IllegalArgumentException("KDBX HMAC 块长度非法或越界")
      }
      val blockSize = blockSizeLong.toInt()

      putU64Le(idxBuf, 0, blockIndex)
      putU32Le(lenBuf, 0, blockSize)

      sha512.reset()
      sha512.update(idxBuf)
      sha512.update(hmacKeyBase)
      val blockKey = sha512.digest()

      try {
        mac.init(SecretKeySpec(blockKey, "HmacSHA256"))
        mac.update(idxBuf)
        mac.update(lenBuf)
        if (blockSize > 0) {
          mac.update(streamBytes, pos, blockSize)
        }
        val computedHmac = mac.doFinal()
        if (!MessageDigest.isEqual(storedHmac, computedHmac)) {
          throw SecurityException("第 $blockIndex 号 HMAC 密文块完整性校验失败")
        }
      } finally {
        blockKey.fill(0)
      }

      if (blockSize == 0) break
      totalBytes += blockSize
      if (totalBytes > maxPayloadBytes) {
        throw IllegalArgumentException("密文块总长度超出安全上限")
      }
      out.write(streamBytes, pos, blockSize)
      pos += blockSize
      blockIndex += 1L
    }

    return out.toByteArray()
  }

  private fun decryptCipher(cipherName: String, masterKey: ByteArray, iv: ByteArray, encrypted: ByteArray): ByteArray {
    return when (cipherName) {
      "aes256-cbc" -> {
        require(masterKey.size == 32 && iv.size == 16) { "AES-256-CBC 密钥或 IV 长度无效" }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(iv))
        cipher.doFinal(encrypted)
      }
      "chacha20" -> {
        require(masterKey.size == 32 && iv.size == 12) { "ChaCha20 密钥或 Nonce 长度无效" }
        val out = ByteArray(encrypted.size)
        val engine = ChaCha7539Engine()
        engine.init(true, ParametersWithIV(KeyParameter(masterKey), iv))
        engine.processBytes(encrypted, 0, encrypted.size, out, 0)
        out
      }
      "twofish-cbc" -> {
        require(masterKey.size == 32 && iv.size == 16) { "Twofish-CBC 密钥或 IV 长度无效" }
        val cipher = PaddedBufferedBlockCipher(CBCBlockCipher.newInstance(TwofishEngine()), PKCS7Padding())
        cipher.init(false, ParametersWithIV(KeyParameter(masterKey), iv))
        val buf = ByteArray(cipher.getOutputSize(encrypted.size))
        try {
          var len = cipher.processBytes(encrypted, 0, encrypted.size, buf, 0)
          len += cipher.doFinal(buf, len)
          buf.copyOf(len)
        } finally {
          buf.fill(0)
        }
      }
      else -> throw IllegalArgumentException("不支持的 KDBX 加密算法: $cipherName")
    }
  }

  fun gzipDecompressBounded(data: ByteArray, maxPlainBytes: Int): ByteArray {
    val out = ByteArrayOutputStream(minOf(data.size * 3, maxPlainBytes))
    val chunk = ByteArray(16 * 1024)
    var total = 0
    GZIPInputStream(ByteArrayInputStream(data)).use { gzip ->
      while (true) {
        val read = gzip.read(chunk)
        if (read < 0) break
        total += read
        if (total > maxPlainBytes) {
          throw IllegalArgumentException("Gzip 解压体积超过安全上限（$maxPlainBytes 字节）")
        }
        out.write(chunk, 0, read)
      }
    }
    return out.toByteArray()
  }

  fun findInnerHeaderEndOffset(plainBytes: ByteArray): Int {
    var pos = 0
    while (true) {
      if (pos + 5 > plainBytes.size) {
        throw IllegalArgumentException("KDBX 4.x 内层头意外截断")
      }
      val id = plainBytes[pos].toInt() and 0xff
      val lenLong = readU32Le(plainBytes, pos + 1)
      pos += 5
      if (lenLong < 0L || pos + lenLong > plainBytes.size) {
        throw IllegalArgumentException("KDBX 4.x 内层头字段长度越界")
      }
      pos += lenLong.toInt()
      if (id == 0) {
        return pos
      }
    }
  }

  fun decodeStrictUtf8(bytes: ByteArray, offset: Int): String {
    var start = offset
    if (bytes.size - start >= 3 &&
      bytes[start] == 0xef.toByte() &&
      bytes[start + 1] == 0xbb.toByte() &&
      bytes[start + 2] == 0xbf.toByte()
    ) {
      start += 3
    }
    val decoder = Charsets.UTF_8.newDecoder()
      .onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT)
    val charBuf = decoder.decode(ByteBuffer.wrap(bytes, start, bytes.size - start))
    return charBuf.toString()
  }

  fun decryptAndUnpack(
    cipherName: String,
    compressed: Boolean,
    masterKey: ByteArray,
    iv: ByteArray,
    hmacKeyBase: ByteArray,
    hmacStreamBytes: ByteArray,
    maxPlainBytes: Int,
  ): DecryptedKdbx4Result {
    var encrypted: ByteArray? = null
    var decrypted: ByteArray? = null
    var plain: ByteArray? = null
    try {
      encrypted = readHmacBlockStream(hmacStreamBytes, hmacKeyBase, maxPlainBytes)
      decrypted = decryptCipher(cipherName, masterKey, iv, encrypted)
      plain = if (compressed) gzipDecompressBounded(decrypted, maxPlainBytes) else decrypted
      val xmlOffset = findInnerHeaderEndOffset(plain)
      val innerHeaderBytes = plain.copyOfRange(0, xmlOffset)
      val xmlText = decodeStrictUtf8(plain, xmlOffset)
      return DecryptedKdbx4Result(innerHeaderBytes = innerHeaderBytes, xmlText = xmlText)
    } finally {
      encrypted?.fill(0)
      if (decrypted != null && decrypted !== plain) {
        decrypted.fill(0)
      }
      plain?.fill(0)
    }
  }
}
