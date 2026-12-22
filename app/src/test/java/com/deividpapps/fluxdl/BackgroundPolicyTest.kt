package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.service.ExistingJobState
import com.deividpapps.fluxdl.service.JobScheduleDecision
import com.deividpapps.fluxdl.service.decideJobSchedule
import com.deividpapps.fluxdl.service.isPendingStatus
import com.deividpapps.fluxdl.service.shouldRescheduleOnStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Valores de rede espelham JobInfo.NETWORK_TYPE_ANY (1) e
 * NETWORK_TYPE_UNMETERED (2) sem depender de android.* no teste JVM.
 */
class BackgroundPolicyTest {

    private val any = 1
    private val unmetered = 2

    @Test
    fun semJobComEstadoUidtAgendaUidt() {
        assertEquals(
            JobScheduleDecision.SCHEDULE_UIDT,
            decideJobSchedule(null, any, canScheduleUidtNow = true),
        )
    }

    @Test
    fun semJobEmBackgroundAgendaReserva() {
        // Boot/ação de notificação: UIDT seria recusado pelo sistema.
        assertEquals(
            JobScheduleDecision.SCHEDULE_FALLBACK,
            decideJobSchedule(null, unmetered, canScheduleUidtNow = false),
        )
    }

    @Test
    fun uidtEquivalenteNaoReagenda() {
        // Reagendar o mesmo ID pararia o job em execução.
        assertEquals(
            JobScheduleDecision.SKIP,
            decideJobSchedule(
                ExistingJobState(any, userInitiated = true),
                any,
                canScheduleUidtNow = true,
            ),
        )
        assertEquals(
            JobScheduleDecision.SKIP,
            decideJobSchedule(
                ExistingJobState(unmetered, userInitiated = true),
                unmetered,
                canScheduleUidtNow = false,
            ),
        )
    }

    @Test
    fun uidtComRedeMudadaReagendaSoComEstadoUidt() {
        assertEquals(
            JobScheduleDecision.RESCHEDULE_UIDT,
            decideJobSchedule(
                ExistingJobState(any, userInitiated = true),
                unmetered,
                canScheduleUidtNow = true,
            ),
        )
        // De background, reagendar UIDT falharia e arriscaria o job bom.
        assertEquals(
            JobScheduleDecision.SKIP,
            decideJobSchedule(
                ExistingJobState(any, userInitiated = true),
                unmetered,
                canScheduleUidtNow = false,
            ),
        )
    }

    @Test
    fun reservaEhPromovidaAUidtQuandoAppVisivel() {
        assertEquals(
            JobScheduleDecision.RESCHEDULE_UIDT,
            decideJobSchedule(
                ExistingJobState(any, userInitiated = false),
                any,
                canScheduleUidtNow = true,
            ),
        )
    }

    @Test
    fun reservaEquivalenteFicaReservaComRedeMudadaTroca() {
        assertEquals(
            JobScheduleDecision.SKIP,
            decideJobSchedule(
                ExistingJobState(any, userInitiated = false),
                any,
                canScheduleUidtNow = false,
            ),
        )
        assertEquals(
            JobScheduleDecision.RESCHEDULE_FALLBACK,
            decideJobSchedule(
                ExistingJobState(any, userInitiated = false),
                unmetered,
                canScheduleUidtNow = false,
            ),
        )
    }

    @Test
    fun onStopReagendaPorPadraoMenosUsuarioECancelamentoDoApp() {
        // STOP_REASON_USER=13 e STOP_REASON_CANCELLED_BY_APP=1: não reagenda.
        assertFalse(shouldRescheduleOnStop(13))
        assertFalse(shouldRescheduleOnStop(1))
        // Indefinido, timeout, preempt, quota, restrição etc.: reagenda —
        // snapshots vazios não provam ausência de pendentes no SQLite.
        for (reason in listOf(-1, 0, 2, 3, 4, 5, 6, 12)) {
            assertTrue("reason=$reason", shouldRescheduleOnStop(reason))
        }
    }

    @Test
    fun statusPendentesExigemBackground() {
        for (status in listOf("DOWNLOADING", "VERIFYING", "QUEUED", "SCHEDULED")) {
            assertTrue(status, isPendingStatus(status))
        }
        for (status in listOf("PAUSED", "COMPLETED", "FAILED", "CANCELLED", "")) {
            assertFalse(status, isPendingStatus(status))
        }
    }
}
