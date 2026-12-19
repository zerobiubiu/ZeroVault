package com.zerovault.app.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.zerovault.app.core.ByteEncoding
import com.zerovault.app.ui.model.avatarColorIndex
import com.zerovault.app.ui.theme.*
import kotlin.math.max
import kotlin.math.min

/** 独立业务语言上下文；无 Activity/CompositionLocal 绑定的纯错误模型也能使用。 */
internal val LocalLanguage = staticCompositionLocalOf { "zh-CN" }

@Composable internal fun tr(zh: String, en: String): String =
  if (LocalLanguage.current == "en") en else zh

// 统一使用 core 的 Material 图标（Apache-2.0），避免额外图标字体或 emoji 伪装。
object ZvIcons {
  val Back = Icons.Filled.ArrowBack
  val Lock = Icons.Filled.Lock
  val Unlock = Icons.Filled.Lock
  val Add = Icons.Filled.Add
  val Search = Icons.Filled.Search
  val Favorite = Icons.Filled.Favorite
  val FavoriteBorder = Icons.Filled.FavoriteBorder
  val Delete = Icons.Filled.Delete
  val Edit = Icons.Filled.Edit
  val Copy = Icons.Filled.Share
  val More = Icons.Filled.MoreVert
  val Settings = Icons.Filled.Settings
  val Refresh = Icons.Filled.Refresh
  val Close = Icons.Filled.Close
  val Check = Icons.Filled.Check
  val Warning = Icons.Filled.Warning
  val Visibility = Icons.Filled.Info
  val VisibilityOff = Icons.Filled.Clear
  val Expand = Icons.Filled.Share
  val Attach = Icons.Filled.Share
  val Save = Icons.Filled.Done
  val ArrowUp = Icons.Filled.KeyboardArrowUp
  val ArrowDown = Icons.Filled.KeyboardArrowDown
  val Chevron = Icons.Filled.KeyboardArrowRight
  val Folder = Icons.Filled.List
  val Vault = Icons.Filled.Lock
  val Generator = Icons.Filled.Refresh
  val Home = Icons.Filled.Home
  val History = Icons.Filled.Refresh
  val Cloud = Icons.Filled.Send
  val RefreshSync = Icons.Filled.Refresh
  val Tune = Icons.Filled.Settings
  val Download = Icons.Filled.Share
  val Upload = Icons.Filled.Share
}

@Composable
private fun stateColor(): Color = zvColors().text

@Composable
fun ZvButton(
  label: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  danger: Boolean = false,
  secondary: Boolean = false,
  icon: ImageVector? = null,
) {
  val c = zvColors()
  val bg = if (enabled) when { danger -> c.danger; secondary -> c.actionSubtle; else -> c.action } else c.surfacePressed
  val fg = if (enabled) when { danger -> c.dangerText; secondary -> c.actionSubtleText; else -> c.actionText } else c.textMuted
  Row(
    modifier.fillMaxWidth().defaultMinSize(minHeight = ZvSpace.touch).clip(ZvShape.control).background(bg)
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
  ) {
    if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.padding(end = 8.dp).size(20.dp))
    Text(label, color = fg, style = ZvType.button, textAlign = TextAlign.Center)
  }
}

@Composable
fun ZvIconButton(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) {
  val c = zvColors()
  Box(Modifier.size(ZvSpace.touch).clip(ZvShape.control).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center) {
    Icon(icon, label, tint = if (enabled) c.text else c.textMuted, modifier = Modifier.size(24.dp))
  }
}

@Composable
fun ZvField(
  label: String,
  value: String,
  onValue: (String) -> Unit,
  secret: Boolean = false,
  singleLine: Boolean = true,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  error: String? = null,
  hint: String? = null,
  suffix: (@Composable () -> Unit)? = null,
) {
  val c = zvColors()
  val hiddenLabel = tr("$label 已隐藏", "$label hidden")
  val shownLabel = tr("$label 明文", "$label visible")
  var visible by remember { mutableStateOf(false) }
  val transformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None
  Column(modifier.semantics(mergeDescendants = true) { if (error != null) error(error) }) {
    Text(label, color = if (error != null) c.danger else c.textSecondary, style = ZvType.section,
      modifier = Modifier.padding(bottom = 6.dp))
    BasicTextField(
      value = value, onValueChange = onValue, enabled = enabled, singleLine = singleLine, maxLines = if (singleLine) 1 else 8,
      textStyle = (if (secret) ZvType.password else ZvType.body).copy(color = if (enabled) c.text else c.textMuted),
      visualTransformation = transformation,
      modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = ZvSpace.touch).semantics {
        if (secret) contentDescription = if (visible) shownLabel else hiddenLabel
      }.clip(ZvShape.control).border(1.dp, if (error != null) c.danger else c.borderStrong, ZvShape.control)
        .background(if (enabled) c.surface else c.surfacePressed).padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
      decorationBox = { inner ->
        Row(verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.weight(1f).padding(vertical = 4.dp)) {
            if (value.isEmpty()) Text(hint ?: label, color = c.textMuted, style = if (secret) ZvType.password else ZvType.body)
            inner()
          }
          if (secret) ZvIconButton(if (visible) ZvIcons.VisibilityOff else ZvIcons.Visibility,
            tr(if (visible) "隐藏$label" else "显示$label", if (visible) "Hide $label" else "Show $label"),
            { visible = !visible }, enabled)
          if (suffix != null) suffix()
        }
      },
    )
    error?.let { Text(it, color = c.danger, style = ZvType.meta, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
  }
}

