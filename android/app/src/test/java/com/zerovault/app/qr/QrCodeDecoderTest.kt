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

  @Test
  fun decodesRotatedYuvFramesUsingReusableBuffer() {
    val uri = "otpauth://totp/Rotate:alice?secret=JBSWY3DPEHPK3PXP&issuer=Rotate"
    val size = 200
    val upright = renderQrToYuvLuminance(uri, size, invert = false)
    // 生成一个顺时针旋转 90 度的帧（宽高互换）模拟摄像头旋转输入
    val rotated90 = ByteArray(size * size)
    for (y in 0 until size) {
      for (x in 0 until size) {
        rotated90[x * size + (size - 1 - y)] = upright[y * size + x]
      }
    }
    // rotated90 是原始画面顺时针 90°；要恢复 upright 需逆时针 90°（即顺时针 270°）
    val reuse = ByteArray(size * size)
    assertEquals(uri, QrCodeDecoder.decodeYuvLuminance(rotated90, size, size, rotationDegrees = 270, rotationBuffer = reuse))
  }
}
