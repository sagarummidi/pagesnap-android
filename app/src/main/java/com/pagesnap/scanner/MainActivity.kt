package com.pagesnap.scanner

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pagesnap.scanner.ui.navigation.PageSnapNavHost
import com.pagesnap.scanner.ui.theme.AppThemeMode
import com.pagesnap.scanner.ui.theme.PageSnapTheme
import com.pagesnap.scanner.ui.theme.ThemePreferenceStore

class MainActivity : ComponentActivity() {

    private var pendingSharedUris by mutableStateOf<List<Uri>>(emptyList())
    private var themeMode by mutableStateOf(AppThemeMode.SYSTEM)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        themeMode = ThemePreferenceStore.load(this)
        pendingSharedUris = extractSharedUris(intent)
        val container = (application as PageSnapApp).container
        setContent {
            PageSnapTheme(themeMode = themeMode) {
                PageSnapNavHost(
                    container = container,
                    themeMode = themeMode,
                    onThemeModeChange = { next ->
                        themeMode = next
                        ThemePreferenceStore.save(this, next)
                    },
                    incomingSharedUris = pendingSharedUris,
                    onConsumeSharedUris = { pendingSharedUris = emptyList() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val uris = extractSharedUris(intent)
        if (uris.isNotEmpty()) {
            pendingSharedUris = uris
        }
    }

    private fun extractSharedUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                list.orEmpty()
            }
            else -> emptyList()
        }
    }
}
