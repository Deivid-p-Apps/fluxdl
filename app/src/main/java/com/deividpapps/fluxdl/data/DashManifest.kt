package com.deividpapps.fluxdl.data

import java.net.URI
import java.util.Locale
import kotlin.math.ceil

// Preguiçoso (nunca no <clinit>): regex inválido no ICU do
// Android já derrubou o app via ExceptionInInitializerError.
private val ISO8601_DURATION_REGEX by lazy {
    Regex(
        """^P(?:([0-9]+(?:\.[0-9]+)?)D)?(?:T(?:([0-9]+(?:\.[0-9]+)?)H)?""" +
            """(?:([0-9]+(?:\.[0-9]+)?)M)?(?:([0-9]+(?:\.[0-9]+)?)S)?)?$"""
    )
}

/**
 * Parser DASH (.mpd) puro (JVM, sem android.*): manifesto estático
 * (VOD), AdaptationSet de vídeo/áudio, Representation com qualidade,
 * SegmentTemplate ($Number$/$Time$/$RepresentationID$/$Bandwidth$,
 * startNumber, timescale, duration, SegmentTimeline com S t/d/r),
 * SegmentList, SegmentBase (arquivo único), BaseURL em cascata
 * (MPD/Period/AdaptationSet/Representation). É a base testável do
 * ciclo "DASH tocável": o download em si mora no motor de segmentos
 * (service/SegmentRuntime.kt), o mesmo do HLS.
 *
 * Por que parser XML próprio, sem biblioteca nova: `android.util.Xml`
 * (XmlPullParser) não existe no teste puro em JVM, e o DOM
 * (javax.xml) tem configuração anti-XXE que varia entre Android e
 * JVM. O leitor abaixo é mínimo e estrito: recusa DOCTYPE (sem
 * entidade externa nem expansão), limita profundidade/nós/atributos
 * e só entende o que um MPD usa. Nada de DTD, nada de rede no parse.
 *
 * Recusas honestas, nunca fingimento:
 * - type=dynamic (live): não é arquivo fechado, recusado;
 * - ContentProtection em trilha de vídeo/áudio (ou no MPD/Period):
 *   DRM, recusado — proteção só em legenda não derruba o vídeo,
 *   porque legenda nem é baixada;
 * - BaseURL/segmento http a partir de manifesto https: downgrade
 *   de conteúdo recusado (mesma política declarada do HLS);
 * - SegmentTemplate/SegmentList sem initialization: os pedaços
 *   fMP4 não tocam sozinhos, recusado antes de baixar;
 * - mais de um Period: recusado neste ciclo (declarado) — juntar
 *   períodos com init novo no meio sairia quebrado sem prova;
 * - trilha que não é MP4 (ex.: WebM/VP9 em video/webm): recusada;
 * - tetos de manifesto/segmentos/duração: estourar é erro humano;
 *   qualidade menor cortada pelo teto global é contada em
 *   [DashManifest.omittedQualityCount] e avisada na folha, nunca
 *   truncada em silêncio (áudio reservado antes do vídeo, e as
 *   representações de vídeo de TODOS os conjuntos concorrem juntas
 *   por bandwidth — conjunto fraco declarado primeiro não consome
 *   o teto nem esconde a melhor qualidade de outro conjunto).
 *   Representação inválida não conta como cortada, e a cobrança
 *   do orçamento de uma trilha que falha é devolvida: manifesto
 *   com representações grandes quebradas + uma válida continua
 *   oferecendo a válida, não recusa o todo por orçamento
 *   envenenado.
 *
 * Mensagens PT-BR aqui fora do strings.xml, como no parser HLS: o
 * parser é puro/JVM sem Context e o erro do motor é persistido no
 * estado do download. A UI (rótulos/botões) usa strings.xml.
 */

const val DASH_MAX_MANIFEST_CHARS = 4_000_000
const val DASH_MAX_SEGMENTS_PER_TRACK = 20_000

/**
 * Teto GLOBAL de segmentos materializados no manifesto inteiro
 * (todas as qualidades e conjuntos somados), contado ANTES de
 * expandir cada trilha. Sem ele, um manifesto de poucos KB com
 * 64 representações × 20.000 segmentos materializava 1,28 milhão
 * de objetos/URLs e estourava o heap antes de o usuário escolher
 * qualidade. 60 mil segmentos (~200-300 bytes cada com a URL)
 * ficam bem abaixo de um heap de 128 MB e cobrem manifesto real
 * (ex.: 10 qualidades × 1.800 pedaços de um filme de 2 h).
 * Qualidade que não cabe no teto não é oferecida; as maiores
 * ficam e a folha avisa quantas menores foram cortadas
 * ([DashManifest.omittedQualityCount]). O áudio principal é
 * construído/reservado ANTES do vídeo: ele é companheiro
 * obrigatório de toda qualidade, então nunca pode morrer de
 * fome porque as qualidades de vídeo consumiram o orçamento
 * (filme de 2 h, pedaços de 2 s, 16 qualidades + áudio =
 * 61.200: saem 15 qualidades com áudio, nunca recusa inteira
 * se ao menos 1 qualidade + áudio cabe).
 */
const val DASH_MAX_SEGMENTS_TOTAL = 60_000
const val DASH_MAX_QUALITIES = 64
const val DASH_MAX_DURATION_SECONDS = 7.0 * 24 * 3600

private const val DASH_MAX_XML_NODES = 100_000
private const val DASH_MAX_XML_DEPTH = 32
private const val DASH_MAX_XML_ATTRS = 64
private const val DASH_MAX_XML_VALUE_CHARS = 16_384
private const val DASH_MAX_ADAPTATION_SETS = 64
private const val DASH_MAX_REPRESENTATIONS_PER_SET = 128
private const val DASH_MAX_TIMESCALE = 10_000_000L
private const val DASH_MAX_BANDWIDTH_BPS = 2_000_000_000L

enum class DashErrorKind {
    NOT_MANIFEST, LIVE, DRM, TOO_LARGE, INVALID, MULTI_PERIOD, UNSUPPORTED
}

/** Erro DASH já humano (PT-BR, com próximo passo); nunca carrega URL. */
class DashException(
    val kind: DashErrorKind,
    message: String
) : Exception(message)

private fun dashInvalid(detail: String): DashException = DashException(
    DashErrorKind.INVALID,
    "Este manifesto DASH está num formato que o FluxDL não consegue " +
        "baixar ($detail). Tente outro link ou outra qualidade."
)

private fun dashTooLarge(detail: String): DashException = DashException(
    DashErrorKind.TOO_LARGE,
    "Este vídeo DASH é grande demais para baixar com segurança " +
        "($detail). Tente outra qualidade ou outro link."
)

enum class DashTrackKind { VIDEO, AUDIO }

/** Pedaço DASH: mesmo formato do pedaço HLS (URL + byte-range). */
data class DashSegment(
    val url: String,
    val durationSeconds: Double,
    val byteRange: HlsByteRange? = null
)

data class DashTrack(
    val kind: DashTrackKind,
    val representationId: String?,
    val codecs: String?,
    val mimeType: String?,
    val bandwidthBps: Long,
    val width: Int? = null,
    val height: Int? = null,
    /** Idioma do AdaptationSet de áudio (token curto), se declarado. */
    val language: String? = null,
    /**
     * Representação de vídeo que já traz áudio junto (codecs com
     * vídeo+áudio, ex.: "avc1...,mp4a..."): o rótulo nunca diz
     * "sem áudio" para ela.
     */
    val hasMuxedAudio: Boolean = false,
    /** Init fMP4 da trilha; null = arquivo único/progressivo. */
    val init: HlsInitSegment? = null,
    val segments: List<DashSegment>,
    val totalDurationSeconds: Double
)

/**
 * Uma qualidade oferecida: vídeo escolhido + áudio que vai junto
 * (melhor representação do AdaptationSet de áudio principal), ou só
 * áudio quando o manifesto não tem vídeo. Vídeo sem áudio declarado
 * é [audio] null — declarado no rótulo, nunca mudo em silêncio.
 */
data class DashQuality(
    val video: DashTrack?,
    val audio: DashTrack?
) {
    val bandwidthBps: Long
        get() = (video?.bandwidthBps ?: 0L) + (audio?.bandwidthBps ?: 0L)
    val segmentCount: Int
        get() = (video?.segments?.size ?: 0) + (audio?.segments?.size ?: 0)
}

