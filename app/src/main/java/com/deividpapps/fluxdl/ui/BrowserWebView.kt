package com.deividpapps.fluxdl.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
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
import androidx.annotation.RequiresApi
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.data.desktopUserAgentFrom
import com.deividpapps.fluxdl.data.isAdOrTrackerHost
import com.deividpapps.fluxdl.data.isDownloadableUrl
import com.deividpapps.fluxdl.data.isKnownPopunderUrl
import com.deividpapps.fluxdl.data.isLikelyDownload
import com.deividpapps.fluxdl.data.mobileUserAgentFrom
import com.deividpapps.fluxdl.data.shouldBlockBrowserSubRequest
import java.io.ByteArrayInputStream

/** Callbacks e factory da WebView do navegador (proteções incluídas). */
internal class BrowserWebViewCallbacks(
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
    val onMediaCandidate: (String, String, String?, Long?) -> Unit,
    val onBlockedRequest: () -> Unit,
    val pageUrlProvider: () -> String,
    val pageHostProvider: () -> String?,
    val onDownload: (String, String?, String?, String?, Long) -> Unit,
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
internal fun createBrowserWebView(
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
                callbacks.onMediaCandidate(reqUrl, pageUrl, errorResponse?.mimeType, null)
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
                callbacks.onMediaCandidate(
                    resUrl, callbacks.pageUrlProvider(), null, null
                )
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
                callbacks.onMediaCandidate(reqUrl, pageUrl, null, null)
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
            popup.setDownloadListener { url, userAgent, contentDisposition, mime, length ->
                if (!finished) {
                    callbacks.onDownload(url, userAgent, contentDisposition, mime, length)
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

    webView.setDownloadListener { url, userAgent, contentDisposition, mime, length ->
        callbacks.onDownload(url, userAgent, contentDisposition, mime, length)
    }

    webView.loadUrl(startUrl)
    return webView
}
