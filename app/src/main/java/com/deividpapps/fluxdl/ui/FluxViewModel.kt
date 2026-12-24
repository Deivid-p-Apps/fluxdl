package com.deividpapps.fluxdl.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deividpapps.fluxdl.core.ChunkInfo
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.core.ProbeOutcome
import com.deividpapps.fluxdl.core.ProbeResult
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.DownloadFilter
import com.deividpapps.fluxdl.data.DownloadRepository
import com.deividpapps.fluxdl.data.SettingsStore
import com.deividpapps.fluxdl.data.SortMode
import com.deividpapps.fluxdl.data.BrowserHistoryEntry
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.UserAction
import com.deividpapps.fluxdl.data.batchSummary
import com.deividpapps.fluxdl.data.humanizeCodedError
import com.deividpapps.fluxdl.data.humanizeError
import com.deividpapps.fluxdl.data.addBrowserHistoryEntry
import com.deividpapps.fluxdl.data.UnifiedItem
import com.deividpapps.fluxdl.data.applyUnifiedFilters
import com.deividpapps.fluxdl.data.batchPlan
import com.deividpapps.fluxdl.data.httpItemKey
import com.deividpapps.fluxdl.data.isPinnedKey
import com.deividpapps.fluxdl.data.matchesUnifiedFilter
import com.deividpapps.fluxdl.data.toUnified
import com.deividpapps.fluxdl.data.mergeTorrentFiles
import com.deividpapps.fluxdl.data.torrentErrorText
import com.deividpapps.fluxdl.data.torrentItemKey
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.encodeBrowserHistory
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.sanitizeBrowserHistoryUrl
import com.deividpapps.fluxdl.data.BrowserFavorite
import com.deividpapps.fluxdl.data.FavoriteWriteResult
import com.deividpapps.fluxdl.data.addFavorite
import com.deividpapps.fluxdl.data.applyBackupSettings
import com.deividpapps.fluxdl.data.browserFavorite
import com.deividpapps.fluxdl.data.decodeBrowserFavorites
import com.deividpapps.fluxdl.data.encodeBrowserFavorites
import com.deividpapps.fluxdl.data.removeFavorite
import com.deividpapps.fluxdl.data.FavoriteRestoreResult
import com.deividpapps.fluxdl.data.restoreFavoriteOutcome
import com.deividpapps.fluxdl.data.updateFavorite
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.data.BackupDecodeResult
import com.deividpapps.fluxdl.data.BackupError
import com.deividpapps.fluxdl.data.backupFilterListKey
import com.deividpapps.fluxdl.data.backupPreview
import com.deividpapps.fluxdl.data.decodeBackup
import com.deividpapps.fluxdl.data.BACKUP_MAX_FILE_BYTES
import com.deividpapps.fluxdl.data.encodeBackupForExport
import com.deividpapps.fluxdl.data.fluxBackupFromState
import com.deividpapps.fluxdl.data.toUi
import com.deividpapps.fluxdl.data.HlsVariant
import com.deividpapps.fluxdl.data.hlsItemKey
import com.deividpapps.fluxdl.data.isSegmentDownloadId
import com.deividpapps.fluxdl.data.toUnifiedHls
import com.deividpapps.fluxdl.data.toUnifiedDash
import com.deividpapps.fluxdl.data.isDashDownloadId
import com.deividpapps.fluxdl.data.dashItemKey
import com.deividpapps.fluxdl.data.DashQuality
import com.deividpapps.fluxdl.data.AutomationBlock
import com.deividpapps.fluxdl.data.TorrentWaitReason
import com.deividpapps.fluxdl.data.ItemAutomationMode
import com.deividpapps.fluxdl.data.LinkRefreshVerdict
import com.deividpapps.fluxdl.data.decideLinkRefresh
import com.deividpapps.fluxdl.service.AutomationRuntime
import com.deividpapps.fluxdl.service.EngineState
import com.deividpapps.fluxdl.service.SegmentRuntime
import com.deividpapps.fluxdl.service.TorrentRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FluxUiState(
    val downloads: List<UiDownload> = emptyList(),
    /** Torrents do motor librqbit (lista única: mesmo estado). */
    val torrents: List<TorrentSnapshot> = emptyList(),
    /** Vídeos HLS/DASH do SegmentRuntime (lista única: mesmo estado). */
    val segmentDownloads: List<UiDownload> = emptyList(),
    val torrentLoading: Boolean = false,
    /** Listagem torrent autoritativa (ausência prova exclusão). */
    val torrentListedOk: Boolean = false,
    /** Carga HLS/DASH autoritativa (idem, segmentos). */
    val segmentLoadAuthoritative: Boolean = false,
    val torrentLoadError: String? = null,
    val loading: Boolean = true,
    val filter: DownloadFilter = DownloadFilter.ALL,
    val category: DownloadCategory? = null,
    val query: String = "",
    val sort: SortMode = SortMode.RECENT,
    /** Chaves da lista única (http:<id> / torrent:<id>). */
    val selectedIds: Set<String> = emptySet(),
    val pinnedOnly: Boolean = false,
    val selectionMode: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val totalSpeedHistory: List<Float> = emptyList(),
    val histories: Map<String, List<Float>> = emptyMap(),
    /** Versão monotônica do histórico: tick velho não regride o gráfico. */
    val speedHistoryVersion: Long = 0L,
    val chunks: List<ChunkInfo> = emptyList(),
    /** Dono do mapa de chunks: mapa de outro download nunca é exibido. */
    val chunksOwnerId: String? = null,
    val message: String? = null,
    val engineFailed: Boolean = false,
    // Derivados calculados no ViewModel em Dispatchers.Default a cada
    // snapshot: antes eram getters/remember chaveados pela lista nova de
    // cada tick (~250 ms), recalculando filtro/contagens/ordenação na
    // composição da Home e do drawer.
    /** Lista única filtrada/ordenada (HTTP + torrent). */
    val filteredItems: List<UnifiedItem> = emptyList(),
    /** Todos os itens da lista única, sem filtro (lote/detalhe). */
    val unifiedItems: List<UnifiedItem> = emptyList(),
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val filterCounts: Map<DownloadFilter, Int> = emptyMap(),
    val categoryCounts: Map<DownloadCategory, Int> = emptyMap(),
    val pinnedItems: List<UnifiedItem> = emptyList(),
    val recentItems: List<UnifiedItem> = emptyList(),
    val totalSpeedBps: Long = 0L,
    /** Chaves de dedupe dos downloads existentes (captura/importação),
     *  calculadas em Default, nunca na composição a cada tick. */
    val existingDedupeKeys: Set<String> = emptySet(),
    /** Motivo da espera por automação, por chave da lista única. */
    val automationBlocks: Map<String, AutomationBlock> = emptyMap(),
    /** Espera de torrent (fila/teto de seed), por chave da lista. */
    val torrentWaits: Map<String, TorrentWaitReason> = emptyMap()
)

/** Resultado da conferência do link novo (fluxo guiado). */
data class LinkRefreshCheck(
    val verdict: LinkRefreshVerdict,
    val probeTotalBytes: Long,
    val errorText: String?
)

/** Derivados da lista única (função pura, testada). */
data class DerivedDownloads(
    val filtered: List<UnifiedItem>,
    val unified: List<UnifiedItem>,
    val activeCount: Int,
    val queuedCount: Int,
    val filterCounts: Map<DownloadFilter, Int>,
    val categoryCounts: Map<DownloadCategory, Int>,
    val pinned: List<UnifiedItem>,
    val recent: List<UnifiedItem>,
    val totalSpeedBps: Long,
    val existingDedupeKeys: Set<String>
)

/**
 * Junta HTTP + torrent + HLS/DASH na lista única e deriva
 * contagens/filtros. [torrentItems] já vem projetado (com
 * firstSeen); [torrentInfoHashes] alimenta o dedupe de
 * captura/importação (magnet já existente não é oferecido de novo).
 * HLS/DASH entram no dedupe só pelo HASH da fonte (a URL exibível
 * não tem token e casar por ela bloquearia link novo do mesmo
 * vídeo): o clipboard não reoferece o m3u8/.mpd que já está
 * baixando.
 */
fun deriveDownloads(
    downloads: List<UiDownload>,
    filter: DownloadFilter,
    category: DownloadCategory?,
    query: String,
    sort: SortMode,
    pinnedIds: Set<String>,
    torrentItems: List<UnifiedItem> = emptyList(),
    torrentInfoHashes: List<String> = emptyList(),
    pinnedOnly: Boolean = false,
    segmentDownloads: List<UiDownload> = emptyList(),
    automationBlocks: Map<String, AutomationBlock> = emptyMap(),
    torrentWaits: Map<String, TorrentWaitReason> = emptyMap()
): DerivedDownloads {
    val unified = (downloads.map { it.toUnified() } +
        segmentDownloads.map {
            if (isDashDownloadId(it.id)) it.toUnifiedDash()
            else it.toUnifiedHls()
        } + torrentItems).map { item ->
        val block = automationBlocks[item.key]
        val wait = torrentWaits[item.key]
        var projected = item
        if (block != null && item.status == "PAUSED") {
            projected = projected.copy(automationBlock = block)
        }
        // Fila espera PAUSED; teto de seed para FINISHED (e o ciclo
        // que pausa ainda mostra SEEDING por um poll).
        if (wait != null &&
            item.status in setOf("PAUSED", "FINISHED", "SEEDING")
        ) {
            projected = projected.copy(torrentWait = wait)
        }
        projected
    }
    return DerivedDownloads(
        filtered = applyUnifiedFilters(
            unified, filter, category, query, sort, pinnedIds, pinnedOnly
        ),
        unified = unified,
        activeCount = unified.count { it.isActive },
        // Stat "Na fila" = mesmo conjunto do filtro QUEUED
        // (fila/agendado/pausado, os dois tipos).
        queuedCount = unified.count {
            matchesUnifiedFilter(it, DownloadFilter.QUEUED)
        },
        filterCounts = DownloadFilter.entries.associateWith { f ->
            unified.count { matchesUnifiedFilter(it, f) }
        },
        categoryCounts = DownloadCategory.entries.associateWith { cat ->
            unified.count { it.category == cat }
        },
        pinned = unified.filter { isPinnedKey(pinnedIds, it.key) },
        recent = unified.sortedWith(
            compareByDescending<UnifiedItem> { it.createdAtMs }
                .thenBy { it.key }
        ).take(6),
        // Velocidade total = download dos dois motores (upload do
        // seed aparece no card/detalhe do torrent, não no gráfico).
        totalSpeedBps = unified.sumOf { it.downloadBps },
        existingDedupeKeys = downloads.mapTo(HashSet()) {
            com.deividpapps.fluxdl.data.linkDedupeKey(
                com.deividpapps.fluxdl.data.CapturedLinkKind.HTTP, it.url
            )
        }.apply {
            torrentInfoHashes.forEach { hash ->
                add("magnet:" + hash.lowercase(java.util.Locale.ROOT))
            }
            segmentDownloads.forEach { segment ->
                segment.sourceDedupeHashes.forEach { add("sha256:$it") }
            }
        }
    )
}

