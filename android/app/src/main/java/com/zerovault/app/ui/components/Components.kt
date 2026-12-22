package com.zerovault.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.zerovault.app.ui.model.avatarColorIndex
import com.zerovault.app.ui.theme.*
import kotlin.math.min
import kotlin.math.roundToInt

/** 独立业务语言上下文；无 Activity/CompositionLocal 绑定的纯错误模型也能使用。 */
internal val LocalLanguage = staticCompositionLocalOf { "zh-CN" }

@Composable internal fun tr(zh: String, en: String): String =
  if (LocalLanguage.current == "en") en else zh

/** 统一使用 Material Rounded 图标（Apache-2.0），保持同一套视觉语言。 */
object ZvIcons {
  val Back = Icons.AutoMirrored.Filled.ArrowBack
  val Lock = Icons.Rounded.Lock
  val LockOpen = Icons.Rounded.LockOpen
  val Add = Icons.Rounded.Add
  val Remove = Icons.Rounded.Remove
  val Favorite = Icons.Rounded.Favorite
  val Star = Icons.Rounded.Star
  val StarOutline = Icons.Rounded.StarBorder
  val Delete = Icons.Rounded.DeleteOutline
  val Settings = Icons.Rounded.Settings
  val Refresh = Icons.Rounded.Refresh
  val Close = Icons.Rounded.Close
  val Warning = Icons.Rounded.WarningAmber
  val ArrowUp = Icons.Rounded.KeyboardArrowUp
  val ArrowDown = Icons.Rounded.KeyboardArrowDown
  val Chevron = Icons.AutoMirrored.Filled.KeyboardArrowRight
  val Vault = Icons.Rounded.Shield
  val TabVault = Icons.Rounded.VpnKey
  val TabGenerator = Icons.Rounded.AutoAwesome
  val AutoAwesome = Icons.Rounded.AutoAwesome
  val Search = Icons.Rounded.Search
  val Sort = Icons.Rounded.SwapVert
  val Filter = Icons.Rounded.FilterList
  val Visibility = Icons.Rounded.Visibility
  val VisibilityOff = Icons.Rounded.VisibilityOff
  val Copy = Icons.Rounded.ContentCopy
  val Key = Icons.Rounded.Key
  val Folder = Icons.Rounded.Folder
  val FolderOpen = Icons.Rounded.FolderOpen
  val History = Icons.Rounded.History
  val Palette = Icons.Rounded.Palette
  val Security = Icons.Rounded.Security
  val Cloud = Icons.Rounded.Cloud
  val Info = Icons.Rounded.Info
  val Check = Icons.Rounded.Check
  val CheckCircle = Icons.Rounded.CheckCircle
  val Fingerprint = Icons.Rounded.Fingerprint
  val Sync = Icons.Rounded.Sync
  val File = Icons.Rounded.Description
  val Edit = Icons.Rounded.Edit
  val More = Icons.Rounded.MoreHoriz
  val Language = Icons.Rounded.Language
  val Backup = Icons.Rounded.Backup
  val Download = Icons.Rounded.FileDownload
  val Upload = Icons.Rounded.FileUpload
  val Timer = Icons.Rounded.Timer
  val Link = Icons.Rounded.Link
  val Person = Icons.Rounded.Person
  val Notes = Icons.Rounded.Notes
  val Qr = Icons.Rounded.QrCodeScanner
  val Shield = Icons.Rounded.Shield
  val Password = Icons.Rounded.Password
}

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
  val shape = ZvShape.button
  val bg = when {
    !enabled -> c.surfacePressed
    secondary && danger -> c.dangerSubtle
    danger -> c.danger
    secondary -> c.surface
    else -> c.action
  }
  val fg = when {
    !enabled -> c.textMuted
    secondary && danger -> c.dangerSubtleText
    danger -> c.dangerText
    secondary -> c.text
    else -> c.actionText
  }
  val outlined = secondary && !danger
  val elevated = enabled && !secondary && !danger && !c.isDark
  val haptics = rememberZvHaptics()
  Row(
    modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp)
      .then(if (elevated) Modifier.shadow(ZvElevation.sm, shape, clip = false) else Modifier)
      .clip(shape).background(bg)
      .then(if (outlined) Modifier.border(1.dp, if (enabled) c.borderStrong else c.borderSubtle, shape) else Modifier)
      .clickable(enabled = enabled, role = Role.Button, onClick = {
        when {
          danger -> haptics.reject()
          secondary -> haptics.tick()
          else -> haptics.confirm()
        }
        onClick()
      })
      .padding(horizontal = 20.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
  ) {
    if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.padding(end = 8.dp).size(20.dp))
    Text(label, color = fg, style = ZvType.button, textAlign = TextAlign.Center)
  }
}

