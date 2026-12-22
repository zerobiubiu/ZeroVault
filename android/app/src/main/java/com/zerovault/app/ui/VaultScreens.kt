package com.zerovault.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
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
internal fun VaultHomeContent(root: ProfilesViewModel, vault: OpenVault) {
  val settings by vault.profiles.settings.collectAsStateWithLifecycle()
  val profiles by vault.profiles.all.collectAsStateWithLifecycle()
  val profile = profiles.first { it.getString("id") == vault.id }
  val listModel = scoped(vault.id) { VaultListModel(vault) }
  val context = LocalContext.current
  val chrome = rememberScrollChromeState()
  val haptics = rememberZvHaptics()
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  val searchFocus = remember { FocusRequester() }
  var tab by rememberSaveable { mutableStateOf("vault") }
  var stack by rememberSaveable(stateSaver = VaultRouteStackSaver) { mutableStateOf<List<VaultRoute>>(emptyList()) }
  var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
  var toast by remember { mutableStateOf<String?>(null) }
  var searchActive by rememberSaveable { mutableStateOf(false) }
  var showSortSheet by remember { mutableStateOf(false) }
  var showFilterSheet by remember { mutableStateOf(false) }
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
  fun openSearch(fromPull: Boolean = false) {
    if (!searchActive) searchActive = true
    chrome.forceShowHeader()
    if (fromPull) haptics.confirm()
  }
  fun closeSearch() {
    if (!searchActive && listModel.query.value.isEmpty()) return
    searchActive = false
    listModel.search("")
    focusManager.clearFocus()
    keyboard?.hide()
    haptics.tick()
  }
  LaunchedEffect(vault) { vault.notices.collect { toast = it } }
  LaunchedEffect(toast) {
    val current = toast ?: return@LaunchedEffect
    delay(2400)
    if (toast == current) toast = null
  }
  LaunchedEffect(tab, stack.size) {
    toast = null
    showSortSheet = false
    showFilterSheet = false
    if (tab != "vault" && searchActive) {
      searchActive = false
      listModel.search("")
      focusManager.clearFocus()
      keyboard?.hide()
    }
    chrome.reset(showHeader = tab == "vault" && stack.isEmpty())
  }
  LaunchedEffect(tab, stack.isEmpty(), searchActive) {
    chrome.updateScrollResponsive(stack.isEmpty())
    chrome.updateHeaderCollapseEnabled(tab == "vault" && stack.isEmpty() && !searchActive)
    chrome.setPullDownHandler(
      if (tab == "vault" && stack.isEmpty() && !searchActive) {
        { openSearch(fromPull = true) }
      } else null,
    )
    if (searchActive) chrome.forceShowHeader()
  }
  LaunchedEffect(searchActive) {
    if (searchActive) {
      delay(140)
      runCatching { searchFocus.requestFocus() }
      keyboard?.show()
    } else {
      focusManager.clearFocus()
      keyboard?.hide()
    }
  }
  LaunchedEffect(Unit) { verifyScreenLock(root, context) }
  BackHandler(enabled = searchActive || stack.isNotEmpty() || tab != "vault") {
    when {
      searchActive -> closeSearch()
      stack.isNotEmpty() -> stack = stack.dropLast(1)
      else -> tab = "vault"
    }
  }
  val wide = LocalConfiguration.current.screenWidthDp >= 768
  val reduceMotion = LocalReduceMotion.current
  val dockVisible = stack.isEmpty() && chrome.dockVisible
  val dockOffset by animateDpAsState(
    targetValue = if (dockVisible) 0.dp else 170.dp,
    animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.86f, stiffness = 360f),
    label = "dockOffset",
  )
  Box(Modifier.fillMaxSize().nestedScroll(chrome.nestedScrollConnection)) {
    Column(Modifier.fillMaxSize()) {
      AnimatedVisibility(
        visible = tab == "vault" && stack.isEmpty() && (chrome.headerVisible || searchActive),
        enter = if (reduceMotion) fadeIn(tween(140)) else expandVertically(animationSpec = spring(dampingRatio = 0.86f, stiffness = 420f)) + fadeIn(tween(200)),
        exit = if (reduceMotion) fadeOut(tween(100)) else shrinkVertically(animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f)) + fadeOut(tween(140)),
      ) {
        HomeHeader(
          profile = profile, busy = busy, searchActive = searchActive, query = query,
          onQuery = listModel::search, onSearchOpen = { openSearch() }, onSearchClose = { closeSearch() },
          onLock = { root.lock() }, searchFocus = searchFocus,
        )
      }
      Box(Modifier.weight(1f).fillMaxWidth()) {
        AnimatedContent(
          targetState = stack,
          contentKey = { it.lastOrNull() ?: "__home__" },
          transitionSpec = { routeTransition(initialState, targetState, reduceMotion) },
          modifier = Modifier.fillMaxSize(),
          label = "vaultRouteStack",
        ) { currentStack ->
          if (currentStack.isNotEmpty()) {
            val route = currentStack.last()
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
          } else {
            AnimatedContent(
              targetState = tab,
              transitionSpec = { tabTransition(initialState, targetState, reduceMotion) },
              modifier = Modifier.fillMaxSize(),
              label = "vaultTabContent",
            ) { currentTab ->
              when (currentTab) {
                "generator" -> GeneratorScreen(root, vault) { stack = stack + VaultRoute.Editor(null, it) }
                "settings" -> SettingsScreen(root, vault, onPush = { stack = stack + it }, onToast = { toast = it })
                else -> if (wide) {
                  Row(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(0.44f)) {
                      VaultListPanel(
                        visible, query, filter, sort, asc, totp, vault.readOnly, error, dockVisible && !searchActive,
                        onQuery = listModel::search, onFilterClick = { showFilterSheet = true }, onSortClick = { showSortSheet = true },
                        onSelect = { selectedId = it },
                        onRefresh = { listModel.refresh() },
                        onCreate = { stack = stack + VaultRoute.Editor() },
                        onGroups = { stack = stack + VaultRoute.Groups },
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
                    visible, query, filter, sort, asc, totp, vault.readOnly, error, dockVisible && !searchActive,
                    onQuery = listModel::search, onFilterClick = { showFilterSheet = true }, onSortClick = { showSortSheet = true },
                    onSelect = { selectedId = it; stack = stack + VaultRoute.Detail(it) },
                    onRefresh = { listModel.refresh() },
                    onCreate = { stack = stack + VaultRoute.Editor() },
                    onGroups = { stack = stack + VaultRoute.Groups },
                    onEmptyRecycle = { listModel.emptyRecycle() },
                  )
                }
              }
            }
          }
        }
      }
    }
    TabBar(
      tab = tab,
      onTab = { next ->
        if (next != tab) {
          tab = next
          chrome.reset(showHeader = next == "vault")
        }
      },
      visible = dockVisible,
      offsetY = dockOffset,
      modifier = Modifier.align(Alignment.BottomCenter),
    )
    toast?.let { message ->
      val c = zvColors()
      Box(
        Modifier.align(Alignment.BottomCenter).zIndex(11f).fillMaxWidth()
          .padding(start = 16.dp, end = 16.dp, bottom = 116.dp)
          .shadow(ZvElevation.md, ZvShape.card, clip = false).clip(ZvShape.card).background(c.surfaceRaised)
          .then(if (c.isDark) Modifier.border(1.dp, c.borderSubtle, ZvShape.card) else Modifier)
          .clickable {
            haptics.tick()
            toast = null
          }.padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(message, color = c.text, style = ZvType.meta)
      }
    }
    if (showFilterSheet) {
      ZvSheet(tr("筛选分类", "Filter category"), { showFilterSheet = false }) {
        ZvSectionTitle(tr("分类", "Category"))
        ChipsWrap {
          entryFilterOptions().forEach { (key, label) ->
            ZvChip(label, filter == key, horizontalPadding = 12.dp) {
              filter = key
              showFilterSheet = false
            }
          }
        }
        ZvButton(tr("关闭", "Close"), { showFilterSheet = false }, secondary = true)
      }
    }
    if (showSortSheet) {
      ZvSheet(tr("排序方式", "Sort by"), { showSortSheet = false }) {
        ZvSectionTitle(tr("排序字段", "Sort field"))
        ChipsWrap {
          listOf(
            EntrySort.Modified to tr("最近修改", "Modified"),
            EntrySort.Title to tr("标题", "Title"),
            EntrySort.Created to tr("创建时间", "Created"),
          ).forEach { (key, label) ->
            ZvChip(label, sort == key, horizontalPadding = 12.dp) { sort = key }
          }
        }
        ZvSectionTitle(tr("排序方向", "Order"))
        ChipsWrap {
          listOf(
            false to tr("降序", "Descending"),
            true to tr("升序", "Ascending"),
          ).forEach { (value, label) ->
            ZvChip(label, asc == value, horizontalPadding = 12.dp) { asc = value }
          }
        }
        ZvButton(tr("完成", "Done"), { showSortSheet = false }, icon = ZvIcons.Check)
      }
    }
  }
  LaunchedEffect(visible.map { it.id }) { listModel.refreshTotp(visible.filter { it.hasTotp }.map { it.id }) }
}

