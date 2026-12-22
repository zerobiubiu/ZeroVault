package com.zerovault.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.zerovault.app.ui.model.avatarColorIndex
import com.zerovault.app.ui.theme.*
import kotlin.math.roundToInt

/** 独立业务语言上下文；无 Activity/CompositionLocal 绑定的纯错误模型也能使用。 */
internal val LocalLanguage = staticCompositionLocalOf { "zh-CN" }

@Composable internal fun tr(zh: String, en: String): String =
  if (LocalLanguage.current == "en") en else zh

/** 语义色调枚举，统一用于徽标、横幅、状态点与提示。 */
enum class ZvTone { Neutral, Accent, Success, Warning, Danger, Info }

@Composable
internal fun zvToneColors(tone: ZvTone): Triple<Color, Color, Color> {
  val c = zvColors()
  return when (tone) {
    ZvTone.Neutral -> Triple(c.surfaceNested, c.textSecondary, c.borderSubtle)
    ZvTone.Accent -> Triple(c.actionSubtle, c.actionSubtleText, c.actionSubtle)
    ZvTone.Success -> Triple(c.successSubtle, c.successSubtleText, c.successSubtle)
    ZvTone.Warning -> Triple(c.warningSubtle, c.warningSubtleText, c.warningSubtle)
    ZvTone.Danger -> Triple(c.dangerSubtle, c.dangerSubtleText, c.dangerSubtle)
    ZvTone.Info -> Triple(c.infoSubtle, c.infoSubtleText, c.infoSubtle)
  }
}

/** 统一使用 Material Rounded 图标集，保持单一圆润笔触语言。 */
object ZvIcons {
  val Back = Icons.AutoMirrored.Rounded.ArrowBack
  val Chevron = Icons.AutoMirrored.Rounded.KeyboardArrowRight
  val Lock = Icons.Rounded.Lock
  val LockOpen = Icons.Rounded.LockOpen
  val Add = Icons.Rounded.Add
  val Remove = Icons.Rounded.Remove
  val Star = Icons.Rounded.Star
  val StarOutline = Icons.Rounded.StarBorder
  val Delete = Icons.Rounded.DeleteOutline
  val DeleteForever = Icons.Rounded.DeleteForever
  val Restore = Icons.Rounded.RestoreFromTrash
  val Settings = Icons.Rounded.Settings
  val Refresh = Icons.Rounded.Refresh
  val Close = Icons.Rounded.Close
  val Warning = Icons.Rounded.WarningAmber
  val ArrowUp = Icons.Rounded.KeyboardArrowUp
  val ArrowDown = Icons.Rounded.KeyboardArrowDown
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
  val VerifiedUser = Icons.Rounded.VerifiedUser
  val Cloud = Icons.Rounded.Cloud
  val CloudDone = Icons.Rounded.CloudDone
  val SyncProblem = Icons.Rounded.SyncProblem
  val Info = Icons.Rounded.Info
  val Check = Icons.Rounded.Check
  val CheckCircle = Icons.Rounded.CheckCircle
  val Fingerprint = Icons.Rounded.Fingerprint
  val Sync = Icons.Rounded.Sync
  val File = Icons.Rounded.Description
  val Edit = Icons.Rounded.Edit
  val OpenInNew = Icons.AutoMirrored.Rounded.OpenInNew
  val Language = Icons.Rounded.Language
  val Download = Icons.Rounded.FileDownload
  val Upload = Icons.Rounded.FileUpload
  val Timer = Icons.Rounded.Timer
  val Link = Icons.Rounded.Link
  val Person = Icons.Rounded.Person
  val Notes = Icons.AutoMirrored.Rounded.Notes
  val Qr = Icons.Rounded.QrCodeScanner
  val Shield = Icons.Rounded.Shield
  val Password = Icons.Rounded.Password
  val Mail = Icons.Rounded.MailOutline
  val Terminal = Icons.Rounded.Terminal
  val Public = Icons.Rounded.Public
  val CreditCard = Icons.Rounded.CreditCard
  val Wifi = Icons.Rounded.Wifi
  val Server = Icons.Rounded.Dns
  val Smartphone = Icons.Rounded.Smartphone
  val Tag = Icons.Rounded.Tag
}

/** 精密分组表面：全主题均用 1dp 细描边表达结构边界，彻底告别「白卡投影套娃」。 */
fun Modifier.zvCardSurface(
  c: ZvColors,
  shape: Shape = ZvShape.card,
  borderColor: Color = c.borderSubtle,
  backgroundColor: Color = c.surface,
): Modifier = clip(shape)
  .background(backgroundColor)
  .border(ZvBorderWidth.hairline, borderColor, shape)

