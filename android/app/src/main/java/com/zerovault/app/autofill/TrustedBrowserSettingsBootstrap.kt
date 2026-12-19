package com.zerovault.app.autofill

import com.zerovault.app.storage.PrivateFileStore
import com.zerovault.app.storage.SettingsStoreV1

/** 旧用户没有指纹只进入待确认，不允许 RN 或后装的恶意同名包自动获得可信状态。 */
object TrustedBrowserSettingsBootstrap {
  fun apply(store: PrivateFileStore) {
    val settings = SettingsStoreV1(store)
    apply(settings, settings.loadSettings())
  }

  fun apply(settings: SettingsStoreV1, loaded: com.zerovault.app.storage.LoadedSettings) {
    val config = settings.trustedBrowsersConfig(loaded)
    AutofillSessionStore.configurePrefs(
      loaded.json.optLong("clipboardClearMs", 30000),
      loaded.json.optBoolean("autofillCopyTotpEnabled", true),
      loaded.json.optBoolean("autofillSyncEnabled", true),
    )
    AutofillSecurityMatcher.setTrustedBrowserFingerprints(config.fingerprints)
    AutofillSecurityMatcher.setPendingTrustedBrowsers(config.pendingPackages)
  }
}
