package com.zerovault.app.qr

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ZeroVault 原生离线 2FA 二维码扫描页：
 * - 开启 FLAG_SECURE 防止 2FA 密钥二维码进入系统截屏或最近任务缩略图；
 * - 使用 CameraX + ZXing Core 本地实时扫码，支持深色反色码与手电筒；
 * - 内置「从相册选图」按钮（通过 SAF OpenDocument，无需存储敏感权限）。
 */
class QrScannerActivity : AppCompatActivity() {

  companion object {
    const val EXTRA_QR_TEXT = "com.zerovault.app.extra.QR_TEXT"
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val delivered = AtomicBoolean(false)
  private var cameraExecutor: ExecutorService? = null
  private var camera: Camera? = null
  private var torchEnabled = false

  private lateinit var previewView: PreviewView
  private lateinit var statusLabel: TextView
  private lateinit var torchButton: TextView

  private val requestCameraPermission = registerForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    if (granted) {
      startCameraPreview()
    } else {
      statusLabel.text = "未获得相机权限，可点击下方从相册选择二维码截图导入"
    }
  }

  private val pickImageLauncher = registerForActivityResult(
    ActivityResultContracts.OpenDocument(),
  ) { uri: Uri? ->
    if (uri != null) {
      decodeSelectedImage(uri)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    window.setFlags(
      WindowManager.LayoutParams.FLAG_SECURE,
      WindowManager.LayoutParams.FLAG_SECURE,
    )

    cameraExecutor = Executors.newSingleThreadExecutor()
    setContentView(buildScannerLayout())

    if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
      startCameraPreview()
    } else {
      requestCameraPermission.launch(Manifest.permission.CAMERA)
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    scope.cancel()
    cameraExecutor?.shutdownNow()
    cameraExecutor = null
  }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

  private fun makePillBackground(fillColor: Int, strokeColor: Int = Color.TRANSPARENT): GradientDrawable {
    return GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dp(12).toFloat()
      setColor(fillColor)
      if (strokeColor != Color.TRANSPARENT) {
        setStroke(dp(1), strokeColor)
      }
    }
  }

  private fun buildScannerLayout(): View {
    val root = FrameLayout(this).apply {
      setBackgroundColor(Color.BLACK)
    }

    previewView = PreviewView(this).apply {
      layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
      )
      scaleType = PreviewView.ScaleType.FILL_CENTER
    }
    root.addView(previewView)

