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
import com.deividpapps.fluxdl.data.addBrowserHistoryEntry
import com.deividpapps.fluxdl.data.applyFilters
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.encodeBrowserHistory
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.toUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val message: String? = null
) {
    val filtered: List<UiDownload>
        get() = applyFilters(downloads, filter, category, query, sort)

    fun count(filter: DownloadFilter): Int =
        downloads.count { com.deividpapps.fluxdl.data.matchesFilter(it, filter) }

    val totalSpeedBps: Long
        get() = downloads.filter { it.isActive }.sumOf { it.speedBps }
}

class FluxViewModel(
    private val repo: DownloadRepository,
    private val store: SettingsStore
) : ViewModel() {

    private val _state = MutableStateFlow(FluxUiState(settings = store.current))
    val state: StateFlow<FluxUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            store.flow.collect { settings ->
                _state.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            repo.snapshots.collect { snaps ->
                val ui = snaps.map { it.toUi() }
                _state.update { st ->
                    val totalSpeed = ui.filter { it.isActive }.sumOf { it.speedBps }
                    val histories = st.histories.toMutableMap()
                    for (d in ui) {
                        if (d.isActive) {
                            histories[d.id] =
                                ((histories[d.id] ?: emptyList()) + (d.speedBps / 1024f)).takeLast(90)
                        }
                    }
                    st.copy(
                        downloads = ui,
                        loading = false,
                        totalSpeedHistory = (st.totalSpeedHistory + (totalSpeed / 1024f)).takeLast(90),
                        histories = histories,
                        selectedIds = st.selectedIds.intersect(ui.map { it.id }.toSet())
                    )
                }
            }
        }
    }

    private fun io(block: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                _state.update { it.copy(message = t.message ?: t.javaClass.simpleName) }
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    fun setFilter(filter: DownloadFilter) {
        _state.update { it.copy(filter = filter) }
    }

    fun setCategory(category: DownloadCategory?) {
        _state.update { it.copy(category = category) }
    }

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
    }

    fun setSort(sort: SortMode) {
        _state.update { it.copy(sort = sort) }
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

    fun pause(id: String) = io { repo.pause(id) }
    fun resume(id: String) = io { repo.resume(id) }
    fun retry(id: String) = io { repo.retry(id) }
    fun cancel(id: String) = io { repo.cancel(id) }

    fun delete(id: String, deleteFile: Boolean) {
        io { repo.delete(id, deleteFile) }
        _state.update { it.copy(selectedIds = it.selectedIds - id) }
    }

    fun pauseSelected() {
        val ids = _state.value.selectedIds
        io { ids.forEach { runCatching { repo.pause(it) } } }
    }

    fun resumeSelected() {
        val ids = _state.value.selectedIds
        io { ids.forEach { runCatching { repo.resume(it) } } }
    }

    fun deleteSelected(deleteFile: Boolean) {
        val ids = _state.value.selectedIds
        io { ids.forEach { runCatching { repo.delete(it, deleteFile) } } }
        exitSelection()
    }

    fun updateUrl(id: String, newUrl: String) = io { repo.updateUrl(id, newUrl) }

    fun loadChunkMap(id: String) {
        io {
            val chunks = repo.chunkMap(id)
            _state.update { it.copy(chunks = chunks) }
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
        val cleanUrl = url.trim()
        if (!isHttpUrl(cleanUrl)) return
        store.update { s ->
            val entry = BrowserHistoryEntry(
                url = cleanUrl,
                title = title.trim().ifBlank { cleanUrl },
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

    fun setBrowserDesktopMode(enabled: Boolean) {
        store.update { it.copy(browserDesktopMode = enabled) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        store.update(transform)
        val s = store.current
        io {
            repo.setLimits(s.maxConcurrent, s.globalSpeedBps, s.proxy.ifBlank { null })
        }
    }

    fun clearCompleted(onDone: (Int) -> Unit) {
        val ids = _state.value.downloads.filter { it.isFinished }.map { it.id }
        viewModelScope.launch(Dispatchers.IO) {
            var removed = 0
            for (id in ids) {
                runCatching {
                    repo.delete(id, true)
                    removed++
                }
            }
            withContext(Dispatchers.Main) { onDone(removed) }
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
                _state.update { it.copy(message = t.message ?: t.javaClass.simpleName) }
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
            _state.update { it.copy(message = t.message ?: t.javaClass.simpleName) }
        }.getOrNull()
    }
}
