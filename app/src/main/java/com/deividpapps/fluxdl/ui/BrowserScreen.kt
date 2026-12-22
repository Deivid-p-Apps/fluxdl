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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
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
import com.deividpapps.fluxdl.data.desktopUserAgentFrom
import com.deividpapps.fluxdl.data.isDownloadableUrl
import com.deividpapps.fluxdl.data.isLikelyDownload
import com.deividpapps.fluxdl.data.mobileUserAgentFrom
import com.deividpapps.fluxdl.data.normalizeBrowserInput
import java.util.Locale

private data class PendingBrowserDownload(
    val url: String,
    val fileName: String,
    val headers: Map<String, String>
)

private class FileChooserHolder {
    var callback: ValueCallback<Array<Uri>>? = null
}

private class WebViewHolder {
    var webView: WebView? = null
    var mobileUserAgent: String = ""
    var desktopUserAgent: String = ""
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
@Composable
fun BrowserScreen(
    vm: FluxViewModel,
    settings: AppSettings,
    initialUrl: String? = null,
    onPageTitleChange: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val sslErrorMsg = stringResource(R.string.browser_ssl_error)
    val loadErrorMsg = stringResource(R.string.browser_load_error)
    val httpErrorMsg = stringResource(R.string.browser_http_error)
    val invalidAddressMsg = stringResource(R.string.browser_invalid_address)

    val currentOnTitle by rememberUpdatedState(onPageTitleChange)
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

    var addressText by remember {
        mutableStateOf(normalizeBrowserInput(initialUrl.orEmpty()) ?: BROWSER_HOME_URL)
    }
    var isAddressFocused by remember { mutableStateOf(false) }
    var showLinks by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }

    val historyEntries = remember(settings.browserHistory) {
        decodeBrowserHistory(settings.browserHistory)
    }