@Composable
fun ZvIconButton(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  Box(
    Modifier.size(ZvSpace.touch).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = {
      haptics.tick()
      onClick()
    }),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier.size(40.dp).clip(CircleShape).background(c.surface).border(1.dp, c.borderSubtle, CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      Icon(icon, label, tint = if (enabled) c.text else c.textMuted, modifier = Modifier.size(22.dp))
    }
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
  showLabel: Boolean = true,
  leadingIcon: ImageVector? = null,
  textModifier: Modifier = Modifier,
  suffix: (@Composable () -> Unit)? = null,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val hiddenLabel = tr("$label 已隐藏", "$label hidden")
  val shownLabel = tr("$label 明文", "$label visible")
  var visible by remember { mutableStateOf(false) }
  var focused by remember { mutableStateOf(false) }
  val shape = ZvShape.control
  val transformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None
  val borderColor = when {
    error != null -> c.danger
    focused && enabled -> c.action
    else -> c.borderSubtle
  }
  val borderWidth = if (error != null || (focused && enabled)) 1.5.dp else 1.dp
  Column(modifier.semantics(mergeDescendants = true) { if (error != null) error(error) }) {
    if (showLabel) Text(
      label,
      color = if (error != null) c.danger else c.textSecondary,
      style = ZvType.label,
      modifier = Modifier.padding(bottom = 8.dp),
    )
    BasicTextField(
      value = value, onValueChange = onValue, enabled = enabled, singleLine = singleLine, maxLines = if (singleLine) 1 else 8,
      textStyle = (if (secret) ZvType.password else ZvType.body).copy(color = if (enabled) c.text else c.textMuted),
      visualTransformation = transformation,
      cursorBrush = SolidColor(if (enabled) c.action else c.textMuted),
      modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = if (singleLine) 54.dp else 96.dp)
        .then(textModifier)
        .onFocusChanged { focused = it.isFocused }
        .semantics { if (secret) contentDescription = if (visible) shownLabel else hiddenLabel }
        .clip(shape).background(if (enabled) c.surfaceNested else c.surfacePressed)
        .border(borderWidth, borderColor, shape)
        .padding(start = if (leadingIcon != null) 12.dp else 14.dp, end = if (secret) 0.dp else 14.dp),
      decorationBox = { inner ->
        Row(verticalAlignment = Alignment.CenterVertically) {
          if (leadingIcon != null) {
            Icon(
              leadingIcon, null, tint = if (focused) c.action else c.textMuted,
              modifier = Modifier.padding(end = 8.dp).size(20.dp),
            )
          }
          Box(Modifier.weight(1f).padding(vertical = 14.dp)) {
            if (value.isEmpty() && !hint.isNullOrBlank()) {
              Text(hint, color = c.textMuted, style = if (secret) ZvType.password else ZvType.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            inner()
          }
          if (secret) {
            val toggle = tr(if (visible) "隐藏" else "显示", if (visible) "Hide" else "Show")
            Box(
              Modifier.size(ZvSpace.touch).clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = toggle) {
                  haptics.toggle()
                  visible = !visible
                },
              contentAlignment = Alignment.Center,
            ) {
              Icon(
                if (visible) ZvIcons.VisibilityOff else ZvIcons.Visibility,
                contentDescription = toggle,
                tint = if (enabled) (if (focused) c.action else c.textSecondary) else c.textMuted,
                modifier = Modifier.size(22.dp),
              )
            }
          }
          if (suffix != null) suffix()
        }
      },
    )
    error?.let {
      Text(it, color = c.danger, style = ZvType.meta,
        modifier = Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite })
    }
  }
}

