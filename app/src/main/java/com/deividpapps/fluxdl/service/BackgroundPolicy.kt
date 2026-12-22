package com.deividpapps.fluxdl.service

/**
 * Decisões puras do trabalho em segundo plano, separadas das APIs Android
 * para poderem ser testadas em JVM sem emulador.
 *
 * Contexto (Android 14+): o job User-Initiated Data Transfer só pode ser
 * AGENDADO com o app visível/primeiro plano. Chamadas vindas de boot, ação
 * de notificação ou callback do motor com o app minimizado recebem
 * RESULT_FAILURE. Nesses casos agendamos um job comum persistido como
 * reserva: ele tem cota de tempo do JobScheduler, mas mantém o processo
 * vivo e é promovido a UIDT na próxima vez que o app estiver visível.
 *
 * A entrada [canScheduleUidtNow] é a conjunção de duas coisas distintas:
 * permissão (JobScheduler.canRunUserInitiatedJobs, que NÃO mede
 * visibilidade — com a permissão concedida retorna true mesmo minimizado)
 * E visibilidade real (activity em estado started, rastreada por
 * ActivityLifecycleCallbacks). Sem a segunda, a reserva era código morto.
 */

enum class JobScheduleDecision {
    /** Nenhum job existe e UIDT pode ser agendado agora. */
    SCHEDULE_UIDT,

    /** Nenhum job existe, mas UIDT não pode ser agendado neste estado. */
    SCHEDULE_FALLBACK,

    /** Job existente difere do desejado: substituir (para o job atual). */
    RESCHEDULE_UIDT,

    /** Job reserva existente com rede errada: substituir por outra reserva. */
    RESCHEDULE_FALLBACK,

    /** Job equivalente já pendente/rodando: não tocar (reagendar o mesmo
     *  ID para o job em execução, segundo a documentação do JobScheduler). */
    SKIP,
}

/** Fotografia mínima do JobInfo já agendado, sem depender de android.*. */
data class ExistingJobState(
    val networkType: Int,
    val userInitiated: Boolean,
)

fun decideJobSchedule(
    existing: ExistingJobState?,
    desiredNetworkType: Int,
    canScheduleUidtNow: Boolean,
): JobScheduleDecision {
    if (existing == null) {
        return if (canScheduleUidtNow) {
            JobScheduleDecision.SCHEDULE_UIDT
        } else {
            JobScheduleDecision.SCHEDULE_FALLBACK
        }
    }
    val networkMatches = existing.networkType == desiredNetworkType
    if (existing.userInitiated) {
        // UIDT já rodando/pendente. Só substituir se a rede mudou E dá para
        // reagendar UIDT agora; reagendar de background falharia e poderia
        // derrubar o job bom que já existe. A rede antiga é corrigida na
        // próxima abertura do app (o vigia de Wi-Fi pausa no meio-tempo).
        return if (!networkMatches && canScheduleUidtNow) {
            JobScheduleDecision.RESCHEDULE_UIDT
        } else {
            JobScheduleDecision.SKIP
        }
    }
    // Job reserva comum: promover a UIDT assim que o estado permitir.
    if (canScheduleUidtNow) return JobScheduleDecision.RESCHEDULE_UIDT
    return if (networkMatches) {
        JobScheduleDecision.SKIP
    } else {
        JobScheduleDecision.RESCHEDULE_FALLBACK
    }
}

/**
 * onStopJob: reagendar por padrão. Os snapshots em memória podem estar
 * vazios (reboot, motor ainda não inicializado) mesmo havendo pendentes no
 * SQLite — decidir por eles descartava o job. Sem trabalho de verdade, a
 * próxima execução encerra com jobFinished(false). Só não reagenda quando
 * o usuário parou o job (STOP_REASON_USER = 13) ou o próprio app cancelou
 * (STOP_REASON_CANCELLED_BY_APP = 1, ex.: stopBackground ou substituição
 * do mesmo ID). Valores espelham JobParameters sem depender de android.*.
 */
fun shouldRescheduleOnStop(stopReason: Int): Boolean =
    stopReason != 13 && stopReason != 1

/** Status que exigem o processo vivo em segundo plano. */
fun isPendingStatus(status: String): Boolean =
    status == "DOWNLOADING" || status == "VERIFYING" ||
        status == "QUEUED" || status == "SCHEDULED"
