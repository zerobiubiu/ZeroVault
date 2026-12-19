package com.zerovault.app.qr

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 验证相册图片路径（content://）经 QrCodeDecoder 解码出 otpauth URI。 */
@RunWith(AndroidJUnit4::class)
class QrImageDecodeInstrumentedTest {
  @Test
  fun decodesOtpAuthQrFromContentUri() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val expected = "otpauth://totp/Demo:qruser?secret=JBSWY3DPEHPK3PXP&issuer=Demo"
    val matrix = QRCodeWriter().encode(expected, BarcodeFormat.QR_CODE, 600, 600)
    val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    for (y in 0 until matrix.height) {
      for (x in 0 until matrix.width) {
        bitmap.setPixel(x, y, if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
      }
    }
    val file = File(context.cacheDir, "zerovault-qr-test-${System.nanoTime()}.png")
    try {
      file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
      val uri = FileProvider.getUriForFile(context, "com.zerovault.app.fileprovider", file)
      val decoded = QrCodeDecoder.decodeImageUri(context, uri)
      assertEquals(expected, decoded)
    } finally {
      bitmap.recycle()
      file.delete()
    }
  }
}
