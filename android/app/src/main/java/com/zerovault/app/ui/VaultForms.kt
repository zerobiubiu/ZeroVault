package com.zerovault.app.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zerovault.app.qr.QrScannerActivity
import com.zerovault.app.ui.app.*
import com.zerovault.app.ui.components.*
import com.zerovault.app.ui.model.*
import com.zerovault.app.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import uniffi.vault_ffi.*
import java.io.ByteArrayOutputStream

internal data class EditState(
  var title: String = "",
  var username: String = "",
  var password: String = "",
  var passwordLoaded: Boolean = true,
  var totpLoaded: Boolean = true,
  var url: String = "",
  var notes: String = "",
  var totp: String = "",
  var tags: String = "",
  var groupId: String? = null,
  var expires: Boolean = false,
  var expiryTime: String = "",
  var groups: List<FfiGroup> = emptyList(),
  var existing: List<FfiAttachmentMeta> = emptyList(),
  var customFields: List<FfiFieldPatch> = emptyList(),
  var removedCustomFields: List<String> = emptyList(),
  var protectedFieldNames: List<String> = emptyList(),
  var pendingAttachment: ByteArray? = null,
  var pendingAttachmentName: String = "",
) {
  override fun equals(other: Any?): Boolean = this === other
  override fun hashCode(): Int = System.identityHashCode(this)
}

internal class EditorModel(private val vault: OpenVault, private val entryId: String?) : ViewModel() {
  val state = MutableStateFlow(EditState())
  val error = MutableStateFlow<String?>(null)
  val busy = MutableStateFlow(false)
  init {
    viewModelScope.launch {
      try {
        val groups = vault.read { it.listGroups() }
        if (entryId == null) state.update { it.copy(groups = groups) }
        else {
          val d = vault.read { it.entryDetail(entryId) }
          var loadWarning: String? = null
          suspend fun readFieldOrNull(key: String): String? = try {
            vault.read { it.readField(entryId, key) }
          } catch (e: Exception) {
            loadWarning = e.explain()
            null
          }
          val pass = readFieldOrNull("Password")
          val totp = readFieldOrNull("otp")
          loadWarning?.let { error.value = it }
          state.update {
            it.copy(
              title = d.summary.title, username = d.summary.username, password = pass.orEmpty(), passwordLoaded = pass != null,
              url = d.summary.url, notes = d.notes, totp = totp.orEmpty(), totpLoaded = totp != null,
              tags = d.summary.tags.joinToString(", "), groupId = d.summary.groupId,
              expires = d.summary.expires, expiryTime = d.summary.expiryTime.orEmpty(),
              groups = groups, existing = d.attachments,
              customFields = editableCustomFieldPatches(d.customFields),
              protectedFieldNames = protectedCustomFieldKeys(d.customFields),
            )
          }
        }
      } catch (e: Exception) { error.value = e.explain() }
    }
  }

  fun update(edit: (EditState) -> EditState) { state.value = edit(state.value).copy().let { it } }
  fun set(edit: (EditState) -> Unit) { val next = state.value.also(edit); state.value = next.copy() }

  fun chooseAttachment(bytes: ByteArray, name: String) = set { it.pendingAttachment = bytes; it.pendingAttachmentName = name }