/** 悬浮层表面：仅用于 Dock / FAB / Toast / BottomSheet 等真正悬浮于内容之上的组件。 */
fun Modifier.zvFloatingSurface(
  c: ZvColors,
  shape: Shape,
  elevation: Dp = ZvElevation.md,
  backgroundColor: Color = c.surfaceRaised,
  borderColor: Color = if (c.isDark) c.border else c.borderSubtle,
): Modifier = then(if (c.isDark) Modifier else Modifier.shadow(elevation, shape, clip = false))
  .clip(shape)
  .background(backgroundColor)
  .border(ZvBorderWidth.hairline, borderColor, shape)

@Composable
fun ZvButton(
  label: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  danger: Boolean = false,
  secondary: Boolean = false,
  tonal: Boolean = false,
  icon: ImageVector? = null,
) {
  val c = zvColors()
  val shape = ZvShape.button
  val bg = when {
    !enabled -> c.surfaceNested
    secondary && danger -> c.dangerSubtle
    danger -> c.danger
    tonal -> c.actionSubtle
    secondary -> c.surface
    else -> c.action
  }
  val fg = when {
    !enabled -> c.textMuted
    secondary && danger -> c.dangerSubtleText
    danger -> c.dangerText
    tonal -> c.actionSubtleText
    secondary -> c.text
    else -> c.actionText
  }
  val borderColor = when {
    !enabled -> c.borderSubtle
    secondary && danger -> c.dangerSubtle
    secondary -> c.borderStrong
    else -> Color.Transparent
  }
  val haptics = rememberZvHaptics()
  Row(
    modifier.fillMaxWidth().defaultMinSize(minHeight = ZvSpace.s12)
      .clip(shape).background(bg)
      .then(if (borderColor != Color.Transparent) Modifier.border(ZvBorderWidth.hairline, borderColor, shape) else Modifier)
      .clickable(enabled = enabled, role = Role.Button, onClick = {
        when {
          danger -> haptics.reject()
          secondary || tonal -> haptics.tick()
          else -> haptics.confirm()
        }
        onClick()
      })
      .padding(horizontal = ZvSpace.s5, vertical = ZvSpace.s3),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.Center,
  ) {
    if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.padding(end = ZvSpace.s2).size(18.dp))
    Text(label, color = fg, style = ZvType.button, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** 轻量无边界图标按钮：48dp 触控热区，可选圆形描边背景用于顶栏/独立操作。 */
@Composable
fun ZvIconButton(
  icon: ImageVector,
  label: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  tint: Color? = null,
  outlined: Boolean = true,
  containerColor: Color? = null,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val resolvedTint = tint ?: if (enabled) c.text else c.textMuted
  Box(
    modifier.size(ZvSpace.touch).clip(CircleShape)
      .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = {
        haptics.tick()
        onClick()
      }),
    contentAlignment = Alignment.Center,
  ) {
    if (outlined || containerColor != null) {
      Box(
        Modifier.size(ZvSpace.s10).clip(CircleShape)
          .background(containerColor ?: c.surface)
          .then(if (outlined) Modifier.border(ZvBorderWidth.hairline, c.borderSubtle, CircleShape) else Modifier),
        contentAlignment = Alignment.Center,
      ) {
        Icon(icon, label, tint = resolvedTint, modifier = Modifier.size(20.dp))
      }
    } else {
      Icon(icon, label, tint = resolvedTint, modifier = Modifier.size(22.dp))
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
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  keyboardActions: KeyboardActions = KeyboardActions.Default,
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
    focused && enabled -> c.focusRing
    else -> c.borderSubtle
  }
  val borderWidth = if (error != null || (focused && enabled)) ZvBorderWidth.focus else ZvBorderWidth.hairline
  Column(modifier.semantics(mergeDescendants = true) { if (error != null) error(error) }) {
    if (showLabel) Text(
      label,
      color = if (error != null) c.danger else if (focused) c.action else c.textSecondary,
      style = ZvType.label,
      modifier = Modifier.padding(bottom = ZvSpace.s2),
    )
    BasicTextField(
      value = value,
      onValueChange = onValue,
      enabled = enabled,
      singleLine = singleLine,
      maxLines = if (singleLine) 1 else 8,
      keyboardOptions = keyboardOptions,
      keyboardActions = keyboardActions,
      textStyle = (if (secret) ZvType.password else ZvType.body).copy(color = if (enabled) c.text else c.textMuted),
      visualTransformation = transformation,
      cursorBrush = SolidColor(if (enabled) c.action else c.textMuted),
      modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = if (singleLine) 52.dp else 96.dp)
        .then(textModifier)
        .onFocusChanged { focused = it.isFocused }
        .semantics { if (secret) contentDescription = if (visible) shownLabel else hiddenLabel }
        .clip(shape).background(if (enabled) c.surfaceNested else c.surfacePressed)
        .border(borderWidth, borderColor, shape)
        .padding(start = if (leadingIcon != null) ZvSpace.s3 else 14.dp, end = if (secret || suffix != null) 0.dp else 14.dp),
      decorationBox = { inner ->
        Row(verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top) {
          if (leadingIcon != null) {
            Icon(
              leadingIcon, null, tint = if (focused) c.action else c.textMuted,
              modifier = Modifier.padding(end = ZvSpace.s2, top = if (singleLine) 0.dp else 14.dp).size(20.dp),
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
                modifier = Modifier.size(20.dp),
              )
            }
          }
          if (suffix != null) suffix()
        }
      },
    )
    error?.let {
      Text(
        it, color = c.danger, style = ZvType.meta,
        modifier = Modifier.padding(top = ZvSpace.s1 + 2.dp).semantics { liveRegion = LiveRegionMode.Polite },
      )
    }
  }
}

