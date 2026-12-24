package com.deividpapps.fluxdl.data

import java.util.Locale

/** Teto de vídeos listados por página (dedupe antes, ordem de detecção). */
const val BROWSER_MAX_VIDEOS = 50

enum class DetectedMediaKind { VIDEO, HLS, DASH }

/**
 * Vídeo detectado na página (estilo 1DM). [sizeBytes]/[durationSeconds] só
 * quando conhecidos de verdade — null é exibido como desconhecido, nunca
 * estimado. HLS abre escolha de qualidade e baixa os segmentos
 * e DASH abrem escolha de qualidade (SegmentRuntime).
 */
data class DetectedVideo(
    val url: String,
    val pageUrl: String,
    val title: String = "",
    val posterUrl: String? = null,
    val kind: DetectedMediaKind = DetectedMediaKind.VIDEO,
    val format: String = "",
    val sizeBytes: Long? = null,
    val durationSeconds: Double? = null,
    /** Veio de um <video> do DOM (sinal forte de vídeo principal). */
    val fromDom: Boolean = false
) {
    val host: String get() = hostFromUrl(url) ?: url
    val displayTitle: String
        get() = title.ifBlank { deriveDownloadFileName(url, null) }
}

private val VIDEO_EXTENSIONS = setOf(
    "mp4", "webm", "mov", "m4v", "mkv", "avi", "3gp", "wmv", "flv", "ogv"
)

/** Segmentos soltos de streaming nunca viram "vídeo" na lista. */
private val SEGMENT_EXTENSIONS = setOf("ts", "m4s", "aac", "vtt", "srt")

fun isMediaSegmentUrl(url: String): Boolean =
    extensionFromUrl(url) in SEGMENT_EXTENSIONS

/**
 * Classifica uma URL/mime como vídeo detectável. Segmento (.ts/.m4s),
 * áudio puro e não-http devolvem null. Mime manda quando presente
 * (video, HLS, DASH), extensão é o fallback.
 */
fun classifyDetectedMedia(url: String, mimeType: String? = null): DetectedMediaKind? {
    if (!isHttpUrl(url)) return null
    val ext = extensionFromUrl(url)
    if (ext in SEGMENT_EXTENSIONS) return null
    val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    when (mime) {
        "application/vnd.apple.mpegurl", "application/x-mpegurl",
        "audio/mpegurl", "audio/x-mpegurl" -> return DetectedMediaKind.HLS
        "application/dash+xml" -> return DetectedMediaKind.DASH
    }
    if (mime != null && mime.startsWith("video/")) return DetectedMediaKind.VIDEO
    return when (ext) {
        "m3u8" -> DetectedMediaKind.HLS
        "mpd" -> DetectedMediaKind.DASH
        in VIDEO_EXTENSIONS -> DetectedMediaKind.VIDEO
        else -> null
    }
}

fun detectedMediaFormat(url: String, kind: DetectedMediaKind): String =
    when (kind) {
        DetectedMediaKind.HLS -> "HLS"
        DetectedMediaKind.DASH -> "DASH"
        DetectedMediaKind.VIDEO ->
            (extensionFromUrl(url) ?: "vídeo").uppercase(Locale.ROOT)
    }

/** Chave de dedupe: sem fragmento (mesmo arquivo, âncoras diferentes). */
fun detectedVideoKey(url: String): String = url.substringBefore('#').trim()

/**
 * Prioridade na lista cheia: vídeo do DOM (poster/duração) e playlist
 * valem mais que um .mp4 solto de rede (anúncio não bloqueado). Só decide
 * quem sai quando o teto lota — nunca inventa dado exibido.
 */
fun detectedVideoScore(video: DetectedVideo): Int {
    var score = 0
    if (video.fromDom) score += 4
    if (video.posterUrl != null) score += 2
    if (video.durationSeconds != null) score += 1
    if (video.sizeBytes != null) score += 1
    if (video.kind != DetectedMediaKind.VIDEO) score += 1
    return score
}

/**
 * Acrescenta vídeo distinto; repetido enriquece o existente (poster, título,
 * duração) sem duplicar nem mudar a ordem. Anúncio/popunder é filtrado por
 * quem chama (snapshot do bloqueador), aqui só forma e teto. No teto, um
 * candidato com prioridade maior expulsa o de menor prioridade (o vídeo
 * principal tardio não fica de fora porque anúncio lotou a lista antes).
 */
