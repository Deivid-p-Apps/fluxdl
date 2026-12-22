package com.deividpapps.fluxdl.data

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * Lógica pura do navegador interno (testável em JVM, sem android.*).
 *
 * Decisões simples e documentadas:
 * - Entrada com esquema http/https é aceita (esquema em minúsculas, espaços -> %20).
 * - Entrada sem esquema que parece host (contém '.' ou é localhost) ganha https://
 *   (localhost ganha http:// para dev servers locais).
 * - Tabs/quebras de linha internos são removidos antes da normalização.
 * - Qualquer outra coisa (com espaço ou palavra solta) vira busca web no Google.
 */

const val BROWSER_HOME_URL = "https://www.google.com/"
const val BROWSER_SEARCH_URL_PREFIX = "https://www.google.com/search?q="
const val BROWSER_MAX_HISTORY = 50
const val BROWSER_MAX_SNIFFED = 100

const val FALLBACK_DESKTOP_USER_AGENT: String =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

val BROWSER_DOWNLOADABLE_EXTENSIONS: Set<String> = setOf(
    "mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "wmv", "flv", "m3u8", "mpd", "m4s",
    "mp3", "m4a", "ogg", "wav", "flac", "opus", "aac",
    "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst",
    "apk", "xapk", "apks",
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt",
    "txt", "csv", "md", "epub", "dmg", "iso", "img", "bin", "exe"
)

private val SCHEME_REGEX = Regex("^(https?)://", RegexOption.IGNORE_CASE)
private val HOST_CANDIDATE_REGEX = Regex("^[A-Za-z0-9._-]+(?::[0-9]{1,5})?$")

private fun indexOfIgnoreCase(haystack: String, needle: String): Int {
    if (needle.isEmpty()) return 0
    val last = haystack.length - needle.length
    for (i in 0..last) {
        if (haystack.regionMatches(i, needle, 0, needle.length, ignoreCase = true)) return i
    }
    return -1
}

private fun percentDecodeUtf8(value: String): String {
    // No filename* ('+' é literal, não espaço), protege '+' antes do URLDecoder.
    return try {
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        value
    }
}

private fun formEncode(value: String): String {
    return try {
        URLEncoder.encode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }
}

/** Normaliza o texto da barra de endereço. Null apenas para entrada em branco. */
fun normalizeBrowserInput(raw: String): String? {
    // Tabs/quebras de linha internos (colados por engano) são removidos.
    val input = raw.filterNot { it == '\t' || it == '\n' || it == '\r' }.trim()
    if (input.isBlank()) return null

    val schemeMatch = SCHEME_REGEX.find(input)
    if (schemeMatch != null) {
        val scheme = schemeMatch.groupValues[1].lowercase(Locale.ROOT)
        val rest = input.substring(schemeMatch.value.length)
        if (rest.isBlank()) return null
        return scheme + "://" + rest.replace(" ", "%20")
    }

    val hasSpace = input.any { it.isWhitespace() }
    if (!hasSpace) {
        val hostEnd = input.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) input.length else it }
        val host = input.substring(0, hostEnd)
        val hostNoPort = host.substringBefore(':')
        val isLocalhost = hostNoPort.equals("localhost", ignoreCase = true)
        val looksLikeHost = HOST_CANDIDATE_REGEX.matches(host) &&
            (hostNoPort.contains('.') || isLocalhost) &&
            !hostNoPort.startsWith(".") && !hostNoPort.endsWith(".")
        if (looksLikeHost) {
            // Localhost normalmente roda em HTTP (dev servers locais).
            val scheme = if (isLocalhost) "http" else "https"
            return "$scheme://" + input.replace(" ", "%20")
        }
    }

    return BROWSER_SEARCH_URL_PREFIX + formEncode(input)
}

/** Extensão (minúscula, sem ponto) do caminho da URL, ou null se não houver. */
fun extensionFromUrl(url: String): String? {
    val noQuery = url.substringBefore('?').substringBefore('#')
    val schemeEnd = noQuery.indexOf("://")
    val afterScheme = if (schemeEnd >= 0) noQuery.substring(schemeEnd + 3) else noQuery
    val slash = afterScheme.indexOf('/')
    if (slash < 0) return null
    val last = afterScheme.substring(slash + 1).substringAfterLast('/')
    val dot = last.lastIndexOf('.')
    if (dot <= 0 || dot == last.lastIndex) return null
    val ext = last.substring(dot + 1).lowercase(Locale.ROOT)
    return ext.ifBlank { null }
}

