package com.deividpapps.fluxdl.data

import java.util.Locale

/**
 * Políticas puras do ciclo navegador 7 (M10 adblock consistente, M12
 * cleartext coerente e baixas restantes): resposta de bloqueio por tipo,
 * decisão de cleartext, permissão de mídia negada, menu de contexto,
 * throttle de título/URL, auth HTTP e motivo de prévia barrada.
 * Sem android.* pra rodar em teste JVM isolado — constantes da
 * plataforma entram como valores documentados.
 */

// ---------------------------------------------------------------------------
// M10 — Resposta do bloqueio de sub-recurso, por tipo
// ---------------------------------------------------------------------------

/** Corpo da resposta sintética de um sub-recurso bloqueado. */
enum class BrowserBlockedBody { EMPTY, TRANSPARENT_PIXEL }

data class BrowserBlockedResponse(
    val statusCode: Int,
    val reasonPhrase: String,
    val mimeType: String,
    val body: BrowserBlockedBody
)

private val IMAGE_EXTENSIONS = setOf(
    "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico", "avif", "heic"
)
private val SCRIPT_EXTENSIONS = setOf("js", "mjs")
private val STYLE_EXTENSIONS = setOf("css")
private val FONT_EXTENSIONS = setOf("woff", "woff2", "ttf", "otf", "eot")
private val MEDIA_EXTENSIONS = setOf(
    "mp4", "webm", "mov", "mkv", "avi", "mp3", "m4a", "ogg", "wav", "flac"
)
private val DOCUMENT_EXTENSIONS = setOf("html", "htm", "xhtml")

private fun extensionOfUrl(url: String): String {
    val path = pathFromUrl(url).lowercase(Locale.ROOT)
    val lastSegment = path.substringAfterLast('/')
    val dot = lastSegment.lastIndexOf('.')
    if (dot < 0 || dot == lastSegment.length - 1) return ""
    return lastSegment.substring(dot + 1)
}

/**
 * O que responder a um sub-recurso barrado pelo bloqueador.
 *
 * Antes era `200 text/plain` vazio pra tudo: mentia sucesso com corpo
 * de tipo errado (script "carregava" como texto, imagem virava ícone
 * quebrado) e ainda era cacheável — desligar o bloqueador podia não
 * trazer o recurso de volta até o cache expirar.
 *
 * Decisão por tipo, honestidade sem quebrar a página:
 * - Imagem: `200` com GIF transparente de 1x1 (placeholder declarado,
 *   prática padrão de bloqueadores). É o único 200: imagem vazia/204
 *   dispara onerror e ícone quebrado, e página com fallback de imagem
 *   entra em loop de troca de src; o pixel mantém layout e onload sem
 *   fingir conteúdo (1 pixel transparente não é a imagem).
 * - Script/estilo/fonte/mídia/documento (iframe)/fetch e o resto:
 *   `204 No Content` com o mime do tipo esperado e corpo vazio. 204
 *   diz a verdade ("sem conteúdo") e o navegador trata como carga
 *   vazia concluída — script não executa nada, estilo não aplica nada,
 *   sem onerror. `403` foi rejeitado: dispara onerror em massa,
 *   fallback/retry em loop, spam de console e é o sinal que
 *   anti-adblock usa pra detectar bloqueio e punir o usuário.
 *   (403 continua sendo a resposta dos bloqueios de SEGURANÇA —
 *   downgrade/SSRF/POST barrado — onde recusar é o ponto.)
 *
 * Quem monta a resposta adiciona `Cache-Control: no-store`: bloqueio
 * nunca pode ficar cacheado como se fosse o recurso real.
 *
 * O tipo vem da extensão do caminho e, sem extensão conhecida, do
 * `Accept` da requisição (fetch de JSON, imagem sem extensão etc.).
 */
fun browserBlockedResponseFor(
    url: String,
    acceptHeader: String? = null
): BrowserBlockedResponse {
    val ext = extensionOfUrl(url)
    val accept = acceptHeader?.lowercase(Locale.ROOT).orEmpty()
    fun noContent(mime: String) = BrowserBlockedResponse(
        statusCode = 204,
        reasonPhrase = "No Content",
        mimeType = mime,
        body = BrowserBlockedBody.EMPTY
    )
    return when {
        ext in IMAGE_EXTENSIONS ||
            (ext.isEmpty() && accept.startsWith("image/")) ->
            BrowserBlockedResponse(
                statusCode = 200,
                reasonPhrase = "OK",
                mimeType = "image/gif",
                body = BrowserBlockedBody.TRANSPARENT_PIXEL
            )
        ext in SCRIPT_EXTENSIONS -> noContent("application/javascript")
        ext in STYLE_EXTENSIONS -> noContent("text/css")
        ext in FONT_EXTENSIONS -> noContent("font/woff2")
        ext in MEDIA_EXTENSIONS -> noContent("video/mp4")
        ext in DOCUMENT_EXTENSIONS -> noContent("text/html")
        accept.contains("application/json") -> noContent("application/json")
        accept.contains("text/html") -> noContent("text/html")
        accept.contains("text/css") -> noContent("text/css")
        accept.contains("javascript") -> noContent("application/javascript")
        else -> noContent("text/plain")
    }
}

