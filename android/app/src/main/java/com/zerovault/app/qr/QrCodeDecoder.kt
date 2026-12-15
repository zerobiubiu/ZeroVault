package com.zerovault.app.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap

/**
 * 离线 QR 二维码解码器（基于 ZXing Core）：
 * - 零 GMS 依赖、完全本地离线执行；
 * - 依次尝试 HybridBinarizer、GlobalHistogramBinarizer 与反色（兼容深色模式黑底白码）；
 * - 图片 URI 解码前先校验 content:// 协议并按最大边 1600px 安全降采样防 OOM。
 */
internal object QrCodeDecoder {
  private const val MAX_IMAGE_SIDE = 1600

  private fun buildHints(): Map<DecodeHintType, Any> {
    val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
    hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(BarcodeFormat.QR_CODE)
    hints[DecodeHintType.TRY_HARDER] = true
    hints[DecodeHintType.CHARACTER_SET] = "UTF-8"
    hints[DecodeHintType.ALSO_INVERTED] = true
    return hints
  }

  private fun tryDecodeSource(source: LuminanceSource): String? {
    val reader = MultiFormatReader().apply { setHints(buildHints()) }
    val candidates = listOf(
      BinaryBitmap(HybridBinarizer(source)),
      BinaryBitmap(GlobalHistogramBinarizer(source)),
      BinaryBitmap(HybridBinarizer(source.invert())),
    )
    for (bitmap in candidates) {
      try {
        val text = reader.decodeWithState(bitmap).text
        if (!text.isNullOrBlank()) return text
      } catch (_: Exception) {
        // 当前二值化策略未命中，尝试下一种
      } finally {
        reader.reset()
      }
    }
    return null
  }

  fun decodeYuvLuminance(yPlane: ByteArray, width: Int, height: Int): String? {
    if (width <= 0 || height <= 0 || yPlane.size < width * height) return null
    val source = PlanarYUVLuminanceSource(yPlane, width, height, 0, 0, width, height, false)
    return tryDecodeSource(source)
  }

  fun decodeBitmap(bitmap: Bitmap): String? {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return null
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    val source = RGBLuminanceSource(width, height, pixels)
    return tryDecodeSource(source)
  }

  fun decodeImageUri(context: Context, uri: Uri): String? {
    require(uri.scheme == "content") { "仅允许通过系统内容提供器（content://）读取二维码图片" }
    val resolver = context.contentResolver

    // 1. 仅探测宽高，计算降采样倍率防高像素截图 OOM
    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { stream ->
      BitmapFactory.decodeStream(stream, null, boundsOpts)
    } ?: throw IllegalArgumentException("无法读取所选图片文件")

    val origW = boundsOpts.outWidth
    val origH = boundsOpts.outHeight
    if (origW <= 0 || origH <= 0) {
      throw IllegalArgumentException("所选文件不是有效的图片格式")
    }

    var sampleSize = 1
    var maxSide = maxOf(origW, origH)
    while (maxSide / 2 >= MAX_IMAGE_SIDE) {
      sampleSize *= 2
      maxSide /= 2
    }

    val decodeOpts = BitmapFactory.Options().apply {
      inSampleSize = sampleSize
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = resolver.openInputStream(uri)?.use { stream ->
      BitmapFactory.decodeStream(stream, null, decodeOpts)
    } ?: throw IllegalArgumentException("无法解码所选图片")

    return try {
      decodeBitmap(bitmap)
    } finally {
      bitmap.recycle()
    }
  }
}