fun isHttpUrl(url: String): Boolean {
    val lower = url.trim().lowercase(Locale.ROOT)
    return lower.startsWith("http://") || lower.startsWith("https://")
}

fun isDownloadableUrl(url: String): Boolean {
    if (!isHttpUrl(url)) return false
    return extensionFromUrl(url) in BROWSER_DOWNLOADABLE_EXTENSIONS
}

fun isDownloadableContentType(contentType: String?): Boolean {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return false
    if (type.startsWith("video/") || type.startsWith("audio/")) return true
    return type in setOf(
        "application/zip", "application/x-zip-compressed",
        "application/x-rar-compressed", "application/vnd.rar",
        "application/x-7z-compressed", "application/pdf",
        "application/octet-stream",
        "application/vnd.android.package-archive",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/x-tar", "application/gzip",
        "application/x-mpegurl", "application/vnd.apple.mpegurl",
        "application/dash+xml", "application/x-matroska",
        "application/x-iso9660-image"
    )
}

fun isAttachmentDisposition(contentDisposition: String?): Boolean =
    contentDisposition?.trim()?.lowercase(Locale.ROOT)?.startsWith("attachment") == true

/**
 * Verdadeiro quando a requisição/resposta parece um arquivo baixável:
 * extensão conhecida, Content-Disposition attachment ou Content-Type de mídia/arquivo.
 * Retorna null-safe para valores ausentes.
 */
fun isLikelyDownload(
    url: String,
    contentDisposition: String? = null,
    contentType: String? = null
): Boolean {
    if (!isHttpUrl(url)) return false
    if (isAttachmentDisposition(contentDisposition)) return true
    if (isDownloadableContentType(contentType)) return true
    return isDownloadableUrl(url)
}

/**
 * Nome de arquivo a partir de Content-Disposition.
 * Suporta filename*=UTF-8''percent-encoded e filename="aspas" / filename=token.
 * Retorna null quando não há nome aproveitável.
 */
fun fileNameFromContentDisposition(contentDisposition: String?): String? {
    val header = contentDisposition?.trim().orEmpty()
    if (header.isBlank()) return null

    // filename* tem prioridade (RFC 5987).
    val starIndex = indexOfIgnoreCase(header, "filename*=")
    if (starIndex >= 0) {
        var rest = header.substring(starIndex + "filename*=".length).trim()
        val semi = rest.indexOf(';')
        if (semi >= 0) rest = rest.substring(0, semi).trim()
        // Formato: charset'idioma'valor-codificado
        val firstQuote = rest.indexOf('\'')
        val secondQuote = if (firstQuote >= 0) rest.indexOf('\'', firstQuote + 1) else -1
        val encoded = if (secondQuote >= 0) rest.substring(secondQuote + 1) else rest
        val decoded = percentDecodeUtf8(encoded.trim().trim('"'))
        val clean = sanitizeFileName(decoded.substringAfterLast('/').substringAfterLast('\\'))
        if (decoded.isNotBlank() && clean.isNotBlank()) return clean
    }

    // filename= com aspas (com escapes) ou token simples.
    val idx = indexOfIgnoreCase(header, "filename=")
    if (idx < 0) return null
    var rest = header.substring(idx + "filename=".length).trimStart()
    if (rest.startsWith("\"")) {
        val sb = StringBuilder()
        var i = 1
        while (i < rest.length) {
            val c = rest[i]
            if (c == '\\' && i + 1 < rest.length) {
                sb.append(rest[i + 1])
                i += 2
            } else if (c == '"') {
                break
            } else {
                sb.append(c)
                i++
            }
        }
        val name = sb.toString().trim()
        if (name.isBlank()) return null
        return sanitizeFileName(name.substringAfterLast('/').substringAfterLast('\\'))
    }
    val tokenEnd = rest.indexOf(';').let { if (it < 0) rest.length else it }
    val name = rest.substring(0, tokenEnd).trim().trim('"')
    if (name.isBlank()) return null
    return sanitizeFileName(name.substringAfterLast('/').substringAfterLast('\\'))
}

