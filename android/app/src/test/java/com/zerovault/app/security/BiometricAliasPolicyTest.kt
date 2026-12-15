package com.zerovault.app.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证生物识别 Keystore 别名与 AAD 版本判定逻辑，防止 `_vault_` 误触发 AAD 导致 0.1.3 旧封包解封失败。
 */
class BiometricAliasPolicyTest {

  @Test
  fun legacyVaultAliasDoesNotTriggerAad() {
    assertFalse(BiometricAliasPolicy.isVersionedAadAlias("zv_bio_vault_a1b2c3d4e5f60708"))
    assertFalse(BiometricAliasPolicy.isVersionedAadAlias("zv_bio_vault_default"))
    assertFalse(BiometricAliasPolicy.isVersionedAadAlias("zv_bio_vault_test_v1"))
  }

  @Test
  fun versionedTimestampAliasTriggersAad() {
    assertTrue(BiometricAliasPolicy.isVersionedAadAlias("zv_bio_vault_a1b2c3d4e5f60708_v1797346243020"))
    assertTrue(BiometricAliasPolicy.isVersionedAadAlias("zv_bio_custom_v1700000000000"))
  }

  @Test
  fun nonBiometricPrefixNeverTriggersAad() {
    assertFalse(BiometricAliasPolicy.isVersionedAadAlias("zv_dev_webdav_a1b2c3d4_v1797346243020"))
    assertFalse(BiometricAliasPolicy.isVersionedAadAlias("vault_a1b2c3d4_v1797346243020"))
  }
}
