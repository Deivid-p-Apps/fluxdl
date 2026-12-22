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
const val DOM_MAX_JSON_CHARS = 256 * 1024
const val DOM_MAX_CANDIDATES = 200

/**
 * Script de varredura de DOM (evaluateJavascript, sem JavascriptInterface).
 * Retorna um array JSON de strings prefixadas: M| (mídia video/audio/source
 * de vídeo/áudio), D| (link com download) ou A| (link comum). Limita a 200.
 * Streams blob:/MSE não são capturados.
 */
const val DOM_SNIFF_SCRIPT = """(function(){try{
var out=[];var MAX=200;
function abs(u){try{var h=new URL(u,location.href).href;return /^https?:/i.test(h)?h:null}catch(e){return null}}
function add(p,u){if(out.length>=MAX)return;var h=abs(u);if(h)out.push(p+'|'+h)}
var m=document.querySelectorAll('video[src],audio[src],video source[src],audio source[src]');
for(var i=0;i<m.length&&out.length<MAX;i++){add('M',m[i].getAttribute('src')||m[i].src)}
var d=document.querySelectorAll('a[href][download]');
for(var k=0;k<d.length&&out.length<MAX;k++){add('D',d[k].getAttribute('href'))}
var a=document.querySelectorAll('a[href]:not([download])');
for(var j=0;j<a.length&&out.length<MAX;j++){var u=a[j].getAttribute('href');if(!u)continue;add('A',u)}
return out;
}catch(e){return [];}})()"""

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

/** Host em minúsculas de uma URL (sem porta). Parser tolerante a espaços/não-ASCII. */
fun hostFromUrl(url: String): String? {
    val trimmed = url.trim()
    val uriHost = try {
        java.net.URI(trimmed).host?.lowercase(Locale.ROOT)
    } catch (_: Exception) {
        null
    }
    if (!uriHost.isNullOrBlank()) return uriHost
    // Fallback manual: scheme://[user@]host[:porta]/...
    val schemeEnd = trimmed.indexOf("://")
    val afterScheme = if (schemeEnd >= 0) trimmed.substring(schemeEnd + 3) else trimmed
    val authority = afterScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    val host = if (hostPort.startsWith("[")) {
        hostPort.substringBefore(']').trimStart('[')
    } else {
        hostPort.substringBefore(':')
    }
    return host.trim().lowercase(Locale.ROOT)
        .takeIf { it.isNotBlank() && it.none { ch -> ch.isWhitespace() } }
}

/** Esquema http/https em minúsculas, ou null. */
fun schemeFromUrl(url: String): String? {
    val trimmed = url.trim()
    val idx = trimmed.indexOf("://")
    if (idx <= 0) return null
    val scheme = trimmed.substring(0, idx).lowercase(Locale.ROOT)
    return scheme.takeIf { it == "http" || it == "https" }
}

/**
 * Credenciais originais (Cookie/Authorization/Proxy-Authorization) só podem
 * seguir para o MESMO host e sem downgrade https -> http (subdomínio conta
 * como host diferente; sem PSL). Porta é ignorada (credencial é por host).
 */
fun isSameHostNoDowngrade(fromUrl: String, toUrl: String): Boolean {
    val fromHost = hostFromUrl(fromUrl) ?: return false
    val toHost = hostFromUrl(toUrl) ?: return false
    if (fromHost != toHost) return false
    val fromScheme = schemeFromUrl(fromUrl) ?: return false
    val toScheme = schemeFromUrl(toUrl) ?: return false
    return !(fromScheme == "https" && toScheme == "http")
}

/** Path de URL puro (vazio vira "/"); tolerante a espaços/não-ASCII. */
fun pathFromUrl(url: String): String {
    val trimmed = url.trim()
    val uriPath = try {
        java.net.URI(trimmed).rawPath
    } catch (_: Exception) {
        null
    }
    if (!uriPath.isNullOrEmpty()) {
        return if (uriPath.startsWith("/")) uriPath else "/$uriPath"
    }
    val schemeEnd = trimmed.indexOf("://")
    val afterScheme = if (schemeEnd >= 0) trimmed.substring(schemeEnd + 3) else trimmed
    val slash = afterScheme.indexOf('/')
    if (slash < 0) return "/"
    val path = afterScheme.substring(slash).substringBefore('?').substringBefore('#')
    return if (path.isEmpty()) "/" else path
}