fun addDetectedVideo(
    current: List<DetectedVideo>,
    candidate: DetectedVideo
): List<DetectedVideo> {
    if (classifyDetectedMedia(candidate.url) == null &&
        candidate.kind == DetectedMediaKind.VIDEO &&
        extensionFromUrl(candidate.url) in SEGMENT_EXTENSIONS
    ) {
        return current
    }
    if (!isHttpUrl(candidate.url)) return current
    val key = detectedVideoKey(candidate.url)
    val index = current.indexOfFirst { detectedVideoKey(it.url) == key }
    if (index >= 0) {
        val old = current[index]
        val merged = old.copy(
            title = old.title.ifBlank { candidate.title },
            posterUrl = old.posterUrl ?: candidate.posterUrl,
            sizeBytes = old.sizeBytes ?: candidate.sizeBytes,
            durationSeconds = old.durationSeconds ?: candidate.durationSeconds,
            fromDom = old.fromDom || candidate.fromDom
        )
        if (merged == old) return current
        return current.toMutableList().also { it[index] = merged }
    }
    val prepared = candidate.copy(
        format = candidate.format.ifBlank {
            detectedMediaFormat(candidate.url, candidate.kind)
        }
    )
    if (current.size < BROWSER_MAX_VIDEOS) return current + prepared
    val weakest = current.indices.minByOrNull { detectedVideoScore(current[it]) }
        ?: return current
    if (detectedVideoScore(prepared) <= detectedVideoScore(current[weakest])) {
        return current
    }
    return current.filterIndexed { index, _ -> index != weakest } + prepared
}

fun addDetectedVideos(
    current: List<DetectedVideo>,
    candidates: List<DetectedVideo>
): List<DetectedVideo> = candidates.fold(current) { acc, c -> addDetectedVideo(acc, c) }

/**
 * Classificação de candidato que veio de um <video> do DOM: o elemento é
 * sinal forte, então URL sem extensão (ex.: `videoplayback` do YouTube,
 * CDN com query assinada) conta como vídeo — antes era descartada e o
 * vídeo principal sumia da lista. Segmento solto e mime de áudio puro
 * continuam fora; mime declarado no <source type> manda quando existe.
 */
/** Extensões sabidamente não-vídeo: <video src="capa.jpg"> não é vídeo. */
private val NON_VIDEO_EXTENSIONS = setOf(
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "ico", "heic",
    "mp3", "m4a", "ogg", "wav", "flac", "opus", "aac", "wma",
    "zip", "rar", "7z", "tar", "gz", "pdf", "doc", "docx", "xls",
    "xlsx", "ppt", "pptx", "txt", "csv", "md", "epub", "apk", "exe",
    "html", "htm", "css", "js", "json", "xml"
)

fun classifyDomVideo(url: String, mimeType: String? = null): DetectedMediaKind? {
    if (!isHttpUrl(url)) return null
    val ext = extensionFromUrl(url)
    if (ext in SEGMENT_EXTENSIONS) return null
    val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    if (mime != null && mime.startsWith("audio/") &&
        mime !in setOf(
            "audio/mpegurl", "audio/x-mpegurl"
        )
    ) {
        return null
    }
    classifyDetectedMedia(url, mimeType)?.let { return it }
    // Sem classificação por extensão/mime: só aceita sem extensão ou
    // com extensão desconhecida (endpoint que serve vídeo, ex.:
    // videoplayback, /stream.php). Extensão sabidamente não-vídeo fora.
    return if (ext == null || ext !in NON_VIDEO_EXTENSIONS) {
        DetectedMediaKind.VIDEO
    } else {
        null
    }
}

/**
 * Itens do scan de DOM: "V|url|poster|titulo|duracaoSeg|mime" (vídeo de
 * verdade, um por candidato do <video>: currentSrc, src e cada <source>)
 * e "M|url|mime" (mídia solta com type declarado). Campos vazios viram
 * null/0. Título/poster vêm do DOM; nada é inventado. Dedupe por URL sem
 * fragmento aqui também: o mesmo arquivo via currentSrc+source não
 * ocupa duas vagas do teto.
 */
