package com.zerovault.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.*
import androidx.lifecycle.compose.*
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
  Column(Modifier.fillMaxSize().then(if (switch) Modifier.clearAndSetSemantics {} else Modifier)
    .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Spacer(Modifier.height(12.dp))
    BrandMark(64)
    Text(p?.getString("name") ?: "ZeroVault", color = c.text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
    if (p == null) {
      Text(tr("打开现有密码库，或新建一个。", "Open an existing vault or create one."), color = c.textSecondary, style = ZvType.meta)
      Spacer(Modifier.height(8.dp))
      ZvCard { ZvRow(tr("打开本地数据库", "Open a file"), tr("从设备或云盘选择 .kdbx", "Choose a .kdbx file on this device or in cloud storage")) { root.source(Source("local")) } }
      ZvCard { ZvRow(tr("连接 WebDAV", "Connect WebDAV"), tr("使用服务器上的密码库", "Sync a vault from your server")) { root.source(Source("webdav")) } }
      ZvButton(tr("从零新建", "Create a vault"), { root.source(Source("create")) })
    } else key(p.getString("id")) {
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
      Text(if (p.has("webdav")) "WebDAV" else tr("本地文件", "Local file"), color = c.textMuted, style = ZvType.meta)
      if (!keyOnly) ZvField(tr("主密码", "Master password"), password, { password = it }, secret = true, modifier = Modifier.focusRequester(focus))
      if (hasKey) ZvSwitch(tr("仅使用密钥文件", "Key file only"), keyOnly) { keyOnly = it; password = "" }
      if (needsDav) ZvField(tr("WebDAV 密码", "WebDAV password"), webPass, { webPass = it }, true)
      if (needsKey) ZvField(tr("远程密钥文件密码", "Remote key file password"), keyPass, { keyPass = it }, true)
      Feedback(status)
      ZvButton(tr("解锁", "Unlock"), { submit() }, enabled = !status.busy)
      if (bio) ZvButton(tr("生物识别解锁", "Use biometrics"), { submit(true) }, enabled = !status.busy, secondary = true)
      ZvButton(tr("切换密码库", "Switch vault"), { switch = true }, secondary = true, enabled = !status.busy)
      ZvRow(tr("编辑来源", "Edit source")) { root.source(Source(if (p.has("webdav")) "webdav" else "local", editId = p.getString("id"))) }
    }
    state.error?.let { Text(it, color = c.danger) }
  }
  if (switch) ProfileSwitcher(root) { switch = false }
}

@Composable
internal fun ProfileSwitcher(root: ProfilesViewModel, close: () -> Unit) {
  val profiles by root.gateway.profiles.all.collectAsStateWithLifecycle()
  ZvSheet(tr("切换密码库", "Switch vault"), close) {
    profiles.forEach { p ->
      val id = p.getString("id")
      Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { ZvRow(p.getString("name"), if (p.has("webdav")) "WebDAV" else tr("本地文件", "Local file")) { close(); root.select(id) } }
        ZvChip(if (p.optBoolean("isDefault")) tr("默认", "Default") else tr("设为默认", "Set default"), p.optBoolean("isDefault")) { root.default(id) }
      }
    }
    ZvButton(tr("添加密码库", "Add vault"), { close(); root.source(Source("local")) })
  }
}