@Composable
fun ZvRow(title: String, subtitle: String? = null, trailing: String? = null, onClick: (() -> Unit)? = null) {
  val c = zvColors()
  Row(Modifier.fillMaxWidth().heightIn(min = ZvSpace.touch).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
    .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(title, color = c.text, style = ZvType.body)
      if (!subtitle.isNullOrBlank()) Text(subtitle, color = c.textMuted, style = ZvType.caption)
    }
    if (trailing != null) Text(trailing, color = c.textSecondary, style = ZvType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (onClick != null) Icon(ZvIcons.Chevron, null, tint = c.textMuted, modifier = Modifier.size(20.dp))
  }
}

@Composable
fun ZvCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  val c = zvColors()
  Column(modifier.fillMaxWidth().clip(ZvShape.card).border(1.dp, c.borderSubtle, ZvShape.card).background(c.surface)
    .padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
fun EntryAvatar(title: String, expired: Boolean, iconId: Int = 0, url: String = "") {
  val swatch = zvAvatars()[avatarColorIndex(title, url)]
  val letter = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
  val expiredText = tr("已过期", "Expired")
  Box(Modifier.size(40.dp).clip(ZvShape.control).background(swatch.bg).semantics(mergeDescendants = true) {
    if (expired) stateDescription = expiredText
  }, contentAlignment = Alignment.Center) {
    Text(letter, color = swatch.fg, style = ZvType.heading)
    if (expired) Box(Modifier.align(Alignment.TopEnd).padding(2.dp).size(8.dp).clip(ZvShape.pill).background(zvColors().danger))
  }
}

@Composable
fun BrandMark(size: Int = 56) {
  val c = zvColors()
  Box(Modifier.size(size.dp).clip(RoundedCornerShape(size * 0.26f)).background(c.action), contentAlignment = Alignment.Center) {
    Canvas(Modifier.size((size * .55f).dp)) {
      val w = this.size.width
      val path = Path().apply {
        moveTo(w * .5f, 0f); lineTo(w * .9f, w * .16f); lineTo(w * .86f, w * .58f)
        cubicTo(w * .83f, w * .8f, w * .68f, w * .94f, w * .5f, w)
        cubicTo(w * .32f, w * .94f, w * .17f, w * .8f, w * .14f, w * .58f); lineTo(w * .1f, w * .16f); close()
      }
      drawPath(path, c.actionText)
      drawCircle(c.action, w * .105f, Offset(w * .5f, w * .42f))
      drawLine(c.action, Offset(w * .5f, w * .47f), Offset(w * .5f, w * .68f), w * .075f)
    }
  }
}

@Composable
fun PasswordGlyphs(value: String, masked: Boolean) {
  val c = zvColors()
  val hidden = tr("密码，已隐藏", "Password hidden")
  if (masked) {
    Text(hidden, color = c.textMuted, style = ZvType.password,
      modifier = Modifier.semantics { contentDescription = hidden })
    return
  }
  val rows = value.chunked(if (value.length > 36) 24 else max(value.length, 1))
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    rows.forEach { row ->
      Row(Modifier.horizontalScroll(rememberScrollState())) {
        row.forEach { ch -> Text(ch.toString(), color = when {
          ch.isDigit() -> c.syntaxDigit; ch.isLetter() -> c.syntaxLetter; else -> c.syntaxSymbol
        }, style = ZvType.password) }
      }
    }
  }
}

@Composable
fun ZvSwitch(title: String, checked: Boolean, enabled: Boolean = true, subtitle: String? = null, onChange: (Boolean) -> Unit) {
  val c = zvColors()
  Row(Modifier.fillMaxWidth().defaultMinSize(48.dp).toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
    .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(title, color = c.text, style = ZvType.body)
      if (subtitle != null) Text(subtitle, color = c.textMuted, style = ZvType.meta)
    }
    Box(Modifier.size(52.dp, 32.dp).clip(ZvShape.pill).background(if (checked) c.action else c.surfacePressed)
      .padding(4.dp), contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
      Box(Modifier.size(24.dp).clip(ZvShape.pill).background(if (checked) c.actionText else c.textMuted))
    }
  }
}

