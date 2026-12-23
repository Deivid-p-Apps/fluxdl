package com.deividpapps.fluxdl.ui

import com.deividpapps.fluxdl.data.BrowserPreviewBlockReason
import com.deividpapps.fluxdl.data.DetectedVideo
import com.deividpapps.fluxdl.data.PREVIEW_PLAYLIST_SCAN_MAX_BYTES
import com.deividpapps.fluxdl.data.PREVIEW_PROXY_HEADER_DEADLINE_MS
import com.deividpapps.fluxdl.data.PlaylistPrefixVerdict
import com.deividpapps.fluxdl.data.PreviewBlockReasonState
import com.deividpapps.fluxdl.data.browserPreviewAllowed
import com.deividpapps.fluxdl.data.browserPreviewBlockReason
import com.deividpapps.fluxdl.data.hasTrailingIncompleteUtf8
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.isLocalOrPrivateHost
import com.deividpapps.fluxdl.data.isPlaylistContentType
import com.deividpapps.fluxdl.data.playlistPrefixVerdict
import com.deividpapps.fluxdl.data.previewContentEncodingAcceptable
import com.deividpapps.fluxdl.data.previewHopAllowed
import com.deividpapps.fluxdl.data.previewProxyHeaderReadTimeoutMs
import com.deividpapps.fluxdl.data.previewProxyPathAuthorized
import com.deividpapps.fluxdl.data.previewPlaylistScanRequired
import com.deividpapps.fluxdl.data.previewUpstreamHeaders
import com.deividpapps.fluxdl.data.sanitizePreviewRangeHeader
import com.deividpapps.fluxdl.data.sanitizePreviewResponseHeader
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * DNS rebinding: nome público resolvendo pra IP privado não é buscado
 * a partir de página pública. TOCTOU residual declarado: a conexão
 * resolve de novo e um TTL 0 pode trocar a resposta entre as duas —
 * fechar isso exigiria conectar no IP validado com SNI/Host manuais.
 */
internal fun resolvesToPrivateFromPublicPage(
    url: String,
    pageUrl: String
): Boolean {
    if (isLocalOrPrivateHost(hostFromUrl(pageUrl))) return false
    return try {
        InetAddress.getAllByName(hostFromUrl(url))
            .any { isLocalOrPrivateHost(it.hostAddress) }
    } catch (_: Exception) {
        true
    }
}

/** Prefixo lido na varredura de playlist + veredito sobre ele. */
internal data class PlaylistScan(
    val bytes: ByteArray,
    val verdict: PlaylistPrefixVerdict
)

/**
 * Bloco mínimo de bytes novos entre reavaliações do veredito na
 * varredura de playlist. Sem ele, trickle de 1 byte/read refazia
 * toByteArray + decode UTF-8 + varredura inteira a cada byte:
 * quadrático (64 KiB de espaços = 65536 reavaliações, segundos de
 * CPU nas threads do proxy e no probe). Com o bloco, o pior caso é
 * 1 (primeira leitura) + teto/bloco = 17 avaliações.
 */
internal const val PLAYLIST_SCAN_EVAL_BLOCK_BYTES: Int = 4096

/**
 * Lê o início do corpo até o veredito de playlist decidir: arquivo
 * direto decide nos primeiros bytes (1 leitura curta), playlist com
 * padding/comentário continua lendo até o magic aparecer ou o teto
 * [PREVIEW_PLAYLIST_SCAN_MAX_BYTES] fechar fail-closed. Os bytes
 * lidos voltam pra quem serve escrever ao player sem reler upstream.
 * Compartilhado entre proxy e probe (mesma varredura, sem divergir).
 *
 * O veredito só é reavaliado ao acumular
 * [PLAYLIST_SCAN_EVAL_BLOCK_BYTES] bytes novos desde a última
 * avaliação (a primeira leitura sempre avalia: decode de no máximo
 * 4096 bytes e arquivo direto decide sem esperar o bloco encher),
 * no EOF ou no teto. Detecção de playlist atrasa no máximo um bloco
 * de leitura upstream — bytes além do magic nunca são servidos,
 * porque o prefixo só sai daqui com veredito NOT_PLAYLIST e o resto
 * do corpo só é copiado depois dele. NEED_MORE continua lendo e o
 * fail-closed no teto é mantido. [verdictOf] injetável só pra teste
 * contar avaliações sem depender de timing.
 *
 * Exceção ao bloco: avaliação NEED_MORE terminando em sequência
 * UTF-8 partida ([hasTrailingIncompleteUtf8] nos bytes crus, ex.:
 * EF ou EF BB de BOM entre leituras) reavalia já na leitura
 * seguinte, senão o decode parcial (U+FFFD) fecharia NOT_PLAYLIST
 * definitivo e a playlist seria servida — e arquivo direto
 * começando com EF não-BOM decide em até 3 bytes, sem esperar o
 * bloco. O orçamento de [PLAYLIST_SCAN_PENDING_REEVALS]
 * reavaliações por segmento de bloco (o bastante pra sequência de
 * até 4 bytes resolver) impede chunk repetido terminando em EF de
 * reabrir a reavaliação por leitura quadrática: esgotado, volta a
 * esperar o bloco/EOF/teto, sem servir nada antes do veredito.
 */
