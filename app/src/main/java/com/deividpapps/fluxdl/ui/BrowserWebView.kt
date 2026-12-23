package com.deividpapps.fluxdl.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebViewDatabase
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.data.BrowserBlockedBody
import com.deividpapps.fluxdl.data.BrowserContextTarget
import com.deividpapps.fluxdl.data.BrowserPermissionKind
import com.deividpapps.fluxdl.data.browserBlockedResponseFor
import com.deividpapps.fluxdl.data.browserContextTarget
import com.deividpapps.fluxdl.data.browserPermissionKinds
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.shouldExcludeSniffCandidate
import com.deividpapps.fluxdl.data.BROWSER_POPUP_CAPTURE_TIMEOUT_MS
import com.deividpapps.fluxdl.data.BrowserPageSnapshot
import com.deividpapps.fluxdl.data.BrowserPopupCaptureGate
import com.deividpapps.fluxdl.data.BrowserPopupLimiter
import com.deividpapps.fluxdl.data.desktopUserAgentFrom
import com.deividpapps.fluxdl.data.isDownloadableUrl
import com.deividpapps.fluxdl.data.isLikelyDownload
import com.deividpapps.fluxdl.data.mobileUserAgentFrom
import com.deividpapps.fluxdl.data.browserStoragePolicy
import com.deividpapps.fluxdl.data.browserSubframeHardBlock
import com.deividpapps.fluxdl.data.shouldBlockBrowserSubRequest
import com.deividpapps.fluxdl.data.shouldShowBrowserHttpError
import com.deividpapps.fluxdl.data.shouldShowBrowserLoadError
import com.deividpapps.fluxdl.data.shouldShowBrowserSslError
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Callbacks e factory da WebView do navegador (proteções incluídas). */
internal class BrowserWebViewCallbacks(
    // uri, framePrincipal, gesto, redirect, método HTTP.
    val onNavigation: (Uri, Boolean, Boolean, Boolean, String) -> Boolean,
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
    // Snapshot atômico da página (URL+host+fechada) do holder capturado
    // direto na factory: thread de fundo nunca faz lookup em mapa.
    val pageSnapshotProvider: () -> BrowserPageSnapshot,
    // url, userAgent, contentDisposition, mime, length, fromPopup, gesto.
    // Download de popup NÃO pula a decisão: quem recebe aplica a mesma
    // política de popup (confirmar cross-host, barrar popunder).
    val onDownload: (String, String?, String?, String?, Long, Boolean, Boolean) -> Unit,
    val onRendererGone: (WebView?) -> Unit,
    val onFileChooser: (
        ValueCallback<Array<Uri>>,
        WebChromeClient.FileChooserParams?
    ) -> Boolean,
    // Permissão de mídia pedida pela página: já negada aqui, a tela só
    // avisa o usuário nomeando o que foi pedido (nunca concede).
    val onPermissionDenied: (List<BrowserPermissionKind>, String) -> Unit,
    val onGeolocationDenied: (String) -> Unit,
    // Fullscreen de vídeo (HTML5): a tela exibe a view e devolve o
    // callback ao sair; onHideFullscreen limpa o estado dela.
    val onShowFullscreen: (View, WebChromeClient.CustomViewCallback) -> Unit,
    val onHideFullscreen: () -> Unit,
    // Desafio 401: host, realm, usuário salvo (só o nome, nunca a
    // senha) e o handler vinculado a esse host/realm pela plataforma.
    val onHttpAuth: (String, String?, String?, HttpAuthHandler) -> Unit,
    // Toque longo em link/imagem já classificado (só http/https).
    val onLongPress: (BrowserContextTarget) -> Unit
)

/** GIF transparente 1x1: placeholder declarado pra imagem bloqueada. */
private val TRANSPARENT_PIXEL_GIF: ByteArray = byteArrayOf(
    0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(),
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x21, 0xF9.toByte(), 0x04,
    0x01, 0x00, 0x00, 0x00, 0x00, 0x2C, 0x00, 0x00, 0x00, 0x00, 0x01,
    0x00, 0x01, 0x00, 0x00, 0x02, 0x02, 0x44, 0x01, 0x00, 0x3B
)

/**
 * Resposta sintética do bloqueio por tipo (ver browserBlockedResponseFor):
 * 204 vazio com o mime esperado, pixel transparente só pra imagem, e
 * no-store sempre — bloqueio cacheado fingiria ser o recurso real e
 * sobreviveria a desligar o bloqueador.
 */
