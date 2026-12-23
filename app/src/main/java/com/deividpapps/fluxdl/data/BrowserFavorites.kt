package com.deividpapps.fluxdl.data

import java.net.IDN
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

// Classe explícita: \s é Unicode no ICU e ASCII na JVM.
private val WHITESPACE_REGEX by lazy { Regex("[ \\t\\n\\f\\r\u00A0]+") }

/**
 * Favoritos/atalhos do navegador (lógica pura, testável em JVM).
 *
 * Persistidos codificados em [AppSettings.browserFavorites], no mesmo
 * espírito do histórico: URL SEMPRE sanitizada com
 * [sanitizeBrowserHistoryUrl] (sem userinfo, fragmento nem parâmetro
 * sensível — token nunca entra em disco) e nome sanitizado com
 * [sanitizeBrowserTitle]. Dedupe pela URL sanitizada e teto rígido:
 * favorito é atalho do usuário, não um segundo histórico infinito.
 * Lista que sai daqui (decode/sanitize/add/update/restore) tem URL
 * canônica — comparação de favorito é direta, sem recanonicalizar.
 */
const val BROWSER_MAX_FAVORITES = 100

/** Teto do nome exibido; nome maior é cortado, não rejeitado. */
const val BROWSER_FAVORITE_NAME_MAX = 80

data class BrowserFavorite(
    val name: String,
    val url: String,
    val createdAtMs: Long = 0L
)

/** Resultado de adicionar/editar: a tela traduz pra PT-BR, sem exceção crua. */
enum class FavoriteWriteResult {
    OK,
    ALREADY_EXISTS,
    LIMIT_REACHED,
    INVALID_URL,
    NOT_FOUND
}

/** Teto da entrada de favorito: endereço maior é colagem errada/hostil. */
const val BROWSER_FAVORITE_URL_MAX = 4096

/**
 * URL de favorito a partir do que o usuário digitou/colou, já
 * CANÔNICA (esquema/host em minúsculas, IDN em punycode, ponto final
 * do host fora, porta padrão fora, path vazio vira "/"), ou null se
 * não é endereço de verdade.
 *
 * NUNCA cai em busca: esta função NÃO usa [normalizeBrowserInput]
 * (que transforma palavra solta em busca no Google). Era esse o
 * vazamento: "user:senha@example.com" sem esquema não parecia host,
 * virava busca e a senha era persistida como favorito de busca.
 * Sem esquema, userinfo ("user:senha@host", "user@host") é recusado
 * inteiro; com esquema http/https, o userinfo é removido na
 * sanitização. Host é validado de verdade (rótulos, IDN, IP, porta
 * 1..65535): "example.com:99999", "example..com" e "-example.com"
 * não viram favorito. Palavra solta também não. Intranet sem ponto
 * ("nas:5000", "servidor:8080/pagina") é aceita COM porta explícita
 * — a porta é o que separa de palavra de busca — e sem esquema
 * nasce http (serviço local raramente tem TLS); sem porta, palavra
 * solta continua recusada. Barra invertida na authority é recusada:
 * navegador trata "\" como "/" em esquema especial, então
 * "https://example.com\@evil.com" NÃO pode virar favorito de
 * evil.com (nem de example.com por chute) — recusa e o usuário
 * corrige.
 *
 * Limite declarado: segredo embutido no CAMINHO do endereço
 * ("/token/abc/pagina") não é detectável sem quebrar o endereço —
 * parâmetro sensível de query/matrix é removido, caminho fica como
 * o usuário salvou (a UI avisa).
 */
