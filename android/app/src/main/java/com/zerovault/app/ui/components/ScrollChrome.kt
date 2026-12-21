package com.zerovault.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/**
 * 内容滚动驱动的动态外壳状态：
 * - 向下浏览内容（content 上移）：隐藏悬浮 Dock，并收起首页标题；
 * - 反向滚动：立即恢复；
 * - 在顶部继续下拉：触发搜索框弹出。
 * 动画由调用方的 animateDpAsState / AnimatedVisibility 执行，天然可打断。
 */
@Stable
class ScrollChromeState(
  private val haptics: ZvHaptics,
  density: Density,
) {
  var dockVisible by mutableStateOf(true)
    private set

  var headerVisible by mutableStateOf(true)
    private set

  var headerCollapseEnabled by mutableStateOf(true)
    private set

  private var scrollResponsive by mutableStateOf(true)
  var onPullDownAtTop: (() -> Unit)? = null
    private set

  private var scrollAccum = 0f
  private var pullAccum = 0f
  private val thresholdPx = with(density) { 22.dp.toPx() }
  private val pullThresholdPx = with(density) { 56.dp.toPx() }

  val nestedScrollConnection = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
      if (!scrollResponsive) return Offset.Zero
      val dy = consumed.y
      if (dy < 0f) {
        scrollAccum = (scrollAccum + dy).coerceAtMost(0f)
        pullAccum = 0f
        if (scrollAccum <= -thresholdPx) {
          scrollAccum = 0f
          hide()
        }
      } else if (dy > 0f) {
        scrollAccum = (scrollAccum + dy).coerceAtLeast(0f)
        if (scrollAccum >= thresholdPx) {
          scrollAccum = 0f
          show()
        }
      }
      val handler = onPullDownAtTop
      if (available.y > 0f && handler != null) {
        pullAccum += available.y
        if (pullAccum >= pullThresholdPx) {
          pullAccum = 0f
          dockVisible = true
          headerVisible = true
          handler()
          return Offset(0f, available.y)
        }
      } else if (available.y <= 0f) {
        pullAccum = 0f
      }
      return Offset.Zero
    }
  }

  fun hide() {
    var changed = false
    if (dockVisible) {
      dockVisible = false
      changed = true
    }
    if (headerCollapseEnabled && headerVisible) {
      headerVisible = false
      changed = true
    }
    if (changed) haptics.tick()
  }

  fun show() {
    var changed = false
    if (!dockVisible) {
      dockVisible = true
      changed = true
    }
    if (headerCollapseEnabled && !headerVisible) {
      headerVisible = true
      changed = true
    }
    if (changed) haptics.tick()
  }

  fun updateHeaderCollapseEnabled(enabled: Boolean) {
    headerCollapseEnabled = enabled
  }

  fun updateScrollResponsive(enabled: Boolean) {
    scrollResponsive = enabled
    if (!enabled) {
      scrollAccum = 0f
      pullAccum = 0f
    }
  }

  fun setPullDownHandler(handler: (() -> Unit)?) {
    onPullDownAtTop = handler
    if (handler == null) pullAccum = 0f
  }

  fun reset(showHeader: Boolean = true) {
    dockVisible = true
    headerVisible = showHeader
    scrollAccum = 0f
    pullAccum = 0f
  }

  fun forceShowHeader() {
    headerVisible = true
  }
}

@Composable
fun rememberScrollChromeState(): ScrollChromeState {
  val haptics = rememberZvHaptics()
  val density = LocalDensity.current
  return remember(haptics, density) { ScrollChromeState(haptics, density) }
}
