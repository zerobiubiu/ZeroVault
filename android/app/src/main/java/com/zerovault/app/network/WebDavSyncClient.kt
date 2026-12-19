package com.zerovault.app.network

import uniffi.vault_ffi.FfiConflictResolution
import uniffi.vault_ffi.FfiPullOutcome
import uniffi.vault_ffi.FfiPushOutcome
import uniffi.vault_ffi.FfiResolveOutcome
import uniffi.vault_ffi.FfiSyncBodySource
import uniffi.vault_ffi.FfiSyncHttpRequest
import uniffi.vault_ffi.FfiSyncHttpResponse
import uniffi.vault_ffi.FfiSyncMeta
import uniffi.vault_ffi.FfiSyncRequestKind
import uniffi.vault_ffi.FfiSyncSession
import uniffi.vault_ffi.beginSyncPull
import uniffi.vault_ffi.beginSyncPush
import uniffi.vault_ffi.beginSyncResolve
import java.util.concurrent.atomic.AtomicLong

/**
 * WebDAV 同步会话驱动器：
 * - Rust vault-core 持有同步状态机、ETag/条件写/冲突判定；
 * - Kotlin 仅通过现有 OkHttp WebDavTransport 执行单个 HTTP 请求并把响应回传给 Rust；
 * - 不把整库内容复制进 JS/RN 桥，也不在 Rust 外重新实现同步语义。
 */
class WebDavSyncClient(
  private val transport: WebDavTransport = WebDavTransport(),
  private val timeoutMs: Int = 15_000,
) {
  private val requestSequence = AtomicLong(0L)

  /** 取消当前实例通过 transport 发起的全部在途同步请求。 */
  fun cancelAll() {
    transport.cancelAll()
  }

  fun cancel(requestId: String) {
    transport.cancel(requestId)
  }

  fun pull(
    url: String,
    syncMeta: FfiSyncMeta,
    localBytes: ByteArray? = null,
    localHashOverride: String? = null,
    allowInsecureHttp: Boolean = false,
    authHeaders: Map<String, String> = emptyMap(),
  ): FfiPullOutcome {
    val session = beginSyncPull(url, syncMeta, localBytes, localHashOverride, allowInsecureHttp)
    try {
      drive(session, localBytes, null, authHeaders)
      return session.pullOutcome() ?: error("WebDAV pull 状态机未返回结果")
    } finally {
      session.close()
    }
  }

  fun push(
    url: String,
    localBytes: ByteArray,
    syncMeta: FfiSyncMeta,
    allowInsecureHttp: Boolean = false,
    forceOverwrite: Boolean = false,
    authHeaders: Map<String, String> = emptyMap(),
  ): FfiPushOutcome {
    val session = beginSyncPush(url, localBytes, syncMeta, allowInsecureHttp, forceOverwrite)
    try {
      drive(session, localBytes, null, authHeaders)
      return session.pushOutcome() ?: error("WebDAV push 状态机未返回结果")
    } finally {
      session.close()
    }
  }

  fun resolve(
    resolution: FfiConflictResolution,
    url: String,
    localBytes: ByteArray,
    remoteBytes: ByteArray,
    remoteHash: String,
    remoteEtag: String?,
    syncMeta: FfiSyncMeta,
    allowInsecureHttp: Boolean = false,
    mergedBytes: ByteArray? = null,
    authHeaders: Map<String, String> = emptyMap(),
  ): FfiResolveOutcome {
    val session = beginSyncResolve(
      resolution,
      url,
      localBytes,
      remoteBytes,
      remoteHash,
      remoteEtag,
      syncMeta,
      allowInsecureHttp,
      mergedBytes,
    )
    try {
      drive(session, localBytes, mergedBytes, authHeaders)
      return session.resolveOutcome() ?: error("WebDAV conflict resolve 状态机未返回结果")
    } finally {
      session.close()
    }
  }

  private fun drive(
    session: FfiSyncSession,
    localBytes: ByteArray?,
    mergedBytes: ByteArray?,
    authHeaders: Map<String, String>,
  ) {
    while (true) {
      val request = session.nextRequest() ?: return
      val response = executeRequest(request, localBytes, mergedBytes, authHeaders)
      session.submitResponse(response)
    }
  }

  private fun executeRequest(
    request: FfiSyncHttpRequest,
    localBytes: ByteArray?,
    mergedBytes: ByteArray?,
    authHeaders: Map<String, String>,
  ): FfiSyncHttpResponse {
    val method = when (request.kind) {
      FfiSyncRequestKind.PROBE_ETAG, FfiSyncRequestKind.HEAD_ETAG -> "HEAD"
      FfiSyncRequestKind.GET_FILE -> "GET"
      FfiSyncRequestKind.PUT_FILE -> "PUT"
    }
    val headers = LinkedHashMap<String, String>(authHeaders)
    if (request.kind == FfiSyncRequestKind.GET_FILE) {
      request.ifNoneMatch?.let { headers["If-None-Match"] = it }
    } else if (request.kind == FfiSyncRequestKind.PUT_FILE) {
      if (request.createOnly) {
        headers["If-None-Match"] = "*"
      }
      request.ifMatch?.let { headers["If-Match"] = it }
    }
    val putBody: ByteArray? = if (request.kind == FfiSyncRequestKind.PUT_FILE) {
      when (request.bodySource) {
        FfiSyncBodySource.LOCAL -> localBytes
        FfiSyncBodySource.MERGED -> mergedBytes
        FfiSyncBodySource.NONE -> null
      }
    } else {
      null
    }
    val response = transport.execute(
      url = request.url,
      method = method,
      headers = headers,
      bodyBytes = putBody,
      bodyStream = null,
      contentType = if (request.kind == FfiSyncRequestKind.PUT_FILE) "application/octet-stream" else null,
      timeoutMs = timeoutMs,
      allowInsecureHttp = request.allowInsecureHttp,
      requestId = "webdav-sync-${requestSequence.incrementAndGet()}",
    )
    return FfiSyncHttpResponse(
      status = response.status.toUShort(),
      etag = response.headers["etag"],
      body = if (request.kind == FfiSyncRequestKind.GET_FILE) response.body ?: ByteArray(0) else null,
    )
  }
}