/** Snapshot já transformado em Default, com os parâmetros usados. */
private data class MappedSnapshots(
    val ui: List<UiDownload>,
    val torrents: List<TorrentSnapshot>,
    val segmentDownloads: List<UiDownload>,
    val totalHistory: List<Float>,
    val histories: Map<String, List<Float>>,
    val historyVersion: Long,
    val derived: DerivedDownloads,
    val filter: DownloadFilter,
    val category: DownloadCategory?,
    val query: String,
    val sort: SortMode,
    val pinnedIds: Set<String>,
    val pinnedOnly: Boolean,
    val automationBlocks: Map<String, AutomationBlock>,
    val torrentWaits: Map<String, TorrentWaitReason>
)

class FluxViewModel(
    private val repo: DownloadRepository,
    private val store: SettingsStore,
    /** Contexto da aplicação (nunca Activity): ações do torrent. */
    private val appContext: Context? = null,
    private val engineState: StateFlow<EngineState> =
        MutableStateFlow(EngineState.READY)
) : ViewModel() {

    private val _state = MutableStateFlow(FluxUiState(settings = store.current))
    val state: StateFlow<FluxUiState> = _state.asStateFlow()

    // Snapshot do torrent não traz data de criação: "recentes" usa
    // quando o item foi visto pela 1ª vez neste processo (restaurado
    // na abertura entra como visto agora, ordem entre eles pelo id).
    private val torrentFirstSeenMs = mutableMapOf<Long, Long>()

    // Históricos de velocidade (total + por item, chave única):
    // avançam nos ticks HTTP e, quando só torrent está ativo, nos
    // polls do torrent — antes o gráfico congelava sem HTTP ativo.
    private val historyLock = Any()
    private var totalHistory: List<Float> = emptyList()
    private var speedHistories: Map<String, List<Float>> = emptyMap()
    private var wasTorrentActive = false
    private var historyVersion = 0L

    /** Tick HTTP: total sempre avança; por item só quem está ativo. */
    private fun advanceHistoriesFromHttp(
        ui: List<UiDownload>,
        totalSpeedBps: Long
    ): Triple<List<Float>, Map<String, List<Float>>, Long> =
        synchronized(historyLock) {
            val liveHttpKeys = ui.mapTo(HashSet()) { httpItemKey(it.id) }
            val next = speedHistories.filterKeys {
                !it.startsWith("http:") || it in liveHttpKeys
            }.toMutableMap()
            for (d in ui) {
                if (d.isActive) {
                    val key = httpItemKey(d.id)
                    next[key] = ((next[key] ?: emptyList()) +
                        (d.speedBps / 1024f)).takeLast(90)
                }
            }
            speedHistories = next
            totalHistory =
                (totalHistory + (totalSpeedBps / 1024f)).takeLast(90)
            Triple(totalHistory, speedHistories, ++historyVersion)
        }

    /**
     * Poll do torrent (1 s): histórico por torrent ativo e, sem
     * HTTP ativo para avançar o total, o total também (download
     * dos dois motores). Com HTTP ativo o tick HTTP já avança o
     * total incluindo o torrent — sem ponto duplicado.
     */
    private fun advanceHistoriesFromTorrents(
        torrents: List<TorrentSnapshot>,
        httpDownloads: List<UiDownload>,
        segmentDownloads: List<UiDownload> = emptyList()
    ): Triple<List<Float>, Map<String, List<Float>>, Long> =
        synchronized(historyLock) {
            val liveTorrentKeys =
                torrents.mapTo(HashSet()) { torrentItemKey(it.id) }
            val next = speedHistories.filterKeys {
                !it.startsWith("torrent:") || it in liveTorrentKeys
            }.toMutableMap()
            var torrentActive = false
            var torrentBps = 0L
            for (t in torrents) {
                if (t.status == "LIVE" || t.status == "INITIALIZING") {
                    torrentActive = true
                    torrentBps += t.downloadBps
                    val key = torrentItemKey(t.id)
                    next[key] = ((next[key] ?: emptyList()) +
                        (t.downloadBps / 1024f)).takeLast(90)
                } else if (t.status == "SEEDING") {
                    torrentActive = true
                    // Gráfico por item semeando plota o UPLOAD (o
                    // detalhe declara isso na legenda do gráfico).
                    val key = torrentItemKey(t.id)
                    next[key] = ((next[key] ?: emptyList()) +
                        (t.uploadBps / 1024f)).takeLast(90)
                }
            }
            speedHistories = next
            val httpActive = httpDownloads.any { it.isActive }
            if (!httpActive && (torrentActive || wasTorrentActive)) {
                val httpBps = httpDownloads
                    .filter { it.isActive }.sumOf { it.speedBps }
                val segmentBps = segmentDownloads
                    .filter { it.isActive }.sumOf { it.speedBps }
                totalHistory = (totalHistory +
                    ((httpBps + torrentBps + segmentBps) / 1024f)).takeLast(90)
            }
            wasTorrentActive = torrentActive
            Triple(totalHistory, speedHistories, ++historyVersion)
        }

    /**
     * Tick HLS/DASH: histórico por vídeo ativo e, sem HTTP nem
     * torrent ativos para avançar o total, o total também — gráfico
     * não congela com só vídeo em partes baixando.
     */
    private fun advanceHistoriesFromSegments(
        segments: List<UiDownload>,
        httpDownloads: List<UiDownload>,
        torrents: List<TorrentSnapshot>
    ): Triple<List<Float>, Map<String, List<Float>>, Long> =
        synchronized(historyLock) {
            fun keyOf(d: UiDownload): String =
                if (isDashDownloadId(d.id)) dashItemKey(d.id)
                else hlsItemKey(d.id)
            val liveSegmentKeys = segments.mapTo(HashSet()) { keyOf(it) }
            val next = speedHistories.filterKeys {
                (!it.startsWith("hls:") && !it.startsWith("dash:")) ||
                    it in liveSegmentKeys
            }.toMutableMap()
            var segmentActive = false
            var segmentBps = 0L
            for (d in segments) {
                if (d.isActive) {
                    segmentActive = true
                    segmentBps += d.speedBps
                    val key = keyOf(d)
                    next[key] = ((next[key] ?: emptyList()) +
                        (d.speedBps / 1024f)).takeLast(90)
                }
            }
            speedHistories = next
            val othersActive = httpDownloads.any { it.isActive } ||
                torrents.any {
                    it.status == "LIVE" || it.status == "INITIALIZING" ||
                        it.status == "SEEDING"
                }
            if (!othersActive && segmentActive) {
                totalHistory = (totalHistory +
                    (segmentBps / 1024f)).takeLast(90)
            }
            Triple(totalHistory, speedHistories, ++historyVersion)
        }

    private fun torrentItemsOf(
        torrents: List<TorrentSnapshot>
    ): List<UnifiedItem> {
        // Chamado dos dois caminhos de derivados (Default): mapa
        // comum sem lock corrompia com acesso concorrente.
        synchronized(torrentFirstSeenMs) {
            val now = System.currentTimeMillis()
            val liveIds = torrents.mapTo(HashSet()) { it.id }
            torrentFirstSeenMs.keys.retainAll(liveIds)
            return torrents.map { snap ->
                val firstSeen = torrentFirstSeenMs.getOrPut(snap.id) { now }
                snap.toUnified(firstSeen)
            }
        }
    }

    init {
        // Histórico legado com token em disco: regrava sanitizado já na
        // carga, sem esperar a próxima navegação pra purgar o arquivo.
        val storedHistory = store.current.browserHistory
        if (storedHistory.isNotBlank()) {
            val sanitized = encodeBrowserHistory(
                decodeBrowserHistory(storedHistory)
            )
            if (sanitized != storedHistory) {
                store.update { it.copy(browserHistory = sanitized) }
            }
        }
        viewModelScope.launch {
            store.flow.collect { settings ->
                val pinnedChanged =
                    _state.value.settings.pinnedIds != settings.pinnedIds
                _state.update { it.copy(settings = settings) }
                // Fixados do drawer dependem de pinnedIds: sem snapshot
                // novo (app ocioso) o derivado ficaria velho.
                if (pinnedChanged) scheduleDerivedRecompute()
            }
        }
        viewModelScope.launch {
            TorrentRuntime.waits.collect { waits ->
                if (_state.value.torrentWaits != waits) {
                    _state.update { it.copy(torrentWaits = waits) }
                    scheduleDerivedRecompute()
                }
            }
        }
        viewModelScope.launch {
            AutomationRuntime.blocks.collect { blocks ->
                if (_state.value.automationBlocks != blocks) {
                    _state.update { it.copy(automationBlocks = blocks) }
                    scheduleDerivedRecompute()
                }
            }
        }
        viewModelScope.launch {
            engineState.collect { es ->
                _state.update {
                    it.copy(
                        engineFailed = es == EngineState.FAILED,
                        // Retry após FAILED volta a mostrar loading em
                        // vez de uma Home vazia enganosa.
                        loading = es == EngineState.LOADING &&
                            it.downloads.isEmpty()
                    )
                }
            }
        }
        // Torrents na mesma lista: coletar o StateFlow não sobe a
        // sessão/DHT (quem restaura é a visibilidade da tela e o
        // startIfPersisted da Application) — só reflete o motor.
        viewModelScope.launch {
            TorrentRuntime.snapshots.collect { rawTorrents ->
                // Poll leve publica sem arquivos: herda os conhecidos
                // para o card não regredir total/% da seleção.
                val torrents = mergeTorrentFiles(
                    _state.value.torrents, rawTorrents
                )
                val (history, histories, version) =
                    advanceHistoriesFromTorrents(
                        torrents, _state.value.downloads,
                        _state.value.segmentDownloads
                    )
                _state.update {
                    if (version >= it.speedHistoryVersion) {
                        it.copy(
                            torrents = torrents,
                            totalSpeedHistory = history,
                            histories = histories,
                            speedHistoryVersion = version
                        )
                    } else {
                        it.copy(torrents = torrents)
                    }
                }
                scheduleDerivedRecompute()
            }
        }
        viewModelScope.launch {
            TorrentRuntime.loading.collect { loading ->
                _state.update { it.copy(torrentLoading = loading) }
            }
        }
        viewModelScope.launch {
            TorrentRuntime.listedOk.collect { listedOk ->
                _state.update { it.copy(torrentListedOk = listedOk) }
            }
        }
        viewModelScope.launch {
            TorrentRuntime.loadError.collect { error ->
                _state.update { it.copy(torrentLoadError = error) }
            }
        }
        // HLS/DASH na mesma lista: coletar o StateFlow não baixa nada —
        // quem retoma é o startIfPersisted da Application/boot.
        // Lista + autoritativo num combine só, aplicados no mesmo
        // _state.update: coletores separados deixavam a UI ver
        // autoritativo=true com a lista pré-carga por um tick
        // (seleção/espera podada de item que tinha carregado). O
        // runtime também publica antes de subir o flag; o combine
        // fecha a corrida do lado da UI mesmo com os dois
        // StateFlows emitindo em sequência.
        viewModelScope.launch {
            var lastSegments: List<UiDownload>? = null
            combine(
                SegmentRuntime.downloads,
                SegmentRuntime.loadAuthoritative
            ) { segments, authoritative -> segments to authoritative }
                .collect { (segments, authoritative) ->
                    // Emissão só do flag (lista igual): não avança
                    // histórico de novo — ponto duplicado no
                    // gráfico por um flip de carga.
                    if (segments == lastSegments) {
                        _state.update {
                            it.copy(
                                segmentDownloads = segments,
                                segmentLoadAuthoritative = authoritative
                            )
                        }
                        return@collect
                    }
                    lastSegments = segments
                    val (history, histories, version) =
                        advanceHistoriesFromSegments(
                            segments, _state.value.downloads,
                            _state.value.torrents
                        )
                    _state.update {
                        if (version >= it.speedHistoryVersion) {
                            it.copy(
                                segmentDownloads = segments,
                                segmentLoadAuthoritative = authoritative,
                                totalSpeedHistory = history,
                                histories = histories,
                                speedHistoryVersion = version
                            )
                        } else {
                            it.copy(
                                segmentDownloads = segments,
                                segmentLoadAuthoritative = authoritative
                            )
                        }
                    }
                    scheduleDerivedRecompute()
                }
        }
        // Transformação (map de todos os snapshots + históricos +
        // derivados) fora da main: callbacks do Rust chegam a cada
        // ~250 ms por download e rodar isso na main roubava frame de
        // toque/animação.
        viewModelScope.launch {
            // StateFlow já funde valores iguais (operator fusion):
            // distinctUntilChanged aqui é deprecado e sem efeito.
            repo.snapshots
                .map { snaps ->
                    val ui = snaps.map { it.toUi() }
                    val st = _state.value
                    val pinnedIds = store.current.pinnedIds
                    val derived = deriveDownloads(
                        ui, st.filter, st.category, st.query, st.sort,
                        pinnedIds,
                        torrentItems = torrentItemsOf(st.torrents),
                        torrentInfoHashes = st.torrents.map { it.infoHash },
                        pinnedOnly = st.pinnedOnly,
                        segmentDownloads = st.segmentDownloads,
                        automationBlocks = st.automationBlocks,
                        torrentWaits = st.torrentWaits
                    )
                    val (history, histories, version) =
                        advanceHistoriesFromHttp(ui, derived.totalSpeedBps)
                    MappedSnapshots(
                        ui, st.torrents, st.segmentDownloads,
                        history, histories, version,
                        derived,
                        st.filter, st.category, st.query, st.sort, pinnedIds,
                        st.pinnedOnly,
                        automationBlocks = st.automationBlocks,
                        torrentWaits = st.torrentWaits
                    )
                }
                .flowOn(Dispatchers.Default)
                .collect { mapped ->
                    _state.update { st ->
                        st.copy(
                            downloads = mapped.ui,
                            // Lista vazia inicial não é "sem downloads":
                            // é o motor ainda subindo em IO.
                            loading = engineState.value ==
                                EngineState.LOADING,
                            // Poll torrent pode ter avançado o
                            // histórico depois deste snapshot: versão
                            // menor nunca regride o gráfico.
                            totalSpeedHistory =
                                if (mapped.historyVersion >=
                                    st.speedHistoryVersion
                                ) {
                                    mapped.totalHistory
                                } else {
                                    st.totalSpeedHistory
                                },
                            histories =
                                if (mapped.historyVersion >=
                                    st.speedHistoryVersion
                                ) {
                                    mapped.histories
                                } else {
                                    st.histories
                                },
                            speedHistoryVersion = maxOf(
                                mapped.historyVersion,
                                st.speedHistoryVersion
                            ),
                            selectedIds = st.selectedIds.intersect(
                                mapped.derived.unified.map { it.key }.toSet()
                            ),
                            // Seleção que esvaziou (exclusão) sai do
                            // modo seleção: barra "0 selecionado(s)"
                            // presa era o sintoma.
                            selectionMode = st.selectionMode &&
                                st.selectedIds.any { key ->
                                    mapped.derived.unified.any {
                                        it.key == key
                                    }
                                },
                            filteredItems = mapped.derived.filtered,
                            unifiedItems = mapped.derived.unified,
                            activeCount = mapped.derived.activeCount,
                            queuedCount = mapped.derived.queuedCount,
                            filterCounts = mapped.derived.filterCounts,
                            categoryCounts = mapped.derived.categoryCounts,
                            pinnedItems = mapped.derived.pinned,
                            recentItems = mapped.derived.recent,
                            totalSpeedBps = mapped.derived.totalSpeedBps,
                            existingDedupeKeys =
                                mapped.derived.existingDedupeKeys
                        )
                    }
                    // Filtro/busca/pin mudou enquanto o snapshot era
                    // transformado: o derivado aplicado já nasceu velho.
                    val now = _state.value
                    if (now.filter != mapped.filter ||
                        now.category != mapped.category ||
                        now.query != mapped.query ||
                        now.sort != mapped.sort ||
                        now.pinnedOnly != mapped.pinnedOnly ||
                        now.torrents !== mapped.torrents ||
                        now.segmentDownloads !== mapped.segmentDownloads ||
                        now.settings.pinnedIds != mapped.pinnedIds ||
                        now.automationBlocks != mapped.automationBlocks ||
                        now.torrentWaits != mapped.torrentWaits
                    ) {
                        scheduleDerivedRecompute()
                    }
                }
        }
    }

    /**
     * Recalcula derivados fora da main quando só os parâmetros mudam
     * (filtro/categoria/busca/ordenação/pin). A guarda de identidade +
     * parâmetros impede aplicar resultado velho sobre snapshot mais novo.
     */
    // Só o recompute mais recente interessa: digitar na busca lançava
    // um job por tecla e os velhos rodavam até o fim só para a guarda
    // descartar o resultado.
    private var derivedJob: Job? = null

    private fun scheduleDerivedRecompute() {
        val captured = _state.value
        derivedJob?.cancel()
        derivedJob = viewModelScope.launch(Dispatchers.Default) {
            val derived = deriveDownloads(
                captured.downloads, captured.filter, captured.category,
                captured.query, captured.sort, captured.settings.pinnedIds,
                torrentItems = torrentItemsOf(captured.torrents),
                torrentInfoHashes = captured.torrents.map { it.infoHash },
                pinnedOnly = captured.pinnedOnly,
                segmentDownloads = captured.segmentDownloads,
                automationBlocks = captured.automationBlocks,
                torrentWaits = captured.torrentWaits
            )
            // deriveDownloads é CPU sem suspensão: sem isto, job
            // cancelado no meio ainda aplicaria o resultado.
            ensureActive()
            _state.update { st ->
                if (st.downloads === captured.downloads &&
                    st.torrents === captured.torrents &&
                    st.segmentDownloads === captured.segmentDownloads &&
                    st.filter == captured.filter &&
                    st.category == captured.category &&
                    st.query == captured.query &&
                    st.sort == captured.sort &&
                    st.pinnedOnly == captured.pinnedOnly &&
                    st.settings.pinnedIds == captured.settings.pinnedIds &&
                    st.automationBlocks == captured.automationBlocks &&
                    st.torrentWaits == captured.torrentWaits
                ) {
                    st.copy(
                        filteredItems = derived.filtered,
                        unifiedItems = derived.unified,
                        activeCount = derived.activeCount,
                        queuedCount = derived.queuedCount,
                        filterCounts = derived.filterCounts,
                        categoryCounts = derived.categoryCounts,
                        pinnedItems = derived.pinned,
                        recentItems = derived.recent,
                        totalSpeedBps = derived.totalSpeedBps,
                        existingDedupeKeys = derived.existingDedupeKeys,
                        selectedIds = st.selectedIds.intersect(
                            derived.unified.map { it.key }.toSet()
                        ),
                        selectionMode = st.selectionMode &&
                            st.selectedIds.any { key ->
                                derived.unified.any { it.key == key }
                            }
                    )
                } else {
                    st
                }
            }
        }
    }

    private fun io(action: UserAction = UserAction.GENERIC, block: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                // Nunca texto cru: humanizador central (msg=/classe
                // fora); erro próprio do HLS já é humano e passa pelo
                // humanizador dele (prefixos conhecidos).
                _state.update {
                    it.copy(
                        message = if (
                            t is com.deividpapps.fluxdl.data.HlsException ||
                            t is com.deividpapps.fluxdl.data.DashException ||
                            t.message?.startsWith("Atualizar o link") ==
                            true ||
                            t.message?.startsWith("O download foi " +
                                "excluído") == true
                        ) {
                            SegmentRuntime.humanHlsError(t)
                        } else {
                            humanizeError(t, action)
                        }
                    )
                }
            }
        }
    }

    /**
     * Lote misto com resumo honesto: cada chave roteia para o seu
     * motor (http: -> Rust HTTP, torrent: -> librqbit), sucesso/
     * falha contados juntos, nunca silêncio nem texto cru.
     */
    private fun ioBatchKeys(
        verbPast: String,
        action: UserAction,
        keys: List<String>,
        block: suspend (String) -> Unit
    ) {
        if (keys.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            var success = 0
            val failures = mutableListOf<String>()
            for (key in keys) {
                try {
                    block(key)
                    success++
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    failures += when {
                        key.startsWith("torrent:") ->
                            torrentErrorText(t, action)
                        key.startsWith("hls:") ->
                            SegmentRuntime.humanHlsError(t)
                        key.startsWith("dash:") ->
                            SegmentRuntime.humanHlsError(
                                t, isDash = true
                            )
                        else -> humanizeError(t, action)
                    }
                }
            }
            batchSummary(verbPast, success, failures)?.let { summary ->
                _state.update { it.copy(message = summary) }
            }
        }
    }

    private fun torrentIdOf(key: String): Long? =
        key.removePrefix("torrent:").toLongOrNull()

    // Sem contexto/id válido é FALHA contada no resumo do lote,
    // nunca sucesso silencioso (mesmo contrato do deleteSelected).
    private suspend fun pauseKey(key: String) {
        when {
            key.startsWith("torrent:") -> {
                val ctx = appContext
                    ?: throw IllegalStateException("sem contexto")
                val id = torrentIdOf(key)
                    ?: throw IllegalStateException("torrent inválido")
                TorrentRuntime.pause(ctx, id)
            }
            key.startsWith("hls:") ->
                SegmentRuntime.pause(key.removePrefix("hls:"))
            key.startsWith("dash:") ->
                SegmentRuntime.pause(key.removePrefix("dash:"))
            key.startsWith("http:") ->
                repo.pause(key.removePrefix("http:"))
            else -> throw IllegalStateException("chave inválida")
        }
    }

    private suspend fun resumeKey(key: String) {
        when {
            key.startsWith("torrent:") -> {
                val ctx = appContext
                    ?: throw IllegalStateException("sem contexto")
                val id = torrentIdOf(key)
                    ?: throw IllegalStateException("torrent inválido")
                TorrentRuntime.resume(ctx, id)
            }
            key.startsWith("hls:") ->
                SegmentRuntime.resume(key.removePrefix("hls:"))
            key.startsWith("dash:") ->
                SegmentRuntime.resume(key.removePrefix("dash:"))
            key.startsWith("http:") ->
                repo.resume(key.removePrefix("http:"))
            else -> throw IllegalStateException("chave inválida")
        }
        // Retomada manual fora da regra é re-segurada já (modo não
        // muda; "baixar agora" é o caminho que ignora janela).
        appContext?.let { AutomationRuntime.evaluateSoon(it, force = true) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    fun setFilter(filter: DownloadFilter) {
        _state.update { it.copy(filter = filter) }
        scheduleDerivedRecompute()
    }

    fun setCategory(category: DownloadCategory?) {
        _state.update { it.copy(category = category) }
        scheduleDerivedRecompute()
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
        scheduleDerivedRecompute()
    }

    fun setSort(sort: SortMode) {
        _state.update { it.copy(sort = sort) }
        scheduleDerivedRecompute()
    }

    fun setPinnedOnly(pinnedOnly: Boolean) {
        _state.update { it.copy(pinnedOnly = pinnedOnly) }
        scheduleDerivedRecompute()
    }

    fun toggleSelect(id: String) {
        _state.update { st ->
            val next = if (id in st.selectedIds) st.selectedIds - id else st.selectedIds + id
            st.copy(selectedIds = next, selectionMode = next.isNotEmpty())
        }
    }

    fun enterSelection(id: String) {
        _state.update { it.copy(selectionMode = true, selectedIds = it.selectedIds + id) }
    }

    fun exitSelection() {
        _state.update { it.copy(selectionMode = false, selectedIds = emptySet()) }
    }

    fun pause(id: String) = io(UserAction.PAUSE) {
        if (isSegmentDownloadId(id)) SegmentRuntime.pause(id) else repo.pause(id)
    }

    fun resume(id: String) = io(UserAction.RESUME) {
        if (isSegmentDownloadId(id)) SegmentRuntime.resume(id) else repo.resume(id)
        appContext?.let { AutomationRuntime.evaluateSoon(it, force = true) }
    }

    fun retry(id: String) = io(UserAction.RETRY) {
        if (isSegmentDownloadId(id)) SegmentRuntime.retry(id) else repo.retry(id)
        appContext?.let { AutomationRuntime.evaluateSoon(it, force = true) }
    }

    fun cancel(id: String) = io(UserAction.CANCEL) {
        if (isSegmentDownloadId(id)) SegmentRuntime.cancel(id) else repo.cancel(id)
    }

    fun delete(id: String, deleteFile: Boolean) {
        // Destino conhecido da UI: se o item já sumiu do motor
        // (fantasma), o arquivo ainda é limpo quando pedido.
        val known = _state.value.downloads.firstOrNull { it.id == id }
        io(UserAction.DELETE) {
            if (isSegmentDownloadId(id)) {
                SegmentRuntime.delete(id, deleteFile)
            } else {
                repo.delete(id, deleteFile, known?.outputUri, known?.outputPath)
            }
        }
        _state.update {
            val next = it.selectedIds - when {
                isDashDownloadId(id) -> dashItemKey(id)
                isSegmentDownloadId(id) -> hlsItemKey(id)
                else -> httpItemKey(id)
            }
            it.copy(
                selectedIds = next,
                selectionMode = it.selectionMode && next.isNotEmpty()
            )
        }
    }

    // --- Torrent (mesma lista, motor librqbit) ---

    private fun torrentIo(
        action: UserAction,
        successMessage: String? = null,
        block: suspend (Context) -> Unit
    ) {
        val ctx = appContext
        if (ctx == null) {
            _state.update {
                it.copy(
                    message = torrentErrorText(
                        IllegalStateException("sem contexto"), action
                    )
                )
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block(ctx)
                if (successMessage != null) {
                    _state.update { it.copy(message = successMessage) }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                _state.update {
                    it.copy(message = torrentErrorText(t, action))
                }
            }
        }
    }

    fun pauseTorrent(id: Long) = torrentIo(UserAction.PAUSE) { ctx ->
        TorrentRuntime.pause(ctx, id)
    }

    /**
     * Retomar torrent. Concluído com seed desligado: retomar =
     * semear — liga o seed (avisando) em vez de retomar e o motor
     * pausar de novo em seguida. [seedEnabledMessage] vem da tela
     * (strings.xml), nunca texto montado aqui.
     */
    fun resumeTorrent(id: Long, seedEnabledMessage: String) {
        val snap = _state.value.torrents.firstOrNull { it.id == id }
        val enablingSeed = snap?.status == "FINISHED" &&
            !_state.value.settings.torrentSeed
        if (enablingSeed) {
            updateSettings { it.copy(torrentSeed = true) }
            _state.update { it.copy(message = seedEnabledMessage) }
        }
        torrentIo(UserAction.RESUME) { ctx ->
            if (enablingSeed) TorrentRuntime.applySettingsNow()
            TorrentRuntime.resume(ctx, id)
            AutomationRuntime.evaluateSoon(ctx, force = true)
        }
    }

    fun deleteTorrent(id: Long, deleteFiles: Boolean, deletedMessage: String) {
        torrentIo(UserAction.DELETE, deletedMessage) { ctx ->
            TorrentRuntime.delete(ctx, id, deleteFiles)
        }
        _state.update {
            val next = it.selectedIds - torrentItemKey(id)
            it.copy(
                selectedIds = next,
                selectionMode = it.selectionMode && next.isNotEmpty()
            )
        }
    }

    fun updateTorrentFiles(
        id: Long,
        onlyFiles: Set<Int>,
        appliedMessage: String
    ) = torrentIo(UserAction.ADD, appliedMessage) { ctx ->
        // Ordenação fora da main (torrentIo roda em IO): o
        // toque em Aplicar não ordena milhares de índices.
        TorrentRuntime.updateOnlyFiles(ctx, id, onlyFiles.sorted())
    }

    fun pauseSelected(nothingMessage: String, pausedVerb: String) {
        // Só quem pode pausar (plano puro): concluído/cancelado no
        // lote não conta como "pausado" no resumo. Plano vazio
        // avisa "nada a fazer" — nunca silêncio.
        val plan = batchPlan(_state.value.unifiedItems, _state.value.selectedIds)
        if (plan.pauseKeys.isEmpty()) {
            _state.update { it.copy(message = nothingMessage) }
            return
        }
        ioBatchKeys(pausedVerb, UserAction.PAUSE, plan.pauseKeys) { key ->
            pauseKey(key)
        }
    }

    fun resumeSelected(nothingMessage: String, resumedVerb: String) {
        // Concluído fora do lote (HTTP rebaixaria o arquivo pronto;
        // torrent concluído ligaria seed sem aviso individual).
        // Plano vazio avisa em vez de não fazer nada em silêncio.
        val plan = batchPlan(_state.value.unifiedItems, _state.value.selectedIds)
        if (plan.resumeKeys.isEmpty()) {
            _state.update { it.copy(message = nothingMessage) }
            return
        }
        ioBatchKeys(resumedVerb, UserAction.RESUME, plan.resumeKeys) { key ->
            resumeKey(key)
        }
    }

    fun deleteSelected(deleteFile: Boolean, deletedVerb: String) {
        val known = _state.value.downloads.associateBy { it.id }
        val plan = batchPlan(_state.value.unifiedItems, _state.value.selectedIds)
        ioBatchKeys(deletedVerb, UserAction.DELETE, plan.deleteKeys) { key ->
            if (key.startsWith("torrent:")) {
                val ctx = appContext
                    ?: throw IllegalStateException("sem contexto")
                val id = torrentIdOf(key)
                    ?: throw IllegalStateException("torrent inválido")
                // deleteFile vale igual nos dois tipos: com arquivos
                // apaga o baixado, sem mantém no aparelho.
                TorrentRuntime.delete(ctx, id, deleteFile)
            } else if (key.startsWith("hls:")) {
                SegmentRuntime.delete(key.removePrefix("hls:"), deleteFile)
            } else if (key.startsWith("dash:")) {
                SegmentRuntime.delete(
                    key.removePrefix("dash:"), deleteFile
                )
            } else {
                val id = key.removePrefix("http:")
                val item = known[id]
                repo.delete(id, deleteFile, item?.outputUri, item?.outputPath)
            }
        }
        exitSelection()
    }

    /**
     * Fluxo guiado de link expirado, passo 1: sonda o link novo
     * (probe do motor, com cookies do navegador) e decide se o
     * progresso pode ser mantido com segurança. Nada é alterado
     * neste passo. Só HTTP: HLS/DASH/torrent nem chegam aqui.
     */
    fun checkLinkRefresh(
        item: UiDownload,
        newUrl: String,
        onResult: (LinkRefreshCheck) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val check = try {
                val outcome = repo.probeOutcome(
                    newUrl, emptyMap(),
                    _state.value.settings.proxy.ifBlank { null }
                )
                val probe = outcome.probe
                if (probe == null) {
                    LinkRefreshCheck(
                        verdict = decideLinkRefresh(
                            item.downloadedBytes, item.totalBytes,
                            item.etag, item.lastModified,
                            probeOk = false, probeTotalBytes = -1,
                            probeSupportsRanges = false,
                            probeEtag = null, probeLastModified = null
                        ),
                        probeTotalBytes = -1,
                        errorText = humanizeCodedError(
                            outcome.errorCode,
                            outcome.error ?: "sem resposta",
                            UserAction.PROBE
                        )
                    )
                } else {
                    LinkRefreshCheck(
                        verdict = decideLinkRefresh(
                            item.downloadedBytes, item.totalBytes,
                            item.etag, item.lastModified,
                            probeOk = true,
                            // Tamanho de dica (HEAD) não é prova:
                            // sem confirmação, total desconhecido.
                            probeTotalBytes = if (outcome.confirmed) {
                                probe.totalBytes
                            } else {
                                -1
                            },
                            probeSupportsRanges =
                                probe.supportsRanges || !outcome.confirmed,
                            probeEtag = probe.etag,
                            probeLastModified = probe.lastModified
                        ),
                        probeTotalBytes = probe.totalBytes,
                        errorText = null
                    )
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                LinkRefreshCheck(
                    verdict = decideLinkRefresh(
                        item.downloadedBytes, item.totalBytes,
                        item.etag, item.lastModified,
                        probeOk = false, probeTotalBytes = -1,
                        probeSupportsRanges = false,
                        probeEtag = null, probeLastModified = null
                    ),
                    probeTotalBytes = -1,
                    errorText = humanizeError(t, UserAction.PROBE)
                )
            }
            withContext(Dispatchers.Main) { onResult(check) }
        }
    }

    /**
     * Passo 2: aplica a troca. [restartFromZero] só vem do botão
     * explícito do aviso de risco; manter progresso usa o
     * update_url do motor (que revalida ETag/tamanho na retomada,
     * ETag fraco sem prova recomeça limpo lá dentro).
     * TOCTOU: estado revalidado na hora de aplicar — só FAILED/
     * PAUSED parado, nos dois caminhos; o motor também recusa
     * rodando/na fila. Fora da regra de automação, volta PAUSED
     * esperando (gate), sem tick baixar fora da janela/Wi-Fi.
     */
    fun applyLinkRefresh(
        id: String,
        newUrl: String,
        restartFromZero: Boolean,
        onDone: (Boolean) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = try {
                if (isSegmentDownloadId(id)) {
                    val kind = if (isDashDownloadId(id)) "DASH" else "HLS"
                    throw IllegalStateException(
                        "Atualizar o link não vale para vídeo $kind. " +
                            "Exclua este item e baixe de novo pela página."
                    )
                }
                val current = _state.value.downloads
                    .firstOrNull { it.id == id }
                if (current != null &&
                    current.status != "FAILED" &&
                    current.status != "PAUSED"
                ) {
                    throw IllegalStateException(
                        "Pause o download antes de atualizar o link."
                    )
                }
                val ctx = appContext
                val gateBlock = ctx?.let {
                    AutomationRuntime.gateBlockFor(
                        it, httpItemKey(id), isTorrent = false
                    )
                }
                if (restartFromZero) {
                    repo.updateUrlRestart(
                        id, newUrl, startPaused = gateBlock != null
                    )
                } else {
                    repo.updateUrl(
                        id, newUrl, startPaused = gateBlock != null
                    )
                }
                if (ctx != null && gateBlock != null) {
                    AutomationRuntime.markHeld(
                        ctx, httpItemKey(id), gateBlock
                    )
                }
                true
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        message = if (
                            t.message?.startsWith("Atualizar o link") ==
                            true ||
                            t.message?.startsWith("Pause o download") ==
                            true
                        ) {
                            SegmentRuntime.humanHlsError(t)
                        } else {
                            humanizeError(t, UserAction.UPDATE_URL)
                        }
                    )
                }
                false
            }
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }

    fun loadChunkMap(id: String) {
        // HLS/DASH não têm mapa de chunks do motor: o detalhe mostra
        // o resumo de segmentos (segmentsDone/segmentsTotal).
        if (isSegmentDownloadId(id)) {
            _state.update { it.copy(chunks = emptyList(), chunksOwnerId = id) }
            return
        }
        io(UserAction.GENERIC) {
            val chunks = repo.chunkMap(id)
            _state.update { it.copy(chunks = chunks, chunksOwnerId = id) }
        }
    }

    /** Fixa/desafixa pela chave única; id HTTP cru antigo é migrado. */
    fun togglePin(key: String) {
        store.update { s ->
            val rawHttp = key.removePrefix("http:")
            s.copy(
                pinnedIds = if (isPinnedKey(s.pinnedIds, key)) {
                    s.pinnedIds - key - rawHttp
                } else {
                    s.pinnedIds + key
                }
            )
        }
    }

    /** Registra visita no histórico do navegador (máx. 50, deduplicado por URL). */
    fun recordBrowserHistory(url: String, title: String) {
        val cleanUrl = sanitizeBrowserHistoryUrl(url.trim())
        if (!isHttpUrl(cleanUrl)) return
        store.update { s ->
            val entry = BrowserHistoryEntry(
                url = cleanUrl,
                // Título vazio ou igual à URL crua nunca guarda token.
                title = title.trim()
                    .takeIf { it.isNotBlank() && it != url.trim() }
                    ?: cleanUrl,
                visitedAtMs = System.currentTimeMillis()
            )
            s.copy(
                browserHistory = encodeBrowserHistory(
                    addBrowserHistoryEntry(decodeBrowserHistory(s.browserHistory), entry)
                )
            )
        }
    }

    fun clearBrowserHistory() {
        store.update { it.copy(browserHistory = "") }
    }

    /** Persiste guias do navegador (URL/título por guia; ver BrowserTabs). */
    fun saveBrowserTabs(encoded: String) {
        store.update { if (it.browserTabs == encoded) it else it.copy(browserTabs = encoded) }
    }

    fun setBrowserDesktopMode(enabled: Boolean) {
        store.update { it.copy(browserDesktopMode = enabled) }
    }

    // --- Favoritos do navegador (persistidos em AppSettings) ---
    // A decisão (dedupe/teto/sanitize) é pura em BrowserFavorites;
    // aqui só aplica dentro do lock do store e devolve o resultado
    // pra tela traduzir. URL sempre sanitizada, sem token.

    fun addBrowserFavorite(name: String, url: String): FavoriteWriteResult {
        val favorite = browserFavorite(
            name, url, System.currentTimeMillis()
        ) ?: return FavoriteWriteResult.INVALID_URL
        var result = FavoriteWriteResult.INVALID_URL
        store.update { s ->
            val (next, outcome) = addFavorite(
                decodeBrowserFavorites(s.browserFavorites), favorite
            )
            result = outcome
            if (outcome == FavoriteWriteResult.OK) {
                s.copy(browserFavorites = encodeBrowserFavorites(next))
            } else {
                s
            }
        }
        return result
    }

    fun updateBrowserFavorite(
        originalUrl: String,
        name: String,
        url: String
    ): FavoriteWriteResult {
        var result = FavoriteWriteResult.NOT_FOUND
        store.update { s ->
            val (next, outcome) = updateFavorite(
                decodeBrowserFavorites(s.browserFavorites),
                originalUrl, name, url
            )
            result = outcome
            if (outcome == FavoriteWriteResult.OK) {
                s.copy(browserFavorites = encodeBrowserFavorites(next))
            } else {
                s
            }
        }
        return result
    }

    /** Remove e devolve (removido, índice) pro desfazer; null se não havia. */
    fun removeBrowserFavorite(url: String): Pair<BrowserFavorite, Int>? {
        var removed: Pair<BrowserFavorite, Int>? = null
        store.update { s ->
            val (next, favorite, index) = removeFavorite(
                decodeBrowserFavorites(s.browserFavorites), url
            )
            if (favorite == null) {
                s
            } else {
                removed = favorite to index
                s.copy(browserFavorites = encodeBrowserFavorites(next))
            }
        }
        return removed
    }

    /** Desfaz remoção e diz o resultado: teto cheio avisa na tela. */
    fun restoreBrowserFavorite(
        favorite: BrowserFavorite,
        index: Int
    ): FavoriteRestoreResult {
        var result = FavoriteRestoreResult.INVALID_URL
        store.update { s ->
            val (next, outcome) = restoreFavoriteOutcome(
                decodeBrowserFavorites(s.browserFavorites),
                favorite, index
            )
            result = outcome
            if (outcome == FavoriteRestoreResult.RESTORED) {
                s.copy(browserFavorites = encodeBrowserFavorites(next))
            } else {
                s
            }
        }
        return result
    }

    // --- Backup/restauração: estado FORA da composição ---
    // Prévia pendente, operação em curso e feedback moram aqui:
    // rotacionar ou sair da tela de Configurações não perde a
    // prévia, não cancela a restauração e não engole o resultado
    // (o FluxApp mostra o feedback onde o usuário estiver).
    // Trava anti-concorrência: importar/exportar/restaurar são
    // mutuamente exclusivos (exportar no meio da restauração
    // capturaria estado pela metade).

    private val _backupState = MutableStateFlow(BackupUiState())
    val backupState: StateFlow<BackupUiState> = _backupState.asStateFlow()
    private val backupBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val backupFeedbackIds =
        java.util.concurrent.atomic.AtomicLong(0L)

    private fun emitBackupFeedback(
        kind: BackupFeedbackKind,
        error: BackupError? = null,
        outcome: BackupRestoreOutcome? = null
    ) {
        _backupState.update {
            it.copy(
                feedback = BackupFeedbackEvent(
                    id = backupFeedbackIds.incrementAndGet(),
                    kind = kind,
                    error = error,
                    outcome = outcome
                )
            )
        }
    }

    fun consumeBackupFeedback(id: Long) {
        _backupState.update {
            if (it.feedback?.id == id) it.copy(feedback = null) else it
        }
    }

    fun dismissBackupPreview() {
        if (_backupState.value.restoring) return
        _backupState.update { it.copy(pendingImport = null) }
    }

    /** JSON de exportação já validado pra roundtrip, ou null se
     *  grande demais pra importar de volta. Roda fora da main. */
    private suspend fun validatedBackupExport(): String? =
        withContext(Dispatchers.Default) {
            val adBlock = AdBlockFilterStore.state.value
            encodeBackupForExport(
                fluxBackupFromState(
                    settings = store.current,
                    favorites = decodeBrowserFavorites(
                        store.current.browserFavorites
                    ),
                    adBlockEnabled = adBlock.enabled,
                    adBlockBuiltinEnabled = adBlock.builtinEnabled,
                    filterLists = adBlock.lists,
                    exportedAtMs = System.currentTimeMillis()
                )
            )
        }

    /**
     * Confere ANTES de abrir o seletor de destino: backup que não
     * caberia na importação recusa com aviso sem o picker criar/
     * truncar arquivo anterior. [onReady] só é chamado se couber
     * (na main, pra tela lançar o CreateDocument).
     */
    fun requestBackupExport(onReady: () -> Unit) {
        if (!backupBusy.compareAndSet(false, true)) return
        _backupState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                if (validatedBackupExport() == null) {
                    emitBackupFeedback(
                        BackupFeedbackKind.EXPORT_TOO_LARGE
                    )
                } else {
                    onReady()
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                emitBackupFeedback(BackupFeedbackKind.EXPORT_FAILED)
            } finally {
                backupBusy.set(false)
                _backupState.update { it.copy(busy = false) }
            }
        }
    }

    fun exportBackup(uri: android.net.Uri) {
        val ctx = appContext ?: run {
            emitBackupFeedback(BackupFeedbackKind.EXPORT_FAILED)
            return
        }
        if (!backupBusy.compareAndSet(false, true)) return
        _backupState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                // Encode + validação de roundtrip ANTES de abrir o
                // destino: abrir com "wt" trunca o arquivo anterior,
                // e isso só acontece com o conteúdo pronto e válido
                // em mãos (bytes inclusive). Estado pode ter mudado
                // desde a pré-conferência do seletor — reconfere.
                val bytes = validatedBackupExport()
                    ?.toByteArray(Charsets.UTF_8)
                if (bytes == null) {
                    emitBackupFeedback(
                        BackupFeedbackKind.EXPORT_TOO_LARGE
                    )
                    return@launch
                }
                val ok = withContext(Dispatchers.IO) {
                    try {
                        ctx.contentResolver.openOutputStream(uri, "wt")
                            ?.use { stream -> stream.write(bytes) } != null
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: Throwable) {
                        false
                    }
                }
                emitBackupFeedback(
                    if (ok) {
                        BackupFeedbackKind.EXPORTED
                    } else {
                        BackupFeedbackKind.EXPORT_FAILED
                    }
                )
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                emitBackupFeedback(BackupFeedbackKind.EXPORT_FAILED)
            } finally {
                backupBusy.set(false)
                _backupState.update { it.copy(busy = false) }
            }
        }
    }

    fun importBackup(uri: android.net.Uri) {
        val ctx = appContext ?: run {
            emitBackupFeedback(BackupFeedbackKind.IMPORT_FAILED)
            return
        }
        if (!backupBusy.compareAndSet(false, true)) return
        _backupState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                // Arquivo > 1 MB nem é lido inteiro: erro próprio
                // (TOO_LARGE), não "não foi possível ler" genérico.
                val read = withContext(Dispatchers.IO) {
                    try {
                        ctx.contentResolver.openInputStream(uri)
                            ?.use { stream ->
                                val out =
                                    java.io.ByteArrayOutputStream()
                                val buffer = ByteArray(16 * 1024)
                                var total = 0
                                while (true) {
                                    val count = stream.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    if (total > BACKUP_MAX_FILE_BYTES) {
                                        return@use BackupRead.TooLarge
                                    }
                                    out.write(buffer, 0, count)
                                }
                                BackupRead.Text(
                                    String(
                                        out.toByteArray(),
                                        Charsets.UTF_8
                                    )
                                )
                            } ?: BackupRead.Failed
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: Throwable) {
                        BackupRead.Failed
                    }
                }
                when (read) {
                    BackupRead.Failed -> emitBackupFeedback(
                        BackupFeedbackKind.IMPORT_FAILED
                    )
                    BackupRead.TooLarge -> emitBackupFeedback(
                        BackupFeedbackKind.DECODE_ERROR,
                        error = BackupError.TOO_LARGE
                    )
                    is BackupRead.Text -> {
                        when (val result = withContext(
                            Dispatchers.Default
                        ) {
                            decodeBackup(read.text)
                        }) {
                            is BackupDecodeResult.Failure ->
                                emitBackupFeedback(
                                    BackupFeedbackKind.DECODE_ERROR,
                                    error = result.error
                                )
                            is BackupDecodeResult.Success -> {
                                val backup = result.backup
                                val adBlock =
                                    AdBlockFilterStore.state.value
                                _backupState.update {
                                    it.copy(
                                        pendingImport =
                                            BackupPendingImport(
                                                backup = backup,
                                                preview = backupPreview(
                                                    current = store.current,
                                                    currentFavorites =
                                                        decodeBrowserFavorites(
                                                            store.current
                                                                .browserFavorites
                                                        ),
                                                    adBlockEnabled =
                                                        adBlock.enabled,
                                                    adBlockBuiltinEnabled =
                                                        adBlock
                                                            .builtinEnabled,
                                                    currentFilterLists =
                                                        adBlock.lists,
                                                    backup = backup
                                                )
                                            )
                                    )
                                }
                            }
                        }
                    }
                }
            } finally {
                backupBusy.set(false)
                _backupState.update { it.copy(busy = false) }
            }
        }
    }

    /**
     * Restaura o backup da prévia confirmada. Parcial honesto: cada
     * etapa (configurações/favoritos, toggles do bloqueador,
     * ativada/desativada, download de lista HTTPS) é tentada e o
     * resultado diz o que entrou e o que falhou, com nome — nunca
     * "restaurado" genérico escondendo falha. HTTP não baixa aqui.
     */
    fun confirmBackupRestore() {
        val pending = _backupState.value.pendingImport ?: return
        if (!backupBusy.compareAndSet(false, true)) return
        _backupState.update {
            it.copy(pendingImport = null, busy = true, restoring = true)
        }
        viewModelScope.launch {
            try {
                val backup = pending.backup
                val preview = pending.preview
                var settingsApplied = false
                try {
                    updateSettings { applyBackupSettings(it, backup) }
                    settingsApplied = true
                } catch (t: CancellationException) {
                    throw t
                } catch (_: Throwable) {
                }
                if (settingsApplied) {
                    // Modo/espera antigos são deste aparelho e não
                    // vieram no backup: limpar e reavaliar já com
                    // as regras restauradas.
                    appContext?.let {
                        AutomationRuntime.onBackupRestored(it)
                    }
                    // Teto/fila restaurados valem já: promove/pausa
                    // no ciclo, sem esperar a próxima abertura.
                    TorrentRuntime.applySettings()
                }
                var togglesApplied = false
                try {
                    AdBlockFilterStore.setEnabled(backup.adBlockEnabled)
                    AdBlockFilterStore.setBuiltinEnabled(
                        backup.adBlockBuiltinEnabled
                    )
                    togglesApplied = true
                } catch (t: CancellationException) {
                    throw t
                } catch (_: Throwable) {
                }
                var enabledApplied = 0
                var enabledFailed = 0
                for (change in preview.filterListsEnabledChanges) {
                    try {
                        val installed = AdBlockFilterStore.state.value
                            .lists.firstOrNull {
                                backupFilterListKey(it.url) ==
                                    change.list.url
                            }
                        if (installed == null) {
                            enabledFailed++
                        } else {
                            AdBlockFilterStore.setListEnabled(
                                installed.id, change.list.enabled
                            )
                            enabledApplied++
                        }
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: Throwable) {
                        enabledFailed++
                    }
                }
                var renamedFailed = 0
                for (rename in preview.filterListsRenamed) {
                    try {
                        val installed = AdBlockFilterStore.state.value
                            .lists.firstOrNull {
                                backupFilterListKey(it.url) ==
                                    rename.list.url
                            }
                        if (installed == null) {
                            renamedFailed++
                        } else {
                            AdBlockFilterStore.setListName(
                                installed.id, rename.list.name
                            )
                        }
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: Throwable) {
                        renamedFailed++
                    }
                }
                var downloaded = 0
                val failedNames = mutableListOf<String>()
                for (list in preview.filterListsToInstall) {
                    val result = try {
                        AdBlockFilterStore.install(
                            list.url, allowHttp = false
                        )
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: Throwable) {
                        null
                    }
                    if (result?.isSuccess == true) {
                        downloaded++
                        if (!list.enabled) {
                            try {
                                AdBlockFilterStore.setListEnabled(
                                    result.getOrThrow().id, false
                                )
                            } catch (t: CancellationException) {
                                throw t
                            } catch (_: Throwable) {
                                enabledFailed++
                            }
                        }
                    } else {
                        failedNames += list.name
                    }
                }
                emitBackupFeedback(
                    BackupFeedbackKind.RESTORED,
                    outcome = BackupRestoreOutcome(
                        settingsApplied = settingsApplied,
                        togglesApplied = togglesApplied,
                        enabledChangesApplied = enabledApplied,
                        enabledChangesFailed = enabledFailed,
                        renamedChangesFailed = renamedFailed,
                        listsDownloaded = downloaded,
                        listsFailedNames = failedNames,
                        httpPendingNames = preview
                            .filterListsHttpPending.map { it.name },
                        skippedNames = preview
                            .filterListsSkippedOverLimit.map { it.name }
                    )
                )
            } finally {
                backupBusy.set(false)
                _backupState.update {
                    it.copy(busy = false, restoring = false)
                }
            }
        }
    }

    private sealed interface BackupRead {
        data class Text(val text: String) : BackupRead
        data object TooLarge : BackupRead
        data object Failed : BackupRead
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val before = store.current
        store.update(transform)
        val s = store.current
        // Tema/accent/histórico não precisam de FFI: setLimits só quando
        // um limite de verdade mudou (antes era a cada toque em settings).
        if (before.maxConcurrent != s.maxConcurrent ||
            before.globalSpeedBps != s.globalSpeedBps ||
            before.proxy != s.proxy
        ) {
            io(UserAction.SETTINGS) {
                repo.setLimits(s.maxConcurrent, s.globalSpeedBps, s.proxy.ifBlank { null })
            }
        }
        // Regra de automação mudou: segurar/retomar já, sem esperar
        // o próximo snapshot ou a borda da janela.
        if (before.automationEnabled != s.automationEnabled ||
            before.automationStartMinute != s.automationStartMinute ||
            before.automationEndMinute != s.automationEndMinute ||
            before.batteryGuardEnabled != s.batteryGuardEnabled ||
            before.batteryThresholdPercent !=
            s.batteryThresholdPercent ||
            before.wifiOnly != s.wifiOnly
        ) {
            appContext?.let {
                AutomationRuntime.evaluateSoon(it, force = true)
            }
        }
    }

    /** Modo de automação por download (detalhe/menu do card). */
    fun setAutomationMode(key: String, mode: ItemAutomationMode) {
        appContext?.let { AutomationRuntime.setMode(it, key, mode) }
    }

    /** "Baixar agora" de item esperando janela/bateria. */
    fun downloadNow(key: String) {
        appContext?.let { AutomationRuntime.resumeNow(it, key) }
    }

    /**
     * Limpa concluídos dos dois tipos (arquivos junto, como sempre);
     * torrent semeando NÃO entra — ele está ativo enviando, limpar
     * não pode parar seed sem o usuário pedir. [onDone] recebe o
     * resumo humano (ou null).
     */
    fun clearCompleted(
        emptyMessage: String,
        onDone: (String?) -> Unit
    ) {
        val items = _state.value.downloads.filter { it.isFinished }
        val finishedSegments = _state.value.segmentDownloads
            .filter { it.isFinished }
        val finishedTorrents = _state.value.torrents
            .filter { it.status == "FINISHED" }
        viewModelScope.launch(Dispatchers.IO) {
            var removed = 0
            val failures = mutableListOf<String>()
            for (item in items) {
                try {
                    repo.delete(item.id, true, item.outputUri, item.outputPath)
                    removed++
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    failures += humanizeError(t, UserAction.DELETE)
                }
            }
            for (item in finishedSegments) {
                try {
                    SegmentRuntime.delete(item.id, true)
                    removed++
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    failures += SegmentRuntime.humanHlsError(
                        t, isDash = isDashDownloadId(item.id)
                    )
                }
            }
            val ctx = appContext
            if (ctx == null && finishedTorrents.isNotEmpty()) {
                failures += torrentErrorText(
                    IllegalStateException("sem contexto"),
                    UserAction.DELETE
                )
            }
            if (ctx != null) {
                for (torrent in finishedTorrents) {
                    try {
                        TorrentRuntime.delete(ctx, torrent.id, deleteFiles = true)
                        removed++
                    } catch (t: CancellationException) {
                        throw t
                    } catch (t: Throwable) {
                        failures += torrentErrorText(t, UserAction.DELETE)
                    }
                }
            }
            val summary = if (items.isEmpty() && finishedSegments.isEmpty() &&
                finishedTorrents.isEmpty()
            ) {
                emptyMessage
            } else {
                batchSummary("removido", removed, failures)
            }
            withContext(Dispatchers.Main) { onDone(summary) }
        }
    }

    suspend fun probeOutcome(url: String, headers: Map<String, String>): Result<ProbeOutcome> {
        return try {
            Result.success(
                withContext(Dispatchers.IO) {
                    repo.probeOutcome(url, headers, store.current.proxy.ifBlank { null })
                }
            )
        } catch (t: CancellationException) {
            // Cancelamento não é falha do servidor: relança pra quem chamou
            // não marcar a URL nova como "sondada e falhou" sem conectar nela.
            throw t
        } catch (t: Throwable) {
            Result.failure<ProbeOutcome>(t)
        }
    }

    suspend fun probeResult(
        url: String,
        headers: Map<String, String>,
        failedMessage: String
    ): Result<ProbeResult> {
        return probeOutcome(url, headers).mapCatching { outcome ->
            outcome.probe ?: throw IllegalStateException(
                outcome.error ?: failedMessage
            )
        }
    }

    suspend fun probe(
        url: String,
        headers: Map<String, String>,
        failedMessage: String
    ): ProbeResult? {
        return probeResult(url, headers, failedMessage)
            .onFailure { t ->
                _state.update {
                    it.copy(message = humanizeError(t, UserAction.PROBE))
                }
            }
            .getOrNull()
    }

    suspend fun addDownloadResult(
        url: String,
        fileName: String,
        connections: Int,
        priority: Int,
        perItemSpeedBps: Long,
        expectedSha256: String?,
        headers: Map<String, String>,
        scheduledAtMs: Long,
        proxy: String?
    ): Result<String> {
        return try {
            val s = store.current
            val ctx = appContext
            // Gate de automação: fora da regra nasce PAUSED
            // esperando (agendamento futuro já nasce parado).
            val gateBlock = if (
                ctx != null &&
                scheduledAtMs <= System.currentTimeMillis()
            ) {
                AutomationRuntime.gateBlockForNew(ctx, isTorrent = false)
            } else {
                null
            }
            val id = withContext(Dispatchers.IO) {
                repo.add(
                    url = url,
                    fileName = fileName,
                    connections = connections,
                    priority = priority,
                    perItemSpeedBps = perItemSpeedBps,
                    expectedSha256 = expectedSha256,
                    headers = headers,
                    scheduledAtMs = scheduledAtMs,
                    proxy = proxy ?: s.proxy.ifBlank { null },
                    safTreeUri = s.safTreeUri,
                    startPaused = gateBlock != null
                )
            }
            if (ctx != null && gateBlock != null) {
                AutomationRuntime.markHeld(ctx, httpItemKey(id), gateBlock)
            }
            Result.success(id)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            Result.failure<String>(t)
        }
    }

    /**
     * Importação em lote: adiciona pela fila existente com os padrões
     * das configurações (nome derivado da URL, sem probe por item —
     * sondar 200 links seria martelar servidor e travar a importação;
     * o motor descobre tamanho/retomada ao baixar). Resumo honesto
     * sucesso/falha no fim, nunca silêncio.
     */
    fun addDownloadBatch(
        context: Context,
        urls: List<String>,
        // Coletor de página: headers por item montados no toque de
        // baixar (cookie só do host do arquivo, via CookieManager)
        // e página de origem pro HLS/DASH. Importação segue vazia.
        headersFor: (String) -> Map<String, String> = { emptyMap() },
        pageUrl: String = "",
        onDone: (String?, List<String>) -> Unit
    ) {
        if (urls.isEmpty()) {
            onDone(null, emptyList())
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val s = store.current
            var success = 0
            val failures = mutableListOf<String>()
            val failedUrls = mutableListOf<String>()
            for (url in urls) {
                try {
                    // HLS/DASH na importação baixam o vídeo (melhor
                    // qualidade), nunca só o manifesto. Falha (live,
                    // DRM, formato) preserva o link nos falhos.
                    val ext = com.deividpapps.fluxdl.data
                        .extensionFromUrl(url)
                    if (ext == "mpd") {
                        val inspect = SegmentRuntime.inspectDash(
                            context, url, headersFor(url), pageUrl
                        )
                        val quality = inspect.manifest.qualities
                            .firstOrNull()
                            ?: throw IllegalStateException(
                                "Neste vídeo DASH nenhuma qualidade " +
                                    "pôde ser baixada."
                            )
                        SegmentRuntime.addDash(
                            context = context,
                            inspect = inspect,
                            quality = quality,
                            headers = headersFor(url),
                            pageUrl = pageUrl,
                            fileNameBase = com.deividpapps.fluxdl.data
                                .hlsFileNameBase(null, url)
                        )
                        success++
                        continue
                    }
                    if (ext == "m3u8") {
                        val inspect = SegmentRuntime.inspect(
                            context, url, headersFor(url), pageUrl
                        )
                        val variant = inspect.variants?.firstOrNull {
                            !it.requiresSeparateAudio
                        }
                        if (inspect.variants != null && variant == null) {
                            throw IllegalStateException(
                                "Neste vídeo HLS o áudio vem separado " +
                                    "em todas as qualidades e o FluxDL " +
                                    "ainda não junta as trilhas."
                            )
                        }
                        SegmentRuntime.add(
                            context = context,
                            inspect = inspect,
                            variant = variant,
                            headers = headersFor(url),
                            pageUrl = pageUrl,
                            fileNameBase = com.deividpapps.fluxdl.data
                                .hlsFileNameBase(null, url)
                        )
                        success++
                        continue
                    }
                    val gateBlock = AutomationRuntime
                        .gateBlockForNew(context, isTorrent = false)
                    val newId = repo.add(
                        url = url,
                        fileName = com.deividpapps.fluxdl.data.sanitizeFileName(
                            com.deividpapps.fluxdl.data.fileNameFromUrl(url)
                        ),
                        connections = s.defaultConnections,
                        priority = 0,
                        perItemSpeedBps = 0L,
                        expectedSha256 = null,
                        headers = headersFor(url),
                        scheduledAtMs = 0L,
                        proxy = s.proxy.ifBlank { null },
                        safTreeUri = s.safTreeUri,
                        startPaused = gateBlock != null
                    )
                    if (gateBlock != null) {
                        AutomationRuntime.markHeld(
                            context, httpItemKey(newId), gateBlock
                        )
                    }
                    success++
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    failures += when {
                        t is com.deividpapps.fluxdl.data.HlsException ||
                            t is com.deividpapps.fluxdl.data
                                .DashException ||
                            t.message?.startsWith("Neste vídeo HLS") ==
                            true ||
                            t.message?.startsWith("Neste vídeo DASH") ==
                            true -> SegmentRuntime.humanHlsError(
                                t, itemExists = false,
                                isDash = t is com.deividpapps.fluxdl
                                    .data.DashException ||
                                    t.message?.startsWith(
                                        "Neste vídeo DASH"
                                    ) == true
                            )
                        else -> humanizeError(t, UserAction.ADD)
                    }
                    failedUrls += url
                }
            }
            val summary = batchSummary("adicionado", success, failures)
            withContext(Dispatchers.Main) { onDone(summary, failedUrls) }
        }
    }

    /**
     * Inspeciona uma playlist HLS para a folha de qualidade. Erro já
     * humano no Result (nunca texto cru de rede/exceção).
     */
    suspend fun inspectHls(
        context: Context,
        url: String,
        headers: Map<String, String>,
        pageUrl: String,
        cookieProvider: ((String) -> String?)? = null
    ): Result<SegmentRuntime.InspectResult> = try {
        Result.success(
            SegmentRuntime.inspect(context, url, headers, pageUrl, cookieProvider)
        )
    } catch (t: CancellationException) {
        throw t
    } catch (t: Throwable) {
        // Inspeção ainda não criou item: erro não manda excluir.
        Result.failure(
            IllegalStateException(
                SegmentRuntime.humanHlsError(t, itemExists = false)
            )
        )
    }

    /** Adiciona o download HLS na qualidade escolhida. */
    suspend fun addHlsDownload(
        context: Context,
        inspect: SegmentRuntime.InspectResult,
        variant: HlsVariant?,
        headers: Map<String, String>,
        pageUrl: String,
        fileNameBase: String,
        cookieProvider: ((String) -> String?)? = null
    ): Result<String> = try {
        Result.success(
            SegmentRuntime.add(
                context, inspect, variant, headers, pageUrl, fileNameBase,
                cookieProvider
            )
        )
    } catch (t: CancellationException) {
        throw t
    } catch (t: Throwable) {
        // Adição que falhou não deixou item p/ excluir.
        Result.failure(
            IllegalStateException(
                SegmentRuntime.humanHlsError(t, itemExists = false)
            )
        )
    }

    /** Inspeciona um manifesto DASH para a folha de qualidade. */
    suspend fun inspectDash(
        context: Context,
        url: String,
        headers: Map<String, String>,
        pageUrl: String,
        cookieProvider: ((String) -> String?)? = null
    ): Result<SegmentRuntime.DashInspectResult> = try {
        Result.success(
            SegmentRuntime.inspectDash(
                context, url, headers, pageUrl, cookieProvider
            )
        )
    } catch (t: CancellationException) {
        throw t
    } catch (t: Throwable) {
        Result.failure(
            IllegalStateException(
                SegmentRuntime.humanHlsError(
                    t, itemExists = false, isDash = true
                )
            )
        )
    }

    /** Adiciona o download DASH na qualidade escolhida. */
    suspend fun addDashDownload(
        context: Context,
        inspect: SegmentRuntime.DashInspectResult,
        quality: DashQuality,
        headers: Map<String, String>,
        pageUrl: String,
        fileNameBase: String,
        cookieProvider: ((String) -> String?)? = null
    ): Result<String> = try {
        Result.success(
            SegmentRuntime.addDash(
                context, inspect, quality, headers, pageUrl,
                fileNameBase, cookieProvider
            )
        )
    } catch (t: CancellationException) {
        throw t
    } catch (t: Throwable) {
        Result.failure(
            IllegalStateException(
                SegmentRuntime.humanHlsError(
                    t, itemExists = false, isDash = true
                )
            )
        )
    }

    /** Ignorar link do clipboard para sempre (só o hash é guardado). */
    fun ignoreClipboardLink(hash: String) {
        store.update { s ->
            s.copy(
                ignoredClipboardHashes =
                    com.deividpapps.fluxdl.data.addIgnoredClipboardHash(
                        s.ignoredClipboardHashes, hash
                    )
            )
        }
    }

    fun clearIgnoredClipboardLinks() {
        store.update { it.copy(ignoredClipboardHashes = emptyList()) }
    }

    suspend fun addDownload(
        url: String,
        fileName: String,
        connections: Int,
        priority: Int,
        perItemSpeedBps: Long,
        expectedSha256: String?,
        headers: Map<String, String>,
        scheduledAtMs: Long,
        proxy: String?
    ): String? {
        return addDownloadResult(
            url, fileName, connections, priority, perItemSpeedBps, expectedSha256,
            headers, scheduledAtMs, proxy
        ).onFailure { t ->
            _state.update {
                it.copy(message = humanizeError(t, UserAction.ADD))
            }
        }.getOrNull()
    }
}

