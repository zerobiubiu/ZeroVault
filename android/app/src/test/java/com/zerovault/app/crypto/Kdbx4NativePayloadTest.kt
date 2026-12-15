package com.zerovault.app.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 验证 KDBX 4.x 原生热路径（HMAC 块流校验、AES-256-CBC 解密、Gzip 解压、内层头切分与严格 UTF-8 解码）。
 */
class Kdbx4NativePayloadTest {

  private fun u64Le(v: Long): ByteArray = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
  private fun u32Le(v: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

  private fun buildHmacStream(payload: ByteArray, hmacKeyBase: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    val sha512 = MessageDigest.getInstance("SHA-512")
    val mac = Mac.getInstance("HmacSHA256")

    fun writeBlock(index: Long, data: ByteArray) {
      val idx = u64Le(index)
      val len = u32Le(data.size)
      sha512.reset()
      sha512.update(idx)
      sha512.update(hmacKeyBase)
      val key = sha512.digest()
      mac.init(SecretKeySpec(key, "HmacSHA256"))
      mac.update(idx)
      mac.update(len)
      mac.update(data)
      out.write(mac.doFinal())
      out.write(len)
      out.write(data)
    }

    writeBlock(0L, payload)
    writeBlock(1L, ByteArray(0))
    return out.toByteArray()
  }

  @Test
  fun unpacksCompressedAesKdbx4PayloadAndRejectsTampering() {
    val innerHeader = ByteArrayOutputStream().apply {
      // Field 0x01: InnerRandomStreamID = 3 (ChaCha20)
      write(0x01)
      write(u32Le(4))
      write(u32Le(3))
      // Field 0x02: Key (32 bytes)
      write(0x02)
      write(u32Le(32))
      write(ByteArray(32) { it.toByte() })
      // Field 0x00: End
      write(0x00)
      write(u32Le(0))
    }.toByteArray()

    val xml = "<KeePassFile><Meta><DatabaseName>水墨豆腐的密码本</DatabaseName></Meta></KeePassFile>"
    val plain = ByteArrayOutputStream().apply {
      write(innerHeader)
      write(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())) // UTF-8 BOM
      write(xml.toByteArray(Charsets.UTF_8))
    }.toByteArray()

    val compressed = ByteArrayOutputStream().also { baos ->
      GZIPOutputStream(baos).use { it.write(plain) }
    }.toByteArray()

    val masterKey = ByteArray(32) { (it * 3 + 1).toByte() }
    val iv = ByteArray(16) { (it + 7).toByte() }
    val hmacKeyBase = ByteArray(64) { (it * 5 + 2).toByte() }

    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(masterKey, "AES"), IvParameterSpec(iv))
    val encrypted = cipher.doFinal(compressed)
    val hmacStream = buildHmacStream(encrypted, hmacKeyBase)

    val result = Kdbx4NativePayload.decryptAndUnpack(
      cipherName = "aes256-cbc",
      compressed = true,
      masterKey = masterKey,
      iv = iv,
      hmacKeyBase = hmacKeyBase,
      hmacStreamBytes = hmacStream,
      maxPlainBytes = 8 * 1024 * 1024,
    )

    assertArrayEquals(innerHeader, result.innerHeaderBytes)
    assertEquals(xml, result.xmlText)

    // 篡改密文 1 字节必须触发 SecurityException
    val tampered = hmacStream.copyOf()
    tampered[40] = (tampered[40].toInt() xor 0xFF).toByte()
    try {
      Kdbx4NativePayload.decryptAndUnpack(
        cipherName = "aes256-cbc",
        compressed = true,
        masterKey = masterKey,
        iv = iv,
        hmacKeyBase = hmacKeyBase,
        hmacStreamBytes = tampered,
        maxPlainBytes = 8 * 1024 * 1024,
      )
      fail("篡改密文块应拒绝通过 HMAC 校验")
    } catch (_: SecurityException) {
      // 预期异常
    }
  }

  @Test
  fun probesKdbx4OuterHeaderAndComputesSha256Hex() {
    val kdbx = ByteArrayOutputStream().apply {
      write(u32Le(0x9aa2d903.toInt()))
      write(u32Le(0xb54bfb67.toInt()))
      write(byteArrayOf(0x00, 0x00, 0x04, 0x00)) // KDBX 4.0
      write(0x03) // COMPRESSION_FLAGS
      write(u32Le(4))
      write(u32Le(1))
      write(0x00) // END
      write(u32Le(4))
      write(byteArrayOf(0x0d, 0x0a, 0x0d, 0x0a))
      write(ByteArray(64) { 0x11 }) // header hash + hmac
      write(ByteArray(128) { 0x22 }) // encrypted stream
    }.toByteArray()

    val probe = Kdbx4NativePayload.probeOuterHeader(kdbx)
    assertEquals(4, probe?.major)
    assertEquals(30, probe?.payloadOffset)
    assertEquals(94, probe?.headerAndCheckBytes?.size)
    assertEquals(64, Kdbx4NativePayload.sha256Hex(kdbx).length)
  }
}