data class DashManifest(
    val durationSeconds: Double,
    val qualities: List<DashQuality>,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    /**
     * Idiomas de áudio declarados (todos os conjuntos), p/ a UI
     * declarar qual vai junto e que os outros não são baixados —
     * troca de idioma nunca é silenciosa.
     */
    val audioLanguages: List<String> = emptyList(),
    /**
     * Qualidades declaradas que NÃO são oferecidas porque o teto
     * global de segmentos (ou o teto de qualidades) cortou as
     * menores: a folha de qualidade avisa esse número — corte
     * silencioso faria o usuário achar que o manifesto só tem
     * as qualidades listadas. Representação quebrada/inválida
     * não entra nesta conta (não foi corte de teto) — inclusive
     * além do teto de qualidades, onde cada restante é validada
     * sem materializar antes de contar.
     */
    val omittedQualityCount: Int = 0,
    /**
     * Qualidades de vídeo sem áudio embutido descartadas porque o
     * áudio separado declarado é inutilizável e só as muxed
     * continuam (sairiam mudas): a folha avisa esse número com
     * texto próprio — somar em [omittedQualityCount] diria
     * "qualidades menores cortadas pelo limite", que é falso.
     */
    val discardedNoAudioCount: Int = 0
)

/** Como o arquivo final é entregue (decisão pura, testável). */
enum class DashDelivery {
    /** Vídeo+áudio juntados num MP4 só (MediaMuxer). */
    MUX_MP4,

    /** Só vídeo ou só áudio: entrega esse arquivo. */
    SINGLE_FILE,

    /**
     * Vídeo+áudio que o mux do Android não junta (codec fora do
     * suportado ou falha do mux): dois arquivos declarados no item,
     * nunca vídeo mudo fingindo estar completo.
     */
    TWO_FILES
}

/**
 * O MediaMuxer (MPEG-4) junta estes codecs? Só o típico provado da
 * plataforma: H.264/H.265 + AAC. VP9/AV1/Opus/AC-3 vão para o
 * fallback de dois arquivos declarado, sem tentar e falhar no fim.
 * Mesmo codec suportado pode falhar no aparelho: o runtime cai para
 * [DashDelivery.TWO_FILES] com aviso, nunca entrega mudo calado.
 */
fun dashMuxCodecsSupported(
    videoCodecs: String?,
    audioCodecs: String?
): Boolean {
    val video = videoCodecs?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val audio = audioCodecs?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val videoOk = video.startsWith("avc1") || video.startsWith("avc3") ||
        video.startsWith("hev1") || video.startsWith("hvc1")
    val audioOk = audio.startsWith("mp4a")
    return videoOk && audioOk
}

fun dashDeliveryFor(quality: DashQuality): DashDelivery = when {
    quality.video != null && quality.audio != null ->
        if (dashMuxCodecsSupported(
                quality.video.codecs, quality.audio.codecs
            )
        ) {
            DashDelivery.MUX_MP4
        } else {
            DashDelivery.TWO_FILES
        }
    else -> DashDelivery.SINGLE_FILE
}

/**
 * Espaço livre (além dos pedaços já em disco) que a montagem
 * DASH precisa no pior pico, em qualquer entrega:
 * - trilhas concatenadas somam ~1× os pedaços;
 * - no mux, o arquivo juntado (~1×) coexiste com as trilhas;
 * - na entrega, a cópia p/ o destino coexiste com a fonte
 *   temporária — e o destino típico (Downloads interno) é o
 *   MESMO volume do temporário, então SINGLE_FILE e TWO_FILES
 *   também têm pico de ~2×, não 1× (a conta antiga subestimava
 *   e o disco enchia no meio da cópia).
 * Destino em outro volume (SAF) só torna a conta conservadora.
 * Saturante: pedaços gigantes não transbordam a conta p/
 * negativo e aprovam a pré-checagem.
 */
fun dashAssemblyNeededFreeBytes(piecesBytes: Long): Long {
    val margin = 8L * 1024 * 1024
    val pieces = piecesBytes.coerceAtLeast(0L)
    if (pieces > (Long.MAX_VALUE - margin) / 2) return Long.MAX_VALUE
    return pieces * 2 + margin
}

/** Desfecho puro da pré-checagem de disco da montagem DASH. */
enum class DashDiskCheck {
    /** Livre confirmado e suficiente. */
    OK,

    /** Livre confirmado, mas menor que o pico da montagem. */
    INSUFFICIENT,

    /**
     * O sistema informou 0 (ou negativo): disco cheio de verdade
     * ou volume que não sabe informar. Nunca é "pula a checagem"
     * — 0 é justamente o caso mais cheio possível; o runtime
     * recusa dizendo que não conseguiu confirmar, com os pedaços
     * preservados p/ retry.
     */
    UNKNOWN_FREE_SPACE
}

fun dashDiskCheck(neededFreeBytes: Long, usableFreeBytes: Long): DashDiskCheck =
    when {
        usableFreeBytes <= 0L -> DashDiskCheck.UNKNOWN_FREE_SPACE
        usableFreeBytes < neededFreeBytes -> DashDiskCheck.INSUFFICIENT
        else -> DashDiskCheck.OK
    }

/** "1280×720 • 2,5 Mb/s • H.264 + AAC" — só o que o MPD declara. */
fun dashQualityLabel(quality: DashQuality): String {
    val parts = mutableListOf<String>()
    val video = quality.video
    if (video != null) {
        val height = video.height
        val width = video.width
        if (height != null && height > 0) {
            parts += if (width != null && width > 0) {
                "${width}×$height"
            } else {
                "${height}p"
            }
        }
    } else {
        parts += "Só áudio"
    }
    if (quality.bandwidthBps > 0) {
        val mbps = quality.bandwidthBps / 1_000_000.0
        parts += if (mbps >= 1.0) {
            String.format(Locale.forLanguageTag("pt-BR"), "%.1f Mb/s", mbps)
        } else {
            "${quality.bandwidthBps / 1_000} kb/s"
        }
    }
    val codecs = listOfNotNull(
        friendlyCodecs(video?.codecs),
        friendlyCodecs(quality.audio?.codecs)
    ).distinct()
    if (codecs.isNotEmpty()) parts += codecs.joinToString(" + ")
    when {
        video != null && quality.audio == null && video.hasMuxedAudio ->
            parts += "áudio junto no vídeo"
        video != null && quality.audio == null -> parts += "sem áudio"
        quality.audio?.language != null ->
            parts += "áudio ${quality.audio.language}"
        quality.audio != null -> parts += "áudio (idioma não declarado)"
    }
    return parts.joinToString(" • ").ifBlank { "Qualidade única" }
}

// ---------------------------------------------------------------------
// XML mínimo e estrito (sem DOCTYPE/entidade externa, com tetos)
// ---------------------------------------------------------------------

private class XmlNode(
    val name: String,
    val attrs: Map<String, String>,
    val children: List<XmlNode>,
    val text: String
) {
    fun childrenNamed(name: String): List<XmlNode> =
        children.filter { it.name == name }

    fun firstChild(name: String): XmlNode? =
        children.firstOrNull { it.name == name }

    fun attr(name: String): String? = attrs[name]

    fun hasDescendant(name: String): Boolean =
        children.any { it.name == name || it.hasDescendant(name) }
}

private class XmlReader(private val input: String) {
    private var pos = 0
    private var nodes = 0

    private fun fail(): Nothing = throw DashException(
        DashErrorKind.NOT_MANIFEST,
        "Este link não é um manifesto DASH válido. Confira o link " +
            "ou baixe o vídeo direto pela página."
    )

    private fun peek(): Char? = input.getOrNull(pos)

    private fun startsWith(prefix: String): Boolean =
        input.startsWith(prefix, pos)

    private fun skipWhitespace() {
        while (pos < input.length && input[pos].isWhitespace()) pos++
    }

    /** Comentários e instruções de processamento entre elementos. */
    private fun skipMisc() {
        while (true) {
            skipWhitespace()
            when {
                startsWith("<!--") -> {
                    val end = input.indexOf("-->", pos + 4)
                    if (end < 0) fail()
                    pos = end + 3
                }
                startsWith("<?") -> {
                    val end = input.indexOf("?>", pos + 2)
                    if (end < 0) fail()
                    pos = end + 2
                }
                // DOCTYPE é recusado de propósito: sem DTD não há
                // entidade externa (XXE) nem expansão (billion
                // laughs) para o manifesto hostil explorar.
                startsWith("<!") -> throw dashInvalid(
                    "manifesto com DOCTYPE não é aceito"
                )
                else -> return
            }
        }
    }

    private fun readName(): String {
        val start = pos
        while (pos < input.length) {
            val c = input[pos]
            if (c.isLetterOrDigit() || c in "_-.:") pos++ else break
        }
        if (pos == start) fail()
        return input.substring(start, pos)
    }

