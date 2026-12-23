package com.deividpapps.fluxdl.data

import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale

/**
 * Captura sem fricção (clipboard inteligente + importar/exportar
 * links): regras puras, testadas em JVM. Nada aqui lê a área de
 * transferência nem baixa coisa alguma — só decide o que oferecer e
 * o que a tela pode mostrar sem vazar segredo (query/token/userinfo
 * nunca entram no rótulo; o hash guardado é SHA-256 da chave, não o
 * link).
 */

enum class CapturedLinkKind { HTTP, MAGNET }

data class CapturedLink(
    val kind: CapturedLinkKind,
    /** Link como veio (é ele que baixa; nunca vai para log/rótulo). */
    val value: String
) {
    /** Identidade para dedupe: mesmo destino = mesma chave. */
    val dedupeKey: String by lazy { linkDedupeKey(kind, value) }

    /** SHA-256 da chave: o que pode ser persistido sem guardar o link. */
    val hash: String by lazy { sha256Hex(dedupeKey) }

    /** Rótulo seguro para a tela (sem query, token ou userinfo). */
    val label: String by lazy { linkDisplayLabel(kind, value) }
}

data class LinkExtraction(
    val links: List<CapturedLink>,
    val duplicatesRemoved: Int,
    /** true quando o teto de links/texto cortou o restante. */
    val truncated: Boolean
)

/** Tetos da importação: lista gigante não trava a tela nem a fila. */
const val MAX_IMPORT_LINKS = 200
const val MAX_IMPORT_TEXT_CHARS = 256_000

/**
 * Todos os links http(s)/magnet de um texto, na ordem em que aparecem,
 * deduplicados pela chave (a primeira ocorrência vence). Reusa os
 * extratores já provados (`extractHttpUrl`/`extractMagnet`): host
 * inválido, magnet sem infohash válido e pontuação de frase são
 * tratados lá, não duplicados aqui.
 */
fun extractAllLinks(
    text: String?,
    maxLinks: Int = MAX_IMPORT_LINKS,
    maxTextChars: Int = MAX_IMPORT_TEXT_CHARS,
    inputTruncated: Boolean = false
): LinkExtraction {
    if (text.isNullOrBlank()) return LinkExtraction(emptyList(), 0, false)
    val truncatedText = text.length > maxTextChars || inputTruncated
    val source = if (text.length > maxTextChars) {
        text.substring(0, maxTextChars)
    } else {
        text
    }
    // Candidata encostada no corte pode estar cortada no meio e ainda
    // validar corrompida: só varre até o último espaço antes do teto.
    // Vale também quando quem chamou já cortou (inputTruncated): sem
    // isto o corte da UI era invisível para a extração.
    val scanLimit = if (truncatedText) {
        source.lastIndexOfAny(charArrayOf(' ', '\n', '\t', '\r'))
            .takeIf { it > 0 } ?: 0
    } else {
        source.length
    }
    val links = mutableListOf<CapturedLink>()
    val seenKeys = HashSet<String>()
    var duplicates = 0
    var truncated = truncatedText
    var from = 0
    while (from < scanLimit) {
        // Passagem única por índice, sem cópia em minúsculas (que
        // desalinhava índices com caracteres como 'İ' U+0130).
        var start = -1
        var isMagnet = false
        var i = from
        while (i < scanLimit) {
            when {
                source.regionMatches(i, "magnet:?", 0, 8, ignoreCase = true) -> {
                    start = i; isMagnet = true; break
                }
                source.regionMatches(i, "https://", 0, 8, ignoreCase = true) ||
                    source.regionMatches(i, "http://", 0, 7, ignoreCase = true) -> {
                    start = i; isMagnet = false; break
                }
                else -> i++
            }
        }
        if (start < 0) break
        // Token = até o próximo espaço (ou vírgula colada no próximo
        // link, formato CSV de .txt). Extrator só vê o token: magnet
        // inválido não vaza a URL do tracker como download, candidata
        // http inválida não pula o magnet seguinte, custo linear.
        var tokenEnd = start
        while (tokenEnd < scanLimit && !source[tokenEnd].isWhitespace()) {
            if (source[tokenEnd] == ',' && tokenEnd + 1 < scanLimit &&
                (source.regionMatches(tokenEnd + 1, "magnet:?", 0, 8, true) ||
                    source.regionMatches(tokenEnd + 1, "https://", 0, 8, true) ||
                    source.regionMatches(tokenEnd + 1, "http://", 0, 7, true))
            ) {
                break
            }
            tokenEnd++
        }
        val token = source.substring(start, tokenEnd)
        var found = if (isMagnet) extractMagnet(token) else extractHttpUrl(token)
        // <https://…> de e-mail/markdown: '>' de fechamento não é do link.
        if (found != null && found.endsWith(">") &&
            found.count { it == '>' } > found.count { it == '<' }
        ) {
            found = found.dropLast(1)
        }
        if (found != null) {
            val link = CapturedLink(
                if (isMagnet) CapturedLinkKind.MAGNET else CapturedLinkKind.HTTP,
                found
            )
            if (seenKeys.add(link.dedupeKey)) {
                links += link
                if (links.size >= maxLinks) {
                    // Para de verdade (clipboard usa maxLinks=1).
                    if (tokenEnd < scanLimit) truncated = true
                    break
                }
            } else {
                duplicates++
            }
        }
        from = tokenEnd
    }
    return LinkExtraction(links, duplicates, truncated)
}

