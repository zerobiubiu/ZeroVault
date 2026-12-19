package com.zerovault.app.network

import okhttp3.Call
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

class WebDavTransportException(val code: String, message: String, cause: Throwable? = null) : IOException(message, cause)

data class WebDavHttpResponse(
  val status: Int,
  val url: String,
  val headers: Map<String, String>,
  val body: ByteArray? = null,
  val bytesWrittenToSink: Long = 0L,
)

/** 可为单次请求收紧上限。长度已知时直接移交原数组，失败或部分写入时擦除缓冲。 */
internal class WebDavResponseBuffer(val limit: Int) : ByteArrayOutputStream(0) {
  fun reserve(length: Long) {
    if (length > 0) buf = ByteArray(length.toInt())
  }

  fun takeBytes(): ByteArray = if (count == buf.size) buf.also { reset() } else toByteArray()

  override fun close() {
    buf.fill(0, 0, count)
    reset()
  }
}

/**
 * Kotlin OkHttp WebDAV 传输适配器（阶段 2，F15 传输边界）：
 * - 方法白名单 GET/PUT/HEAD/PROPFIND；
 * - HTTPS 强制 MODERN_TLS，允许局域网 HTTP 仅在显式 allowInsecureHttp=true；
 * - 永不跟随重定向（防 Authorization 跨源泄露）；
 * - 请求体/响应体均以 ≤64KB 缓冲流式读写，响应可选写入 OutputStream 而不是整包驻留；
 * - 强制 64 MiB 响应上限与按 requestId 取消。
 */