/**
 * Regra RFC 6265 de path de cookie: igual, ou prefixo seguido de '/', ou
 * cookiePath terminando em '/'. Paths vazios normalizam para "/".
 */
fun cookiePathApplies(requestPath: String, cookiePath: String): Boolean {
    val rp = if (requestPath.isEmpty()) "/" else requestPath
    val cp = if (cookiePath.isEmpty()) "/" else cookiePath
    if (rp == cp) return true
    if (!rp.startsWith(cp)) return false
    if (cp.endsWith("/")) return true
    return rp.length > cp.length && rp[cp.length] == '/'
}

/** Parser JSON mínimo (objetos, arrays, strings, números, bool, null). */
private class MiniJson(private val s: String) {
    private var i = 0

    fun parse(): Any? {
        skipWs()
        val value = parseValue()
        skipWs()
        if (i != s.length) throw IllegalArgumentException("trailing")
        return value
    }

    private fun skipWs() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun parseValue(): Any? {
        skipWs()
        if (i >= s.length) throw IllegalArgumentException("eof")
        return when (val c = s[i]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> {
                expect("true")
                true
            }
            'f' -> {
                expect("false")
                false
            }
            'n' -> {
                expect("null")
                null
            }
            else -> {
                if (c == '-' || c.isDigit()) parseNumber()
                else throw IllegalArgumentException("unexpected")
            }
        }
    }

    private fun expect(word: String) {
        if (!s.startsWith(word, i)) throw IllegalArgumentException("token")
        i += word.length
    }

    private fun parseObject(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        i++
        skipWs()
        if (i < s.length && s[i] == '}') {
            i++
            return out
        }
        while (true) {
            skipWs()
            if (i >= s.length || s[i] != '"') throw IllegalArgumentException("key")
            val key = parseString()
            skipWs()
            if (i >= s.length || s[i] != ':') throw IllegalArgumentException("colon")
            i++
            val value = parseValue()
            out[key] = value
            skipWs()
            if (i >= s.length) throw IllegalArgumentException("object end")
            when (s[i]) {
                ',' -> i++
                '}' -> {
                    i++
                    return out
                }
                else -> throw IllegalArgumentException("object sep")
            }
        }
    }

    private fun parseArray(): List<Any?> {
        val out = ArrayList<Any?>()
        i++
        skipWs()
        if (i < s.length && s[i] == ']') {
            i++
            return out
        }
        while (true) {
            out.add(parseValue())
            skipWs()
            if (i >= s.length) throw IllegalArgumentException("array end")
            when (s[i]) {
                ',' -> i++
                ']' -> {
                    i++
                    return out
                }
                else -> throw IllegalArgumentException("array sep")
            }
        }
    }

    private fun parseString(): String {
        if (i >= s.length || s[i] != '"') throw IllegalArgumentException("string")
        i++
        val sb = StringBuilder()
        while (i < s.length) {
            val c = s[i++]
            if (c == '"') return sb.toString()
            if (c == '\\') {
                if (i >= s.length) throw IllegalArgumentException("escape")
                val e = s[i++]
                when (e) {
                    '"', '\\', '/' -> sb.append(e)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 > s.length) throw IllegalArgumentException("unicode")
                        val code = s.substring(i, i + 4).toIntOrNull(16)
                            ?: throw IllegalArgumentException("unicode hex")
                        sb.append(code.toChar())
                        i += 4
                    }
                    else -> throw IllegalArgumentException("escape char")
                }
            } else {
                sb.append(c)
            }
        }
        throw IllegalArgumentException("unterminated string")
    }

    private fun parseNumber(): Any {
        val start = i
        if (i < s.length && s[i] == '-') i++
        while (i < s.length && s[i].isDigit()) i++
        var isFloat = false
        if (i < s.length && s[i] == '.') {
            isFloat = true
            i++
            while (i < s.length && s[i].isDigit()) i++
        }
        if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
            isFloat = true
            i++
            if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
            while (i < s.length && s[i].isDigit()) i++
        }
        val token = s.substring(start, i)
        if (!isFloat) token.toLongOrNull()?.let { return it }
        return token.toDoubleOrNull() ?: throw IllegalArgumentException("number")
    }
}

