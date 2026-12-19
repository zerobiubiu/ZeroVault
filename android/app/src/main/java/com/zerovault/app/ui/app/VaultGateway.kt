package com.zerovault.app.ui.app

import android.app.Application
import com.zerovault.app.autofill.AutofillSessionStore
import com.zerovault.app.core.*
import com.zerovault.app.network.DavAccess
import com.zerovault.app.network.WebDavSyncClient
import com.zerovault.app.security.*
import com.zerovault.app.storage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import uniffi.vault_ffi.*
import java.text.SimpleDateFormat
import java.util.*

/** 只在完成解密、校验和落盘后发布，锁库时撤销。不同库永不复用同一张会话票。 */
class VaultGateway(val app: Application) {
  val sessions = NativeCoreProvider.repository(app)
  val files = PrivateFileStore(sessions.rootDir())
  val profiles = ProfileRepository(files, KeystoreVaultManager(app), app)
  val saf = SafDocumentStore(files, ContentResolverSafBackend(app))
  val dav = DavAccess()
  val clipboard = ClipboardGuard(AndroidClipboardPort(app), MainHandlerClearScheduler())
  internal val writer = Mutex()
  private val opened = MutableStateFlow<OpenVault?>(null)
  val current = opened.asStateFlow()
  private val clear: () -> Unit = { opened.value = null; dav.transport.cancelAll() }
  init { sessions.addLockListener(clear) }

  fun close() { sessions.removeLockListener(clear); lock() }
  fun lock() {
    clear()
    AutofillSessionStore.clear()
    sessions.lock()
  }

  suspend fun open(
    profile: JSONObject, password: String?, ticket: Long, createVersion: FfiKdbxVersion? = null,
    secret: BiometricUnlockSecret? = null, supplied: WebDavSecrets? = null, cache: Boolean = false,
  ) = withContext(Dispatchers.IO) {
    writer.withLock {
      val id = profile.getString("id")
      val path = vaultPath(id)
      val uri = profile.optString("localSafUri").takeIf { it.isNotBlank() }
      val web = profile.optJSONObject("webdav")
      val key = secret?.keyFileBytes ?: profiles.keyFile(profile, supplied)
      try {
        val credentials = FfiCredentials(password, key)
        val precomputed = secret?.cachedKdfFingerprint?.let { fp -> secret.cachedTransformedKey?.let { FfiPrecomputedKey(fp, it) } }
        if (sessions.epoch() != ticket) throw VaultLockedException()
        val fresh = !files.exists(path)
        val session = if (createVersion != null) {
          require(fresh) { "密码库已存在，请重新选择" }
          createVaultSession(credentials, FfiCreateOptions(profile.getString("name"), null, createVersion, null, null, null, null, null, null))
        } else {
          if (fresh) {
            when {
              web != null -> {
                val pass = supplied?.vaultPassword ?: profiles.webSecrets(profile).vaultPassword
                val result = WebDavSyncClient(dav.transport, web.optInt("timeoutMs", 15000)).pull(
                  dav.validate(web), FfiSyncMeta(null, null, null, null, FfiSyncState.UNKNOWN),
                  allowInsecureHttp = web.optBoolean("allowInsecureHttp"), authHeaders = dav.headers(web, pass))
                check(result.kind == FfiPullOutcomeKind.FAST_FORWARD) { "远端未返回可用的密码库" }
                files.writeAtomic(path, checkNotNull(result.remoteBytes))
                profile.put("syncMeta", result.syncMeta.toJson())
              }
              uri != null -> profile.put("syncMeta", cleanMeta(saf.importCopy(uri, path)))
              else -> error("找不到离线副本，请重新选择来源")
            }
          }
          try {
            VaultSession.unlockPrivate(files.root.path, path, credentials, precomputed)
          } catch (e: Exception) {
            if (fresh) files.delete(path)
            throw e
          }
        }
        var handedOff = false
        try {
          currentCoroutineContext().ensureActive()
          if (sessions.epoch() != ticket) throw VaultLockedException()
          if (createVersion != null) {
            val receipt = session.saveToPrivate(files.root.path, path)
            if (uri != null) saf.publish(uri, path, EMPTY_HASH)
            profile.put("syncMeta", cleanMeta(receipt.sha256))
          }
          if (cache && supplied != null) profiles.cacheWebSecrets(profile, supplied)
          profile.put("lastOpenedAt", isoNow()).put("lastPasswordMode", passwordMode(password))
          profiles.upsert(profile)
          val vault = OpenVault(this@VaultGateway, id, ticket + 1)
          handedOff = true
          sessions.bindPrepared(session, ticket) { opened.value = vault }
        } finally {
          if (!handedOff) session.use { it.lock() }
        }
      } finally {
        key?.fill(0)
        secret?.cachedTransformedKey?.fill(0)
      }
    }
  }
}