internal fun readPlaylistScanPrefix(
    input: InputStream,
    verdictOf: (
        prefix: String, endOfBody: Boolean, atScanCap: Boolean,
        trailingIncompleteUtf8: Boolean
    ) -> PlaylistPrefixVerdict =
        { prefix, endOfBody, atScanCap, trailingIncompleteUtf8 ->
            playlistPrefixVerdict(
                prefix, endOfBody = endOfBody, atScanCap = atScanCap,
                trailingIncompleteUtf8 = trailingIncompleteUtf8
            )
        }
): PlaylistScan {
    val collected = ByteArrayOutputStream()
    val buffer = ByteArray(PLAYLIST_SCAN_EVAL_BLOCK_BYTES)
    var endOfBody = false
    // -1 = nenhuma avaliação ainda: a primeira leitura sempre avalia.
    var lastEvaluatedSize = -1
    var pendingIncompleteUtf8 = false
    var pendingReevalsLeft = 0
    while (collected.size() < PREVIEW_PLAYLIST_SCAN_MAX_BYTES) {
        val wanted = minOf(
            buffer.size,
            PREVIEW_PLAYLIST_SCAN_MAX_BYTES - collected.size()
        )
        val read = input.read(buffer, 0, wanted)
        if (read < 0) {
            endOfBody = true
            break
        }
        if (read == 0) continue
        collected.write(buffer, 0, read)
        val size = collected.size()
        val crossedBlock = lastEvaluatedSize < 0 ||
            size - lastEvaluatedSize >= PLAYLIST_SCAN_EVAL_BLOCK_BYTES
        if (!crossedBlock && !pendingIncompleteUtf8 &&
            size < PREVIEW_PLAYLIST_SCAN_MAX_BYTES
        ) {
            continue
        }
        val pendingReeval = pendingIncompleteUtf8 && !crossedBlock
        lastEvaluatedSize = size
        val bytes = collected.toByteArray()
        val incompleteUtf8 = hasTrailingIncompleteUtf8(bytes)
        val verdict = verdictOf(
            String(bytes, Charsets.UTF_8),
            false,
            size >= PREVIEW_PLAYLIST_SCAN_MAX_BYTES,
            incompleteUtf8
        )
        if (verdict != PlaylistPrefixVerdict.NEED_MORE) {
            return PlaylistScan(bytes, verdict)
        }
        if (pendingReeval) {
            pendingReevalsLeft--
            pendingIncompleteUtf8 =
                incompleteUtf8 && pendingReevalsLeft > 0
        } else {
            pendingReevalsLeft = PLAYLIST_SCAN_PENDING_REEVALS
            pendingIncompleteUtf8 = incompleteUtf8
        }
    }
    // EOF (ou teto ainda indeciso, que o veredito fecha fail-closed):
    // avaliação final sempre, porque endOfBody muda a decisão. EOF
    // com BOM parcial decide pelo que há (NOT_PLAYLIST), não trava.
    val bytes = collected.toByteArray()
    return PlaylistScan(
        bytes,
        verdictOf(
            String(bytes, Charsets.UTF_8),
            endOfBody,
            !endOfBody &&
                bytes.size >= PREVIEW_PLAYLIST_SCAN_MAX_BYTES,
            hasTrailingIncompleteUtf8(bytes)
        )
    )
}

/**
 * Reavaliações imediatas por segmento de bloco enquanto o prefixo
 * termina em sequência UTF-8 partida: 3 bastam pra sequência mais
 * longa (4 bytes) resolver byte a byte; além disso é chunk
 * repetido terminando em lead byte e volta a esperar o bloco.
 */
internal const val PLAYLIST_SCAN_PENDING_REEVALS: Int = 3

