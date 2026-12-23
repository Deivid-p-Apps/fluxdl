package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.core.TorrentFileInfo
import com.deividpapps.fluxdl.data.MISSING_FILES_BACKOFF_MS
import com.deividpapps.fluxdl.data.MISSING_FILES_WINDOW_MS
import com.deividpapps.fluxdl.data.MissingFilesPollState
import com.deividpapps.fluxdl.data.extractMagnet
import com.deividpapps.fluxdl.data.isTorrentActive
import com.deividpapps.fluxdl.data.mergeTorrentFiles
import com.deividpapps.fluxdl.data.missingFilesKey
import com.deividpapps.fluxdl.data.missingFilesPollDecision
import com.deividpapps.fluxdl.data.torrentPollLifecycleAction
import com.deividpapps.fluxdl.data.torrentPollNeedsFiles
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.percent
import com.deividpapps.fluxdl.data.selectionTotalBytes
import com.deividpapps.fluxdl.data.torrentRemaining
import com.deividpapps.fluxdl.data.torrentFilesStructureKey
import com.deividpapps.fluxdl.data.torrentRemainingAggregate
import com.deividpapps.fluxdl.data.toUnified
import com.deividpapps.fluxdl.data.toUnifiedAggregate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentModelsTest {

    @Test
    fun extractMagnetFromSharedText() {
        val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40) + "&dn=ubuntu"
        assertEquals(magnet, extractMagnet("olha isso $magnet valeu"))
        assertEquals(magnet, extractMagnet(magnet))
        assertNull(extractMagnet("https://exemplo.com/arquivo.zip"))
        assertNull(extractMagnet("magnet:?dn=sem-hash-valido-aqui"))
        assertEquals(magnet, extractMagnet("($magnet)"))
        assertNull(extractMagnet(null))
        assertNull(extractMagnet(""))
    }

    @Test
    fun activeStatusesKeepBackground() {
        assertTrue(isTorrentActive("LIVE"))
        assertTrue(isTorrentActive("SEEDING"))
        assertTrue(isTorrentActive("INITIALIZING"))
        assertFalse(isTorrentActive("PAUSED"))
        assertFalse(isTorrentActive("FINISHED"))
        assertFalse(isTorrentActive("ERROR"))
    }

    @Test
    fun percentUsesSelectedFilesOnly() {
        val snap = TorrentSnapshot(
            id = 1L, infoHash = "a".repeat(40), name = "x", status = "FINISHED",
            totalBytes = 1000L, progressBytes = 100L, uploadedBytes = 0L,
            downloadBps = 0L, uploadBps = 0L, etaSeconds = -1L,
            peersLive = 0, peersConnecting = 0, peersSeen = 0,
            peersQueued = 0, peersDead = 0, checkedPieces = -1L,
            fetchedBytes = -1L, pieceLengthBytes = 0L, totalPieces = 0L,
            trackers = emptyList(), trackersHidden = 0,
            privateTorrent = -1,
            activeSeconds = -1L,
            seedingSeconds = -1L,
            error = null, outputFolder = "/tmp",
            files = listOf(
                TorrentFileInfo(0, "a", 100L, 100L, true),
                TorrentFileInfo(1, "b", 900L, 0L, false)
            )
        )
        assertEquals(100f, snap.percent(), 0.01f)
    }

    private fun snap(
        id: Long,
        status: String,
        files: List<TorrentFileInfo>,
        infoHash: String = "a".repeat(40),
        totalBytes: Long = 1000L,
        progressBytes: Long = 100L,
        downloadBps: Long = 0L,
        etaSeconds: Long = -1L
    ) =
        TorrentSnapshot(
            id = id, infoHash = infoHash, name = "x", status = status,
            totalBytes = totalBytes, progressBytes = progressBytes,
            uploadedBytes = 0L,
            downloadBps = downloadBps, uploadBps = 0L,
            etaSeconds = etaSeconds,
            peersLive = 0, peersConnecting = 0, peersSeen = 0,
            peersQueued = 0, peersDead = 0, checkedPieces = -1L,
            fetchedBytes = -1L, pieceLengthBytes = 0L, totalPieces = 0L,
            trackers = emptyList(), trackersHidden = 0,
            privateTorrent = -1,
            activeSeconds = -1L,
            seedingSeconds = -1L,
            error = null, outputFolder = "/tmp", files = files
        )

    @Test
    fun lightPollSnapshotInheritsKnownFiles() {
        val files = listOf(TorrentFileInfo(0, "a", 100L, 100L, true))
        val previous = listOf(snap(1L, "PAUSED", files))
        // Poll leve: mesmo torrent sem arquivos herda os conhecidos.
        val merged = mergeTorrentFiles(
            previous, listOf(snap(1L, "PAUSED", emptyList()))
        )
        assertEquals(files, merged.single().files)
        // Snapshot completo vence (seleção nova não é sobrescrita).
        val newFiles = listOf(TorrentFileInfo(0, "a", 100L, 100L, false))
        assertEquals(
            newFiles,
            mergeTorrentFiles(previous, listOf(snap(1L, "PAUSED", newFiles)))
                .single().files
        )
        // Torrent novo/excluído não herda arquivo de outro id.
        assertTrue(
            mergeTorrentFiles(previous, listOf(snap(2L, "PAUSED", emptyList())))
                .single().files.isEmpty()
        )
        // Mesmo id reciclado para outro torrent (infoHash diverso)
        // também não herda: a chave é id + infoHash.
        assertTrue(
            mergeTorrentFiles(
                previous,
                listOf(
                    snap(
                        1L, "PAUSED", emptyList(),
                        infoHash = "b".repeat(40)
                    )
                )
            ).single().files.isEmpty()
        )
    }

    @Test
    fun lightPollInheritsDetailFields() {
        val files = listOf(TorrentFileInfo(0, "a", 100L, 100L, true))
        val previous = listOf(
            snap(1L, "PAUSED", files).copy(
                trackers = listOf("udp://tracker.exemplo.com:1337"),
                trackersHidden = 2,
                pieceLengthBytes = 262144L, totalPieces = 4L,
                privateTorrent = 1
            )
        )
        // Poll leve: trackers null (desconhecido) herda o conhecido.
        val merged = mergeTorrentFiles(
            previous,
            listOf(
                snap(1L, "PAUSED", emptyList())
                    .copy(trackers = null, trackersHidden = -1)
            )
        ).single()
        assertEquals(previous.single().trackers, merged.trackers)
        assertEquals(2, merged.trackersHidden)
        assertEquals(262144L, merged.pieceLengthBytes)
        assertEquals(4L, merged.totalPieces)
        assertEquals(1, merged.privateTorrent)
        // Valor novo presente vence o herdado.
        val fresh = snap(1L, "PAUSED", files).copy(
            trackers = listOf("udp://novo.exemplo.com:6969"),
            trackersHidden = 0,
            pieceLengthBytes = 524288L, totalPieces = 2L,
            privateTorrent = 0
        )
        val replaced = mergeTorrentFiles(previous, listOf(fresh)).single()
        assertEquals(fresh.trackers, replaced.trackers)
        assertEquals(0, replaced.trackersHidden)
        assertEquals(0, replaced.privateTorrent)
        // Vazio-VERDADE (fonte atual sem tracker) vence: tracker
        // apagado nunca ressuscita pelo merge.
        val cleared = mergeTorrentFiles(
            previous,
            listOf(
                snap(1L, "PAUSED", files)
                    .copy(trackers = emptyList(), trackersHidden = 0)
            )
        ).single()
        assertEquals(emptyList<String>(), cleared.trackers)
        assertEquals(0, cleared.trackersHidden)
        // Vazio com hidden > 0 (só IDN/teto): estado próprio,
        // nunca ressuscita tracker nem vira vazio-verdade.
        val hiddenOnly = mergeTorrentFiles(
            previous,
            listOf(
                snap(1L, "PAUSED", files)
                    .copy(trackers = emptyList(), trackersHidden = 3)
            )
        ).single()
        assertEquals(emptyList<String>(), hiddenOnly.trackers)
        assertEquals(3, hiddenOnly.trackersHidden)
    }

    @Test
    fun remainingScopeMatchesLabel() {
        val files = listOf(
            TorrentFileInfo(0, "a", 100L, 40L, true),
            TorrentFileInfo(1, "b", 900L, 0L, false)
        )
        val selected = snap(1L, "LIVE", files).torrentRemaining()
        assertEquals(60L, selected.bytes)
        assertTrue(selected.selectedScope)
        // Files vazio (poll leve): número é do total, rótulo idem.
        val noFiles = snap(1L, "LIVE", emptyList()).torrentRemaining()
        assertEquals(900L, noFiles.bytes)
        assertFalse(noFiles.selectedScope)
        // Nada selecionado: idem, nunca "(selecionados)".
        val noneSelected = snap(
            1L, "LIVE",
            listOf(TorrentFileInfo(0, "a", 100L, 40L, false))
        ).torrentRemaining()
        assertFalse(noneSelected.selectedScope)
    }

    @Test
    fun fullPollOnlyWhenNeeded() {
        // Home ociosa (tudo pausado/concluído, já restaurado): leve.
        assertFalse(
            torrentPollNeedsFiles(
                onHome = true, onDetails = false, newSheetOpen = false,
                anyActive = false, restoreStarted = true, loading = false,
                missingFilesForce = false
            )
        )
        // Retomar/adicionar publica ativo: poll completo religa.
        assertTrue(
            torrentPollNeedsFiles(
                onHome = true, onDetails = false, newSheetOpen = false,
                anyActive = true, restoreStarted = true, loading = false,
                missingFilesForce = false
            )
        )
        // Detalhe e folha aberta sempre; restauração idem.
        assertTrue(
            torrentPollNeedsFiles(
                onHome = false, onDetails = true, newSheetOpen = false,
                anyActive = false, restoreStarted = true, loading = false,
                missingFilesForce = false
            )
        )
        assertTrue(
            torrentPollNeedsFiles(
                onHome = true, onDetails = false, newSheetOpen = true,
                anyActive = false, restoreStarted = true, loading = false,
                missingFilesForce = false
            )
        )
        assertTrue(
            torrentPollNeedsFiles(
                onHome = true, onDetails = false, newSheetOpen = false,
                anyActive = false, restoreStarted = false, loading = false,
                missingFilesForce = false
            )
        )
        // Folha aberta sobre qualquer tela: completo (adicionar
        // pausado já nasce com a lista de arquivos).
        assertTrue(
            torrentPollNeedsFiles(
                onHome = false, onDetails = false, newSheetOpen = true,
                anyActive = false, restoreStarted = true, loading = false,
                missingFilesForce = false
            )
        )
        // Fora de Home/Detalhe sem ativo: parado.
        assertFalse(
            torrentPollNeedsFiles(
                onHome = false, onDetails = false, newSheetOpen = false,
                anyActive = false, restoreStarted = true, loading = false,
                missingFilesForce = false
            )
        )
    }

    @Test
    fun missingFilesForceFullPoll() {
        // Decisão já com gate/teto entra como motivo na Home
        // ociosa (restauração fora da Home, latch fechado, tudo
        // pausado): sem ela o card ficava sem arquivos para sempre.
        assertTrue(
            torrentPollNeedsFiles(
                onHome = true, onDetails = false, newSheetOpen = false,
                anyActive = false, restoreStarted = true, loading = false,
                missingFilesForce = true
            )
        )
    }

    @Test
    fun missingFilesKeyOnlyKnownMetadataWithoutFiles() {
        val files = listOf(TorrentFileInfo(0, "a", 100L, 100L, true))
        // Com arquivos ou sem metadado (total 0): ninguém faltando.
        assertNull(missingFilesKey(listOf(snap(1L, "PAUSED", files))))
        assertNull(
            missingFilesKey(
                listOf(snap(1L, "PAUSED", emptyList()).copy(totalBytes = 0L))
            )
        )
        assertNull(missingFilesKey(emptyList()))
        // Metadado conhecido sem arquivos: chave estável ordenada
        // por id, com infoHash (id reciclado = outro episódio).
        val key = missingFilesKey(
            listOf(
                snap(2L, "PAUSED", emptyList(), infoHash = "B".repeat(40)),
                snap(1L, "PAUSED", emptyList()),
                snap(3L, "PAUSED", files)
            )
        )
        assertEquals("1:${"a".repeat(40)},2:${"b".repeat(40)}", key)
    }

    @Test
    fun missingFilesPollGateByScreen() {
        val key = "1:${"a".repeat(40)}"
        // Fora de tela relevante (navegador/configurações): nunca
        // força, mesmo com arquivos faltando — e reseta o episódio.
        val outside = missingFilesPollDecision(
            state = MissingFilesPollState(key = key, windowsUsed = 3),
            key = key, relevantScreen = false, alreadyForced = false,
            nowMs = 1_000L
        )
        assertFalse(outside.forceFull)
        assertNull(outside.recheckInMs)
        assertEquals(MissingFilesPollState(), outside.state)
        // Voltar à Home (relevante, nada mais forçando): janela
        // nova abre na hora — restauração fora da Home completa.
        val backHome = missingFilesPollDecision(
            state = outside.state,
            key = key, relevantScreen = true, alreadyForced = false,
            nowMs = 2_000L
        )
        assertTrue(backHome.forceFull)
        assertEquals(MISSING_FILES_WINDOW_MS, backHome.recheckInMs)
        // Detalhe/folha/ativo já forçam o completo: o episódio
        // reseta (teto não conta esforço que não é dele) e o
        // forçado daqui não duplica.
        val already = missingFilesPollDecision(
            state = backHome.state,
            key = key, relevantScreen = true, alreadyForced = true,
            nowMs = 3_000L
        )
        assertFalse(already.forceFull)
        assertEquals(MissingFilesPollState(), already.state)
        // Arquivos chegaram (key null): episódio encerrado.
        val arrived = missingFilesPollDecision(
            state = backHome.state,
            key = null, relevantScreen = true, alreadyForced = false,
            nowMs = 3_000L
        )
        assertFalse(arrived.forceFull)
        assertEquals(MissingFilesPollState(), arrived.state)
    }

    @Test
    fun missingFilesPollCapAndBackoff() {
        val key = "1:${"a".repeat(40)}"
        var now = 0L
        var decision = missingFilesPollDecision(
            MissingFilesPollState(), key,
            relevantScreen = true, alreadyForced = false, nowMs = now
        )
        // Janela inicial força; dentro dela, idempotente.
        assertTrue(decision.forceFull)
        val inside = missingFilesPollDecision(
            decision.state, key,
            relevantScreen = true, alreadyForced = false,
            nowMs = now + 1_000L
        )
        assertTrue(inside.forceFull)
        assertEquals(MISSING_FILES_WINDOW_MS - 1_000L, inside.recheckInMs)
        // Arquivos nunca chegam: janelas com backoff crescente e
        // teto — força só dentro das janelas, nunca ilimitado.
        var windows = 1
        val backoffs = mutableListOf<Long>()
        while (true) {
            val recheck = decision.recheckInMs ?: break
            now += recheck
            decision = missingFilesPollDecision(
                decision.state, key,
                relevantScreen = true, alreadyForced = false, nowMs = now
            )
            val nextRecheck = decision.recheckInMs
            if (decision.forceFull) {
                windows++
                assertEquals(MISSING_FILES_WINDOW_MS, nextRecheck)
            } else if (nextRecheck != null) {
                backoffs += nextRecheck
            }
        }
        assertEquals(MISSING_FILES_BACKOFF_MS.size + 1, windows)
        assertEquals(MISSING_FILES_BACKOFF_MS, backoffs)
        assertTrue(decision.state.exhausted)
        // Esgotado: continua sem forçar por mais tempo que passe.
        val later = missingFilesPollDecision(
            decision.state, key,
            relevantScreen = true, alreadyForced = false,
            nowMs = now + 86_400_000L
        )
        assertFalse(later.forceFull)
        assertNull(later.recheckInMs)
        // Conjunto faltante mudou: episódio novo, janela nova.
        val changed = missingFilesPollDecision(
            decision.state, "2:${"b".repeat(40)}",
            relevantScreen = true, alreadyForced = false, nowMs = now
        )
        assertTrue(changed.forceFull)
        assertEquals(1, changed.state.windowsUsed)
    }

    @Test
    fun torrentPollLifecycleGate() {
        // ON_STOP: desliga sempre (mesmo com a tela pedindo poll
        // completo) e reseta o episódio de arquivos faltando.
        val stopForced = torrentPollLifecycleAction(
            started = false, pollFullDecision = true
        )
        assertFalse(stopForced.screenVisible)
        assertTrue(stopForced.resetMissingFilesEpisode)
        val stopIdle = torrentPollLifecycleAction(
            started = false, pollFullDecision = false
        )
        assertFalse(stopIdle.screenVisible)
        assertTrue(stopIdle.resetMissingFilesEpisode)
        // ON_START: religa conforme a decisão atual da tela,
        // sem resetar o episódio de novo.
        val startForced = torrentPollLifecycleAction(
            started = true, pollFullDecision = true
        )
        assertTrue(startForced.screenVisible)
        assertFalse(startForced.resetMissingFilesEpisode)
        val startIdle = torrentPollLifecycleAction(
            started = true, pollFullDecision = false
        )
        assertFalse(startIdle.screenVisible)
        assertFalse(startIdle.resetMissingFilesEpisode)
    }

    @Test
    fun missingFilesPollDegenerateWindowsUsedZero() {
        // Estado degenerado: chave gravada mas windowsUsed = 0 e
        // janela vencida. O índice do backoff não pode ser -1:
        // cai no primeiro backoff, como após a janela inicial.
        val key = "1:${"a".repeat(40)}"
        val decision = missingFilesPollDecision(
            state = MissingFilesPollState(
                key = key, windowsUsed = 0, phaseUntilMs = 0L
            ),
            key = key, relevantScreen = true, alreadyForced = false,
            nowMs = 1_000L
        )
        assertFalse(decision.forceFull)
        assertTrue(decision.state.inBackoff)
        assertFalse(decision.state.exhausted)
        assertEquals(MISSING_FILES_BACKOFF_MS[0], decision.recheckInMs)
        assertEquals(
            1_000L + MISSING_FILES_BACKOFF_MS[0],
            decision.state.phaseUntilMs
        )
    }

    @Test
    fun selectionTotalSumsOnlySelected() {
        val files = listOf(
            TorrentFileInfo(0, "a.iso", 100L, 0L, true),
            TorrentFileInfo(1, "b.txt", 50L, 0L, true),
            TorrentFileInfo(2, "c.txt", 25L, 0L, false)
        )
        assertEquals(150L, selectionTotalBytes(files, setOf(0, 1)))
        assertEquals(0L, selectionTotalBytes(files, emptySet()))
    }

    @Test
    fun structureKeyResistsCraftedHashCollision() {
        // "Aa" e "BB" têm o mesmo hashCode: a chave Int antiga
        // colidia e a árvore velha era exibida. SHA-256 não.
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val a = listOf(TorrentFileInfo(0, "Aa", 100L, 0L, true))
        val b = listOf(TorrentFileInfo(0, "BB", 100L, 0L, true))
        assertTrue(
            torrentFilesStructureKey(a) != torrentFilesStructureKey(b)
        )
        assertEquals(
            torrentFilesStructureKey(a),
            torrentFilesStructureKey(
                listOf(TorrentFileInfo(0, "Aa", 100L, 999L, false))
            )
        )
        assertTrue(
            torrentFilesStructureKey(a) != torrentFilesStructureKey(
                listOf(TorrentFileInfo(0, "Aa", 101L, 0L, true))
            )
        )
        assertTrue(
            torrentFilesStructureKey(a) != torrentFilesStructureKey(
                listOf(TorrentFileInfo(1, "Aa", 100L, 0L, true))
            )
        )
    }

    @Test
    fun unifiedEtaIsSingleAndSelectedScoped() {
        // Selecionado: 100 de 1000, 50 baixados, 10 B/s =>
        // restante selecionado 50 => ETA 5 s (teto). O
        // etaSeconds cru do snapshot (escopo total) é ignorado.
        val files = listOf(
            TorrentFileInfo(0, "a.iso", 100L, 50L, true),
            TorrentFileInfo(1, "b.iso", 900L, 0L, false)
        )
        val item = snap(
            1L, "LIVE", files,
            downloadBps = 10L, etaSeconds = 999L
        ).toUnified(firstSeenMs = 0L)
        assertEquals(100L, item.totalBytes)
        assertEquals(50L, item.doneBytes)
        assertEquals(5L, item.etaSeconds)
        // Sem seleção: fallback total, restante total.
        val none = snap(
            1L, "LIVE",
            files.map { it.copy(selected = false) },
            downloadBps = 10L, etaSeconds = 999L
        )
        assertEquals(90L, none.toUnified(0L).etaSeconds)
        assertFalse(none.torrentRemaining().selectedScope)
        // Pausado: sem velocidade ativa, ETA desconhecido.
        assertEquals(
            -1L,
            snap(1L, "PAUSED", files, downloadBps = 10L)
                .toUnified(0L).etaSeconds
        )
    }

    @Test
    fun detailProjectionSkipsPathSearchTextAndAggregateIsTotal() {
        val files = listOf(
            TorrentFileInfo(0, "pasta/a.iso", 100L, 50L, true),
            TorrentFileInfo(1, "pasta/b.iso", 900L, 0L, false)
        )
        val snapshot = snap(1L, "LIVE", files, downloadBps = 10L)
        // Lista: busca por caminho presente.
        assertTrue(
            snapshot.toUnified(0L).searchText.contains("pasta/b.iso")
        )
        // Detalhe: sem reconstruir caminhos a cada poll.
        val detail = snapshot.toUnified(
            0L, includeFilePathsInSearch = false
        )
        assertFalse(detail.searchText.contains("pasta/"))
        assertEquals(100L, detail.totalBytes)
        // Semente agregada O(1): escopo total, rótulo total.
        val seed = snapshot.toUnifiedAggregate(0L)
        assertEquals(1000L, seed.totalBytes)
        assertEquals(100L, seed.doneBytes)
        assertFalse(seed.searchText.contains("pasta/"))
        val remainingSeed = snapshot.torrentRemainingAggregate()
        assertEquals(900L, remainingSeed.bytes)
        assertFalse(remainingSeed.selectedScope)
    }
}