/**
 * Primeiro link capturável do texto, ou null. Para no primeiro e com
 * teto de texto menor: clipboard não precisa varrer 256 mil chars
 * nem extrair 200 links para oferecer um.
 */
fun firstCapturedLink(text: String?): CapturedLink? =
    extractAllLinks(text, maxLinks = 1, maxTextChars = 32_768)
        .links.firstOrNull()

/**
 * Chave de dedupe. HTTP: esquema/host em minúsculas, porta padrão e
 * fragmento fora; caminho e query como vieram (query diferente pode
 * ser arquivo diferente — e token diferente). Magnet: infohash em
 * hex minúsculo (base32 convertido), então o mesmo torrent com
 * trackers/nome diferentes é um só.
 */
fun linkDedupeKey(kind: CapturedLinkKind, value: String): String =
    when (kind) {
        CapturedLinkKind.MAGNET -> {
            val hash = magnetInfoHashHex(value)
            if (hash != null) "magnet:$hash" else "magnet:${value.lowercase(Locale.ROOT)}"
        }
        CapturedLinkKind.HTTP -> {
            val noFragment = value.substringBefore('#')
            val schemeEnd = noFragment.indexOf("://")
            if (schemeEnd < 0) {
                noFragment.lowercase(Locale.ROOT)
            } else {
                val scheme = noFragment.substring(0, schemeEnd).lowercase(Locale.ROOT)
                val rest = noFragment.substring(schemeEnd + 3)
                val authority = rest.substringBefore('/').substringBefore('?')
                val tail = rest.substring(authority.length)
                val userinfo = authority.substringBeforeLast('@', "")
                val hostPort = authority.substringAfterLast('@')
                // IPv6 literal: host é até o ']', porta só depois dele
                // ([::1] sem porta não pode virar "[:1]").
                val host: String
                val port: String
                if (hostPort.startsWith("[")) {
                    val close = hostPort.indexOf(']')
                    if (close > 0) {
                        host = hostPort.substring(0, close + 1)
                            .lowercase(Locale.ROOT)
                        port = hostPort.substring(close + 1)
                            .removePrefix(":")
                    } else {
                        host = hostPort.lowercase(Locale.ROOT)
                        port = ""
                    }
                } else {
                    host = hostPort.substringBeforeLast(':')
                        .lowercase(Locale.ROOT)
                        .ifBlank { hostPort.lowercase(Locale.ROOT) }
                    port = if (':' in hostPort) {
                        hostPort.substringAfterLast(':')
                    } else {
                        ""
                    }
                }
                val isDefaultPort = (scheme == "http" && port == "80") ||
                    (scheme == "https" && port == "443")
                val authorityKey = buildString {
                    if (userinfo.isNotEmpty()) append(userinfo).append('@')
                    append(host)
                    if (port.isNotEmpty() && !isDefaultPort) append(':').append(port)
                }
                "$scheme://$authorityKey$tail"
            }
        }
    }