/** 导航/操作列表行：仅承载入口标题、弱化副说明/元数据与右箭头，避免与键值对混淆。 */
@Composable
fun ZvRow(
  title: String,
  subtitle: String? = null,
  trailing: String? = null,
  showChevron: Boolean = true,
  icon: ImageVector? = null,
  danger: Boolean = false,
  trailingBadge: (@Composable () -> Unit)? = null,
  onClick: (() -> Unit)? = null,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val titleColor = if (danger) c.danger else c.text
  val iconBg = if (danger) c.dangerSubtle else c.surfaceNested
  val iconTint = if (danger) c.dangerSubtleText else c.textSecondary
  Row(
    Modifier.fillMaxWidth().heightIn(min = ZvSpace.s14)
      .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = {
        if (danger) haptics.reject() else haptics.tick()
        onClick()
      }) else Modifier)
      .padding(vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(ZvSpace.s3),
  ) {
    if (icon != null) {
      Box(
        Modifier.size(36.dp).clip(ZvShape.badge).background(iconBg),
        contentAlignment = Alignment.Center,
      ) {
        Icon(icon, null, tint = iconTint, modifier = Modifier.size(18.dp))
      }
    }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(title, color = titleColor, style = ZvType.bodyStrong, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (!subtitle.isNullOrBlank()) {
        Text(subtitle, color = c.textMuted, style = ZvType.caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
    }
    if (trailingBadge != null) trailingBadge()
    if (trailing != null) Text(
      trailing, color = c.textMuted, style = ZvType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.End,
    )
    if (onClick != null && showChevron) Icon(ZvIcons.Chevron, null, tint = c.textMuted, modifier = Modifier.size(18.dp))
  }
}

/** 精密键值对行：弱化字段标签、突出数据值（可选等宽 tnum），右侧独立 48dp 图标动作。 */
@Composable
fun ZvKvRow(
  label: String,
  value: String,
  mono: Boolean = false,
  stacked: Boolean = false,
  valueColor: Color = zvColors().text,
  trailingIcon: ImageVector? = null,
  trailingLabel: String? = null,
  onTrailingClick: (() -> Unit)? = null,
  onRowClick: (() -> Unit)? = null,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val rowClickable = onRowClick?.let { cb ->
    Modifier.clickable(role = Role.Button, onClick = {
      haptics.tick()
      cb()
    })
  } ?: Modifier
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).then(rowClickable).padding(vertical = ZvSpace.s2),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2),
  ) {
    if (stacked) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = c.textMuted, style = ZvType.caption)
        Text(
          value,
          color = valueColor,
          style = if (mono) ZvType.mono else ZvType.body,
          overflow = TextOverflow.Ellipsis,
          maxLines = 4,
        )
      }
    } else {
      Text(label, color = c.textMuted, style = ZvType.meta, modifier = Modifier.weight(0.42f))
      Text(
        value,
        color = valueColor,
        style = (if (mono) ZvType.mono else ZvType.numeric).copy(textAlign = TextAlign.End),
        modifier = Modifier.weight(0.58f),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
    if (trailingIcon != null && onTrailingClick != null) {
      ZvIconButton(
        icon = trailingIcon,
        label = trailingLabel ?: label,
        onClick = onTrailingClick,
        outlined = false,
        tint = c.textSecondary,
      )
    }
  }
}

