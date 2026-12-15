package com.zerovault.app.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 验证离线 ZXing 二维码解码器支持常规白底黑码与深色模式黑底白码。
 */
class QrCodeDecoderTest {

  private fun renderQrToYuvLuminance(text: String, size: Int, invert: Boolean): ByteArray {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val y = ByteArray(size * size)
    for (row in 0 until size) {
      for (col in 0 until size) {
        val dark = matrix.get(col, row)
        val isBlackPixel = if (invert) !dark else dark
        y[row * size + col] = if (isBlackPixel) 0x10.toByte() else 0xF0.toByte()
      }
    }
    return y
  }

  @Test
  fun decodesStandardAndInvertedOtpAuthQrCodes() {
    val uri = "otpauth://totp/GitHub:alice@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub&digits=6&period=30"

    val normalYuv = renderQrToYuvLuminance(uri, 256, invert = false)
    assertEquals(uri, QrCodeDecoder.decodeYuvLuminance(normalYuv, 256, 256))

    val invertedYuv = renderQrToYuvLuminance(uri, 256, invert = true)
    assertEquals(uri, QrCodeDecoder.decodeYuvLuminance(invertedYuv, 256, 256))
  }
}
