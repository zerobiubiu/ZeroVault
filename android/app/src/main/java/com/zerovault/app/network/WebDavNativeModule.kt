package com.zerovault.app.network

import android.util.Base64
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * ZeroVault 原生 OkHttp WebDAV 传输模块：
 * - 原生强制 HTTP 方法白名单（GET/PUT/HEAD/PROPFIND）与 HTTPS/MODERN_TLS 校验；
 * - 显式禁用 HTTP/HTTPS 自动重定向，防止 Authorization 凭据跨源泄漏；
 * - 流式读取响应体并强制限制 64 MiB 安全上限，配置 callTimeout，支持按 requestId 取消。
 */
class WebDavNativeModule(reactContext: ReactApplicationContext) :
  ReactContextBaseJavaModule(reactContext) {

  companion object {
    private const val MAX_RESPONSE_BYTES = 64 * 1024 * 1024 // 64 MiB
    private val ALLOWED_METHODS = setOf("GET", "PUT", "HEAD", "PROPFIND")
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val inFlightCalls = ConcurrentHashMap<String, Call>()

  private val httpsOnlyClient: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
    .build()

  private val allowCleartextClient: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT))
    .build()

  override fun getName(): String = "ZeroVaultWebDav"

  override fun invalidate() {
    for ((_, call) in inFlightCalls) {
      call.cancel()
    }
    inFlightCalls.clear()
    scope.cancel()
    super.invalidate()
  }

  @ReactMethod
  fun cancelRequest(requestId: String) {
    inFlightCalls.remove(requestId)?.cancel()
  }

  @ReactMethod
  fun request(
    url: String,
    method: String,
    headersMap: ReadableMap,
    bodyB64: String?,
    contentType: String?,
    timeoutMs: Int,
    allowInsecureHttp: Boolean,
    requestId: String?,
    promise: Promise,
  ) {
    scope.launch {
      var call: Call? = null
      try {
        val upperMethod = method.trim().uppercase()
        require(upperMethod in ALLOWED_METHODS) { "不允许的 WebDAV HTTP 方法: $method" }

        val parsedUrl = url.trim().toHttpUrlOrNull()
          ?: throw IllegalArgumentException("无效的 WebDAV 地址")
        if (parsedUrl.scheme == "http" && !allowInsecureHttp) {
          throw SecurityException("原生网络层已阻止未授权的明文 HTTP 请求，请使用 HTTPS 或显式开启允许 HTTP 开关")
        }
        if (parsedUrl.scheme != "https" && parsedUrl.scheme != "http") {
          throw SecurityException("仅支持 HTTPS/HTTP WebDAV 协议")
        }

        val safeTimeout = timeoutMs.coerceIn(3000, 120000).toLong()
        val template = if (parsedUrl.scheme == "http") allowCleartextClient else httpsOnlyClient
        val client = template.newBuilder()
          .connectTimeout(safeTimeout, TimeUnit.MILLISECONDS)
          .readTimeout(safeTimeout, TimeUnit.MILLISECONDS)
          .writeTimeout(safeTimeout, TimeUnit.MILLISECONDS)
          .callTimeout(safeTimeout * 2, TimeUnit.MILLISECONDS)
          .build()

        val reqBuilder = Request.Builder().url(parsedUrl)
        val iter = headersMap.keySetIterator()
        while (iter.hasNextKey()) {
          val key = iter.nextKey()
          val value = headersMap.getString(key)
          if (value != null) {
            reqBuilder.header(key, value)
          }
        }

        val requestBody = if (bodyB64 != null) {
          val bytes = Base64.decode(bodyB64, Base64.NO_WRAP)
          val mediaType = (contentType ?: "application/octet-stream").toMediaTypeOrNull()
          bytes.toRequestBody(mediaType)
        } else if (upperMethod == "PUT" || upperMethod == "PROPFIND") {
          ByteArray(0).toRequestBody((contentType ?: "application/octet-stream").toMediaTypeOrNull())
        } else {
          null
        }

        reqBuilder.method(upperMethod, requestBody)
        call = client.newCall(reqBuilder.build())
        if (!requestId.isNullOrBlank()) {
          inFlightCalls[requestId] = call
        }

        call.execute().use { response ->
          val bodyBytes = readBoundedBytes(response.body?.byteStream(), response.body?.contentLength() ?: -1L)
          val responseHeaders = Arguments.createMap()
          for (name in response.headers.names()) {
            val joined = response.headers.values(name).joinToString(", ")
            responseHeaders.putString(name.lowercase(), joined)
          }
          val result = Arguments.createMap().apply {
            putInt("status", response.code)
            putString("url", response.request.url.toString())
            putMap("headers", responseHeaders)
            putString("bodyB64", Base64.encodeToString(bodyBytes, Base64.NO_WRAP))
          }
          promise.resolve(result)
        }
      } catch (oom: OutOfMemoryError) {
        call?.cancel()
        promise.reject("WEBDAV_NATIVE_OOM", "响应数据过大，设备内存不足", oom)
      } catch (e: Exception) {
        promise.reject("WEBDAV_NATIVE_ERROR", e.message ?: "WebDAV 原生网络请求失败", e)
      } finally {
        if (!requestId.isNullOrBlank()) {
          inFlightCalls.remove(requestId)
        }
      }
    }
  }

  private fun readBoundedBytes(input: java.io.InputStream?, contentLength: Long): ByteArray {
    if (contentLength > MAX_RESPONSE_BYTES) {
      throw IllegalStateException("WebDAV 响应体积（$contentLength 字节）超过 64 MiB 安全上限")
    }
    if (input == null) return ByteArray(0)
    val initialCap = if (contentLength in 1..MAX_RESPONSE_BYTES) contentLength.toInt() else 8192
    val out = ByteArrayOutputStream(initialCap)
    val buffer = ByteArray(16 * 1024)
    var total = 0
    input.use { stream ->
      while (true) {
        val read = stream.read(buffer)
        if (read < 0) break
        total += read
        if (total > MAX_RESPONSE_BYTES) {
          throw IllegalStateException("WebDAV 响应体积超过 64 MiB 安全上限，已中止下载")
        }
        out.write(buffer, 0, read)
      }
    }
    return out.toByteArray()
  }
}