fun favoriteUrlFromInput(raw: String): String? {
    val input = raw.filterNot { it == '\t' || it == '\n' || it == '\r' }.trim()
    if (input.isBlank() || input.length > BROWSER_FAVORITE_URL_MAX) return null
    if (input.any { it <= ' ' || it == '\u007F' }) return null

    val schemeEnd = input.indexOf("://")
    val scheme: String?
    val rest: String
    if (schemeEnd >= 0) {
        scheme = input.substring(0, schemeEnd).lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        rest = input.substring(schemeEnd + 3)
        if (rest.isBlank()) return null
    } else {
        // Esquema sem "//" (javascript:, data:, mailto:, https:host)
        // não é endereço de favorito. Host:porta tem dígitos depois
        // dos dois-pontos; qualquer outra coisa com ':' antes de
        // '/', '?' ou '#' é esquema disfarçado ou userinfo — fora.
        val authorityProbe = input.substringBefore('/')
            .substringBefore('?').substringBefore('#')
        val colon = if (authorityProbe.startsWith("[")) {
            -1 // IPv6 com colchetes: host/porta separados depois
        } else {
            authorityProbe.indexOf(':')
        }
        if (colon >= 0) {
            val afterColon = authorityProbe.substring(colon + 1)
            // IPv6 sem colchetes ("::1") também cai aqui: sem
            // colchetes não dá pra separar host de porta.
            if (afterColon.isEmpty() ||
                !afterColon.all { it.isDigit() }
            ) {
                return null
            }
        }
        // Userinfo sem esquema nunca é aceito nem "limpo": recusar é
        // o que impede a senha de ir parar em busca/favorito.
        if ('@' in authorityProbe) return null
        scheme = null
        rest = input
    }

    val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#'))
        .let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, authorityEnd)
    // "\" na authority: WHATWG trata como "/" em http/https, então
    // "example.com\@evil.com" lido do nosso jeito viraria evil.com
    // e do jeito do navegador, example.com — ambiguidade com cara
    // de phishing não vira favorito de nenhum dos dois.
    if ('\\' in authority) return null
    val tail = rest.substring(authorityEnd)
    // Com esquema, userinfo sai aqui (nunca persiste); sem esquema já
    // foi recusado acima, então '@' aqui só existe com esquema.
    val hostPort = authority.substringAfterLast('@')
    if (hostPort.isBlank()) return null

    val hostRaw: String
    val portText: String?
    val bracketedIpv6: Boolean
    if (hostPort.startsWith("[")) {
        val close = hostPort.indexOf(']')
        if (close < 0) return null
        hostRaw = hostPort.substring(1, close)
        bracketedIpv6 = true
        val afterBracket = hostPort.substring(close + 1)
        portText = when {
            afterBracket.isEmpty() -> null
            afterBracket.startsWith(":") -> afterBracket.substring(1)
            else -> return null
        }
    } else {
        bracketedIpv6 = false
        val colon = hostPort.lastIndexOf(':')
        if (colon >= 0) {
            hostRaw = hostPort.substring(0, colon)
            portText = hostPort.substring(colon + 1)
            if (':' in hostRaw) return null
        } else {
            hostRaw = hostPort
            portText = null
        }
    }
    val port: Int? = if (portText == null) {
        null
    } else {
        if (portText.isEmpty() || portText.length > 5 ||
            !portText.all { it.isDigit() }
        ) {
            return null
        }
        portText.toInt().takeIf { it in 1..65535 } ?: return null
    }

    // Rótulo único: com porta (nas:5000) ou esquema explícito
    // (http://nas/) é intranet; palavra solta sem nenhum dos dois
    // continua sendo busca, não endereço.
    val host = canonicalFavoriteHost(
        hostRaw, bracketedIpv6,
        allowSingleLabel = port != null || scheme != null
    ) ?: return null
    val effectiveScheme = scheme ?: if (
        host == "localhost" || host.endsWith(".localhost") ||
        // Intranet sem ponto com porta: serviço local, http.
        (!bracketedIpv6 && '.' !in host)
    ) {
        "http"
    } else {
        "https"
    }
    // Porta padrão não distingue favorito: https://host:443/ e
    // https://host/ são o mesmo endereço (dedupe canônico).
    val defaultPort = if (effectiveScheme == "https") 443 else 80
    val authorityOut = buildString {
        if (bracketedIpv6) append('[').append(host).append(']')
        else append(host)
        if (port != null && port != defaultPort) append(':').append(port)
    }
    // Path vazio ganha "/": "example.com" e "example.com/" dedupeiam.
    val pathAndQuery = when {
        tail.isEmpty() -> "/"
        tail.startsWith("?") || tail.startsWith("#") -> "/$tail"
        else -> tail
    }
    val assembled = "$effectiveScheme://$authorityOut$pathAndQuery"
    // Fragmento, userinfo residual e parâmetro sensível saem aqui.
    val clean = sanitizeBrowserHistoryUrl(assembled)
    if (!isHttpUrl(clean) || hostFromUrl(clean) == null) return null
    return clean
}

