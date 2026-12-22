package com.zerovault.app.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

class ContrastTokenTest {
  @Test
  fun semanticPairsStayAtLeastWcagAa() {
    val root = System.getProperty("zerovault.repo.root") ?: error("缺少 zerovault.repo.root")
    val json = JSONObject(File(root, "design-tokens.json").readText())
    val checks = mutableListOf<String>()
    var minRatio = Double.MAX_VALUE
    var minPair = ""
    for (mode in listOf("light", "dark", "oled")) {
      val palette = json.getJSONObject("semantic").getJSONObject(mode)
      val pairs = listOf(
        "text" to "background",
        "text" to "surface",
        "text" to "surfaceRaised",
        "text" to "surfaceNested",
        "textSecondary" to "background",
        "textSecondary" to "surface",
        "textSecondary" to "surfaceNested",
        "textMuted" to "background",
        "textMuted" to "surface",
        "textMuted" to "surfaceNested",
        "textMuted" to "surfaceSunken",
        "actionText" to "action",
        "actionText" to "actionPressed",
        "actionSubtleText" to "actionSubtle",
        "action" to "surface",
        "action" to "background",
        "success" to "surface",
        "successSubtleText" to "successSubtle",
        "warning" to "surface",
        "warningSubtleText" to "warningSubtle",
        "danger" to "surface",
        "dangerText" to "danger",
        "dangerText" to "dangerPressed",
        "dangerSubtleText" to "dangerSubtle",
        "info" to "surface",
        "infoSubtleText" to "infoSubtle",
        "text" to "surfacePressed",
        "textSecondary" to "surfacePressed",
        "syntaxLetter" to "surface",
        "syntaxLetter" to "surfaceSunken",
        "syntaxDigit" to "surface",
        "syntaxDigit" to "surfaceSunken",
        "syntaxSymbol" to "surface",
        "syntaxSymbol" to "surfaceSunken",
        "tabActive" to "tabBarBg",
        "tabInactive" to "tabBarBg",
      )
      for ((fg, bg) in pairs) {
        val ratio = contrast(palette.getString(fg), palette.getString(bg))
        checks += "$mode $fg/$bg=$ratio"
        if (ratio < minRatio) { minRatio = ratio; minPair = "$mode $fg/$bg" }
        assertTrue("$mode $fg/$bg = $ratio", ratio >= 4.5)
      }
      val avatars = json.getJSONObject("avatarPalette").getJSONArray(mode)
      for (i in 0 until avatars.length()) {
        val swatch = avatars.getJSONObject(i)
        val ratio = contrast(swatch.getString("fg"), swatch.getString("bg"))
        checks += "$mode avatar ${swatch.getString("name")}=$ratio"
        if (ratio < minRatio) { minRatio = ratio; minPair = "$mode avatar ${swatch.getString("name")}" }
        assertTrue("$mode avatar ${swatch.getString("name")} = $ratio", ratio >= 4.5)
      }
    }
    assertEquals(126, checks.size)
    println("Contrast gate OK: ${checks.size} pairs, min=${"%.2f".format(minRatio)}:1 ($minPair)")
  }

  private fun contrast(fg: String, bg: String): Double {
    val lighter = maxOf(luminance(fg), luminance(bg))
    val darker = minOf(luminance(fg), luminance(bg))
    return (lighter + 0.05) / (darker + 0.05)
  }

  private fun luminance(hex: String): Double {
    val clean = hex.removePrefix("#")
    val value = clean.toLong(16)
    val channels = listOf((value shr 16) and 0xFF, (value shr 8) and 0xFF, value and 0xFF)
    val linear = channels.map { channel ->
      val s = channel / 255.0
      if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2]
  }
}
