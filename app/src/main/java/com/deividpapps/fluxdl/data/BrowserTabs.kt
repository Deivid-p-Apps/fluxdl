package com.deividpapps.fluxdl.data

import java.util.Locale

/** Teto de guias simultâneas: WebView por guia pesa memória de verdade. */
const val BROWSER_MAX_TABS = 12

/** Janela da cadeia de navegação iniciada pelo usuário (clique/redirect). */
const val BROWSER_USER_NAV_CHAIN_MS = 8_000L

/** Teto de ids de guias fechadas lembrados (callback tardio não recria). */
const val BROWSER_MAX_CLOSED_TAB_IDS = 64

/**
 * `showHome` após um `onPageStarted`: a home interna só sai de cena em
 * navegação do usuário (cadeia recente de clique/endereço confirmado).
 * Redirect tardio, meta refresh ou JS da página atrás da home NÃO derruba
 * a home que o usuário está usando — a página nova espera atrás dela.
 * Fora da home, página http continua exibida; não-http preserva o estado.
 */
fun showHomeAfterPageStarted(
    currentShowHome: Boolean,
    isHttpUrl: Boolean,
    lastUserNavAtMs: Long,
    nowMs: Long
): Boolean = when {
    !isHttpUrl -> currentShowHome
    !currentShowHome -> false
    lastUserNavAtMs > 0L &&
        nowMs - lastUserNavAtMs in 0..BROWSER_USER_NAV_CHAIN_MS -> false
    else -> true
}

/**
 * Lembra [id] como guia fechada com teto: além de [cap], o mais antigo sai
 * (conjunto deve preservar ordem de inserção, ex. `linkedSetOf`). Callback
 * tardio de guia esquecida continua barrado por ela não existir mais.
 */
fun rememberClosedTabId(
    closed: MutableSet<String>,
    id: String,
    cap: Int = BROWSER_MAX_CLOSED_TAB_IDS
) {
    if (cap <= 0) return
    closed.remove(id)
    closed.add(id)
    while (closed.size > cap) closed.remove(closed.first())
}

/**
 * Estado persistível de uma guia. O histórico interno da WebView NÃO entra
 * aqui (não é serializável de forma confiável): após rotação/processo, a
 * guia recarrega [url] e o voltar interno recomeça — limite declarado.
 */
data class BrowserTabState(
    val id: String,
    val url: String = "",
    val title: String = "",
    val showHome: Boolean = true,
    val homeReturnsToPage: Boolean = false,
    val webViewCreated: Boolean = false,
    val generation: Int = 0,
    val rendererGone: Boolean = false,
    val error: String? = null,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val desktopMode: Boolean = false,
    val lastUserNavAtMs: Long = 0L
) {
    val hasPage: Boolean get() = isHttpUrl(url)
    val displayTitle: String
        get() = title.ifBlank {
            if (hasPage) formatAddressForDisplay(url) else "Nova guia"
        }
}

data class BrowserTabsState(
    val tabs: List<BrowserTabState>,
    val activeId: String
) {
    val active: BrowserTabState
        get() = tabs.firstOrNull { it.id == activeId } ?: tabs.first()
}

/** Abre guia nova e a ativa; null quando o teto foi atingido. */
fun openBrowserTab(
    state: BrowserTabsState,
    newTab: BrowserTabState
): BrowserTabsState? {
    if (state.tabs.size >= BROWSER_MAX_TABS) return null
    if (state.tabs.any { it.id == newTab.id }) return state.copy(activeId = newTab.id)
    return BrowserTabsState(state.tabs + newTab, newTab.id)
}

/**
 * Fecha a guia; se era a ativa, ativa a vizinha (direita, senão esquerda).
 * Fechar a última devolve uma guia inicial nova ([freshTab]) — o navegador
 * nunca fica sem guia.
 */
fun closeBrowserTab(
    state: BrowserTabsState,
    id: String,
    freshTab: BrowserTabState
): BrowserTabsState {
    val index = state.tabs.indexOfFirst { it.id == id }
    if (index < 0) return state
    val remaining = state.tabs.filterNot { it.id == id }
    if (remaining.isEmpty()) return BrowserTabsState(listOf(freshTab), freshTab.id)
    val nextActive = if (state.activeId == id) {
        remaining.getOrNull(index)?.id ?: remaining.last().id
    } else {
        state.activeId
    }
    return BrowserTabsState(remaining, nextActive)
}

fun selectBrowserTab(state: BrowserTabsState, id: String): BrowserTabsState =
    if (state.tabs.any { it.id == id }) state.copy(activeId = id) else state

fun updateBrowserTab(
    state: BrowserTabsState,
    id: String,
    transform: (BrowserTabState) -> BrowserTabState
): BrowserTabsState = state.copy(
    tabs = state.tabs.map { if (it.id == id) transform(it) else it }
)