/**
 * Host canônico ou null: minúsculas, sem ponto final, IDN convertido
 * pra punycode, rótulos válidos. Exige ponto, localhost ou IP —
 * palavra solta ("busca") não é host. Exceção declarada: intranet
 * de um rótulo só ("nas", "meu_servidor") com porta explícita
 * ([allowSingleLabel]) — a porta separa de busca. IP numérico
 * malformado ("999.1.1.1", "01.2.3.4", "example.123") também não,
 * e rótulo único só de dígitos ("1234:8080") é IP pela metade.
 */
private fun canonicalFavoriteHost(
    raw: String,
    bracketedIpv6: Boolean,
    allowSingleLabel: Boolean = false
): String? {
    if (raw.isBlank() || raw.length > 253) return null
    if (bracketedIpv6) {
        val host = raw.lowercase(Locale.ROOT)
        // IPv6 de verdade tem ':' e só hex/':'/'.' (mapeado); a
        // validação fina é da conexão, aqui separa de lixo.
        if (host.count { it == ':' } < 2) return null
        if (!host.all {
                it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.'
            }
        ) {
            return null
        }
        return host
    }
    // Percent-encoding no host ("%65xample.com") é disfarce, não host.
    if ('%' in raw) return null
    var host = raw.lowercase(Locale.ROOT)
    if (host.endsWith(".")) host = host.dropLast(1)
    if (host.isBlank() || host.startsWith(".") || host.endsWith(".")) {
        return null
    }
    if (host.any { it.code > 127 }) {
        host = try {
            IDN.toASCII(host, IDN.ALLOW_UNASSIGNED)
                .lowercase(Locale.ROOT)
        } catch (_: Exception) {
            return null
        }
        if (host.isBlank() || host.length > 253) return null
    }
    if (host == "localhost") return host
    if ('.' !in host && !allowSingleLabel) return null
    val labels = host.split('.')
    for (label in labels) {
        if (label.isEmpty() || label.length > 63) return null
        if (label.first() == '-' || label.last() == '-') return null
        if (!label.all {
                it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_'
            }
        ) {
            return null
        }
    }
    // Último rótulo só de dígitos = tentativa de IP: só vale IPv4
    // completo e válido, sem zero à esquerda (ambiguidade octal).
    if (labels.last().all { it.isDigit() }) {
        if (labels.size != 4) return null
        for (label in labels) {
            if (!label.all { it.isDigit() } || label.length > 3) return null
            if (label.length > 1 && label.first() == '0') return null
            if (label.toInt() > 255) return null
        }
    }
    return host
}

/**
 * Host válido logo depois do '@' em [at] (rótulos com ponto,
 * localhost ou rótulo único de intranet tipo "nas"), ou null.
 * Porta/caminho não entram: ficam no texto depois do host.
 */
private fun looseHostAfter(text: String, at: Int): String? {
    var hostEnd = at + 1
    while (hostEnd < text.length &&
        (text[hostEnd].isLetterOrDigit() || text[hostEnd] in ".-_")
    ) {
        hostEnd++
    }
    val host = text.substring(at + 1, hostEnd).trimEnd('.', '-')
    val hostOk = host.isNotEmpty() &&
        host.first().isLetterOrDigit() &&
        host.split('.').all {
            it.isNotEmpty() &&
                it.first().isLetterOrDigit() &&
                it.last().isLetterOrDigit()
        }
    return if (hostOk) host else null
}

