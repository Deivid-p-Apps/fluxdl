package com.deividpapps.fluxdl.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.BrowserHistoryEntry
import com.deividpapps.fluxdl.data.BrowserNavigationDecision
import com.deividpapps.fluxdl.data.DOM_SNIFF_SCRIPT
import com.deividpapps.fluxdl.data.SniffedLink
import com.deividpapps.fluxdl.data.addSniffCandidate
import com.deividpapps.fluxdl.data.addSniffCandidates
import com.deividpapps.fluxdl.data.buildBrowserHeaders
import com.deividpapps.fluxdl.data.decideBrowserNavigation
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.deriveDownloadFileName
import com.deividpapps.fluxdl.data.desktopUserAgentFrom
import com.deividpapps.fluxdl.data.extractDomCandidates
import com.deividpapps.fluxdl.data.fileNameFromContentDisposition
import com.deividpapps.fluxdl.data.formatAddressForDisplay
import com.deividpapps.fluxdl.data.historySuggestions
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.isAdOrTrackerHost
import com.deividpapps.fluxdl.data.isDownloadableUrl
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.isKnownPopunderUrl
import com.deividpapps.fluxdl.data.isLikelyDownload
import com.deividpapps.fluxdl.data.mobileUserAgentFrom
import com.deividpapps.fluxdl.data.normalizeBrowserInput
import com.deividpapps.fluxdl.data.rawSchemeFromUrl
import com.deividpapps.fluxdl.data.shouldBlockBrowserSubRequest
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.Locale

private data class PendingBrowserDownload(
    val url: String,
    val fileName: String,
    val headers: Map<String, String>,
    val fileNameFromDisposition: Boolean = false
)

/** Troca de site aguardando confirmação (redirect/popup sem clique claro). */
private data class PendingCrossHost(val url: String, val host: String)

private class FileChooserHolder {
    var callback: ValueCallback<Array<Uri>>? = null
}

private class WebViewHolder {
    var webView: WebView? = null
    var mobileUserAgent: String = ""
    var desktopUserAgent: String = ""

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
    onExitToHome: () -> Unit = {}
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val webViewHolder = remember { WebViewHolder() }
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

    val startUrl = remember(initialUrl) { normalizeBrowserInput(initialUrl.orEmpty()) }
    var showHome by rememberSaveable { mutableStateOf(startUrl == null) }
    // Como a home interna foi alcançada: pelo botão Início a partir de uma
    // página (voltar retorna à página) ou como raiz (voltar sai do
    // navegador). Sem isso, raiz -> home -> página entrava em loop.
    var homeReturnsToPage by rememberSaveable { mutableStateOf(false) }
    // URL atual sobrevive à rotação: a WebView recriada recarrega esta URL
    // (startUrl do AndroidView já prefere currentUrl).
    var currentUrl by rememberSaveable { mutableStateOf("") }
    // WebView só nasce na primeira navegação: abrir o navegador mostra a
    // home interna no primeiro frame, sem custo de criação da WebView
    // (nem o flash branco dela) no clique.
    var webViewCreated by rememberSaveable {
        mutableStateOf(startUrl != null || isHttpUrl(currentUrl))
    }
    var pageTitle by remember { mutableStateOf("") }
    // Estado sem delegação: onProgressChanged dispara por ponto percentual
    // e ler isso na composição recompunha a tela inteira do navegador.
    val progressState = remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var sniffed by remember { mutableStateOf<List<SniffedLink>>(emptyList()) }
    // URLs de sniff já vistas nesta página: dedupe ANTES de postar pra main
    // (segmentos HLS disparam shouldIntercept/onLoadResource em rajada).
    val sniffSeen = remember { Collections.synchronizedSet(HashSet<String>()) }
    var pending by remember { mutableStateOf<PendingBrowserDownload?>(null) }
    var pendingExternal by remember { mutableStateOf<Uri?>(null) }
    var pendingCrossHost by remember { mutableStateOf<PendingCrossHost?>(null) }
    // Contador atômico: shouldInterceptRequest roda em thread de fundo e
    // bloquear dezenas de recursos não pode postar pra main a cada um. O
    // total agregado é lido quando o menu abre.
    val blockedCounter = remember { AtomicInteger(0) }
    // Última navegação iniciada pelo usuário (clique/endereço/atalho): a
    // cadeia de redirects logo em seguida (file host -> CDN, SSO) é legítima.
    var lastUserNavAtMs by remember { mutableStateOf(0L) }
    var addressField by remember {
        // Após rotação, currentUrl restaurado manda no texto inicial.
        mutableStateOf(
            TextFieldValue(formatAddressForDisplay(currentUrl.ifBlank { startUrl.orEmpty() }))
        )
    }
    var isAddressFocused by remember { mutableStateOf(false) }
    var clipboardText by remember { mutableStateOf<String?>(null) }
    var showLinks by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var rendererGone by remember { mutableStateOf(false) }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var lastDomScanUrl by remember { mutableStateOf("") }

