package com.zerovault.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import com.zerovault.app.ui.ZeroVaultApp
import com.zerovault.app.ui.app.ProfilesViewModel

class MainActivity : FragmentActivity() {
  private val profiles by viewModels<ProfilesViewModel>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (savedInstanceState == null) open(intent)
    setContent { ZeroVaultApp(profiles) }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    open(intent)
  }

  private fun open(intent: Intent) {
    if (intent.action != Intent.ACTION_VIEW) return
    val uri = intent.data?.takeIf { it.scheme == "content" } ?: return
    profiles.external(uri, intent.flags)
  }
}
