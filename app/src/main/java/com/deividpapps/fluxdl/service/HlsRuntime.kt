package com.deividpapps.fluxdl.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import android.util.Log
import com.deividpapps.fluxdl.data.HlsByteRange
import com.deividpapps.fluxdl.data.HlsContainer
import com.deividpapps.fluxdl.data.HlsException
import com.deividpapps.fluxdl.data.HlsInitSegment
import com.deividpapps.fluxdl.data.HlsKey
import com.deividpapps.fluxdl.data.HlsMediaPlaylist
import com.deividpapps.fluxdl.data.HlsParsedPlaylist
import com.deividpapps.fluxdl.data.HlsSegment
import com.deividpapps.fluxdl.data.HlsVariant
import com.deividpapps.fluxdl.data.AndroidCookieProvider
import com.deividpapps.fluxdl.data.OutputTargets
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.formatSpeed
import com.deividpapps.fluxdl.data.hlsDisplayUrl
import com.deividpapps.fluxdl.data.hlsEstimatedBytes
import com.deividpapps.fluxdl.data.hlsHeadersForTarget
import com.deividpapps.fluxdl.data.hlsContentRangeMatches
import com.deividpapps.fluxdl.data.hlsByteRangeSane
import com.deividpapps.fluxdl.data.hlsCookieAllowedForHop
import com.deividpapps.fluxdl.data.hlsFirstSegmentSignatureOk
import com.deividpapps.fluxdl.data.hlsHeadersAfterRedirectHop
import com.deividpapps.fluxdl.data.hlsInitSignatureOk
import com.deividpapps.fluxdl.data.hlsOriginKey
import com.deividpapps.fluxdl.data.hlsSegmentSignatureOk
import com.deividpapps.fluxdl.data.hlsIvBytes
import com.deividpapps.fluxdl.data.hlsSniffContainer
import com.deividpapps.fluxdl.data.hlsSourceAllowed
import com.deividpapps.fluxdl.data.hlsVariantLabel
import com.deividpapps.fluxdl.data.HlsCookieCacheEntry
import com.deividpapps.fluxdl.data.HlsDnsCacheEntry
import com.deividpapps.fluxdl.data.hlsCookieCacheFresh
import com.deividpapps.fluxdl.data.hlsDnsCacheFresh
import com.deividpapps.fluxdl.data.hlsDoneBytesAfterDiscardingPiece
import com.deividpapps.fluxdl.data.hlsNextPersistGeneration
import com.deividpapps.fluxdl.data.hlsProgressOverlaysState
import com.deividpapps.fluxdl.data.hlsPruneUnusedPieces
import com.deividpapps.fluxdl.data.hlsShouldRefreshKey
import com.deividpapps.fluxdl.data.hlsShouldRetryAfterAuthInvalidation
import com.deividpapps.fluxdl.data.HlsRunOutcome
import com.deividpapps.fluxdl.data.hlsHeadersForAdd
import com.deividpapps.fluxdl.data.hlsHeadersWithoutCookie
import com.deividpapps.fluxdl.data.hlsHttpErrorMessage
import com.deividpapps.fluxdl.data.hlsInspectDroppedCookie
import com.deividpapps.fluxdl.data.hlsReferencedInitIndices
import com.deividpapps.fluxdl.data.hlsReferencedKeyIndices
import com.deividpapps.fluxdl.data.hlsRunFailureOutcome
import com.deividpapps.fluxdl.data.hlsShouldCleanOrphanHlsState
import com.deividpapps.fluxdl.data.hlsShouldDiscardCapturedCookie
import com.deividpapps.fluxdl.data.isSameHostNoDowngrade
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.isLocalOrPrivateHost
import com.deividpapps.fluxdl.data.CapturedLinkKind
import com.deividpapps.fluxdl.data.linkDedupeKey
import com.deividpapps.fluxdl.data.sha256Hex
import com.deividpapps.fluxdl.data.parseHlsPlaylist
import com.deividpapps.fluxdl.data.sanitizeFileName
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.util.Collections
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Motor HLS em Kotlin, frente separada como o torrent: o motor Rust
 * HTTP e o torrent não são tocados (nenhuma mudança de UniFFI), e o
 * HLS reusa a política de destino/headers do navegador
 * ([hlsHeadersForTarget]), o background compartilhado
 * (DownloadRuntime.ensureBackground) e a lista de downloads existente
 * (UiDownload com id "hls-...").
 *
 * Formato final honesto, sem fingir MP4:
 * - segmentos TS concatenados viram .ts (toca em VLC, MX Player e
 *   afins; o player padrão/galeria nem sempre abre TS);
 * - fMP4 (EXT-X-MAP) vira .mp4 fragmentado de verdade (init +
 *   segmentos, como o servidor entregou);
 * - AAC/MP3 puros viram .aac/.mp3.
 * Remux TS→MP4 via MediaExtractor/MediaMuxer foi descartado neste
 * ciclo: depende do codec (H.264/AAC ok, HEVC/AC-3 falham por
 * aparelho), exige reescrever timestamps/B-frames e, sem aparelho
 * para provar, entregaria MP4 quebrado com nome bonito. Biblioteca
 * de mux (ffmpeg) é pesada e licença incompatível com o rumo F-Droid.
 *
 * Estado persistido em filesDir/hls/<id>/ (app-privado): segmentos já
 * baixados não rebaixam após morte do processo; URLs/headers com
 * token vivem só aí, nunca em UI/log (a UI vê [hlsDisplayUrl]).
 *
 * Limites declarados: 1 conexão por vídeo HLS (segmentos em ordem,
 * até 2 vídeos ao mesmo tempo), sem limite de velocidade do motor
 * HTTP, proxy das Configurações não é aplicado (com proxy ligado o
 * HLS recusa em vez de vazar direto), legendas separadas não são
 * baixadas, DASH é o próximo ciclo.
 */
object HlsRuntime {

    private const val TAG = "FluxDL"
    private const val MAX_CONCURRENT_HLS = 2
    private const val MAX_REDIRECTS = 5
    private const val SEGMENT_ATTEMPTS = 5
    private const val PLAYLIST_MAX_BYTES = 4_000_000
    private const val KEY_MAX_BYTES = 4_096

    // Teto por pedaço (segmento/init) sem tamanho declarado: playlist
    // hostil não enche o disco com um "segmento" infinito. Byte-range
    // já tem tamanho exato conferido; 1 GiB é folga larga p/ segmento
    // real (segundos de vídeo) e p/ init fMP4.
    private const val MAX_PIECE_BYTES = 1_073_741_824L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val jobs = linkedMapOf<String, HlsJob>()

    /**
     * Exclusões pedidas antes da carga persistida terminar: o job
     * carrega (para o delete achar estado/arquivo), mas NÃO
     * auto-retoma — excluir não pode baixar mais um pedaço antes
     * de sumir. Guardado por [lock].
     */
    private val pendingDeleteIds = mutableSetOf<String>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var loaded = false

    /**
     * Carga do estado persistido compartilhada: quem chama
     * startIfPersisted recebe ESTE Deferred e o join espera a carga
     * de verdade (antes loaded=true era marcado antes de carregar e
     * o join retornava com a lista vazia — pause pós-morte virava
     * no-op). Guardado por [lock].
     */
    private var loadDeferred: Deferred<Unit>? = null

    private val _downloads = MutableStateFlow<List<UiDownload>>(emptyList())
    val downloads: StateFlow<List<UiDownload>> = _downloads.asStateFlow()

    private val _hasActive = MutableStateFlow(false)

    /** HLS pendente: FGS/job de background não podem encerrar. */
    val hasActive: StateFlow<Boolean> = _hasActive.asStateFlow()

    /** Resultado da inspeção da playlist para a folha de qualidade. */
    data class InspectResult(
        val sourceUrl: String,
        val finalUrl: String,
        /** Variantes da master (null = playlist já é a de segmentos). */
        val variants: List<HlsVariant>?,
        val hasSeparateAudio: Boolean,
        /** Media playlist já parseada quando a fonte é direta. */
        val media: HlsMediaPlaylist?,
        /**
         * Headers que de fato funcionaram na inspeção (sem o Cookie
         * capturado recusado, quando houve descarte). O add parte
         * deles — persistir os originais regravava o cookie velho.
         * Só memória, como os headers capturados; nunca exibido
         * em tela nem logado.
         */
        val effectiveHeaders: Map<String, String>,
        /** A inspeção descartou o Cookie capturado por 401/403. */
        val cookieDroppedInInspect: Boolean
    )

    private class HttpStatusException(
        val code: Int,
        /** 401/403 invalidou cookie de origem cacheado: 1 retry. */
        val cookieInvalidated: Boolean = false
    ) : IOException("http $code")

    private class BlockedTargetException : IOException("destino bloqueado")

    /** DNS falhou agora (transitório): retry, sem cachear como privado. */
    private class DnsResolutionException : IOException("dns")

    /** Pausa/cancelamento/exclusão durante a montagem. */
    private class AssemblyStoppedException : IOException("montagem parada")

    /**
     * Proxy ligado quando a rebusca de chave precisaria de rede:
     * PAUSED de verdade (nunca FAILED com mensagem de pausa).
     */
    private class ProxyPausedException : Exception("proxy")

    private val defaultCookieProvider = AndroidCookieProvider()

    private fun cookieProviderOrDefault(
        provider: ((String) -> String?)?
    ): (String) -> String? =
        provider ?: { url -> defaultCookieProvider.cookieForUrl(url) }

    private class IncompleteException : IOException("corpo incompleto")

    /**
     * Pedaço baixado com assinatura inválida (HTML de erro com 200,
     * padding que não fecha): transitório para o retry rebaixar —
     * o .bin inválido é apagado antes, nunca conta como pronto.
     */
    private class InvalidPieceException : IOException("pedaço inválido")

    // -----------------------------------------------------------------
    // Inspeção e adição
    // -----------------------------------------------------------------

    /**
     * Busca e parseia a playlist (master ou media) para a UI oferecer
     * qualidade. Erros já humanos ([HlsException] ou texto PT-BR).
     */
    suspend fun inspect(
        context: Context,
        url: String,
        headers: Map<String, String>,
        pageUrl: String,
        cookieProvider: ((String) -> String?)? = null
    ): InspectResult = withContext(Dispatchers.IO) {
        rememberContext(context)
        refuseIfProxyConfigured()
        if (!hlsSourceAllowed(url, pageUrl)) {
            throw BlockedTargetException()
        }
        val result = fetchBytesWithCookieRetry(
            url = url,
            anchorUrl = url,
            pageUrl = pageUrl,
            headers = headers,
            cookieProvider = cookieProviderOrDefault(cookieProvider)
        )
        val fetched = result.fetched
        // Headers efetivos viajam no resultado: se a inspeção
        // descartou o cookie capturado recusado, o add não pode
        // voltar aos headers originais e persistir o cookie velho.
        val cookieDropped = hlsInspectDroppedCookie(
            headers, result.headers
        )
        val text = String(fetched.bytes, Charsets.UTF_8)
        when (val parsed = parseHlsPlaylist(text, fetched.finalUrl)) {
            is HlsParsedPlaylist.Master -> InspectResult(
                sourceUrl = url,
                finalUrl = fetched.finalUrl,
                variants = parsed.playlist.variants,
                hasSeparateAudio = parsed.playlist.hasSeparateAudio,
                media = null,
                effectiveHeaders = result.headers,
                cookieDroppedInInspect = cookieDropped
            )
            is HlsParsedPlaylist.Media -> InspectResult(
                sourceUrl = url,
                finalUrl = fetched.finalUrl,
                variants = null,
                hasSeparateAudio = false,
                media = parsed.playlist,
                effectiveHeaders = result.headers,
                cookieDroppedInInspect = cookieDropped
            )
        }
    }