/** Nome para baixar: Content-Disposition > último segmento da URL > "download". */
fun deriveDownloadFileName(url: String, contentDisposition: String?): String {
    fileNameFromContentDisposition(contentDisposition)?.let { return sanitizeFileName(it) }
    return sanitizeFileName(fileNameFromUrl(url))
}

/** Monta os headers que o motor Rust deve usar (ordem estável, só presentes). */
fun buildBrowserHeaders(
    userAgent: String?,
    cookie: String?,
    referer: String?
): Map<String, String> {
    // Remove CR/LF (o motor Rust rejeita valores com quebra de linha).
    fun clean(value: String?): String? = value
        ?.replace("\r", "")
        ?.replace("\n", "")
        ?.trim()
        ?.takeIf { it.isNotBlank() }

    val out = LinkedHashMap<String, String>()
    clean(userAgent)?.let { out["User-Agent"] = it }
    clean(cookie)?.let { out["Cookie"] = it }
    clean(referer)?.let { out["Referer"] = it }
    return out
}

fun headersToText(headers: Map<String, String>): String =
    headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }

private val HEADER_NAME_REGEX = Regex("^[A-Za-z0-9!#\$%&'*+.^_`|~-]+\$")

/** Nome de header HTTP válido (token RFC 7230, sem ':' nem espaços). */
fun isValidHeaderName(name: String): Boolean =
    name.isNotEmpty() && HEADER_NAME_REGEX.matches(name)

/**
 * Converte o texto "Chave: valor" (um por linha) em mapa, ignorando linhas
 * inválidas. O split é no primeiro ':' (valores podem conter ':').
 */
fun parseHeadersText(text: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (raw in text.lineSequence()) {
        val line = raw.trimEnd('\r')
        if (line.isBlank()) continue
        val idx = line.indexOf(':')
        if (idx <= 0) continue
        val name = line.substring(0, idx).trim()
        if (!isValidHeaderName(name)) continue
        out[name] = line.substring(idx + 1).trim()
    }
    return out
}

/** Retorna a primeira linha/nome de header inválido, ou null se tudo válido. */
fun invalidHeaderLine(text: String): String? {
    for (raw in text.lineSequence()) {
        val line = raw.trimEnd('\r')
        if (line.isBlank()) continue
        val idx = line.indexOf(':')
        if (idx <= 0) return line.trim()
        val name = line.substring(0, idx).trim()
        if (!isValidHeaderName(name)) return name
        val value = line.substring(idx + 1)
        if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) return name
    }
    return null
}

