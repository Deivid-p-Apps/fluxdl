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

    /** Magnet/.torrent recebido de outro app. */
    private var pendingTorrent by mutableStateOf<String?>(null)
    private var lastClipboardText: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        applyWindowBackground()
        enableEdgeToEdge()
        // Só pede a permissão se o usuário quer notificações de
        // progresso (ajuste desligado = notificação mínima do FGS,
        // sem precisar de permissão para ser útil).
        if (DownloadRuntime.settingsStore?.current?.notifications != false &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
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
                },
                pendingTorrent = pendingTorrent,
                onConsumePendingTorrent = { pendingTorrent = null }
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
                val stream = if (android.os.Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(
                        Intent.EXTRA_STREAM, android.net.Uri::class.java
                    )
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
                }
                if (stream != null &&
                    intent.type == "application/x-bittorrent"
                ) {
                    pendingTorrent = stream.toString()
                    return
                }
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val magnet = com.deividpapps.fluxdl.data.extractMagnet(text)
                if (magnet != null) {
                    pendingTorrent = magnet
                } else {
                    extractUrl(text)?.let { sharedUrl = it }
                }
            }
            Intent.ACTION_VIEW -> {
                val data = intent.dataString
                when {
                    data != null && data.startsWith("magnet:", ignoreCase = true) ->
                        pendingTorrent = data
                    intent.type == "application/x-bittorrent" && data != null ->
                        pendingTorrent = data
                    else -> extractUrl(data)?.let { sharedUrl = it }
                }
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
        fun extractUrl(text: String?): String? =
            com.deividpapps.fluxdl.data.extractHttpUrl(text)
    }
}
