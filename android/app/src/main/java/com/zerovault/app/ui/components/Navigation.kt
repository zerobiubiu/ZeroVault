package com.zerovault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import com.zerovault.app.ui.app.TaskStatus
import com.zerovault.app.ui.theme.*

/** 由当前导航节点持有，退出或锁屏即取消任务并释放该节点的所有敏感状态。 */
@Composable
internal inline fun <reified T : ViewModel> scoped(vararg keys: Any?, crossinline create: () -> T): T {
  val store = remember(*keys) { ViewModelStore() }
  DisposableEffect(store) { onDispose { store.clear() } }
  return remember(store) {
    ViewModelProvider.create(store, object : ViewModelProvider.Factory {
      @Suppress("UNCHECKED_CAST")
      override fun <V : ViewModel> create(modelClass: Class<V>): V = create() as V
    })[T::class]
  }
}

/** 标记外层容器是否已处理顶部与水平安全区，防止 PageTopBar 重复内缩。 */
internal val LocalTopInsetHandled = staticCompositionLocalOf { false }

@Composable
private fun PageTopBar(title: String, back: (() -> Unit)?, actions: @Composable RowScope.() -> Unit) {
  val c = zvColors()
  val topHandled = LocalTopInsetHandled.current
  Column(
    Modifier.fillMaxWidth().background(c.background)
      .then(if (topHandled) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Row(
      Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .padding(start = if (back != null) ZvSpace.s3 else ZvSpace.s4, end = ZvSpace.s3)
        .heightIn(min = 60.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (back != null) ZvIconButton(ZvIcons.Back, tr("返回", "Back"), back)
      Text(
        title,
        Modifier.weight(1f).padding(start = if (back != null) ZvSpace.s2 else 0.dp, end = ZvSpace.s2).semantics { heading() },
        style = ZvType.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
      )
      actions()
    }
    ZvDivider()
  }
}

@Composable
internal fun Page(
  title: String,
  back: (() -> Unit)? = null,
  actions: @Composable RowScope.() -> Unit = {},
  bottomInset: Dp = ZvSpace.s8,
  content: @Composable ColumnScope.() -> Unit,
) {
  val c = zvColors()
  val chromeBottom = LocalZvBottomChromeHeight.current
  val effectiveBottom = maxOf(bottomInset, chromeBottom + ZvSpace.s6)
  val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  Column(Modifier.fillMaxSize().background(c.background)) {
    PageTopBar(title, back, actions)
    Box(Modifier.weight(1f).fillMaxWidth()) {
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
          Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = ZvSpace.s4, vertical = ZvSpace.s3),
          verticalArrangement = Arrangement.spacedBy(ZvSpace.s4),
        ) {
          content()
          Spacer(Modifier.height(effectiveBottom + navBottom))
        }
      }
      Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(ZvSpace.s12)
          .background(Brush.verticalGradient(listOf(Color.Transparent, c.background.copy(alpha = ZvOpacity.fadeMid), c.background))),
      )
    }
  }
}

/** 固定顶栏的页面：不滚动整页，由调用方自行组织固定头与独立滚动区。 */
@Composable
internal fun PageFixed(
  title: String,
  back: (() -> Unit)? = null,
  actions: @Composable RowScope.() -> Unit = {},
  content: @Composable ColumnScope.() -> Unit,
) {
  Column(Modifier.fillMaxSize().background(zvColors().background)) {
    PageTopBar(title, back, actions)
    Column(Modifier.weight(1f).fillMaxWidth(), content = content)
  }
}

@Composable
internal fun Chips(content: @Composable RowScope.() -> Unit) {
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2), content = content)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChipsWrap(content: @Composable FlowRowScope.() -> Unit) {
  FlowRow(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(ZvSpace.s2),
    verticalArrangement = Arrangement.spacedBy(0.dp),
    content = content,
  )
}

@Composable
internal fun Feedback(status: TaskStatus) {
  val text = status.error ?: if (status.busy) tr("正在处理…", "Working…") else return
  Text(
    text,
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    color = if (status.busy) zvColors().action else zvColors().danger,
    style = ZvType.meta,
  )
}

@Composable
internal fun Confirm(
  title: String,
  message: String? = null,
  confirmLabel: String = tr("确认", "Confirm"),
  danger: Boolean = true,
  cancel: () -> Unit,
  accept: () -> Unit,
) {
  ZvSheet(title, cancel) {
    if (!message.isNullOrBlank()) {
      Text(message, color = zvColors().textSecondary, style = ZvType.meta)
    }
    ZvButton(confirmLabel, accept, danger = danger)
    ZvButton(tr("取消", "Cancel"), cancel, secondary = true)
  }
}
