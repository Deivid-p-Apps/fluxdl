package com.deividpapps.fluxdl

import com.deividpapps.fluxdl.data.FeedbackActionOutcome
import com.deividpapps.fluxdl.data.feedbackActionInsertIndex
import com.deividpapps.fluxdl.data.feedbackActionOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedbackQueuePolicyTest {

    @Test
    fun actionInsertsAfterQueuedUrgentsNeverBefore() {
        // Fila vazia ou só com avisos comuns: ação fura os comuns.
        assertEquals(0, feedbackActionInsertIndex(emptyList()))
        assertEquals(
            0,
            feedbackActionInsertIndex(listOf(false, false))
        )
        // Urgente já enfileirado não é furado pela ação nova.
        assertEquals(1, feedbackActionInsertIndex(listOf(true)))
        assertEquals(
            1,
            feedbackActionInsertIndex(listOf(true, false))
        )
        assertEquals(
            2,
            feedbackActionInsertIndex(listOf(true, true, false))
        )
        // Mesmo se a fila sair do formato esperado, a ação entra
        // depois do ÚLTIMO urgente, nunca antes de um deles.
        assertEquals(
            4,
            feedbackActionInsertIndex(
                listOf(false, true, false, true, false)
            )
        )
    }

    @Test
    fun urgentPreemptionRequeuesUndoWithinDeadline() {
        // Urgente dispensou o desfazer da tela, prazo aberto:
        // volta pra fila pra reapresentar depois do urgente.
        assertEquals(
            FeedbackActionOutcome.REQUEUE_AFTER_URGENT,
            feedbackActionOutcome(
                actionPerformed = false,
                preemptedByUrgent = true,
                superseded = false,
                expiresAtMs = 10_000L,
                nowMs = 9_999L
            )
        )
        // Sem prazo, urgente também não mata a ação.
        assertEquals(
            FeedbackActionOutcome.REQUEUE_AFTER_URGENT,
            feedbackActionOutcome(
                actionPerformed = false,
                preemptedByUrgent = true,
                superseded = false,
                expiresAtMs = null,
                nowMs = 999_999L
            )
        )
    }

    @Test
    fun actionOutcomeDeliversOnRealEnd() {
        // Tocada: entrega mesmo se um urgente chegou junto.
        assertEquals(
            FeedbackActionOutcome.DELIVER_RESULT,
            feedbackActionOutcome(
                actionPerformed = true,
                preemptedByUrgent = true,
                superseded = false,
                expiresAtMs = 10_000L,
                nowMs = 1_000L
            )
        )
        // Dispensa comum (usuário/timer), sem urgente: entrega.
        assertEquals(
            FeedbackActionOutcome.DELIVER_RESULT,
            feedbackActionOutcome(
                actionPerformed = false,
                preemptedByUrgent = false,
                superseded = false,
                expiresAtMs = 10_000L,
                nowMs = 1_000L
            )
        )
        // Ação nova tomou o lugar enquanto o urgente dispensava
        // a antiga: a antiga não volta (vale a mais recente).
        assertEquals(
            FeedbackActionOutcome.DELIVER_RESULT,
            feedbackActionOutcome(
                actionPerformed = false,
                preemptedByUrgent = true,
                superseded = true,
                expiresAtMs = 10_000L,
                nowMs = 1_000L
            )
        )
        // Prazo já vencido na dispensa: não reapresenta vencida.
        assertEquals(
            FeedbackActionOutcome.DELIVER_RESULT,
            feedbackActionOutcome(
                actionPerformed = false,
                preemptedByUrgent = true,
                superseded = false,
                expiresAtMs = 10_000L,
                nowMs = 10_000L
            )
        )
    }
}
