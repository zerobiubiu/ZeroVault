package com.zerovault.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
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

  init {
    refresh()
    viewModelScope.launch { vault.revision.collect { refresh() } }
  }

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
      delay(160)
      refresh()
    }
  }

  fun setFilter(next: EntryFilter, selectedGroup: String? = null, selectedTag: String? = null) {
    filter.value = next
    groupId.value = if (next == EntryFilter.Group) selectedGroup else null
    tag.value = if (next == EntryFilter.Tag) selectedTag else null
  }

  fun setSort(field: EntrySort) { sort.value = field }
  fun setAscending(value: Boolean) { ascending.value = value }

  fun refreshTotp(ids: List<String>) {
    if (ids.isEmpty()) { totp.value = emptyMap(); return }
    viewModelScope.launch {
      runCatching {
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

  fun emptyRecycle() {
    viewModelScope.launch {
      try { vault.edit { it.emptyRecycleBin() }; refresh() } catch (e: Exception) { error.value = e.explain() }
    }
  }
}

internal fun FfiEntrySummary.toRow() = EntryRow(
  id, groupId, groupPath, title, username, url, iconId, tags, hasPassword, hasTotp, hasAttachments, expires, expiryTime, isExpired, recycled, createdAt, modifiedAt,
)

internal class DetailModel(private val vault: OpenVault, private val entryId: String) : ViewModel() {
  val detail = MutableStateFlow<FfiEntryDetail?>(null)
  val password = MutableStateFlow<String?>(null)
  val passwordRemaining = MutableStateFlow(0)
  val totp = MutableStateFlow<FfiTotpCode?>(null)
  val error = MutableStateFlow<String?>(null)
  val history = MutableStateFlow<FfiHistoryDetail?>(null)
  val preview = MutableStateFlow<Pair<String, ByteArray>?>(null)
  val revealedField = MutableStateFlow<Pair<String, String>?>(null)
  val fieldRemaining = MutableStateFlow(0)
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

  fun revealPassword(seconds: Int = 20) {
    viewModelScope.launch {
      try {
        password.value = vault.read { it.readField(entryId, "Password") }
        hideJob?.cancel()
        passwordRemaining.value = seconds
        hideJob = launch {
          for (rem in seconds downTo 1) {
            passwordRemaining.value = rem
            delay(1000)
          }
          passwordRemaining.value = 0
          password.value = null
        }
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun hidePassword() {
    hideJob?.cancel()
    passwordRemaining.value = 0
    password.value = null
  }

  fun revealProtectedField(key: String, seconds: Int = 20) {
    viewModelScope.launch {
      try {
        val value = vault.read { it.readField(entryId, key) }
        revealedField.value = key to value
        fieldHideJob?.cancel()
        fieldRemaining.value = seconds
        fieldHideJob = launch {
          for (rem in seconds downTo 1) {
            fieldRemaining.value = rem
            delay(1000)
          }
          fieldRemaining.value = 0
          revealedField.value = null
        }
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun hideProtectedField() {
    fieldHideJob?.cancel()
    fieldRemaining.value = 0
    revealedField.value = null
  }

  fun toggleFavorite(onChanged: () -> Unit) {
    val summary = detail.value?.summary ?: return
    viewModelScope.launch {
      try {
        val isFav = summary.tags.any { it.equals("favorite", true) }
        val nextTags = if (isFav) summary.tags.filterNot { it.equals("favorite", true) } else summary.tags + "favorite"
        vault.edit { s ->
          s.upsertEntry(
            FfiEntryInput(
              summary.id, null, summary.title, summary.username, summary.url, null,
              summary.iconId, nextTags, null, null, null, null, null,
            ),
          )
        }
        load()
        onChanged()
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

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
      try { vault.edit { it.restoreHistory(entryId, index.toUInt()) }; history.value = null; after(); load() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun deleteHistory(index: Int) {
    viewModelScope.launch {
      try { vault.edit { it.deleteHistory(entryId, index.toUInt()) }; history.value = null; load() } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun clearHistory(after: () -> Unit) {
    viewModelScope.launch {
      try { vault.edit { it.clearHistory(entryId) }; history.value = null; after(); load() } catch (e: Exception) { error.value = e.explain() }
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

  override fun onCleared() {
    clearPreview()
    super.onCleared()
  }
}

private fun formatFileSize(bytes: Long): String = when {
  bytes < 1024 -> "$bytes B"
  bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
  else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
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
  val profiles by vault.profiles.all.collectAsStateWithLifecycle()
  val profile = profiles.first { it.getString("id") == vault.id }
  val listModel = scoped(vault.id) { VaultListModel(vault) }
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
  var confirmEmptyTrash by remember { mutableStateOf(false) }

  val rows by listModel.rows.collectAsStateWithLifecycle()
  val groups by listModel.groups.collectAsStateWithLifecycle()
  val query by listModel.query.collectAsStateWithLifecycle()
  val filter by listModel.filter.collectAsStateWithLifecycle()
  val sort by listModel.sort.collectAsStateWithLifecycle()
  val asc by listModel.ascending.collectAsStateWithLifecycle()
  val groupId by listModel.groupId.collectAsStateWithLifecycle()
  val tag by listModel.tag.collectAsStateWithLifecycle()
  val busy by listModel.busy.collectAsStateWithLifecycle()
  val error by listModel.error.collectAsStateWithLifecycle()
  val totp by listModel.totp.collectAsStateWithLifecycle()

  val visible = remember(rows, filter, groupId, tag, sort, asc) {
    projectEntries(rows, filter, groupId, tag, sort, asc, includeSearchMatches = true)
  }
  val availableTags = remember(rows) {
    rows.filterNot { it.recycled }.flatMap { it.tags }
      .filter { it.isNotBlank() && !it.equals("favorite", true) }
      .distinct().sortedBy { it.lowercase(Locale.ROOT) }
  }
  val totpIds = remember(visible) { visible.filter { it.hasTotp }.map { it.id } }

  // 实时刷新列表内 2FA 码与剩余秒数
  LaunchedEffect(totpIds, tab, stack.isEmpty()) {
    if (totpIds.isEmpty() || tab != "vault" || stack.isNotEmpty()) return@LaunchedEffect
    while (true) {
      listModel.refreshTotp(totpIds)
      delay(1000)
    }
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
    confirmEmptyTrash = false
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
  LaunchedEffect(Unit) { root.gateway.profiles.applyPreferences() }
  BackHandler(enabled = searchActive || stack.isNotEmpty() || tab != "vault") {
    when {
      searchActive -> closeSearch()
      stack.isNotEmpty() -> stack = stack.dropLast(1)
      else -> tab = "vault"
    }
  }

  val wide = LocalConfiguration.current.screenWidthDp >= 768
  val reduceMotion = LocalReduceMotion.current
  val dockVisible = !wide && stack.isEmpty() && chrome.dockVisible
  val dockOffset by animateDpAsState(
    targetValue = if (dockVisible) 0.dp else 140.dp,
    animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.88f, stiffness = 400f),
    label = "dockOffset",
  )
  // 保持底部占位高度仅随布局模式切换，不随滚动显隐跳变，防止收起时新建按钮瞬移撞上 Dock 及列表 contentPadding 抖动。
  val bottomChromeHeight = if (!wide && stack.isEmpty()) 80.dp else 0.dp
  val toastBottomOffset by animateDpAsState(
    targetValue = if (dockVisible) 96.dp else 20.dp,
    animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.88f, stiffness = 400f),
    label = "toastBottom",
  )

  val c = zvColors()
  CompositionLocalProvider(LocalZvBottomChromeHeight provides bottomChromeHeight) {
    Box(Modifier.fillMaxSize().nestedScroll(chrome.nestedScrollConnection)) {
      Row(
        Modifier.fillMaxSize()
          .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
      ) {
        // 平板/折叠屏宽屏使用侧边 NavigationRail，避免把手机底部 Dock 拉宽盖住详情区。
        if (wide) {
          ZvNavRail(
            tab = tab,
            onTab = { next ->
              stack = emptyList()
              if (next != tab) {
                tab = next
                chrome.reset(showHeader = next == "vault")
              }
            },
            onLock = { root.lock() },
          )
          Box(Modifier.fillMaxHeight().width(ZvBorderWidth.hairline).background(c.borderSubtle))
        }
        CompositionLocalProvider(LocalTopInsetHandled provides true) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
          AnimatedVisibility(
            visible = tab == "vault" && stack.isEmpty() && (chrome.headerVisible || searchActive),
            enter = if (reduceMotion) fadeIn(tween(140)) else expandVertically(spring(dampingRatio = 0.88f, stiffness = 440f)) + fadeIn(tween(180)),
            exit = if (reduceMotion) fadeOut(tween(100)) else shrinkVertically(spring(dampingRatio = 0.88f, stiffness = 440f)) + fadeOut(tween(130)),
          ) {
            HomeHeader(
              profile = profile,
              entryCount = rows.count { !it.recycled },
              busy = busy,
              searchActive = searchActive,
              query = query,
              onQuery = listModel::search,
              onSearchOpen = { openSearch() },
              onSearchClose = { closeSearch() },
              onLock = { root.lock() },
              showLock = !wide,
              searchFocus = searchFocus,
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
                        Box(Modifier.weight(0.42f)) {
                          VaultListPanel(
                            visible = visible, query = query, filter = filter, sort = sort, asc = asc,
                            groupName = groups.firstOrNull { it.id == groupId }?.name, activeTag = tag,
                            totp = totp, readOnly = vault.readOnly, error = error,
                            showFab = !searchActive,
                            onQuery = listModel::search,
                            onFilterClick = { showFilterSheet = true },
                            onSortClick = { showSortSheet = true },
                            onClearFilter = { listModel.setFilter(EntryFilter.All) },
                            onSelect = { selectedId = it },
                            onRefresh = { listModel.refresh() },
                            onCreate = { stack = stack + VaultRoute.Editor() },
                            onGroups = { stack = stack + VaultRoute.Groups },
                            onEmptyRecycle = { confirmEmptyTrash = true },
                          )
                        }
                        Box(Modifier.fillMaxHeight().width(ZvBorderWidth.hairline).background(c.borderSubtle))
                        Box(Modifier.weight(0.58f).background(c.background)) {
                          val id = selectedId
                          if (id == null) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                              ZvEmpty(tr("选择条目查看详情", "Select an entry"), tr("在左侧点击任意账号即可查看密码与 2FA 验证码。", "Pick any login on the left to inspect credentials."))
                            }
                          } else DetailScreen(
                            vault, id, true,
                            onBack = { selectedId = null },
                            onEdit = { stack = stack + VaultRoute.Editor(id) },
                            onLarge = { stack = stack + VaultRoute.Large(id) },
                            onChanged = { listModel.refresh() },
                            onToast = { toast = it },
                          )
                        }
                      }
                    } else {
                      VaultListPanel(
                        visible = visible, query = query, filter = filter, sort = sort, asc = asc,
                        groupName = groups.firstOrNull { it.id == groupId }?.name, activeTag = tag,
                        totp = totp, readOnly = vault.readOnly, error = error,
                        showFab = dockVisible && !searchActive,
                        onQuery = listModel::search,
                        onFilterClick = { showFilterSheet = true },
                        onSortClick = { showSortSheet = true },
                        onClearFilter = { listModel.setFilter(EntryFilter.All) },
                        onSelect = { selectedId = it; stack = stack + VaultRoute.Detail(it) },
                        onRefresh = { listModel.refresh() },
                        onCreate = { stack = stack + VaultRoute.Editor() },
                        onGroups = { stack = stack + VaultRoute.Groups },
                        onEmptyRecycle = { confirmEmptyTrash = true },
                      )
                    }
                  }
                }
              }
            }
          }
        }
        }
      }

      if (!wide) {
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
      }

      toast?.let { message ->
        Box(
          Modifier.align(Alignment.BottomCenter).zIndex(ZvZIndex.toast).fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = ZvSpace.s4)
            .padding(bottom = toastBottomOffset),
          contentAlignment = Alignment.Center,
        ) {
          Row(
            Modifier.widthIn(max = 420.dp)
              .zvFloatingSurface(c, ZvShape.control, ZvElevation.md, c.surfaceRaised, c.border)
              .clickable {
                haptics.tick()
                toast = null
              }
              .padding(horizontal = ZvSpace.s4, vertical = ZvSpace.s3)
              .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2),
          ) {
            Icon(ZvIcons.CheckCircle, null, tint = c.success, modifier = Modifier.size(18.dp))
            Text(message, color = c.text, style = ZvType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
          }
        }
      }

      if (showFilterSheet) {
        ZvSheet(tr("筛选视图", "Filter view"), { showFilterSheet = false }) {
          ZvSectionTitle(tr("分类", "Category"))
          ChipsWrap {
            entryFilterOptions().forEach { (key, label) ->
              ZvChip(label, filter == key, horizontalPadding = ZvSpace.s3) {
                listModel.setFilter(key)
                showFilterSheet = false
              }
            }
          }
          if (groups.isNotEmpty()) {
            ZvSectionTitle(tr("分组", "Groups"), "${groups.size}")
            ChipsWrap {
              groups.forEach { group ->
                ZvChip(group.name, filter == EntryFilter.Group && groupId == group.id, horizontalPadding = ZvSpace.s3) {
                  listModel.setFilter(EntryFilter.Group, selectedGroup = group.id)
                  showFilterSheet = false
                }
              }
            }
          }
          if (availableTags.isNotEmpty()) {
            ZvSectionTitle(tr("标签", "Tags"), "${availableTags.size}")
            ChipsWrap {
              availableTags.forEach { itemTag ->
                ZvChip("#$itemTag", filter == EntryFilter.Tag && tag == itemTag, horizontalPadding = ZvSpace.s3) {
                  listModel.setFilter(EntryFilter.Tag, selectedTag = itemTag)
                  showFilterSheet = false
                }
              }
            }
          }
          if (filter != EntryFilter.All) {
            ZvButton(tr("恢复全部条目", "Show all entries"), {
              listModel.setFilter(EntryFilter.All)
              showFilterSheet = false
            }, secondary = true)
          }
        }
      }
      if (showSortSheet) {
        ZvSheet(tr("排序方式", "Sort by"), { showSortSheet = false }) {
          ZvSectionTitle(tr("排序字段", "Sort field"))
          ZvSegmented(
            listOf(
              EntrySort.Modified.name to tr("最近修改", "Modified"),
              EntrySort.Title.name to tr("标题", "Title"),
              EntrySort.Created.name to tr("创建时间", "Created"),
            ),
            sort.name,
          ) { id -> listModel.setSort(EntrySort.valueOf(id)) }
          ZvSectionTitle(tr("排序方向", "Order"))
          ZvSegmented(
            listOf(
              "desc" to tr("降序", "Descending"),
              "asc" to tr("升序", "Ascending"),
            ),
            if (asc) "asc" else "desc",
          ) { id -> listModel.setAscending(id == "asc") }
          ZvButton(tr("完成", "Done"), { showSortSheet = false }, icon = ZvIcons.Check)
        }
      }
      if (confirmEmptyTrash) {
        Confirm(
          title = tr("清空回收站？", "Empty trash?"),
          message = tr("回收站中的条目将被永久删除，无法恢复。", "Entries in trash will be permanently deleted."),
          confirmLabel = tr("永久清空", "Empty permanently"),
          danger = true,
          cancel = { confirmEmptyTrash = false },
          accept = {
            confirmEmptyTrash = false
            listModel.emptyRecycle()
          },
        )
      }
    }
  }
}

private fun routeTransition(initial: List<VaultRoute>, target: List<VaultRoute>, reduceMotion: Boolean): ContentTransform {
  if (reduceMotion) return fadeIn(tween(140)) togetherWith fadeOut(tween(100))
  val forward = target.size >= initial.size
  return if (forward) {
    (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(200))) togetherWith
      (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -it / 10 } + fadeOut(tween(120)))
  } else {
    (slideInHorizontally(tween(240, easing = FastOutSlowInEasing)) { -it / 10 } + fadeIn(tween(180))) togetherWith
      (slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 5 } + fadeOut(tween(140)))
  }
}

private fun tabTransition(initial: String, target: String, reduceMotion: Boolean): ContentTransform {
  if (reduceMotion) return fadeIn(tween(140)) togetherWith fadeOut(tween(100))
  val order = listOf("vault", "generator", "settings")
  val forward = order.indexOf(target).coerceAtLeast(0) >= order.indexOf(initial).coerceAtLeast(0)
  return if (forward) {
    (slideInHorizontally(tween(250, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(200))) togetherWith
      (slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { -it / 6 } + fadeOut(tween(120)))
  } else {
    (slideInHorizontally(tween(250, easing = FastOutSlowInEasing)) { -it / 6 } + fadeIn(tween(200))) togetherWith
      (slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(120)))
  }
}

@Composable
private fun HomeHeader(
  profile: JSONObject,
  entryCount: Int,
  busy: Boolean,
  searchActive: Boolean,
  query: String,
  onQuery: (String) -> Unit,
  onSearchOpen: () -> Unit,
  onSearchClose: () -> Unit,
  onLock: () -> Unit,
  showLock: Boolean,
  searchFocus: FocusRequester,
) {
  val c = zvColors()
  val reduceMotion = LocalReduceMotion.current
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(searchActive) {
    if (searchActive) {
      delay(120)
      runCatching { searchFocus.requestFocus() }
      keyboard?.show()
    } else {
      focusManager.clearFocus()
      keyboard?.hide()
    }
  }
  val syncState = profile.optJSONObject("syncMeta")?.optString("state") ?: "unknown"
  val statusDotColor = when (syncState) {
    "clean" -> c.success
    "dirty", "offline-dirty" -> c.warning
    "conflict" -> c.danger
    else -> c.textMuted
  }
  Column(Modifier.fillMaxWidth().background(c.background)) {
    Row(
      Modifier.fillMaxWidth().heightIn(min = 64.dp)
        .padding(start = ZvSpace.s4, end = ZvSpace.s3, top = ZvSpace.s1, bottom = ZvSpace.s1),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(ZvSpace.s1),
    ) {
      AnimatedContent(
        targetState = searchActive,
        transitionSpec = {
          if (reduceMotion) fadeIn(tween(120)) togetherWith fadeOut(tween(90))
          else fadeIn(tween(180)) togetherWith fadeOut(tween(120))
        },
        modifier = Modifier.weight(1f),
        label = "homeHeader",
      ) { active ->
        if (active) {
          ZvField(
            label = "",
            value = query,
            onValue = onQuery,
            showLabel = false,
            hint = tr("搜索标题、账号、网址、备注…", "Search title, username, URL…"),
            leadingIcon = ZvIcons.Search,
            textModifier = Modifier.focusRequester(searchFocus),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            modifier = Modifier.fillMaxWidth(),
            suffix = {
              ZvIconButton(ZvIcons.Close, tr("关闭搜索", "Close search"), onSearchClose, outlined = false, tint = c.textSecondary)
            },
          )
        } else {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BrandMark(34)
            Column(Modifier.weight(1f).padding(start = ZvSpace.s3), verticalArrangement = Arrangement.spacedBy(1.dp)) {
              Text(profile.getString("name"), style = ZvType.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(statusDotColor))
                Text(
                  if (profile.has("webdav")) tr("WebDAV · $entryCount 项", "WebDAV · $entryCount items")
                  else tr("本地库 · $entryCount 项", "Local · $entryCount items"),
                  color = c.textMuted, style = ZvType.numericCaption,
                )
              }
            }
            if (busy) ZvBadge(tr("同步中", "Syncing"), tone = ZvTone.Info, icon = ZvIcons.Sync)
            ZvIconButton(ZvIcons.Search, tr("搜索", "Search"), onSearchOpen, outlined = false, tint = c.text)
          }
        }
      }
      if (showLock) {
        ZvIconButton(ZvIcons.Lock, tr("锁定密码库", "Lock vault"), onLock, outlined = true)
      }
    }
    ZvDivider()
  }
}