// ---------------------------------------------------------------------------
// M12 — Cleartext (HTTP sem criptografia) coerente e escopado por política
// ---------------------------------------------------------------------------

/**
 * Decisão de buscar um destino HTTP fora do WebView (poster, prévia,
 * lista de filtros). O manifesto libera cleartext na plataforma
 * (`usesCleartextTraffic`) porque networkSecurityConfig não é dinâmico
 * por host confirmado — sem isso, poster/prévia/lista HTTP morriam no
 * HttpURLConnection/MediaPlayer (targetSdk 36) enquanto a página HTTP
 * e o motor Rust funcionavam: incoerente e silencioso. A trava real é
 * esta política, aplicada em TODO caminho de busca HTTP do app:
 * HTTP só sai onde o usuário já confirmou o contexto sem criptografia.
 */
enum class CleartextDecision {
    /** HTTPS: sempre permitido. */
    ALLOWED_HTTPS,

    /** HTTP com confirmação explícita do destino (lista de filtros). */
    ALLOWED_CONFIRMED_HTTP,

    /**
     * HTTP dentro de página HTTP que o usuário já abriu: poster/prévia
     * herdam o contexto sem criptografia que ele já aceitou ao navegar.
     */
    ALLOWED_HTTP_PAGE_CONTEXT,

    /** Página HTTPS buscando HTTP: downgrade/mixed-content, barrado. */
    BLOCKED_DOWNGRADE,

    /** HTTP sem confirmação e sem página HTTP de origem: barrado. */
    BLOCKED_UNCONFIRMED_HTTP,

    /** Esquema que não é http/https: nunca buscar. */
    BLOCKED_SCHEME
}

fun cleartextFetchDecision(
    targetUrl: String,
    pageUrl: String = "",
    userConfirmedHttp: Boolean = false
): CleartextDecision = when (schemeFromUrl(targetUrl)) {
    "https" -> CleartextDecision.ALLOWED_HTTPS
    "http" -> when {
        userConfirmedHttp -> CleartextDecision.ALLOWED_CONFIRMED_HTTP
        schemeFromUrl(pageUrl) == "http" ->
            CleartextDecision.ALLOWED_HTTP_PAGE_CONTEXT
        schemeFromUrl(pageUrl) == "https" ->
            CleartextDecision.BLOCKED_DOWNGRADE
        else -> CleartextDecision.BLOCKED_UNCONFIRMED_HTTP
    }
    else -> CleartextDecision.BLOCKED_SCHEME
}

fun cleartextFetchAllowed(
    targetUrl: String,
    pageUrl: String = "",
    userConfirmedHttp: Boolean = false
): Boolean = when (
    cleartextFetchDecision(targetUrl, pageUrl, userConfirmedHttp)
) {
    CleartextDecision.ALLOWED_HTTPS,
    CleartextDecision.ALLOWED_CONFIRMED_HTTP,
    CleartextDecision.ALLOWED_HTTP_PAGE_CONTEXT -> true
    CleartextDecision.BLOCKED_DOWNGRADE,
    CleartextDecision.BLOCKED_UNCONFIRMED_HTTP,
    CleartextDecision.BLOCKED_SCHEME -> false
}

/** Por que a prévia de vídeo não pode tocar (pra erro explicado na UI). */
enum class BrowserPreviewBlockReason {
    /** Pode tocar (a política de destino aprovou). */
    NONE,

    /** Vídeo HTTP em página HTTPS: sem criptografia, barrado. */
    CLEARTEXT_DOWNGRADE,

    /** Vídeo na rede local pedido por página pública (SSRF). */
    LOCAL_FROM_PUBLIC,

    /**
     * Playlist HLS/DASH disfarçada de arquivo direto (Content-Type ou
     * magic bytes): sem prévia, porque segmento de playlist escaparia
     * da política salto a salto do proxy. Retry não muda o formato.
     */
    PLAYLIST_DISGUISED,

    /** Não é http/https ou outro motivo genérico de política. */
    NOT_ALLOWED
}

/**
 * Motivo da prévia barrada, na mesma ordem de [browserPreviewAllowed]:
 * quem barra decide a mensagem. Retry só faz sentido pra falha de rede
 * (NONE que falhou ao tocar); motivo de política não muda com retry.
 *
 * [dnsResolvesToPrivate] é o resultado do DNS-check do salto (nome
 * público resolvendo pra IP privado a partir de página pública): o
 * host textual é público, então sem esse sinal o motivo saía NONE e a
 * UI mostrava erro genérico COM retry pra um bloqueio de SSRF. Quem
 * barra por DNS passa `true` no ponto do bloqueio e o motivo é
 * LOCAL_FROM_PUBLIC, sem retry.
 *
 * HTTP sem página HTTP de origem (página vazia/desconhecida) é
 * cleartext não confirmado: NOT_ALLOWED, também sem retry — antes
 * caía no NONE e ganhava retry morto.
 */
