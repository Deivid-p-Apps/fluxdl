package com.deividpapps.fluxdl.data

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

private val URL_IN_TITLE_REGEX by lazy {
    // Negação explícita: \S é Unicode no ICU e ASCII na JVM.
    // Caixa por classe ASCII explícita, sem IGNORE_CASE: no ICU
    // ele dobra Unicode (ſ casa com s) e na JVM é ASCII — o
    // mesmo padrão casaria textos diferentes nos dois motores.
    Regex(
        "[Hh][Tt][Tt][Pp][Ss]?://[^ \\t\\n\\f\\r\u00A0\u1680" +
            "\u2000-\u200A\u202F\u205F\u3000]+"
    )
}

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

const val BROWSER_SEARCH_URL_PREFIX = "https://www.google.com/search?q="
const val BROWSER_MAX_HISTORY = 50
const val BROWSER_MAX_SNIFFED = 100
const val DOM_MAX_JSON_CHARS = 256 * 1024
const val DOM_MAX_CANDIDATES = 200

/**
 * Script de varredura de DOM (evaluateJavascript, sem JavascriptInterface).
 * Retorna um array JSON de strings prefixadas: V| (vídeo com poster/título/
 * duração/mime, um item por candidato do <video>), M| (mídia com mime),
 * D| (link com download) ou A| (link comum). Atravessa shadow DOM aberto
 * e iframe same-origin (teto de 40 raízes); iframe cross-origin é
 * inacessível por desenho da plataforma. Limita a 200 itens.
 * Streams blob:/MSE não são capturados.
 */
