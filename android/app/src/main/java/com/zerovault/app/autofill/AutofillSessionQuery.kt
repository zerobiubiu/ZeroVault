package com.zerovault.app.autofill

import com.zerovault.app.core.VaultLockedException
import com.zerovault.app.core.VaultSessionRepository
import uniffi.vault_ffi.FfiEntryQuery
import uniffi.vault_ffi.FfiException

/** 只含最小摘要的自动填充候选（不含密码/受保护字段）。 */
data class AutofillEntrySummary(
  val id: String,
  val title: String,
  val username: String,
  val url: String,
  val hasTotp: Boolean,
)

/** 仅在填充/复制瞬间按需读取的字段集合，不进入全库快照缓存。 */
data class AutofillFillEntry(
  val id: String,
  val title: String,
  val username: String,
  val password: String,
  val url: String,
  val totpCode: String? = null,
)

sealed class AutofillQueryResult {
  data class Candidates(val entries: List<AutofillEntrySummary>) : AutofillQueryResult()
  object Locked : AutofillQueryResult()
  data class Failed(val detail: String) : AutofillQueryResult()
}

/**
 * Autofill 与未来 CredentialProviderService（Passkey）共用的只读会话查询边界：
 * - queryCandidates 只返回最小无密摘要，供系统填充 UI 构建候选项；
 * - readFillEntry 在选中/构建 Dataset 时按需读取用户名、密码与 TOTP；
 * - 锁库后统一返回 Locked/空，不保留“单向全量明文快照”。
 */
interface AutofillSessionQuery {
  suspend fun queryCandidates(
    packageName: String?,
    webDomain: String?,
    webScheme: String?,
  ): AutofillQueryResult

  suspend fun readFillEntry(entryId: String): AutofillFillEntry?

  suspend fun readTotpCode(entryId: String): String?

  suspend fun searchCandidates(text: String?, limit: Int = 50): List<AutofillEntrySummary>

  fun isUnlocked(): Boolean
}

class NativeAutofillSessionQuery(private val repository: VaultSessionRepository) : AutofillSessionQuery {
  override suspend fun queryCandidates(
    packageName: String?,
    webDomain: String?,
    webScheme: String?,
  ): AutofillQueryResult {
    if (repository.isLocked()) return AutofillQueryResult.Locked
    return try {
      val matches = repository.queryEntries(
        FfiEntryQuery(
          text = null,
          targetPackage = packageName,
          targetWebDomain = webDomain,
          targetWebScheme = webScheme,
          includeRecycled = false,
        ),
      )
      AutofillQueryResult.Candidates(
        matches.take(MAX_CANDIDATES).map { match ->
          val summary = match.summary
          AutofillEntrySummary(
            id = summary.id,
            title = summary.title,
            username = summary.username,
            url = summary.url,
            hasTotp = summary.hasTotp,
          )
        },
      )
    } catch (_: VaultLockedException) {
      AutofillQueryResult.Locked
    } catch (_: FfiException.Locked) {
      AutofillQueryResult.Locked
    } catch (t: FfiException) {
      AutofillQueryResult.Failed(t.detailText())
    } catch (t: Exception) {
      AutofillQueryResult.Failed(t.message ?: "原生会话查询失败")
    }
  }

  override suspend fun readFillEntry(entryId: String): AutofillFillEntry? {
    if (repository.isLocked()) return null
    return try {
      val title = repository.readField(entryId, "Title")
      val username = repository.readField(entryId, "UserName")
      val password = repository.readField(entryId, "Password")
      val url = repository.readField(entryId, "URL")
      val totp = runCatching { repository.readTotp(entryId, null)?.code }.getOrNull()
      AutofillFillEntry(
        id = entryId,
        title = title,
        username = username,
        password = password,
        url = url,
        totpCode = totp,
      )
    } catch (_: VaultLockedException) {
      null
    } catch (_: FfiException.Locked) {
      null
    } catch (_: FfiException) {
      null
    }
  }

  override suspend fun readTotpCode(entryId: String): String? {
    if (repository.isLocked()) return null
    return try {
      repository.readTotp(entryId, null)?.code
    } catch (_: Exception) {
      null
    }
  }

  override suspend fun searchCandidates(text: String?, limit: Int): List<AutofillEntrySummary> {
    if (repository.isLocked()) return emptyList()
    return try {
      val matches = repository.queryEntries(
        FfiEntryQuery(
          text = text,
          targetPackage = null,
          targetWebDomain = null,
          targetWebScheme = null,
          includeRecycled = false,
        ),
      )
      matches.take(limit).map { match ->
        val summary = match.summary
        AutofillEntrySummary(
          id = summary.id,
          title = summary.title,
          username = summary.username,
          url = summary.url,
          hasTotp = summary.hasTotp,
        )
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  override fun isUnlocked(): Boolean = !repository.isLocked()

  private fun FfiException.detailText(): String = when (this) {
    is FfiException.InvalidFile -> detail
    is FfiException.UnsupportedFormat -> detail
    is FfiException.UnsupportedAlgorithm -> detail
    is FfiException.InvalidKeyfile -> detail
    is FfiException.InvalidCredentials -> detail
    is FfiException.IntegrityFailure -> detail
    is FfiException.ResourceLimit -> detail
    is FfiException.Locked -> detail
    is FfiException.NotFound -> detail
    is FfiException.InvalidEdit -> detail
    is FfiException.IoException -> detail
    is FfiException.PathEscape -> detail
    is FfiException.InvalidChunk -> detail
    is FfiException.Closed -> detail
    is FfiException.StorageException -> "$code: $detail"
  }

  companion object {
    const val MAX_CANDIDATES = 6
  }
}
