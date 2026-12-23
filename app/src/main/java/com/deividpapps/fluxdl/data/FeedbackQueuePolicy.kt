package com.deividpapps.fluxdl.data

/**
 * Política pura da fila de Snackbar do app (testável em JVM; a
 * fila em si, com SnackbarHostState e timers, mora na UI).
 *
 * Prioridades, da maior pra menor: aviso urgente (teto de guias)
 * > ação com prazo (desfazer) > aviso comum. Ação NUNCA fura
 * urgente que já está na fila — ela entra depois de todos os
 * urgentes enfileirados. E urgente que dispensa uma ação da tela
 * não a mata em silêncio: a ação volta pra fila (depois dos
 * urgentes) e é reapresentada se o prazo ainda não venceu; o
 * resultado só é entregue no fim de verdade (toque, dispensa do
 * usuário, substituição por ação nova ou prazo vencido).
 */

/**
 * Índice onde uma ação (nova ou reapresentada) entra na fila:
 * depois do último urgente enfileirado, antes dos avisos comuns.
 * [queueUrgent] é o flag `urgent` de cada item já na fila, na
 * ordem. Sem urgente na fila, a ação entra na frente (fura os
 * avisos comuns, como antes).
 */
fun feedbackActionInsertIndex(queueUrgent: List<Boolean>): Int =
    queueUrgent.lastIndexOf(true) + 1

/** Destino de uma ação que saiu da tela. */
enum class FeedbackActionOutcome {
    /** Volta pra fila depois dos urgentes; resultado ainda não entregue. */
    REQUEUE_AFTER_URGENT,

    /** Fim de verdade: entrega o resultado a quem chamou. */
    DELIVER_RESULT
}

/**
 * Decide o destino da ação dispensada da tela:
 * - tocada ([actionPerformed]) sempre entrega (true);
 * - dispensada porque um urgente furou a vez
 *   ([preemptedByUrgent]), sem ação nova tomando o lugar
 *   ([superseded]) e com prazo ainda aberto, volta pra fila pra
 *   ser reapresentada depois do urgente — o prazo original vale,
 *   não renova;
 * - qualquer outro caso (dispensa do usuário, timer, substituição
 *   ou prazo já vencido na hora da dispensa) entrega o resultado.
 */
fun feedbackActionOutcome(
    actionPerformed: Boolean,
    preemptedByUrgent: Boolean,
    superseded: Boolean,
    expiresAtMs: Long?,
    nowMs: Long
): FeedbackActionOutcome {
    if (actionPerformed || !preemptedByUrgent || superseded) {
        return FeedbackActionOutcome.DELIVER_RESULT
    }
    if (expiresAtMs != null && nowMs >= expiresAtMs) {
        return FeedbackActionOutcome.DELIVER_RESULT
    }
    return FeedbackActionOutcome.REQUEUE_AFTER_URGENT
}