@Composable
fun ZvRow(
  title: String,
  subtitle: String? = null,
  trailing: String? = null,
  showChevron: Boolean = true,
  icon: ImageVector? = null,
  onClick: (() -> Unit)? = null,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp)
      .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = {
        haptics.tick()
        onClick()
      }) else Modifier)
      .padding(vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    if (icon != null) {
      Box(
        Modifier.size(38.dp).clip(RoundedCornerShape(ZvRadius.sm + 4.dp)).background(c.actionSubtle),
        contentAlignment = Alignment.Center,
      ) {
        Icon(icon, null, tint = c.actionSubtleText, modifier = Modifier.size(20.dp))
      }
    }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(title, color = c.text, style = ZvType.body)
      if (!subtitle.isNullOrBlank()) Text(subtitle, color = c.textMuted, style = ZvType.caption)
    }
    if (trailing != null) Text(
      trailing, color = c.textSecondary, style = ZvType.meta, maxLines = 2, overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.End,
    )
    if (onClick != null && showChevron) Icon(ZvIcons.Chevron, null, tint = c.textMuted, modifier = Modifier.size(20.dp))
  }
}

/** 统一卡片层级：浅色用柔和投影，深色用细描边，不叠加两者。 */
fun Modifier.zvCardSurface(c: ZvColors, shape: Shape = ZvShape.card, elevation: Dp = ZvElevation.sm): Modifier =
  then(if (c.isDark) Modifier else Modifier.shadow(elevation, shape, clip = false))
    .clip(shape).background(c.surface)
    .then(if (c.isDark) Modifier.border(1.dp, c.borderSubtle, shape) else Modifier)

@Composable
fun ZvCard(
  modifier: Modifier = Modifier,
  spacing: Dp = 12.dp,
  contentPadding: PaddingValues = PaddingValues(16.dp),
  content: @Composable ColumnScope.() -> Unit,
) {
  val c = zvColors()
  Column(
    modifier.fillMaxWidth().zvCardSurface(c).padding(contentPadding),
    verticalArrangement = Arrangement.spacedBy(spacing), content = content,
  )
}

@Composable
fun EntryAvatar(title: String, expired: Boolean, iconId: Int = 0, url: String = "") {
  val swatch = zvAvatars()[avatarColorIndex(title, url)]
  val letter = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
  val expiredText = tr("已过期", "Expired")
  val c = zvColors()
  Box(
    Modifier.size(44.dp).clip(ZvShape.control).background(swatch.bg).semantics(mergeDescendants = true) {
      if (expired) stateDescription = expiredText
    },
    contentAlignment = Alignment.Center,
  ) {
    Text(letter, color = swatch.fg, style = ZvType.heading)
    if (expired) {
      Box(
        Modifier.align(Alignment.TopEnd).padding(3.dp).size(10.dp).clip(ZvShape.pill)
          .background(c.danger).border(2.dp, swatch.bg, ZvShape.pill),
      )
    }
  }
}