/**
 * Userinfo solto no nome ("user:senha@host" vira só o host), mesmo
 * com senha contendo "/", espaço e '@' ("user:a/b c@example.com",
 * "user:p@ss@example.com") — regex simples e o PRIMEIRO '@'
 * vazavam pedaços da senha ("p@ss@" virava "ss@example.com").
 * Varredura a partir do '@': host válido depois dele, e o ÚLTIMO
 * ':' antes dele com usuário válido colado (sem espaço/barra/@)
 * é o separador de usuário; tudo entre ':' e o separador de host
 * é senha e sai. Último ':' é o que preserva o texto antes
 * ("Nota: veja user:senha@host" mantém "Nota: veja").
 *
 * Separador de host é o ÚLTIMO '@' com host válido depois dele
 * dentro da mesma ocorrência (semântica de authority de URL):
 * senha com '@' não vaza o fragmento depois do primeiro '@'. A
 * extensão até o último '@' para onde a ocorrência claramente
 * acabou: quebra de linha, teto de distância, esquema "://",
 * outra ocorrência "user:senha@" no meio (cada uma sai na sua
 * vez), caminho/query/fragmento, fim de frase ou texto longo
 * depois de host com ponto, e porta ":5000" depois do host. Fora
 * dessas fronteiras, segurança manda sobre preservar o nome:
 * e-mail colado logo depois de um userinfo no mesmo nome pode
 * sair junto — nome é exibição, senha não pode vazar por ele.
 * Senha não pode terminar em espaço nem atravessar quebra de
 * linha, e as buscas têm teto — nome hostil não vira varredura
 * gigante.
 */
private fun stripLooseUserinfo(text: String): String {
    var result = text
    var searchFrom = 0
    while (true) {
        val at = result.indexOf('@', searchFrom)
        if (at < 0) return result
        // Sem host de verdade depois do '@', não é userinfo
        // (mas um '@' posterior ainda pode ser: senha com '@'
        // inválido no meio é pega no '@' do host de verdade,
        // porque a busca do ':' atravessa o '@' anterior).
        val host = looseHostAfter(result, at)
        if (host == null) {
            searchFrom = at + 1
            continue
        }
        if (at == 0 || result[at - 1].isWhitespace()) {
            searchFrom = at + 1
            continue
        }
        // Separador de usuário: último ':' antes do '@' (teto de
        // distância) com usuário válido imediatamente antes dele.
        var colon = -1
        var userStart = -1
        var i = at - 1
        val floor = maxOf(0, at - 256)
        while (i >= floor) {
            val ch = result[i]
            if (ch == '\n' || ch == '\r') break
            if (ch == ':') {
                var start = i
                while (start > 0 &&
                    !result[start - 1].isWhitespace() &&
                    result[start - 1] !in "/:@"
                ) {
                    start--
                }
                val user = result.substring(start, i)
                // "https://" não é usuário; hora ("12:30") também
                // não (usuário só de dígitos). Senha vazia não conta.
                if (user.isNotEmpty() &&
                    !user.all { it.isDigit() } &&
                    i + 1 < at &&
                    result.getOrNull(i + 1) != '/' &&
                    // Senha não começa com espaço: "Nota: veja@host"
                    // é texto, não userinfo.
                    result[i + 1].isWhitespace().not()
                ) {
                    colon = i
                    userStart = start
                    break
                }
            }
            i--
        }
        if (colon < 0) {
            searchFrom = at + 1
            continue
        }
        // Último '@' com host válido na mesma ocorrência: é ele
        // que separa senha de host quando a senha contém '@'.
        var chosenAt = at
        var chosenHost: String = host
        var scanFrom = at + 1
        while (true) {
            val laterAt = result.indexOf('@', scanFrom)
            if (laterAt < 0 || laterAt - colon > 256) break
            val between = result.substring(chosenAt + 1, laterAt)
            if (between.any { it == '\n' || it == '\r' }) break
            if ("://" in between) break
            // O que vem depois do host candidato atual decide se
            // a ocorrência já acabou antes do próximo '@'.
            val rest = if (between.startsWith(chosenHost)) {
                between.substring(chosenHost.length)
            } else {
                between
            }
            // Outra ocorrência "user:senha@" (ou hora "12:30") no
            // meio: ':' com token colado depois de separador.
            // ':' colado no fragmento ("p@ss:word@host") é da
            // senha, não ocorrência nova.
            val newOccurrence = rest.indices.any { idx ->
                if (rest[idx] != ':') {
                    false
                } else {
                    val tokenStart = rest.lastIndexOfAny(
                        charArrayOf(' ', '\t', ',', ';'), idx - 1
                    ) + 1
                    idx > tokenStart &&
                        '/' !in rest.substring(tokenStart, idx)
                }
            }
            if (newOccurrence) break
            // Caminho/query/fragmento depois de host com ponto:
            // o userinfo acabou no host, o '@' seguinte é texto.
            if ('.' in chosenHost &&
                rest.firstOrNull() in listOf('/', '?', '#')
            ) {
                break
            }
            // Porta ":5000" depois do host também encerra.
            if (rest.length > 1 && rest[0] == ':' &&
                rest[1].isDigit()
            ) {
                break
            }
            // Fim de frase ou texto longo depois de host COM
            // PONTO: o '@' seguinte é de outro trecho do nome,
            // não da senha. Depois de fragmento de rótulo único
            // ("p@ss secreta demais aqui@host") continua sendo
            // senha — parar ali vazava o fragmento.
            if ('.' in chosenHost) {
                if (". " in rest) break
                val wordsAfterHost = rest.trim()
                    .split(WHITESPACE_REGEX)
                    .count { it.isNotEmpty() }
                if (wordsAfterHost > 2) break
            }
            val laterHost = looseHostAfter(result, laterAt)
            if (laterHost == null) {
                // '@' sem host válido no meio da senha não encerra
                // a busca pelo último '@' de verdade.
                scanFrom = laterAt + 1
                continue
            }
            chosenAt = laterAt
            chosenHost = laterHost
            scanFrom = laterAt + 1
        }
        result = result.substring(0, userStart) + chosenHost +
            result.substring(chosenAt + 1 + chosenHost.length)
        searchFrom = userStart + chosenHost.length
    }
}