internal fun blockedSubResourceResponse(
    url: String,
    acceptHeader: String?
): WebResourceResponse {
    val spec = browserBlockedResponseFor(url, acceptHeader)
    val body = if (spec.body == BrowserBlockedBody.TRANSPARENT_PIXEL) {
        TRANSPARENT_PIXEL_GIF
    } else {
        ByteArray(0)
    }
    return WebResourceResponse(
        spec.mimeType,
        "utf-8",
        spec.statusCode,
        spec.reasonPhrase,
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(body)
    )
}

/**
 * Service worker também passa pelo bloqueador no que a plataforma
 * expõe: ServiceWorkerClient intercepta as requisições de rede do SW
 * (global, uma vez). Limites declarados: resposta servida do CACHE do
 * SW não toca a rede e não é interceptada; sem Referer, só regras de
 * escopo ALL valem (a página dona do SW não é conhecida aqui);
 * WebSocket não tem interceptação na plataforma. Bloqueio daqui não
 * entra no contador da tela (sem guia dona pra atribuir).
 */
private val serviceWorkerClientInstalled = AtomicBoolean(false)

internal fun installServiceWorkerAdBlock() {
    if (!serviceWorkerClientInstalled.compareAndSet(false, true)) return
    try {
        ServiceWorkerController.getInstance().setServiceWorkerClient(
            object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val url = request?.url?.toString().orEmpty()
                    if (url.isBlank()) return null
                    val referer = request?.requestHeaders
                        ?.entries?.firstOrNull {
                            it.key.equals("Referer", ignoreCase = true)
                        }?.value
                    val pageHost = referer?.let { hostFromUrl(it) }
                    val accept = request?.requestHeaders
                        ?.entries?.firstOrNull {
                            it.key.equals("Accept", ignoreCase = true)
                        }?.value
                    // Navegação/documento não é sub-recurso: quem
                    // decide é a política de navegação, não o SW.
                    if (accept?.contains("text/html") == true) return null
                    if (!shouldBlockBrowserSubRequest(
                            url, pageHost, AdBlockFilterStore.snapshot()
                        )
                    ) {
                        return null
                    }
                    return blockedSubResourceResponse(url, accept)
                }
            }
        )
    } catch (_: Exception) {
        // Sem SW client a navegação segue normal; o limite já está
        // declarado na tela de filtros.
        serviceWorkerClientInstalled.set(false)
    }
}

/**
 * WebViews vivas do navegador (referência fraca: nunca segura uma
 * morta). Existe pra "limpar dados" em Configurações alcançar também
 * as guias vivas escondidas atrás da Home, não só o cache global.
 */
internal object BrowserWebViewRegistry {
    private val live: MutableSet<WebView> =
        Collections.synchronizedSet(
            Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())
        )

    fun register(webView: WebView) { live.add(webView) }
    fun unregister(webView: WebView) { live.remove(webView) }
    fun snapshot(): List<WebView> = synchronized(live) { live.toList() }
}

/**
 * Destrói uma WebView passo a passo, cada passo isolado: se stopLoading
 * (ou qualquer limpeza) lançar, os passos seguintes — inclusive o
 * destroy final — ainda rodam. Antes um try único fazia a primeira
 * exceção pular o destroy e vazar a WebView (renderer, timers, áudio).
 * Só chamar na main thread.
 */
internal fun destroyBrowserWebView(webView: WebView?) {
    if (webView == null) return
    BrowserWebViewRegistry.unregister(webView)
    fun step(block: () -> Unit) {
        try { block() } catch (_: Exception) { }
    }
    step { webView.stopLoading() }
    step { webView.setDownloadListener(null) }
    step { webView.webChromeClient = null }
    step { webView.webViewClient = WebViewClient() }
    step { webView.loadUrl("about:blank") }
    step { webView.clearHistory() }
    step { (webView.parent as? ViewGroup)?.removeView(webView) }
    step { webView.removeAllViews() }
    step { webView.destroy() }
}

/** Persiste cookies em disco (sessão não morre com o processo). */
internal fun flushBrowserCookies() {
    try { CookieManager.getInstance().flush() } catch (_: Exception) { }
}

/**
 * Limpeza extra registrada pela tela do navegador (pendências em fila
 * com header, sniff/vídeos): "limpar dados" em Configurações alcança o
 * mesmo estado que limpar dentro do navegador — os 3 pontos são
 * equivalentes. Desregistrada no dispose da tela.
 */