  fun save(onSaved: (String) -> Unit) {
    if (busy.value) return
    busy.value = true
    error.value = null
    viewModelScope.launch {
      try {
        val s = state.value
        val totpRaw = withContext(Dispatchers.IO) {
          if (s.totp.isBlank()) "" else runCatching {
            parseTotpEntries(s.totp, FfiTotpParseOptions(FfiTotpEncoding.AUTO, null, null, null, false, null, s.title.ifBlank { null })).firstOrNull()?.uri
          }.getOrNull() ?: s.totp.trim()
        }
        val input = FfiEntryInput(
          id = entryId, groupId = s.groupId, title = s.title.trim().ifBlank { "未命名条目" }, username = s.username, url = s.url,
          notes = s.notes, iconId = null, tags = s.tags.split(',').map { it.trim() }.filter { it.isNotBlank() },
          password = editableSecretUpdate(s.password, s.passwordLoaded),
          totpUri = editableSecretUpdate(totpRaw, s.totpLoaded),
          expires = s.expires,
          expiryTime = s.expiryTime.trim().ifEmpty { null },
          customFields = buildCustomFieldPatches(s.customFields, s.removedCustomFields),
        )
        val id = vault.edit { session ->
          val summary = session.upsertEntry(input)
          s.pendingAttachment?.let { bytes -> session.addAttachment(summary.id, s.pendingAttachmentName.ifBlank { "attachment" }, bytes) }
          summary.id
        }
        s.pendingAttachment?.fill(0)
        onSaved(id)
      } catch (e: Exception) { error.value = e.explain() } finally { busy.value = false }
    }
  }
}