const val DOM_SNIFF_SCRIPT = """(function(){try{
var out=[];var MAX=200;
function abs(u,base){if(!u||!String(u).trim())return null;try{var h=new URL(u,base||location.href).href;return /^https?:/i.test(h)?h:null}catch(e){return null}}
function add(p,u,base){if(out.length>=MAX)return;var h=abs(u,base);if(h)out.push(p+'|'+h)}
function clean(s){return (s||'').replace(/[|\n\r]/g,' ').trim().slice(0,120)}
var roots=[document];var seenRoots=[document];
for(var ri=0;ri<roots.length&&roots.length<40;ri++){
var root=roots[ri];
var all=root.querySelectorAll('*');
var lim=Math.min(all.length,5000);
for(var ai=0;ai<lim&&roots.length<40;ai++){
if(all[ai].shadowRoot&&seenRoots.indexOf(all[ai].shadowRoot)<0){seenRoots.push(all[ai].shadowRoot);roots.push(all[ai].shadowRoot)}
if(all[ai].tagName==='IFRAME'){try{var d=all[ai].contentDocument;if(d&&seenRoots.indexOf(d)<0){seenRoots.push(d);roots.push(d)}}catch(e){}}
}}
for(var rj=0;rj<roots.length&&out.length<MAX;rj++){
var doc=roots[rj];
var base=doc.baseURI||location.href;
var docTitle=doc.title||document.title;
var vids=doc.querySelectorAll('video');
for(var vi=0;vi<vids.length&&out.length<MAX;vi++){var v=vids[vi];
var cands=[[v.currentSrc||'',''],[v.getAttribute('src')||'',v.getAttribute('type')||'']];
var sos=v.querySelectorAll('source[src]');
for(var si=0;si<sos.length;si++)cands.push([sos[si].getAttribute('src')||'',sos[si].getAttribute('type')||'']);
var poster=abs(v.getAttribute('poster')||'',base)||'';
var dur=(isFinite(v.duration)&&v.duration>0)?Math.round(v.duration):'';
var title=clean(v.getAttribute('title')||v.getAttribute('aria-label')||docTitle);
var emitted=0;var seenC=[];
for(var ci=0;ci<cands.length&&emitted<4&&out.length<MAX;ci++){
var h=abs(cands[ci][0],base);if(!h||seenC.indexOf(h)>=0)continue;
if(/\.(ts|m4s|aac|vtt|srt)([?#]|$)/i.test(h))continue;
seenC.push(h);
out.push('V|'+h+'|'+poster+'|'+title+'|'+dur+'|'+clean(cands[ci][1]));emitted++}}
var m=doc.querySelectorAll('audio[src],audio source[src],video source[src]');
for(var i=0;i<m.length&&out.length<MAX;i++){
var mh=abs(m[i].getAttribute('src')||m[i].src||'',base);
if(mh)out.push('M|'+mh+'|'+clean(m[i].getAttribute('type')||''))}
var d=doc.querySelectorAll('a[href][download]');
for(var k=0;k<d.length&&out.length<MAX;k++){add('D',d[k].getAttribute('href'),base)}
var a=doc.querySelectorAll('a[href]:not([download])');
for(var j=0;j<a.length&&out.length<MAX;j++){var u=a[j].getAttribute('href');if(!u)continue;add('A',u,base)}
}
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

// Classe ASCII explícita em vez de IGNORE_CASE (ICU dobra
// Unicode: ſ casaria com s no Android e não no teste JVM).
private val SCHEME_REGEX by lazy {
    Regex("^([Hh][Tt][Tt][Pp][Ss]?)://")
}
private val HOST_CANDIDATE_REGEX by lazy { Regex("^[A-Za-z0-9._-]+(?::[0-9]{1,5})?$") }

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
    // Sem lowercase da URL inteira: roda por sub-requisição.
    var start = 0
    while (start < url.length && url[start].isWhitespace()) start++
    return url.regionMatches(start, "http://", 0, 7, ignoreCase = true) ||
        url.regionMatches(start, "https://", 0, 8, ignoreCase = true)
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

/**
 * Monta os headers que o motor Rust deve usar (ordem estável, só
 * presentes). Com [destinationUrl], o Referer é reduzido pela política
 * de destino ([refererForDestination]): cross-host só origem,
 * downgrade suprime — caminho/query da página não vaza pra outro site.
 */
fun buildBrowserHeaders(
    userAgent: String?,
    cookie: String?,
    referer: String?,
    destinationUrl: String? = null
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
    val safeReferer = if (destinationUrl != null) {
        refererForDestination(referer, destinationUrl)
    } else {
        clean(referer)
    }
    clean(safeReferer)?.let { out["Referer"] = it }
    return out
}

fun headersToText(headers: Map<String, String>): String =
    headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }

private val HEADER_NAME_REGEX by lazy { Regex("^[A-Za-z0-9!#\$%&'*+.^_`|~-]+\$") }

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

/**
 * Host em minúsculas de uma URL (sem porta). Parser manual tolerante a
 * espaços/não-ASCII no caminho: scheme://[user@]host[:porta]/... — sem
 * URI.parse, que era custo por sub-requisição no caminho quente.
 */
fun hostFromUrl(url: String): String? {
    val trimmed = url.trim()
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

private fun defaultPort(scheme: String): Int = if (scheme == "https") 443 else 80

/** Porta efetiva da URL (explícita ou padrão do esquema), ou null. */
fun effectivePortFromUrl(url: String): Int? {
    val scheme = schemeFromUrl(url) ?: return null
    val trimmed = url.trim()
    val afterScheme = trimmed.substring(trimmed.indexOf("://") + 3)
    val authority = afterScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')
    val portText = if (authority.startsWith("[")) {
        authority.substringAfter(']', "").removePrefix(":")
    } else {
        authority.substringAfter(':', "")
    }
    if (portText.isEmpty()) return defaultPort(scheme)
    return portText.toIntOrNull()?.takeIf { it in 1..65535 }
}

/**
 * Credenciais originais só podem seguir para o MESMO host, MESMA porta
 * efetiva e sem downgrade https -> http (subdomínio conta como host
 * diferente; sem PSL). Trocar de porta é trocar de origem, com uma
 * exceção: upgrade http->https nas portas padrão (80 -> 443). Espelha
 * `is_same_host_no_downgrade` do motor.
 */
fun isSameHostNoDowngrade(fromUrl: String, toUrl: String): Boolean {
    val fromHost = hostFromUrl(fromUrl) ?: return false
    val toHost = hostFromUrl(toUrl) ?: return false
    if (fromHost != toHost) return false
    val fromScheme = schemeFromUrl(fromUrl) ?: return false
    val toScheme = schemeFromUrl(toUrl) ?: return false
    if (fromScheme == "https" && toScheme == "http") return false
    val fromPort = effectivePortFromUrl(fromUrl) ?: return false
    val toPort = effectivePortFromUrl(toUrl) ?: return false
    return fromPort == toPort ||
        (fromPort == defaultPort(fromScheme) && toPort == defaultPort(toScheme))
}

/**
 * Path de URL puro (vazio vira "/"), percent-encoding preservado como
 * veio. Parser manual: roda por sub-requisição e URI.parse alocava e
 * validava a URL inteira só pra extrair o caminho.
 */
fun pathFromUrl(url: String): String {
    val trimmed = url.trim()
    if (trimmed.startsWith("/")) {
        val path = trimmed.substringBefore('?').substringBefore('#')
        return path.ifEmpty { "/" }
    }
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd < 0) {
        // Relativo sem barra inicial: mesmo resultado do parser antigo.
        val relative = trimmed.substringBefore('?').substringBefore('#')
        return if (relative.isEmpty()) "/" else "/$relative"
    }
    val afterScheme = trimmed.substring(schemeEnd + 3)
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
        stripSensitiveHeadersForHostChange(currentHeadersText, null, schemeFromUrl(target))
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
 * Texto honesto do resultado do probe na folha de novo download.
 * Confirmado (GET Range provou): tamanho como fato. NÃO confirmado
 * (fallback pela dica do HEAD, 206/416 malformado): o tamanho da
 * dica NUNCA aparece como fato — "Tamanho não confirmado: ~X" com o
 * motivo do motor, ou sem número quando nem a dica existe.
 */
fun probeInfoText(
    totalBytes: Long,
    supportsRanges: Boolean,
    contentType: String?,
    confirmed: Boolean,
    unconfirmedReason: String?,
    rangesYes: String,
    rangesNo: String,
    sizeDetectedFmt: String,
    probeDetailsFmt: String,
    unconfirmedSizeFmt: String,
    unconfirmedSizeMimeFmt: String,
    unconfirmedUnknownFmt: String,
    unconfirmedUnknownMimeFmt: String
): String {
    val ranges = if (supportsRanges) rangesYes else rangesNo
    val mime = contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() }
    val base = if (confirmed) {
        val size = formatBytes(totalBytes)
        if (mime != null) probeDetailsFmt.format(size, ranges, mime)
        else sizeDetectedFmt.format(size, ranges)
    } else if (totalBytes >= 0) {
        val size = formatBytes(totalBytes)
        if (mime != null) unconfirmedSizeMimeFmt.format(size, ranges, mime)
        else unconfirmedSizeFmt.format(size, ranges)
    } else {
        if (mime != null) unconfirmedUnknownMimeFmt.format(ranges, mime)
        else unconfirmedUnknownFmt.format(ranges)
    }
    val reason = unconfirmedReason?.trim()?.takeIf { it.isNotBlank() }
    return if (!confirmed && reason != null) "$base ($reason)" else base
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
        // Nome digitado manualmente pelo usuário nunca é sobrescrito.
        currentFileName
    } else {
        val disp = fileNameFromContentDisposition(contentDisposition)
        val fromFinalUrl = sanitizeFileName(fileNameFromUrl(resolvedUrl))
        val fromStartUrl = fileNameFromUrl(start)
        // Nome "genérico" inclui o slug derivado da URL inicial (ex.:
        // "eUKk81er8b" do VikingFile): ele NÃO pode bloquear a troca pelo
        // nome real da URL final após os redirects.
        val generic = currentFileName.isBlank() ||
            currentFileName == "download" ||
            currentFileName == fromStartUrl ||
            !currentFileName.contains('.')
        when {
            disp != null && disp.isNotBlank() -> disp
            nameFromDisposition && currentFileName.isNotBlank() -> currentFileName
            // URL final com nome de arquivo de verdade (com extensão) vence
            // qualquer nome derivado/slug; sem extensão, só vence genérico.
            fromFinalUrl != "download" &&
                (fromFinalUrl.contains('.') || generic) -> fromFinalUrl
            currentFileName.isNotBlank() -> currentFileName
            else -> fromFinalUrl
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
        // M|url|mime: o mime é pro extractDomVideos; aqui só a URL.
        val urlPart = raw.substring(2).substringBefore('|').trim()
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

private val SENSITIVE_HEADER_NAMES = setOf(
    "cookie", "set-cookie", "authorization", "proxy-authorization",
    "www-authenticate", "proxy-authenticate"
)

private val SENSITIVE_HEADER_SEGMENTS = setOf(
    "auth", "token", "secret", "password", "passwd", "credential",
    "credentials", "session", "signature", "apikey", "key"
)

/** Header cujo valor é segredo (espelha `is_sensitive_header` do motor). */
fun isSensitiveHeader(name: String): Boolean {
    val lower = name.trim().lowercase(Locale.ROOT)
    if (lower in SENSITIVE_HEADER_NAMES) return true
    return lower.split('-', '_').any { it in SENSITIVE_HEADER_SEGMENTS }
}

/** Mascara valores de headers sensíveis (credencial/token/sessão). */
fun maskSensitiveHeaders(headers: Map<String, String>): Map<String, String> {
    return headers.mapValues { (name, value) ->
        if (isSensitiveHeader(name)) {
            if (value.isBlank()) "" else MASKED_HEADER_VALUE
        } else {
            value
        }
    }
}

/** Headers que podem viajar para outro host (espelha a allowlist do motor). */
private val CROSS_HOST_HEADER_ALLOWLIST = setOf(
    "accept", "accept-language", "user-agent", "cache-control",
    "pragma", "dnt", "upgrade-insecure-requests"
)

/**
 * Ao trocar de host (ex.: final_url do probe), mantém só a allowlist
 * cross-host (qualquer header customizado pode carregar segredo);
 * adiciona o Cookie do novo host se houver.
 */
fun stripSensitiveHeadersForHostChange(
    headersText: String,
    newCookie: String?,
    targetScheme: String? = null
): String {
    val kept = headersText.lineSequence()
        .filter { it.isNotBlank() }
        .mapNotNull { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) return@mapNotNull line
            val name = line.substring(0, idx).trim().lowercase(Locale.ROOT)
            when {
                name in CROSS_HOST_HEADER_ALLOWLIST -> line
                // Referer vira só a origem derivada do valor (anti-hotlink
                // sem vazar token); https -> http é suprimido (downgrade).
                name == "referer" -> {
                    val value = line.substring(idx + 1).trim()
                    val origin = try {
                        val uri = java.net.URI(value)
                        val scheme = uri.scheme?.lowercase(Locale.ROOT)
                        if ((scheme == "http" || scheme == "https") && uri.host != null &&
                            !(scheme == "https" && targetScheme == "http")
                        ) {
                            val port = if (uri.port > 0) ":${uri.port}" else ""
                            // IPv6 precisa de colchetes na origem
                            // (http://::1:8080/ é inválido) e
                            // URI.host pode vir com ou sem eles
                            // conforme a plataforma: normalizar.
                            val bareHost = uri.host
                                .removePrefix("[").removeSuffix("]")
                            val host = if (":" in bareHost) {
                                "[$bareHost]"
                            } else {
                                bareHost
                            }
                            "$scheme://$host$port/"
                        } else {
                            null
                        }
                    } catch (_: Exception) {
                        null
                    }
                    origin?.let { "Referer: $it" }
                }
                else -> null
            }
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

private val SENSITIVE_QUERY_PARTS = setOf(
    "token", "access", "refresh", "auth", "authorization", "password",
    "passwd", "pwd", "secret", "session", "sid", "cookie", "credential",
    "signature", "sig", "key", "apikey", "code", "otp", "jwt", "csrf",
    "xsrf", "bearer", "private", "salt", "hash",
    // Concatenados sem separador (accesstoken/sessionid chegam inteiros).
    "accesstoken", "authtoken", "refreshtoken", "idtoken",
    "sessionid", "jsessionid", "phpsessid", "sessiontoken",
    "passphrase", "privatekey", "clientsecret", "csrftoken",
    "xsrftoken", "resettoken", "authkey", "secretkey", "otpcode",
    "usertoken", "bearertoken", "csrftoken"
)

/** Nome de parâmetro normalizado: decodifica %XX (até 2x) e quebra camelCase. */
private fun sensitiveQueryNameParts(rawName: String): List<String> {
    var name = rawName.trim()
    repeat(2) {
        val decoded = try {
            URLDecoder.decode(name, "UTF-8")
        } catch (_: Exception) {
            name
        }
        if (decoded == name) return@repeat
        name = decoded
    }
    val spaced = buildString {
        name.forEachIndexed { index, ch ->
            // Fronteira camelCase sem despedaçar sigla: TOKEN fica
            // "token", accessToken vira access_token, APIKey api_key.
            val boundary = ch.isUpperCase() && index > 0 && (
                name[index - 1].isLowerCase() || name[index - 1].isDigit() ||
                    (index + 1 < name.length && name[index + 1].isLowerCase())
                )
            if (boundary) append('_')
            append(ch.lowercaseChar())
        }
    }
    return spaced.split('_', '-', '.', '[', ']', ' ', '+')
        .filter { it.isNotEmpty() }
}

/**
 * URL segura pra persistir no histórico: sem userinfo (usuário:senha@),
 * sem fragmento e sem parâmetro de query sensível (token, sessão,
 * assinatura, código OAuth...). Parâmetro comum (busca, vídeo, página)
 * fica — sugestão continua útil sem guardar segredo em claro nas
 * SharedPreferences. Aplicada na escrita E na leitura: histórico velho
 * com token é purgado ao ser lido/regravado.
 */
fun sanitizeBrowserHistoryUrl(raw: String): String {
    val url = raw.trim()
    if (!isHttpUrl(url)) return url
    val noFragment = url.substringBefore('#')
    val schemeEnd = noFragment.indexOf("://")
    if (schemeEnd < 0) return noFragment
    val authorityStart = schemeEnd + 3
    val authorityEnd = noFragment.indexOfAny(
        charArrayOf('/', '?'), authorityStart
    ).let { if (it < 0) noFragment.length else it }
    val authority = noFragment.substring(authorityStart, authorityEnd)
    val cleanAuthority = authority.substringAfterLast('@')
    val rest = noFragment.substring(authorityEnd)
    // Matrix param no path (;jsessionid=...) também é segredo: sai o
    // parâmetro, fica o resto do caminho.
    val path = rest.substringBefore('?').split('/').joinToString("/") { segment ->
        segment.split(';').filterIndexed { i, seg ->
            i == 0 || sensitiveQueryNameParts(seg.substringBefore('='))
                .none { it in SENSITIVE_QUERY_PARTS }
        }.joinToString(";")
    }
    val query = rest.substringAfter('?', "")
    // '&' e ';' separam parâmetros (servidor pode aceitar os dois).
    val kept = query.split('&', ';').filter { pair ->
        if (pair.isBlank()) return@filter false
        val parts = sensitiveQueryNameParts(pair.substringBefore('='))
        parts.none { it in SENSITIVE_QUERY_PARTS }
    }
    return buildString {
        append(noFragment.substring(0, authorityStart))
        append(cleanAuthority)
        append(path)
        if (kept.isNotEmpty()) {
            append('?')
            append(kept.joinToString("&"))
        }
    }
}

/**
 * Título seguro pra persistir: URL http(s) embutida no título (página
 * sem título usa a própria URL, ou "https://a/?token=X - Site") é
 * sanitizada no lugar, sem apagar o resto do título.
 */
fun sanitizeBrowserTitle(title: String): String =
    URL_IN_TITLE_REGEX.replace(title) { match ->
        sanitizeBrowserHistoryUrl(match.value)
    }

fun encodeBrowserHistory(entries: List<BrowserHistoryEntry>): String =
    entries.joinToString("\n") { entry ->
        formEncode(sanitizeBrowserHistoryUrl(entry.url)) + "\t" + formEncode(sanitizeBrowserTitle(entry.title)) + "\t" + entry.visitedAtMs.toString()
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
        if (url.isBlank() || !isHttpUrl(url)) continue
        val title = try {
            URLDecoder.decode(parts[1], "UTF-8")
        } catch (_: Exception) {
            parts[1]
        }
        val ts = parts[2].toLongOrNull() ?: 0L
        out.add(
            BrowserHistoryEntry(
                sanitizeBrowserHistoryUrl(url),
                sanitizeBrowserTitle(title),
                ts
            )
        )
    }
    return out.distinctBy { it.url }.take(BROWSER_MAX_HISTORY)
}

/** Insere/move para o topo (mais recente primeiro), deduplicando por URL e cortando em 50. */
fun addBrowserHistoryEntry(
    current: List<BrowserHistoryEntry>,
    entry: BrowserHistoryEntry
): List<BrowserHistoryEntry> {
    val clean = entry.copy(url = sanitizeBrowserHistoryUrl(entry.url))
    if (clean.url.isBlank() || !isHttpUrl(clean.url)) return current
    val withoutSame = current
        .map { it.copy(url = sanitizeBrowserHistoryUrl(it.url)) }
        .filter { it.url != clean.url }
    return (listOf(clean) + withoutSame).take(BROWSER_MAX_HISTORY)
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
    // Popunder conhecido nunca vira sugestão de download, qualquer que
    // seja a porta do sniff (DOM, intercept, erro HTTP) e mesmo com o
    // bloqueador desligado.
    if (isKnownPopunderUrl(trimmed)) return current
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
        if (isKnownPopunderUrl(u)) continue
        if (seen.add(u)) {
            out.add(SniffedLink(u, deriveDownloadFileName(u, null), cleanPage))
        }
    }
    return if (out.size > BROWSER_MAX_SNIFFED) out.takeLast(BROWSER_MAX_SNIFFED) else out
}

// Protecao do navegador (anuncios/trackers/esquemas/endereco) abaixo.

/** Domínios de anúncio/tracker: casa o host exato e qualquer subdomínio. */
val BROWSER_AD_TRACKER_DOMAINS: Set<String> = setOf(
    "doubleclick.net", "googlesyndication.com", "googleadservices.com",
    "google-analytics.com", "googletagmanager.com", "googletagservices.com",
    "adservice.google.com", "analytics.google.com",
    "adnxs.com", "adsrvr.org", "amazon-adsystem.com", "criteo.com",
    "criteo.net", "taboola.com", "outbrain.com", "mgid.com", "revcontent.com",
    "casalemedia.com", "rubiconproject.com", "pubmatic.com", "openx.net",
    "smartadserver.com", "teads.tv", "sharethrough.com", "indexww.com",
    "33across.com", "gumgum.com", "triplelift.com", "sovrn.com", "lijit.com",
    "bidswitch.net", "adform.net", "yieldmo.com", "media.net", "infolinks.com",
    "zedo.com", "districtm.io", "adskeeper.com", "a-ads.com", "coinzilla.com"
)

/** Redes popunder/redirect/push e trackers (segunda parte da lista). */
val BROWSER_POPUNDER_TRACKER_DOMAINS: Set<String> = setOf(
    "popads.net", "popcash.net", "propellerads.com", "adsterra.com",
    "exoclick.com", "juicyads.com", "trafficjunky.net", "onclickads.net",
    "evadav.com", "richpush.co", "plugrush.com", "adcash.com",
    "hilltopads.com", "clickadu.com", "galaksion.com", "ad-maven.com",
    "monetag.com", "trafficstars.com", "bitmedia.io", "pushwhy.com",
    "popmyads.com", "clickaine.com", "adspyglass.com",
    "scorecardresearch.com", "quantserve.com", "hotjar.com", "fullstory.com",
    "mixpanel.com", "segment.io", "amplitude.com", "mc.yandex.ru",
    "bat.bing.com", "clarity.ms", "analytics.twitter.com", "ads.twitter.com",
    "static.ads-twitter.com", "ads.linkedin.com", "snap.licdn.com",
    "cloudflareinsights.com", "connect.facebook.net",
    "analytics.tiktok.com", "ads.tiktok.com"
)

/**
 * Domínios essenciais (download legítimo, CDN, desafio anti-bot, vídeo):
 * protegidos contra regra ampla no domínio ou acima, mas regra
 * explícita de lista instalada num subdomínio específico bloqueia
 * esse subdomínio (ver AdBlockSnapshot.shouldBlock). Subdomínios de
 * anúncio do Google ficam fora: Google entra por host exato abaixo.
 */
val BROWSER_NEVER_BLOCK_DOMAINS: Set<String> = setOf(
    "vikingfile.com", "cloudflare.com", "ovh.net", "ovhcloud.com",
    "googlevideo.com", "ytimg.com", "gstatic.com", "googleapis.com",
    "youtube.com", "youtu.be", "github.com", "githubusercontent.com",
    "archive.org", "sourceforge.net", "pixeldrain.com",
    "gofile.io", "rapidgator.net", "nitroflare.com"
)

/** Hosts exatos nunca bloqueados (sem liberar subdomínios de anúncio). */
val BROWSER_NEVER_BLOCK_EXACT_HOSTS: Set<String> = setOf(
    "google.com", "www.google.com", "accounts.google.com",
    "drive.google.com", "docs.google.com", "mail.google.com",
    "vikingfile.com", "www.vikingfile.com"
)

/** Host normalizado uma única vez (trim, minúsculas, sem ponto final). */
private fun normalizedHost(host: String?): String? =
    host?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf { it.isNotEmpty() }

/**
 * True se [host] (já normalizado) é um domínio do conjunto ou subdomínio de
 * um deles. Sobe os rótulos do host consultando o Set pré-compilado:
 * O(níveis do host), sem varrer a lista nem alocar por comparação — este é
 * o caminho quente de shouldInterceptRequest, chamado por sub-requisição.
 * Os conjuntos acima já estão em minúsculas, sem ponto final.
 */
private fun hostInDomainSet(host: String, domains: Set<String>): Boolean {
    var candidate = host
    while (true) {
        if (candidate in domains) return true
        val dot = candidate.indexOf('.')
        if (dot < 0) return false
        candidate = candidate.substring(dot + 1)
        if (candidate.isEmpty()) return false
    }
}

/** True se [host] é [domain] ou subdomínio dele (nunca casa por substring). */
fun hostMatchesDomain(host: String?, domain: String): Boolean {
    val h = normalizedHost(host) ?: return false
    val d = normalizedHost(domain) ?: return false
    return h == d || h.endsWith(".$d")
}

/** True se o host nunca deve ser bloqueado (download/CDN/desafio legítimo). */
fun isNeverBlockedHost(host: String?): Boolean {
    val h = normalizedHost(host) ?: return false
    if (h in BROWSER_NEVER_BLOCK_EXACT_HOSTS) return true
    return hostInDomainSet(h, BROWSER_NEVER_BLOCK_DOMAINS)
}

/**
 * Versão por nome de host (sem reparsear a URL) de [isAdOrTrackerHost].
 * Consulta o [snapshot] ativo (embutida + listas instaladas ativadas);
 * o padrão é só a embutida, que é o comportamento histórico.
 */
private fun isAdOrTrackerHostName(
    host: String,
    snapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly(),
    path: String = "/",
    pageHost: String? = null
): Boolean = snapshot.shouldBlock(host, path, pageHost)

/**
 * True se a URL é de rede de anúncio/tracker conhecida. Hosts legítimos de
 * download/CDN têm precedência e retornam false.
 */
fun isAdOrTrackerHost(
    url: String,
    snapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly(),
    pageHost: String? = null
): Boolean {
    val host = hostFromUrl(url) ?: return false
    return isAdOrTrackerHostName(host, snapshot, pathFromUrl(url), pageHost)
}

/**
 * Rede popunder/redirect conhecida. Proteção de NAVEGAÇÃO, não do
 * bloqueador: vale mesmo com o bloqueador geral (ou a lista embutida)
 * desligado, porque desligar anúncio não pode afrouxar o sequestro de
 * página. O toggle governa sub-requisições, iframe e listas; popunder
 * conhecido continua barrado no frame principal e fora do sniff de
 * downloads. Host essencial nunca entra aqui.
 */
fun isKnownPopunderHost(host: String?): Boolean {
    val h = normalizedHost(host) ?: return false
    if (isNeverBlockedHost(h)) return false
    return hostInDomainSet(h, BROWSER_POPUNDER_TRACKER_DOMAINS)
}

/** Versão por URL de [isKnownPopunderHost] (sniff de downloads). */
fun isKnownPopunderUrl(url: String): Boolean =
    isKnownPopunderHost(hostFromUrl(url))

/**
 * Decide bloquear uma sub-requisição: nunca o host da página atual (o site
 * pode servir os próprios recursos), nunca host legítimo, só anúncio/tracker.
 * A requisição do frame principal nunca deve ser bloqueada por aqui.
 */
fun shouldBlockBrowserRequest(
    requestUrl: String,
    pageUrl: String,
    snapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly()
): Boolean =
    shouldBlockBrowserSubRequest(requestUrl, hostFromUrl(pageUrl), snapshot)

/** Classificação de esquema de navegação do navegador interno. */
enum class BrowserSchemeKind {
    /** Carrega na própria WebView (http/https e páginas internas). */
    INTERNAL,

    /** App externo: só abre com confirmação do usuário, nunca sozinho. */
    EXTERNAL,

    /** Nunca executar/abrir (script, arquivo local, content provider). */
    BLOCKED
}

private val SCHEME_PREFIX_REGEX by lazy { Regex("^([A-Za-z][A-Za-z0-9+.-]*):") }

/** Esquema em minúsculas de qualquer URL, ou null se não houver. */
fun rawSchemeFromUrl(url: String): String? =
    SCHEME_PREFIX_REGEX.find(url.trim())?.groupValues?.get(1)?.lowercase(Locale.ROOT)

/**
 * Classifica o esquema: http/https/about/data/blob carregam dentro;
 * javascript/file/content/view-source são bloqueados; qualquer outro
 * esquema é app externo e exige confirmação (nunca abre sozinho).
 */
fun classifyBrowserScheme(url: String): BrowserSchemeKind {
    val scheme = rawSchemeFromUrl(url) ?: return BrowserSchemeKind.INTERNAL
    return when (scheme) {
        "http", "https", "about", "data", "blob" -> BrowserSchemeKind.INTERNAL
        "javascript", "file", "content", "view-source", "filesystem" ->
            BrowserSchemeKind.BLOCKED
        else -> BrowserSchemeKind.EXTERNAL
    }
}

/**
 * Domínio registrável aproximado: últimos 2 rótulos (3 quando os 2
 * últimos são sufixo público conhecido, ex.: example.co.uk,
 * user.github.io). Manual, sem split/join: roda no caminho quente.
 */
private fun registrableDomain(host: String): String {
    val lastDot = host.lastIndexOf('.')
    if (lastDot < 0) return host
    val prevDot = host.lastIndexOf('.', lastDot - 1)
    if (prevDot < 0) return host
    val lastTwo = host.substring(prevDot + 1)
    if (lastTwo !in KNOWN_PUBLIC_SUFFIXES) return lastTwo
    val thirdDot = host.lastIndexOf('.', prevDot - 1)
    return if (thirdDot < 0) host else host.substring(thirdDot + 1)
}

/** Mesmo-site com hosts já normalizados (trim/minúsculas/sem ponto final). */
internal fun isSameSiteNormalizedHost(a: String, b: String): Boolean {
    if (a == b) return true
    if (a.endsWith(".$b") || b.endsWith(".$a")) return true
    return registrableDomain(a) == registrableDomain(b)
}

/**
 * True se os hosts são do mesmo site: iguais, um subdomínio do outro ou
 * mesmo domínio registrável (www.exemplo.com -> exemplo.com,
 * accounts.google.com -> google.com, cdn.vikingfile.com -> vikingfile.com).
 */
fun isSameSiteHost(firstHost: String?, secondHost: String?): Boolean {
    val a = normalizedHost(firstHost) ?: return false
    val b = normalizedHost(secondHost) ?: return false
    return isSameSiteNormalizedHost(a, b)
}

/** O que fazer com uma navegação pedida pela página. */
enum class BrowserNavigationDecision {
    /** Carrega na WebView. */
    ALLOW,

    /** Barra silenciosamente e conta como bloqueado. */
    BLOCK,

    /** Pergunta antes de abrir outro aplicativo. */
    CONFIRM_EXTERNAL,

    /** Pergunta antes de trocar de site (redirect/popup sem clique claro). */
    CONFIRM_CROSS_HOST,

    /** Ignora sem diálogo nem contador (iframe pra esquema externo). */
    IGNORE
}

/**
 * Regra dura de sub-recurso/subframe (intercept, thread de fundo):
 * SÓ downgrade, público->local e alvo local de outro host. Não é a
 * decisão de navegação completa — adblock continua sendo só
 * [shouldBlockBrowserSubRequest] (com a isenção do host da página:
 * script do próprio site em path de lista não quebra) e nenhum estado
 * Compose é lido aqui, só o snapshot atômico da página.
 * Residual declarado: página local com iframe público ainda alcança o
 * MESMO host local (origem do frame é desconhecida do WebView).
 */
fun browserSubframeHardBlock(
    pageUrl: String,
    pageHost: String?,
    targetUrl: String
): Boolean {
    if (!isHttpUrl(targetUrl)) return false
    val targetHost = hostFromUrl(targetUrl) ?: return true
    val downgrade = schemeFromUrl(pageUrl) == "https" &&
        schemeFromUrl(targetUrl) == "http"
    val localOtherHost = isLocalOrPrivateHost(targetHost) &&
        targetHost != pageHost
    return downgrade || localOtherHost
}

/**
 * Decisão pura de navegação do navegador interno.
 *
 * - Iframe: http(s) carrega (anúncio conhecido barra, conforme o
 *   bloqueador); esquema externo é ignorado em silêncio — iframe nunca
 *   dispara diálogo de confirmação.
 * - Frame principal: esquema bloqueado barra; app externo confirma;
 *   popunder conhecido barra mesmo com gesto e mesmo com o bloqueador
 *   desligado (proteção de navegação); demais hosts de anúncio/listas
 *   seguem o snapshot do bloqueador.
 * - Mesmo site sempre carrega. Troca de site com gesto do usuário (clique em
 *   link/resultado de busca/login) carrega; redirect que faz parte da cadeia
 *   iniciada pelo usuário ([userInitiatedChain], ex.: file host -> CDN logo
 *   após o clique, SSO) também. Troca de site SEM gesto — o redirect tardio
 *   que sequestra a página (VikingFile -> AliExpress) — confirma com o host
 *   visível. Popup pra outro site confirma mesmo com gesto: o toque em
 *   "Download" é o gesto que o popunder usa pra sequestrar a página.
 * - Popup sem gesto barra sempre. Sem página atual (primeira carga) carrega.
 */
fun decideBrowserNavigation(
    currentPageUrl: String,
    targetUrl: String,
    isForMainFrame: Boolean,
    hasGesture: Boolean,
    isRedirect: Boolean,
    isPopup: Boolean = false,
    userInitiatedChain: Boolean = false,
    snapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly(),
    isPost: Boolean = false
): BrowserNavigationDecision {
    val kind = classifyBrowserScheme(targetUrl)
    if (!isForMainFrame) {
        // Regra dura também em subframe, qualquer método: form
        // target=iframe (GET ou POST) pra LAN/downgrade não fura a
        // política só porque não é o frame principal. Navegação
        // cross-host https em iframe (pagamento embutido) segue livre
        // — declarado. Sem diálogo: iframe nunca confirma, só barra.
        if (isHttpUrl(targetUrl)) {
            val targetHost = hostFromUrl(targetUrl)
            val currentHost = hostFromUrl(currentPageUrl)
            val downgrade = schemeFromUrl(currentPageUrl) == "https" &&
                schemeFromUrl(targetUrl) == "http"
            val publicToLocal = currentHost != null &&
                targetHost != null &&
                !isLocalOrPrivateHost(currentHost) &&
                isLocalOrPrivateHost(targetHost)
            // Origem do frame não é conhecida (só a página principal):
            // alvo local em subframe só passa se for o MESMO host da
            // página — página local com iframe público não vira ponte
            // pra outro aparelho da LAN.
            val localOtherHost = targetHost != null &&
                isLocalOrPrivateHost(targetHost) &&
                targetHost != currentHost
            if (downgrade || publicToLocal || localOtherHost) {
                return BrowserNavigationDecision.BLOCK
            }
        }
        return when (kind) {
            BrowserSchemeKind.INTERNAL ->
                if (isHttpUrl(targetUrl) &&
                    isAdOrTrackerHost(
                        targetUrl, snapshot, hostFromUrl(currentPageUrl)
                    )
                ) {
                    BrowserNavigationDecision.BLOCK
                } else {
                    BrowserNavigationDecision.ALLOW
                }
            BrowserSchemeKind.EXTERNAL, BrowserSchemeKind.BLOCKED ->
                BrowserNavigationDecision.IGNORE
        }
    }
    if (isPopup && !hasGesture) return BrowserNavigationDecision.BLOCK
    return when (kind) {
        BrowserSchemeKind.BLOCKED -> BrowserNavigationDecision.BLOCK
        BrowserSchemeKind.EXTERNAL -> BrowserNavigationDecision.CONFIRM_EXTERNAL
        BrowserSchemeKind.INTERNAL -> {
            if (!isHttpUrl(targetUrl)) {
                // data:/blob: no frame principal = página sem host na
                // barra (phishing perfeito): barra. about:blank só na
                // carga inicial; página http não é jogada fora por ele.
                val scheme = rawSchemeFromUrl(targetUrl)
                return when {
                    scheme == "about" && !isHttpUrl(currentPageUrl) ->
                        BrowserNavigationDecision.ALLOW
                    scheme == "about" && hasGesture && !isRedirect ->
                        BrowserNavigationDecision.ALLOW
                    else -> BrowserNavigationDecision.BLOCK
                }
            }
            val targetHost = hostFromUrl(targetUrl)
                ?: return BrowserNavigationDecision.BLOCK
            val currentHost = hostFromUrl(currentPageUrl)
            // Popunder conhecido: proteção de navegação, independente do
            // toggle do bloqueador e da lista embutida.
            if (isKnownPopunderHost(targetHost) &&
                !isSameSiteHost(targetHost, currentHost)
            ) {
                return BrowserNavigationDecision.BLOCK
            }
            if (isAdOrTrackerHostName(
                    targetHost, snapshot, pathFromUrl(targetUrl), currentHost
                ) &&
                !isSameSiteHost(targetHost, currentHost)
            ) {
                return BrowserNavigationDecision.BLOCK
            }
            // Downgrade https->http e salto público->rede local pedem
            // confirmação SEMPRE (mesmo site, mesmo com gesto): clique
            // em link "Baixar" não é consentimento pra falar com o
            // roteador nem pra perder a criptografia. Endereço digitado
            // não passa por aqui (navigateTo é ação explícita).
            val downgrade = schemeFromUrl(currentPageUrl) == "https" &&
                schemeFromUrl(targetUrl) == "http"
            val publicToLocal = currentHost != null &&
                !isLocalOrPrivateHost(currentHost) &&
                isLocalOrPrivateHost(targetHost)
            if (downgrade || publicToLocal) {
                return BrowserNavigationDecision.CONFIRM_CROSS_HOST
            }
            if (currentHost == null) {
                return BrowserNavigationDecision.ALLOW
            }
            if (isSameSiteHost(targetHost, currentHost)) {
                return BrowserNavigationDecision.ALLOW
            }
            when {
                isPopup -> BrowserNavigationDecision.CONFIRM_CROSS_HOST
                // POST cross-host (formulário pra outro site/LAN):
                // shouldOverrideUrlLoading nem roda em POST — quem
                // chama intercepta e confirma; gesto de submit não é
                // consentimento pra enviar dados a outro site.
                isPost -> BrowserNavigationDecision.CONFIRM_CROSS_HOST
                hasGesture && !isRedirect -> BrowserNavigationDecision.ALLOW
                isRedirect && userInitiatedChain -> BrowserNavigationDecision.ALLOW
                else -> BrowserNavigationDecision.CONFIRM_CROSS_HOST
            }
        }
    }
}

/**
 * Nome legível da pasta SAF salva (nunca a URI crua na tela):
 * content://.../tree/primary%3ADownload%2FFluxDL -> "Download/FluxDL".
 * Sem pasta escolhida ou URI irreconhecível, devolve [fallback].
 */
fun readableFolderName(safTreeUri: String, fallback: String): String {
    val raw = safTreeUri.trim()
    if (raw.isEmpty()) return fallback
    val decoded = percentDecodeUtf8(raw)
    // O id do documento vem depois de /tree/ ou /document/; o volume
    // (primary:, XXXX-XXXX:) não interessa pra exibição.
    val docId = decoded.substringAfter("/tree/", "")
        .ifBlank { decoded.substringAfter("/document/", "") }
        .substringBefore('?')
        .substringBefore('#')
    val path = docId.substringAfter(':', docId).trim().trim('/')
    return path.ifBlank { fallback }
}

/**
 * Endereço curto pra barra (sem foco): host sem "www." + caminho, sem query
 * nem fragmento (URL assinada gigante não polui a barra). Caminho longo é
 * cortado com reticências. URL não-http volta como está.
 */
fun formatAddressForDisplay(url: String, maxPathChars: Int = 28): String {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return ""
    val host = hostFromUrl(trimmed) ?: return trimmed
    val shownHost = host.removePrefix("www.")
    val path = pathFromUrl(trimmed)
    if (path.isEmpty() || path == "/") return shownHost
    val shownPath = if (path.length > maxPathChars) {
        path.take(maxPathChars.coerceAtLeast(1)) + "…"
    } else {
        path
    }
    return shownHost + shownPath
}

/**
 * Sugestões do histórico pra barra de endereço: consulta em branco devolve
 * os mais recentes; senão filtra por título/URL (sem diferenciar caixa),
 * com quem começa pela consulta na frente. Sem duplicar URL.
 */
fun historySuggestions(
    entries: List<BrowserHistoryEntry>,
    query: String,
    limit: Int = 6
): List<BrowserHistoryEntry> {
    if (limit <= 0) return emptyList()
    val q = query.trim().lowercase(Locale.ROOT)
    val deduped = entries.distinctBy { it.url }
    if (q.isEmpty()) return deduped.take(limit)
    val (starts, contains) = deduped.partition { entry ->
        entry.title.lowercase(Locale.ROOT).startsWith(q) ||
            entry.url.lowercase(Locale.ROOT).contains("://" + q) ||
            (hostFromUrl(entry.url)?.startsWith(q) == true)
    }
    return (starts + contains.filter { entry ->
        entry.title.lowercase(Locale.ROOT).contains(q) ||
            entry.url.lowercase(Locale.ROOT).contains(q)
    }).take(limit)
}

/**
 * True quando o texto já é URL http(s) completa o bastante pra sondar
 * (probe) sem disparar a cada tecla em URL incompleta: host com ponto
 * (ou localhost), sem espaços.
 */
fun isProbablyCompleteHttpUrl(raw: String): Boolean {
    val url = raw.trim()
    if (!isHttpUrl(url) || url.any { it.isWhitespace() }) return false
    val host = hostFromUrl(url) ?: return false
    return host == "localhost" || host.contains('.')
}

/**
 * Proxy pra exibição (resumo de categoria etc.): mascara userinfo
 * (usuário:senha@) pra credencial nunca aparecer na lista. Sem userinfo,
 * devolve como está; vazio continua vazio.
 */
fun maskProxyForDisplay(proxy: String): String {
    val trimmed = proxy.trim()
    if (trimmed.isEmpty()) return trimmed
    val schemeEnd = trimmed.indexOf("://")
    val authorityStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
    val authorityEnd = trimmed.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
        .let { if (it < 0) trimmed.length else it }
    val authority = trimmed.substring(authorityStart, authorityEnd)
    val at = authority.lastIndexOf('@')
    if (at < 0) return trimmed
    return trimmed.substring(0, authorityStart) + "•••@" +
        trimmed.substring(authorityStart + at + 1)
}

/** Resultado de ajustar headers herdados quando o link da folha muda. */
data class HeadersAfterUrlChange(val headersText: String, val originHost: String?)

/**
 * Headers herdados (Cookie/Referer do site de origem ou cookies mesclados
 * pelo probe) só valem pro host de onde vieram: ao trocar o link pra outro
 * host, limpa — senão o cookie do site anterior vazaria pro novo host no
 * probe e no download. Header editado manualmente pelo usuário nunca é
 * apagado. Voltar pro host inicial com o campo vazio restaura os herdados.
 * URL ainda incompleta (sem host) não destrói nada enquanto digita.
 */
fun headersAfterUrlChange(
    currentHeadersText: String,
    userEditedHeaders: Boolean,
    originHost: String?,
    initialUrl: String,
    inheritedHeadersText: String,
    newUrl: String
): HeadersAfterUrlChange {
    if (userEditedHeaders) return HeadersAfterUrlChange(currentHeadersText, originHost)
    val newHost = hostFromUrl(newUrl) ?: return HeadersAfterUrlChange(
        currentHeadersText, originHost
    )
    if (currentHeadersText.isBlank()) {
        val initialHost = hostFromUrl(initialUrl)
        return if (inheritedHeadersText.isNotBlank() && newHost == initialHost) {
            HeadersAfterUrlChange(inheritedHeadersText, initialHost)
        } else {
            HeadersAfterUrlChange(currentHeadersText, originHost)
        }
    }
    return if (originHost != null && newHost != originHost) {
        HeadersAfterUrlChange("", null)
    } else {
        HeadersAfterUrlChange(currentHeadersText, originHost)
    }
}

/**
 * Igual a [shouldBlockBrowserRequest], mas recebendo o host da página já
 * parseado/cacheado: shouldInterceptRequest roda por sub-requisição e não
 * pode reparsear a URL da página centenas de vezes.
 */
fun shouldBlockBrowserSubRequest(
    requestUrl: String,
    pageHost: String?,
    snapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly()
): Boolean {
    if (!isHttpUrl(requestUrl)) return false
    val requestHost = hostFromUrl(requestUrl) ?: return false
    if (pageHost != null && requestHost == pageHost) return false
    return isAdOrTrackerHostName(
        requestHost, snapshot, pathFromUrl(requestUrl), pageHost
    )
}

/**
 * Candidato de sniff (link/vídeo detectado) fica fora das listas?
 * MESMA decisão do bloqueio real de sub-recurso
 * ([shouldBlockBrowserSubRequest], com o host da página: regra
 * $third-party/$first-party vale igual e o host exato da página é
 * isento igual) + popunder conhecido (proteção de navegação, mesmo
 * com o bloqueador desligado). Antes o sniff chamava o bloqueador
 * sem o host da página — regra de terceiro não filtrava a lista
 * detectada e anúncio aparecia como "vídeo nesta página" — e o scan
 * de DOM nem filtrava links. Uma fonte de verdade pras duas coisas:
 * se o sub-recurso seria bloqueado, ele não é sugerido pra download.
 */
fun shouldExcludeSniffCandidate(
    candidateUrl: String,
    pageUrl: String,
    snapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly()
): Boolean =
    isKnownPopunderUrl(candidateUrl) ||
        shouldBlockBrowserSubRequest(
            candidateUrl, hostFromUrl(pageUrl), snapshot
        )