@Composable
fun ZvCard(
  modifier: Modifier = Modifier,
  spacing: Dp = ZvSpace.s3,
  contentPadding: PaddingValues = PaddingValues(ZvSpace.s4),
  borderColor: Color = zvColors().borderSubtle,
  backgroundColor: Color = zvColors().surface,
  content: @Composable ColumnScope.() -> Unit,
) {
  val c = zvColors()
  Column(
    modifier.fillMaxWidth().zvCardSurface(c, ZvShape.card, borderColor, backgroundColor).padding(contentPadding),
    verticalArrangement = Arrangement.spacedBy(spacing),
    content = content,
  )
}

/** 恢复 KeePass 语义分类图标映射，其余回退至 6 色确定性首字母头像。 */
private fun keePassIconVector(iconId: Int): ImageVector? = when (iconId) {
  3, 4, 29, 30 -> ZvIcons.Server
  19, 20 -> ZvIcons.Mail
  23, 37, 46 -> ZvIcons.Key
  38, 48 -> ZvIcons.Public
  42, 68 -> ZvIcons.Smartphone
  43, 45, 59 -> ZvIcons.CreditCard
  49 -> ZvIcons.Folder
  51, 52 -> ZvIcons.Wifi
  55, 62 -> ZvIcons.Shield
  63 -> ZvIcons.Terminal
  else -> null
}

@Composable
fun EntryAvatar(
  title: String,
  expired: Boolean,
  iconId: Int = 0,
  url: String = "",
  size: Dp = 42.dp,
) {
  val swatch = zvAvatars()[avatarColorIndex(title, url)]
  val semanticIcon = keePassIconVector(iconId)
  val letter = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
  val expiredText = tr("已过期", "Expired")
  val c = zvColors()
  Box(
    Modifier.size(size).clip(ZvShape.avatar).background(swatch.bg)
      .border(ZvBorderWidth.hairline, c.borderSubtle.copy(alpha = if (c.isDark) 0.45f else 0.7f), ZvShape.avatar)
      .semantics(mergeDescendants = true) { if (expired) stateDescription = expiredText },
    contentAlignment = Alignment.Center,
  ) {
    if (semanticIcon != null) {
      Icon(semanticIcon, null, tint = swatch.fg, modifier = Modifier.size(size * 0.5f))
    } else {
      Text(letter, color = swatch.fg, style = if (size >= 48.dp) ZvType.title else ZvType.heading)
    }
    if (expired) {
      Box(
        Modifier.align(Alignment.TopEnd).padding(3.dp).size(9.dp).clip(ZvShape.pill)
          .background(c.danger).border(ZvBorderWidth.emphasis, c.surface, ZvShape.pill),
      )
    }
  }
}

@Composable
fun BrandMark(size: Int = 56) {
  val c = zvColors()
  val radius = when {
    size >= 64 -> ZvRadius.lg
    size >= 40 -> ZvRadius.md
    else -> ZvRadius.sm
  }
  val shape = androidx.compose.foundation.shape.RoundedCornerShape(radius)
  Box(
    Modifier.size(size.dp).clip(shape).background(c.action)
      .border(ZvBorderWidth.hairline, c.actionPressed.copy(alpha = 0.25f), shape),
    contentAlignment = Alignment.Center,
  ) {
    Canvas(Modifier.size((size * 0.54f).dp)) {
      val w = this.size.width
      val path = Path().apply {
        moveTo(w * 0.5f, 0f)
        lineTo(w * 0.9f, w * 0.16f)
        lineTo(w * 0.86f, w * 0.58f)
        cubicTo(w * 0.83f, w * 0.8f, w * 0.68f, w * 0.94f, w * 0.5f, w)
        cubicTo(w * 0.32f, w * 0.94f, w * 0.17f, w * 0.8f, w * 0.14f, w * 0.58f)
        lineTo(w * 0.1f, w * 0.16f)
        close()
      }
      drawPath(path, c.actionText)
      drawCircle(c.action, w * 0.105f, Offset(w * 0.5f, w * 0.42f))
      drawLine(c.action, Offset(w * 0.5f, w * 0.47f), Offset(w * 0.5f, w * 0.68f), w * 0.08f, StrokeCap.Round)
    }
  }
}

