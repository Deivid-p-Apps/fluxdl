package com.deividpapps.fluxdl.data

import java.net.URI
import java.util.Locale

// Preguiçoso (nunca no <clinit>): ver HLS_VARIABLE_PATTERN.
private val HLS_BYTES_RANGE_REGEX by lazy {
    Regex("""bytes ([0-9]+)-([0-9]+)/([0-9]+|\*)""")
}

/**
 * Parser HLS puro (JVM, sem android.*): master playlist (variantes e
 * renditions de áudio) e media playlist (segmentos, chave AES-128,
 * init fMP4, byte-range). É a base testável do ciclo "HLS tocável":
 * o download em si mora em service/SegmentRuntime.kt.
 *
 * Recusas honestas, nunca fingimento:
 * - live (sem EXT-X-ENDLIST): não é arquivo fechado, recusado;
 * - DRM (SAMPLE-AES/FairPlay/Widevine/KEYFORMAT não-identity): recusado;
 * - áudio separado (EXT-X-MEDIA TYPE=AUDIO com URI própria): a variante
 *   é marcada [HlsVariant.requiresSeparateAudio] e a UI não a oferece
 *   como download completo (sem mux, sairia vídeo mudo);
 * - EXT-X-GAP / EXT-X-SKIP: faltam pedaços, recusado.
 *
 * Tetos sãos contra playlist hostil/gigante: texto, linhas, variantes,
 * segmentos, chaves e inits têm limite; estourar é erro humano, não OOM.
 *
 * Mensagens PT-BR aqui (e no SegmentRuntime) fora do strings.xml, como as
 * do ErrorText/store de filtros: o parser é puro/JVM sem Context e o
 * erro do motor é persistido no estado do download — strings.xml
 * exigiria Context no parser e re-localizar erro já gravado. A UI
 * (rótulos/botões) usa strings.xml normalmente.
 */

const val HLS_MAX_PLAYLIST_CHARS = 4_000_000
const val HLS_MAX_PLAYLIST_LINES = 200_000
const val HLS_MAX_VARIANTS = 64
const val HLS_MAX_SEGMENTS = 20_000
const val HLS_MAX_KEYS_OR_INITS = 1_024

/** Variáveis EXT-X-DEFINE distintas: playlist real usa um punhado. */
const val HLS_MAX_DEFINE_VARIABLES = 1_024

/**
 * Teto de caracteres INSERIDOS por substituição de variável na
 * playlist inteira. Sem teto, um valor grande repetido em milhares
 * de URIs expandia o texto muito além do teto da playlist (OOM/
 * trava na inspeção); com teto, estourar é recusa humana. Folga
 * real: host/token substituído em 20 mil segmentos cabe com sobra.
 */
const val HLS_MAX_VARIABLE_EXPANSION_CHARS = 16_000_000

/** Teto por trecho byte-range: igual ao teto de pedaço do motor. */
const val HLS_MAX_BYTE_RANGE_LENGTH = 1_073_741_824L

/** Offset máximo de byte-range (arquivo único gigante, sem overflow). */
const val HLS_MAX_BYTE_RANGE_OFFSET = 1_099_511_627_776L

/** Media sequence máxima sã (IV/sequência sem overflow nem absurdo). */
const val HLS_MAX_MEDIA_SEQUENCE = 1_000_000_000_000L

/** Byte-range dentro dos tetos e com fim sem overflow. */
fun hlsByteRangeSane(range: HlsByteRange): Boolean =
    range.length in 1..HLS_MAX_BYTE_RANGE_LENGTH &&
        range.offset in 0..HLS_MAX_BYTE_RANGE_OFFSET &&
        range.offset <= Long.MAX_VALUE - range.length

enum class HlsErrorKind {
    NOT_PLAYLIST, LIVE, DRM, TOO_LARGE, INVALID, GAP, DELTA_UPDATE
}

/** Erro HLS já humano (PT-BR, com próximo passo); nunca carrega URL. */
class HlsException(
    val kind: HlsErrorKind,
    message: String
) : Exception(message)

private fun hlsInvalid(detail: String): HlsException = HlsException(
    HlsErrorKind.INVALID,
    "Esta playlist HLS está num formato que o FluxDL não consegue " +
        "baixar ($detail). Tente outro link ou outra qualidade."
)

data class HlsVariant(
    /** URL absoluta da media playlist desta variante. */
    val url: String,
    val bandwidthBps: Long,
    val averageBandwidthBps: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val codecs: String? = null,
    val frameRate: Double? = null,
    /** Grupo de áudio referenciado (AUDIO="..."), se houver. */
    val audioGroup: String? = null,
    /**
     * O áudio mora numa rendition separada (EXT-X-MEDIA com URI):
     * baixar só esta variante sairia mudo, então ela não é oferecida
     * como download completo neste ciclo (sem mux de trilhas).
     */
    val requiresSeparateAudio: Boolean = false
)

data class HlsMasterPlaylist(
    val variants: List<HlsVariant>,
    /** Há rendition de áudio separada declarada na master. */
    val hasSeparateAudio: Boolean
)

data class HlsByteRange(val length: Long, val offset: Long)

data class HlsKey(
    /** URL absoluta da chave AES-128 pública da playlist. */
    val url: String,
    /** IV explícito em hex (32 dígitos), ou null = media sequence. */
    val ivHex: String? = null
)

data class HlsInitSegment(
    val url: String,
    val byteRange: HlsByteRange? = null
)

data class HlsSegment(
    val url: String,
    val durationSeconds: Double,
    val mediaSequence: Long,
    val byteRange: HlsByteRange? = null,
    /** Índice em [HlsMediaPlaylist.keys]; -1 = sem criptografia. */
    val keyIndex: Int = -1,
    /** IV explícito da chave vigente (hex), ou null = media sequence. */
    val ivHex: String? = null,
    /** Índice em [HlsMediaPlaylist.inits]; -1 = sem init (TS/AAC). */
    val initIndex: Int = -1
)

enum class HlsContainer(val extension: String) {
    /** Segmentos MPEG-TS concatenados: toca em VLC/MX e afins. */
    TS("ts"),

    /** Init fMP4 (EXT-X-MAP) + segmentos: MP4 fragmentado de verdade. */
    MP4_FRAGMENTED("mp4"),

    /** Segmentos ADTS concatenados (áudio puro). */
    AAC("aac"),
    MP3("mp3"),

    /** Extensão dos segmentos não diz o contêiner: runtime fareja. */
    UNKNOWN("ts")
}

data class HlsMediaPlaylist(
    val segments: List<HlsSegment>,
    val keys: List<HlsKey>,
    val inits: List<HlsInitSegment>,
    val targetDurationSeconds: Double?,
    val totalDurationSeconds: Double,
    val container: HlsContainer,
    /** Descontinuidades declaradas (anúncio/troca de fonte). */
    val discontinuities: Int
) {
    /** Soma dos byte-ranges quando TODOS são conhecidos; senão null. */
    val knownBytes: Long?
        get() = hlsKnownBytes(inits, segments)
}

/**
 * Soma dos byte-ranges de inits + segmentos quando TODOS são
 * conhecidos; senão null (total desconhecido é indeterminado, nunca
 * chute). Overflow também vira null.
 */
fun hlsKnownBytes(
    inits: List<HlsInitSegment>,
    segments: List<HlsSegment>
): Long? {
    var total = 0L
    for (init in inits) {
        val length = init.byteRange?.length ?: return null
        if (total > Long.MAX_VALUE - length) return null
        total += length
    }
    for (segment in segments) {
        val length = segment.byteRange?.length ?: return null
        if (total > Long.MAX_VALUE - length) return null
        total += length
    }
    return total
}