fun browserPreviewBlockReason(
    videoUrl: String,
    pageUrl: String,
    dnsResolvesToPrivate: Boolean = false
): BrowserPreviewBlockReason = when {
    !isHttpUrl(videoUrl) -> BrowserPreviewBlockReason.NOT_ALLOWED
    schemeFromUrl(pageUrl) == "https" &&
        schemeFromUrl(videoUrl) == "http" ->
        BrowserPreviewBlockReason.CLEARTEXT_DOWNGRADE
    isLocalOrPrivateHost(hostFromUrl(videoUrl)) &&
        !isLocalOrPrivateHost(hostFromUrl(pageUrl)) ->
        BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC
    dnsResolvesToPrivate &&
        !isLocalOrPrivateHost(hostFromUrl(pageUrl)) ->
        BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC
    schemeFromUrl(videoUrl) == "http" &&
        schemeFromUrl(pageUrl) != "http" ->
        BrowserPreviewBlockReason.NOT_ALLOWED
    else -> BrowserPreviewBlockReason.NONE
}

/**
 * Retry da prévia só pra falha que pode mudar (rede/player). Motivo de
 * política/formato (downgrade, rede local, playlist disfarçada) não
 * muda tentando de novo — oferecer retry aí é botão morto.
 */
fun browserPreviewRetryable(
    reason: BrowserPreviewBlockReason?,
    playerError: Boolean
): Boolean = when (reason) {
    // NOT_ALLOWED também é política (esquema, cleartext não
    // confirmado, redirect inválido): repetir o mesmo pedido barra
    // igual, então sem retry. Só NONE (aprovado, falhou tocando) e
    // motivo desconhecido (null) são falha que pode mudar.
    BrowserPreviewBlockReason.CLEARTEXT_DOWNGRADE,
    BrowserPreviewBlockReason.LOCAL_FROM_PUBLIC,
    BrowserPreviewBlockReason.PLAYLIST_DISGUISED,
    BrowserPreviewBlockReason.NOT_ALLOWED -> false
    BrowserPreviewBlockReason.NONE, null -> true
} || (playerError && reason == null)

/**
 * Estado do último motivo de bloqueio de UMA tentativa de prévia.
 *
 * Sucesso concorrente NÃO zera o motivo: o player abre vários pedidos
 * (inicial, seek, buffer) e um pedido servido com sucesso apagava o
 * motivo de outro pedido barrado antes do onError ler — a UI caía no
 * erro genérico com retry. O motivo só sai numa nova tentativa
 * explícita ([clearForNewAttempt]; na prática o retry cria proxy
 * novo, com estado novo). Registrar NONE não apaga motivo real.
 */
class PreviewBlockReasonState {
    @Volatile
    var current: BrowserPreviewBlockReason =
        BrowserPreviewBlockReason.NONE
        private set

    fun record(reason: BrowserPreviewBlockReason) {
        if (reason != BrowserPreviewBlockReason.NONE) current = reason
    }

    fun clearForNewAttempt() {
        current = BrowserPreviewBlockReason.NONE
    }
}

/** Content-Type de playlist HLS/DASH (prévia nunca serve playlist). */
fun isPlaylistContentType(contentType: String?): Boolean =
    when (contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "audio/mpegurl",
        "audio/x-mpegurl",
        "application/dash+xml" -> true
        else -> false
    }

// ---------------------------------------------------------------------------
// M12 — Proxy loopback da prévia: o MediaPlayer nunca fala com a rede
// ---------------------------------------------------------------------------

/**
 * Por que proxy: entregar a URL (mesmo já validada por probe) ao
 * MediaPlayer deixava o GET do player seguir redirect SÓ-para-o-player
 * pra http:// (downgrade) ou pra rede local (SSRF) sem controle —
 * servidor que diferencia o probe Range do GET do player furava a
 * política. Com o proxy, o player só fala com 127.0.0.1 e CADA pedido
 * dele (inicial, seek/Range) é buscado por nós com validação salto a
 * salto: sem downgrade, sem público->local, DNS-check por salto, sem
 * Cookie, Referer recalculado por salto, playlist barrada. Residual
 * declarado: DNS TOCTOU (check resolve, conexão resolve de novo) e o
 * token da sessão é bearer enquanto a prévia vive (192 bits, só no
 * nosso processo/player; outro app não tem como lê-lo).
 */

/** Caminho autorizado do proxy: /<token>/preview, token exato. */
fun previewProxyPathAuthorized(path: String?, token: String): Boolean {
    if (path.isNullOrEmpty() || token.isEmpty()) return false
    val expected = "/$token/preview"
    // Comparação em tempo constante: token não vaza por timing.
    return java.security.MessageDigest.isEqual(
        path.toByteArray(Charsets.UTF_8),
        expected.toByteArray(Charsets.UTF_8)
    )
}

/**
 * Range do player saneado pra repassar ao upstream: só faixa única
 * `bytes=inicio-fim`, `bytes=inicio-` ou sufixo `bytes=-N`, sem
 * controle/CRLF e com teto de tamanho. Qualquer outra forma vira null
 * (busca cheia) em vez de repassar header plantado.
 */