@Composable
fun ZvChip(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
  val c = zvColors()
  Text(label, color = if (selected) c.actionSubtleText else c.textSecondary, style = ZvType.meta,
    modifier = Modifier.defaultMinSize(minHeight = ZvSpace.touch).clip(ZvShape.pill)
      .background(if (selected) c.actionSubtle else c.surface).border(1.dp, if (selected) c.action else c.border, ZvShape.pill)
      .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
      .padding(horizontal = 14.dp, vertical = 12.dp))
}

@Composable
fun ZvSliderRow(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit, step: Int = 1) {
  val c = zvColors()
  Column(Modifier.padding(vertical = 8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(label, Modifier.weight(1f), color = c.text, style = ZvType.body)
      ZvIconButton(ZvIcons.ArrowDown, tr("减少$label", "Decrease $label"), { onChange((value - step).coerceIn(range.first, range.last)) })
      Text(value.toString(), Modifier.widthIn(min = 54.dp).semantics { contentDescription = "$label：$value" }, color = c.text, style = ZvType.password, textAlign = TextAlign.Center)
      ZvIconButton(ZvIcons.ArrowUp, tr("增加$label", "Increase $label"), { onChange((value + step).coerceIn(range.first, range.last)) })
    }
    // 透明热区使用精确的连续拖动值，离散步进通过按钮与音高控制；
    // 值只按 step 发布，防止每帧重算密码。
    val span = (range.last - range.first).coerceAtLeast(1)
    Box(Modifier.padding(horizontal = 8.dp).fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {
      progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), range.first.toFloat()..range.last.toFloat(), span / step)
      setProgress { fraction -> onChange((range.first + (fraction.coerceIn(0f, 1f) * span).toInt() / step * step).coerceIn(range.first, range.last)); true }
    }.pointerInput(value, range, step) {
      detectTapGestures { pos ->
        onChange((range.first + (pos.x / size.width * span).toInt() / step * step).coerceIn(range.first, range.last))
      }
    }) {
      Box(Modifier.align(Alignment.CenterStart).fillMaxWidth().height(4.dp).clip(ZvShape.pill).background(c.borderStrong))
      val progress = ((value - range.first).toFloat() / span).coerceIn(0f, 1f)
      Box(Modifier.fillMaxWidth(progress).height(4.dp).background(c.action).align(Alignment.CenterStart))
      Box(Modifier.fillMaxWidth(progress), contentAlignment = Alignment.CenterEnd) {
        Box(Modifier.size(20.dp).clip(ZvShape.pill).background(c.action).border(2.dp, c.surface, ZvShape.pill))
      }
    }
  }
}

/** 宿主视图树内浮层，安全窗口沿用宿主 FLAG_SECURE 和窗口安全配置。 */
@Composable
fun ZvSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
  val c = zvColors()
  BackHandler(onBack = onClose)
  Box(Modifier.fillMaxSize().background(c.scrim).clickable(role = Role.Button, onClickLabel = tr("关闭", "Close"), onClick = onClose)
    .imePadding(), contentAlignment = Alignment.BottomCenter) {
    Column(Modifier.fillMaxWidth().heightIn(max = 720.dp).clip(ZvShape.sheet).background(c.surface)
      .clickable(enabled = false) {}.navigationBarsPadding().padding(top = 8.dp)) {
      Box(Modifier.fillMaxWidth().height(24.dp).pointerInput(onClose) {
        detectVerticalDragGestures { change, drag ->
          change.consume()
          if (drag > 16f) onClose()
        }
      }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(32.dp, 4.dp).clip(ZvShape.pill).background(c.borderStrong))
      }
      Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, color = c.text, style = ZvType.title)
        ZvIconButton(ZvIcons.Close, tr("关闭", "Close"), onClose)
      }
      Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
  }
}

@Composable
fun ZvDivider() = Box(Modifier.fillMaxWidth().height(1.dp).padding(vertical = 4.dp).background(zvColors().borderSubtle))

@Composable
fun ZvBanner(text: String, error: Boolean = false) {
  val c = zvColors()
  Row(Modifier.fillMaxWidth().clip(ZvShape.control).background(if (error) c.dangerSubtle else c.infoSubtle).padding(12.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
    Icon(ZvIcons.Warning, null, tint = if (error) c.dangerSubtleText else c.infoSubtleText, modifier = Modifier.size(20.dp))
    Text(text, color = if (error) c.dangerSubtleText else c.infoSubtleText, style = ZvType.meta,
      modifier = Modifier.semantics { liveRegion = if (error) LiveRegionMode.Assertive else LiveRegionMode.Polite })
  }
}

@Composable
fun ZvEmpty(title: String, subtitle: String? = null) {
  Column(Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Icon(ZvIcons.Vault, null, tint = zvColors().textMuted, modifier = Modifier.size(36.dp))
    Text(title, color = zvColors().text, style = ZvType.body, textAlign = TextAlign.Center)
    subtitle?.let { Text(it, color = zvColors().textMuted, style = ZvType.meta, textAlign = TextAlign.Center) }
  }
}