/**
 * Nome seguro pra persistir/exibir: espaços colapsados, URL embutida
 * sanitizada (título de página pode trazer a própria URL com token),
 * userinfo solto no nome ("user:senha@host" vira só o host — nome
 * também é disco/UI, senha não entra por ele), teto de tamanho e
 * fallback pro host quando vazio. A entrada é cortada ANTES das
 * varreduras: nome hostil de backup não vira trabalho gigante.
 */
fun sanitizeFavoriteName(name: String, url: String): String {
    val collapsed = stripLooseUserinfo(
        sanitizeBrowserTitle(name.take(512))
    )
        .replace(WHITESPACE_REGEX, " ")
        .trim()
        .take(BROWSER_FAVORITE_NAME_MAX)
        .trim()
    if (collapsed.isNotBlank()) return collapsed
    return hostFromUrl(url) ?: formatAddressForDisplay(url)
}

/** Favorito já saneado, ou null se a URL não serve. */
fun browserFavorite(name: String, rawUrl: String, createdAtMs: Long): BrowserFavorite? {
    val url = favoriteUrlFromInput(rawUrl) ?: return null
    return BrowserFavorite(
        name = sanitizeFavoriteName(name, url),
        url = url,
        createdAtMs = createdAtMs.coerceAtLeast(0L)
    )
}

/** Lista saneada: inválidos fora, dedupe por URL canônica, teto
 *  aplicado. Varredura com teto: lista hostil gigante (backup/prefs
 *  adulterados) não vira trabalho sem fim — favorito de verdade
 *  cabe em [BROWSER_MAX_FAVORITES], o resto é descarte. */
fun sanitizeFavorites(favorites: List<BrowserFavorite>): List<BrowserFavorite> {
    val out = mutableListOf<BrowserFavorite>()
    val seen = HashSet<String>()
    for (favorite in favorites.take(BROWSER_MAX_FAVORITES * 10)) {
        val clean = browserFavorite(
            favorite.name, favorite.url, favorite.createdAtMs
        ) ?: continue
        if (seen.add(clean.url)) out += clean
        if (out.size >= BROWSER_MAX_FAVORITES) break
    }
    return out
}

