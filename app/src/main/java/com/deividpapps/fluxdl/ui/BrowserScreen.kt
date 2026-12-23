package com.deividpapps.fluxdl.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.BROWSER_MAX_TABS
import com.deividpapps.fluxdl.data.BROWSER_USER_NAV_CHAIN_MS
import com.deividpapps.fluxdl.data.BrowserLiveSnapshot
import com.deividpapps.fluxdl.data.BrowserPopupDisposition
import com.deividpapps.fluxdl.data.BrowserTabState
import com.deividpapps.fluxdl.data.BrowserTabsState
import com.deividpapps.fluxdl.data.browserPopupDisposition
import com.deividpapps.fluxdl.data.DetectedVideo
import com.deividpapps.fluxdl.data.addDetectedVideo
import com.deividpapps.fluxdl.data.addDetectedVideos
import com.deividpapps.fluxdl.data.browserSuggestions
import com.deividpapps.fluxdl.data.classifyDetectedMedia
import com.deividpapps.fluxdl.data.closeBrowserTab
import com.deividpapps.fluxdl.data.decodeBrowserTabs
import com.deividpapps.fluxdl.data.detectedMediaFormat
import com.deividpapps.fluxdl.data.encodeBrowserTabs
import com.deividpapps.fluxdl.data.extractDomVideos
import com.deividpapps.fluxdl.data.openBrowserTab
import com.deividpapps.fluxdl.data.rememberClosedTabId
import com.deividpapps.fluxdl.data.selectBrowserTab
import com.deividpapps.fluxdl.data.showHomeAfterPageStarted
import com.deividpapps.fluxdl.data.updateBrowserTab
import com.deividpapps.fluxdl.data.BrowserNavigationDecision
import com.deividpapps.fluxdl.data.DOM_SNIFF_SCRIPT
import com.deividpapps.fluxdl.data.SniffedLink
import com.deividpapps.fluxdl.data.addSniffCandidate
import com.deividpapps.fluxdl.data.addSniffCandidates
import com.deividpapps.fluxdl.data.buildBrowserHeaders
import com.deividpapps.fluxdl.data.decideBrowserNavigation
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.deriveDownloadFileName
import com.deividpapps.fluxdl.data.extractDomCandidates
import com.deividpapps.fluxdl.data.fileNameFromContentDisposition
import com.deividpapps.fluxdl.data.formatAddressForDisplay
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.isAdOrTrackerHost
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.isKnownPopunderUrl
import com.deividpapps.fluxdl.data.normalizeBrowserInput
import com.deividpapps.fluxdl.data.rawSchemeFromUrl
import java.util.concurrent.atomic.AtomicInteger
import java.util.Locale


