package com.deividpapps.fluxdl.ui

import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.compose.runtime.saveable.Saver
import com.deividpapps.fluxdl.data.BrowserTabState
import com.deividpapps.fluxdl.data.BrowserTabsState
import com.deividpapps.fluxdl.data.decodeBrowserTabs
import com.deividpapps.fluxdl.data.encodeBrowserTabs
import com.deividpapps.fluxdl.data.hostFromUrl
import java.util.Collections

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

/** Troca de site aguardando confirmação (redirect/popup sem clique claro). */
internal data class PendingCrossHost(val url: String, val host: String, val tabId: String, val openInNewTab: Boolean = false)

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

    // Host da página cacheado junto da URL: shouldInterceptRequest roda por
    // sub-requisição (thread de fundo) e não pode reparsear a URL da página
    // centenas de vezes.
    @Volatile
    var pageHost: String? = null
        private set

    @Volatile
    var pageUrl: String = ""
        set(value) {
            field = value
            pageHost = hostFromUrl(value)
        }
}

internal val BrowserTabsSaver = Saver<BrowserTabsState, String>(
    save = { encodeBrowserTabs(it) },
    restore = {
        decodeBrowserTabs(it) ?: BrowserTabsState(
            listOf(BrowserTabState(id = "tab-1")), activeId = "tab-1"
        )
    }
)