@Composable
fun BrandMark(size: Int = 56) {
  val c = zvColors()
  val shape = RoundedCornerShape(size * 0.28f)
  Box(
    Modifier.size(size.dp).shadow(ZvElevation.sm, shape, clip = false).clip(shape).background(c.action),
    contentAlignment = Alignment.Center,
  ) {
    androidx.compose.foundation.Canvas(Modifier.size((size * .55f).dp)) {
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
fun PasswordGlyphs(value: String, masked: Boolean, style: TextStyle = ZvType.password, singleLine: Boolean = false) {
  val c = zvColors()
  val hidden = tr("密码，已隐藏", "Password hidden")
  if (masked) {
    Text(hidden, color = c.textMuted, style = style, modifier = Modifier.semantics { contentDescription = hidden })
    return
  }
  fun colorFor(ch: Char): Color = when {
    ch.isDigit() -> c.syntaxDigit
    ch.isLetter() -> c.syntaxLetter
    else -> c.syntaxSymbol
  }
  if (singleLine) {
    val scroll = rememberScrollState()
    LaunchedEffect(value) { scroll.scrollTo(0) }
    Row(Modifier.horizontalScroll(scroll)) {
      value.forEach { ch -> Text(ch.toString(), color = colorFor(ch), style = style) }
    }
    return
  }
  val rows = passwordRows(value)
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    rows.forEach { row ->
      Row(Modifier.horizontalScroll(rememberScrollState())) {
        row.forEach { ch -> Text(ch.toString(), color = colorFor(ch), style = style) }
      }
    }
  }
}

private fun passwordRows(value: String): List<String> {
  if (value.length <= 28) return listOf(value)
  val rows = mutableListOf<String>()
  var start = 0
  while (start < value.length) {
    var end = min(value.length, start + 28)
    if (end < value.length) {
      var separator = -1
      for (i in end - 1 downTo start + 8) {
        if (value[i] == '-' || value[i] == ' ' || value[i] == '_') { separator = i; break }
      }
      if (separator >= 0) end = separator + 1
    }
    rows += value.substring(start, end)
    start = end
  }
  return rows
}

@Composable
fun ZvSwitch(title: String, checked: Boolean, enabled: Boolean = true, subtitle: String? = null, onChange: (Boolean) -> Unit) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val reduceMotion = LocalReduceMotion.current
  val thumbOffset by animateDpAsState(
    if (checked) 24.dp else 4.dp,
    animationSpec = if (reduceMotion) snap<androidx.compose.ui.unit.Dp>() else spring(dampingRatio = 0.82f, stiffness = 520f),
    label = "switchThumb",
  )
  val trackColor by animateColorAsState(if (checked) c.action else c.surfaceSunken, animationSpec = if (reduceMotion) snap() else tween(180), label = "switchTrack")
  val thumbColor by animateColorAsState(if (checked) c.switchThumb else c.surface, animationSpec = if (reduceMotion) snap() else tween(180), label = "switchThumbColor")
  Row(
    Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp)
      .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = {
        haptics.toggle()
        onChange(it)
      })
      .alpha(if (enabled) 1f else ZvOpacity.disabled).padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(title, color = c.text, style = ZvType.body)
      if (subtitle != null) Text(subtitle, color = c.textMuted, style = ZvType.meta)
    }
    Box(
      Modifier.size(52.dp, 32.dp).clip(ZvShape.pill).background(trackColor)
        .border(1.dp, if (checked) Color.Transparent else c.borderStrong, ZvShape.pill),
    ) {
      Box(
        Modifier.offset(x = thumbOffset).align(Alignment.CenterStart).size(24.dp).clip(ZvShape.pill)
          .background(thumbColor)
          .border(1.dp, if (checked) Color.Transparent else c.borderSubtle, ZvShape.pill),
      )
    }
  }
}

@Composable
fun ZvChip(label: String, selected: Boolean, enabled: Boolean = true, horizontalPadding: Dp = 14.dp, onClick: () -> Unit) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val shape = ZvShape.pill
  Box(
    Modifier.defaultMinSize(minHeight = ZvSpace.touch).clip(shape)
      .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = {
        haptics.select()
        onClick()
      }),
    contentAlignment = Alignment.Center,
  ) {
    Row(
      Modifier.clip(shape).background(if (selected) c.actionSubtle else c.surface)
        .then(if (!selected) Modifier.border(1.dp, c.borderSubtle, shape) else Modifier)
        .padding(horizontal = horizontalPadding, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        label, color = if (selected) c.actionSubtleText else c.textSecondary,
        style = if (selected) ZvType.label else ZvType.meta, maxLines = 1,
      )
    }
  }
}