/** 字符语义分色渲染：单 Text + AnnotatedString（零节点膨胀），支持 4 位分组助读。 */
@Composable
fun PasswordGlyphs(
  value: String,
  masked: Boolean,
  modifier: Modifier = Modifier,
  style: TextStyle = ZvType.password,
  singleLine: Boolean = false,
  groupByFour: Boolean = false,
) {
  val c = zvColors()
  val hidden = tr("密码，已隐藏", "Password hidden")
  if (masked) {
    Text(hidden, color = c.textMuted, style = style, modifier = modifier.semantics { contentDescription = hidden })
    return
  }
  val annotated = remember(value, c.syntaxLetter, c.syntaxDigit, c.syntaxSymbol, groupByFour) {
    buildAnnotatedString {
      value.forEachIndexed { index, ch ->
        if (groupByFour && index > 0 && index % 4 == 0) append(" ")
        val color = when {
          ch.isDigit() -> c.syntaxDigit
          ch.isLetter() -> c.syntaxLetter
          else -> c.syntaxSymbol
        }
        pushStyle(SpanStyle(color = color))
        append(ch)
        pop()
      }
    }
  }
  if (singleLine) {
    val scroll = rememberScrollState()
    LaunchedEffect(value) { scroll.scrollTo(0) }
    Box(modifier.horizontalScroll(scroll)) {
      Text(annotated, style = style, maxLines = 1, softWrap = false)
    }
  } else {
    Text(annotated, style = style, modifier = modifier)
  }
}

/** 线性倒计时进度条：用于明文密码 20s 限时展开与大字页自动关闭提示。 */
@Composable
fun ZvCountdownBar(
  remainingSeconds: Int,
  totalSeconds: Int,
  modifier: Modifier = Modifier,
  urgentThreshold: Int = 5,
) {
  val c = zvColors()
  val fraction = (remainingSeconds.toFloat() / totalSeconds.coerceAtLeast(1)).coerceIn(0f, 1f)
  val reduceMotion = LocalReduceMotion.current
  val anim by animateFloatAsState(
    targetValue = fraction,
    animationSpec = if (reduceMotion) snap() else tween(260),
    label = "countdownBar",
  )
  val tint by animateColorAsState(
    targetValue = if (remainingSeconds <= urgentThreshold) c.warning else c.action,
    animationSpec = if (reduceMotion) snap() else tween(200),
    label = "countdownTint",
  )
  Box(modifier.fillMaxWidth().height(4.dp).clip(ZvShape.pill).background(c.surfaceSunken)) {
    Box(Modifier.fillMaxWidth(anim).fillMaxHeight().clip(ZvShape.pill).background(tint))
  }
}

/** 环形倒计时指示器：配合等宽 TOTP 码显示周期剩余进度。 */
@Composable
fun ZvTotpRing(
  remainingSeconds: Int,
  periodSeconds: Int = 30,
  size: Dp = 16.dp,
  strokeWidth: Dp = 2.dp,
) {
  val c = zvColors()
  val fraction = (remainingSeconds.toFloat() / periodSeconds.coerceAtLeast(1)).coerceIn(0f, 1f)
  val color = when {
    remainingSeconds <= 5 -> c.danger
    remainingSeconds <= 8 -> c.warning
    else -> c.action
  }
  val track = c.border
  val strokePx = with(LocalDensity.current) { strokeWidth.toPx() }
  Canvas(Modifier.size(size)) {
    val inset = strokePx / 2f
    val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
    drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(strokePx, cap = StrokeCap.Round))
    drawArc(color, -90f, 360f * fraction, false, Offset(inset, inset), arcSize, style = Stroke(strokePx, cap = StrokeCap.Round))
  }
}

private fun formatTotpCode(code: String): String =
  if (code.length == 6 && code.all { it.isDigit() }) "${code.substring(0, 3)} ${code.substring(3)}" else code

/** 列表行紧凑 2FA 实时胶囊：等宽分组数字 + 迷你环形倒计时。 */
@Composable
fun ZvTotpPill(code: String?, remainingSeconds: Int?, periodSeconds: Int = 30) {
  val c = zvColors()
  val urgent = (remainingSeconds ?: 30) <= 5
  val bg = when {
    code == null -> c.surfaceNested
    urgent -> c.dangerSubtle
    else -> c.actionSubtle
  }
  val fg = when {
    code == null -> c.textMuted
    urgent -> c.dangerSubtleText
    else -> c.actionSubtleText
  }
  Row(
    Modifier.clip(ZvShape.badge).background(bg).padding(horizontal = ZvSpace.s2, vertical = ZvSpace.s1),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(5.dp),
  ) {
    if (code != null && remainingSeconds != null) {
      ZvTotpRing(remainingSeconds, periodSeconds, size = 12.dp, strokeWidth = 1.75.dp)
    }
    Text(
      if (code != null) formatTotpCode(code) else "2FA",
      color = fg,
      style = ZvType.mono.copy(fontSize = ZvFontSize.xs, fontWeight = ZvFontWeight.medium),
      maxLines = 1,
    )
  }
}

