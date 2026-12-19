package com.zerovault.app.network

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import uniffi.vault_ffi.FfiException
import uniffi.vault_ffi.FfiWebDavItem
import uniffi.vault_ffi.checkWebdavUrl
import uniffi.vault_ffi.parseWebdavDirectory
import java.nio.charset.CharacterCodingException
import java.util.TreeMap

/** 同步调用，仅在 IO 线程使用。密码只参与本次请求，不写回档案。 */
class DavAccess(val transport: WebDavTransport = WebDavTransport()) {
  companion object {
    // 与 vault-core 的 KDBX_LIMITS_MAX_KEYFILE_BYTES 一致；空文件也是有效密钥组件。
    const val MAX_KEY_FILE_BYTES = 16 * 1024 * 1024
    private val PROPFIND = (
      "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
        "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getcontentlength/>" +
        "<d:getetag/><d:getlastmodified/><d:displayname/></d:prop></d:propfind>"
      ).toByteArray()
    private val HEADER_NAME = Regex("[!#$%&'*+.^_`|~A-Za-z0-9-]+")
    // 自定义头不得改写凭据、目标、HTTP 分帧或 Rust 同步状态机的条件请求。
    private val RESERVED_HEADERS = setOf(
      "authorization", "proxy-authorization", "cookie", "cookie2", "host", "forwarded", "x-forwarded-host",
      "connection", "proxy-connection", "keep-alive", "transfer-encoding", "content-length", "content-type",
      "accept-encoding", "te", "trailer", "upgrade", "expect", "depth", "destination", "range", "if",
      "if-match", "if-none-match", "if-range", "if-modified-since", "if-unmodified-since", "x-http-method-override",
    )
  }

  fun validate(endpoint: JSONObject): String = checkedUrl(endpoint).toString()

  private fun checkedUrl(endpoint: JSONObject): HttpUrl {
    val raw = endpoint.opt("url") as? String ?: throw WebDavTransportException("INVALID_URL", "请填写 WebDAV 地址")
    val allowHttp = endpoint.opt("allowInsecureHttp") == true
    val normalized = try {
      checkWebdavUrl(raw, allowHttp)
    } catch (_: FfiException.StorageException) {
      if (!allowHttp && raw.trim().startsWith("http://", ignoreCase = true)) {
        throw WebDavTransportException("INSECURE_HTTP_BLOCKED", "请使用 HTTPS，或显式开启允许 HTTP")
      }
      throw WebDavTransportException("INVALID_URL", "请填写完整的 WebDAV 地址，不得内嵌凭据、查询参数或片段")
    }
    // 同源判断必须使用实际发送请求的解析器，包括有效端口和 IPv6 地址规范化。
    if (normalized.any { it == '\\' || it.isISOControl() }) {
      throw WebDavTransportException("INVALID_URL", "WebDAV 路径含非法字符")
    }
    return normalized.toHttpUrlOrNull() ?: throw WebDavTransportException("INVALID_URL", "WebDAV 主机或端口无效")
  }

  /** 只有通过同源检查的远程密钥地址才能继承库的认证和反向代理请求头。 */
  fun keyEndpoint(source: JSONObject, vault: JSONObject?): JSONObject {
    val shared = source.opt("useSameAuthAsVault")
    if (shared == null || shared == false) return source
    if (shared != true || vault == null) {
      throw WebDavTransportException("INVALID_AUTH_SOURCE", "请为远程密钥文件配置独立认证")
    }
    val owner = checkedUrl(vault)
    val endpoint = JSONObject()
      .put("url", source.opt("url"))
      .put("allowInsecureHttp", source.opt("allowInsecureHttp") ?: vault.opt("allowInsecureHttp"))
    val key = checkedUrl(endpoint)
    if (key.scheme != owner.scheme || key.host != owner.host || key.port != owner.port) {
      throw WebDavTransportException("CROSS_ORIGIN", "密钥文件与密码库不同源，请使用独立认证")
    }
    return endpoint.put("url", key.toString())
      .put("username", vault.opt("username"))
      .put("customHeaders", vault.opt("customHeaders"))
      .put("timeoutMs", vault.opt("timeoutMs"))
  }