@Composable
internal fun EditorScreen(vault: OpenVault, entryId: String?, prefill: String, onBack: () -> Unit, onSaved: (String) -> Unit) {
  val model = scoped(vault.id, entryId) { EditorModel(vault, entryId) }
  val state by model.state.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  val busy by model.busy.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val scanTotp = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    result.data?.getStringExtra(QrScannerActivity.EXTRA_QR_TEXT)?.takeIf { it.isNotBlank() }?.let { scanned ->
      model.set { it.totp = scanned }
    }
  }
  val openAttachment = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    uri?.let {
      runCatching {
        context.contentResolver.openInputStream(it)?.use { input ->
          val out = ByteArrayOutputStream(); val b = ByteArray(8192)
          while (true) { val n = input.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > 8 * 1024 * 1024) error("附件超过 8 MiB") }
          val displayName = context.contentResolver.query(it, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
          } ?: it.lastPathSegment ?: "attachment"
          model.chooseAttachment(out.toByteArray(), displayName)
        } ?: error("无法读取附件")
      }.onFailure { model.error.value = it.message ?: "附件读取失败" }
    }
  }
  var confirmLeave by remember { mutableStateOf(false) }
  var newFieldKey by remember { mutableStateOf("") }
  var newFieldValue by remember { mutableStateOf("") }
  var newFieldProtected by remember { mutableStateOf(false) }
  BackHandler { if (!busy) onBack() }
  Page(if (entryId == null) tr("新建条目", "New entry") else tr("编辑条目", "Edit entry"), if (!busy) onBack else null) {
    val c = zvColors()
    if (error != null) ZvBanner(error!!, true)
    ZvSectionTitle(tr("基本信息", "Basics"))
    ZvCard {
      ZvField(tr("标题", "Title"), state.title, { v -> model.set { it.title = v } })
      ZvField(tr("用户名", "Username"), state.username, { v -> model.set { it.username = v } })
      ZvField(tr("密码", "Password"), state.password, { v -> model.set { it.password = v } }, secret = true)
      ZvField(tr("网址", "URL"), state.url, { v -> model.set { it.url = v } })
      ZvField(tr("备注", "Notes"), state.notes, { v -> model.set { it.notes = v } }, singleLine = false)
      ZvField(tr("标签（逗号分隔）", "Tags (comma separated)"), state.tags, { v -> model.set { it.tags = v } })
    }
    ZvSectionTitle(tr("双因素认证 (2FA)", "Two-factor authentication"))
    ZvCard {
      ZvField(tr("2FA 密钥或 otpauth 链接", "2FA secret or otpauth URI"), state.totp, { v -> model.set { it.totp = v } })
      ZvButton(tr("扫描二维码导入 2FA", "Scan QR code for 2FA"), { scanTotp.launch(android.content.Intent(context, QrScannerActivity::class.java)) }, secondary = true, icon = ZvIcons.Qr)
    }
    ZvSectionTitle(tr("分组与到期", "Group & expiry"))
    ZvCard {
      ZvSwitch(tr("设置到期日", "Set expiry"), state.expires) { v -> model.set { it.expires = v } }
      if (state.expires) ZvField(tr("到期时间（ISO）", "Expiry (ISO)"), state.expiryTime, { v -> model.set { it.expiryTime = v } })
      if (state.groups.isNotEmpty()) {
        Text(tr("所属分组", "Group"), color = c.textSecondary, style = ZvType.label)
        ChipsWrap {
          state.groups.forEach { group -> ZvChip(group.name, state.groupId == group.id, horizontalPadding = 12.dp) { model.set { it.groupId = group.id } } }
        }
      }
    }
    ZvSectionTitle(tr("自定义字段", "Custom fields"))
    ZvCard {
      if (state.protectedFieldNames.isNotEmpty()) {
        Text(tr("受保护字段（不在编辑页展开，保持不变）：${state.protectedFieldNames.joinToString("、")}", "Protected fields preserved untouched: ${state.protectedFieldNames.joinToString(", ")}"), color = c.textMuted, style = ZvType.meta)
      }
      if (state.customFields.isNotEmpty()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
          state.customFields.forEachIndexed { index, field ->
            ZvRow(field.key, field.value.orEmpty(), tr("删除", "Remove"), icon = ZvIcons.Key) {
              model.set { s ->
                s.customFields = s.customFields.filterNot { it.key == field.key }
                s.removedCustomFields = (s.removedCustomFields + field.key).distinct()
              }
            }
            if (index < state.customFields.lastIndex) ZvDivider()
          }
        }
      }
      ZvField(tr("新字段名", "New field name"), newFieldKey, { newFieldKey = it })
      ZvField(tr("新字段值", "New field value"), newFieldValue, { newFieldValue = it }, secret = newFieldProtected)
      ZvSwitch(tr("受保护字段（按需显示）", "Protected field (reveal on demand)"), newFieldProtected) { newFieldProtected = it }
      ZvButton(tr("添加自定义字段", "Add custom field"), {
        val key = newFieldKey.trim()
        if (key.isNotEmpty() && !key.equals("otp", true) && !key.equals("totp", true) &&
          state.protectedFieldNames.none { it.equals(key, true) }) {
          model.set { s ->
            s.customFields = s.customFields.filterNot { it.key == key } + FfiFieldPatch(key, newFieldValue, newFieldProtected)
            s.removedCustomFields = s.removedCustomFields.filterNot { it.equals(key, true) }
          }
          newFieldKey = ""; newFieldValue = ""; newFieldProtected = false
        }
      }, enabled = newFieldKey.isNotBlank(), secondary = true, icon = ZvIcons.Add)
    }
    ZvSectionTitle(tr("附件", "Attachments"))
    ZvCard {
      if (state.existing.isNotEmpty()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
          state.existing.forEachIndexed { index, meta ->
            ZvRow(meta.name, "${meta.size} B", showChevron = false, icon = ZvIcons.File)
            if (index < state.existing.lastIndex) ZvDivider()
          }
        }
      }
      ZvButton(tr("添加附件（≤ 8 MiB）", "Add attachment (≤ 8 MiB)"), { openAttachment.launch(arrayOf("*/*")) }, secondary = true, icon = ZvIcons.File)
      state.pendingAttachment?.let { bytes -> ZvBanner(tr("待保存附件：${state.pendingAttachmentName}（${bytes.size} 字节）", "Attachment pending: ${state.pendingAttachmentName} (${bytes.size} bytes)")) }
    }
    if (vault.readOnly) ZvBanner(tr("只读模式已开启", "Read-only mode is on"), true)
    ZvButton(tr("保存", "Save"), { model.save(onSaved) }, enabled = !busy && !vault.readOnly, icon = ZvIcons.Check)
  }
}

