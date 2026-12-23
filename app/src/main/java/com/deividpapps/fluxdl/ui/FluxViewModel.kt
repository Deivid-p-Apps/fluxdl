package com.deividpapps.fluxdl.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.deividpapps.fluxdl.core.ChunkInfo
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
import com.deividpapps.fluxdl.data.humanizeError
import com.deividpapps.fluxdl.data.addBrowserHistoryEntry
import com.deividpapps.fluxdl.data.applyFilters
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.encodeBrowserHistory
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.matchesFilter
import com.deividpapps.fluxdl.data.sanitizeBrowserHistoryUrl
import com.deividpapps.fluxdl.data.toUi
import com.deividpapps.fluxdl.service.EngineState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FluxUiState(
    val downloads: List<UiDownload> = emptyList(),
    val loading: Boolean = true,
    val filter: DownloadFilter = DownloadFilter.ALL,
    val category: DownloadCategory? = null,
    val query: String = "",
    val sort: SortMode = SortMode.RECENT,
    val selectedIds: Set<String> = emptySet(),
    val selectionMode: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val totalSpeedHistory: List<Float> = emptyList(),
    val histories: Map<String, List<Float>> = emptyMap(),
    val chunks: List<ChunkInfo> = emptyList(),
    /** Dono do mapa de chunks: mapa de outro download nunca é exibido. */
    val chunksOwnerId: String? = null,
    val message: String? = null,
    val engineFailed: Boolean = false,
    // Derivados calculados no ViewModel em Dispatchers.Default a cada
    // snapshot: antes eram getters/remember chaveados pela lista nova de
    // cada tick (~250 ms), recalculando filtro/contagens/ordenação na
    // composição da Home e do drawer.
    val filteredDownloads: List<UiDownload> = emptyList(),
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val filterCounts: Map<DownloadFilter, Int> = emptyMap(),
    val categoryCounts: Map<DownloadCategory, Int> = emptyMap(),
    val pinnedDownloads: List<UiDownload> = emptyList(),
    val recentDownloads: List<UiDownload> = emptyList(),
    val totalSpeedBps: Long = 0L,
    /** Chaves de dedupe dos downloads existentes (captura/importação),
     *  calculadas em Default, nunca na composição a cada tick. */
    val existingDedupeKeys: Set<String> = emptySet()
)

/** Derivados de uma lista de downloads (função pura, testada). */
data class DerivedDownloads(
    val filtered: List<UiDownload>,
    val activeCount: Int,
    val queuedCount: Int,
    val filterCounts: Map<DownloadFilter, Int>,
    val categoryCounts: Map<DownloadCategory, Int>,
    val pinned: List<UiDownload>,
    val recent: List<UiDownload>,
    val totalSpeedBps: Long,
    val existingDedupeKeys: Set<String>
)

fun deriveDownloads(
    downloads: List<UiDownload>,
    filter: DownloadFilter,
    category: DownloadCategory?,
    query: String,
    sort: SortMode,
    pinnedIds: Set<String>
): DerivedDownloads = DerivedDownloads(
    filtered = applyFilters(downloads, filter, category, query, sort),
    activeCount = downloads.count { it.isActive },
    queuedCount = downloads.count { it.status == "QUEUED" || it.status == "SCHEDULED" },
    filterCounts = DownloadFilter.entries.associateWith { f ->
        downloads.count { matchesFilter(it, f) }
    },
    categoryCounts = DownloadCategory.entries.associateWith { cat ->
        downloads.count { it.category == cat }
    },
    pinned = downloads.filter { it.id in pinnedIds },
    recent = downloads.sortedByDescending { it.createdAtMs }.take(6),
    totalSpeedBps = downloads.filter { it.isActive }.sumOf { it.speedBps },
    existingDedupeKeys = downloads.mapTo(HashSet()) {
        com.deividpapps.fluxdl.data.linkDedupeKey(
            com.deividpapps.fluxdl.data.CapturedLinkKind.HTTP, it.url
        )
    }
)

/** Snapshot já transformado em Default, com os parâmetros usados. */
private data class MappedSnapshots(
    val ui: List<UiDownload>,
    val totalHistory: List<Float>,
    val histories: Map<String, List<Float>>,
    val derived: DerivedDownloads,
    val filter: DownloadFilter,
    val category: DownloadCategory?,
    val query: String,
    val sort: SortMode,
    val pinnedIds: Set<String>
)