  fun headers(endpoint: JSONObject, password: String?): Map<String, String> {
    if (endpoint.optBoolean("useSameAuthAsVault", false)) {
      throw WebDavTransportException("INVALID_AUTH_SOURCE", "共用认证前必须核对密码库和密钥文件的来源")
    }
    val username = endpoint.opt("username") as? String ?: ""
    if (username.any { it == ':' || it.isISOControl() }) {
      throw WebDavTransportException("INVALID_USERNAME", "WebDAV 用户名不得包含冒号或控制字符")
    }
    val result = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
    if (endpoint.has("customHeaders")) {
      val custom = endpoint.optJSONObject("customHeaders") ?: invalidHeader()
      for (name in custom.keys()) {
        val value = custom.opt(name) as? String ?: invalidHeader()
        if (!HEADER_NAME.matches(name) || name.lowercase() in RESERVED_HEADERS ||
          value.any { it != '\t' && it !in ' '..'~' } || result.put(name, value) != null
        ) invalidHeader()
      }
    }
    if (username.isNotEmpty() || !password.isNullOrEmpty()) {
      result["Authorization"] = Credentials.basic(username, password.orEmpty(), Charsets.UTF_8)
    }
    return result
  }

  private fun invalidHeader(): Nothing =
    throw WebDavTransportException("INVALID_HEADER", "WebDAV 自定义请求头无效、重复或使用了保留字段")

  fun getKey(endpoint: JSONObject, password: String?): ByteArray =
    WebDavResponseBuffer(MAX_KEY_FILE_BYTES).use { sink ->
      val response = request(endpoint, password, "GET", sink)
      if (response.status != 200 || response.headers.containsKey("content-range")) {
        throw WebDavTransportException("INVALID_RESPONSE", "未收到完整的 WebDAV 密钥文件（HTTP ${response.status}）")
      }
      val bytes = response.body ?: sink.takeBytes()
      if (bytes.size > MAX_KEY_FILE_BYTES) {
        bytes.fill(0)
        throw WebDavTransportException("RESPONSE_TOO_LARGE", "密钥文件超过 16 MiB 安全上限")
      }
      bytes
    }

  fun browse(endpoint: JSONObject, password: String?): List<FfiWebDavItem> {
    val response = request(endpoint, password, "PROPFIND")
    val xml = try {
      response.body?.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
      null
    } ?: throw WebDavTransportException("INVALID_RESPONSE", "WebDAV 目录响应不是有效的 UTF-8 文本")
    val items = try {
      parseWebdavDirectory(xml, response.url, endpoint.opt("allowInsecureHttp") == true)
    } catch (_: FfiException.StorageException) {
      throw WebDavTransportException("INVALID_RESPONSE", "无法解析 WebDAV 目录，请检查目录地址与服务器响应")
    }
    // Rust 已过滤跨源条目；不向浏览器暴露带查询参数、片段或歧义分隔符的原始 href。
    return items.filterNot { item -> item.href.any { it == '?' || it == '#' || it == '\\' || it.isISOControl() } }
  }

  fun test(endpoint: JSONObject, password: String?): String {
    val status = request(endpoint, password, "HEAD").status
    return if (status == 405 || status == 501) "服务器可连接，但不支持 HEAD 探测（HTTP $status）"
    else "连接成功（HTTP $status）"
  }

  private fun request(
    endpoint: JSONObject,
    password: String?,
    method: String,
    sink: WebDavResponseBuffer? = null,
  ): WebDavHttpResponse {
    val url = checkedUrl(endpoint)
    val listing = method == "PROPFIND"
    val target = if (listing && !url.encodedPath.endsWith('/')) url.newBuilder().addPathSegment("").build() else url
    val headers = headers(endpoint, password)
    val timeout = endpoint.optLong("timeoutMs", if (listing) 25_000L else 12_000L)
    val response = transport.execute(
      url = target.toString(),
      method = method,
      headers = if (listing) headers + ("Depth" to "1") else headers,
      bodyBytes = if (listing) PROPFIND else null,
      contentType = if (listing) "application/xml; charset=utf-8" else null,
      timeoutMs = WebDavTransport.timeoutMillis(timeout),
      allowInsecureHttp = endpoint.opt("allowInsecureHttp") == true,
      responseSink = sink,
    )
    val status = response.status
    if (status in 300..399 || response.url.toHttpUrlOrNull() != target) {
      throw WebDavTransportException("REDIRECT_BLOCKED", "已拒绝 WebDAV 重定向，请使用最终直连地址")
    }
    if (status in 200..299 || method == "HEAD" && (status == 405 || status == 501)) return response
    throw when (status) {
      401, 403 -> WebDavTransportException("AUTH_FAILED", "认证失败或权限不足，请检查账号与应用专用密码（HTTP $status）")
      404 -> WebDavTransportException("NOT_FOUND", "未找到 WebDAV 目标，请检查路径（HTTP 404）")
      else -> WebDavTransportException("HTTP_ERROR", "WebDAV 请求失败（HTTP $status）")
    }
  }
}
