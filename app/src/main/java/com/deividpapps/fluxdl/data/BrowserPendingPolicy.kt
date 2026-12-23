package com.deividpapps.fluxdl.data

/**
 * Política pura de pendências do navegador: popup, download automático e
 * filas de confirmação (testável em JVM, sem android.*).
 *
 * Regra central: nada que a página disparou sozinha consome rede antes de
 * o usuário decidir. Popup é interceptado e respondido vazio; download
 * attachment sem gesto claro, cross-host ou de rede popunder/anúncio vira
 * confirmação ANTES da folha de download (que sonda o servidor com
 * Cookie/Referer) — URL de uso único não é consumida e nenhum cookie
 * vaza pra um destino que o usuário ainda não aprovou.
 */

/** Validade de uma pendência esperando decisão (relógio monotônico). */
const val BROWSER_PENDING_TTL_MS = 10 * 60_000L

/** Teto de pendências por guia, por tipo (download/externo/troca de site). */
const val BROWSER_MAX_PENDING_PER_TAB = 5

/** Teto global de pendências de um tipo, somando todas as guias. */
const val BROWSER_MAX_PENDING_TOTAL = 20

/** Teto de WebViews de captura de popup vivas ao mesmo tempo. */
const val BROWSER_MAX_LIVE_POPUPS = 3

/** Prazo da captura de popup: sem destino nesse tempo, ela morre. */
const val BROWSER_POPUP_CAPTURE_TIMEOUT_MS = 3_000L

/**
 * Portão de claim da captura de popup (thread-safe: intercept roda em
 * thread de fundo, navegação/timeout na main).
 *
 * O prazo é um deadline monotônico carimbado na CRIAÇÃO da captura, não
 * o runnable de timeout: se a main travar com o timeout enfileirado mas
 * não executado, [tryClaim] depois do prazo perde mesmo assim — o gesto
 * que abriu o popup já venceu e nenhuma decisão é postada atrás do
 * timeout pra ser entregue com gesto velho após o destroy. Dentro do
 * prazo, o primeiro claim vence; [close] (destruição pedida por
 * qualquer thread) fecha o portão na hora.
 */
class BrowserPopupCaptureGate(
    createdAtMs: Long,
    timeoutMs: Long = BROWSER_POPUP_CAPTURE_TIMEOUT_MS
) {
    private val deadlineMs = createdAtMs + timeoutMs
    private var claimed = false
    private var closed = false

    @Synchronized
    fun tryClaim(nowMs: Long): Boolean {
        if (claimed || closed || nowMs >= deadlineMs) return false
        claimed = true
        return true
    }

    @Synchronized
    fun close() {
        closed = true
    }
}

/**
 * Limitador de popups vivos: página que dispara `window.open` em rajada
 * não cria WebView sem fim. Thread-safe (callback pode vir de qualquer
 * thread do WebView); quem adquire libera ao destruir a captura.
 */
class BrowserPopupLimiter(
    private val maxLive: Int = BROWSER_MAX_LIVE_POPUPS
) {
    private var live = 0

    @Synchronized
    fun tryAcquire(): Boolean {
        if (live >= maxLive) return false
        live++
        return true
    }

    @Synchronized
    fun release() {
        if (live > 0) live--
    }

    @Synchronized
    fun liveCount(): Int = live
}

/** O que fazer com um download pedido pelo WebView (attachment). */
enum class BrowserDownloadDisposition {
    /** Clique legítimo claro: folha de download direto (com probe). */
    OPEN_SHEET,

    /** Confirmação antes da folha e antes de qualquer probe/rede. */
    PEND_CONFIRMATION,

    /** Barrado pela política: conta como bloqueado e descarta. */
    BLOCK
}

/**
 * Decide um download attachment.
 *
 * - Popup ([fromPopup]): MESMA política de navegação de popup
 *   ([decideBrowserNavigation] + [browserPopupDisposition]) — popup
 *   cross-host confirma, popunder conhecido barra, popup de guia de
 *   fundo vira pendência. Download de popup nunca pula a decisão que a
 *   navegação do popup teria sofrido.
 * - Fora de popup: só abre a folha direto o download mesmo-site com
 *   gesto recente do usuário ([recentUserGesture], cadeia de navegação
 *   de [BROWSER_USER_NAV_CHAIN_MS]) e guia dona visível — o clique
 *   legítimo em "Baixar" no próprio site. Sem gesto (iframe/anúncio
 *   automático), cross-host (o popunder usa o clique em "Download" como
 *   gesto), rede popunder/anúncio conhecida ou guia de fundo/oculta:
 *   confirmação primeiro, nomeando host e arquivo.
 *
 * O DownloadListener do WebView não informa gesto: [recentUserGesture]
 * é a melhor evidência disponível (navegação recente iniciada pelo
 * usuário). Download mesmo-site disparado por JS muito depois do clique
 * pede uma confirmação a mais — nunca quebra, só pergunta.
 */
