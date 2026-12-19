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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zerovault.app.qr.QrScannerActivity
import com.zerovault.app.ui.app.*
import com.zerovault.app.ui.components.*
import com.zerovault.app.ui.model.*
import com.zerovault.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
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
    if (error != null) ZvBanner(error!!, true)
    ZvField(tr("标题", "Title"), state.title, { v -> model.set { it.title = v } })
    ZvField(tr("用户名", "Username"), state.username, { v -> model.set { it.username = v } })
    ZvField(tr("密码", "Password"), state.password, { v -> model.set { it.password = v } }, secret = true)
    ZvField("URL", state.url, { v -> model.set { it.url = v } })
    ZvField(tr("备注", "Notes"), state.notes, { v -> model.set { it.notes = v } }, singleLine = false)
    ZvField(tr("标签（逗号分隔）", "Tags (comma separated)"), state.tags, { v -> model.set { it.tags = v } })
    ZvField(tr("2FA 密钥或 otpauth 链接", "2FA secret or otpauth URI"), state.totp, { v -> model.set { it.totp = v } })
    ZvButton(tr("扫描二维码导入 2FA", "Scan QR code for 2FA"), { scanTotp.launch(android.content.Intent(context, QrScannerActivity::class.java)) }, secondary = true)
    ZvSwitch(tr("设置到期日", "Set expiry"), state.expires) { v -> model.set { it.expires = v } }
    if (state.expires) ZvField(tr("到期时间（ISO）", "Expiry (ISO)"), state.expiryTime, { v -> model.set { it.expiryTime = v } })
    if (state.groups.isNotEmpty()) {
      Text(tr("所属分组", "Group"), color = zvColors().textSecondary, style = ZvType.section)
      Chips {
        state.groups.forEach { group -> ZvChip(group.name, state.groupId == group.id) { model.set { it.groupId = group.id } } }
      }
    }
    Text(tr("自定义字段", "Custom fields"), color = zvColors().textSecondary, style = ZvType.section)
    if (state.protectedFieldNames.isNotEmpty()) {
      Text(tr("受保护字段（不在编辑页展开，保持不变）：${state.protectedFieldNames.joinToString("、")}", "Protected fields preserved untouched: ${state.protectedFieldNames.joinToString(", ")}"), color = zvColors().textMuted, style = ZvType.meta)
    }
    state.customFields.forEach { field ->
      ZvRow(field.key, field.value.orEmpty(), tr("删除", "Remove")) {
        model.set { s ->
          s.customFields = s.customFields.filterNot { it.key == field.key }
          s.removedCustomFields = (s.removedCustomFields + field.key).distinct()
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
    }, enabled = newFieldKey.isNotBlank(), secondary = true)
    state.existing.forEach { meta -> ZvRow(meta.name, "${meta.size} B") }
    ZvButton(tr("添加附件（≤ 8 MiB）", "Add attachment (≤ 8 MiB)"), { openAttachment.launch(arrayOf("*/*")) }, secondary = true)
    state.pendingAttachment?.let { bytes -> ZvBanner(tr("待保存附件：${state.pendingAttachmentName}（${bytes.size} 字节）", "Attachment pending: ${state.pendingAttachmentName} (${bytes.size} bytes)")) }
    if (vault.readOnly) ZvBanner(tr("只读模式已开启", "Read-only mode is on"), true)
    ZvButton(tr("保存", "Save"), { model.save(onSaved) }, enabled = !busy && !vault.readOnly)
  }
}

internal class GeneratorModel(private val vault: OpenVault) : ViewModel() {
  val value = MutableStateFlow("")
  val report = MutableStateFlow<FfiStrengthReport?>(null)
  val error = MutableStateFlow<String?>(null)
  fun generate(mode: String, length: Int, words: Int, uppercase: Boolean, lowercase: Boolean, digits: Boolean, symbols: Boolean, exclude: Boolean) {
    viewModelScope.launch {
      try {
        error.value = null
        val result = withContext(Dispatchers.IO) {
          when (mode) {
            "phrase" -> uniffi.vault_ffi.generatePassphrase(FfiPassphraseOptions(words.toUInt(), "-", true, true))
            "pin" -> uniffi.vault_ffi.generatePin(length.toUInt())
            else -> uniffi.vault_ffi.generatePassword(FfiPasswordOptions(length.toUInt(), uppercase, lowercase, digits, symbols, exclude))
          }
        }
        value.value = result
        report.value = uniffi.vault_ffi.evaluatePassword(result)
      } catch (e: Exception) { error.value = e.explain() }
    }
  }
  fun copy() { vault.copy(value.value, "生成的密码") }
}

@Composable
internal fun GeneratorScreen(root: ProfilesViewModel, vault: OpenVault, onUse: (String) -> Unit) {
  val model = scoped(vault.id) { GeneratorModel(vault) }
  val value by model.value.collectAsStateWithLifecycle()
  val report by model.report.collectAsStateWithLifecycle()
  val error by model.error.collectAsStateWithLifecycle()
  var mode by remember { mutableStateOf("password") }
  var length by remember { mutableIntStateOf(20) }
  var words by remember { mutableIntStateOf(6) }
  var upper by remember { mutableStateOf(true) }
  var lower by remember { mutableStateOf(true) }
  var digits by remember { mutableStateOf(true) }
  var symbols by remember { mutableStateOf(true) }
  var exclude by remember { mutableStateOf(true) }
  LaunchedEffect(mode, length, words, upper, lower, digits, symbols, exclude) { model.generate(mode, length, words, upper, lower, digits, symbols, exclude) }
  Page(tr("生成器", "Generator")) {
    Chips {
      listOf("password" to tr("密码", "Password"), "phrase" to tr("词组", "Passphrase"), "pin" to "PIN").forEach { (id, label) ->
        ZvChip(label, mode == id) { mode = id }
      }
    }
    if (mode == "phrase") ZvSliderRow(tr("词数", "Words"), words, 4..12, { words = it })
    else ZvSliderRow(if (mode == "pin") tr("位数", "Digits") else tr("长度", "Length"), length, if (mode == "pin") 4..16 else 8..64, { length = it })
    if (mode == "password") {
      Chips {
        ZvChip("A-Z", upper) { upper = !upper }
        ZvChip("a-z", lower) { lower = !lower }
        ZvChip("0-9", digits) { digits = !digits }
        ZvChip("!@#", symbols) { symbols = !symbols }
        ZvChip(tr("排除易混淆", "No ambiguous"), exclude) { exclude = !exclude }
      }
    }
    if (error != null) ZvBanner(error!!, true)
    ZvCard {
      PasswordGlyphs(value, false)
      report?.let { r -> Text("${r.label} · ${r.entropyBits} bit", color = zvColors().textSecondary, style = ZvType.meta) }
    }
    ZvButton(tr("复制", "Copy"), { model.copy() }, secondary = true)
    ZvButton(tr("用此密码新建条目", "Use in new entry"), { if (value.isNotEmpty()) onUse(value) })
  }
}