@Composable
fun ZvSegmented(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val count = options.size
  if (count == 0) return
  val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
  var dragIndex by remember { mutableStateOf<Int?>(null) }
  val highlightedIndex = dragIndex ?: selectedIndex
  val latestOnSelect by rememberUpdatedState(onSelect)
  val latestSelectedIndex by rememberUpdatedState(selectedIndex)
  val latestOptions by rememberUpdatedState(options)
  val reduceMotion = LocalReduceMotion.current
  BoxWithConstraints(
    Modifier.fillMaxWidth().height(48.dp).clip(ZvShape.pill).background(c.surfaceSunken),
  ) {
    val pad = 4.dp
    val gap = 4.dp
    val innerWidth = (maxWidth - pad * 2).coerceAtLeast(0.dp)
    val cellWidth = ((innerWidth - gap * (count - 1)) / count).coerceAtLeast(0.dp)
    val indicatorOffset by animateDpAsState(
      targetValue = (cellWidth + gap) * highlightedIndex,
      animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.82f, stiffness = 520f),
      label = "segmentedIndicator",
    )
    Box(
      Modifier.offset(x = pad + indicatorOffset, y = pad).width(cellWidth).height(40.dp).clip(ZvShape.pill)
        .background(c.surface).border(1.dp, c.borderSubtle, ZvShape.pill),
    )
    Row(
      Modifier.matchParentSize().pointerInput(count) {
        val padPx = pad.toPx()
        val gapPx = gap.toPx()
        val innerPx = (size.width - padPx * 2f).coerceAtLeast(1f)
        val cellPx = ((innerPx - gapPx * (count - 1)) / count).coerceAtLeast(1f)
        fun indexAt(x: Float): Int = ((x - padPx + gapPx) / (cellPx + gapPx)).toInt().coerceIn(0, count - 1)
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          var target = indexAt(down.position.x)
          dragIndex = target
          if (target != latestSelectedIndex) haptics.select()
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
          val finalTarget = target.coerceIn(0, count - 1)
          dragIndex = null
          if (finalTarget != latestSelectedIndex) {
            latestOnSelect(latestOptions[finalTarget].first)
            haptics.confirm()
          }
        }
      }.padding(horizontal = pad),
      horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
      options.forEachIndexed { index, (id, label) ->
        val highlighted = index == highlightedIndex
        val active = index == selectedIndex
        val textColor by animateColorAsState(
          if (highlighted) c.actionSubtleText else c.textSecondary,
          animationSpec = if (reduceMotion) snap() else tween(140),
          label = "segmentedText",
        )
        Box(
          Modifier.weight(1f).fillMaxHeight().clip(ZvShape.pill)
            .semantics(mergeDescendants = true) {
              role = Role.Tab
              this.selected = active
              onClick(label = label) {
                if (id != selected) {
                  haptics.select()
                  latestOnSelect(id)
                }
                true
              }
            },
          contentAlignment = Alignment.Center,
        ) {
          Text(
            label, color = textColor,
            style = if (highlighted) ZvType.label else ZvType.meta, maxLines = 1,
          )
        }
      }
    }
  }
}