/**
 * Navegador interno reformulado: chrome único e mínimo (barra de endereço em
 * pill + barra inferior com rótulos), página inicial interna limpa, sheets
 * no lugar de diálogos apertados e proteção de verdade — anúncio/tracker
 * bloqueado na sub-requisição, popup sem gesto barrado, app externo só com
 * confirmação, contador de bloqueados no menu.
 *
 * Downloads nunca passam pelo WebView: interceptamos o pedido, montamos
 * User-Agent + Cookie + Referer e abrimos a folha de confirmação (que sonda
 * o servidor e obtém o nome real antes de enfileirar no motor Rust).
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    vm: FluxViewModel,
    settings: AppSettings,
    initialUrl: String? = null,
    onExitToHome: () -> Unit = {},
    visible: Boolean = true
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val fileChooserHolder = remember { FileChooserHolder() }

    val sslErrorMsg = stringResource(R.string.browser_ssl_error)
    val loadErrorMsg = stringResource(R.string.browser_load_error)
    val httpErrorMsg = stringResource(R.string.browser_http_error)
    val invalidAddressMsg = stringResource(R.string.browser_invalid_address)
    val blobUnsupportedMsg = stringResource(R.string.browser_blob_unsupported)
    val rendererGoneMsg = stringResource(R.string.browser_renderer_gone)
    val linkCopiedMsg = stringResource(R.string.browser_link_copied)
    val externalFailedMsg = stringResource(R.string.browser_external_failed)
    val addressFieldLabel = stringResource(R.string.browser_address_label)
    val tabsLimitMsg = stringResource(R.string.browser_tabs_limit, BROWSER_MAX_TABS)

    val startUrl = remember(initialUrl) { normalizeBrowserInput(initialUrl.orEmpty()) }
    // Guias restauradas do processo anterior (URL/título/desktop por guia);
    // WebView de cada uma nasce preguiçosa ao ser exibida. Sem restauração,
    // uma guia inicial (home interna ou URL de entrada).
    val initialTabs = remember {
        val restored = decodeBrowserTabs(settings.browserTabs)
        val base = restored ?: BrowserTabsState(
            listOf(
                BrowserTabState(
                    id = "tab-1",
                    url = startUrl.orEmpty(),
                    showHome = startUrl == null,
                    webViewCreated = startUrl != null,
                    desktopMode = settings.browserDesktopMode
                )
            ),
            activeId = "tab-1"
        )
        if (startUrl != null && restored != null &&
            base.tabs.none { it.url == startUrl }
        ) {
            val id = "tab-" + System.nanoTime().toString(36)
            openBrowserTab(
                base,
                BrowserTabState(
                    id = id, url = startUrl, showHome = false,
                    webViewCreated = true,
                    desktopMode = settings.browserDesktopMode
                )
            ) ?: base
        } else {
            base
        }
    }
    var tabsState by rememberSaveable(stateSaver = BrowserTabsSaver) {
        mutableStateOf(initialTabs)
    }
    val activeTab = tabsState.active
    // Estado VIVO para callbacks da WebView: a factory roda uma vez e as
    // closures dela sobrevivem a recomposições — capturar activeTab/visible
    // daquela composição congelava o passado (guia de fundo sobrescrevia a
    // barra da ativa, popup sequestrava a guia errada). A composição
    // republica o snapshot a cada recomposição; callback só lê dele.
    val liveState = remember {
        BrowserLiveStateHolder(
            BrowserLiveSnapshot(
                activeId = activeTab.id,
                visible = visible,
                activeShowHome = activeTab.showHome
            )
        )
    }
    // SideEffect é re-registrado com closure fresca a cada recomposição e
    // roda ao aplicar o frame: callback da main nunca lê composição velha
    // além da janela de um frame inerente ao Compose.
    SideEffect {
        liveState.update(
            BrowserLiveSnapshot(
                activeId = activeTab.id,
                visible = visible,
                activeShowHome = activeTab.showHome
            )
        )
    }
    // Runtime por guia (WebView, dedupe, progresso): fora do estado
    // persistível. Só a guia ativa fica anexada; inativas pausadas.
    val holders = remember { mutableMapOf<String, WebViewHolder>() }
    // Guias fechadas: callback tardio não recria holder de guia morta.
    // Com teto (ordem de inserção): sessão longa não acumula id pra sempre.
    val closedTabIds = remember { linkedSetOf<String>() }
    val sniffedByTab = remember { mutableStateMapOf<String, List<SniffedLink>>() }
    val videosByTab = remember { mutableStateMapOf<String, List<DetectedVideo>>() }
    val thumbnails = remember { mutableStateMapOf<String, Bitmap>() }
    fun holderFor(tabId: String): WebViewHolder =
        if (tabId in closedTabIds || tabsState.tabs.none { it.id == tabId }) {
            // Transitório e descartável: escrita tardia cai no vazio.
            WebViewHolder()
        } else {
            holders.getOrPut(tabId) { WebViewHolder() }
        }
    val webViewHolder = holderFor(activeTab.id)
    val sniffed = sniffedByTab[activeTab.id] ?: emptyList()
    val detectedVideos = videosByTab[activeTab.id] ?: emptyList()

    // Estado sem delegação: onProgressChanged dispara por ponto percentual
    // e ler isso na composição recompunha a tela inteira do navegador.
    val progressState = remember { mutableIntStateOf(0) }
    // Pendências em fila POR GUIA: diálogo/folha só aparece com o navegador
    // visível; oculto, espera (nunca vaza sobre a Home do app) e fechar a
    // guia dona limpa as dela. Uma guia não sobrescreve a pendência da outra.
    var pendingDownloads by remember {
        mutableStateOf<List<PendingBrowserDownload>>(emptyList())
    }
    var pendingExternals by remember {
        mutableStateOf<List<PendingExternal>>(emptyList())
    }
    var pendingCrossHosts by remember {
        mutableStateOf<List<PendingCrossHost>>(emptyList())
    }
    // Contador atômico: shouldInterceptRequest roda em thread de fundo e
    // bloquear dezenas de recursos não pode postar pra main a cada um. O
    // total agregado é lido quando o menu abre.
    val blockedCounter = remember { AtomicInteger(0) }
    var addressField by remember {
        mutableStateOf(
            TextFieldValue(formatAddressForDisplay(activeTab.url))
        )
    }
    var isAddressFocused by remember { mutableStateOf(false) }
    var clipboardText by remember { mutableStateOf<String?>(null) }
    var showLinks by remember { mutableStateOf(false) }
    var showVideos by remember { mutableStateOf(false) }
    var showTabs by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    val historyEntries = remember(settings.browserHistory) {
        decodeBrowserHistory(settings.browserHistory)
    }
    val isLoading by remember { derivedStateOf { progressState.intValue in 1..99 } }
    val hasPage = activeTab.hasPage
    val currentUrl = activeTab.url
    val showHome = activeTab.showHome

    // Persiste guias (só escreve se a codificação mudou: URL/título/ativa).
    LaunchedEffect(tabsState) {
        vm.saveBrowserTabs(encodeBrowserTabs(tabsState))
    }

    fun updateTab(tabId: String, transform: (BrowserTabState) -> BrowserTabState) {
        tabsState = updateBrowserTab(tabsState, tabId, transform)
    }

    fun updateActive(transform: (BrowserTabState) -> BrowserTabState) {
        // tabsState é delegate: leitura sempre atual, mesmo de closure
        // criada em composição antiga (activeTab capturado congelaria).
        updateTab(tabsState.activeId, transform)
    }

    fun tabById(tabId: String): BrowserTabState? =
        tabsState.tabs.firstOrNull { it.id == tabId }

    fun isTabAlive(tabId: String): Boolean =
        tabId !in closedTabIds && tabById(tabId) != null

    fun enqueueDownload(download: PendingBrowserDownload) {
        if (!isTabAlive(download.tabId)) return
        if (pendingDownloads.any {
                it.tabId == download.tabId && it.url == download.url
            }
        ) {
            return
        }
        pendingDownloads = pendingDownloads + download
    }

    fun enqueueExternal(uri: Uri, tabId: String) {
        if (!isTabAlive(tabId)) return
        if (pendingExternals.any { it.tabId == tabId && it.uri == uri }) return
        pendingExternals = pendingExternals + PendingExternal(uri, tabId)
    }

    fun enqueueCrossHost(pending: PendingCrossHost) {
        if (!isTabAlive(pending.tabId)) return
        if (pendingCrossHosts.any {
                it.tabId == pending.tabId && it.url == pending.url
            }
        ) {
            return
        }
        pendingCrossHosts = pendingCrossHosts + pending
    }

    /** Fecha pendências da guia (fechamento da dona limpa tudo dela). */
    fun dropPendingsOf(tabId: String) {
        pendingDownloads = pendingDownloads.filterNot { it.tabId == tabId }
        pendingExternals = pendingExternals.filterNot { it.tabId == tabId }
        pendingCrossHosts = pendingCrossHosts.filterNot { it.tabId == tabId }
    }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun countBlocked() {
        blockedCounter.incrementAndGet()
    }

    fun clipboardTextOrNull(): String? = try {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    fun copyToClipboard(text: String) {
        try {
            val cm = context.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("FluxDL", text))
        } catch (_: Exception) {
        }
    }

    fun syncAddressDisplay() {
        if (!isAddressFocused) {
            addressField = TextFieldValue(
                formatAddressForDisplay(tabsState.active.url)
            )
        }
    }

    fun syncAddressFor(tab: BrowserTabState) {
        addressField = TextFieldValue(formatAddressForDisplay(tab.url))
        progressState.intValue = holderFor(tab.id).progress
    }

    /** Recicla depois da recomposição: bitmap em tela nunca é reciclado no ato. */
    fun recycleLater(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) return
        mainHandler.postDelayed({
            try {
                if (!bitmap.isRecycled) bitmap.recycle()
            } catch (_: Exception) {
            }
        }, 600L)
    }

    /**
     * Miniatura real só da guia ATIVA, visível, com página exibida e WebView
     * anexada — capturar inativa/desanexada substituía miniatura boa por
     * imagem vazia. Freio de 1s (onPageFinished + transições chamam muito)
     * e reuso do bitmap quando o tamanho não muda.
     */
    fun captureThumbnail(tabId: String, force: Boolean = false) {
        // Estado vivo: miniatura só da guia ativa com página exibida AGORA,
        // não na composição que criou o callback que chamou.
        if (!liveState.snapshot().isPageVisible(tabId)) return
        val holder = holders[tabId] ?: return
        val webView = holder.webView ?: return
        if (webView.parent == null) return
        if (webView.width <= 0 || webView.height <= 0) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - holder.lastThumbnailAtMs < 1_000L) return
        holder.lastThumbnailAtMs = now
        try {
            val targetW = 270
            val targetH = (270f * webView.height / webView.width).toInt()
                .coerceIn(120, 480)
            val old = thumbnails[tabId]
            val bitmap = if (old != null && !old.isRecycled &&
                old.width == targetW && old.height == targetH
            ) {
                old
            } else {
                Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            }
            val canvas = Canvas(bitmap)
            canvas.scale(targetW.toFloat() / webView.width, targetH.toFloat() / webView.height)
            webView.draw(canvas)
            if (bitmap !== old) {
                thumbnails[tabId] = bitmap
                recycleLater(old)
            }
        } catch (_: Exception) {
        }
    }

    fun pauseTab(tabId: String) {
        try {
            holders[tabId]?.webView?.onPause()
        } catch (_: Exception) {
        }
    }

    /**
     * Retoma só com a página REALMENTE exibida: navegador visível, guia
     * ativa e sem a home interna cobrindo — senão vídeo/áudio volta a tocar
     * escondido atrás da home ou da Home do app.
     */
    fun resumeTab(tabId: String) {
        if (!liveState.snapshot().visible || tabId != tabsState.activeId) return
        val tab = tabById(tabId) ?: return
        if (tab.showHome || !tab.hasPage) return
        holders[tabId]?.lastUsedAtMs = SystemClock.elapsedRealtime()
        try {
            holders[tabId]?.webView?.onResume()
        } catch (_: Exception) {
        }
    }

    fun destroyTabWebView(tabId: String) {
        val holder = holders.remove(tabId) ?: return
        val webView = holder.webView
        holder.webView = null
        // Fecha ANTES de destruir: callback tardio (inclusive thread de
        // fundo do intercept) vê o holder fechado e não busca/escreve nada.
        holder.markClosed()
        if (webView != null) {
            try {
                webView.stopLoading()
                webView.setDownloadListener(null)
                webView.webChromeClient = null
                webView.webViewClient = WebViewClient()
                webView.loadUrl("about:blank")
                webView.clearHistory()
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.removeAllViews()
                webView.destroy()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Descarta a WebView de guia inativa antiga (memória): a guia continua
     * na grade com URL/título/miniatura e recarrega ao ser selecionada.
     */
    fun evictTabWebView(tabId: String) {
        val holder = holders[tabId] ?: return
        val webView = holder.webView ?: return
        holder.webView = null
        // Sem WebView, a URL da página não vale mais como referer/host de
        // decisão e callback tardio não pode ressuscitar a guia evictada:
        // marca fechada (limpa URL+host junto). Ao voltar, a factory
        // reabre o holder, recarrega a URL e onPageStarted repovoa.
        holder.markClosed()
        holder.lastDomScanUrl = ""
        updateTab(tabId) { it.copy(webViewCreated = false, canGoBack = false, canGoForward = false) }
        try {
            webView.stopLoading()
            webView.setDownloadListener(null)
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.removeAllViews()
            webView.destroy()
        } catch (_: Exception) {
        }
    }

    /** No máximo [BROWSER_MAX_LIVE_WEBVIEWS] WebViews vivas; ativa nunca sai. */
    fun enforceLiveWebViewLimit() {
        val live = holders.entries
            .filter { it.value.webView != null && it.key != tabsState.activeId }
            .sortedBy { it.value.lastUsedAtMs }
        var excess = live.size + 1 - BROWSER_MAX_LIVE_WEBVIEWS
        for ((tabId, _) in live) {
            if (excess <= 0) break
            evictTabWebView(tabId)
            excess--
        }
    }

    fun selectTab(tabId: String) {
        if (tabId == tabsState.activeId) {
            showTabs = false
            return
        }
        val target = tabById(tabId) ?: return
        captureThumbnail(tabsState.activeId, force = true)
        pauseTab(tabsState.activeId)
        focusManager.clearFocus()
        keyboardController?.hide()
        tabsState = selectBrowserTab(tabsState, tabId)
        // Guia restaurada/inativa: WebView nasce ao ser exibida com a URL.
        if (!target.showHome && target.hasPage && !target.webViewCreated) {
            updateTab(tabId) { it.copy(webViewCreated = true) }
        }
        syncAddressFor(target)
        holderFor(tabId).lastUsedAtMs = SystemClock.elapsedRealtime()
        resumeTab(tabId)
        enforceLiveWebViewLimit()
        showTabs = false
    }

    fun navigateTo(raw: String, tabId: String = tabsState.activeId) {
        val normalized = normalizeBrowserInput(raw)
        if (normalized == null) {
            toast(invalidAddressMsg)
            return
        }
        val tab = tabById(tabId) ?: return
        if (!isTabAlive(tabId)) return
        focusManager.clearFocus()
        keyboardController?.hide()
        if (tabId == tabsState.activeId) {
            addressField = TextFieldValue(formatAddressForDisplay(normalized))
        }
        val holder = holderFor(tabId)
        holder.lastUsedAtMs = SystemClock.elapsedRealtime()
        when {
            tab.rendererGone -> updateTab(tabId) {
                it.copy(
                    url = normalized, showHome = false, homeReturnsToPage = false,
                    error = null, rendererGone = false, webViewCreated = true,
                    generation = it.generation + 1,
                    lastUserNavAtMs = SystemClock.elapsedRealtime()
                )
            }
            holder.webView != null -> {
                updateTab(tabId) {
                    it.copy(
                        showHome = false, homeReturnsToPage = false, error = null,
                        lastUserNavAtMs = SystemClock.elapsedRealtime()
                    )
                }
                holder.webView?.loadUrl(normalized)
            }
            else -> updateTab(tabId) {
                // Primeira navegação: a factory nasce já com esta URL.
                it.copy(
                    url = normalized, showHome = false, homeReturnsToPage = false,
                    error = null, webViewCreated = true,
                    lastUserNavAtMs = SystemClock.elapsedRealtime()
                )
            }
        }
        // Depois do estado (showHome=false): resumeTab exige página exibida.
        if (tabId == tabsState.activeId) resumeTab(tabId)
    }

    fun newTab(url: String? = null, refuseAtLimit: Boolean = false) {
        val id = "tab-" + System.nanoTime().toString(36)
        val tab = BrowserTabState(
            id = id,
            url = url.orEmpty(),
            showHome = url == null,
            webViewCreated = url != null,
            desktopMode = tabsState.active.desktopMode
        )
        val next = openBrowserTab(tabsState, tab)
        if (next == null) {
            // Popup no limite é recusado com aviso: nunca sequestra a guia
            // que o usuário está lendo.
            toast(tabsLimitMsg)
            if (url != null && !refuseAtLimit) navigateTo(url)
            return
        }
        captureThumbnail(tabsState.activeId, force = true)
        pauseTab(tabsState.activeId)
        focusManager.clearFocus()
        keyboardController?.hide()
        tabsState = next
        syncAddressFor(tab)
        holderFor(tab.id).lastUsedAtMs = SystemClock.elapsedRealtime()
        enforceLiveWebViewLimit()
        showTabs = false
        showMenu = false
    }

    fun deliverFileChooser(uris: Array<Uri>?) {
        val callback = fileChooserHolder.callback
        fileChooserHolder.callback = null
        fileChooserHolder.tabId = null
        try {
            callback?.onReceiveValue(uris)
        } catch (_: Exception) {
        }
    }

    fun closeTab(tabId: String) {
        if (tabById(tabId) == null) return
        val wasActive = tabId == tabsState.activeId
        // Marca morta ANTES de destruir: callback tardio não recria holder,
        // não enfileira pendência e não repovoa sniff/vídeos da guia.
        rememberClosedTabId(closedTabIds, tabId)
        dropPendingsOf(tabId)
        if (fileChooserHolder.tabId == tabId) {
            deliverFileChooser(null)
        }
        destroyTabWebView(tabId)
        sniffedByTab.remove(tabId)
        videosByTab.remove(tabId)
        recycleLater(thumbnails.remove(tabId))
        val fresh = BrowserTabState(
            id = "tab-" + System.nanoTime().toString(36),
            desktopMode = tabsState.active.desktopMode
        )
        tabsState = closeBrowserTab(tabsState, tabId, fresh)
        if (wasActive) {
            val target = tabsState.active
            if (!target.showHome && target.hasPage && !target.webViewCreated) {
                updateTab(target.id) { it.copy(webViewCreated = true) }
            }
            syncAddressFor(target)
            holderFor(target.id).lastUsedAtMs = SystemClock.elapsedRealtime()
            resumeTab(target.id)
        }
        enforceLiveWebViewLimit()
    }

    fun buildHeadersFor(
        url: String,
        referer: String? = tabsState.active.url,
        tabId: String = tabsState.activeId
    ): Map<String, String> {
        val ref = referer?.takeIf { it.isNotBlank() && it != url }
        return buildBrowserHeaders(
            userAgent = holders[tabId]?.webView?.settings?.userAgentString,
            cookie = try {
                CookieManager.getInstance().getCookie(url)
            } catch (_: Exception) {
                null
            },
            referer = ref
        )
    }

    /**
     * Vídeo detectado entra na lista da guia; anúncio/popunder nunca.
     * Chamável de thread de fundo (shouldInterceptRequest): recebe o holder
     * DIRETO da factory e só toca estado atômico/sincronizado aqui; mapa de
     * guias e estado Compose só na main, dentro do post.
     */
    fun offerDetectedVideo(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        video: DetectedVideo
    ) {
        if (!holder.isCurrent(generation)) return
        if (isKnownPopunderUrl(video.url)) return
        if (isAdOrTrackerHost(video.url, AdBlockFilterStore.snapshot())) {
            countBlocked()
            return
        }
        val key = video.url.substringBefore('#')
        val enriching = video.posterUrl != null || video.title.isNotBlank() ||
            video.durationSeconds != null
        if (!holder.videoSeen.add(key) && !enriching) return
        mainHandler.post {
            if (!holder.isCurrent(generation) || !isTabAlive(tabId)) return@post
            val pageUrl = holder.pageUrl
            if (video.pageUrl.isBlank() || video.pageUrl == pageUrl) {
                videosByTab[tabId] = addDetectedVideo(
                    videosByTab[tabId] ?: emptyList(), video
                )
            }
        }
    }

    fun offerMediaCandidate(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        url: String,
        pageUrl: String,
        mimeType: String? = null,
        sizeBytes: Long? = null
    ) {
        val kind = classifyDetectedMedia(url, mimeType) ?: return
        offerDetectedVideo(
            tabId, holder, generation,
            DetectedVideo(
                url = url, pageUrl = pageUrl, kind = kind,
                format = detectedMediaFormat(url, kind), sizeBytes = sizeBytes
            )
        )
    }

    /**
     * Scan do DOM. Normal: uma vez por URL. Forçado (abrir folha/badge de
     * vídeos): reescaneia a mesma página — vídeo que só aparece depois do
     * play é o caso 1DM — com freio de 1,5s contra martelada.
     */
    fun scanDom(
        tabId: String,
        view: WebView?,
        force: Boolean = false,
        knownHolder: WebViewHolder? = null,
        generation: Int? = null
    ) {
        val wv = view ?: return
        if (!isTabAlive(tabId)) return
        val holder = knownHolder ?: holders[tabId] ?: return
        val gen = generation ?: holder.pageSnapshot().generation
        if (!holder.isCurrent(gen)) return
        val pageUrl = holder.pageUrl
        if (pageUrl.isBlank()) return
        val now = SystemClock.elapsedRealtime()
        if (force) {
            if (now - holder.lastDomScanAtMs < 1_500L) return
        } else if (pageUrl == holder.lastDomScanUrl) {
            return
        }
        holder.lastDomScanUrl = pageUrl
        holder.lastDomScanAtMs = now
        try {
            wv.evaluateJavascript(DOM_SNIFF_SCRIPT) { raw ->
                if (holder.isCurrent(gen) && isTabAlive(tabId) &&
                    pageUrl == holder.pageUrl
                ) {
                    val json = raw.orEmpty()
                    val urls = extractDomCandidates(json, pageUrl)
                    if (urls.isNotEmpty()) {
                        sniffedByTab[tabId] = addSniffCandidates(
                            sniffedByTab[tabId] ?: emptyList(), urls, pageUrl
                        )
                        holder.sniffSeen.addAll(urls)
                    }
                    val domVideos = extractDomVideos(json, pageUrl)
                        .filterNot { isKnownPopunderUrl(it.url) }
                        .filterNot {
                            isAdOrTrackerHost(it.url, AdBlockFilterStore.snapshot())
                        }
                    if (domVideos.isNotEmpty()) {
                        domVideos.forEach {
                            holder.videoSeen.add(it.url.substringBefore('#'))
                        }
                        videosByTab[tabId] = addDetectedVideos(
                            videosByTab[tabId] ?: emptyList(), domVideos
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    /** Abrir vídeos reescaneia o DOM (detecção tardia pós-play). */
    fun openVideos() {
        showVideos = true
        val activeId = tabsState.activeId
        scanDom(activeId, holders[activeId]?.webView, force = true)
    }

    fun onDownloadRequested(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String? = null,
        contentLength: Long = -1L
    ) {
        if (!holder.isCurrent(generation) || !isTabAlive(tabId)) return
        if (!isHttpUrl(url)) {
            toast(blobUnsupportedMsg)
            return
        }
        // Download de vídeo também aparece na lista de vídeos da página.
        offerMediaCandidate(
            tabId, holder, generation, url, holder.pageUrl, mimeType,
            contentLength.takeIf { it > 0 }
        )
        val dispositionName = fileNameFromContentDisposition(contentDisposition)
        enqueueDownload(PendingBrowserDownload(
            url = url,
            fileName = dispositionName ?: deriveDownloadFileName(url, contentDisposition),
            headers = buildBrowserHeaders(
                userAgent = userAgent ?: holder.webView?.settings?.userAgentString,
                cookie = try {
                    CookieManager.getInstance().getCookie(url)
                } catch (_: Exception) {
                    null
                },
                referer = holder.pageUrl
                    .takeIf { it.isNotBlank() && it != url }
            ),
            fileNameFromDisposition = dispositionName != null,
            tabId = tabId
        ))
    }

    fun downloadCurrentUrl() {
        val url = tabsState.active.url
        when {
            !isHttpUrl(url) -> showLinks = true
            else -> enqueueDownload(
                PendingBrowserDownload(
                    url = url,
                    fileName = deriveDownloadFileName(url, null),
                    headers = buildHeadersFor(url),
                    tabId = tabsState.activeId
                )
            )
        }
    }

    /**
     * Decide uma navegação (frame principal ou iframe) com gesto/redirect do
     * WebResourceRequest. True = tratada/bloqueada aqui. Anúncio e redirect
     * tardio pra outro site nunca sequestram a página sem confirmação; app
     * externo nunca abre sozinho; iframe nunca dispara diálogo.
     */
    fun handleNavigation(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        uri: Uri,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean
    ): Boolean {
        val url = uri.toString()
        if (!holder.isCurrent(generation) || !isTabAlive(tabId)) return true
        val lastNav = tabById(tabId)?.lastUserNavAtMs ?: 0L
        val inUserChain = lastNav > 0L &&
            SystemClock.elapsedRealtime() - lastNav in 0..BROWSER_USER_NAV_CHAIN_MS
        return when (
            decideBrowserNavigation(
                currentPageUrl = holder.pageUrl,
                targetUrl = url,
                isForMainFrame = isForMainFrame,
                hasGesture = hasGesture,
                isRedirect = isRedirect,
                userInitiatedChain = inUserChain,
                snapshot = AdBlockFilterStore.snapshot()
            )
        ) {
            BrowserNavigationDecision.ALLOW -> {
                if (isForMainFrame && (hasGesture || (isRedirect && inUserChain)) &&
                    isHttpUrl(url)
                ) {
                    updateTab(tabId) {
                        it.copy(lastUserNavAtMs = SystemClock.elapsedRealtime())
                    }
                }
                false
            }
            BrowserNavigationDecision.BLOCK -> {
                countBlocked()
                true
            }
            BrowserNavigationDecision.IGNORE -> true
            BrowserNavigationDecision.CONFIRM_EXTERNAL -> {
                enqueueExternal(uri, tabId)
                true
            }
            BrowserNavigationDecision.CONFIRM_CROSS_HOST -> {
                enqueueCrossHost(
                    PendingCrossHost(
                        url = url,
                        host = hostFromUrl(url) ?: url,
                        tabId = tabId
                    )
                )
                true
            }
        }
    }

    /**
     * Popup/janela nova: sem gesto é barrado (nem WebView é criada); mesmo
     * site com gesto abre em guia nova; outro site confirma com o host
     * visível — o toque em "Download" é o gesto que o popunder usa.
     */
    fun handlePopupUrl(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        url: String,
        hasGesture: Boolean
    ) {
        if (!holder.isCurrent(generation) || !isTabAlive(tabId)) return
        val decision = decideBrowserNavigation(
            currentPageUrl = holder.pageUrl,
            targetUrl = url,
            isForMainFrame = true,
            hasGesture = hasGesture,
            isRedirect = false,
            isPopup = true,
            snapshot = AdBlockFilterStore.snapshot()
        )
        // Estado VIVO, não o da composição que criou a WebView: popup de
        // guia de fundo/oculta vira pendência — nunca sequestra a guia que
        // o usuário está lendo nem abre guia escondida atrás da Home.
        val ownerPageVisible = liveState.snapshot().isPageVisible(tabId)
        when (browserPopupDisposition(decision, ownerPageVisible)) {
            BrowserPopupDisposition.OPEN_NEW_TAB ->
                newTab(url, refuseAtLimit = true)
            BrowserPopupDisposition.PEND_CONFIRMATION -> {
                enqueueCrossHost(
                    PendingCrossHost(
                        url = url,
                        host = hostFromUrl(url) ?: url,
                        tabId = tabId,
                        openInNewTab = true,
                        isPopup = true
                    )
                )
            }
            BrowserPopupDisposition.PEND_EXTERNAL -> {
                enqueueExternal(Uri.parse(url), tabId)
            }
            BrowserPopupDisposition.BLOCK -> countBlocked()
        }
    }

    fun applyUserAgent(desktop: Boolean) {
        updateActive { it.copy(desktopMode = desktop) }
        val holder = holders[tabsState.activeId] ?: return
        val webView = holder.webView ?: return
        val ua = if (desktop) holder.desktopUserAgent else holder.mobileUserAgent
        if (ua.isNotBlank()) webView.settings.userAgentString = ua
        if (tabsState.active.hasPage) webView.reload()
    }

    /** Menu: home interna sobre a página da guia (voltar retorna a ela). */
    fun openInternalHome() {
        captureThumbnail(tabsState.activeId, force = true)
        pauseTab(tabsState.activeId)
        focusManager.clearFocus()
        keyboardController?.hide()
        updateActive {
            it.copy(
                showHome = true,
                homeReturnsToPage = it.hasPage && !it.rendererGone,
                // Home aberta pelo usuário: a cadeia de navegação anterior
                // não autoriza a página de fundo a derrubar a home depois.
                lastUserNavAtMs = 0L
            )
        }
    }

    /** Botão Downloads: volta pra Home do app sem perder as guias. */
    fun exitToAppHome() {
        captureThumbnail(tabsState.activeId, force = true)
        pauseTab(tabsState.activeId)
        focusManager.clearFocus()
        keyboardController?.hide()
        showLinks = false
        showVideos = false
        showTabs = false
        showHistory = false
        showMenu = false
        onExitToHome()
    }

    fun handleBack() {
        // Tudo do estado atual: voltar nunca age sobre a guia/visibilidade
        // da composição que registrou o callback.
        val live = liveState.snapshot()
        val active = tabsState.active
        when {
            // Pendência em fila só é "a da frente" com o navegador visível.
            live.visible && pendingCrossHosts.any { it.tabId == active.id } -> {
                pendingCrossHosts = pendingCrossHosts.filterNot {
                    it === pendingCrossHosts.first { p -> p.tabId == active.id }
                }
                countBlocked()
            }
            live.visible && pendingExternals.any { it.tabId == active.id } ->
                pendingExternals = pendingExternals.filterNot {
                    it === pendingExternals.first { p -> p.tabId == active.id }
                }
            showTabs -> showTabs = false
            showVideos -> showVideos = false
            showLinks -> showLinks = false
            showHistory -> showHistory = false
            showMenu -> showMenu = false
            isAddressFocused -> {
                focusManager.clearFocus()
                keyboardController?.hide()
                addressField = TextFieldValue(formatAddressForDisplay(active.url))
            }
            active.rendererGone -> exitToAppHome()
            active.showHome && active.homeReturnsToPage && active.hasPage -> {
                updateActive {
                    it.copy(
                        showHome = false, homeReturnsToPage = false,
                        webViewCreated = true
                    )
                }
                resumeTab(active.id)
            }
            active.showHome -> exitToAppHome()
            active.canGoBack -> holders[active.id]?.webView?.goBack()
            else -> exitToAppHome()
        }
    }

    val fileChooserSingleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        deliverFileChooser(if (uri == null) null else arrayOf(uri))
    }
    val fileChooserMultipleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        deliverFileChooser(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    // Sair pra Home do app mantém esta composição viva (oculta) no FluxApp:
    // guias/WebViews sobrevivem. Dispose aqui é rotação/fim da Activity:
    // destrói todas as WebViews; guias voltam do estado salvo recarregando.
    DisposableEffect(Unit) {
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            deliverFileChooser(null)
            holders.keys.toList().forEach { destroyTabWebView(it) }
        }
    }

    // Oculto atrás da Home do app: pausa a guia ativa e fecha folhas;
    // voltar, retoma. Nada de vídeo/áudio tocando escondido.
    LaunchedEffect(visible) {
        if (visible) {
            resumeTab(tabsState.activeId)
        } else {
            pauseTab(tabsState.activeId)
            // File chooser pendente não sobrevive oculto (callback vazaria
            // pra guia errada); pendências em fila esperam a volta.
            if (fileChooserHolder.callback != null) deliverFileChooser(null)
            showLinks = false
            showVideos = false
            showTabs = false
            showHistory = false
            showMenu = false
        }
    }

    // Guia ativa com página exibida SEMPRE tem WebView nascendo: restauração,
    // volta da home interna e evicção convergem aqui (nunca fundo vazio).
    LaunchedEffect(activeTab.id, activeTab.showHome, activeTab.hasPage,
        activeTab.webViewCreated, activeTab.rendererGone) {
        if (!activeTab.showHome && activeTab.hasPage &&
            !activeTab.webViewCreated && !activeTab.rendererGone
        ) {
            updateActive { it.copy(webViewCreated = true) }
        }
    }

    // Um único voltar, previsível: diálogo -> sheet -> edição -> página ->
    // página inicial interna -> Home do app (guias preservadas).
    BackHandler(enabled = visible) { handleBack() }

    Column(Modifier.fillMaxSize()) {
        if (!showHome) {
            // Barra única em pill: endereço ocupa quase toda a largura.
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .height(56.dp)
            ) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val secure = currentUrl.startsWith("https://", ignoreCase = true)
                    Icon(
                        imageVector = when {
                            secure -> Icons.Filled.Lock
                            hasPage -> Icons.Filled.LockOpen
                            else -> Icons.Filled.Language
                        },
                        contentDescription = stringResource(
                            if (secure) R.string.browser_secure else R.string.browser_not_secure
                        ),
                        tint = if (secure) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(start = 10.dp).size(20.dp)
                    )
                    BasicTextField(
                        value = addressField,
                        onValueChange = { addressField = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go
                        ),
                        keyboardActions = KeyboardActions(
                            onGo = { navigateTo(addressField.text) }
                        ),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth()) {
                                if (addressField.text.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.browser_address_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                inner()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp)
                            .semantics {
                                contentDescription = addressFieldLabel
                            }
                            .onFocusChanged { state ->
                                val gained = state.isFocused && !isAddressFocused
                                isAddressFocused = state.isFocused
                                if (gained) {
                                    // Focar mostra a URL completa, já selecionada.
                                    val full = if (hasPage) currentUrl else addressField.text
                                    addressField = TextFieldValue(
                                        full, TextRange(0, full.length)
                                    )
                                    clipboardText = clipboardTextOrNull()
                                        ?.takeIf { it != full }
                                } else if (!state.isFocused) {
                                    syncAddressDisplay()
                                }
                            }
                    )
                    if (hasPage && !isAddressFocused) {
                        IconButton(
                            onClick = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, currentUrl)
                                    if (activeTab.title.isNotBlank()) {
                                        putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                                    }
                                }
                                try {
                                    context.startActivity(
                                        Intent.createChooser(
                                            share,
                                            activeTab.title.ifBlank { currentUrl }
                                        )
                                    )
                                } catch (_: Exception) {
                                    toast(externalFailedMsg)
                                }
                            }
                        ) {
                            Icon(
                                Icons.Filled.Share,
                                contentDescription = stringResource(
                                    R.string.browser_share_link
                                )
                            )
                        }
                    }
                    when {
                        isAddressFocused && addressField.text.isNotEmpty() -> IconButton(
                            onClick = { addressField = TextFieldValue("") }
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.browser_clear_address)
                            )
                        }
                        isAddressFocused && clipboardText != null -> IconButton(
                            onClick = {
                                val text = clipboardText.orEmpty()
                                addressField = TextFieldValue(
                                    text, TextRange(text.length)
                                )
                            }
                        ) {
                            Icon(
                                Icons.Filled.ContentPaste,
                                contentDescription = stringResource(R.string.browser_paste_address)
                            )
                        }
                        isLoading -> IconButton(
                            onClick = { webViewHolder.webView?.stopLoading() }
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.browser_stop)
                            )
                        }
                        hasPage -> IconButton(
                            onClick = {
                                updateActive { it.copy(error = null) }
                                val webView = webViewHolder.webView
                                if (webView != null) {
                                    webView.reload()
                                } else {
                                    // Sem WebView (restaurada/evictada):
                                    // recarregar nasce a página, não é no-op.
                                    navigateTo(currentUrl)
                                }
                            }
                        ) {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.browser_reload)
                            )
                        }
                    }
                }
            }
            // Progresso fino integrado, sem empurrar o conteúdo.
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (isLoading) {
                    LinearProgressIndicator(
                        progress = { progressState.intValue / 100f },
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        val browserBg = MaterialTheme.colorScheme.background
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(browserBg)
        ) {
            if (activeTab.rendererGone) {
                BrowserErrorOverlay(
                    message = rendererGoneMsg,
                    onRetry = {
                        progressState.intValue = 0
                        updateActive {
                            it.copy(
                                rendererGone = false, error = null,
                                canGoBack = false, canGoForward = false,
                                webViewCreated = true,
                                generation = it.generation + 1
                            )
                        }
                    },
                    onDismiss = null
                )
            } else if (activeTab.webViewCreated) {
                val tabId = activeTab.id
                key(tabId, activeTab.generation) {
                    AndroidView(
                        factory = { ctx ->
                            val holder = holderFor(tabId)
                            val existing = holder.webView
                            if (existing != null) {
                                // Guia já viva: reanexa a mesma WebView
                                // (histórico/scroll preservados).
                                (existing.parent as? ViewGroup)?.removeView(existing)
                                existing.setBackgroundColor(browserBg.toArgb())
                                holder.lastUsedAtMs = SystemClock.elapsedRealtime()
                                // Resume só com página exibida (sem home
                                // interna cobrindo e navegador visível).
                                if (liveState.snapshot().isPageVisible(tabId)) {
                                    try { existing.onResume() } catch (_: Exception) { }
                                } else {
                                    try { existing.onPause() } catch (_: Exception) { }
                                }
                                existing
                            } else {
                                // Geração nova ANTES dos callbacks: eles
                                // capturam o token e morrem com esta
                                // WebView, mesmo se o holder reabrir depois.
                                val generation = holder.beginGeneration()
                                createBrowserWebView(
                                    backgroundColor = browserBg.toArgb(),
                                    ctx = ctx,
                                    holder = holder,
                                    generation = generation,
                                    desktopMode = tabById(tabId)?.desktopMode
                                        ?: settings.browserDesktopMode,
                                    startUrl = tabById(tabId)?.url
                                        ?.takeIf { isHttpUrl(it) } ?: "about:blank",
                                    callbacks = BrowserWebViewCallbacks(
                                        onNavigation = { uri, mainFrame, gesture, redirect ->
                                            handleNavigation(
                                                tabId, holder, generation, uri,
                                                mainFrame, gesture, redirect
                                            )
                                        },
                                        onPopupUrl = { url, gesture ->
                                            handlePopupUrl(tabId, holder, generation, url, gesture)
                                        },
                                        onPageStarted = { view, url ->
                                            if (url == "about:blank") {
                                                holder.pageUrl = ""
                                                holder.progress = 100
                                                updateTab(tabId) {
                                                    it.copy(
                                                        showHome = true,
                                                        homeReturnsToPage = false,
                                                        url = ""
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) {
                                                    progressState.intValue = 100
                                                }
                                            } else if (url.isNotBlank()) {
                                                val tabBefore = tabById(tabId)
                                                val changed = url != tabBefore?.url
                                                // Home interna só sai em
                                                // navegação do usuário:
                                                // redirect/JS de fundo
                                                // troca a página atrás
                                                // dela, sem derrubá-la.
                                                val nextShowHome =
                                                    showHomeAfterPageStarted(
                                                        currentShowHome =
                                                            tabBefore?.showHome == true,
                                                        isHttpUrl = isHttpUrl(url),
                                                        lastUserNavAtMs =
                                                            tabBefore?.lastUserNavAtMs ?: 0L,
                                                        nowMs =
                                                            SystemClock.elapsedRealtime()
                                                    )
                                                holder.pageUrl = url
                                                holder.lastDomScanUrl = ""
                                                if (changed) {
                                                    sniffedByTab.remove(tabId)
                                                    videosByTab.remove(tabId)
                                                    holder.sniffSeen.clear()
                                                    holder.videoSeen.clear()
                                                }
                                                updateTab(tabId) {
                                                    it.copy(
                                                        url = url,
                                                        title = if (changed) "" else it.title,
                                                        showHome = nextShowHome,
                                                        homeReturnsToPage =
                                                            if (nextShowHome) {
                                                                it.homeReturnsToPage ||
                                                                    isHttpUrl(url)
                                                            } else {
                                                                false
                                                            },
                                                        error = null,
                                                        canGoBack = view?.canGoBack() == true,
                                                        canGoForward =
                                                            view?.canGoForward() == true
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) syncAddressDisplay()
                                            }
                                        },
                                        onPageFinished = { view, url ->
                                            if (isHttpUrl(url)) {
                                                val title = view?.title?.trim().orEmpty()
                                                    .ifBlank {
                                                        tabById(tabId)?.title.orEmpty()
                                                    }
                                                holder.pageUrl = url
                                                holder.progress = 100
                                                updateTab(tabId) {
                                                    it.copy(
                                                        url = url,
                                                        title = title.ifBlank { url },
                                                        canGoBack = view?.canGoBack() == true,
                                                        canGoForward =
                                                            view?.canGoForward() == true
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) {
                                                    progressState.intValue = 100
                                                    syncAddressDisplay()
                                                }
                                                if (tabById(tabId)?.error == null) {
                                                    vm.recordBrowserHistory(
                                                        url, title.ifBlank { url }
                                                    )
                                                    scanDom(tabId, view, knownHolder = holder, generation = generation)
                                                    captureThumbnail(tabId)
                                                }
                                            }
                                        },
                                        onVisitedHistory = { view, url, isReload ->
                                            if (isHttpUrl(url)) {
                                                holder.pageUrl = url
                                                updateTab(tabId) {
                                                    it.copy(
                                                        url = url,
                                                        canGoBack = view?.canGoBack() == true,
                                                        canGoForward =
                                                            view?.canGoForward() == true
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) syncAddressDisplay()
                                                if (!isReload &&
                                                    holder.progress >= 100
                                                ) {
                                                    scanDom(tabId, view, knownHolder = holder, generation = generation)
                                                }
                                            }
                                        },
                                        onProgress = { progress ->
                                            holder.progress = progress
                                            if (tabId == liveState.snapshot().activeId) {
                                                progressState.intValue = progress
                                            }
                                        },
                                        onTitle = { title ->
                                            if (title.isNotBlank()) {
                                                updateTab(tabId) { it.copy(title = title) }
                                            }
                                        },
                                        onSslError = {
                                            holder.progress = 100
                                            updateTab(tabId) { it.copy(error = sslErrorMsg) }
                                            if (tabId == liveState.snapshot().activeId) {
                                                progressState.intValue = 100
                                            }
                                        },
                                        onMainFrameError = {
                                            holder.progress = 100
                                            updateTab(tabId) { it.copy(error = loadErrorMsg) }
                                            if (tabId == liveState.snapshot().activeId) {
                                                progressState.intValue = 100
                                            }
                                        },
                                        onMainFrameHttpError = {
                                            updateTab(tabId) { it.copy(error = httpErrorMsg) }
                                        },
                                        onSniffCandidate = { url, pageUrl ->
                                            // Fundo: holder direto + set
                                            // sincronizado; mapa só na main.
                                            if (holder.isCurrent(generation) &&
                                                holder.sniffSeen.add(url)
                                            ) {
                                                mainHandler.post {
                                                    if (holder.isCurrent(generation) &&
                                                        isTabAlive(tabId) &&
                                                        pageUrl == holder.pageUrl
                                                    ) {
                                                        sniffedByTab[tabId] =
                                                            addSniffCandidate(
                                                                sniffedByTab[tabId]
                                                                    ?: emptyList(),
                                                                url, pageUrl
                                                            )
                                                    }
                                                }
                                            }
                                        },
                                        onMediaCandidate = { url, pageUrl, mime, size ->
                                            offerMediaCandidate(
                                                tabId, holder, generation,
                                                url, pageUrl, mime, size
                                            )
                                        },
                                        onBlockedRequest = { countBlocked() },
                                        // Holder direto da factory: fundo
                                        // lê snapshot atômico, sem mapa.
                                        pageSnapshotProvider = {
                                            holder.pageSnapshot()
                                        },
                                        onDownload = { url, ua, disposition, mime, length ->
                                            onDownloadRequested(
                                                tabId, holder, generation, url, ua,
                                                disposition, mime, length
                                            )
                                        },
                                        onRendererGone = { dead ->
                                            mainHandler.post {
                                                // Só a WebView dona atual do
                                                // holder pode derrubar a guia:
                                                // post de geração antiga não
                                                // toca a geração nova.
                                                if (holder.webView !== dead ||
                                                    !isTabAlive(tabId)
                                                ) {
                                                    try { dead?.destroy() } catch (_: Exception) { }
                                                    return@post
                                                }
                                                holder.progress = 100
                                                updateTab(tabId) {
                                                    it.copy(
                                                        rendererGone = true, error = null,
                                                        canGoBack = false,
                                                        canGoForward = false
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) {
                                                    progressState.intValue = 100
                                                }
                                                holder.webView = null
                                                // Morta até a factory da nova
                                                // geração reabrir o holder.
                                                holder.markClosed()
                                                try {
                                                    dead?.stopLoading()
                                                    dead?.setDownloadListener(null)
                                                    dead?.webChromeClient = null
                                                    dead?.webViewClient = WebViewClient()
                                                    (dead?.parent as? ViewGroup)
                                                        ?.removeView(dead)
                                                    dead?.removeAllViews()
                                                    dead?.destroy()
                                                } catch (_: Exception) {
                                                }
                                            }
                                        },
                                onFileChooser = { callback, params ->
                                    if (!holder.isCurrent(generation) ||
                                        !liveState.snapshot().isPageVisible(tabId) ||
                                        !isTabAlive(tabId)
                                    ) {
                                        // Guia oculta/inativa/morta não abre
                                        // seletor sobre outra tela.
                                        try {
                                            callback.onReceiveValue(null)
                                        } catch (_: Exception) {
                                        }
                                        true
                                    } else {
                                    try {
                                        fileChooserHolder.callback?.onReceiveValue(null)
                                    } catch (_: Exception) {
                                    }
                                    fileChooserHolder.callback = callback
                                    fileChooserHolder.tabId = tabId
                                    val rawTypes = params?.acceptTypes?.toList()
                                        ?.filter { it.isNotBlank() } ?: emptyList()
                                    val mapped = rawTypes.mapNotNull { type ->
                                        if (type.contains('/')) {
                                            type
                                        } else {
                                            val ext = type.trimStart('.')
                                                .lowercase(Locale.ROOT)
                                            if (ext.isEmpty()) {
                                                null
                                            } else {
                                                MimeTypeMap.getSingleton()
                                                    .getMimeTypeFromExtension(ext) ?: "*/*"
                                            }
                                        }
                                    }.distinct()
                                    val mimeTypes = if (mapped.isEmpty()) {
                                        arrayOf("*/*")
                                    } else {
                                        mapped.toTypedArray()
                                    }
                                    val multiple = params?.mode ==
                                        WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
                                    try {
                                        if (multiple) {
                                            fileChooserMultipleLauncher.launch(mimeTypes)
                                        } else {
                                            fileChooserSingleLauncher.launch(mimeTypes)
                                        }
                                        true
                                    } catch (_: Exception) {
                                        fileChooserHolder.callback = null
                                        fileChooserHolder.tabId = null
                                        try {
                                            callback.onReceiveValue(null)
                                        } catch (_: Exception) {
                                        }
                                        true
                                    }
                                    }
                                }
                                    )
                                )
                            }
                        },
                        update = { view -> view.setBackgroundColor(browserBg.toArgb()) },
                        onRelease = { view ->
                            // Troca de guia/ocultar: desanexa e pausa, sem
                            // destruir (a guia continua viva no holder).
                            (view.parent as? ViewGroup)?.removeView(view)
                            try { view.onPause() } catch (_: Exception) { }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            if (showHome && !activeTab.rendererGone) {
                BrowserHome(
                    history = historyEntries,
                    onNavigate = { navigateTo(it) },
                    onClearHistory = { vm.clearBrowserHistory() }
                )
            }

            // Sugestões (histórico + atalhos) sob a barra, sem empurrar a página.
            if (isAddressFocused && !showHome) {
                val query = if (addressField.text == currentUrl) "" else addressField.text
                val suggestions = browserSuggestions(
                    historyEntries,
                    BROWSER_SHORTCUTS.map { it.label to it.url },
                    query
                )
                if (suggestions.isNotEmpty()) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            suggestions.forEach { suggestion ->
                                SuggestionRow(
                                    title = suggestion.title,
                                    url = suggestion.url,
                                    isShortcut = suggestion.isShortcut
                                ) { navigateTo(suggestion.url) }
                            }
                        }
                    }
                }
            }

            val error = activeTab.error
            if (error != null && !showHome && !activeTab.rendererGone) {
                BrowserErrorOverlay(
                    message = error,
                    onRetry = {
                        updateActive { it.copy(error = null) }
                        val webView = webViewHolder.webView
                        if (webView != null && hasPage) {
                            webView.reload()
                        } else if (hasPage) {
                            navigateTo(currentUrl)
                        }
                    },
                    onDismiss = { updateActive { it.copy(error = null) } }
                )
            }

            // Badge de vídeos estilo 1DM: só aparece quando há vídeo na
            // página; nunca baixa sozinho.
            if (detectedVideos.isNotEmpty() && !showHome) {
                val videosBadgeDescription = stringResource(
                    R.string.browser_videos_badge_description, detectedVideos.size
                )
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 16.dp)
                        // Alvo de toque mínimo de 48dp (acessibilidade).
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.extraLarge)
                        .semantics(mergeDescendants = true) {
                            contentDescription = videosBadgeDescription
                        }
                        .clickable(role = Role.Button) { openVideos() }
                ) {
                    Row(
                        Modifier
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Movie,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                R.string.browser_videos_count, detectedVideos.size
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        // Barra inferior estilo Chrome: Downloads (Home do app, guias
        // preservadas), voltar/avançar da guia, nova guia, guias com
        // contador e menu.
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BottomNavItem(
                    icon = Icons.Filled.Download,
                    label = stringResource(R.string.browser_app_home),
                    enabled = true,
                    selected = false,
                    modifier = Modifier.weight(1f),
                    onClick = { exitToAppHome() }
                )
                BottomNavItem(
                    icon = Icons.Filled.ArrowBack,
                    label = stringResource(R.string.browser_back),
                    enabled = true,
                    selected = false,
                    modifier = Modifier.weight(1f),
                    onClick = { handleBack() }
                )
                BottomNavItem(
                    icon = Icons.Filled.ArrowForward,
                    label = stringResource(R.string.browser_forward),
                    enabled = (showHome && activeTab.homeReturnsToPage && hasPage) ||
                        activeTab.canGoForward,
                    selected = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (showHome && activeTab.homeReturnsToPage && hasPage) {
                            updateActive {
                                it.copy(
                                    showHome = false, homeReturnsToPage = false,
                                    webViewCreated = true
                                )
                            }
                            resumeTab(activeTab.id)
                        } else {
                            webViewHolder.webView?.goForward()
                        }
                    }
                )
                BottomNavItem(
                    icon = Icons.Filled.Add,
                    label = stringResource(R.string.browser_new_tab),
                    enabled = true,
                    selected = false,
                    modifier = Modifier.weight(1f),
                    onClick = { newTab() }
                )
                BottomNavItem(
                    icon = Icons.Filled.Tab,
                    label = stringResource(R.string.browser_tabs),
                    enabled = true,
                    selected = false,
                    badgeCount = tabsState.tabs.size,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        captureThumbnail(activeTab.id, force = true)
                        showTabs = true
                    }
                )
                BottomNavItem(
                    icon = Icons.Filled.MoreVert,
                    label = stringResource(R.string.browser_menu_short),
                    accessibilityLabel = stringResource(R.string.browser_menu),
                    enabled = true,
                    selected = false,
                    modifier = Modifier.weight(1f),
                    onClick = { showMenu = true }
                )
            }
        }
    }

    // Troca de site sem clique claro (redirect tardio/popunder): confirma
    // com o host visível antes de sair da página atual. Fila por guia e só
    // com o navegador visível: oculto, espera — nunca sobre a Home do app.
    if (visible) pendingCrossHosts.firstOrNull { it.tabId == activeTab.id }?.let { pendingHost ->
        AlertDialog(
            onDismissRequest = {
                pendingCrossHosts = pendingCrossHosts - pendingHost
                countBlocked()
            },
            title = {
                Text(
                    stringResource(
                        if (pendingHost.isPopup) {
                            R.string.browser_popup_title
                        } else {
                            R.string.browser_cross_host_title
                        }
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        if (pendingHost.isPopup) {
                            R.string.browser_popup_message
                        } else {
                            R.string.browser_cross_host_message
                        },
                        pendingHost.host
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCrossHosts = pendingCrossHosts - pendingHost
                        if (!isTabAlive(pendingHost.tabId)) {
                            countBlocked()
                        } else if (pendingHost.openInNewTab) {
                            newTab(pendingHost.url, refuseAtLimit = true)
                        } else {
                            navigateTo(pendingHost.url, pendingHost.tabId)
                        }
                    }
                ) {
                    Text(stringResource(R.string.browser_external_open))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingCrossHosts = pendingCrossHosts - pendingHost
                        countBlocked()
                    }
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // App externo nunca abre sozinho: confirmação explícita do usuário,
    // na fila da guia dona e só com o navegador visível.
    if (visible) pendingExternals.firstOrNull { it.tabId == activeTab.id }?.let { pendingExt ->
        val uri = pendingExt.uri
        val scheme = rawSchemeFromUrl(uri.toString()).orEmpty()
        AlertDialog(
            onDismissRequest = { pendingExternals = pendingExternals - pendingExt },
            title = { Text(stringResource(R.string.browser_external_title)) },
            text = {
                Text(stringResource(R.string.browser_external_message, scheme))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingExternals = pendingExternals - pendingExt
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        } catch (_: Exception) {
                            toast(externalFailedMsg)
                        }
                    }
                ) {
                    Text(stringResource(R.string.browser_external_open))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingExternals = pendingExternals - pendingExt }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (visible && showLinks) {
        LinksSheet(
            links = sniffed,
            onDismiss = { showLinks = false },
            onClear = {
                sniffedByTab.remove(activeTab.id)
                webViewHolder.sniffSeen.clear()
            },
            onDownload = { link ->
                showLinks = false
                enqueueDownload(
                    PendingBrowserDownload(
                        url = link.url,
                        fileName = link.fileName,
                        headers = buildHeadersFor(
                            link.url,
                            referer = link.pageUrl.ifBlank { currentUrl }
                        ),
                        tabId = activeTab.id
                    )
                )
            }
        )
    }

    if (visible && showVideos) {
        VideosSheet(
            videos = detectedVideos,
            headersFor = { video ->
                buildHeadersFor(
                    video.url,
                    referer = video.pageUrl.ifBlank { currentUrl }
                )
            },
            onDismiss = { showVideos = false },
            onClear = {
                videosByTab.remove(activeTab.id)
                webViewHolder.videoSeen.clear()
            },
            onDownload = { video ->
                showVideos = false
                enqueueDownload(
                    PendingBrowserDownload(
                        url = video.url,
                        fileName = deriveDownloadFileName(video.url, null),
                        headers = buildHeadersFor(
                            video.url,
                            referer = video.pageUrl.ifBlank { currentUrl }
                        ),
                        tabId = activeTab.id
                    )
                )
            }
        )
    }

    if (visible && showTabs) {
        TabsGridSheet(
            tabs = tabsState.tabs,
            activeId = activeTab.id,
            thumbnails = thumbnails,
            onDismiss = { showTabs = false },
            onSelect = { selectTab(it) },
            onClose = { closeTab(it) },
            onNewTab = { newTab() }
        )
    }

    if (visible && showHistory) {
        HistorySheet(
            entries = historyEntries,
            onDismiss = { showHistory = false },
            onClear = {
                vm.clearBrowserHistory()
                showHistory = false
            },
            onOpen = { entry ->
                showHistory = false
                navigateTo(entry.url)
            }
        )
    }

    if (visible && showMenu) {
        MenuSheet(
            blockedCount = blockedCounter.get(),
            pageTitle = activeTab.title,
            pageHost = if (hasPage) formatAddressForDisplay(currentUrl) else "",
            canUsePage = hasPage && !showHome,
            desktopMode = activeTab.desktopMode,
            onDismiss = { showMenu = false },
            onDownloadCurrent = {
                showMenu = false
                downloadCurrentUrl()
            },
            onCopyLink = {
                showMenu = false
                copyToClipboard(currentUrl)
                toast(linkCopiedMsg)
            },
            onShareLink = {
                showMenu = false
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, currentUrl)
                    if (activeTab.title.isNotBlank()) {
                        putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                    }
                }
                try {
                    context.startActivity(
                        Intent.createChooser(share, activeTab.title.ifBlank { currentUrl })
                    )
                } catch (_: Exception) {
                    toast(externalFailedMsg)
                }
            },
            onOpenExternal = {
                showMenu = false
                try {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl))
                    )
                } catch (_: Exception) {
                    toast(externalFailedMsg)
                }
            },
            onVideos = {
                showMenu = false
                openVideos()
            },
            videoCount = detectedVideos.size,
            onLinks = {
                showMenu = false
                showLinks = true
            },
            linkCount = sniffed.size,
            onTabs = {
                showMenu = false
                captureThumbnail(activeTab.id, force = true)
                showTabs = true
            },
            onNewTab = {
                showMenu = false
                newTab()
            },
            onHistory = {
                showMenu = false
                showHistory = true
            },
            onHome = {
                showMenu = false
                openInternalHome()
            },
            onDesktopMode = { enabled ->
                vm.setBrowserDesktopMode(enabled)
                applyUserAgent(enabled)
            },
            onClearHistory = {
                showMenu = false
                vm.clearBrowserHistory()
            }
        )
    }

    if (visible) pendingDownloads.firstOrNull { it.tabId == activeTab.id }?.let { download ->
        key(download.tabId, download.url) {
        NewDownloadSheet(
            vm = vm,
            settings = settings,
            initialUrl = download.url,
            onDismiss = { pendingDownloads = pendingDownloads - download },
            initialFileName = download.fileName,
            initialHeaders = download.headers,
            initialNameFromDisposition = download.fileNameFromDisposition,
            cookieProvider = { url ->
                try {
                    CookieManager.getInstance().getCookie(url)
                } catch (_: Exception) {
                    null
                }
            }
        )
        }
    }
}