/** Host em minúsculas de uma URL (sem porta), ou null se não for possível. */
fun hostFromUrl(url: String): String? {
    return try {
        java.net.URI(url.trim()).host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}

/**
 * Substitui/remove a linha `Cookie:` do texto de headers (case-insensitive),
 * preservando as demais linhas. Usado quando o probe muda de host.
 */
fun replaceCookieHeader(headersText: String, cookie: String?): String {
    val kept = headersText.lineSequence()
        .filter { it.isNotBlank() }
        .filterNot { line ->
            val idx = line.indexOf(':')
            idx > 0 && line.substring(0, idx).trim().equals("Cookie", ignoreCase = true)
        }
        .toMutableList()
    if (!cookie.isNullOrBlank()) {
        kept.add("Cookie: ${cookie.trim()}")
    }
    return kept.joinToString("\n")
}

private const val MASKED_HEADER_VALUE = "••••"

private val SENSITIVE_HEADER_NAMES = setOf("cookie", "authorization", "proxy-authorization")

/** Mascara valores de headers sensíveis (Cookie/Authorization/Proxy-Authorization). */
fun maskSensitiveHeaders(headers: Map<String, String>): Map<String, String> {
    return headers.mapValues { (name, value) ->
        if (name.trim().lowercase(Locale.ROOT) in SENSITIVE_HEADER_NAMES) {
            if (value.isBlank()) "" else MASKED_HEADER_VALUE
        } else {
            value
        }
    }
}

/**
 * Ao trocar de host (ex.: final_url do probe), remove Cookie/Authorization/
 * Proxy-Authorization antigos; adiciona o Cookie do novo host se houver.
 */
fun stripSensitiveHeadersForHostChange(headersText: String, newCookie: String?): String {
    val kept = headersText.lineSequence()
        .filter { it.isNotBlank() }
        .filterNot { line ->
            val idx = line.indexOf(':')
            idx > 0 &&
                line.substring(0, idx).trim().lowercase(Locale.ROOT) in SENSITIVE_HEADER_NAMES
        }
        .toMutableList()
    if (!newCookie.isNullOrBlank()) {
        kept.add("Cookie: ${newCookie.trim()}")
    }
    return kept.joinToString("\n")
}

/** Remove o marcador "; wv" do UA padrão do WebView (páginas tratam como app). */
fun mobileUserAgentFrom(webViewUserAgent: String): String =
    webViewUserAgent.replace("; wv", "").trim().ifBlank { webViewUserAgent }

/**
 * Deriva um UA desktop do UA mobile trocando o primeiro grupo entre parênteses
 * por "X11; Linux x86_64" e removendo o token "Mobile". Sem parênteses, usa fallback.
 */
fun desktopUserAgentFrom(mobileUserAgent: String): String {
    val ua = mobileUserAgent.trim()
    if (ua.isBlank()) return FALLBACK_DESKTOP_USER_AGENT
    val open = ua.indexOf('(')
    val close = ua.indexOf(')')
    if (open < 0 || close <= open) return FALLBACK_DESKTOP_USER_AGENT
    val before = ua.substring(0, open)
    val after = ua.substring(close + 1).replace(" Mobile ", " ")
    return (before + "(X11; Linux x86_64)" + after).trim()
}

// ---------------------------------------------------------------------------
// Histórico (persistido codificado em String nas SharedPreferences via AppSettings)
// Formato por entrada: urlCodificada TAB tituloCodificado TAB timestamp
// Entradas separadas por '\n'. URLEncoder garante que TAB/newline nunca aparecem.
// ---------------------------------------------------------------------------

data class BrowserHistoryEntry(
    val url: String,
    val title: String,
    val visitedAtMs: Long
)

fun encodeBrowserHistory(entries: List<BrowserHistoryEntry>): String =
    entries.joinToString("\n") { entry ->
        formEncode(entry.url) + "\t" + formEncode(entry.title) + "\t" + entry.visitedAtMs.toString()
    }

fun decodeBrowserHistory(encoded: String): List<BrowserHistoryEntry> {
    if (encoded.isBlank()) return emptyList()
    val out = mutableListOf<BrowserHistoryEntry>()
    for (line in encoded.lineSequence()) {
        if (line.isBlank()) continue
        val parts = line.split("\t")
        if (parts.size != 3) continue
        val url = try {
            URLDecoder.decode(parts[0], "UTF-8")
        } catch (_: Exception) {
            parts[0]
        }
        if (url.isBlank()) continue
        val title = try {
            URLDecoder.decode(parts[1], "UTF-8")
        } catch (_: Exception) {
            parts[1]
        }
        val ts = parts[2].toLongOrNull() ?: 0L
        out.add(BrowserHistoryEntry(url, title, ts))
    }
    return out.take(BROWSER_MAX_HISTORY)
}

/** Insere/move para o topo (mais recente primeiro), deduplicando por URL e cortando em 50. */
fun addBrowserHistoryEntry(
    current: List<BrowserHistoryEntry>,
    entry: BrowserHistoryEntry
): List<BrowserHistoryEntry> {
    if (entry.url.isBlank()) return current
    val withoutSame = current.filter { it.url != entry.url }
    return (listOf(entry) + withoutSame).take(BROWSER_MAX_HISTORY)
}

// ---------------------------------------------------------------------------
// Sniff de links encontrados na página
// ---------------------------------------------------------------------------

data class SniffedLink(
    val url: String,
    val fileName: String,
    val pageUrl: String = ""
)

/**
 * Acrescenta candidato distinto (por URL), preservando ordem, a página de
 * origem (`pageUrl`, usada como Referer) e o teto de tamanho.
 */
fun addSniffCandidate(
    current: List<SniffedLink>,
    url: String,
    pageUrl: String = ""
): List<SniffedLink> {
    val trimmed = url.trim()
    if (!isHttpUrl(trimmed)) return current
    if (current.any { it.url == trimmed }) return current
    // Mantém os candidatos mais recentes quando atinge o teto.
    return (current + SniffedLink(trimmed, deriveDownloadFileName(trimmed, null), pageUrl.trim()))
        .takeLast(BROWSER_MAX_SNIFFED)
}
