package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.DownloadFilter
import com.deividpapps.fluxdl.data.SortMode
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.applyFilters
import com.deividpapps.fluxdl.data.categoryOf
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun download(
    id: String,
    fileName: String,
    status: String = "DOWNLOADING",
    total: Long = 2_000,
    created: Long = 1
) = UiDownload(
    id = id,
    url = "https://example.com/$fileName",
    fileName = fileName,
    status = status,
    totalBytes = total,
    downloadedBytes = total / 2,
    speedBps = 100,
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
    createdAtMs = created,
    scheduledAtMs = 0,
    segmentsTotal = 4,
    segmentsDone = 2,
    logText = ""
)

class FormatAndFilterTest {

    @Test
    fun formatBytes_scales() {
        assertEquals("512 B", formatBytes(512))
        assertTrue(formatBytes(2048).contains("KB"))
        assertTrue(formatBytes(5L * 1024 * 1024).contains("MB"))
        assertEquals("—", formatBytes(-1))
    }

    @Test
    fun formatDuration_cases() {
        assertEquals("45s", formatDuration(45))
        assertEquals("3m20s", formatDuration(200))
        assertEquals("2h05m", formatDuration(2 * 3600 + 300))
        assertEquals("—", formatDuration(-1))
    }

    @Test
    fun categoryByExtension() {
        assertEquals(DownloadCategory.VIDEO, categoryOf("filme.mkv"))
        assertEquals(DownloadCategory.AUDIO, categoryOf("musica.mp3"))
        assertEquals(DownloadCategory.DOCUMENT, categoryOf("relatorio.pdf"))
        assertEquals(DownloadCategory.ARCHIVE, categoryOf("backup.zip"))
        assertEquals(DownloadCategory.APK, categoryOf("app.apk"))
        assertEquals(DownloadCategory.OTHER, categoryOf("desconhecido.xyz"))
    }

    @Test
    fun filtersAndSearch() {
        val list = listOf(
            download("1", "video.mp4", "DOWNLOADING"),
            download("2", "foto.jpg", "COMPLETED"),
            download("3", "video2.mp4", "FAILED")
        )
        assertEquals(3, applyFilters(list, DownloadFilter.ALL, null, "", SortMode.RECENT).size)
        assertEquals(1, applyFilters(list, DownloadFilter.DOWNLOADING, null, "", SortMode.RECENT).size)
        assertEquals(1, applyFilters(list, DownloadFilter.COMPLETED, null, "", SortMode.RECENT).size)
        val videos = applyFilters(list, DownloadFilter.ALL, DownloadCategory.VIDEO, "", SortMode.RECENT)
        assertEquals(2, videos.size)
        val searched = applyFilters(list, DownloadFilter.ALL, null, "video2", SortMode.RECENT)
        assertEquals(listOf("3"), searched.map { it.id })
    }

    @Test
    fun sorting() {
        val list = listOf(
            download("a", "b.bin", total = 300, created = 2),
            download("b", "a.bin", total = 100, created = 3),
            download("c", "c.bin", total = 200, created = 1)
        )
        assertEquals(
            listOf("b", "a", "c"),
            applyFilters(list, DownloadFilter.ALL, null, "", SortMode.NAME).map { it.id }
        )
        assertEquals(
            listOf("b", "c", "a"),
            applyFilters(list, DownloadFilter.ALL, null, "", SortMode.SMALLER).map { it.id }
        )
        assertEquals(
            listOf("a", "c", "b"),
            applyFilters(list, DownloadFilter.ALL, null, "", SortMode.BIGGER).map { it.id }
        )
        assertEquals(
            listOf("b", "a", "c"),
            applyFilters(list, DownloadFilter.ALL, null, "", SortMode.RECENT).map { it.id }
        )
    }
}

class PresentationLogicTest {

    @Test
    fun progressFractionUnknownTotalIsIndeterminate() {
        assertEquals(null, com.deividpapps.fluxdl.data.progressFraction(10, 0, "DOWNLOADING"))
        assertEquals(1f, com.deividpapps.fluxdl.data.progressFraction(10, 0, "COMPLETED"))
        assertEquals(0.25f, com.deividpapps.fluxdl.data.progressFraction(25, 100, "PAUSED"))
        assertEquals(1f, com.deividpapps.fluxdl.data.progressFraction(150, 100, "DOWNLOADING"))
    }

    @Test
    fun formatPercentEdges() {
        assertEquals("0%", com.deividpapps.fluxdl.data.formatPercent(0f))
        assertEquals("0%", com.deividpapps.fluxdl.data.formatPercent(0.04f))
        assertEquals("0%", com.deividpapps.fluxdl.data.formatPercent(Float.NaN))
        assertEquals("100%", com.deividpapps.fluxdl.data.formatPercent(99.95f))
        assertEquals("100%", com.deividpapps.fluxdl.data.formatPercent(99.99f))
        assertEquals("100%", com.deividpapps.fluxdl.data.formatPercent(100f))
        assertTrue(com.deividpapps.fluxdl.data.formatPercent(42.5f).endsWith("%"))
    }
}
