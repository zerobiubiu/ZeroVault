package com.zerovault.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.zerovault.app.security.WebDavSecrets
import com.zerovault.app.ui.app.*
import com.zerovault.app.ui.components.*
import com.zerovault.app.ui.theme.*
import org.json.JSONObject

@Composable
internal fun UnlockScreen(root: ProfilesViewModel, state: StartState) {
  val profiles by root.gateway.profiles.all.collectAsStateWithLifecycle()
  val p = profiles.find { it.getString("id") == state.selected } ?: profiles.firstOrNull()
  val activity = LocalActivity.current as? FragmentActivity
  val vm = scoped(p?.getString("id")) { UnlockViewModel(root.gateway) }
  val status by vm.status.collectAsStateWithLifecycle()
  var switch by remember { mutableStateOf(false) }
  val c = zvColors()
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(switch) {
    if (switch) {
      focusManager.clearFocus()
      keyboard?.hide()
    }
  }
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(
      Modifier.widthIn(max = 460.dp).fillMaxWidth().fillMaxHeight()
        .windowInsetsPadding(WindowInsets.safeDrawing)
        .then(if (switch) Modifier.clearAndSetSemantics {} else Modifier)
        .verticalScroll(rememberScrollState()).padding(horizontal = ZvSpace.s5, vertical = ZvSpace.s6),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(ZvSpace.s4),
    ) {
      Spacer(Modifier.height(ZvSpace.s2))
      VaultHeroMark(size = if (p == null) 64 else 56)
      if (p == null) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
          Text("ZeroVault", color = c.text, style = ZvType.display)
          Text(
            tr("离线优先的 KeePass 密码库，密文始终由你掌控。", "Offline-first KeePass vault. Your ciphertext stays yours."),
            color = c.textSecondary, style = ZvType.meta, textAlign = TextAlign.Center,
          )
        }
        Spacer(Modifier.height(ZvSpace.s2))
        ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
          ZvRow(
            tr("打开本地数据库", "Open a file"),
            tr("从设备或云盘选择 .kdbx", "Choose a .kdbx file on this device or cloud drive"),
            icon = ZvIcons.FolderOpen,
          ) { root.source(Source("local")) }
          ZvDivider(startIndent = 48.dp)
          ZvRow(
            tr("连接 WebDAV", "Connect WebDAV"),
            tr("从自建服务器同步密码库", "Sync a vault from your server"),
            icon = ZvIcons.Cloud,
          ) { root.source(Source("webdav")) }
        }
        ZvButton(tr("新建密码库", "Create a vault"), { root.source(Source("create")) }, icon = ZvIcons.Add)
      } else {
        val remote = p.has("webdav")
        val syncState = p.optJSONObject("syncMeta")?.optString("state") ?: "unknown"
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
          Text(p.getString("name"), color = c.text, style = ZvType.display, textAlign = TextAlign.Center)
          Row(horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2), verticalAlignment = Alignment.CenterVertically) {
            ZvBadge(
              if (remote) "WebDAV" else tr("本地文件", "Local file"),
              tone = if (remote) ZvTone.Info else ZvTone.Neutral,
              icon = if (remote) ZvIcons.Cloud else ZvIcons.Folder,
            )
            if (syncState == "conflict") {
              ZvBadge(tr("有冲突", "Conflict"), tone = ZvTone.Danger, icon = ZvIcons.SyncProblem)
            } else if (syncState == "dirty" || syncState == "offline-dirty") {
              ZvBadge(tr("待上传", "Pending"), tone = ZvTone.Warning, icon = ZvIcons.Sync)
            }
          }
        }
        key(p.getString("id")) {
          var password by remember { mutableStateOf("") }
          var keyOnly by remember { mutableStateOf(p.optString("lastPasswordMode") == "no-password") }
          var webPass by remember { mutableStateOf("") }
          var keyPass by remember { mutableStateOf("") }
          val source = p.optJSONObject("keyFileSource") ?: JSONObject()
          val hasKey = source.optString("kind", source.optString("type", "none")) != "none"
          val needsDav = p.has("webdav") && !p.optBoolean("hasCachedWebDavPassword")
          val needsKey = source.optString("kind") == "webdav" && !source.optBoolean("useSameAuthAsVault") && !p.optBoolean("hasCachedRemoteKeyFile")
          val bio = p.optBoolean("biometricEnabled")
          val focus = remember { FocusRequester() }
          fun submit(withBio: Boolean = false) {
            root.attempted()
            vm.unlock(p, if (keyOnly) null else password, WebDavSecrets(webPass.takeIf { needsDav }, keyPass.takeIf { needsKey }), activity.takeIf { withBio })
            password = ""; webPass = ""; keyPass = ""
          }
          val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
          LaunchedEffect(lifecycle, state.automatic) {
            if (lifecycle != Lifecycle.State.RESUMED || !state.automatic || status.busy) return@LaunchedEffect
            when {
              bio -> submit(true)
              !needsDav && !needsKey && (keyOnly || p.optString("lastPasswordMode") == "empty-password") -> submit()
              else -> { root.attempted(); if (!keyOnly) focus.requestFocus() }
            }
          }
          ZvCard(spacing = ZvSpace.s4) {
            if (!keyOnly) ZvField(
              tr("主密码", "Master password"),
              password,
              { password = it },
              secret = true,
              leadingIcon = ZvIcons.Key,
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
              keyboardActions = KeyboardActions(onDone = { if (!status.busy) submit() }),
              modifier = Modifier.focusRequester(focus),
            )
            if (hasKey) ZvSwitch(
              tr("仅使用密钥文件", "Key file only"),
              keyOnly,
              subtitle = if (keyOnly) tr("不传入主密码组件", "No master password component") else null,
            ) { keyOnly = it; password = "" }
            if (needsDav) ZvField(tr("WebDAV 密码", "WebDAV password"), webPass, { webPass = it }, secret = true, leadingIcon = ZvIcons.Cloud)
            if (needsKey) ZvField(tr("远程密钥文件密码", "Remote key file password"), keyPass, { keyPass = it }, secret = true, leadingIcon = ZvIcons.Key)
            Feedback(status)
            ZvButton(tr("解锁", "Unlock"), { submit() }, enabled = !status.busy, icon = ZvIcons.LockOpen)
            if (bio) ZvButton(
              tr("生物识别快捷解锁", "Use biometrics"),
              { submit(true) },
              enabled = !status.busy,
              tonal = true,
              icon = ZvIcons.Fingerprint,
            )
          }
          Column(Modifier.fillMaxWidth()) {
            ZvDivider()
            ZvRow(
              tr("编辑来源", "Edit source"),
              trailing = if (remote) "WebDAV" else tr("本地文件", "Local file"),
              icon = ZvIcons.Edit,
            ) { root.source(Source(if (remote) "webdav" else "local", editId = p.getString("id"))) }
            ZvDivider(startIndent = 48.dp)
            ZvRow(
              tr("切换或添加密码库", "Switch or add vault"),
              trailing = tr("${profiles.size} 个", "${profiles.size}"),
              icon = ZvIcons.Vault,
            ) { if (!status.busy) switch = true }
          }
        }
      }
      state.error?.let { ZvBanner(it, tone = ZvTone.Danger) }
      Spacer(Modifier.height(ZvSpace.s4))
    }
  }
  if (switch) ProfileSwitcher(root) { switch = false }
}