sealed interface HlsParsedPlaylist {
    data class Master(val playlist: HlsMasterPlaylist) : HlsParsedPlaylist
    data class Media(val playlist: HlsMediaPlaylist) : HlsParsedPlaylist
}

/**
 * Índices de chave que algum segmento de fato referencia. Chave
 * declarada e não usada (ex.: EXT-X-KEY final, depois do último
 * segmento) nunca é buscada: URL expirada de pedaço inútil não pode
 * derrubar o job com 403. O parser já poda as não usadas; o runtime
 * confere de novo p/ estado persistido de versão anterior.
 */
fun hlsReferencedKeyIndices(segments: List<HlsSegment>): Set<Int> =
    segments.mapNotNull { it.keyIndex.takeIf { index -> index >= 0 } }
        .toSet()

/** Idem p/ init fMP4 (EXT-X-MAP declarado e não usado não baixa). */
fun hlsReferencedInitIndices(segments: List<HlsSegment>): Set<Int> =
    segments.mapNotNull { it.initIndex.takeIf { index -> index >= 0 } }
        .toSet()

/** Contêiner pela extensão do 1º segmento (sem init usado). */
private fun hlsContainerFromSegmentExtension(url: String): HlsContainer =
    when (extensionFromUrl(url)) {
        "ts", "m2ts", "mts" -> HlsContainer.TS
        "aac" -> HlsContainer.AAC
        "mp3" -> HlsContainer.MP3
        // Sem EXT-X-MAP não há init garantido: o contêiner é
        // confirmado pela assinatura do 1º segmento (ftyp/moov),
        // nunca assumido MP4 tocável.
        else -> HlsContainer.UNKNOWN
    }

/**
 * Resultado da poda de chave/init não referenciados: listas já
 * podadas, índices dos segmentos remapeados e contêiner/tamanho
 * conhecido recalculados sobre o que sobrou. [keyRemap]/[initRemap]
 * são índice antigo → novo só dos usados (o runtime renomeia os
 * arquivos key-/init- em disco na mesma regra).
 */
data class HlsPrunedPieces(
    val segments: List<HlsSegment>,
    val keys: List<HlsKey>,
    val inits: List<HlsInitSegment>,
    val container: HlsContainer,
    val knownBytes: Long?,
    val keyRemap: Map<Int, Int>,
    val initRemap: Map<Int, Int>
)

/**
 * Poda chave/init declarados e não usados por segmento nenhum
 * (ex.: EXT-X-KEY/EXT-X-MAP finais, depois do último segmento, ou
 * trocados antes de qualquer segmento), remapeando os índices.
 * É a MESMA regra no parser e na leitura do estado persistido
 * (estado de versão anterior à poda no parser): sem podar, o
 * runtime baixava o pedaço inútil e uma URL expirada (403)
 * derrubava o job; init não usado também inflava o knownBytes e
 * trocava o contêiner de TS para MP4 sem init nos segmentos — e
 * recusar o estado antigo inteiro fazia o job sumir da lista e a
 * pasta com os segmentos ser apagada como órfã.
 *
 * Null = inválido de verdade, nunca monta/retoma: índice de
 * chave/init fora do limite, nenhum segmento, ou MAP tardio USADO
 * (segmento sem init havendo init referenciado por outro — o
 * arquivo sairia quebrado). MAP/KEY não usados NÃO recusam.
 *
 * [persistedContainer] é o contêiner gravado no estado (null no
 * parser, que deriva do zero):
 * - sobrou init usado → MP4 fragmentado;
 * - todos os inits eram não usados e foram podados → o contêiner
 *   persistido nasceu do MAP solto (errado): recalcula pela
 *   extensão do 1º segmento, como o parser faria sem o MAP. URL
 *   do segmento em branco é estado limpo (concluído/cancelado, sem
 *   evidência de extensão): mantém o persistido, que nomeia o
 *   arquivo já montado;
 * - nenhum init existia → mantém o persistido: ele pode ser o
 *   refinamento por assinatura (UNKNOWN farejado no 1º segmento),
 *   que a extensão sozinha regrediria.
 * O knownBytes é sempre recalculado dos byte-ranges podados: o
 * persistido incluía o init não usado.
 */
fun hlsPruneUnusedPieces(
    segments: List<HlsSegment>,
    keys: List<HlsKey>,
    inits: List<HlsInitSegment>,
    persistedContainer: HlsContainer? = null
): HlsPrunedPieces? {
    if (segments.isEmpty()) return null
    val indicesSane = segments.all { segment ->
        segment.keyIndex in -1 until keys.size &&
            segment.initIndex in -1 until inits.size
    }
    if (!indicesSane) return null
    val usedKeyIndices = hlsReferencedKeyIndices(segments)
    val usedInitIndices = hlsReferencedInitIndices(segments)
    // MAP tardio USADO: havendo init referenciado, TODO segmento
    // precisa referenciá-lo; segmento sem init + init no meio
    // nunca vira arquivo "pronto" nem job retomado.
    if (usedInitIndices.isNotEmpty() &&
        segments.any { it.initIndex < 0 }
    ) {
        return null
    }
    val keyRemap = keys.indices
        .filter { it in usedKeyIndices }
        .withIndex()
        .associate { (newIndex, oldIndex) -> oldIndex to newIndex }
    val initRemap = inits.indices
        .filter { it in usedInitIndices }
        .withIndex()
        .associate { (newIndex, oldIndex) -> oldIndex to newIndex }
    val prunedKeys = keys.filterIndexed { index, _ ->
        index in usedKeyIndices
    }
    val prunedInits = inits.filterIndexed { index, _ ->
        index in usedInitIndices
    }
    val prunedSegments = segments.map { segment ->
        segment.copy(
            keyIndex = if (segment.keyIndex >= 0) {
                keyRemap.getValue(segment.keyIndex)
            } else {
                -1
            },
            initIndex = if (segment.initIndex >= 0) {
                initRemap.getValue(segment.initIndex)
            } else {
                -1
            }
        )
    }
    val container = when {
        prunedInits.isNotEmpty() -> HlsContainer.MP4_FRAGMENTED
        inits.isNotEmpty() -> {
            // Todos os inits foram podados: o MAP solto não manda
            // mais no contêiner.
            if (segments.first().url.isBlank()) {
                persistedContainer ?: HlsContainer.UNKNOWN
            } else {
                hlsContainerFromSegmentExtension(segments.first().url)
            }
        }
        else -> persistedContainer
            ?: hlsContainerFromSegmentExtension(segments.first().url)
    }
    return HlsPrunedPieces(
        segments = prunedSegments,
        keys = prunedKeys,
        inits = prunedInits,
        container = container,
        knownBytes = hlsKnownBytes(prunedInits, prunedSegments),
        keyRemap = keyRemap,
        initRemap = initRemap
    )
}

/** Estimativa honesta de tamanho: bitrate × duração (rotulada ≈). */
fun hlsEstimatedBytes(bandwidthBps: Long, durationSeconds: Double): Long {
    if (bandwidthBps <= 0 || durationSeconds <= 0 || !durationSeconds.isFinite()) {
        return 0L
    }
    return (bandwidthBps.toDouble() * durationSeconds / 8.0).toLong()
}