internal object BrowserDataClearHooks {
    private val hooks = mutableSetOf<() -> Unit>()
    fun register(hook: () -> Unit) { synchronized(hooks) { hooks.add(hook) } }
    fun unregister(hook: () -> Unit) { synchronized(hooks) { hooks.remove(hook) } }
    fun runAll() {
        val copy = synchronized(hooks) { hooks.toList() }
        copy.forEach { try { it() } catch (_: Exception) { } }
    }
}

/**
 * Limpa os dados do navegador de verdade: cookies, credencial HTTP,
 * preferências SSL, geolocalização, storage (localStorage/IndexedDB/
 * WebSQL), cache de recursos e dados de formulário. Histórico interno
 * (back-stack) de guia VIVA não é limpo — mataria o botão voltar das
 * guias abertas; só a temporária limpa o dela. Sem WebView viva, uma
 * temporária faz a limpeza global (cache é por app) e morre em seguida.
 * O histórico da lista do app é limpo por quem chama (ViewModel).
 * Guias abertas e downloads NÃO são tocados. Limites declarados:
 * registro/cache de Service Worker não tem API pública de limpeza no
 * WebView e sessão em memória da página aberta (token em JS) só cai
 * ao recarregar — cookies/storage em disco somem já.
 */
internal fun clearBrowserWebData(
    context: android.content.Context,
    liveWebViews: Collection<WebView>
) {
    fun step(block: () -> Unit) {
        try { block() } catch (_: Exception) { }
    }
    step {
        CookieManager.getInstance().removeAllCookies {
            flushBrowserCookies()
        }
    }
    step { WebStorage.getInstance().deleteAllData() }
    step { GeolocationPermissions.getInstance().clearAll() }
    BrowserDataClearHooks.runAll()
    // União com o registro: guia viva escondida também limpa.
    val targets = (liveWebViews + BrowserWebViewRegistry.snapshot())
        .filterNotNull().distinct()
    if (targets.isEmpty()) {
        var temp: WebView? = null
        try {
            temp = WebView(context)
            temp.clearCache(true)
            temp.clearHistory()
            temp.clearFormData()
            WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
            temp.clearSslPreferences()
        } catch (_: Exception) {
        } finally {
            destroyBrowserWebView(temp)
        }
    } else {
        // Cache é global do app: uma vez basta. Back-stack de guia
        // viva fica (botão voltar continua funcionando).
        step { targets.first().clearCache(true) }
        targets.forEach { webView ->
            step { webView.clearFormData() }
            step { webView.clearMatches() }
            step { WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword() }
            step { webView.clearSslPreferences() }
        }
    }
    // Sem flush imediato: ele gravaria o estado anterior ao
    // removeAllCookies assíncrono; quem persiste é o callback dele.
}

/**
 * Encerrar a sessão anônima (última guia anônima fechada): limpa o
 * cache HTTP global e dados de formulário/matches. NÃO apaga
 * cookies nem WebStorage: são globais e apagar deslogaria as guias
 * normais — limite declarado na UI da guia anônima. Custo honesto:
 * guia normal recarrega recurso que estava em cache.
 */
internal fun clearIncognitoSessionTraces(
    context: android.content.Context,
    liveWebViews: Collection<WebView>
) {
    fun step(block: () -> Unit) {
        try { block() } catch (_: Exception) { }
    }
    val targets = (liveWebViews + BrowserWebViewRegistry.snapshot())
        .filterNotNull().distinct()
    if (targets.isEmpty()) {
        var temp: WebView? = null
        try {
            temp = WebView(context)
            temp.clearCache(true)
            temp.clearFormData()
        } catch (_: Exception) {
        } finally {
            destroyBrowserWebView(temp)
        }
    } else {
        step { targets.first().clearCache(true) }
        targets.forEach { webView ->
            step { webView.clearFormData() }
            step { webView.clearMatches() }
        }
    }
}

/**
 * Cria a WebView com toda a proteção e interceptação. Separado do layout pra
 * manter o composable legível; comportamento de download/sniff/cookies é o
 * mesmo de antes, só ganhou bloqueio de anúncio/popup e confirmação externa.
 */
