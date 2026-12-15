package com.zerovault.app.qr

import android.app.Activity
import android.content.Intent
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * ZeroVault 原生二维码扫描与相册识图桥接模块（ZeroVaultQr）：
 * - scanQrCode(): 拉起内置离线 CameraX 扫码页（页内亦可切换相册选图）；
 * - decodeQrFromImage(): 直接拉起系统 SAF 图片选择器（零存储/相机权限）并离线解码二维码。
 */
class QrScannerModule(private val reactContext: ReactApplicationContext) :
  ReactContextBaseJavaModule(reactContext),
  ActivityEventListener {

  companion object {
    private const val REQ_SCAN_QR = 42001
    private const val REQ_PICK_QR_IMAGE = 42002
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val pendingPromise = AtomicReference<Promise?>(null)

  init {
    reactContext.addActivityEventListener(this)
  }

  override fun getName(): String = "ZeroVaultQr"

  override fun invalidate() {
    reactContext.removeActivityEventListener(this)
    pendingPromise.getAndSet(null)?.reject("QR_CANCELED", "页面已关闭")
    scope.cancel()
    super.invalidate()
  }

  @ReactMethod
  fun scanQrCode(promise: Promise) {
    val activity = reactContext.currentActivity
    if (activity == null || activity.isFinishing) {
      promise.reject("QR_NO_ACTIVITY", "当前没有可见的页面用于打开扫码器")
      return
    }
    if (!pendingPromise.compareAndSet(null, promise)) {
      promise.reject("QR_BUSY", "已有正在进行的二维码导入操作")
      return
    }
    try {
      val intent = Intent(activity, QrScannerActivity::class.java)
      activity.startActivityForResult(intent, REQ_SCAN_QR)
    } catch (e: Exception) {
      pendingPromise.getAndSet(null)?.reject("QR_LAUNCH_ERROR", e.message ?: "无法启动二维码扫描页", e)
    }
  }

  @ReactMethod
  fun decodeQrFromImage(promise: Promise) {
    val activity = reactContext.currentActivity
    if (activity == null || activity.isFinishing) {
      promise.reject("QR_NO_ACTIVITY", "当前没有可见的页面用于选择图片")
      return
    }
    if (!pendingPromise.compareAndSet(null, promise)) {
      promise.reject("QR_BUSY", "已有正在进行的二维码导入操作")
      return
    }
    try {
      val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "image/*"
      }
      activity.startActivityForResult(intent, REQ_PICK_QR_IMAGE)
    } catch (e: Exception) {
      pendingPromise.getAndSet(null)?.reject("QR_PICK_ERROR", e.message ?: "无法打开系统图片选择器", e)
    }
  }

  override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
    if (requestCode != REQ_SCAN_QR && requestCode != REQ_PICK_QR_IMAGE) return
    val promise = pendingPromise.getAndSet(null) ?: return

    if (resultCode != Activity.RESULT_OK || data == null) {
      promise.reject("QR_CANCELED", "已取消二维码导入")
      return
    }

    if (requestCode == REQ_SCAN_QR) {
      val text = data.getStringExtra(QrScannerActivity.EXTRA_QR_TEXT)
      if (text.isNullOrBlank()) {
        promise.reject("QR_NOT_FOUND", "未读取到有效的二维码内容")
      } else {
        promise.resolve(Arguments.createMap().apply { putString("text", text) })
      }
      return
    }

    val uri = data.data
    if (uri == null) {
      promise.reject("QR_CANCELED", "未选择任何图片")
      return
    }
    scope.launch {
      try {
        val decoded = QrCodeDecoder.decodeImageUri(reactContext, uri)
        if (decoded.isNullOrBlank()) {
          promise.reject("QR_NOT_FOUND", "未在所选图片中识别到二维码，请换一张清晰截图重试。")
        } else {
          promise.resolve(Arguments.createMap().apply { putString("text", decoded) })
        }
      } catch (e: Exception) {
        promise.reject("QR_DECODE_ERROR", e.message ?: "图片二维码解码失败", e)
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    // 无需处理
  }
}