@Composable
fun ZvSwitch(
  title: String,
  checked: Boolean,
  enabled: Boolean = true,
  subtitle: String? = null,
  onChange: (Boolean) -> Unit,
) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val reduceMotion = LocalReduceMotion.current
  val thumbOffset by animateDpAsState(
    if (checked) 23.dp else 3.dp,
    animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.85f, stiffness = 540f),
    label = "switchThumb",
  )
  val trackColor by animateColorAsState(if (checked) c.action else c.surfaceSunken, if (reduceMotion) snap() else tween(160), label = "switchTrack")
  val thumbColor by animateColorAsState(if (checked) c.switchThumb else c.surface, if (reduceMotion) snap() else tween(160), label = "switchThumbColor")
  Row(
    Modifier.fillMaxWidth().defaultMinSize(minHeight = ZvSpace.s14)
      .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = {
        haptics.toggle()
        onChange(it)
      })
      .alpha(if (enabled) 1f else ZvOpacity.disabled).padding(vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(ZvSpace.s3),
  ) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(title, color = c.text, style = ZvType.bodyStrong)
      if (subtitle != null) Text(subtitle, color = c.textMuted, style = ZvType.caption)
    }
    Box(
      Modifier.size(48.dp, 28.dp).clip(ZvShape.pill).background(trackColor)
        .border(ZvBorderWidth.hairline, if (checked) Color.Transparent else c.borderStrong, ZvShape.pill),
    ) {
      Box(
        Modifier.offset(x = thumbOffset).align(Alignment.CenterStart).size(22.dp).clip(ZvShape.pill)
          .background(thumbColor)
          .border(ZvBorderWidth.hairline, if (checked) Color.Transparent else c.borderStrong, ZvShape.pill),
      )
    }
  }
}

@Composable
fun ZvChip(
  label: String,
  selected: Boolean,
  enabled: Boolean = true,
  horizontalPadding: Dp = 14.dp,
  onClick: () -> Unit,
) {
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
      Modifier.clip(shape)
        .background(if (selected) c.actionSubtle else c.surface)
        .border(ZvBorderWidth.hairline, if (selected) c.action.copy(alpha = 0.35f) else c.borderSubtle, shape)
        .padding(horizontal = horizontalPadding, vertical = 7.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        label,
        color = if (selected) c.actionSubtleText else c.textSecondary,
        style = if (selected) ZvType.label else ZvType.meta,
        maxLines = 1,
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
    Modifier.fillMaxWidth().height(ZvSpace.s12).clip(ZvShape.control)
      .background(c.surfaceNested).border(ZvBorderWidth.hairline, c.borderSubtle, ZvShape.control),
  ) {
    val pad = ZvSpace.s1
    val gap = ZvSpace.s1
    val innerWidth = (maxWidth - pad * 2).coerceAtLeast(0.dp)
    val cellWidth = ((innerWidth - gap * (count - 1)) / count).coerceAtLeast(0.dp)
    val indicatorOffset by animateDpAsState(
      targetValue = (cellWidth + gap) * highlightedIndex,
      animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.85f, stiffness = 540f),
      label = "segmentedIndicator",
    )
    Box(
      Modifier.offset(x = pad + indicatorOffset, y = pad).width(cellWidth).height(ZvSpace.s10)
        .clip(ZvShape.badge).background(c.surface)
        .border(ZvBorderWidth.hairline, c.border, ZvShape.badge),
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
          if (highlighted) c.text else c.textMuted,
          animationSpec = if (reduceMotion) snap() else tween(140),
          label = "segmentedText",
        )
        Box(
          Modifier.weight(1f).fillMaxHeight().clip(ZvShape.badge)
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
            label,
            color = textColor,
            style = if (highlighted) ZvType.label else ZvType.meta,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}

@Composable
fun ZvBadge(
  text: String,
  tone: ZvTone = ZvTone.Neutral,
  icon: ImageVector? = null,
  mono: Boolean = false,
) {
  val (bg, fg, border) = zvToneColors(tone)
  Row(
    Modifier.clip(ZvShape.badge).background(bg)
      .then(if (tone == ZvTone.Neutral) Modifier.border(ZvBorderWidth.hairline, border, ZvShape.badge) else Modifier)
      .padding(horizontal = ZvSpace.s2, vertical = ZvSpace.s1),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(ZvSpace.s1),
  ) {
    if (icon != null) Icon(icon, null, tint = fg, modifier = Modifier.size(13.dp))
    Text(text, color = fg, style = if (mono) ZvType.mono.copy(fontSize = ZvFontSize.xs, fontWeight = ZvFontWeight.medium) else ZvType.badge, maxLines = 1)
  }
}

@Composable
private fun ZvStepButton(icon: ImageVector, label: String, onClick: () -> Unit) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  Box(
    Modifier.size(ZvSpace.touch).clip(CircleShape)
      .clickable(role = Role.Button, onClickLabel = label, onClick = {
        haptics.select()
        onClick()
      }),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      Modifier.size(36.dp).clip(ZvShape.badge).background(c.surfaceNested)
        .border(ZvBorderWidth.hairline, c.borderSubtle, ZvShape.badge),
      contentAlignment = Alignment.Center,
    ) {
      Icon(icon, contentDescription = label, tint = c.text, modifier = Modifier.size(18.dp))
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
  Column(Modifier.padding(vertical = ZvSpace.s1), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2)) {
      Text(label, Modifier.weight(1f), color = c.text, style = ZvType.bodyStrong)
      ZvStepButton(ZvIcons.Remove, tr("减少$label", "Decrease $label")) {
        onChange((value - safeStep).coerceIn(first, last))
      }
      Text(
        display,
        Modifier.widthIn(min = 60.dp).clip(ZvShape.badge).background(c.actionSubtle)
          .padding(horizontal = 10.dp, vertical = 6.dp)
          .semantics { contentDescription = "$label：$display" },
        color = c.actionSubtleText,
        style = ZvType.numeric,
        textAlign = TextAlign.Center,
      )
      ZvStepButton(ZvIcons.Add, tr("增加$label", "Increase $label")) {
        onChange((value + safeStep).coerceIn(first, last))
      }
    }
    BoxWithConstraints(
      Modifier.fillMaxWidth().height(ZvSpace.touch).semantics(mergeDescendants = true) {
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
        val thumbRadius = 11.dp.toPx()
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
      val thumbSize = 22.dp
      val usable = (maxWidth - thumbSize).coerceAtLeast(0.dp)
      Box(
        Modifier.align(Alignment.CenterStart).padding(horizontal = thumbSize / 2).fillMaxWidth()
          .height(6.dp).clip(ZvShape.pill).background(c.surfaceSunken),
      ) {
        Box(Modifier.fillMaxWidth(progress).fillMaxHeight().clip(ZvShape.pill).background(c.action))
      }
      Box(
        Modifier.align(Alignment.CenterStart).offset(x = usable * progress).size(thumbSize)
          .then(if (c.isDark) Modifier else Modifier.shadow(ZvElevation.xs, CircleShape, clip = false))
          .clip(CircleShape).background(c.action)
          .border(ZvBorderWidth.emphasis + 1.dp, c.surface, CircleShape),
      )
    }
  }
}

