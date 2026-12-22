package com.zerovault.app.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

@Immutable
data class AvatarSwatch(val name: String, val bg: Color, val fg: Color)

val LocalZvColors = staticCompositionLocalOf { LightColors }
val LocalAvatars = staticCompositionLocalOf { LightAvatars }
internal val LocalReduceMotion = staticCompositionLocalOf { false }

/** 当前页面底部固定悬浮导航栏（如手机端 Dock）占用的安全高度，消除各屏魔法边距。 */
internal val LocalZvBottomChromeHeight = staticCompositionLocalOf<Dp> { 0.dp }

object ZvShape {
  val badge = RoundedCornerShape(ZvRadius.xs)
  val avatar = RoundedCornerShape(ZvRadius.md)
  val control = RoundedCornerShape(ZvRadius.md)
  val card = RoundedCornerShape(ZvRadius.lg)
  val sheet = RoundedCornerShape(topStart = ZvRadius.xl, topEnd = ZvRadius.xl)
  val button = RoundedCornerShape(ZvRadius.full)
  val pill = RoundedCornerShape(ZvRadius.full)
}

object ZvType {
  private fun style(
    size: TextUnit,
    weight: FontWeight = ZvFontWeight.regular,
    lineHeightMultiplier: Float = ZvLineHeight.normal,
    letterSpacing: TextUnit = ZvLetterSpacing.normal,
    mono: Boolean = false,
    tabular: Boolean = false,
  ) = TextStyle(
    fontSize = size,
    fontWeight = weight,
    lineHeight = size * lineHeightMultiplier,
    letterSpacing = letterSpacing,
    fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
    fontFeatureSettings = if (tabular || mono) "tnum" else null,
  )

  val display = style(ZvFontSize.xl2, ZvFontWeight.semibold, ZvLineHeight.tight, ZvLetterSpacing.tight)
  val title = style(ZvFontSize.xl, ZvFontWeight.semibold, ZvLineHeight.tight, ZvLetterSpacing.snug)
  val heading = style(ZvFontSize.lg, ZvFontWeight.semibold, ZvLineHeight.tight, ZvLetterSpacing.snug)
  val bodyStrong = style(ZvFontSize.base, ZvFontWeight.medium, ZvLineHeight.tight)
  val body = style(ZvFontSize.base, ZvFontWeight.regular, ZvLineHeight.normal)
  val button = style(ZvFontSize.base, ZvFontWeight.medium, ZvLineHeight.tight)
  val label = style(ZvFontSize.sm, ZvFontWeight.medium, ZvLineHeight.tight)
  val meta = style(ZvFontSize.sm, ZvFontWeight.regular, ZvLineHeight.normal)
  val caption = style(ZvFontSize.xs, ZvFontWeight.regular, ZvLineHeight.normal)
  val badge = style(ZvFontSize.xs, ZvFontWeight.medium, ZvLineHeight.tight)
  val section = style(ZvFontSize.xs, ZvFontWeight.medium, ZvLineHeight.tight, ZvLetterSpacing.wider)
  val numeric = style(ZvFontSize.sm, ZvFontWeight.medium, ZvLineHeight.tight, tabular = true)
  val numericCaption = style(ZvFontSize.xs, ZvFontWeight.medium, ZvLineHeight.tight, tabular = true)
  val mono = style(ZvFontSize.sm, ZvFontWeight.regular, ZvLineHeight.normal, mono = true, tabular = true)
  val password = style(ZvFontSize.base, ZvFontWeight.regular, ZvLineHeight.normal, mono = true, tabular = true)
  val monoLg = style(ZvFontSize.lg, ZvFontWeight.medium, ZvLineHeight.normal, mono = true, tabular = true)
  val monoHero = style(ZvFontSize.xl3, ZvFontWeight.medium, ZvLineHeight.tight, ZvLetterSpacing.wide, mono = true, tabular = true)
}

private fun ZvColors.toMaterialColorScheme() = if (isDark) {
  darkColorScheme(
    primary = action,
    onPrimary = actionText,
    primaryContainer = actionSubtle,
    onPrimaryContainer = actionSubtleText,
    secondary = info,
    onSecondary = actionText,
    secondaryContainer = infoSubtle,
    onSecondaryContainer = infoSubtleText,
    background = background,
    onBackground = text,
    surface = surface,
    onSurface = text,
    surfaceVariant = surfaceNested,
    onSurfaceVariant = textSecondary,
    error = danger,
    onError = dangerText,
    errorContainer = dangerSubtle,
    onErrorContainer = dangerSubtleText,
    outline = borderStrong,
    outlineVariant = borderSubtle,
    scrim = scrim,
  )
} else {
  lightColorScheme(
    primary = action,
    onPrimary = actionText,
    primaryContainer = actionSubtle,
    onPrimaryContainer = actionSubtleText,
    secondary = info,
    onSecondary = actionText,
    secondaryContainer = infoSubtle,
    onSecondaryContainer = infoSubtleText,
    background = background,
    onBackground = text,
    surface = surface,
    onSurface = text,
    surfaceVariant = surfaceNested,
    onSurfaceVariant = textSecondary,
    error = danger,
    onError = dangerText,
    errorContainer = dangerSubtle,
    onErrorContainer = dangerSubtleText,
    outline = borderStrong,
    outlineVariant = borderSubtle,
    scrim = scrim,
  )
}

private val ZvMaterialTypography = Typography(
  displaySmall = ZvType.display,
  headlineSmall = ZvType.title,
  titleLarge = ZvType.title,
  titleMedium = ZvType.heading,
  titleSmall = ZvType.bodyStrong,
  bodyLarge = ZvType.body,
  bodyMedium = ZvType.meta,
  bodySmall = ZvType.caption,
  labelLarge = ZvType.button,
  labelMedium = ZvType.label,
  labelSmall = ZvType.caption,
)

private val ZvMaterialShapes = Shapes(
  extraSmall = ZvShape.badge,
  small = ZvShape.control,
  medium = ZvShape.card,
  large = RoundedCornerShape(ZvRadius.xl),
  extraLarge = ZvShape.pill,
)

/** 统一解析主题模式（system / light / dark / oled），保留浅深与纯黑三套色板。 */
@Composable
fun ZvTheme(themeMode: String = "system", content: @Composable () -> Unit) {
  val systemDark = isSystemInDarkTheme()
  val (colors, avatars) = when (themeMode) {
    "light" -> LightColors to LightAvatars
    "dark" -> DarkColors to DarkAvatars
    "oled" -> OledColors to OledAvatars
    else -> if (systemDark) DarkColors to DarkAvatars else LightColors to LightAvatars
  }
  val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]
  val selection = remember(colors) {
    TextSelectionColors(handleColor = colors.focusRing, backgroundColor = colors.ripple)
  }
  val scheme = remember(colors) { colors.toMaterialColorScheme() }
  MaterialTheme(colorScheme = scheme, typography = ZvMaterialTypography, shapes = ZvMaterialShapes) {
    CompositionLocalProvider(
      LocalZvColors provides colors,
      LocalAvatars provides avatars,
      LocalReduceMotion provides (scale?.scaleFactor == 0f),
      LocalIndication provides ripple(color = colors.ripple),
      LocalContentColor provides colors.text,
      LocalTextStyle provides ZvType.body,
      LocalTextSelectionColors provides selection,
      content = content,
    )
  }
}

@Composable
fun zvColors(): ZvColors = LocalZvColors.current

@Composable
fun zvAvatars(): List<AvatarSwatch> = LocalAvatars.current
