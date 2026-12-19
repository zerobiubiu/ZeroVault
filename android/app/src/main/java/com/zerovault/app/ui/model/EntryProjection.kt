package com.zerovault.app.ui.model

import java.text.Collator
import java.util.Locale
import uniffi.vault_ffi.FfiCustomField
import uniffi.vault_ffi.FfiFieldPatch

enum class EntryFilter { All, Favorites, Totp, Recycle, Expired, Attachments, Group, Tag }
enum class EntrySort { Modified, Title, Created }

data class EntryRow(
  val id: String, val groupId: String, val groupPath: String, val title: String,
  val username: String, val url: String, val iconId: Int, val tags: List<String>,
  val hasPassword: Boolean, val hasTotp: Boolean, val hasAttachments: Boolean,
  val expires: Boolean, val expiryTime: String?, val isExpired: Boolean, val recycled: Boolean,
  val createdAt: String?, val modifiedAt: String?,
) {
  val favorite: Boolean get() = tags.any { it.equals("favorite", ignoreCase = true) }
  val displayTitle: String get() = title.ifBlank { "未命名条目" }
}

/** Android UTF-8 十六进制（FNV-1a 32 bit）不依赖 locale，相同输入始终相同色板。 */
fun avatarColorIndex(title: String, url: String = ""): Int {
  val bytes = "$title|$url".toByteArray(Charsets.UTF_8)
  var hash = -0x7ee3623b // 2166136261
  for (byte in bytes) {
    hash = hash xor (byte.toInt() and 0xFF)
    hash *= 16777619
  }
  return (hash and 0x7fffffff) % 6
}

/**
 * 列表纯函数不读取库数据：搜索由 Rust 全文索引执行；仅做字段筛选、稳定排序和空白防护。
 * 不传 locale 时使用 Unicode 码点序，locale 比较器由 ViewModel 指定，不依赖默认 Locale。
 */
fun projectEntries(
  rows: List<EntryRow>, filter: EntryFilter, groupId: String?, tag: String?,
  sort: EntrySort, ascending: Boolean, includeSearchMatches: Boolean,
): List<EntryRow> {
  val visible = rows.filter { row ->
    when (filter) {
      EntryFilter.Recycle -> row.recycled
      EntryFilter.All -> !row.recycled
      EntryFilter.Favorites -> !row.recycled && row.favorite
      EntryFilter.Totp -> !row.recycled && row.hasTotp
      EntryFilter.Expired -> !row.recycled && row.isExpired
      EntryFilter.Attachments -> !row.recycled && row.hasAttachments
      EntryFilter.Group -> !row.recycled && groupId != null && row.groupId == groupId
      EntryFilter.Tag -> !row.recycled && tag != null && row.tags.any { it.equals(tag, true) }
    }
  }
  val comparator = when (sort) {
    EntrySort.Title -> compareBy<EntryRow> { normalizeTitle(it.displayTitle) }.thenBy { it.id }
    EntrySort.Created -> compareBy<EntryRow> { it.createdAt.orEmpty() }.thenBy { it.id }
    EntrySort.Modified -> compareBy<EntryRow> { it.modifiedAt.orEmpty() }.thenBy { it.id }
  }
  return if (ascending) visible.sortedWith(comparator) else visible.sortedWith(comparator.reversed())
}

private fun normalizeTitle(value: String): String {
  return value.trim().lowercase(Locale.ROOT).let { if (it.isEmpty()) "未命名条目" else it }
}

/** 仅把明文可编辑字段转成 patch；受保护字段（value == null）不发 patch，保存时由 Rust 原样保留。 */
fun editableCustomFieldPatches(fields: List<FfiCustomField>): List<FfiFieldPatch> =
  fields.filter { it.value != null }.map { FfiFieldPatch(it.key, it.value, it.protected) }

fun protectedCustomFieldKeys(fields: List<FfiCustomField>): List<String> =
  fields.filter { it.value == null }.map { it.key }

/** 已加载成功时，空白必须显式传 "" 才能清空密码/TOTP；读取失败时传 null 保持旧值，避免误清。 */
fun editableSecretUpdate(value: String, loaded: Boolean): String? = if (loaded) value else null

/** 合并活动字段与显式删除 patch；已存在的活动字段优先，删除键只生成一次 value=null patch。 */
fun buildCustomFieldPatches(active: List<FfiFieldPatch>, removedKeys: List<String>): List<FfiFieldPatch> {
  val activeKeys = active.map { it.key }.toSet()
  return active + removedKeys.distinct().filterNot { it in activeKeys }.map { FfiFieldPatch(it, null, null) }
}