    /**
     * Cria o download HLS: busca a media playlist da variante escolhida
     * (ou usa a direta já inspecionada), persiste o estado e enfileira.
     * Devolve o id "hls-...".
     */
    suspend fun add(
        context: Context,
        inspect: InspectResult,
        variant: HlsVariant?,
        headers: Map<String, String>,
        pageUrl: String,
        fileNameBase: String,
        cookieProvider: ((String) -> String?)? = null
    ): String = withContext(Dispatchers.IO) {
        val app = rememberContext(context)
        val settings = DownloadRuntime.settingsStore?.current
        refuseIfProxyConfigured()
        if (variant?.requiresSeparateAudio == true) {
            throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "Nesta qualidade o áudio vem separado do vídeo e o " +
                    "FluxDL ainda não junta as duas trilhas. Escolha " +
                    "outra qualidade."
            )
        }
        val media: HlsMediaPlaylist
        val mediaUrl: String
        // Base são os headers EFETIVOS da inspeção (cookie recusado
        // já descartado lá), com os frescos por cima sem reintroduzir
        // o cookie descartado — nos dois caminhos: playlist direta
        // persiste esta base, e a busca da variante (inclusive
        // cross-host, onde o capturado nem viajaria p/ ser
        // descartado) parte dela. Cookie recusado na busca da
        // variante também é descartado: o job não nasce persistindo
        // o cookie velho.
        val baseHeaders = hlsHeadersForAdd(
            inspectEffectiveHeaders = inspect.effectiveHeaders,
            freshHeaders = headers,
            cookieDroppedInInspect = inspect.cookieDroppedInInspect
        )
        var effectiveHeaders = baseHeaders
        if (variant != null) {
            val result = fetchBytesWithCookieRetry(
                url = variant.url,
                anchorUrl = inspect.sourceUrl,
                pageUrl = pageUrl,
                headers = baseHeaders,
                cookieProvider = cookieProviderOrDefault(cookieProvider)
            )
            effectiveHeaders = result.headers
            val fetched = result.fetched
            mediaUrl = fetched.finalUrl
            media = when (
                val parsed = parseHlsPlaylist(
                    String(fetched.bytes, Charsets.UTF_8), fetched.finalUrl
                )
            ) {
                is HlsParsedPlaylist.Media -> parsed.playlist
                is HlsParsedPlaylist.Master -> throw HlsException(
                    com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                    "A qualidade escolhida apontou para outra lista de " +
                        "qualidades, não para o vídeo. Tente outra " +
                        "qualidade."
                )
            }
        } else {
            media = inspect.media ?: throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "Escolha uma qualidade para baixar o vídeo."
            )
            mediaUrl = inspect.finalUrl
        }

        val id = "hls-" + UUID.randomUUID().toString()
        val job = HlsJob(
            id = id,
            dir = File(hlsRoot(app), id.removePrefix("hls-")),
            sourceUrl = inspect.sourceUrl,
            mediaUrl = mediaUrl,
            pageUrl = pageUrl,
            headers = effectiveHeaders,
            fileNameBase = fileNameBase,
            variantLabel = variant?.let { hlsVariantLabel(it) }
                ?: "Qualidade única",
            bandwidthBps = variant?.let {
                it.averageBandwidthBps ?: it.bandwidthBps
            } ?: 0L,
            container = media.container,
            segments = media.segments,
            keys = media.keys,
            inits = media.inits,
            totalDurationSeconds = media.totalDurationSeconds,
            knownBytes = media.knownBytes,
            safTreeUri = settings?.safTreeUri.orEmpty(),
            createdAtMs = System.currentTimeMillis(),
            status = "QUEUED"
        )
        job.cookieProvider = cookieProviderOrDefault(cookieProvider)
        job.dir.mkdirs()
        persist(job)
        synchronized(lock) { jobs[id] = job }
        publish()
        startWorker(app, job)
        DownloadRuntime.ensureBackground(app, force = true)
        id
    }

    private val proxyPausedMessage =
        "Pausado porque o proxy foi ligado nas Configurações e o " +
            "vídeo HLS ainda não baixa pelo proxy, para não vazar " +
            "fora dele. Desligue o proxy e retome."

    private fun proxyConfigured(): Boolean =
        !DownloadRuntime.settingsStore?.current?.proxy.isNullOrBlank()

    private fun refuseIfProxyConfigured() {
        if (proxyConfigured()) {
            throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "Com proxy ligado nas Configurações o vídeo HLS ainda " +
                    "não baixa, para não vazar fora do proxy. Desligue " +
                    "o proxy ou baixe um arquivo direto."
            )
        }
    }

    // -----------------------------------------------------------------
    // Ações (mesma semântica da lista de downloads)
    // -----------------------------------------------------------------

    /**
     * Ação pedida antes da carga persistida terminar (notificação
     * pós-morte do processo): espera a carga e reaplica, em vez de
     * virar no-op porque o job ainda não entrou no mapa. Só uma vez:
     * depois da carga, job ausente é ausente de verdade.
     */
    private fun deferUntilLoaded(id: String, action: (String) -> Unit): Boolean {
        val deferred = synchronized(lock) {
            if (jobs.containsKey(id) || loaded) {
                null
            } else {
                loadDeferred?.takeIf { it.isActive }
            }
        } ?: return false
        scope.launch {
            runCatching { deferred.join() }
            action(id)
        }
        return true
    }

    /**
     * Cancelamento limpa segredo de verdade: chaves em disco, headers
     * e cookies em memória somem (o estado persistido já é limpo pelo
     * scrub). Segmentos ficam até a exclusão do item.
     */
    private fun cleanupJobSecrets(job: HlsJob) {
        // Caches são tocados pelo worker e pela UI (pausar/cancelar):
        // toda operação composta roda sob o monitor do próprio mapa.
        synchronized(job.cookieCache) { job.cookieCache.clear() }
        synchronized(job.dnsCache) { job.dnsCache.clear() }
        job.headers = emptyMap()
        job.cookieProvider = null
        job.dir.listFiles()?.forEach { file ->
            if (file.name.startsWith("key-")) file.delete()
        }
    }

    /** Aplica CANCELLED (lock do job já segurado pelo chamador). */
    private fun applyCancelledLocked(job: HlsJob) {
        job.status = "CANCELLED"
        job.cancelRequested = false
        job.pauseRequested = false
        job.speedBps = 0L
        job.waitingWifi = false
        cleanupJobSecrets(job)
        persist(job)
    }

    fun pause(id: String) {
        if (deferUntilLoaded(id) { pause(it) }) return
        val job = synchronized(lock) { jobs[id] } ?: return
        synchronized(job.lock) {
            if (job.status !in setOf("QUEUED", "DOWNLOADING", "VERIFYING")) {
                return
            }
            job.pauseRequested = true
            job.currentConnection?.disconnect()
            if (job.worker?.isActive != true) {
                job.status = "PAUSED"
                job.pauseRequested = false
                persist(job)
            }
        }
        publish()
    }

    fun resume(id: String) {
        if (deferUntilLoaded(id) { resume(it) }) return
        val app = appContext ?: return
        val job = synchronized(lock) { jobs[id] } ?: return
        synchronized(job.lock) {
            if (job.status !in setOf("PAUSED", "FAILED", "CANCELLED")) return
            // Só chave referenciada conta como faltando: declaração
            // solta sem arquivo não bloqueia a retomada.
            val keyMissing = hlsReferencedKeyIndices(job.segments)
                .any { job.keyFile(it).length() != 16L }
            if (job.secretsScrubbed &&
                (job.segmentsDone < job.segments.size || keyMissing)
            ) {
                // Cancelado limpa URLs/headers do estado: retomar
                // exigiria o link de novo, não fingimos que dá.
                job.status = "FAILED"
                job.error = "Este item foi cancelado e os endereços " +
                    "foram limpos por segurança. Exclua e baixe de " +
                    "novo pela página."
                persist(job)
                publish()
                return
            }
            if (proxyConfigured() &&
                job.segmentsDone < job.segments.size
            ) {
                job.status = "PAUSED"
                job.error = proxyPausedMessage
                persist(job)
                publish()
                return
            }
            job.pauseRequested = false
            job.cancelRequested = false
            job.error = null
            job.status = "QUEUED"
            if (job.cookieProvider == null) {
                job.cookieProvider = cookieProviderOrDefault(null)
            }
            persist(job)
        }
        publish()
        startWorker(app, job)
        DownloadRuntime.ensureBackground(app, force = true)
    }

    fun retry(id: String) = resume(id)

    fun cancel(id: String) {
        if (deferUntilLoaded(id) { cancel(it) }) return
        val job = synchronized(lock) { jobs[id] } ?: return
        synchronized(job.lock) {
            if (job.status in setOf("COMPLETED", "CANCELLED")) return
            job.cancelRequested = true
            job.currentConnection?.disconnect()
            if (job.worker?.isActive != true) {
                applyCancelledLocked(job)
            }
        }
        publish()
    }

    /**
     * Exclui o item e o estado/segmentos; com [deleteFile], apaga
     * também o arquivo final. Falha ao apagar o arquivo é erro humano
     * (o item já saiu da lista), igual ao motor HTTP.
     */
    fun delete(id: String, deleteFile: Boolean) {
        // Pré-carga (notificação pós-morte): defere como pause/
        // resume em vez de no-op — senão o item excluído ressurgia
        // quando a carga terminava. A marca impede a auto-retomada
        // durante a carga; o delete deferido roda logo após o join.
        // Falha ao apagar o arquivo final nesse caminho deferido
        // não tem chamador para receber o erro: fica no log.
        val willDefer = synchronized(lock) {
            !jobs.containsKey(id) && !loaded &&
                loadDeferred?.isActive == true
        }
        if (willDefer) {
            synchronized(lock) { pendingDeleteIds += id }
            if (deferUntilLoaded(id) { deferredId ->
                    runCatching { delete(deferredId, deleteFile) }
                        .onFailure {
                            Log.w(
                                TAG,
                                "exclusão HLS deferida falhou " +
                                    "(${it.javaClass.simpleName})"
                            )
                        }
                }
            ) {
                return
            }
            synchronized(lock) { pendingDeleteIds -= id }
        }
        val app = appContext
        val job = synchronized(lock) {
            pendingDeleteIds -= id
            jobs.remove(id)
        }
        publish()
        if (job == null) return
        synchronized(job.lock) {
            job.deleted = true
            job.cancelRequested = true
            job.currentConnection?.disconnect()
        }
        job.worker?.cancel()
        // Espera curta o worker soltar os arquivos antes de apagar a
        // pasta (delete chamado de IO pelo ViewModel).
        val deadline = System.currentTimeMillis() + 3_000
        while (job.worker?.isActive == true &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(25)
        }
        job.dir.deleteRecursively()
        if (deleteFile && app != null &&
            (job.outputUri != null || job.outputPath != null)
        ) {
            val removed = OutputTargets(app)
                .deleteOutput(job.outputUri, job.outputPath)
            if (!removed) {
                throw IllegalStateException(
                    "O download foi excluído, mas o arquivo não pôde " +
                        "ser apagado. Apague-o manualmente na pasta."
                )
            }
        }
        app?.let { DownloadRuntime.ensureBackground(it, force = true) }
    }

    /** Id do HLS baixando p/ botões pausar/cancelar da notificação. */
    fun notificationActionId(): String? =
        _downloads.value.firstOrNull { it.isActive }?.id

    /** HLS só na fila: entra na contagem de fila, não finge baixar. */
    fun notificationQueuedCount(): Int =
        _downloads.value.count { it.status == "QUEUED" }

    /**
     * Resumo do HLS BAIXANDO (DOWNLOADING/VERIFYING) para a
     * notificação; QUEUED sozinho não vira título de download ativo.
     */
    fun notificationSummary(): String? {
        val active = _downloads.value.filter { it.isActive }
        if (active.isEmpty()) return null
        val first = active.first()
        return if (active.size == 1) {
            "${first.fileName} • ${formatSpeed(first.speedBps)} • " +
                "segmento ${first.segmentsDone} de ${first.segmentsTotal}"
        } else {
            "${active.size} vídeos HLS • " +
                formatSpeed(active.sumOf { it.speedBps })
        }
    }

    // -----------------------------------------------------------------
    // Persistência e retomada
    // -----------------------------------------------------------------

    private fun hlsRoot(context: Context): File =
        File(context.filesDir, "hls")

    private fun rememberContext(context: Context): Context {
        val app = context.applicationContext
        appContext = app
        DownloadRuntime.prepare(app)
        return app
    }

    /**
     * Carrega o estado persistido (morte do processo/boot) e retoma o
     * que estava pendente se o usuário permitiu a retomada automática.
     * Quem nunca baixou HLS não paga nada além de listar a pasta.
     */
    fun startIfPersisted(context: Context): Job {
        val app = rememberContext(context)
        synchronized(lock) {
            loadDeferred?.let { return it }
            val deferred = scope.async {
                try {
                    loadPersisted(app)
                } catch (e: Exception) {
                    // Carga parcial não envenena o Deferred: join
                    // retorna e ações valem p/ o que carregou.
                    Log.w(
                        TAG,
                        "carga HLS falhou (${e.javaClass.simpleName})"
                    )
                    synchronized(lock) { loaded = true }
                }
                if (_hasActive.value) {
                    DownloadRuntime.ensureBackground(app, force = true)
                }
            }
            loadDeferred = deferred
            return deferred
        }
    }

    private fun loadPersisted(app: Context) {
        synchronized(lock) {
            if (loaded) return
        }
        val root = hlsRoot(app)
        val dirs = root.listFiles()?.filter { it.isDirectory }
            ?: emptyList()
        val autoResume =
            DownloadRuntime.settingsStore?.current?.autoResume ?: true
        for (dir in dirs) {
            // Estado inválido não some mudo nem fica órfão relido a
            // cada boot com URLs/headers dentro: registra (só o nome
            // UUID da pasta e a classe do erro, nunca segredo) e
            // limpa quando a invalidade é definitiva e a pasta não é
            // uma adição em andamento ([hlsShouldCleanOrphanHlsState]).
            var definitivelyInvalid = false
            val job = try {
                readJob(dir).also { definitivelyInvalid = it == null }
            } catch (e: IllegalArgumentException) {
                // Base64/estado corrompido: não se conserta sozinho.
                definitivelyInvalid = true
                Log.w(
                    TAG,
                    "estado HLS corrompido dir=${dir.name} " +
                        "(${e.javaClass.simpleName})"
                )
                null
            } catch (e: Exception) {
                // Leitura pode ser transitória (IO): mantém e tenta
                // no próximo boot, sem apagar download recuperável.
                Log.w(
                    TAG,
                    "estado HLS ilegível mantido dir=${dir.name} " +
                        "(${e.javaClass.simpleName})"
                )
                null
            }
            if (job == null) {
                cleanOrphanStateDir(dir, definitivelyInvalid)
                continue
            }
            val alreadyLoaded = synchronized(lock) {
                if (jobs.containsKey(job.id)) {
                    true
                } else {
                    jobs[job.id] = job
                    false
                }
            }
            // Adição concorrente já registrou este job: o objeto
            // lido do disco é duplicado e não ganha worker próprio.
            if (alreadyLoaded) continue
            job.cookieProvider = cookieProviderOrDefault(null)
            // Exclusão pedida pré-carga: carrega p/ o delete achar,
            // mas não auto-retoma nem pausa-persiste por cima.
            val pendingDelete = synchronized(lock) {
                job.id in pendingDeleteIds
            }
            val shouldRun = !pendingDelete && job.status in
                setOf("QUEUED", "DOWNLOADING", "VERIFYING")
            if (shouldRun && proxyConfigured() &&
                job.segmentsDone < job.segments.size
            ) {
                job.status = "PAUSED"
                job.error = proxyPausedMessage
                persist(job)
            } else if (shouldRun && autoResume) {
                job.status = "QUEUED"
                persist(job)
                // Delete que chegou durante a carga já removeu o
                // job do mapa: não inicia worker de item excluído.
                val stillPresent = synchronized(lock) {
                    jobs[job.id] === job
                }
                if (stillPresent && !job.deleted) {
                    startWorker(app, job)
                }
            } else if (shouldRun) {
                job.status = "PAUSED"
                persist(job)
            }
        }
        // Só agora a carga terminou: join/ações deferidas enxergam
        // todos os jobs persistidos.
        synchronized(lock) { loaded = true }
        publish()
    }

    /**
     * Limpa a pasta de estado que não virou job, com as guardas de
     * [hlsShouldCleanOrphanHlsState]. Log só com o nome da pasta
     * (UUID) — conteúdo/segredo nunca vai para o log.
     */
    private fun cleanOrphanStateDir(
        dir: File,
        definitivelyInvalid: Boolean
    ) {
        val jobAlreadyLoaded = synchronized(lock) {
            jobs.values.any { it.dir.name == dir.name }
        }
        val clean = hlsShouldCleanOrphanHlsState(
            dirNameIsUuid = runCatching { UUID.fromString(dir.name) }
                .isSuccess,
            jobAlreadyLoaded = jobAlreadyLoaded,
            definitivelyInvalid = definitivelyInvalid,
            dirAgeMs = System.currentTimeMillis() - dir.lastModified()
        )
        if (clean) {
            val removed = dir.deleteRecursively()
            Log.w(
                TAG,
                "estado HLS inválido removido dir=${dir.name} ok=$removed"
            )
        } else {
            Log.w(TAG, "estado HLS inválido mantido dir=${dir.name}")
        }
    }

    // android.util.Base64 (API 8+): java.util.Base64 exige API 26 e o
    // minSdk é 24. URL_SAFE|NO_WRAP|NO_PADDING = mesmo alfabeto/formato
    // do getUrlEncoder().withoutPadding() usado antes.
    private fun encode(value: String): String =
        android.util.Base64.encodeToString(
            value.toByteArray(Charsets.UTF_8),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or
                android.util.Base64.NO_PADDING,
        )

    private fun decode(value: String): String =
        String(
            android.util.Base64.decode(
                value,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP,
            ),
            Charsets.UTF_8,
        )

    /**
     * Persiste o estado sob o lock do job: delete marca [HlsJob.deleted]
     * sob o mesmo lock, então persist nunca recria state.txt depois da
     * exclusão (tombstone). Ao concluir/cancelar, URLs com token e
     * headers/Cookie são limpos do estado (só resta o exibível).
     */
    private fun persist(job: HlsJob) {
        synchronized(job.lock) {
            if (job.deleted) return
            persistLocked(job)
        }
    }

    /**
     * Geração monotônica carimbada em state.txt E progress.txt:
     * crash entre gravar o estado novo e apagar o progresso velho
     * (ou delete do progresso falhando) não ressuscita status
     * antigo — a leitura só sobrepõe progresso estritamente mais
     * novo que o estado ([hlsProgressOverlaysState]). Chamador
     * segura job.lock (reentrante).
     */
    private fun nextPersistGeneration(job: HlsJob): Long =
        synchronized(job.lock) {
            job.persistGeneration = hlsNextPersistGeneration(
                job.persistGeneration,
                System.currentTimeMillis()
            )
            job.persistGeneration
        }

    /**
     * Progresso com throttle: grava só o progress.txt leve O(1)
     * (status/contadores), nunca o estado inteiro O(n) com todos os
     * segmentos a cada 10 pedaços. Segmentos/URLs são gravados uma
     * vez no state.txt (adição/transição); a leitura sobrepõe o
     * progresso ao estado.
     */
    private fun persistThrottled(job: HlsJob) {
        val now = System.currentTimeMillis()
        if (now - job.lastPersistMs < 5_000 &&
            job.segmentsDone % 10 != 0
        ) {
            return
        }
        job.lastPersistMs = now
        persistProgress(job)
    }

    private fun persistProgress(job: HlsJob) {
        synchronized(job.lock) {
            if (job.deleted) return
            // Concluído/cancelado passa pelo persist completo (scrub).
            if (job.status == "COMPLETED" || job.status == "CANCELLED") {
                return
            }
            try {
                job.dir.mkdirs()
                val sb = StringBuilder()
                fun line(key: String, value: String) {
                    sb.append(key).append('=')
                        .append(encode(value)).append('\n')
                }
                line("status", job.status)
                line("container", job.container.name)
                line("error", job.error.orEmpty())
                line("outputUri", job.outputUri.orEmpty())
                line("outputPath", job.outputPath.orEmpty())
                sb.append("finalBytes=").append(job.finalBytes)
                    .append('\n')
                sb.append("segmentsDone=").append(job.segmentsDone)
                    .append('\n')
                sb.append("generation=")
                    .append(nextPersistGeneration(job)).append('\n')
                val tmp = File(job.dir, "progress.txt.tmp")
                tmp.writeText(sb.toString(), Charsets.UTF_8)
                val target = File(job.dir, "progress.txt")
                if (!tmp.renameTo(target)) {
                    target.writeText(sb.toString(), Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (e: Exception) {
                Log.w(
                    TAG,
                    "persistir progresso HLS falhou " +
                        "(${e.javaClass.simpleName})"
                )
            }
        }
    }

    private fun persistLocked(job: HlsJob) {
        val scrub = job.status == "COMPLETED" ||
            job.status == "CANCELLED"
        if (scrub) job.secretsScrubbed = true
        try {
            job.dir.mkdirs()
            val sb = StringBuilder()
            fun line(key: String, value: String) {
                sb.append(key).append('=').append(encode(value)).append('\n')
            }
            line("id", job.id)
            line(
                "sourceUrl",
                if (scrub) hlsDisplayUrl(job.sourceUrl) else job.sourceUrl
            )
            line(
                "mediaUrl",
                if (scrub) hlsDisplayUrl(job.mediaUrl) else job.mediaUrl
            )
            line(
                "pageUrl",
                if (scrub) hlsDisplayUrl(job.pageUrl) else job.pageUrl
            )
            sb.append("scrubbed=").append(if (scrub) 1 else 0).append('\n')
            line("fileNameBase", job.fileNameBase)
            line("variantLabel", job.variantLabel)
            line("container", job.container.name)
            line("status", job.status)
            line("safTreeUri", job.safTreeUri)
            line("outputUri", job.outputUri.orEmpty())
            line("outputPath", job.outputPath.orEmpty())
            line("error", job.error.orEmpty())
            sb.append("bandwidthBps=").append(job.bandwidthBps).append('\n')
            sb.append("createdAtMs=").append(job.createdAtMs).append('\n')
            sb.append("totalDuration=")
                .append(job.totalDurationSeconds).append('\n')
            sb.append("knownBytes=").append(job.knownBytes ?: -1).append('\n')
            sb.append("finalBytes=").append(job.finalBytes).append('\n')
            sb.append("generation=")
                .append(nextPersistGeneration(job)).append('\n')
            for ((name, value) in if (scrub) emptyMap() else job.headers) {
                sb.append("hdr=").append(encode(name)).append('|')
                    .append(encode(value)).append('\n')
            }
            for (key in job.keys) {
                sb.append("key=")
                    .append(encode(if (scrub) "" else key.url)).append('|')
                    .append(key.ivHex.orEmpty()).append('\n')
            }
            for (init in job.inits) {
                sb.append("init=")
                    .append(encode(if (scrub) "" else init.url)).append('|')
                    .append(init.byteRange?.length ?: -1).append('|')
                    .append(init.byteRange?.offset ?: -1).append('\n')
            }
            for (segment in job.segments) {
                sb.append("seg=")
                    .append(encode(if (scrub) "" else segment.url))
                    .append('|')
                    .append(segment.durationSeconds).append('|')
                    .append(segment.mediaSequence).append('|')
                    .append(segment.byteRange?.length ?: -1).append('|')
                    .append(segment.byteRange?.offset ?: -1).append('|')
                    .append(segment.keyIndex).append('|')
                    .append(segment.ivHex.orEmpty()).append('|')
                    .append(segment.initIndex).append('\n')
            }
            val tmp = File(job.dir, "state.txt.tmp")
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            val target = File(job.dir, "state.txt")
            if (!tmp.renameTo(target)) {
                target.writeText(sb.toString(), Charsets.UTF_8)
                tmp.delete()
            }
            // Estado completo é mais novo que qualquer progresso
            // leve anterior (geração maior): mesmo se este delete
            // falhar ou o processo morrer antes dele, a leitura
            // ignora o progresso velho — status antigo não volta.
            File(job.dir, "progress.txt").delete()
        } catch (e: Exception) {
            // Estado não persistido = retomada após morte do processo
            // pode perder o item; loga sem dado sensível e segue (o
            // download em memória continua).
            Log.w(TAG, "persistir estado HLS falhou (${e.javaClass.simpleName})")
        }
    }

    private fun readJob(dir: File): HlsJob? {
        val stateFile = File(dir, "state.txt")
        if (!stateFile.isFile) return null
        val fields = mutableMapOf<String, String>()
        val headers = LinkedHashMap<String, String>()
        val keys = mutableListOf<HlsKey>()
        val inits = mutableListOf<HlsInitSegment>()
        val segments = mutableListOf<HlsSegment>()
        for (raw in stateFile.readLines(Charsets.UTF_8)) {
            val eq = raw.indexOf('=')
            if (eq <= 0) continue
            val name = raw.substring(0, eq)
            val value = raw.substring(eq + 1)
            when (name) {
                "hdr" -> {
                    val parts = value.split('|')
                    if (parts.size == 2) headers[decode(parts[0])] = decode(parts[1])
                }
                "key" -> {
                    val parts = value.split('|')
                    if (parts.size == 2) {
                        keys += HlsKey(decode(parts[0]), parts[1].ifBlank { null })
                    }
                }
                "init" -> {
                    val parts = value.split('|')
                    if (parts.size == 3) {
                        val len = parts[1].toLongOrNull() ?: -1
                        val off = parts[2].toLongOrNull() ?: -1
                        val range = if (len > 0 && off >= 0) {
                            HlsByteRange(len, off)
                        } else {
                            null
                        }
                        // Estado adulterado com trecho absurdo não
                        // vira download: range insano invalida o job
                        // (conferido após a leitura).
                        inits += HlsInitSegment(decode(parts[0]), range)
                    }
                }
                "seg" -> {
                    val parts = value.split('|')
                    if (parts.size == 8) {
                        val len = parts[3].toLongOrNull() ?: -1
                        val off = parts[4].toLongOrNull() ?: -1
                        segments += HlsSegment(
                            url = decode(parts[0]),
                            durationSeconds = parts[1].toDoubleOrNull() ?: 0.0,
                            mediaSequence = parts[2].toLongOrNull() ?: 0L,
                            byteRange = if (len > 0 && off >= 0) {
                                HlsByteRange(len, off)
                            } else {
                                null
                            },
                            keyIndex = parts[5].toIntOrNull() ?: -1,
                            ivHex = parts[6].ifBlank { null },
                            initIndex = parts[7].toIntOrNull() ?: -1
                        )
                    }
                }
                else -> fields[name] = value
            }
        }
        fun text(name: String): String =
            fields[name]?.let { runCatching { decode(it) }.getOrDefault("") }
                .orEmpty()
        val id = text("id")
        if (!id.startsWith("hls-") || segments.isEmpty()) return null
        // Tetos também no estado persistido: byte-range/media
        // sequence absurdos (estado adulterado) não são retomados.
        val rangesSane = inits.all {
            it.byteRange == null || hlsByteRangeSane(it.byteRange)
        } && segments.all {
            (it.byteRange == null || hlsByteRangeSane(it.byteRange)) &&
                it.mediaSequence in
                0..com.deividpapps.fluxdl.data.HLS_MAX_MEDIA_SEQUENCE
        }
        if (!rangesSane) return null
        // Estado antigo (anterior à poda no parser) pode trazer
        // KEY/MAP finais não usados: poda e remapeia como o parser
        // faz, recalculando contêiner e knownBytes (os persistidos
        // nasceram do MAP solto: MP4 p/ segmentos TS e tamanho
        // inflado). Recusar o job inteiro aqui fazia o item sumir
        // da lista e a pasta com os segmentos ser apagada como
        // órfã. Null só p/ inválido de verdade: índice fora do
        // limite ou MAP tardio USADO (segmento sem init havendo
        // init referenciado) — esse continua recusado.
        val persistedContainer = runCatching {
            HlsContainer.valueOf(text("container"))
        }.getOrDefault(HlsContainer.UNKNOWN)
        val pruned = hlsPruneUnusedPieces(
            segments = segments,
            keys = keys,
            inits = inits,
            persistedContainer = persistedContainer
        ) ?: return null
        val job = HlsJob(
            id = id,
            dir = dir,
            sourceUrl = text("sourceUrl"),
            mediaUrl = text("mediaUrl"),
            pageUrl = text("pageUrl"),
            headers = headers,
            fileNameBase = text("fileNameBase").ifBlank { "video" },
            variantLabel = text("variantLabel").ifBlank { "Qualidade única" },
            bandwidthBps = fields["bandwidthBps"]?.toLongOrNull() ?: 0L,
            container = pruned.container,
            segments = pruned.segments,
            keys = pruned.keys,
            inits = pruned.inits,
            totalDurationSeconds =
                fields["totalDuration"]?.toDoubleOrNull() ?: 0.0,
            // Recalculado dos byte-ranges podados, nunca o
            // persistido (incluía init não usado).
            knownBytes = pruned.knownBytes,
            safTreeUri = text("safTreeUri"),
            createdAtMs = fields["createdAtMs"]?.toLongOrNull() ?: 0L,
            status = text("status").ifBlank { "PAUSED" }
        )
        job.outputUri = text("outputUri").ifBlank { null }
        job.outputPath = text("outputPath").ifBlank { null }
        job.error = text("error").ifBlank { null }
        job.finalBytes = fields["finalBytes"]?.toLongOrNull() ?: 0L
        job.secretsScrubbed = fields["scrubbed"] == "1" ||
            job.status == "COMPLETED" || job.status == "CANCELLED"
        // Geração do estado completo: a próxima gravação deste job
        // nasce acima dela e de qualquer progresso lido.
        val stateGeneration = fields["generation"]?.toLongOrNull()
        job.persistGeneration = stateGeneration ?: 0L
        // Progresso leve SÓ sobrepõe se for mais novo que o estado
        // completo (geração estritamente maior): crash entre gravar
        // PAUSED/FAILED no state e apagar o progress DOWNLOADING —
        // ou o delete do progress falhando — não ressuscita o
        // status velho nem auto-retoma o que foi pausado/falhou.
        val progressFile = File(dir, "progress.txt")
        val progress = mutableMapOf<String, String>()
        if (progressFile.isFile) {
            runCatching {
                for (raw in progressFile.readLines(Charsets.UTF_8)) {
                    val eq = raw.indexOf('=')
                    if (eq > 0) {
                        progress[raw.substring(0, eq)] =
                            raw.substring(eq + 1)
                    }
                }
            }
        }
        val progressGeneration = progress["generation"]?.toLongOrNull()
        if (progressGeneration != null &&
            progressGeneration > job.persistGeneration
        ) {
            job.persistGeneration = progressGeneration
        }
        if (progressFile.isFile && !job.secretsScrubbed &&
            hlsProgressOverlaysState(stateGeneration, progressGeneration)
        ) {
            fun pText(name: String): String? = progress[name]
                ?.let { runCatching { decode(it) }.getOrNull() }
            pText("status")?.takeIf { it.isNotBlank() }?.let {
                // Progresso nunca conclui/cancela (isso é persist
                // completo com scrub); status assim aqui é velho.
                if (it != "COMPLETED" && it != "CANCELLED") {
                    job.status = it
                }
            }
            pText("container")?.let {
                // Progresso só refina contêiner sem init envolvido
                // (farejamento do UNKNOWN). Com init usado o
                // contêiner é MP4 fragmentado; com todos os inits
                // podados, o do progresso nasceu do mesmo MAP solto
                // que a poda acabou de corrigir — não ressuscita.
                if (inits.isEmpty()) {
                    runCatching { HlsContainer.valueOf(it) }
                        .getOrNull()?.let { c -> job.container = c }
                }
            }
            pText("error")?.let { job.error = it.ifBlank { null } }
            pText("outputUri")?.let {
                job.outputUri = it.ifBlank { null }
            }
            pText("outputPath")?.let {
                job.outputPath = it.ifBlank { null }
            }
            progress["finalBytes"]?.toLongOrNull()?.let {
                job.finalBytes = it
            }
        }
        // Segmentos concluídos são os .bin com tamanho; .part é resto
        // de morte no meio e sai fora.
        dir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".part")) file.delete()
        }
        // Arquivos de chave/init em disco seguem o remapeamento da
        // poda: sem renomear, o índice novo apontava p/ o arquivo
        // do pedaço não usado (ou p/ nenhum) e a montagem usava
        // init/chave errados. Pedaço podado sai do disco.
        remapPieceFiles(dir, "key", pruned.keyRemap, keys.size)
        remapPieceFiles(dir, "init", pruned.initRemap, inits.size)
        if (pruned.keys.size != keys.size ||
            pruned.inits.size != inits.size
        ) {
            // Migra o estado p/ a forma podada já nesta leitura
            // (status/erro/saída do progresso já aplicados acima):
            // sem persistir, a próxima leitura podaria de novo a
            // partir do estado velho e o remapeamento apagaria o
            // arquivo que esta leitura acabou de renomear.
            persist(job)
        }
        job.refreshDoneFromDisk()
        return job
    }

    /**
     * Renomeia key-/init-%05d.bin do índice antigo p/ o novo
     * ([remap] só dos usados) e apaga o arquivo do pedaço podado.
     * Usados vão primeiro p/ nome temporário: o destino pode estar
     * ocupado pelo arquivo não usado que está saindo. Falha ao
     * renomear apaga o destino — rebaixar o pedaço é seguro, usar
     * o pedaço errado não é. Identidade (estado atual) não toca
     * em nada.
     */
    private fun remapPieceFiles(
        dir: File,
        prefix: String,
        remap: Map<Int, Int>,
        originalCount: Int
    ) {
        val identity = remap.size == originalCount &&
            remap.all { (old, new) -> old == new }
        if (identity) return
        val moves = mutableListOf<Pair<File, File>>()
        for (old in 0 until originalCount) {
            val file = File(dir, "$prefix-%05d.bin".format(old))
            val new = remap[old]
            when {
                new == null -> file.delete()
                new != old && file.isFile -> {
                    val tmp = File(dir, "$prefix-%05d.bin.remap".format(old))
                    tmp.delete()
                    if (file.renameTo(tmp)) {
                        moves += tmp to
                            File(dir, "$prefix-%05d.bin".format(new))
                    } else {
                        // Não deixa o arquivo no índice velho: ele
                        // pode ser o índice novo de outro pedaço.
                        file.delete()
                        Log.w(
                            TAG,
                            "remapear pedaço HLS falhou prefixo=$prefix"
                        )
                    }
                }
            }
        }
        for ((tmp, target) in moves) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                Log.w(TAG, "remapear pedaço HLS falhou prefixo=$prefix")
            }
        }
    }

    // -----------------------------------------------------------------
    // Worker
    // -----------------------------------------------------------------

    private class HlsJob(
        val id: String,
        val dir: File,
        val sourceUrl: String,
        val mediaUrl: String,
        val pageUrl: String,
        @Volatile var headers: Map<String, String>,
        val fileNameBase: String,
        val variantLabel: String,
        val bandwidthBps: Long,
        var container: HlsContainer,
        val segments: List<HlsSegment>,
        val keys: List<HlsKey>,
        val inits: List<HlsInitSegment>,
        val totalDurationSeconds: Double,
        val knownBytes: Long?,
        val safTreeUri: String,
        val createdAtMs: Long,
        @Volatile var status: String
    ) {
        val lock = Any()

        // Lidos pelo worker e escritos pela UI (pausar/cancelar/
        // excluir): volatile para a parada ser vista sem depender
        // de um lock que o laço de leitura não segura.
        @Volatile var worker: Job? = null
        @Volatile var pauseRequested = false
        @Volatile var cancelRequested = false
        @Volatile var deleted = false
        var slotClaimed = false
        @Volatile var currentConnection: HttpURLConnection? = null
        var error: String? = null
        var outputUri: String? = null
        var outputPath: String? = null
        var finalBytes: Long = 0L
        var segmentsDone: Int = 0
        var doneBytes: Long = 0L
        var currentSegmentBytes: Long = 0L
        var speedBps: Long = 0L
        var waitingWifi: Boolean = false
        var secretsScrubbed: Boolean = false
        var lastPersistMs: Long = 0L
        var markCompleteFailed: Boolean = false

        /** Última geração gravada/lida (state × progress). */
        var persistGeneration: Long = 0L

        /**
         * Caches com timestamp: TTL + invalidação (nunca eternos).
         * Worker e UI (cleanup ao cancelar/concluir) tocam os dois
         * de threads diferentes: mapa sincronizado para a operação
         * simples e monitor do próprio mapa para a composta
         * (ler-fresco, gravar se não cancelado, limpar).
         */
        val dnsCache: MutableMap<String, HlsDnsCacheEntry> =
            Collections.synchronizedMap(mutableMapOf())
        val cookieCache: MutableMap<String, HlsCookieCacheEntry> =
            Collections.synchronizedMap(mutableMapOf())

        /**
         * Chaves já rebuscadas nesta execução por suspeita de
         * chave errada/rotacionada: uma vez por chave até um
         * segmento validar com ela (sucesso limpa a marca).
         */
        val keyRefreshAttempted = mutableSetOf<Int>()

        /**
         * Cookie por host de destino (CookieManager), só em memória:
         * variante/segmento em CDN diferente do master pode ter
         * cookie próprio da reprodução no navegador. Não persiste —
         * após morte do processo valem os headers guardados.
         */
        @Volatile var cookieProvider: ((String) -> String?)? = null

        fun segmentFile(index: Int): File =
            File(dir, "seg-%05d.bin".format(index))

        fun initFile(index: Int): File =
            File(dir, "init-%05d.bin".format(index))

        fun keyFile(index: Int): File =
            File(dir, "key-%05d.bin".format(index))

        /** Segmento pronto de verdade: byte-range exige tamanho exato. */
        fun isSegmentFileValid(index: Int): Boolean {
            val file = segmentFile(index)
            if (!file.isFile || file.length() <= 0) return false
            val range = segments[index].byteRange ?: return true
            return file.length() == range.length
        }

        fun isInitFileValid(index: Int): Boolean {
            val file = initFile(index)
            if (!file.isFile || file.length() <= 0) return false
            val range = inits[index].byteRange ?: return true
            return file.length() == range.length
        }

        fun refreshDoneFromDisk() {
            var done = 0
            var bytes = 0L
            for (index in segments.indices) {
                val file = segmentFile(index)
                if (isSegmentFileValid(index)) {
                    done++
                    bytes += file.length()
                }
            }
            // Init não referenciado não conta no progresso.
            for (index in hlsReferencedInitIndices(segments)) {
                val file = initFile(index)
                if (isInitFileValid(index)) bytes += file.length()
            }
            segmentsDone = done
            doneBytes = bytes
            currentSegmentBytes = 0L
        }

        val fileName: String
            get() = sanitizeFileName(
                "$fileNameBase.${container.extension}"
            )

        fun totalEstimateBytes(): Long {
            if (status == "COMPLETED" && finalBytes > 0) return finalBytes
            knownBytes?.let { return it }
            val estimate = hlsEstimatedBytes(
                bandwidthBps, totalDurationSeconds
            )
            // Com alguns segmentos baixados, a projeção pelo tamanho
            // real médio é mais honesta que o bitrate declarado.
            if (segmentsDone >= 3 && doneBytes > 0) {
                val projected = doneBytes * segments.size / segmentsDone
                return maxOf(projected, doneBytes + currentSegmentBytes)
            }
            // Sem estimativa (media direta sem bitrate): total 0 =
            // barra indeterminada honesta, nunca 100% no início.
            if (estimate <= 0) return 0L
            return maxOf(estimate, doneBytes + currentSegmentBytes)
        }

        fun toUi(): UiDownload {
            val downloaded = if (status == "COMPLETED" && finalBytes > 0) {
                finalBytes
            } else {
                doneBytes + currentSegmentBytes
            }
            val total = totalEstimateBytes()
            val eta = if (status == "DOWNLOADING" && speedBps > 0 &&
                total > downloaded
            ) {
                (total - downloaded) / speedBps
            } else {
                -1L
            }
            val message = when {
                status == "FAILED" -> null
                status == "PAUSED" && !error.isNullOrBlank() -> error
                waitingWifi ->
                    "Aguardando Wi-Fi para continuar o vídeo HLS."
                status == "COMPLETED" && markCompleteFailed ->
                    "Vídeo HLS pronto, mas ele pode não aparecer na " +
                        "pasta de downloads. Abra o arquivo pelos " +
                        "detalhes deste item."
                status == "COMPLETED" -> completedMessage(container)
                status == "VERIFYING" ->
                    "Juntando os pedaços do vídeo HLS."
                status in setOf("DOWNLOADING", "QUEUED", "PAUSED") ->
                    "Vídeo HLS em partes: segmento $segmentsDone de " +
                        "${segments.size} • $variantLabel"
                else -> null
            }
            return UiDownload(
                id = id,
                url = hlsDisplayUrl(sourceUrl),
                fileName = fileName,
                status = status,
                totalBytes = total,
                downloadedBytes = downloaded,
                speedBps = if (status == "DOWNLOADING") speedBps else 0L,
                etaSeconds = eta,
                // Retomada por segmentos prontos (não rebaixa o que já veio).
                supportsRanges = true,
                etag = null,
                lastModified = null,
                connections = 1,
                connectionsActive = if (status == "DOWNLOADING") 1 else 0,
                priority = 0,
                perItemSpeedBps = 0L,
                error = if (status == "FAILED") error else null,
                message = message,
                outputUri = outputUri,
                outputPath = outputPath,
                expectedSha256 = null,
                actualSha256 = null,
                headersJson = "{}",
                createdAtMs = createdAtMs,
                scheduledAtMs = 0L,
                segmentsTotal = segments.size,
                segmentsDone = segmentsDone,
                // Hash (nunca a URL) p/ clipboard/importação não
                // reoferecer o m3u8 que já está baixando. Limpo o
                // estado, a URL exibível não casa com o link real.
                sourceDedupeHashes = if (secretsScrubbed) {
                    emptyList()
                } else {
                    listOf(sourceUrl, mediaUrl).distinct().map {
                        sha256Hex(
                            linkDedupeKey(CapturedLinkKind.HTTP, it)
                        )
                    }
                },
                logText = buildString {
                    append("Vídeo HLS • ").append(variantLabel).append('\n')
                    append("Segmentos: ").append(segmentsDone)
                        .append(" de ").append(segments.size).append('\n')
                    append("Formato final: ")
                        .append(containerLabel(container))
                    if (totalDurationSeconds > 0) {
                        append('\n').append("Duração declarada: ")
                            .append(totalDurationSeconds.toLong())
                            .append(" segundos")
                    }
                }
            )
        }
    }

    private fun containerLabel(container: HlsContainer): String =
        when (container) {
            HlsContainer.TS -> "TS (abre em VLC, MX Player e afins)"
            HlsContainer.MP4_FRAGMENTED -> "MP4 fragmentado"
            HlsContainer.AAC -> "AAC (áudio)"
            HlsContainer.MP3 -> "MP3 (áudio)"
            HlsContainer.UNKNOWN -> "a confirmar pelos pedaços"
        }

    private fun completedMessage(container: HlsContainer): String =
        when (container) {
            HlsContainer.TS ->
                "Vídeo HLS pronto em TS. Se o player padrão não abrir, " +
                    "use VLC ou MX Player."
            HlsContainer.MP4_FRAGMENTED ->
                "Vídeo HLS pronto em MP4 fragmentado."
            HlsContainer.AAC -> "Áudio HLS pronto em AAC."
            HlsContainer.MP3 -> "Áudio HLS pronto em MP3."
            HlsContainer.UNKNOWN -> "Vídeo HLS pronto."
        }

    private fun publish() {
        val list: List<UiDownload>
        synchronized(lock) {
            list = jobs.values
                .sortedByDescending { it.createdAtMs }
                .map { it.toUi() }
        }
        _downloads.value = list
        _hasActive.value = list.any { isPendingStatus(it.status) }
    }

    private fun startWorker(app: Context, job: HlsJob) {
        synchronized(job.lock) {
            if (job.worker?.isActive == true) return
            job.worker = scope.launch { runJob(app, job) }
        }
    }

    /** Reivindica vaga de concorrência (até 2 vídeos HLS por vez). */
    private fun claimSlot(job: HlsJob): Boolean = synchronized(lock) {
        if (job.slotClaimed) return@synchronized true
        val active = jobs.values.count { it.slotClaimed && it !== job }
        if (active >= MAX_CONCURRENT_HLS) {
            false
        } else {
            job.slotClaimed = true
            true
        }
    }

    private fun releaseSlot(job: HlsJob) {
        synchronized(lock) { job.slotClaimed = false }
    }

    private suspend fun runJob(app: Context, job: HlsJob) {
        // Identidade deste worker: o finally só relança/limpa se o
        // worker registrado ainda for ESTE (outro já lançado manda).
        val myJob = currentCoroutineContext()[Job]
        try {
            // Fila de concorrência: espera vaga sem segurar thread.
            while (!claimSlot(job)) {
                if (checkStop(job)) return
                delay(500)
            }
            synchronized(job.lock) {
                job.status = "DOWNLOADING"
                job.error = null
                // Nova execução (retomada/retry do usuário): chave
                // suspeita pode ser rebuscada uma vez de novo —
                // ela pode ter rotacionado desde a falha anterior.
                job.keyRefreshAttempted.clear()
            }
            persist(job)
            publish()
            DownloadRuntime.ensureBackground(app)

            // Wi-Fi/proxy antes de qualquer busca (chave/init também
            // são rede): ligar proxy no meio pausa com mensagem.
            waitForWifiIfNeeded(app, job)
            if (checkStop(job)) return
            if (pauseForProxyIfNeeded(job)) return
            fetchKeys(job)
            if (checkStop(job)) return
            fetchInits(job)
            if (checkStop(job)) return
            // Recount do disco antes do laço: pedaço existente só é
            // pulado depois de validar assinatura/padding; inválido
            // é apagado e rebaixado (retry nunca fica em loop com o
            // mesmo .bin ruim contando como pronto).
            job.refreshDoneFromDisk()
            for (index in job.segments.indices) {
                if (checkStop(job)) return
                if (job.isSegmentFileValid(index)) {
                    if (validateSegmentPieceWithKeyRefresh(job, index)) {
                        if (index == 0) validateFirstSegment(job)
                        continue
                    }
                    synchronized(job.lock) {
                        job.segmentsDone =
                            (job.segmentsDone - 1).coerceAtLeast(0)
                        job.doneBytes =
                            hlsDoneBytesAfterDiscardingPiece(
                                job.doneBytes,
                                job.segmentFile(index).length()
                            )
                    }
                    job.segmentFile(index).delete()
                }
                waitForWifiIfNeeded(app, job)
                if (checkStop(job)) return
                if (pauseForProxyIfNeeded(job)) return
                downloadSegmentWithRetry(job, index)
                // Contadores em memória (sem reler o disco nem
                // regravar o estado inteiro a cada segmento).
                synchronized(job.lock) {
                    job.segmentsDone++
                    job.doneBytes += job.segmentFile(index).length()
                }
                if (index == 0) validateFirstSegment(job)
                persistThrottled(job)
                publish()
            }
            if (checkStop(job)) return
            assemble(app, job)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Pausa/cancelar já aplicados (checkStop consumiu a
            // flag) NUNCA viram FAILED aqui, e o catch não persiste
            // por cima do scrub do cancelamento regravando URLs/
            // headers: a regra é [hlsRunFailureOutcome].
            val outcome = synchronized(job.lock) {
                val decided = hlsRunFailureOutcome(
                    deleted = job.deleted,
                    pauseRequested = job.pauseRequested,
                    cancelRequested = job.cancelRequested,
                    currentStatus = job.status,
                    assemblyStopped = e is AssemblyStoppedException,
                    proxyPaused = e is ProxyPausedException
                )
                when (decided) {
                    HlsRunOutcome.DELETED,
                    HlsRunOutcome.KEEP_CURRENT -> Unit
                    HlsRunOutcome.PAUSED -> {
                        job.status = "PAUSED"
                        job.pauseRequested = false
                        if (e is ProxyPausedException) {
                            job.error = proxyPausedMessage
                        }
                    }
                    // Persiste com scrub dentro do apply.
                    HlsRunOutcome.CANCELLED -> applyCancelledLocked(job)
                    HlsRunOutcome.FAILED -> {
                        job.status = "FAILED"
                        job.error = humanHlsError(e)
                        Log.w(
                            TAG,
                            "HLS falhou id=${job.id} " +
                                "(${e.javaClass.simpleName})"
                        )
                    }
                }
                job.speedBps = 0L
                job.currentSegmentBytes = 0L
                job.waitingWifi = false
                decided
            }
            job.refreshDoneFromDisk()
            // Só pausa/falha novas persistem aqui; CANCELLED já
            // persistiu com scrub e KEEP_CURRENT/DELETED não podem
            // regravar segredo por cima do estado limpo.
            if (outcome == HlsRunOutcome.PAUSED ||
                outcome == HlsRunOutcome.FAILED
            ) {
                persist(job)
            }
            publish()
        } finally {
            releaseSlot(job)
            synchronized(job.lock) {
                job.currentConnection = null
            }
            publish()
            appContext?.let { DownloadRuntime.ensureBackground(it) }
            // Retomada pedida enquanto este worker ainda desmontava
            // (pausa -> retomar rápido): o status voltou a QUEUED mas
            // startWorker viu worker ativo e não lançou outro. A
            // decisão e o lançamento acontecem SOB o lock, com
            // identidade: fora dele, dois runJob podiam nascer ou o
            // item ficava QUEUED para sempre.
            synchronized(job.lock) {
                if (job.worker === myJob) {
                    val relaunch = job.status == "QUEUED" &&
                        !job.deleted && !job.pauseRequested &&
                        !job.cancelRequested
                    job.worker = if (relaunch) {
                        scope.launch { runJob(app, job) }
                    } else {
                        null
                    }
                }
            }
        }
    }

    /**
     * Parada pedida ou já aplicada? Status PAUSED/CANCELLED conta:
     * quem só lê as flags não enxerga a pausa que o checkStop já
     * consumiu e continuava baixando/montando por cima dela.
     */
    private fun stopRequested(job: HlsJob): Boolean =
        job.deleted || job.pauseRequested || job.cancelRequested ||
            job.status == "PAUSED" || job.status == "CANCELLED"

    /** True se pausa/cancelamento/exclusão foi pedido (e já aplicado). */
    private fun checkStop(job: HlsJob): Boolean {
        synchronized(job.lock) {
            when {
                job.deleted -> return true
                // Cancelar vence pausa pedida junto.
                job.cancelRequested -> {
                    applyCancelledLocked(job)
                    publish()
                    return true
                }
                job.pauseRequested -> {
                    job.status = "PAUSED"
                    job.pauseRequested = false
                    job.speedBps = 0L
                    job.waitingWifi = false
                    persist(job)
                    publish()
                    return true
                }
                // Já aplicado por um checkStop anterior: continua
                // parado (sem persistir de novo) até o usuário retomar.
                job.status == "PAUSED" || job.status == "CANCELLED" ->
                    return true
                else -> return false
            }
        }
    }

    /** Proxy ligado no meio: pausa com mensagem, sem vazar direto. */
    private fun pauseForProxyIfNeeded(job: HlsJob): Boolean {
        if (!proxyConfigured()) return false
        if (job.segmentsDone >= job.segments.size) return false
        synchronized(job.lock) {
            job.status = "PAUSED"
            job.error = proxyPausedMessage
            job.speedBps = 0L
            job.waitingWifi = false
        }
        persist(job)
        publish()
        return true
    }

    /**
     * Primeiro segmento precisa ter assinatura do contêiner (após
     * descriptografar): página HTML de erro com 200 falha aqui, cedo,
     * em vez de virar arquivo "pronto" no fim. Pedaço inválido é
     * apagado para o retry rebaixar, nunca fica contando como pronto.
     */
    private suspend fun validateFirstSegment(job: HlsJob) {
        if (!validateSegmentPieceWithKeyRefresh(job, 0)) {
            job.segmentFile(0).delete()
            throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "O primeiro pedaço deste vídeo não parece vídeo " +
                    "(pode ser uma página de erro do servidor). Ele " +
                    "foi descartado; toque em tentar de novo e, se " +
                    "repetir, baixe de novo pela página."
            )
        }
        if (job.container == HlsContainer.UNKNOWN) {
            val head = readSegmentHead(job, 0)
            job.container = hlsSniffContainer(head)
                ?: throw HlsException(
                    com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                    "O primeiro pedaço deste vídeo não parece vídeo " +
                        "(pode ser uma página de erro do servidor). " +
                        "Exclua este item e baixe de novo pela página."
                )
            persistProgress(job)
        }
    }

    /**
     * Assinatura (e padding, se cifrado) de um segmento em disco.
     * False = pedaço inválido, chamador apaga e rebaixa. Chave
     * perdida é erro próprio (apaga a chave p/ buscar de novo, sem
     * condenar o segmento).
     */
    private fun validateSegmentPiece(job: HlsJob, index: Int): Boolean {
        val segment = job.segments[index]
        val file = job.segmentFile(index)
        if (!file.isFile || file.length() <= 0) return false
        val head: ByteArray
        val total: Long
        if (segment.keyIndex < 0) {
            head = readPieceHead(file)
            total = file.length()
        } else {
            val decrypted = decryptSegmentHeadAndTotal(job, index)
                ?: return false
            head = decrypted.first
            total = decrypted.second
        }
        return if (index == 0) {
            hlsFirstSegmentSignatureOk(job.container, head) &&
                hlsSegmentSignatureOk(job.container, head, total)
        } else {
            hlsSegmentSignatureOk(job.container, head, total)
        }
    }

    /**
     * [validateSegmentPiece] com rebusca de chave suspeita: segmento
     * cifrado que não valida (padding/assinatura) pode ser chave de
     * 16 bytes errada/rotacionada em disco — apagar e rebaixar o
     * segmento com a mesma chave era loop eterno. Apaga a chave,
     * rebusca UMA vez por chave nesta execução e revalida o MESMO
     * segmento antes de condená-lo ([hlsShouldRefreshKey]). Se a
     * rebusca falhar (rede/403), a exceção sobe e o segmento NÃO é
     * condenado. Sucesso limpa a marca: rotação futura, depois de
     * segmentos bons, pode rebuscar de novo.
     */
    private suspend fun validateSegmentPieceWithKeyRefresh(
        job: HlsJob,
        index: Int
    ): Boolean {
        val segment = job.segments[index]
        // Rebuscar chave é rede: com proxy ligado não vaza direto
        // (inclusive na montagem, onde antes não havia rede). O
        // segmento fica em disco; desligar o proxy e retentar
        // revalida/rebusca sem rebaixar o que já veio.
        suspend fun fetchKeysGuarded() {
            // Proxy ligado: PAUSED de verdade no catch do worker,
            // nunca FAILED com mensagem de pausa.
            if (proxyConfigured()) throw ProxyPausedException()
            fetchKeys(job)
        }
        // Chave ausente/tamanho errado: busca antes de validar, em
        // vez de condenar o segmento por chave perdida.
        if (segment.keyIndex >= 0 &&
            job.keyFile(segment.keyIndex).length() != 16L
        ) {
            fetchKeysGuarded()
        }
        val passed = validateSegmentPiece(job, index)
        if (passed) {
            if (segment.keyIndex >= 0) {
                synchronized(job.lock) {
                    job.keyRefreshAttempted -= segment.keyIndex
                }
            }
            return true
        }
        val shouldRefresh = synchronized(job.lock) {
            hlsShouldRefreshKey(
                segmentEncrypted = segment.keyIndex >= 0,
                validationPassed = false,
                refreshAlreadyAttemptedForKey =
                    segment.keyIndex in job.keyRefreshAttempted
            ).also { refresh ->
                if (refresh) {
                    job.keyRefreshAttempted += segment.keyIndex
                }
            }
        }
        if (!shouldRefresh) return false
        // Antes de apagar a chave: com proxy, pausa sem perder a
        // chave que já está em disco.
        if (proxyConfigured()) throw ProxyPausedException()
        job.keyFile(segment.keyIndex).delete()
        fetchKeysGuarded()
        val passedAfterRefresh = validateSegmentPiece(job, index)
        if (passedAfterRefresh) {
            synchronized(job.lock) {
                job.keyRefreshAttempted -= segment.keyIndex
            }
        }
        return passedAfterRefresh
    }

    /** Init fMP4 em disco abre com ftyp/styp/moov de verdade? */
    private fun validateInitPiece(job: HlsJob, index: Int): Boolean {
        val file = job.initFile(index)
        if (!file.isFile || file.length() <= 0) return false
        return hlsInitSignatureOk(readPieceHead(file))
    }

    private fun readPieceHead(file: File): ByteArray {
        val raw = ByteArray(512)
        var read = 0
        file.inputStream().buffered().use { input ->
            while (read < raw.size) {
                val n = input.read(raw, read, raw.size - read)
                if (n < 0) break
                read += n
            }
        }
        return raw.copyOf(read)
    }

    /**
     * Descriptografa o segmento inteiro (descartando) para conferir
     * padding e assinatura: devolve (início, total) ou null se o
     * padding não fecha / corpo vazio. Sem isto, segmento cifrado
     * corrompido só falhava na montagem, para sempre.
     */
    private fun decryptSegmentHeadAndTotal(
        job: HlsJob,
        index: Int
    ): Pair<ByteArray, Long>? {
        val segment = job.segments[index]
        val keyFile = job.keyFile(segment.keyIndex)
        val keyBytes = runCatching { keyFile.readBytes() }
            .getOrDefault(ByteArray(0))
        if (keyBytes.size != 16) {
            keyFile.delete()
            throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "A chave deste vídeo HLS se perdeu. Toque em tentar " +
                    "de novo para buscar os pedaços que faltam."
            )
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            IvParameterSpec(
                hlsIvBytes(segment.ivHex, segment.mediaSequence)
            )
        )
        val head = ByteArray(512)
        var headRead = 0
        var total = 0L
        return try {
            CipherInputStream(
                job.segmentFile(index).inputStream().buffered(), cipher
            ).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    // Segmento grande: pausar/cancelar/excluir não
                    // espera a descriptografia inteira terminar.
                    if (stopRequested(job)) {
                        throw AssemblyStoppedException()
                    }
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (headRead < head.size) {
                        val copy = minOf(read, head.size - headRead)
                        buffer.copyInto(head, headRead, 0, copy)
                        headRead += copy
                    }
                    total += read
                }
            }
            if (total <= 0) null else head.copyOf(headRead) to total
        } catch (e: AssemblyStoppedException) {
            throw e
        } catch (e: IOException) {
            if (isDiskFull(e)) throw e
            null
        }
    }

    /** Início do segmento já descriptografado (para farejar). */
    private fun readSegmentHead(job: HlsJob, index: Int): ByteArray {
        val segment = job.segments[index]
        if (segment.keyIndex < 0) {
            return readPieceHead(job.segmentFile(index))
        }
        return decryptSegmentHeadAndTotal(job, index)?.first
            ?: ByteArray(0)
    }

    private suspend fun waitForWifiIfNeeded(app: Context, job: HlsJob) {
        val settings = DownloadRuntime.settingsStore?.current ?: return
        if (!settings.wifiOnly) return
        var announced = false
        while (!isOnWifi(app)) {
            if (stopRequested(job)) return
            if (!announced) {
                synchronized(job.lock) {
                    job.waitingWifi = true
                    job.status = "QUEUED"
                    job.speedBps = 0L
                }
                publish()
                announced = true
            }
            delay(5_000)
        }
        if (announced) {
            synchronized(job.lock) {
                job.waitingWifi = false
                job.status = "DOWNLOADING"
            }
            publish()
        }
    }

    private fun isOnWifi(context: Context): Boolean = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm?.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } catch (_: Exception) {
        false
    }

    private suspend fun fetchKeys(job: HlsJob) {
        // Só chave referenciada por algum segmento: declaração solta
        // (ex.: KEY final) com URL expirada não derruba o job. O
        // parser já poda; isto protege estado de versão anterior.
        for (index in hlsReferencedKeyIndices(job.segments).sorted()) {
            // Throw, nunca return mudo: o return consumia a pausa/
            // cancelamento no checkStop e o chamador (laço de
            // segmentos, validação, montagem) seguia baixando por
            // cima do PAUSED/CANCELLED — pausa virava no-op.
            if (checkStop(job)) throw AssemblyStoppedException()
            val file = job.keyFile(index)
            if (file.isFile && file.length() == 16L) continue
            // Rede de verdade a partir daqui: proxy ligado pausa,
            // mesmo com todos os segmentos prontos (a isenção do
            // pauseForProxyIfNeeded presumia zero rede, mas chave
            // faltando/rotacionada ainda busca).
            if (proxyConfigured()) throw ProxyPausedException()
            val fetched = fetchWithRetry(job) {
                fetchBytes(
                    url = job.keys[index].url,
                    anchorUrl = job.sourceUrl,
                    pageUrl = job.pageUrl,
                    baseHeaders = job.headers,
                    maxBytes = KEY_MAX_BYTES,
                    byteRange = null,
                    dnsCache = job.dnsCache,
                    job = job
                ).bytes
            }
            val keyBytes = when {
                fetched.size == 16 -> fetched
                fetched.size > 16 &&
                    fetched.drop(16).all { it == 0.toByte() } ->
                    fetched.copyOf(16)
                else -> throw HlsException(
                    com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                    "A chave deste vídeo HLS veio num tamanho que o " +
                        "FluxDL não reconhece. Tente outra qualidade."
                )
            }
            val tmp = File(job.dir, "key-%05d.part".format(index))
            tmp.writeBytes(keyBytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(keyBytes)
                tmp.delete()
            }
        }
    }

    private suspend fun fetchInits(job: HlsJob) {
        // Só init referenciado por algum segmento (idem fetchKeys).
        for (index in hlsReferencedInitIndices(job.segments).sorted()) {
            if (checkStop(job)) throw AssemblyStoppedException()
            val file = job.initFile(index)
            if (job.isInitFileValid(index)) {
                if (validateInitPiece(job, index)) continue
                // Init inválido em disco (HTML 200): apaga e rebaixa.
                // Ele já contava no doneBytes (refresh do disco):
                // desconta o tamanho velho antes, senão o
                // rebaixamento somava o novo por cima e o init
                // contava duas vezes no progresso.
                val discardedBytes = file.length()
                file.delete()
                synchronized(job.lock) {
                    job.doneBytes = hlsDoneBytesAfterDiscardingPiece(
                        job.doneBytes,
                        discardedBytes
                    )
                }
            }
            val init = job.inits[index]
            if (proxyConfigured()) throw ProxyPausedException()
            fetchWithRetry(job) {
                fetchToFile(
                    url = init.url,
                    anchorUrl = job.sourceUrl,
                    pageUrl = job.pageUrl,
                    baseHeaders = job.headers,
                    byteRange = init.byteRange,
                    dest = file,
                    dnsCache = job.dnsCache,
                    job = job,
                    onProgress = {}
                )
                if (!validateInitPiece(job, index)) {
                    file.delete()
                    throw InvalidPieceException()
                }
            }
            synchronized(job.lock) {
                job.doneBytes += file.length()
            }
            publish()
        }
    }

    private suspend fun downloadSegmentWithRetry(job: HlsJob, index: Int) {
        val segment = job.segments[index]
        var lastProgressPublishMs = 0L
        var speedWindowStartMs = System.currentTimeMillis()
        var speedWindowStartBytes = 0L
        fetchWithRetry(job) {
            job.currentSegmentBytes = 0L
            fetchToFile(
                url = segment.url,
                anchorUrl = job.sourceUrl,
                pageUrl = job.pageUrl,
                baseHeaders = job.headers,
                byteRange = segment.byteRange,
                dest = job.segmentFile(index),
                dnsCache = job.dnsCache,
                job = job,
                onProgress = { bytes ->
                    job.currentSegmentBytes = bytes
                    val now = System.currentTimeMillis()
                    val elapsed = now - speedWindowStartMs
                    if (elapsed >= 1_000) {
                        val instant =
                            (bytes - speedWindowStartBytes) * 1_000 / elapsed
                        job.speedBps = if (job.speedBps == 0L) {
                            instant
                        } else {
                            (job.speedBps * 2 + instant) / 3
                        }
                        speedWindowStartMs = now
                        speedWindowStartBytes = bytes
                    }
                    if (now - lastProgressPublishMs >= 500) {
                        lastProgressPublishMs = now
                        publish()
                    }
                }
            )
            // Assinatura/padding de CADA segmento, ainda dentro do
            // retry: HTML 200 no segmento 5 não vira arquivo pronto
            // nem fica em disco contando como baixado. Cifrado que
            // não valida rebusca a chave uma vez antes de condenar
            // o segmento (chave errada não vira loop de rebaixar).
            if (!validateSegmentPieceWithKeyRefresh(job, index)) {
                job.segmentFile(index).delete()
                throw InvalidPieceException()
            }
        }
        job.currentSegmentBytes = 0L
    }

    /**
     * Retry com backoff só para falha transitória (rede, 408, 429,
     * 5xx, corpo incompleto). 404 falha na hora com o motivo:
     * repetir não conserta link expirado e só martela o servidor.
     * Exceção: 401/403 que invalidou o cookie recusado — capturado
     * same-host descartado dos headers/estado, ou cache de origem
     * do provider invalidado — ganha UMA retentativa imediata
     * relendo o cookie do CookieManager (o bloco relê job.headers
     * a cada tentativa). Segunda recusa falha na hora, sem loop.
     */
    private suspend fun <T> fetchWithRetry(
        job: HlsJob,
        block: suspend () -> T
    ): T {
        var attempt = 0
        var authRetryUsed = false
        while (true) {
            try {
                return block()
            } catch (e: Exception) {
                // Parada/proxy não são falha transitória: sobem já
                // para o catch do worker aplicar PAUSED/CANCELLED.
                if (e is AssemblyStoppedException ||
                    e is ProxyPausedException || stopRequested(job)
                ) {
                    throw e
                }
                attempt++
                val authRetry = e is HttpStatusException &&
                    hlsShouldRetryAfterAuthInvalidation(
                        httpCode = e.code,
                        cookieInvalidated = e.cookieInvalidated,
                        authRetryAlreadyUsed = authRetryUsed
                    )
                if (authRetry) authRetryUsed = true
                val retryable = authRetry || when (e) {
                    is HttpStatusException ->
                        e.code == 408 || e.code == 429 || e.code in 500..599
                    is BlockedTargetException -> false
                    is HlsException -> false
                    is IOException -> true
                    else -> false
                }
                if (!retryable || attempt >= SEGMENT_ATTEMPTS) throw e
                val backoffMs = minOf(1_000L shl (attempt - 1), 16_000L)
                Log.w(
                    TAG,
                    "HLS retentando id=${job.id} tentativa=$attempt " +
                        "(${e.javaClass.simpleName})"
                )
                // Backoff em fatias: pausar/cancelar não espera o
                // backoff inteiro para fazer efeito.
                var waited = 0L
                while (waited < backoffMs) {
                    if (stopRequested(job)) throw e
                    val slice = minOf(250L, backoffMs - waited)
                    delay(slice)
                    waited += slice
                }
            }
        }
    }

    // -----------------------------------------------------------------
    // Montagem do arquivo final
    // -----------------------------------------------------------------

    /** Pausa/cancelamento/exclusão pedidos ou aplicados: para já. */
    private fun throwIfAssemblyStopped(job: HlsJob) {
        if (stopRequested(job)) throw AssemblyStoppedException()
    }

    private suspend fun assemble(app: Context, job: HlsJob) {
        synchronized(job.lock) {
            job.status = "VERIFYING"
            job.speedBps = 0L
            job.currentSegmentBytes = 0L
        }
        persist(job)
        publish()

        // Defesa contra MAP tardio (parser já recusa; estado antigo
        // também): segmento sem init havendo init USADO nunca monta.
        // Init declarado e não usado não bloqueia a montagem.
        if (hlsReferencedInitIndices(job.segments).isNotEmpty() &&
            job.segments.any { it.initIndex < 0 }
        ) {
            throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "A inicialização deste vídeo foi declarada só depois " +
                    "de pedaços sem ela, então o arquivo sairia " +
                    "quebrado. Exclua este item e baixe de novo pela " +
                    "página."
            )
        }
        throwIfAssemblyStopped(job)
        // Fareja/valida pelo início DESCRIPTOGRAFADO do 1º segmento:
        // segmento cifrado não tem assinatura visível no arquivo cru.
        validateFirstSegment(job)
        // Nenhum pedaço inválido entra no arquivo final: init e cada
        // segmento são conferidos; o ruim é apagado para o retry
        // rebaixar só ele, e COMPLETED nunca sai com lixo no meio.
        // O laço de validação também obedece pausa/cancelar/excluir
        // a cada pedaço (validar 20 mil segmentos não prende o item).
        // Só init referenciado é conferido: o não usado nunca foi
        // baixado e não pode travar a montagem em loop de retry.
        for (index in hlsReferencedInitIndices(job.segments).sorted()) {
            throwIfAssemblyStopped(job)
            if (!job.isInitFileValid(index) ||
                !validateInitPiece(job, index)
            ) {
                job.initFile(index).delete()
                throw HlsException(
                    com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                    "A inicialização deste vídeo veio inválida e foi " +
                        "descartada. Toque em tentar de novo para " +
                        "baixá-la de novo."
                )
            }
        }
        for (index in job.segments.indices) {
            throwIfAssemblyStopped(job)
            if (!job.isSegmentFileValid(index) ||
                !validateSegmentPieceWithKeyRefresh(job, index)
            ) {
                job.segmentFile(index).delete()
                throw HlsException(
                    com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                    "Um pedaço deste vídeo veio inválido e foi " +
                        "descartado. Toque em tentar de novo para " +
                        "baixá-lo de novo."
                )
            }
        }
        val targets = OutputTargets(app)
        // Retry de montagem não deixa o parcial anterior para trás.
        if (job.outputUri != null || job.outputPath != null) {
            targets.deleteOutput(job.outputUri, job.outputPath)
            job.outputUri = null
            job.outputPath = null
        }
        val created = targets.create(job.fileName, job.safTreeUri)
        var written = 0L
        var pfdToClose: ParcelFileDescriptor? = null
        try {
            val output: OutputStream = if (created.fd >= 0) {
                val pfd = ParcelFileDescriptor.adoptFd(created.fd)
                pfdToClose = pfd
                FileOutputStream(pfd.fileDescriptor)
            } else {
                FileOutputStream(File(created.path!!))
            }
            output.buffered(64 * 1024).use { out ->
                var lastInitIndex = -2
                for (index in job.segments.indices) {
                    // Pausar/cancelar/excluir durante a montagem para
                    // aqui (parcial é apagado no catch).
                    throwIfAssemblyStopped(job)
                    val segment = job.segments[index]
                    if (segment.initIndex >= 0 &&
                        segment.initIndex != lastInitIndex
                    ) {
                        written += copyFile(job.initFile(segment.initIndex), out, job)
                        lastInitIndex = segment.initIndex
                    }
                    written += copySegment(job, index, out)
                }
                out.flush()
            }
            pfdToClose?.close()
            pfdToClose = null
        } catch (e: Exception) {
            runCatching { pfdToClose?.close() }
            targets.deleteOutput(created.uri, created.path)
            throw e
        }
        if (job.deleted) {
            // Excluído durante a montagem: o arquivo montado também
            // sai, e nada de estado ressuscitado em disco.
            targets.deleteOutput(created.uri, created.path)
            return
        }
        if (written <= 0L) {
            targets.deleteOutput(created.uri, created.path)
            throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "Os pedaços deste vídeo vieram vazios e o arquivo não " +
                    "pôde ser montado. Tente baixar de novo."
            )
        }
        // IS_PENDING precisa sair, senão o arquivo some da pasta:
        // retenta e, se não der, declara na mensagem de conclusão.
        var marked = false
        for (attempt in 0 until 3) {
            if (targets.markComplete(created.uri)) {
                marked = true
                break
            }
            Thread.sleep(300)
        }
        if (!marked) {
            Log.w(TAG, "markComplete HLS falhou id=${job.id}")
        }
        job.markCompleteFailed = !marked
        synchronized(job.lock) {
            job.outputUri = created.uri
            job.outputPath = created.path
            job.finalBytes = written
            job.status = "COMPLETED"
            job.error = null
            job.segmentsDone = job.segments.size
            job.doneBytes = written
        }
        persist(job)
        cleanupJobSecrets(job)
        publish()
        // Arquivo pronto: segmentos/chaves não precisam ocupar espaço.
        // O estado fica para a lista/detalhes e para excluir o arquivo.
        job.dir.listFiles()?.forEach { file ->
            if (file.name != "state.txt") file.delete()
        }
        Log.i(
            TAG,
            "HLS concluído id=${job.id} bytes=$written " +
                "formato=${job.container.extension}"
        )
    }

    private fun copyFile(
        file: File,
        out: OutputStream,
        job: HlsJob? = null
    ): Long {
        var total = 0L
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (job != null && stopRequested(job)) {
                    throw AssemblyStoppedException()
                }
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                total += read
            }
        }
        return total
    }

    private fun copySegment(
        job: HlsJob,
        index: Int,
        out: OutputStream
    ): Long {
        val segment = job.segments[index]
        val file = job.segmentFile(index)
        if (segment.keyIndex < 0) return copyFile(file, out, job)
        val keyBytes = job.keyFile(segment.keyIndex).readBytes()
        if (keyBytes.size != 16) {
            job.keyFile(segment.keyIndex).delete()
            throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "A chave deste vídeo HLS se perdeu. Toque em tentar " +
                    "de novo para buscar os pedaços que faltam."
            )
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            IvParameterSpec(
                hlsIvBytes(segment.ivHex, segment.mediaSequence)
            )
        )
        var total = 0L
        try {
            CipherInputStream(file.inputStream().buffered(), cipher)
                .use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        throwIfAssemblyStopped(job)
                        val read = input.read(buffer)
                        if (read < 0) break
                        // TS descriptografado começa com byte de
                        // sincronia: se não começa, chave/IV não batem
                        // e o arquivo sairia lixo com nome bonito.
                        if (total == 0L &&
                            job.container == HlsContainer.TS &&
                            buffer[0] != 0x47.toByte()
                        ) {
                            file.delete()
                            throw HlsException(
                                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                                "Um pedaço deste vídeo não abriu com a " +
                                    "chave da playlist. Toque em tentar " +
                                    "de novo; se repetir, pegue um link " +
                                    "novo na página."
                            )
                        }
                        out.write(buffer, 0, read)
                        total += read
                    }
                }
        } catch (e: AssemblyStoppedException) {
            throw e
        } catch (e: IOException) {
            if (isDiskFull(e)) throw e
            // Padding inválido = chave/IV não batem com o segmento
            // (playlist trocada no meio, chave errada). O pedaço é
            // apagado para o retry rebaixar — preservá-lo criava
            // loop eterno de montagem falhando no mesmo .bin.
            file.delete()
            throw HlsException(
                com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                "Um pedaço deste vídeo não abriu com a chave da " +
                    "playlist. Toque em tentar de novo; se repetir, " +
                    "pegue um link novo na página."
            )
        }
        return total
    }

    // -----------------------------------------------------------------
    // HTTP com política (redirect manual, headers por destino, DNS)
    // -----------------------------------------------------------------

    private class Fetched(val bytes: ByteArray, val finalUrl: String)

    private class FetchedWithHeaders(
        val fetched: Fetched,
        /** Headers que de fato funcionaram (sem cookie descartado). */
        val headers: Map<String, String>
    )

    /**
     * Busca de playlist (inspeção/adição, sem job ainda) com a mesma
     * regra do worker: 401/403 invalidando cookie (capturado
     * same-host descartado ou do provider) retenta UMA vez sem o
     * Cookie capturado, relendo do provider/CookieManager. Segunda
     * recusa sobe como erro humano — sem loop.
     */
    private fun fetchBytesWithCookieRetry(
        url: String,
        anchorUrl: String,
        pageUrl: String,
        headers: Map<String, String>,
        cookieProvider: (String) -> String?
    ): FetchedWithHeaders {
        fun fetch(withHeaders: Map<String, String>): Fetched =
            fetchBytes(
                url = url,
                anchorUrl = anchorUrl,
                pageUrl = pageUrl,
                baseHeaders = withHeaders,
                maxBytes = PLAYLIST_MAX_BYTES,
                byteRange = null,
                dnsCache = Collections.synchronizedMap(mutableMapOf()),
                cookieProvider = cookieProvider
            )
        return try {
            FetchedWithHeaders(fetch(headers), headers)
        } catch (e: HttpStatusException) {
            if (!e.cookieInvalidated) throw e
            val retryHeaders = hlsHeadersWithoutCookie(headers)
            FetchedWithHeaders(fetch(retryHeaders), retryHeaders)
        }
    }

    private fun fetchBytes(
        url: String,
        anchorUrl: String,
        pageUrl: String,
        baseHeaders: Map<String, String>,
        maxBytes: Int,
        byteRange: HlsByteRange?,
        dnsCache: MutableMap<String, HlsDnsCacheEntry>,
        job: HlsJob? = null,
        cookieProvider: ((String) -> String?)? = null
    ): Fetched {
        val sink = java.io.ByteArrayOutputStream()
        val finalUrl = fetchStream(
            url, anchorUrl, pageUrl, baseHeaders, byteRange,
            dnsCache, job, cookieProvider ?: job?.cookieProvider
        ) { input, expected ->
            val buffer = ByteArray(32 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw HlsException(
                        com.deividpapps.fluxdl.data.HlsErrorKind.TOO_LARGE,
                        "Um arquivo desta transmissão é grande demais " +
                            "para baixar com segurança. Tente outra " +
                            "qualidade."
                    )
                }
                sink.write(buffer, 0, read)
            }
            if (expected != null && total.toLong() != expected) {
                throw IncompleteException()
            }
            total.toLong()
        }
        return Fetched(sink.toByteArray(), finalUrl)
    }

    private fun fetchToFile(
        url: String,
        anchorUrl: String,
        pageUrl: String,
        baseHeaders: Map<String, String>,
        byteRange: HlsByteRange?,
        dest: File,
        dnsCache: MutableMap<String, HlsDnsCacheEntry>,
        job: HlsJob,
        onProgress: (Long) -> Unit
    ): Long {
        val part = File(dest.parentFile, dest.name + ".part")
        part.delete()
        try {
            var written = 0L
            part.outputStream().buffered().use { out ->
                fetchStream(
                    url, anchorUrl, pageUrl, baseHeaders, byteRange,
                    dnsCache, job, job.cookieProvider
                ) { input, expected ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_PIECE_BYTES) {
                            throw HlsException(
                                com.deividpapps.fluxdl.data
                                    .HlsErrorKind.TOO_LARGE,
                                "Um pedaço deste vídeo é grande demais " +
                                    "para baixar com segurança. Tente " +
                                    "outra qualidade."
                            )
                        }
                        out.write(buffer, 0, read)
                        onProgress(total)
                    }
                    if (expected != null && total != expected) {
                        throw IncompleteException()
                    }
                    if (total <= 0L) throw IncompleteException()
                    written = total
                    total
                }
            }
            if (!part.renameTo(dest)) {
                // Sem copyTo direto no destino: parcial nunca pode
                // contar como segmento pronto. Copia p/ temporário e
                // renomeia; falhando, erro e nada fica no destino.
                val tmp = File(dest.parentFile, dest.name + ".tmp")
                try {
                    part.copyTo(tmp, overwrite = true)
                    if (tmp.length() != written) {
                        throw IncompleteException()
                    }
                    dest.delete()
                    if (!tmp.renameTo(dest)) {
                        throw IOException("não foi possível gravar o pedaço")
                    }
                } finally {
                    tmp.delete()
                }
                part.delete()
            }
            return written
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }

    /**
     * Descarta o Cookie capturado recusado (401/403 same-host) dos
     * headers do job e do estado persistido, e invalida o cache da
     * origem para a retentativa reler o cookie atual do
     * CookieManager. Sem persistir já, morte do processo entre a
     * recusa e a retentativa ressuscitava o cookie velho do
     * state.txt em toda retomada. Cancelado/excluído já limpou os
     * headers: nada é regravado por cima do scrub.
     */
    private fun discardCapturedCookie(job: HlsJob, targetUrl: String) {
        synchronized(job.lock) {
            if (job.headers.keys.any { it.equals("Cookie", true) }) {
                job.headers = hlsHeadersWithoutCookie(job.headers)
                persist(job)
            }
        }
        hlsOriginKey(targetUrl)?.let { originKey ->
            synchronized(job.cookieCache) {
                job.cookieCache.remove(originKey)
            }
        }
    }

    /**
     * GET com redirect MANUAL (teto [MAX_REDIRECTS]): cada salto
     * reaplica [hlsHeadersForTarget] a partir dos headers originais
     * (cookie só mesmo-host sem downgrade), barra salto público→local
     * e confere DNS (nome público resolvendo para IP privado não é
     * buscado a partir de página pública; TOCTOU residual igual ao da
     * prévia/poster, declarado lá).
     *
     * [consume] recebe o corpo e o tamanho esperado quando conhecido
     * (Content-Length ou comprimento do byte-range) e devolve o total
     * lido. Devolve a URL final.
     */
    private fun fetchStream(
        url: String,
        anchorUrl: String,
        pageUrl: String,
        baseHeaders: Map<String, String>,
        byteRange: HlsByteRange?,
        dnsCache: MutableMap<String, HlsDnsCacheEntry>,
        job: HlsJob?,
        cookieProvider: ((String) -> String?)?,
        consume: (InputStream, Long?) -> Long
    ): String {
        var current = url
        var hops = 0
        // URL do salto anterior REAL (antes do redirect): é ela que
        // diz se houve downgrade https->http. Guardar o esquema da
        // URL nova fazia o teste nunca disparar e o cookie vazava.
        var previousUrl: String? = null
        while (true) {
            // Credencial embutida em redirect também não é usada.
            val authority = current.substringAfter("://", "")
                .substringBefore('/').substringBefore('?')
            if ('@' in authority) throw BlockedTargetException()
            val baseForHop = hlsHeadersForTarget(
                baseHeaders, anchorUrl, current, pageUrl
            ) ?: throw BlockedTargetException()
            // Cookie herdado também não desce em downgrade de salto.
            val headers = hlsHeadersAfterRedirectHop(
                baseForHop, previousUrl, current
            )
            if (resolvesToPrivate(current, anchorUrl, pageUrl, dnsCache)) {
                throw BlockedTargetException()
            }
            // Cookie próprio da ORIGEM de destino (o que o navegador
            // enviaria para ESTA URL), nunca o do master vazando para
            // outro host/esquema/porta. Downgrade https->http em
            // qualquer ponto não recebe cookie nem reusa cache.
            // Cache com TTL (cookie 5 min, "sem cookie" 30 s): cookie
            // rotacionado/login novo não ficam invisíveis pela vida
            // do job; 401/403 invalida a origem antes do retry.
            var providerOriginKey: String? = null
            var providerCookieConsulted = false
            val effectiveHeaders = if (
                headers.keys.none { it.equals("Cookie", true) } &&
                cookieProvider != null &&
                hlsCookieAllowedForHop(anchorUrl, previousUrl, current)
            ) {
                providerCookieConsulted = true
                val originKey = hlsOriginKey(current)
                providerOriginKey = originKey
                val nowMs = System.currentTimeMillis()
                val cached = if (job != null && originKey != null) {
                    synchronized(job.cookieCache) {
                        job.cookieCache[originKey]
                    }?.takeIf { hlsCookieCacheFresh(it, nowMs) }
                } else {
                    null
                }
                val cookie = if (cached != null) {
                    cached.cookie
                } else {
                    val fetched = runCatching { cookieProvider(current) }
                        .getOrNull()?.trim()?.takeIf {
                            it.isNotBlank() &&
                                it.none { c -> c == '\r' || c == '\n' }
                        }
                    if (job != null && originKey != null) {
                        // Sob o monitor do cache e conferindo a
                        // parada dentro dele: cancelar/excluir limpa
                        // o cache sob o mesmo monitor, então cookie
                        // buscado em voo não é regravado depois do
                        // scrub.
                        synchronized(job.cookieCache) {
                            if (!job.deleted && !job.cancelRequested) {
                                job.cookieCache[originKey] =
                                    HlsCookieCacheEntry(fetched, nowMs)
                            }
                        }
                    }
                    fetched
                }
                if (cookie != null) headers + ("Cookie" to cookie)
                else headers
            } else {
                headers
            }
            // Cookie CAPTURADO que de fato viaja neste salto: só
            // existe same-host sem downgrade (hlsHeadersForTarget +
            // corte de downgrade já filtraram); cross-host ele nem
            // sai e quem responde pelo 401/403 é o provider.
            val capturedCookieSent =
                headers.keys.any { it.equals("Cookie", true) }
            // 401/403 invalida a fonte do cookie recusado antes de
            // qualquer retry (automático uma vez ou manual) — reusar
            // o velho era 403 para sempre:
            // - capturado same-host: descarta dos headers do job E
            //   do estado persistido, para a retentativa (e toda
            //   retomada futura) reler do provider/CookieManager;
            // - do provider: invalida o cache DESTA origem.
            fun statusException(code: Int): HttpStatusException {
                var invalidated = false
                if (code == 401 || code == 403) {
                    when {
                        hlsShouldDiscardCapturedCookie(
                            httpCode = code,
                            capturedCookieSent = capturedCookieSent,
                            sameHostNoDowngrade =
                                isSameHostNoDowngrade(anchorUrl, current),
                            providerCookieConsulted =
                                providerCookieConsulted
                        ) -> {
                            if (job != null) {
                                discardCapturedCookie(job, current)
                            }
                            invalidated = true
                        }
                        providerCookieConsulted -> {
                            if (job != null &&
                                providerOriginKey != null
                            ) {
                                synchronized(job.cookieCache) {
                                    job.cookieCache.remove(
                                        providerOriginKey
                                    )
                                }
                            }
                            invalidated = true
                        }
                    }
                }
                return HttpStatusException(code, invalidated)
            }
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(current).openConnection() as HttpURLConnection)
                    .apply {
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        instanceFollowRedirects = false
                        requestMethod = "GET"
                        effectiveHeaders.forEach { (name, value) ->
                            if (!name.equals("Accept-Encoding", true)) {
                                setRequestProperty(name, value)
                            }
                        }
                        // Identity SEMPRE (mesmo se header manual pediu
                        // gzip/br): corpo comprimido não é
                        // descomprimido aqui e Content-Length precisa
                        // ser o tamanho real p/ conferir incompleto.
                        setRequestProperty("Accept-Encoding", "identity")
                        if (byteRange != null) {
                            setRequestProperty(
                                "Range",
                                "bytes=${byteRange.offset}-" +
                                    "${byteRange.offset + byteRange.length - 1}"
                            )
                        }
                    }
                job?.currentConnection = conn
                val code = conn.responseCode
                if (code in intArrayOf(301, 302, 303, 307, 308)) {
                    if (hops >= MAX_REDIRECTS) {
                        throw IOException("redirecionamentos demais")
                    }
                    val location = conn.getHeaderField("Location")
                        ?: throw IOException("redirect sem destino")
                    val next = try {
                        URI(current).resolve(location.replace(" ", "%20"))
                            .toString().substringBefore('#')
                    } catch (_: Exception) {
                        throw IOException("redirect inválido")
                    }
                    previousUrl = current
                    current = next
                    hops++
                    continue
                }
                if (byteRange != null && code == 200) {
                    // Servidor ignorou o Range: aceitar o arquivo
                    // inteiro como se fosse o trecho corromperia o
                    // vídeo. Falha honesta (retry não conserta).
                    throw HlsException(
                        com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                        "O servidor não entregou o trecho pedido deste " +
                            "vídeo. Tente outra qualidade ou outro link."
                    )
                }
                if (code !in 200..299) throw statusException(code)
                if (byteRange != null && code != 206) {
                    throw statusException(code)
                }
                if (byteRange != null && !hlsContentRangeMatches(
                        conn.getHeaderField("Content-Range"), byteRange
                    )
                ) {
                    // 206 de outro trecho corromperia o vídeo montado.
                    throw HlsException(
                        com.deividpapps.fluxdl.data.HlsErrorKind.INVALID,
                        "O servidor entregou um trecho diferente do " +
                            "pedido neste vídeo. Tente outra qualidade " +
                            "ou outro link."
                    )
                }
                val expected = byteRange?.length
                    ?: conn.contentLengthLong.takeIf { it > 0 }
                conn.inputStream.use { input -> consume(input, expected) }
                return current
            } catch (e: IOException) {
                // Falha de conexão/leitura: a resolução cacheada pode
                // estar velha (IP trocou) — invalida o host para o
                // retry resolver de novo (com a mesma checagem
                // anti-SSRF). Status HTTP/corpo incompleto não são
                // problema de DNS e não invalidam.
                if (e !is HttpStatusException &&
                    e !is IncompleteException
                ) {
                    hostFromUrl(current)?.let { host ->
                        synchronized(dnsCache) { dnsCache.remove(host) }
                    }
                }
                throw e
            } finally {
                if (job != null && job.currentConnection === conn) {
                    job.currentConnection = null
                }
                conn?.disconnect()
            }
        }
    }

    private fun resolvesToPrivate(
        url: String,
        anchorUrl: String,
        pageUrl: String,
        dnsCache: MutableMap<String, HlsDnsCacheEntry>
    ): Boolean {
        // Página ou playlist local de verdade: rede local é o contexto
        // que o usuário já abriu, não SSRF plantado.
        if ((pageUrl.isNotBlank() &&
                isLocalOrPrivateHost(hostFromUrl(pageUrl))) ||
            isLocalOrPrivateHost(hostFromUrl(anchorUrl))
        ) {
            return false
        }
        val host = hostFromUrl(url) ?: return true
        if (isLocalOrPrivateHost(host)) return true
        // Cache com TTL: resolução velha (IP público↔privado trocou
        // no meio de um download longo) expira e resolve de novo;
        // falha de conexão também invalida (ver fetchStream).
        val nowMs = System.currentTimeMillis()
        // Leitura/gravação sob o monitor do mapa (worker × cleanup
        // da UI); a resolução em si fica fora do lock.
        synchronized(dnsCache) { dnsCache[host] }
            ?.takeIf { hlsDnsCacheFresh(it, nowMs) }
            ?.let { return it.resolvesToPrivate }
        val resolved = try {
            InetAddress.getAllByName(host)
                .any { isLocalOrPrivateHost(it.hostAddress) }
        } catch (_: Exception) {
            // Falha de resolução é transitória: não cacheia como
            // privado pela vida do job; o retry resolve de novo.
            synchronized(dnsCache) { dnsCache.remove(host) }
            throw DnsResolutionException()
        }
        synchronized(dnsCache) {
            dnsCache[host] = HlsDnsCacheEntry(resolved, nowMs)
        }
        return resolved
    }

    /** Disco cheio de verdade (errno ENOSPC ou mensagem do FS). */
    private fun isDiskFull(e: Throwable): Boolean {
        var cause: Throwable? = e
        while (cause != null) {
            if (cause is android.system.ErrnoException &&
                cause.errno == android.system.OsConstants.ENOSPC
            ) {
                return true
            }
            if (cause.message?.contains("No space left") == true) {
                return true
            }
            cause = cause.cause
        }
        return false
    }

    /**
     * Erro humano para a UI (inspeção/adição também passam aqui).
     * [itemExists] falso na inspeção/adição: ainda não há item na
     * lista, então a orientação nunca é "exclua este item".
     */
    fun humanHlsError(
        e: Throwable,
        itemExists: Boolean = true
    ): String = when (e) {
        is ProxyPausedException -> proxyPausedMessage
        is HlsException -> e.message
            ?: "Não foi possível baixar este vídeo HLS. Tente de novo."
        is BlockedTargetException ->
            "Um pedaço deste vídeo aponta para a sua rede local a " +
                "partir de uma página pública e foi barrado por " +
                "segurança. Baixe pela página original do vídeo."
        is HttpStatusException ->
            hlsHttpErrorMessage(e.code, itemExists)
        is IllegalStateException ->
            // Erro próprio já humano (pasta SAF, exclusão, atualizar
            // link): preserva a orientação em vez de trocar pelo
            // genérico do HLS. Só prefixos próprios conhecidos —
            // texto livre de exceção nunca passa.
            e.message?.takeIf { msg ->
                msg.contains("pasta escolhida") ||
                    msg.startsWith("O download foi excluído") ||
                    msg.startsWith("Atualizar o link não vale") ||
                    msg.startsWith("Link DASH") ||
                    msg.startsWith("Neste vídeo HLS")
            } ?: "Não foi possível baixar este vídeo HLS. Toque em " +
                "tentar de novo."
        is IncompleteException ->
            "Um pedaço do vídeo veio incompleto e o download parou. " +
                "Confira sua conexão e toque em tentar de novo."
        is InvalidPieceException ->
            "Um pedaço do vídeo veio inválido (pode ser uma página " +
                "de erro do servidor) e foi descartado. Toque em " +
                "tentar de novo; se repetir, baixe de novo pela página."
        is IOException -> if (isDiskFull(e)) {
            "Sem espaço livre no aparelho para os pedaços do vídeo. " +
                "Libere espaço e toque em tentar de novo; os pedaços " +
                "já baixados não rebaixam."
        } else {
            "Sem conexão com o servidor no meio do vídeo. Confira " +
                "sua internet e toque em tentar de novo; os pedaços " +
                "já baixados não rebaixam."
        }
        else ->
            "Não foi possível baixar este vídeo HLS. Toque em tentar " +
                "de novo."
    }
}