@Composable
private fun ZvNavRail(
  tab: String,
  onTab: (String) -> Unit,
  onLock: () -> Unit,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val tabs = listOf(
    Triple("vault", tr("密码库", "Vault"), ZvIcons.TabVault),
    Triple("generator", tr("生成器", "Generator"), ZvIcons.TabGenerator),
    Triple("settings", tr("设置", "Settings"), ZvIcons.Settings),
  )
  Column(
    Modifier.fillMaxHeight().width(80.dp).background(c.surface)
      .navigationBarsPadding()
      .padding(vertical = ZvSpace.s4),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    BrandMark(38)
    Spacer(Modifier.height(ZvSpace.s6))
    Column(verticalArrangement = Arrangement.spacedBy(ZvSpace.s3), horizontalAlignment = Alignment.CenterHorizontally) {
      tabs.forEach { (id, label, icon) ->
        val active = tab == id
        Column(
          Modifier.widthIn(min = 64.dp).defaultMinSize(minHeight = 56.dp).clip(ZvShape.control)
            .clickable(role = Role.Tab) {
              if (!active) {
                haptics.select()
                onTab(id)
              }
            }
            .padding(vertical = ZvSpace.s1)
            .semantics { selected = active },
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Box(
            Modifier.size(48.dp, 32.dp).clip(ZvShape.pill)
              .background(if (active) c.actionSubtle else Color.Transparent),
            contentAlignment = Alignment.Center,
          ) {
            Icon(icon, null, tint = if (active) c.tabActive else c.tabInactive, modifier = Modifier.size(20.dp))
          }
          Text(
            label,
            color = if (active) c.tabActive else c.tabInactive,
            style = if (active) ZvType.badge else ZvType.caption,
            maxLines = 1,
          )
        }
      }
    }
    Spacer(Modifier.weight(1f))
    ZvIconButton(ZvIcons.Lock, tr("锁定密码库", "Lock vault"), onLock, outlined = true)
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
    modifier.fillMaxWidth().offset(y = offsetY).zIndex(ZvZIndex.dropdown)
      .navigationBarsPadding().padding(horizontal = ZvSpace.s4, vertical = ZvSpace.s2),
    contentAlignment = Alignment.Center,
  ) {
    BoxWithConstraints(
      Modifier.widthIn(max = 460.dp).fillMaxWidth().height(60.dp)
        .zvFloatingSurface(
          c = c,
          shape = ZvShape.pill,
          elevation = ZvElevation.md,
          backgroundColor = c.tabBarBg,
          borderColor = if (c.isDark) c.border else c.borderSubtle,
        )
        .padding(ZvSpace.s1)
        .then(if (visible) Modifier else Modifier.clearAndSetSemantics {}),
    ) {
      val gap = ZvSpace.s1
      val cellWidth = ((maxWidth - gap * (count - 1)) / count).coerceAtLeast(0.dp)
      val indicatorOffset by animateDpAsState(
        targetValue = (cellWidth + gap) * highlighted,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.85f, stiffness = 500f),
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
            if (reduceMotion) snap() else tween(140),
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
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(
              label, color = fg,
              style = if (highlightedItem) ZvType.label else ZvType.meta,
              maxLines = 1,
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
  filter == EntryFilter.Favorites -> tr("还没有星标条目", "No starred entries") to tr("在条目详情右上角点亮星标即可收藏。", "Tap the star on an entry to pin it here.")
  filter == EntryFilter.Totp -> tr("还没有 2FA 条目", "No 2FA entries") to tr("为条目添加验证器密钥后会实时显示。", "Add a TOTP secret to see live codes here.")
  filter == EntryFilter.Expired -> tr("没有过期条目", "No expired entries") to tr("已过期的凭据会集中提醒。", "Expired credentials appear here.")
  filter == EntryFilter.Attachments -> tr("还没有附件", "No attachments") to tr("在条目编辑页可添加 ≤ 8 MiB 加密附件。", "Attach files up to 8 MiB inside an entry.")
  filter == EntryFilter.Group -> tr("此分组为空", "This group is empty") to tr("切换筛选或在此分组下新建条目。", "Switch filters or create a new entry.")
  filter == EntryFilter.Tag -> tr("该标签下暂无条目", "No entries with this tag") to tr("清除筛选查看全部密码。", "Clear filter to see all entries.")
  else -> tr("还没有条目", "No entries yet") to tr("新建第一条记录来安全保管账号与密码。", "Create your first login to get started.")
}

@Composable
private fun entryFilterOptions(): List<Pair<EntryFilter, String>> = listOf(
  EntryFilter.All to tr("全部", "All"),
  EntryFilter.Favorites to tr("星标", "Starred"),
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
  filter == EntryFilter.Group -> ZvIcons.FolderOpen
  filter == EntryFilter.Tag -> ZvIcons.Tag
  else -> ZvIcons.Vault
}

@Composable
private fun entryFilterLabel(filter: EntryFilter, groupName: String?, activeTag: String?): String = when (filter) {
  EntryFilter.Group -> groupName ?: tr("分组", "Group")
  EntryFilter.Tag -> activeTag?.let { "#$it" } ?: tr("标签", "Tag")
  else -> entryFilterOptions().firstOrNull { it.first == filter }?.second ?: tr("全部", "All")
}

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
  val fg = if (highlighted) c.actionSubtleText else c.textSecondary
  Box(
    Modifier.defaultMinSize(minHeight = ZvSpace.touch).clip(ZvShape.pill)
      .clickable(role = Role.Button, onClickLabel = onClickLabel) {
        haptics.tick()
        onClick()
      },
    contentAlignment = Alignment.Center,
  ) {
    Row(
      Modifier.height(36.dp).clip(ZvShape.pill)
        .background(if (highlighted) c.actionSubtle else c.surface)
        .border(ZvBorderWidth.hairline, if (highlighted) c.action.copy(alpha = 0.35f) else c.borderSubtle, ZvShape.pill)
        .padding(horizontal = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(ZvSpace.s1),
    ) {
      if (leadingIcon != null) Icon(leadingIcon, null, tint = fg, modifier = Modifier.size(16.dp))
      Text(label, color = fg, style = ZvType.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (trailingIcon != null) Icon(trailingIcon, null, tint = fg, modifier = Modifier.size(16.dp))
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
    enter = if (reduceMotion) fadeIn(tween(100)) else {
      fadeIn(tween(140)) + scaleIn(
        spring(dampingRatio = 0.78f, stiffness = 520f),
        initialScale = 0.6f,
        transformOrigin = TransformOrigin(1f, 1f),
      )
    },
    exit = if (reduceMotion) fadeOut(tween(80)) else {
      fadeOut(tween(110, easing = FastOutSlowInEasing)) + scaleOut(
        tween(130, easing = FastOutSlowInEasing),
        targetScale = 0.6f,
        transformOrigin = TransformOrigin(1f, 1f),
      )
    },
  ) {
    ZvFab(tr("新建", "New"), { if (visible) onClick() }, modifier = hiddenModifier)
  }
}

@Composable
private fun VaultListPanel(
  visible: List<EntryRow>,
  query: String,
  filter: EntryFilter,
  sort: EntrySort,
  asc: Boolean,
  groupName: String?,
  activeTag: String?,
  totp: Map<String, FfiTotpCode>,
  readOnly: Boolean,
  error: String?,
  showFab: Boolean,
  onQuery: (String) -> Unit,
  onFilterClick: () -> Unit,
  onSortClick: () -> Unit,
  onClearFilter: () -> Unit,
  onSelect: (String) -> Unit,
  onRefresh: () -> Unit,
  onCreate: () -> Unit,
  onGroups: () -> Unit,
  onEmptyRecycle: () -> Unit,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val reduceMotion = LocalReduceMotion.current
  val bottomChrome = LocalZvBottomChromeHeight.current
  val listState = rememberLazyListState()
  LaunchedEffect(query, filter, sort, asc, groupName, activeTag) {
    if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
      listState.scrollToItem(0)
    }
  }
  Column(Modifier.fillMaxSize().background(c.background)) {
    if (readOnly) {
      Box(Modifier.padding(start = ZvSpace.s4, end = ZvSpace.s4, top = ZvSpace.s2)) {
        ZvBanner(tr("只读模式已开启，修改操作不可用。", "Read-only mode is on."), tone = ZvTone.Warning)
      }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = ZvSpace.s1)) {
      val fontScale = LocalDensity.current.fontScale
      val fullRow = maxWidth >= 380.dp && fontScale <= 1.05f
      Row(
        Modifier.fillMaxWidth().padding(start = ZvSpace.s4, end = ZvSpace.s3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZvSpace.s1),
      ) {
        ToolbarPill(
          leadingIcon = if (fullRow) ZvIcons.Filter else null,
          label = entryFilterLabel(filter, groupName, activeTag),
          trailingIcon = ZvIcons.ArrowDown,
          onClick = onFilterClick,
          onClickLabel = tr("筛选视图", "Filter view"),
          highlighted = filter != EntryFilter.All,
        )
        ZvIconButton(ZvIcons.Folder, tr("分组管理", "Groups"), onGroups, outlined = false, tint = c.textSecondary)
        ToolbarPill(
          leadingIcon = if (fullRow) ZvIcons.Sort else null,
          label = sortPillLabel(sort),
          trailingIcon = if (asc) ZvIcons.ArrowUp else ZvIcons.ArrowDown,
          onClick = onSortClick,
          onClickLabel = tr("排序方式", "Sort by"),
          highlighted = sort != EntrySort.Modified || asc,
        )
        Spacer(Modifier.weight(1f))
        if (filter == EntryFilter.Recycle && visible.isNotEmpty() && !readOnly) {
          ZvIconButton(ZvIcons.DeleteForever, tr("清空回收站", "Empty trash"), onEmptyRecycle, outlined = false, tint = c.danger)
        }
        ZvIconButton(ZvIcons.Refresh, tr("刷新", "Refresh"), onRefresh, outlined = false, tint = c.textSecondary)
      }
    }
    if (error != null) {
      Box(Modifier.padding(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
        ZvBanner(error, tone = ZvTone.Danger)
      }
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
      LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = ZvSpace.s4, end = ZvSpace.s4, top = ZvSpace.s1, bottom = bottomChrome + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 88.dp),
      ) {
        if (visible.isEmpty()) {
          item(key = "empty", contentType = "empty") {
            Column(
              Modifier.fillParentMaxSize().padding(horizontal = ZvSpace.s2),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              val (emptyTitle, emptyBody) = emptyStateCopy(filter, query)
              ZvEmpty(emptyTitle, emptyBody, icon = emptyStateIcon(filter, query))
              if (query.isNotBlank()) {
                ZvButton(tr("清除搜索", "Clear search"), { onQuery("") }, Modifier.widthIn(max = 220.dp), secondary = true)
              } else if (filter == EntryFilter.Group || filter == EntryFilter.Tag) {
                ZvButton(tr("查看全部条目", "Show all entries"), onClearFilter, Modifier.widthIn(max = 220.dp), secondary = true)
              } else if (filter == EntryFilter.All && !readOnly) {
                ZvButton(tr("新建条目", "New entry"), onCreate, Modifier.widthIn(max = 220.dp), icon = ZvIcons.Add)
              }
            }
          }
        } else {
          // 精密清单容器：整组单层 1dp 细描边表面 + 内缩 hairline 分隔线，彻底告别逐行悬浮气泡。
          itemsIndexed(visible, key = { _, row -> row.id }, contentType = { _, _ -> "entry" }) { index, row ->
            val first = index == 0
            val last = index == visible.lastIndex
            val rowShape = when {
              first && last -> ZvShape.card
              first -> androidx.compose.foundation.shape.RoundedCornerShape(topStart = ZvRadius.lg, topEnd = ZvRadius.lg)
              last -> androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = ZvRadius.lg, bottomEnd = ZvRadius.lg)
              else -> androidx.compose.ui.graphics.RectangleShape
            }
            val borderCol = c.borderSubtle
            val strokePx = with(LocalDensity.current) { ZvBorderWidth.hairline.toPx() }
            Column(
              Modifier.fillMaxWidth()
                .clip(rowShape)
                .background(c.surface)
                .then(
                  if (first && last) Modifier.border(ZvBorderWidth.hairline, borderCol, ZvShape.card)
                  else Modifier.drawBehind {
                    drawLine(borderCol, androidx.compose.ui.geometry.Offset(strokePx / 2f, 0f), androidx.compose.ui.geometry.Offset(strokePx / 2f, size.height), strokePx)
                    drawLine(borderCol, androidx.compose.ui.geometry.Offset(size.width - strokePx / 2f, 0f), androidx.compose.ui.geometry.Offset(size.width - strokePx / 2f, size.height), strokePx)
                    if (first) drawLine(borderCol, androidx.compose.ui.geometry.Offset(0f, strokePx / 2f), androidx.compose.ui.geometry.Offset(size.width, strokePx / 2f), strokePx)
                    if (last) drawLine(borderCol, androidx.compose.ui.geometry.Offset(0f, size.height - strokePx / 2f), androidx.compose.ui.geometry.Offset(size.width, size.height - strokePx / 2f), strokePx)
                  },
                ),
            ) {
              Row(
                Modifier.fillMaxWidth().heightIn(min = 68.dp)
                  .clickable(role = Role.Button) {
                    haptics.tick()
                    onSelect(row.id)
                  }
                  .padding(horizontal = ZvSpace.s4, vertical = ZvSpace.s3),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZvSpace.s3),
              ) {
                EntryAvatar(row.displayTitle, row.isExpired, row.iconId, row.url)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                      row.displayTitle,
                      color = c.text,
                      style = ZvType.bodyStrong,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.hasAttachments) {
                      Icon(ZvIcons.File, tr("含附件", "Has attachment"), tint = c.textMuted, modifier = Modifier.size(14.dp))
                    }
                  }
                  Text(
                    row.username.ifBlank { row.groupPath }.ifBlank { row.url },
                    color = c.textMuted,
                    style = ZvType.caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
                if (row.hasTotp) {
                  val code = totp[row.id]
                  ZvTotpPill(code?.code, code?.remainingSeconds?.toInt(), code?.period?.toInt() ?: 30)
                }
                if (row.favorite) {
                  Icon(ZvIcons.Star, tr("已星标", "Starred"), tint = c.warning, modifier = Modifier.size(18.dp))
                }
              }
              if (!last) ZvDivider(startIndent = 70.dp)
            }
          }
        }
      }
      Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(ZvSpace.s14)
          .background(Brush.verticalGradient(listOf(Color.Transparent, c.background.copy(alpha = ZvOpacity.fadeMid), c.background))),
      )
      HideableFab(
        visible = showFab && !readOnly && visible.isNotEmpty(),
        reduceMotion = reduceMotion,
        onClick = onCreate,
        modifier = Modifier.align(Alignment.BottomEnd)
          .navigationBarsPadding()
          .padding(end = ZvSpace.s4, bottom = bottomChrome + ZvSpace.s4),
      )
    }
  }
}