class OpenVault internal constructor(val gateway: VaultGateway, val id: String, private val ticket: Long) {
  val profiles get() = gateway.profiles
  val profile get() = profiles.all.value.first { it.getString("id") == id }
  val path = vaultPath(id)
  val revision = MutableStateFlow(0L)
  val notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
  val readOnly get() = profiles.settings.value.optBoolean("readOnlyMode")
  val active get() = gateway.current.value === this

  suspend fun <T> read(block: (VaultSession) -> T): T = gateway.sessions.sessionIo(ticket, block)

  /** 单个写事务只加密一次；Rust 原子替换前失败即废弃变更中的会话，禁止残留半次修改。 */
  suspend fun <T> edit(block: (VaultSession) -> T): T = withContext(Dispatchers.IO) {
    gateway.writer.withLock {
      check(!readOnly) { "已开启只读模式" }
      check(active) { "密码库已锁定" }
      withContext(NonCancellable) {
        val (result, receipt) = try {
          read { s -> block(s) to s.saveToPrivate(gateway.files.root.path, path) }
        } catch (e: Exception) {
          if (active) gateway.lock()
          throw e
        }
        val p = profile
        val uri = p.optString("localSafUri").takeIf { it.isNotBlank() }
        val hash = receipt.sha256
        val meta = p.optJSONObject("syncMeta") ?: JSONObject()
        var clean = !p.has("webdav") && uri == null
        if (uri != null) {
          try {
            val expected = meta.optString("baseHash").takeIf(ByteEncoding::isSha256Hex)
              ?: throw SafBackupException("无法确认来源版本，请先另存本地副本")
            gateway.saf.publish(uri, path, expected)
            clean = true
          } catch (e: java.io.IOException) {
            notices.tryEmit("已保存到本机，外部写入中止。请检查来源或另存副本。")
          } catch (e: SecurityException) {
            notices.tryEmit("已保存到本机，请重新授予文件写入权限。")
          }
        }
        try {
          profiles.update(id) { next ->
            val updated = if (clean) cleanMeta(hash) else JSONObject(meta.toString()).put("localHash", hash)
              .put("state", if (meta.optString("state") == "conflict") "conflict" else "dirty")
            next.put("syncMeta", updated)
          }
        } finally { revision.value++ }
        result
      }
    }
  }

  suspend fun snapshotBytes(): ByteArray = withContext(Dispatchers.IO) {
    gateway.writer.withLock {
      check(active) { "密码库已锁定" }
      read { it.saveToPrivate(gateway.files.root.path, path) }
      checkNotNull(gateway.files.readBytes(path))
    }
  }

  suspend fun mergeRemote(password: String?, keyFile: ByteArray?, remote: ByteArray): FfiMergeReport =
    edit { session ->
      val builder = session.beginExternalMerge(FfiCredentials(password = password, keyFile = keyFile))
      try {
        var offset = 0
        while (offset < remote.size) {
          val end = minOf(offset + 65_536, remote.size)
          builder.pushChunk(remote.copyOfRange(offset, end))
          offset = end
        }
        builder.finish(session)
      } catch (t: Throwable) {
        runCatching { builder.abort() }
        throw t
      }
    }

  fun copy(value: String, label: String) {
    if (!active) return
    val ok = gateway.clipboard.copySensitive(value, label, profiles.settings.value.optLong("clipboardClearMs", 30000))
    val en = profiles.settings.value.optString("language") == "en"
    notices.tryEmit(if (ok) { if (en) "Copied" else "已复制" } else if (en) "Copy failed" else "复制失败")
  }
}

internal const val EMPTY_HASH = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
internal fun vaultPath(id: String) = "vaults/$id.kdbx"
internal fun passwordMode(password: String?) = when (password) { null -> "no-password"; "" -> "empty-password"; else -> "password" }
internal fun cleanMeta(hash: String) = FfiSyncMeta(hash, null, hash, isoNow(), FfiSyncState.CLEAN).toJson()
internal fun FfiSyncMeta.toJson(): JSONObject = JSONObject().put("baseHash", baseHash ?: JSONObject.NULL)
  .put("baseEtag", baseEtag ?: JSONObject.NULL).put("localHash", localHash ?: JSONObject.NULL)
  .put("lastSyncedAt", lastSyncedAt ?: JSONObject.NULL).put("state", state.name.lowercase())
internal fun isoNow(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
  timeZone = TimeZone.getTimeZone("UTC")
}.format(Date())
