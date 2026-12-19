package com.zerovault.app.autofill

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.zerovault.app.core.ByteEncoding
import uniffi.vault_ffi.pslMatchEntryScore
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * 自动填充安全匹配与受信任浏览器校验器：
 * - 域名/包名匹配直接调用 Rust `vault-core` 的标准 PSL crate（不再维护手写公共后缀表）；
 * - 仅采信包名 + APK 签名证书 SHA-256 指纹同时匹配的浏览器；受信任浏览器指纹必须持久化校验；
 * - 旧 customTrustedBrowsers 包名仅记录为“待重新确认签名”，绝不自动放行（fail-closed）。
 */
object AutofillSecurityMatcher {
  /**
   * 受信任主流 Android 浏览器包名与官方发布签名 SHA-256（64 位小写 hex）白名单。
   * 已清理旧实现中混入的 40 位 SHA-1 格式异常摘要。
   */
  private val TRUSTED_BROWSER_SIGNATURES: Map<String, Set<String>> = mapOf(
    "com.android.chrome" to setOf(
      "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
    ),
    "com.chrome.beta" to setOf(
      "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
    ),
    "com.chrome.dev" to setOf(
      "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
    ),
    "com.chrome.canary" to setOf(
      "c4b85e0a8c57750f4d8e2e61d31249a900a08d0250a03a0ef2a7c87e8554954c",
    ),
    "com.microsoft.emmx" to setOf(
      "94f046373f5b1565d7873f28e735049006e778b37146410162b992108144943e",
      "2150649e014e5f7c230f3d2380501b4e5a0441c1343e5964e362c6731f277c25",
    ),
    "org.mozilla.firefox" to setOf(
      "a78b62a5165b4494b2fead9e76a280d22d937fee6251aece599446b2ea319b04",
    ),
    "org.mozilla.firefox_beta" to setOf(
      "a78b62a5165b4494b2fead9e76a280d22d937fee6251aece599446b2ea319b04",
    ),
    "org.mozilla.fenix" to setOf(
      "5004779088e7f988d5bc5cc5f8798febf4f8cd084a1b2a46efd4c8ee4aeaf211",
    ),
    "org.mozilla.focus" to setOf(
      "6203a473be36d64ee37f87fa500edbc79eab930610ab9b9fa4ca7d5c1f1b4ffc",
    ),
    "com.brave.browser" to setOf(
      "9c2db70513515fdbfbbc585b3edf3d7123d4dc67c94ffd306361c1d79bbf18ac",
    ),
    "com.sec.android.app.sbrowser" to setOf(
      "c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8",
      "34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42",
    ),
    "com.opera.browser" to setOf(
      "c3c7b405f95f0392c7a7c6666444e113148421b63109033519f8961389e47c7e",
    ),
    "com.vivaldi.browser" to setOf(
      "8187811408643a474f0e84d5e3554c6f598947692b84a45668c3c8a71b750a3e",
    ),
    "com.duckduckgo.mobile.android" to setOf(
      "bb7bb31c573c46a1da7fc5c528a6acf432108456feec50810c7f33694eb3d2d4",
    ),
    "org.cromite.cromite" to setOf(
      "8e664b339b80d7e39d89c1415c9e15f7c5443400e0e08876d1532df926f13158",
    ),
    "app.vanadium.browser" to setOf(
      "2133290b940f400338275644009080138050b1640301c6007200308434091426",
    ),
  )

  /** 新版本设置持久化的自定义受信任浏览器签名 SHA-256 指纹：包名 → 允许的指纹集合。 */
  private val customTrustedBrowserFingerprints = ConcurrentHashMap<String, Set<String>>()

  /** 旧 customTrustedBrowsers 包名记录，升级后标记为“待重新确认签名”，绝不自动放行。 */
  private val pendingBrowserConfirmations = ConcurrentHashMap.newKeySet<String>()

  fun matchScore(
    entry: AutofillEntryRecord,
    targetPackage: String?,
    targetWebDomain: String?,
    targetWebScheme: String? = null,
  ): Int {
    if (entry.url.isBlank() && entry.additionalUrls.isEmpty()) return 0
    return pslMatchEntryScore(
      entryUrl = entry.url,
      additionalUrls = entry.additionalUrls,
      targetPackage = targetPackage,
      targetWebDomain = targetWebDomain,
      targetWebScheme = targetWebScheme,
    ).toInt()
  }

