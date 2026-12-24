package com.deividpapps.fluxdl.data

import java.util.Locale

/**
 * Coletor de página (website grabber): regras puras, testadas em JVM.
 * Só classifica o que a página JÁ expõe (links/mídia do DOM ou do HTML
 * buscado por ação explícita) — nada aqui baixa, fura login/paywall/
 * DRM nem lê cookie. Quem chama injeta a decisão do bloqueador
 * ([shouldExcludeSniffCandidate]) e só baixa após o toque do usuário,
 * pela fila existente.
 *
 * Prévia honesta: nome/host/tipo vêm da URL sem query/token/userinfo;
 * tamanho só quando a fonte conhece de verdade (vídeo detectado com
 * Content-Length), senão null = "tamanho desconhecido" na tela.
 */

enum class GrabberKind { IMAGE, VIDEO, AUDIO, DOCUMENT, ARCHIVE, OTHER }

/** Candidato cru de uma fonte (DOM, HTML colado, sniff, vídeo). */
data class GrabberCandidate(
    /** URL absoluta ou relativa à página. */
    val rawUrl: String,
    /** Texto do link/alt/título (rótulo, nunca URL). */
    val label: String = "",
    val mimeType: String? = null,
    /** Só quando conhecido de verdade; null = desconhecido. */
    val sizeBytes: Long? = null,
    /** Nome do atributo download, quando a página declara. */
    val downloadName: String? = null,
    /** Sinal da tag de origem (img/video/audio): inclui mesmo sem
     *  extensão conhecida (CDN sem extensão no caminho). */
    val kindHint: GrabberKind? = null,
    /** Link com atributo download: a página declarou arquivo. */
    val declaredDownload: Boolean = false,
    /** Detectado pela rede/vídeos da página (sniff): prioridade
     *  máxima nos tetos — mídia detectada nunca some atrás de
     *  mil links comuns. */
    val detected: Boolean = false
)

data class GrabberItem(
    /** URL real que baixa (pode ter token: nunca vai pra rótulo/log). */
    val url: String,
    val dedupeKey: String,
    val kind: GrabberKind,
    val extension: String?,
    /** Nome seguro pra tela: sem query, token ou userinfo. */
    val displayName: String,
    val host: String,
    val sizeBytes: Long?,
    /** Já é um download da lista única (mesma chave de dedupe). */
    val alreadyExists: Boolean
)

data class GrabberResult(
    val items: List<GrabberItem>,
    /** true quando teto de scan ou de itens cortou o restante. */
    val truncated: Boolean,
    /** Candidatos examinados (até o teto de scan). */
    val scannedCount: Int,
    val duplicatesRemoved: Int,
    /** Fora por anúncio/tracker/popunder ou esquema não-http(s). */
    val excludedCount: Int
)

/** Tetos declarados na tela: lista gigante não trava a folha nem a fila. */
const val MAX_GRABBER_ITEMS = 200
const val MAX_GRABBER_SCAN = 1_000

private val GRABBER_IMAGE_EXTENSIONS = setOf(
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "ico", "heic",
    "heif", "avif", "tif", "tiff"
)
private val GRABBER_VIDEO_EXTENSIONS = setOf(
    "mp4", "webm", "mov", "m4v", "mkv", "avi", "3gp", "wmv", "flv",
    "ogv", "m3u8", "mpd"
)
private val GRABBER_AUDIO_EXTENSIONS = setOf(
    "mp3", "m4a", "ogg", "oga", "wav", "flac", "opus", "aac", "wma"
)
private val GRABBER_DOCUMENT_EXTENSIONS = setOf(
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods",
    "odp", "txt", "csv", "md", "epub", "mobi", "rtf", "srt", "vtt"
)
private val GRABBER_ARCHIVE_EXTENSIONS = setOf(
    "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso",
    "img", "dmg"
)
private val GRABBER_OTHER_EXTENSIONS = setOf(
    "apk", "xapk", "apks", "exe", "msi", "deb", "rpm", "bin", "torrent"
)

/** Segmento solto de streaming nunca é arquivo coletável. */
private val GRABBER_SEGMENT_EXTENSIONS = setOf("ts", "m4s")

/** Extensão de página: type de imagem num <a> pra página não vira
 *  imagem (mime de tag <a> é dica, não prova). Só a[download]
 *  declarado salva uma página como arquivo. */