/** Busca nas guias (grade): título ou URL, sem diferenciar caixa. */
fun filterBrowserTabs(
    tabs: List<BrowserTabState>,
    query: String
): List<BrowserTabState> {
    val q = query.trim().lowercase(Locale.ROOT)
    if (q.isEmpty()) return tabs
    return tabs.filter {
        it.displayTitle.lowercase(Locale.ROOT).contains(q) ||
            it.url.lowercase(Locale.ROOT).contains(q)
    }
}

// Persistência: uma linha por guia, campos escapados com %XX dos separadores.
// Formato: activeId \n id \t url \t title \t showHome \t desktopMode
private fun escapeTabField(value: String): String = value
    .replace("%", "%25")
    .replace("\t", "%09")
    .replace("\n", "%0A")
    .replace("\r", "%0D")

private fun unescapeTabField(value: String): String = value
    .replace("%0D", "\r")
    .replace("%0A", "\n")
    .replace("%09", "\t")
    .replace("%25", "%")

fun encodeBrowserTabs(state: BrowserTabsState): String {
    val lines = mutableListOf(escapeTabField(state.activeId))
    for (tab in state.tabs.take(BROWSER_MAX_TABS)) {
        lines += listOf(
            escapeTabField(tab.id),
            escapeTabField(tab.url),
            escapeTabField(tab.title),
            if (tab.showHome) "1" else "0",
            if (tab.desktopMode) "1" else "0"
        ).joinToString("\t")
    }
    return lines.joinToString("\n")
}

fun decodeBrowserTabs(encoded: String): BrowserTabsState? {
    if (encoded.isBlank()) return null
    val lines = encoded.split("\n").filter { it.isNotBlank() }
    if (lines.size < 2) return null
    val activeId = unescapeTabField(lines.first())
    val tabs = lines.drop(1).take(BROWSER_MAX_TABS).mapNotNull { line ->
        val parts = line.split("\t")
        if (parts.size < 5) return@mapNotNull null
        val id = unescapeTabField(parts[0])
        if (id.isBlank()) return@mapNotNull null
        val url = unescapeTabField(parts[1])
        val hasPage = isHttpUrl(url)
        val showHome = parts[3] == "1" || !hasPage
        BrowserTabState(
            id = id,
            url = if (hasPage) url else "",
            title = unescapeTabField(parts[2]),
            showHome = showHome,
            // Home interna sobre página restaurada: voltar/avançar retorna
            // a ela (a WebView nasce nessa volta, ver BrowserScreen).
            homeReturnsToPage = showHome && hasPage,
            // Placeholder: a ativa é marcada abaixo, após saber qual é.
            webViewCreated = false,
            desktopMode = parts[4] == "1"
        )
    }.distinctBy { it.id }
    if (tabs.isEmpty()) return null
    val active = tabs.firstOrNull { it.id == activeId }?.id ?: tabs.first().id
    // Guia ativa restaurada com página exibida nasce preguiçosa JÁ exibida:
    // sem isso a tela mostrava fundo vazio (sem página e sem home) após
    // rotação/processo. Inativas continuam nascendo só ao serem selecionadas.
    val restored = tabs.map { tab ->
        if (tab.id == active && tab.hasPage && !tab.showHome) {
            tab.copy(webViewCreated = true)
        } else {
            tab
        }
    }
    return BrowserTabsState(restored, active)
}

/** Sugestão da barra de endereço: histórico ou atalho conhecido. */
data class BrowserSuggestion(
    val title: String,
    val url: String,
    val isShortcut: Boolean
)

/**
 * Sugestões ao digitar: histórico primeiro (mais relevante), atalhos que
 * casam com a consulta depois, sem duplicar URL. Consulta vazia = recentes.
 */
fun browserSuggestions(
    history: List<BrowserHistoryEntry>,
    shortcuts: List<Pair<String, String>>,
    query: String,
    limit: Int = 7
): List<BrowserSuggestion> {
    if (limit <= 0) return emptyList()
    val q = query.trim().lowercase(Locale.ROOT)
    val out = mutableListOf<BrowserSuggestion>()
    val seen = HashSet<String>()
    for (entry in historySuggestions(history, query, limit)) {
        if (seen.add(entry.url)) {
            out += BrowserSuggestion(
                title = entry.title.ifBlank { formatAddressForDisplay(entry.url) },
                url = entry.url,
                isShortcut = false
            )
        }
    }
    if (q.isNotEmpty()) {
        for ((label, url) in shortcuts) {
            if (out.size >= limit) break
            if (label.lowercase(Locale.ROOT).contains(q) && seen.add(url)) {
                out += BrowserSuggestion(label, url, isShortcut = true)
            }
        }
    }
    return out.take(limit)
}