/**
 * Extrai do cookies_json (host -> nome -> {value, secure, path, expires_at})
 * os cookies aplicáveis à URL alvo (host exato, Secure/Path RFC 6265/expiração).
 * Formato legado (valor string) ou JSON inválido/vazio retorna mapa vazio.
 * expires_at <= 0 ou null significa sem expiração.
 */
private fun jsonMapValue(map: Map<*, *>, key: String): Any? =
    map.entries.firstOrNull { (it.key as? String) == key }?.value

fun parseProbeCookiesForUrl(
    cookiesJson: String,
    targetUrl: String,
    nowEpochSeconds: Long
): Map<String, String> {
    if (cookiesJson.isBlank()) return emptyMap()
    val parsed = try {
        MiniJson(cookiesJson).parse()
    } catch (_: Exception) {
        return emptyMap()
    }
    val root = parsed as? Map<*, *> ?: return emptyMap()
    val host = hostFromUrl(targetUrl) ?: return emptyMap()
    val scheme = schemeFromUrl(targetUrl) ?: return emptyMap()
    val requestPath = pathFromUrl(targetUrl)
    val hostEntry = root.entries
        .firstOrNull { (it.key as? String)?.equals(host, ignoreCase = true) == true }
        ?.value as? Map<*, *> ?: return emptyMap()
    val out = LinkedHashMap<String, String>()
    for ((key, value) in hostEntry) {
        val name = key as? String ?: continue
        if (name.isBlank()) continue
        val obj = value as? Map<*, *> ?: continue
        val cookieValue = jsonMapValue(obj, "value") as? String ?: ""
        val secure = jsonMapValue(obj, "secure") as? Boolean ?: false
        if (secure && scheme == "http") continue
        val cookiePath = (jsonMapValue(obj, "path") as? String)?.ifBlank { "/" } ?: "/"
        if (!cookiePathApplies(requestPath, cookiePath)) continue
        val expiresAt = when (val raw = jsonMapValue(obj, "expires_at")) {
            is Number -> raw.toLong()
            else -> null
        }
        if (expiresAt != null && expiresAt > 0L && nowEpochSeconds >= expiresAt) continue
        out[name] = cookieValue
    }
    return out
}

/**
 * Combina os jars de cookies da 1ª e 2ª fase do probe para a URL final.
 * Ambos são filtrados por targetUrl (host exato, Secure/Path/expiração);
 * em conflito de nome o 2º probe sobrescreve o 1º.
 */
fun mergeProbeJarCookies(
    firstCookiesJson: String,
    secondCookiesJson: String,
    targetUrl: String,
    nowEpochSeconds: Long
): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    out.putAll(parseProbeCookiesForUrl(firstCookiesJson, targetUrl, nowEpochSeconds))
    out.putAll(parseProbeCookiesForUrl(secondCookiesJson, targetUrl, nowEpochSeconds))
    return out
}

data class ProbeResolution(
    val url: String,
    val fileName: String,
    val headersText: String
)

/** Retorna true se o resultado do probe ainda se aplica à URL atual do sheet. */
fun shouldApplyProbeResult(currentUrl: String, probedUrl: String): Boolean =
    currentUrl.trim() == probedUrl.trim()

private fun parseCookieHeaderPairs(raw: String?): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    if (raw.isNullOrBlank()) return out
    for (part in raw.split(';')) {
        val p = part.trim()
        if (p.isEmpty()) continue
        val eq = p.indexOf('=')
        if (eq <= 0) {
            out[p] = ""
        } else {
            val name = p.substring(0, eq).trim()
            if (name.isNotEmpty()) out[name] = p.substring(eq + 1).trim()
        }
    }
    return out
}

private fun formatCookieHeaderValue(cookies: Map<String, String>): String? {
    if (cookies.isEmpty()) return null
    return cookies.entries
        .sortedBy { it.key }
        .joinToString("; ") { (k, v) -> if (v.isEmpty()) k else "$k=$v" }
}