fun sanitizePreviewRangeHeader(value: String?): String? {
    val v = value?.trim() ?: return null
    if (v.isEmpty() || v.length > 64) return null
    if (!v.startsWith("bytes=", ignoreCase = true)) return null
    val spec = v.substring(6).trim()
    if (spec.contains(',')) return null
    val dash = spec.indexOf('-')
    if (dash < 0) return null
    val startPart = spec.substring(0, dash).trim()
    val endPart = spec.substring(dash + 1).trim()
    if (startPart.isEmpty() && endPart.isEmpty()) return null
    if (startPart.any { !it.isDigit() } || endPart.any { !it.isDigit() }) {
        return null
    }
    val start = startPart.toLongOrNull()
    val end = endPart.toLongOrNull()
    if (startPart.isNotEmpty() && start == null) return null
    if (endPart.isNotEmpty() && end == null) return null
    if (start != null && end != null && end < start) return null
    if (start == null && (end == null || end <= 0L)) return null
    return "bytes=$startPart-$endPart"
}

/** O Range pede do início (só aí magic bytes de playlist valem)? */
fun previewRangeStartsAtZero(rangeHeader: String?): Boolean {
    val v = sanitizePreviewRangeHeader(rangeHeader) ?: return true
    val start = v.substringAfter("bytes=").substringBefore('-')
    // Sufixo (bytes=-N) é o FIM do arquivo: magic bytes não valem lá.
    return start.toLongOrNull() == 0L
}

/**
 * Varredura de magic bytes é exigida neste pedido? Sempre que o
 * Range PEDIDO começa em 0 (ou busca cheia sem Range). O
 * Content-Range DECLARADO pelo upstream de propósito não entra na
 * decisão: servidor que recebe pedido 0, declara início != 0 e
 * entrega #EXTM3U no byte 0 não pula a checagem mentindo o header.
 * Seek pra meio do arquivo (início > 0 ou sufixo) não varre: magic
 * bytes só valem no início.
 */
fun previewPlaylistScanRequired(requestedRange: String?): Boolean =
    previewRangeStartsAtZero(requestedRange)

/**
 * Nome de header válido (token RFC 7230, sem separadores/CRLF).
 * Allowlist já fixa os nomes que saem; isto é a trava de sanidade
 * pra qualquer nome que um dia entre nela — nome com CRLF nunca
 * atravessa pra linha de pedido upstream.
 */
fun isValidPreviewHeaderName(name: String?): Boolean {
    val n = name ?: return false
    if (n.isEmpty() || n.length > 64) return false
    return n.all { c ->
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
            c in "!#\$%&'*+-.^_`|~"
    }
}

/** Valor de header seguro: sem controle/CRLF e com teto de tamanho. */
fun sanitizePreviewHeaderValue(value: String?): String? {
    val v = value?.trim() ?: return null
    if (v.isEmpty() || v.length > 512) return null
    if (v.any { it.isISOControl() }) return null
    return v
}

/**
 * Headers do salto upstream do proxy: ALLOWLIST estrita — só
 * User-Agent (validado), Referer recalculado pro destino DESTE salto,
 * Range saneado do player e `Accept-Encoding: identity`. Todo o resto
 * fica fora, inclusive Cookie, Authorization e X-Api-Key: prévia não
 * é download autenticado e header plantado (nome com CRLF, credencial
 * de outro contexto) nunca atravessa pra rede nem pra outro host de
 * redirect.
 *
 * `identity` é obrigatório: sem ele o upstream pode responder gzip e
 * o Content-Length/Content-Range repassados ao player descreveriam o
 * corpo codificado como se fosse o vídeo cru (seek e tamanho
 * quebrados). Quem ignora o identity e gzipa mesmo assim é barrado
 * por [previewContentEncodingAcceptable] antes de servir.
 */
fun previewUpstreamHeaders(
    baseHeaders: Map<String, String>,
    destinationUrl: String,
    rangeHeader: String?
): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    val userAgent = baseHeaders.entries.firstOrNull { (k, _) ->
        k.trim().equals("User-Agent", ignoreCase = true) &&
            isValidPreviewHeaderName(k.trim())
    }?.value
    sanitizePreviewHeaderValue(userAgent)?.let {
        out["User-Agent"] = it
    }
    refererForDestination(
        baseHeaders.entries.firstOrNull { (k, _) ->
            k.trim().equals("Referer", ignoreCase = true)
        }?.value,
        destinationUrl
    )?.let { referer ->
        sanitizePreviewHeaderValue(referer)?.let { out["Referer"] = it }
    }
    sanitizePreviewRangeHeader(rangeHeader)?.let { out["Range"] = it }
    out["Accept-Encoding"] = "identity"
    return out
}

/**
 * Content-Encoding da resposta upstream é servível ao player? Só
 * ausente/vazio/identity: pedimos identity, e corpo gzip/deflate/br
 * repassado com Content-Length/Range do codificado corrompe o stream
 * (o player leria bytes comprimidos como vídeo). Codificado apesar
 * do pedido = não servir (502 honesto), nunca fingir que é cru.
 */
fun previewContentEncodingAcceptable(contentEncoding: String?): Boolean {
    val v = contentEncoding?.trim()?.lowercase(Locale.ROOT)
    return v.isNullOrEmpty() || v == "identity"
}

/**
 * Salto de redirect do proxy pode ser seguido? Mesma política do
 * poster/prévia: destino http(s), sem downgrade https->http, sem
 * público->local e cleartext só no contexto já aceito da página.
 */
fun previewHopAllowed(
    fromUrl: String,
    toUrl: String,
    pageUrl: String
): Boolean =
    posterRedirectAllowed(fromUrl, toUrl, pageUrl) &&
        browserPreviewAllowed(toUrl, pageUrl)