private fun verifyScreenLock(root: ProfilesViewModel, context: android.content.Context) {
  // 应用级守卫在 MainApplication/Preferences 中安装；此处只同步当前偏好，避免在重组期间读盘。
  root.gateway.profiles.applyPreferences()
}

private fun routeTransition(initial: List<VaultRoute>, target: List<VaultRoute>, reduceMotion: Boolean): ContentTransform {
  if (reduceMotion) return fadeIn(tween(140)) togetherWith fadeOut(tween(100))
  val forward = target.size >= initial.size
  return if (forward) {
    (slideInHorizontally(animationSpec = tween(280, easing = FastOutSlowInEasing)) { it / 4 } + fadeIn(tween(220))) togetherWith
      (slideOutHorizontally(animationSpec = tween(200, easing = FastOutSlowInEasing)) { -it / 8 } + fadeOut(tween(140)))
  } else {
    (slideInHorizontally(animationSpec = tween(260, easing = FastOutSlowInEasing)) { -it / 8 } + fadeIn(tween(200))) togetherWith
      (slideOutHorizontally(animationSpec = tween(240, easing = FastOutSlowInEasing)) { it / 4 } + fadeOut(tween(160)))
  }
}

private fun tabTransition(initial: String, target: String, reduceMotion: Boolean): ContentTransform {
  if (reduceMotion) return fadeIn(tween(140)) togetherWith fadeOut(tween(100))
  val order = listOf("vault", "generator", "settings")
  val forward = order.indexOf(target).coerceAtLeast(0) >= order.indexOf(initial).coerceAtLeast(0)
  return if (forward) {
    (slideInHorizontally(animationSpec = tween(280, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(220))) togetherWith
      (slideOutHorizontally(animationSpec = tween(180, easing = FastOutSlowInEasing)) { -it / 5 } + fadeOut(tween(140)))
  } else {
    (slideInHorizontally(animationSpec = tween(280, easing = FastOutSlowInEasing)) { -it / 5 } + fadeIn(tween(220))) togetherWith
      (slideOutHorizontally(animationSpec = tween(180, easing = FastOutSlowInEasing)) { it / 5 } + fadeOut(tween(140)))
  }
}

@Composable
private fun HomeHeader(
  profile: JSONObject,
  busy: Boolean,
  searchActive: Boolean,
  query: String,
  onQuery: (String) -> Unit,
  onSearchOpen: () -> Unit,
  onSearchClose: () -> Unit,
  onLock: () -> Unit,
  searchFocus: FocusRequester,
) {
  val c = zvColors()
  val reduceMotion = LocalReduceMotion.current
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(searchActive) {
    if (searchActive) {
      delay(140)
      runCatching { searchFocus.requestFocus() }
      keyboard?.show()
    } else {
      focusManager.clearFocus()
      keyboard?.hide()
    }
  }
  Row(
    Modifier.fillMaxWidth().heightIn(min = 68.dp)
      .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    AnimatedContent(
      targetState = searchActive,
      transitionSpec = {
        if (reduceMotion) {
          fadeIn(tween(140)) togetherWith fadeOut(tween(100))
        } else if (targetState) {
          (fadeIn(tween(220)) + slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it / 3 }) togetherWith fadeOut(tween(120))
        } else {
          (fadeIn(tween(200)) + slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { -it / 4 }) togetherWith fadeOut(tween(120))
        }
      },
      modifier = Modifier.weight(1f),
      label = "homeHeader",
    ) { active ->
      if (active) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          ZvField(
            label = "", value = query, onValue = onQuery, showLabel = false,
            hint = tr("搜索密码库", "Search vault"),
            leadingIcon = ZvIcons.Search,
            textModifier = Modifier.focusRequester(searchFocus),
            modifier = Modifier.weight(1f),
            suffix = {
              Box(
                Modifier.size(48.dp).clip(CircleShape)
                  .clickable(role = Role.Button, onClickLabel = tr("关闭搜索", "Close search")) { onSearchClose() },
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  ZvIcons.Close, contentDescription = tr("关闭搜索", "Close search"),
                  tint = c.textSecondary, modifier = Modifier.size(20.dp),
                )
              }
            },
          )
        }
      } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          BrandMark(38)
          Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(profile.getString("name"), style = ZvType.title, color = c.text, maxLines = 1)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
              Icon(
                if (profile.has("webdav")) ZvIcons.Cloud else ZvIcons.Folder, null,
                tint = c.textMuted, modifier = Modifier.size(14.dp),
              )
              Text(
                if (profile.has("webdav")) tr("WebDAV · 已解锁", "WebDAV · Unlocked") else tr("本地密码库 · 已解锁", "Local vault · Unlocked"),
                color = c.textMuted, style = ZvType.caption,
              )
            }
          }
          if (busy) ZvBadge(tr("同步中…", "Syncing…"), icon = ZvIcons.Sync)
          ZvIconButton(ZvIcons.Search, tr("搜索", "Search"), { onSearchOpen() })
        }
      }
    }
    ZvIconButton(ZvIcons.Lock, tr("锁定密码库", "Lock vault"), { onLock() })
  }
}

