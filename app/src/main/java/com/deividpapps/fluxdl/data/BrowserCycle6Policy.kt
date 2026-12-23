package com.deividpapps.fluxdl.data

import java.util.Locale

/**
 * Políticas puras do ciclo navegador 6 (M6–M9): file chooser, evicção
 * LRU, erro de página atual e tetos do sniff. Sem android.* pra rodar
 * em teste JVM isolado.
 */

// ---------------------------------------------------------------------------
// M6 — File chooser: accept/modo/captura interpretados sem MimeTypeMap
// ---------------------------------------------------------------------------

enum class BrowserCaptureKind { NONE, IMAGE, VIDEO, AUDIO }

data class BrowserFileChooserSpec(
    val mimeTypes: List<String>,
    val multiple: Boolean,
    val save: Boolean,
    val captureKind: BrowserCaptureKind
)

/** Modos do FileChooserParams (valores da plataforma, sem depender dela). */
const val BROWSER_CHOOSER_MODE_OPEN = 0
const val BROWSER_CHOOSER_MODE_OPEN_MULTIPLE = 1
const val BROWSER_CHOOSER_MODE_SAVE = 2

private val EXTENSION_MIME = mapOf(
    "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png",
    "gif" to "image/gif", "webp" to "image/webp", "bmp" to "image/bmp",
    "svg" to "image/svg+xml", "heic" to "image/heic", "heif" to "image/heif",
    "mp4" to "video/mp4", "webm" to "video/webm", "mov" to "video/quicktime",
    "mkv" to "video/x-matroska", "avi" to "video/x-msvideo",
    "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "ogg" to "audio/ogg",
    "wav" to "audio/wav", "flac" to "audio/flac", "opus" to "audio/opus",
    "pdf" to "application/pdf", "txt" to "text/plain", "csv" to "text/csv",
    "doc" to "application/msword",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xls" to "application/vnd.ms-excel",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "ppt" to "application/vnd.ms-powerpoint",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "zip" to "application/zip", "rar" to "application/vnd.rar",
    "7z" to "application/x-7z-compressed", "tar" to "application/x-tar",
    "gz" to "application/gzip", "apk" to "application/vnd.android.package-archive",
    "json" to "application/json", "xml" to "application/xml",
    "html" to "text/html", "md" to "text/markdown", "epub" to "application/epub+zip"
)

private val MIME_REGEX by lazy {
    Regex("^([a-z0-9][a-z0-9!#&^_.+-]*)/(\\*|[a-z0-9][a-z0-9!#&^_.+-]*)$")
}

/**
 * Interpreta o `accept` do input de arquivo: mime válido passa (minúsculo,
 * sem parâmetros), extensão conhecida vira mime, extensão desconhecida e
 * lixo são descartados (antes viravam `* / *` e o seletor aceitava
 * qualquer coisa, furando o accept). Lista vazia = qualquer arquivo.
 * Captura só quando a página pede (`capture`) E o accept é de um tipo
 * capturável único (imagem/vídeo/áudio); accept misto não força câmera.
 */
fun parseBrowserFileChooserSpec(
    rawAcceptTypes: List<String>?,
    mode: Int,
    captureEnabled: Boolean
): BrowserFileChooserSpec {
    val mapped = rawAcceptTypes.orEmpty()
        .flatMap { it.split(',') }
        .mapNotNull { raw ->
            val type = raw.trim().lowercase(Locale.ROOT).substringBefore(';').trim()
            when {
                type.isEmpty() -> null
                type == "*/*" -> "*/*"
                type == "image/jpg" -> "image/jpeg"
                type.contains('/') -> type.takeIf { MIME_REGEX.matches(it) }
                type.endsWith(".tar.gz") -> "application/gzip"
                else -> EXTENSION_MIME[type.trimStart('.')]
            }
        }
        .distinct()
        .take(16)
    val mimeTypes = mapped.ifEmpty { listOf("*/*") }
    // Captura nunca no modo salvar (página espera destino gravável) e
    // só com subtipo compatível com o que o app de câmera entrega
    // (JPEG/MP4): accept image/png ou image/heic não recebe JPEG fora
    // do accept — nesses casos só o seletor de arquivo aparece.
    val save = mode == BROWSER_CHOOSER_MODE_SAVE
    val captureKind = if (!captureEnabled || save) {
        BrowserCaptureKind.NONE
    } else {
        when {
            mimeTypes.all { it == "image/*" || it == "image/jpeg" } ->
                BrowserCaptureKind.IMAGE
            mimeTypes.all { it == "video/*" || it == "video/mp4" } ->
                BrowserCaptureKind.VIDEO
            mimeTypes.all { it == "audio/*" } -> BrowserCaptureKind.AUDIO
            else -> BrowserCaptureKind.NONE
        }
    }
    return BrowserFileChooserSpec(
        mimeTypes = mimeTypes,
        multiple = mode == BROWSER_CHOOSER_MODE_OPEN_MULTIPLE,
        save = save,
        captureKind = captureKind
    )
}

