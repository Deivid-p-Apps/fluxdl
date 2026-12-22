package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.DownloadFilter
import com.deividpapps.fluxdl.data.SortMode
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.ui.deriveDownloads
import org.junit.Assert.assertEquals
import org.junit.Test

class DerivedDownloadsTest {

    private fun download(
        id: String,
        fileName: String,
        status: String,
        speedBps: Long = 0,
        createdAtMs: Long = 0
    ) = UiDownload(
        id = id,
        url = "https://example.com/$fileName",
        fileName = fileName,
        status = status,
        totalBytes = 1000,
        downloadedBytes = 500,
        speedBps = speedBps,
        etaSeconds = 10,
        supportsRanges = true,
        etag = null,
        lastModified = null,
        connections = 4,
        connectionsActive = 4,
        priority = 0,
        perItemSpeedBps = 0,
        error = null,
        message = null,
        outputUri = null,
        outputPath = "/tmp/$fileName",
        expectedSha256 = null,
        actualSha256 = null,
        headersJson = "{}",
        createdAtMs = createdAtMs,
        scheduledAtMs = 0,
        segmentsTotal = 4,
        segmentsDone = 2,
        logText = ""
    )

    private val downloads = listOf(
        download("1", "filme.mp4", "DOWNLOADING", speedBps = 300, createdAtMs = 30),
        download("2", "musica.mp3", "QUEUED", createdAtMs = 20),
        download("3", "doc.pdf", "COMPLETED", createdAtMs = 10),
        download("4", "outro.mp4", "VERIFYING", speedBps = 200, createdAtMs = 40)
    )

    @Test
    fun countsSpeedPinnedAndRecent() {
        val d = deriveDownloads(
            downloads, DownloadFilter.ALL, null, "", SortMode.RECENT,
            pinnedIds = setOf("3", "1")
        )
        assertEquals(2, d.activeCount)
        assertEquals(1, d.queuedCount)
        assertEquals(500L, d.totalSpeedBps)
        assertEquals(4, d.filterCounts[DownloadFilter.ALL])
        assertEquals(2, d.filterCounts[DownloadFilter.DOWNLOADING])
        assertEquals(1, d.filterCounts[DownloadFilter.COMPLETED])
        assertEquals(2, d.categoryCounts[DownloadCategory.VIDEO])
        // Fixados na ordem da lista; recentes do mais novo pro mais velho.
        assertEquals(listOf("1", "3"), d.pinned.map { it.id })
        assertEquals(listOf("4", "1", "2", "3"), d.recent.map { it.id })
        assertEquals(listOf("4", "1", "2", "3"), d.filtered.map { it.id })
    }

    @Test
    fun filteredRespectsFilterAndQuery() {
        val d = deriveDownloads(
            downloads, DownloadFilter.DOWNLOADING, null, "filme",
            SortMode.RECENT, pinnedIds = emptySet()
        )
        assertEquals(listOf("1"), d.filtered.map { it.id })
        // Contagens não dependem do filtro/busca atuais.
        assertEquals(2, d.activeCount)
    }
}
