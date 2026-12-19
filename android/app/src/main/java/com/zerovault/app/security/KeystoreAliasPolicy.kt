package com.zerovault.app.security

import java.security.MessageDigest

/**
 * Keystore 别名策略（无 Android 依赖，JVM 单测覆盖）：
 * 完整保留旧版前缀、sanitize 算法、AAD 版本正则与 legacy 别名派生，确保原地覆盖升级后旧密钥仍可解封。
 */
object KeystoreAliasPolicy {
  const val BIOMETRIC_PREFIX = "zv_bio_"
  const val DEVICE_PREFIX = "zv_dev_"
  private val VERSIONED_AAD_REGEX = Regex("^zv_bio_.+_v\\d{10,}$")
  private val VERSION_SUFFIX_REGEX = Regex("_v\\d{10,}$")
  private val SAFE_FULL_BIOMETRIC_REGEX = Regex("^zv_bio_[a-zA-Z0-9._-]{1,128}$")
  private val SAFE_FULL_DEVICE_REGEX = Regex("^zv_dev_[a-zA-Z0-9._-]{1,128}$")

  /** 仅带时间戳版本后缀（_v + 10 位以上数字）才启用 AAD；避免 _vault_ 误判。 */
  fun isVersionedAadAlias(fullAlias: String): Boolean = VERSIONED_AAD_REGEX.matches(fullAlias)

  fun sanitizeAlias(prefix: String, alias: String): String {
    val trimmed = alias.trim()
    require(trimmed.isNotEmpty() && trimmed.length <= 96) { "Keystore 别名非法" }
    val clean = trimmed.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    val suffix = if (clean == trimmed) {
      clean
    } else {
      val hash = MessageDigest.getInstance("SHA-256")
        .digest(trimmed.toByteArray(Charsets.UTF_8))
        .take(4)
        .joinToString("") { "%02x".format(it) }
      "${clean.take(72)}_$hash"
    }
    return prefix + suffix
  }

  fun validateFullBiometricAlias(fullAlias: String): String {
    require(SAFE_FULL_BIOMETRIC_REGEX.matches(fullAlias)) { "Keystore 生物识别完整别名非法" }
    return fullAlias
  }

  fun validateFullDeviceAlias(fullAlias: String): String {
    require(SAFE_FULL_DEVICE_REGEX.matches(fullAlias)) { "Keystore 设备完整别名非法" }
    return fullAlias
  }

  fun resolveFullBiometricAlias(alias: String): String {
    return if (alias.startsWith(BIOMETRIC_PREFIX)) validateFullBiometricAlias(alias)
    else sanitizeAlias(BIOMETRIC_PREFIX, alias)
  }

  fun resolveFullDeviceAlias(alias: String): String {
    return if (alias.startsWith(DEVICE_PREFIX)) validateFullDeviceAlias(alias)
    else sanitizeAlias(DEVICE_PREFIX, alias)
  }

  /** 信封无 keyAlias 的旧 v1 回退：短名 vault_<id> → sanitize 得 zv_bio_vault_<id>（无 AAD）。 */
  fun legacyBiometricAlias(vaultId: String): String =
    sanitizeAlias(BIOMETRIC_PREFIX, "vault_$vaultId")

  /** 设备密钥别名：webdav_<id> / rkey_<id> → zv_dev_<kind>_<id>。 */
  fun deviceAlias(kind: String, vaultId: String): String =
    sanitizeAlias(DEVICE_PREFIX, "${kind.trim()}_$vaultId")

  fun baseBiometricAlias(alias: String): String {
    val full = resolveFullBiometricAlias(alias)
    val match = VERSION_SUFFIX_REGEX.find(full)
    return if (match != null) full.substring(0, match.range.first) else full
  }

  /**
   * 删除生物识别密钥时按基础前缀清理全部版本（修复传入完整版本化别名时仅删精确别名导致旧版本残留）。
   */
  fun matchingBiometricAliases(alias: String, existingAliases: Collection<String>): List<String> {
    val base = baseBiometricAlias(alias)
    return existingAliases.filter { it == base || it.startsWith("${base}_v") }
  }

  /** 设备密钥不版本化，删除精确别名。 */
  fun matchingDeviceAliases(alias: String, existingAliases: Collection<String>): List<String> {
    val full = resolveFullDeviceAlias(alias)
    return existingAliases.filter { it == full }
  }
}
