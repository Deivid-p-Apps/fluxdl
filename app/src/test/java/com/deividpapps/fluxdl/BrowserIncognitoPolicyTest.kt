package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.BrowserTabState
import com.deividpapps.fluxdl.data.BrowserTabsState
import com.deividpapps.fluxdl.data.browserChromeAutofillOff
import com.deividpapps.fluxdl.data.browserIncognitoSecureActive
import com.deividpapps.fluxdl.data.browserStoragePolicy
import com.deividpapps.fluxdl.data.closesIncognitoSession
import com.deividpapps.fluxdl.data.decodeBrowserTabs
import com.deividpapps.fluxdl.data.encodeBrowserTabs
import com.deividpapps.fluxdl.data.hasIncognitoTabAfterClose
import com.deividpapps.fluxdl.data.incognitoForChildTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserIncognitoPolicyTest {

    private fun tab(
        id: String,
        url: String = "",
        incognito: Boolean = false
    ) = BrowserTabState(
        id = id,
        url = url,
        showHome = url.isEmpty(),
        webViewCreated = url.isNotEmpty(),
        incognito = incognito
    )

    @Test
    fun incognitoPolicyTurnsEverythingOff() {
        val policy = browserStoragePolicy(incognito = true)
        assertFalse(policy.resourceCache)
        assertFalse(policy.domStorage)
        assertFalse(policy.database)
        assertFalse(policy.thirdPartyCookies)
        assertFalse(policy.recordHistory)
        assertFalse(policy.persistTab)
        assertFalse(policy.captureThumbnail)
        assertFalse(policy.showHistorySuggestions)
        assertFalse(policy.autofill)
        assertFalse(policy.savedHttpAuthUsername)
        assertTrue(policy.blockRecentsAndScreenshots)
        assertTrue(policy.sensitiveClipboardCopy)

        val normal = browserStoragePolicy(incognito = false)
        assertTrue(normal.resourceCache)
        assertTrue(normal.domStorage)
        assertTrue(normal.recordHistory)
        assertTrue(normal.persistTab)
        assertTrue(normal.autofill)
        assertTrue(normal.savedHttpAuthUsername)
        assertFalse(normal.blockRecentsAndScreenshots)
        assertFalse(normal.sensitiveClipboardCopy)
    }

    @Test
    fun incognitoTabNeverPersisted() {
        val state = BrowserTabsState(
            listOf(
                tab("normal", "https://example.com/"),
                tab("anon", "https://segredo.example.com/", incognito = true)
            ),
            activeId = "anon"
        )
        val encoded = encodeBrowserTabs(state)
        assertFalse(encoded.contains("segredo"))
        assertFalse(encoded.contains("anon"))
        val restored = decodeBrowserTabs(encoded)!!
        assertEquals(listOf("normal"), restored.tabs.map { it.id })
        // Ativa persistida cai pra normal, nunca pra anônima.
        assertEquals("normal", restored.activeId)
        assertFalse(restored.tabs[0].incognito)
    }

    @Test
    fun onlyIncognitoTabsEncodeToNothing() {
        val state = BrowserTabsState(
            listOf(tab("anon", "https://example.com/", incognito = true)),
            activeId = "anon"
        )
        assertEquals("", encodeBrowserTabs(state))
        assertNull(decodeBrowserTabs(encodeBrowserTabs(state)))
    }

    @Test
    fun normalTabsUnaffectedByIncognitoNeighbor() {
        val state = BrowserTabsState(
            listOf(
                tab("a", "https://a.example.com/"),
                tab("anon", "https://b.example.com/", incognito = true),
                tab("c")
            ),
            activeId = "a"
        )
        val restored = decodeBrowserTabs(encodeBrowserTabs(state))!!
        assertEquals(listOf("a", "c"), restored.tabs.map { it.id })
        assertEquals("a", restored.activeId)
        assertEquals("https://a.example.com/", restored.tabs[0].url)
    }

    @Test
    fun childTabInheritsIncognito() {
        assertTrue(incognitoForChildTab(ownerIncognito = true))
        assertFalse(incognitoForChildTab(ownerIncognito = false))
    }

    @Test
    fun closesSessionOnlyOnLastIncognito() {
        val tabs = listOf(
            tab("normal"),
            tab("anon1", incognito = true),
            tab("anon2", incognito = true)
        )
        assertTrue(hasIncognitoTabAfterClose(tabs, "anon1"))
        assertFalse(closesIncognitoSession(tabs, "anon1"))
        assertFalse(closesIncognitoSession(tabs, "normal"))
        val last = listOf(tab("normal"), tab("anon1", incognito = true))
        assertTrue(closesIncognitoSession(last, "anon1"))
        assertFalse(hasIncognitoTabAfterClose(last, "anon1"))
        assertFalse(closesIncognitoSession(last, "inexistente"))
    }

    @Test
    fun secureFlagWithAnyIncognitoTabWhileBrowserVisible() {
        // Anônima de fundo + normal ativa: grade/folha expõe
        // título/URL dela, então FLAG_SECURE continua ligado.
        val mixed = listOf(
            tab("normal", "https://example.com/"),
            tab("anon", "https://segredo.example.com/", incognito = true)
        )
        assertTrue(browserIncognitoSecureActive(true, mixed))
        assertTrue(
            browserIncognitoSecureActive(
                true,
                listOf(tab("anon", incognito = true))
            )
        )
        // Sem anônima, ou fora do navegador: desligado.
        assertFalse(
            browserIncognitoSecureActive(true, listOf(tab("normal")))
        )
        assertFalse(browserIncognitoSecureActive(false, mixed))
        assertFalse(browserIncognitoSecureActive(true, emptyList()))
    }

    @Test
    fun chromeAutofillOffOnlyOnActiveIncognitoVisible() {
        assertTrue(browserChromeAutofillOff(true, true))
        assertFalse(browserChromeAutofillOff(true, false))
        assertFalse(browserChromeAutofillOff(false, true))
    }
}