class FluxViewModel(
    private val repo: DownloadRepository,
    private val store: SettingsStore,
    private val engineState: StateFlow<EngineState> =
        MutableStateFlow(EngineState.READY)
) : ViewModel() {

    private val _state = MutableStateFlow(FluxUiState(settings = store.current))
    val state: StateFlow<FluxUiState> = _state.asStateFlow()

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
        // Transformação (map de todos os snapshots + históricos +
        // derivados) fora da main: callbacks do Rust chegam a cada
        // ~250 ms por download e rodar isso na main roubava frame de
        // toque/animação.
        var histories: Map<String, List<Float>> = emptyMap()
        var totalHistory: List<Float> = emptyList()
        viewModelScope.launch {
            // StateFlow já funde valores iguais (operator fusion):
            // distinctUntilChanged aqui é deprecado e sem efeito.
            repo.snapshots
                .map { snaps ->
                    val ui = snaps.map { it.toUi() }
                    val st = _state.value
                    val pinnedIds = store.current.pinnedIds
                    val derived = deriveDownloads(
                        ui, st.filter, st.category, st.query, st.sort, pinnedIds
                    )
                    // Poda: histórico de download excluído não fica
                    // no mapa para sempre (cópia a cada snapshot).
                    val liveIds = ui.mapTo(HashSet()) { it.id }
                    val nextHistories = histories
                        .filterKeys { it in liveIds }
                        .toMutableMap()
                    for (d in ui) {
                        if (d.isActive) {
                            nextHistories[d.id] =
                                ((nextHistories[d.id] ?: emptyList()) +
                                    (d.speedBps / 1024f)).takeLast(90)
                        }
                    }
                    histories = nextHistories
                    totalHistory =
                        (totalHistory + (derived.totalSpeedBps / 1024f)).takeLast(90)
                    MappedSnapshots(
                        ui, totalHistory, histories, derived,
                        st.filter, st.category, st.query, st.sort, pinnedIds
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
                            totalSpeedHistory = mapped.totalHistory,
                            histories = mapped.histories,
                            selectedIds = st.selectedIds
                                .intersect(mapped.ui.map { it.id }.toSet()),
                            // Seleção que esvaziou (exclusão) sai do
                            // modo seleção: barra "0 selecionado(s)"
                            // presa era o sintoma.
                            selectionMode = st.selectionMode &&
                                st.selectedIds.any { id ->
                                    mapped.ui.any { it.id == id }
                                },
                            filteredDownloads = mapped.derived.filtered,
                            activeCount = mapped.derived.activeCount,
                            queuedCount = mapped.derived.queuedCount,
                            filterCounts = mapped.derived.filterCounts,
                            categoryCounts = mapped.derived.categoryCounts,
                            pinnedDownloads = mapped.derived.pinned,
                            recentDownloads = mapped.derived.recent,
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
                        now.settings.pinnedIds != mapped.pinnedIds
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
                captured.query, captured.sort, captured.settings.pinnedIds
            )
            // deriveDownloads é CPU sem suspensão: sem isto, job
            // cancelado no meio ainda aplicaria o resultado.
            ensureActive()
            _state.update { st ->
                if (st.downloads === captured.downloads &&
                    st.filter == captured.filter &&
                    st.category == captured.category &&
                    st.query == captured.query &&
                    st.sort == captured.sort &&
                    st.settings.pinnedIds == captured.settings.pinnedIds
                ) {
                    st.copy(
                        filteredDownloads = derived.filtered,
                        activeCount = derived.activeCount,
                        queuedCount = derived.queuedCount,
                        filterCounts = derived.filterCounts,
                        categoryCounts = derived.categoryCounts,
                        pinnedDownloads = derived.pinned,
                        recentDownloads = derived.recent,
                        totalSpeedBps = derived.totalSpeedBps,
                        existingDedupeKeys = derived.existingDedupeKeys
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
                // Nunca texto cru: humanizador central (msg=/classe fora).
                _state.update { it.copy(message = humanizeError(t, action)) }
            }
        }
    }

    /** Ação em lote com resumo honesto: sucesso/falha, nunca silêncio. */
    private fun ioBatch(
        verbPast: String,
        action: UserAction,
        ids: Set<String>,
        block: (String) -> Unit
    ) {
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            var success = 0
            val failures = mutableListOf<String>()
            for (id in ids) {
                try {
                    block(id)
                    success++
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    failures += humanizeError(t, action)
                }
            }
            batchSummary(verbPast, success, failures)?.let { summary ->
                _state.update { it.copy(message = summary) }
            }
        }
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

    fun pause(id: String) = io(UserAction.PAUSE) { repo.pause(id) }
    fun resume(id: String) = io(UserAction.RESUME) { repo.resume(id) }
    fun retry(id: String) = io(UserAction.RETRY) { repo.retry(id) }
    fun cancel(id: String) = io(UserAction.CANCEL) { repo.cancel(id) }

    fun delete(id: String, deleteFile: Boolean) {
        // Destino conhecido da UI: se o item já sumiu do motor
        // (fantasma), o arquivo ainda é limpo quando pedido.
        val known = _state.value.downloads.firstOrNull { it.id == id }
        io(UserAction.DELETE) {
            repo.delete(id, deleteFile, known?.outputUri, known?.outputPath)
        }
        _state.update {
            val next = it.selectedIds - id
            it.copy(
                selectedIds = next,
                selectionMode = it.selectionMode && next.isNotEmpty()
            )
        }
    }

    fun pauseSelected() {
        // Só quem pode pausar: concluído/cancelado no lote não conta
        // como "pausado" no resumo.
        val ids = _state.value.downloads
            .filter {
                it.id in _state.value.selectedIds && it.status in
                    setOf("QUEUED", "SCHEDULED", "DOWNLOADING", "VERIFYING")
            }
            .map { it.id }.toSet()
        ioBatch("pausado", UserAction.PAUSE, ids) { repo.pause(it) }
    }

    fun resumeSelected() {
        // Concluído fora do lote: retomar reenfileirava e baixava de
        // novo por cima do arquivo pronto (o motor também recusa —
        // defesa em profundidade; aqui o resumo fica honesto).
        val ids = _state.value.downloads
            .filter {
                it.id in _state.value.selectedIds && it.status in
                    setOf("PAUSED", "FAILED", "CANCELLED")
            }
            .map { it.id }.toSet()
        ioBatch("retomado", UserAction.RESUME, ids) { repo.resume(it) }
    }

    fun deleteSelected(deleteFile: Boolean) {
        val known = _state.value.downloads.associateBy { it.id }
        ioBatch("excluído", UserAction.DELETE, _state.value.selectedIds) { id ->
            val item = known[id]
            repo.delete(id, deleteFile, item?.outputUri, item?.outputPath)
        }
        exitSelection()
    }

    fun updateUrl(id: String, newUrl: String) =
        io(UserAction.UPDATE_URL) { repo.updateUrl(id, newUrl) }

    fun loadChunkMap(id: String) {
        io(UserAction.GENERIC) {
            val chunks = repo.chunkMap(id)
            _state.update { it.copy(chunks = chunks, chunksOwnerId = id) }
        }
    }

    fun togglePin(id: String) {
        store.update { s ->
            s.copy(
                pinnedIds = if (id in s.pinnedIds) s.pinnedIds - id else s.pinnedIds + id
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
    }

    /** Limpa concluídos; [onDone] recebe o resumo humano (ou null). */
    fun clearCompleted(onDone: (String?) -> Unit) {
        val items = _state.value.downloads.filter { it.isFinished }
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
            val summary = if (items.isEmpty()) {
                "Nenhum download concluído para limpar."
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

    suspend fun probeResult(url: String, headers: Map<String, String>): Result<ProbeResult> {
        return probeOutcome(url, headers).mapCatching { outcome ->
            outcome.probe ?: throw IllegalStateException(
                outcome.error ?: "Falha ao sondar o servidor"
            )
        }
    }

    suspend fun probe(url: String, headers: Map<String, String>): ProbeResult? {
        return probeResult(url, headers)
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
            Result.success(
                withContext(Dispatchers.IO) {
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
                        safTreeUri = s.safTreeUri
                    )
                }
            )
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
        urls: List<String>,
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
                    repo.add(
                        url = url,
                        fileName = com.deividpapps.fluxdl.data.sanitizeFileName(
                            com.deividpapps.fluxdl.data.fileNameFromUrl(url)
                        ),
                        connections = s.defaultConnections,
                        priority = 0,
                        perItemSpeedBps = 0L,
                        expectedSha256 = null,
                        headers = emptyMap(),
                        scheduledAtMs = 0L,
                        proxy = s.proxy.ifBlank { null },
                        safTreeUri = s.safTreeUri
                    )
                    success++
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    failures += humanizeError(t, UserAction.ADD)
                    failedUrls += url
                }
            }
            val summary = batchSummary("adicionado", success, failures)
            withContext(Dispatchers.Main) { onDone(summary, failedUrls) }
        }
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
