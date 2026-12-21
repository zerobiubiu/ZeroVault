package com.zerovault.app.ui.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zerovault.app.core.VaultLockedException
import com.zerovault.app.security.WebDavSecrets
import com.zerovault.app.storage.StoreCorruptionException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import uniffi.vault_ffi.*

internal data class Source(val tab: String, val uri: String? = null, val editId: String? = null)
internal data class StartState(val loaded: Boolean = false, val selected: String? = null, val source: Source? = null,
  val error: String? = null, val automatic: Boolean = true)

internal fun Exception.explain(): String = when (this) {
  is CancellationException -> throw this
  is FfiException.InvalidCredentials -> "主密码或密钥文件不正确，请重试。"
  is FfiException.InvalidKeyfile -> "密钥文件无效，请重新选择。"
  is FfiException.InvalidFile, is FfiException.IntegrityFailure -> "无法验证数据库，请检查文件和解锁凭据。"
  is FfiException.Locked, is VaultLockedException -> "密码库已锁定，请重新解锁。"
  is StoreCorruptionException -> "配置已损坏，未覆盖原件。${quarantinePath?.let { "备份：$it" } ?: "请检查剩余空间。"}"
  is SecurityException -> "没有访问权限，请重新选择文件。"
  is com.zerovault.app.network.WebDavTransportException -> message ?: "WebDAV 请求失败，请检查网络、地址与账号。"
  is javax.net.ssl.SSLException -> "无法验证服务器证书，请检查地址和系统信任设置。"
  is java.net.UnknownHostException -> "无法解析服务器地址，请检查网络和域名。"
  is java.net.ConnectException, is java.net.NoRouteToHostException -> "无法连接服务器，请检查网络、端口与地址。"
  is java.net.SocketTimeoutException -> "连接服务器超时，请检查网络后重试。"
  is java.io.InterruptedIOException -> "网络请求超时或已中断，请重试。"
  is com.zerovault.app.storage.SafBackupException -> message ?: "外部文件写入前备份失败，请检查存储空间与权限。"
  is java.io.IOException -> "文件读写失败，请检查存储空间与文件权限。"
  is FfiException.StorageException -> detail
  is FfiException.InvalidEdit -> detail
  is FfiException.ResourceLimit -> detail
  is FfiException -> "操作未完成，请检查文件及参数。"
  is IllegalArgumentException, is IllegalStateException,
  is com.zerovault.app.security.KeystoreOperationException -> message ?: "操作失败"
  else -> "操作失败，请检查文件、存储空间或网络后重试。"
}

class ProfilesViewModel(app: Application) : AndroidViewModel(app) {
  internal val gateway = VaultGateway(app)
  private val state = MutableStateFlow(StartState())
  internal val start = state.asStateFlow()
  private var pending: String? = null
  init {
    load()
    viewModelScope.launch {
      gateway.current.filterNotNull().collect { vault ->
        state.update { it.copy(selected = vault.id, source = null, automatic = true, error = null) }
      }
    }
  }
  internal fun load() {
    state.value = StartState()
    viewModelScope.launch {
      try {
        withContext(Dispatchers.IO) { gateway.profiles.load() }
        val profiles = gateway.profiles.all.value
        val initial = profiles.find { it.optBoolean("isDefault") } ?: profiles.firstOrNull()
        state.value = StartState(true, initial?.getString("id"))
        pending?.let { locate(it) }
      } catch (e: Exception) { state.update { it.copy(error = e.explain()) } }
    }
  }
  internal fun external(uri: Uri, flags: Int) {
    if (flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return
    val access = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    if (flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0) {
      try { gateway.app.contentResolver.takePersistableUriPermission(uri, access) } catch (_: SecurityException) { /* 仅本次可读 */ }
    }
    pending = uri.toString()
    if (state.value.loaded) locate(uri.toString())
  }
  private fun locate(uri: String) {
    pending = null
    val match = gateway.profiles.all.value.firstOrNull { it.optString("localSafUri") == uri }
    if (match == null) source(Source("local", uri)) else select(match.getString("id"))
  }
  internal fun source(value: Source?) { state.update { it.copy(source = value, automatic = false, error = null) } }
  internal fun select(id: String) {
    state.update { it.copy(selected = id, source = null, automatic = true, error = null) }
    if (gateway.current.value?.id != id) gateway.lock()
  }
  internal fun lock() { state.update { it.copy(automatic = false, source = null) }; gateway.lock() }
  internal fun attempted() { state.update { it.copy(automatic = false) } }
  internal fun default(id: String) {
    viewModelScope.launch {
      try { withContext(Dispatchers.IO) { gateway.profiles.setDefault(id) } }
      catch (e: Exception) { state.update { it.copy(error = e.explain()) } }
    }
  }
  override fun onCleared() = gateway.close()
}

internal data class TaskStatus(val busy: Boolean = false, val error: String? = null)
internal open class OperationModel : ViewModel() {
  private val progress = MutableStateFlow(TaskStatus())
  val status = progress.asStateFlow()
  fun fail(message: String) { progress.value = TaskStatus(error = message) }
  fun <T> runIo(done: (T) -> Unit, action: suspend () -> T) {
    if (progress.value.busy) return
    progress.value = TaskStatus(busy = true)
    viewModelScope.launch {
      try {
        val result = withContext(Dispatchers.IO) { action() }
        progress.value = TaskStatus()
        done(result)
      } catch (e: Exception) { fail(e.explain()) }
    }
  }
}

internal class UnlockViewModel(private val gateway: VaultGateway) : OperationModel() {
  fun unlock(profile: JSONObject, password: String?, dav: WebDavSecrets, activity: FragmentActivity? = null) {
    val ticket = gateway.sessions.epoch()
    val draft = JSONObject(profile.toString())
    runIo({}) {
      val secret = activity?.let { gateway.profiles.biometric(it, draft) }
      try {
        val secrets = WebDavSecrets(dav.vaultPassword ?: secret?.webdavPassword, dav.remoteKeyPassword ?: secret?.remoteKeyWebdavPassword)
        gateway.open(draft, if (secret == null) password else secret.password, ticket, secret = secret, supplied = secrets)
      } finally {
        secret?.keyFileBytes?.fill(0)
        secret?.cachedTransformedKey?.fill(0)
      }
    }
  }
}