private val GRABBER_PAGE_EXTENSIONS = setOf(
    "html", "htm", "xhtml", "php", "asp", "aspx", "jsp", "do"
)

/**
 * Classifica por mime (manda quando presente) e extensão. Null =
 * não é arquivo coletável (página comum, segmento, esquema fora).
 * [kindHint]/[declaredDownload] só incluem o sem-extensão que a
 * página declarou como mídia/arquivo — link comum pra outra página
 * continua fora.
 */
fun classifyGrabberCandidate(
    url: String,
    mimeType: String? = null,
    kindHint: GrabberKind? = null,
    declaredDownload: Boolean = false
): GrabberKind? {
    if (!isHttpUrl(url)) return null
    val ext = extensionFromUrl(url)
    if (ext in GRABBER_SEGMENT_EXTENSIONS) return null
    if (ext in GRABBER_PAGE_EXTENSIONS && !declaredDownload) {
        return null
    }
    val mime = mimeType?.substringBefore(';')?.trim()
        ?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
    if (mime != null) {
        when {
            mime.startsWith("image/") -> return GrabberKind.IMAGE
            mime.startsWith("video/") -> return GrabberKind.VIDEO
            mime.startsWith("audio/") -> return GrabberKind.AUDIO
            mime == "application/pdf" -> return GrabberKind.DOCUMENT
            mime == "application/zip" ||
                mime == "application/x-zip-compressed" ||
                mime == "application/x-rar-compressed" ||
                mime == "application/vnd.rar" ||
                mime == "application/x-7z-compressed" ->
                return GrabberKind.ARCHIVE
            mime == "application/vnd.apple.mpegurl" ||
                mime == "application/x-mpegurl" ||
                mime == "application/dash+xml" ->
                return GrabberKind.VIDEO
        }
    }
    return when (ext) {
        in GRABBER_IMAGE_EXTENSIONS -> GrabberKind.IMAGE
        in GRABBER_VIDEO_EXTENSIONS -> GrabberKind.VIDEO
        in GRABBER_AUDIO_EXTENSIONS -> GrabberKind.AUDIO
        in GRABBER_DOCUMENT_EXTENSIONS -> GrabberKind.DOCUMENT
        in GRABBER_ARCHIVE_EXTENSIONS -> GrabberKind.ARCHIVE
        in GRABBER_OTHER_EXTENSIONS -> GrabberKind.OTHER
        else -> kindHint ?: if (declaredDownload) GrabberKind.OTHER else null
    }
}

/**
 * Remove userinfo (usuário:senha@) da autoridade: credencial em URL
 * nunca entra na lista, na chave de dedupe, no lote nem no banco.
 * O download vai sem ela (cookie same-host é o caminho declarado).
 */
fun stripUrlUserInfo(url: String): String {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd < 0) return url
    val authorityStart = schemeEnd + 3
    var authorityEnd = url.length
    for (i in authorityStart until url.length) {
        if (url[i] == '/' || url[i] == '?' || url[i] == '#') {
            authorityEnd = i
            break
        }
    }
    val authority = url.substring(authorityStart, authorityEnd)
    val at = authority.lastIndexOf('@')
    if (at < 0) return url
    return url.substring(0, authorityStart) +
        authority.substring(at + 1) + url.substring(authorityEnd)
}

/**
 * Resolve relativo contra a página (inclusive `//host/...`). Só
 * http(s) com host sobrevive; `javascript:`, `data:`, `blob:`,
 * `mailto:` etc. voltam null. Espaço vira %20 (href colado), controle
 * invalida. Userinfo é removido sempre (inclusive herdado da base).
 */
fun resolveGrabberUrl(rawUrl: String, pageUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isISOControl() }) return null
    if (trimmed.startsWith("#")) return null
    val encoded = trimmed.replace(" ", "%20")
    val resolved = when {
        isHttpUrl(encoded) -> encoded
        encoded.startsWith("//") -> {
            val scheme = schemeFromUrl(pageUrl) ?: "https"
            "$scheme:$encoded"
        }
        else -> try {
            java.net.URI(pageUrl).resolve(encoded).toString()
        } catch (_: Exception) {
            null
        }
    } ?: return null
    if (!isHttpUrl(resolved)) return null
    if (hostFromUrl(resolved) == null) return null
    return stripUrlUserInfo(resolved)
}