/** Header de resposta seguro pra repassar ao player (sem CRLF). */
fun sanitizePreviewResponseHeader(value: String?): String? {
    val v = value?.trim() ?: return null
    if (v.isEmpty() || v.length > 256) return null
    if (v.any { it.isISOControl() }) return null
    return v
}

/**
 * Teto total (fila do executor + leitura do cabeçalho) de um pedido
 * ao proxy, contado do accept. O player é local e manda o pedido na
 * hora; 15s é folga enorme pra ele e teto duro pra slowloris.
 */
const val PREVIEW_PROXY_HEADER_DEADLINE_MS: Long = 15_000L

/**
 * soTimeout da PRÓXIMA leitura do cabeçalho dado o deadline absoluto:
 * o menor entre o teto por leitura e o que resta até o deadline, ou
 * null se o deadline já venceu (fechar o socket). Sem deadline
 * absoluto, trickle de 1 byte por janela de soTimeout segurava as 4
 * threads do proxy por horas, e socket esperando na fila do executor
 * não tinha timeout nenhum. Relógio monotônico entra por parâmetro.
 */
fun previewProxyHeaderReadTimeoutMs(
    deadlineMs: Long,
    nowMs: Long,
    perReadCapMs: Int
): Int? {
    val remaining = deadlineMs - nowMs
    if (remaining <= 0L) return null
    return minOf(perReadCapMs.toLong(), remaining)
        .coerceAtLeast(1L).toInt()
}

/** Teto de varredura de magic bytes de playlist (padding incluso). */
const val PREVIEW_PLAYLIST_SCAN_MAX_BYTES: Int = 64 * 1024

/** Veredito da varredura de magic bytes sobre o prefixo lido. */
enum class PlaylistPrefixVerdict {
    /** É playlist HLS/DASH (ou padding/comentário sem fim até o teto). */
    PLAYLIST,

    /** Começa como arquivo direto: pode servir. */
    NOT_PLAYLIST,

    /** Só padding/comentário/magic parcial até aqui: ler mais. */
    NEED_MORE
}

/**
 * [bytes] termina em prefixo válido e incompleto de sequência UTF-8
 * multibyte (ex.: EF ou EF BB, começo de BOM partido entre leituras)?
 * O decode parcial disso vira um único U+FFFD final, indistinguível
 * de lixo — quem lê o prefixo calcula isto em nível de byte, antes
 * do decode, e passa pra [playlistPrefixVerdict] não fechar
 * NOT_PLAYLIST definitivo sobre um BOM que ainda pode completar.
 *
 * Sequência que nunca completa válida NÃO conta (já é lixo
 * definitivo, decide sem esperar): lead C0/C1 (overlong) ou F5..FF,
 * segundo byte fora da faixa do lead (E0 80..9F/F0 80..8F overlong,
 * ED A0..BF surrogate, F4 90..BF acima de U+10FFFF), continuação
 * órfã e sequência já completa.
 */
fun hasTrailingIncompleteUtf8(bytes: ByteArray): Boolean {
    // Lead de sequência incompleta está a no máximo 3 bytes do fim
    // (presentes 1..3 de 2..4); depois dele só há continuações.
    var leadIndex = -1
    var lead = 0
    val from = maxOf(0, bytes.size - 3)
    for (idx in bytes.size - 1 downTo from) {
        val b = bytes[idx].toInt() and 0xFF
        if (b < 0x80) return false
        if (b >= 0xC0) {
            leadIndex = idx
            lead = b
            break
        }
    }
    if (leadIndex < 0) return false
    val expected = when (lead) {
        in 0xC2..0xDF -> 2
        in 0xE0..0xEF -> 3
        in 0xF0..0xF4 -> 4
        else -> return false
    }
    val present = bytes.size - leadIndex
    if (present >= expected) return false
    if (present >= 2) {
        val second = bytes[leadIndex + 1].toInt() and 0xFF
        val secondOk = when (lead) {
            0xE0 -> second in 0xA0..0xBF
            0xED -> second in 0x80..0x9F
            0xF0 -> second in 0x90..0xBF
            0xF4 -> second in 0x80..0x8F
            else -> second in 0x80..0xBF
        }
        if (!secondOk) return false
    }
    return true
}

