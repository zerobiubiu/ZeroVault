package com.zerovault.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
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

@Composable
private fun PageTopBar(title: String, back: (() -> Unit)?, actions: @Composable RowScope.() -> Unit) {
  Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Row(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = 60.dp),
      verticalAlignment = Alignment.CenterVertically) {
      if (back != null) ZvIconButton(Icons.AutoMirrored.Filled.ArrowBack, tr("返回", "Back"), back)
      Text(
        title,
        Modifier.weight(1f).padding(start = if (back != null) 8.dp else 4.dp, end = 8.dp).semantics { heading() },
        style = ZvType.title, color = zvColors().text, maxLines = 1,
      )
      actions()
    }
  }
}

@Composable
internal fun Page(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {},
  bottomInset: Dp = 32.dp, content: @Composable ColumnScope.() -> Unit) {
  Column(Modifier.fillMaxSize().background(zvColors().background)) {
    PageTopBar(title, back, actions)
    val background = zvColors().background
    Box(Modifier.weight(1f).fillMaxWidth()) {
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp)) {
          content()
          Spacer(Modifier.height(bottomInset))
        }
      }
      Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(32.dp)
          .background(Brush.verticalGradient(listOf(Color.Transparent, background.copy(alpha = 0.92f), background))),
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
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChipsWrap(content: @Composable FlowRowScope.() -> Unit) {
  FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
}

@Composable
internal fun Feedback(status: TaskStatus) {
  val text = status.error ?: if (status.busy) tr("正在处理…", "Working…") else return
  Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = if (status.busy) zvColors().action else zvColors().danger, style = ZvType.meta)
}

@Composable
internal fun Confirm(title: String, cancel: () -> Unit, accept: () -> Unit) {
  ZvSheet(title, cancel) {
    ZvButton(tr("确认", "Confirm"), accept, danger = true)
    ZvButton(tr("取消", "Cancel"), cancel, secondary = true)
  }
}