/**
 * Adiciona no topo (mais recente primeiro, como o histórico).
 * [FavoriteWriteResult.ALREADY_EXISTS] não mexe na lista: quem chamou
 * avisa em vez de duplicar ou mover em silêncio.
 */
fun addFavorite(
    current: List<BrowserFavorite>,
    favorite: BrowserFavorite
): Pair<List<BrowserFavorite>, FavoriteWriteResult> {
    val clean = browserFavorite(
        favorite.name, favorite.url, favorite.createdAtMs
    ) ?: return current to FavoriteWriteResult.INVALID_URL
    val base = sanitizeFavorites(current)
    if (base.any { it.url == clean.url }) {
        return base to FavoriteWriteResult.ALREADY_EXISTS
    }
    if (base.size >= BROWSER_MAX_FAVORITES) {
        return base to FavoriteWriteResult.LIMIT_REACHED
    }
    return (listOf(clean) + base) to FavoriteWriteResult.OK
}

/**
 * Edita o favorito de [originalUrl] no lugar (ordem preservada).
 * Trocar a URL pra uma que já é de outro favorito é recusado, nunca
 * funde os dois em silêncio.
 */
fun updateFavorite(
    current: List<BrowserFavorite>,
    originalUrl: String,
    name: String,
    rawUrl: String
): Pair<List<BrowserFavorite>, FavoriteWriteResult> {
    val base = sanitizeFavorites(current)
    // Original também canonicaliza: editar a partir de uma URL
    // equivalente (caixa/porta padrão/barra) encontra o favorito.
    val canonicalOriginal = favoriteUrlFromInput(originalUrl)
    val index = base.indexOfFirst { it.url == canonicalOriginal }
    if (index < 0) return base to FavoriteWriteResult.NOT_FOUND
    val url = favoriteUrlFromInput(rawUrl)
        ?: return base to FavoriteWriteResult.INVALID_URL
    if (url != base[index].url && base.any { it.url == url }) {
        return base to FavoriteWriteResult.ALREADY_EXISTS
    }
    val edited = base[index].copy(
        name = sanitizeFavoriteName(name, url),
        url = url
    )
    return base.mapIndexed { i, favorite ->
        if (i == index) edited else favorite
    } to FavoriteWriteResult.OK
}

/** Remove e devolve o removido + índice, pra desfazer no lugar certo. */
fun removeFavorite(
    current: List<BrowserFavorite>,
    url: String
): Triple<List<BrowserFavorite>, BrowserFavorite?, Int> {
    val base = sanitizeFavorites(current)
    val canonical = favoriteUrlFromInput(url)
    val index = base.indexOfFirst { it.url == canonical }
    if (index < 0) return Triple(base, null, -1)
    return Triple(
        base.filterIndexed { i, _ -> i != index },
        base[index],
        index
    )
}

/** Resultado de desfazer uma remoção: a tela avisa, não finge. */
enum class FavoriteRestoreResult {
    RESTORED,
    ALREADY_EXISTS,
    LIMIT_REACHED,
    INVALID_URL
}

/**
 * Desfaz uma remoção: reinsere no índice original (limitado ao fim).
 * Se a URL já voltou por outro caminho, não duplica; teto respeitado
 * E declarado no resultado — desfazer que não cabe no teto avisa
 * em vez de sumir em silêncio.
 */
fun restoreFavoriteOutcome(
    current: List<BrowserFavorite>,
    favorite: BrowserFavorite,
    index: Int
): Pair<List<BrowserFavorite>, FavoriteRestoreResult> {
    val base = sanitizeFavorites(current)
    val clean = browserFavorite(
        favorite.name, favorite.url, favorite.createdAtMs
    ) ?: return base to FavoriteRestoreResult.INVALID_URL
    if (base.any { it.url == clean.url }) {
        return base to FavoriteRestoreResult.ALREADY_EXISTS
    }
    if (base.size >= BROWSER_MAX_FAVORITES) {
        return base to FavoriteRestoreResult.LIMIT_REACHED
    }
    val at = index.coerceIn(0, base.size)
    return base.toMutableList().apply { add(at, clean) } to
        FavoriteRestoreResult.RESTORED
}

