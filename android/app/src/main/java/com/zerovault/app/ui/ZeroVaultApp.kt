package com.zerovault.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.zerovault.app.storage.AndroidScreenOffLockGuard
import com.zerovault.app.ui.app.*
import com.zerovault.app.ui.components.*
import com.zerovault.app.ui.theme.*

@Composable
fun ZeroVaultApp(profiles: ProfilesViewModel) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  DisposableEffect(owner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_START) {
        AndroidScreenOffLockGuard.install(context)
        AndroidScreenOffLockGuard.onSessionUnlocked()
      }
    }
    owner.lifecycle.addObserver(observer)
    onDispose { owner.lifecycle.removeObserver(observer) }
  }
  val start by profiles.start.collectAsStateWithLifecycle()
  val settings by profiles.gateway.profiles.settings.collectAsStateWithLifecycle()
  val current by profiles.gateway.current.collectAsState()
  val dark = when (settings.optString("themeMode")) {
    "light" -> false
    "dark" -> true
    else -> isSystemInDarkTheme()
  }
  val window = (LocalActivity.current ?: error("缺少 Activity 宿主")).window
  LaunchedEffect(dark) {
    WindowCompat.getInsetsController(window, window.decorView).apply {
      isAppearanceLightStatusBars = !dark
      isAppearanceLightNavigationBars = !dark
    }
  }
  CompositionLocalProvider(LocalLanguage provides settings.optString("language", "zh-CN")) {
    ZvTheme(dark) {
      Box(Modifier.fillMaxSize().background(zvColors().background).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        val source = start.source
        val vault = current
        when {
          !start.loaded -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BrandMark()
            Text(start.error ?: tr("正在打开密码库…", "Opening vault…"), color = zvColors().text)
            if (start.error != null) ZvButton(tr("重试", "Retry"), profiles::load)
          }
          source != null -> key(source) { SourceScreen(profiles, source) }
          vault == null -> UnlockScreen(profiles, start)
          else -> key(vault) { VaultHome(profiles) }
        }
      }
    }
  }
}