/**
 * Nome sugerido pro modo salvar: só o basename, sem controle nem
 * separador de caminho, com teto. Hint vazio/hostil vira nome genérico —
 * nunca caminho que a página escolheu no aparelho do usuário.
 */
fun sanitizeChooserFilenameHint(raw: String?): String {
    val clean = raw.orEmpty()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .filterNot { it.isISOControl() }
        .trim()
        .trim('.')
    val base = if (clean.length <= 120) {
        clean
    } else {
        // Trunca preservando a extensão (cortar .pdf fora muda o tipo).
        val ext = clean.substringAfterLast('.', "")
            .takeIf { it.isNotEmpty() && it.length <= 10 }
        if (ext == null) {
            clean.take(120)
        } else {
            clean.dropLast(ext.length + 1).take(119 - ext.length) + "." + ext
        }
    }.trim()
    return base.ifBlank { "arquivo" }
}

/**
 * Tipo concreto pro ACTION_CREATE_DOCUMENT: accept curinga de imagem
 * pode não resolver provedor; deriva da extensão do nome sugerido.
 */
fun browserSaveMimeType(mimeTypes: List<String>, filenameHint: String): String {
    mimeTypes.firstOrNull { !it.contains('*') }?.let { return it }
    val ext = filenameHint.substringAfterLast('.', "")
        .lowercase(Locale.ROOT)
    return EXTENSION_MIME[ext] ?: "*/*"
}

// ---------------------------------------------------------------------------
// M7 — Evicção LRU: quem sai quando há WebViews vivas demais
// ---------------------------------------------------------------------------

/**
 * Guias a evictar pra caber em [maxLive] WebViews vivas (a ativa conta
 * como uma e nunca sai). Sai a de uso mais antigo; empate pelo id pra
 * decisão determinística. [lastUsedAtMs] é carimbado ao selecionar,
 * retomar E ao pausar/sair da guia — sem o carimbo de saída, a guia que
 * o usuário acabou de deixar parecia a mais antiga e era evictada antes
 * de guias esquecidas há muito mais tempo (LRU invertido na prática).
 */
fun browserEvictionCandidates(
    liveLastUsedAtMs: Map<String, Long>,
    activeId: String,
    maxLive: Int,
    activeWillCreateWebView: Boolean = true
): List<String> {
    if (maxLive <= 0) return liveLastUsedAtMs.keys.filter { it != activeId }
    // Ativa ainda sem WebView mas que VAI criar (factory a caminho)
    // ocupa vaga: sem contá-la, 4 inativas vivas + ativa nascendo =
    // 5ª viva. Ativa na home/sem página não vai criar nada: contar
    // evictava guia viva à toa (perda de scroll/formulário).
    val excess = liveLastUsedAtMs.size +
        (if (activeId !in liveLastUsedAtMs && activeWillCreateWebView) {
            1
        } else {
            0
        }) - maxLive
    if (excess <= 0) return emptyList()
    return liveLastUsedAtMs.entries
        .filter { it.key != activeId }
        .sortedWith(compareBy({ it.value }, { it.key }))
        .take(excess)
        .map { it.key }
}

// ---------------------------------------------------------------------------
// M8 — Erro só da página atual, sem cobrir página renderizada
// ---------------------------------------------------------------------------

enum class BrowserPageErrorKind { LOAD, HTTP, SSL }

/** Mesmo documento: fragmento não troca a página (âncora/SPA hash). */
fun isSameBrowserDocument(a: String, b: String): Boolean {
    if (a.isBlank() || b.isBlank()) return false
    return a.substringBefore('#') == b.substringBefore('#')
}