/**
 * Monta a lista do coletor: resolve, filtra anúncio/popunder (via
 * [isExcluded], mesma decisão do sniff), deduplica pela MESMA chave
 * da captura/importação ([linkDedupeKey] — fragmento e porta padrão
 * fora, query preservada porque pode ser outro arquivo), aplica os
 * tetos e sinaliza já-existente.
 *
 * Prioridade ANTES do corte: detectado pela rede/vídeos > mídia de
 * tag/download declarado > arquivo por extensão/mime > link comum.
 * Mil links de página nunca escondem o vídeo detectado atrás do
 * teto de scan/itens. A entrada já vem limitada de quem chama
 * (DOM/HTML até [MAX_GRABBER_SCAN], sniff/vídeos com tetos
 * próprios); a prioridade examina a entrada inteira e o corte de
 * scan vale sobre a ordem priorizada. Ordem final = descoberta.
 */
fun buildGrabberItems(
    candidates: List<GrabberCandidate>,
    pageUrl: String,
    existingDedupeKeys: Set<String> = emptySet(),
    isExcluded: (String) -> Boolean = { false },
    maxItems: Int = MAX_GRABBER_ITEMS,
    maxScan: Int = MAX_GRABBER_SCAN
): GrabberResult {
    val itemCap = maxItems.coerceAtLeast(0)
    val scanCap = maxScan.coerceAtLeast(0)
    data class Scored(
        val index: Int,
        val candidate: GrabberCandidate,
        val url: String?,
        val kind: GrabberKind?,
        val priority: Int
    )
    val scored = candidates.mapIndexed { index, candidate ->
        val url = resolveGrabberUrl(candidate.rawUrl, pageUrl)
        val kind = url?.let {
            classifyGrabberCandidate(
                it, candidate.mimeType, candidate.kindHint,
                candidate.declaredDownload
            )
        }
        val priority = when {
            candidate.detected -> 0
            candidate.kindHint != null || candidate.declaredDownload -> 1
            kind != null -> 2
            else -> 3
        }
        Scored(index, candidate, url, kind, priority)
    }.sortedWith(compareBy({ it.priority }, { it.index }))
    var truncated = scored.size > scanCap
    val scanned = scored.take(scanCap)
    val byKey = LinkedHashMap<String, Pair<Int, GrabberItem>>()
    var duplicates = 0
    var excluded = 0
    for (entry in scanned) {
        val candidate = entry.candidate
        val url = entry.url
        if (url == null) {
            excluded++
            continue
        }
        if (isExcluded(url)) {
            excluded++
            continue
        }
        val kind = entry.kind
        if (kind == null) {
            excluded++
            continue
        }
        val key = linkDedupeKey(CapturedLinkKind.HTTP, url)
        val existing = byKey[key]
        if (existing != null) {
            duplicates++
            // Repetido enriquece (tamanho conhecido vence o
            // desconhecido) sem duplicar nem mudar a ordem.
            if (existing.second.sizeBytes == null &&
                candidate.sizeBytes != null && candidate.sizeBytes > 0
            ) {
                byKey[key] = existing.first to
                    existing.second.copy(sizeBytes = candidate.sizeBytes)
            }
            continue
        }
        if (byKey.size >= itemCap) {
            truncated = true
            continue
        }
        val host = hostFromUrl(url) ?: continue
        byKey[key] = entry.index to GrabberItem(
            url = url,
            dedupeKey = key,
            kind = kind,
            extension = extensionFromUrl(url),
            displayName = grabberDisplayName(candidate, url, host),
            host = host,
            sizeBytes = candidate.sizeBytes?.takeIf { it > 0 },
            alreadyExists = key in existingDedupeKeys ||
                ("sha256:" + sha256Hex(key)) in existingDedupeKeys
        )
    }
    return GrabberResult(
        items = byKey.values.sortedBy { it.first }.map { it.second },
        truncated = truncated,
        scannedCount = scanned.size,
        duplicatesRemoved = duplicates,
        excludedCount = excluded
    )
}

/**
 * Nome de exibição sem segredo: atributo download saneado, senão o
 * nome do caminho (sem query), senão o texto do link, senão o host.
 * Texto de terceiro passa por [cleanLabelText] (bidi/controle fora).
 */