/**
 * Magic bytes de playlist pulando padding inicial: BOM, whitespace,
 * comentários XML (`<!-- -->`), instruções de processamento
 * (`<? ?>`) e DOCTYPE antes de `#EXTM3U`/`<MPD`. Prefixo fixo de
 * 4096 escapava com `" ".repeat(5000) + "#EXTM3U"` ou comentário XML
 * antes do `<MPD>`: quem lê continua lendo enquanto o veredito é
 * NEED_MORE, até [PREVIEW_PLAYLIST_SCAN_MAX_BYTES].
 *
 * [trailingIncompleteUtf8] (de [hasTrailingIncompleteUtf8] sobre os
 * bytes crus): o U+FFFD final do decode é sequência multibyte
 * partida entre leituras — se ele é o primeiro conteúdo após
 * padding/comentário, ainda pode completar em BOM (EF BB BF) e
 * revelar playlist, então NEED_MORE em vez de NOT_PLAYLIST
 * definitivo. U+FFFD genuíno/completo (flag falsa) decide já, e
 * incompleto dentro de comentário/PI/DOCTYPE já caía em NEED_MORE
 * por falta de fechamento. No EOF ([endOfBody]) BOM parcial decide
 * pelo que há: NOT_PLAYLIST, sem travar esperando byte que não vem.
 *
 * No teto ainda indeciso (só padding/comentário sem conteúdo) o
 * veredito é PLAYLIST (fail-closed): arquivo de vídeo direto começa
 * com magic próprio (ftyp/EBML/etc.) nos primeiros bytes, nunca com
 * 64 KiB de espaço/comentário. [endOfBody] fecha a decisão sem ler
 * mais: corpo que é só padding/magic parcial não é playlist servível
 * nem vídeo — mas também não é playlist, então NOT_PLAYLIST e o
 * player recebe o corpo curto e erra honestamente.
 */
fun playlistPrefixVerdict(
    prefix: String,
    endOfBody: Boolean,
    atScanCap: Boolean = false,
    trailingIncompleteUtf8: Boolean = false
): PlaylistPrefixVerdict {
    var i = 0
    val n = prefix.length
    fun needMore(): PlaylistPrefixVerdict = when {
        endOfBody -> PlaylistPrefixVerdict.NOT_PLAYLIST
        atScanCap -> PlaylistPrefixVerdict.PLAYLIST
        else -> PlaylistPrefixVerdict.NEED_MORE
    }
    // Magic parcial no fim do lido ("#EXT", "<!-", "<MP"): só decide
    // com mais bytes. Sem substring do resto inteiro: comentário
    // repetido até o teto não vira varredura quadrática.
    fun partialMagicAtEnd(): Boolean {
        val remaining = n - i
        if (remaining >= 9) return false
        val rest = prefix.substring(i)
        return "#EXTM3U".startsWith(rest) ||
            "<!--".startsWith(rest) || "<?".startsWith(rest) ||
            "<!DOCTYPE".startsWith(rest, ignoreCase = true) ||
            "<MPD".startsWith(rest)
    }
    while (true) {
        while (i < n && prefix[i] in "\uFEFF \t\r\n") i++
        if (i >= n) return needMore()
        when {
            prefix.startsWith("#EXTM3U", i) ->
                return PlaylistPrefixVerdict.PLAYLIST
            prefix.startsWith("<!--", i) -> {
                val end = prefix.indexOf("-->", i + 4)
                if (end < 0) return needMore()
                i = end + 3
            }
            prefix.startsWith("<?", i) -> {
                val end = prefix.indexOf("?>", i + 2)
                if (end < 0) return needMore()
                i = end + 2
            }
            prefix.startsWith("<!DOCTYPE", i, ignoreCase = true) -> {
                // Subconjunto interno [ ... ] pode conter '>'.
                val bracket = prefix.indexOf('[', i + 9)
                val end = if (bracket >= 0 &&
                    (prefix.indexOf('>', i + 9).let {
                        it < 0 || bracket < it
                    })
                ) {
                    prefix.indexOf("]>", bracket).let {
                        if (it < 0) -1 else it + 1
                    }
                } else {
                    prefix.indexOf('>', i + 9)
                }
                if (end < 0) return needMore()
                i = end + 1
            }
            prefix.startsWith("<MPD", i) -> {
                // <MPD precisa ser a tag, não prefixo de outra coisa.
                val after = prefix.getOrNull(i + 4)
                return if (after == null) {
                    needMore()
                } else if (after in " \t\r\n>/") {
                    PlaylistPrefixVerdict.PLAYLIST
                } else {
                    PlaylistPrefixVerdict.NOT_PLAYLIST
                }
            }
            // Sequência multibyte partida bem na posição decisiva
            // (início, após padding/comentário): o U+FFFD final
            // ainda pode completar em BOM e o magic vir depois.
            trailingIncompleteUtf8 && i == n - 1 &&
                prefix[i] == '\uFFFD' -> return needMore()
            partialMagicAtEnd() -> return needMore()
            else -> return PlaylistPrefixVerdict.NOT_PLAYLIST
        }
    }
}

// ---------------------------------------------------------------------------
// Baixa — Permissão de mídia/geolocalização: negar por padrão, avisando
// ---------------------------------------------------------------------------

/** O que a página pediu (PermissionRequest.RESOURCE_* da plataforma). */
enum class BrowserPermissionKind {
    CAMERA, MICROPHONE, PROTECTED_MEDIA, MIDI, OTHER
}

// Valores de PermissionRequest.RESOURCE_* (android.webkit), copiados
// como texto pra política continuar pura e testável.
const val BROWSER_PERMISSION_RESOURCE_VIDEO_CAPTURE: String =
    "android.webkit.resource.VIDEO_CAPTURE"
const val BROWSER_PERMISSION_RESOURCE_AUDIO_CAPTURE: String =
    "android.webkit.resource.AUDIO_CAPTURE"
const val BROWSER_PERMISSION_RESOURCE_PROTECTED_MEDIA_ID: String =
    "android.webkit.resource.PROTECTED_MEDIA_ID"