/**
 * Infohash v1 do magnet em hex minúsculo, ou null se ausente/inválido.
 * Aceita hex40 e base32 (32 chars) — mesma validação que o
 * `extractMagnet` sempre fez, agora num lugar só.
 */
fun magnetInfoHashHex(magnet: String): String? {
    val query = magnet.substringAfter('?', "")
    if (query.isEmpty()) return null
    for (part in query.split('&')) {
        val eq = part.indexOf('=')
        if (eq < 0) continue
        if (!part.substring(0, eq).equals("xt", ignoreCase = true)) continue
        val value = part.substring(eq + 1)
        if (!value.startsWith("urn:btih:", ignoreCase = true)) continue
        val hash = value.substring("urn:btih:".length).trim().lowercase(Locale.ROOT)
        val parsed = when {
            hash.length == 40 && hash.all { it in '0'..'9' || it in 'a'..'f' } -> hash
            hash.length == 32 && hash.all { it in 'a'..'z' || it in '2'..'7' } ->
                base32ToHex(hash)
            else -> null
        }
        // Magnet multi-xt: um xt inválido não condena os seguintes.
        if (parsed != null) return parsed
    }
    return null
}

private fun base32ToHex(base32: String): String? {
    val alphabet = "abcdefghijklmnopqrstuvwxyz234567"
    var buffer = 0
    var bits = 0
    val bytes = mutableListOf<Int>()
    for (c in base32) {
        val v = alphabet.indexOf(c)
        if (v < 0) return null
        buffer = (buffer shl 5) or v
        bits += 5
        if (bits >= 8) {
            bits -= 8
            bytes += (buffer shr bits) and 0xFF
        }
    }
    if (bytes.size != 20) return null
    return bytes.joinToString("") { "%02x".format(it) }
}

/**
 * Rótulo seguro: HTTP vira `host/arquivo` (sem userinfo, query ou
 * fragmento; porta só se fora do padrão); magnet vira o nome `dn=`
 * decodificado ou `Magnet • <hash curto>`. Nome longo é cortado —
 * rótulo é para reconhecer, não para reproduzir o link.
 */
fun linkDisplayLabel(kind: CapturedLinkKind, value: String): String =
    when (kind) {
        CapturedLinkKind.MAGNET -> {
            val name = magnetDisplayName(value)
            if (!name.isNullOrBlank()) {
                truncateLabel(name)
            } else {
                val hash = magnetInfoHashHex(value)
                if (hash != null) "Magnet • ${hash.take(8)}…" else "Magnet"
            }
        }
        CapturedLinkKind.HTTP -> {
            val noFragment = value.substringBefore('#')
            val schemeEnd = noFragment.indexOf("://")
            val rest = if (schemeEnd >= 0) noFragment.substring(schemeEnd + 3) else noFragment
            val authority = rest.substringBefore('/').substringBefore('?')
            val hostPort = authority.substringAfterLast('@')
            val file = fileNameFromUrl(value)
            val label = if (file == "download" || file.isBlank()) {
                hostPort
            } else {
                "$hostPort/${truncateLabel(cleanLabelText(file), 48)}"
            }
            truncateLabel(cleanLabelText(label), 72)
        }
    }