fun grabberDisplayName(
    candidate: GrabberCandidate,
    url: String,
    host: String
): String {
    val declared = candidate.downloadName
        ?.let { cleanLabelText(it).trim() }
        ?.takeIf { it.isNotBlank() }
    if (declared != null) return declared.take(120)
    val fromUrl = cleanLabelText(fileNameFromUrl(url)).trim()
    if (fromUrl.isNotBlank() && fromUrl != "download") {
        return fromUrl.take(120)
    }
    val label = cleanLabelText(candidate.label).trim()
    if (label.isNotBlank()) return label.take(120)
    return host
}

/** Filtro/busca da folha: tipo + texto (nome/host/extensão, sem acento). */
fun filterGrabberItems(
    items: List<GrabberItem>,
    kind: GrabberKind?,
    query: String
): List<GrabberItem> {
    val needle = normalizeTorrentSearch(query.trim())
    return items.filter { item ->
        (kind == null || item.kind == kind) &&
            (needle.isEmpty() ||
                needle in normalizeTorrentSearch(item.displayName) ||
                needle in normalizeTorrentSearch(item.host) ||
                needle == item.extension)
    }
}

/** Contagem por tipo (chips da folha), só tipos presentes. */
fun grabberKindCounts(
    items: List<GrabberItem>
): Map<GrabberKind, Int> =
    items.groupingBy { it.kind }.eachCount()

/**
 * Seleção em lote: tudo/nenhum/por tipo sobre a lista VISÍVEL
 * (filtrada) — selecionar "tudo" com busca ativa não marca o que o
 * usuário não está vendo. Já-existente nunca entra na seleção de
 * baixar (baixar de novo é decisão item a item fora do lote).
 */
fun grabberSelectAll(visible: List<GrabberItem>): Set<String> =
    visible.filterNot { it.alreadyExists }.mapTo(HashSet()) { it.dedupeKey }

/**
 * Alterna a seleção de um tipo sobre a lista VISÍVEL: se todos os
 * selecionáveis do tipo já estão marcados, desmarca; senão marca.
 * É ação explícita de seleção — o chip de tipo só filtra.
 */
fun grabberToggleKind(
    current: Set<String>,
    visible: List<GrabberItem>,
    kind: GrabberKind
): Set<String> {
    val keys = visible
        .filter { it.kind == kind && !it.alreadyExists }
        .map { it.dedupeKey }
    return if (keys.isNotEmpty() && keys.all { it in current }) {
        current - keys.toSet()
    } else {
        current + keys
    }
}

/**
 * Script de varredura do coletor (evaluateJavascript, sem
 * JavascriptInterface): roda SÓ quando o usuário abre o coletor.
 * Retorna strings "G|url|tipo|mime|rotulo|nomeDownload|flags" com
 * cada campo encodeURIComponent ('|' e quebra na URL/rótulo nunca
 * quebram os campos; flags 'D' = a[download] declarado, com ou sem
 * nome). Baldes por fonte com prioridade vídeo/áudio > download
 * declarado > imagem > link comum: mil links não escondem a mídia
 * atrás do teto. Atravessa shadow DOM aberto e iframe same-origin
 * (mesmo desenho do sniff); baseURI já respeita <base href>.
 *
 * URL vai ÍNTEGRA (assinada de CDN passa fácil de 300 chars; cortar
 * quebra a assinatura): o corte de 300 vale só pra rótulo/nome/mime.
 * O teto de tamanho é do PAYLOAD inteiro, aplicado na emissão em
 * ordem de prioridade ([GRABBER_SCAN_BUDGET_CHARS] < teto do parser
 * [MAX_GRABBER_JSON_CHARS]): entrada que não cabe fica de fora
 * INTEIRA, nunca cortada no meio. Qualquer corte (balde cheio —
 * mesmo que o dedupe depois coubesse —, raízes/elementos demais,
 * teto de itens ou de payload) marca a sentinela final "T|1": a
 * folha declara truncado, nunca lista vazia/curta silenciosa.
 */
const val GRABBER_SCAN_BUDGET_CHARS = 950_000