internal class GeneratorModel(private val vault: OpenVault) : ViewModel() {
  val value = MutableStateFlow("")
  val report = MutableStateFlow<FfiStrengthReport?>(null)
  val error = MutableStateFlow<String?>(null)
  private var generateJob: Job? = null

  fun generate(mode: String, length: Int, words: Int, uppercase: Boolean, lowercase: Boolean, digits: Boolean, symbols: Boolean, exclude: Boolean) {
    generateJob?.cancel()
    generateJob = viewModelScope.launch {
      try {
        error.value = null
        val (result, strength) = withContext(Dispatchers.IO) {
          val generated = when (mode) {
            "phrase" -> uniffi.vault_ffi.generatePassphrase(FfiPassphraseOptions(words.toUInt(), "-", true, true))
            "pin" -> uniffi.vault_ffi.generatePin(length.toUInt())
            else -> uniffi.vault_ffi.generatePassword(FfiPasswordOptions(length.toUInt(), uppercase, lowercase, digits, symbols, exclude))
          }
          generated to uniffi.vault_ffi.evaluatePassword(generated)
        }
        if (!isActive) return@launch
        value.value = result
        report.value = strength
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        value.value = ""
        report.value = null
        error.value = e.explain()
      }
    }
  }
  fun copy() { if (value.value.isNotEmpty()) vault.copy(value.value, "生成的密码") }
}

@Composable
private fun strengthLabel(raw: String): String = when (raw) {
  "空密码" -> tr("空密码", "Empty")
  "极弱" -> tr("极弱", "Very weak")
  "较弱" -> tr("较弱", "Weak")
  "一般" -> tr("一般", "Fair")
  "强" -> tr("强", "Strong")
  "极强" -> tr("极强", "Very strong")
  else -> raw
}