    private fun decodeEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c != '&') {
                out.append(c)
                i++
                continue
            }
            val semi = raw.indexOf(';', i + 1)
            if (semi < 0 || semi - i > 12) fail()
            val entity = raw.substring(i + 1, semi)
            val decoded: Char = when (entity) {
                "amp" -> '&'
                "lt" -> '<'
                "gt" -> '>'
                "quot" -> '"'
                "apos" -> '\''
                // Entidades HTML comuns que geradores reais vazam
                // para o MPD (nbsp em título/BaseURL derrubava o
                // manifesto inteiro): só as nomeadas e inofensivas
                // abaixo; entidade desconhecida continua recusada
                // (sem DTD não há como defini-la com segurança).
                "nbsp" -> '\u00A0'
                "copy" -> '©'
                "reg" -> '®'
                "trade" -> '™'
                "hellip" -> '…'
                "mdash" -> '—'
                "ndash" -> '–'
                "laquo" -> '«'
                "raquo" -> '»'
                "middot" -> '·'
                "bull" -> '•'
                "deg" -> '°'
                "euro" -> '€'
                "pound" -> '£'
                "yen" -> '¥'
                "cent" -> '¢'
                "sect" -> '§'
                "para" -> '¶'
                "times" -> '×'
                "divide" -> '÷'
                "plusmn" -> '±'
                else -> {
                    val code = when {
                        entity.startsWith("#x") || entity.startsWith("#X") ->
                            entity.substring(2).toIntOrNull(16)
                        entity.startsWith("#") ->
                            entity.substring(1).toIntOrNull(10)
                        else -> null
                    } ?: fail()
                    if (code !in 0x20..0xFFFF || code in 0xD800..0xDFFF) {
                        fail()
                    }
                    code.toChar()
                }
            }
            out.append(decoded)
            i = semi + 1
        }
        return out.toString()
    }

    private fun checkValue(value: String) {
        if (value.length > DASH_MAX_XML_VALUE_CHARS) {
            throw dashTooLarge("valor grande demais no manifesto")
        }
        if (value.any { it < ' ' && it != '\t' && it != '\n' && it != '\r' }) {
            fail()
        }
    }

    fun readDocument(): XmlNode {
        if (input.startsWith("\uFEFF")) pos++
        skipMisc()
        val root = readElement(depth = 0)
        skipMisc()
        if (pos != input.length) fail()
        return root
    }

    private fun readElement(depth: Int): XmlNode {
        if (depth > DASH_MAX_XML_DEPTH) {
            throw dashTooLarge("manifesto aninhado demais")
        }
        if (++nodes > DASH_MAX_XML_NODES) {
            throw dashTooLarge("elementos demais no manifesto")
        }
        if (peek() != '<') fail()
        pos++
        val qname = readName()
        val attrs = LinkedHashMap<String, String>()
        // Nome qualificado de cada atributo, p/ distinguir a
        // duplicidade legítima lang × xml:lang (abaixo) de
        // atributo repetido de verdade.
        val attrRawNames = HashMap<String, String>()
        var selfClosing = false
        while (true) {
            skipWhitespace()
            when (peek()) {
                '/' -> {
                    pos++
                    if (peek() != '>') fail()
                    pos++
                    selfClosing = true
                    break
                }
                '>' -> {
                    pos++
                    break
                }
                null -> fail()
                else -> {
                    if (attrs.size >= DASH_MAX_XML_ATTRS) {
                        throw dashTooLarge("atributos demais no manifesto")
                    }
                    val attrQName = readName()
                    skipWhitespace()
                    if (peek() != '=') fail()
                    pos++
                    skipWhitespace()
                    val quote = peek()
                    if (quote != '"' && quote != '\'') fail()
                    pos++
                    val end = input.indexOf(quote, pos)
                    if (end < 0) fail()
                    val rawValue = input.substring(pos, end)
                    if (rawValue.contains('<')) fail()
                    pos = end + 1
                    val value = decodeEntities(rawValue)
                    checkValue(value)
                    // Nome local: prefixo de namespace não muda o
                    // significado no MPD (cenc:default_KID etc. só
                    // aparecem dentro de ContentProtection, recusado).
                    val local = attrQName.substringAfterLast(':')
                    val previousRaw = attrRawNames[local]
                    if (previousRaw != null) {
                        // Gerador real emite lang E xml:lang no
                        // mesmo AdaptationSet (mesmo idioma nos
                        // dois): é duplicidade legítima de nome
                        // local, não manifesto quebrado — aceitar.
                        // Qualquer outra repetição continua
                        // recusada. Se os valores diferirem, o
                        // lang do DASH manda (é o que o parser lê);
                        // xml:lang sozinho também vale.
                        val langPair = local == "lang" &&
                            setOf(previousRaw, attrQName) ==
                            setOf("lang", "xml:lang")
                        if (!langPair) fail()
                        if (value.isNotBlank() &&
                            (attrQName == "lang" ||
                                attrs[local].isNullOrBlank())
                        ) {
                            attrs[local] = value
                        }
                    } else {
                        attrRawNames[local] = attrQName
                        attrs[local] = value
                    }
                }
            }
        }
        val localName = qname.substringAfterLast(':')
        if (selfClosing) return XmlNode(localName, attrs, emptyList(), "")
        val children = mutableListOf<XmlNode>()
        val text = StringBuilder()
        while (true) {
            if (pos >= input.length) fail()
            when {
                startsWith("</") -> {
                    pos += 2
                    val endName = readName()
                    skipWhitespace()
                    if (peek() != '>') fail()
                    pos++
                    if (endName != qname) fail()
                    val textValue = text.toString()
                    checkValue(textValue)
                    return XmlNode(localName, attrs, children, textValue)
                }
                startsWith("<!--") || startsWith("<?") -> skipMisc()
                startsWith("<![CDATA[") -> {
                    val end = input.indexOf("]]>", pos + 9)
                    if (end < 0) fail()
                    text.append(input.substring(pos + 9, end))
                    if (text.length > DASH_MAX_XML_VALUE_CHARS) {
                        throw dashTooLarge("texto grande demais no manifesto")
                    }
                    pos = end + 3
                }
                startsWith("<!") -> throw dashInvalid(
                    "manifesto com DOCTYPE não é aceito"
                )
                peek() == '<' -> children += readElement(depth + 1)
                else -> {
                    val next = input.indexOf('<', pos)
                    if (next < 0) fail()
                    text.append(decodeEntities(input.substring(pos, next)))
                    if (text.length > DASH_MAX_XML_VALUE_CHARS) {
                        throw dashTooLarge("texto grande demais no manifesto")
                    }
                    pos = next
                }
            }
        }
    }
}

// ---------------------------------------------------------------------
// Parser do MPD
// ---------------------------------------------------------------------