fun extractDomVideos(json: String, pageUrl: String): List<DetectedVideo> {
    val out = mutableListOf<DetectedVideo>()
    val seen = HashSet<String>()
    for (raw in extractJsonStrings(json)) {
        val isVideo = raw.startsWith("V|")
        val isMedia = raw.startsWith("M|")
        if (!isVideo && !isMedia) continue
        val parts = raw.split("|")
        if (parts.size < 2) continue
        val url = resolveDomUrl(parts[1], pageUrl) ?: continue
        if (detectedVideoKey(url) in seen) continue
        if (isMedia) {
            // Mídia solta só entra com classificação de verdade (extensão
            // ou mime de vídeo/playlist): <audio> sem extensão não vira
            // "vídeo" na lista.
            val mime = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
            val kind = classifyDetectedMedia(url, mime) ?: continue
            seen.add(detectedVideoKey(url))
            out += DetectedVideo(
                url = url,
                pageUrl = pageUrl,
                kind = kind,
                format = detectedMediaFormat(url, kind),
                fromDom = true
            )
        } else {
            val mime = parts.getOrNull(5)?.takeIf { it.isNotBlank() }
            val kind = classifyDomVideo(url, mime) ?: continue
            seen.add(detectedVideoKey(url))
            val poster = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
                ?.let { resolveDomUrl(it, pageUrl) }
            val title = parts.getOrNull(3)?.trim().orEmpty()
            val duration = parts.getOrNull(4)?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it > 0 }
            out += DetectedVideo(
                url = url,
                pageUrl = pageUrl,
                title = title,
                posterUrl = poster,
                kind = kind,
                format = detectedMediaFormat(url, kind),
                durationSeconds = duration,
                fromDom = true
            )
        }
        if (out.size >= BROWSER_MAX_VIDEOS) break
    }
    return out
}

private fun resolveDomUrl(raw: String, pageUrl: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val url = if (isHttpUrl(trimmed)) {
        trimmed
    } else {
        try {
            java.net.URI(pageUrl).resolve(trimmed).toString()
        } catch (_: Exception) {
            null
        }
    } ?: return null
    return url.takeIf { isHttpUrl(it) }
}

/** Strings de um array JSON simples (mesma leitura tolerante do sniff). */
internal fun extractJsonStrings(
    json: String,
    maxStrings: Int = 400,
    maxChars: Int = 512_000
): List<String> {
    if (json.length > maxChars) return emptyList()
    val out = mutableListOf<String>()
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
                    '"', '\\', '/' -> { sb.append(n); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 < json.length) {
                            val code = json.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar()); i += 6
                            } else {
                                i += 2
                            }
                        } else {
                            i += 2
                        }
                    }
                    else -> { sb.append(n); i += 2 }
                }
            } else {
                sb.append(c); i++
            }
        }
        i++
        out += sb.toString()
        if (out.size >= maxStrings) break
    }
    return out
}

/**
 * Host local/privado/não-público: loopback, RFC1918, link-local, CGNAT,
 * multicast, documentação, .local/.localhost, nome sem ponto — e as
 * FORMAS ALTERNATIVAS de IP que o resolver aceita e o check ingênuo
 * deixava passar: inet_aton (127.1, 2130706433, 0x7f000001, 0177.0.0.1),
 * IPv4-mapeado em IPv6 (::ffff:192.168.0.1, ::ffff:c0a8:1), localhost.
 * com ponto final, host percent-encoded (%31%32%37.0.0.1).
 *
 * Limite declarado: nome público que RESOLVE pra IP privado (DNS
 * rebinding) não é detectável só pela forma do host. Poster e prévia
 * resolvem e conferem cada salto antes de conectar (com TOCTOU
 * residual declarado lá); esta função é a barreira por forma.
 */
fun isLocalOrPrivateHost(host: String?): Boolean {
    var h = host?.trim()?.lowercase(Locale.ROOT)?.trim('[', ']')
        ?: return true
    if (h.isEmpty()) return true
    h = percentDecodeHost(h)
    h = h.substringBefore('%') // zone id IPv6 (fe80::1%wlan0)
    h = h.trimEnd('.')
    if (h.isEmpty() || h == "localhost" || h.endsWith(".localhost") ||
        h.endsWith(".local") || h.endsWith(".internal") ||
        h.endsWith(".home.arpa")
    ) {
        return true
    }
    if (h.contains(':')) {
        val groups = parseIpv6Groups(h) ?: return true
        return isNonPublicIpv6(groups)
    }
    parseInetAtonIpv4(h)?.let { return isNonPublicIpv4(it) }
    // Nome sem ponto (intranet/mDNS) não é host público. Nome com ponto
    // que não é IP é tratado como público (rebinding: ver limite acima).
    return !h.contains('.')
}

private fun percentDecodeHost(host: String): String {
    if (!host.contains('%')) return host
    val sb = StringBuilder()
    var i = 0
    while (i < host.length) {
        if (host[i] == '%' && i + 2 < host.length) {
            val code = host.substring(i + 1, i + 3).toIntOrNull(16)
            if (code != null && code in 32..126) {
                sb.append(code.toChar())
                i += 3
                continue
            }
        }
        sb.append(host[i])
        i++
    }
    return sb.toString()
}

