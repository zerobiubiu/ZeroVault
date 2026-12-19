package com.zerovault.app.ui

import com.zerovault.app.ui.model.EntryFilter
import com.zerovault.app.ui.model.EntryRow
import com.zerovault.app.ui.model.EntrySort
import com.zerovault.app.ui.model.buildCustomFieldPatches
import com.zerovault.app.ui.model.editableCustomFieldPatches
import com.zerovault.app.ui.model.editableSecretUpdate
import com.zerovault.app.ui.model.projectEntries
import com.zerovault.app.ui.model.protectedCustomFieldKeys
import uniffi.vault_ffi.FfiCustomField
import uniffi.vault_ffi.FfiFieldPatch
import org.junit.Assert.assertEquals
import org.junit.Test

class EntryProjectionTest {
  private fun row(
    id: String,
    title: String,
    recycled: Boolean = false,
    tags: List<String> = emptyList(),
    totp: Boolean = false,
    expired: Boolean = false,
    attachments: Boolean = false,
    modified: String = "2026-01-01T00:00:00Z",
  ) = EntryRow(
    id = id,
    groupId = "g",
    groupPath = "根",
    title = title,
    username = "user-$id",
    url = "https://$id.example",
    iconId = 0,
    tags = tags,
    hasPassword = true,
    hasTotp = totp,
    hasAttachments = attachments,
    expires = expired,
    expiryTime = if (expired) "2020-01-01T00:00:00Z" else null,
    isExpired = expired,
    recycled = recycled,
    createdAt = modified,
    modifiedAt = modified,
  )

  @Test
  fun recycleFilterExcludesActiveAndKeepsDeleted() {
    val rows = listOf(row("a", "活着"), row("b", "回收", recycled = true))
    val visible = projectEntries(rows, EntryFilter.Recycle, null, null, EntrySort.Title, true, true)
    assertEquals(listOf("b"), visible.map { it.id })
  }

  @Test
  fun favoriteAndQueryDoNotLeakRecycled() {
    val rows = listOf(
      row("a", "银行", tags = listOf("favorite")),
      row("b", "银行旧", tags = listOf("favorite"), recycled = true),
    )
    val visible = projectEntries(rows, EntryFilter.Favorites, null, null, EntrySort.Title, true, true)
    assertEquals(listOf("a"), visible.map { it.id })
  }

  @Test
  fun protectedCustomFieldsAreNeverSubmittedAsNullRemovalPatches() {
    val fields = listOf(
      FfiCustomField("vault-pin", true, null),
      FfiCustomField("visible-note", false, "hello"),
    )
    assertEquals(listOf("vault-pin"), protectedCustomFieldKeys(fields))
    val patches = editableCustomFieldPatches(fields)
    assertEquals(1, patches.size)
    assertEquals("visible-note", patches[0].key)
    assertEquals("hello", patches[0].value)
    assertEquals(false, patches[0].protected)
  }

  @Test
  fun clearedSecretsSubmitEmptyStringUnlessLoadFailed() {
    assertEquals("", editableSecretUpdate("", true))
    assertEquals("new-secret", editableSecretUpdate("new-secret", true))
    assertEquals(null, editableSecretUpdate("", false))
  }

  @Test
  fun removedCustomFieldsProduceNullRemovalPatchOnce() {
    val active = listOf(FfiFieldPatch("keep", "value", false))
    val patches = buildCustomFieldPatches(active, listOf("old", "old", "keep"))
    assertEquals(2, patches.size)
    assertEquals("keep", patches[0].key)
    assertEquals("value", patches[0].value)
    assertEquals("old", patches[1].key)
    assertEquals(null, patches[1].value)
    assertEquals(null, patches[1].protected)
  }

  @Test
  fun sortModifiedDescendingIsDefaultOrder() {
    val rows = listOf(
      row("old", "旧", modified = "2024-01-01T00:00:00Z"),
      row("new", "新", modified = "2026-01-01T00:00:00Z"),
    )
    val visible = projectEntries(rows, EntryFilter.All, null, null, EntrySort.Modified, false, true)
    assertEquals(listOf("new", "old"), visible.map { it.id })
  }
}