    val historyEntries = remember(settings.browserHistory) {
        decodeBrowserHistory(settings.browserHistory)
    }
    val isLoading by remember { derivedStateOf { progressState.intValue in 1..99 } }
    val hasPage = isHttpUrl(currentUrl)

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
            addressField = TextFieldValue(formatAddressForDisplay(currentUrl))
        }
    }

    fun navigateTo(raw: String) {
        val normalized = normalizeBrowserInput(raw)
        if (normalized == null) {
            toast(invalidAddressMsg)
            return
        }
        pageError = null
        showHome = false
        homeReturnsToPage = false
        lastUserNavAtMs = SystemClock.elapsedRealtime()
        focusManager.clearFocus()
        keyboardController?.hide()
        addressField = TextFieldValue(formatAddressForDisplay(normalized))
        if (rendererGone) {
            currentUrl = normalized
            rendererGone = false
            webViewCreated = true
            webViewGeneration++
        } else if (webViewHolder.webView != null) {
            webViewHolder.webView?.loadUrl(normalized)
        } else {
            // Primeira navegação: a factory nasce já com esta URL.
            currentUrl = normalized
            webViewCreated = true
        }
    }

    fun buildHeadersFor(url: String, referer: String? = currentUrl): Map<String, String> {
        val ref = referer?.takeIf { it.isNotBlank() && it != url }
        return buildBrowserHeaders(
            userAgent = webViewHolder.webView?.settings?.userAgentString,
            cookie = try {
                CookieManager.getInstance().getCookie(url)
            } catch (_: Exception) {
                null
            },
            referer = ref
        )
    }

    fun scanDom(view: WebView?) {
        val wv = view ?: return
        val pageUrl = webViewHolder.pageUrl
        if (pageUrl.isBlank() || pageUrl == lastDomScanUrl) return
        lastDomScanUrl = pageUrl
        try {
            wv.evaluateJavascript(DOM_SNIFF_SCRIPT) { raw ->
                if (pageUrl == webViewHolder.pageUrl) {
                    val urls = extractDomCandidates(raw.orEmpty(), pageUrl)
                    if (urls.isNotEmpty()) {
                        sniffed = addSniffCandidates(sniffed, urls, pageUrl)
                        sniffSeen.addAll(urls)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun onDownloadRequested(url: String, userAgent: String?, contentDisposition: String?) {
        if (!isHttpUrl(url)) {
            toast(blobUnsupportedMsg)
            return
        }
        val dispositionName = fileNameFromContentDisposition(contentDisposition)
        pending = PendingBrowserDownload(
            url = url,
            fileName = dispositionName ?: deriveDownloadFileName(url, contentDisposition),
            headers = buildBrowserHeaders(
                userAgent = userAgent ?: webViewHolder.webView?.settings?.userAgentString,
                cookie = try {
                    CookieManager.getInstance().getCookie(url)
                } catch (_: Exception) {
                    null
                },
                referer = currentUrl.takeIf { it.isNotBlank() && it != url }
            ),
            fileNameFromDisposition = dispositionName != null
        )
    }

    fun downloadCurrentUrl() {
        val url = currentUrl
        when {
            !isHttpUrl(url) -> showLinks = true
            else -> pending = PendingBrowserDownload(
                url = url,
                fileName = deriveDownloadFileName(url, null),
                headers = buildHeadersFor(url)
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
        uri: Uri,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean
    ): Boolean {
        val url = uri.toString()
        val inUserChain = lastUserNavAtMs > 0L &&
            SystemClock.elapsedRealtime() - lastUserNavAtMs in 0..8_000L
        return when (
            decideBrowserNavigation(
                currentPageUrl = webViewHolder.pageUrl,
                targetUrl = url,
                isForMainFrame = isForMainFrame,
                hasGesture = hasGesture,
                isRedirect = isRedirect,
                userInitiatedChain = inUserChain,
                snapshot = AdBlockFilterStore.snapshot()
            )
        ) {
            BrowserNavigationDecision.ALLOW -> {
                if (isForMainFrame && hasGesture && isHttpUrl(url)) {
                    lastUserNavAtMs = SystemClock.elapsedRealtime()
                } else if (isForMainFrame && isRedirect && inUserChain) {
                    // Cadeia legítima continua viva a cada salto.
                    lastUserNavAtMs = SystemClock.elapsedRealtime()
                }
                false
            }
            BrowserNavigationDecision.BLOCK -> {
                countBlocked()
                true
            }
            BrowserNavigationDecision.IGNORE -> true
            BrowserNavigationDecision.CONFIRM_EXTERNAL -> {
                pendingExternal = uri
                true
            }
            BrowserNavigationDecision.CONFIRM_CROSS_HOST -> {
                pendingCrossHost = PendingCrossHost(
                    url = url,
                    host = hostFromUrl(url) ?: url
                )
                true
            }
        }
    }

    /**
     * Popup/janela nova: sem gesto é barrado (nem WebView é criada); mesmo
     * site com gesto carrega aqui; outro site confirma com o host visível —
     * o toque em "Download" é o gesto que o popunder usa pra sequestrar.
     */
    fun handlePopupUrl(url: String, hasGesture: Boolean) {
        when (
            decideBrowserNavigation(
                currentPageUrl = webViewHolder.pageUrl,
                targetUrl = url,
                isForMainFrame = true,
                hasGesture = hasGesture,
                isRedirect = false,
                isPopup = true,
                snapshot = AdBlockFilterStore.snapshot()
            )
        ) {
            BrowserNavigationDecision.ALLOW -> navigateTo(url)
            BrowserNavigationDecision.CONFIRM_CROSS_HOST -> {
                pendingCrossHost = PendingCrossHost(
                    url = url,
                    host = hostFromUrl(url) ?: url
                )
            }
            BrowserNavigationDecision.CONFIRM_EXTERNAL -> {
                pendingExternal = Uri.parse(url)
            }
            BrowserNavigationDecision.BLOCK,
            BrowserNavigationDecision.IGNORE -> countBlocked()
        }
    }

    fun applyUserAgent(desktop: Boolean) {
        val webView = webViewHolder.webView ?: return
        val ua = if (desktop) webViewHolder.desktopUserAgent else webViewHolder.mobileUserAgent
        if (ua.isNotBlank()) webView.settings.userAgentString = ua
        if (hasPage) webView.reload()
    }

    /** Botão Início/menu: home sobre a página atual (voltar retorna a ela). */
    fun openInternalHome() {
        focusManager.clearFocus()
        keyboardController?.hide()
        homeReturnsToPage = hasPage && !rendererGone
        showHome = true
    }

    fun handleBack() {
        when {
            pendingCrossHost != null -> {
                // Voltar no diálogo = cancelar: conta como bloqueado.
                pendingCrossHost = null
                countBlocked()
            }
            pendingExternal != null -> pendingExternal = null
            showLinks -> showLinks = false
            showHistory -> showHistory = false
            showMenu -> showMenu = false
            isAddressFocused -> {
                focusManager.clearFocus()
                keyboardController?.hide()
                addressField = TextFieldValue(formatAddressForDisplay(currentUrl))
            }
            // Processo morto: voltar sai do navegador (recarregar é o botão
            // do overlay). Nunca alterna a home atrás do overlay.
            rendererGone -> onExitToHome()
            // Home aberta pelo botão Início: voltar retorna à página.
            showHome && homeReturnsToPage && hasPage -> {
                showHome = false
                homeReturnsToPage = false
            }
            // Home como raiz: voltar sai pra Home do app (sem loop).
            showHome -> onExitToHome()
            canGoBack -> webViewHolder.webView?.goBack()
            // Página raiz sem histórico: voltar sai, não mostra a home.
            else -> onExitToHome()
        }
    }

    fun deliverFileChooser(uris: Array<Uri>?) {
        val callback = fileChooserHolder.callback
        fileChooserHolder.callback = null
        try {
            callback?.onReceiveValue(uris)
        } catch (_: Exception) {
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

    DisposableEffect(Unit) {
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            deliverFileChooser(null)
            val webView = webViewHolder.webView
            webViewHolder.webView = null
            webViewHolder.pageUrl = ""
            if (webView != null) {
                try {
                    webView.stopLoading()
                    webView.setDownloadListener(null)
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
    }

    // Um único voltar, previsível: diálogo -> sheet -> edição -> página ->
    // página inicial interna -> Home do app.
    BackHandler { handleBack() }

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
                                pageError = null
                                webViewHolder.webView?.reload()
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
            if (rendererGone) {
                BrowserErrorOverlay(
                    message = rendererGoneMsg,
                    onRetry = {
                        rendererGone = false
                        pageError = null
                        progressState.intValue = 0
                        canGoBack = false
                        canGoForward = false
                        webViewGeneration++
                    },
                    onDismiss = null
                )
            } else if (webViewCreated) {
                key(webViewGeneration) {
                    AndroidView(
                        factory = { ctx -> createBrowserWebView(
                            backgroundColor = browserBg.toArgb(),
                            ctx = ctx,
                            holder = webViewHolder,
                            desktopMode = settings.browserDesktopMode,
                            startUrl = when {
                                isHttpUrl(currentUrl) -> currentUrl
                                startUrl != null -> startUrl
                                else -> "about:blank"
                            },
                            callbacks = BrowserWebViewCallbacks(
                                onNavigation = { uri, mainFrame, gesture, redirect ->
                                    handleNavigation(uri, mainFrame, gesture, redirect)
                                },
                                onPopupUrl = { url, gesture ->
                                    handlePopupUrl(url, gesture)
                                },
                                onPageStarted = { view, url ->
                                    if (url == "about:blank") {
                                        showHome = true
                                        homeReturnsToPage = false
                                        currentUrl = ""
                                        webViewHolder.pageUrl = ""
                                        progressState.intValue = 100
                                    } else if (url.isNotBlank()) {
                                        val changed = url != currentUrl
                                        currentUrl = url
                                        webViewHolder.pageUrl = url
                                        lastDomScanUrl = ""
                                        sniffed = emptyList()
                                        sniffSeen.clear()
                                        if (changed) pageTitle = ""
                                        if (isHttpUrl(url)) {
                                            showHome = false
                                            homeReturnsToPage = false
                                        }
                                        pageError = null
                                        syncAddressDisplay()
                                    }
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                },
                                onPageFinished = { view, url ->
                                    if (isHttpUrl(url)) {
                                        val title = view?.title?.trim().orEmpty()
                                            .ifBlank { pageTitle }
                                        currentUrl = url
                                        webViewHolder.pageUrl = url
                                        pageTitle = title.ifBlank { url }
                                        syncAddressDisplay()
                                        canGoBack = view?.canGoBack() == true
                                        canGoForward = view?.canGoForward() == true
                                        progressState.intValue = 100
                                        if (pageError == null) {
                                            vm.recordBrowserHistory(url, pageTitle)
                                            scanDom(view)
                                        }
                                    }
                                },
                                onVisitedHistory = { view, url, isReload ->
                                    if (isHttpUrl(url)) {
                                        currentUrl = url
                                        webViewHolder.pageUrl = url
                                        syncAddressDisplay()
                                        canGoBack = view?.canGoBack() == true
                                        canGoForward = view?.canGoForward() == true
                                        if (!isReload && progressState.intValue >= 100) scanDom(view)
                                    }
                                },
                                onProgress = { progressState.intValue = it },
                                onTitle = { title ->
                                    if (title.isNotBlank()) pageTitle = title
                                },
                                onSslError = {
                                    pageError = sslErrorMsg
                                    progressState.intValue = 100
                                },
                                onMainFrameError = {
                                    pageError = loadErrorMsg
                                    progressState.intValue = 100
                                },
                                onMainFrameHttpError = { pageError = httpErrorMsg },
                                onSniffCandidate = { url, pageUrl ->
                                    // Dedupe na thread de origem: candidato
                                    // repetido nem posta pra main.
                                    if (sniffSeen.add(url)) {
                                        mainHandler.post {
                                            if (pageUrl == webViewHolder.pageUrl) {
                                                sniffed = addSniffCandidate(
                                                    sniffed, url, pageUrl
                                                )
                                            }
                                        }
                                    }
                                },
                                onBlockedRequest = { countBlocked() },
                                pageUrlProvider = { webViewHolder.pageUrl },
                                pageHostProvider = { webViewHolder.pageHost },
                                onDownload = { url, ua, disposition ->
                                    onDownloadRequested(url, ua, disposition)
                                },
                                onRendererGone = { dead ->
                                    mainHandler.post {
                                        rendererGone = true
                                        pageError = null
                                        progressState.intValue = 100
                                        canGoBack = false
                                        canGoForward = false
                                        webViewHolder.webView = null
                                        try {
                                            dead?.stopLoading()
                                            dead?.setDownloadListener(null)
                                            dead?.webViewClient = WebViewClient()
                                            (dead?.parent as? ViewGroup)?.removeView(dead)
                                            dead?.removeAllViews()
                                            dead?.destroy()
                                        } catch (_: Exception) {
                                        }
                                    }
                                },
                                onFileChooser = { callback, params ->
                                    try {
                                        fileChooserHolder.callback?.onReceiveValue(null)
                                    } catch (_: Exception) {
                                    }
                                    fileChooserHolder.callback = callback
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
                                        try {
                                            callback.onReceiveValue(null)
                                        } catch (_: Exception) {
                                        }
                                        true
                                    }
                                }
                            )
                        ) },
                        update = { view -> view.setBackgroundColor(browserBg.toArgb()) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            if (showHome && !rendererGone) {
                BrowserHome(
                    history = historyEntries,
                    onNavigate = { navigateTo(it) },
                    onClearHistory = { vm.clearBrowserHistory() }
                )
            }

            // Sugestões do histórico sob a barra, sem empurrar a página.
            if (isAddressFocused && !showHome) {
                val query = if (addressField.text == currentUrl) "" else addressField.text
                val suggestions = historySuggestions(historyEntries, query)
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
                            suggestions.forEach { entry ->
                                HistoryRow(entry = entry) { navigateTo(entry.url) }
                            }
                        }
                    }
                }
            }

            val error = pageError
            if (error != null && !showHome && !rendererGone) {
                BrowserErrorOverlay(
                    message = error,
                    onRetry = {
                        pageError = null
                        val webView = webViewHolder.webView
                        if (webView != null && hasPage) {
                            webView.reload()
                        } else if (hasPage) {
                            navigateTo(currentUrl)
                        }
                    },
                    onDismiss = { pageError = null }
                )
            }
        }

        // Barra inferior thumb-friendly: 5 ações com ícone + rótulo, badge
        // discreto nos links (nada de FAB gigante sobre o conteúdo).
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                    enabled = (showHome && homeReturnsToPage && hasPage) || canGoForward,
                    selected = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (showHome && homeReturnsToPage && hasPage) {
                            showHome = false
                            homeReturnsToPage = false
                        } else {
                            webViewHolder.webView?.goForward()
                        }
                    }
                )
                BottomNavItem(
                    icon = Icons.Filled.Home,
                    label = stringResource(R.string.home),
                    enabled = true,
                    selected = showHome,
                    modifier = Modifier.weight(1f),
                    onClick = { openInternalHome() }
                )
                BottomNavItem(
                    icon = Icons.Filled.Link,
                    label = stringResource(R.string.browser_links_short),
                    enabled = true,
                    selected = false,
                    badgeCount = sniffed.size,
                    modifier = Modifier.weight(1f),
                    onClick = { showLinks = true }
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
    // com o host visível antes de sair da página atual.
    pendingCrossHost?.let { pendingHost ->
        AlertDialog(
            onDismissRequest = {
                pendingCrossHost = null
                countBlocked()
            },
            title = { Text(stringResource(R.string.browser_cross_host_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.browser_cross_host_message, pendingHost.host
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCrossHost = null
                        navigateTo(pendingHost.url)
                    }
                ) {
                    Text(stringResource(R.string.browser_external_open))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingCrossHost = null
                        countBlocked()
                    }
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // App externo nunca abre sozinho: confirmação explícita do usuário.
    pendingExternal?.let { uri ->
        val scheme = rawSchemeFromUrl(uri.toString()).orEmpty()
        AlertDialog(
            onDismissRequest = { pendingExternal = null },
            title = { Text(stringResource(R.string.browser_external_title)) },
            text = {
                Text(stringResource(R.string.browser_external_message, scheme))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingExternal = null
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
                TextButton(onClick = { pendingExternal = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showLinks) {
        LinksSheet(
            links = sniffed,
            onDismiss = { showLinks = false },
            onClear = { sniffed = emptyList(); sniffSeen.clear() },
            onDownload = { link ->
                showLinks = false
                pending = PendingBrowserDownload(
                    url = link.url,
                    fileName = link.fileName,
                    headers = buildHeadersFor(
                        link.url,
                        referer = link.pageUrl.ifBlank { currentUrl }
                    )
                )
            }
        )
    }

    if (showHistory) {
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

    if (showMenu) {
        MenuSheet(
            blockedCount = blockedCounter.get(),
            pageTitle = pageTitle,
            pageHost = if (hasPage) formatAddressForDisplay(currentUrl) else "",
            canUsePage = hasPage && !showHome,
            desktopMode = settings.browserDesktopMode,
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
                    if (pageTitle.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, pageTitle)
                }
                try {
                    context.startActivity(
                        Intent.createChooser(share, pageTitle.ifBlank { currentUrl })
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

    pending?.let { download ->
        NewDownloadSheet(
            vm = vm,
            settings = settings,
            initialUrl = download.url,
            onDismiss = { pending = null },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BottomNavItem(
    icon: ImageVector,
    label: String,
    accessibilityLabel: String = label,
    enabled: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    badgeCount: Int = 0,
    onClick: () -> Unit
) {
    val color = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .semantics(mergeDescendants = true) {
                contentDescription =
                    if (badgeCount > 0) "$accessibilityLabel, $badgeCount"
                    else accessibilityLabel
                if (selected) this.selected = true
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Indicador pill do item selecionado, como na NavigationBar do M3.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                // background com shape em vez de clip: o badge do
                // BadgedBox transborda a pill e não pode ser cortado.
                .background(
                    color = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        androidx.compose.ui.graphics.Color.Transparent
                    },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
                )
                .padding(horizontal = 16.dp, vertical = 5.dp)
        ) {
            BadgedBox(
                badge = {
                    if (badgeCount > 0) {
                        Badge {
                            Text(if (badgeCount > 99) "99+" else badgeCount.toString())
                        }
                    }
                }
            ) {
                Icon(
                    icon, contentDescription = null, tint = color,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BrowserErrorOverlay(
    message: String,
    onRetry: () -> Unit,
    onDismiss: (() -> Unit)?
) {
    Surface(
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.96f),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.browser_error_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = onRetry) {
                Text(stringResource(R.string.browser_retry))
            }
            if (onDismiss != null) {
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.browser_see_page))
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(entry: BrowserHistoryEntry, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Filled.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.title.ifBlank { formatAddressForDisplay(entry.url) },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = formatAddressForDisplay(entry.url),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private data class BrowserShortcut(val label: String, val url: String)

private val BROWSER_SHORTCUTS = listOf(
    BrowserShortcut("Google", "https://www.google.com/"),
    BrowserShortcut("YouTube", "https://www.youtube.com/"),
    BrowserShortcut("GitHub", "https://github.com/"),
    BrowserShortcut("Wikipédia", "https://www.wikipedia.org/")
)

/** Página inicial interna limpa: marca, busca grande, atalhos e recentes. */
@Composable
private fun BrowserHome(
    history: List<BrowserHistoryEntry>,
    onNavigate: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                modifier = Modifier.size(72.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "FluxDL",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.browser_home_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(24.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        stringResource(R.string.browser_address_hint),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null
                    )
                },
                singleLine = true,
                shape = MaterialTheme.shapes.extraLarge,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(onGo = { onNavigate(query) }),
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            )
            Spacer(Modifier.height(28.dp))
            Text(
                text = stringResource(R.string.browser_shortcuts),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                BROWSER_SHORTCUTS.forEach { shortcut ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(76.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .semantics(mergeDescendants = true) {
                                contentDescription = shortcut.label
                            }
                            .clickable(role = Role.Button) { onNavigate(shortcut.url) }
                            .padding(vertical = 8.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(56.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = shortcut.label.take(1),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = shortcut.label,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.browser_recent),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (history.isNotEmpty()) {
                    TextButton(onClick = onClearHistory) {
                        Text(stringResource(R.string.browser_clear_history))
                    }
                }
            }
            if (history.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.browser_no_recent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                history.take(8).forEach { entry ->
                    HistoryRow(entry = entry) { onNavigate(entry.url) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetHeader(title: String, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onDismiss) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.close)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinksSheet(
    links: List<SniffedLink>,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onDownload: (SniffedLink) -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            SheetHeader(stringResource(R.string.browser_found_links), onDismiss)
            if (links.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Filled.Link,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.browser_links_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.browser_no_links),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.browser_found_count, links.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onClear) {
                        Text(stringResource(R.string.browser_clear_links))
                    }
                }
                Column(
                    Modifier
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    links.forEach { link ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.size(44.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Filled.Download,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = link.fileName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = hostFromUrl(link.url) ?: link.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(onClick = { onDownload(link) }) {
                                Text(stringResource(R.string.browser_download_action))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(
    entries: List<BrowserHistoryEntry>,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onOpen: (BrowserHistoryEntry) -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            SheetHeader(stringResource(R.string.browser_history), onDismiss)
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.browser_history_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onClear) {
                        Text(stringResource(R.string.browser_clear_history))
                    }
                }
                Column(
                    Modifier
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    entries.forEach { entry ->
                        HistoryRow(entry = entry) { onOpen(entry) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
    )
}

@Composable
private fun MenuRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val color = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge, color = color)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MenuSheet(
    blockedCount: Int,
    pageTitle: String,
    pageHost: String,
    canUsePage: Boolean,
    desktopMode: Boolean,
    onDismiss: () -> Unit,
    onDownloadCurrent: () -> Unit,
    onCopyLink: () -> Unit,
    onShareLink: () -> Unit,
    onOpenExternal: () -> Unit,
    onHistory: () -> Unit,
    onHome: () -> Unit,
    onDesktopMode: (Boolean) -> Unit,
    onClearHistory: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            SheetHeader(stringResource(R.string.browser_menu), onDismiss)

            // Página atual no topo do menu (o título saiu com a barra dupla).
            if (pageHost.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = pageTitle.ifBlank { pageHost },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = pageHost,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            MenuSectionLabel(stringResource(R.string.browser_menu_page))
            MenuRow(
                Icons.Filled.Download,
                stringResource(R.string.browser_download_current),
                enabled = canUsePage,
                onClick = onDownloadCurrent
            )
            MenuRow(
                Icons.Filled.ContentCopy,
                stringResource(R.string.browser_copy_link),
                enabled = canUsePage,
                onClick = onCopyLink
            )
            MenuRow(
                Icons.Filled.Share,
                stringResource(R.string.browser_share_link),
                enabled = canUsePage,
                onClick = onShareLink
            )
            MenuRow(
                Icons.Filled.OpenInBrowser,
                stringResource(R.string.browser_open_external),
                enabled = canUsePage,
                onClick = onOpenExternal
            )

            HorizontalDivider(Modifier.padding(top = 12.dp))
            MenuSectionLabel(stringResource(R.string.browser_menu_navigation))
            MenuRow(
                Icons.Filled.History,
                stringResource(R.string.browser_history),
                onClick = onHistory
            )
            MenuRow(
                Icons.Filled.Home,
                stringResource(R.string.browser_home),
                onClick = onHome
            )

            HorizontalDivider(Modifier.padding(top = 12.dp))
            MenuSectionLabel(stringResource(R.string.browser_menu_options))
            Row(
                Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Language,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(16.dp))
                Text(
                    text = stringResource(R.string.browser_desktop_mode),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = desktopMode, onCheckedChange = onDesktopMode)
            }
            MenuRow(
                Icons.Filled.Close,
                stringResource(R.string.browser_clear_history),
                onClick = onClearHistory
            )

            HorizontalDivider(Modifier.padding(top = 12.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(16.dp))
                Text(
                    text = stringResource(R.string.browser_blocked_count, blockedCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private class BrowserWebViewCallbacks(
    val onNavigation: (Uri, Boolean, Boolean, Boolean) -> Boolean,
    val onPopupUrl: (String, Boolean) -> Unit,
    val onPageStarted: (WebView?, String) -> Unit,
    val onPageFinished: (WebView?, String) -> Unit,
    val onVisitedHistory: (WebView?, String, Boolean) -> Unit,
    val onProgress: (Int) -> Unit,
    val onTitle: (String) -> Unit,
    val onSslError: () -> Unit,
    val onMainFrameError: () -> Unit,
    val onMainFrameHttpError: () -> Unit,
    val onSniffCandidate: (String, String) -> Unit,
    val onBlockedRequest: () -> Unit,
    val pageUrlProvider: () -> String,
    val pageHostProvider: () -> String?,
    val onDownload: (String, String?, String?) -> Unit,
    val onRendererGone: (WebView?) -> Unit,
    val onFileChooser: (
        ValueCallback<Array<Uri>>,
        WebChromeClient.FileChooserParams?
    ) -> Boolean
)

/**
 * Cria a WebView com toda a proteção e interceptação. Separado do layout pra
 * manter o composable legível; comportamento de download/sniff/cookies é o
 * mesmo de antes, só ganhou bloqueio de anúncio/popup e confirmação externa.
 */
@SuppressLint("SetJavaScriptEnabled")
private fun createBrowserWebView(
    backgroundColor: Int,
    ctx: android.content.Context,
    holder: WebViewHolder,
    desktopMode: Boolean,
    startUrl: String,
    callbacks: BrowserWebViewCallbacks
): WebView {
    val webView = WebView(ctx)
    // Fundo do tema ANTES de settings/load: WebView nasce branca e o
    // primeiro frame vazava como flash branco em tema escuro.
    webView.setBackgroundColor(backgroundColor)
    holder.webView = webView

    val defaultUa = webView.settings.userAgentString.orEmpty()
    holder.mobileUserAgent = mobileUserAgentFrom(defaultUa)
    holder.desktopUserAgent = desktopUserAgentFrom(holder.mobileUserAgent)

    val ws = webView.settings
    ws.javaScriptEnabled = true
    ws.domStorageEnabled = true
    ws.setSupportZoom(true)
    ws.builtInZoomControls = true
    ws.displayZoomControls = false
    ws.useWideViewPort = true
    ws.loadWithOverviewMode = true
    ws.allowContentAccess = false
    ws.allowFileAccess = false
    ws.cacheMode = WebSettings.LOAD_DEFAULT
    ws.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    ws.setGeolocationEnabled(false)
    // Janelas novas passam por onCreateWindow (popup tratado, nunca solto).
    ws.setSupportMultipleWindows(true)
    // JS só abre janela em resposta a gesto do usuário; popup sem gesto
    // nem chega a onCreateWindow (e lá também é barrado sem criar WebView).
    ws.javaScriptCanOpenWindowsAutomatically = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        ws.setSafeBrowsingEnabled(true)
    }
    ws.userAgentString = if (desktopMode) {
        holder.desktopUserAgent
    } else {
        holder.mobileUserAgent
    }
    try {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
    } catch (_: Exception) {
    }

    webView.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val uri = request?.url ?: return true
            return callbacks.onNavigation(
                uri,
                request.isForMainFrame,
                request.hasGesture(),
                request.isRedirect
            )
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            callbacks.onPageStarted(view, url.orEmpty())
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            callbacks.onPageFinished(view, url.orEmpty())
        }

        override fun doUpdateVisitedHistory(
            view: WebView?,
            url: String?,
            isReload: Boolean
        ) {
            super.doUpdateVisitedHistory(view, url, isReload)
            callbacks.onVisitedHistory(view, url.orEmpty(), isReload)
        }

        override fun onReceivedSslError(
            view: WebView?,
            handler: SslErrorHandler?,
            error: SslError?
        ) {
            handler?.cancel()
            callbacks.onSslError()
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            super.onReceivedError(view, request, error)
            val url = request?.url?.toString().orEmpty()
            if (request?.isForMainFrame == true && url != "about:blank") {
                callbacks.onMainFrameError()
            }
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?
        ) {
            super.onReceivedHttpError(view, request, errorResponse)
            val reqUrl = request?.url?.toString().orEmpty()
            val pageUrl = callbacks.pageUrlProvider()
            if (reqUrl.isNotBlank() &&
                isLikelyDownload(reqUrl, null, errorResponse?.mimeType)
            ) {
                callbacks.onSniffCandidate(reqUrl, pageUrl)
            }
            if (request?.isForMainFrame == true) {
                callbacks.onMainFrameHttpError()
            }
        }

        override fun onLoadResource(view: WebView?, url: String?) {
            super.onLoadResource(view, url)
            val resUrl = url?.trim().orEmpty()
            // Popunder conhecido fica fora do sniff mesmo com o
            // bloqueador desligado (proteção de navegação).
            if (resUrl.isNotEmpty() && isDownloadableUrl(resUrl) &&
                !isKnownPopunderUrl(resUrl) &&
                !isAdOrTrackerHost(resUrl, AdBlockFilterStore.snapshot())
            ) {
                callbacks.onSniffCandidate(resUrl, callbacks.pageUrlProvider())
            }
        }

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            // Thread de fundo: bloqueia anúncio/tracker com resposta vazia e
            // observa candidatos a download. Frame principal nunca é barrado
            // aqui (redirect de anúncio é tratado na navegação).
            val reqUrl = request?.url?.toString().orEmpty()
            if (reqUrl.isBlank() || request?.isForMainFrame == true) return null
            val pageUrl = callbacks.pageUrlProvider()
            if (shouldBlockBrowserSubRequest(
                    reqUrl, callbacks.pageHostProvider(),
                    AdBlockFilterStore.snapshot()
                )
            ) {
                callbacks.onBlockedRequest()
                return WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    ByteArrayInputStream(ByteArray(0))
                )
            }
            val isGet = request?.method.equals("GET", ignoreCase = true)
            if (isGet && isDownloadableUrl(reqUrl)) {
                callbacks.onSniffCandidate(reqUrl, pageUrl)
            }
            return null
        }

        @RequiresApi(Build.VERSION_CODES.O)
        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?
        ): Boolean {
            callbacks.onRendererGone(view)
            return true
        }
    }

    webView.webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            callbacks.onProgress(newProgress)
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            super.onReceivedTitle(view, title)
            callbacks.onTitle(title?.trim().orEmpty())
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?
        ): Boolean {
            // Popup sem gesto: barra sem nem criar WebView (nada vaza).
            if (!isUserGesture) {
                callbacks.onBlockedRequest()
                return false
            }
            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
            // WebView descartável só pra capturar a URL de destino. Nunca é
            // anexada à tela; um Handler garante a destruição com timeout
            // mesmo se nenhuma navegação acontecer (popup.post numa view
            // desanexada pode nunca executar).
            val popup = WebView(ctx)
            val handler = Handler(Looper.getMainLooper())
            var finished = false
            fun destroyPopup() {
                if (finished) return
                finished = true
                handler.removeCallbacksAndMessages(null)
                try {
                    popup.stopLoading()
                    popup.setDownloadListener(null)
                    popup.webViewClient = WebViewClient()
                    popup.removeAllViews()
                    popup.destroy()
                } catch (_: Exception) {
                }
            }
            fun handleOnce(url: String) {
                if (finished || url.isBlank() || url == "about:blank") return
                callbacks.onPopupUrl(url, isUserGesture)
                destroyPopup()
            }
            // JS ligado só pra capturar o destino final (about:blank ->
            // location), mas nenhuma sub-requisição carrega: o payload do
            // anúncio nunca executa de verdade.
            popup.settings.javaScriptEnabled = true
            popup.settings.domStorageEnabled = false
            popup.settings.allowFileAccess = false
            popup.settings.allowContentAccess = false
            popup.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    popupView: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    if (request?.isForMainFrame == true) {
                        handleOnce(request.url?.toString().orEmpty())
                    }
                    return true
                }

                override fun onPageStarted(
                    popupView: WebView?,
                    url: String?,
                    favicon: Bitmap?
                ) {
                    super.onPageStarted(popupView, url, favicon)
                    handleOnce(url.orEmpty())
                }

                override fun shouldInterceptRequest(
                    popupView: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    if (request?.isForMainFrame == true) return null
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
            }
            popup.setDownloadListener { url, userAgent, contentDisposition, _, _ ->
                if (!finished) {
                    callbacks.onDownload(url, userAgent, contentDisposition)
                    destroyPopup()
                }
            }
            handler.postDelayed({ destroyPopup() }, 3_000L)
            transport.webView = popup
            resultMsg.sendToTarget()
            return true
        }

        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?
        ): Boolean {
            val callback = filePathCallback ?: return false
            return callbacks.onFileChooser(callback, fileChooserParams)
        }
    }

    webView.setDownloadListener { url, userAgent, contentDisposition, _, _ ->
        callbacks.onDownload(url, userAgent, contentDisposition)
    }

    webView.loadUrl(startUrl)
    return webView
}
