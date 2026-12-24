package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.TorrentQueueDecision
import com.deividpapps.fluxdl.data.TorrentQueueItem
import com.deividpapps.fluxdl.data.TorrentQueuePersistedState
import com.deividpapps.fluxdl.data.TorrentWaitReason
import com.deividpapps.fluxdl.data.filterQueueActionsToExecute
import com.deividpapps.fluxdl.data.mergeTorrentQueueState
import com.deividpapps.fluxdl.data.mergeUploadedAccumulator
import com.deividpapps.fluxdl.data.queueResumeBackoffMs
import com.deividpapps.fluxdl.data.TorrentUploadedState
import com.deividpapps.fluxdl.data.decodeSeedStopped
import com.deividpapps.fluxdl.data.decodeUploadedAccumulator
import com.deividpapps.fluxdl.data.encodeSeedStopped
import com.deividpapps.fluxdl.data.encodeUploadedAccumulator
import com.deividpapps.fluxdl.data.updateUploadedAccumulator
import com.deividpapps.fluxdl.data.formatSeedRatioCapX100
import com.deividpapps.fluxdl.data.parseSeedRatioCapX100
import com.deividpapps.fluxdl.data.seedCapReason
import com.deividpapps.fluxdl.data.torrentAddEntersQueue
import com.deividpapps.fluxdl.data.torrentQueueDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentQueuePolicyTest {

    private fun item(
        id: Long,
        status: String,
        progress: Long = 1000L,
        uploaded: Long = 0L,
        seedingSeconds: Long = 0L
    ) = TorrentQueueItem(
        id = id,
        infoHash = id.toString().padStart(40, 'a'),
        status = status,
        progressBytes = progress,
        uploadedBytes = uploaded,
        seedingSeconds = seedingSeconds
    )

    private fun decide(
        items: List<TorrentQueueItem>,
        maxActive: Int = 0,
        seedEnabled: Boolean = true,
        ratioCap: Int = 0,
        timeCap: Int = 0,
        queueHeld: Set<String> = emptySet(),
        seedStopped: Map<String, TorrentWaitReason> = emptyMap(),
        seedExempt: Set<String> = emptySet(),
        automationHeld: Set<String> = emptySet()
    ) = torrentQueueDecision(
        items, maxActive, seedEnabled, ratioCap, timeCap,
        queueHeld, seedStopped, seedExempt, automationHeld
    )

    @Test
    fun seedRatioCapPausesWithReason() {
        val seeding = item(1, "SEEDING", progress = 1000, uploaded = 1500)
        val decision = decide(listOf(seeding), ratioCap = 150)
        assertEquals(listOf(1L), decision.pauseIds)
        assertEquals(
            TorrentWaitReason.SEED_RATIO, decision.waits["torrent:1"]
        )
        // Abaixo do teto não pausa; progresso 0 = razão desconhecida.
        assertTrue(
            decide(listOf(seeding), ratioCap = 151).pauseIds.isEmpty()
        )
        assertNull(
            seedCapReason(
                item(2, "SEEDING", progress = 0, uploaded = 9999),
                ratioCapX100 = 100, timeCapMinutes = 0
            )
        )
    }

    @Test
    fun seedTimeCapPausesWithReason() {
        val seeding = item(1, "SEEDING", seedingSeconds = 3600)
        val decision = decide(listOf(seeding), timeCap = 60)
        assertEquals(listOf(1L), decision.pauseIds)
        assertEquals(
            TorrentWaitReason.SEED_TIME, decision.waits["torrent:1"]
        )
        assertTrue(
            decide(
                listOf(item(1, "SEEDING", seedingSeconds = 3599)),
                timeCap = 60
            ).pauseIds.isEmpty()
        )
    }

    @Test
    fun seedCapRespectsExemptionAndSeedOff() {
        val seeding = item(1, "SEEDING", progress = 100, uploaded = 500)
        // Retomado à mão: isenção vence o teto.
        assertTrue(
            decide(
                listOf(seeding), ratioCap = 100,
                seedExempt = setOf(seeding.stateKey)
            ).pauseIds.isEmpty()
        )
        // Seed desligado: quem pausa é o motor, não o teto.
        assertTrue(
            decide(
                listOf(seeding), ratioCap = 100, seedEnabled = false
            ).pauseIds.isEmpty()
        )
        // Baixando nunca pausa por teto de seed.
        assertTrue(
            decide(
                listOf(item(1, "LIVE", progress = 100, uploaded = 500)),
                ratioCap = 100
            ).pauseIds.isEmpty()
        )
    }

    @Test
    fun seedStoppedReasonPersistsAndPrunes() {
        val finished = item(1, "FINISHED", progress = 100, uploaded = 500)
        val stopped = mapOf(
            finished.stateKey to TorrentWaitReason.SEED_RATIO
        )
        val decision = decide(listOf(finished), seedStopped = stopped)
        assertEquals(
            TorrentWaitReason.SEED_RATIO, decision.waits["torrent:1"]
        )
        // Excluído: poda. Semeando de novo: motivo limpa.
        assertTrue(
            decide(emptyList(), seedStopped = stopped).seedStopped.isEmpty()
        )
        val resumed = item(1, "SEEDING", progress = 100, uploaded = 500)
        assertTrue(
            decide(
                listOf(resumed), seedStopped = stopped,
                seedExempt = setOf(resumed.stateKey)
            ).seedStopped.isEmpty()
        )
        // Codificação ida e volta, lixo fora.
        val encoded = encodeSeedStopped(stopped)
        assertEquals(stopped, decodeSeedStopped(encoded + "lixo"))
    }

    @Test
    fun queuePromotesOldestWhenSlotFrees() {
        val active = item(1, "LIVE")
        val waiting1 = item(2, "PAUSED")
        val waiting2 = item(3, "PAUSED")
        val held = setOf(waiting1.stateKey, waiting2.stateKey)
        // Teto 1 ocupado: ninguém promove, motivo visível.
        val full = decide(
            listOf(active, waiting1, waiting2),
            maxActive = 1, queueHeld = held
        )
        assertTrue(full.resumeIds.isEmpty())
        assertEquals(TorrentWaitReason.QUEUE, full.waits["torrent:2"])
        // Ativo conclui (semeando não ocupa vaga): promove o antigo.
        val seeding = item(1, "SEEDING")
        val freed = decide(
            listOf(seeding, waiting1, waiting2),
            maxActive = 1, queueHeld = held
        )
        assertEquals(listOf(2L), freed.resumeIds)
        // Promovido continua na fila até o snapshot confirmar LIVE:
        // falha/morte do processo não perde a espera.
        assertEquals(held, freed.queueHeld)
        // Pausar o ativo também libera.
        val paused = decide(
            listOf(item(1, "PAUSED"), waiting1),
            maxActive = 1, queueHeld = setOf(waiting1.stateKey)
        )
        assertEquals(listOf(2L), paused.resumeIds)
    }

    @Test
    fun queueNeverFightsAutomationOrManual() {
        val waiting = item(2, "PAUSED")
        // Automação segura: promoção não fura a janela.
        val blocked = decide(
            listOf(waiting), maxActive = 2,
            queueHeld = setOf(waiting.stateKey),
            automationHeld = setOf("torrent:2")
        )
        assertTrue(blocked.resumeIds.isEmpty())
        assertEquals(setOf(waiting.stateKey), blocked.queueHeld)
        // Retomado à mão (LIVE): espera poda, sem pausar de volta
        // mesmo acima do teto.
        val manual = decide(
            listOf(item(1, "LIVE"), item(2, "LIVE")),
            maxActive = 1, queueHeld = setOf(waiting.stateKey)
        )
        assertTrue(manual.pauseIds.isEmpty())
        assertTrue(manual.queueHeld.isEmpty())
        // Sem teto: fila drena (sai só quando confirmar LIVE).
        val noCap = decide(
            listOf(waiting), maxActive = 0,
            queueHeld = setOf(waiting.stateKey)
        )
        assertEquals(listOf(2L), noCap.resumeIds)
        assertEquals(setOf(waiting.stateKey), noCap.queueHeld)
    }

    @Test
    fun addEntersQueueOnlyWhenFull() {
        val items = listOf(item(1, "LIVE"), item(2, "SEEDING"))
        assertTrue(torrentAddEntersQueue(items, 1, false, false))
        assertFalse(torrentAddEntersQueue(items, 2, false, false))
        assertFalse(torrentAddEntersQueue(items, 0, false, false))
        // Pausado à mão/automação: espera já tem dono.
        assertFalse(torrentAddEntersQueue(items, 1, true, false))
        assertFalse(torrentAddEntersQueue(items, 1, false, true))
    }

    @Test
    fun promotionFailureKeepsQueueAndRetries() {
        val waiting = item(2, "PAUSED")
        val held = setOf(waiting.stateKey)
        // Promoção decidida e persistida, resume FALHA (ou processo
        // morre antes de executar): próximo ciclo, mesmo snapshot,
        // espera e motivo intactos e promoção tentada de novo.
        val first = decide(
            listOf(waiting), maxActive = 1, queueHeld = held
        )
        assertEquals(listOf(2L), first.resumeIds)
        assertEquals(held, first.queueHeld)
        val retry = decide(
            listOf(waiting), maxActive = 1, queueHeld = first.queueHeld
        )
        assertEquals(listOf(2L), retry.resumeIds)
        assertEquals(held, retry.queueHeld)
        assertEquals(TorrentWaitReason.QUEUE, retry.waits["torrent:2"])
        // Resume confirmado (LIVE): espera poda, sem re-promover.
        val confirmed = decide(
            listOf(item(2, "LIVE")), maxActive = 1,
            queueHeld = retry.queueHeld
        )
        assertTrue(confirmed.resumeIds.isEmpty())
        assertTrue(confirmed.queueHeld.isEmpty())
    }

    @Test
    fun uploadedAccumulatesAcrossEpisodes() {
        val seeding = item(1, "SEEDING", progress = 1000, uploaded = 500)
        var result = updateUploadedAccumulator(emptyMap(), listOf(seeding))
        assertEquals(500L, result.accumulatedById[1L])
        // Mesmo episódio subindo: delta.
        result = updateUploadedAccumulator(
            result.states,
            listOf(item(1, "SEEDING", progress = 1000, uploaded = 800))
        )
        assertEquals(800L, result.accumulatedById[1L])
        // Pausa: episódio termina, acumulado persiste (encode/decode).
        result = updateUploadedAccumulator(
            result.states,
            listOf(item(1, "FINISHED", progress = 1000, uploaded = 800))
        )
        assertTrue(result.episodeEnded)
        val restored = decodeUploadedAccumulator(
            encodeUploadedAccumulator(result.states) + "lixo"
        )
        assertEquals(result.states, restored)
        // Reabertura/retomada: contador cru zerou e já enviou 300
        // no episódio novo — soma ao acumulado, não substitui.
        result = updateUploadedAccumulator(
            restored,
            listOf(item(1, "SEEDING", progress = 1000, uploaded = 300))
        )
        assertEquals(1100L, result.accumulatedById[1L])
        // Teto enxerga o acumulado: 1100/1000 >= 1,00 pausa mesmo
        // com o episódio cru em 300.
        val decision = decide(
            listOf(
                item(
                    1, "SEEDING", progress = 1000,
                    uploaded = result.accumulatedById.getValue(1L)
                )
            ),
            ratioCap = 100
        )
        assertEquals(listOf(1L), decision.pauseIds)
        // Órfão poda; lixo não entra.
        val pruned = updateUploadedAccumulator(result.states, emptyList())
        assertTrue(pruned.states.isEmpty())
        assertTrue(
            decodeUploadedAccumulator(setOf("1:xyz:2:3")).isEmpty()
        )
    }

    @Test
    fun orphanExemptionPrunes() {
        val alive = item(1, "SEEDING")
        val ghost = item(99, "SEEDING")
        val decision = decide(
            listOf(alive),
            seedExempt = setOf(alive.stateKey, ghost.stateKey)
        )
        assertEquals(setOf(alive.stateKey), decision.seedExempt)
    }

    @Test
    fun mergeByDeltaPreservesConcurrentWrites() {
        val waiting = item(2, "PAUSED")
        val newKey = item(7, "PAUSED").stateKey
        val base = TorrentQueuePersistedState(
            queueHeld = setOf(waiting.stateKey),
            seedStopped = emptyMap(),
            seedExempt = emptySet()
        )
        val decision = decide(
            listOf(waiting), maxActive = 1,
            queueHeld = base.queueHeld
        )
        // Add concorrente entrou na fila durante o ciclo: o merge
        // não apaga a chave nova (sobrescrever perderia o torrent
        // pausado sem motivo/promoção).
        val afterAdd = base.copy(
            queueHeld = base.queueHeld + newKey
        )
        assertEquals(
            setOf(waiting.stateKey, newKey),
            mergeTorrentQueueState(base, decision, afterAdd).queueHeld
        )
        // PauseAll/manual limpou a fila durante o ciclo: a decisão
        // que manteve a chave não a ressuscita.
        val afterPauseAll = base.copy(queueHeld = emptySet())
        assertTrue(
            mergeTorrentQueueState(base, decision, afterPauseAll)
                .queueHeld.isEmpty()
        )
        // Poda da decisão continua valendo sobre o atual.
        val pruned = decide(
            listOf(item(2, "LIVE")), maxActive = 1,
            queueHeld = base.queueHeld
        )
        assertEquals(
            setOf(newKey),
            mergeTorrentQueueState(base, pruned, afterAdd).queueHeld
        )
    }

    @Test
    fun mergeByDeltaExemptAndSeedStopped() {
        val seeding = item(1, "SEEDING", progress = 100, uploaded = 500)
        // commitCaps limpou a isenção durante o ciclo: decisão que
        // a manteve não ressuscita.
        val baseExempt = TorrentQueuePersistedState(
            emptySet(), emptyMap(), setOf(seeding.stateKey)
        )
        val keepExempt = decide(
            listOf(seeding), ratioCap = 100,
            seedExempt = baseExempt.seedExempt
        )
        assertTrue(
            mergeTorrentQueueState(
                baseExempt, keepExempt,
                baseExempt.copy(seedExempt = emptySet())
            ).seedExempt.isEmpty()
        )
        // Retomada manual criou isenção durante o ciclo: preserva.
        val baseNone = TorrentQueuePersistedState(
            emptySet(), emptyMap(), emptySet()
        )
        val noExempt = decide(listOf(seeding))
        assertEquals(
            setOf(seeding.stateKey),
            mergeTorrentQueueState(
                baseNone, noExempt,
                baseNone.copy(seedExempt = setOf(seeding.stateKey))
            ).seedExempt
        )
        // Seed parado mantido pela decisão mas removido à mão
        // durante o ciclo: não ressuscita.
        val finished = item(1, "FINISHED", progress = 100, uploaded = 500)
        val stopped = mapOf(
            finished.stateKey to TorrentWaitReason.SEED_RATIO
        )
        val baseStopped = TorrentQueuePersistedState(
            emptySet(), stopped, emptySet()
        )
        val keepStopped = decide(
            listOf(finished), seedStopped = stopped
        )
        assertTrue(
            mergeTorrentQueueState(
                baseStopped, keepStopped,
                baseStopped.copy(seedStopped = emptyMap())
            ).seedStopped.isEmpty()
        )
        // Parada NOVA do teto entra mesmo com escrita concorrente
        // em outra chave.
        val newStop = decide(listOf(seeding), ratioCap = 100)
        val mergedStop = mergeTorrentQueueState(
            baseNone, newStop,
            baseNone.copy(seedExempt = setOf(item(9, "SEEDING").stateKey))
        )
        assertEquals(
            TorrentWaitReason.SEED_RATIO,
            mergedStop.seedStopped[seeding.stateKey]
        )
        // Motivo mudado pela decisão sobre chave removida à mão:
        // não ressuscita com o motivo novo.
        val changedReason = TorrentQueueDecision(
            pauseIds = emptyList(), resumeIds = emptyList(),
            queueHeld = emptySet(),
            seedExempt = emptySet(),
            seedStopped = mapOf(
                finished.stateKey to TorrentWaitReason.SEED_TIME
            ),
            waits = emptyMap()
        )
        assertTrue(
            mergeTorrentQueueState(
                baseStopped, changedReason,
                baseStopped.copy(seedStopped = emptyMap())
            ).seedStopped.isEmpty()
        )
    }

    @Test
    fun mergeUploadedAccumulatorRespectsConcurrentDelete() {
        val key = item(1, "SEEDING").stateKey
        val other = item(2, "SEEDING").stateKey
        val base = mapOf(key to TorrentUploadedState(100, 100))
        val next = mapOf(key to TorrentUploadedState(150, 150))
        // Exclusão concorrente tirou a chave: ciclo não ressuscita.
        assertTrue(
            mergeUploadedAccumulator(base, next, emptyMap()).isEmpty()
        )
        // Chave nova do concorrente preservada junto da atualização.
        val merged = mergeUploadedAccumulator(
            base, next,
            mapOf(
                key to TorrentUploadedState(100, 100),
                other to TorrentUploadedState(5, 5)
            )
        )
        assertEquals(150L, merged.getValue(key).accumulatedBytes)
        assertEquals(5L, merged.getValue(other).accumulatedBytes)
    }

    @Test
    fun actionsRecheckedBeforeExecute() {
        val waiting = item(2, "PAUSED")
        val seeding = item(1, "SEEDING", progress = 100, uploaded = 500)
        val items = listOf(seeding, waiting)
        val held = TorrentQueuePersistedState(
            queueHeld = setOf(waiting.stateKey),
            seedStopped = mapOf(
                seeding.stateKey to TorrentWaitReason.SEED_RATIO
            ),
            seedExempt = emptySet()
        )
        // Mundo igual: executa os dois.
        val ok = filterQueueActionsToExecute(
            items, listOf(1L), listOf(2L), held, capsChanged = false
        )
        assertEquals(listOf(1L), ok.pauseIds)
        assertEquals(listOf(2L), ok.resumeIds)
        // PauseAll/manual tirou da fila durante o ciclo: resume
        // decidido antes NÃO executa.
        val cleared = filterQueueActionsToExecute(
            items, listOf(1L), listOf(2L),
            held.copy(queueHeld = emptySet()), capsChanged = false
        )
        assertTrue(cleared.resumeIds.isEmpty())
        // Isenção nasceu (retomada manual): pause não executa.
        val exempt = filterQueueActionsToExecute(
            items, listOf(1L), listOf(2L),
            held.copy(seedExempt = setOf(seeding.stateKey)),
            capsChanged = false
        )
        assertTrue(exempt.pauseIds.isEmpty())
        // Teto mudou durante o ciclo: nada executa, próximo ciclo
        // redecide com o teto novo.
        val caps = filterQueueActionsToExecute(
            items, listOf(1L), listOf(2L), held, capsChanged = true
        )
        assertTrue(caps.pauseIds.isEmpty())
        assertTrue(caps.resumeIds.isEmpty())
        // Automação passou a segurar: promoção não fura.
        val automation = filterQueueActionsToExecute(
            items, listOf(1L), listOf(2L), held,
            capsChanged = false,
            automationHeldKeys = setOf("torrent:2")
        )
        assertTrue(automation.resumeIds.isEmpty())
    }

    @Test
    fun queueResumeBackoffGrowsAndCaps() {
        assertEquals(0L, queueResumeBackoffMs(0))
        assertEquals(2_000L, queueResumeBackoffMs(1))
        assertEquals(4_000L, queueResumeBackoffMs(2))
        assertEquals(8_000L, queueResumeBackoffMs(3))
        assertEquals(60_000L, queueResumeBackoffMs(6))
        assertEquals(60_000L, queueResumeBackoffMs(100))
    }

    @Test
    fun ratioCapParsing() {
        assertEquals(0, parseSeedRatioCapX100(""))
        assertEquals(0, parseSeedRatioCapX100("0"))
        assertEquals(150, parseSeedRatioCapX100("1,5"))
        assertEquals(150, parseSeedRatioCapX100("1.50"))
        assertEquals(200, parseSeedRatioCapX100("2"))
        assertEquals(50, parseSeedRatioCapX100("0,5"))
        assertNull(parseSeedRatioCapX100("abc"))
        assertNull(parseSeedRatioCapX100("1,234"))
        assertNull(parseSeedRatioCapX100("-1"))
        assertEquals("0", formatSeedRatioCapX100(0))
        // Separador segue o locale: vírgula pt-BR, ponto inglês.
        assertEquals("1,50", formatSeedRatioCapX100(150, ','))
        assertEquals("1.50", formatSeedRatioCapX100(150, '.'))
        assertEquals("2", formatSeedRatioCapX100(200))
    }
}