private fun extractCookieHeaderValue(headersText: String): String? {
    for (raw in headersText.lineSequence()) {
        val line = raw.trimEnd('\r')
        val idx = line.indexOf(':')
        if (idx > 0 && line.substring(0, idx).trim().equals("Cookie", ignoreCase = true)) {
            return line.substring(idx + 1).trim()
        }
    }
    return null
}

/** Remove/substitui apenas a linha Cookie:, preservando as demais. */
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

/**
 * Mescla cookies (CookieManager + jar do probe) nos headers atuais sem
 * descartar edições do usuário. Em cross-host/downgrade remove antes os
 * headers sensíveis originais (Cookie/Authorization/Proxy-Authorization).
 * Precedência: probeCookies (jar) > cookieForFinalHost > Cookie existente.
 */
fun mergeProbeCookiesIntoEditedHeaders(
    currentHeadersText: String,
    initialUrl: String,
    finalUrl: String,
    cookieForFinalHost: String?,
    probeCookies: Map<String, String>
): String {
    val start = initialUrl.trim()
    val target = finalUrl.trim().ifBlank { start }
    val sameHostSafe = isSameHostNoDowngrade(start, target)
    val base = if (sameHostSafe) {
        currentHeadersText
    } else {
        stripSensitiveHeadersForHostChange(currentHeadersText, null)
    }
    val existing = extractCookieHeaderValue(base)
    val merged = LinkedHashMap<String, String>()
    merged.putAll(parseCookieHeaderPairs(existing))
    merged.putAll(parseCookieHeaderPairs(cookieForFinalHost))
    for ((k, v) in probeCookies) {
        if (k.isNotBlank()) merged[k] = v
    }
    return replaceCookieHeader(base, formatCookieHeaderValue(merged))
}

private fun resolveProbeHeaders(
    currentUrl: String,
    currentHeadersText: String,
    finalUrl: String,
    cookieForFinalHost: String?,
    probeCookies: Map<String, String>
): String = mergeProbeCookiesIntoEditedHeaders(
    currentHeadersText, currentUrl, finalUrl, cookieForFinalHost, probeCookies
)

data class ProbeRetry(
    val url: String,
    val headers: Map<String, String>
)

/**
 * Monta a segunda fase quando o probe falha após redirect (ex.: 403 no CDN):
 * tenta diretamente a finalUrl com headers ajustados para o host final
 * (credenciais originais removidas se cross-host/downgrade; Cookie do
 * CookieManager + jar do probe mesclados).
 */
fun buildRetryAfterProbeRedirect(
    currentUrl: String,
    currentHeadersText: String,
    finalUrl: String,
    cookieForFinalHost: String?,
    probeCookies: Map<String, String> = emptyMap()
): ProbeRetry {
    val target = finalUrl.trim().ifBlank { currentUrl.trim() }
    val headerText = resolveProbeHeaders(
        currentUrl, currentHeadersText, target, cookieForFinalHost, probeCookies
    )
    return ProbeRetry(target, parseHeadersText(headerText))
}

/**
 * Lógica pura do sucesso do probe no sheet:
 * - URL passa a ser o final_url (se não vazio);
 * - em mudança de host/subdomínio ou downgrade https->http, remove
 *   Cookie/Authorization/Proxy-Authorization originais;
 * - Cookie final é a mescla, por nome, com precedência:
 *   jar do 2º probe > jar do 1º probe (carry) > CookieManager
 *   (cookieForFinalHost) > Cookie existente (Cookie existente só é mantido
 *   se o host for o mesmo e sem downgrade);
 * - nome: se o usuário editou, mantém; senão Content-Disposition do probe >
 *   nome vindo de Content-Disposition do listener > fileNameFromUrl(finalUrl)
 *   quando o nome atual é genérico (vazio/"download"/igual ao da URL inicial).
 */