private fun magnetDisplayName(magnet: String): String? {
    val query = magnet.substringAfter('?', "")
    for (part in query.split('&')) {
        val eq = part.indexOf('=')
        if (eq < 0) continue
        if (!part.substring(0, eq).equals("dn", ignoreCase = true)) continue
        // '+' é espaço por convenção; %2B é '+' literal. Trocar '+'
        // por %20 antes de decodificar preserva os dois.
        val raw = part.substring(eq + 1).replace("+", "%20")
        val decoded = try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Exception) {
            raw
        }
        // Nome do magnet é texto de terceiro: controle/bidi fora,
        // para não forjar a interface do banner.
        val clean = cleanLabelText(decoded).trim()
        return clean.ifBlank { null }
    }
    return null
}

/**
 * Texto de terceiro para rótulo: controle, bidi (U+202A–202E,
 * U+2066–2069, marcas direcionais) e BOM fora — nome com %0A ou
 * override bidi não forja linha nem extensão na tela.
 */
fun cleanLabelText(text: String): String = text.map { c ->
    if (c.isISOControl() || c in '\u202A'..'\u202E' ||
        c in '\u2066'..'\u2069' || c == '\u200E' || c == '\u200F' ||
        c == '\uFEFF'
    ) {
        ' '
    } else {
        c
    }
}.joinToString("")

private fun truncateLabel(text: String, max: Int = 64): String {
    if (text.length <= max) return text
    // Corte por code point: não parte par surrogate de emoji.
    var cut = max - 1
    if (cut > 0 && Character.isHighSurrogate(text[cut - 1])) cut--
    return text.substring(0, cut).trimEnd() + "…"
}

fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

/**
 * Decisão do clipboard inteligente: oferece o primeiro link do texto
 * somente se a captura está ligada, o link não foi ignorado antes
 * (hash persistido), não já foi oferecido nesta sessão e não é um
 * download que já existe. Nunca baixa sozinho — quem chama só mostra
 * o banner Baixar/Ignorar.
 */
fun clipboardOffer(
    clipText: String?,
    enabled: Boolean,
    ignoredHashes: Set<String>,
    sessionSeenHashes: Set<String>,
    existingDedupeKeys: Set<String>
): CapturedLink? = clipboardOfferForLink(
    firstCapturedLink(clipText), enabled, ignoredHashes,
    sessionSeenHashes, existingDedupeKeys
)

/** Mesma decisão para quem já extraiu o link (sem extrair 2x). */
fun clipboardOfferForLink(
    link: CapturedLink?,
    enabled: Boolean,
    ignoredHashes: Set<String>,
    sessionSeenHashes: Set<String>,
    existingDedupeKeys: Set<String>
): CapturedLink? {
    if (!enabled || link == null) return null
    if (link.hash in ignoredHashes) return null
    if (link.hash in sessionSeenHashes) return null
    if (link.isExistingIn(existingDedupeKeys)) return null
    return link
}

/**
 * Link já existe? Pela chave de dedupe ou pelo hash dela
 * ("sha256:<hash>") — o HLS guarda só o hash da fonte, nunca a URL
 * com token, e mesmo assim o clipboard não reoferece o m3u8.
 */
fun CapturedLink.isExistingIn(existingDedupeKeys: Set<String>): Boolean =
    dedupeKey in existingDedupeKeys ||
        ("sha256:" + hash) in existingDedupeKeys

/**
 * Texto de exportação: um link http(s) por linha, deduplicado pela
 * mesma chave da importação (exportar e reimportar não duplica).
 * Magnet e HLS não entram: a lista exportada é a dos downloads HTTP;
 * torrent tem fluxo próprio e a fonte HLS guardada é só exibível
 * (sem token, não reconstrói o download). Quem chama declara os
 * excluídos e confirma com o usuário antes, porque
 * link pode carregar token de acesso.
 */
fun exportLinksText(urls: List<String>): String {
    val seen = HashSet<String>()
    val out = mutableListOf<String>()
    for (url in urls) {
        val clean = url.trim()
        // Quebra de linha/espaço interno quebraria o formato um-por-
        // linha e a contagem: URL assim não exporta.
        if (!isHttpUrl(clean) || clean.any { it.isWhitespace() }) continue
        if (seen.add(linkDedupeKey(CapturedLinkKind.HTTP, clean))) {
            out += clean
        }
    }
    return out.joinToString("\n")
}