fun browserDownloadDisposition(
    pageUrl: String,
    downloadUrl: String,
    recentUserGesture: Boolean,
    fromPopup: Boolean,
    ownerPageVisible: Boolean,
    snapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly()
): BrowserDownloadDisposition {
    if (!isHttpUrl(downloadUrl)) return BrowserDownloadDisposition.BLOCK
    if (fromPopup) {
        val decision = decideBrowserNavigation(
            currentPageUrl = pageUrl,
            targetUrl = downloadUrl,
            isForMainFrame = true,
            hasGesture = recentUserGesture,
            isRedirect = false,
            isPopup = true,
            snapshot = snapshot
        )
        return when (browserPopupDisposition(decision, ownerPageVisible)) {
            BrowserPopupDisposition.OPEN_NEW_TAB ->
                BrowserDownloadDisposition.OPEN_SHEET
            BrowserPopupDisposition.PEND_CONFIRMATION,
            BrowserPopupDisposition.PEND_EXTERNAL ->
                BrowserDownloadDisposition.PEND_CONFIRMATION
            BrowserPopupDisposition.BLOCK ->
                BrowserDownloadDisposition.BLOCK
        }
    }
    val pageHost = hostFromUrl(pageUrl)
    val downloadHost = hostFromUrl(downloadUrl)
        ?: return BrowserDownloadDisposition.BLOCK
    val suspicious = isKnownPopunderHost(downloadHost) ||
        isAdOrTrackerHost(downloadUrl, snapshot, pageHost) ||
        // Downgrade/público->local nunca abre folha direto: o probe
        // falaria com a LAN ou sem criptografia sem o usuário ver.
        (schemeFromUrl(pageUrl) == "https" &&
            schemeFromUrl(downloadUrl) == "http") ||
        (pageHost != null && !isLocalOrPrivateHost(pageHost) &&
            isLocalOrPrivateHost(downloadHost))
    val sameSite = isSameSiteHost(downloadHost, pageHost)
    return if (sameSite && recentUserGesture && ownerPageVisible &&
        !suspicious
    ) {
        BrowserDownloadDisposition.OPEN_SHEET
    } else {
        BrowserDownloadDisposition.PEND_CONFIRMATION
    }
}

/** Destino final de um popup já capturado (URL conhecida, sem rede). */
enum class BrowserPopupOutcome {
    /** Arquivo mesmo-site com gesto: folha de download direto, sem guia. */
    DOWNLOAD_SHEET,

    /** Arquivo que pede confirmação: UMA confirmação de download. */
    DOWNLOAD_CONFIRMATION,

    /** Página mesmo-site com gesto e dona visível: guia nova agora. */
    NEW_TAB,

    /** Página cross-host ou de guia de fundo: confirmação de popup. */
    POPUP_CONFIRMATION,

    /** App externo: confirmação externa. */
    EXTERNAL_CONFIRMATION,

    /** Barrado pela política: conta e descarta. */
    BLOCK
}

/**
 * Rota de um popup capturado. URL baixável (extensão conhecida) é
 * DOWNLOAD, não navegação: vai pra decisão de download de popup
 * ([browserDownloadDisposition] com fromPopup) em vez de abrir guia nova
 * vazia que dispararia o DownloadListener lá dentro e pediria uma
 * SEGUNDA confirmação (popup cross-host de arquivo confirmava duas
 * vezes: diálogo do popup + diálogo do download na guia nova). Página
 * sem extensão segue a política de navegação de popup; se ela virar
 * attachment na guia nova, o gesto/decisão propagados pra guia (carimbo
 * de navegação do usuário) evitam a confirmação redundante.
 */