  /** 设置新 schema 的持久化指纹映射（全部校验为 64 位 SHA-256；覆盖旧映射）。 */
  fun setTrustedBrowserFingerprints(fingerprints: Map<String, Collection<String>>) {
    customTrustedBrowserFingerprints.clear()
    for ((rawPkg, digests) in fingerprints) {
      val pkg = rawPkg.trim().lowercase()
      val valid = digests.map { it.trim().lowercase() }.filter { ByteEncoding.isSha256Hex(it) }.toSet()
      if (pkg.isNotEmpty() && valid.isNotEmpty()) {
        customTrustedBrowserFingerprints[pkg] = valid
        pendingBrowserConfirmations.remove(pkg)
      }
    }
  }

  /** 旧设置迁移/失败关闭：仅标记待重新确认签名，不授予可信。 */
  @Deprecated("旧包名列表不再自动受信任；请改用持久化签名指纹 setTrustedBrowserFingerprints")
  fun setCustomTrustedBrowsers(packages: Collection<String>) {
    for (pkg in packages) {
      val normalized = pkg.trim().lowercase()
      if (normalized.isNotEmpty()) {
        customTrustedBrowserFingerprints.remove(normalized)
        pendingBrowserConfirmations.add(normalized)
      }
    }
  }

  fun setPendingTrustedBrowsers(packages: Collection<String>) {
    pendingBrowserConfirmations.clear()
    for (pkg in packages) {
      val normalized = pkg.trim().lowercase()
      if (normalized.isNotEmpty()) pendingBrowserConfirmations.add(normalized)
    }
  }

  fun pendingTrustedBrowsers(): Set<String> = pendingBrowserConfirmations.toSet()

  internal fun customFingerprintsFor(packageName: String): Set<String>? =
    customTrustedBrowserFingerprints[packageName.trim().lowercase()]

  internal fun builtInFingerprintsFor(packageName: String): Set<String>? =
    TRUSTED_BROWSER_SIGNATURES[packageName.trim().lowercase()]

  internal fun allBuiltInFingerprints(): Map<String, Set<String>> = TRUSTED_BROWSER_SIGNATURES

  /** 纯签名判定：包名 + 安装证书 SHA-256 任一命中允许集合才返回 true。 */
  internal fun isPackageSignatureTrusted(packageName: String, installedDigests: Collection<String>): Boolean {
    if (packageName.isBlank()) return false
    val normalized = packageName.trim().lowercase()
    val allowed = TRUSTED_BROWSER_SIGNATURES[normalized] ?: customTrustedBrowserFingerprints[normalized] ?: return false
    if (allowed.isEmpty() || installedDigests.isEmpty()) return false
    return installedDigests.any { it.trim().lowercase() in allowed }
  }

  /**
   * 校验目标包是否为受信任浏览器（同时核验包名与 APK 签名证书 SHA-256 指纹）。
   * 旧 customTrustedBrowsers 包名无指纹时 fail-closed 返回 false。
   */
  fun isTrustedBrowser(context: Context, packageName: String?): Boolean {
    if (packageName.isNullOrBlank()) return false
    val installed = getPackageCertSha256HexSet(context, packageName)
    return isPackageSignatureTrusted(packageName, installed)
  }

  @Suppress("DEPRECATION")
  private fun getPackageCertSha256HexSet(context: Context, packageName: String): Set<String> {
    return try {
      val pm = context.packageManager
      val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signingInfo = info.signingInfo ?: return emptySet()
        if (signingInfo.hasMultipleSigners()) {
          signingInfo.apkContentsSigners
        } else {
          signingInfo.signingCertificateHistory
        }
      } else {
        pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
      } ?: return emptySet()
      val md = MessageDigest.getInstance("SHA-256")
      signatures.map { sig ->
        md.reset()
        md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
      }.toSet()
    } catch (_: Exception) {
      emptySet()
    }
  }
}