/**
 * Ignorados do clipboard como lista ordenada (LRU): o mais antigo sai
 * quando passa do teto — nunca o recém-ignorado. Um lugar só, usado
 * pela tela e pela Activity.
 */
fun addIgnoredClipboardHash(
    current: List<String>,
    hash: String,
    cap: Int = 200
): List<String> = (current - hash + hash).takeLast(cap)

/**
 * Substituição wholesale do texto da importação (selecionar tudo +
 * colar por cima) vs edição pequena: prefixo+sufixo comuns cobrindo
 * menos de 1/4 do menor texto = texto novo, flag de corte reseta.
 * Edição pequena mantém a flag sticky (candidata cortada não volta).
 */
fun isWholesaleReplacement(oldText: String, newText: String): Boolean {
    if (oldText.isEmpty() || newText.isEmpty()) return true
    if (oldText == newText) return false
    var prefix = 0
    val maxPrefix = minOf(oldText.length, newText.length)
    while (prefix < maxPrefix && oldText[prefix] == newText[prefix]) {
        prefix++
    }
    var suffix = 0
    while (suffix < maxPrefix - prefix &&
        oldText[oldText.length - 1 - suffix] ==
        newText[newText.length - 1 - suffix]
    ) {
        suffix++
    }
    val common = prefix + suffix
    // Encolhimento drástico (colar link único sobre lista truncada)
    // também é substituição, mesmo com prefixo de esquema em comum.
    return common * 4 < maxPrefix ||
        (newText.length * 2 < oldText.length &&
            common * 4 < oldText.length)
}

/** Resultado de fundir falhos pendentes no texto da importação. */
data class PendingMerge(
    val text: String,
    /** Falhos que não couberam íntegros: continuam na fila. */
    val remainingPending: List<String>,
    /** true se o texto antigo foi cortado pelo teto na fusão. */
    val truncated: Boolean
)

/**
 * Falhos pendentes entram PRIMEIRO e só sai da fila o que coube
 * íntegro (linha inteira) no teto; excedente permanece enfileirado
 * para a próxima abertura — nunca cortado no meio nem descartado em
 * silêncio. Texto antigo vai depois e pode ser cortado (flag avisa).
 */
fun mergePendingFailed(
    currentText: String,
    pending: List<String>,
    capChars: Int = MAX_IMPORT_TEXT_CHARS,
    maxLinks: Int = MAX_IMPORT_LINKS
): PendingMerge {
    // Links já visíveis no texto atual ocupam vaga do teto de links
    // e não duplicam: pendente igual a um deles já está na prévia.
    val currentLinks = extractAllLinks(currentText).links
    val currentKeys = currentLinks.mapTo(HashSet()) { it.dedupeKey }
    val candidates = pending.distinct().filter { url ->
        linkDedupeKey(CapturedLinkKind.HTTP, url) !in currentKeys
    }
    val slots = (maxLinks - currentLinks.size).coerceAtLeast(0)
    // Espaço sem cortar o texto atual: re-fusão nunca expulsa falho
    // já fundido nem trunca o que já estava visível.
    val separator = if (currentText.isBlank()) 0 else 1
    var room = capChars - currentText.length - separator
    val fitted = mutableListOf<String>()
    for (url in candidates) {
        if (fitted.size >= slots) break
        val cost = url.length + if (fitted.isEmpty()) 0 else 1
        if (cost > room) break
        fitted += url
        room -= cost
    }
    val remaining = candidates.drop(fitted.size)
    val head = fitted.joinToString("\n")
    val text = when {
        head.isEmpty() -> currentText
        currentText.isBlank() -> head
        else -> head + "\n" + currentText
    }
    return PendingMerge(text, remaining, truncated = false)
}
