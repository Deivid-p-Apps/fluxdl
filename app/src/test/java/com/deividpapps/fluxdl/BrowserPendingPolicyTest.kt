package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BROWSER_MAX_LIVE_POPUPS
import com.deividpapps.fluxdl.data.BROWSER_PENDING_TTL_MS
import com.deividpapps.fluxdl.data.BROWSER_POPUP_CAPTURE_TIMEOUT_MS
import com.deividpapps.fluxdl.data.BROWSER_USER_NAV_CHAIN_MS
import com.deividpapps.fluxdl.data.BrowserDownloadDisposition
import com.deividpapps.fluxdl.data.BrowserPageSnapshot
import com.deividpapps.fluxdl.data.BrowserPendingEnqueueAction
import com.deividpapps.fluxdl.data.BrowserPendingKind
import com.deividpapps.fluxdl.data.BrowserPopupCaptureGate
import com.deividpapps.fluxdl.data.BrowserPopupLimiter
import com.deividpapps.fluxdl.data.BrowserPopupOutcome
import com.deividpapps.fluxdl.data.browserDownloadDisposition
import com.deividpapps.fluxdl.data.browserPendingCountsByTab
import com.deividpapps.fluxdl.data.browserPendingDownloadEnqueueDecision
import com.deividpapps.fluxdl.data.browserPopupOutcome
import com.deividpapps.fluxdl.data.canEnqueueBrowserPending
import com.deividpapps.fluxdl.data.frontBrowserPendingKind
import com.deividpapps.fluxdl.data.isBrowserPendingExpired
import com.deividpapps.fluxdl.data.isBrowserUserNavChainActive
import com.deividpapps.fluxdl.data.pruneExpiredBrowserPendings
import com.deividpapps.fluxdl.data.shouldStampUserNavigation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPendingPolicyTest {

    private fun disposition(
        pageUrl: String = "https://example.com/pagina",
        downloadUrl: String,
        gesture: Boolean = true,
        fromPopup: Boolean = false,
        ownerVisible: Boolean = true
    ) = browserDownloadDisposition(
        pageUrl = pageUrl,
        downloadUrl = downloadUrl,
        recentUserGesture = gesture,
        fromPopup = fromPopup,
        ownerPageVisible = ownerVisible
    )

    @Test
    fun legitimateSameSiteClickOpensSheetDirectly() {
        // Clique em Baixar no próprio site (e subdomínio dele): folha
        // direto, sem confirmação extra — download legítimo não regride.
        assertEquals(
            BrowserDownloadDisposition.OPEN_SHEET,
            disposition(downloadUrl = "https://example.com/arquivo.zip")
        )
        assertEquals(
            BrowserDownloadDisposition.OPEN_SHEET,
            disposition(downloadUrl = "https://cdn.example.com/arquivo.zip")
        )
    }

    @Test
    fun automaticSameSiteWithoutGestureConfirmsFirst() {
        // Attachment automático (iframe/anúncio) sem gesto: confirmação
        // antes da folha/probe, mesmo sendo do mesmo site.
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                downloadUrl = "https://example.com/arquivo.zip",
                gesture = false
            )
        )
        // Guia de fundo/oculta nunca abre folha sozinha.
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                downloadUrl = "https://example.com/arquivo.zip",
                ownerVisible = false
            )
        )
    }

    @Test
    fun crossHostConfirmsEvenWithGesture() {
        // O clique em "Download" é o gesto que o popunder usa: cross-host
        // confirma nomeando o destino, mesmo com gesto recente.
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(downloadUrl = "https://cdn.outro-site.com/arquivo.zip")
        )
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                downloadUrl = "https://cdn.outro-site.com/arquivo.zip",
                gesture = false
            )
        )
    }

    @Test
    fun downgradeAndLocalDownloadsConfirmFirst() {
        // Mesmo site mas https->http: confirma antes do probe.
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(downloadUrl = "http://example.com/arquivo.zip")
        )
        // Público -> rede local confirma mesmo com gesto.
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(downloadUrl = "http://192.168.0.10/arquivo.zip")
        )
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(downloadUrl = "http://2130706433/arquivo.zip")
        )
        // Popup downgrade mesmo site confirma (não abre folha direto).
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                downloadUrl = "http://example.com/arquivo.zip",
                fromPopup = true
            )
        )
        assertEquals(
            BrowserPopupOutcome.POPUP_CONFIRMATION,
            browserPopupOutcome(
                pageUrl = "https://example.com/pagina",
                popupUrl = "http://example.com/outra",
                hasGesture = true,
                ownerPageVisible = true
            )
        )
    }

    @Test
    fun popunderAndAdDownloadsConfirmFirst() {
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(downloadUrl = "https://popads.net/arquivo.zip")
        )
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                downloadUrl = "https://ads.doubleclick.net/arquivo.zip"
            )
        )
        // Página no próprio domínio popunder também não pula a confirmação.
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                pageUrl = "https://popads.net/pagina",
                downloadUrl = "https://popads.net/arquivo.zip"
            )
        )
    }

    @Test
    fun popupDownloadFollowsPopupPolicy() {
        // Popup mesmo-site com gesto e dona visível: mesma decisão da
        // navegação do popup (abre), aqui vira folha direto.
        assertEquals(
            BrowserDownloadDisposition.OPEN_SHEET,
            disposition(
                downloadUrl = "https://example.com/arquivo.zip",
                fromPopup = true
            )
        )
        // Popup cross-host confirma; de guia de fundo vira pendência.
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                downloadUrl = "https://outro-site.com/arquivo.zip",
                fromPopup = true
            )
        )
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                downloadUrl = "https://example.com/arquivo.zip",
                fromPopup = true,
                ownerVisible = false
            )
        )
        // Popunder conhecido: barrado, como a navegação. (Popup SEM
        // gesto nem chega aqui: onCreateWindow barra antes de criar a
        // WebView de captura, então fromPopup sempre traz gesto — sem
        // teste de disposição inalcançável.)
        assertEquals(
            BrowserDownloadDisposition.BLOCK,
            disposition(
                downloadUrl = "https://popads.net/arquivo.zip",
                fromPopup = true
            )
        )
    }

    private fun popupOutcome(
        pageUrl: String = "https://example.com/pagina",
        popupUrl: String,
        gesture: Boolean = true,
        ownerVisible: Boolean = true
    ) = browserPopupOutcome(
        pageUrl = pageUrl,
        popupUrl = popupUrl,
        hasGesture = gesture,
        ownerPageVisible = ownerVisible
    )

    @Test
    fun popupFileRoutesToDownloadNotEmptyTab() {
        // Arquivo mesmo-site com gesto: folha direto, SEM guia nova vazia.
        assertEquals(
            BrowserPopupOutcome.DOWNLOAD_SHEET,
            popupOutcome(popupUrl = "https://example.com/arquivo.zip")
        )
        assertEquals(
            BrowserPopupOutcome.DOWNLOAD_SHEET,
            popupOutcome(popupUrl = "https://cdn.example.com/video.mp4?x=1")
        )
        // Arquivo cross-host: UMA confirmação, a de download (nomeando
        // host e arquivo) — nunca diálogo do popup + diálogo do download
        // na guia nova.
        assertEquals(
            BrowserPopupOutcome.DOWNLOAD_CONFIRMATION,
            popupOutcome(popupUrl = "https://cdn.outro-site.com/arquivo.zip")
        )
        // Arquivo de guia de fundo/oculta também confirma (uma vez).
        assertEquals(
            BrowserPopupOutcome.DOWNLOAD_CONFIRMATION,
            popupOutcome(
                popupUrl = "https://example.com/arquivo.zip",
                ownerVisible = false
            )
        )
        // Arquivo de popunder conhecido: barrado, sem guia nem folha.
        assertEquals(
            BrowserPopupOutcome.BLOCK,
            popupOutcome(popupUrl = "https://popads.net/arquivo.zip")
        )
    }

    @Test
    fun popupPageRoutesToTabOrPopupConfirmation() {
        // Página mesmo-site com gesto e dona visível: guia nova (com o
        // gesto propagado pra ela — attachment sem extensão lá dentro
        // abre a folha sem reconfirmar, ver disposição abaixo).
        assertEquals(
            BrowserPopupOutcome.NEW_TAB,
            popupOutcome(popupUrl = "https://example.com/outra-pagina")
        )
        // Sem extensão não é baixável pela URL: segue navegação de popup.
        assertEquals(
            BrowserPopupOutcome.POPUP_CONFIRMATION,
            popupOutcome(popupUrl = "https://outro-site.com/download?id=42")
        )
        assertEquals(
            BrowserPopupOutcome.POPUP_CONFIRMATION,
            popupOutcome(
                popupUrl = "https://example.com/outra-pagina",
                ownerVisible = false
            )
        )
        // App externo e esquema barrado não viram download nem guia.
        assertEquals(
            BrowserPopupOutcome.EXTERNAL_CONFIRMATION,
            popupOutcome(popupUrl = "tel:+5511999999999")
        )
        assertEquals(
            BrowserPopupOutcome.BLOCK,
            popupOutcome(popupUrl = "javascript:alert(1)")
        )
        // Attachment sem extensão na guia nova semeada (página = URL do
        // popup confirmado, gesto propagado, guia visível): folha direto,
        // sem segunda confirmação.
        assertEquals(
            BrowserDownloadDisposition.OPEN_SHEET,
            disposition(
                pageUrl = "https://outro-site.com/download?id=42",
                downloadUrl = "https://outro-site.com/download?id=42",
                gesture = true,
                fromPopup = false,
                ownerVisible = true
            )
        )
    }

    @Test
    fun seededTabAttachmentWithoutPageStartedDoesNotReconfirm() {
        // Fluxo real do popup cross-host confirmado: newTab semeia a
        // decisão, a factory abre a geração carregando a mesma URL e
        // o attachment sem extensão dispara SEM onPageStarted. A
        // disposição julga com o pageUrl que o snapshot da geração
        // realmente entrega (não um literal solto): mesmo host +
        // gesto propagado + guia visível = folha direto, sem segunda
        // confirmação. Se a semente morrer no beginGeneration,
        // pageUrl volta "" e isto vira PEND_CONFIRMATION.
        val decided = "https://outro-site.com/download?id=42"
        val generation = BrowserPageSnapshot()
            .seeded(decided)
            .reopened(decided)
        assertEquals(decided, generation.url)
        assertEquals(
            BrowserDownloadDisposition.OPEN_SHEET,
            disposition(
                pageUrl = generation.url,
                downloadUrl = decided,
                gesture = true,
                fromPopup = false,
                ownerVisible = true
            )
        )
        // Sem a semente (guia comum na mesma URL), o mesmo attachment
        // confirma: a propagação é só da guia com decisão tomada.
        val plain = BrowserPageSnapshot().reopened(decided)
        assertEquals(
            BrowserDownloadDisposition.PEND_CONFIRMATION,
            disposition(
                pageUrl = plain.url,
                downloadUrl = decided,
                gesture = true,
                fromPopup = false,
                ownerVisible = true
            )
        )
    }

    @Test
    fun redirectDoesNotRenewUserGestureChain() {
        // Só gesto real no frame principal carimba a cadeia.
        assertTrue(
            shouldStampUserNavigation(
                isForMainFrame = true, hasGesture = true,
                isRedirect = false,
                targetUrl = "https://example.com/pagina"
            )
        )
        // Redirect NUNCA carimba — nem com hasGesture herdado do clique.
        assertFalse(
            shouldStampUserNavigation(
                isForMainFrame = true, hasGesture = true,
                isRedirect = true,
                targetUrl = "https://example.com/redirecionado"
            )
        )
        assertFalse(
            shouldStampUserNavigation(
                isForMainFrame = false, hasGesture = true,
                isRedirect = false,
                targetUrl = "https://example.com/iframe"
            )
        )
        assertFalse(
            shouldStampUserNavigation(
                isForMainFrame = true, hasGesture = false,
                isRedirect = false,
                targetUrl = "https://example.com/pagina"
            )
        )
        // Idade conta do gesto original: redirect a cada <8s não mantém
        // o gesto vivo — passado o teto, a cadeia morre e attachment
        // automático volta a confirmar.
        val gestureAt = 1_000_000L
        assertTrue(
            isBrowserUserNavChainActive(
                gestureAt, gestureAt + BROWSER_USER_NAV_CHAIN_MS
            )
        )
        assertFalse(
            isBrowserUserNavChainActive(
                gestureAt, gestureAt + BROWSER_USER_NAV_CHAIN_MS + 1
            )
        )
        assertFalse(isBrowserUserNavChainActive(0L, gestureAt))
    }

    @Test
    fun nonHttpDownloadIsBlocked() {
        assertEquals(
            BrowserDownloadDisposition.BLOCK,
            disposition(downloadUrl = "blob:https://example.com/123")
        )
        assertEquals(
            BrowserDownloadDisposition.BLOCK,
            disposition(downloadUrl = "intent://arquivo#Intent;end")
        )
    }

    @Test
    fun popupLimiterCapsLivePopups() {
        val limiter = BrowserPopupLimiter(maxLive = 2)
        assertTrue(limiter.tryAcquire())
        assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
        assertEquals(2, limiter.liveCount())
        limiter.release()
        assertTrue(limiter.tryAcquire())
        limiter.release()
        limiter.release()
        // Liberar além do adquirido não negativiza nem libera vaga falsa.
        limiter.release()
        assertEquals(0, limiter.liveCount())
        assertTrue(BROWSER_MAX_LIVE_POPUPS in 1..5)
    }

    @Test
    fun popupCaptureClaimWithinDeadlineSucceedsOnce() {
        // Captura legítima dentro do prazo não regride: primeiro claim
        // vence (inclusive no último ms), o segundo perde.
        val createdAt = 1_000_000L
        val gate = BrowserPopupCaptureGate(createdAt)
        assertTrue(gate.tryClaim(createdAt))
        assertFalse(gate.tryClaim(createdAt + 1))
        val lastMs = BrowserPopupCaptureGate(createdAt)
        assertTrue(
            lastMs.tryClaim(
                createdAt + BROWSER_POPUP_CAPTURE_TIMEOUT_MS - 1
            )
        )
    }

    @Test
    fun popupCaptureClaimAfterDeadlineRejectedWithoutTimeoutRunning() {
        // Race claim×timeout sob stall da main: o runnable de timeout
        // está enfileirado mas NÃO executou (close nunca chamado) e o
        // intercept em thread de fundo chega depois do prazo. O
        // deadline carimbado na criação rejeita sozinho — nenhuma
        // decisão é postada atrás do timeout com gesto velho.
        val createdAt = 1_000_000L
        val gate = BrowserPopupCaptureGate(createdAt)
        assertFalse(
            gate.tryClaim(createdAt + BROWSER_POPUP_CAPTURE_TIMEOUT_MS)
        )
        assertFalse(
            gate.tryClaim(
                createdAt + BROWSER_POPUP_CAPTURE_TIMEOUT_MS + 60_000L
            )
        )
    }

    @Test
    fun popupCaptureClaimAfterCloseRejectedWithinDeadline() {
        // Destruição pedida (timeout/falha/entrega) fecha o portão na
        // hora, mesmo ainda dentro do prazo.
        val createdAt = 1_000_000L
        val gate = BrowserPopupCaptureGate(createdAt)
        gate.close()
        assertFalse(gate.tryClaim(createdAt + 1))
    }

    @Test
    fun frontPendingIsOldestOneAtATime() {
        assertNull(frontBrowserPendingKind(null, null, null))
        // Quem chegou primeiro é o da frente; os outros esperam.
        assertEquals(
            BrowserPendingKind.DOWNLOAD,
            frontBrowserPendingKind(
                crossHostOldestAtMs = 300L,
                externalOldestAtMs = 200L,
                downloadOldestAtMs = 100L
            )
        )
        assertEquals(
            BrowserPendingKind.EXTERNAL,
            frontBrowserPendingKind(
                crossHostOldestAtMs = null,
                externalOldestAtMs = 50L,
                downloadOldestAtMs = 100L
            )
        )
        // Empate determinístico: troca de site > externo > download.
        assertEquals(
            BrowserPendingKind.CROSS_HOST,
            frontBrowserPendingKind(100L, 100L, 100L)
        )
        assertEquals(
            BrowserPendingKind.EXTERNAL,
            frontBrowserPendingKind(null, 100L, 100L)
        )
    }

    private data class FakePending(
        val tabId: String,
        val atMs: Long,
        val url: String = "",
        val needsConfirmation: Boolean = false
    )

    @Test
    fun pendingExpiresAfterTtlAndPruneKeepsFront() {
        val start = 1_000_000L
        assertFalse(
            isBrowserPendingExpired(start, start + BROWSER_PENDING_TTL_MS - 1)
        )
        assertTrue(
            isBrowserPendingExpired(start, start + BROWSER_PENDING_TTL_MS)
        )
        val front = FakePending("a", start)
        val waiting = FakePending("a", start)
        val fresh = FakePending("b", start + BROWSER_PENDING_TTL_MS)
        val pruned = pruneExpiredBrowserPendings(
            listOf(front, waiting, fresh),
            nowMs = start + BROWSER_PENDING_TTL_MS,
            enqueuedAtMs = { it.atMs }
        ) { it === front }
        // A exibida sobrevive ao TTL; a que esperava vencida sai.
        assertEquals(listOf(front, fresh), pruned)
    }

    @Test
    fun pendingQueueCapsPerTabAndGlobal() {
        val queue = listOf(
            FakePending("a", 1L), FakePending("a", 2L),
            FakePending("b", 3L)
        )
        assertFalse(
            canEnqueueBrowserPending(queue, "a", { it.tabId },
                perTabCap = 2, totalCap = 10)
        )
        assertTrue(
            canEnqueueBrowserPending(queue, "b", { it.tabId },
                perTabCap = 2, totalCap = 10)
        )
        assertFalse(
            canEnqueueBrowserPending(queue, "c", { it.tabId },
                perTabCap = 2, totalCap = 3)
        )
    }

    private fun enqueueDecision(
        pendings: List<FakePending>,
        tabId: String = "a",
        url: String = "https://example.com/novo.zip",
        incomingNeedsConfirmation: Boolean = false,
        perTabCap: Int = 2,
        totalCap: Int = 3,
        keep: (FakePending) -> Boolean = { false }
    ) = browserPendingDownloadEnqueueDecision(
        pendings = pendings,
        tabId = tabId,
        url = url,
        incomingNeedsConfirmation = incomingNeedsConfirmation,
        tabIdOf = { it.tabId },
        urlOf = { it.url },
        needsConfirmationOf = { it.needsConfirmation },
        enqueuedAtMsOf = { it.atMs },
        perTabCap = perTabCap,
        totalCap = totalCap,
        keep = keep
    )

    @Test
    fun dedupeUpgradeConfirmsWaitingAutomaticInPlace() {
        val waiting = listOf(
            FakePending(
                "a", 1L, "https://example.com/arquivo.zip",
                needsConfirmation = true
            )
        )
        // Ação explícita sobre URL que esperava confirmação: upgrade no
        // lugar (folha direto), mesmo com a fila no teto.
        val upgrade = enqueueDecision(
            waiting,
            url = "https://example.com/arquivo.zip",
            incomingNeedsConfirmation = false,
            perTabCap = 1, totalCap = 1
        )
        assertEquals(
            BrowserPendingEnqueueAction.DEDUPE_UPGRADE, upgrade.action
        )
        assertEquals(0, upgrade.index)
        // Automático repetido mantém; automático sobre já confirmado
        // nunca rebaixa pra confirmação.
        assertEquals(
            BrowserPendingEnqueueAction.DEDUPE_KEEP,
            enqueueDecision(
                waiting,
                url = "https://example.com/arquivo.zip",
                incomingNeedsConfirmation = true
            ).action
        )
        val confirmed = listOf(
            FakePending("a", 1L, "https://example.com/arquivo.zip")
        )
        assertEquals(
            BrowserPendingEnqueueAction.DEDUPE_KEEP,
            enqueueDecision(
                confirmed,
                url = "https://example.com/arquivo.zip",
                incomingNeedsConfirmation = true
            ).action
        )
        // Mesma URL em outra guia não é dedupe.
        assertEquals(
            BrowserPendingEnqueueAction.ENQUEUE,
            enqueueDecision(
                waiting, tabId = "b",
                url = "https://example.com/arquivo.zip"
            ).action
        )
    }

    @Test
    fun explicitActionEvictsOldestAutomaticFromFullQueue() {
        // Fila global cheia de automáticos: ação explícita despeja o
        // mais antigo em vez de ser recusada.
        val full = listOf(
            FakePending("a", 30L, "u1", needsConfirmation = true),
            FakePending("b", 10L, "u2", needsConfirmation = true),
            FakePending("b", 20L, "u3", needsConfirmation = true)
        )
        val evict = enqueueDecision(full, tabId = "c")
        assertEquals(
            BrowserPendingEnqueueAction.EVICT_AND_ENQUEUE, evict.action
        )
        assertEquals(1, evict.index)
        // Automático novo nunca despeja ninguém: recusa.
        assertEquals(
            BrowserPendingEnqueueAction.REFUSE,
            enqueueDecision(
                full, tabId = "c", incomingNeedsConfirmation = true
            ).action
        )
        // A exibida na frente (keep) não é despejada: sai a próxima.
        val front = full[1]
        val evictNext = enqueueDecision(full, tabId = "c") { it === front }
        assertEquals(
            BrowserPendingEnqueueAction.EVICT_AND_ENQUEUE,
            evictNext.action
        )
        assertEquals(2, evictNext.index)
    }

    @Test
    fun evictionRespectsPerTabCapAndExplicitQueue() {
        // Teto da guia estourou: só despejo na MESMA guia libera vaga;
        // automático de outra guia não resolve.
        val perTabFull = listOf(
            FakePending("a", 1L, "u1"),
            FakePending("a", 2L, "u2"),
            FakePending("b", 3L, "u3", needsConfirmation = true)
        )
        assertEquals(
            BrowserPendingEnqueueAction.REFUSE,
            enqueueDecision(perTabFull, tabId = "a").action
        )
        val sameTabAutomatic = listOf(
            FakePending("a", 5L, "u1", needsConfirmation = true),
            FakePending("a", 2L, "u2", needsConfirmation = true),
            FakePending("b", 3L, "u3", needsConfirmation = true)
        )
        val evict = enqueueDecision(sameTabAutomatic, tabId = "a")
        assertEquals(
            BrowserPendingEnqueueAction.EVICT_AND_ENQUEUE, evict.action
        )
        // Mais antigo DA GUIA (índice 1), não o global mais antigo dela
        // fora de ordem nem o de outra guia.
        assertEquals(1, evict.index)
        // Fila cheia só de explícitos: nada despejável, recusa.
        val explicitFull = listOf(
            FakePending("a", 1L, "u1"),
            FakePending("b", 2L, "u2"),
            FakePending("b", 3L, "u3")
        )
        assertEquals(
            BrowserPendingEnqueueAction.REFUSE,
            enqueueDecision(explicitFull, tabId = "c").action
        )
    }

    @Test
    fun pendingCountsByTabForBadge() {
        val counts = browserPendingCountsByTab(
            listOf("a", "b"),
            listOf("a"),
            emptyList(),
            listOf("c", "a")
        )
        assertEquals(mapOf("a" to 3, "b" to 1, "c" to 1), counts)
        assertTrue(browserPendingCountsByTab().isEmpty())
    }
}