    val fileChooserLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        val callback = fileChooserHolder.callback
        fileChooserHolder.callback = null
        try {
            callback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        } catch (_: Exception) {
        }
    }

    fun navigateTo(raw: String) {
        val normalized = normalizeBrowserInput(raw)
        if (normalized == null) {
            errorState.value = invalidAddressMsg
            return
        }
        errorState.value = null
        addressText = normalized
        webViewHolder.webView?.loadUrl(normalized)
    }

    fun applyUserAgent(desktop: Boolean, reload: Boolean) {
        val webView = webViewHolder.webView ?: return
        val ua = if (desktop) webViewHolder.desktopUserAgent else webViewHolder.mobileUserAgent
        if (ua.isNotBlank()) {
            webView.settings.userAgentString = ua
        }
        if (reload) webView.reload()
    }

    fun buildHeadersFor(url: String): Map<String, String> {
        val webView = webViewHolder.webView
        val referer = currentUrlState.value.takeIf { it.isNotBlank() && it != url }
        return buildBrowserHeaders(
            userAgent = webView?.settings?.userAgentString,
            cookie = try {
                CookieManager.getInstance().getCookie(url)
            } catch (_: Exception) {
                null
            },
            referer = referer
        )
    }

    fun onDownloadButton() {
        val url = currentUrlState.value
        if (url.isNotBlank() && isDownloadableUrl(url)) {
            pendingState.value = PendingBrowserDownload(
                url = url,
                fileName = deriveDownloadFileName(url, null),
                headers = buildHeadersFor(url)
            )
        } else {
            showLinks = true
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            try {
                fileChooserHolder.callback?.onReceiveValue(null)
            } catch (_: Exception) {
            }
            fileChooserHolder.callback = null
            val webView = webViewHolder.webView
            webViewHolder.webView = null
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

    BackHandler(enabled = canGoBackState.value) {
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
                value = addressText,
                onValueChange = { addressText = it },
                placeholder = { Text(stringResource(R.string.browser_address_hint)) },
                leadingIcon = {
                    Icon(Icons.Filled.Language, contentDescription = stringResource(R.string.browser))
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { navigateTo(addressText) }),
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { isAddressFocused = it.isFocused }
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

        val shownTitle = pageTitleState.value.takeIf { it.isNotBlank() }
            ?: currentUrlState.value
        if (shownTitle.isNotBlank()) {
            Text(
                text = shownTitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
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
                    ws.allowContentAccess = true
                    ws.allowFileAccess = true
                    ws.setAllowFileAccessFromFileURLs(false)
                    ws.setAllowUniversalAccessFromFileURLs(false)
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
                                if (changed) {
                                    pageTitleState.value = ""
                                    currentOnTitle("")
                                }
                                if (!isAddressFocused) addressText = pageUrl
                                canGoBackState.value = view?.canGoBack() == true
                                canGoForwardState.value = view?.canGoForward() == true
                                errorState.value = null
                            }
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            val pageUrl = url.orEmpty()
                            if (pageUrl.startsWith("http://") || pageUrl.startsWith("https://")) {
                                val title = view?.title?.trim().orEmpty()
                                    .ifBlank { pageTitleState.value }
                                val shown = title.ifBlank { pageUrl }
                                currentUrlState.value = pageUrl
                                pageTitleState.value = shown
                                currentOnTitle(shown)
                                if (!isAddressFocused) addressText = pageUrl
                                canGoBackState.value = view?.canGoBack() == true
                                canGoForwardState.value = view?.canGoForward() == true
                                progressState.value = 100
                                if (errorState.value == null) {
                                    vm.recordBrowserHistory(pageUrl, shown)
                                }
                            }
                        }

                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            super.onReceivedTitle(view, title)
                            val newTitle = title?.trim().orEmpty()
                            if (newTitle.isNotBlank()) {
                                pageTitleState.value = newTitle
                                currentOnTitle(newTitle)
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
                            val headers = errorResponse?.headers
                            val disposition = headers?.entries
                                ?.firstOrNull { it.key.equals("Content-Disposition", ignoreCase = true) }
                                ?.value
                            if (reqUrl.isNotBlank() &&
                                isLikelyDownload(reqUrl, disposition, errorResponse?.mimeType)
                            ) {
                                mainHandler.post {
                                    sniffedState.value =
                                        addSniffCandidate(sniffedState.value, reqUrl)
                                }
                            }
                            if (request?.isForMainFrame == true) {
                                errorState.value = httpErrorMsg
                            }
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            // Thread de fundo: apenas observa, nunca bloqueia (retorna null).
                            val reqUrl = request?.url?.toString().orEmpty()
                            val isGet = request?.method.equals("GET", ignoreCase = true)
                            if (isGet && reqUrl.isNotBlank() && isLikelyDownload(reqUrl)) {
                                mainHandler.post {
                                    sniffedState.value =
                                        addSniffCandidate(sniffedState.value, reqUrl)
                                }
                            }
                            return null
                        }
                    }

                    webView.webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            super.onProgressChanged(view, newProgress)
                            progressState.value = newProgress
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
                            val accepted = fileChooserParams?.acceptTypes
                                ?.toList()
                                ?.filter { it.isNotBlank() }
                                ?.takeIf { it.isNotEmpty() }
                                ?: listOf("*/*")
                            val mimeTypes = accepted.map { type ->
                                if (type.contains('/')) type else "*/*"
                            }.toTypedArray()
                            return try {
                                fileChooserLauncher.launch(mimeTypes)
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
                        val fileName = deriveDownloadFileName(url, contentDisposition)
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
                        pendingState.value = PendingBrowserDownload(url, fileName, headers)
                    }

                    val startUrl = normalizeBrowserInput(initialUrl.orEmpty())
                        ?: BROWSER_HOME_URL
                    webView.loadUrl(startUrl)
                    webView
                },
                modifier = Modifier.fillMaxSize()
            )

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
                                Button(
                                    onClick = {
                                        pendingState.value = PendingBrowserDownload(
                                            url = link.url,
                                            fileName = link.fileName,
                                            headers = buildHeadersFor(link.url)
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
            initialHeaders = pending.headers
        )
    }
}
