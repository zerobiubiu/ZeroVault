package com.zerovault.app.storage

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.view.HapticFeedbackConstants
import android.view.autofill.AutofillManager
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.WritableMap
import com.zerovault.app.MainActivity
import com.zerovault.app.MainApplication
import com.zerovault.app.autofill.AutofillEntryRecord
import com.zerovault.app.autofill.AutofillSecurityMatcher
import com.zerovault.app.autofill.AutofillSessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * ZeroVault 存储与系统边界模块：
 * - Android SAF 文档持久化异步读写（强校验 content://、64 MiB 上限、写前自动本地备份 + fd.sync()）；
 * - 应用私有沙盒文件异步原子读写（唯一临时文件 + fsync + 路径穿越防护）；
 * - 全局 FLAG_SECURE 策略控制（覆盖全部 Activity）；
 * - 监听式敏感剪贴板清除（不后台读取剪贴板、不驻留明文快照、API 24+ 写入 IS_SENSITIVE 标记）；
 * - 单调时钟接口与 Autofill 进程内安全会话同步及后台自动锁库配置。
 */
class SafStorageModule(private val reactContext: ReactApplicationContext) :
  ReactContextBaseJavaModule(reactContext) {

  companion object {
    private const val REQ_OPEN_DOCUMENT = 49101
    private const val REQ_CREATE_DOCUMENT = 49102
    private const val SANDBOX_ROOT_DIR = "zerovault"
    private const val MAX_FILE_BYTES = 64 * 1024 * 1024 // 64 MiB
    private const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val pendingPromise = AtomicReference<Promise?>(null)
  private val mainHandler = Handler(Looper.getMainLooper())
  private var clipboardClearRunnable: Runnable? = null
  private val clipboardGeneration = AtomicLong(0L)
  @Volatile
  private var clipListenerRegistered = false

  private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
    // 任意外部复制都会递增代次，使既有延迟清除任务自动失效，绝不误清用户后续复制内容
    clipboardGeneration.incrementAndGet()
  }

  @Volatile
  private var screenOffLockEnabled = false
  private val screenOffLockedFlag = AtomicBoolean(false)
  @Volatile
  private var screenOffReceiverRegistered = false

  private val screenOffReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      if (intent?.action != Intent.ACTION_SCREEN_OFF) return
      if (!screenOffLockEnabled) return
      AutofillSessionStore.clear()
      screenOffLockedFlag.set(true)
    }
  }

  private val activityListener: ActivityEventListener = object : BaseActivityEventListener() {
    override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
      if (requestCode != REQ_OPEN_DOCUMENT && requestCode != REQ_CREATE_DOCUMENT) return
      val promise = pendingPromise.getAndSet(null) ?: return

      if (resultCode != Activity.RESULT_OK || data?.data == null) {
        promise.reject("SAF_CANCELED", "用户取消了文件选择")
        return
      }
      val uri = data.data!!
      scope.launch {
        try {
          val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
          try {
            reactContext.contentResolver.takePersistableUriPermission(uri, flags)
          } catch (_: SecurityException) {
            try {
              reactContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
              )
            } catch (_: SecurityException) {
              // 临时 URI 仍可用于单次读取
            }
          }
          val meta = queryUriMeta(uri)
          promise.resolve(meta)
        } catch (e: Exception) {
          promise.reject("SAF_RESULT_ERROR", e.message, e)
        }
      }
    }
  }

  init {
    reactContext.addActivityEventListener(activityListener)
  }

  override fun getName(): String = "ZeroVaultStorage"

  override fun invalidate() {
    reactContext.removeActivityEventListener(activityListener)
    pendingPromise.getAndSet(null)?.reject("SAF_CANCELED", "存储模块已销毁")
    clipboardClearRunnable?.let { mainHandler.removeCallbacks(it) }
    clipboardClearRunnable = null
    if (clipListenerRegistered) {
      try {
        val clipboard = reactContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.removePrimaryClipChangedListener(clipChangedListener)
      } catch (_: Exception) {
        // 忽略反注册异常
      }
      clipListenerRegistered = false
    }
    screenOffLockEnabled = false
    if (screenOffReceiverRegistered) {
      try {
        reactContext.unregisterReceiver(screenOffReceiver)
      } catch (_: Exception) {
        // 忽略反注册异常
      }
      screenOffReceiverRegistered = false
    }
    scope.cancel()
    super.invalidate()
  }

  private fun queryUriMeta(uri: Uri) = Arguments.createMap().apply {
    var displayName = uri.lastPathSegment ?: "database.kdbx"
    var size = -1L
    reactContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
      ?.use { cursor ->
        if (cursor.moveToFirst()) {
          val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
          if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: displayName
          if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
        }
      }
    putString("uri", uri.toString())
    putString("displayName", displayName)
    putDouble("size", size.toDouble())
  }

  private fun resolveSafePrivateFile(relativePath: String): File {
    val root = File(reactContext.filesDir, SANDBOX_ROOT_DIR).canonicalFile
    if (!root.exists()) root.mkdirs()
    val sanitized = relativePath.trimStart('/', '\\')
    require(sanitized.isNotEmpty() && !sanitized.contains("..")) { "非法沙盒路径: $relativePath" }
    val target = File(root, sanitized).canonicalFile
    require(target.path.startsWith(root.path + File.separator)) { "检测到路径穿越尝试: $relativePath" }
    return target
  }

  private fun assertContentUri(uriString: String): Uri {
    val uri = Uri.parse(uriString)
    require(uri.scheme == ContentResolver.SCHEME_CONTENT) {
      "SAF 操作仅允许 content:// URI，已拒绝: ${uri.scheme ?: "unknown"}"
    }
    return uri
  }

  private fun readBoundedStream(input: java.io.InputStream, maxBytes: Int = MAX_FILE_BYTES): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    input.use { stream ->
      while (true) {
        val read = stream.read(buf)
        if (read < 0) break
        total += read
        if (total > maxBytes) {
          throw IllegalStateException("文件体积超过 ${maxBytes / (1024 * 1024)} MiB 安全上限")
        }
        out.write(buf, 0, read)
      }
    }
    return out.toByteArray()
  }

  private fun writeAtomicPrivateBytes(file: File, bytes: ByteArray) {
    file.parentFile?.mkdirs()
    val tmp = File.createTempFile("${file.name}.", ".tmp", file.parentFile)
    try {
      FileOutputStream(tmp).use { fos ->
        fos.write(bytes)
        fos.flush()
        try {
          fos.fd.sync()
        } catch (_: Exception) {
          // 某些虚拟文件系统不支持 fsync
        }
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        try {
          Files.move(
            tmp.toPath(),
            file.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
          )
        } catch (_: Exception) {
          Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
      } else {
        if (!tmp.renameTo(file)) {
          tmp.copyTo(file, overwrite = true)
          tmp.delete()
        }
      }
    } finally {
      if (tmp.exists()) tmp.delete()
    }
  }

  /**
   * 写入外部 SAF 文档前，先将原文件内容备份到应用私有目录，防止写入中断导致原库损坏无法找回。
   */
  private fun backupSafDocumentBeforeWrite(uri: Uri) {
    try {
      val existing = reactContext.contentResolver.openInputStream(uri)?.use {
        readBoundedStream(it, MAX_FILE_BYTES)
      }
      if (existing != null && existing.isNotEmpty()) {
        val uriHash = MessageDigest.getInstance("SHA-256")
          .digest(uri.toString().toByteArray(Charsets.UTF_8))
          .take(8)
          .joinToString("") { "%02x".format(it) }
        val backupFile = resolveSafePrivateFile("backups/saf_${uriHash}.bak.kdbx")
        writeAtomicPrivateBytes(backupFile, existing)
      }
    } catch (_: Exception) {
      // 新建空文档或只写 URI 无法预读，跳过预备份
    }
  }

  @ReactMethod
  fun pickDocument(promise: Promise) {
    val activity = reactContext.currentActivity
    if (activity == null) {
      promise.reject("NO_ACTIVITY", "当前没有可见的 Activity")
      return
    }
    if (!pendingPromise.compareAndSet(null, promise)) {
      promise.reject("SAF_BUSY", "已有正在进行的文件选择操作")
      return
    }
    try {
      val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        addFlags(
          Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
      }
      activity.startActivityForResult(intent, REQ_OPEN_DOCUMENT)
    } catch (e: Exception) {
      pendingPromise.compareAndSet(promise, null)
      promise.reject("SAF_LAUNCH_ERROR", e.message ?: "无法启动系统文件选择器", e)
    }
  }

  @ReactMethod
  fun createDocument(suggestedName: String, promise: Promise) {
    val activity = reactContext.currentActivity
    if (activity == null) {
      promise.reject("NO_ACTIVITY", "当前没有可见的 Activity")
      return
    }
    if (!pendingPromise.compareAndSet(null, promise)) {
      promise.reject("SAF_BUSY", "已有正在进行的文件创建操作")
      return
    }
    try {
      val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/octet-stream"
        putExtra(Intent.EXTRA_TITLE, suggestedName)
        addFlags(
          Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
      }
      activity.startActivityForResult(intent, REQ_CREATE_DOCUMENT)
    } catch (e: Exception) {
      pendingPromise.compareAndSet(promise, null)
      promise.reject("SAF_LAUNCH_ERROR", e.message ?: "无法启动系统文件创建器", e)
    }
  }

  @ReactMethod
  fun readDocumentBase64(uriString: String, promise: Promise) {
    scope.launch {
      try {
        val uri = assertContentUri(uriString)
        // 先检查声明大小，超限时提前拒绝
        reactContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
          if (cursor.moveToFirst() && !cursor.isNull(0)) {
            val declaredSize = cursor.getLong(0)
            if (declaredSize > MAX_FILE_BYTES) {
              throw IllegalStateException("所选文件体积超过 64 MiB 安全上限")
            }
          }
        }
        val bytes = reactContext.contentResolver.openInputStream(uri)?.use { readBoundedStream(it) }
          ?: throw IllegalStateException("无法打开 SAF 输入流")
        promise.resolve(Base64.encodeToString(bytes, Base64.NO_WRAP))
      } catch (e: SecurityException) {
        promise.reject("SAF_PERMISSION_REVOKED", "文件访问权限已被系统撤销，请重新选择文件", e)
      } catch (oom: OutOfMemoryError) {
        promise.reject("SAF_READ_OOM", "文件过大，内存不足", oom)
      } catch (e: Exception) {
        promise.reject("SAF_READ_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun writeDocumentBase64(uriString: String, dataB64: String, promise: Promise) {
    scope.launch {
      try {
        val uri = assertContentUri(uriString)
        val bytes = Base64.decode(dataB64, Base64.NO_WRAP)
        require(bytes.size <= MAX_FILE_BYTES) { "待写入文件超过 64 MiB 安全上限" }

        // 写前保留旧文件私有备份，防止截断写盘中途异常造成原库损毁
        backupSafDocumentBeforeWrite(uri)

        var wrote = false
        try {
          reactContext.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
            FileOutputStream(pfd.fileDescriptor).use { fos ->
              fos.channel.truncate(0)
              fos.write(bytes)
              fos.flush()
              try {
                fos.fd.sync()
              } catch (_: Exception) {
                // 部分云盘 Provider 不支持 sync
              }
            }
            wrote = true
          }
        } catch (_: Exception) {
          // 部分 SAF Provider 仅支持 openOutputStream("wt") / "w"
        }

        if (!wrote) {
          val stream = try {
            reactContext.contentResolver.openOutputStream(uri, "wt")
          } catch (_: Exception) {
            reactContext.contentResolver.openOutputStream(uri, "w")
          } ?: throw IllegalStateException("无法打开 SAF 输出流")
          stream.use { out ->
            out.write(bytes)
            out.flush()
          }
        }
        promise.resolve(true)
      } catch (e: SecurityException) {
        promise.reject("SAF_PERMISSION_REVOKED", "缺少该文件的写入权限，请重新授权", e)
      } catch (oom: OutOfMemoryError) {
        promise.reject("SAF_WRITE_OOM", "文件过大，内存不足", oom)
      } catch (e: Exception) {
        promise.reject("SAF_WRITE_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun readPrivateFileBase64(relativePath: String, promise: Promise) {
    scope.launch {
      try {
        val file = resolveSafePrivateFile(relativePath)
        if (!file.exists()) {
          promise.resolve(null)
          return@launch
        }
        require(file.length() <= MAX_FILE_BYTES) { "私密文件体积超出 64 MiB 安全上限" }
        promise.resolve(Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
      } catch (e: Exception) {
        promise.reject("PRIVATE_READ_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun writePrivateFileBase64(relativePath: String, dataB64: String, promise: Promise) {
    scope.launch {
      try {
        val file = resolveSafePrivateFile(relativePath)
        val bytes = Base64.decode(dataB64, Base64.NO_WRAP)
        require(bytes.size <= MAX_FILE_BYTES) { "待写入私密文件体积超出 64 MiB 安全上限" }
        writeAtomicPrivateBytes(file, bytes)
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("PRIVATE_WRITE_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun deletePrivateFile(relativePath: String, promise: Promise) {
    scope.launch {
      try {
        val file = resolveSafePrivateFile(relativePath)
        if (file.exists()) file.delete()
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("PRIVATE_DELETE_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun setSecureScreen(enabled: Boolean, promise: Promise) {
    MainApplication.setSecureScreenEnabled(enabled)
    promise.resolve(true)
  }

  /**
   * 同步返回系统单调时钟（毫秒），防系统墙钟回拨绕过自动锁定超时。
   */
  @ReactMethod(isBlockingSynchronousMethod = true)
  fun getElapsedRealtimeMsSync(): Double {
    return SystemClock.elapsedRealtime().toDouble()
  }

  @ReactMethod(isBlockingSynchronousMethod = true)
  fun getSystemInsetsSync(): WritableMap {
    val density = reactContext.resources.displayMetrics.density.coerceAtLeast(1f)
    var topPx = 0
    var bottomPx = 0
    var leftPx = 0
    var rightPx = 0

    val activity = reactContext.currentActivity
    if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val metricsInsets = activity.windowManager.currentWindowMetrics.windowInsets
      val compat = WindowInsetsCompat.toWindowInsetsCompat(metricsInsets)
      val barsAndCutout = compat.getInsets(
        WindowInsetsCompat.Type.statusBars() or
          WindowInsetsCompat.Type.displayCutout() or
          WindowInsetsCompat.Type.navigationBars(),
      )
      topPx = barsAndCutout.top
      bottomPx = barsAndCutout.bottom
      leftPx = barsAndCutout.left
      rightPx = barsAndCutout.right
    } else {
      val rootInsets = activity?.window?.decorView?.rootWindowInsets
      if (rootInsets != null) {
        val compat = WindowInsetsCompat.toWindowInsetsCompat(rootInsets)
        val barsAndCutout = compat.getInsets(
          WindowInsetsCompat.Type.statusBars() or
            WindowInsetsCompat.Type.displayCutout() or
            WindowInsetsCompat.Type.navigationBars(),
        )
        topPx = barsAndCutout.top
        bottomPx = barsAndCutout.bottom
        leftPx = barsAndCutout.left
        rightPx = barsAndCutout.right
      }
    }

    if (topPx <= 0) {
      val resId = reactContext.resources.getIdentifier("status_bar_height", "dimen", "android")
      if (resId > 0) {
        topPx = reactContext.resources.getDimensionPixelSize(resId)
      }
    }

    return Arguments.createMap().apply {
      putDouble("top", (topPx / density).toDouble())
      putDouble("bottom", (bottomPx / density).toDouble())
      putDouble("left", (leftPx / density).toDouble())
      putDouble("right", (rightPx / density).toDouble())
    }
  }

  @ReactMethod
  fun setSystemBarsStyle(darkIcons: Boolean) {
    val activity = reactContext.currentActivity ?: return
    activity.runOnUiThread {
      val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
      controller.isAppearanceLightStatusBars = darkIcons
      controller.isAppearanceLightNavigationBars = darkIcons
    }
  }

  @ReactMethod
  fun copySensitiveToClipboard(text: String, label: String, clearAfterMs: Int, promise: Promise) {
    mainHandler.post {
      try {
        val clipboard = reactContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (!clipListenerRegistered) {
          clipboard.addPrimaryClipChangedListener(clipChangedListener)
          clipListenerRegistered = true
        }

        val clip = ClipData.newPlainText(label, text)
        clip.description.extras = PersistableBundle().apply {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
          } else {
            // Android 12 及 Gboard 兼容键名
            putBoolean(EXTRA_IS_SENSITIVE_COMPAT, true)
          }
        }
        clipboard.setPrimaryClip(clip)
        // setPrimaryClip 触发一次异步监听事件，用当前代次 + 1 作为基准（不持有明文密码快照！）
        val expectedGen = clipboardGeneration.incrementAndGet()

        clipboardClearRunnable?.let { mainHandler.removeCallbacks(it) }
        clipboardClearRunnable = null

        if (clearAfterMs > 0) {
          val task = Runnable {
            // 仅当期间用户未复制过其他内容（代次未进一步增长）时直接清空，绕开 Android 10+ 后台禁读限制
            if (clipboardGeneration.get() <= expectedGen + 1L) {
              try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                  clipboard.clearPrimaryClip()
                } else {
                  clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
              } catch (_: Exception) {
                // 忽略清理异常
              }
            }
          }
          clipboardClearRunnable = task
          mainHandler.postDelayed(task, clearAfterMs.toLong())
        }
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("CLIPBOARD_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun isAutofillServiceEnabled(promise: Promise) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      promise.resolve(false)
      return
    }
    try {
      val afm = reactContext.getSystemService(AutofillManager::class.java)
      promise.resolve(afm?.hasEnabledAutofillServices() == true)
    } catch (e: Exception) {
      promise.reject("AUTOFILL_CHECK_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun openAutofillSettings(promise: Promise) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      promise.resolve(false)
      return
    }
    try {
      val intent = Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).apply {
        data = Uri.parse("package:${reactContext.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      reactContext.startActivity(intent)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("AUTOFILL_SETTINGS_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun configureAutofillAutoLock(timeoutMs: Int, promise: Promise) {
    AutofillSessionStore.configureAutoLock(timeoutMs.toLong())
    promise.resolve(true)
  }

  @ReactMethod
  fun configureAutofillPrefs(clipboardClearMs: Int, copyTotpEnabled: Boolean, promise: Promise) {
    AutofillSessionStore.configurePrefs(clipboardClearMs.toLong(), copyTotpEnabled)
    promise.resolve(true)
  }

  @ReactMethod
  fun triggerHaptic(kind: String, promise: Promise) {
    val activity = reactContext.currentActivity
    if (activity == null) {
      promise.resolve(false)
      return
    }
    activity.runOnUiThread {
      try {
        val decor = activity.window?.decorView
        if (decor == null) {
          promise.resolve(false)
          return@runOnUiThread
        }
        val effect = if (kind == "reject") {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
          } else {
            HapticFeedbackConstants.LONG_PRESS
          }
        } else {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
          } else {
            HapticFeedbackConstants.KEYBOARD_TAP
          }
        }
        promise.resolve(decor.performHapticFeedback(effect))
      } catch (_: Exception) {
        promise.resolve(false)
      }
    }
  }

  @ReactMethod
  fun consumeAutofillSearchRequest(promise: Promise) {
    promise.resolve(com.zerovault.app.MainActivity.consumeOpenSearchRequest())
  }

  @ReactMethod
  fun syncAutofillSession(vaultId: String, entries: ReadableArray, promise: Promise) {
    try {
      val list = ArrayList<AutofillEntryRecord>(entries.size())
      for (i in 0 until entries.size()) {
        val map = entries.getMap(i) ?: continue
        val extraUrls = ArrayList<String>()
        if (map.hasKey("urls") && !map.isNull("urls")) {
          val urls = map.getArray("urls")
          if (urls != null) {
            for (j in 0 until urls.size()) {
              val value = urls.getString(j)
              if (!value.isNullOrBlank()) extraUrls.add(value)
            }
          }
        }
        list.add(
          AutofillEntryRecord(
            id = map.getString("id") ?: continue,
            title = map.getString("title") ?: "",
            username = map.getString("username") ?: "",
            password = map.getString("password") ?: "",
            url = map.getString("url") ?: "",
            totpUri = map.getString("totpUri") ?: "",
            additionalUrls = extraUrls,
          ),
        )
      }
      AutofillSessionStore.update(vaultId, list)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("AUTOFILL_SYNC_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun clearAutofillSession(promise: Promise) {
    AutofillSessionStore.clear()
    promise.resolve(true)
  }

  @ReactMethod
  fun consumePendingAutofillSave(promise: Promise) {
    val pending = AutofillSessionStore.consumePendingSave()
    if (pending == null) {
      promise.resolve(null)
      return
    }
    val map = Arguments.createMap().apply {
      putString("packageName", pending.packageName)
      putString("webDomain", pending.webDomain)
      putString("username", pending.username)
      putString("password", pending.password)
      putDouble("capturedAt", pending.capturedAt.toDouble())
    }
    promise.resolve(map)
  }

  @ReactMethod
  fun computeSafDocumentSha256(uriString: String, promise: Promise) {
    scope.launch {
      try {
        val uri = assertContentUri(uriString)
        var declaredTooLarge = false
        try {
          reactContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
              declaredTooLarge = cursor.getLong(0) > MAX_FILE_BYTES
            }
          }
        } catch (_: Exception) {
          // 元信息查询失败时交由流式读取执行上限校验
        }
        if (declaredTooLarge) {
          promise.reject("SAF_READ_ERROR", "文件体积超过 ${MAX_FILE_BYTES / (1024 * 1024)} MiB 安全上限")
          return@launch
        }
        val input = try {
          reactContext.contentResolver.openInputStream(uri)
        } catch (_: Exception) {
          null
        }
        if (input == null) {
          promise.resolve(null)
          return@launch
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        var total = 0
        var streamTooLarge = false
        input.use { stream ->
          while (true) {
            val read = stream.read(buf)
            if (read < 0) break
            total += read
            if (total > MAX_FILE_BYTES) {
              streamTooLarge = true
              break
            }
            digest.update(buf, 0, read)
          }
        }
        if (streamTooLarge) {
          promise.reject("SAF_READ_ERROR", "文件体积超过 ${MAX_FILE_BYTES / (1024 * 1024)} MiB 安全上限")
          return@launch
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        promise.resolve(sha256)
      } catch (e: SecurityException) {
        promise.resolve(null)
      } catch (e: IOException) {
        promise.resolve(null)
      } catch (e: IllegalArgumentException) {
        promise.reject("SAF_READ_ERROR", e.message, e)
      } catch (e: Exception) {
        promise.resolve(null)
      }
    }
  }

  @ReactMethod
  fun listSafBackups(promise: Promise) {
    scope.launch {
      try {
        val backupsDir = resolveSafePrivateFile("backups")
        val files = if (backupsDir.exists() && backupsDir.isDirectory) {
          backupsDir.listFiles()?.filter { it.isFile && it.name.endsWith(".bak.kdbx") } ?: emptyList()
        } else {
          emptyList()
        }
        val result = Arguments.createArray()
        files.sortedByDescending { it.lastModified() }.forEach { file ->
          result.pushMap(Arguments.createMap().apply {
            putString("name", file.name)
            putString("relativePath", "backups/${file.name}")
            putDouble("size", file.length().toDouble())
            putDouble("modifiedAt", file.lastModified().toDouble())
          })
        }
        promise.resolve(result)
      } catch (e: Exception) {
        promise.reject("SAF_BACKUP_LIST_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun listInstalledApps(promise: Promise) {
    scope.launch {
      try {
        val pm = reactContext.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = pm.queryIntentActivities(launcherIntent, 0)
        val selfPackage = reactContext.packageName
        val seen = HashSet<String>()
        val apps = ArrayList<Pair<String, String>>()
        for (info in resolveInfos) {
          val packageName = info.activityInfo?.packageName ?: continue
          if (packageName == selfPackage || !seen.add(packageName)) continue
          val label = try {
            info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: packageName
          } catch (_: Exception) {
            packageName
          }
          apps.add(packageName to label)
        }
        apps.sortBy { it.second }
        val result = Arguments.createArray()
        for ((packageName, label) in apps) {
          result.pushMap(Arguments.createMap().apply {
            putString("packageName", packageName)
            putString("label", label)
          })
        }
        promise.resolve(result)
      } catch (e: Exception) {
        promise.reject("APP_LIST_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun setCustomTrustedBrowsers(packages: ReadableArray, promise: Promise) {
    try {
      val list = ArrayList<String>(packages.size())
      for (i in 0 until packages.size()) {
        val value = packages.getString(i)
        if (!value.isNullOrBlank()) list.add(value.trim())
      }
      AutofillSecurityMatcher.setCustomTrustedBrowsers(list)
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("TRUSTED_BROWSERS_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun deliverAutofillSelectedEntry(entryId: String, promise: Promise) {
    try {
      promise.resolve(AutofillSessionStore.deliverPickedEntry(entryId))
    } catch (e: Exception) {
      promise.reject("AUTOFILL_DELIVER_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun consumeAutofillPickRequest(promise: Promise) {
    val pending = MainActivity.consumeAutofillPickRequest()
    if (pending == null) {
      promise.resolve(null)
      return
    }
    val map = Arguments.createMap().apply {
      putString("packageName", pending.first)
      putString("webDomain", pending.second)
    }
    promise.resolve(map)
  }

  @ReactMethod
  fun consumePendingOpenUri(promise: Promise) {
    val pending = MainActivity.consumePendingOpenUri()
    if (pending == null) {
      promise.resolve(null)
      return
    }
    val map = Arguments.createMap().apply {
      putString("uri", pending.first)
      putString("displayName", pending.second)
    }
    promise.resolve(map)
  }

  @ReactMethod
  fun configureScreenOffLock(enabled: Boolean, promise: Promise) {
    screenOffLockEnabled = enabled
    if (!enabled) {
      promise.resolve(true)
      return
    }
    try {
      if (!screenOffReceiverRegistered) {
        ContextCompat.registerReceiver(
          reactContext,
          screenOffReceiver,
          IntentFilter(Intent.ACTION_SCREEN_OFF),
          ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenOffReceiverRegistered = true
      }
      promise.resolve(true)
    } catch (e: Exception) {
      promise.reject("SCREEN_OFF_LOCK_ERROR", e.message, e)
    }
  }

  @ReactMethod
  fun consumeScreenOffLocked(promise: Promise) {
    promise.resolve(screenOffLockedFlag.getAndSet(false))
  }
}