fun browserPopupOutcome(
    pageUrl: String,
    popupUrl: String,
    hasGesture: Boolean,
    ownerPageVisible: Boolean,
    snapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly()
): BrowserPopupOutcome {
    if (isDownloadableUrl(popupUrl)) {
        return when (
            browserDownloadDisposition(
                pageUrl = pageUrl,
                downloadUrl = popupUrl,
                recentUserGesture = hasGesture,
                fromPopup = true,
                ownerPageVisible = ownerPageVisible,
                snapshot = snapshot
            )
        ) {
            BrowserDownloadDisposition.OPEN_SHEET ->
                BrowserPopupOutcome.DOWNLOAD_SHEET
            BrowserDownloadDisposition.PEND_CONFIRMATION ->
                BrowserPopupOutcome.DOWNLOAD_CONFIRMATION
            BrowserDownloadDisposition.BLOCK ->
                BrowserPopupOutcome.BLOCK
        }
    }
    val decision = decideBrowserNavigation(
        currentPageUrl = pageUrl,
        targetUrl = popupUrl,
        isForMainFrame = true,
        hasGesture = hasGesture,
        isRedirect = false,
        isPopup = true,
        snapshot = snapshot
    )
    return when (browserPopupDisposition(decision, ownerPageVisible)) {
        BrowserPopupDisposition.OPEN_NEW_TAB ->
            BrowserPopupOutcome.NEW_TAB
        BrowserPopupDisposition.PEND_CONFIRMATION ->
            BrowserPopupOutcome.POPUP_CONFIRMATION
        BrowserPopupDisposition.PEND_EXTERNAL ->
            BrowserPopupOutcome.EXTERNAL_CONFIRMATION
        BrowserPopupDisposition.BLOCK ->
            BrowserPopupOutcome.BLOCK
    }
}

/** Tipo de pendência aguardando decisão do usuário numa guia. */
enum class BrowserPendingKind {
    CROSS_HOST,
    EXTERNAL,
    DOWNLOAD
}

/**
 * Um pendente por vez: entre os tipos com pendência na guia ativa, o que
 * chegou primeiro ([crossHostOldestAtMs] etc. = timestamp monotônico do
 * mais antigo de cada fila, null = fila vazia) é o da frente; os outros
 * esperam — nada de três diálogos empilhados. Empate resolve na ordem
 * troca de site > app externo > download (determinístico).
 */
fun frontBrowserPendingKind(
    crossHostOldestAtMs: Long?,
    externalOldestAtMs: Long?,
    downloadOldestAtMs: Long?
): BrowserPendingKind? {
    val candidates = listOfNotNull(
        crossHostOldestAtMs?.let { BrowserPendingKind.CROSS_HOST to it },
        externalOldestAtMs?.let { BrowserPendingKind.EXTERNAL to it },
        downloadOldestAtMs?.let { BrowserPendingKind.DOWNLOAD to it }
    )
    // minByOrNull mantém o primeiro em empate: ordem da lista é o desempate.
    return candidates.minByOrNull { it.second }?.first
}

/** Pendência vencida: esperou além do TTL (relógio monotônico). */
fun isBrowserPendingExpired(
    enqueuedAtMs: Long,
    nowMs: Long,
    ttlMs: Long = BROWSER_PENDING_TTL_MS
): Boolean = enqueuedAtMs <= 0L || nowMs - enqueuedAtMs >= ttlMs

/**
 * Remove pendências vencidas. [keep] protege a que está exibida agora:
 * TTL derruba quem espera na fila, não o diálogo/folha na frente do
 * usuário (ele decide ou fecha; a fila atrás continua vencendo).
 */
fun <T> pruneExpiredBrowserPendings(
    pendings: List<T>,
    nowMs: Long,
    enqueuedAtMs: (T) -> Long,
    ttlMs: Long = BROWSER_PENDING_TTL_MS,
    keep: (T) -> Boolean = { false }
): List<T> = pendings.filter {
    keep(it) || !isBrowserPendingExpired(enqueuedAtMs(it), nowMs, ttlMs)
}

/**
 * Cabe mais uma pendência de [tabId] nesta fila (já podada de vencidas)?
 * Teto por guia E global: anúncio em rajada numa guia não lota a fila
 * das outras nem cresce sem fim.
 */
fun <T> canEnqueueBrowserPending(
    pendings: List<T>,
    tabId: String,
    tabIdOf: (T) -> String,
    perTabCap: Int = BROWSER_MAX_PENDING_PER_TAB,
    totalCap: Int = BROWSER_MAX_PENDING_TOTAL
): Boolean {
    if (pendings.size >= totalCap) return false
    return pendings.count { tabIdOf(it) == tabId } < perTabCap
}

/** O que fazer ao enfileirar um download pendente. */
enum class BrowserPendingEnqueueAction {
    /** Entra no fim da fila. */
    ENQUEUE,