/** 精密金库同心刻度环标志：低调细线几何装饰，强化安全仪表气质。 */
@Composable
private fun VaultHeroMark(size: Int) {
  val ringColor = zvColors().border
  val innerRing = zvColors().action.copy(alpha = 0.22f)
  Box(Modifier.size((size + 52).dp), contentAlignment = Alignment.Center) {
    Canvas(Modifier.fillMaxSize()) {
      val radius = this.size.minDimension / 2f
      drawCircle(ringColor, radius * 0.96f, style = Stroke(width = 1.dp.toPx()))
      drawCircle(innerRing, radius * 0.78f, style = Stroke(width = 1.dp.toPx()))
    }
    BrandMark(size)
  }
}

@Composable
internal fun ProfileSwitcher(root: ProfilesViewModel, close: () -> Unit) {
  val profiles by root.gateway.profiles.all.collectAsStateWithLifecycle()
  ZvSheet(tr("切换密码库", "Switch vault"), close) {
    if (profiles.isEmpty()) {
      Text(tr("还没有密码库。", "No vaults yet."), color = zvColors().textMuted, style = ZvType.meta)
    } else {
      ZvCard(spacing = 0.dp, contentPadding = PaddingValues(horizontal = ZvSpace.s4, vertical = ZvSpace.s1)) {
        profiles.forEachIndexed { index, p ->
          val id = p.getString("id")
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
            Box(Modifier.weight(1f)) {
              ZvRow(
                p.getString("name"),
                if (p.has("webdav")) "WebDAV" else tr("本地文件", "Local file"),
                showChevron = false,
                icon = if (p.has("webdav")) ZvIcons.Cloud else ZvIcons.Folder,
              ) { close(); root.select(id) }
            }
            ZvChip(
              if (p.optBoolean("isDefault")) tr("默认", "Default") else tr("设为默认", "Set default"),
              p.optBoolean("isDefault"),
              horizontalPadding = ZvSpace.s3,
            ) { root.default(id) }
          }
          if (index < profiles.lastIndex) ZvDivider(startIndent = 48.dp)
        }
      }
    }
    ZvButton(tr("添加密码库", "Add vault"), { close(); root.source(Source("local")) }, icon = ZvIcons.Add)
  }
}
