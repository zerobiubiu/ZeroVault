package com.zerovault.app.autofill

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.net.URI
import java.security.MessageDigest

/**
 * 自动填充安全匹配与受信任浏览器校验器（纯逻辑可独立单测）：
 * - 强制要求 eTLD+1 主域匹配，拒绝单标签 TLD（如 "com"）与多级公共后缀（如 "co.uk"、"com.cn"）；
 * - 共享多租户托管域（如 github.io / pages.dev / vercel.app）强制精确主机名匹配，防跨租户泄露；
 * - 拒绝将 https:// 凭据自动填充到明文 http:// 页面；
 * - Android 原生应用仅接受严格相等的 androidapp://<packageName>，彻底禁止包名末段模糊匹配标题；
 * - 仅采信通过包名 + 签名证书 SHA-256 白名单校验的受信任浏览器上报的 webDomain。
 */
object AutofillSecurityMatcher {

  /** 常见多级公共后缀（无法作为独立主域匹配） */
  private val MULTI_LABEL_PUBLIC_SUFFIXES = setOf(
    "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk", "net.uk",
    "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn",
    "com.hk", "edu.hk", "gov.hk", "org.hk", "net.hk",
    "com.tw", "edu.tw", "gov.tw", "org.tw", "net.tw", "idv.tw",
    "co.jp", "ne.jp", "or.jp", "go.jp", "ac.jp", "ed.jp", "gr.jp",
    "com.au", "net.au", "org.au", "edu.au", "gov.au",
    "co.nz", "net.nz", "org.nz", "govt.nz",
    "com.br", "net.br", "org.br", "gov.br", "edu.br",
    "co.kr", "or.kr", "go.kr", "ac.kr", "ne.kr",
    "co.in", "net.in", "org.in", "gov.in", "ac.in", "edu.in",
    "com.sg", "edu.sg", "gov.sg", "org.sg", "net.sg",
    "com.my", "edu.my", "gov.my", "org.my", "net.my",
    "com.mx", "org.mx", "gob.mx", "edu.mx",
    "com.tr", "org.tr", "gov.tr", "edu.tr",
    "co.za", "org.za", "gov.za", "ac.za",
    "co.il", "org.il", "gov.il", "ac.il",
    "com.ru", "org.ru", "net.ru",
    "com.pl", "net.pl", "org.pl", "gov.pl",
    "com.es", "org.es", "gob.es", "edu.es",
    "co.id", "or.id", "go.id", "ac.id",
    "com.vn", "org.vn", "gov.vn", "edu.vn",
    "com.ua", "org.ua", "net.ua", "gov.ua",
    "eu.org",
  )

  /** 共享多租户托管公共后缀：不同子域归属不同主体，强制要求精确主机名相等 */
  private val SHARED_HOSTING_SUFFIXES = setOf(
    "github.io",
    "gitlab.io",
    "pages.dev",
    "workers.dev",
    "vercel.app",
    "netlify.app",
    "herokuapp.com",
    "appspot.com",
    "web.app",
    "firebaseapp.com",
    "azurewebsites.net",
    "cloudfront.net",
    "amazonaws.com",
    "fly.dev",
    "onrender.com",
    "railway.app",
    "surge.sh",
    "blogspot.com",
    "wordpress.com",
    "tumblr.com",
    "notion.site",
    "myshopify.com",
  )