    /** Já estava na fila: mantém como está (nunca rebaixa). */
    DEDUPE_KEEP,

    /** Já esperava confirmação e a ação explícita confirma no lugar. */
    DEDUPE_UPGRADE,

    /** Fila cheia de automáticos: despeja o mais antigo e entra. */
    EVICT_AND_ENQUEUE,

    /** Sem vaga: recusa (quem chamou avisa ou conta como bloqueado). */
    REFUSE
}

/** Decisão de enqueue; [index] = alvo do dedupe/despejo, quando houver. */
data class BrowserPendingEnqueueDecision(
    val action: BrowserPendingEnqueueAction,
    val index: Int? = null
)

/**
 * Decide o enqueue de um download pendente (fila já podada de vencidas).
 *
 * - Mesma guia+URL já na fila: dedupe. Ação explícita do usuário
 *   ([incomingNeedsConfirmation] = false) sobre automático que esperava
 *   confirmação confirma no lugar (upgrade); o inverso nunca rebaixa um
 *   já confirmado pra confirmação.
 * - Com vaga (teto por guia E global): entra.
 * - Fila cheia: automático novo é recusado — anúncio em rajada não
 *   despeja ninguém. Ação explícita do usuário NÃO é recusada por fila
 *   cheia de automáticos: despeja o [needsConfirmationOf] mais antigo
 *   que libera a vaga que falta (se o teto da guia estourou, só despejo
 *   na mesma guia libera; se só o global, o mais antigo de qualquer
 *   guia). [keep] protege a pendência exibida na frente: ela nunca é
 *   despejada debaixo do usuário. Sem automático despejável (fila só de
 *   explícitos), recusa como antes.
 */
fun <T> browserPendingDownloadEnqueueDecision(
    pendings: List<T>,
    tabId: String,
    url: String,
    incomingNeedsConfirmation: Boolean,
    tabIdOf: (T) -> String,
    urlOf: (T) -> String,
    needsConfirmationOf: (T) -> Boolean,
    enqueuedAtMsOf: (T) -> Long,
    perTabCap: Int = BROWSER_MAX_PENDING_PER_TAB,
    totalCap: Int = BROWSER_MAX_PENDING_TOTAL,
    keep: (T) -> Boolean = { false }
): BrowserPendingEnqueueDecision {
    val existingIndex = pendings.indexOfFirst {
        tabIdOf(it) == tabId && urlOf(it) == url
    }
    if (existingIndex >= 0) {
        val upgrade = needsConfirmationOf(pendings[existingIndex]) &&
            !incomingNeedsConfirmation
        return BrowserPendingEnqueueDecision(
            if (upgrade) {
                BrowserPendingEnqueueAction.DEDUPE_UPGRADE
            } else {
                BrowserPendingEnqueueAction.DEDUPE_KEEP
            },
            existingIndex
        )
    }
    if (canEnqueueBrowserPending(pendings, tabId, tabIdOf, perTabCap, totalCap)) {
        return BrowserPendingEnqueueDecision(
            BrowserPendingEnqueueAction.ENQUEUE
        )
    }
    if (incomingNeedsConfirmation) {
        return BrowserPendingEnqueueDecision(
            BrowserPendingEnqueueAction.REFUSE
        )
    }
    val perTabFull = pendings.count { tabIdOf(it) == tabId } >= perTabCap
    val evictIndex = pendings.indices
        .filter { index ->
            val pending = pendings[index]
            needsConfirmationOf(pending) && !keep(pending) &&
                (!perTabFull || tabIdOf(pending) == tabId)
        }
        // Mais antigo; empate mantém o primeiro da fila (minBy estável).
        .minByOrNull { enqueuedAtMsOf(pendings[it]) }
    return if (evictIndex != null) {
        BrowserPendingEnqueueDecision(
            BrowserPendingEnqueueAction.EVICT_AND_ENQUEUE,
            evictIndex
        )
    } else {
        BrowserPendingEnqueueDecision(BrowserPendingEnqueueAction.REFUSE)
    }
}

/** Contagem de pendências por guia (badge na grade de guias). */
fun browserPendingCountsByTab(
    vararg tabIdLists: List<String>
): Map<String, Int> {
    val counts = LinkedHashMap<String, Int>()
    for (list in tabIdLists) {
        for (tabId in list) {
            counts[tabId] = (counts[tabId] ?: 0) + 1
        }
    }
    return counts
}