@Composable
internal fun DetailScreen(
  vault: OpenVault,
  id: String,
  embedded: Boolean,
  onBack: () -> Unit,
  onEdit: () -> Unit,
  onLarge: () -> Unit,
  onChanged: () -> Unit,
  onToast: (String) -> Unit,
) {
  val vm = scoped(vault.id, id) { DetailModel(vault, id) }
  val detail by vm.detail.collectAsStateWithLifecycle()
  val password by vm.password.collectAsStateWithLifecycle()
  val passwordRemaining by vm.passwordRemaining.collectAsStateWithLifecycle()
  val totp by vm.totp.collectAsStateWithLifecycle()
  val preview by vm.preview.collectAsStateWithLifecycle()
  val error by vm.error.collectAsStateWithLifecycle()
  val history by vm.history.collectAsStateWithLifecycle()
  val revealedField by vm.revealedField.collectAsStateWithLifecycle()
  val fieldRemaining by vm.fieldRemaining.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val c = zvColors()
  var confirmPermanentDelete by remember { mutableStateOf(false) }
  var confirmClearHistory by remember { mutableStateOf(false) }
  var confirmDeleteHistoryIndex by remember { mutableStateOf<Int?>(null) }

  // 条目含 TOTP 时每秒刷新验证码与剩余秒数
  LaunchedEffect(detail?.summary?.hasTotp) {
    if (detail?.summary?.hasTotp != true) return@LaunchedEffect
    while (true) {
      vm.refreshTotp()
      delay(1000)
    }
  }

  val isFav = detail?.summary?.tags?.any { it.equals("favorite", true) } == true
  Page(
    title = tr("条目详情", "Entry details"),
    back = if (!embedded) onBack else null,
    actions = {
      val summary = detail?.summary
      if (summary != null && !summary.recycled && !vault.readOnly) {
        ZvIconButton(
          icon = if (isFav) ZvIcons.Star else ZvIcons.StarOutline,
          label = if (isFav) tr("取消星标", "Remove star") else tr("添加星标", "Add star"),
          onClick = {
            vm.toggleFavorite {
              onChanged()
              onToast(if (isFav) "已取消星标" else "已添加星标")
            }
          },
          outlined = false,
          tint = if (isFav) c.warning else c.textSecondary,
        )
        ZvIconButton(ZvIcons.Edit, tr("编辑条目", "Edit entry"), onEdit, outlined = false, tint = c.text)
      }
    },
  ) {
    error?.let { ZvBanner(it, tone = ZvTone.Danger) }
    detail?.let { d ->
      // 头部身份摘要：头像 + 分组/状态/标签徽标
      Row(
        Modifier.fillMaxWidth().padding(vertical = ZvSpace.s1),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZvSpace.s3),
      ) {
        EntryAvatar(d.summary.title.ifBlank { "未命名条目" }, d.summary.isExpired, d.summary.iconId, d.summary.url, size = 50.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(d.summary.title.ifBlank { tr("未命名条目", "Untitled") }, color = c.text, style = ZvType.heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
          ChipsWrap {
            if (d.summary.groupPath.isNotBlank()) ZvBadge(d.summary.groupPath, tone = ZvTone.Neutral, icon = ZvIcons.Folder)
            if (d.summary.recycled) ZvBadge(tr("回收站", "Trash"), tone = ZvTone.Warning, icon = ZvIcons.Delete)
            if (d.summary.isExpired) ZvBadge(tr("已过期", "Expired"), tone = ZvTone.Danger, icon = ZvIcons.Warning)
            d.summary.tags.filterNot { it.equals("favorite", true) }.forEach { tag ->
              ZvBadge("#$tag", tone = ZvTone.Info)
            }
          }
        }
      }

      // 凭据核心卡
      ZvSectionTitle(tr("核心凭据", "Credentials"))
      ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s2)) {
        if (d.summary.username.isNotBlank()) {
          ZvKvRow(
            label = tr("用户名", "Username"),
            value = d.summary.username,
            stacked = true,
            trailingIcon = ZvIcons.Copy,
            trailingLabel = tr("复制用户名", "Copy username"),
            onTrailingClick = { vm.copy("UserName", "用户名") },
            onRowClick = { vm.copy("UserName", "用户名") },
          )
          ZvDivider()
        }
        Column(Modifier.fillMaxWidth().padding(vertical = ZvSpace.s2), verticalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("密码", "Password"), color = c.textMuted, style = ZvType.caption, modifier = Modifier.weight(1f))
            if (password != null) {
              ZvBadge(tr("${passwordRemaining}s 后隐藏", "Hides in ${passwordRemaining}s"), tone = ZvTone.Warning, mono = true)
            }
          }
          Box(
            Modifier.fillMaxWidth().clip(ZvShape.control).background(c.surfaceNested)
              .padding(horizontal = ZvSpace.s3, vertical = ZvSpace.s3),
          ) {
            PasswordGlyphs(
              value = password.orEmpty(),
              masked = password == null,
              style = ZvType.monoLg,
            )
          }
          if (password != null) ZvCountdownBar(passwordRemaining, 20)
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
            ZvButton(
              if (password == null) tr("显示", "Reveal") else tr("隐藏", "Hide"),
              { if (password == null) vm.revealPassword() else vm.hidePassword() },
              Modifier.weight(1f),
              secondary = true,
              icon = if (password == null) ZvIcons.Visibility else ZvIcons.VisibilityOff,
            )
            ZvButton(tr("复制", "Copy"), { vm.copy("Password", "密码") }, Modifier.weight(1f), tonal = true, icon = ZvIcons.Copy)
          }
          ZvButton(tr("全屏大字显示", "Large text view"), onLarge, secondary = true, icon = ZvIcons.Password)
        }
      }

      // 实时 2FA 独立卡片
      if (d.summary.hasTotp) {
        val code = totp
        val remaining = code?.remainingSeconds?.toInt() ?: 0
        val period = code?.period?.toInt() ?: 30
        val formatted = code?.code?.let { raw ->
          if (raw.length == 6 && raw.all { it.isDigit() }) "${raw.substring(0, 3)} ${raw.substring(3)}" else raw
        } ?: "··· ···"
        val urgent = code != null && remaining <= 5
        val haptics = rememberZvHaptics()
        ZvSectionTitle(tr("双因素认证 (2FA)", "Two-factor code"))
        ZvCard(
          modifier = Modifier.clickable(enabled = code != null, role = Role.Button) {
            code?.code?.let {
              haptics.confirm()
              vault.copy(it, "2FA 验证码")
            }
          },
          borderColor = if (urgent) c.danger else c.borderSubtle,
          backgroundColor = if (urgent) c.dangerSubtle else c.surface,
        ) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZvSpace.s3)) {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
              ZvTotpRing(remaining, period, size = 44.dp, strokeWidth = 3.dp)
              Text(if (code != null) "${remaining}s" else "–", color = if (urgent) c.dangerSubtleText else c.textSecondary, style = ZvType.numericCaption)
            }
            Column(Modifier.weight(1f)) {
              Text(
                formatted,
                color = if (urgent) c.dangerSubtleText else c.text,
                style = ZvType.monoHero,
                maxLines = 1,
              )
              Text(
                if (urgent) tr("即将刷新，建议等待下一组", "Refreshing soon") else tr("轻点复制 6 位动态验证码", "Tap to copy current code"),
                color = if (urgent) c.dangerSubtleText else c.textMuted,
                style = ZvType.caption,
              )
            }
            ZvIconButton(
              ZvIcons.Copy, tr("复制 2FA 码", "Copy 2FA code"),
              onClick = { code?.code?.let { vault.copy(it, "2FA 验证码") } },
              enabled = code != null,
              outlined = false,
              containerColor = if (urgent) c.surface else c.actionSubtle,
              tint = if (urgent) c.danger else c.actionSubtleText,
            )
          }
        }
      }

      // 详细信息、自定义字段与附件
      val extraFields = d.customFields.filterNot { it.key.startsWith("otp", true) || it.key.equals("TOTP", true) }
      val hasInfo = d.summary.url.isNotBlank() || d.notes.isNotBlank() || extraFields.isNotEmpty() || d.attachments.isNotEmpty()
      if (hasInfo) {
        ZvSectionTitle(tr("详情与附加字段", "Details & fields"))
        ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
          val afterUrl = d.notes.isNotBlank() || extraFields.isNotEmpty() || d.attachments.isNotEmpty()
          val afterNotes = extraFields.isNotEmpty() || d.attachments.isNotEmpty()
          if (d.summary.url.isNotBlank()) {
            ZvKvRow(
              label = tr("网址", "URL"),
              value = d.summary.url,
              stacked = true,
              trailingIcon = ZvIcons.OpenInNew,
              trailingLabel = tr("打开网址", "Open URL"),
              onTrailingClick = { openUrl(context, d.summary.url) },
              onRowClick = { vault.copy(d.summary.url, "网址") },
            )
            if (afterUrl) ZvDivider()
          }
          if (d.notes.isNotBlank()) {
            ZvKvRow(
              label = tr("备注", "Notes"),
              value = d.notes,
              stacked = true,
              trailingIcon = ZvIcons.Copy,
              trailingLabel = tr("复制备注", "Copy notes"),
              onTrailingClick = { vault.copy(d.notes, "备注") },
            )
            if (afterNotes) ZvDivider()
          }
          extraFields.forEachIndexed { index, field ->
            val fieldValue = field.value
            if (fieldValue != null) {
              ZvKvRow(
                label = field.key,
                value = fieldValue,
                stacked = true,
                trailingIcon = ZvIcons.Copy,
                trailingLabel = tr("复制 ${field.key}", "Copy ${field.key}"),
                onTrailingClick = { vault.copy(fieldValue, field.key) },
              )
            } else if (revealedField?.first == field.key) {
              val revealed = revealedField!!.second
              Column(Modifier.fillMaxWidth().padding(vertical = ZvSpace.s2), verticalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                  Text(field.key, color = c.textMuted, style = ZvType.caption, modifier = Modifier.weight(1f))
                  ZvBadge(tr("${fieldRemaining}s", "${fieldRemaining}s"), tone = ZvTone.Warning, mono = true)
                }
                Box(Modifier.fillMaxWidth().clip(ZvShape.control).background(c.surfaceNested).padding(ZvSpace.s3)) {
                  PasswordGlyphs(revealed, masked = false, style = ZvType.mono)
                }
                ZvCountdownBar(fieldRemaining, 20)
                Row(horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
                  ZvButton(tr("隐藏", "Hide"), { vm.hideProtectedField() }, Modifier.weight(1f), secondary = true, icon = ZvIcons.VisibilityOff)
                  ZvButton(tr("复制", "Copy"), { vault.copy(revealed, field.key) }, Modifier.weight(1f), tonal = true, icon = ZvIcons.Copy)
                }
              }
            } else {
              ZvKvRow(
                label = field.key,
                value = tr("受保护字段（已隐藏）", "Protected (hidden)"),
                stacked = true,
                valueColor = c.textMuted,
                trailingIcon = ZvIcons.Visibility,
                trailingLabel = tr("显示 20 秒", "Reveal for 20s"),
                onTrailingClick = { vm.revealProtectedField(field.key) },
                onRowClick = { vm.revealProtectedField(field.key) },
              )
            }
            if (index < extraFields.lastIndex || d.attachments.isNotEmpty()) ZvDivider()
          }
          d.attachments.forEachIndexed { index, meta ->
            ZvKvRow(
              label = tr("附件", "Attachment"),
              value = "${meta.name} · ${formatFileSize(meta.size.toLong())}",
              stacked = true,
              trailingIcon = ZvIcons.Visibility,
              trailingLabel = tr("预览附件", "Preview attachment"),
              onTrailingClick = { vm.loadAttachment(meta) },
              onRowClick = { vm.loadAttachment(meta) },
            )
            if (index < d.attachments.lastIndex) ZvDivider()
          }
        }
      }

      preview?.let { (name, bytes) ->
        ZvCard(borderColor = c.border) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
            Icon(ZvIcons.File, null, tint = c.action, modifier = Modifier.size(18.dp))
            Text(name, style = ZvType.bodyStrong, color = c.text, modifier = Modifier.weight(1f))
            ZvBadge(formatFileSize(bytes.size.toLong()), tone = ZvTone.Neutral, mono = true)
          }
          if (bytes.isNotEmpty() && bytes.all { it.toInt().let { v -> v in 32..126 || v == 10 || v == 13 || v == 9 } }) {
            Box(Modifier.fillMaxWidth().clip(ZvShape.control).background(c.surfaceNested).padding(ZvSpace.s3)) {
              Text(String(bytes, Charsets.UTF_8), color = c.text, style = ZvType.mono)
            }
          } else {
            Text(tr("二进制附件，仅限内存安全预览（关闭即擦除）。", "Binary attachment held in memory only."), color = c.textSecondary, style = ZvType.meta)
          }
          ZvButton(tr("关闭预览", "Close preview"), { vm.clearPreview() }, secondary = true)
        }
      }

      // 历史版本
      if (d.history.isNotEmpty()) {
        ZvSectionTitle(tr("历史版本", "History"), "${d.history.size}")
        ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
          d.history.forEachIndexed { index, item ->
            ZvRow(
              item.title.ifBlank { tr("未命名快照", "Untitled snapshot") },
              item.modifiedAt,
              trailing = tr("查看", "View"),
              icon = ZvIcons.History,
            ) { vm.loadHistory(item.index.toInt(), false) }
            if (index < d.history.lastIndex) ZvDivider(startIndent = 48.dp)
          }
        }
        history?.let { h ->
          ZvCard {
            Text(h.title.ifBlank { tr("历史快照", "Snapshot") }, style = ZvType.bodyStrong, color = c.text)
            if (h.password.isBlank()) {
              Text(tr("历史密码已隐藏", "Historical password hidden"), color = c.textMuted, style = ZvType.meta)
              ZvButton(tr("显示历史密码", "Show historical password"), { vm.loadHistory(h.index.toInt(), true) }, secondary = true, icon = ZvIcons.Visibility)
            } else {
              Box(Modifier.fillMaxWidth().clip(ZvShape.control).background(c.surfaceNested).padding(ZvSpace.s3)) {
                PasswordGlyphs(h.password, masked = false, style = ZvType.mono)
              }
              ZvButton(tr("复制历史密码", "Copy historical password"), { vault.copy(h.password, "历史密码") }, tonal = true, icon = ZvIcons.Copy)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
              ZvButton(tr("恢复此版本", "Restore"), { vm.restoreHistory(h.index.toInt()) { onChanged() } }, Modifier.weight(1f))
              ZvButton(tr("删除", "Delete"), { confirmDeleteHistoryIndex = h.index.toInt() }, Modifier.weight(1f), danger = true, secondary = true)
            }
          }
        }
        ZvButton(tr("清空全部历史", "Clear history"), { confirmClearHistory = true }, secondary = true)
      }

      // 危险操作区
      ZvSectionTitle(tr("条目操作", "Actions"))
      if (d.summary.recycled) {
        ZvButton(tr("恢复到根分组", "Restore to root"), { vm.restoreEntry { onChanged(); onBack() } }, icon = ZvIcons.Restore)
        ZvButton(tr("永久删除", "Delete permanently"), { confirmPermanentDelete = true }, danger = true, secondary = true, icon = ZvIcons.DeleteForever)
      } else {
        ZvButton(tr("移入回收站", "Move to trash"), { vm.deleteEntry(false) { onChanged(); onBack() } }, secondary = true, icon = ZvIcons.Delete)
        ZvButton(tr("永久删除", "Delete permanently"), { confirmPermanentDelete = true }, danger = true, secondary = true, icon = ZvIcons.DeleteForever)
      }
    }
  }

  if (confirmPermanentDelete) {
    Confirm(
      title = tr("永久删除此条目？", "Delete permanently?"),
      message = tr("此操作跳过回收站且无法撤销。", "This skips the trash and cannot be undone."),
      confirmLabel = tr("永久删除", "Delete forever"),
      danger = true,
      cancel = { confirmPermanentDelete = false },
      accept = {
        confirmPermanentDelete = false
        vm.deleteEntry(true) { onChanged(); onBack() }
      },
    )
  }
  if (confirmClearHistory) {
    Confirm(
      title = tr("清空全部历史版本？", "Clear all history?"),
      message = tr("该条目的所有旧快照将被移除，不影响当前内容。", "All older snapshots will be removed."),
      confirmLabel = tr("清空历史", "Clear history"),
      danger = true,
      cancel = { confirmClearHistory = false },
      accept = {
        confirmClearHistory = false
        vm.clearHistory { onChanged() }
      },
    )
  }
  confirmDeleteHistoryIndex?.let { index ->
    Confirm(
      title = tr("删除此历史版本？", "Delete this snapshot?"),
      confirmLabel = tr("删除版本", "Delete"),
      danger = true,
      cancel = { confirmDeleteHistoryIndex = null },
      accept = {
        confirmDeleteHistoryIndex = null
        vm.deleteHistory(index)
      },
    )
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
  LaunchedEffect(id) { vm.revealPassword(30) }
  var remaining by remember { mutableIntStateOf(30) }
  LaunchedEffect(Unit) {
    while (remaining > 0) {
      delay(1000)
      remaining--
    }
    onClose()
  }
  Page(tr("全屏大字", "Large text"), onClose) {
    val c = zvColors()
    Column(
      Modifier.fillMaxWidth().padding(top = ZvSpace.s4),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(ZvSpace.s4),
    ) {
      ZvBadge(
        tr("将在 ${remaining}s 后自动关闭", "Auto-closes in ${remaining}s"),
        tone = if (remaining <= 5) ZvTone.Warning else ZvTone.Neutral,
        icon = ZvIcons.Timer,
        mono = true,
      )
      ZvCard(spacing = ZvSpace.s3, contentPadding = PaddingValues(ZvSpace.s6)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
          password?.let {
            PasswordGlyphs(
              value = it,
              masked = false,
              style = ZvType.monoHero.copy(lineHeight = ZvFontSize.xl3 * 1.45f),
              groupByFour = true,
            )
          } ?: Text(tr("读取中…", "Loading…"), color = c.textMuted, style = ZvType.meta)
        }
        ZvCountdownBar(remaining, 30)
      }
      Row(horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
        ZvBadge(tr("字母", "Letters"), tone = ZvTone.Neutral)
        ZvBadge(tr("数字", "Digits"), tone = ZvTone.Info)
        ZvBadge(tr("符号", "Symbols"), tone = ZvTone.Warning)
      }
      ZvButton(tr("复制密码", "Copy password"), { vm.copy("Password", "密码") }, icon = ZvIcons.Copy)
    }
  }
}

@Composable
internal fun VaultRouteScreen(
  root: ProfilesViewModel, vault: OpenVault, listModel: VaultListModel, route: VaultRoute,
  onBack: () -> Unit, onPush: (VaultRoute) -> Unit, onToast: (String) -> Unit, onEntrySaved: (String) -> Unit,
) {
  when (route) {
    is VaultRoute.Detail -> DetailScreen(vault, route.id, false, onBack, { onPush(VaultRoute.Editor(route.id)) }, { onPush(VaultRoute.Large(route.id)) }, { listModel.refresh() }, onToast)
    is VaultRoute.Editor -> EditorScreen(vault, route.id, route.prefill, onBack, onEntrySaved)
    VaultRoute.Groups -> GroupScreen(root, vault, onBack)
    VaultRoute.Conflict -> ConflictScreen(root, vault, onBack)
    is VaultRoute.Large -> LargeScreen(vault, route.id, onBack)
    VaultRoute.ChangePassword -> ChangePasswordScreen(root, vault, onBack)
    VaultRoute.Crypto -> CryptoScreen(root, vault, onBack)
    VaultRoute.Diagnostics -> DiagnosticsScreen(root, vault, onBack)
  }
}
