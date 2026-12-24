package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.DownloadFilter
import com.deividpapps.fluxdl.data.ItemKind
import com.deividpapps.fluxdl.data.NewDownloadKind
import com.deividpapps.fluxdl.data.PrimaryAction
import com.deividpapps.fluxdl.data.SortMode
import com.deividpapps.fluxdl.data.UnifiedItem
import com.deividpapps.fluxdl.data.applyUnifiedFilters
import com.deividpapps.fluxdl.data.batchPlan
import com.deividpapps.fluxdl.data.classifyNewDownloadInput
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.hlsItemKey
import com.deividpapps.fluxdl.data.httpItemKey
import com.deividpapps.fluxdl.data.toUnifiedHls
import com.deividpapps.fluxdl.data.dashItemKey
import com.deividpapps.fluxdl.data.isSegmentDownloadId
import com.deividpapps.fluxdl.data.toUnifiedDash
import com.deividpapps.fluxdl.data.isPinnedKey
import com.deividpapps.fluxdl.data.primaryActionFor
import com.deividpapps.fluxdl.data.secondaryFileNamesForSelection
import com.deividpapps.fluxdl.data.segmentNotificationKind
import com.deividpapps.fluxdl.data.TorrentWaitReason
import com.deividpapps.fluxdl.data.matchesUnifiedFilter
import com.deividpapps.fluxdl.data.torrentItemKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedDownloadsTest {

    private fun http(
        id: String,
        name: String,
        status: String,
        total: Long = 1000,
        createdAtMs: Long = 0
    ) = UnifiedItem(
        key = httpItemKey(id), kind = ItemKind.HTTP, name = name,
        status = status, totalBytes = total, doneBytes = total / 2,
        downloadBps = 0, uploadBps = 0, etaSeconds = -1,
        createdAtMs = createdAtMs, category = DownloadCategory.OTHER,
        searchText = "$name https://example.com/$name", error = null
    )

    private fun torrent(
        id: Long,
        name: String,
        status: String,
        total: Long = 2000,
        createdAtMs: Long = 0
    ) = UnifiedItem(
        key = torrentItemKey(id), kind = ItemKind.TORRENT, name = name,
        status = status, totalBytes = total, doneBytes = total / 2,
        downloadBps = 0, uploadBps = 0, etaSeconds = -1,
        createdAtMs = createdAtMs, category = DownloadCategory.OTHER,
        searchText = "$name " + "a".repeat(40), error = null
    )

    private val mixed = listOf(
        http("1", "filme.mp4", "DOWNLOADING", createdAtMs = 30),
        torrent(7, "ubuntu.iso", "LIVE", createdAtMs = 40),
        http("2", "musica.mp3", "COMPLETED", createdAtMs = 10),
        torrent(8, "debian.iso", "SEEDING", createdAtMs = 20),
        torrent(9, "arquivo.zip", "PAUSED", createdAtMs = 50),
        http("3", "doc.pdf", "FAILED", createdAtMs = 60),
        torrent(10, "quebrado.iso", "ERROR", createdAtMs = 5)
    )

    @Test
    fun filtersCoverBothKinds() {
        fun keys(filter: DownloadFilter) = applyUnifiedFilters(
            mixed, filter, null, "", SortMode.RECENT
        ).map { it.key }.toSet()
        assertEquals(mixed.size, keys(DownloadFilter.ALL).size)
        // Ativos: baixando HTTP + live + semeando.
        assertEquals(
            setOf("http:1", "torrent:7", "torrent:8"),
            keys(DownloadFilter.DOWNLOADING)
        )
        // Concluídos: HTTP concluído + semeando (já baixou).
        assertEquals(
            setOf("http:2", "torrent:8"),
            keys(DownloadFilter.COMPLETED)
        )
        assertEquals(setOf("torrent:9"), keys(DownloadFilter.QUEUED))
        assertEquals(
            setOf("http:3", "torrent:10"),
            keys(DownloadFilter.FAILED)
        )
        assertEquals(
            setOf("torrent:7", "torrent:8", "torrent:9", "torrent:10"),
            keys(DownloadFilter.TORRENT)
        )
    }

    @Test
    fun searchAndSortMixed() {
        val searched = applyUnifiedFilters(
            mixed, DownloadFilter.ALL, null, "ISO", SortMode.NAME
        )
        assertEquals(
            listOf("debian.iso", "quebrado.iso", "ubuntu.iso"),
            searched.map { it.name }
        )
        // Busca por infohash encontra o torrent.
        assertEquals(
            4,
            applyUnifiedFilters(
                mixed, DownloadFilter.ALL, null, "aaaa", SortMode.RECENT
            ).size
        )
        val recent = applyUnifiedFilters(
            mixed, DownloadFilter.ALL, null, "", SortMode.RECENT
        )
        assertEquals("http:3", recent.first().key)
        assertEquals("torrent:10", recent.last().key)
        val bigger = applyUnifiedFilters(
            mixed, DownloadFilter.ALL, null, "", SortMode.BIGGER
        )
        assertEquals(2000L, bigger.first().totalBytes)
        assertEquals(1000L, bigger.last().totalBytes)
    }

    @Test
    fun batchPlanRoutesByKindAndState() {
        val selected = mixed.map { it.key }.toSet()
        val plan = batchPlan(mixed, selected)
        // Pausar: quem está ativo (HTTP baixando, live, semeando).
        assertEquals(
            setOf("http:1", "torrent:7", "torrent:8"),
            plan.pauseKeys.toSet()
        )
        // Retomar em lote: pausado/erro dos dois; concluído e
        // semeando fora (seed em massa sem aviso, não).
        assertEquals(
            setOf("http:3", "torrent:9", "torrent:10"),
            plan.resumeKeys.toSet()
        )
        assertEquals(selected, plan.deleteKeys.toSet())
        // Seleção vazia ou chave fantasma: plano vazio.
        assertTrue(batchPlan(mixed, setOf("http:404")).deleteKeys.isEmpty())
    }

    @Test
    fun primaryActionByState() {
        assertEquals(
            PrimaryAction.PAUSE,
            primaryActionFor(http("1", "a", "QUEUED"))
        )
        assertEquals(
            PrimaryAction.OPEN,
            primaryActionFor(http("1", "a", "COMPLETED"))
        )
        assertEquals(
            PrimaryAction.PAUSE,
            primaryActionFor(torrent(1, "a", "SEEDING"))
        )
        // Torrent concluído: primária é semear, não abrir (vários arquivos).
        assertEquals(
            PrimaryAction.RESUME,
            primaryActionFor(torrent(1, "a", "FINISHED"))
        )
        assertEquals(
            PrimaryAction.RETRY,
            primaryActionFor(torrent(1, "a", "ERROR"))
        )
    }

    @Test
    fun pinnedAcceptsLegacyHttpId() {
        assertTrue(isPinnedKey(setOf("1"), "http:1"))
        assertTrue(isPinnedKey(setOf("http:1"), "http:1"))
        assertTrue(isPinnedKey(setOf("torrent:7"), "torrent:7"))
        assertFalse(isPinnedKey(setOf("1"), "torrent:1"))
        val pinnedOnly = applyUnifiedFilters(
            mixed, DownloadFilter.ALL, null, "", SortMode.RECENT,
            pinnedKeys = setOf("1", "torrent:8"), pinnedOnly = true
        )
        assertEquals(
            setOf("http:1", "torrent:8"),
            pinnedOnly.map { it.key }.toSet()
        )
    }

    @Test
    fun classifyNewDownloadInputRoutes() {
        val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40) + "&dn=ubuntu"
        assertEquals(
            NewDownloadKind.MAGNET,
            classifyNewDownloadInput(magnet).kind
        )
        // Magnet no meio de texto compartilhado vence o link http.
        val shared = classifyNewDownloadInput(
            "baixa isso $magnet ou https://example.com/x.zip"
        )
        assertEquals(NewDownloadKind.MAGNET, shared.kind)
        assertEquals(magnet, shared.value)
        assertEquals(
            NewDownloadKind.INFOHASH,
            classifyNewDownloadInput("A".repeat(40)).kind
        )
        assertEquals(
            NewDownloadKind.INFOHASH,
            classifyNewDownloadInput("a".repeat(32)).kind
        )
        assertEquals(
            NewDownloadKind.HTTP,
            classifyNewDownloadInput("https://example.com/a.zip").kind
        )
        assertEquals(
            NewDownloadKind.HTTP,
            classifyNewDownloadInput("olha https://example.com/a.zip valeu").kind
        )
        assertEquals(
            NewDownloadKind.UNKNOWN,
            classifyNewDownloadInput("só um texto qualquer").kind
        )
        assertEquals(
            NewDownloadKind.UNKNOWN,
            classifyNewDownloadInput("").kind
        )
        // Magnet sem infohash válido não sequestra o fluxo.
        assertEquals(
            NewDownloadKind.UNKNOWN,
            classifyNewDownloadInput("magnet:?dn=sem-hash").kind
        )
    }

    @Test
    fun hlsIsThirdKindInUnifiedList() {
        val hls = UnifiedItem(
            key = hlsItemKey("hls-abc"), kind = ItemKind.HLS,
            name = "video.ts", status = "DOWNLOADING",
            totalBytes = 3000, doneBytes = 1000, downloadBps = 500,
            uploadBps = 0, etaSeconds = 4, createdAtMs = 70,
            category = DownloadCategory.VIDEO,
            searchText = "video.ts https://cdn.example.com/v/master.m3u8",
            error = null
        )
        val all = mixed + hls
        fun keys(filter: DownloadFilter) = applyUnifiedFilters(
            all, filter, null, "", SortMode.RECENT
        ).map { it.key }.toSet()
        assertTrue("hls:hls-abc" in keys(DownloadFilter.ALL))
        assertTrue("hls:hls-abc" in keys(DownloadFilter.DOWNLOADING))
        // Filtro Torrent é só torrent; HLS não vaza para ele.
        assertFalse("hls:hls-abc" in keys(DownloadFilter.TORRENT))
        // Ação primária e lote iguais ao HTTP (pausar/retomar/abrir).
        assertEquals(PrimaryAction.PAUSE, primaryActionFor(hls))
        assertEquals(
            PrimaryAction.OPEN,
            primaryActionFor(hls.copy(status = "COMPLETED"))
        )
        assertEquals(
            PrimaryAction.RETRY,
            primaryActionFor(hls.copy(status = "FAILED"))
        )
        val plan = batchPlan(
            listOf(hls, hls.copy(key = "hls:hls-def", status = "PAUSED")),
            setOf("hls:hls-abc", "hls:hls-def")
        )
        assertEquals(listOf("hls:hls-abc"), plan.pauseKeys)
        assertEquals(listOf("hls:hls-def"), plan.resumeKeys)
        assertEquals(2, plan.deleteKeys.size)
    }

    @Test
    fun hlsProjectionKeepsSegmentsIdentity() {
        val download = UiDownload(
            id = "hls-abc", url = "https://cdn.example.com/v/master.m3u8",
            fileName = "video.ts", status = "DOWNLOADING",
            totalBytes = 3000, downloadedBytes = 1000, speedBps = 500,
            etaSeconds = 4, supportsRanges = true, etag = null,
            lastModified = null, connections = 1, connectionsActive = 1,
            priority = 0, perItemSpeedBps = 0, error = null,
            message = "Vídeo HLS em partes: segmento 3 de 9",
            outputUri = null, outputPath = null, expectedSha256 = null,
            actualSha256 = null, headersJson = "{}", createdAtMs = 70,
            scheduledAtMs = 0, segmentsTotal = 9, segmentsDone = 3,
            logText = ""
        )
        val item = download.toUnifiedHls()
        assertEquals("hls:hls-abc", item.key)
        assertEquals(ItemKind.HLS, item.kind)
        assertEquals(DownloadCategory.VIDEO, item.category)
        assertTrue(item.isActive)
        assertFalse(item.searchText.contains("token"))
    }

    @Test
    fun dashIsFourthKindInUnifiedList() {
        val dash = UnifiedItem(
            key = dashItemKey("dash-abc"), kind = ItemKind.DASH,
            name = "video.mp4", status = "DOWNLOADING",
            totalBytes = 3000, doneBytes = 1000, downloadBps = 500,
            uploadBps = 0, etaSeconds = 4, createdAtMs = 80,
            category = DownloadCategory.VIDEO,
            searchText = "video.mp4 https://cdn.example.com",
            error = null
        )
        val all = mixed + dash
        fun keys(filter: DownloadFilter) = applyUnifiedFilters(
            all, filter, null, "", SortMode.RECENT
        ).map { it.key }.toSet()
        assertTrue("dash:dash-abc" in keys(DownloadFilter.ALL))
        assertTrue("dash:dash-abc" in keys(DownloadFilter.DOWNLOADING))
        assertFalse("dash:dash-abc" in keys(DownloadFilter.TORRENT))
        assertEquals(PrimaryAction.PAUSE, primaryActionFor(dash))
        assertEquals(
            PrimaryAction.OPEN,
            primaryActionFor(dash.copy(status = "COMPLETED"))
        )
        val plan = batchPlan(
            listOf(
                dash,
                dash.copy(key = "dash:dash-def", status = "PAUSED")
            ),
            setOf("dash:dash-abc", "dash:dash-def")
        )
        assertEquals(listOf("dash:dash-abc"), plan.pauseKeys)
        assertEquals(listOf("dash:dash-def"), plan.resumeKeys)
        assertEquals(2, plan.deleteKeys.size)
        assertTrue(isSegmentDownloadId("dash-abc"))
        assertTrue(isSegmentDownloadId("hls-abc"))
        assertFalse(isSegmentDownloadId("http-abc"))
    }

    @Test
    fun dashProjectionKeepsIdentity() {
        val download = UiDownload(
            id = "dash-abc", url = "https://cdn.example.com",
            fileName = "video.mp4", status = "DOWNLOADING",
            totalBytes = 3000, downloadedBytes = 1000, speedBps = 500,
            etaSeconds = 4, supportsRanges = true, etag = null,
            lastModified = null, connections = 1, connectionsActive = 1,
            priority = 0, perItemSpeedBps = 0, error = null,
            message = "Vídeo DASH em partes: segmento 3 de 9",
            outputUri = null, outputPath = null, expectedSha256 = null,
            actualSha256 = null, headersJson = "{}", createdAtMs = 80,
            scheduledAtMs = 0, segmentsTotal = 9, segmentsDone = 3,
            logText = "", secondaryFileName = "video-audio.m4a"
        )
        val item = download.toUnifiedDash()
        assertEquals("dash:dash-abc", item.key)
        assertEquals(ItemKind.DASH, item.kind)
        assertTrue(item.isActive)
        // O áudio ao lado viaja p/ a confirmação de exclusão da
        // Home (individual e lote) nomear o que sai.
        assertEquals("video-audio.m4a", item.secondaryFileName)
    }

    @Test
    fun secondaryNamesForBatchDeleteAndNotificationKind() {
        val dashA = UnifiedItem(
            key = dashItemKey("dash-a"), kind = ItemKind.DASH,
            name = "a.mp4", status = "COMPLETED", totalBytes = 10,
            doneBytes = 10, downloadBps = 0, uploadBps = 0,
            etaSeconds = -1, createdAtMs = 1,
            category = DownloadCategory.VIDEO, searchText = "a.mp4",
            error = null, secondaryFileName = "a-audio.m4a"
        )
        val dashB = dashA.copy(
            key = dashItemKey("dash-b"), name = "b.mp4",
            secondaryFileName = "b-audio.m4a"
        )
        val dashMuxed = dashA.copy(
            key = dashItemKey("dash-c"), name = "c.mp4",
            secondaryFileName = null
        )
        val items = listOf(dashA, dashB, dashMuxed) + mixed
        // Só os selecionados com secundário, na ordem da lista.
        assertEquals(
            listOf("a-audio.m4a", "b-audio.m4a"),
            secondaryFileNamesForSelection(
                items,
                setOf(dashA.key, dashB.key, dashMuxed.key, "http:1")
            )
        )
        assertEquals(
            emptyList<String>(),
            secondaryFileNamesForSelection(items, setOf("http:1"))
        )
        // Título da notificação: misto não é o tipo do primeiro.
        assertEquals(
            "MIXED",
            segmentNotificationKind(listOf("hls-1", "dash-2"))
        )
        assertEquals(
            "MIXED",
            segmentNotificationKind(listOf("dash-2", "hls-1"))
        )
        assertEquals(
            "DASH", segmentNotificationKind(listOf("dash-1", "dash-2"))
        )
        assertEquals(
            "HLS", segmentNotificationKind(listOf("hls-1"))
        )
        assertEquals(null, segmentNotificationKind(emptyList()))
    }

    @Test
    fun queuedFilterIncludesTorrentQueueWait() {
        val waiting = torrent(11, "fila.iso", "PAUSED")
            .copy(torrentWait = TorrentWaitReason.QUEUE)
        assertTrue(matchesUnifiedFilter(waiting, DownloadFilter.QUEUED))
        // Mesmo se o status ainda não refletiu a espera.
        val odd = torrent(12, "fila2.iso", "FINISHED")
            .copy(torrentWait = TorrentWaitReason.QUEUE)
        assertTrue(matchesUnifiedFilter(odd, DownloadFilter.QUEUED))
        val seedStopped = torrent(13, "seed.iso", "FINISHED")
            .copy(torrentWait = TorrentWaitReason.SEED_RATIO)
        assertFalse(
            matchesUnifiedFilter(seedStopped, DownloadFilter.QUEUED)
        )
    }
}
