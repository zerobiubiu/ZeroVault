package com.zerovault.app.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import kotlin.concurrent.thread

class WebDavTransportTest {
  /** 仅用于单测的极简 HTTP/1.1 服务：支持 Content-Length 与 chunked 请求体并始终 Connection: close。 */
  private class MiniHttpServer : AutoCloseable {
    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int = serverSocket.localPort
    private val acceptThread = thread(isDaemon = true, name = "mini-http-test") {
      while (!serverSocket.isClosed) {
        try {
          serverSocket.accept().use { socket -> handle(socket) }
        } catch (_: SocketException) {
          break
        } catch (_: Throwable) {
          // 测试服务忽略单连接异常
        }
      }
    }

    private fun handle(socket: Socket) {
      val input = BufferedInputStream(socket.getInputStream())
      val requestLine = readLine(input) ?: return
      val parts = requestLine.split(' ')
      if (parts.size < 2) return
      val path = parts[1].substringBefore('?')
      val headers = LinkedHashMap<String, String>()
      while (true) {
        val line = readLine(input) ?: break
        if (line.isEmpty()) break
        val idx = line.indexOf(':')
        if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
      }
      val body = readBody(input, headers)
      val output = socket.getOutputStream()
      when (path) {
        "/redirect" -> writeResponse(output, 302, "Found", mapOf("Location" to "/ok"), ByteArray(0))
        "/ok" -> writeResponse(output, 200, "OK", emptyMap(), "OK-BODY".toByteArray())
        "/echo" -> writeResponse(output, 200, "OK", emptyMap(), body.reversedArray())
        else -> writeResponse(output, 404, "Not Found", emptyMap(), ByteArray(0))
      }
      output.flush()
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
      val encoding = headers["transfer-encoding"]?.lowercase() ?: ""
      if (encoding.contains("chunked")) {
        val out = ByteArrayOutputStream()
        while (true) {
          val sizeLine = readLine(input) ?: break
          val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
          if (size == 0) {
            readLine(input)
            break
          }
          val chunk = input.readNBytes(size)
          out.write(chunk)
          readLine(input)
        }
        return out.toByteArray()
      }
      val length = headers["content-length"]?.toIntOrNull() ?: 0
      return if (length > 0) input.readNBytes(length) else ByteArray(0)
    }

    private fun readLine(input: InputStream): String? {
      val out = ByteArrayOutputStream()
      var prev = -1
      while (true) {
        val b = input.read()
        if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
        if (prev == '\r'.code && b == '\n'.code) {
          val bytes = out.toByteArray()
          return String(bytes, 0, (bytes.size - 1).coerceAtLeast(0), Charsets.UTF_8)
        }
        out.write(b)
        prev = b
      }
    }

    private fun writeResponse(
      output: OutputStream,
      status: Int,
      reason: String,
      headers: Map<String, String>,
      body: ByteArray,
    ) {
      val head = StringBuilder()
        .append("HTTP/1.1 $status $reason\r\n")
        .append("Content-Length: ${body.size}\r\n")
        .append("Connection: close\r\n")
      for ((k, v) in headers) head.append("$k: $v\r\n")
      head.append("\r\n")
      output.write(head.toString().toByteArray(Charsets.UTF_8))
      if (body.isNotEmpty()) output.write(body)
    }

    override fun close() {
      try {
        serverSocket.close()
      } catch (_: Throwable) {
        // 忽略
      }
      acceptThread.join(2000)
    }
  }

  @Test
  fun enforcesMethodWhitelistHttpsAndNoRedirectAndStreamsBody() {
    val server = MiniHttpServer()
    val base = "http://127.0.0.1:${server.port}"
    val transport = WebDavTransport()
    try {
      try {
        transport.execute("$base/ok", "GET")
        fail("未授权 http 必须被拦截")
      } catch (e: WebDavTransportException) {
        assertEquals("INSECURE_HTTP_BLOCKED", e.code)
      }
      try {
        transport.execute("$base/ok", "DELETE", allowInsecureHttp = true)
        fail("非白名单方法必须被拒绝")
      } catch (e: WebDavTransportException) {
        assertEquals("METHOD_NOT_ALLOWED", e.code)
      }

      val redirect = transport.execute("$base/redirect", "GET", allowInsecureHttp = true)
      assertEquals(302, redirect.status)
      assertTrue(redirect.headers["location"]?.contains("/ok") == true)

      val input = ByteArray(140_000) { (it * 11).toByte() }
      val sink = ByteArrayOutputStream()
      val response = transport.execute(
        url = "$base/echo",
        method = "PUT",
        headers = mapOf("X-Test" to "1"),
        bodyStream = ByteArrayInputStream(input),
        contentType = "application/octet-stream",
        allowInsecureHttp = true,
        responseSink = sink,
      )
      assertEquals(200, response.status)
      assertNull(response.body)
      assertEquals(input.size.toLong(), response.bytesWrittenToSink)
      assertArrayEquals(input.reversedArray(), sink.toByteArray())
    } finally {
      transport.cancelAll()
      server.close()
    }
  }

  @Test
  fun rejectsEmbeddedCredentialsQueryAndFragmentInUrl() {
    val transport = WebDavTransport()
    for ((url, expectedCode) in listOf(
      "https://user:pass@dav.example.com/a.kdbx" to "URL_CREDENTIALS_FORBIDDEN",
      "https://dav.example.com/a.kdbx?x=1" to "URL_QUERY_FORBIDDEN",
      "https://dav.example.com/a.kdbx#frag" to "URL_QUERY_FORBIDDEN",
    )) {
      try {
        transport.execute(url, "GET")
        fail("非法 URL 必须拒绝：$url")
      } catch (e: WebDavTransportException) {
        assertEquals(expectedCode, e.code)
      }
    }
  }
}
