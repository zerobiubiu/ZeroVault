package com.zerovault.app.qr

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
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
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.zerovault.app.ui.theme.ZvScannerColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
  private val mainHandler = Handler(Looper.getMainLooper())
  private val delivered = AtomicBoolean(false)
  private var cameraExecutor: ExecutorService? = null
  private var camera: Camera? = null
  private var cameraStartRequested = false
  private var torchEnabled = false

  private lateinit var previewView: PreviewView
  private lateinit var statusLabel: TextView
  private lateinit var torchButton: TextView
  private lateinit var settingsButton: TextView
  private var overlayView: ScannerOverlayView? = null
  private var multiTouchInProgress = false
  private var reusableYBuffer: ByteArray? = null
  private var reusableRowBuffer: ByteArray? = null
  private var reusableRotationBuffer: ByteArray? = null

  private val requestCameraPermission = registerForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    if (granted) {
      settingsButton.visibility = View.GONE
      startCameraPreview()
    } else {
      statusLabel.text = "未获得相机权限，可点击下方从相册选择二维码截图导入"
      settingsButton.visibility = View.VISIBLE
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

    // Edge-to-Edge 系统栏适配：透明系统栏 + 深色背景浅色图标
    WindowCompat.setDecorFitsSystemWindows(window, false)
    @Suppress("DEPRECATION")
    window.statusBarColor = Color.TRANSPARENT
    @Suppress("DEPRECATION")
    window.navigationBarColor = Color.TRANSPARENT
    WindowInsetsControllerCompat(window, window.decorView).apply {
      isAppearanceLightStatusBars = false
      isAppearanceLightNavigationBars = false
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      window.isNavigationBarContrastEnforced = false
    }

    cameraExecutor = Executors.newSingleThreadExecutor()
    setContentView(buildScannerLayout())

    if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
      startCameraPreview()
    } else {
      requestCameraPermission.launch(Manifest.permission.CAMERA)
    }
  }

  override fun onResume() {
    super.onResume()
    if (!::settingsButton.isInitialized) return
    // 从系统设置授权返回时不会触发权限请求回调，这里重新检查权限
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
      settingsButton.visibility = View.GONE
      if (camera == null) startCameraPreview()
    } else {
      settingsButton.visibility = View.VISIBLE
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

  private fun makePillBackground(fillColor: Int, strokeColor: Int = Color.TRANSPARENT): RippleDrawable {
    val shape = GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      cornerRadius = dp(24).toFloat()
      setColor(fillColor)
      if (strokeColor != Color.TRANSPARENT) {
        setStroke(dp(1), strokeColor)
      }
    }
    return RippleDrawable(ColorStateList.valueOf(ZvScannerColors.ripple), shape, shape)
  }

  private fun styleCapsuleButton(view: TextView) {
    view.minHeight = dp(48)
    view.gravity = Gravity.CENTER
    view.setPadding(dp(18), 0, dp(18), 0)
    view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
  }

  private fun buildScannerLayout(): View {
    val root = FrameLayout(this).apply {
      setBackgroundColor(ZvScannerColors.backdrop)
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
    overlayView = overlay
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
      contentDescription = "关闭扫码"
      setTextColor(ZvScannerColors.text)
      background = makePillBackground(ZvScannerColors.pillBg)
      styleCapsuleButton(this)
      setOnClickListener {
        setResult(Activity.RESULT_CANCELED)
        finish()
      }
    }

    val titleView = TextView(this).apply {
      text = "扫描 2FA 二维码"
      setTextColor(ZvScannerColors.text)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
      gravity = Gravity.CENTER
      layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }

    torchButton = TextView(this).apply {
      text = "手电筒"
      contentDescription = "切换手电筒"
      setTextColor(ZvScannerColors.text)
      background = makePillBackground(ZvScannerColors.pillBg)
      styleCapsuleButton(this)
      visibility = View.INVISIBLE
      setOnClickListener {
        val cam = camera ?: return@setOnClickListener
        if (cam.cameraInfo.hasFlashUnit()) {
          torchEnabled = !torchEnabled
          cam.cameraControl.enableTorch(torchEnabled)
          text = if (torchEnabled) "关灯" else "手电筒"
          setTextColor(if (torchEnabled) ZvScannerColors.textOnAccent else ZvScannerColors.text)
          background = makePillBackground(if (torchEnabled) ZvScannerColors.cornerIdle else ZvScannerColors.pillBg)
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
      setTextColor(ZvScannerColors.textMuted)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      gravity = Gravity.CENTER
      setPadding(dp(8), dp(0), dp(8), dp(16))
    }

    val galleryBtn = TextView(this).apply {
      text = "从相册选择二维码图片"
      contentDescription = "从相册选择二维码图片"
      setTextColor(ZvScannerColors.text)
      gravity = Gravity.CENTER
      background = makePillBackground(ZvScannerColors.pillActionBg, ZvScannerColors.pillActionStroke)
      styleCapsuleButton(this)
      minWidth = dp(220)
      setOnClickListener {
        pickImageLauncher.launch(arrayOf("image/*"))
      }
    }

    settingsButton = TextView(this).apply {
      text = "前往系统设置"
      contentDescription = "前往系统设置开启相机权限"
      setTextColor(ZvScannerColors.text)
      gravity = Gravity.CENTER
      background = makePillBackground(ZvScannerColors.pillBg, ZvScannerColors.pillOutlineStroke)
      styleCapsuleButton(this)
      minWidth = dp(220)
      visibility = View.GONE
      layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      ).apply {
        topMargin = dp(12)
      }
      setOnClickListener {
        startActivity(
          Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
          ),
        )
      }
    }

    // 预览手势：双指缩放 + 点按对焦测光
    val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
      override fun onScale(detector: ScaleGestureDetector): Boolean {
        val cam = camera ?: return false
        val zoomState = cam.cameraInfo.zoomState.value ?: return false
        val targetRatio = (zoomState.zoomRatio * detector.scaleFactor)
          .coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
        cam.cameraControl.setZoomRatio(targetRatio)
        return true
      }
    })
    previewView.setOnTouchListener { _, event ->
      scaleDetector.onTouchEvent(event)
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> multiTouchInProgress = false
        MotionEvent.ACTION_POINTER_DOWN -> multiTouchInProgress = true
        MotionEvent.ACTION_UP -> {
          if (!multiTouchInProgress && !scaleDetector.isInProgress) {
            focusAt(event.x, event.y)
          }
        }
      }
      true
    }

    bottomBar.addView(statusLabel)
    bottomBar.addView(galleryBtn)
    bottomBar.addView(settingsButton)
    root.addView(bottomBar)

    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
      topBar.setPadding(dp(16) + bars.left, dp(14) + bars.top, dp(16) + bars.right, dp(14))
      bottomBar.setPadding(dp(20) + bars.left, dp(16), dp(20) + bars.right, dp(24) + bars.bottom)
      insets
    }

    return root
  }

  private fun focusAt(x: Float, y: Float) {
    val cam = camera ?: return
    val point = previewView.meteringPointFactory.createPoint(x, y)
    val action = FocusMeteringAction.Builder(
      point,
      FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE,
    ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
    cam.cameraControl.startFocusAndMetering(action)
  }

  private fun startCameraPreview() {
    if (cameraStartRequested) return
    cameraStartRequested = true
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
          cameraStartRequested = false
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
      if (width <= 0 || height <= 0) return
      val yBytes = reusableYBuffer?.takeIf { it.size >= width * height }
        ?: ByteArray(width * height).also { reusableYBuffer = it }
      if (rowStride == width) {
        buffer.get(yBytes, 0, width * height)
      } else {
        val rowBuf = reusableRowBuffer?.takeIf { it.size >= rowStride }
          ?: ByteArray(rowStride).also { reusableRowBuffer = it }
        val rowBytes = minOf(rowStride, rowBuf.size)
        for (row in 0 until height) {
          val remaining = buffer.remaining()
          if (remaining <= 0) break
          val toRead = minOf(rowBytes, remaining)
          buffer.get(rowBuf, 0, toRead)
          System.arraycopy(rowBuf, 0, yBytes, row * width, minOf(width, toRead))
        }
      }

      val rotationDegrees = imageProxy.imageInfo.rotationDegrees
      val rotationBuffer = if (rotationDegrees % 360 != 0) {
        reusableRotationBuffer?.takeIf { it.size >= width * height }
          ?: ByteArray(width * height).also { reusableRotationBuffer = it }
      } else {
        null
      }
      val decoded = QrCodeDecoder.decodeYuvLuminance(yBytes, width, height, rotationDegrees, rotationBuffer)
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
      if (isFinishing || isDestroyed) return@runOnUiThread
      // 识别成功瞬态反馈（Peak-End Rule）：取景框四角闪成功绿 + 轻触觉确认 + 120ms 定格
      overlayView?.showSuccess()
      statusLabel.text = "识别成功"
      val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.CONFIRM
      } else {
        HapticFeedbackConstants.KEYBOARD_TAP
      }
      window.decorView.performHapticFeedback(effect)
      mainHandler.postDelayed({
        if (isFinishing || isDestroyed) return@postDelayed
        val data = Intent().putExtra(EXTRA_QR_TEXT, qrText)
        setResult(Activity.RESULT_OK, data)
        finish()
      }, 120L)
    }
  }

  /** 半透明暗角 + 四角取景框引导层 */
  private class ScannerOverlayView(context: Context) : View(context) {
    // 全部尺寸按设备密度换算，避免高分屏取景框过小、描边过细
    private val density = resources.displayMetrics.density
    private val scrimPaint = Paint().apply {
      color = ZvScannerColors.scrim
      style = Paint.Style.FILL
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = ZvScannerColors.frameStroke
      style = Paint.Style.STROKE
      strokeWidth = 1.5f * density
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      color = ZvScannerColors.cornerIdle
      style = Paint.Style.STROKE
      strokeWidth = 3.5f * density
      strokeCap = Paint.Cap.ROUND
    }
    private val successFillPaint = Paint().apply {
      color = ZvScannerColors.successTint
      style = Paint.Style.FILL
    }
    private var success = false

    fun showSuccess() {
      success = true
      cornerPaint.color = ZvScannerColors.cornerSuccess
      cornerPaint.strokeWidth = 4.5f * density
      framePaint.color = ZvScannerColors.cornerSuccess
      framePaint.strokeWidth = 2f * density
      invalidate()
    }

    override fun onDraw(canvas: Canvas) {
      super.onDraw(canvas)
      val minPx = 220f * density
      val maxPx = 300f * density
      val size = (minOf(width, height) * 0.66f).coerceIn(minPx, maxPx)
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
      if (success) {
        canvas.drawRect(rect, successFillPaint)
      }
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