/** "720p • 2,5 Mb/s • H.264 + AAC" — só o que a playlist declara. */
fun hlsVariantLabel(variant: HlsVariant): String {
    val parts = mutableListOf<String>()
    val height = variant.height
    val width = variant.width
    if (height != null && height > 0) {
        parts += if (width != null && width > 0) {
            "${width}×$height"
        } else {
            "${height}p"
        }
    }
    if (variant.bandwidthBps > 0) {
        val mbps = variant.bandwidthBps / 1_000_000.0
        parts += if (mbps >= 1.0) {
            String.format(Locale.forLanguageTag("pt-BR"), "%.1f Mb/s", mbps)
        } else {
            "${variant.bandwidthBps / 1_000} kb/s"
        }
    }
    friendlyCodecs(variant.codecs)?.let { parts += it }
    return parts.joinToString(" • ").ifBlank { "Qualidade única" }
}

internal fun friendlyCodecs(codecs: String?): String? {
    if (codecs.isNullOrBlank()) return null
    val names = codecs.split(',').map { raw ->
        val codec = raw.trim().lowercase(Locale.ROOT)
        when {
            codec.startsWith("avc1") || codec.startsWith("avc3") -> "H.264"
            codec.startsWith("hvc1") || codec.startsWith("hev1") -> "H.265"
            codec.startsWith("av01") -> "AV1"
            codec.startsWith("vp09") || codec.startsWith("vp9") -> "VP9"
            codec.startsWith("mp4a") -> "AAC"
            codec.startsWith("ac-3") || codec == "ac3" -> "AC-3"
            codec.startsWith("ec-3") || codec == "eac3" -> "E-AC-3"
            codec.startsWith("opus") -> "Opus"
            // Codec desconhecido só aparece se for token curto e
            // seguro; texto livre da playlist nunca vai pra tela.
            else -> raw.trim().takeIf {
                it.length in 1..24 &&
                    it.all { c -> c.isLetterOrDigit() || c in "._-" }
            } ?: ""
        }
    }.filter { it.isNotBlank() }.distinct()
    return names.joinToString(" + ").ifBlank { null }
}

/**
 * Nome base do arquivo final a partir do título da página/vídeo ou da
 * URL da playlist, sem a extensão .m3u8 (a extensão real vem do
 * contêiner dos segmentos). Nunca vazio.
 */
fun hlsFileNameBase(title: String?, playlistUrl: String): String {
    val fromTitle = title?.trim().orEmpty()
    val candidate = if (fromTitle.isNotBlank() && !isHttpUrl(fromTitle)) {
        fromTitle
    } else {
        fileNameFromUrl(playlistUrl)
    }
    val stem = candidate
        .removeSuffix(".m3u8").removeSuffix(".M3U8")
        .removeSuffix(".mpd").removeSuffix(".MPD")
        .trim().trim('.')
    if (stem.isBlank()) return "video"
    return sanitizeFileName(stem)
}

/**
 * IV de um segmento AES-128: o explícito da EXT-X-KEY ou, sem ele, o
 * media sequence como inteiro de 128 bits big-endian (RFC 8216 §5.2).
 */