/**
 * Proxy loopback da prévia de vídeo: o MediaPlayer NUNCA recebe a URL
 * real — só `http://127.0.0.1:<porta>/<token>/preview`. Cada pedido do
 * player (inicial e cada seek/Range) é buscado aqui, salto a salto,
 * com a política inteira reaplicada por salto:
 * - destino inicial e cada redirect: [browserPreviewAllowed] (sem
 *   downgrade https->http, sem público->local, cleartext só no
 *   contexto da página) + [previewHopAllowed] nos redirects;
 * - DNS-check por salto ([resolvesToPrivateFromPublicPage]);
 * - headers sem Cookie, Referer recalculado por salto
 *   ([previewUpstreamHeaders]); Range do player saneado e repassado
 *   (seek funciona; 206/Content-Range voltam pro player);
 * - playlist HLS/DASH barrada por Content-Type e por magic bytes
 *   quando a resposta começa do início — segmento de playlist nunca
 *   é buscado pelo player porque ele só conhece o loopback.
 *
 * Isso fecha o furo do probe: servidor que respondia 200 ao probe
 * Range e redirecionava só o GET do player pra http:// ou pra LAN
 * agora redireciona NÓS, e o salto barrado vira 403 pro player.
 *
 * Contenção: bind só em 127.0.0.1, porta efêmera, token de sessão de
 * 192 bits no caminho (outro app não adivinha nem lê da nossa
 * memória), teto de conexões simultâneas, uma requisição por socket
 * (Connection: close), teto de tamanho do cabeçalho do pedido,
 * deadline ABSOLUTO do accept ao fim do cabeçalho (fila do executor
 * inclusa: trickle pré-auth não segura thread nem vaga da fila além
 * dele) e [close] derruba listener, sockets e upstreams em curso.
 * Vida útil = vida da prévia na tela (quem chama fecha no
 * dispose/troca/retry).
 */