/** Um número inet_aton: decimal, octal (0...) ou hex (0x...). */
private fun parseInetNumber(part: String): Long? {
    if (part.isEmpty()) return null
    return when {
        part.startsWith("0x") -> part.substring(2)
            .takeIf { it.isNotEmpty() }?.toLongOrNull(16)
        part.length > 1 && part.startsWith("0") ->
            // 08/09: octal inválido; navegadores leem decimal.
            part.toLongOrNull(8) ?: part.toLongOrNull(10)
        else -> part.toLongOrNull(10)
    }?.takeIf { it >= 0 }
}

/**
 * IPv4 nas formas inet_aton: 1-4 partes; a última preenche os bytes
 * restantes (127.1 == 127.0.0.1, 2130706433 == 127.0.0.1). Null se não
 * for número IP (nome DNS comum).
 */
private fun parseInetAtonIpv4(host: String): Long? {
    val parts = host.split('.')
    if (parts.size > 4) return null
    val numbers = parts.map { parseInetNumber(it) ?: return null }
    for (i in 0 until numbers.size - 1) {
        if (numbers[i] > 255) return null
    }
    val lastMax = (1L shl (8 * (5 - numbers.size))) - 1
    if (numbers.last() > lastMax) return null
    var value = numbers.last()
    for (i in 0 until numbers.size - 1) {
        value += numbers[i] shl (8 * (3 - i))
    }
    return value
}

private fun isNonPublicIpv4(value: Long): Boolean {
    val a = (value shr 24).toInt()
    val b = (value shr 16).toInt() and 0xFF
    val c = (value shr 8).toInt() and 0xFF
    return a == 0 || a == 10 || a == 127 ||
        (a == 100 && b in 64..127) || // CGNAT
        (a == 169 && b == 254) || // link-local
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 0 && c == 0) || // IETF special
        (a == 192 && b == 0 && c == 2) || // TEST-NET-1
        (a == 192 && b == 88 && c == 99) || // 6to4 relay (deprecated)
        (a == 192 && b == 168) ||
        (a == 198 && b in 18..19) || // benchmarking
        (a == 198 && b == 51 && c == 100) || // TEST-NET-2
        (a == 203 && b == 0 && c == 113) || // TEST-NET-3
        a >= 224 // multicast + reservado + broadcast
}

/** 8 grupos de 16 bits de um IPv6 (com :: e IPv4 embutido), ou null. */
private fun parseIpv6Groups(host: String): IntArray? {
    var text = host
    // IPv4 embutido no fim (::ffff:192.168.0.1): vira dois grupos hex.
    if (text.contains('.')) {
        val lastColon = text.lastIndexOf(':')
        if (lastColon < 0) return null
        val v4 = parseInetAtonIpv4(text.substring(lastColon + 1))
            ?: return null
        text = text.substring(0, lastColon + 1) +
            ((v4 shr 16).toInt()).toString(16) + ":" +
            (v4 and 0xFFFF).toInt().toString(16)
    }
    val halves = text.split("::")
    if (halves.size > 2) return null
    fun side(part: String): List<Int>? {
        if (part.isEmpty()) return emptyList()
        return part.split(':').map {
            it.toIntOrNull(16)?.takeIf { g -> g in 0..0xFFFF }
                ?: return null
        }
    }
    val left = side(halves[0]) ?: return null
    val right = if (halves.size == 2) side(halves[1]) ?: return null
        else emptyList()
    val groups = when {
        halves.size == 1 -> left.takeIf { it.size == 8 } ?: return null
        left.size + right.size > 7 -> return null
        else -> left + List(8 - left.size - right.size) { 0 } + right
    }
    return groups.toIntArray()
}

