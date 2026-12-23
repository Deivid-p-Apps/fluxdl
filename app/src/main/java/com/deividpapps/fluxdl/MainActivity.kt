package com.deividpapps.fluxdl

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.deividpapps.fluxdl.service.DownloadRuntime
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
        applyWindowBackground()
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

    /**
     * Fundo da janela casando com o tema EFETIVO do app (inclusive
     * forçado claro/escuro contrário ao sistema): sem isto, o frame
     * entre o splash e a primeira superfície Compose mostrava a cor do
     * modo noite do sistema (flash branco/preto). Limite restante: o
     * splash do sistema em si é desenhado antes do onCreate a partir do
     * tema XML (values/values-night), então com tema forçado divergente
     * ele ainda pode divergir por instantes — não há API para mudá-lo
     * antes da Activity existir.
     */
    private fun applyWindowBackground() {
        // prepare() já rodou na Application (fast-path, sem lock): ler o
        // tema salvo aqui não bloqueia a abertura.
        val themeMode = DownloadRuntime.settingsStore?.current?.themeMode
        val systemDark = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = when (themeMode) {
            "LIGHT" -> false
            "DARK" -> true
            else -> systemDark
        }
        // Mesmas cores do background do tema Compose / splash_bg.
        window.setBackgroundDrawable(
            ColorDrawable(if (dark) Color.rgb(0x15, 0x15, 0x15)
                          else Color.rgb(0xF6, 0xF6, 0xF6))
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // configChanges evita recriar a Activity (WebViews/pendências
        // sobrevivem à rotação); o fundo da janela acompanha o tema.
        applyWindowBackground()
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
