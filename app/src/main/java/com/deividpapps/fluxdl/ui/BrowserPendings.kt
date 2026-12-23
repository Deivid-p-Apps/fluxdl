package com.deividpapps.fluxdl.ui

import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.compose.runtime.saveable.Saver
import com.deividpapps.fluxdl.data.BrowserLiveSnapshot
import com.deividpapps.fluxdl.data.BrowserPageSnapshot
import com.deividpapps.fluxdl.data.BrowserTabState
import com.deividpapps.fluxdl.data.BrowserTabsState
import com.deividpapps.fluxdl.data.decodeBrowserTabs
import com.deividpapps.fluxdl.data.encodeBrowserTabs
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/** Pendências por guia, holders de WebView/file chooser e saver das guias. */
internal data class PendingBrowserDownload(
    val url: String,
    val fileName: String,
    val headers: Map<String, String>,
    val fileNameFromDisposition: Boolean = false,
    val tabId: String = ""
)

/** App externo aguardando confirmação, dono = guia que pediu. */
internal data class PendingExternal(val uri: Uri, val tabId: String)

/** Teto de WebViews vivas: além disso a guia antiga é descartada e recarrega ao voltar. */
internal const val BROWSER_MAX_LIVE_WEBVIEWS = 4

/**
 * Troca de site/popup aguardando confirmação (redirect sem clique claro,
 * popup cross-host ou popup de guia oculta/inativa). [isPopup] muda o texto
 * do diálogo: popup mesmo-site de guia de fundo não é "outro site".
 */
internal data class PendingCrossHost(
    val url: String,
    val host: String,
    val tabId: String,
    val openInNewTab: Boolean = false,
    val isPopup: Boolean = false
)

/**
 * Estado vivo publicado pela composição e lido pelos callbacks da WebView.
 * Atômico: callback em qualquer thread lê um snapshot inteiro e coerente,
 * nunca activeId de uma recomposição com visible de outra.
 */
internal class BrowserLiveStateHolder(initial: BrowserLiveSnapshot) {
    private val ref = AtomicReference(initial)

    fun update(snapshot: BrowserLiveSnapshot) {
        ref.set(snapshot)
    }

    fun snapshot(): BrowserLiveSnapshot = ref.get()
}

internal class FileChooserHolder {
    var callback: ValueCallback<Array<Uri>>? = null
    var tabId: String? = null
}

internal class WebViewHolder {
    var webView: WebView? = null
    var mobileUserAgent: String = ""
    var desktopUserAgent: String = ""
    var progress: Int = 0
    var lastDomScanUrl: String = ""
    var lastDomScanAtMs: Long = 0L
    var lastThumbnailAtMs: Long = 0L
    var lastUsedAtMs: Long = 0L
    val sniffSeen: MutableSet<String> =
        Collections.synchronizedSet(HashSet<String>())
    val videoSeen: MutableSet<String> =
        Collections.synchronizedSet(HashSet<String>())

    // Página atual como snapshot atômico (URL + host + fechada): a thread
    // de fundo do shouldInterceptRequest lê o holder DIRETO capturado na
    // factory — sem lookup em mapa compartilhado com a main e sem pares
    // URL/host de navegações diferentes.
    private val pageRef = AtomicReference(BrowserPageSnapshot())

    fun pageSnapshot(): BrowserPageSnapshot = pageRef.get()

    var pageUrl: String
        get() = pageRef.get().url
        set(value) {
            pageRef.updateAndGet { it.withUrl(value) }
        }

    val pageHost: String? get() = pageRef.get().host

    /** Guia fechada/evictada/renderer morto: callback tardio cai no vazio. */
    fun markClosed() {
        pageRef.updateAndGet { it.closedSnapshot() }
    }

    /**
     * Factory nova neste holder (volta de evicção/renderer): abre geração
     * nova e devolve o token dela. Todo callback captura o token e só age
     * se [isCurrent] — callback de WebView destruída não ressuscita quando
     * o holder reabre.
     */
    fun beginGeneration(): Int = pageRef.updateAndGet { it.reopened() }.generation

    fun isCurrent(generation: Int): Boolean = pageRef.get().isCurrent(generation)
}

internal val BrowserTabsSaver = Saver<BrowserTabsState, String>(
    save = { encodeBrowserTabs(it) },
    restore = {
        decodeBrowserTabs(it) ?: BrowserTabsState(
            listOf(BrowserTabState(id = "tab-1")), activeId = "tab-1"
        )
    }
)
