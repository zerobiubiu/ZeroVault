package com.zerovault.app.ui.components

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/** 统一的马达反馈入口：按语义区分轻触、确认、拒绝与开关，遵循系统触觉设置。 */
class ZvHaptics(private val view: View) {
  private fun perform(constant: Int) {
    if (view.isAttachedToWindow) view.performHapticFeedback(constant)
  }

  /** 列表滚动阈值、拖动选框、标题/停靠栏显隐等轻量级反馈。 */
  fun tick() = perform(HapticFeedbackConstants.CLOCK_TICK)

  /** Tab、筛选、预设、滑块等离散选择变化。 */
  fun select() = perform(HapticFeedbackConstants.CLOCK_TICK)

  /** 开关、勾选类状态切换。 */
  fun toggle() = perform(HapticFeedbackConstants.CONTEXT_CLICK)

  /** 主操作完成、解锁、复制等确认动作。 */
  fun confirm() = perform(
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
    else HapticFeedbackConstants.LONG_PRESS,
  )

  /** 错误、危险操作或失败反馈。 */
  fun reject() = perform(
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT
    else HapticFeedbackConstants.LONG_PRESS,
  )

  /** 长按、拖拽抓取。 */
  fun longPress() = perform(HapticFeedbackConstants.LONG_PRESS)
}

@Composable
fun rememberZvHaptics(): ZvHaptics {
  val view = LocalView.current
  return remember(view) { ZvHaptics(view) }
}