@Composable
internal fun GeneratorScreen(root: ProfilesViewModel, vault: OpenVault, onUse: (String) -> Unit) {
  val model = scoped(vault.id) { GeneratorModel(vault) }
  val value by model.value.collectAsStateWithLifecycle()
  val report by model.report.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  var mode by remember { mutableStateOf("password") }
  var length by remember { mutableIntStateOf(20) }
  var pinLength by remember { mutableIntStateOf(6) }
  var words by remember { mutableIntStateOf(6) }
  var upper by remember { mutableStateOf(true) }
  var lower by remember { mutableStateOf(true) }
  var digits by remember { mutableStateOf(true) }
  var symbols by remember { mutableStateOf(true) }
  var exclude by remember { mutableStateOf(true) }
  fun regenerate() = model.generate(mode, if (mode == "pin") pinLength else length, words, upper, lower, digits, symbols, exclude)
  LaunchedEffect(mode, length, pinLength, words, upper, lower, digits, symbols, exclude) { regenerate() }
  PageFixed(tr("生成器", "Generator"), actions = {
    ZvIconButton(ZvIcons.Lock, tr("锁定密码库", "Lock vault"), { root.lock() })
  }) {
    val c = zvColors()
    val current = when (mode) { "phrase" -> words; "pin" -> pinLength; else -> length }
    val unit = when (mode) { "phrase" -> tr(" 词", " words"); "pin" -> tr(" 位", " digits"); else -> tr(" 位", " chars") }
    val summary = when (mode) {
      "phrase" -> tr("$words 词", "$words words")
      "pin" -> tr("$pinLength 位", "$pinLength digits")
      else -> tr("$length 位", "$length chars")
    }
    val presets = when (mode) {
      "phrase" -> listOf(4, 5, 6, 8, 10, 12)
      "pin" -> listOf(4, 6, 8, 12, 16)
      else -> listOf(12, 16, 20, 24, 32, 48)
    }
    fun setCurrent(next: Int) = when (mode) {
      "phrase" -> words = next
      "pin" -> pinLength = next
      else -> length = next
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
      Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight()) {
        Box(Modifier.fillMaxWidth().zIndex(1f).padding(horizontal = 16.dp, vertical = 8.dp)) {
          ZvSegmented(
            listOf("password" to tr("密码", "Password"), "phrase" to tr("词组", "Passphrase"), "pin" to "PIN"),
            mode,
          ) { mode = it }
        }
        Column(
          Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          ZvCard(spacing = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Text(tr("生成结果", "Generated"), color = c.textSecondary, style = ZvType.label, modifier = Modifier.weight(1f))
              ZvBadge(summary)
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) {
              if (value.isEmpty()) Text(tr("正在生成…", "Generating…"), color = c.textMuted, style = ZvType.meta)
              else PasswordGlyphs(
                value, false,
                style = ZvType.password.copy(fontSize = ZvFontSize.xl, lineHeight = ZvFontSize.xl * 1.5f),
                singleLine = true,
              )
            }
            report?.let { r ->
              val (meterColor, fraction) = when (r.label) {
                "极强" -> c.success to 1f
                "强" -> c.success to 0.8f
                "一般" -> c.warning to 0.55f
                "较弱" -> c.danger to 0.35f
                "极弱" -> c.danger to 0.18f
                else -> c.textMuted to 0.08f
              }
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strengthLabel(r.label), color = meterColor, style = ZvType.label, modifier = Modifier.weight(1f))
                Text("${r.entropyBits} bit", color = c.textMuted, style = ZvType.caption)
              }
              Box(Modifier.fillMaxWidth().height(6.dp).clip(ZvShape.pill).background(c.surfaceSunken)) {
                Box(Modifier.fillMaxWidth(fraction).height(6.dp).clip(ZvShape.pill).background(meterColor))
              }
            }
          }
          if (error != null) ZvBanner(error!!, true)
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ZvButton(tr("重新生成", "Regenerate"), { regenerate() }, Modifier.weight(1f), secondary = true, icon = ZvIcons.Refresh)
            ZvButton(tr("复制", "Copy"), { model.copy() }, Modifier.weight(1f), secondary = true, icon = ZvIcons.Copy, enabled = value.isNotEmpty())
          }
          ZvButton(tr("用此密码新建条目", "Use in new entry"), { if (value.isNotEmpty()) onUse(value) }, enabled = value.isNotEmpty(), icon = ZvIcons.Add)
          ZvSectionTitle(tr("生成选项", "Options"))
          ZvCard(spacing = 12.dp) {
            when (mode) {
              "phrase" -> ZvSliderRow(tr("词数", "Words"), words, 4..12, { words = it }, unit = unit)
              "pin" -> ZvSliderRow(tr("位数", "Digits"), pinLength, 4..16, { pinLength = it }, unit = unit)
              else -> ZvSliderRow(tr("长度", "Length"), length, 8..64, { length = it }, unit = unit)
            }
            Text(tr("快捷预设", "Presets"), color = c.textSecondary, style = ZvType.label)
            ChipsWrap {
              presets.forEach { n -> ZvChip(n.toString(), current == n, horizontalPadding = 12.dp) { setCurrent(n) } }
            }
            if (mode == "password") {
              Text(tr("字符集", "Character sets"), color = c.textSecondary, style = ZvType.label)
              ChipsWrap {
                ZvChip("A-Z", upper, horizontalPadding = 12.dp) { upper = !upper }
                ZvChip("a-z", lower, horizontalPadding = 12.dp) { lower = !lower }
                ZvChip("0-9", digits, horizontalPadding = 12.dp) { digits = !digits }
                ZvChip("!@#", symbols, horizontalPadding = 12.dp) { symbols = !symbols }
                ZvChip(tr("排除易混淆", "No ambiguous"), exclude, horizontalPadding = 12.dp) { exclude = !exclude }
              }
            }
          }
          Spacer(Modifier.height(124.dp))
        }
      }
      Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp)
          .background(Brush.verticalGradient(listOf(Color.Transparent, c.background.copy(alpha = 0.92f), c.background))),
      )
    }
  }
}