const val GRABBER_SCAN_SCRIPT = """(function(){try{
var MAX=1000;var BUDGET=950000;var truncated=false;
var buckets={VIDEO:[],AUDIO:[],DL:[],IMAGE:[],A:[]};
function abs(u,base){if(!u||!String(u).trim())return null;try{var h=new URL(u,base||location.href).href;return /^https?:/i.test(h)?h:null}catch(e){return null}}
function enc(v){return encodeURIComponent(String(v||'').replace(/[\n\r]/g,' ').trim().slice(0,300))}
function encUrl(u){return encodeURIComponent(String(u||'').trim())}
function add(bucket,u,kind,mime,label,dl,flags,base){var b=buckets[bucket];if(b.length>=MAX){truncated=true;return}var h=abs(u,base);if(h)b.push('G|'+encUrl(h)+'|'+kind+'|'+enc(mime)+'|'+enc(label)+'|'+enc(dl)+'|'+(flags||''))}
var roots=[document];var seenRoots=[document];
for(var ri=0;ri<roots.length;ri++){
var root=roots[ri];var all=root.querySelectorAll('*');
var lim=Math.min(all.length,5000);
if(all.length>lim)truncated=true;
for(var ai=0;ai<lim;ai++){
var extra=null;
if(all[ai].shadowRoot&&seenRoots.indexOf(all[ai].shadowRoot)<0)extra=all[ai].shadowRoot;
if(all[ai].tagName==='IFRAME'){try{var d=all[ai].contentDocument;if(d&&seenRoots.indexOf(d)<0)extra=d}catch(e){}}
if(extra){if(roots.length<40){seenRoots.push(extra);roots.push(extra)}else truncated=true}
}}
for(var rj=0;rj<roots.length;rj++){
var doc=roots[rj];var base=doc.baseURI||location.href;
var vids=doc.querySelectorAll('video[src],video source[src]');
for(var k=0;k<vids.length;k++){var v=vids[k];
add('VIDEO',v.getAttribute('src'),'VIDEO',v.getAttribute('type')||'','','','',base)}
var posters=doc.querySelectorAll('video[poster]');
for(var pk=0;pk<posters.length;pk++){
add('IMAGE',posters[pk].getAttribute('poster'),'IMAGE','','','','',base)}
var auds=doc.querySelectorAll('audio[src],audio source[src]');
for(var m=0;m<auds.length;m++){var au=auds[m];
add('AUDIO',au.getAttribute('src'),'AUDIO',au.getAttribute('type')||'','','','',base)}
var imgs=doc.querySelectorAll('img[src],img[data-src]');
for(var j=0;j<imgs.length;j++){var im=imgs[j];
add('IMAGE',im.currentSrc||im.getAttribute('src')||im.getAttribute('data-src'),'IMAGE','',im.getAttribute('alt')||'','','',base)}
var as=doc.querySelectorAll('a[href]');
for(var i=0;i<as.length;i++){var a=as[i];
var declared=a.hasAttribute('download');
add(declared?'DL':'A',a.getAttribute('href'),'A','',a.textContent||a.getAttribute('title')||'',declared?(a.getAttribute('download')||''):'',declared?'D':'',base)}
}
var ordered=buckets.VIDEO.concat(buckets.AUDIO,buckets.DL,buckets.IMAGE,buckets.A);
var out=[];var used=2;
for(var oi=0;oi<ordered.length;oi++){
if(out.length>=MAX){truncated=true;break}
var entry=ordered[oi];
if(used+entry.length+3>BUDGET){truncated=true;continue}
out.push(entry);used+=entry.length+3;
}
if(truncated)out.push('T|1');
return out;
}catch(e){return ['T|1'];}})()"""

/** Teto do JSON do coletor DOM: acima dele lê o prefixo íntegro e
 *  declara truncado (o script emite bem abaixo, ver
 *  [GRABBER_SCAN_BUDGET_CHARS]; payload maior é fonte fora do
 *  desenho e mesmo assim nunca vira folha vazia silenciosa). */
const val MAX_GRABBER_JSON_CHARS = 1_024_000

/** Resultado da varredura DOM: candidatos + corte declarado. */
data class GrabberDomExtract(
    val candidates: List<GrabberCandidate>,
    /** Balde/teto/payload cortou algo (sentinela "T|1" ou teto
     *  do parser): a folha mostra o aviso de truncado. */
    val truncated: Boolean
)