@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
internal fun createBrowserWebView(
    backgroundColor: Int,
    ctx: android.content.Context,
    holder: WebViewHolder,
    generation: Int,
    desktopMode: Boolean,
    incognito: Boolean = false,
    startUrl: String,
    loadImmediately: Boolean = true,
    popupLimiter: BrowserPopupLimiter,
    callbacks: BrowserWebViewCallbacks
): WebView {
    installServiceWorkerAdBlock()
    val webView = WebView(ctx)
    // Fundo do tema ANTES de settings/load: WebView nasce branca e o
    // primeiro frame vazava como flash branco em tema escuro.
    webView.setBackgroundColor(backgroundColor)
    // Geração já aberta por quem chamou (beginGeneration): callbacks desta
    // WebView capturam o token e morrem com ela, mesmo se o holder reabrir.
    holder.webView = webView
    // Geração nova nunca herda progresso da anterior: histórico-ao-
    // exibir exige finish real DESTA página.
    holder.progress = 0
    holder.finishedOkUrl = ""
    holder.mainFrameErrorInLoad = false
    BrowserWebViewRegistry.register(webView)

    val defaultUa = webView.settings.userAgentString.orEmpty()
    holder.mobileUserAgent = mobileUserAgentFrom(defaultUa)
    holder.desktopUserAgent = desktopUserAgentFrom(holder.mobileUserAgent)

    // Guia anônima: sem cache de recursos, sem DOM storage/database
    // e sem cookie de terceiro (política pura testada). Limite real
    // da plataforma, declarado na UI: cookie de primeira parte mora
    // no jar global do CookieManager (sem jar por guia) e IndexedDB/
    // service worker são globais — fechar a guia não apaga o jar,
    // senão deslogaria as guias normais.
    val storagePolicy = browserStoragePolicy(incognito)
    val ws = webView.settings
    ws.javaScriptEnabled = true
    ws.domStorageEnabled = storagePolicy.domStorage
    ws.databaseEnabled = storagePolicy.database
    ws.setSupportZoom(true)
    ws.builtInZoomControls = true
    ws.displayZoomControls = false
    ws.useWideViewPort = true
    ws.loadWithOverviewMode = true
    ws.allowContentAccess = false
    ws.allowFileAccess = false
    // Sem salvar dados de formulário: limpar dados não pode deixar
    // resíduo de campo preenchido pra trás.
    ws.saveFormData = false
    // Anônima sem preenchimento automático do sistema na página
    // (nem descendentes): autofill guardaria o que foi digitado
    // fora do app. Teclado do aparelho segue limite declarado.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        webView.importantForAutofill = if (storagePolicy.autofill) {
            View.IMPORTANT_FOR_AUTOFILL_AUTO
        } else {
            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
    }
    ws.cacheMode = if (storagePolicy.resourceCache) {
        WebSettings.LOAD_DEFAULT
    } else {
        WebSettings.LOAD_NO_CACHE
    }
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
        CookieManager.getInstance().setAcceptThirdPartyCookies(
            webView, storagePolicy.thirdPartyCookies
        )
    } catch (_: Exception) {
    }

    webView.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val uri = request?.url ?: return true
            if (!holder.isCurrent(generation)) return true
            return callbacks.onNavigation(
                uri,
                request.isForMainFrame,
                request.hasGesture(),
                request.isRedirect,
                request.method ?: "GET"
            )
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (holder.isCurrent(generation)) callbacks.onPageStarted(view, url.orEmpty())
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (holder.isCurrent(generation)) callbacks.onPageFinished(view, url.orEmpty())
        }

        override fun doUpdateVisitedHistory(
            view: WebView?,
            url: String?,
            isReload: Boolean
        ) {
            super.doUpdateVisitedHistory(view, url, isReload)
            if (holder.isCurrent(generation)) {
                callbacks.onVisitedHistory(view, url.orEmpty(), isReload)
            }
        }

        override fun onReceivedSslError(
            view: WebView?,
            handler: SslErrorHandler?,
            error: SslError?
        ) {
            // Sempre cancela (nunca proceed): certificado inválido não
            // carrega, sem exceção nem "ver mesmo assim". Overlay só se
            // é o documento principal atual; sub-recurso inseguro some
            // em silêncio sem cobrir a página que carregou.
            handler?.cancel()
            if (holder.isCurrent(generation) &&
                shouldShowBrowserSslError(
                    error?.url.orEmpty(),
                    holder.navChainSnapshot()
                )
            ) {
                callbacks.onSslError()
            }
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            super.onReceivedError(view, request, error)
            val url = request?.url?.toString().orEmpty()
            // Só erro do frame principal da página ATUAL: sub-recurso,
            // callback obsoleto de navegação anterior e ERR_ABORTED
            // (parar/trocar no meio) não viram overlay sobre página boa.
            if (holder.isCurrent(generation) &&
                shouldShowBrowserLoadError(
                    isForMainFrame = request?.isForMainFrame == true,
                    requestUrl = url,
                    pageUrls = holder.navChainSnapshot(),
                    errorCode = error?.errorCode ?: 0
                )
            ) {
                callbacks.onMainFrameError()
            }
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?
        ) {
            super.onReceivedHttpError(view, request, errorResponse)
            if (!holder.isCurrent(generation)) return
            val reqUrl = request?.url?.toString().orEmpty()
            val pageUrl = callbacks.pageSnapshotProvider().url
            if (reqUrl.isNotBlank() &&
                isLikelyDownload(reqUrl, null, errorResponse?.mimeType) &&
                !shouldExcludeSniffCandidate(
                    reqUrl, pageUrl, AdBlockFilterStore.snapshot()
                )
            ) {
                callbacks.onSniffCandidate(reqUrl, pageUrl)
                callbacks.onMediaCandidate(reqUrl, pageUrl, errorResponse?.mimeType, null)
            }
            // HTTP de erro no frame principal atual vira banner (a tela
            // decide), nunca overlay cobrindo o corpo que renderizou.
            if (shouldShowBrowserHttpError(
                    isForMainFrame = request?.isForMainFrame == true,
                    requestUrl = reqUrl,
                    pageUrls = holder.navChainSnapshot(),
                    statusCode = errorResponse?.statusCode ?: 0
                )
            ) {
                callbacks.onMainFrameHttpError()
            }
        }

        override fun onLoadResource(view: WebView?, url: String?) {
            super.onLoadResource(view, url)
            if (!holder.isCurrent(generation)) return
            val resUrl = url?.trim().orEmpty()
            val pageUrl = callbacks.pageSnapshotProvider().url
            // Sniff com a MESMA decisão do bloqueio de sub-recurso
            // (host da página incluso: $third-party vale igual) +
            // popunder fora mesmo com o bloqueador desligado.
            if (resUrl.isNotEmpty() && isDownloadableUrl(resUrl) &&
                !shouldExcludeSniffCandidate(
                    resUrl, pageUrl, AdBlockFilterStore.snapshot()
                )
            ) {
                callbacks.onSniffCandidate(resUrl, pageUrl)
                callbacks.onMediaCandidate(resUrl, pageUrl, null, null)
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
            if (reqUrl.isBlank()) return null
            // Um snapshot só: URL e host da MESMA navegação, e guia
            // fechada não busca mais nada (nem frame principal).
            val page = callbacks.pageSnapshotProvider()
            if (!page.isCurrent(generation)) {
                return WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    ByteArrayInputStream(ByteArray(0))
                )
            }
            if (request?.isForMainFrame == true) {
                // POST de formulário NÃO passa por
                // shouldOverrideUrlLoading: sem interceptar aqui, form
                // cross-host/LAN/downgrade navegava sem confirmação.
                // A decisão é a mesma da navegação; barrado/confirmando
                // responde 403 vazio (o corpo do form não sai) e a
                // confirmação abre a página sem reenviar os dados —
                // declarado no diálogo. GET do frame principal segue
                // livre (decisão já foi no shouldOverride).
                val method = request.method ?: "GET"
                if (!method.equals("GET", ignoreCase = true) &&
                    !method.equals("HEAD", ignoreCase = true)
                ) {
                    val handled = callbacks.onNavigation(
                        request.url, true, request.hasGesture(),
                        request.isRedirect, method
                    )
                    if (handled) {
                        return WebResourceResponse(
                            "text/plain", "utf-8", 403, "Forbidden",
                            emptyMap(), ByteArrayInputStream(ByteArray(0))
                        )
                    }
                }
                return null
            }
            val pageUrl = page.url
            // Subframe qualquer método (form target=iframe, fetch/img
            // GET pra LAN): regra dura pura sobre o snapshot atômico —
            // sem decisão de navegação completa (adblock é só o
            // shouldBlockBrowserSubRequest abaixo, com isenção do
            // host da página) e sem ler estado Compose da thread de
            // fundo. Barra com 403 antes de sair.
            if (browserSubframeHardBlock(pageUrl, page.host, reqUrl)) {
                callbacks.onBlockedRequest()
                return WebResourceResponse(
                    "text/plain", "utf-8", 403, "Forbidden",
                    emptyMap(), ByteArrayInputStream(ByteArray(0))
                )
            }
            if (shouldBlockBrowserSubRequest(
                    reqUrl, page.host,
                    AdBlockFilterStore.snapshot()
                )
            ) {
                callbacks.onBlockedRequest()
                return blockedSubResourceResponse(
                    reqUrl,
                    request?.requestHeaders?.entries?.firstOrNull {
                        it.key.equals("Accept", ignoreCase = true)
                    }?.value
                )
            }
            val isGet = request?.method.equals("GET", ignoreCase = true)
            if (isGet && isDownloadableUrl(reqUrl)) {
                callbacks.onSniffCandidate(reqUrl, pageUrl)
                callbacks.onMediaCandidate(reqUrl, pageUrl, null, null)
            }
            return null
        }

        override fun onReceivedHttpAuthRequest(
            view: WebView?,
            handler: HttpAuthHandler?,
            host: String?,
            realm: String?
        ) {
            // 401: diálogo da tela nomeando o host do desafio; senha
            // digitada vai só nesse handler (vinculado a host/realm
            // pela plataforma) e não é persistida por nós. Guia morta
            // cancela limpo, sem diálogo fantasma.
            if (handler == null) return
            if (!holder.isCurrent(generation) || host.isNullOrBlank()) {
                try { handler.cancel() } catch (_: Exception) { }
                return
            }
            // Guia anônima não pré-preenche usuário salvo de
            // autenticação HTTP (credencial lembrada pela plataforma
            // é global; revelar o usuário aqui vazaria a sessão das
            // guias normais). Limite declarado: ao confirmar, a
            // plataforma pode lembrar a credencial globalmente.
            val savedUsername = if (
                !browserStoragePolicy(incognito).savedHttpAuthUsername
            ) {
                null
            } else {
                try {
                    view?.getHttpAuthUsernamePassword(host, realm)
                        ?.firstOrNull()?.takeIf { it.isNotBlank() }
                } catch (_: Exception) {
                    null
                }
            }
            callbacks.onHttpAuth(host, realm, savedUsername, handler)
        }

        @RequiresApi(Build.VERSION_CODES.O)
        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?
        ): Boolean {
            // Fecha a geração JÁ: intercept de fundo não fareja página
            // morta enquanto o post da tela não roda.
            holder.markClosed()
            callbacks.onRendererGone(view)
            return true
        }
    }

    webView.webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            if (holder.isCurrent(generation)) callbacks.onProgress(newProgress)
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            super.onReceivedTitle(view, title)
            if (holder.isCurrent(generation)) callbacks.onTitle(title?.trim().orEmpty())
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?
        ): Boolean {
            // Guia dona fechada: popup tardio não abre nada.
            if (!holder.isCurrent(generation)) return false
            // Popup sem gesto: barra sem nem criar WebView (nada vaza).
            if (!isUserGesture) {
                callbacks.onBlockedRequest()
                return false
            }
            // Declarações ANTES de adquirir a vaga: exceção aqui (ex.
            // Handler) não vaza o teto — o acquire mora dentro do try
            // abaixo e TODA saída depois dele libera exatamente uma vez
            // (releaseLimiterOnce), inclusive exceção na criação/
            // configuração da WebView de captura — sem isso, poucas
            // falhas vazavam o teto pra sempre e popup legítimo passava
            // a ser barrado como rajada.
            val handler = Handler(Looper.getMainLooper())
            // Claim atômico com deadline monotônico carimbado AGORA, na
            // criação da captura: shouldInterceptRequest roda em thread
            // de fundo e disputa com shouldOverride/onPageStarted na
            // main; só o primeiro destino dentro do prazo vale. O prazo
            // NÃO depende do runnable de timeout ter rodado: main
            // travada com o timeout enfileirado não deixa intercept
            // tardio reivindicar destino e postar decisão com gesto
            // velho atrás do timeout.
            val captureGate = BrowserPopupCaptureGate(
                SystemClock.elapsedRealtime()
            )
            // Destruição física da WebView (só na main) já feita: separa
            // do portão acima pra destroy pedido de outra thread ainda
            // executar a limpeza quando o post rodar na main.
            val tornDown = AtomicBoolean(false)
            var timeoutRunnable: Runnable? = null
            var popup: WebView? = null
            var limiterAcquired = false
            val limiterReleased = AtomicBoolean(false)
            fun releaseLimiterOnce() {
                // Sem vaga adquirida (acquire falhou/recusado) não libera:
                // liberar roubaria a vaga de outro popup vivo.
                if (limiterAcquired &&
                    limiterReleased.compareAndSet(false, true)
                ) {
                    popupLimiter.release()
                }
            }
            fun destroyPopup() {
                // Fecha o portão JÁ, na thread chamadora: claim que
                // chegar depois (mesmo antes da limpeza na main) perde.
                captureGate.close()
                // WebView só morre na main; de outra thread, agenda.
                if (Looper.myLooper() != Looper.getMainLooper()) {
                    handler.post { destroyPopup() }
                    return
                }
                if (!tornDown.compareAndSet(false, true)) return
                // Só o timeout sai da fila: um handleOnce já postado
                // (destino capturado ANTES da destruição) não pode ser
                // apagado por ela — claim depois dela nem posta.
                timeoutRunnable?.let { handler.removeCallbacks(it) }
                try {
                    destroyBrowserWebView(popup)
                } finally {
                    releaseLimiterOnce()
                }
            }
            fun claim(url: String): Boolean {
                if (url.isBlank() || url == "about:blank") return false
                // Depois do destroy OU do deadline (mesmo com o timeout
                // ainda enfileirado numa main travada) não há decisão:
                // o gesto que abriu o popup já venceu.
                return captureGate.tryClaim(SystemClock.elapsedRealtime())
            }
            fun handleOnce(url: String) {
                if (!claim(url)) return
                // Decisão (estado Compose) sempre na main, venha o
                // destino do intercept (fundo) ou da navegação (main).
                handler.post {
                    if (holder.isCurrent(generation)) {
                        callbacks.onPopupUrl(url, isUserGesture)
                    }
                    destroyPopup()
                }
            }
            try {
                // Teto de popups vivos: rajada de window.open não cria
                // WebView sem fim; excedente é barrado e contado.
                if (!popupLimiter.tryAcquire()) {
                    callbacks.onBlockedRequest()
                    return false
                }
                limiterAcquired = true
                val transport = resultMsg?.obj as? WebView.WebViewTransport
                if (transport == null) {
                    destroyPopup()
                    return false
                }
                // WebView descartável SÓ pra capturar a URL de destino, sem
                // buscar o destino: frame principal e sub-requisições são
                // interceptados e respondidos vazios e a carga de rede é
                // bloqueada nas settings — nenhum GET pro destino (nem LAN),
                // nenhum Cookie/Referer sai antes da decisão do usuário.
                // Nunca é anexada à tela; um Handler garante a destruição
                // com timeout mesmo se nenhuma navegação acontecer.
                val created = WebView(ctx)
                popup = created
                // Sem JS, sem storage, sem rede: capturar a URL não precisa
                // executar a página do popup (script dela poderia abrir
                // WebSocket/fetch pro destino antes da decisão). O padrão
                // about:blank -> location continua capturado, porque quem
                // navega é a página dona, não script do popup.
                created.settings.javaScriptEnabled = false
                created.settings.domStorageEnabled = false
                created.settings.allowFileAccess = false
                created.settings.allowContentAccess = false
                created.settings.setSupportMultipleWindows(false)
                created.settings.javaScriptCanOpenWindowsAutomatically = false
                created.settings.blockNetworkLoads = true
                created.settings.blockNetworkImage = true
                try {
                    CookieManager.getInstance()
                        .setAcceptThirdPartyCookies(created, false)
                } catch (_: Exception) {
                }
                created.webViewClient = object : WebViewClient() {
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
                    ): WebResourceResponse {
                        // Frame principal INCLUSO: responde vazio sem rede
                        // até o usuário decidir — destino (inclusive LAN)
                        // não é buscado e Cookie/Referer não saem. O URL do
                        // frame principal é o destino capturado pra decisão.
                        if (request?.isForMainFrame == true) {
                            handleOnce(request.url?.toString().orEmpty())
                        }
                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            ByteArrayInputStream(ByteArray(0))
                        )
                    }
                }
                created.setDownloadListener { url, userAgent, contentDisposition, mime, length ->
                    // Download disparado pelo popup passa pela MESMA decisão
                    // do popup (fromPopup=true): nunca direto pra folha/probe.
                    // Com o intercept vazio ele nem deveria disparar; se
                    // disparar, o claim garante um destino só.
                    if (claim(url)) {
                        handler.post {
                            if (holder.isCurrent(generation)) {
                                callbacks.onDownload(
                                    url, userAgent, contentDisposition, mime,
                                    length, true, isUserGesture
                                )
                            }
                            destroyPopup()
                        }
                    }
                }
                val timeout = Runnable { destroyPopup() }
                timeoutRunnable = timeout
                handler.postDelayed(
                    timeout, BROWSER_POPUP_CAPTURE_TIMEOUT_MS
                )
                transport.webView = created
                resultMsg.sendToTarget()
            } catch (_: Exception) {
                // Acquire/criação/configuração/entrega falhou: destrói o
                // que nasceu e libera a vaga se ela foi adquirida (uma
                // vez só; sem acquire, release é no-op).
                destroyPopup()
                return false
            }
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            // Câmera/microfone/DRM/MIDI: negado por padrão, na hora
            // (página não fica esperando) e com aviso informado. Sem
            // permissão do Android pedida e sem conceder silencioso.
            if (request == null) return
            try { request.deny() } catch (_: Exception) { }
            if (holder.isCurrent(generation)) {
                val kinds = browserPermissionKinds(
                    request.resources?.toList().orEmpty()
                )
                val originHost = request.origin?.host.orEmpty()
                callbacks.onPermissionDenied(kinds, originHost)
            }
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            // Localização negada por padrão (settings já desliga; se o
            // prompt chegar mesmo assim, nega e avisa, sem travar).
            try {
                callback?.invoke(origin, false, false)
            } catch (_: Exception) {
            }
            if (holder.isCurrent(generation)) {
                callbacks.onGeolocationDenied(
                    origin?.let { hostFromUrl(it) }.orEmpty()
                )
            }
        }

        override fun onShowCustomView(
            view: View?,
            callback: CustomViewCallback?
        ) {
            // Fullscreen de vídeo de verdade: a tela exibe a view em
            // tela cheia com botão de sair; sem view/callback, devolve
            // o controle pra página em vez de botão morto.
            if (view == null || callback == null ||
                !holder.isCurrent(generation)
            ) {
                try { callback?.onCustomViewHidden() } catch (_: Exception) { }
                return
            }
            callbacks.onShowFullscreen(view, callback)
        }

        override fun onHideCustomView() {
            super.onHideCustomView()
            if (holder.isCurrent(generation)) {
                callbacks.onHideFullscreen()
            }
        }

        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?
        ): Boolean {
            val callback = filePathCallback ?: return false
            if (!holder.isCurrent(generation)) {
                try {
                    callback.onReceiveValue(null)
                } catch (_: Exception) {
                }
                return true
            }
            return callbacks.onFileChooser(callback, fileChooserParams)
        }
    }

    // Toque longo em link/imagem: menu nosso (baixar/copiar/nova guia
    // pelo fluxo existente). Texto/campo/e-mail/telefone: false, o
    // comportamento padrão (seleção de texto) fica intacto.
    webView.setOnLongClickListener { view ->
        if (!holder.isCurrent(generation)) {
            false
        } else {
            val hit = (view as? WebView)?.hitTestResult
            val target = hit?.let {
                browserContextTarget(it.type, it.extra)
            }
            if (target == null) {
                false
            } else {
                callbacks.onLongPress(target)
                true
            }
        }
    }

    webView.setDownloadListener { url, userAgent, contentDisposition, mime, length ->
        if (holder.isCurrent(generation)) {
            // DownloadListener não informa gesto: gesto=false aqui e a
            // tela julga pela cadeia recente de navegação do usuário.
            callbacks.onDownload(
                url, userAgent, contentDisposition, mime, length,
                false, false
            )
        }
    }

    if (loadImmediately) {
        holder.deferredStartUrl = null
        webView.loadUrl(startUrl)
    } else {
        // Restaurada/oculta atrás da Home do app ou da home interna:
        // nasce pausada e sem rede (nada de JS/autoplay escondido).
        // O resume com a página exibida dispara o load guardado.
        holder.deferredStartUrl =
            startUrl.takeIf { it.isNotBlank() && it != "about:blank" }
        try { webView.onPause() } catch (_: Exception) { }
    }
    return webView
}