    val overlay = ScannerOverlayView(this).apply {
      layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
      )
    }
    root.addView(overlay)

    // 顶部操作栏（关闭 / 标题 / 手电筒）
    val topBar = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(16), dp(14), dp(16), dp(14))
      layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.TOP,
      )
    }

    val closeBtn = TextView(this).apply {
      text = "关闭"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      background = makePillBackground(0x66000000)
      setPadding(dp(14), dp(9), dp(14), dp(9))
      setOnClickListener {
        setResult(Activity.RESULT_CANCELED)
        finish()
      }
    }

    val titleView = TextView(this).apply {
      text = "扫描 2FA 二维码"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
      gravity = Gravity.CENTER
      layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }

    torchButton = TextView(this).apply {
      text = "手电筒"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      background = makePillBackground(0x66000000)
      setPadding(dp(14), dp(9), dp(14), dp(9))
      visibility = View.INVISIBLE
      setOnClickListener {
        val cam = camera ?: return@setOnClickListener
        if (cam.cameraInfo.hasFlashUnit()) {
          torchEnabled = !torchEnabled
          cam.cameraControl.enableTorch(torchEnabled)
          text = if (torchEnabled) "关灯" else "手电筒"
          background = makePillBackground(if (torchEnabled) 0xCC1E5D88.toInt() else 0x66000000)
        }
      }
    }

    topBar.addView(closeBtn)
    topBar.addView(titleView)
    topBar.addView(torchButton)
    root.addView(topBar)

    // 底部提示与相册识图按钮
    val bottomBar = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(dp(20), dp(16), dp(20), dp(24))
      layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.BOTTOM,
      )
    }

    statusLabel = TextView(this).apply {
      text = "将 2FA 二维码放入取景框内自动识别"
      setTextColor(0xE6FFFFFF.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      gravity = Gravity.CENTER
      setPadding(dp(8), dp(0), dp(8), dp(16))
    }

    val galleryBtn = TextView(this).apply {
      text = "从相册选择二维码图片"
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
      gravity = Gravity.CENTER
      background = makePillBackground(0xCC1B4D6E.toInt(), 0x55FFFFFF)
      setPadding(dp(22), dp(12), dp(22), dp(12))
      setOnClickListener {
        pickImageLauncher.launch(arrayOf("image/*"))
      }
    }

    bottomBar.addView(statusLabel)
    bottomBar.addView(galleryBtn)
    root.addView(bottomBar)

    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
      topBar.setPadding(dp(16) + bars.left, dp(14) + bars.top, dp(16) + bars.right, dp(14))
      bottomBar.setPadding(dp(20) + bars.left, dp(16), dp(20) + bars.right, dp(24) + bars.bottom)
      insets
    }

    return root
  }

  private fun startCameraPreview() {
    val providerFuture = ProcessCameraProvider.getInstance(this)
    providerFuture.addListener(
      {
        try {
          val provider = providerFuture.get()
          val preview = Preview.Builder().build().also {
            it.surfaceProvider = previewView.surfaceProvider
          }

          val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()

          val executor = cameraExecutor ?: return@addListener
          analysis.setAnalyzer(executor) { imageProxy ->
            analyzeFrame(imageProxy)
          }

          provider.unbindAll()
          val bound = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
          camera = bound
          torchButton.visibility = if (bound.cameraInfo.hasFlashUnit()) View.VISIBLE else View.INVISIBLE
        } catch (err: Exception) {
          statusLabel.text = "无法打开相机，请点击下方从相册选择二维码图片"
        }
      },
      ContextCompat.getMainExecutor(this),
    )
  }

  private fun analyzeFrame(imageProxy: ImageProxy) {
    try {
      if (delivered.get()) return
      val plane = imageProxy.planes.firstOrNull() ?: return
      val width = imageProxy.width
      val height = imageProxy.height
      val rowStride = plane.rowStride
      val buffer = plane.buffer
      val yBytes = ByteArray(width * height)
      if (rowStride == width) {
        buffer.get(yBytes)
      } else {
        val rowBuf = ByteArray(rowStride)
        for (row in 0 until height) {
          val remaining = buffer.remaining()
          if (remaining <= 0) break
          val toRead = minOf(rowStride, remaining)
          buffer.get(rowBuf, 0, toRead)
          System.arraycopy(rowBuf, 0, yBytes, row * width, minOf(width, toRead))
        }
      }

      val decoded = QrCodeDecoder.decodeYuvLuminance(yBytes, width, height)
      if (!decoded.isNullOrBlank()) {
        deliverResult(decoded)
      }
    } catch (_: Exception) {
      // 单帧解码失败继续分析下一帧
    } finally {
      imageProxy.close()
    }
  }

  private fun decodeSelectedImage(uri: Uri) {
    statusLabel.text = "正在识别图片中的二维码…"
    scope.launch {
      val decoded = try {
        QrCodeDecoder.decodeImageUri(this@QrScannerActivity, uri)
      } catch (_: Exception) {
        null
      }
      withContext(Dispatchers.Main) {
        if (!decoded.isNullOrBlank()) {
          deliverResult(decoded)
        } else {
          statusLabel.text = "将 2FA 二维码放入取景框内自动识别"
          Toast.makeText(this@QrScannerActivity, "未在图片中识别到二维码，请换一张清晰截图", Toast.LENGTH_SHORT).show()
        }
      }
    }
  }

  private fun deliverResult(qrText: String) {
    if (!delivered.compareAndSet(false, true)) return
    runOnUiThread {
      val data = Intent().putExtra(EXTRA_QR_TEXT, qrText)
      setResult(Activity.RESULT_OK, data)
      finish()
    }
  }

  /** 半透明暗角 + 四角取景框引导层 */
  private class ScannerOverlayView(context: Context) : View(context) {
    private val scrimPaint = Paint().apply {
      color = 0x88000000.toInt()
      style = Paint.Style.FILL
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = 0x66FFFFFF
      style = Paint.Style.STROKE
      strokeWidth = 2f
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = 0xFF56B4E9.toInt()
      style = Paint.Style.STROKE
      strokeWidth = 8f
      strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      val size = (minOf(width, height) * 0.66f).coerceIn(320f, 760f)
      val left = (width - size) / 2f
      val top = (height - size) / 2f - height * 0.04f
      val right = left + size
      val bottom = top + size

      // 四周暗角
      canvas.drawRect(0f, 0f, width.toFloat(), top, scrimPaint)
      canvas.drawRect(0f, bottom, width.toFloat(), height.toFloat(), scrimPaint)
      canvas.drawRect(0f, top, left, bottom, scrimPaint)
      canvas.drawRect(right, top, width.toFloat(), bottom, scrimPaint)

      // 取景框细线
      val rect = RectF(left, top, right, bottom)
      canvas.drawRect(rect, framePaint)

      // 四角高亮折线
      val len = size * 0.12f
      // 左上
      canvas.drawLine(left, top, left + len, top, cornerPaint)
      canvas.drawLine(left, top, left, top + len, cornerPaint)
      // 右上
      canvas.drawLine(right - len, top, right, top, cornerPaint)
      canvas.drawLine(right, top, right, top + len, cornerPaint)
      // 左下
      canvas.drawLine(left, bottom - len, left, bottom, cornerPaint)
      canvas.drawLine(left, bottom, left + len, bottom, cornerPaint)
      // 右下
      canvas.drawLine(right - len, bottom, right, bottom, cornerPaint)
      canvas.drawLine(right, bottom - len, right, bottom, cornerPaint)
    }
  }
}
