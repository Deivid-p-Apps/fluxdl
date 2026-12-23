package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BROWSER_MAX_TABS
import com.deividpapps.fluxdl.data.BrowserHistoryEntry
import com.deividpapps.fluxdl.data.BrowserTabState
import com.deividpapps.fluxdl.data.BrowserLiveSnapshot
import com.deividpapps.fluxdl.data.BrowserNavigationDecision
import com.deividpapps.fluxdl.data.BrowserPageSnapshot
import com.deividpapps.fluxdl.data.BrowserPopupDisposition
import com.deividpapps.fluxdl.data.BrowserTabsState
import com.deividpapps.fluxdl.data.browserPopupDisposition
import com.deividpapps.fluxdl.data.browserSuggestions
import com.deividpapps.fluxdl.data.closeBrowserTab
import com.deividpapps.fluxdl.data.decodeBrowserTabs
import com.deividpapps.fluxdl.data.encodeBrowserTabs
import com.deividpapps.fluxdl.data.filterBrowserTabs
import com.deividpapps.fluxdl.data.BROWSER_USER_NAV_CHAIN_MS
import com.deividpapps.fluxdl.data.openBrowserTab
import com.deividpapps.fluxdl.data.rememberClosedTabId
import com.deividpapps.fluxdl.data.showHomeAfterPageStarted
import com.deividpapps.fluxdl.data.selectBrowserTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabsTest {

    private fun tab(id: String, url: String = "") = BrowserTabState(
        id = id, url = url, showHome = url.isEmpty(),
        webViewCreated = url.isNotEmpty()
    )

    @Test
    fun openActivatesAndLimitBlocks() {
        var state = BrowserTabsState(listOf(tab("a")), "a")
        state = openBrowserTab(state, tab("b", "https://example.com/"))!!
        assertEquals("b", state.activeId)
        assertEquals(2, state.tabs.size)
        repeat(BROWSER_MAX_TABS - 2) { i ->
            state = openBrowserTab(state, tab("t$i"))!!
        }
        assertEquals(BROWSER_MAX_TABS, state.tabs.size)
        assertNull(openBrowserTab(state, tab("overflow")))
    }

    @Test
    fun closeActiveSelectsNeighborAndLastCreatesFresh() {
        val state = BrowserTabsState(
            listOf(tab("a"), tab("b"), tab("c")), activeId = "b"
        )
        val closed = closeBrowserTab(state, "b", tab("fresh"))
        assertEquals(listOf("a", "c"), closed.tabs.map { it.id })
        assertEquals("c", closed.activeId)
        val closedLast = closeBrowserTab(closed, "c", tab("fresh"))
        assertEquals("a", closedLast.activeId)
        val only = BrowserTabsState(listOf(tab("x")), "x")
        val fresh = closeBrowserTab(only, "x", tab("fresh"))
        assertEquals(listOf("fresh"), fresh.tabs.map { it.id })
        assertEquals("fresh", fresh.activeId)
    }

    @Test
    fun selectUnknownKeepsState() {
        val state = BrowserTabsState(listOf(tab("a"), tab("b")), "a")
        assertEquals("b", selectBrowserTab(state, "b").activeId)
        assertEquals("a", selectBrowserTab(state, "nope").activeId)
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val state = BrowserTabsState(
            listOf(
                tab("a", "https://example.com/path?q=1\t2").copy(
                    title = "Título | com\nquebra", desktopMode = true
                ),
                tab("b")
            ),
            activeId = "b"
        )
        val decoded = decodeBrowserTabs(encodeBrowserTabs(state))!!
        assertEquals("b", decoded.activeId)
        assertEquals(2, decoded.tabs.size)
        assertEquals("https://example.com/path?q=1\t2", decoded.tabs[0].url)
        assertEquals("Título | com\nquebra", decoded.tabs[0].title)
        assertTrue(decoded.tabs[0].desktopMode)
        // Ativa restaurada é a home (b): nenhuma WebView nasce.
        assertTrue(decoded.tabs.none { it.webViewCreated })
        assertNull(decodeBrowserTabs(""))
        assertNull(decodeBrowserTabs("lixo"))
    }

    @Test
    fun restoredActiveTabWithPageIsBornDisplayed() {
        // Regressão: ativa restaurada com página abria em branco.
        val state = BrowserTabsState(
            listOf(
                tab("a", "https://example.com/"),
                tab("b", "https://github.com/")
            ),
            activeId = "b"
        )
        val decoded = decodeBrowserTabs(encodeBrowserTabs(state))!!
        assertTrue(decoded.active.webViewCreated)
        assertTrue(!decoded.active.showHome)
        // Inativa continua preguiçosa até ser selecionada.
        assertTrue(!decoded.tabs.first { it.id == "a" }.webViewCreated)
    }

    @Test
    fun restoredHomeOverPageReturnsToPage() {
        val state = BrowserTabsState(
            listOf(tab("a", "https://example.com/").copy(showHome = true)),
            activeId = "a"
        )
        val decoded = decodeBrowserTabs(encodeBrowserTabs(state))!!
        assertTrue(decoded.active.showHome)
        assertTrue(decoded.active.homeReturnsToPage)
        assertTrue(!decoded.active.webViewCreated)
    }

    @Test
    fun filterTabsByTitleOrUrl() {
        val tabs = listOf(
            tab("a", "https://www.youtube.com/watch").copy(title = "Vídeo legal"),
            tab("b", "https://github.com/").copy(title = "GitHub")
        )
        assertEquals(listOf("a"), filterBrowserTabs(tabs, "vídeo").map { it.id })
        assertEquals(listOf("b"), filterBrowserTabs(tabs, "github").map { it.id })
        assertEquals(2, filterBrowserTabs(tabs, "").size)
        // Guia nova sem título: encontra pelo nome exibido ("Nova guia").
        val withBlank = tabs + tab("c")
        assertEquals(
            listOf("c"),
            filterBrowserTabs(withBlank, "nova guia", "Nova guia")
                .map { it.id }
        )
        assertEquals(
            listOf("c"),
            filterBrowserTabs(withBlank, "NOVA", "Nova guia").map { it.id }
        )
    }

    @Test
    fun suggestionsMergeHistoryAndShortcutsWithoutDup() {
        val history = listOf(
            BrowserHistoryEntry("https://www.google.com/", "Google", 2L),
            BrowserHistoryEntry("https://example.com/", "Example", 1L)
        )
        val shortcuts = listOf(
            "Google" to "https://www.google.com/",
            "GitHub" to "https://github.com/"
        )
        val google = browserSuggestions(history, shortcuts, "goo")
        assertEquals(1, google.size)
        assertEquals(false, google[0].isShortcut)
        val git = browserSuggestions(history, shortcuts, "git")
        assertEquals(1, git.size)
        assertTrue(git[0].isShortcut)
        val recent = browserSuggestions(history, shortcuts, "")
        assertEquals(2, recent.size)
    }

    @Test
    fun backgroundNavigationDoesNotKnockInternalHome() {
        // Home aberta, página atrás redireciona sozinha: home fica.
        assertTrue(
            showHomeAfterPageStarted(
                currentShowHome = true, isHttpUrl = true,
                lastUserNavAtMs = 0L, nowMs = 100_000L
            )
        )
        // Cadeia do usuário expirada também não derruba a home.
        assertTrue(
            showHomeAfterPageStarted(
                currentShowHome = true, isHttpUrl = true,
                lastUserNavAtMs = 1_000L,
                nowMs = 1_000L + BROWSER_USER_NAV_CHAIN_MS + 1L
            )
        )
        // Navegação do usuário (cadeia recente) sai da home pra página.
        assertFalse(
            showHomeAfterPageStarted(
                currentShowHome = true, isHttpUrl = true,
                lastUserNavAtMs = 1_000L, nowMs = 2_000L
            )
        )
        // Já na página: continua na página; não-http preserva o estado.
        assertFalse(
            showHomeAfterPageStarted(
                currentShowHome = false, isHttpUrl = true,
                lastUserNavAtMs = 0L, nowMs = 100_000L
            )
        )
        assertTrue(
            showHomeAfterPageStarted(
                currentShowHome = true, isHttpUrl = false,
                lastUserNavAtMs = 1_000L, nowMs = 2_000L
            )
        )
    }

    @Test
    fun closedTabIdsAreCappedOldestFirst() {
        val closed = linkedSetOf<String>()
        repeat(10) { rememberClosedTabId(closed, "tab-$it", cap = 4) }
        assertEquals(listOf("tab-6", "tab-7", "tab-8", "tab-9"), closed.toList())
        // Relembrar id existente renova a posição sem duplicar.
        rememberClosedTabId(closed, "tab-7", cap = 4)
        assertEquals(listOf("tab-6", "tab-8", "tab-9", "tab-7"), closed.toList())
    }

    @Test
    fun liveSnapshotPageVisibleOnlyForActiveShownTab() {
        val shown = BrowserLiveSnapshot(
            activeId = "tab-2", visible = true, activeShowHome = false
        )
        assertTrue(shown.isPageVisible("tab-2"))
        // Guia de fundo nunca é a página exibida (callback dela não manda
        // na barra/progresso/popup da ativa).
        assertFalse(shown.isPageVisible("tab-1"))
        // Navegador oculto atrás da Home do app: nada exibido.
        assertFalse(shown.copy(visible = false).isPageVisible("tab-2"))
        // Home interna cobrindo a página: página não está exibida.
        assertFalse(shown.copy(activeShowHome = true).isPageVisible("tab-2"))
    }

    @Test
    fun popupOnlyOpensNewTabWhenOwnerPageVisible() {
        // Mesmo site com gesto, dona ativa e visível: guia nova na hora.
        assertEquals(
            BrowserPopupDisposition.OPEN_NEW_TAB,
            browserPopupDisposition(BrowserNavigationDecision.ALLOW, true)
        )
        // Dona de fundo/oculta: pendência, nunca sequestra a guia atual.
        assertEquals(
            BrowserPopupDisposition.PEND_CONFIRMATION,
            browserPopupDisposition(BrowserNavigationDecision.ALLOW, false)
        )
        // Cross-host confirma sempre, mesmo com a dona visível.
        assertEquals(
            BrowserPopupDisposition.PEND_CONFIRMATION,
            browserPopupDisposition(
                BrowserNavigationDecision.CONFIRM_CROSS_HOST, true
            )
        )
        assertEquals(
            BrowserPopupDisposition.PEND_EXTERNAL,
            browserPopupDisposition(
                BrowserNavigationDecision.CONFIRM_EXTERNAL, true
            )
        )
        assertEquals(
            BrowserPopupDisposition.BLOCK,
            browserPopupDisposition(BrowserNavigationDecision.BLOCK, true)
        )
        assertEquals(
            BrowserPopupDisposition.BLOCK,
            browserPopupDisposition(BrowserNavigationDecision.IGNORE, false)
        )
    }

    @Test
    fun pageSnapshotUrlHostAndClosedTravelTogether() {
        val page = BrowserPageSnapshot()
            .withUrl("https://cdn.example.com:8443/video.mp4?token=x")
        assertEquals("https://cdn.example.com:8443/video.mp4?token=x", page.url)
        assertEquals("cdn.example.com", page.host)
        assertFalse(page.closed)
        // Troca de navegação troca URL+host no mesmo snapshot.
        val next = page.withUrl("http://other.test/page")
        assertEquals("other.test", next.host)
        // Fechar limpa tudo junto e callback tardio não ressuscita.
        val closed = next.closedSnapshot()
        assertTrue(closed.closed)
        assertEquals("", closed.url)
        assertNull(closed.host)
        assertEquals(closed, closed.withUrl("https://zombie.test/"))
        // Reabertura da factory: viva, sem página herdada e geração NOVA —
        // callback da WebView destruída continua inválido após reabrir.
        val reopened = closed.reopened()
        assertFalse(reopened.closed)
        assertEquals("", reopened.url)
        assertTrue(reopened.isCurrent(reopened.generation))
        assertFalse(reopened.isCurrent(page.generation))
        assertFalse(reopened.isCurrent(closed.generation))
        assertFalse(closed.isCurrent(closed.generation))
        assertEquals(
            "example.com",
            reopened.withUrl("https://example.com/").host
        )
        // Navegação dentro da geração preserva o token.
        assertEquals(
            reopened.generation,
            reopened.withUrl("https://example.com/").generation
        )
    }

    @Test
    fun seededDecisionSurvivesFactoryGenerationOnlyForSeededTab() {
        // Regressão rodada 2: newTab(seedUserGesture=true) semeava
        // pageUrl e o beginGeneration()->reopened() da factory zerava
        // — attachment sem extensão sem onPageStarted reconfirmava
        // contra host nenhum. Ciclo real: holder novo semeado ->
        // factory abre geração com o mesmo startUrl -> pageUrl é a
        // URL decidida, na geração nova e corrente.
        val decided = "https://outro-site.com/download?id=42"
        val seeded = BrowserPageSnapshot().seeded(decided)
        // Antes da factory a semente NÃO é página: url/host vazios
        // (adblock/sniff não enxergam host de WebView inexistente).
        assertEquals("", seeded.url)
        assertNull(seeded.host)
        val generation = seeded.reopened(decided)
        assertEquals(decided, generation.url)
        assertEquals("outro-site.com", generation.host)
        assertTrue(generation.isCurrent(generation.generation))
        assertFalse(generation.isCurrent(seeded.generation))
        // Consumida uma vez só: fechar/reabrir (evicção/renderer) ou
        // abrir outra geração não ressuscita a decisão semeada.
        assertEquals("", generation.closedSnapshot().reopened(decided).url)
        assertNull(generation.closedSnapshot().reopened(decided).host)
        assertEquals("", generation.reopened(decided).url)
        // Guia SEM semente (comum/restaurada) nasce vazia mesmo com
        // startUrl: pageHost da carga inicial não muda pra toda guia.
        val plain = BrowserPageSnapshot().reopened(decided)
        assertEquals("", plain.url)
        assertNull(plain.host)
        // Semente que não casa com o startUrl (navegou pra outro lugar
        // antes da factory) é descartada, não vira pageUrl velha.
        val mismatched = seeded.reopened("https://example.com/")
        assertEquals("", mismatched.url)
        assertNull(mismatched.host)
        // Fechar antes da factory mata a semente; navegação real
        // também aposenta a semente pendente.
        assertEquals(
            "", seeded.closedSnapshot().reopened(decided).url
        )
        assertEquals(
            "", seeded.withUrl("https://example.com/")
                .reopened(decided).url
        )
    }
}
