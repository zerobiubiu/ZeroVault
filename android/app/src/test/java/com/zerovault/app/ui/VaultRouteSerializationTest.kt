package com.zerovault.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 路由栈持久化必须支持恢复且不得把 Editor.prefill 明文密码写入系统保存状态。 */
class VaultRouteSerializationTest {
  @Test
  fun routeEncodingStripsEditorPrefillAndRoundTripsAllRoutes() {
    val routes: List<VaultRoute> = listOf(
      VaultRoute.Detail("entry-id"),
      VaultRoute.Editor(null, "prefill-secret"),
      VaultRoute.Editor("entry-id", "another-secret"),
      VaultRoute.Groups,
      VaultRoute.Conflict,
      VaultRoute.Large("entry-id"),
      VaultRoute.ChangePassword,
      VaultRoute.Crypto,
      VaultRoute.Diagnostics,
    )
    val encoded = routes.map(::encodeVaultRoute)
    assertTrue(encoded.none { it.contains("prefill-secret") || it.contains("another-secret") })
    assertFalse(encoded.any { it.contains("prefill") })
    val restored = encoded.mapNotNull(::decodeVaultRoute)
    val expected = routes.map { route ->
      if (route is VaultRoute.Editor) route.copy(prefill = "") else route
    }
    assertEquals(expected, restored)
    assertEquals(9, restored.size)
  }
}
