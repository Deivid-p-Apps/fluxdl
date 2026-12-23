package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.browserPageIsDisplayed
import com.deividpapps.fluxdl.data.shouldRecordBrowserHistory
import com.deividpapps.fluxdl.data.shouldRecordHistoryOnDisplay
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserLifecyclePolicyTest {

    @Test
    fun pageDisplayed_onlyWhenVisibleActiveAndUncovered() {
        assertTrue(browserPageIsDisplayed(true, true, false, true))
        // Oculta atrás da Home do app: não carrega nem toca.
        assertFalse(browserPageIsDisplayed(false, true, false, true))
        // Guia de fundo: idem.
        assertFalse(browserPageIsDisplayed(true, false, false, true))
        // Home interna por cima: página escondida não age sozinha.
        assertFalse(browserPageIsDisplayed(true, true, true, true))
        // Sem página: nada a exibir.
        assertFalse(browserPageIsDisplayed(true, true, false, false))
    }

    @Test
    fun history_onlyDisplayedPageWithoutError() {
        assertTrue(shouldRecordBrowserHistory(true, true, false, true, false))
        // Página de erro não vira histórico.
        assertFalse(shouldRecordBrowserHistory(true, true, false, true, true))
        // Redirect de fundo/oculto não grava.
        assertFalse(shouldRecordBrowserHistory(false, true, false, true, false))
        assertFalse(shouldRecordBrowserHistory(true, false, false, true, false))
        assertFalse(shouldRecordBrowserHistory(true, true, true, true, false))
    }

    @Test
    fun historyOnDisplay_requiresProvenFinishOk() {
        fun decide(
            finished: String = "https://a.com/",
            recorded: String = "",
            error: Boolean = false,
            gone: Boolean = false,
            webView: Boolean = true,
            deferred: Boolean = false
        ) = shouldRecordHistoryOnDisplay(
            finished, "https://a.com/", recorded, error, gone, webView,
            deferred
        )
        assertTrue(decide())
        // Erro dispensado no overlay não fabrica finish: sem flag, nada.
        assertFalse(decide(finished = ""))
        assertFalse(decide(finished = "https://outra.com/"))
        assertFalse(decide(recorded = "https://a.com/"))
        assertFalse(decide(error = true))
        assertFalse(decide(gone = true))
        assertFalse(decide(webView = false))
        assertFalse(decide(deferred = true))
    }
}