/** Códigos de erro da WebView que não são falha da página. */
const val BROWSER_ERROR_ABORTED = -3

/**
 * Erro de carga vira overlay? Só frame principal, de URL da CADEIA da
 * navegação atual ([pageUrls]: inicial/semeada + redirects + documento
 * atual — erro após redirect casa com a URL final mesmo se o
 * onPageStarted dela ainda não chegou, e callback obsoleto de
 * navegação anterior não cobre a página nova). Cadeia vazia nunca
 * aceita: antes do primeiro onPageStarted, sub-recurso com erro não
 * vira overlay. Nunca `ERR_ABORTED` (parar/recarregar/trocar de
 * página no meio não é erro pra mostrar).
 */
fun shouldShowBrowserLoadError(
    isForMainFrame: Boolean,
    requestUrl: String,
    pageUrls: Collection<String>,
    errorCode: Int
): Boolean = isForMainFrame &&
    errorCode != BROWSER_ERROR_ABORTED &&
    isHttpUrl(requestUrl) &&
    pageUrls.any { isSameBrowserDocument(requestUrl, it) }

/**
 * Erro HTTP vira aviso (banner, nunca overlay: corpo de 404/500 que
 * renderizou continua visível e utilizável)? Só frame principal da
 * página atual com status de erro de verdade.
 */
fun shouldShowBrowserHttpError(
    isForMainFrame: Boolean,
    requestUrl: String,
    pageUrls: Collection<String>,
    statusCode: Int
): Boolean = isForMainFrame &&
    statusCode >= 400 &&
    isHttpUrl(requestUrl) &&
    pageUrls.any { isSameBrowserDocument(requestUrl, it) }

/**
 * Erro SSL vira overlay? Só quando é o documento principal atual.
 * Sub-recurso com certificado inválido é cancelado em silêncio (a
 * página carrega sem ele) — overlay por causa de uma imagem de outro
 * host cobria a página inteira. Nunca há "ver mesmo assim" em SSL:
 * quem decide é [browserErrorDismissible].
 */
fun shouldShowBrowserSslError(
    errorUrl: String,
    pageUrls: Collection<String>
): Boolean = isHttpUrl(errorUrl) &&
    pageUrls.any { isSameBrowserDocument(errorUrl, it) }

/**
 * Troca de fragmento que é ROTA de SPA (`#/watch/2`, `#!/rota`), não
 * âncora (`#secao`): sniff/erro da rota anterior não valem pra nova.
 * Heurística declarada: fragmento com `/` é rota; âncora simples não
 * reseta nada (trade-off: rota sem barra mantém o sniff, scan novo só
 * acrescenta).
 */
fun isBrowserRouteFragmentChange(a: String, b: String): Boolean {
    if (!isSameBrowserDocument(a, b)) return false
    val fa = a.substringAfter('#', "")
    val fb = b.substringAfter('#', "")
    return fa != fb && (fa.contains('/') || fb.contains('/'))
}

/** Só erro HTTP (página renderizada atrás do banner) pode ser dispensado. */
fun browserErrorDismissible(kind: BrowserPageErrorKind): Boolean =
    kind == BrowserPageErrorKind.HTTP

// ---------------------------------------------------------------------------
// M9 — Tetos do sniff: flood de página não infla memória nem a main
// ---------------------------------------------------------------------------

/** Teto de URLs lembradas por guia no dedupe de links/vídeos. */
const val BROWSER_MAX_SEEN_URLS = 500

/**
 * Adiciona [key] ao conjunto de vistos com teto, de forma atômica sobre
 * o próprio conjunto (a thread de fundo do intercept e a main chamam).
 * True = chave nova dentro do teto (pode postar pra main); false =
 * repetida ou teto cheio (flood `.mp4?i=n` para de postar e de crescer).
 */
fun addBoundedSeen(
    seen: MutableSet<String>,
    key: String,
    cap: Int = BROWSER_MAX_SEEN_URLS
): Boolean {
    if (key.isBlank() || cap <= 0) return false
    synchronized(seen) {
        if (key in seen) return false
        if (seen.size >= cap) return false
        seen.add(key)
        return true
    }
}
