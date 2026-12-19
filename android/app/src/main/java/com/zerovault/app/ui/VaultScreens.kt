package com.zerovault.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zerovault.app.security.WebDavSecrets
import com.zerovault.app.ui.app.*
import com.zerovault.app.ui.components.*
import com.zerovault.app.ui.model.*
import com.zerovault.app.ui.theme.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import uniffi.vault_ffi.*
import java.util.Locale

internal val EntryRowSpec: Unit get() = Unit

internal sealed interface VaultRoute {
  data class Detail(val id: String) : VaultRoute
  data class Editor(val id: String? = null, val prefill: String = "") : VaultRoute
  data object Groups : VaultRoute
  data object Conflict : VaultRoute
  data class Large(val id: String) : VaultRoute
  data object ChangePassword : VaultRoute
  data object Crypto : VaultRoute
  data object Diagnostics : VaultRoute
}

/** 路由持久化编码：刻意不保存 Editor.prefill（生成器传入的明文密码），恢复时强制为空。 */
internal fun encodeVaultRoute(route: VaultRoute): String = when (route) {
  is VaultRoute.Detail -> JSONObject().put("t", "detail").put("id", route.id).toString()
  is VaultRoute.Editor -> JSONObject().put("t", "editor").put("id", route.id ?: JSONObject.NULL).toString()
  VaultRoute.Groups -> JSONObject().put("t", "groups").toString()
  VaultRoute.Conflict -> JSONObject().put("t", "conflict").toString()
  is VaultRoute.Large -> JSONObject().put("t", "large").put("id", route.id).toString()
  VaultRoute.ChangePassword -> JSONObject().put("t", "change-password").toString()
  VaultRoute.Crypto -> JSONObject().put("t", "crypto").toString()
  VaultRoute.Diagnostics -> JSONObject().put("t", "diagnostics").toString()
}

internal fun decodeVaultRoute(raw: String): VaultRoute? = runCatching {
  val obj = JSONObject(raw)
  when (obj.optString("t")) {
    "detail" -> VaultRoute.Detail(obj.getString("id"))
    "editor" -> VaultRoute.Editor(if (obj.isNull("id")) null else obj.getString("id"), "")
    "groups" -> VaultRoute.Groups
    "conflict" -> VaultRoute.Conflict
    "large" -> VaultRoute.Large(obj.getString("id"))
    "change-password" -> VaultRoute.ChangePassword
    "crypto" -> VaultRoute.Crypto
    "diagnostics" -> VaultRoute.Diagnostics
    else -> null
  }
}.getOrNull()

private val VaultRouteStackSaver = listSaver<List<VaultRoute>, String>(
  save = { routes -> routes.map(::encodeVaultRoute) },
  restore = { saved -> saved.mapNotNull(::decodeVaultRoute) },
)

internal class VaultListModel(private val vault: OpenVault) : ViewModel() {
  val rows = MutableStateFlow<List<EntryRow>>(emptyList())
  val groups = MutableStateFlow<List<FfiGroup>>(emptyList())
  val query = MutableStateFlow("")
  val filter = MutableStateFlow(EntryFilter.All)
  val groupId = MutableStateFlow<String?>(null)
  val tag = MutableStateFlow<String?>(null)
  val sort = MutableStateFlow(EntrySort.Modified)
  val ascending = MutableStateFlow(false)
  val busy = MutableStateFlow(false)
  val error = MutableStateFlow<String?>(null)
  val totp = MutableStateFlow<Map<String, FfiTotpCode>>(emptyMap())
  private var searchJob: Job? = null

  init { refresh(); viewModelScope.launch { vault.revision.collect { refresh() } } }