/** 宿主视图树内浮层：完整受 FLAG_SECURE 保护，仅在顶部拖柄区域响应下拉关闭以防滚动误关。 */
@Composable
fun ZvSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  val reduceMotion = LocalReduceMotion.current
  val dismissThresholdPx = with(LocalDensity.current) { 56.dp.toPx() }
  var entered by remember { mutableStateOf(false) }
  var dragOffset by remember { mutableFloatStateOf(0f) }
  LaunchedEffect(Unit) {
    entered = true
    haptics.tick()
  }
  val enter by animateFloatAsState(
    if (entered) 1f else 0f,
    animationSpec = if (reduceMotion) snap() else tween(220, easing = FastOutSlowInEasing),
    label = "sheetEnter",
  )
  BackHandler(onBack = { haptics.tick(); onClose() })
  Box(
    Modifier.fillMaxSize().zIndex(ZvZIndex.popover).graphicsLayer { alpha = enter }.background(c.scrim)
      .clickable(role = Role.Button, onClickLabel = tr("关闭", "Close"), onClick = {
        haptics.tick()
        onClose()
      }).imePadding(),
    contentAlignment = Alignment.BottomCenter,
  ) {
    Column(
      Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(max = 720.dp)
        .graphicsLayer {
          translationY = (1f - enter) * 240f + dragOffset
          alpha = enter
        }
        .zvFloatingSurface(c, ZvShape.sheet, ZvElevation.xl, c.surface, if (c.isDark) c.border else Color.Transparent)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        .navigationBarsPadding().padding(top = ZvSpace.s2),
    ) {
      Column(
        Modifier.fillMaxWidth().pointerInput(onClose, dismissThresholdPx) {
          detectVerticalDragGestures(
            onDragEnd = {
              if (dragOffset >= dismissThresholdPx) {
                haptics.tick()
                onClose()
              } else {
                dragOffset = 0f
              }
            },
            onDragCancel = { dragOffset = 0f },
            onVerticalDrag = { change, dragAmount ->
              change.consume()
              dragOffset = (dragOffset + dragAmount).coerceAtLeast(0f)
            },
          )
        },
      ) {
        Box(Modifier.fillMaxWidth().height(16.dp), contentAlignment = Alignment.Center) {
          Box(Modifier.size(36.dp, 4.dp).clip(ZvShape.pill).background(c.borderStrong))
        }
        Row(
          Modifier.padding(start = ZvSpace.s5, end = ZvSpace.s3, bottom = ZvSpace.s1),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(title, Modifier.weight(1f).semantics { heading() }, color = c.text, style = ZvType.title)
          ZvIconButton(ZvIcons.Close, tr("关闭", "Close"), onClose, outlined = false, tint = c.textSecondary)
        }
      }
      ZvDivider()
      Column(
        Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
          .padding(horizontal = ZvSpace.s5, vertical = ZvSpace.s4),
        verticalArrangement = Arrangement.spacedBy(ZvSpace.s3),
        content = content,
      )
    }
  }
}

