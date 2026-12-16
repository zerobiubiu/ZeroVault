package com.zerovault.app.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 原生自动填充 TOTP 计算单元测试（RFC 6238 标准向量）。
 */
class AutofillTotpTest {
  @Test
  fun computeCodeFromUri_sha1Rfc6238Vector() {
    val uri = "otpauth://totp/Test:alice?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&algorithm=SHA1&digits=8&period=30"
    // T = 59 秒 → TOTP 值 94287082（RFC 6238 附录 B）
    assertEquals("94287082", AutofillTotp.computeCodeFromUri(uri, 59_000L))
    // T = 1111111109 秒 → 07081804
    assertEquals("07081804", AutofillTotp.computeCodeFromUri(uri, 1_111_111_109_000L))
  }

  @Test
  fun computeCodeFromUri_sha256Rfc6238Vector() {
    // RFC 6238 SHA256 使用 32 字节种子 "12345678901234567890123456789012"
    val uri =
      "otpauth://totp/Test?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA&algorithm=SHA256&digits=8&period=30"
    assertEquals("46119246", AutofillTotp.computeCodeFromUri(uri, 59_000L))
  }

  @Test
  fun computeCodeFromUri_steamGuardVector() {
    val steamChars = "23456789BCDFGHJKMNPQRTVWXY"
    val secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    val steamUri = "otpauth://steam/Steam:alice?secret=$secret"
    val encoderUri = "otpauth://totp/Steam:alice?secret=$secret&encoder=steam"
    // T = 59 秒（counter = 1），HmacSHA1 动态截断后按 26 进制取 5 位 → PV9M4
    val expected = "PV9M4"
    val steamCode = AutofillTotp.computeCodeFromUri(steamUri, 59_000L)
    assertEquals(expected, steamCode)
    assertEquals(expected, AutofillTotp.computeCodeFromUri(encoderUri, 59_000L))
    assertEquals(5, steamCode!!.length)
    assertTrue(steamCode.all { it in steamChars })
  }

  @Test
  fun computeCodeFromUri_invalidInputReturnsNull() {
    assertNull(AutofillTotp.computeCodeFromUri(""))
    assertNull(AutofillTotp.computeCodeFromUri("https://example.com"))
    assertNull(AutofillTotp.computeCodeFromUri("otpauth://totp/Test?secret=!!!!"))
  }
}