/**
 * Interpreta o array JSON do [GRABBER_SCAN_SCRIPT]. Campos vêm
 * percent-encoded (ver script); linha malformada é ignorada, nunca
 * quebra a folha. Payload acima de [MAX_GRABBER_JSON_CHARS] não
 * devolve vazio: lê só as strings COMPLETAS do prefixo (entrada
 * cortada no meio nunca vira URL quebrada na lista) e marca
 * [GrabberDomExtract.truncated]. Se nem a primeira entrada cabe,
 * candidatos vazios COM truncado declarado.
 */
fun extractGrabberDom(json: String): GrabberDomExtract {
    var truncated = false
    val bounded = if (json.length > MAX_GRABBER_JSON_CHARS) {
        truncated = true
        val head = json.substring(0, MAX_GRABBER_JSON_CHARS)
        // Campos percent-encoded não têm '"' cru: '","' só separa
        // entradas. Corta na última separação completa do prefixo.
        val cut = head.lastIndexOf("\",\"")
        if (cut < 0) return GrabberDomExtract(emptyList(), true)
        head.substring(0, cut + 1) + "]"
    } else {
        json
    }
    val out = mutableListOf<GrabberCandidate>()
    // +1: a sentinela de truncado cabe além do teto de candidatos.
    val strings = extractJsonStrings(
        bounded, MAX_GRABBER_SCAN + 1, MAX_GRABBER_JSON_CHARS
    )
    for (raw in strings) {
        if (raw == "T|1") {
            truncated = true
            continue
        }
        if (!raw.startsWith("G|")) continue
        if (out.size >= MAX_GRABBER_SCAN) {
            // Entrada além do teto sem sentinela (payload fora do
            // script): corte declarado, não silencioso.
            truncated = true
            break
        }
        val parts = raw.split("|")
        if (parts.size < 3) continue
        val url = percentDecodeGrabberField(parts[1]).trim()
        if (url.isEmpty()) continue
        val hint = when (parts[2]) {
            "IMAGE" -> GrabberKind.IMAGE
            "VIDEO" -> GrabberKind.VIDEO
            "AUDIO" -> GrabberKind.AUDIO
            else -> null
        }
        val downloadName = parts.getOrNull(5)
            ?.let { percentDecodeGrabberField(it) }
            ?.takeIf { it.isNotBlank() }
        val flags = parts.getOrNull(6).orEmpty()
        out += GrabberCandidate(
            rawUrl = url,
            label = parts.getOrNull(4)
                ?.let { percentDecodeGrabberField(it) }.orEmpty(),
            mimeType = parts.getOrNull(3)
                ?.let { percentDecodeGrabberField(it) }
                ?.takeIf { it.isNotBlank() },
            downloadName = downloadName,
            kindHint = hint,
            // a[download] sem nome declarou arquivo do mesmo jeito
            // que no HTML: a flag prova, não o nome.
            declaredDownload = 'D' in flags || downloadName != null
        )
    }
    return GrabberDomExtract(out, truncated)
}

/** Só os candidatos (quem mostra a folha usa [extractGrabberDom]
 *  pra declarar o corte). */
fun extractGrabberCandidates(json: String): List<GrabberCandidate> =
    extractGrabberDom(json).candidates

/** Percent-decode UTF-8 de campo do protocolo (encodeURIComponent:
 *  '+' é literal, não espaço). Sequência inválida fica como veio. */
private fun percentDecodeGrabberField(value: String): String {
    if ('%' !in value) return value
    val bytes = java.io.ByteArrayOutputStream(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '%' && i + 2 < value.length) {
            val hex = value.substring(i + 1, i + 3)
            val byte = hex.toIntOrNull(16)
            if (byte != null) {
                bytes.write(byte)
                i += 3
                continue
            }
        }
        bytes.write(c.toString().toByteArray(Charsets.UTF_8))
        i++
    }
    return String(bytes.toByteArray(), Charsets.UTF_8)
}

/** Resultado da varredura de HTML colado: candidatos priorizados
 *  e o primeiro <base href> do documento (null = sem base). */
data class HtmlGrabberExtract(
    val candidates: List<GrabberCandidate>,
    val baseHref: String?,
    /** Balde cheio (antes do dedupe), mescla acima do teto ou
     *  varredura de tags cortada: lista pode estar incompleta e a
     *  folha declara, mesmo se o dedupe depois coubesse. */
    val truncated: Boolean = false
)