fun parseDashManifest(text: String, baseUrl: String): DashManifest {
    if (text.length > DASH_MAX_MANIFEST_CHARS) {
        throw dashTooLarge("manifesto grande demais")
    }
    val root = XmlReader(text).readDocument()
    if (root.name != "MPD") {
        throw DashException(
            DashErrorKind.NOT_MANIFEST,
            "Este link não é um manifesto DASH válido. Confira o link " +
                "ou baixe o vídeo direto pela página."
        )
    }
    when (root.attr("type")?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "static" -> Unit
        "dynamic" -> throw DashException(
            DashErrorKind.LIVE,
            "Este vídeo DASH é uma transmissão ao vivo, sem fim " +
                "declarado, e o FluxDL só baixa vídeo fechado (VOD). " +
                "Tente quando a gravação estiver disponível."
        )
        else -> throw dashInvalid("tipo de transmissão desconhecido")
    }
    val manifestDuration = root.attr("mediaPresentationDuration")
        ?.let { parseIso8601Duration(it) }
    val periods = root.childrenNamed("Period")
    if (periods.isEmpty()) throw dashInvalid("nenhum período declarado")
    if (periods.size > 1) {
        throw DashException(
            DashErrorKind.MULTI_PERIOD,
            "Este vídeo DASH é dividido em vários períodos " +
                "(geralmente com anúncios no meio) e o FluxDL ainda " +
                "não junta esse formato. Tente outro link do mesmo vídeo."
        )
    }
    val period = periods.single()
    val periodDuration = period.attr("duration")
        ?.let { parseIso8601Duration(it) } ?: manifestDuration
    if (periodDuration != null &&
        periodDuration > DASH_MAX_DURATION_SECONDS
    ) {
        throw dashTooLarge("duração declarada grande demais")
    }
    val sets = period.childrenNamed("AdaptationSet")
    if (sets.size > DASH_MAX_ADAPTATION_SETS) {
        throw dashTooLarge("trilhas demais no manifesto")
    }
    // DRM só recusa quando protege o que seria baixado: MPD/Period
    // direto ou conjunto de vídeo/áudio. ContentProtection só numa
    // legenda (que nem é baixada) não derruba o vídeo inteiro.
    val drmOnDownloadable =
        root.firstChild("ContentProtection") != null ||
            period.firstChild("ContentProtection") != null ||
            sets.any { set ->
                classifySet(set) != null &&
                    set.hasDescendant("ContentProtection")
            }
    if (drmOnDownloadable) {
        throw DashException(
            DashErrorKind.DRM,
            "Este vídeo é protegido por DRM e o FluxDL não baixa " +
                "esse tipo de transmissão. Procure uma versão sem " +
                "proteção do mesmo vídeo."
        )
    }
    val mpdBase = resolveBaseUrl(root, baseUrl)
    val periodBase = resolveBaseUrl(period, mpdBase)
    val periodSegmentInfo = segmentInfoOf(period)

    // Orçamento global de segmentos: cada trilha conta os seus
    // ANTES de materializar qualquer URL (ver
    // DASH_MAX_SEGMENTS_TOTAL). Manifesto hostil bate no teto com
    // no máximo o teto materializado, nunca 1,28 milhão.
    val budget = DashSegmentBudget()
    val videoTracks = mutableListOf<DashTrack>()
    // Qualidades cortadas pelo teto de quantidade (as cortadas
    // pelo orçamento de segmentos o próprio budget conta).
    var omittedByQualityCap = 0
    var audioTrack: DashTrack? = null
    var principalAudioTracks: List<DashTrack> = emptyList()
    var firstVideoError: DashException? = null
    var firstAudioError: DashException? = null

    // Áudio principal: Role "main" vence; senão o primeiro conjunto
    // de áudio utilizável. Outros idiomas não são baixados neste
    // ciclo (declarado no README e na folha de qualidade); o
    // idioma escolhido vai no rótulo e em audioLanguages.
    val videoSets = sets.filter { classifySet(it) == DashTrackKind.VIDEO }
    val audioSets = sets.filter { classifySet(it) == DashTrackKind.AUDIO }
    val sawVideoSet = videoSets.isNotEmpty()
    val sawAudioSet = audioSets.isNotEmpty()
    val orderedAudioSets = audioSets.sortedByDescending { set ->
        set.childrenNamed("Role").any {
            it.attr("value")?.trim()?.lowercase(Locale.ROOT) == "main"
        }
    }
    val audioLanguages = audioSets
        .mapNotNull { languageOf(it, null) }
        .distinct()

    // Áudio ANTES do vídeo, de propósito: o áudio principal é
    // companheiro obrigatório de toda qualidade, então o
    // orçamento dele é reservado primeiro (no máximo 20.000, o
    // teto por trilha — sempre sobra p/ ao menos uma qualidade
    // de vídeo). Processar o vídeo primeiro fazia as qualidades
    // consumirem os 60.000 e o áudio falhar no teto, recusando
    // o manifesto inteiro mesmo cabendo qualidade+áudio.
    for (set in orderedAudioSets) {
        val reps = set.childrenNamed("Representation")
        if (reps.size > DASH_MAX_REPRESENTATIONS_PER_SET) {
            throw dashTooLarge("qualidades demais no manifesto")
        }
        val orderedReps = reps
            .filterNot { isTrickMode(set, it) }
            .sortedByDescending { bandwidthOf(it) }
        val built = mutableListOf<DashTrack>()
        for (rep in orderedReps) {
            // Com vídeo declarado, só a melhor representação de
            // áudio vai junto: materializar as outras gastava o
            // orçamento global à toa. Sem vídeo, cada uma é uma
            // qualidade. (Vídeo declarado mas inutilizável recusa
            // abaixo com o motivo — não vira só-áudio em silêncio.)
            if (sawVideoSet && built.isNotEmpty()) break
            if (built.size >= DASH_MAX_QUALITIES) {
                // Além do teto de qualidades só conta como cortada
                // a representação VÁLIDA: contar todas as restantes
                // chamava representação quebrada de "qualidade
                // menor cortada pelo limite". Validar sem
                // materializar nem cobrar orçamento.
                if (isValidTrack(
                        DashTrackKind.AUDIO, set, rep, periodBase,
                        periodSegmentInfo, periodDuration, baseUrl,
                        budget
                    )
                ) {
                    omittedByQualityCap++
                }
                continue
            }
            try {
                built += buildTrack(
                    DashTrackKind.AUDIO, set, rep, periodBase,
                    periodSegmentInfo, periodDuration, baseUrl, budget
                )
            } catch (e: DashException) {
                if (firstAudioError == null) firstAudioError = e
            }
        }
        if (built.isNotEmpty()) {
            principalAudioTracks = built
            audioTrack = built.maxByOrNull { it.bandwidthBps }
            break
        }
    }

    // Vídeo: TODAS as representações de TODOS os conjuntos
    // concorrem juntas, maiores primeiro (o áudio já foi
    // reservado acima). Ordenar só dentro de cada conjunto, na
    // ordem do manifesto, fazia um conjunto fraco declarado
    // primeiro (ex.: AVC 360p) consumir o teto global e a melhor
    // qualidade de outro conjunto (ex.: HEVC 1080p) nem ser
    // oferecida — com o aviso ainda chamando as cortadas de
    // "qualidades menores", o que era falso. Desempate
    // determinístico: altura, largura, ordem do conjunto e da
    // representação no manifesto.
    data class VideoCandidate(
        val set: XmlNode,
        val setIndex: Int,
        val rep: XmlNode,
        val repIndex: Int
    )
    val videoCandidates = mutableListOf<VideoCandidate>()
    for ((setIndex, set) in videoSets.withIndex()) {
        val reps = set.childrenNamed("Representation")
        if (reps.size > DASH_MAX_REPRESENTATIONS_PER_SET) {
            throw dashTooLarge("qualidades demais no manifesto")
        }
        // Trick-mode (só keyframes, p/ avanço rápido) nunca é
        // qualidade oferecida — muito menos a padrão. Se o
        // conjunto só tem trick-mode, ele é inutilizável com
        // explicação, não um vídeo picotado fingindo ser normal.
        val normalReps = reps.withIndex()
            .filterNot { (_, rep) -> isTrickMode(set, rep) }
        if (reps.isNotEmpty() && normalReps.isEmpty()) {
            if (firstVideoError == null) {
                firstVideoError = DashException(
                    DashErrorKind.UNSUPPORTED,
                    "Este vídeo DASH só declara a trilha de avanço " +
                        "rápido (trick-mode, só quadros-chave), que " +
                        "não é o vídeo assistível. Tente outro link."
                )
            }
            continue
        }
        normalReps.mapTo(videoCandidates) { (repIndex, rep) ->
            VideoCandidate(set, setIndex, rep, repIndex)
        }
    }
    val orderedCandidates = videoCandidates.sortedWith(
        compareByDescending<VideoCandidate> { bandwidthOf(it.rep) }
            .thenByDescending {
                it.rep.attr("height")?.trim()?.toIntOrNull() ?: 0
            }
            .thenByDescending {
                it.rep.attr("width")?.trim()?.toIntOrNull() ?: 0
            }
            .thenBy { it.setIndex }
            .thenBy { it.repIndex }
    )
    // Áudio declarado mas inutilizável já é conhecido aqui (o
    // áudio foi tentado antes): qualidade de vídeo sem áudio
    // embutido sairia muda e nunca será oferecida, então ela é
    // descartada ANTES de construir — construir e descartar
    // depois fazia as condenadas consumirem o orçamento global
    // e a qualidade muxed (a única oferecível) morrer no teto.
    // Descartada válida é contada p/ a folha avisar; inválida
    // não conta (não foi o áudio que a tirou da lista).
    val audioDeclaredUnusable = sawAudioSet && audioTrack == null
    var discardedNoAudioCount = 0
    for (candidate in orderedCandidates) {
        if (audioDeclaredUnusable &&
            !hasMuxedAudioCodecs(
                candidate.rep.attr("codecs")
                    ?: candidate.set.attr("codecs")
            )
        ) {
            if (isValidTrack(
                    DashTrackKind.VIDEO, candidate.set, candidate.rep,
                    periodBase, periodSegmentInfo, periodDuration,
                    baseUrl, budget
                )
            ) {
                discardedNoAudioCount++
            }
            continue
        }
        if (videoTracks.size >= DASH_MAX_QUALITIES) {
            // Idem áudio: além do teto só conta a válida.
            if (isValidTrack(
                    DashTrackKind.VIDEO, candidate.set, candidate.rep,
                    periodBase, periodSegmentInfo, periodDuration,
                    baseUrl, budget
                )
            ) {
                omittedByQualityCap++
            }
            continue
        }
        try {
            videoTracks += buildTrack(
                DashTrackKind.VIDEO, candidate.set, candidate.rep,
                periodBase, periodSegmentInfo, periodDuration,
                baseUrl, budget
            )
        } catch (e: DashException) {
            if (firstVideoError == null) firstVideoError = e
        }
    }
    if (sawVideoSet && videoTracks.isEmpty()) {
        // Havia vídeo válido, mas todo ele sem áudio embutido e o
        // áudio separado inutilizável: o motivo da recusa é o
        // áudio (sair mudo em silêncio é fingimento), não o vídeo.
        if (discardedNoAudioCount > 0) {
            throw firstAudioError
                ?: dashInvalid("áudio declarado não utilizável")
        }
        throw firstVideoError
            ?: dashInvalid("nenhuma qualidade de vídeo utilizável")
    }
    if (audioDeclaredUnusable && videoTracks.isNotEmpty()) {
        // Rede de segurança: o descarte prévio acima já tirou as
        // não-muxed; se alguma passar, ela não é oferecida muda
        // e entra na mesma conta avisada na folha.
        discardedNoAudioCount +=
            videoTracks.count { !it.hasMuxedAudio }
        videoTracks.retainAll { it.hasMuxedAudio }
    }
    if (videoTracks.isEmpty() && audioTrack == null) {
        throw firstAudioError ?: firstVideoError
            ?: dashInvalid("nenhuma trilha de vídeo ou áudio declarada")
    }
    val sortedVideo = videoTracks.sortedWith(
        compareByDescending<DashTrack> { it.bandwidthBps }
            .thenByDescending { it.height ?: 0 }
    )
    val qualities = if (sortedVideo.isNotEmpty()) {
        sortedVideo.map { DashQuality(video = it, audio = audioTrack) }
    } else {
        // Só áudio: cada representação do conjunto principal é uma
        // qualidade escolhível, maior bitrate primeiro.
        principalAudioTracks
            .sortedByDescending { it.bandwidthBps }
            .map { DashQuality(video = null, audio = it) }
    }
    val duration = periodDuration
        ?: qualities.firstOrNull()?.let {
            maxOf(
                it.video?.totalDurationSeconds ?: 0.0,
                it.audio?.totalDurationSeconds ?: 0.0
            )
        } ?: 0.0
    return DashManifest(
        durationSeconds = duration,
        qualities = qualities,
        hasVideo = sortedVideo.isNotEmpty(),
        hasAudio = audioTrack != null,
        audioLanguages = audioLanguages,
        omittedQualityCount = budget.cutCount + omittedByQualityCap,
        discardedNoAudioCount = discardedNoAudioCount
    )
}