fun hlsIvBytes(ivHex: String?, mediaSequence: Long): ByteArray {
    if (ivHex != null) {
        val hex = ivHex.removePrefix("0x").removePrefix("0X")
        require(hex.length == 32) { "IV HLS inválido" }
        return ByteArray(16) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
    val iv = ByteArray(16)
    var value = mediaSequence
    for (i in 15 downTo 8) {
        iv[i] = (value and 0xFF).toByte()
        value = value ushr 8
    }
    return iv
}

/**
 * Headers que podem viajar para um alvo HLS (variante, segmento, chave,
 * init) a partir dos headers capturados para a playlist — mesma
 * política do motor/navegador, sem enfraquecer nada:
 * - alvo em rede local a partir de página/playlist pública: null
 *   (SSRF via playlist plantada; página local de verdade continua);
 * - Cookie e qualquer header sensível/customizado só para o MESMO
 *   host, mesma porta efetiva e sem downgrade https→http;
 * - cross-host/downgrade: só a allowlist pública + Referer reduzido
 *   à origem da página (suprimido em downgrade).
 */
/**
 * A playlist inicial pode ser buscada? Alvo em rede local só quando a
 * página é local de verdade ou o link foi digitado/colado pelo usuário
 * ([pageUrl] vazio). Página pública plantando playlist na LAN é SSRF e
 * é barrada antes de qualquer busca.
 */
fun hlsSourceAllowed(url: String, pageUrl: String): Boolean {
    if (!isHttpUrl(url)) return false
    if (!isLocalOrPrivateHost(hostFromUrl(url))) return true
    if (pageUrl.isBlank()) return true
    return isLocalOrPrivateHost(hostFromUrl(pageUrl))
}

fun hlsHeadersForTarget(
    baseHeaders: Map<String, String>,
    playlistUrl: String,
    targetUrl: String,
    pageUrl: String
): Map<String, String>? {
    if (!isHttpUrl(targetUrl)) return null
    val targetLocal = isLocalOrPrivateHost(hostFromUrl(targetUrl))
    // Página vazia (link digitado) não é página local: segmento na LAN
    // a partir de playlist pública continua barrado.
    val pageLocal = pageUrl.isNotBlank() &&
        isLocalOrPrivateHost(hostFromUrl(pageUrl))
    if (targetLocal && !pageLocal &&
        !isLocalOrPrivateHost(hostFromUrl(playlistUrl))
    ) {
        return null
    }
    val sameHost = isSameHostNoDowngrade(playlistUrl, targetUrl)
    val out = LinkedHashMap<String, String>()
    for ((name, value) in baseHeaders) {
        val lower = name.trim().lowercase(Locale.ROOT)
        if (lower == "referer" || lower == "host" ||
            lower == "content-length" || lower == "range"
        ) {
            continue
        }
        if (sameHost || lower in HLS_CROSS_HOST_ALLOWLIST) {
            if (value.isNotBlank() && value.none { it == '\r' || it == '\n' }) {
                out[name.trim()] = value
            }
        }
    }
    // Referer sempre recalculado para ESTE destino (origem cross-host,
    // nada em downgrade) a partir da página — nunca o valor cru herdado.
    refererForDestination(pageUrl.takeIf { isHttpUrl(it) }, targetUrl)
        ?.let { out["Referer"] = it }
    return out
}

private val HLS_CROSS_HOST_ALLOWLIST = setOf(
    "accept", "accept-language", "user-agent", "cache-control",
    "pragma", "dnt", "upgrade-insecure-requests"
)

/**
 * Pacote TS de verdade no offset dado: sync 0x47 ('G') sozinho não
 * basta — texto começando com G passaria. Exige adaptation_field_
 * control válido (00 é reservado) e sem embaralhamento (segmento já
 * descriptografado não vem scrambled).
 */
private fun isTsPacketAt(head: ByteArray, offset: Int): Boolean {
    if (offset + 4 > head.size) return false
    if (head[offset] != 0x47.toByte()) return false
    val afc = (head[offset + 3].toInt() ushr 4) and 0x3
    if (afc == 0) return false
    val scrambling = (head[offset + 3].toInt() ushr 6) and 0x3
    if (scrambling != 0) return false
    // Adaptation field presente (afc 2/3): o comprimento declarado
    // precisa caber no pacote de 188 (afc 2 = só adaptation, 183;
    // afc 3 = adaptation + payload, < 183). Sem o 5º byte no head
    // não dá para conferir — os chamadores leem 512 bytes ou o
    // segmento inteiro quando ele é menor que isso.
    if (afc >= 2 && offset + 4 < head.size) {
        val adaptationLength = head[offset + 4].toInt() and 0xFF
        if (adaptationLength > 183) return false
        if (afc == 2 && adaptationLength != 183) return false
        if (afc == 3 && adaptationLength >= 183) return false
    }
    return true
}

/**
 * TS (188) ou M2TS (192, sync no offset 4) com estrutura conferida.
 * Normalmente exige pelo menos dois pacotes (um sync isolado é só a
 * letra G), mas segmento de UM pacote só é válido quando o tamanho
 * total conhecido é exatamente 188/192 e o head cobre o segmento
 * inteiro — ou quando o head tem exatamente 188/192 bytes (os
 * chamadores leem até 512, então head desse tamanho é o arquivo
 * todo, não um corte).
 */
private fun sniffTs(head: ByteArray, totalBytes: Long? = null): Boolean {
    if (head.size > 188 && isTsPacketAt(head, 0) &&
        isTsPacketAt(head, 188) &&
        (head.size <= 376 || isTsPacketAt(head, 376))
    ) {
        return true
    }
    if (head.size > 196 && isTsPacketAt(head, 4) &&
        isTsPacketAt(head, 196) &&
        (head.size <= 388 || isTsPacketAt(head, 388))
    ) {
        return true
    }
    // Um pacote só, inteiro e válido.
    if ((totalBytes == 188L || (totalBytes == null && head.size == 188)) &&
        head.size >= 188 && isTsPacketAt(head, 0)
    ) {
        return true
    }
    return (totalBytes == 192L ||
        (totalBytes == null && head.size == 192)) &&
        head.size >= 192 && isTsPacketAt(head, 4)
}

/** Caixa ISO-BMFF sã no início: tamanho 0/1 (largesize) ou >= 8. */
private fun isMp4BoxAt(head: ByteArray, types: Set<String>): Boolean {
    if (head.size < 8) return false
    val size = ((head[0].toInt() and 0xFF).toLong() shl 24) or
        ((head[1].toInt() and 0xFF).toLong() shl 16) or
        ((head[2].toInt() and 0xFF).toLong() shl 8) or
        (head[3].toInt() and 0xFF).toLong()
    if (size in 2..7) return false
    if (size == 1L && head.size < 16) return false
    return String(head, 4, 4, Charsets.US_ASCII) in types
}

private fun isAdtsHead(head: ByteArray): Boolean =
    head.size >= 3 && head[0] == 0xFF.toByte() &&
        (head[1].toInt() and 0xF6) == 0xF0 &&
        // sampling frequency index 15 é reservado/inválido.
        ((head[2].toInt() ushr 2) and 0xF) != 0xF

private fun isMp3Head(head: ByteArray): Boolean {
    if (head.size >= 3 &&
        String(head, 0, 3, Charsets.US_ASCII) == "ID3"
    ) {
        return true
    }
    if (head.size < 3 || head[0] != 0xFF.toByte()) return false
    val b1 = head[1].toInt() and 0xFF
    if ((b1 and 0xE0) != 0xE0) return false
    val version = (b1 ushr 3) and 0x3
    val layer = (b1 ushr 1) and 0x3
    val bitrate = (head[2].toInt() ushr 4) and 0xF
    val sampleRate = (head[2].toInt() ushr 2) and 0x3
    // Versão/camada reservadas e bitrate livre/proibido não são MP3.
    return version != 1 && layer != 0 && bitrate != 0 && bitrate != 0xF &&
        sampleRate != 3
}

/**
 * Contêiner pelos magic bytes do início (já descriptografado) do
 * primeiro segmento; null = assinatura desconhecida (ex.: página HTML
 * de erro servida com 200 — nunca vira arquivo "pronto").
 */
fun hlsSniffContainer(head: ByteArray): HlsContainer? {
    if (isMp4BoxAt(head, setOf("ftyp", "styp", "moov"))) {
        return HlsContainer.MP4_FRAGMENTED
    }
    if (sniffTs(head)) return HlsContainer.TS
    if (isAdtsHead(head)) return HlsContainer.AAC
    if (isMp3Head(head)) return HlsContainer.MP3
    return null
}

/**
 * O início (descriptografado) do primeiro segmento combina com o
 * contêiner declarado? MP4 sem init só vale com ftyp/styp/moov —
 * moof solto (segmento fMP4 sem EXT-X-MAP) não toca sozinho.
 */
fun hlsFirstSegmentSignatureOk(
    container: HlsContainer,
    head: ByteArray
): Boolean = when (container) {
    HlsContainer.UNKNOWN -> hlsSniffContainer(head) != null
    HlsContainer.MP4_FRAGMENTED ->
        isMp4BoxAt(head, setOf("ftyp", "styp", "moov", "moof", "sidx"))
    else -> hlsSniffContainer(head) == container
}

/**
 * Assinatura de QUALQUER segmento (não só o primeiro), já
 * descriptografado. [totalBytes] é o tamanho descriptografado quando
 * conhecido: TS precisa fechar em pacotes inteiros (188/192) e
 * nenhum pedaço vazio vale. Segmento fMP4 depois do init começa com
 * moof/sidx/styp; AAC/MP3 repetem a assinatura do formato.
 */
fun hlsSegmentSignatureOk(
    container: HlsContainer,
    head: ByteArray,
    totalBytes: Long? = null
): Boolean {
    if (head.isEmpty() || (totalBytes != null && totalBytes <= 0)) {
        return false
    }
    return when (container) {
        HlsContainer.TS -> sniffTs(head, totalBytes) &&
            (totalBytes == null || totalBytes % 188L == 0L ||
                totalBytes % 192L == 0L)
        HlsContainer.MP4_FRAGMENTED -> isMp4BoxAt(
            head,
            setOf(
                "ftyp", "styp", "moov", "moof", "sidx",
                // Caixas que podem abrir segmento CMAF de verdade.
                "free", "skip", "prft", "emsg"
            )
        )
        HlsContainer.AAC -> isAdtsHead(head)
        HlsContainer.MP3 -> isMp3Head(head)
        // Contêiner ainda não resolvido: assinatura conhecida ou
        // segmento fMP4 (moof/sidx) — HTML/texto nunca passa.
        HlsContainer.UNKNOWN -> hlsSniffContainer(head) != null ||
            isMp4BoxAt(head, setOf("moof", "sidx"))
    }
}

/**
 * Init fMP4 (EXT-X-MAP) válido: precisa abrir com ftyp/styp/moov.
 * HTML de erro ou moof solto como init corromperia o MP4 inteiro.
 */
fun hlsInitSignatureOk(head: ByteArray): Boolean =
    isMp4BoxAt(head, setOf("ftyp", "styp", "moov"))

/** Content-Range de um 206 confere com o trecho pedido? */
fun hlsContentRangeMatches(
    header: String?,
    range: HlsByteRange
): Boolean {
    if (!hlsByteRangeSane(range)) return false
    val value = header?.trim() ?: return false
    // bytes INICIO-FIM/TOTAL (TOTAL pode ser *)
    val match = HLS_BYTES_RANGE_REGEX
        .matchEntire(value) ?: return false
    val start = match.groupValues[1].toLongOrNull() ?: return false
    val end = match.groupValues[2].toLongOrNull() ?: return false
    return start == range.offset &&
        end == range.offset + range.length - 1
}

/**
 * URL para exibição/log: SÓ esquema + host (+ porta fora do padrão).
 * Path pode carregar token assinado (ex.: /token123/video.m3u8) e
 * nunca vai para card, busca, detalhe ou estado limpo.
 */
fun hlsDisplayUrl(url: String): String {
    val scheme = schemeFromUrl(url) ?: return ""
    val host = hostFromUrl(url) ?: return ""
    val hostPart = if (host.contains(':')) "[$host]" else host
    val port = effectivePortFromUrl(url)
    val portPart = if (port != null &&
        port != if (scheme == "https") 443 else 80
    ) {
        ":$port"
    } else {
        ""
    }
    return "$scheme://$hostPart$portPart"
}

/** Origem (esquema+host+porta efetiva) — chave de cookie por origem. */
fun hlsOriginKey(url: String): String? {
    val scheme = schemeFromUrl(url) ?: return null
    val host = hostFromUrl(url) ?: return null
    val port = effectivePortFromUrl(url) ?: return null
    val hostPart = if (host.contains(':')) "[$host]" else host
    return "$scheme://$hostPart:$port"
}

/**
 * Cookie do destino pode ser buscado/usado neste salto? Downgrade
 * https->http em QUALQUER ponto (âncora ou salto anterior real) barra:
 * cookie que o navegador guardou para a origem segura não desce para
 * texto puro, mesmo se a playlist inicial era http.
 */
fun hlsCookieAllowedForHop(
    anchorUrl: String,
    previousUrl: String?,
    currentUrl: String
): Boolean {
    if (schemeFromUrl(currentUrl) != "http") return true
    if (schemeFromUrl(anchorUrl) == "https") return false
    if (previousUrl != null && schemeFromUrl(previousUrl) == "https") {
        return false
    }
    return true
}

/**
 * Salto de redirect é downgrade de conteúdo (https->http)? O
 * motor de segmentos RECUSA esse salto (manifesto, init, chave e
 * pedaço, HLS e DASH): seguir desceria o vídeo p/ texto claro.
 * http->https, https->https e http->http seguem normais — quem
 * começou http não é rebaixado por continuar http.
 */
fun segmentRedirectDowngrade(fromUrl: String, toUrl: String): Boolean =
    schemeFromUrl(fromUrl) == "https" && schemeFromUrl(toUrl) == "http"

/**
 * Headers sem Cookie quando o salto é downgrade https->http: o Cookie
 * herdado dos headers capturados também não desce para texto puro,
 * mesmo com âncora http (a comparação com a âncora não vê o salto).
 * Defesa em profundidade: o fetch recusa o salto antes, mas a
 * regra continua valendo p/ qualquer outro chamador.
 */
fun hlsHeadersAfterRedirectHop(
    headers: Map<String, String>,
    previousUrl: String?,
    currentUrl: String
): Map<String, String> {
    val downgrade = previousUrl != null &&
        segmentRedirectDowngrade(previousUrl, currentUrl)
    if (!downgrade) return headers
    return headers.filterKeys { !it.equals("Cookie", ignoreCase = true) }
}

// ---------------------------------------------------------------------
// Parser
// ---------------------------------------------------------------------

fun parseHlsPlaylist(text: String, baseUrl: String): HlsParsedPlaylist {
    if (text.length > HLS_MAX_PLAYLIST_CHARS) {
        throw HlsException(
            HlsErrorKind.TOO_LARGE,
            "Esta playlist HLS é grande demais para baixar com segurança. " +
                "Tente outro link ou outra qualidade."
        )
    }
    val body = text.removePrefix("\uFEFF")
    val rawLines = body.lineSequence().toList()
    if (rawLines.size > HLS_MAX_PLAYLIST_LINES) {
        throw HlsException(
            HlsErrorKind.TOO_LARGE,
            "Esta playlist HLS é grande demais para baixar com segurança. " +
                "Tente outro link ou outra qualidade."
        )
    }
    val firstContent = rawLines.firstOrNull { it.isNotBlank() }?.trim()
    if (firstContent != "#EXTM3U") {
        throw HlsException(
            HlsErrorKind.NOT_PLAYLIST,
            "Este link não é uma playlist HLS válida. Confira o link " +
                "ou baixe o vídeo direto pela página."
        )
    }

    // Variáveis EXT-X-DEFINE (HLS 2ª edição): substituídas em URIs e
    // atributos. IMPORT depende de outra playlist: recusa honesta.
    // Tetos de variáveis distintas e de expansão total: playlist
    // hostil não trava/OOM a inspeção expandindo valor gigante.
    val variables = mutableMapOf<String, String>()
    val expansion = HlsVariableExpansionBudget()
    fun defineVariable(name: String, value: String) {
        if (name !in variables &&
            variables.size >= HLS_MAX_DEFINE_VARIABLES
        ) {
            throw HlsException(
                HlsErrorKind.TOO_LARGE,
                "Esta playlist HLS define variáveis demais para " +
                    "baixar com segurança. Tente outro link ou " +
                    "outra qualidade."
            )
        }
        variables[name] = value
    }
    val lines = mutableListOf<String>()
    var endListSeen = false
    for (raw in rawLines) {
        val line = raw.trim()
        // Depois do ENDLIST nada é parte do vídeo: nem DEFINE nem
        // substituição de variável podem recusar o VOD válido (ex.:
        // EXT-X-KEY solta no fim com "{$x}" não definido). A linha
        // entra crua e o parseMedia ignora a tag.
        if (endListSeen) {
            lines += line
            continue
        }
        if (line == "#EXT-X-ENDLIST") endListSeen = true
        if (line.startsWith("#EXT-X-DEFINE:")) {
            val attrs = parseAttributeList(line.substringAfter(':'))
            val name = attrs["NAME"]
            val value = attrs["VALUE"]
            val queryParam = attrs["QUERYPARAM"]
            when {
                attrs.containsKey("IMPORT") -> throw hlsInvalid(
                    "variável importada de outra playlist"
                )
                name != null && value != null ->
                    defineVariable(name, value)
                name != null && queryParam != null -> {
                    defineVariable(
                        name,
                        queryParamValue(baseUrl, queryParam)
                            ?: throw hlsInvalid(
                                "variável sem valor no link"
                            )
                    )
                }
                else -> throw hlsInvalid("definição de variável incompleta")
            }
            continue
        }
        // Variável só substitui em URI e atributo de tag EXT-X-:
        // título do EXTINF e comentário são texto livre — um "{$x}"
        // neles é literal, não pode quebrar nem ser trocado.
        lines += if (line.startsWith("#") &&
            !line.startsWith("#EXT-X-")
        ) {
            line
        } else {
            substituteVariables(line, variables, expansion)
        }
    }

    // STREAM-INF depois do ENDLIST não é parte do vídeo: uma media
    // playlist com variante solta no fim continua media, não vira
    // master oferecendo qualidade que não existe no VOD.
    val isMaster = lines
        .takeWhile { it != "#EXT-X-ENDLIST" }
        .any { it.startsWith("#EXT-X-STREAM-INF") }
    return if (isMaster) {
        HlsParsedPlaylist.Master(parseMaster(lines, baseUrl))
    } else {
        HlsParsedPlaylist.Media(parseMedia(lines, baseUrl))
    }
}

// Preguiçosa: regex de topo nunca envenena o <clinit> da classe
// (foi o crash do Edge: } sem escape é válido na JVM e inválido
// no ICU do Android; ExceptionInInitializerError derrubava até
// pause/detalhe de download HTTP comum).
private val HLS_VARIABLE_PATTERN by lazy {
    Regex("""\{\$([A-Za-z0-9_-]+)\}""")
}

/**
 * Orçamento de expansão de variáveis da playlist inteira: soma dos
 * caracteres inseridos por substituição, com teto humano. Sem ele,
 * valor grande repetido em milhares de URIs expandia o texto muito
 * além do teto da playlist antes de qualquer outra defesa.
 */
private class HlsVariableExpansionBudget {
    private var expandedChars = 0

    fun add(insertedChars: Int) {
        if (insertedChars >
            HLS_MAX_VARIABLE_EXPANSION_CHARS - expandedChars
        ) {
            throw HlsException(
                HlsErrorKind.TOO_LARGE,
                "Esta playlist HLS expande variáveis demais para " +
                    "baixar com segurança. Tente outro link ou " +
                    "outra qualidade."
            )
        }
        expandedChars += insertedChars
    }
}

/**
 * Substituição em passe ÚNICO sobre a linha original: cada
 * ocorrência é trocada uma vez, pelo valor literal (valor com
 * "{$outra}" ou "$" não é reinterpretado nem expandido de novo —
 * sem recursão, sem bomba de expansão encadeada). O laço antigo
 * fazia replace da linha inteira por ocorrência: quadrático numa
 * linha hostil com milhares de "{$x}", travando a inspeção.
 */
private fun substituteVariables(
    line: String,
    variables: Map<String, String>,
    expansion: HlsVariableExpansionBudget
): String {
    if (!line.contains("{\$")) return line
    return HLS_VARIABLE_PATTERN.replace(line) { match ->
        val value = variables[match.groupValues[1]]
            ?: throw hlsInvalid("variável não definida na playlist")
        expansion.add(value.length)
        value
    }
}

private fun queryParamValue(url: String, name: String): String? {
    val query = url.substringAfter('?', "").substringBefore('#')
    for (pair in query.split('&')) {
        if (pair.substringBefore('=') == name) {
            val raw = pair.substringAfter('=', "")
            return try {
                java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
            } catch (_: Exception) {
                raw
            }
        }
    }
    return null
}

/** Lista de atributos HLS: NAME=valor,NAME="valor, com vírgula". */
internal fun parseAttributeList(text: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    var i = 0
    while (i < text.length) {
        while (i < text.length && (text[i] == ',' || text[i].isWhitespace())) i++
        if (i >= text.length) break
        val eq = text.indexOf('=', i)
        if (eq < 0) break
        val name = text.substring(i, eq).trim().uppercase(Locale.ROOT)
        i = eq + 1
        val value: String
        if (i < text.length && text[i] == '"') {
            val end = text.indexOf('"', i + 1)
            if (end < 0) {
                value = text.substring(i + 1)
                i = text.length
            } else {
                value = text.substring(i + 1, end)
                i = end + 1
            }
        } else {
            val comma = text.indexOf(',', i)
            if (comma < 0) {
                value = text.substring(i).trim()
                i = text.length
            } else {
                value = text.substring(i, comma).trim()
                i = comma
            }
        }
        if (name.isNotEmpty()) out[name] = value
    }
    return out
}

private fun resolveHlsUrl(ref: String, baseUrl: String): String {
    val trimmed = ref.trim()
    if (trimmed.isEmpty()) throw hlsInvalid("endereço vazio na playlist")
    // Espaço cru em URI de playlist acontece na prática; codifica em
    // vez de recusar o vídeo inteiro por isso.
    val encoded = trimmed.replace(" ", "%20")
    val resolved = try {
        URI(baseUrl).resolve(encoded).toString()
    } catch (_: Exception) {
        throw hlsInvalid("endereço inválido na playlist")
    }
    val noFragment = resolved.substringBefore('#')
    if (!isHttpUrl(noFragment)) {
        throw hlsInvalid("endereço fora de http/https na playlist")
    }
    // Credencial embutida (usuario:senha@) vinda da playlist não é
    // usada nem guardada: é disfarce clássico e vazaria em estado/log.
    val authority = noFragment.substringAfter("://")
        .substringBefore('/').substringBefore('?')
    if ('@' in authority) {
        throw hlsInvalid("endereço com credencial embutida na playlist")
    }
    return noFragment
}

private fun parseMaster(
    lines: List<String>,
    baseUrl: String
): HlsMasterPlaylist {
    // Renditions de áudio/vídeo separadas por grupo.
    val separateAudioGroups = mutableSetOf<String>()
    val separateVideoGroups = mutableSetOf<String>()
    val declaredAudioGroups = mutableSetOf<String>()
    for (line in lines) {
        // Depois do ENDLIST nada é parte do vídeo (como na media):
        // MEDIA de áudio solta no fim não marca áudio separado e
        // SESSION-KEY SAMPLE-AES solta não recusa a master válida.
        if (line == "#EXT-X-ENDLIST") break
        when {
            line.startsWith("#EXT-X-MEDIA:") -> {
                val attrs = parseAttributeList(line.substringAfter(':'))
                val group = attrs["GROUP-ID"] ?: continue
                val uri = attrs["URI"]?.takeIf { it.isNotBlank() }
                when (attrs["TYPE"]?.uppercase(Locale.ROOT)) {
                    "AUDIO" -> {
                        declaredAudioGroups += group
                        if (uri != null) separateAudioGroups += group
                    }
                    "VIDEO" -> if (uri != null) {
                        separateVideoGroups += group
                    }
                    // SUBTITLES/CLOSED-CAPTIONS: não baixadas neste
                    // ciclo (declarado); não impedem o vídeo.
                }
            }
            line.startsWith("#EXT-X-SESSION-KEY:") -> {
                val attrs = parseAttributeList(line.substringAfter(':'))
                val method = attrs["METHOD"]?.uppercase(Locale.ROOT)
                val keyFormat = attrs["KEYFORMAT"]
                if (keyFormat != null &&
                    !keyFormat.equals("identity", ignoreCase = true)
                ) {
                    throw drmRefusal()
                }
                if (method != null && method != "NONE" &&
                    method != "AES-128"
                ) {
                    throw drmRefusal()
                }
            }
        }
    }

    val variants = mutableListOf<HlsVariant>()
    var pendingAttrs: Map<String, String>? = null
    for (line in lines) {
        if (line == "#EXT-X-ENDLIST") {
            // Variante declarada antes mas com URI só depois do
            // ENDLIST está fora do vídeo: descarta a pendente em
            // vez de oferecê-la (como o EXTINF pós-ENDLIST da media).
            pendingAttrs = null
            break
        }
        when {
            line.startsWith("#EXT-X-STREAM-INF:") -> {
                if (pendingAttrs != null) {
                    throw hlsInvalid("variante sem endereço")
                }
                pendingAttrs = parseAttributeList(line.substringAfter(':'))
            }
            line.startsWith("#") || line.isBlank() -> Unit
            pendingAttrs != null -> {
                val attrs = pendingAttrs
                pendingAttrs = null
                if (variants.size >= HLS_MAX_VARIANTS) {
                    throw HlsException(
                        HlsErrorKind.TOO_LARGE,
                        "Esta playlist HLS tem qualidades demais para " +
                            "listar com segurança. Tente outro link."
                    )
                }
                val resolution = attrs["RESOLUTION"]
                    ?.split('x', 'X')
                    ?.takeIf { it.size == 2 }
                val audioGroup = attrs["AUDIO"]
                val videoGroup = attrs["VIDEO"]
                variants += HlsVariant(
                    url = resolveHlsUrl(line, baseUrl),
                    bandwidthBps = attrs["BANDWIDTH"]?.toLongOrNull()
                        ?.takeIf { it > 0 } ?: 0L,
                    averageBandwidthBps = attrs["AVERAGE-BANDWIDTH"]
                        ?.toLongOrNull()?.takeIf { it > 0 },
                    width = resolution?.get(0)?.trim()?.toIntOrNull()
                        ?.takeIf { it > 0 },
                    height = resolution?.get(1)?.trim()?.toIntOrNull()
                        ?.takeIf { it > 0 },
                    codecs = attrs["CODECS"]?.takeIf { it.isNotBlank() },
                    frameRate = attrs["FRAME-RATE"]?.toDoubleOrNull()
                        ?.takeIf { it.isFinite() && it > 0 },
                    audioGroup = audioGroup,
                    requiresSeparateAudio =
                        (audioGroup != null &&
                            audioGroup in separateAudioGroups) ||
                            (videoGroup != null &&
                                videoGroup in separateVideoGroups) ||
                            // Há rendition de áudio separada e a
                            // variante não prova áudio muxado (sem
                            // grupo AUDIO e CODECS sem codec de
                            // áudio — inclusive CODECS ausente): não
                            // é oferecida como completa, sairia muda.
                            (separateAudioGroups.isNotEmpty() &&
                                audioGroup == null &&
                                !codecsDeclareAudio(attrs["CODECS"])) ||
                            // Grupo AUDIO não declarado havendo
                            // rendition separada: não dá para provar
                            // que o áudio vem junto.
                            (separateAudioGroups.isNotEmpty() &&
                                audioGroup != null &&
                                audioGroup !in declaredAudioGroups)
                )
            }
            else -> Unit // URI solta fora de variante: ignora.
        }
    }
    if (pendingAttrs != null) throw hlsInvalid("variante sem endereço")
    if (variants.isEmpty()) {
        throw hlsInvalid("nenhuma qualidade de vídeo declarada")
    }
    // Maior qualidade primeiro: é a ordem que a folha apresenta e o
    // padrão pré-selecionado (o usuário troca se quiser menor).
    val sorted = variants.sortedWith(
        compareByDescending<HlsVariant> { it.bandwidthBps }
            .thenByDescending { it.height ?: 0 }
    )
    return HlsMasterPlaylist(
        variants = sorted,
        hasSeparateAudio = separateAudioGroups.isNotEmpty()
    )
}

private val AUDIO_CODEC_PREFIXES = listOf(
    "mp4a", "ac-3", "ec-3", "opus", "vorbis", "flac", "mp3", "aac"
)

/** CODECS declara algum codec de áudio (áudio muxado na variante). */
private fun codecsDeclareAudio(codecs: String?): Boolean {
    if (codecs.isNullOrBlank()) return false
    return codecs.split(',').map {
        it.trim().lowercase(Locale.ROOT)
    }.any { part ->
        AUDIO_CODEC_PREFIXES.any { part.startsWith(it) }
    }
}

private fun drmRefusal(): HlsException = HlsException(
    HlsErrorKind.DRM,
    "Este vídeo é protegido por DRM e o FluxDL não baixa esse tipo " +
        "de transmissão. Procure uma versão sem proteção do mesmo vídeo."
)

private fun parseMedia(
    lines: List<String>,
    baseUrl: String
): HlsMediaPlaylist {
    var targetDuration: Double? = null
    var mediaSequence = 0L
    var mediaSequenceSeen = false
    var endList = false
    var discontinuities = 0
    val keys = mutableListOf<HlsKey>()
    val inits = mutableListOf<HlsInitSegment>()
    val segments = mutableListOf<HlsSegment>()

    var currentKeyIndex = -1
    var currentIvHex: String? = null
    var currentInitIndex = -1
    var pendingDuration: Double? = null
    var pendingByteRange: HlsByteRange? = null
    // Byte-range sem offset continua do fim do trecho anterior do
    // MESMO arquivo (RFC 8216 §4.3.2.2).
    val lastRangeEndByUrl = mutableMapOf<String, Long>()

    fun checkedByteRange(length: Long, offset: Long): HlsByteRange {
        val range = HlsByteRange(length, offset)
        if (!hlsByteRangeSane(range)) {
            throw hlsInvalid("trecho de arquivo grande demais")
        }
        return range
    }

    /**
     * [isInit] (EXT-X-MAP): sem offset é SEMPRE 0 — o init repetido
     * numa descontinuidade é o mesmo init, não a continuação do
     * último trecho do arquivo (continuar corrompia o fMP4). MAP
     * também não alimenta a continuação dos segmentos.
     */
    fun parseByteRangeSpec(
        spec: String,
        url: String,
        isInit: Boolean = false
    ): HlsByteRange {
        val parts = spec.trim().split('@')
        if (parts.size > 2) throw hlsInvalid("trecho de arquivo inválido")
        val length = parts.getOrNull(0)?.trim()?.toLongOrNull()
            ?.takeIf { it > 0 }
            ?: throw hlsInvalid("trecho de arquivo inválido")
        val offset = if (parts.size > 1) {
            parts[1].trim().toLongOrNull()?.takeIf { it >= 0 }
                ?: throw hlsInvalid("trecho de arquivo inválido")
        } else if (isInit) {
            0L
        } else {
            lastRangeEndByUrl[url]
                ?: throw hlsInvalid("trecho sem posição inicial")
        }
        val range = checkedByteRange(length, offset)
        if (!isInit) {
            lastRangeEndByUrl[url] = range.offset + range.length
        }
        return range
    }

    for (line in lines) {
        when {
            line.isBlank() -> Unit
            line.startsWith("#EXT-X-TARGETDURATION:") -> {
                if (endList) continue
                targetDuration = line.substringAfter(':').trim()
                    .toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
            }
            line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                // Pós-ENDLIST não é parte do vídeo (como MAP/EXTINF).
                if (endList) continue
                // Tardia ou repetida mudaria a sequência (e o IV) dos
                // segmentos seguintes no meio do vídeo: recusa.
                if (mediaSequenceSeen || segments.isNotEmpty() ||
                    pendingDuration != null
                ) {
                    throw hlsInvalid(
                        "sequência de segmentos fora de lugar"
                    )
                }
                mediaSequenceSeen = true
                mediaSequence = line.substringAfter(':').trim()
                    .toLongOrNull()
                    // Folga p/ sequência de todos os segmentos sem
                    // passar do teto (estado persistido confere igual).
                    ?.takeIf {
                        it in 0..(HLS_MAX_MEDIA_SEQUENCE -
                            HLS_MAX_SEGMENTS)
                    }
                    ?: throw hlsInvalid("sequência de segmentos inválida")
            }
            line == "#EXT-X-ENDLIST" -> endList = true
            line == "#EXT-X-DISCONTINUITY" -> {
                if (!endList) discontinuities++
            }
            line == "#EXT-X-GAP" -> {
                // GAP/SKIP soltos após o ENDLIST não recusam VOD válido.
                if (endList) continue
                throw HlsException(
                    HlsErrorKind.GAP,
                    "Esta transmissão declara pedaços faltando, então o " +
                        "arquivo sairia com buracos. Tente outra qualidade " +
                        "ou outro link."
                )
            }
            line.startsWith("#EXT-X-SKIP") -> {
                if (endList) continue
                throw HlsException(
                    HlsErrorKind.DELTA_UPDATE,
                    "Esta playlist é uma atualização parcial da transmissão " +
                        "e não traz o vídeo inteiro. Abra o vídeo na página " +
                        "e tente baixar de novo."
                )
            }
            line.startsWith("#EXT-X-KEY:") -> {
                // KEY pós-ENDLIST (ex.: SAMPLE-AES solta no fim) não é
                // parte do vídeo e não recusa o VOD válido.
                if (endList) continue
                val attrs = parseAttributeList(line.substringAfter(':'))
                val method = attrs["METHOD"]?.uppercase(Locale.ROOT)
                    ?: throw hlsInvalid("criptografia sem método")
                val keyFormat = attrs["KEYFORMAT"]
                if (keyFormat != null &&
                    !keyFormat.equals("identity", ignoreCase = true)
                ) {
                    throw drmRefusal()
                }
                when (method) {
                    "NONE" -> {
                        currentKeyIndex = -1
                        currentIvHex = null
                    }
                    "AES-128" -> {
                        val keyUrl = attrs["URI"]?.takeIf { it.isNotBlank() }
                            ?: throw hlsInvalid("chave sem endereço")
                        val iv = attrs["IV"]?.trim()?.takeIf { it.isNotBlank() }
                        if (iv != null) {
                            val hex = iv.removePrefix("0x")
                                .removePrefix("0X")
                            if (hex.length != 32 ||
                                hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }
                            ) {
                                throw hlsInvalid("vetor de inicialização inválido")
                            }
                            currentIvHex = hex.lowercase(Locale.ROOT)
                        } else {
                            currentIvHex = null
                        }
                        // A mesma chave repetida a cada segmento é o
                        // comum: reaproveita o índice em vez de contar
                        // como troca (o teto é de chaves DISTINTAS).
                        val key = HlsKey(
                            url = resolveHlsUrl(keyUrl, baseUrl),
                            ivHex = currentIvHex
                        )
                        val existing = keys.indexOf(key)
                        if (existing >= 0) {
                            currentKeyIndex = existing
                        } else {
                            if (keys.size >= HLS_MAX_KEYS_OR_INITS) {
                                throw HlsException(
                                    HlsErrorKind.TOO_LARGE,
                                    "Esta playlist HLS troca de chave vezes " +
                                        "demais para baixar com segurança."
                                )
                            }
                            keys += key
                            currentKeyIndex = keys.lastIndex
                        }
                    }
                    else -> throw drmRefusal()
                }
            }
            line.startsWith("#EXT-X-MAP:") -> {
                // Depois do ENDLIST não é parte do vídeo: ignora,
                // senão um MAP solto no fim trocaria o contêiner de
                // segmentos TS para MP4 sem init nenhum neles.
                if (endList) continue
                // MAP tardio USADO por segmento seguinte, com
                // segmento anterior sem init, montaria arquivo
                // inválido: a defesa final (após podar MAP não
                // usado) recusa. MAP final sem segmento referenciando
                // é só declaração solta — podado, não recusa nem
                // baixa. MAP trocado após segmentos COM init
                // (descontinuidade) continua válido.
                val attrs = parseAttributeList(line.substringAfter(':'))
                val initUrl = attrs["URI"]?.takeIf { it.isNotBlank() }
                    ?: throw hlsInvalid("inicialização de vídeo sem endereço")
                val resolved = resolveHlsUrl(initUrl, baseUrl)
                // MAP sem offset começa do início do arquivo, sempre.
                val range = attrs["BYTERANGE"]?.let {
                    parseByteRangeSpec(it, resolved, isInit = true)
                }
                val init = HlsInitSegment(resolved, range)
                val existingInit = inits.indexOf(init)
                if (existingInit >= 0) {
                    currentInitIndex = existingInit
                } else {
                    if (inits.size >= HLS_MAX_KEYS_OR_INITS) {
                        throw HlsException(
                            HlsErrorKind.TOO_LARGE,
                            "Esta playlist HLS troca de inicialização vezes " +
                                "demais para baixar com segurança."
                        )
                    }
                    inits += init
                    currentInitIndex = inits.lastIndex
                }
            }
            line.startsWith("#EXT-X-BYTERANGE:") -> {
                if (endList) continue
                // Offset pode depender da URL do segmento (próxima
                // linha): guarda e resolve ao ler a URI. Offset
                // presente mas inválido é erro, nunca continuação
                // silenciosa do trecho anterior.
                val spec = line.substringAfter(':').trim()
                val specParts = spec.split('@')
                if (specParts.size > 2) {
                    throw hlsInvalid("trecho de arquivo inválido")
                }
                val pendingLength = specParts[0].trim().toLongOrNull()
                    ?.takeIf { it in 1..HLS_MAX_BYTE_RANGE_LENGTH }
                    ?: throw hlsInvalid("trecho de arquivo inválido")
                val pendingOffset = if (specParts.size > 1) {
                    specParts[1].trim().toLongOrNull()
                        ?.takeIf { it in 0..HLS_MAX_BYTE_RANGE_OFFSET }
                        ?: throw hlsInvalid("trecho de arquivo inválido")
                } else {
                    -1L
                }
                if (pendingOffset >= 0) {
                    checkedByteRange(pendingLength, pendingOffset)
                }
                pendingByteRange = HlsByteRange(
                    length = pendingLength,
                    offset = pendingOffset
                )
            }
            line.startsWith("#EXTINF:") -> {
                // ENDLIST encerra a playlist: o que vem depois não é
                // parte do vídeo e não é baixado.
                if (endList) {
                    pendingDuration = null
                    pendingByteRange = null
                } else if (pendingDuration != null) {
                    throw hlsInvalid("segmento sem endereço")
                }
                if (!endList) {
                    pendingDuration = line.substringAfter(':')
                        .substringBefore(',').trim().toDoubleOrNull()
                        ?.takeIf { it.isFinite() && it > 0 && it <= 86_400.0 }
                        ?: throw hlsInvalid(
                            "duração de segmento inválida"
                        )
                }
            }
            line.startsWith("#") -> Unit // tags desconhecidas: ignora.
            else -> {
                if (endList) {
                    // URI após ENDLIST: fora do vídeo, ignora.
                    pendingDuration = null
                    pendingByteRange = null
                    continue
                }
                val duration = pendingDuration
                    ?: throw hlsInvalid("segmento sem duração declarada")
                pendingDuration = null
                if (segments.size >= HLS_MAX_SEGMENTS) {
                    throw HlsException(
                        HlsErrorKind.TOO_LARGE,
                        "Este vídeo tem pedaços demais para baixar com " +
                            "segurança. Tente uma qualidade menor."
                    )
                }
                val url = resolveHlsUrl(line, baseUrl)
                val range = pendingByteRange?.let { pending ->
                    if (pending.offset >= 0) {
                        val checked = checkedByteRange(
                            pending.length, pending.offset
                        )
                        lastRangeEndByUrl[url] =
                            checked.offset + checked.length
                        checked
                    } else {
                        parseByteRangeSpec(pending.length.toString(), url)
                    }
                }
                pendingByteRange = null
                segments += HlsSegment(
                    url = url,
                    durationSeconds = duration,
                    mediaSequence = mediaSequence + segments.size,
                    byteRange = range,
                    keyIndex = currentKeyIndex,
                    ivHex = currentIvHex,
                    initIndex = currentInitIndex
                )
            }
        }
    }
    if (pendingDuration != null) throw hlsInvalid("segmento sem endereço")
    if (segments.isEmpty()) {
        throw hlsInvalid("nenhum pedaço de vídeo declarado")
    }
    if (!endList) {
        throw HlsException(
            HlsErrorKind.LIVE,
            "Este vídeo é uma transmissão ao vivo (a lista não tem fim " +
                "declarado), então não dá para baixar como arquivo " +
                "completo. Quando a gravação ficar disponível, tente " +
                "de novo."
        )
    }
    // Poda chave/init não usados e recusa MAP tardio USADO: regra
    // única em hlsPruneUnusedPieces, a mesma da leitura do estado
    // persistido. Aqui os índices nascem válidos e há segmento,
    // então null só pode ser o MAP tardio usado.
    val pruned = hlsPruneUnusedPieces(segments, keys, inits)
        ?: throw hlsInvalid(
            "inicialização do vídeo declarada só depois de pedaços " +
                "sem ela"
        )
    return HlsMediaPlaylist(
        segments = pruned.segments,
        keys = pruned.keys,
        inits = pruned.inits,
        targetDurationSeconds = targetDuration,
        totalDurationSeconds = segments.sumOf { it.durationSeconds },
        container = pruned.container,
        discontinuities = discontinuities
    )
}