@Composable
private fun TabBar(
  tab: String,
  onTab: (String) -> Unit,
  visible: Boolean,
  offsetY: Dp,
  modifier: Modifier = Modifier,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val reduceMotion = LocalReduceMotion.current
  val tabs = listOf(
    Triple("vault", tr("密码库", "Vault"), ZvIcons.TabVault),
    Triple("generator", tr("生成器", "Generator"), ZvIcons.TabGenerator),
    Triple("settings", tr("设置", "Settings"), ZvIcons.Settings),
  )
  val count = tabs.size
  val selectedIndex = tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0)
  var dragIndex by remember { mutableStateOf<Int?>(null) }
  val highlighted = dragIndex ?: selectedIndex
  val latestOnTab by rememberUpdatedState(onTab)
  val latestTab by rememberUpdatedState(tab)
  val latestTabs by rememberUpdatedState(tabs)
  Box(
    modifier.fillMaxWidth().offset(y = offsetY).zIndex(10f)
      .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 10.dp),
    contentAlignment = Alignment.Center,
  ) {
    BoxWithConstraints(
      Modifier.widthIn(max = 520.dp).fillMaxWidth().height(64.dp)
        .then(if (c.isDark) Modifier else Modifier.shadow(ZvElevation.md, ZvShape.pill, clip = false))
        .clip(ZvShape.pill).background(c.tabBarBg)
        .then(if (c.isDark) Modifier.border(1.dp, c.borderSubtle, ZvShape.pill) else Modifier)
        .padding(6.dp)
        .then(if (visible) Modifier else Modifier.clearAndSetSemantics {}),
    ) {
      val gap = 4.dp
      val cellWidth = ((maxWidth - gap * (count - 1)) / count).coerceAtLeast(0.dp)
      val indicatorOffset by animateDpAsState(
        targetValue = (cellWidth + gap) * highlighted,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.82f, stiffness = 480f),
        label = "dockIndicator",
      )
      Box(
        Modifier.offset(x = indicatorOffset).width(cellWidth).fillMaxHeight().clip(ZvShape.pill)
          .background(c.actionSubtle),
      )
      Row(
        Modifier.matchParentSize().pointerInput(count, visible) {
          if (!visible) return@pointerInput
          val gapPx = gap.toPx()
          val cellPx = ((size.width - gapPx * (count - 1)) / count).coerceAtLeast(1f)
          fun indexAt(x: Float): Int = ((x + gapPx) / (cellPx + gapPx)).toInt().coerceIn(0, count - 1)
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var target = indexAt(down.position.x)
            dragIndex = target
            haptics.select()
            down.consume()
            drag(down.id) { change ->
              val next = indexAt(change.position.x)
              if (next != target) {
                target = next
                dragIndex = next
                haptics.select()
              }
              change.consume()
            }
            dragIndex = null
            val targetId = latestTabs[target.coerceIn(0, count - 1)].first
            if (targetId != latestTab) {
              haptics.confirm()
              latestOnTab(targetId)
            }
          }
        },
        horizontalArrangement = Arrangement.spacedBy(gap),
      ) {
        tabs.forEachIndexed { index, (key, label, icon) ->
          val active = index == selectedIndex
          val highlightedItem = index == highlighted
          val fg by animateColorAsState(
            if (highlightedItem) c.tabActive else c.tabInactive,
            animationSpec = if (reduceMotion) snap() else tween(140),
            label = "dockItemColor",
          )
          Row(
            Modifier.weight(1f).fillMaxHeight().clip(ZvShape.pill)
              .semantics(mergeDescendants = true) {
                role = Role.Tab
                this.selected = active
                onClick(label = label) {
                  if (key != latestTab) {
                    haptics.select()
                    latestOnTab(key)
                  }
                  true
                }
              },
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(6.dp))
            Text(
              label, color = fg,
              style = if (highlightedItem) ZvType.label else ZvType.meta, maxLines = 1,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun emptyStateCopy(filter: EntryFilter, query: String): Pair<String, String> = when {
  query.isNotBlank() -> tr("没有匹配的条目", "No matching entries") to tr("换一个关键词，或清除搜索。", "Try another keyword or clear the search.")
  filter == EntryFilter.Recycle -> tr("回收站为空", "Trash is empty") to tr("被删除的条目会保留在这里。", "Deleted entries stay here.")
  filter == EntryFilter.Favorites -> tr("还没有收藏", "No favorites yet") to tr("在条目详情中点击星标即可收藏。", "Star an entry to keep it here.")
  filter == EntryFilter.Totp -> tr("还没有 2FA 条目", "No 2FA entries") to tr("添加 TOTP 验证器后会显示在这里。", "Add a TOTP secret to see codes here.")
  filter == EntryFilter.Expired -> tr("没有过期条目", "No expired entries") to tr("过期提醒会显示在这里。", "Expired entries will appear here.")
  filter == EntryFilter.Attachments -> tr("还没有附件", "No attachments") to tr("为条目添加附件后会显示在这里。", "Add a file to an entry to see it here.")
  else -> tr("还没有条目", "No entries") to tr("创建一条保存账号与密码。", "Create one to store a login.")
}

@Composable
private fun entryFilterOptions(): List<Pair<EntryFilter, String>> = listOf(
  EntryFilter.All to tr("全部", "All"),
  EntryFilter.Favorites to tr("收藏", "Favorites"),
  EntryFilter.Totp to "2FA",
  EntryFilter.Recycle to tr("回收站", "Trash"),
  EntryFilter.Expired to tr("已过期", "Expired"),
  EntryFilter.Attachments to tr("附件", "Files"),
)

private fun emptyStateIcon(filter: EntryFilter, query: String): ImageVector = when {
  query.isNotBlank() -> ZvIcons.Search
  filter == EntryFilter.Recycle -> ZvIcons.Delete
  filter == EntryFilter.Favorites -> ZvIcons.StarOutline
  filter == EntryFilter.Totp || filter == EntryFilter.Expired -> ZvIcons.Timer
  filter == EntryFilter.Attachments -> ZvIcons.File
  else -> ZvIcons.Vault
}

@Composable
private fun entryFilterLabel(filter: EntryFilter): String =
  entryFilterOptions().firstOrNull { it.first == filter }?.second ?: tr("全部", "All")

@Composable
private fun sortPillLabel(sort: EntrySort): String = when (sort) {
  EntrySort.Modified -> tr("最近", "Recent")
  EntrySort.Title -> tr("标题", "Title")
  EntrySort.Created -> tr("创建", "Created")
}

@Composable
private fun ToolbarPill(
  label: String,
  onClick: () -> Unit,
  onClickLabel: String,
  leadingIcon: ImageVector? = null,
  trailingIcon: ImageVector? = null,
  highlighted: Boolean = false,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val fg = if (highlighted) c.actionSubtleText else c.text
  val iconTint = if (highlighted) c.actionSubtleText else c.textSecondary
  Box(
    Modifier.defaultMinSize(minHeight = 48.dp).clip(ZvShape.pill)
      .clickable(role = Role.Button, onClickLabel = onClickLabel) {
        haptics.tick()
        onClick()
      },
    contentAlignment = Alignment.Center,
  ) {
    Row(
      Modifier.height(40.dp).clip(ZvShape.pill)
        .background(if (highlighted) c.actionSubtle else c.surface)
        .border(1.dp, if (highlighted) c.actionSubtle else c.borderSubtle, ZvShape.pill)
        .padding(horizontal = 8.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      if (leadingIcon != null) Icon(leadingIcon, null, tint = iconTint, modifier = Modifier.size(18.dp))
      Text(label, color = fg, style = ZvType.meta, maxLines = 1)
      if (trailingIcon != null) Icon(trailingIcon, null, tint = iconTint, modifier = Modifier.size(16.dp))
    }
  }
}

@Composable
private fun HideableFab(
  visible: Boolean,
  reduceMotion: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val hiddenModifier = if (visible) Modifier else Modifier.clearAndSetSemantics {}
  AnimatedVisibility(
    visible = visible,
    modifier = modifier,
    enter = if (reduceMotion) {
      fadeIn(tween(100))
    } else {
      fadeIn(tween(140)) + scaleIn(
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        initialScale = 0.55f,
        transformOrigin = TransformOrigin(1f, 1f),
      )
    },
    exit = if (reduceMotion) {
      fadeOut(tween(80))
    } else {
      fadeOut(tween(100)) + scaleOut(
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 520f),
        targetScale = 0.55f,
        transformOrigin = TransformOrigin(1f, 1f),
      )
    },
  ) {
    ZvFab(tr("新建", "New"), { if (visible) onClick() }, modifier = hiddenModifier)
  }
}

@Composable
private fun VaultListPanel(
  visible: List<EntryRow>, query: String, filter: EntryFilter, sort: EntrySort, asc: Boolean, totp: Map<String, FfiTotpCode>,
  readOnly: Boolean, error: String?, showFab: Boolean,
  onQuery: (String) -> Unit, onFilterClick: () -> Unit, onSortClick: () -> Unit,
  onSelect: (String) -> Unit, onRefresh: () -> Unit, onCreate: () -> Unit, onGroups: () -> Unit, onEmptyRecycle: () -> Unit,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val reduceMotion = LocalReduceMotion.current
  val listState = rememberLazyListState()
  LaunchedEffect(query, filter, sort, asc) {
    if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
      listState.scrollToItem(0)
    }
  }
  Column(Modifier.fillMaxSize()) {
    if (readOnly) Box(Modifier.padding(horizontal = 16.dp)) { ZvBanner(tr("只读模式已开启，修改操作不可用。", "Read-only mode is on.")) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
      BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val fullRow = maxWidth >= 380.dp && fontScale <= 1.05f
        val gap = 4.dp
        Row(
          Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
          ToolbarPill(
            leadingIcon = if (fullRow) ZvIcons.Filter else null,
            label = entryFilterLabel(filter),
            trailingIcon = ZvIcons.ArrowDown,
            onClick = onFilterClick,
            onClickLabel = tr("筛选分类", "Filter category"),
            highlighted = filter != EntryFilter.All,
          )
          ZvIconButton(ZvIcons.Folder, tr("分组管理", "Groups"), onGroups)
          ToolbarPill(
            leadingIcon = if (fullRow) ZvIcons.Sort else null,
            label = sortPillLabel(sort),
            trailingIcon = if (asc) ZvIcons.ArrowUp else ZvIcons.ArrowDown,
            onClick = onSortClick,
            onClickLabel = tr("排序方式", "Sort by"),
            highlighted = sort != EntrySort.Modified || asc,
          )
          Spacer(Modifier.weight(1f))
          if (filter == EntryFilter.Recycle) ZvIconButton(ZvIcons.Delete, tr("清空回收站", "Empty trash"), onEmptyRecycle)
          ZvIconButton(ZvIcons.Refresh, tr("刷新", "Refresh"), onRefresh)
        }
      }
    }
    if (error != null) Box(Modifier.padding(horizontal = 16.dp)) { ZvBanner(error, true) }
    Box(Modifier.weight(1f).fillMaxWidth()) {
      LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (visible.isEmpty()) {
          item(key = "empty", contentType = "empty") {
            Column(
              Modifier.fillParentMaxSize().padding(horizontal = 8.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              val (emptyTitle, emptyBody) = emptyStateCopy(filter, query)
              ZvEmpty(emptyTitle, emptyBody, icon = emptyStateIcon(filter, query))
              if (query.isNotBlank()) ZvButton(tr("清除搜索", "Clear search"), { onQuery("") }, secondary = true)
              else if (filter == EntryFilter.All && !readOnly) ZvButton(tr("新建条目", "New entry"), onCreate)
            }
          }
        } else {
          items(visible, key = { it.id }, contentType = { "entry" }) { row ->
            Row(
              Modifier.fillMaxWidth().heightIn(min = 68.dp).zvCardSurface(c, ZvShape.card, ZvElevation.xs)
                .clickable(enabled = true, onClick = {
                  haptics.tick()
                  onSelect(row.id)
                })
                .padding(horizontal = 16.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              EntryAvatar(row.displayTitle, row.isExpired, row.iconId, row.url)
              Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.displayTitle, color = c.text, style = ZvType.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                  row.username.ifBlank { row.groupPath }.ifBlank { row.url }, color = c.textMuted,
                  style = ZvType.caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
              }
              if (row.hasTotp) {
                val code = totp[row.id]?.code
                ZvBadge(
                  code ?: "2FA",
                  container = if (code != null) c.actionSubtle else c.surfaceNested,
                  content = if (code != null) c.actionSubtleText else c.textMuted,
                )
              }
              if (row.favorite) Icon(ZvIcons.Favorite, tr("已收藏", "Favorite"), tint = c.warning, modifier = Modifier.size(20.dp))
            }
          }
        }
      }
      Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(44.dp)
          .background(Brush.verticalGradient(listOf(Color.Transparent, c.background.copy(alpha = 0.92f), c.background))),
      )
      HideableFab(
        visible = showFab && !readOnly && visible.isNotEmpty(),
        reduceMotion = reduceMotion,
        onClick = onCreate,
        modifier = Modifier.align(Alignment.BottomEnd).padding(start = 16.dp, end = 16.dp, bottom = 118.dp),
      )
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
      val hasBadges = d.summary.groupPath.isNotBlank() || d.summary.recycled || d.summary.isExpired
      if (hasBadges) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          if (d.summary.groupPath.isNotBlank()) ZvBadge(d.summary.groupPath, icon = ZvIcons.Folder)
          if (d.summary.recycled) ZvBadge(tr("回收站", "Trash"), container = c.warningSubtle, content = c.warningSubtleText)
          if (d.summary.isExpired) ZvBadge(tr("已过期", "Expired"), container = c.dangerSubtle, content = c.dangerSubtleText)
        }
      }
      if (d.summary.tags.isNotEmpty()) {
        ChipsWrap { d.summary.tags.forEach { tag -> ZvBadge("#$tag") } }
      }
      ZvCard(spacing = 0.dp) {
        if (!d.summary.username.isNullOrBlank()) {
          ZvRow(tr("用户名", "Username"), d.summary.username, tr("复制", "Copy"), icon = ZvIcons.Person) { vm.copy("UserName", "用户名") }
          ZvDivider()
        }
        ZvRow(
          tr("密码", "Password"),
          if (password == null) tr("已隐藏，点按显示 20 秒", "Hidden. Tap to show for 20 seconds") else tr("已显示", "Visible"),
          if (password == null) tr("显示", "Show") else tr("隐藏", "Hide"),
          icon = ZvIcons.Key,
        ) { if (password == null) vm.revealPassword() else vm.hidePassword() }
        password?.let {
          Text(
            it, color = c.syntaxLetter,
            style = ZvType.password.copy(fontSize = ZvFontSize.lg, lineHeight = ZvFontSize.lg * 1.5f),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp).horizontalScroll(rememberScrollState()),
          )
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          ZvButton(tr("复制密码", "Copy password"), { vm.copy("Password", "密码") }, Modifier.weight(1f), secondary = true, icon = ZvIcons.Copy)
          ZvButton(tr("全屏大字", "Large text"), onLarge, Modifier.weight(1f), secondary = true, icon = ZvIcons.Password)
        }
      }
      val extraFields = d.customFields.filterNot { it.key.startsWith("otp", true) || it.key.equals("TOTP", true) }
      val hasInfo = d.summary.url.isNotBlank() || d.summary.hasTotp || d.notes.isNotBlank() || extraFields.isNotEmpty() || d.attachments.isNotEmpty()
      if (hasInfo) {
        ZvCard(spacing = 0.dp) {
          val afterUrl = d.summary.hasTotp || d.notes.isNotBlank() || extraFields.isNotEmpty() || d.attachments.isNotEmpty()
          val afterTotp = d.notes.isNotBlank() || extraFields.isNotEmpty() || d.attachments.isNotEmpty()
          val afterNotes = extraFields.isNotEmpty() || d.attachments.isNotEmpty()
          if (d.summary.url.isNotBlank()) {
            ZvRow(tr("网址", "URL"), d.summary.url, tr("打开", "Open"), icon = ZvIcons.Link) { openUrl(context, d.summary.url) }
            if (afterUrl) ZvDivider()
          }
          if (d.summary.hasTotp) {
            ZvRow("2FA", totp?.let { "${it.code} · ${it.remainingSeconds}s" } ?: tr("读取中", "Loading"), null, showChevron = false, icon = ZvIcons.Timer) { vm.refreshTotp() }
            if (afterTotp) ZvDivider()
          }
          if (d.notes.isNotBlank()) {
            ZvRow(tr("备注", "Notes"), null, tr("复制", "Copy"), icon = ZvIcons.Notes) { vault.copy(d.notes, "备注") }
            Text(d.notes, color = c.textSecondary, style = ZvType.meta, modifier = Modifier.padding(bottom = 10.dp))
            if (afterNotes) ZvDivider()
          }
          extraFields.forEachIndexed { index, field ->
            val fieldValue = field.value
            if (fieldValue != null) {
              ZvRow(field.key, fieldValue, tr("复制", "Copy"), icon = ZvIcons.Key) { vault.copy(fieldValue, field.key) }
            } else if (revealedField?.first == field.key) {
              val revealed = revealedField!!.second
              ZvRow(field.key, revealed, tr("隐藏", "Hide"), icon = ZvIcons.Key) { vm.hideProtectedField() }
              Text(revealed, color = c.syntaxLetter, style = ZvType.password, modifier = Modifier.padding(vertical = 8.dp))
              ZvButton(tr("复制受保护字段", "Copy protected field"), { vault.copy(revealed, field.key) }, secondary = true, icon = ZvIcons.Copy)
            } else {
              ZvRow(field.key, tr("受保护字段（显示 20 秒）", "Protected field (shown for 20 seconds)"), tr("显示", "Show"), icon = ZvIcons.Key) {
                vm.revealProtectedField(field.key)
              }
            }
            if (index < extraFields.lastIndex || d.attachments.isNotEmpty()) ZvDivider()
          }
          if (d.attachments.isNotEmpty()) {
            d.attachments.forEachIndexed { index, meta ->
              ZvRow(meta.name, "${meta.size} B", tr("预览", "Preview"), icon = ZvIcons.File) { vm.loadAttachment(meta) }
              if (index < d.attachments.lastIndex) ZvDivider()
            }
          }
        }
      }
      preview?.let { (name, bytes) ->
        ZvCard {
          Text(name, style = ZvType.bodyStrong, color = c.text)
          if (bytes.isNotEmpty() && bytes.all { it.toInt().let { v -> v in 32..126 || v == 10 || v == 13 || v == 9 } }) {
            Text(String(bytes, Charsets.UTF_8), color = c.textSecondary, style = ZvType.password)
          } else Text(tr("二进制附件 ${bytes.size} 字节（仅内存预览）", "Binary attachment ${bytes.size} bytes (memory preview)"), color = c.textSecondary)
          ZvButton(tr("关闭预览", "Close preview"), { vm.clearPreview() }, secondary = true)
        }
      }
      if (d.history.isNotEmpty()) {
        ZvSectionTitle(tr("历史版本", "History"))
        ZvCard(spacing = 0.dp) {
          d.history.forEachIndexed { index, item ->
            ZvRow("${item.title} · ${item.modifiedAt ?: ""}", null, tr("查看", "View"), icon = ZvIcons.History) { vm.loadHistory(item.index.toInt(), false) }
            if (index < d.history.lastIndex) ZvDivider()
          }
        }
        history?.let { h ->
          ZvCard {
            Text(h.title, style = ZvType.bodyStrong, color = c.text)
            Text(if (h.password.isBlank()) tr("密码已隐藏", "Password hidden") else tr("已显示历史密码", "Historical password visible"), color = c.textMuted, style = ZvType.meta)
            if (h.password.isBlank()) ZvButton(tr("显示历史密码", "Show history password"), { vm.loadHistory(h.index.toInt(), true) }, secondary = true)
            else {
              PasswordGlyphs(h.password, false)
              ZvButton(tr("复制历史密码", "Copy history password"), { vault.copy(h.password, "历史密码") }, secondary = true, icon = ZvIcons.Copy)
            }
            ZvButton(tr("恢复此版本", "Restore version"), { vm.restoreHistory(h.index.toInt()) { onChanged() } })
            ZvButton(tr("删除此版本", "Delete version"), { vm.deleteHistory(h.index.toInt()) }, danger = true, secondary = true)
          }
        }
        ZvButton(tr("清空历史", "Clear history"), { vm.clearHistory { onChanged() } }, secondary = true)
      }
      if (d.summary.recycled) ZvButton(tr("恢复到根分组", "Restore to root"), { vm.restoreEntry { onChanged(); onBack() } }, icon = ZvIcons.Refresh)
      else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          ZvButton(tr("编辑", "Edit"), onEdit, Modifier.weight(1f), icon = ZvIcons.Edit)
          ZvButton(tr("移入回收站", "Move to trash"), { vm.deleteEntry(false) { onChanged(); onBack() } }, Modifier.weight(1f), secondary = true, icon = ZvIcons.Delete)
        }
        ZvButton(tr("永久删除", "Delete permanently"), { vm.deleteEntry(true) { onChanged(); onBack() } }, danger = true, secondary = true, icon = ZvIcons.Delete)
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
    val c = zvColors()
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(20.dp)) {
      ZvBadge(tr("将在 ${remaining} 秒后关闭", "Closes in ${remaining}s"), icon = ZvIcons.Timer)
      ZvCard {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
          password?.let {
            Text(
              it, color = c.syntaxLetter,
              style = ZvType.password.copy(fontSize = ZvFontSize.xl3, lineHeight = ZvFontSize.xl3 * 1.4f),
              modifier = Modifier.horizontalScroll(rememberScrollState()),
            )
          }
        }
      }
      ZvButton(tr("复制密码", "Copy password"), { vm.copy("Password", "密码") }, secondary = true, icon = ZvIcons.Copy)
    }
  }
}
