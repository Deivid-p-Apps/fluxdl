package com.deividpapps.fluxdl.data

/**
 * Política pura da guia anônima (testável em JVM).
 *
 * O que a guia anônima garante de verdade neste app:
 * - NÃO grava histórico (nem ao terminar, nem ao ser exibida) e a
 *   home/barra dela não mostram recentes/sugestões do histórico;
 * - NÃO é persistida: [encodeBrowserTabs] a exclui sempre, então ela
 *   não volta após rotação com morte de processo nem reabertura;
 * - NÃO captura miniatura pra grade de guias;
 * - WebView sem cache de recursos, sem DOM storage, sem database
 *   (WebSQL) e sem cookie de terceiro (ver [browserStoragePolicy]);
 * - sem preenchimento automático na página (importantForAutofill),
 *   sem pré-preencher usuário salvo de autenticação HTTP, cópia de
 *   link marcada sensível no clipboard e miniatura de recentes/
 *   captura de tela bloqueadas enquanto EXISTIR guia anônima aberta
 *   e o navegador estiver visível (FLAG_SECURE — declarado na UI,
 *   porque também bloqueia a captura do próprio usuário; a grade de
 *   guias e as folhas expõem título/URL da anônima mesmo com uma
 *   guia normal ativa, então "ativa" não basta).
 *
 * Limites reais da plataforma, declarados na UI (nunca prometer
 * "sem dados guardados"): cookie de PRIMEIRA parte mora num jar
 * global do app (CookieManager não tem jar por guia) — o site pode
 * reconhecer a sessão das guias normais e cookie criado na anônima
 * continua no jar ao fechar, porque apagar o jar deslogaria as
 * guias normais. IndexedDB, service worker, cache de rede
 * (DNS/conexão) e credencial de autenticação HTTP lembrada pela
 * plataforma também são globais, sem API por guia. O teclado e o
 * serviço de autofill do aparelho podem guardar o que é digitado;
 * o que é copiado vai pro clipboard do sistema; download feito na
 * anônima entra na lista única (e a notificação pode mostrar o
 * nome); favorito salvo a partir dela fica salvo. "Limpar
 * histórico e dados" apaga o que é do app de uma vez.
 */
data class BrowserStoragePolicy(
    /** Cache de recursos HTTP da WebView. */
    val resourceCache: Boolean,
    /** localStorage/sessionStorage (domStorageEnabled). */
    val domStorage: Boolean,
    /** WebSQL/databaseEnabled (legado, desligado no anônimo). */
    val database: Boolean,
    /** Cookie de terceiro nesta WebView. */
    val thirdPartyCookies: Boolean,
    /** Gravar visita no histórico do app. */
    val recordHistory: Boolean,
    /** Persistir a guia (browserTabs/saved-state). */
    val persistTab: Boolean,
    /** Miniatura real pra grade de guias. */
    val captureThumbnail: Boolean,
    /** Mostrar recentes/sugestões do histórico na home/barra. */
    val showHistorySuggestions: Boolean,
    /** Preenchimento automático do sistema na página/diálogo. */
    val autofill: Boolean,
    /** Pré-preencher usuário salvo de autenticação HTTP (401). */
    val savedHttpAuthUsername: Boolean,
    /** Bloquear miniatura de recentes e captura (FLAG_SECURE). */
    val blockRecentsAndScreenshots: Boolean,
    /** Marcar cópia de link como sensível no clipboard. */
    val sensitiveClipboardCopy: Boolean
)

fun browserStoragePolicy(incognito: Boolean): BrowserStoragePolicy =
    if (incognito) {
        BrowserStoragePolicy(
            resourceCache = false,
            domStorage = false,
            database = false,
            thirdPartyCookies = false,
            recordHistory = false,
            persistTab = false,
            captureThumbnail = false,
            showHistorySuggestions = false,
            autofill = false,
            savedHttpAuthUsername = false,
            blockRecentsAndScreenshots = true,
            sensitiveClipboardCopy = true
        )
    } else {
        BrowserStoragePolicy(
            resourceCache = true,
            domStorage = true,
            database = true,
            thirdPartyCookies = true,
            recordHistory = true,
            persistTab = true,
            captureThumbnail = true,
            showHistorySuggestions = true,
            autofill = true,
            savedHttpAuthUsername = true,
            blockRecentsAndScreenshots = false,
            sensitiveClipboardCopy = false
        )
    }

/**
 * Guia nova aberta A PARTIR de outra (popup, toque longo, favorito em
 * nova guia, botão +) herda o modo da dona: popup de guia anônima
 * nunca nasce normal/persistida vazando a navegação. Trocar de modo
 * é ação explícita do menu ("Nova guia" x "Nova guia anônima").
 */
fun incognitoForChildTab(ownerIncognito: Boolean): Boolean = ownerIncognito

/**
 * FLAG_SECURE ligado? Basta existir guia anônima aberta com o
 * navegador visível: a grade de guias mostra título/URL dela e a
 * miniatura de recentes capturaria a janela inteira, mesmo com uma
 * guia normal ativa. Fora do navegador (Home do app) desliga —
 * bloquear captura do app inteiro por uma guia de fundo seria
 * punição sem ganho (a janela ali não mostra a anônima).
 */
fun browserIncognitoSecureActive(
    browserVisible: Boolean,
    tabs: List<BrowserTabState>
): Boolean = browserVisible &&
    tabs.any { it.incognito } &&
    browserStoragePolicy(incognito = true).blockRecentsAndScreenshots

/**
 * Autofill do sistema desligado nos campos do chrome do navegador
 * (barra de endereço e busca da home interna)? Na guia anônima
 * ativa e visível, sim: o que é digitado ali não vai pro serviço
 * de preenchimento. O diálogo de autenticação HTTP desliga sempre
 * (janela própria, ver BrowserScreen): senha de site não é
 * credencial do app pra oferecer salvar.
 */
fun browserChromeAutofillOff(
    browserVisible: Boolean,
    activeTabIncognito: Boolean
): Boolean = browserVisible && activeTabIncognito &&
    !browserStoragePolicy(incognito = true).autofill

/** Ainda resta guia anônima depois de fechar [closingId]? */
fun hasIncognitoTabAfterClose(
    tabs: List<BrowserTabState>,
    closingId: String
): Boolean = tabs.any { it.incognito && it.id != closingId }

/**
 * Fechar esta guia encerra a sessão anônima (era a última anônima)?
 * Gatilho real no fechamento (BrowserScreen.closeTab): além do
 * descarte por guia (pendências, sniff, vídeos, miniatura, WebView),
 * encerrar a sessão limpa o cache HTTP global e os dados de
 * formulário — custo é só recarregar recurso das guias normais,
 * sem deslogar ninguém. Cookie/IndexedDB/service worker globais
 * seguem o limite declarado acima (apagar deslogaria as normais).
 */
fun closesIncognitoSession(
    tabs: List<BrowserTabState>,
    closingId: String
): Boolean {
    val closing = tabs.firstOrNull { it.id == closingId } ?: return false
    return closing.incognito && !hasIncognitoTabAfterClose(tabs, closingId)
}
