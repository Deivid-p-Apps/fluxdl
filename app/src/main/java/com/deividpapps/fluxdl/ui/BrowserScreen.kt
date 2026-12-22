package com.deividpapps.fluxdl.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.BROWSER_HOME_URL
import com.deividpapps.fluxdl.data.SniffedLink
import com.deividpapps.fluxdl.data.addSniffCandidate
import com.deividpapps.fluxdl.data.buildBrowserHeaders
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.deriveDownloadFileName
import com.deividpapps.fluxdl.data.DOM_SNIFF_SCRIPT
import com.deividpapps.fluxdl.data.addSniffCandidates
import com.deividpapps.fluxdl.data.desktopUserAgentFrom
import com.deividpapps.fluxdl.data.extractDomCandidates
import com.deividpapps.fluxdl.data.fileNameFromContentDisposition
import com.deividpapps.fluxdl.data.isDownloadableUrl
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.isLikelyDownload
import com.deividpapps.fluxdl.data.mobileUserAgentFrom
import com.deividpapps.fluxdl.data.normalizeBrowserInput
import java.util.Locale

private data class PendingBrowserDownload(
    val url: String,
    val fileName: String,
    val headers: Map<String, String>,
    val autoProbe: Boolean = true,
    val fileNameFromDisposition: Boolean = false
)

private class FileChooserHolder {
    var callback: ValueCallback<Array<Uri>>? = null
}

private class WebViewHolder {
    var webView: WebView? = null
    var mobileUserAgent: String = ""
    var desktopUserAgent: String = ""

    @Volatile
    var pageUrl: String = ""
}