const val BROWSER_PERMISSION_RESOURCE_MIDI_SYSEX: String =
    "android.webkit.resource.MIDI_SYSEX"

/**
 * Classifica os recursos pedidos, sem duplicar e em ordem estável.
 * A decisão do app é sempre negar (câmera/microfone nunca são
 * concedidos a página web aqui); isto só nomeia o aviso ao usuário.
 */
fun browserPermissionKinds(
    resources: Collection<String>
): List<BrowserPermissionKind> {
    val kinds = LinkedHashSet<BrowserPermissionKind>()
    for (resource in resources) {
        kinds += when (resource) {
            BROWSER_PERMISSION_RESOURCE_VIDEO_CAPTURE ->
                BrowserPermissionKind.CAMERA
            BROWSER_PERMISSION_RESOURCE_AUDIO_CAPTURE ->
                BrowserPermissionKind.MICROPHONE
            BROWSER_PERMISSION_RESOURCE_PROTECTED_MEDIA_ID ->
                BrowserPermissionKind.PROTECTED_MEDIA
            BROWSER_PERMISSION_RESOURCE_MIDI_SYSEX ->
                BrowserPermissionKind.MIDI
            else -> BrowserPermissionKind.OTHER
        }
    }
    return kinds.toList()
}

/** Variante da mensagem de permissão negada, por tipo pedido. */
enum class BrowserPermissionDeniedVariant {
    /** Câmera/microfone: a mensagem nomeia esses dois. */
    CAMERA_MICROPHONE,

    /** DRM/MIDI/outro: mensagem genérica, sem falar de câmera/mic. */
    OTHER_RESOURCE,

    /** Mistura dos dois grupos: mensagem neutra nomeando o pedido. */
    MIXED
}

fun browserPermissionDeniedVariant(
    kinds: Collection<BrowserPermissionKind>
): BrowserPermissionDeniedVariant {
    val cameraMic = kinds.any {
        it == BrowserPermissionKind.CAMERA ||
            it == BrowserPermissionKind.MICROPHONE
    }
    val other = kinds.any {
        it != BrowserPermissionKind.CAMERA &&
            it != BrowserPermissionKind.MICROPHONE
    }
    return when {
        cameraMic && other -> BrowserPermissionDeniedVariant.MIXED
        cameraMic -> BrowserPermissionDeniedVariant.CAMERA_MICROPHONE
        else -> BrowserPermissionDeniedVariant.OTHER_RESOURCE
    }
}

// ---------------------------------------------------------------------------
// Baixa — Menu de contexto (toque longo em link/imagem)
// ---------------------------------------------------------------------------

/** Alvo do toque longo que o navegador sabe tratar. */
enum class BrowserContextTargetKind { LINK, IMAGE, IMAGE_LINK }

data class BrowserContextTarget(
    val kind: BrowserContextTargetKind,
    val url: String
)

// Valores de WebView.HitTestResult.*_TYPE (android.webkit).
const val BROWSER_HIT_SRC_ANCHOR: Int = 4
const val BROWSER_HIT_SRC_IMAGE_ANCHOR: Int = 5
const val BROWSER_HIT_IMAGE: Int = 6

/**
 * Toque longo -> alvo tratável, ou null (texto, e-mail, telefone,
 * campo editável, desconhecido: o comportamento padrão fica).
 * Só http/https vira menu: javascript:/data:/blob: de link plantado
 * não ganha ação de baixar/abrir. Em imagem dentro de link, o
 * HitTestResult só entrega a URL da IMAGEM (a do link não é exposta
 * pela plataforma) — o menu trata a imagem e declara isso no título.
 */
fun browserContextTarget(
    hitType: Int,
    extra: String?
): BrowserContextTarget? {
    val url = extra?.trim().orEmpty()
    if (!isHttpUrl(url)) return null
    val kind = when (hitType) {
        BROWSER_HIT_SRC_ANCHOR -> BrowserContextTargetKind.LINK
        BROWSER_HIT_IMAGE -> BrowserContextTargetKind.IMAGE
        BROWSER_HIT_SRC_IMAGE_ANCHOR -> BrowserContextTargetKind.IMAGE_LINK
        else -> return null
    }
    return BrowserContextTarget(kind, url)
}

/**
 * Baixar/abrir pelo menu é ação explícita do usuário com o host
 * visível no título — vale mesmo cross-host e mesmo host de anúncio
 * de lista instalada (ele escolheu). Rede popunder conhecida continua
 * barrada também aqui (proteção de navegação, não do bloqueador):
 * copiar o link continua permitido.
 */
fun browserContextActionBlocked(url: String): Boolean =
    isKnownPopunderUrl(url)

// ---------------------------------------------------------------------------
// Baixa — Throttle de título/URL (spam de document.title/pushState)
// ---------------------------------------------------------------------------

/** O que fazer com uma atualização que chegou agora. */
sealed interface BrowserThrottleAction {
    /** Aplicar já (primeira ou janela vencida). */
    data object ApplyNow : BrowserThrottleAction