/**
 * Orçamento global de segmentos materializados. [charge] é
 * chamado com a contagem da trilha ANTES de materializar os
 * pedaços dela; estourar recusa aquela trilha sem materializar
 * nada. A construção de cada trilha é transacional ([track]):
 * se ela falha DEPOIS de cobrar (URL que resolve p/ downgrade,
 * lista com pedaço quebrado, arquivo único sem endereço), a
 * cobrança é devolvida e não conta como corte — sem isso, três
 * representações grandes inválidas envenenavam o orçamento e a
 * qualidade válida seguinte (e o áudio) eram recusados junto,
 * derrubando o manifesto inteiro.
 */
private class DashSegmentBudget {
    private var used = 0L

    /** Trilhas recusadas só pelo teto global (corte declarado). */
    var cutCount = 0
        private set

    fun charge(count: Long) {
        if (count < 0 || count > DASH_MAX_SEGMENTS_TOTAL - used) {
            cutCount++
            throw dashTooLarge(
                "pedaços demais somando todas as qualidades"
            )
        }
        used += count
    }

    /**
     * Constrói uma trilha devolvendo a cobrança se ela falhar.
     * Corte pelo próprio teto ([charge] estourando) não cobrou
     * nada, então nada é devolvido e o corte continua contado.
     */
    fun <T> track(block: () -> T): T {
        val before = used
        try {
            return block()
        } catch (e: DashException) {
            used = before
            throw e
        }
    }
}

private fun bandwidthOf(rep: XmlNode): Long =
    rep.attr("bandwidth")?.trim()?.toLongOrNull()
        ?.takeIf { it in 1..DASH_MAX_BANDWIDTH_BPS } ?: 0L

/**
 * Codecs declaram vídeo+áudio na mesma representação (muxed)?
 * Ela não é "sem áudio" e não fica muda se o conjunto de áudio
 * separado for inutilizável.
 */
private fun hasMuxedAudioCodecs(codecs: String?): Boolean =
    codecs?.split(',')?.any { raw ->
        val codec = raw.trim().lowercase(Locale.ROOT)
        codec.startsWith("mp4a") || codec.startsWith("ac-3") ||
            codec.startsWith("ec-3") || codec.startsWith("opus")
    } == true

private fun languageOf(set: XmlNode, rep: XmlNode?): String? =
    (set.attr("lang") ?: rep?.attr("lang"))?.trim()
        ?.takeIf {
            it.length in 2..12 &&
                it.all { c -> c.isLetter() || c == '-' }
        }

/**
 * Trick-mode: Supplemental/EssentialProperty
 * urn:mpeg:dash:trickmode:2013 no conjunto ou na representação,
 * ou Role de trick-mode. É trilha de keyframes p/ scrubbing,
 * não qualidade assistível.
 */
private fun isTrickMode(set: XmlNode, rep: XmlNode): Boolean {
    fun propertyTrick(node: XmlNode): Boolean =
        node.children.any { child ->
            (child.name == "SupplementalProperty" ||
                child.name == "EssentialProperty") &&
                child.attr("schemeIdUri")
                    ?.contains("trickmode", ignoreCase = true) == true
        }
    fun roleTrick(node: XmlNode): Boolean =
        node.childrenNamed("Role").any {
            it.attr("value")?.contains("trick", ignoreCase = true) ==
                true
        }
    return propertyTrick(set) || propertyTrick(rep) ||
        roleTrick(set) || roleTrick(rep)
}

/** Vídeo/áudio pelo contentType, mimeType ou codec; resto é ignorado. */
private fun classifySet(set: XmlNode): DashTrackKind? {
    when (set.attr("contentType")?.trim()?.lowercase(Locale.ROOT)) {
        "video" -> return DashTrackKind.VIDEO
        "audio" -> return DashTrackKind.AUDIO
        "text", "application" -> return null
    }
    val mime = set.attr("mimeType")?.trim()?.lowercase(Locale.ROOT)
        ?: set.childrenNamed("Representation")
            .firstNotNullOfOrNull { it.attr("mimeType") }
            ?.trim()?.lowercase(Locale.ROOT)
    when {
        mime == null -> Unit
        mime.startsWith("video/") -> return DashTrackKind.VIDEO
        mime.startsWith("audio/") -> return DashTrackKind.AUDIO
        mime.startsWith("text/") || mime.startsWith("application/") -> {
            // application/mp4 sem contentType: decide pelo codec.
            if (mime != "application/mp4") return null
        }
    }
    val codecs = set.attr("codecs")
        ?: set.childrenNamed("Representation")
            .firstNotNullOfOrNull { it.attr("codecs") }
    val first = codecs?.split(',')?.firstOrNull()?.trim()
        ?.lowercase(Locale.ROOT) ?: return null
    return when {
        first.startsWith("avc") || first.startsWith("hev") ||
            first.startsWith("hvc") || first.startsWith("vp") ||
            first.startsWith("av01") -> DashTrackKind.VIDEO
        first.startsWith("mp4a") || first.startsWith("opus") ||
            first.startsWith("ac-3") || first.startsWith("ec-3") ->
            DashTrackKind.AUDIO
        else -> null
    }
}

/** BaseURL do nível (o primeiro; failover não é usado), resolvido. */
private fun resolveBaseUrl(node: XmlNode, parentBase: String): String {
    // trim também de NBSP (&nbsp; vazado pelo gerador): ele não é
    // whitespace p/ o trim comum e quebraria a resolução da URL.
    val declared = node.childrenNamed("BaseURL")
        .firstOrNull()?.text
        ?.trim { it.isWhitespace() || it == '\u00A0' }
        ?.takeIf { it.isNotBlank() }
        ?: return parentBase
    return resolveDashUrl(declared, parentBase)
}

private fun resolveDashUrl(ref: String, baseUrl: String): String {
    val trimmed = ref.trim { it.isWhitespace() || it == '\u00A0' }
    if (trimmed.isEmpty()) throw dashInvalid("endereço vazio no manifesto")
    val encoded = trimmed.replace(" ", "%20").replace("\u00A0", "%20")
    val resolved = try {
        URI(baseUrl).resolve(encoded).toString()
    } catch (_: Exception) {
        throw dashInvalid("endereço inválido no manifesto")
    }
    val noFragment = resolved.substringBefore('#')
    if (!isHttpUrl(noFragment)) {
        throw dashInvalid("endereço fora de http/https no manifesto")
    }
    val authority = noFragment.substringAfter("://")
        .substringBefore('/').substringBefore('?')
    if ('@' in authority) {
        throw dashInvalid("endereço com credencial embutida no manifesto")
    }
    // Downgrade de conteúdo: manifesto/base https apontando pedaço
    // http (mesmo cross-host) desceria o vídeo p/ texto claro —
    // recusado, como o README já prometia ("sem downgrade
    // https→http"). Manifesto http continua podendo usar http.
    if (baseUrl.startsWith("https://", ignoreCase = true) &&
        noFragment.startsWith("http://", ignoreCase = true)
    ) {
        throw DashException(
            DashErrorKind.INVALID,
            "Este manifesto DASH seguro (https) aponta os pedaços " +
                "para um endereço sem segurança (http), e o FluxDL " +
                "não baixa o conteúdo rebaixado. Tente outro link " +
                "do mesmo vídeo."
        )
    }
    return noFragment
}

