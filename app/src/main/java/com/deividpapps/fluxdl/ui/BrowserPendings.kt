package com.deividpapps.fluxdl.ui

import android.net.Uri
import android.view.View
import android.webkit.HttpAuthHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.compose.runtime.saveable.Saver
import com.deividpapps.fluxdl.data.BrowserCaptureKind
import com.deividpapps.fluxdl.data.BrowserContextTarget
import com.deividpapps.fluxdl.data.BrowserUpdateThrottle
import com.deividpapps.fluxdl.data.BrowserLiveSnapshot
import com.deividpapps.fluxdl.data.BrowserPageSnapshot
import com.deividpapps.fluxdl.data.BrowserTabState
import com.deividpapps.fluxdl.data.BrowserTabsState
import com.deividpapps.fluxdl.data.decodeBrowserTabs
import com.deividpapps.fluxdl.data.encodeBrowserTabs
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/** Pendências por guia, holders de WebView/file chooser e saver das guias. */
/**
 * Download aguardando a folha (ou a confirmação que vem antes dela).
 *
 * NÃO carrega Cookie pronto: cookie capturado no enqueue envelhece na
 * fila e, pior, seria capturado antes da confirmação de um download
 * automático. Guarda só User-Agent + Referer de origem; o Cookie é
 * recapturado do CookieManager no momento em que o usuário confirma e
 * a folha abre (ver BrowserScreen).
 *
 * [needsConfirmation] = download automático/cross-host/popunder/popup:
 * diálogo de confirmação ANTES da folha e de qualquer probe — a folha
 * (e o probe com Cookie/Referer) só existe depois do "Baixar" do
 * usuário. Clique legítimo e ação explícita nas folhas de
 * links/vídeos/menu entram já confirmados.
 */
internal data class PendingBrowserDownload(
    val url: String,
    val fileName: String,
    val userAgent: String? = null,
    val referer: String? = null,
    val fileNameFromDisposition: Boolean = false,
    val tabId: String = "",
    val needsConfirmation: Boolean = false,
    /** Relógio monotônico do enqueue: base do TTL da fila. */
    val enqueuedAtMs: Long = 0L
)

/** App externo aguardando confirmação, dono = guia que pediu. */
internal data class PendingExternal(
    val uri: Uri,
    val tabId: String,
    val enqueuedAtMs: Long = 0L,
    /** Página que pediu (avisos de destino são relativos a ela). */
    val sourceUrl: String = ""
)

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
    val isPopup: Boolean = false,
    val enqueuedAtMs: Long = 0L,
    /** Página que pediu (downgrade/rede local relativos a ela). */
    val sourceUrl: String = "",
    /** Formulário POST barrado: confirmar abre sem reenviar os dados. */
    val isPost: Boolean = false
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
    /** Arquivo temporário de captura (câmera/vídeo) aguardando resultado. */
    var captureFile: java.io.File? = null
    var captureUri: Uri? = null
}

/** Pedido de arquivo aguardando confirmação com a origem visível. */
internal data class PendingFileChooser(
    val tabId: String,
    val originHost: String,
    val mimeTypes: Array<String>,
    val multiple: Boolean,
    val enqueuedAtMs: Long = 0L,
    /** MODE_SAVE: a página quer um destino gravável, não um envio. */
    val save: Boolean = false,
    val captureKind: BrowserCaptureKind = BrowserCaptureKind.NONE,
    val filenameHint: String = "arquivo"
)

/**
 * Desafio 401 aguardando o diálogo (só o da frente; pedido novo cancela
 * o anterior). O handler é vinculado a host/realm pela plataforma:
 * proceed só entrega a credencial pra esse destino. Senha digitada
 * vive só no estado do diálogo, nunca persistida por nós.
 */
internal data class PendingHttpAuth(
    val tabId: String,
    val host: String,
    val realm: String,
    val savedUsername: String?,
    val handler: HttpAuthHandler,
    /** Desafio em página HTTP do mesmo host: senha sem criptografia. */
    val insecure: Boolean = false
)

/** Vídeo em tela cheia (HTML5) da guia dona, com o callback de saída. */
internal data class BrowserFullscreen(
    val tabId: String,
    val view: View,
    val callback: WebChromeClient.CustomViewCallback
)

