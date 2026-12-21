package com.zerovault.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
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

private sealed interface RootStage {
  data object Loading : RootStage
  data class Source(val request: com.zerovault.app.ui.app.Source) : RootStage
  data object Unlock : RootStage
  data class Vault(val vault: OpenVault) : RootStage
}

private fun RootStage.key(): String = when (this) {
  RootStage.Loading -> "loading"
  is RootStage.Source -> "source"
  RootStage.Unlock -> "unlock"
  is RootStage.Vault -> "vault:${vault.id}"
}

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
        val stage: RootStage = when {
          !start.loaded -> RootStage.Loading
          source != null -> RootStage.Source(source)
          vault == null -> RootStage.Unlock
          else -> RootStage.Vault(vault)
        }
        val reduceMotion = LocalReduceMotion.current
        if (stage is RootStage.Unlock) {
          // 锁定/解锁是安全边界：立即销毁旧密码库或旧解锁页，不保留退出动画中的敏感页面。
          UnlockScreen(profiles, start)
        } else {
          AnimatedContent(
            targetState = stage,
            contentKey = { it.key() },
            transitionSpec = {
              if (reduceMotion) {
                fadeIn(tween(140)) togetherWith fadeOut(tween(100))
              } else {
                (fadeIn(tween(260, easing = FastOutSlowInEasing)) + scaleIn(
                  animationSpec = tween(280, easing = FastOutSlowInEasing),
                  initialScale = 0.985f,
                )) togetherWith (fadeOut(tween(180)) + scaleOut(
                  animationSpec = tween(200, easing = FastOutSlowInEasing),
                  targetScale = 0.99f,
                ))
              }
            },
            modifier = Modifier.fillMaxSize(),
            label = "rootStage",
          ) { s ->
            when (s) {
              RootStage.Loading -> Column(
                Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
              ) {
                BrandMark()
                Spacer(Modifier.height(12.dp))
                Text(start.error ?: tr("正在打开密码库…", "Opening vault…"), color = zvColors().text)
                if (start.error != null) ZvButton(tr("重试", "Retry"), profiles::load)
              }
              is RootStage.Source -> key(s.request) { SourceScreen(profiles, s.request) }
              RootStage.Unlock -> Box(Modifier.fillMaxSize())
              is RootStage.Vault -> key(s.vault.id) { VaultHomeContent(profiles, s.vault) }
            }
          }
        }
      }
    }
  }
}