/** Informação de segmentos de um nível (template, lista ou base). */
private sealed interface DashSegmentInfo {
    data class Template(val node: XmlNode) : DashSegmentInfo
    data class ListInfo(val node: XmlNode) : DashSegmentInfo
    data class Base(val node: XmlNode) : DashSegmentInfo
}

private fun segmentInfoOf(node: XmlNode): DashSegmentInfo? = when {
    node.firstChild("SegmentTemplate") != null ->
        DashSegmentInfo.Template(node.firstChild("SegmentTemplate")!!)
    node.firstChild("SegmentList") != null ->
        DashSegmentInfo.ListInfo(node.firstChild("SegmentList")!!)
    node.firstChild("SegmentBase") != null ->
        DashSegmentInfo.Base(node.firstChild("SegmentBase")!!)
    else -> null
}

/**
 * Pedaços de uma trilha construída — ou só validados
 * ([segments] vazio, contagem/duração reais) quando a
 * representação está além do teto de qualidades e só precisa
 * provar que é válida p/ contar como cortada.
 */
private class DashTrackParts(
    val init: HlsInitSegment?,
    val segments: List<DashSegment>,
    val segmentCount: Long,
    val calculatedDurationSeconds: Double
)

private fun buildTrack(
    kind: DashTrackKind,
    set: XmlNode,
    rep: XmlNode,
    periodBase: String,
    periodSegmentInfo: DashSegmentInfo?,
    periodDuration: Double?,
    manifestUrl: String,
    budget: DashSegmentBudget
): DashTrack = budget.track {
    buildTrackInner(
        kind, set, rep, periodBase, periodSegmentInfo,
        periodDuration, manifestUrl, budget, validateOnly = false
    )
}

/**
 * A representação construiria uma trilha válida? Mesma
 * validação de [buildTrack], sem materializar pedaços nem
 * cobrar o orçamento global (nem contar corte): é o que separa
 * "qualidade menor cortada pelo teto" de "representação
 * quebrada" além do teto de qualidades.
 */
private fun isValidTrack(
    kind: DashTrackKind,
    set: XmlNode,
    rep: XmlNode,
    periodBase: String,
    periodSegmentInfo: DashSegmentInfo?,
    periodDuration: Double?,
    manifestUrl: String,
    budget: DashSegmentBudget
): Boolean = try {
    buildTrackInner(
        kind, set, rep, periodBase, periodSegmentInfo,
        periodDuration, manifestUrl, budget, validateOnly = true
    )
    true
} catch (_: DashException) {
    false
}

private fun buildTrackInner(
    kind: DashTrackKind,
    set: XmlNode,
    rep: XmlNode,
    periodBase: String,
    periodSegmentInfo: DashSegmentInfo?,
    periodDuration: Double?,
    manifestUrl: String,
    budget: DashSegmentBudget,
    validateOnly: Boolean
): DashTrack {
    val mime = (rep.attr("mimeType") ?: set.attr("mimeType"))
        ?.trim()?.lowercase(Locale.ROOT)
    // Allowlist por tipo: application/mp4 vale p/ os dois, mas
    // audio/mp4 num conjunto de vídeo (ou video/mp4 num de áudio)
    // é representação rotulada errado — inválida, não uma
    // qualidade oferecida com o tipo trocado, nem "cortada pelo
    // limite"/descartada nas contas da folha.
    val allowedMimes = when (kind) {
        DashTrackKind.VIDEO -> setOf("video/mp4", "application/mp4")
        DashTrackKind.AUDIO -> setOf("audio/mp4", "application/mp4")
    }
    if (mime != null && mime !in allowedMimes) {
        if (mime == "video/mp4" || mime == "audio/mp4") {
            throw dashInvalid(
                "formato declarado não bate com o tipo da trilha"
            )
        }
        throw DashException(
            DashErrorKind.UNSUPPORTED,
            "Este vídeo DASH usa um formato de trilha que o FluxDL " +
                "não baixa (só MP4; WebM/VP9, por exemplo, é " +
                "recusado, não entregue em dois arquivos). Tente " +
                "outro link do mesmo vídeo."
        )
    }
    val setBase = resolveBaseUrl(set, periodBase)
    val repBase = resolveBaseUrl(rep, setBase)
    // O nível mais específico com informação de segmentos manda.
    val info = segmentInfoOf(rep) ?: segmentInfoOf(set)
        ?: periodSegmentInfo
    val bandwidth = bandwidthOf(rep)
    val language = languageOf(set, rep)
    val codecs = (rep.attr("codecs") ?: set.attr("codecs"))
        ?.trim()?.takeIf { it.isNotBlank() }
    val hasMuxedAudio = kind == DashTrackKind.VIDEO &&
        hasMuxedAudioCodecs(codecs)
    val common = { parts: DashTrackParts ->
        if (parts.segmentCount <= 0) {
            throw dashInvalid("trilha sem pedaços declarados")
        }
        if (parts.segmentCount > DASH_MAX_SEGMENTS_PER_TRACK) {
            throw dashTooLarge("pedaços demais numa trilha")
        }
        // Teto de duração no total CALCULADO (timeline/lista), não
        // só no declarado: timeline sem duração declarada somando
        // 10^12 s era aceita antes.
        val calculatedDuration = parts.calculatedDurationSeconds
        if (!calculatedDuration.isFinite() ||
            calculatedDuration > DASH_MAX_DURATION_SECONDS
        ) {
            throw dashTooLarge("duração calculada grande demais")
        }
        DashTrack(
            kind = kind,
            representationId = rep.attr("id")?.trim()
                ?.takeIf { it.isNotBlank() },
            codecs = codecs,
            mimeType = mime,
            bandwidthBps = bandwidth,
            width = rep.attr("width")?.trim()?.toIntOrNull()
                ?.takeIf { it in 1..16_384 },
            height = rep.attr("height")?.trim()?.toIntOrNull()
                ?.takeIf { it in 1..16_384 },
            language = language,
            hasMuxedAudio = hasMuxedAudio,
            init = parts.init,
            segments = parts.segments,
            totalDurationSeconds = periodDuration
                ?: calculatedDuration
        )
    }
    return when (info) {
        is DashSegmentInfo.Template -> common(
            buildFromTemplate(
                info.node, rep, repBase, bandwidth, periodDuration,
                budget, validateOnly
            )
        )
        is DashSegmentInfo.ListInfo -> common(
            buildFromList(
                info.node, repBase, manifestUrl, budget, validateOnly
            )
        )
        is DashSegmentInfo.Base -> {
            val initNode = info.node.firstChild("Initialization")
            if (initNode?.attr("sourceURL")?.isNotBlank() == true) {
                throw DashException(
                    DashErrorKind.UNSUPPORTED,
                    "Este vídeo DASH separa a inicialização de um " +
                        "arquivo único (SegmentBase) de um jeito que o " +
                        "FluxDL ainda não monta. Tente outro link."
                )
            }
            // Arquivo único completo (init+segmentos dentro dele):
            // baixa inteiro como um pedaço só, sem init separado.
            // Valida o endereço ANTES de cobrar (cobrar e falhar
            // envenenava o orçamento das próximas qualidades).
            val segment = singleFileSegment(
                repBase, manifestUrl, periodDuration
            )
            if (!validateOnly) budget.charge(1)
            common(
                DashTrackParts(
                    init = null,
                    segments = if (validateOnly) {
                        emptyList()
                    } else {
                        listOf(segment)
                    },
                    segmentCount = 1,
                    calculatedDurationSeconds = segment.durationSeconds
                )
            )
        }
        null -> {
            val segment = singleFileSegment(
                repBase, manifestUrl, periodDuration
            )
            if (!validateOnly) budget.charge(1)
            common(
                DashTrackParts(
                    init = null,
                    segments = if (validateOnly) {
                        emptyList()
                    } else {
                        listOf(segment)
                    },
                    segmentCount = 1,
                    calculatedDurationSeconds = segment.durationSeconds
                )
            )
        }
    }
}

private fun singleFileSegment(
    repBase: String,
    manifestUrl: String,
    periodDuration: Double?
): DashSegment {
    if (repBase == manifestUrl || repBase.endsWith("/")) {
        throw dashInvalid("trilha sem endereço do arquivo")
    }
    return DashSegment(repBase, periodDuration ?: 0.0)
}

private fun longAttr(
    node: XmlNode,
    name: String,
    default: Long? = null
): Long? {
    val raw = node.attr(name)?.trim() ?: return default
    return raw.toLongOrNull() ?: throw dashInvalid("número inválido no manifesto")
}

/** Soma/multiplicação checadas: overflow vira recusa, nunca $Time$ negativo. */
private fun checkedAdd(a: Long, b: Long): Long = try {
    Math.addExact(a, b)
} catch (_: ArithmeticException) {
    throw dashInvalid("tempo de pedaço grande demais no manifesto")
}

