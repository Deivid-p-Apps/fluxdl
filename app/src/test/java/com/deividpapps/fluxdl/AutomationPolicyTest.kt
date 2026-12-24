package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.AutomationBlock
import com.deividpapps.fluxdl.data.AutomationConditions
import com.deividpapps.fluxdl.data.AutomationRules
import com.deividpapps.fluxdl.data.ItemAutomationMode
import com.deividpapps.fluxdl.data.WidgetItemState
import com.deividpapps.fluxdl.data.automationBlock
import com.deividpapps.fluxdl.data.automationPausable
import com.deividpapps.fluxdl.data.automationRelevant
import com.deividpapps.fluxdl.data.capTombstones
import com.deividpapps.fluxdl.data.clearedDuringKeys
import com.deividpapps.fluxdl.data.pruneOrphanHeld
import com.deividpapps.fluxdl.data.segmentGateShouldPause
import com.deividpapps.fluxdl.data.shouldForceEvaluateOnSnapshot
import com.deividpapps.fluxdl.data.widgetAuthoritative
import com.deividpapps.fluxdl.data.widgetUpdateBraked
import com.deividpapps.fluxdl.data.blockAfterAnytime
import com.deividpapps.fluxdl.data.changedSettingsKeys
import com.deividpapps.fluxdl.data.decodeAutomationModes
import com.deividpapps.fluxdl.data.encodeAutomationModes
import com.deividpapps.fluxdl.data.formatMinuteOfDay
import com.deividpapps.fluxdl.data.isMinuteInWindow
import com.deividpapps.fluxdl.data.mergeHeldKeys
import com.deividpapps.fluxdl.data.minutesUntilWindowBoundary
import com.deividpapps.fluxdl.data.minutesUntilWindowStart
import com.deividpapps.fluxdl.data.pauseAllKeys
import com.deividpapps.fluxdl.data.resumeAllKeys
import com.deividpapps.fluxdl.data.sanitizeSettings
import com.deividpapps.fluxdl.data.shouldAutoResume
import com.deividpapps.fluxdl.data.widgetDisplaySummary
import com.deividpapps.fluxdl.data.widgetSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationPolicyTest {

    @Test
    fun windowSameDay() {
        // 00h-06h: dentro de madrugada, fora de manhã; fim exclusivo.
        assertTrue(isMinuteInWindow(0, 0, 360))
        assertTrue(isMinuteInWindow(359, 0, 360))
        assertFalse(isMinuteInWindow(360, 0, 360))
        assertFalse(isMinuteInWindow(720, 0, 360))
    }

    @Test
    fun windowCrossesMidnight() {
        // 22h-06h: noite e madrugada dentro, dia fora.
        assertTrue(isMinuteInWindow(22 * 60, 22 * 60, 6 * 60))
        assertTrue(isMinuteInWindow(23 * 60 + 59, 22 * 60, 6 * 60))
        assertTrue(isMinuteInWindow(0, 22 * 60, 6 * 60))
        assertTrue(isMinuteInWindow(5 * 60 + 59, 22 * 60, 6 * 60))
        assertFalse(isMinuteInWindow(6 * 60, 22 * 60, 6 * 60))
        assertFalse(isMinuteInWindow(12 * 60, 22 * 60, 6 * 60))
        assertFalse(isMinuteInWindow(21 * 60 + 59, 22 * 60, 6 * 60))
    }

    @Test
    fun windowEqualIsAllDayAndWrapsInput() {
        assertTrue(isMinuteInWindow(0, 600, 600))
        assertTrue(isMinuteInWindow(1439, 600, 600))
        // Entrada fora da faixa é normalizada (fuso/relógio estranho).
        assertTrue(isMinuteInWindow(1440, 0, 360))
        assertTrue(isMinuteInWindow(-1, 22 * 60, 6 * 60))
    }

    @Test
    fun minutesUntilStartAndBoundary() {
        assertEquals(0, minutesUntilWindowStart(60, 0, 360))
        assertEquals(60, minutesUntilWindowStart(23 * 60, 0, 360))
        assertEquals(600, minutesUntilWindowStart(12 * 60, 22 * 60, 6 * 60))
        // Dentro: até fechar. Fora: até abrir. 24h: sem borda.
        assertEquals(300, minutesUntilWindowBoundary(60, 0, 360))
        assertEquals(60, minutesUntilWindowBoundary(23 * 60, 0, 360))
        assertEquals(120, minutesUntilWindowBoundary(4 * 60, 22 * 60, 6 * 60))
        assertNull(minutesUntilWindowBoundary(60, 600, 600))
    }

    private fun rules(
        window: Boolean = true,
        battery: Boolean = true,
        wifi: Boolean = true
    ) = AutomationRules(
        windowEnabled = window,
        windowStartMinute = 0,
        windowEndMinute = 360,
        batteryGuardEnabled = battery,
        batteryThresholdPercent = 20,
        wifiOnly = wifi
    )

    private fun conditions(
        minute: Int = 60,
        wifi: Boolean = true,
        battery: Int? = 90,
        charging: Boolean = false
    ) = AutomationConditions(minute, wifi, battery, charging)

    @Test
    fun blockPriorityWindowWifiBattery() {
        val allBad = conditions(minute = 720, wifi = false, battery = 10)
        assertEquals(
            AutomationBlock.WINDOW,
            automationBlock(ItemAutomationMode.DEFAULT, rules(), allBad)
        )
        assertEquals(
            AutomationBlock.WIFI,
            automationBlock(
                ItemAutomationMode.DEFAULT, rules(),
                conditions(wifi = false, battery = 10)
            )
        )
        assertEquals(
            AutomationBlock.BATTERY,
            automationBlock(
                ItemAutomationMode.DEFAULT, rules(),
                conditions(battery = 20)
            )
        )
        assertNull(
            automationBlock(
                ItemAutomationMode.DEFAULT, rules(), conditions()
            )
        )
    }

    @Test
    fun batteryChargingResumesAndUnknownNeverBlocks() {
        assertNull(
            automationBlock(
                ItemAutomationMode.DEFAULT, rules(),
                conditions(battery = 5, charging = true)
            )
        )
        assertNull(
            automationBlock(
                ItemAutomationMode.DEFAULT, rules(),
                conditions(battery = null)
            )
        )
        assertNull(
            automationBlock(
                ItemAutomationMode.DEFAULT, rules(),
                conditions(battery = 21)
            )
        )
    }

    @Test
    fun modesScheduledAnytimeAndTorrentWifi() {
        val noon = conditions(minute = 720, battery = 10)
        // SCHEDULED segura mesmo com janela global desligada.
        assertEquals(
            AutomationBlock.WINDOW,
            automationBlock(
                ItemAutomationMode.SCHEDULED,
                rules(window = false, battery = false, wifi = false),
                noon
            )
        )
        // ANYTIME ignora janela e bateria, mas não o somente Wi-Fi.
        assertNull(
            automationBlock(
                ItemAutomationMode.ANYTIME,
                rules(wifi = false), noon
            )
        )
        assertEquals(
            AutomationBlock.WIFI,
            automationBlock(
                ItemAutomationMode.ANYTIME, rules(),
                conditions(minute = 720, wifi = false, battery = 10)
            )
        )
        // Torrent não segue somente Wi-Fi, mas segue a janela.
        assertNull(
            automationBlock(
                ItemAutomationMode.DEFAULT,
                rules(window = false, battery = false),
                conditions(wifi = false),
                isTorrent = true
            )
        )
        assertEquals(
            AutomationBlock.WINDOW,
            automationBlock(
                ItemAutomationMode.DEFAULT, rules(), noon,
                isTorrent = true
            )
        )
    }

    @Test
    fun modesEncodeDecodeSanitizes() {
        val modes = mapOf(
            "http:abc" to ItemAutomationMode.SCHEDULED,
            "torrent:42" to ItemAutomationMode.ANYTIME,
            "hls:hls-1" to ItemAutomationMode.DEFAULT,
            "http:com espaço" to ItemAutomationMode.SCHEDULED,
            "https://exemplo/token" to ItemAutomationMode.ANYTIME
        )
        val encoded = encodeAutomationModes(modes)
        assertEquals(
            mapOf(
                "http:abc" to ItemAutomationMode.SCHEDULED,
                "torrent:42" to ItemAutomationMode.ANYTIME
            ),
            decodeAutomationModes(encoded)
        )
        assertEquals(
            emptyMap<String, ItemAutomationMode>(),
            decodeAutomationModes("lixo;http:x=INVENTADO;=SCHEDULED")
        )
    }

    @Test
    fun settingsSanitizeAndDiffAutomation() {
        val dirty = AppSettings(
            automationStartMinute = 1500,
            automationEndMinute = -30,
            batteryThresholdPercent = 500,
            automationModes = "http:abc=SCHEDULED;lixo",
            automationHeldKeys = setOf("http:abc", "invalida")
        )
        val clean = sanitizeSettings(dirty)
        assertEquals(60, clean.automationStartMinute)
        assertEquals(1410, clean.automationEndMinute)
        assertEquals(80, clean.batteryThresholdPercent)
        assertEquals("http:abc=SCHEDULED", clean.automationModes)
        assertEquals(setOf("http:abc"), clean.automationHeldKeys)
        assertEquals(
            listOf("automationEnabled", "batteryThresholdPercent"),
            changedSettingsKeys(
                AppSettings(),
                AppSettings(
                    automationEnabled = true,
                    batteryThresholdPercent = 30
                )
            )
        )
    }

    @Test
    fun formatMinute() {
        assertEquals("00:00", formatMinuteOfDay(0))
        assertEquals("06:05", formatMinuteOfDay(365))
        assertEquals("23:59", formatMinuteOfDay(1439))
    }

    @Test
    fun widgetSummaryAggregatesWithoutNames() {
        val items = listOf(
            WidgetItemState("http:1", "DOWNLOADING", 1000),
            WidgetItemState("torrent:2", "SEEDING", 500, uploadBps = 700),
            WidgetItemState("http:8", "VERIFYING", 0),
            WidgetItemState("http:3", "QUEUED", 0),
            WidgetItemState("http:4", "PAUSED", 0, held = true),
            WidgetItemState("hls:5", "PAUSED", 0),
            WidgetItemState("http:6", "COMPLETED", 9999),
            WidgetItemState("http:7", "FAILED", 9999)
        )
        val summary = widgetSummary(items)
        assertEquals(3, summary.activeCount)
        assertEquals(1, summary.queuedCount)
        assertEquals(1, summary.waitingCount)
        assertEquals(1, summary.pausedCount)
        // Download e upload separados: upload não infla o download.
        assertEquals(1500L, summary.totalSpeedBps)
        assertEquals(700L, summary.totalUploadBps)
        assertTrue(summary.canPauseAll)
        assertTrue(summary.canResumeAll)
        // VERIFYING fora do pausar tudo (conferência local).
        assertEquals(
            listOf("http:1", "torrent:2", "http:3"),
            pauseAllKeys(items)
        )
        // Retomar tudo não fura a automação: segurado fica esperando.
        assertEquals(listOf("hls:5"), resumeAllKeys(items))
    }

    @Test
    fun widgetSummaryIdle() {
        val summary = widgetSummary(emptyList())
        assertEquals(0, summary.activeCount)
        assertFalse(summary.canPauseAll)
        assertFalse(summary.canResumeAll)
        val onlyWaiting = widgetSummary(
            listOf(WidgetItemState("http:1", "PAUSED", 0, held = true))
        )
        assertEquals(1, onlyWaiting.waitingCount)
        assertFalse(onlyWaiting.canResumeAll)
    }

    @Test
    fun widgetTorrentWaitIsNotResumablePaused() {
        // Fila de simultâneos (PAUSED) e seed parado pelo teto
        // (FINISHED): espera, não pausa do usuário — canResumeAll/
        // pausedCount não contam, retomar tudo não fura.
        val items = listOf(
            WidgetItemState(
                "torrent:1", "PAUSED", 0, torrentWait = true
            ),
            WidgetItemState(
                "torrent:2", "FINISHED", 0, torrentWait = true
            )
        )
        val summary = widgetSummary(items)
        assertEquals(2, summary.waitingCount)
        assertEquals(0, summary.pausedCount)
        assertFalse(summary.canResumeAll)
        assertTrue(resumeAllKeys(items).isEmpty())
        // Pausado manual ao lado continua retomável sozinho.
        val mixed = items + WidgetItemState("http:3", "PAUSED", 0)
        assertEquals(listOf("http:3"), resumeAllKeys(mixed))
        assertEquals(1, widgetSummary(mixed).pausedCount)
        assertTrue(widgetSummary(mixed).canResumeAll)
    }

    @Test
    fun resumeNowAnytimeStillRespectsWifiOnly() {
        // "Baixar agora"/ANYTIME ignora janela e bateria, nunca Wi-Fi.
        assertEquals(
            AutomationBlock.WIFI,
            blockAfterAnytime(
                rules(),
                conditions(minute = 720, wifi = false, battery = 5)
            )
        )
        assertNull(
            blockAfterAnytime(
                rules(),
                conditions(minute = 720, wifi = true, battery = 5)
            )
        )
        // Torrent não segue somente Wi-Fi nem no ANYTIME.
        assertNull(
            blockAfterAnytime(
                rules(),
                conditions(minute = 720, wifi = false, battery = 5),
                isTorrent = true
            )
        )
    }

    @Test
    fun resumeAllSkipsBlockedManualPaused() {
        val items = listOf(
            WidgetItemState("http:1", "PAUSED", 0),
            WidgetItemState(
                "http:2", "PAUSED", 0, block = AutomationBlock.WIFI
            ),
            WidgetItemState(
                "http:3", "PAUSED", 0, held = true,
                block = AutomationBlock.WINDOW
            )
        )
        // Só quem pode baixar agora; bloqueado segue pausado manual
        // (não vira espera automática por este caminho).
        assertEquals(listOf("http:1"), resumeAllKeys(items))
        assertTrue(widgetSummary(items).canResumeAll)
        assertFalse(
            widgetSummary(items.drop(1)).canResumeAll
        )
    }

    @Test
    fun mergeHeldKeysManualClearWinsRace() {
        // Avaliação leu {a,b}, calculou {a,b,c}; no meio o usuário
        // pausou b à mão (current={a}) e limpou b. Merge não
        // ressuscita b, mas mantém a adição c da avaliação.
        assertEquals(
            setOf("a", "c"),
            mergeHeldKeys(
                base = setOf("a", "b"),
                computed = setOf("a", "b", "c"),
                current = setOf("a"),
                clearedDuring = setOf("b")
            )
        )
        // Exclusão durante a avaliação de item que ela acabou de
        // segurar com snapshot atrasado: clearedDuring exclui.
        assertEquals(
            setOf("a"),
            mergeHeldKeys(
                base = setOf("a"),
                computed = setOf("a", "novo"),
                current = setOf("a"),
                clearedDuring = setOf("novo")
            )
        )
        // Remoção da própria avaliação (liberou) vale sobre current.
        assertEquals(
            setOf("b"),
            mergeHeldKeys(
                base = setOf("a", "b"),
                computed = setOf("b"),
                current = setOf("a", "b"),
                clearedDuring = emptySet()
            )
        )
        // Espera marcada por gate concorrente (current maior) fica.
        assertEquals(
            setOf("a", "gate"),
            mergeHeldKeys(
                base = setOf("a"),
                computed = setOf("a"),
                current = setOf("a", "gate"),
                clearedDuring = emptySet()
            )
        )
    }

    @Test
    fun bootGateHeldOrBlockedNeverAutoResumes() {
        // Segurado ou bloqueado: nunca retoma no boot/início.
        assertFalse(
            shouldAutoResume(
                "PAUSED", held = true, block = null,
                includePaused = true, autoResume = true
            )
        )
        assertFalse(
            shouldAutoResume(
                "QUEUED", held = false, block = AutomationBlock.WINDOW,
                includePaused = true, autoResume = true
            )
        )
        assertFalse(
            shouldAutoResume(
                "FAILED", held = false, block = AutomationBlock.WIFI,
                includePaused = true, autoResume = true
            )
        )
        // Livre: regra antiga vale, sob autoResume.
        assertTrue(
            shouldAutoResume(
                "QUEUED", held = false, block = null,
                includePaused = false, autoResume = true
            )
        )
        assertTrue(
            shouldAutoResume(
                "PAUSED", held = false, block = null,
                includePaused = true, autoResume = true
            )
        )
        assertFalse(
            shouldAutoResume(
                "PAUSED", held = false, block = null,
                includePaused = false, autoResume = true
            )
        )
        assertFalse(
            shouldAutoResume(
                "QUEUED", held = false, block = null,
                includePaused = true, autoResume = false
            )
        )
    }

    @Test
    fun widgetPostDeathShowsPersistedSummary() {
        val persisted = widgetSummary(
            listOf(
                WidgetItemState("http:1", "PAUSED", 0, held = true),
                WidgetItemState("http:2", "PAUSED", 0)
            )
        )
        val emptyFresh = widgetSummary(emptyList())
        // Processo recém-nascido, snapshots vazios: último resumo
        // real, velocidade desconhecida — nunca 0/Parado mentindo.
        val (shown, speedKnown) = widgetDisplaySummary(
            emptyFresh, freshAuthoritative = false, persisted
        )
        assertEquals(1, shown.waitingCount)
        assertEquals(1, shown.pausedCount)
        assertFalse(speedKnown)
        // Motores subiram e listaram vazio: aí sim é zero de verdade.
        val (shownEmpty, knownEmpty) = widgetDisplaySummary(
            emptyFresh, freshAuthoritative = true, persisted
        )
        assertEquals(0, shownEmpty.pausedCount)
        assertTrue(knownEmpty)
        // Fresco com itens vence o persistido mesmo sem autoridade.
        val (shownFresh, _) = widgetDisplaySummary(
            persisted, freshAuthoritative = false, emptyFresh
        )
        assertEquals(1, shownFresh.waitingCount)
    }

    @Test
    fun relevanceOnlyWithRuleOrWaiting() {
        assertFalse(
            automationRelevant(
                windowEnabled = false, batteryGuardEnabled = false,
                wifiOnly = false, heldKeys = emptySet(),
                modes = emptyMap()
            )
        )
        assertTrue(
            automationRelevant(
                windowEnabled = false, batteryGuardEnabled = false,
                wifiOnly = true, heldKeys = emptySet(),
                modes = emptyMap()
            )
        )
        assertTrue(
            automationRelevant(
                windowEnabled = false, batteryGuardEnabled = false,
                wifiOnly = false, heldKeys = setOf("http:1"),
                modes = emptyMap()
            )
        )
        assertTrue(
            automationRelevant(
                windowEnabled = false, batteryGuardEnabled = false,
                wifiOnly = false, heldKeys = emptySet(),
                modes = mapOf(
                    "http:1" to ItemAutomationMode.SCHEDULED
                )
            )
        )
        assertFalse(
            automationRelevant(
                windowEnabled = false, batteryGuardEnabled = false,
                wifiOnly = false, heldKeys = emptySet(),
                modes = mapOf(
                    "http:1" to ItemAutomationMode.ANYTIME
                )
            )
        )
    }

    @Test
    fun manualPauseThenManualResumeOutsideWindowKeepsHeld() {
        // Cenário do bloqueio A: item esperando → pausa manual
        // (tombstone geração 1, held sai) → retomada manual fora
        // da janela → avaliação (início geração 1) pausa e segura
        // de novo. A limpeza ANTERIOR ao início não pode apagar a
        // espera recriada no merge.
        val cleared = mapOf("http:1" to 1L)
        val during = clearedDuringKeys(cleared, evaluateStartGeneration = 1L)
        assertTrue(during.isEmpty())
        val merged = mergeHeldKeys(
            base = emptySet(),
            computed = setOf("http:1"),
            current = emptySet(),
            clearedDuring = during
        )
        assertEquals(setOf("http:1"), merged)
        // Limpeza DURANTE a avaliação (geração 2 > início 1) vale:
        // espera cancelada no meio nunca ressuscita.
        val duringLate = clearedDuringKeys(
            mapOf("http:1" to 2L), evaluateStartGeneration = 1L
        )
        assertEquals(setOf("http:1"), duringLate)
        assertTrue(
            mergeHeldKeys(
                base = setOf("http:1"),
                computed = setOf("http:1"),
                current = emptySet(),
                clearedDuring = duringLate
            ).isEmpty()
        )
    }

    @Test
    fun tombstoneCapDropsOldest() {
        val many = (1..600).associate { "http:$it" to it.toLong() }
        val capped = capTombstones(many)
        assertEquals(512, capped.size)
        // Ficam as gerações mais recentes; as antigas saem.
        assertFalse(capped.containsKey("http:1"))
        assertTrue(capped.containsKey("http:600"))
        assertEquals(many, capTombstones(many, cap = 600))
    }

    @Test
    fun orphanPruneOnlyForEngineLoadedOk() {
        val held = setOf(
            "http:gone", "http:here", "hls:gone", "dash:gone",
            "torrent:9"
        )
        val known = setOf("http:here")
        // Todos os motores OK: órfãos de todos os tipos saem.
        assertEquals(
            setOf("http:here"),
            pruneOrphanHeld(
                held, known, httpReady = true,
                segmentLoadedOk = true, torrentListedOk = true
            )
        )
        // Torrent falhou ao listar: espera de torrent fica; os
        // outros tipos podam normalmente.
        assertEquals(
            setOf("http:here", "torrent:9"),
            pruneOrphanHeld(
                held, known, httpReady = true,
                segmentLoadedOk = true, torrentListedOk = false
            )
        )
        // Carga de segmentos falhou/parcial: HLS/DASH ficam.
        assertEquals(
            setOf("http:here", "hls:gone", "dash:gone"),
            pruneOrphanHeld(
                held, known, httpReady = true,
                segmentLoadedOk = false, torrentListedOk = true
            )
        )
        // HTTP não pronto: espera HTTP fica mesmo ausente da lista.
        assertEquals(
            setOf("http:gone", "http:here"),
            pruneOrphanHeld(
                held, known, httpReady = false,
                segmentLoadedOk = true, torrentListedOk = true
            )
        )
    }

    @Test
    fun scheduledDueForcesEvaluateAndIsPausable() {
        // Transição do claim força avaliação sem freio.
        assertTrue(shouldForceEvaluateOnSnapshot("SCHEDULED", "DOWNLOADING"))
        assertTrue(shouldForceEvaluateOnSnapshot("SCHEDULED", "QUEUED"))
        assertFalse(shouldForceEvaluateOnSnapshot("DOWNLOADING", "DOWNLOADING"))
        assertFalse(shouldForceEvaluateOnSnapshot(null, "DOWNLOADING"))
        assertFalse(shouldForceEvaluateOnSnapshot("SCHEDULED", "PAUSED"))
        // Avaliação pausa SCHEDULED bloqueado (vira espera) e nunca
        // VERIFYING (montagem/conferência local, sem rede).
        assertTrue(automationPausable("http", "SCHEDULED"))
        assertTrue(automationPausable("http", "DOWNLOADING"))
        assertFalse(automationPausable("http", "VERIFYING"))
        assertFalse(automationPausable("segment", "VERIFYING"))
        assertTrue(automationPausable("segment", "QUEUED"))
        assertTrue(automationPausable("torrent", "SEEDING"))
        assertFalse(automationPausable("torrent", "PAUSED"))
    }

    @Test
    fun segmentGateNeverPausesVerifying() {
        assertFalse(
            segmentGateShouldPause(
                "VERIFYING", AutomationBlock.WINDOW, held = true
            )
        )
        assertTrue(
            segmentGateShouldPause(
                "DOWNLOADING", AutomationBlock.WIFI, held = false
            )
        )
        assertTrue(
            segmentGateShouldPause("QUEUED", null, held = true)
        )
        assertFalse(
            segmentGateShouldPause("QUEUED", null, held = false)
        )
        assertFalse(
            segmentGateShouldPause(
                "PAUSED", AutomationBlock.WINDOW, held = true
            )
        )
    }

    @Test
    fun widgetAuthoritativeNeedsThreeEnginesOk() {
        assertTrue(
            widgetAuthoritative(
                httpReady = true, segmentLoadedOk = true,
                torrentListedOk = true, torrentLoadError = false
            )
        )
        // Qualquer motor falhando/carregando: parcial, não autoritativo.
        assertFalse(
            widgetAuthoritative(
                httpReady = false, segmentLoadedOk = true,
                torrentListedOk = true, torrentLoadError = false
            )
        )
        assertFalse(
            widgetAuthoritative(
                httpReady = true, segmentLoadedOk = false,
                torrentListedOk = true, torrentLoadError = false
            )
        )
        assertFalse(
            widgetAuthoritative(
                httpReady = true, segmentLoadedOk = true,
                torrentListedOk = false, torrentLoadError = false
            )
        )
        assertFalse(
            widgetAuthoritative(
                httpReady = true, segmentLoadedOk = true,
                torrentListedOk = true, torrentLoadError = true
            )
        )
    }

    @Test
    fun widgetUpdateSoonBrakeBeforeCompute() {
        // Snapshot dentro de 1,5 s da última computação: freado.
        assertTrue(
            widgetUpdateBraked(
                nowElapsedMs = 2_000, lastComputeElapsedMs = 1_000,
                force = false
            )
        )
        // Depois do freio computa; force sempre fura; primeira vez
        // (sem computação anterior) nunca freia.
        assertFalse(
            widgetUpdateBraked(
                nowElapsedMs = 2_500, lastComputeElapsedMs = 1_000,
                force = false
            )
        )
        assertFalse(
            widgetUpdateBraked(
                nowElapsedMs = 1_100, lastComputeElapsedMs = 1_000,
                force = true
            )
        )
        assertFalse(
            widgetUpdateBraked(
                nowElapsedMs = 100, lastComputeElapsedMs = 0,
                force = false
            )
        )
    }
}