internal class BrowserPreviewProxy(
    private val video: DetectedVideo,
    private val headers: Map<String, String>
) : Closeable {

    private val token: String = ByteArray(24).also {
        SecureRandom().nextBytes(it)
    }.joinToString("") { "%02x".format(it) }

    private val serverSocket: ServerSocket = ServerSocket(
        0, BACKLOG, InetAddress.getByName("127.0.0.1")
    )

    /** URL loopback entregue ao MediaPlayer (token incluso). */
    val url: String =
        "http://127.0.0.1:${serverSocket.localPort}/$token/preview"

    /**
     * Último motivo de política que barrou um pedido do player, pra UI
     * explicar (downgrade/local/playlist) em vez de erro genérico.
     */
    private val blockReasonState = PreviewBlockReasonState()

    val lastBlockReason: BrowserPreviewBlockReason
        get() = blockReasonState.current

    @Volatile
    private var closed: Boolean = false

    private val activeSockets: MutableSet<Socket> =
        Collections.synchronizedSet(HashSet<Socket>())
    private val activeUpstreams: MutableSet<HttpURLConnection> =
        Collections.synchronizedSet(HashSet<HttpURLConnection>())

    // Core = teto: com core 0 as conexões enfileiravam atrás da
    // primeira (seek atrás do stream) em vez de rodar em paralelo.
    private val executor = ThreadPoolExecutor(
        MAX_CONNECTIONS, MAX_CONNECTIONS, 30L, TimeUnit.SECONDS,
        ArrayBlockingQueue(MAX_CONNECTIONS),
        ThreadFactory { runnable ->
            Thread(runnable, "fluxdl-preview-proxy").apply {
                isDaemon = true
            }
        }
    ).apply { allowCoreThreadTimeOut(true) }

    // Watchdog do deadline do cabeçalho: fecha o socket no deadline
    // mesmo se ele ainda estiver na FILA do executor (threads ocupadas
    // com stream) ou tricklando a leitura — sem ele, socket enfileirado
    // só morreria quando uma thread liberasse.
    private val headerWatchdog = ScheduledThreadPoolExecutor(1) { r ->
        Thread(r, "fluxdl-preview-watchdog").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    private val acceptThread = Thread({
        while (!closed) {
            val socket = try {
                serverSocket.accept()
            } catch (_: Exception) {
                break
            }
            activeSockets += socket
            // Deadline nasce no accept: tempo na fila do executor
            // conta, e o watchdog fecha o socket nele mesmo se
            // nenhuma thread tiver pegado o pedido ainda.
            val acceptedAtMs = System.nanoTime() / 1_000_000L
            val headerDone = AtomicBoolean(false)
            // Future guardado pra cancelar ao concluir o cabeçalho:
            // sem cancelar, cada conexão (mesmo já servida) retinha
            // tarefa+socket na fila delayed até o deadline, e flood
            // pré-auth enfileirava sem teto. removeOnCancelPolicy
            // tira da fila no cancel; headerDone cobre a corrida com
            // o watchdog já executando.
            val watchdog: ScheduledFuture<*>? = try {
                headerWatchdog.schedule(
                    {
                        if (!headerDone.get()) {
                            try { socket.close() } catch (_: Exception) {
                            }
                        }
                    },
                    PREVIEW_PROXY_HEADER_DEADLINE_MS,
                    TimeUnit.MILLISECONDS
                )
            } catch (_: RejectedExecutionException) {
                // Proxy fechando: handle/close derrubam o socket.
                null
            }
            try {
                executor.execute {
                    handle(socket, acceptedAtMs, headerDone, watchdog)
                }
            } catch (_: RejectedExecutionException) {
                // Teto de conexões: recusa em vez de enfileirar sem fim.
                headerDone.set(true)
                watchdog?.cancel(false)
                activeSockets -= socket
                try { socket.close() } catch (_: Exception) { }
            }
        }
    }, "fluxdl-preview-accept").apply { isDaemon = true }

    init {
        acceptThread.start()
    }

    override fun close() {
        if (closed) return
        closed = true
        try { serverSocket.close() } catch (_: Exception) { }
        synchronized(activeSockets) {
            activeSockets.forEach {
                try { it.close() } catch (_: Exception) { }
            }
            activeSockets.clear()
        }
        synchronized(activeUpstreams) {
            activeUpstreams.forEach {
                try { it.disconnect() } catch (_: Exception) { }
            }
            activeUpstreams.clear()
        }
        executor.shutdownNow()
        headerWatchdog.shutdownNow()
    }

    private fun handle(
        socket: Socket,
        acceptedAtMs: Long,
        headerDone: AtomicBoolean,
        watchdog: ScheduledFuture<*>?
    ) {
        try {
            val deadlineMs =
                acceptedAtMs + PREVIEW_PROXY_HEADER_DEADLINE_MS
            val input = BufferedInputStream(socket.getInputStream())
            val request = readRequest(input, socket, deadlineMs)
                ?: return
            // Cabeçalho dentro do deadline: watchdog não fecha mais
            // (stream do corpo vive além dele) e sai da fila delayed
            // já, sem reter tarefa/socket até o deadline.
            headerDone.set(true)
            watchdog?.cancel(false)
            // Cabeçalho lido: stream do corpo não tem deadline de
            // leitura do player (soTimeout é só leitura do pedido).
            socket.soTimeout = 0
            val output = socket.getOutputStream()
            if (!previewProxyPathAuthorized(request.path, token)) {
                writeStatus(output, 404, "Not Found")
                return
            }
            if (request.method != "GET" && request.method != "HEAD") {
                writeStatus(output, 405, "Method Not Allowed")
                return
            }
            serveUpstream(request, output)
        } catch (_: Exception) {
            // Player fechou/seek abortou/rede caiu: nada a reportar
            // aqui; erro de reprodução é do onError do player.
        } finally {
            headerDone.set(true)
            watchdog?.cancel(false)
            activeSockets -= socket
            try { socket.close() } catch (_: Exception) { }
        }
    }

    private data class ProxyRequest(
        val method: String,
        val path: String,
        val rangeHeader: String?
    )

    /**
     * Lê linha de pedido + headers com teto de tamanho E deadline
     * absoluto: cada leitura arma soTimeout com o que RESTA até o
     * deadline (nunca janela nova por byte), e deadline vencido —
     * na fila ou no trickle — fecha o socket (null aqui, finally do
     * handle fecha). null = pedido inválido ou lento demais.
     */
    private fun readRequest(
        input: InputStream,
        socket: Socket,
        deadlineMs: Long
    ): ProxyRequest? {
        val headerBytes = ArrayList<Byte>(1024)
        var state = 0
        while (headerBytes.size <= MAX_REQUEST_HEADER_BYTES) {
            val timeoutMs = previewProxyHeaderReadTimeoutMs(
                deadlineMs,
                System.nanoTime() / 1_000_000L,
                REQUEST_READ_TIMEOUT_MS
            ) ?: return null
            socket.soTimeout = timeoutMs
            val b = input.read()
            if (b < 0) return null
            headerBytes.add(b.toByte())
            // Procura o fim do bloco: \r\n\r\n (ou \n\n tolerado).
            state = when {
                b == '\r'.code && (state == 0 || state == 2) -> state + 1
                b == '\n'.code && state == 1 -> 2
                b == '\n'.code && state == 3 -> 4
                b == '\n'.code && state == 0 -> 5
                b == '\n'.code && state == 5 -> 4
                else -> 0
            }
            if (state == 4) break
        }
        if (headerBytes.size > MAX_REQUEST_HEADER_BYTES) return null
        val text = String(
            headerBytes.toByteArray(), Charsets.ISO_8859_1
        )
        val lines = text.split("\r\n", "\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val path = parts[1].substringBefore('?')
        var range: String? = null
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            if (line.substring(0, colon).trim()
                    .equals("Range", ignoreCase = true)
            ) {
                range = line.substring(colon + 1).trim()
            }
        }
        return ProxyRequest(method, path, range)
    }

    private fun serveUpstream(request: ProxyRequest, output: OutputStream) {
        val range = sanitizePreviewRangeHeader(request.rangeHeader)
        var current = video.url
        var hops = 0
        // HEAD do player vira HEAD upstream (sem baixar corpo pra
        // descartar); servidor que recusa HEAD (405/501) cai pra GET
        // uma vez, com corpo descartado como antes.
        var useHead = request.method == "HEAD"
        while (true) {
            if (closed) return
            if (!browserPreviewAllowed(current, video.pageUrl)) {
                blockReasonState.record(
                    browserPreviewBlockReason(current, video.pageUrl)
                )
                writeStatus(output, 403, "Forbidden")
                return
            }
            if (resolvesToPrivateFromPublicPage(
                    current, video.pageUrl
                )
            ) {
                // Motivo mapeado NO ponto do bloqueio: nome público
                // resolvendo pra IP privado é LOCAL_FROM_PUBLIC (sem
                // retry), não o NONE que o host textual sugeriria.
                blockReasonState.record(
                    browserPreviewBlockReason(
                        current, video.pageUrl,
                        dnsResolvesToPrivate = true
                    )
                )
                writeStatus(output, 403, "Forbidden")
                return
            }
            var conn: HttpURLConnection? = null
            var headWritten = false
            try {
                conn = (URL(current).openConnection()
                    as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    if (useHead) requestMethod = "HEAD"
                    previewUpstreamHeaders(headers, current, range)
                        .forEach { (k, v) -> setRequestProperty(k, v) }
                }
                activeUpstreams += conn
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    val location = conn.getHeaderField("Location")
                    val next = location?.let {
                        try {
                            URI(current).resolve(it).toString()
                        } catch (_: Exception) {
                            null
                        }
                    }
                    if (next == null || hops >= MAX_REDIRECT_HOPS ||
                        !previewHopAllowed(current, next, video.pageUrl)
                    ) {
                        // Redirect só-para-o-player pra downgrade/LAN
                        // morre aqui: 403 pro player, motivo pra UI.
                        blockReasonState.record(
                            if (next != null) {
                                browserPreviewBlockReason(
                                    next, video.pageUrl
                                )
                            } else {
                                BrowserPreviewBlockReason.NOT_ALLOWED
                            }
                        )
                        writeStatus(output, 403, "Forbidden")
                        return
                    }
                    current = next
                    hops++
                    continue
                }
                if (useHead && (code == 405 || code == 501)) {
                    // Servidor sem HEAD: GET descartando o corpo.
                    useHead = false
                    continue
                }
                if (code != 200 && code != 206 && code != 416) {
                    writeStatus(output, 502, "Bad Gateway")
                    return
                }
                if (!previewContentEncodingAcceptable(
                        conn.getHeaderField("Content-Encoding")
                    )
                ) {
                    // Pedimos identity; gzip apesar disso não é
                    // servível com Length/Range do codificado.
                    writeStatus(output, 502, "Bad Gateway")
                    return
                }
                val contentType = sanitizePreviewResponseHeader(
                    conn.contentType
                )
                if (isPlaylistContentType(contentType)) {
                    blockReasonState.record(
                        BrowserPreviewBlockReason.PLAYLIST_DISGUISED
                    )
                    writeStatus(output, 403, "Forbidden")
                    return
                }
                if (code == 416) {
                    writeResponseHead(
                        output, 416, "Range Not Satisfiable",
                        contentType = "text/plain",
                        contentLength = 0L,
                        contentRange = sanitizePreviewResponseHeader(
                            conn.getHeaderField("Content-Range")
                        ),
                        acceptRanges = "bytes"
                    )
                    return
                }
                val upstream = if (useHead) null else conn.inputStream
                // Magic bytes de playlist disfarçada sempre que o
                // Range PEDIDO começa em 0 (ou busca cheia), sem
                // confiar no Content-Range declarado: upstream que
                // pede 0, declara início != 0 e entrega #EXTM3U no
                // byte 0 não pula a checagem. A varredura pula
                // padding/comentário até o teto (prefixo fixo curto
                // escapava); HEAD não tem corpo pra varrer — o GET
                // seguinte do player varre.
                var prefix = ByteArray(0)
                if (upstream != null &&
                    previewPlaylistScanRequired(range)
                ) {
                    val scan = readPlaylistScanPrefix(upstream)
                    prefix = scan.bytes
                    if (scan.verdict ==
                        PlaylistPrefixVerdict.PLAYLIST
                    ) {
                        blockReasonState.record(
                            BrowserPreviewBlockReason
                                .PLAYLIST_DISGUISED
                        )
                        writeStatus(output, 403, "Forbidden")
                        return
                    }
                }
                val contentLength = conn.contentLengthLong
                    .takeIf { it >= 0 }
                writeResponseHead(
                    output, code,
                    if (code == 206) "Partial Content" else "OK",
                    contentType = contentType ?: "application/octet-stream",
                    contentLength = contentLength,
                    contentRange = if (code == 206) {
                        sanitizePreviewResponseHeader(
                            conn.getHeaderField("Content-Range")
                        )
                    } else {
                        null
                    },
                    acceptRanges = if (code == 206 ||
                        sanitizePreviewResponseHeader(
                            conn.getHeaderField("Accept-Ranges")
                        )?.contains("bytes", ignoreCase = true) == true
                    ) {
                        "bytes"
                    } else {
                        null
                    }
                )
                headWritten = true
                // Sucesso NÃO zera motivo de bloqueio: pedido
                // concorrente servido apagava o motivo de outro
                // barrado antes do onError ler. Motivo só sai em nova
                // tentativa explícita (proxy novo no retry).
                if (request.method == "HEAD") return
                if (prefix.isNotEmpty()) output.write(prefix)
                if (upstream != null) copyStream(upstream, output)
                output.flush()
                return
            } catch (_: Exception) {
                // 502 só antes do cabeçalho: depois dele, anexar status
                // corromperia o stream que o player já está lendo.
                if (!closed && !headWritten) {
                    try {
                        writeStatus(output, 502, "Bad Gateway")
                    } catch (_: Exception) {
                    }
                }
                return
            } finally {
                conn?.let {
                    activeUpstreams -= it
                    try { it.disconnect() } catch (_: Exception) { }
                }
            }
        }
    }

    private fun copyStream(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        while (!closed) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
        }
    }

    private fun writeStatus(output: OutputStream, code: Int, reason: String) {
        writeResponseHead(
            output, code, reason,
            contentType = "text/plain", contentLength = 0L,
            contentRange = null, acceptRanges = null
        )
    }

    private fun writeResponseHead(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        contentLength: Long?,
        contentRange: String?,
        acceptRanges: String?
    ) {
        val head = buildString {
            append("HTTP/1.1 ").append(code).append(' ')
                .append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            if (contentLength != null) {
                append("Content-Length: ").append(contentLength)
                    .append("\r\n")
            }
            if (contentRange != null) {
                append("Content-Range: ").append(contentRange)
                    .append("\r\n")
            }
            if (acceptRanges != null) {
                append("Accept-Ranges: ").append(acceptRanges)
                    .append("\r\n")
            }
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(head.toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    private companion object {
        const val BACKLOG: Int = 8
        const val MAX_CONNECTIONS: Int = 4
        const val MAX_REDIRECT_HOPS: Int = 3
        const val MAX_REQUEST_HEADER_BYTES: Int = 16 * 1024
        const val STREAM_BUFFER_BYTES: Int = 64 * 1024
        const val REQUEST_READ_TIMEOUT_MS: Int = 15_000
        const val CONNECT_TIMEOUT_MS: Int = 10_000
        const val READ_TIMEOUT_MS: Int = 30_000
        val REDIRECT_CODES: IntArray =
            intArrayOf(301, 302, 303, 307, 308)
    }
}