private fun checkedMul(a: Long, b: Long): Long = try {
    Math.multiplyExact(a, b)
} catch (_: ArithmeticException) {
    throw dashInvalid("tempo de pedaço grande demais no manifesto")
}

private fun checkedSub(a: Long, b: Long): Long = try {
    Math.subtractExact(a, b)
} catch (_: ArithmeticException) {
    throw dashInvalid("tempo de pedaço grande demais no manifesto")
}

private fun buildFromTemplate(
    template: XmlNode,
    rep: XmlNode,
    repBase: String,
    bandwidthBps: Long,
    periodDuration: Double?,
    budget: DashSegmentBudget,
    validateOnly: Boolean
): DashTrackParts {
    val media = template.attr("media")?.trim()?.takeIf { it.isNotBlank() }
        ?: throw dashInvalid("modelo de pedaços sem endereço")
    val timescale = longAttr(template, "timescale", 1L)!!
    if (timescale !in 1..DASH_MAX_TIMESCALE) {
        throw dashInvalid("escala de tempo inválida no manifesto")
    }
    val startNumber = longAttr(template, "startNumber", 1L)!!
    if (startNumber !in 0..1_000_000_000L) {
        throw dashInvalid("número inicial de pedaço inválido")
    }
    val presentationTimeOffset =
        longAttr(template, "presentationTimeOffset", 0L)!!
    if (presentationTimeOffset < 0) {
        throw dashInvalid("deslocamento de tempo inválido")
    }
    // Um pedaço sozinho não pode durar mais que o teto do vídeo:
    // d/duration gigantes geravam duração calculada de 10^12 s.
    val maxSegmentUnits =
        (DASH_MAX_DURATION_SECONDS * timescale).toLong()
    fun checkSegmentUnits(units: Long) {
        if (units <= 0) throw dashInvalid("duração de pedaço inválida")
        if (units > maxSegmentUnits) {
            throw dashTooLarge("duração de pedaço grande demais")
        }
    }
    val representationId = rep.attr("id")?.trim().orEmpty()
    val initTemplate = template.attr("initialization")?.trim()
        ?.takeIf { it.isNotBlank() }
    val init = initTemplate?.let { raw ->
        val resolved = substituteTemplate(
            raw, representationId, bandwidthBps,
            number = null, time = null
        )
        HlsInitSegment(resolveDashUrl(resolved, repBase))
    }

    // Fase 1 — plano: corridas (início, quantidade, duração) com
    // toda a validação de overflow/duração/contagem, SEM criar
    // segmento nenhum. Fase 2 cobra o orçamento global e só então
    // materializa as URLs.
    data class Run(val start: Long, val count: Long, val units: Long)
    val runs = mutableListOf<Run>()
    var totalCount = 0L
    var totalUnits = 0L
    fun addRun(start: Long, count: Long, units: Long) {
        if (count < 0) throw dashInvalid("quantidade de pedaços inválida")
        if (count == 0L) return
        totalCount = checkedAdd(totalCount, count)
        if (totalCount > DASH_MAX_SEGMENTS_PER_TRACK) {
            throw dashTooLarge("pedaços demais numa trilha")
        }
        totalUnits = checkedAdd(totalUnits, checkedMul(count, units))
        if (totalUnits.toDouble() / timescale >
            DASH_MAX_DURATION_SECONDS
        ) {
            throw dashTooLarge("duração calculada grande demais")
        }
        // Fim da corrida sem overflow e apresentação dentro do
        // teto: t gigante perto de Long.MAX não vira $Time$
        // negativo, e PTO gigante não joga a apresentação para
        // -10^12 s. t em epoch (ex.: 1,7×10^9) só passa se o
        // presentationTimeOffset compensar e trouxer a
        // apresentação p/ dentro do teto de duração; epoch sem
        // PTO correspondente é recusado como duração grande
        // demais, igual a qualquer t além do teto.
        val end = checkedAdd(start, checkedMul(count, units))
        val presentationEnd =
            checkedSub(end, presentationTimeOffset)
        if (presentationEnd.toDouble() / timescale >
            DASH_MAX_DURATION_SECONDS
        ) {
            throw dashTooLarge("duração calculada grande demais")
        }
        val presentationStart =
            checkedSub(start, presentationTimeOffset)
        if (presentationStart.toDouble() / timescale <
            -DASH_MAX_DURATION_SECONDS
        ) {
            throw dashInvalid("deslocamento de tempo inválido")
        }
        runs += Run(start, count, units)
    }

    val timeline = template.firstChild("SegmentTimeline")
    if (timeline != null) {
        val entries = timeline.childrenNamed("S")
        if (entries.isEmpty()) throw dashInvalid("linha do tempo vazia")
        var previousEnd: Long? = null
        for ((entryIndex, entry) in entries.withIndex()) {
            val d = longAttr(entry, "d")
                ?: throw dashInvalid("pedaço sem duração na linha do tempo")
            checkSegmentUnits(d)
            val r = longAttr(entry, "r", 0L)!!
            if (r < -1) throw dashInvalid("repetição de pedaço inválida")
            val t = longAttr(entry, "t")
            if (t != null && t < 0) {
                throw dashInvalid("tempo de pedaço inválido")
            }
            val start = t ?: previousEnd ?: presentationTimeOffset
            if (previousEnd != null && start < previousEnd) {
                throw dashInvalid("pedaços sobrepostos na linha do tempo")
            }
            val count: Long = if (r >= 0) {
                // r gigante: r+1 transbordaria p/ negativo antes
                // do teto; o teto vem primeiro.
                if (r >= DASH_MAX_SEGMENTS_PER_TRACK) {
                    throw dashTooLarge("pedaços demais numa trilha")
                }
                r + 1
            } else {
                // r=-1 repete até o próximo S ou até o fim do
                // período. Próximo S sem t não tem início
                // definido (o fim aberto só fecha no fim do
                // período) — gerar além da duração era o bug.
                val next = entries.getOrNull(entryIndex + 1)
                val nextT = next?.let { longAttr(it, "t") }
                if (next != null && nextT == null) {
                    throw dashInvalid(
                        "repetição aberta seguida de pedaço sem tempo"
                    )
                }
                val end = nextT ?: periodDuration?.let { duration ->
                    checkedAdd(
                        presentationTimeOffset,
                        ceil(duration * timescale).toLong()
                    )
                } ?: throw dashInvalid(
                    "repetição aberta sem duração do vídeo"
                )
                if (end <= start) {
                    0L
                } else {
                    val span = checkedSub(end, start)
                    // ceil(span/d) sem overflow e sem Double gigante.
                    val whole = span / d
                    val rest = if (span % d == 0L) 0L else 1L
                    checkedAdd(whole, rest)
                }
            }
            addRun(start, count, d)
            previousEnd = checkedAdd(start, checkedMul(count, d))
        }
    } else {
        val duration = longAttr(template, "duration")
            ?: throw dashInvalid("modelo de pedaços sem duração")
        checkSegmentUnits(duration)
        val total = periodDuration
            ?: throw dashInvalid("manifesto sem duração do vídeo")
        val count = ceil(total * timescale / duration).toLong()
        if (count <= 0) throw dashInvalid("nenhum pedaço calculado")
        addRun(presentationTimeOffset, count, duration)
    }
    if (totalCount == 0L) {
        throw dashInvalid("nenhum pedaço calculado")
    }
    // Sem initialization os pedaços fMP4 (moof solto) não tocam
    // sozinhos: recusar ANTES de baixar, com explicação, em vez de
    // aceitar e falhar em retry na montagem sem dizer por quê.
    // (Depois do plano: tetos/overflow continuam tendo prioridade
    // de erro p/ manifesto hostil.)
    if (init == null) {
        throw DashException(
            DashErrorKind.UNSUPPORTED,
            "Este vídeo DASH não declara a inicialização das " +
                "trilhas (initialization), então os pedaços não " +
                "formam um arquivo tocável e o FluxDL não baixa " +
                "esse formato. Tente outro link do mesmo vídeo."
        )
    }
    // Valida o endereço do primeiro pedaço ANTES de cobrar: as
    // variáveis que mudam por pedaço ($Number$/$Time$) só
    // produzem dígitos, então downgrade https→http, credencial
    // embutida, variável desconhecida e id/bandwidth ausentes
    // aparecem já no primeiro — representação inválida grande
    // não cobra (e não conta como cortada) em vez de envenenar
    // o orçamento das válidas seguintes. A devolução
    // transacional do orçamento cobre qualquer falha restante
    // na expansão.
    resolveDashUrl(
        substituteTemplate(
            media, representationId, bandwidthBps,
            startNumber, runs.first().start
        ),
        repBase
    )
    val calculatedDuration = totalUnits.toDouble() / timescale
    if (validateOnly) {
        return DashTrackParts(
            init, emptyList(), totalCount, calculatedDuration
        )
    }
    // Fase 2 — cobra o teto global ANTES de materializar e expande.
    budget.charge(totalCount)
    val segments = ArrayList<DashSegment>(totalCount.toInt())
    var index = 0L
    for (run in runs) {
        var k = 0L
        while (k < run.count) {
            val time = checkedAdd(
                run.start, checkedMul(k, run.units)
            )
            val ref = substituteTemplate(
                media, representationId, bandwidthBps,
                startNumber + index, time
            )
            segments += DashSegment(
                url = resolveDashUrl(ref, repBase),
                durationSeconds = run.units.toDouble() / timescale
            )
            index++
            k++
        }
    }
    return DashTrackParts(
        init, segments, totalCount, calculatedDuration
    )
}