fun resolveProbeOutcome(
    initialUrl: String,
    currentFileName: String,
    userEditedName: Boolean,
    currentHeadersText: String,
    finalUrl: String,
    contentDisposition: String?,
    cookieForFinalHost: String?,
    probeCookies: Map<String, String> = emptyMap(),
    nameFromDisposition: Boolean = false
): ProbeResolution {
    val start = initialUrl.trim()
    val resolvedUrl = finalUrl.trim().ifBlank { start }
    val headers = resolveProbeHeaders(
        start, currentHeadersText, resolvedUrl, cookieForFinalHost, probeCookies
    )

    val fileName = if (userEditedName) {
        currentFileName
    } else {
        val disp = fileNameFromContentDisposition(contentDisposition)
        val fromStartUrl = fileNameFromUrl(start)
        val generic = currentFileName.isBlank() ||
            currentFileName == "download" ||
            currentFileName == fromStartUrl
        when {
            disp != null && disp.isNotBlank() -> disp
            nameFromDisposition && currentFileName.isNotBlank() -> currentFileName
            generic -> sanitizeFileName(fileNameFromUrl(resolvedUrl))
            else -> currentFileName
        }
    }
    return ProbeResolution(url = resolvedUrl, fileName = fileName, headersText = headers)
}

/**
 * Interpreta o array JSON retornado pelo scan de DOM do WebView. Cada item é
 * uma string "M|url" (mídia: video/audio/source, sempre incluída),
 * "D|url" (link com atributo download, sempre incluído) ou "A|url" (link
 * comum, incluído só se isDownloadableUrl(url)). URLs relativas são
 * resolvidas contra pageUrl como fallback (o JS já resolve com new URL).
 */
fun extractDomCandidates(json: String, pageUrl: String): List<String> {
    val out = LinkedHashSet<String>()
    if (json.length > DOM_MAX_JSON_CHARS) return emptyList()
    var i = 0
    while (i < json.length) {
        if (json[i] != '"') {
            i++
            continue
        }
        i++
        val sb = StringBuilder()
        while (i < json.length && json[i] != '"') {
            val c = json[i]
            if (c == '\\' && i + 1 < json.length) {
                val n = json[i + 1]
                when (n) {
                    '"', '\\', '/' -> {
                        sb.append(n)
                        i += 2
                    }
                    'n' -> {
                        sb.append('\n')
                        i += 2
                    }
                    'r' -> {
                        sb.append('\r')
                        i += 2
                    }
                    't' -> {
                        sb.append('\t')
                        i += 2
                    }
                    'u' -> {
                        if (i + 5 < json.length) {
                            val code = json.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                i += 2
                            }
                        } else {
                            i += 2
                        }
                    }
                    else -> {
                        sb.append(n)
                        i += 2
                    }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        i++
        val raw = sb.toString()
        val prefix = when {
            raw.startsWith("M|") -> "M"
            raw.startsWith("D|") -> "D"
            raw.startsWith("A|") -> "A"
            else -> continue
        }
        val urlPart = raw.substring(2).trim()
        if (urlPart.isEmpty()) continue
        val url = if (isHttpUrl(urlPart)) {
            urlPart
        } else {
            try {
                java.net.URI(pageUrl).resolve(urlPart).toString()
            } catch (_: Exception) {
                null
            }
        } ?: continue
        if (!isHttpUrl(url)) continue
        if (prefix == "A" && !isDownloadableUrl(url)) continue
        out.add(url)
        if (out.size >= DOM_MAX_CANDIDATES) break
    }
    return out.toList()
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

/** Adiciona um lote de URLs em uma passada (HashSet evita O(n²)). */
fun addSniffCandidates(
    current: List<SniffedLink>,
    urls: List<String>,
    pageUrl: String = ""
): List<SniffedLink> {
    if (urls.isEmpty()) return current
    val seen = HashSet<String>(current.size + urls.size)
    for (entry in current) seen.add(entry.url)
    val out = current.toMutableList()
    val cleanPage = pageUrl.trim()
    for (raw in urls) {
        val u = raw.trim()
        if (!isHttpUrl(u)) continue
        if (seen.add(u)) {
            out.add(SniffedLink(u, deriveDownloadFileName(u, null), cleanPage))
        }
    }
    return if (out.size > BROWSER_MAX_SNIFFED) out.takeLast(BROWSER_MAX_SNIFFED) else out
}
