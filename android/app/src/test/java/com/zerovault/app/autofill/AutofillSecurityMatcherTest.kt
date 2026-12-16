package com.zerovault.app.autofill

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Autofill 安全匹配与后台 TTL 过期清理单元测试（JVM）。
 */
class AutofillSecurityMatcherTest {

  @After
  fun tearDown() {
    AutofillSessionStore.clear()
    AutofillSessionStore.clearScheduler = null
    AutofillSessionStore.cancelScheduledClear = null
  }

  @Test
  fun rejectsPhishingPackageLeafAndPrefixCollision() {
    val githubEntry = AutofillEntryRecord(
      id = "1",
      title = "GitHub Enterprise",
      username = "alice",
      password = "secret",
      url = "https://github.com/login",
    )
    val bankEntry = AutofillEntryRecord(
      id = "2",
      title = "Official Bank",
      username = "bob",
      password = "secret",
      url = "androidapp://com.bank.official",
    )

    // 恶意包名 com.evil.github 不得命中标题含 github 的条目
    assertEquals(0, AutofillSecurityMatcher.matchScore(githubEntry, "com.evil.github", null, null))
    // 前缀包名 com.bank 不得碰撞 androidapp://com.bank.official
    assertEquals(0, AutofillSecurityMatcher.matchScore(bankEntry, "com.bank", null, null))
    // 精确包名命中
    assertEquals(2, AutofillSecurityMatcher.matchScore(bankEntry, "com.bank.official", null, null))
  }

  @Test
  fun rejectsPublicSuffixAndSharedHostingCrossTenantAndHttpDowngrade() {
    val githubEntry = AutofillEntryRecord("1", "GitHub", "u", "p", "https://github.com")
    val pagesEntry = AutofillEntryRecord("2", "Alice Site", "u", "p", "https://alice.github.io")
    val ukEntry = AutofillEntryRecord("3", "UK Shop", "u", "p", "https://shop.co.uk")

    // 单标签 TLD 与公共后缀一律拒绝
    assertEquals(0, AutofillSecurityMatcher.matchScore(githubEntry, "com.android.chrome", "com", "https"))
    assertEquals(0, AutofillSecurityMatcher.matchScore(ukEntry, "com.android.chrome", "co.uk", "https"))
    // 共享托管平台禁止跨子域泄露
    assertEquals(0, AutofillSecurityMatcher.matchScore(pagesEntry, "com.android.chrome", "evil.github.io", "https"))
    assertEquals(2, AutofillSecurityMatcher.matchScore(pagesEntry, "com.android.chrome", "alice.github.io", "https"))
    // 拒绝 http 页面自动填充 https 凭据
    assertEquals(0, AutofillSecurityMatcher.matchScore(githubEntry, "com.android.chrome", "github.com", "http"))
    // 合法同 eTLD+1 子域匹配
    assertEquals(1, AutofillSecurityMatcher.matchScore(githubEntry, "com.android.chrome", "gist.github.com", "https"))
    assertEquals(2, AutofillSecurityMatcher.matchScore(githubEntry, "com.android.chrome", "www.github.com", "https"))
  }

  @Test
  fun matchesMultipleUrlsIncludingWebAndNativeApp() {
    val multiEntry = AutofillEntryRecord(
      id = "multi",
      title = "GitHub Multi",
      username = "alice",
      password = "secret",
      url = "https://github.com",
      additionalUrls = listOf("androidapp://com.github.android", "https://gist.github.com"),
    )

    assertEquals(2, AutofillSecurityMatcher.matchScore(multiEntry, "com.android.chrome", "github.com", "https"))
    assertEquals(2, AutofillSecurityMatcher.matchScore(multiEntry, "com.github.android", null, null))
    assertEquals(2, AutofillSecurityMatcher.matchScore(multiEntry, "com.android.chrome", "gist.github.com", "https"))
  }

  @Test
  fun rejectsProtocolDowngradeForAdditionalUrls() {
    val entry = AutofillEntryRecord(
      id = "multi-http",
      title = "Bank",
      username = "alice",
      password = "secret",
      url = "androidapp://com.bank.app",
      additionalUrls = listOf("https://bank.example.com"),
    )

    assertEquals(0, AutofillSecurityMatcher.matchScore(entry, "com.android.chrome", "bank.example.com", "http"))
    assertEquals(2, AutofillSecurityMatcher.matchScore(entry, "com.android.chrome", "bank.example.com", "https"))
  }

  @Test
  fun pendingSaveSurvivesTimeoutWithinFiveMinutesUntilManualClear() {
    var now = 10_000L
    AutofillSessionStore.elapsedClock = { now }
    AutofillSessionStore.clearScheduler = { _, _ -> }
    AutofillSessionStore.cancelScheduledClear = { }

    AutofillSessionStore.configureAutoLock(60_000L)
    AutofillSessionStore.update(
      "vault-1",
      listOf(AutofillEntryRecord("1", "GitHub", "u", "p", "https://github.com")),
    )
    AutofillSessionStore.recordPendingSave(
      PendingAutofillSave("com.example", "example.com", "u", "p", System.currentTimeMillis()),
    )
    AutofillSessionStore.onAppBackgrounded()
    now += 61_000L
    assertFalse(AutofillSessionStore.isUnlocked())
    assertNotNull(AutofillSessionStore.consumePendingSave())

    AutofillSessionStore.update(
      "vault-1",
      listOf(AutofillEntryRecord("1", "GitHub", "u", "p", "https://github.com")),
    )
    AutofillSessionStore.recordPendingSave(
      PendingAutofillSave("com.example", "example.com", "u", "p", System.currentTimeMillis()),
    )
    AutofillSessionStore.clear()
    assertNull(AutofillSessionStore.consumePendingSave())
  }

  @Test
  fun sessionStoreEnforcesMonotonicTtlAndClearsPendingSave() {
    var now = 10_000L
    AutofillSessionStore.elapsedClock = { now }
    AutofillSessionStore.clearScheduler = { _, _ -> }
    AutofillSessionStore.cancelScheduledClear = { }

    AutofillSessionStore.configureAutoLock(60_000L)
    AutofillSessionStore.update(
      "vault-1",
      listOf(AutofillEntryRecord("1", "GitHub", "u", "p", "https://github.com")),
    )
    AutofillSessionStore.recordPendingSave(PendingAutofillSave("com.example", "example.com", "u", "p", 1L))
    assertTrue(AutofillSessionStore.isUnlocked())

    // 切后台 30s 仍在有效期内
    AutofillSessionStore.onAppBackgrounded()
    now += 30_000L
    assertTrue(AutofillSessionStore.isUnlocked())
    assertEquals(1, AutofillSessionStore.findMatches("com.android.chrome", "github.com", "https").size)

    // 超过 60s 后即使未回前台也立即自动过期并清空 pendingSave
    now += 31_000L
    assertFalse(AutofillSessionStore.isUnlocked())
    assertTrue(AutofillSessionStore.findMatches("com.android.chrome", "github.com", "https").isEmpty())
    assertNull(AutofillSessionStore.consumePendingSave())
  }
}