/**
 * Substituição de variáveis do SegmentTemplate: $RepresentationID$,
 * $Number$/$Number%05d$, $Time$, $Bandwidth$ e $$ (cifrão literal).
 * Variável desconhecida ou $Number$/$Time$ na inicialização é
 * recusa — endereço chutado baixaria o pedaço errado.
 */
private fun substituteTemplate(
    template: String,
    representationId: String,
    bandwidthBps: Long,
    number: Long?,
    time: Long?
): String {
    val out = StringBuilder(template.length)
    var i = 0
    while (i < template.length) {
        val c = template[i]
        if (c != '$') {
            out.append(c)
            i++
            continue
        }
        val end = template.indexOf('$', i + 1)
        if (end < 0) throw dashInvalid("variável incompleta no endereço")
        val token = template.substring(i + 1, end)
        when {
            token.isEmpty() -> out.append('$')
            token == "RepresentationID" -> {
                if (representationId.isEmpty()) {
                    throw dashInvalid("qualidade sem identificador")
                }
                out.append(representationId)
            }
            token == "Bandwidth" -> {
                // Sem bandwidth válido o endereço viraria s-0-... em
                // silêncio e baixaria o pedaço errado/404 em retry:
                // recusa com explicação, como RepresentationID vazio.
                if (bandwidthBps <= 0) {
                    throw dashInvalid(
                        "qualidade sem bitrate p/ montar o endereço"
                    )
                }
                out.append(bandwidthBps)
            }
            token == "Number" || token.startsWith("Number%") -> {
                val value = number
                    ?: throw dashInvalid("número de pedaço na inicialização")
                out.append(formatTemplateNumber(value, token))
            }
            token == "Time" || token.startsWith("Time%") -> {
                val value = time
                    ?: throw dashInvalid("tempo de pedaço na inicialização")
                out.append(formatTemplateNumber(value, token))
            }
            else -> throw dashInvalid("variável desconhecida no endereço")
        }
        i = end + 1
    }
    return out.toString()
}

private fun formatTemplateNumber(value: Long, token: String): String {
    val percent = token.indexOf('%')
    if (percent < 0) return value.toString()
    // Só o formato do DASH: %0Nd (zero + largura + d).
    val format = token.substring(percent + 1)
    val width = format.removePrefix("0").removeSuffix("d")
        .toIntOrNull()
    if (!format.startsWith("0") || !format.endsWith("d") ||
        width == null || width !in 1..18
    ) {
        throw dashInvalid("formato de número inválido no endereço")
    }
    return value.toString().padStart(width, '0')
}

private fun parseByteRangeSpec(spec: String?): HlsByteRange? {
    val raw = spec?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val parts = raw.split('-')
    if (parts.size != 2) throw dashInvalid("trecho de arquivo inválido")
    val start = parts[0].trim().toLongOrNull()?.takeIf { it >= 0 }
        ?: throw dashInvalid("trecho de arquivo inválido")
    val end = parts[1].trim().toLongOrNull()?.takeIf { it >= start }
        ?: throw dashInvalid("trecho de arquivo inválido")
    // end=Long.MAX: end-start+1 transbordaria p/ negativo.
    if (end == Long.MAX_VALUE) {
        throw dashInvalid("trecho de arquivo grande demais")
    }
    val range = HlsByteRange(length = end - start + 1, offset = start)
    if (!hlsByteRangeSane(range)) {
        throw dashInvalid("trecho de arquivo grande demais")
    }
    return range
}

private fun buildFromList(
    list: XmlNode,
    repBase: String,
    manifestUrl: String,
    budget: DashSegmentBudget,
    validateOnly: Boolean
): DashTrackParts {
    val timescale = longAttr(list, "timescale", 1L)!!
    if (timescale !in 1..DASH_MAX_TIMESCALE) {
        throw dashInvalid("escala de tempo inválida no manifesto")
    }
    val durationUnits = longAttr(list, "duration", 0L)!!
    if (durationUnits < 0) throw dashInvalid("duração de pedaço inválida")
    if (durationUnits.toDouble() / timescale >
        DASH_MAX_DURATION_SECONDS
    ) {
        throw dashTooLarge("duração de pedaço grande demais")
    }
    val segmentDuration = durationUnits.toDouble() / timescale
    val initNode = list.firstChild("Initialization")
    val init = initNode?.let { node ->
        val source = node.attr("sourceURL")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: throw dashInvalid("inicialização sem endereço")
        HlsInitSegment(
            url = resolveDashUrl(source, repBase),
            byteRange = parseByteRangeSpec(node.attr("range"))
        )
    }
    val urls = list.childrenNamed("SegmentURL")
    if (urls.isEmpty()) throw dashInvalid("lista de pedaços vazia")
    if (urls.size > DASH_MAX_SEGMENTS_PER_TRACK) {
        throw dashTooLarge("pedaços demais numa trilha")
    }
    // Duração calculada da lista também tem teto (não só a
    // declarada): 20 mil pedaços de 1 dia não passam.
    if (segmentDuration * urls.size > DASH_MAX_DURATION_SECONDS) {
        throw dashTooLarge("duração calculada grande demais")
    }
    // Idem template: lista fMP4 sem Initialization não toca.
    if (init == null) {
        throw DashException(
            DashErrorKind.UNSUPPORTED,
            "Este vídeo DASH não declara a inicialização das " +
                "trilhas (Initialization), então os pedaços não " +
                "formam um arquivo tocável e o FluxDL não baixa " +
                "esse formato. Tente outro link do mesmo vídeo."
        )
    }
    // Resolve/valida TODAS as entradas antes de cobrar: lista
    // grande com um pedaço http (downgrade) no meio cobrava o
    // orçamento inteiro e falhava sem devolver, envenenando as
    // qualidades válidas seguintes. As entradas já existem como
    // nós do XML (teto de nós do parser), então validar é
    // proporcional ao manifesto, não uma expansão nova.
    val resolved = urls.map { node ->
        val media = node.attr("media")?.trim()?.takeIf { it.isNotBlank() }
        val range = parseByteRangeSpec(node.attr("mediaRange"))
        val url = when {
            media != null -> resolveDashUrl(media, repBase)
            range != null -> {
                // Só mediaRange: o arquivo é o BaseURL em cascata.
                // Sem BaseURL ele é o próprio manifesto (ou uma
                // pasta) — baixar trechos do .mpd como se fossem
                // vídeo é lixo silencioso; recusa antes de baixar,
                // como o arquivo único (singleFileSegment).
                if (repBase == manifestUrl || repBase.endsWith("/")) {
                    throw dashInvalid(
                        "pedaço só com trecho (mediaRange) sem " +
                            "endereço do arquivo (BaseURL)"
                    )
                }
                repBase
            }
            else -> throw dashInvalid("pedaço sem endereço na lista")
        }
        url to range
    }
    val calculatedDuration = segmentDuration * urls.size
    if (validateOnly) {
        return DashTrackParts(
            init, emptyList(), urls.size.toLong(), calculatedDuration
        )
    }
    budget.charge(urls.size.toLong())
    val segments = resolved.map { (url, range) ->
        DashSegment(url, segmentDuration, range)
    }
    return DashTrackParts(
        init, segments, urls.size.toLong(), calculatedDuration
    )
}

/**
 * Duração ISO 8601 do MPD (PT1H2M3.5S, P1DT2H, PT90S). Null quando
 * ilegível — quem precisa da duração recusa com explicação, quem
 * não precisa segue sem estimativa inventada.
 */
internal fun parseIso8601Duration(raw: String): Double? {
    val text = raw.trim()
    val match = ISO8601_DURATION_REGEX.matchEntire(text) ?: return null
    val days = match.groupValues[1].toDoubleOrNull() ?: 0.0
    val hours = match.groupValues[2].toDoubleOrNull() ?: 0.0
    val minutes = match.groupValues[3].toDoubleOrNull() ?: 0.0
    val seconds = match.groupValues[4].toDoubleOrNull() ?: 0.0
    val total = days * 86_400 + hours * 3_600 + minutes * 60 + seconds
    return total.takeIf { it.isFinite() && it > 0 }
}