/**
 * Candidatos de um HTML buscado (URL colada): varredura manual de
 * atributos href/src/data-src/poster e srcset, sem regex (trava
 * ICU). Só o que o HTML expõe — script da página não roda, login/
 * paywall não é furado. Conteúdo de <script>/<style>/<textarea>/
 * <title> e comentários NÃO é varrido (link em texto de script não
 * é arquivo exposto); '>' dentro de atributo entre aspas não corta
 * a tag; <base href> é devolvido pra resolução; type= de <a>/<link>
 * é dica e não classifica (mime só de video/audio/source).
 * Baldes priorizados como no DOM: vídeo/áudio > download declarado
 * > imagem > link comum, corte só depois da prioridade — a
 * varredura continua até o fim do HTML mesmo com mil links antes
 * do vídeo. Entidades básicas (&amp;) são desfeitas.
 */
fun extractHtmlGrabberPage(
    html: String,
    maxCandidates: Int = MAX_GRABBER_SCAN
): HtmlGrabberExtract {
    val cap = maxCandidates.coerceAtLeast(0)
    val media = mutableListOf<GrabberCandidate>()
    val declared = mutableListOf<GrabberCandidate>()
    val images = mutableListOf<GrabberCandidate>()
    val links = mutableListOf<GrabberCandidate>()
    var baseHref: String? = null
    var truncated = false
    var i = 0
    var tagsScanned = 0
    while (i < html.length && tagsScanned < 200_000) {
        val lt = html.indexOf('<', i)
        if (lt < 0) break
        // Comentário: conteúdo fora, mesmo com tags dentro.
        if (html.startsWith("!--", lt + 1)) {
            val endComment = html.indexOf("-->", lt + 4)
            if (endComment < 0) break
            i = endComment + 3
            continue
        }
        if (html.startsWith("![CDATA[", lt + 1)) {
            val endCdata = html.indexOf("]]>", lt + 9)
            if (endCdata < 0) break
            i = endCdata + 3
            continue
        }
        // Fim da tag respeitando aspas: '>' em atributo não corta.
        var gt = -1
        var quote: Char? = null
        var j = lt + 1
        while (j < html.length) {
            val c = html[j]
            if (quote != null) {
                if (c == quote) quote = null
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '>') {
                gt = j
                break
            }
            j++
        }
        if (gt < 0) break
        val tag = html.substring(lt + 1, gt)
        i = gt + 1
        tagsScanned++
        val closing = tag.startsWith("/")
        val nameEnd = tag.indexOfFirst {
            it == ' ' || it == '\t' || it == '\n' || it == '\r' ||
                it == '/'
        }.let { if (it < 0) tag.length else it }
        val tagName = tag.substring(0, nameEnd)
            .lowercase(Locale.ROOT).trimStart('/')
        if (tagName.isEmpty() || tagName.startsWith("!") ||
            tagName.startsWith("?")
        ) {
            continue
        }
        // Texto cru: conteúdo até o fechamento não é varrido.
        if (!closing && tagName in RAW_TEXT_TAGS &&
            !tag.trimEnd().endsWith("/")
        ) {
            val closeAt = indexOfIgnoreCase(html, "</$tagName", i)
            if (closeAt < 0) break
            val closeGt = html.indexOf('>', closeAt)
            if (closeGt < 0) break
            i = closeGt + 1
            continue
        }
        if (closing) continue
        val attrs = parseHtmlAttributes(tag.substring(nameEnd))
        if (tagName == "base") {
            if (baseHref == null) {
                baseHref = attrs["href"]?.takeIf { it.isNotBlank() }
                    ?.let { decodeHtmlEntities(it) }
            }
            continue
        }
        if (tagName == "script" || tagName == "iframe" ||
            tagName == "embed" || tagName == "object" ||
            tagName == "form"
        ) {
            continue
        }
        val hint = when (tagName) {
            "img", "input" -> GrabberKind.IMAGE
            "video" -> GrabberKind.VIDEO
            "audio" -> GrabberKind.AUDIO
            else -> null
        }
        val downloadName = attrs["download"]?.takeIf { it.isNotBlank() }
        val isDeclared = "download" in attrs
        // Mime só onde a tag declara mídia de verdade: type= em
        // <a>/<link> é dica do autor, não prova de arquivo.
        val mime = if (tagName in setOf("video", "audio", "source")) {
            attrs["type"]?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val label = attrs["alt"] ?: attrs["title"] ?: ""
        fun bucketFor(candidate: GrabberCandidate) {
            val bucket = when {
                candidate.kindHint == GrabberKind.VIDEO ||
                    candidate.kindHint == GrabberKind.AUDIO -> media
                candidate.declaredDownload -> declared
                candidate.kindHint == GrabberKind.IMAGE -> images
                else -> links
            }
            if (bucket.size < cap) {
                bucket += candidate
            } else {
                truncated = true
            }
        }
        for (attr in listOf("href", "src", "data-src", "poster")) {
            val value = attrs[attr]?.takeIf { it.isNotBlank() }
                ?: continue
            val allowed = when (attr) {
                "href" -> tagName in setOf("a", "link", "area")
                "poster" -> tagName == "video"
                else -> tagName in setOf(
                    "img", "video", "audio", "source", "input"
                )
            }
            if (!allowed) continue
            bucketFor(
                GrabberCandidate(
                    rawUrl = decodeHtmlEntities(value),
                    label = label,
                    mimeType = mime,
                    downloadName = downloadName,
                    kindHint = if (attr == "poster") {
                        GrabberKind.IMAGE
                    } else {
                        hint
                    },
                    declaredDownload = isDeclared
                )
            )
        }
        val srcset = attrs["srcset"]
        if (srcset != null && tagName in setOf("img", "source")) {
            // Primeira candidata do srcset (a maior é escolha do
            // navegador; listar todas inundaria a folha).
            val first = srcset.split(',').firstOrNull()
                ?.trim()?.substringBefore(' ')?.substringBefore('\t')
            if (!first.isNullOrBlank()) {
                bucketFor(
                    GrabberCandidate(
                        rawUrl = decodeHtmlEntities(first),
                        label = label,
                        mimeType = mime,
                        kindHint = hint ?: GrabberKind.IMAGE
                    )
                )
            }
        }
    }
    if (tagsScanned >= 200_000 && html.indexOf('<', i) >= 0) {
        truncated = true
    }
    val all = media + declared + images + links
    if (all.size > cap) truncated = true
    return HtmlGrabberExtract(all.take(cap), baseHref, truncated)
}

private val RAW_TEXT_TAGS = setOf(
    "script", "style", "textarea", "title", "xmp", "noembed",
    "noframes"
)

private fun indexOfIgnoreCase(
    text: String,
    needle: String,
    from: Int
): Int {
    var i = from.coerceAtLeast(0)
    val last = text.length - needle.length
    while (i <= last) {
        if (text.regionMatches(i, needle, 0, needle.length, true)) {
            return i
        }
        i++
    }
    return -1
}

fun extractHtmlGrabberCandidates(
    html: String,
    maxCandidates: Int = MAX_GRABBER_SCAN
): List<GrabberCandidate> =
    extractHtmlGrabberPage(html, maxCandidates).candidates

private fun parseHtmlAttributes(text: String): Map<String, String> {
    val attrs = LinkedHashMap<String, String>()
    var i = 0
    while (i < text.length) {
        while (i < text.length &&
            (text[i].isWhitespace() || text[i] == '/')
        ) {
            i++
        }
        if (i >= text.length) break
        val nameStart = i
        while (i < text.length && !text[i].isWhitespace() &&
            text[i] != '=' && text[i] != '/'
        ) {
            i++
        }
        val name = text.substring(nameStart, i)
            .lowercase(Locale.ROOT)
        while (i < text.length && text[i].isWhitespace()) i++
        var value = ""
        if (i < text.length && text[i] == '=') {
            i++
            while (i < text.length && text[i].isWhitespace()) i++
            if (i < text.length && (text[i] == '"' || text[i] == '\'')) {
                val quote = text[i]
                i++
                val valueStart = i
                while (i < text.length && text[i] != quote) i++
                value = text.substring(valueStart, i)
                if (i < text.length) i++
            } else {
                val valueStart = i
                while (i < text.length && !text[i].isWhitespace()) i++
                value = text.substring(valueStart, i)
            }
        }
        if (name.isNotEmpty() && name !in attrs) attrs[name] = value
        if (attrs.size >= 64) break
    }
    return attrs
}

private fun decodeHtmlEntities(value: String): String =
    value.replace("&amp;", "&")
        .replace("&#38;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
