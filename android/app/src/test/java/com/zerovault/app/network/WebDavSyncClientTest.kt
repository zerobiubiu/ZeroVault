package com.zerovault.app.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import uniffi.vault_ffi.FfiConflictResolution
import uniffi.vault_ffi.FfiPullOutcomeKind
import uniffi.vault_ffi.FfiSyncMeta
import uniffi.vault_ffi.FfiSyncState

class WebDavSyncClientTest {
  private data class RecordedRequest(
    val url: String,
    val method: String,
    val headers: Map<String, String>,
    val bodyBytes: ByteArray?,
    val requestId: String?,
  )

  private class FakeTransport(
    private val responder: (RecordedRequest) -> WebDavHttpResponse,
  ) : WebDavTransport() {
    val requests = mutableListOf<RecordedRequest>()

    override fun execute(
      url: String,
      method: String,
      headers: Map<String, String>,
      bodyBytes: ByteArray?,
      bodyStream: java.io.InputStream?,
      contentType: String?,
      timeoutMs: Int,
      allowInsecureHttp: Boolean,
      requestId: String?,
      responseSink: java.io.OutputStream?,
    ): WebDavHttpResponse {
      val request = RecordedRequest(url, method, headers.toMap(), bodyBytes?.copyOf(), requestId)
      requests.add(request)
      check(!requestId.isNullOrBlank()) { "同步 HTTP 请求必须带可取消 requestId" }
      return responder(request)
    }
  }

  private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun meta(baseHash: String? = null, baseEtag: String? = null, localHash: String? = null): FfiSyncMeta =
    FfiSyncMeta(
      baseHash = baseHash,
      baseEtag = baseEtag,
      localHash = localHash,
      lastSyncedAt = null,
      state = if (baseHash == null) FfiSyncState.UNKNOWN else FfiSyncState.CLEAN,
    )

  private fun response(status: Int, etag: String? = null, body: ByteArray? = null) =
    WebDavHttpResponse(
      status = status,
      url = "https://dav.example.com/vault.kdbx",
      headers = if (etag == null) emptyMap() else mapOf("etag" to etag),
      body = body,
    )

  @Test
  fun pullFastForwardThenUpToDateUsesGetAndHeadProbe() {
    val url = "https://dav.example.com/vault.kdbx"
    val transport = FakeTransport { request ->
      if (request.method == "GET") {
        response(200, "\"etag-1\"", byteArrayOf(1, 2, 3))
      } else {
        response(200, "\"etag-1\"")
      }
    }
    val client = WebDavSyncClient(transport)

    val pull = client.pull(
      url = url,
      syncMeta = meta(),
      authHeaders = mapOf("Authorization" to "Basic dGVzdDp0ZXN0"),
    )
    assertEquals(FfiPullOutcomeKind.FAST_FORWARD, pull.kind)
    assertEquals(FfiSyncState.CLEAN, pull.syncMeta.state)
    assertEquals("\"etag-1\"", pull.syncMeta.baseEtag)
    assertEquals(sha256Hex(byteArrayOf(1, 2, 3)), pull.syncMeta.baseHash)
    assertArrayEquals(byteArrayOf(1, 2, 3), pull.remoteBytes)
    assertEquals("GET", transport.requests.single().method)
    assertEquals("Basic dGVzdDp0ZXN0", transport.requests.single().headers["Authorization"])
    assertTrue(transport.requests.single().requestId!!.startsWith("webdav-sync-"))

    val local = byteArrayOf(1, 2, 3)
    transport.requests.clear()
    val upToDate = client.pull(
      url = url,
      syncMeta = meta(
        baseHash = sha256Hex(local),
        baseEtag = "\"etag-1\"",
        localHash = sha256Hex(local),
      ),
      localBytes = local,
    )
    assertEquals(FfiPullOutcomeKind.UP_TO_DATE, upToDate.kind)
    assertTrue(transport.requests.single().method in setOf("HEAD", "GET"))
    assertEquals("HEAD", transport.requests.single().method)
  }

  @Test
  fun pushConflictExposesRemoteWithoutOverwritingAndMergeResolveUsesIfMatch() {
    val url = "https://dav.example.com/vault.kdbx"
    val local = byteArrayOf(9, 9, 9)
    val remote = byteArrayOf(7, 7, 7)
    val merged = byteArrayOf(4, 4, 4, 4)
    val baseMeta = meta(
      baseHash = sha256Hex(byteArrayOf(1)),
      baseEtag = "\"etag-1\"",
      localHash = sha256Hex(local),
    )

    val transport = FakeTransport { request ->
      when {
        request.method == "PUT" && request.headers["If-Match"] == "\"etag-1\"" -> response(412)
        request.method == "GET" -> response(200, "\"etag-remote\"", remote)
        request.method == "PUT" && request.headers["If-Match"] == "\"etag-remote\"" ->
          response(200, "\"etag-merged\"")
        else -> response(500)
      }
    }
    val client = WebDavSyncClient(transport)
    val pushed = client.push(url, local, baseMeta)
    assertTrue(pushed.conflict)
    assertArrayEquals(remote, pushed.remoteBytes)
    assertEquals("\"etag-remote\"", pushed.remoteEtag)
    assertEquals(FfiSyncState.CONFLICT, pushed.syncMeta.state)
    val conflictRequests = transport.requests.toList()
    assertEquals(listOf("PUT", "GET"), conflictRequests.map { it.method })
    assertEquals("\"etag-1\"", conflictRequests[0].headers["If-Match"])
    assertArrayEquals(local, conflictRequests[0].bodyBytes)

    transport.requests.clear()
    val resolved = client.resolve(
      resolution = FfiConflictResolution.MERGE_LOCAL_AND_REMOTE,
      url = url,
      localBytes = local,
      remoteBytes = remote,
      remoteHash = sha256Hex(remote),
      remoteEtag = "\"etag-remote\"",
      syncMeta = FfiSyncMeta(
        baseHash = baseMeta.baseHash,
        baseEtag = "\"etag-1\"",
        localHash = baseMeta.localHash,
        lastSyncedAt = null,
        state = FfiSyncState.CONFLICT,
      ),
      mergedBytes = merged,
    )
    assertArrayEquals(merged, resolved.activeBytes)
    assertEquals("\"etag-merged\"", resolved.syncMeta.baseEtag)
    assertEquals(FfiSyncState.CLEAN, resolved.syncMeta.state)
    val resolveRequests = transport.requests.toList()
    assertTrue(resolveRequests.isNotEmpty())
    assertEquals("PUT", resolveRequests.first().method)
    assertEquals("\"etag-remote\"", resolveRequests.first().headers["If-Match"])
    assertArrayEquals(merged, resolveRequests.first().bodyBytes)

    // 无冲突直接推送：If-Match 使用 base ETag，成功后更新基线
    transport.requests.clear()
    val plainTransport = FakeTransport { request ->
      assertEquals("PUT", request.method)
      assertEquals("\"etag-1\"", request.headers["If-Match"])
      response(200, "\"etag-2\"")
    }
    val direct = WebDavSyncClient(plainTransport).push(url, local, baseMeta)
    assertFalse(direct.conflict)
    assertEquals("\"etag-2\"", direct.syncMeta.baseEtag)
    assertEquals(FfiSyncState.CLEAN, direct.syncMeta.state)
  }
}