data class BackupPendingImport(
    val backup: com.deividpapps.fluxdl.data.FluxBackup,
    val preview: com.deividpapps.fluxdl.data.BackupPreview
)

/** Resultado honesto da restauração, etapa por etapa. */
data class BackupRestoreOutcome(
    val settingsApplied: Boolean,
    val togglesApplied: Boolean,
    val enabledChangesApplied: Int,
    val enabledChangesFailed: Int,
    val renamedChangesFailed: Int = 0,
    val listsDownloaded: Int,
    val listsFailedNames: List<String>,
    val httpPendingNames: List<String>,
    val skippedNames: List<String>
) {
    val fullyApplied: Boolean
        get() = settingsApplied && togglesApplied &&
            enabledChangesFailed == 0 && renamedChangesFailed == 0 &&
            listsFailedNames.isEmpty() &&
            httpPendingNames.isEmpty() && skippedNames.isEmpty()
}

enum class BackupFeedbackKind {
    EXPORTED, EXPORT_FAILED, EXPORT_TOO_LARGE, IMPORT_FAILED, DECODE_ERROR,
    RESTORED
}

data class BackupFeedbackEvent(
    val id: Long,
    val kind: BackupFeedbackKind,
    val error: com.deividpapps.fluxdl.data.BackupError? = null,
    val outcome: BackupRestoreOutcome? = null
)

data class BackupUiState(
    val pendingImport: BackupPendingImport? = null,
    val busy: Boolean = false,
    val restoring: Boolean = false,
    val feedback: BackupFeedbackEvent? = null
)