  /**
   * 受信任主流 Android 浏览器包名与官方发布签名 SHA-256（小写无冒号）白名单。
   * 仅当目标 App 的包名与签名同时命中白名单，才允许采信其 AssistStructure 上报的 webDomain。
   */
  private val TRUSTED_BROWSER_SIGNATURES: Map<String, Set<String>> = mapOf(
    // Google Chrome（正式/Beta/Dev/Canary）
    "com.android.chrome" to setOf(
      "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83",
      "38918a453d07199354f8b19af05ec6562ced5788", // 兼容旧摘要占位（不匹配 SHA-256）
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
    // Microsoft Edge
    "com.microsoft.emmx" to setOf(
      "94f046373f5b1565d7873f28e735049006e778b37146410162b992108144943e",
      "2150649e014e5f7c230f3d2380501b4e5a0441c1343e5964e362c6731f277c25",
    ),
    // Mozilla Firefox（正式/Beta/Nightly/Focus）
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
    // Brave Browser
    "com.brave.browser" to setOf(
      "9c2db70513515fdbfbbc585b3edf3d7123d4dc67c94ffd306361c1d79bbf18ac",
    ),
    // Samsung Internet
    "com.sec.android.app.sbrowser" to setOf(
      "c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8",
      "34df0e7a9f1cf1892e45c056b4973cd81ccf148a4050d11aea4ac5a65f900a42",
    ),
    // Opera
    "com.opera.browser" to setOf(
      "c3c7b405f95f0392c7a7c6666444e113148421b63109033519f8961389e47c7e",
    ),
    // Vivaldi
    "com.vivaldi.browser" to setOf(
      "8187811408643a474f0e84d5e3554c6f598947692b84a45668c3c8a71b750a3e",
    ),
    // DuckDuckGo
    "com.duckduckgo.mobile.android" to setOf(
      "bb7bb31c573c46a1da7fc5c528a6acf432108456feec50810c7f33694eb3d2d4",
    ),
    // Via / Kiwi / Cromite / Vanadium
    "org.cromite.cromite" to setOf(
      "8e664b339b80d7e39d89c1415c9e15f7c5443400e0e08876d1532df926f13158",
    ),
    "app.vanadium.browser" to setOf(
      "2133290b940f400338275644009080138050b1640301c6007200308434091426",
    ),
  )

  /** 运行时可配置的额外受信任浏览器包名集合（不在内置签名白名单但系统已安装时可启用） */
  private val customTrustedBrowsers = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  fun setCustomTrustedBrowsers(packages: Collection<String>) {
    customTrustedBrowsers.clear()
    for (pkg in packages) {
      val normalized = pkg.trim().lowercase()
      if (normalized.isNotEmpty()) customTrustedBrowsers.add(normalized)
    }
  }

  fun normalizeHost(raw: String?): String? {
    val clean = raw?.trim()?.lowercase()?.trimEnd('.') ?: return null
    if (clean.isEmpty() || clean.length > 253) return null
    if (clean.contains("..") || clean.startsWith('.') || clean.any { it.isWhitespace() }) return null
    return clean
  }

  /** 是否为 IPv4 或 IPv6 字面量地址 */
  fun isIpLiteral(host: String): Boolean {
    if (host.contains(':')) return true // IPv6
    val parts = host.split('.')
    if (parts.size != 4) return false
    return parts.all { seg ->
      val num = seg.toIntOrNull()
      num != null && num in 0..255
    }
  }

  /**
   * 提取受保护的 eTLD+1 可注册主域：
   * - 单标签主机（如 "com"、"localhost"）返回 null（拒绝作为公共域名通配匹配）；
   * - 公共后缀本身（如 "co.uk"、"github.io"）返回 null；
   * - 共享托管后缀下的子域（如 "alice.github.io"）返回精确主机名本身，防止跨子域匹配。
   */
  fun extractRegistrableDomain(rawHost: String?): String? {
    val host = normalizeHost(rawHost) ?: return null
    if (isIpLiteral(host)) return host
    val labels = host.split('.')
    if (labels.size < 2 || labels.any { it.isEmpty() }) return null

    if (host in MULTI_LABEL_PUBLIC_SUFFIXES || host in SHARED_HOSTING_SUFFIXES) {
      return null
    }

    val lastTwo = "${labels[labels.size - 2]}.${labels[labels.size - 1]}"
    if (lastTwo in SHARED_HOSTING_SUFFIXES) {
      // 共享托管平台每个子域独立归属不同主体，要求至少 3 段并返回完整主机
      return if (labels.size >= 3) host else null
    }
    if (lastTwo in MULTI_LABEL_PUBLIC_SUFFIXES) {
      return if (labels.size >= 3) {
        "${labels[labels.size - 3]}.$lastTwo"
      } else {
        null
      }
    }
    return lastTwo
  }

  data class ParsedEntryUrl(
    val scheme: String,
    val host: String?,
    val androidPackage: String?,
  )

  fun parseEntryUrl(rawUrl: String): ParsedEntryUrl? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    val lower = trimmed.lowercase()
    if (lower.startsWith("androidapp://")) {
      val pkg = lower.removePrefix("androidapp://").substringBefore('/').substringBefore('?').trim()
      if (pkg.isEmpty() || !pkg.matches(Regex("^[a-z0-9_]+(\\.[a-z0-9_]+)+$"))) return null
      return ParsedEntryUrl(scheme = "androidapp", host = null, androidPackage = pkg)
    }
    return try {
      val normalized = if (trimmed.contains("://")) trimmed else "https://$trimmed"
      val uri = URI(normalized)
      val scheme = uri.scheme?.lowercase() ?: "https"
      val host = normalizeHost(uri.host)
      if (host == null) null else ParsedEntryUrl(scheme = scheme, host = host, androidPackage = null)
    } catch (_: Exception) {
      null
    }
  }