open class WebDavTransport(
  private val maxResponseBytes: Long = MAX_RESPONSE_BYTES,
) {
  companion object {
    const val MAX_RESPONSE_BYTES: Long = 64L * 1024 * 1024
    const val STREAM_BUFFER_BYTES: Int = 64 * 1024
    private val ALLOWED_METHODS = setOf("GET", "PUT", "HEAD", "PROPFIND")

    internal fun timeoutMillis(ms: Long): Int = ms.coerceIn(3_000L, 120_000L).toInt()
  }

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

  fun cancel(requestId: String) {
    inFlightCalls.remove(requestId)?.cancel()
  }

  fun cancelAll() {
    for ((_, call) in inFlightCalls) call.cancel()
    inFlightCalls.clear()
  }

  /**
   * 同步执行请求（调用方必须在 IO 线程执行）。
   * bodyBytes 与 bodyStream 二选一；responseSink 非空时响应流式写入且不在内存中保留 body。
   */
  open fun execute(
    url: String,
    method: String,
    headers: Map<String, String> = emptyMap(),
    bodyBytes: ByteArray? = null,
    bodyStream: InputStream? = null,
    contentType: String? = null,
    timeoutMs: Int = 15_000,
    allowInsecureHttp: Boolean = false,
    requestId: String? = null,
    responseSink: OutputStream? = null,
  ): WebDavHttpResponse {
    val upperMethod = method.trim().uppercase()
    if (upperMethod !in ALLOWED_METHODS) {
      throw WebDavTransportException("METHOD_NOT_ALLOWED", "不允许的 WebDAV HTTP 方法")
    }
    val parsedUrl = url.trim().toHttpUrlOrNull()
      ?: throw WebDavTransportException("INVALID_URL", "无效的 WebDAV 地址")
    if (parsedUrl.scheme == "http" && !allowInsecureHttp) {
      throw WebDavTransportException(
        "INSECURE_HTTP_BLOCKED",
        "原生网络层已阻止未授权的明文 HTTP 请求，请使用 HTTPS 或显式开启允许 HTTP 开关",
      )
    }
    if (parsedUrl.scheme != "https" && parsedUrl.scheme != "http") {
      throw WebDavTransportException("UNSUPPORTED_SCHEME", "仅支持 HTTPS/HTTP WebDAV 协议")
    }
    if (parsedUrl.username.isNotEmpty() || parsedUrl.password.isNotEmpty()) {
      throw WebDavTransportException("URL_CREDENTIALS_FORBIDDEN", "WebDAV URL 不得内嵌凭据")
    }
    if (parsedUrl.query != null || parsedUrl.fragment != null) {
      throw WebDavTransportException("URL_QUERY_FORBIDDEN", "WebDAV URL 不得包含查询或片段")
    }

    val safeTimeout = timeoutMillis(timeoutMs.toLong()).toLong()
    val template = if (parsedUrl.scheme == "http") allowCleartextClient else httpsOnlyClient
    val client = template.newBuilder()
      .connectTimeout(safeTimeout, TimeUnit.MILLISECONDS)
      .readTimeout(safeTimeout, TimeUnit.MILLISECONDS)
      .writeTimeout(safeTimeout, TimeUnit.MILLISECONDS)
      .callTimeout(safeTimeout * 2, TimeUnit.MILLISECONDS)
      .build()

    val mediaType = (contentType ?: "application/octet-stream").toMediaTypeOrNull()
    val requestBody: RequestBody? = when {
      bodyStream != null -> streamRequestBody(bodyStream, mediaType)
      bodyBytes != null -> bodyBytes.toRequestBody(mediaType)
      upperMethod == "PUT" || upperMethod == "PROPFIND" -> ByteArray(0).toRequestBody(mediaType)
      else -> null
    }

    val reqBuilder = Request.Builder().url(parsedUrl)
    try {
      for ((key, value) in headers) {
        if (key.equals("Host", ignoreCase = true) || key.equals("Proxy-Authorization", ignoreCase = true)) {
          throw WebDavTransportException("INVALID_HEADER", "禁止覆盖 WebDAV 主机或代理凭据")
        }
        reqBuilder.header(key, value)
      }
    } catch (_: IllegalArgumentException) {
      // OkHttp 的原始异常可能包含整个请求头值。
      throw WebDavTransportException("INVALID_HEADER", "WebDAV 请求头格式无效")
    }
    reqBuilder.method(upperMethod, requestBody)
    val call = client.newCall(reqBuilder.build())
    if (!requestId.isNullOrBlank()) inFlightCalls[requestId] = call
    try {
      call.execute().use { response ->
        val headersOut = LinkedHashMap<String, String>()
        for (name in response.headers.names()) {
          headersOut[name.lowercase()] = response.headers.values(name).joinToString(", ")
        }
        val body = response.body
        val declaredLength = body?.contentLength() ?: -1L
        val destination = responseSink ?: WebDavResponseBuffer(MAX_RESPONSE_BYTES.toInt())
        val memory = destination as? WebDavResponseBuffer
        val limit = minOf(maxResponseBytes, memory?.limit?.toLong() ?: MAX_RESPONSE_BYTES)
        if (declaredLength > limit) throw responseTooLarge(limit)
        memory?.reserve(declaredLength)
        var written = 0L
        try {
          if (body != null && declaredLength != 0L) {
            val input = body.byteStream()
            val chunkSize = if (declaredLength in 1L..STREAM_BUFFER_BYTES.toLong()) declaredLength.toInt() else STREAM_BUFFER_BYTES
            val buffer = ByteArray(chunkSize)
            try {
              while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                written += read
                if (written > limit) throw responseTooLarge(limit)
                destination.write(buffer, 0, read)
              }
            } finally {
              if (responseSink is WebDavResponseBuffer) buffer.fill(0)
            }
          }
          destination.flush()
          return WebDavHttpResponse(
            status = response.code,
            url = response.request.url.toString(),
            headers = headersOut,
            body = if (responseSink == null) memory?.takeBytes() else null,
            bytesWrittenToSink = written,
          )
        } finally {
          if (responseSink == null) memory?.close()
        }
      }
    } catch (e: WebDavTransportException) {
      throw e
    } catch (_: SecurityException) {
      throw WebDavTransportException("SECURITY_BLOCKED", "网络安全策略拒绝请求")
    } catch (_: SSLException) {
      throw WebDavTransportException("TLS_ERROR", "WebDAV TLS 握手或证书校验失败，请检查服务器证书")
    } catch (_: InterruptedIOException) {
      throw WebDavTransportException("TIMEOUT", "WebDAV 网络请求超时或已中断")
    } catch (_: IOException) {
      throw WebDavTransportException("NETWORK_ERROR", "WebDAV 网络请求失败，请检查网络和地址")
    } finally {
      if (!requestId.isNullOrBlank()) inFlightCalls.remove(requestId)
    }
  }

  private fun responseTooLarge(limit: Long): WebDavTransportException {
    val size = if (limit % (1024 * 1024) == 0L) "${limit / (1024 * 1024)} MiB" else "$limit B"
    return WebDavTransportException("RESPONSE_TOO_LARGE", "WebDAV 响应体积超过 $size 安全上限")
  }

  private fun streamRequestBody(stream: InputStream, mediaType: okhttp3.MediaType?): RequestBody {
    return object : RequestBody() {
      override fun contentType() = mediaType
      override fun writeTo(sink: BufferedSink) {
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        stream.use { input ->
          while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            sink.write(buffer, 0, read)
          }
        }
      }
    }
  }
}
