package com.deividpapps.fluxdl

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.deividpapps.fluxdl.ui.FluxAppRoute

class MainActivity : ComponentActivity() {

    /** URL recebida via Compartilhar / navegador. */
    private var sharedUrl by mutableStateOf<String?>(null)

    /** URL nova detectada na área de transferência (app aberto). */
    private var clipboardUrl by mutableStateOf<String?>(null)
    private var lastClipboardText: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 42
            )
        }
        handleIntent(intent)
        setContent {
            FluxAppRoute(
                pendingUrl = sharedUrl ?: clipboardUrl,
                onConsumePendingUrl = {
                    sharedUrl = null
                    clipboardUrl = null
                }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        readClipboardIfNewUrl()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                extractUrl(text)?.let { sharedUrl = it }
            }
            Intent.ACTION_VIEW -> {
                extractUrl(intent.dataString)?.let { sharedUrl = it }
            }
        }
    }

    private fun readClipboardIfNewUrl() {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            if (!cm.hasPrimaryClip()) return
            val clip: ClipData = cm.primaryClip ?: return
            if (clip.itemCount == 0) return
            val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
            if (text == lastClipboardText) return
            lastClipboardText = text
            extractUrl(text)?.let { clipboardUrl = it }
        } catch (_: Exception) {
            // Android restringe leitura em segundo plano: ignorar.
        }
    }

    companion object {
        fun extractUrl(text: String?): String? {
            if (text.isNullOrBlank()) return null
            val start = listOf("https://", "http://")
                .mapNotNull { scheme -> text.indexOf(scheme).takeIf { it >= 0 } }
                .minOrNull() ?: return null
            val end = text.indexOfAny(charArrayOf(' ', '\n', '\t', '\r'), start)
            return (if (end < 0) text.substring(start) else text.substring(start, end)).trim()
        }
    }
}