private fun isNonPublicIpv6(g: IntArray): Boolean {
    // IPv4-translated ::ffff:0:a.b.c.d: julga o IPv4 embutido.
    if (g.sliceArray(0..3).all { it == 0 } && g[4] == 0xFFFF &&
        g[5] == 0
    ) {
        return isNonPublicIpv4((g[6].toLong() shl 16) or g[7].toLong())
    }
    // IPv4-mapeado/compatível (::ffff:a.b.c.d, ::a.b.c.d): julga o IPv4.
    if (g.sliceArray(0..4).all { it == 0 } &&
        (g[5] == 0xFFFF || g[5] == 0)
    ) {
        val v4 = (g[6].toLong() shl 16) or g[7].toLong()
        if (v4 != 0L && v4 != 1L) return isNonPublicIpv4(v4)
        return true // :: e ::1
    }
    val first = g[0]
    return when {
        first in 0xFE80..0xFEBF -> true // link-local fe80::/10
        first in 0xFC00..0xFDFF -> true // ULA fc00::/7
        first in 0xFF00..0xFFFF -> true // multicast
        first == 0x2001 && g[1] == 0x0DB8 -> true // documentação
        first == 0x2001 && g[1] == 0x0002 -> true // benchmarking
        first == 0x0100 && g[1] == 0 && g[2] == 0 && g[3] == 0 ->
            true // discard 100::/64
        // 6to4 2002::/16 embute o IPv4 nos grupos 1-2.
        first == 0x2002 -> isNonPublicIpv4(
            (g[1].toLong() shl 16) or g[2].toLong()
        )
        // NAT64 64:ff9b::/96 embute o IPv4 nos grupos 6-7;
        // 64:ff9b:1::/48 é local-use.
        first == 0x0064 && g[1] == 0xFF9B && g[2] == 1 -> true
        first == 0x0064 && g[1] == 0xFF9B &&
            g[2] == 0 && g[3] == 0 && g[4] == 0 && g[5] == 0 ->
            isNonPublicIpv4(
            (g[6].toLong() shl 16) or g[7].toLong()
        )
        // Teredo 2001::/32: túnel, poster/prévia não precisam dele.
        first == 0x2001 && g[1] == 0 -> true
        else -> false
    }
}

private fun originOf(url: String): String? {
    val scheme = schemeFromUrl(url) ?: return null
    val host = hostFromUrl(url) ?: return null
    val port = effectivePortFromUrl(url)
    val defaultPort = if (scheme == "https") 443 else 80
    val hostPart = if (host.contains(':')) "[$host]" else host
    val portPart = if (port != null && port != defaultPort) ":$port" else ""
    return "$scheme://$hostPart$portPart/"
}

/**
 * Headers pra baixar o POSTER sem vazar credencial: os headers nasceram
 * para a URL do vídeo, então Cookie só viaja se o poster for o MESMO host
 * (mesma porta efetiva, sem downgrade — mesma política do motor); para
 * outro host vão só User-Agent e Referer reduzido à origem da página.
 * Null = não baixar: poster em host local/privado quando a página é
 * pública (SSRF via <video poster>) ou cleartext fora do contexto
 * confirmado ([cleartextFetchAllowed]: página HTTPS não busca poster
 * HTTP — mixed-content igual ao do WebView; página HTTP que o usuário
 * abriu busca poster HTTP normalmente).
 */
fun posterRequestHeaders(
    posterUrl: String,
    videoUrl: String,
    pageUrl: String,
    videoHeaders: Map<String, String>
): Map<String, String>? {
    if (!isHttpUrl(posterUrl)) return null
    if (!cleartextFetchAllowed(posterUrl, pageUrl)) return null
    val posterLocal = isLocalOrPrivateHost(hostFromUrl(posterUrl))
    val pageLocal = isLocalOrPrivateHost(hostFromUrl(pageUrl))
    if (posterLocal && !pageLocal) return null
    val out = LinkedHashMap<String, String>()
    videoHeaders["User-Agent"]?.takeIf { it.isNotBlank() }
        ?.let { out["User-Agent"] = it }
    val downgrade = schemeFromUrl(pageUrl) == "https" &&
        schemeFromUrl(posterUrl) == "http"
    if (!downgrade) {
        originOf(pageUrl)?.let { out["Referer"] = it }
    }
    if (isSameHostNoDowngrade(videoUrl, posterUrl)) {
        videoHeaders["Cookie"]?.takeIf { it.isNotBlank() }
            ?.let { out["Cookie"] = it }
    }
    return out
}

/**
 * Redirect do poster só é seguido sem downgrade https -> http e sem salto
 * de host público para local/privado (página pública nunca alcança a LAN
 * através do poster).
 */
fun posterRedirectAllowed(fromUrl: String, toUrl: String, pageUrl: String): Boolean {
    if (!isHttpUrl(toUrl)) return false
    if (schemeFromUrl(fromUrl) == "https" && schemeFromUrl(toUrl) == "http") {
        return false
    }
    val toLocal = isLocalOrPrivateHost(hostFromUrl(toUrl))
    if (toLocal && !isLocalOrPrivateHost(hostFromUrl(pageUrl))) return false
    if (toLocal && !isLocalOrPrivateHost(hostFromUrl(fromUrl))) return false
    return true
}

/** Duração pra exibição: "12:34" / "1:02:03"; null quando desconhecida. */
fun formatVideoDuration(seconds: Double?): String? {
    if (seconds == null || !seconds.isFinite() || seconds <= 0) return null
    val total = seconds.toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        "%d:%02d:%02d".format(Locale.ROOT, h, m, s)
    } else {
        "%d:%02d".format(Locale.ROOT, m, s)
    }
}