@Composable
fun ZvBadge(
  text: String,
  icon: ImageVector? = null,
  container: Color = zvColors().actionSubtle,
  content: Color = zvColors().actionSubtleText,
) {
  Row(
    Modifier.clip(ZvShape.pill).background(container).padding(horizontal = 10.dp, vertical = 5.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    if (icon != null) Icon(icon, null, tint = content, modifier = Modifier.size(14.dp))
    Text(text, color = content, style = ZvType.caption.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
  }
}

@Composable
private fun ZvStepButton(icon: ImageVector, label: String, onClick: () -> Unit) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  Box(
    Modifier.size(48.dp).clip(CircleShape)
      .clickable(role = Role.Button, onClickLabel = label, onClick = {
        haptics.select()
        onClick()
      }),
    contentAlignment = Alignment.Center,
  ) {
    Box(Modifier.size(40.dp).clip(CircleShape).background(c.actionSubtle), contentAlignment = Alignment.Center) {
      Icon(icon, contentDescription = label, tint = c.actionSubtleText, modifier = Modifier.size(20.dp))
    }
  }
}

@Composable
fun ZvSliderRow(
  label: String,
  value: Int,
  range: IntRange,
  onChange: (Int) -> Unit,
  step: Int = 1,
  unit: String = "",
) {
  val c = zvColors()
  val first = range.first
  val last = range.last
  val span = (last - first).coerceAtLeast(1)
  val safeStep = step.coerceAtLeast(1)
  val haptics = rememberZvHaptics()
  val latestOnChange by rememberUpdatedState(onChange)
  val latestValue by rememberUpdatedState(value)
  val display = "$value$unit"
  Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(label, Modifier.weight(1f), color = c.text, style = ZvType.body)
      ZvStepButton(ZvIcons.Remove, tr("减少$label", "Decrease $label")) {
        onChange((value - safeStep).coerceIn(first, last))
      }
      Text(
        display, Modifier.widthIn(min = 64.dp).clip(ZvShape.pill).background(c.surfaceNested)
          .padding(horizontal = 10.dp, vertical = 8.dp)
          .semantics { contentDescription = "$label：$display" },
        color = c.text, style = ZvType.label, textAlign = TextAlign.Center,
      )
      ZvStepButton(ZvIcons.Add, tr("增加$label", "Increase $label")) {
        onChange((value + safeStep).coerceIn(first, last))
      }
    }
    BoxWithConstraints(
      Modifier.fillMaxWidth().height(48.dp).semantics(mergeDescendants = true) {
        progressBarRangeInfo = ProgressBarRangeInfo(
          value.toFloat(), first.toFloat()..last.toFloat(), ((last - first) / safeStep).coerceAtLeast(1),
        )
        stateDescription = display
        setProgress { fraction ->
          val raw = first + fraction.coerceIn(0f, 1f) * span
          val next = (first + ((raw - first).roundToInt() / safeStep) * safeStep).coerceIn(first, last)
          if (next != latestValue) {
            haptics.select()
            latestOnChange(next)
          }
          true
        }
      }.pointerInput(first, last, safeStep) {
        val thumbRadius = 12.dp.toPx()
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          var lastEmitted = latestValue
          fun updateFromX(x: Float) {
            val usable = (size.width - thumbRadius * 2f).coerceAtLeast(1f)
            val fraction = ((x - thumbRadius) / usable).coerceIn(0f, 1f)
            val raw = first + fraction * span
            val next = (first + ((raw - first).roundToInt() / safeStep) * safeStep).coerceIn(first, last)
            if (next != lastEmitted) {
              lastEmitted = next
              haptics.select()
              latestOnChange(next)
            }
          }
          updateFromX(down.position.x)
          down.consume()
          drag(down.id) { change ->
            updateFromX(change.position.x)
            change.consume()
          }
        }
      },
    ) {
      val progress = ((value - first).toFloat() / span).coerceIn(0f, 1f)
      val thumbSize = 24.dp
      val usable = (maxWidth - thumbSize).coerceAtLeast(0.dp)
      Box(
        Modifier.align(Alignment.CenterStart).padding(horizontal = thumbSize / 2).fillMaxWidth()
          .height(8.dp).clip(ZvShape.pill).background(c.surfaceSunken),
      ) {
        Box(
          Modifier.fillMaxWidth(progress).fillMaxHeight().clip(ZvShape.pill).background(c.action),
        )
      }
      Box(
        Modifier.align(Alignment.CenterStart).offset(x = usable * progress).size(thumbSize)
          .shadow(2.dp, CircleShape, clip = false).clip(CircleShape).background(c.action)
          .border(3.dp, c.surface, CircleShape),
      )
    }
  }
}