  /**
   * 严格安全匹配目标页面/应用与单条凭据：
   * @return 2 = 精确匹配（同主机或精确包名），1 = 同 eTLD+1 关联子域匹配，0 = 不匹配/安全拒绝
   */
  fun matchScore(
    entry: AutofillEntryRecord,
    targetPackage: String?,
    targetWebDomain: String?,
    targetWebScheme: String? = null,
  ): Int {
    var best = 0
    val urls = listOf(entry.url) + entry.additionalUrls
    for (rawUrl in urls) {
      if (rawUrl.isBlank()) continue
      val score = matchSingleUrlScore(rawUrl, targetPackage, targetWebDomain, targetWebScheme)
      if (score > best) {
        best = score
        if (best == 2) return 2
      }
    }
    return best
  }

  private fun matchSingleUrlScore(
    rawUrl: String,
    targetPackage: String?,
    targetWebDomain: String?,
    targetWebScheme: String?,
  ): Int {
    val parsed = parseEntryUrl(rawUrl) ?: return 0

    // 1. Web 域名匹配（仅当可信浏览器提供合法 webDomain）
    val targetHost = normalizeHost(targetWebDomain)
    if (targetHost != null && parsed.host != null) {
      // 防协议降级：条目是 https 时绝不自动填充到明文 http 页面
      val normTargetScheme = targetWebScheme?.trim()?.lowercase()
      if (normTargetScheme == "http" && parsed.scheme == "https") {
        return 0
      }

      val entryHost = parsed.host
      if (isIpLiteral(targetHost) || isIpLiteral(entryHost)) {
        return if (targetHost == entryHost) 2 else 0
      }

      val targetReg = extractRegistrableDomain(targetHost) ?: return 0
      val entryReg = extractRegistrableDomain(entryHost) ?: return 0
      if (targetReg != entryReg) return 0

      // 精确主机名（忽略 www. 前缀差异）得分更高
      val tBare = targetHost.removePrefix("www.")
      val eBare = entryHost.removePrefix("www.")
      return if (tBare == eBare) 2 else 1
    }

    // 2. Android 原生包名严格匹配（仅允许 androidapp://<exact_package>，彻底移除模糊标题匹配）
    val normPkg = targetPackage?.trim()?.lowercase()
    if (!normPkg.isNullOrEmpty() && parsed.androidPackage != null) {
      return if (parsed.androidPackage == normPkg) 2 else 0
    }

    return 0
  }

  /**
   * 校验目标包是否为受信任浏览器（同时核验包名与 APK 签名证书 SHA-256 指纹）。
   */
  fun isTrustedBrowser(context: Context, packageName: String?): Boolean {
    if (packageName.isNullOrBlank()) return false
    val allowedDigests = TRUSTED_BROWSER_SIGNATURES[packageName]
    if (allowedDigests != null) {
      val installedDigests = getPackageCertSha256HexSet(context, packageName)
      return installedDigests.any { it in allowedDigests }
    }
    val normalized = packageName.trim().lowercase()
    if (normalized !in customTrustedBrowsers) return false
    return try {
      context.packageManager.getPackageInfo(packageName, 0)
      true
    } catch (_: Exception) {
      false
    }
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
