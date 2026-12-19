package com.zerovault.app.core

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.vault_ffi.saveStreamMaxChunkBytes

class FfiSmokeTest {
  @Test
  fun hostFfiLoadsUnderJvmUnitTests() {
    assertEquals(64 * 1024, saveStreamMaxChunkBytes().toInt())
  }
}