/** Menu de toque longo aguardando a escolha (link/imagem da guia). */
internal data class PendingContextMenu(
    val tabId: String,
    val target: BrowserContextTarget
)

internal class WebViewHolder {
    var webView: WebView? = null
    var mobileUserAgent: String = ""
    var desktopUserAgent: String = ""
    var progress: Int = 0
    var lastDomScanUrl: String = ""
    var lastDomScanAtMs: Long = 0L
    var lastThumbnailAtMs: Long = 0L
    var lastUsedAtMs: Long = 0L
    /** URL aguardando a página ser exibida: WebView restaurada/oculta
     * nasce pausada e SEM rede; o load só sai no resume visível. */
    var deferredStartUrl: String? = null
    /** Última URL já gravada no histórico nesta guia (não duplica ao
     * trocar de guia; página que terminou em fundo grava ao exibir). */
    var historyRecordedUrl: String = ""
    /** URL cujo onPageFinished terminou SEM erro nesta geração.
     * Progresso não prova finish (erro também põe 100 e error é
     * limpável no overlay): histórico-ao-exibir exige este flag. */
    var finishedOkUrl: String = ""
    /** Latch de erro do load atual: tab.error é UI dispensável e não
     * prova resultado do load (dispensar overlay no meio do corpo de
     * um 404 não transforma a página de erro em finish OK). */
    var mainFrameErrorInLoad: Boolean = false
    val sniffSeen: MutableSet<String> =
        Collections.synchronizedSet(HashSet<String>())
    val videoSeen: MutableSet<String> =
        Collections.synchronizedSet(HashSet<String>())
    /** Vídeos já enriquecidos 1x (poster/título): flood de enrich não
     * posta pra main sem parar. Limpa junto com videoSeen. */
    val videoEnrichSeen: MutableSet<String> =
        Collections.synchronizedSet(HashSet<String>())

    /**
     * Freio de spam de document.title/pushState: título e URL da barra
     * aplicam no máximo a cada janela do throttle, com o valor final
     * pendente guardado pro flush (nunca se perde). Só main thread.
     */
    val titleThrottle = BrowserUpdateThrottle()
    var pendingTitle: String? = null
    val visitedUrlThrottle = BrowserUpdateThrottle()
    var pendingVisitedUrl: String? = null
    var pendingVisitedClearsError: Boolean = false
    /** Último aviso de permissão negada (anti-spam de pedido em loop). */
    var lastPermissionNoticeAtMs: Long = 0L

    /**
     * Cadeia da navegação atual (inicial/semeada + redirects + documento
     * atual, teto 16): erro de frame principal só vira overlay/banner
     * se casa com ela. Sem cadeia (antes de qualquer navegação), nada
     * casa — sub-recurso com erro não cobre a página.
     */
    private val navChainUrls: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet<String>())

    fun resetNavChain(url: String) {
        synchronized(navChainUrls) {
            navChainUrls.clear()
            if (url.isNotBlank()) navChainUrls.add(url)
        }
    }

    fun noteNavUrl(url: String) {
        if (url.isBlank()) return
        synchronized(navChainUrls) {
            navChainUrls.add(url)
            while (navChainUrls.size > 16) {
                navChainUrls.remove(navChainUrls.first())
            }
        }
    }

    fun navChainSnapshot(): List<String> = synchronized(navChainUrls) {
        val urls = navChainUrls.toList()
        val current = pageUrl
        if (current.isBlank() || current in urls) urls else urls + current
    }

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
     * Decisão já tomada pra URL que esta guia vai carregar (popup
     * propagado): fica pendente no snapshot e só vira página quando a
     * factory abrir a geração com esse mesmo startUrl — semear
     * [pageUrl] direto morria no beginGeneration da factory.
     */
    fun seedPageUrl(url: String) {
        pageRef.updateAndGet { it.seeded(url) }
    }

    /**
     * Factory nova neste holder (volta de evicção/renderer): abre geração
     * nova e devolve o token dela. Todo callback captura o token e só age
     * se [isCurrent] — callback de WebView destruída não ressuscita quando
     * o holder reabre. [initialUrl] é o startUrl que a factory vai
     * carregar: só serve pra casar com uma semente de [seedPageUrl];
     * guia sem semente nasce sem página, como sempre.
     */
    fun beginGeneration(initialUrl: String = ""): Int =
        pageRef.updateAndGet { it.reopened(initialUrl) }.generation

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