  fun refresh() {
    viewModelScope.launch {
      busy.value = true
      error.value = null
      try {
        val text = query.value.trim()
        val next = if (text.isEmpty()) vault.read { it.listEntries(true) }
        else vault.read { it.queryEntries(FfiEntryQuery(text = text, targetPackage = null, targetWebDomain = null, targetWebScheme = null, includeRecycled = true)) }.map { it.summary }
        rows.value = next.map { it.toRow() }
        groups.value = vault.read { it.listGroups() }
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }

  fun search(text: String) {
    query.value = text
    searchJob?.cancel()
    searchJob = viewModelScope.launch {
      delay(180)
      refresh()
    }
  }

  fun refreshTotp(ids: List<String>) {
    if (ids.isEmpty()) { totp.value = emptyMap(); return }
    viewModelScope.launch {
      runCatching {
        val now = System.currentTimeMillis() / 1000
        val map = vault.read { s -> ids.mapNotNull { id -> s.readTotp(id, null)?.let { id to it } }.toMap() }
        totp.value = map
      }
    }
  }

  fun toggleFavorite(row: EntryRow) {
    viewModelScope.launch {
      try {
        vault.edit { s ->
          val tags = if (row.favorite) row.tags.filterNot { it.equals("favorite", true) } else row.tags + "favorite"
          s.upsertEntry(FfiEntryInput(row.id, null, row.title, row.username, row.url, null, row.iconId, tags, null, null, null, null, null))
        }
        refresh()
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun delete(row: EntryRow, permanent: Boolean) {
    viewModelScope.launch {
      try { vault.edit { it.deleteEntry(row.id, permanent) }; refresh() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun restore(row: EntryRow) {
    viewModelScope.launch {
      try { vault.edit { it.restoreEntry(row.id, null) }; refresh() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun emptyRecycle() {
    viewModelScope.launch {
      try { vault.edit { it.emptyRecycleBin() }; refresh() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun groupsList(): List<FfiGroup> = groups.value
}

internal fun FfiEntrySummary.toRow() = EntryRow(
  id, groupId, groupPath, title, username, url, iconId, tags, hasPassword, hasTotp, hasAttachments, expires, expiryTime, isExpired, recycled, createdAt, modifiedAt,
)

internal class DetailModel(private val vault: OpenVault, private val entryId: String) : ViewModel() {
  val detail = MutableStateFlow<FfiEntryDetail?>(null)
  val password = MutableStateFlow<String?>(null)
  val totp = MutableStateFlow<FfiTotpCode?>(null)
  val error = MutableStateFlow<String?>(null)
  val history = MutableStateFlow<FfiHistoryDetail?>(null)
  val preview = MutableStateFlow<Pair<String, ByteArray>?>(null)
  val revealedField = MutableStateFlow<Pair<String, String>?>(null)
  private var hideJob: Job? = null
  private var fieldHideJob: Job? = null

  init { load() }

  fun load() {
    viewModelScope.launch {
      try {
        detail.value = vault.read { it.entryDetail(entryId) }
        totp.value = vault.read { it.readTotp(entryId, null) }
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun revealPassword() {
    viewModelScope.launch {
      try {
        password.value = vault.read { it.readField(entryId, "Password") }
        hideJob?.cancel()
        hideJob = launch { delay(20_000); password.value = null }
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun hidePassword() { hideJob?.cancel(); password.value = null }

  fun revealProtectedField(key: String) {
    viewModelScope.launch {
      try {
        val value = vault.read { it.readField(entryId, key) }
        revealedField.value = key to value
        fieldHideJob?.cancel()
        fieldHideJob = launch { delay(20_000); revealedField.value = null }
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun hideProtectedField() { fieldHideJob?.cancel(); revealedField.value = null }

  fun copy(field: String, label: String) {
    viewModelScope.launch {
      try { vault.copy(vault.read { it.readField(entryId, field) }, label) } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun refreshTotp() {
    viewModelScope.launch { runCatching { totp.value = vault.read { it.readTotp(entryId, null) } } }
  }

  fun loadHistory(index: Int, reveal: Boolean) {
    viewModelScope.launch {
      try { history.value = vault.read { it.readHistory(entryId, index.toUInt(), reveal) } } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun restoreHistory(index: Int, after: () -> Unit) {
    viewModelScope.launch {
      try { vault.edit { it.restoreHistory(entryId, index.toUInt()) }; after(); load() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun deleteHistory(index: Int) {
    viewModelScope.launch {
      try { vault.edit { it.deleteHistory(entryId, index.toUInt()) }; load() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun clearHistory(after: () -> Unit) {
    viewModelScope.launch {
      try { vault.edit { it.clearHistory(entryId) }; after(); load() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun deleteEntry(permanent: Boolean, after: () -> Unit) {
    viewModelScope.launch {
      try { vault.edit { it.deleteEntry(entryId, permanent) }; after() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun restoreEntry(after: () -> Unit) {
    viewModelScope.launch {
      try { vault.edit { it.restoreEntry(entryId, null) }; after() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun loadAttachment(meta: FfiAttachmentMeta) {
    viewModelScope.launch {
      try {
        val bytes = vault.read { s ->
          val out = java.io.ByteArrayOutputStream()
          var offset = 0uL
          while (out.size() < 2 * 1024 * 1024) {
            val chunk = s.readAttachmentChunk(entryId, meta.id, offset, 65_536u)
            if (chunk.data.isEmpty()) break
            out.write(chunk.data)
            offset = chunk.nextOffset ?: break
          }
          out.toByteArray()
        }
        preview.value = meta.name to bytes
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun clearPreview() { preview.value?.let { it.second.fill(0) }; preview.value = null }
}

@Composable
internal fun VaultHome(root: ProfilesViewModel) {
  val current by root.gateway.current.collectAsStateWithLifecycle()
  val start by root.start.collectAsStateWithLifecycle()
  val vault = current
  if (start.source != null) {
    key(start.source) { SourceScreen(root, start.source!!) }
    return
  }
  if (vault == null) {
    UnlockScreen(root, start); return
  }
  key(vault.id) { VaultHomeContent(root, vault) }
}

@Composable
private fun VaultHomeContent(root: ProfilesViewModel, vault: OpenVault) {
  val settings by vault.profiles.settings.collectAsStateWithLifecycle()
  val profiles by vault.profiles.all.collectAsStateWithLifecycle()
  val profile = profiles.first { it.getString("id") == vault.id }
  val listModel = scoped(vault.id) { VaultListModel(vault) }
  val context = LocalContext.current
  var tab by rememberSaveable { mutableStateOf("vault") }
  var stack by rememberSaveable(stateSaver = VaultRouteStackSaver) { mutableStateOf<List<VaultRoute>>(emptyList()) }
  var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
  var toast by remember { mutableStateOf<String?>(null) }
  val rows by listModel.rows.collectAsStateWithLifecycle()
  val groups by listModel.groups.collectAsStateWithLifecycle()
  val query by listModel.query.collectAsStateWithLifecycle()
  var filter by remember { mutableStateOf(EntryFilter.All) }
  var sort by remember { mutableStateOf(EntrySort.Modified) }
  var asc by remember { mutableStateOf(false) }
  var groupId by remember { mutableStateOf<String?>(null) }
  var tag by remember { mutableStateOf<String?>(null) }
  val busy by listModel.busy.collectAsStateWithLifecycle()
  val error by listModel.error.collectAsStateWithLifecycle()
  val totp by listModel.totp.collectAsStateWithLifecycle()
  val visible = remember(rows, filter, groupId, tag, sort, asc) {
    projectEntries(rows, filter, groupId, tag, sort, asc, includeSearchMatches = true)
  }
  LaunchedEffect(vault) { vault.notices.collect { toast = it } }
  LaunchedEffect(Unit) { verifyScreenLock(root, context) }
  BackHandler(enabled = stack.isNotEmpty() || tab != "vault") {
    if (stack.isNotEmpty()) stack = stack.dropLast(1) else tab = "vault"
  }
  val wide = LocalConfiguration.current.screenWidthDp >= 768
  Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
      if (stack.isEmpty()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
          BrandMark(32)
          Text("  ${profile.getString("name")}", Modifier.weight(1f), style = ZvType.title, color = zvColors().text)
          if (busy) Text(tr("同步中…", "Syncing…"), color = zvColors().textMuted, style = ZvType.caption)
          ZvIconButton(ZvIcons.Lock, tr("锁定密码库", "Lock vault"), { root.lock() })
        }
      }
      if (stack.isNotEmpty()) {
        val route = stack.last()
        Box(Modifier.weight(1f).fillMaxWidth()) {
          VaultRouteScreen(
            root, vault, listModel, route,
            onBack = { stack = stack.dropLast(1) },
            onPush = { stack = stack + it },
            onToast = { toast = it },
            onEntrySaved = { id ->
              listModel.refresh()
              stack = stack.dropLast(1) + VaultRoute.Detail(id)
            },
          )
        }
      } else {
        Box(Modifier.weight(1f).fillMaxWidth()) {
        when (tab) {
          "generator" -> GeneratorScreen(root, vault) { stack = stack + VaultRoute.Editor(null, it) }
          "settings" -> SettingsScreen(root, vault, onPush = { stack = stack + it }, onToast = { toast = it })
          else -> if (wide) {
            Row(Modifier.fillMaxSize()) {
              Box(Modifier.weight(0.44f)) {
                VaultListPanel(
                  profile, rows, visible, groups, query, filter, sort, asc, totp, vault.readOnly, busy, error,
                  onQuery = listModel::search, onFilter = { filter = it }, onSort = { sort = when (sort) { EntrySort.Modified -> EntrySort.Title; EntrySort.Title -> EntrySort.Created; EntrySort.Created -> EntrySort.Modified }; asc = !asc },
                  onGroup = { groupId = it; filter = EntryFilter.Group },
                  onTag = { tag = it; filter = EntryFilter.Tag },
                  onSelect = { selectedId = it },
                  onEdit = { stack = stack + VaultRoute.Editor(it) },
                  onDelete = { row, permanent -> listModel.delete(row, permanent) },
                  onRestore = { listModel.restore(it) },
                  onFavorite = { listModel.toggleFavorite(it) },
                  onRefresh = { listModel.refresh() },
                  onCreate = { stack = stack + VaultRoute.Editor() },
                  onGroups = { stack = stack + VaultRoute.Groups },
                  onSettings = { stack = stack + VaultRoute.ChangePassword },
                  onEmptyRecycle = { listModel.emptyRecycle() },
                )
              }
              Box(Modifier.weight(0.56f).background(zvColors().background)) {
                val id = selectedId
                if (id == null) ZvEmpty(tr("选择条目查看详情", "Select an entry"))
                else DetailScreen(vault, id, true, { selectedId = null }, { stack = stack + VaultRoute.Editor(id) }, { stack = stack + VaultRoute.Large(id) }, { stack = stack })
              }
            }
          } else {
            VaultListPanel(
              profile, rows, visible, groups, query, filter, sort, asc, totp, vault.readOnly, busy, error,
              onQuery = listModel::search, onFilter = { filter = it }, onSort = { sort = when (sort) { EntrySort.Modified -> EntrySort.Title; EntrySort.Title -> EntrySort.Created; EntrySort.Created -> EntrySort.Modified }; asc = !asc },
              onGroup = { groupId = it; filter = EntryFilter.Group },
              onTag = { tag = it; filter = EntryFilter.Tag },
              onSelect = { selectedId = it; stack = stack + VaultRoute.Detail(it) },
              onEdit = { stack = stack + VaultRoute.Editor(it) },
              onDelete = { row, permanent -> listModel.delete(row, permanent) },
              onRestore = { listModel.restore(it) },
              onFavorite = { listModel.toggleFavorite(it) },
              onRefresh = { listModel.refresh() },
              onCreate = { stack = stack + VaultRoute.Editor() },
              onGroups = { stack = stack + VaultRoute.Groups },
              onSettings = { stack = stack + VaultRoute.ChangePassword },
              onEmptyRecycle = { listModel.emptyRecycle() },
            )
          }
        }
        }
        TabBar(tab) { tab = it }
      }
    }
    toast?.let { message ->
      Text(message, Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 80.dp).clip(ZvShape.control).background(zvColors().surfaceRaised).padding(12.dp)
        .clickable { toast = null }, color = zvColors().text, style = ZvType.meta)
    }
  }
  LaunchedEffect(visible.map { it.id }) { listModel.refreshTotp(visible.filter { it.hasTotp }.map { it.id }) }
}

private fun verifyScreenLock(root: ProfilesViewModel, context: android.content.Context) {
  // 应用级守卫在 MainApplication/Preferences 中安装；此处只同步当前偏好，避免在重组期间读盘。
  root.gateway.profiles.applyPreferences()
}

@Composable
private fun TabBar(tab: String, onTab: (String) -> Unit) {
  val c = zvColors()
  Row(Modifier.fillMaxWidth().background(c.tabBarBg).navigationBarsPadding()) {
    listOf("vault" to tr("密码库", "Vault"), "generator" to tr("生成器", "Generator"), "settings" to tr("设置", "Settings"))
      .forEach { (key, label) ->
        Column(Modifier.weight(1f).heightIn(min = 56.dp).selectable(selected = tab == key, role = Role.Tab) { onTab(key) }
          .padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
          Icon(if (key == "vault") ZvIcons.Vault else if (key == "generator") ZvIcons.Generator else ZvIcons.Settings,
            null, tint = if (tab == key) c.tabActive else c.tabInactive)
          Text(label, color = if (tab == key) c.tabActive else c.tabInactive, style = ZvType.caption)
        }
      }
  }
}

@Composable
private fun VaultListPanel(
  profile: JSONObject, rowsSource: List<EntryRow>, visible: List<EntryRow>, groups: List<FfiGroup>,
  query: String, filter: EntryFilter, sort: EntrySort, asc: Boolean, totp: Map<String, FfiTotpCode>,
  readOnly: Boolean, busy: Boolean, error: String?,
  onQuery: (String) -> Unit, onFilter: (EntryFilter) -> Unit, onSort: () -> Unit,
  onGroup: (String) -> Unit, onTag: (String) -> Unit, onSelect: (String) -> Unit, onEdit: (String) -> Unit,
  onDelete: (EntryRow, Boolean) -> Unit, onRestore: (EntryRow) -> Unit, onFavorite: (EntryRow) -> Unit,
  onRefresh: () -> Unit, onCreate: () -> Unit, onGroups: () -> Unit, onSettings: () -> Unit, onEmptyRecycle: () -> Unit,
) {
  val c = zvColors()
  Column(Modifier.fillMaxSize()) {
    var search by remember { mutableStateOf(query) }
    if (readOnly) ZvBanner(tr("只读模式已开启，修改操作不可用。", "Read-only mode is on."))
    ZvField(tr("搜索密码库", "Search vault"), search, { search = it; onQuery(it) }, hint = tr("标题、用户名、网址或标签", "Title, username, URL or tag"))
    Chips {
      listOf(EntryFilter.All to tr("全部", "All"), EntryFilter.Favorites to tr("收藏", "Favorites"), EntryFilter.Totp to "2FA",
        EntryFilter.Recycle to tr("回收站", "Trash"), EntryFilter.Expired to tr("已过期", "Expired"), EntryFilter.Attachments to tr("附件", "Files"))
        .forEach { (key, label) -> ZvChip(label, filter == key) { onFilter(key) } }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      ZvChip(if (filter == EntryFilter.Group) tr("分组筛选", "Group") else tr("分组", "Groups"), filter == EntryFilter.Group) { onGroups() }
      ZvChip(when (sort) { EntrySort.Modified -> tr("最近修改", "Modified"); EntrySort.Title -> tr("标题", "Title"); EntrySort.Created -> tr("创建时间", "Created") },
        false) { onSort() }
      Text(if (asc) "↑" else "↓", Modifier.padding(8.dp), color = c.textMuted)
      Spacer(Modifier.weight(1f))
      if (filter == EntryFilter.Recycle) ZvIconButton(ZvIcons.Delete, tr("清空回收站", "Empty trash"), onEmptyRecycle)
      ZvIconButton(ZvIcons.Refresh, tr("刷新", "Refresh"), onRefresh)
    }
    if (error != null) ZvBanner(error, true)
    if (visible.isEmpty()) {
      ZvEmpty(if (query.isNotBlank()) tr("没有匹配的条目", "No matching entries") else tr("还没有条目", "No entries"), tr("创建一条保存账号与密码。", "Create one to store a login."))
      if (!readOnly) ZvButton(tr("新建条目", "New entry"), onCreate)
    } else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 96.dp)) {
      items(visible, key = { it.id }, contentType = { "entry" }) { row ->
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = true, onClick = { onSelect(row.id) })
          .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          EntryAvatar(row.displayTitle, row.isExpired, row.iconId, row.url)
          Column(Modifier.weight(1f)) {
            Text(row.displayTitle, color = c.text, style = ZvType.body, maxLines = 1)
            Text(row.username.ifBlank { row.groupPath }.ifBlank { row.url }, color = c.textMuted, style = ZvType.caption, maxLines = 1)
          }
          if (row.hasTotp) {
            val code = totp[row.id]?.code
            Text(code ?: "2FA", color = if (code != null) c.action else c.textMuted, style = if (code != null) ZvType.password else ZvType.caption)
          }
          if (row.favorite) Icon(ZvIcons.Favorite, tr("已收藏", "Favorite"), tint = c.warning)
        }
      }
    }
    if (!readOnly) {
      ZvIconButton(ZvIcons.Add, tr("新建条目", "New entry"), onCreate)
    }
  }
}

@Composable
internal fun DetailScreen(
  vault: OpenVault, id: String, embedded: Boolean, onBack: () -> Unit, onEdit: () -> Unit, onLarge: () -> Unit, onChanged: () -> Unit,
) {
  val vm = scoped(vault.id, id) { DetailModel(vault, id) }
  val detail by vm.detail.collectAsStateWithLifecycle()
  val password by vm.password.collectAsStateWithLifecycle()
  val totp by vm.totp.collectAsStateWithLifecycle()
  val preview by vm.preview.collectAsStateWithLifecycle()
  val error by vm.error.collectAsStateWithLifecycle()
  val history by vm.history.collectAsStateWithLifecycle()
  val revealedField by vm.revealedField.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val c = zvColors()
  Page(detail?.summary?.title?.ifBlank { "未命名条目" } ?: tr("条目", "Entry"), if (!embedded) onBack else null) {
    error?.let { ZvBanner(it, true) }
    detail?.let { d ->
      Text(d.summary.groupPath, color = c.textMuted, style = ZvType.meta)
      if (!d.summary.username.isNullOrBlank()) ZvRow(tr("用户名", "Username"), d.summary.username, tr("复制", "Copy")) { vm.copy("UserName", "用户名") }
      ZvRow(tr("密码", "Password"), if (password == null) tr("已隐藏，点按显示 20 秒", "Hidden. Tap to show for 20 seconds") else tr("已显示", "Visible")) { vm.revealPassword() }
      password?.let { Text(it, color = c.syntaxLetter, style = ZvType.password) }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ZvButton(tr("复制密码", "Copy password"), { vm.copy("Password", "密码") }, Modifier.weight(1f), secondary = true)
        ZvButton(tr("全屏大字", "Large text"), onLarge, Modifier.weight(1f), secondary = true)
      }
      if (d.summary.url.isNotBlank()) ZvRow("URL", d.summary.url, tr("打开", "Open")) { openUrl(context, d.summary.url) }
      if (d.summary.hasTotp) {
        ZvRow("2FA", totp?.let { "${it.code} · ${it.remainingSeconds}s" } ?: tr("读取中", "Loading")) { vm.refreshTotp() }
      }
      if (d.notes.isNotBlank()) {
        ZvRow(tr("备注", "Notes"), null, tr("复制", "Copy")) { vault.copy(d.notes, "备注") }
        Text(d.notes, color = c.textSecondary, style = ZvType.meta)
      }
      d.customFields.filterNot { it.key.startsWith("otp", true) || it.key.equals("TOTP", true) }.forEach { field ->
        val fieldValue = field.value
        if (fieldValue != null) ZvRow(field.key, fieldValue, tr("复制", "Copy")) { vault.copy(fieldValue, field.key) }
        else if (revealedField?.first == field.key) {
          val revealed = revealedField!!.second
          ZvRow(field.key, revealed, tr("隐藏", "Hide")) { vm.hideProtectedField() }
          Text(revealed, color = c.syntaxLetter, style = ZvType.password)
          ZvButton(tr("复制受保护字段", "Copy protected field"), { vault.copy(revealed, field.key) }, secondary = true)
        } else ZvRow(field.key, tr("受保护字段（显示 20 秒）", "Protected field (shown for 20 seconds)"), tr("显示", "Show")) {
          vm.revealProtectedField(field.key)
        }
      }
      if (d.attachments.isNotEmpty()) {
        Text(tr("附件", "Attachments"), color = c.textSecondary, style = ZvType.section)
        d.attachments.forEach { meta -> ZvRow(meta.name, "${meta.size} B", tr("预览", "Preview")) { vm.loadAttachment(meta) } }
      }
      preview?.let { (name, bytes) ->
        ZvCard {
          Text(name, style = ZvType.section, color = c.text)
          if (bytes.isNotEmpty() && bytes.all { it.toInt().let { v -> v in 32..126 || v == 10 || v == 13 || v == 9 } }) {
            Text(String(bytes, Charsets.UTF_8), color = c.textSecondary, style = ZvType.password)
          } else Text(tr("二进制附件 ${bytes.size} 字节（仅内存预览）", "Binary attachment ${bytes.size} bytes (memory preview)"), color = c.textSecondary)
          ZvButton(tr("关闭预览", "Close preview"), { vm.clearPreview() }, secondary = true)
        }
      }
      if (d.history.isNotEmpty()) {
        Text(tr("历史版本", "History"), color = c.textSecondary, style = ZvType.section)
        d.history.forEach { item ->
          ZvRow("${item.title} · ${item.modifiedAt ?: ""}", null, tr("查看", "View")) { vm.loadHistory(item.index.toInt(), false) }
        }
        history?.let { h ->
          ZvCard {
            Text(h.title, style = ZvType.section, color = c.text)
            Text(if (h.password.isBlank()) tr("密码已隐藏", "Password hidden") else tr("已显示历史密码", "Historical password visible"), color = c.textMuted, style = ZvType.meta)
            if (h.password.isBlank()) ZvButton(tr("显示历史密码", "Show history password"), { vm.loadHistory(h.index.toInt(), true) }, secondary = true)
            else {
              PasswordGlyphs(h.password, false)
              ZvButton(tr("复制历史密码", "Copy history password"), { vault.copy(h.password, "历史密码") }, secondary = true)
            }
            ZvButton(tr("恢复此版本", "Restore version"), { vm.restoreHistory(h.index.toInt()) { onChanged() } })
            ZvButton(tr("删除此版本", "Delete version"), { vm.deleteHistory(h.index.toInt()) }, danger = true, secondary = true)
          }
        }
        ZvButton(tr("清空历史", "Clear history"), { vm.clearHistory { onChanged() } }, secondary = true)
      }
      if (d.summary.recycled) ZvButton(tr("恢复到根分组", "Restore to root"), { vm.restoreEntry { onChanged(); onBack() } })
      else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          ZvButton(tr("编辑", "Edit"), onEdit, Modifier.weight(1f))
          ZvButton(tr("移入回收站", "Move to trash"), { vm.deleteEntry(false) { onChanged(); onBack() } }, Modifier.weight(1f), secondary = true)
        }
        ZvButton(tr("永久删除", "Delete permanently"), { vm.deleteEntry(true) { onChanged(); onBack() } }, danger = true, secondary = true)
      }
    }
  }
}

private fun openUrl(context: Context, url: String) {
  val uri = Uri.parse(url.trim())
  val scheme = uri.scheme?.lowercase(Locale.ROOT)
  if (scheme != "https" && scheme != "http") return
  runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
}

@Composable
internal fun LargeScreen(vault: OpenVault, id: String, onClose: () -> Unit) {
  val vm = scoped(vault.id, id) { DetailModel(vault, id) }
  val password by vm.password.collectAsStateWithLifecycle()
  LaunchedEffect(id) { vm.revealPassword() }
  var remaining by remember { mutableIntStateOf(30) }
  LaunchedEffect(Unit) { while (remaining > 0) { delay(1000); remaining-- } ; onClose() }
  Page(tr("大字密码", "Large password"), onClose) {
    Text(tr("将在 ${remaining} 秒后关闭", "Closes in ${remaining}s"), color = zvColors().textMuted)
    password?.let { Text(it, color = zvColors().syntaxLetter, style = ZvType.password.copy(fontSize = ZvType.password.fontSize * 1.5f)) }
    ZvButton(tr("复制密码", "Copy password"), { vm.copy("Password", "密码") }, secondary = true)
  }
}