/**
 * Navegador interno: WebView de plataforma (android.webkit.*), sem AndroidX WebKit —
 * as APIs necessárias (DownloadListener, shouldInterceptRequest, file chooser)
 * já existem na plataforma e assim evitamos risco de versão de dependência nova.
 *
 * Downloads nunca passam pelo WebView: interceptamos o pedido, montamos
 * User-Agent + Cookie + Referer e abrimos a folha de confirmação, que
 * enfileira no motor Rust via [FluxViewModel.addDownload].
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun BrowserScreen(
    vm: FluxViewModel,
    settings: AppSettings,
    initialUrl: String? = null,
    backRequest: Int = 0,
    onCanGoBackChange: (Boolean) -> Unit = {},
    onPageTitleChange: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val sslErrorMsg = stringResource(R.string.browser_ssl_error)
    val loadErrorMsg = stringResource(R.string.browser_load_error)
    val httpErrorMsg = stringResource(R.string.browser_http_error)
    val invalidAddressMsg = stringResource(R.string.browser_invalid_address)
    val blobUnsupportedMsg = stringResource(R.string.browser_blob_unsupported)
    val rendererGoneMsg = stringResource(R.string.browser_renderer_gone)

    val currentOnTitle by rememberUpdatedState(onPageTitleChange)
    val currentOnCanGoBack by rememberUpdatedState(onCanGoBackChange)
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val webViewHolder = remember { WebViewHolder() }
    val fileChooserHolder = remember { FileChooserHolder() }

    val currentUrlState = remember { mutableStateOf("") }
    val pageTitleState = remember { mutableStateOf("") }
    val progressState = remember { mutableIntStateOf(0) }
    val canGoBackState = remember { mutableStateOf(false) }
    val canGoForwardState = remember { mutableStateOf(false) }
    val errorState = remember { mutableStateOf<String?>(null) }
    val sniffedState = remember { mutableStateOf<List<SniffedLink>>(emptyList()) }
    val pendingState = remember { mutableStateOf<PendingBrowserDownload?>(null) }

    var addressField by remember {
        mutableStateOf(
            TextFieldValue(normalizeBrowserInput(initialUrl.orEmpty()) ?: BROWSER_HOME_URL)
        )
    }
    var isAddressFocused by remember { mutableStateOf(false) }
    var showLinks by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var rendererGone by remember { mutableStateOf(false) }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var lastDomScanUrl by remember { mutableStateOf("") }

    val historyEntries = remember(settings.browserHistory) {
        decodeBrowserHistory(settings.browserHistory)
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

    LaunchedEffect(canGoBackState.value) {
        currentOnCanGoBack(canGoBackState.value)
    }

    LaunchedEffect(backRequest) {
        if (backRequest > 0) {
            webViewHolder.webView?.goBack()
        }
    }

    fun navigateTo(raw: String) {
        val normalized = normalizeBrowserInput(raw)
        if (normalized == null) {
            errorState.value = invalidAddressMsg
            return
        }
        errorState.value = null
        addressField = TextFieldValue(normalized)
        focusManager.clearFocus()
        keyboardController?.hide()
        if (rendererGone) {
            currentUrlState.value = normalized
            rendererGone = false
            webViewGeneration++
        } else {
            webViewHolder.webView?.loadUrl(normalized)
        }
    }

    fun applyUserAgent(desktop: Boolean, reload: Boolean) {
        val webView = webViewHolder.webView ?: return
        val ua = if (desktop) webViewHolder.desktopUserAgent else webViewHolder.mobileUserAgent
        if (ua.isNotBlank()) {
            webView.settings.userAgentString = ua
        }
        if (reload) webView.reload()
    }

    fun buildHeadersFor(
        url: String,
        referer: String? = currentUrlState.value
    ): Map<String, String> {
        val webView = webViewHolder.webView
        val ref = referer?.takeIf { it.isNotBlank() && it != url }
        return buildBrowserHeaders(
            userAgent = webView?.settings?.userAgentString,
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
                // Callback na main thread; descarta se a página já mudou.
                if (pageUrl == webViewHolder.pageUrl) {
                    val urls = extractDomCandidates(raw.orEmpty(), pageUrl)
                    if (urls.isNotEmpty()) {
                        sniffedState.value =
                            addSniffCandidates(sniffedState.value, urls, pageUrl)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun onDownloadButton() {
        val url = currentUrlState.value
        when {
            url.isBlank() || url.startsWith("about:") -> showLinks = true
            !isHttpUrl(url) -> errorState.value = blobUnsupportedMsg
            isDownloadableUrl(url) -> pendingState.value = PendingBrowserDownload(
                url = url,
                fileName = deriveDownloadFileName(url, null),
                headers = buildHeadersFor(url)
            )
            else -> showLinks = true
        }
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

    BackHandler(enabled = canGoBackState.value && !rendererGone) {
        webViewHolder.webView?.goBack()
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(
                enabled = canGoBackState.value,
                onClick = { webViewHolder.webView?.goBack() }
            ) {
                Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.browser_back))
            }
            IconButton(
                enabled = canGoForwardState.value,
                onClick = { webViewHolder.webView?.goForward() }
            ) {
                Icon(
                    Icons.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.browser_forward)
                )
            }
            IconButton(onClick = { webViewHolder.webView?.reload() }) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.browser_reload))
            }

            OutlinedTextField(
                value = addressField,
                onValueChange = { addressField = it },
                placeholder = { Text(stringResource(R.string.browser_address_hint)) },
                leadingIcon = {
                    Icon(Icons.Filled.Language, contentDescription = stringResource(R.string.browser))
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { navigateTo(addressField.text) }),
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { state ->
                        val gained = state.isFocused && !isAddressFocused
                        isAddressFocused = state.isFocused
                        if (gained) {
                            val len = addressField.text.length
                            addressField = addressField.copy(selection = TextRange(0, len))
                        }
                    }
            )

            IconButton(onClick = { onDownloadButton() }) {
                Icon(
                    Icons.Filled.Download,
                    contentDescription = stringResource(R.string.browser_download_page)
                )
            }

            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = stringResource(R.string.browser_menu)
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_found_links)) },
                        onClick = {
                            menuOpen = false
                            showLinks = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_download_current)) },
                        onClick = {
                            menuOpen = false
                            val url = currentUrlState.value
                            when {
                                url.isBlank() || url.startsWith("about:") -> showLinks = true
                                !isHttpUrl(url) -> errorState.value = blobUnsupportedMsg
                                else -> pendingState.value = PendingBrowserDownload(
                                    url = url,
                                    fileName = deriveDownloadFileName(url, null),
                                    headers = buildHeadersFor(url)
                                )
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_history)) },
                        onClick = {
                            menuOpen = false
                            showHistory = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_desktop_mode)) },
                        leadingIcon = {
                            if (settings.browserDesktopMode) {
                                Icon(Icons.Filled.Check, contentDescription = null)
                            }
                        },
                        onClick = {
                            menuOpen = false
                            val target = !settings.browserDesktopMode
                            vm.setBrowserDesktopMode(target)
                            applyUserAgent(target, reload = true)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_reload)) },
                        onClick = {
                            menuOpen = false
                            webViewHolder.webView?.reload()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browser_clear_history)) },
                        onClick = {
                            menuOpen = false
                            vm.clearBrowserHistory()
                        }
                    )
                }
            }
        }

        val progress = progressState.value
        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth()
            )
        }

        errorState.value?.let { message ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { errorState.value = null }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.close),
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (rendererGone) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = rendererGoneMsg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            rendererGone = false
                            errorState.value = null
                            progressState.value = 0
                            canGoBackState.value = false
                            canGoForwardState.value = false
                            webViewGeneration++
                        }
                    ) {
                        Text(stringResource(R.string.browser_reload))
                    }
                }
            } else {
                key(webViewGeneration) {
                    AndroidView(
                        factory = { ctx ->
                            val webView = WebView(ctx)
                            webViewHolder.webView = webView

                            val defaultUa = webView.settings.userAgentString.orEmpty()
                            webViewHolder.mobileUserAgent = mobileUserAgentFrom(defaultUa)
                            webViewHolder.desktopUserAgent =
                                desktopUserAgentFrom(webViewHolder.mobileUserAgent)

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
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                ws.setSafeBrowsingEnabled(true)
                            }
                            ws.userAgentString = if (settings.browserDesktopMode) {
                                webViewHolder.desktopUserAgent
                            } else {
                                webViewHolder.mobileUserAgent
                            }
                            // Cookies de terceiros habilitados para compatibilidade de
                            // players/embeds; o download ainda envia apenas o Cookie do
                            // host da URL baixada.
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
                                    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
                                    if (scheme == "http" || scheme == "https" ||
                                        scheme == "about" || scheme == "data" || scheme == "blob"
                                    ) {
                                        return false
                                    }
                                    return try {
                                        view?.context?.startActivity(
                                            Intent(Intent.ACTION_VIEW, uri)
                                        )
                                        true
                                    } catch (_: Exception) {
                                        errorState.value = loadErrorMsg
                                        true
                                    }
                                }

                                override fun onPageStarted(
                                    view: WebView?,
                                    url: String?,
                                    favicon: Bitmap?
                                ) {
                                    super.onPageStarted(view, url, favicon)
                                    val pageUrl = url.orEmpty()
                                    if (pageUrl.isNotBlank()) {
                                        val changed = pageUrl != currentUrlState.value
                                        currentUrlState.value = pageUrl
                                        webViewHolder.pageUrl = pageUrl
                                        lastDomScanUrl = ""
                                        sniffedState.value = emptyList()
                                        if (changed) {
                                            pageTitleState.value = ""
                                            currentOnTitle("")
                                        }
                                        if (!isAddressFocused) {
                                            addressField = TextFieldValue(pageUrl)
                                        }
                                        canGoBackState.value = view?.canGoBack() == true
                                        canGoForwardState.value = view?.canGoForward() == true
                                        errorState.value = null
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    val pageUrl = url.orEmpty()
                                    if (isHttpUrl(pageUrl)) {
                                        val title = view?.title?.trim().orEmpty()
                                            .ifBlank { pageTitleState.value }
                                        val shown = title.ifBlank { pageUrl }
                                        currentUrlState.value = pageUrl
                                        webViewHolder.pageUrl = pageUrl
                                        pageTitleState.value = shown
                                        currentOnTitle(shown)
                                        if (!isAddressFocused) {
                                            addressField = TextFieldValue(pageUrl)
                                        }
                                        canGoBackState.value = view?.canGoBack() == true
                                        canGoForwardState.value = view?.canGoForward() == true
                                        progressState.value = 100
                                        if (errorState.value == null) {
                                            vm.recordBrowserHistory(pageUrl, shown)
                                            scanDom(view)
                                        }
                                    }
                                }

                                override fun doUpdateVisitedHistory(
                                    view: WebView?,
                                    url: String?,
                                    isReload: Boolean
                                ) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    val pageUrl = url.orEmpty()
                                    if (isHttpUrl(pageUrl)) {
                                        currentUrlState.value = pageUrl
                                        webViewHolder.pageUrl = pageUrl
                                        if (!isAddressFocused) {
                                            addressField = TextFieldValue(pageUrl)
                                        }
                                        canGoBackState.value = view?.canGoBack() == true
                                        canGoForwardState.value = view?.canGoForward() == true
                                        if (!isReload && progressState.value >= 100) {
                                            scanDom(view)
                                        }
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?
                                ) {
                                    handler?.cancel()
                                    errorState.value = sslErrorMsg
                                    progressState.value = 100
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    super.onReceivedError(view, request, error)
                                    if (request?.isForMainFrame == true) {
                                        errorState.value = loadErrorMsg
                                        progressState.value = 100
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: WebResourceResponse?
                                ) {
                                    super.onReceivedHttpError(view, request, errorResponse)
                                    val reqUrl = request?.url?.toString().orEmpty()
                                    // WebResourceResponse não expõe cabeçalhos publicamente:
                                    // usamos só o MIME para decidir se o link parece baixável.
                                    val pageUrl = webViewHolder.pageUrl
                                    if (reqUrl.isNotBlank() &&
                                        isLikelyDownload(reqUrl, null, errorResponse?.mimeType)
                                    ) {
                                        mainHandler.post {
                                            if (pageUrl == webViewHolder.pageUrl) {
                                                sniffedState.value = addSniffCandidate(
                                                    sniffedState.value, reqUrl, pageUrl
                                                )
                                            }
                                        }
                                    }
                                    if (request?.isForMainFrame == true) {
                                        errorState.value = httpErrorMsg
                                    }
                                }

                                override fun onLoadResource(view: WebView?, url: String?) {
                                    super.onLoadResource(view, url)
                                    val resUrl = url?.trim().orEmpty()
                                    if (resUrl.isNotEmpty() && isDownloadableUrl(resUrl)) {
                                        val pageUrl = webViewHolder.pageUrl
                                        mainHandler.post {
                                            if (pageUrl == webViewHolder.pageUrl) {
                                                sniffedState.value = addSniffCandidate(
                                                    sniffedState.value, resUrl, pageUrl
                                                )
                                            }
                                        }
                                    }
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    // Thread de fundo: apenas observa, nunca bloqueia.
                                    val reqUrl = request?.url?.toString().orEmpty()
                                    val isGet = request?.method.equals("GET", ignoreCase = true)
                                    if (isGet && reqUrl.isNotBlank() &&
                                        isDownloadableUrl(reqUrl)
                                    ) {
                                        val pageUrl = webViewHolder.pageUrl
                                        mainHandler.post {
                                            if (pageUrl == webViewHolder.pageUrl) {
                                                sniffedState.value = addSniffCandidate(
                                                    sniffedState.value, reqUrl, pageUrl
                                                )
                                            }
                                        }
                                    }
                                    return null
                                }

                                @RequiresApi(Build.VERSION_CODES.O)
                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?
                                ): Boolean {
                                    val dead = view
                                    mainHandler.post {
                                        rendererGone = true
                                        errorState.value = null
                                        progressState.value = 100
                                        canGoBackState.value = false
                                        canGoForwardState.value = false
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
                                    return true
                                }
                            }

                            webView.webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    super.onProgressChanged(view, newProgress)
                                    progressState.value = newProgress
                                }

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    super.onReceivedTitle(view, title)
                                    val newTitle = title?.trim().orEmpty()
                                    if (newTitle.isNotBlank()) {
                                        pageTitleState.value = newTitle
                                        currentOnTitle(newTitle)
                                    }
                                }

                                override fun onShowFileChooser(
                                    webView: WebView?,
                                    filePathCallback: ValueCallback<Array<Uri>>?,
                                    fileChooserParams: FileChooserParams?
                                ): Boolean {
                                    val callback = filePathCallback ?: return false
                                    try {
                                        fileChooserHolder.callback?.onReceiveValue(null)
                                    } catch (_: Exception) {
                                    }
                                    fileChooserHolder.callback = callback
                                    val rawTypes = fileChooserParams?.acceptTypes
                                        ?.toList()
                                        ?.filter { it.isNotBlank() }
                                        ?: emptyList()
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
                                    val multiple =
                                        fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                                    return try {
                                        if (multiple) {
                                            fileChooserMultipleLauncher.launch(mimeTypes)
                                        } else {
                                            // OpenDocument recebe Array<String> (todos os MIMEs aceitos).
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
                            }

                            webView.setDownloadListener { url, userAgent, contentDisposition, _, _ ->
                                if (!isHttpUrl(url)) {
                                    errorState.value = blobUnsupportedMsg
                                } else {
                                    val dispositionName =
                                        fileNameFromContentDisposition(contentDisposition)
                                    val fileName = dispositionName
                                        ?: deriveDownloadFileName(url, contentDisposition)
                                    val referer = currentUrlState.value
                                        .takeIf { it.isNotBlank() && it != url }
                                    val headers = buildBrowserHeaders(
                                        userAgent = userAgent ?: webView.settings.userAgentString,
                                        cookie = try {
                                            CookieManager.getInstance().getCookie(url)
                                        } catch (_: Exception) {
                                            null
                                        },
                                        referer = referer
                                    )
                                    pendingState.value = PendingBrowserDownload(
                                        url = url,
                                        fileName = fileName,
                                        headers = headers,
                                        fileNameFromDisposition = dispositionName != null
                                    )
                                }
                            }

                            val startUrl = currentUrlState.value.takeIf { isHttpUrl(it) }
                                ?: normalizeBrowserInput(initialUrl.orEmpty())
                                ?: BROWSER_HOME_URL
                            webView.loadUrl(startUrl)
                            webView
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                val sniffCount = sniffedState.value.size
                if (sniffCount > 0) {
                    ExtendedFloatingActionButton(
                        onClick = { showLinks = true },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(16.dp),
                        icon = { Icon(Icons.Filled.Download, contentDescription = null) },
                        text = { Text(stringResource(R.string.browser_found_count, sniffCount)) }
                    )
                }
            }
        }
    }

    if (showLinks) {
        val links = sniffedState.value
        AlertDialog(
            onDismissRequest = { showLinks = false },
            title = { Text(stringResource(R.string.browser_found_links)) },
            text = {
                if (links.isEmpty()) {
                    Text(stringResource(R.string.browser_no_links))
                } else {
                    Column(
                        Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        links.forEach { link ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = link.fileName,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = link.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                TextButton(
                                    onClick = {
                                        pendingState.value = PendingBrowserDownload(
                                            url = link.url,
                                            fileName = link.fileName,
                                            headers = buildHeadersFor(
                                                link.url,
                                                referer = link.pageUrl.ifBlank {
                                                    currentUrlState.value
                                                }
                                            ),
                                            autoProbe = true
                                        )
                                        showLinks = false
                                    }
                                ) {
                                    Text(stringResource(R.string.fetch_info))
                                }
                                Button(
                                    onClick = {
                                        sniffedState.value = sniffedState.value
                                            .filterNot { it.url == link.url }
                                        pendingState.value = PendingBrowserDownload(
                                            url = link.url,
                                            fileName = link.fileName,
                                            headers = buildHeadersFor(
                                                link.url,
                                                referer = link.pageUrl.ifBlank {
                                                    currentUrlState.value
                                                }
                                            )
                                        )
                                        showLinks = false
                                    }
                                ) {
                                    Text(stringResource(R.string.browser_download_action))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLinks = false }) {
                    Text(stringResource(R.string.close))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        sniffedState.value = emptyList()
                        showLinks = false
                    }
                ) {
                    Text(stringResource(R.string.browser_clear_links))
                }
            }
        )
    }

    if (showHistory) {
        AlertDialog(
            onDismissRequest = { showHistory = false },
            title = { Text(stringResource(R.string.browser_history)) },
            text = {
                if (historyEntries.isEmpty()) {
                    Text(stringResource(R.string.browser_history_empty))
                } else {
                    Column(
                        Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        historyEntries.forEach { entry ->
                            TextButton(
                                onClick = {
                                    showHistory = false
                                    navigateTo(entry.url)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(
                                        text = entry.title.ifBlank { entry.url },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Text(
                                        text = entry.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.clearBrowserHistory()
                        showHistory = false
                    }
                ) {
                    Text(stringResource(R.string.browser_clear_history))
                }
            },
            dismissButton = {
                TextButton(onClick = { showHistory = false }) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }

    pendingState.value?.let { pending ->
        NewDownloadSheet(
            vm = vm,
            settings = settings,
            initialUrl = pending.url,
            onDismiss = { pendingState.value = null },
            initialFileName = pending.fileName,
            initialHeaders = pending.headers,
            initialNameFromDisposition = pending.fileNameFromDisposition,
            cookieProvider = { url ->
                try {
                    CookieManager.getInstance().getCookie(url)
                } catch (_: Exception) {
                    null
                }
            },
            autoProbe = pending.autoProbe
        )
    }
}
