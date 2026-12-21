package com.zerovault.app.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.unit.TextUnit

@Immutable
data class AvatarSwatch(val name: String, val bg: Color, val fg: Color)

val LocalZvColors = staticCompositionLocalOf { LightColors }
val LocalAvatars = staticCompositionLocalOf { LightAvatars }
internal val LocalReduceMotion = staticCompositionLocalOf { false }

object ZvShape {
  val control = RoundedCornerShape(ZvRadius.md)
  val button = RoundedCornerShape(ZvRadius.full)
  val card = RoundedCornerShape(ZvRadius.lg)
  val sheet = RoundedCornerShape(topStart = ZvRadius.xl, topEnd = ZvRadius.xl)
  val pill = RoundedCornerShape(ZvRadius.full)
}

object ZvType {
  private fun style(size: TextUnit, strong: Boolean = false, tight: Boolean = false) = TextStyle(
    fontSize = size,
    fontWeight = if (strong) ZvFontWeight.semibold else ZvFontWeight.regular,
    lineHeight = size * if (tight) ZvLineHeight.tight else ZvLineHeight.normal,
  )

  val display = style(ZvFontSize.xl2, strong = true, tight = true)
  val title = style(ZvFontSize.xl, strong = true, tight = true)
  val heading = style(ZvFontSize.lg, strong = true, tight = true)
  val label = style(ZvFontSize.sm, strong = true, tight = true)
  val section = style(ZvFontSize.xs, strong = true, tight = true)
  val button = style(ZvFontSize.base, strong = true)
  val body = style(ZvFontSize.base)
  val meta = style(ZvFontSize.sm)
  val caption = style(ZvFontSize.xs)
  val bodyStrong = style(ZvFontSize.base, strong = true, tight = true)
  val password = button.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum")
}

@Composable
fun ZvTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
  val colors = if (dark) DarkColors else LightColors
  val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]
  val selection = remember(colors) {
    TextSelectionColors(handleColor = colors.focusRing, backgroundColor = colors.ripple)
  }
  CompositionLocalProvider(
    LocalZvColors provides colors,
    LocalAvatars provides if (dark) DarkAvatars else LightAvatars,
    LocalReduceMotion provides (scale?.scaleFactor == 0f),
    LocalIndication provides ripple(color = colors.ripple),
    LocalContentColor provides colors.text,
    LocalTextStyle provides ZvType.body,
    LocalTextSelectionColors provides selection,
    content = content,
  )
}

@Composable
fun zvColors(): ZvColors = LocalZvColors.current

@Composable
fun zvAvatars(): List<AvatarSwatch> = LocalAvatars.current
