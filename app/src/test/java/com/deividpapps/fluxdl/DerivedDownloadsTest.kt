package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.DownloadFilter
import com.deividpapps.fluxdl.data.SortMode
import com.deividpapps.fluxdl.data.ItemKind
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.UnifiedItem
import com.deividpapps.fluxdl.data.linkDedupeKey
import com.deividpapps.fluxdl.data.CapturedLinkKind
import com.deividpapps.fluxdl.ui.deriveDownloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
            pinnedIds = setOf("3", "1") // ids crus de versão anterior
        )
        assertEquals(2, d.activeCount)
        assertEquals(1, d.queuedCount)
        assertEquals(500L, d.totalSpeedBps)
        assertEquals(4, d.filterCounts[DownloadFilter.ALL])
        assertEquals(2, d.filterCounts[DownloadFilter.DOWNLOADING])
        assertEquals(1, d.filterCounts[DownloadFilter.COMPLETED])
        assertEquals(2, d.categoryCounts[DownloadCategory.VIDEO])
        // Fixados na ordem da lista; recentes do mais novo pro mais velho.
        assertEquals(listOf("http:1", "http:3"), d.pinned.map { it.key })
        assertEquals(
            listOf("http:4", "http:1", "http:2", "http:3"),
            d.recent.map { it.key }
        )
        assertEquals(
            listOf("http:4", "http:1", "http:2", "http:3"),
            d.filtered.map { it.key }
        )
    }

    private fun torrentItem(
        id: Long,
        name: String,
        status: String,
        category: DownloadCategory,
        downloadBps: Long = 0,
        uploadBps: Long = 0,
        createdAtMs: Long = 0
    ) = UnifiedItem(
        key = "torrent:$id", kind = ItemKind.TORRENT, name = name,
        status = status, totalBytes = 2000, doneBytes = 1000,
        downloadBps = downloadBps, uploadBps = uploadBps,
        etaSeconds = -1, createdAtMs = createdAtMs,
        category = category, searchText = name, error = null
    )

    @Test
    fun deriveWithTorrentsCountsCategoriesDedupeAndSeed() {
        val http = listOf(
            download("1", "filme.mp4", "DOWNLOADING", speedBps = 300, createdAtMs = 30),
            download("2", "musica.mp3", "PAUSED", createdAtMs = 20),
            download("3", "doc.pdf", "COMPLETED", createdAtMs = 10)
        )
        val seeding = torrentItem(
            8, "debian.iso", "SEEDING", DownloadCategory.ARCHIVE,
            uploadBps = 900, createdAtMs = 50
        )
        val torrents = listOf(
            torrentItem(
                7, "ubuntu.iso", "LIVE", DownloadCategory.ARCHIVE,
                downloadBps = 700, createdAtMs = 60
            ),
            seeding,
            torrentItem(
                9, "show.mkv", "PAUSED", DownloadCategory.VIDEO,
                createdAtMs = 40
            ),
            torrentItem(
                10, "quebrado.zip", "ERROR", DownloadCategory.ARCHIVE,
                createdAtMs = 5
            )
        )
        val hash = "AB".repeat(20)
        val d = deriveDownloads(
            http, DownloadFilter.ALL, null, "", SortMode.RECENT,
            pinnedIds = setOf("torrent:8"),
            torrentItems = torrents,
            torrentInfoHashes = listOf(hash)
        )
        // Contagens dos dois tipos: ativos = HTTP baixando + LIVE +
        // SEEDING; na fila = pausado HTTP + pausado torrent (mesmo
        // conjunto do filtro QUEUED).
        assertEquals(3, d.activeCount)
        assertEquals(2, d.queuedCount)
        assertEquals(7, d.filterCounts[DownloadFilter.ALL])
        assertEquals(3, d.filterCounts[DownloadFilter.DOWNLOADING])
        assertEquals(2, d.filterCounts[DownloadFilter.QUEUED])
        // Concluídos: HTTP concluído + semeando (já baixou).
        assertEquals(2, d.filterCounts[DownloadFilter.COMPLETED])
        assertEquals(1, d.filterCounts[DownloadFilter.FAILED])
        assertEquals(4, d.filterCounts[DownloadFilter.TORRENT])
        // Categorias somam os dois tipos.
        assertEquals(2, d.categoryCounts[DownloadCategory.VIDEO])
        assertEquals(3, d.categoryCounts[DownloadCategory.ARCHIVE])
        assertEquals(1, d.categoryCounts[DownloadCategory.AUDIO])
        assertEquals(1, d.categoryCounts[DownloadCategory.DOCUMENT])
        // Velocidade total: download dos dois motores, sem upload
        // do seed (900 fora).
        assertEquals(1000L, d.totalSpeedBps)
        // Dedupe: magnet existente pela chave magnet:<hash minúsculo>
        // e HTTP pela chave de link normalizada.
        assertTrue("magnet:" + hash.lowercase() in d.existingDedupeKeys)
        assertTrue(
            linkDedupeKey(
                CapturedLinkKind.HTTP, "https://example.com/filme.mp4"
            ) in d.existingDedupeKeys
        )
        // Badge/estado do seed: 100%, ativo E concluído ao mesmo tempo.
        assertEquals(100f, seeding.percent, 0.01f)
        assertTrue(seeding.isActive)
        assertTrue(seeding.isCompleted)
        // Fixado torrent e recentes mistos por data.
        assertEquals(listOf("torrent:8"), d.pinned.map { it.key })
        assertEquals("torrent:7", d.recent.first().key)
        assertEquals(7, d.filtered.size)
        // Filtro por tipo e por categoria enxergam o torrent.
        val onlyTorrents = deriveDownloads(
            http, DownloadFilter.TORRENT, null, "", SortMode.RECENT,
            pinnedIds = emptySet(), torrentItems = torrents
        )
        assertEquals(4, onlyTorrents.filtered.size)
        val archives = deriveDownloads(
            http, DownloadFilter.ALL, DownloadCategory.ARCHIVE, "",
            SortMode.RECENT, pinnedIds = emptySet(),
            torrentItems = torrents
        )
        assertEquals(3, archives.filtered.size)
    }

    @Test
    fun filteredRespectsFilterAndQuery() {
        val d = deriveDownloads(
            downloads, DownloadFilter.DOWNLOADING, null, "filme",
            SortMode.RECENT, pinnedIds = emptySet()
        )
        assertEquals(listOf("http:1"), d.filtered.map { it.key })
        // Contagens não dependem do filtro/busca atuais.
        assertEquals(2, d.activeCount)
    }
}
