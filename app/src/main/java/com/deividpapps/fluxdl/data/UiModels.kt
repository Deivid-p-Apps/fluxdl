package com.deividpapps.fluxdl.data

import com.deividpapps.fluxdl.core.DownloadSnapshot

/** Espelho simples (e testável em JVM) da fotografia vinda do Rust. */
data class UiDownload(
    val id: String,
    val url: String,
    val fileName: String,
    val status: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBps: Long,
    val etaSeconds: Long,
    val supportsRanges: Boolean,
    val etag: String?,
    val lastModified: String?,
    val connections: Int,
    val connectionsActive: Int,
    val priority: Int,
    val perItemSpeedBps: Long,
    val error: String?,
    val errorCode: String? = null,
    val message: String?,
    val outputUri: String?,
    val outputPath: String?,
    val expectedSha256: String?,
    val actualSha256: String?,
    val headersJson: String,
    val createdAtMs: Long,
    val scheduledAtMs: Long,
    val segmentsTotal: Int,
    val segmentsDone: Int,
    val logText: String,
    /**
     * SHA-256 das chaves de dedupe da fonte (HLS): permite ao
     * clipboard/importação reconhecer o link já em download sem
     * guardar a URL com token na projeção da UI.
     */
    val sourceDedupeHashes: List<String> = emptyList(),
    /**
     * DASH em dois arquivos: nome real do áudio entregue ao lado
     * do vídeo (p/ o diálogo de exclusão nomear os dois arquivos
     * que sairiam). Null nos demais tipos/entregas.
     */
    val secondaryFileName: String? = null
) {
    val category: DownloadCategory get() = categoryOf(fileName)
    val percent: Float
        get() = if (totalBytes > 0) {
            (downloadedBytes.toFloat() / totalBytes.toFloat() * 100f).coerceIn(0f, 100f)
        } else {
            0f
        }
    val isActive: Boolean get() = status == "DOWNLOADING" || status == "VERIFYING"
    val isFinished: Boolean get() = status == "COMPLETED"
}

fun DownloadSnapshot.toUi(): UiDownload = UiDownload(
    id = id,
    url = url,
    fileName = fileName,
    status = status,
    totalBytes = totalBytes,
    downloadedBytes = downloadedBytes,
    speedBps = speedBps,
    etaSeconds = etaSeconds,
    supportsRanges = supportsRanges,
    etag = etag,
    lastModified = lastModified,
    connections = connections.toInt(),
    connectionsActive = connectionsActive.toInt(),
    priority = priority.toInt(),
    perItemSpeedBps = perItemSpeedBps,
    error = error,
    errorCode = errorCode,
    message = message,
    outputUri = outputUri,
    outputPath = outputPath,
    expectedSha256 = expectedSha256,
    actualSha256 = actualSha256,
    headersJson = headersJson,
    createdAtMs = createdAtMs,
    scheduledAtMs = scheduledAtMs,
    segmentsTotal = segmentsTotal.toInt(),
    segmentsDone = segmentsDone.toInt(),
    logText = logText
)

/** Filtros da lista única; TORRENT é filtro por tipo, não uma tela. */
enum class DownloadFilter { ALL, DOWNLOADING, QUEUED, COMPLETED, FAILED, TORRENT }

enum class SortMode { RECENT, NAME, SMALLER, BIGGER }

fun matchesFilter(d: UiDownload, filter: DownloadFilter): Boolean = when (filter) {
    DownloadFilter.ALL -> true
    DownloadFilter.DOWNLOADING -> d.status == "DOWNLOADING" || d.status == "VERIFYING"
    DownloadFilter.QUEUED -> d.status == "QUEUED" || d.status == "SCHEDULED" || d.status == "PAUSED"
    DownloadFilter.COMPLETED -> d.status == "COMPLETED"
    DownloadFilter.FAILED -> d.status == "FAILED"
    // Download HTTP nunca casa com o filtro de tipo torrent.
    DownloadFilter.TORRENT -> false
}

/** Filtro + busca + ordenação da tela inicial (função pura, testada). */
fun applyFilters(
    list: List<UiDownload>,
    filter: DownloadFilter,
    category: DownloadCategory?,
    query: String,
    sort: SortMode
): List<UiDownload> {
    val q = query.trim().lowercase()
    val filtered = list.filter { d ->
        matchesFilter(d, filter) &&
            (category == null || d.category == category) &&
            (q.isEmpty() || d.fileName.lowercase().contains(q) || d.url.lowercase().contains(q))
    }
    return when (sort) {
        SortMode.RECENT -> filtered.sortedByDescending { it.createdAtMs }
        SortMode.NAME -> filtered.sortedBy { it.fileName.lowercase() }
        SortMode.SMALLER -> filtered.sortedBy { it.totalBytes }
        SortMode.BIGGER -> filtered.sortedByDescending { it.totalBytes }
    }
}