/** 宿主视图树内浮层，安全窗口沿用宿主 FLAG_SECURE 和窗口安全配置。 */
@Composable
fun ZvSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val reduceMotion = LocalReduceMotion.current
  var entered by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    entered = true
    haptics.tick()
  }
  val enter by animateFloatAsState(
    if (entered) 1f else 0f,
    animationSpec = if (reduceMotion) snap() else tween(230, easing = FastOutSlowInEasing),
    label = "sheetEnter",
  )
  BackHandler(onBack = { haptics.tick(); onClose() })
  Box(
    Modifier.fillMaxSize().zIndex(50f).graphicsLayer { alpha = enter }.background(c.scrim)
      .clickable(role = Role.Button, onClickLabel = tr("关闭", "Close"), onClick = {
        haptics.tick()
        onClose()
      }).imePadding(),
    contentAlignment = Alignment.BottomCenter,
  ) {
    Column(
      Modifier.fillMaxWidth().heightIn(max = 720.dp)
        .graphicsLayer {
          translationY = (1f - enter) * 260f
          alpha = enter
        }
        .then(if (c.isDark) Modifier else Modifier.shadow(ZvElevation.xl, ZvShape.sheet, clip = false))
        .clip(ZvShape.sheet).background(c.surface)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        .navigationBarsPadding().padding(top = 8.dp),
    ) {
      Box(
        Modifier.fillMaxWidth().height(24.dp).pointerInput(onClose) {
          detectVerticalDragGestures { change, drag ->
            change.consume()
            if (drag > 16f) {
              haptics.tick()
              onClose()
            }
          }
        },
        contentAlignment = Alignment.Center,
      ) {
        Box(Modifier.size(36.dp, 4.dp).clip(ZvShape.pill).background(c.borderStrong))
      }
      Row(Modifier.padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, color = c.text, style = ZvType.title)
        ZvIconButton(ZvIcons.Close, tr("关闭", "Close"), onClose)
      }
      Column(
        Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
          .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
      )
    }
  }
}

@Composable
fun ZvSectionTitle(text: String) {
  Text(
    text, color = zvColors().textMuted, style = ZvType.section.copy(letterSpacing = 0.4.sp),
    modifier = Modifier.padding(top = 8.dp),
  )
}

@Composable
fun ZvDivider() = Box(Modifier.fillMaxWidth().padding(vertical = 2.dp).height(1.dp).background(zvColors().borderSubtle))

@Composable
fun ZvFab(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector = ZvIcons.Add) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  Row(
    modifier.defaultMinSize(minHeight = 56.dp).shadow(ZvElevation.md, ZvShape.pill, clip = false).clip(ZvShape.pill)
      .background(c.action).clickable(role = Role.Button, onClick = {
        haptics.confirm()
        onClick()
      }).padding(horizontal = 20.dp, vertical = 14.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Icon(icon, null, tint = c.actionText, modifier = Modifier.size(20.dp))
    Text(label, color = c.actionText, style = ZvType.button)
  }
}

@Composable
fun ZvBanner(text: String, error: Boolean = false) {
  val c = zvColors()
  Row(
    Modifier.fillMaxWidth().clip(ZvShape.control)
      .background(if (error) c.dangerSubtle else c.infoSubtle).padding(12.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top,
  ) {
    Icon(
      if (error) ZvIcons.Warning else ZvIcons.Info, null,
      tint = if (error) c.dangerSubtleText else c.infoSubtleText, modifier = Modifier.size(20.dp),
    )
    Text(
      text, color = if (error) c.dangerSubtleText else c.infoSubtleText, style = ZvType.meta,
      modifier = Modifier.semantics { liveRegion = if (error) LiveRegionMode.Assertive else LiveRegionMode.Polite },
    )
  }
}

@Composable
fun ZvEmpty(title: String, subtitle: String? = null, icon: ImageVector = ZvIcons.Vault) {
  val c = zvColors()
  Column(
    Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Box(Modifier.size(64.dp).clip(CircleShape).background(c.actionSubtle), contentAlignment = Alignment.Center) {
      Icon(icon, null, tint = c.actionSubtleText, modifier = Modifier.size(28.dp))
    }
    Text(title, color = c.text, style = ZvType.bodyStrong, textAlign = TextAlign.Center)
    subtitle?.let { Text(it, color = c.textMuted, style = ZvType.meta, textAlign = TextAlign.Center) }
  }
}