fun restoreFavorite(
    current: List<BrowserFavorite>,
    favorite: BrowserFavorite,
    index: Int
): List<BrowserFavorite> =
    restoreFavoriteOutcome(current, favorite, index).first

/**
 * A página é favorita? [favorites] vem canônica da camada de dados
 * (decode/sanitize/add), então a comparação é DIRETA com a URL da
 * página canonicalizada uma vez — recanonicalizar 100 favoritos a
 * cada recomposição do menu era trabalho jogado fora. Página em
 * https://EXAMPLE.com:443/ casa com o favorito https://example.com/.
 */
fun isFavoriteUrl(favorites: List<BrowserFavorite>, rawUrl: String): Boolean {
    val clean = favoriteUrlFromInput(rawUrl) ?: return false
    return favorites.any { it.url == clean }
}

/**
 * Desfazer pendente de uma remoção: estado puro (a tela guarda em
 * saved-state, então fechar a folha ou rotacionar não mata o
 * desfazer). Janela curta e declarada; segunda remoção substitui a
 * pendência — o desfazer que vale é sempre o da última remoção.
 */
data class FavoriteUndo(
    val favorite: BrowserFavorite,
    val index: Int,
    val expiresAtMs: Long,
    /** Identidade da pendência: segunda remoção (mesma URL, mesmo
     *  milissegundo) não é confundida com a anterior ao limpar. */
    val id: Long = 0L
)

const val FAVORITE_UNDO_WINDOW_MS = 10_000L

fun favoriteUndo(
    removed: Pair<BrowserFavorite, Int>,
    nowMs: Long,
    id: Long = nowMs
): FavoriteUndo = FavoriteUndo(
    favorite = removed.first,
    index = removed.second,
    expiresAtMs = nowMs + FAVORITE_UNDO_WINDOW_MS,
    id = id
)

fun favoriteUndoActive(undo: FavoriteUndo?, nowMs: Long): Boolean =
    undo != null && nowMs < undo.expiresAtMs

fun favoriteUndoRemainingMs(undo: FavoriteUndo, nowMs: Long): Long =
    (undo.expiresAtMs - nowMs).coerceAtLeast(0L)

// Persistência: uma linha por favorito, campos form-encoded (TAB e
// quebra de linha nunca aparecem crus), mesmo formato do histórico.
private fun favoriteFormEncode(value: String): String = try {
    URLEncoder.encode(value, "UTF-8")
} catch (_: Exception) {
    value
}

private fun favoriteFormDecode(value: String): String = try {
    URLDecoder.decode(value, "UTF-8")
} catch (_: Exception) {
    value
}

fun encodeBrowserFavorites(favorites: List<BrowserFavorite>): String =
    sanitizeFavorites(favorites).joinToString("\n") { favorite ->
        favoriteFormEncode(favorite.url) + "\t" +
            favoriteFormEncode(favorite.name) + "\t" +
            favorite.createdAtMs.toString()
    }

fun decodeBrowserFavorites(encoded: String): List<BrowserFavorite> {
    if (encoded.isBlank()) return emptyList()
    val out = mutableListOf<BrowserFavorite>()
    // Tetos de varredura: prefs adulteradas com milhões de linhas ou
    // linha gigante não travam a leitura (favorito real é curto).
    var scanned = 0
    for (line in encoded.lineSequence()) {
        if (++scanned > BROWSER_MAX_FAVORITES * 10) break
        if (line.isBlank() || line.length > 8192) continue
        val parts = line.split("\t")
        if (parts.size != 3) continue
        val favorite = browserFavorite(
            name = favoriteFormDecode(parts[1]),
            rawUrl = favoriteFormDecode(parts[0]),
            createdAtMs = parts[2].toLongOrNull() ?: 0L
        ) ?: continue
        out += favorite
        if (out.size >= BROWSER_MAX_FAVORITES) break
    }
    return sanitizeFavorites(out)
}
