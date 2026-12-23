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
        infoHash: String = "a".repeat(40)
    ) =
        TorrentSnapshot(
            id = id, infoHash = infoHash, name = "x", status = status,
            totalBytes = 1000L, progressBytes = 100L, uploadedBytes = 0L,
            downloadBps = 0L, uploadBps = 0L, etaSeconds = -1L,
            peersLive = 0, peersConnecting = 0, peersSeen = 0,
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
}
