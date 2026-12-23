package com.deividpapps.fluxdl.data

/**
 * Política pura de ciclo de vida do navegador (testável em JVM).
 *
 * Página só carrega/toca/registra histórico quando está REALMENTE
 * exibida: navegador visível, guia ativa e sem a home interna por cima.
 * Restaurada atrás da Home do app, guia de fundo ou redirect escondido
 * nunca busca rede, toca áudio nem grava histórico sozinho.
 */
fun browserPageIsDisplayed(
    browserVisible: Boolean,
    isActiveTab: Boolean,
    showInternalHome: Boolean,
    hasPage: Boolean
): Boolean = browserVisible && isActiveTab && !showInternalHome && hasPage

/** Histórico só de página exibida e sem erro de frame principal. */
fun shouldRecordBrowserHistory(
    browserVisible: Boolean,
    isActiveTab: Boolean,
    showInternalHome: Boolean,
    hasPage: Boolean,
    hasMainFrameError: Boolean
): Boolean = browserPageIsDisplayed(
    browserVisible, isActiveTab, showInternalHome, hasPage
) && !hasMainFrameError

/** Página pronta pra gravar histórico ao ser exibida: finish OK provado. */
fun shouldRecordHistoryOnDisplay(
    finishedOkUrl: String,
    tabUrl: String,
    historyRecordedUrl: String,
    hasMainFrameError: Boolean,
    rendererGone: Boolean,
    hasWebView: Boolean,
    hasDeferredLoad: Boolean
): Boolean = hasWebView && !rendererGone && !hasMainFrameError &&
    !hasDeferredLoad && finishedOkUrl.isNotBlank() &&
    finishedOkUrl == tabUrl && historyRecordedUrl != tabUrl
