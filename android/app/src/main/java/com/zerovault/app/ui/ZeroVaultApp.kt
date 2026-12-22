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
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zerovault.app.storage.AndroidScreenOffLockGuard
import com.zerovault.app.ui.app.OpenVault
import com.zerovault.app.ui.app.ProfilesViewModel
import com.zerovault.app.ui.app.Source
import com.zerovault.app.ui.components.BrandMark
import com.zerovault.app.ui.components.LocalLanguage
import com.zerovault.app.ui.components.ZvButton
import com.zerovault.app.ui.components.tr
import com.zerovault.app.ui.theme.LocalReduceMotion
import com.zerovault.app.ui.theme.ZvSpace
import com.zerovault.app.ui.theme.ZvTheme
import com.zerovault.app.ui.theme.ZvType
import com.zerovault.app.ui.theme.zvColors

private sealed interface RootStage {
  data object Loading : RootStage
  data class SourceStage(val request: Source) : RootStage
  data object Unlock : RootStage
  data class Vault(val vault: OpenVault) : RootStage
}

private fun RootStage.key(): String = when (this) {
  RootStage.Loading -> "loading"
  is RootStage.SourceStage -> "source"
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
  val themeMode = settings.optString("themeMode", "system")
  val systemDark = isSystemInDarkTheme()
  val dark = when (themeMode) {
    "light" -> false
    "dark", "oled" -> true
    else -> systemDark
  }
  val window = (LocalActivity.current ?: error("缺少 Activity 宿主")).window
  LaunchedEffect(dark) {
    WindowCompat.getInsetsController(window, window.decorView).apply {
      isAppearanceLightStatusBars = !dark
      isAppearanceLightNavigationBars = !dark
    }
  }
  CompositionLocalProvider(LocalLanguage provides settings.optString("language", "zh-CN")) {
    ZvTheme(themeMode) {
      Box(Modifier.fillMaxSize().background(zvColors().background).imePadding()) {
        val source = start.source
        val vault = current
        val stage: RootStage = when {
          !start.loaded -> RootStage.Loading
          source != null -> RootStage.SourceStage(source)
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
                (fadeIn(tween(240, easing = FastOutSlowInEasing)) + scaleIn(
                  animationSpec = tween(260, easing = FastOutSlowInEasing),
                  initialScale = 0.988f,
                )) togetherWith (fadeOut(tween(160)) + scaleOut(
                  animationSpec = tween(180, easing = FastOutSlowInEasing),
                  targetScale = 0.992f,
                ))
              }
            },
            modifier = Modifier.fillMaxSize(),
            label = "rootStage",
          ) { s ->
            when (s) {
              RootStage.Loading -> Column(
                Modifier.fillMaxSize().padding(ZvSpace.s6),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
              ) {
                BrandMark()
                Spacer(Modifier.height(ZvSpace.s4))
                Text(
                  start.error ?: tr("正在打开密码库…", "Opening vault…"),
                  color = zvColors().textSecondary,
                  style = ZvType.meta,
                )
                if (start.error != null) {
                  Spacer(Modifier.height(ZvSpace.s4))
                  ZvButton(tr("重试", "Retry"), profiles::load, Modifier.widthIn(max = 220.dp))
                }
              }
              is RootStage.SourceStage -> key(s.request) { SourceScreen(profiles, s.request) }
              RootStage.Unlock -> Box(Modifier.fillMaxSize())
              is RootStage.Vault -> key(s.vault.id) { VaultHomeContent(profiles, s.vault) }
            }
          }
        }
      }
    }
  }
}