@Composable
fun ZvSectionTitle(text: String, trailing: String? = null) {
  Row(
    Modifier.fillMaxWidth().padding(top = ZvSpace.s2, start = 2.dp, end = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, color = zvColors().textMuted, style = ZvType.section, modifier = Modifier.weight(1f))
    if (trailing != null) Text(trailing, color = zvColors().textMuted, style = ZvType.numericCaption)
  }
}

@Composable
fun ZvDivider(startIndent: Dp = 0.dp) = Box(
  Modifier.fillMaxWidth().padding(start = startIndent).height(ZvBorderWidth.hairline).background(zvColors().borderSubtle),
)

@Composable
fun ZvFab(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector = ZvIcons.Add) {
  val c = zvColors()
  val haptics = rememberZvHaptics()
  Row(
    modifier.defaultMinSize(minHeight = ZvSpace.s14)
      .zvFloatingSurface(c, ZvShape.pill, ZvElevation.md, c.action, if (c.isDark) c.borderStrong.copy(alpha = 0.35f) else Color.Transparent)
      .clickable(role = Role.Button, onClick = {
        haptics.confirm()
        onClick()
      }).padding(horizontal = ZvSpace.s5, vertical = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2),
  ) {
    Icon(icon, null, tint = c.actionText, modifier = Modifier.size(20.dp))
    Text(label, color = c.actionText, style = ZvType.button)
  }
}

@Composable
fun ZvBanner(
  text: String,
  error: Boolean = false,
  tone: ZvTone = if (error) ZvTone.Danger else ZvTone.Info,
) {
  val (bg, fg, border) = zvToneColors(tone)
  val icon = when (tone) {
    ZvTone.Danger, ZvTone.Warning -> ZvIcons.Warning
    ZvTone.Success -> ZvIcons.CheckCircle
    else -> ZvIcons.Info
  }
  Row(
    Modifier.fillMaxWidth().clip(ZvShape.control).background(bg)
      .border(ZvBorderWidth.hairline, border, ZvShape.control).padding(ZvSpace.s3),
    horizontalArrangement = Arrangement.spacedBy(ZvSpace.s3),
    verticalAlignment = Alignment.Top,
  ) {
    Icon(icon, null, tint = fg, modifier = Modifier.padding(top = 1.dp).size(18.dp))
    Text(
      text, color = fg, style = ZvType.meta,
      modifier = Modifier.semantics {
        liveRegion = if (tone == ZvTone.Danger) LiveRegionMode.Assertive else LiveRegionMode.Polite
      },
    )
  }
}

@Composable
fun ZvEmpty(title: String, subtitle: String? = null, icon: ImageVector = ZvIcons.Vault) {
  val c = zvColors()
  Column(
    Modifier.fillMaxWidth().padding(vertical = ZvSpace.s12, horizontal = ZvSpace.s6),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(ZvSpace.s3),
  ) {
    Box(
      Modifier.size(ZvSpace.s14).clip(ZvShape.card).background(c.surfaceNested)
        .border(ZvBorderWidth.hairline, c.borderSubtle, ZvShape.card),
      contentAlignment = Alignment.Center,
    ) {
      Icon(icon, null, tint = c.textSecondary, modifier = Modifier.size(26.dp))
    }
    Text(title, color = c.text, style = ZvType.bodyStrong, textAlign = TextAlign.Center)
    subtitle?.let { Text(it, color = c.textMuted, style = ZvType.meta, textAlign = TextAlign.Center) }
  }
}