    /**
     * Guardar como pendente e agendar o flush daqui a [delayMs].
     * [token] identifica ESTE agendamento: o runnable do flush tem que
     * chamar `flush(now, token)` SEMPRE (mesmo se a geração da guia
     * morreu) — é isso que limpa o estado; aplicar o valor é decisão
     * separada de quem chama. Sem a chamada, o throttle fica com
     * flushScheduled órfão e toda oferta seguinte vira AlreadyScheduled
     * sem flush: o valor final nunca aplica.
     */
    data class ScheduleFlush(
        val delayMs: Long,
        val token: Long
    ) : BrowserThrottleAction

    /** Já há flush agendado: só trocar o valor pendente. */
    data object AlreadyScheduled : BrowserThrottleAction
}

/**
 * Freio de atualizações de UI/persistência (título, URL da barra):
 * página fazendo spam de `document.title`/`history.pushState` não
 * recompõe a tela nem regrava as guias a cada chamada. O valor FINAL
 * nunca se perde: quem chama guarda o último pendente e o flush
 * agendado aplica ele. Relógio monotônico entra por parâmetro (puro).
 */
class BrowserUpdateThrottle(
    private val minIntervalMs: Long = BROWSER_TITLE_THROTTLE_MS
) {
    private var lastAppliedAtMs: Long? = null
    private var scheduledToken: Long? = null
    private var nextToken: Long = 0L

    /** Há flush agendado esperando? (diagnóstico/teste) */
    val hasScheduledFlush: Boolean get() = scheduledToken != null

    fun offer(nowMs: Long): BrowserThrottleAction {
        val last = lastAppliedAtMs
        if (last == null || nowMs - last >= minIntervalMs) {
            lastAppliedAtMs = nowMs
            scheduledToken = null
            return BrowserThrottleAction.ApplyNow
        }
        if (scheduledToken != null) {
            return BrowserThrottleAction.AlreadyScheduled
        }
        val token = ++nextToken
        scheduledToken = token
        return BrowserThrottleAction.ScheduleFlush(
            delayMs = (last + minIntervalMs - nowMs).coerceAtLeast(1L),
            token = token
        )
    }

    /**
     * Flush agendado venceu: limpa o agendamento DESTE token e devolve
     * true se havia pendente dele. Token velho (runnable atrasado de
     * agendamento já substituído/resetado) devolve false SEM limpar o
     * agendamento novo. Quem chama chama isto incondicionalmente e só
     * depois decide aplicar (geração viva, guia viva) — geração morta
     * descarta o valor, nunca o estado do throttle.
     */
    fun flush(nowMs: Long, token: Long): Boolean {
        if (scheduledToken != token) return false
        scheduledToken = null
        lastAppliedAtMs = nowMs
        return true
    }

    /**
     * Flush final forçado (dispose/evicção): limpa qualquer agendamento
     * e devolve true se havia pendente pra aplicar já — sair da tela
     * <300ms após um pushState não perde a URL/título final persistido.
     */
    fun flushPendingNow(nowMs: Long): Boolean {
        if (scheduledToken == null) return false
        scheduledToken = null
        lastAppliedAtMs = nowMs
        return true
    }

    /** Aplicação forçada (pageFinished): zera pendente e janela. */
    fun reset(nowMs: Long) {
        scheduledToken = null
        lastAppliedAtMs = nowMs
    }
}

/** Janela do throttle de título/URL: imperceptível, corta o spam. */
const val BROWSER_TITLE_THROTTLE_MS: Long = 300L

// ---------------------------------------------------------------------------
// Baixa — Auth HTTP (401): diálogo seguro, sem vazar credencial
// ---------------------------------------------------------------------------

/**
 * Realm do desafio 401 saneado pra exibição: sem caracteres de
 * controle/quebra de linha (realm plantado não forja texto do
 * diálogo) e com teto. Vazio vira "" (a UI omite a linha).
 */
fun sanitizeHttpAuthRealm(realm: String?): String =
    realm.orEmpty()
        .filter { !it.isISOControl() }
        .trim()
        .take(80)

/**
 * O desafio veio de host diferente do da página (sub-recurso/iframe
 * pedindo senha)? O diálogo avisa: credencial digitada vai pro host
 * do desafio, nunca pro da página — e o handler da plataforma é
 * vinculado a esse host/realm, então não há como vazar cross-host
 * pelo proceed. Sem página conhecida, avisa também (fail-safe).
 */
fun httpAuthCrossHost(authHost: String?, pageHost: String?): Boolean {
    val auth = authHost?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
    val page = pageHost?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
    if (auth.isNullOrEmpty()) return true
    if (page.isNullOrEmpty()) return true
    return auth != page
}

/**
 * O desafio 401 veio sem criptografia (HTTP)? A plataforma só entrega
 * host/realm, sem esquema: só dá pra afirmar HTTP quando o host do
 * desafio é o da página atual e ela é http://. Cross-host o esquema é
 * desconhecido (o aviso de outro site cobre esse caso) — não inventar
 * nem "seguro" nem "inseguro" sem evidência.
 */
fun httpAuthInsecure(pageUrl: String?, authHost: String?): Boolean {
    if (pageUrl.isNullOrBlank()) return false
    if (schemeFromUrl(pageUrl) != "http") return false
    val pageHost = hostFromUrl(pageUrl)?.lowercase(Locale.ROOT)
        ?.trimEnd('.')
    val auth = authHost?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
    return !pageHost.isNullOrEmpty() && pageHost == auth
}
