package com.deividpapps.fluxdl.service

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.deividpapps.fluxdl.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * User-Initiated Data Transfer job (Android 14+): o sistema não mata o
 * trabalho iniciado pelo usuário por limite de tempo de foreground service,
 * o que cobre downloads de muitas horas sem o teto do `dataSync`.
 *
 * Contrato que já nos custou um ANR em aparelho real (22/12/2026, Edge 30
 * Fusion): job UIDT EXIGE notificação entregue via [setNotification] em até
 * 10 s após [onStartJob]. `NotificationManager.notify` NÃO cumpre esse
 * requisito — sem a chamada, o sistema dispara ANR
 * ("required notification not provided") e mata o processo ao minimizar.
 * Por isso a notificação é a PRIMEIRA coisa do onStartJob, antes de iniciar
 * o motor Rust, e cada atualização de progresso também vai por
 * [setNotification], não pelo NotificationManager.
 *
 * POST_NOTIFICATIONS negada não muda o contrato: a obrigação continua e é
 * cumprida chamando [setNotification]; o sistema pode não exibir a
 * notificação na gaveta, mas ela consta no gerenciador de tarefas e o job
 * roda normalmente.
 *
 * Dois IDs: [JOB_ID_UIDT] e [JOB_ID_FALLBACK] (reserva comum, agendável de
 * background). IDs separados garantem que uma promoção a UIDT que falhe
 * (RESULT_FAILURE) não derrube a reserva existente, e vice-versa.
 */
class DownloadJobService : JobService() {

    /** Estado de UMA execução; UIDT e reserva podem rodar ao mesmo tempo. */
    private class RunState(val params: JobParameters) {
        val finished = AtomicBoolean(false)
        var scope: CoroutineScope? = null

        /** Assinatura da última notificação entregue (distinct do loop). */
        @Volatile var lastNotificationSignature: String? = null
    }

    private val runs = ConcurrentHashMap<Int, RunState>()

    override fun onStartJob(params: JobParameters): Boolean {
        val run = RunState(params)
        runs.put(params.jobId, run)?.scope?.cancel()
        // 1) Notificação obrigatória ANTES de qualquer trabalho pesado.
        DownloadNotifications.createChannel(this)
        if (!postJobNotification(run)) {
            // Sem notificação o sistema daria ANR em 10 s. Encerrar pedindo
            // reagendamento com backoff: nem ANR, nem trabalho descartado.
            // jobFinished já chamado => return false: true significaria
            // "trabalho continua até jobFinished", que já aconteceu
            // (padrão do WorkManager nesse caminho).
            Log.w(TAG, "setNotification falhou; reagendando com backoff")
            run.finished.set(true)
            runs.remove(params.jobId, run)
            jobFinished(params, true)
            return false
        }
        // 2) Só agora o motor (carga nativa + SQLite) e o loop de progresso,
        // fora da main thread.
        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        run.scope = jobScope
        jobScope.launch {
            try {
                SegmentRuntime.startIfPersisted(applicationContext).join()
                val engine = DownloadRuntime.init(applicationContext)
                if (engine == null) {
                    // Motor não subiu: pedir reagendamento com backoff em vez
                    // de fingir que não há trabalho pendente.
                    finish(run, wantsReschedule = true)
                    return@launch
                }
                while (isActive) {
                    val list = DownloadRuntime.snapshots.value
                    if (list.none { isPendingStatus(it.status) } &&
                            !TorrentRuntime.hasActive.value &&
                            !SegmentRuntime.hasActive.value) {
                        // Só espera de automação não segura o job.
                        finish(run, wantsReschedule = false)
                        return@launch
                    }
                    if (!postJobNotification(run)) {
                        // Atualização recusada: logar e seguir — a próxima
                        // volta tenta de novo; derrubar o job por isso
                        // descartaria download em andamento.
                        Log.w(TAG, "atualização da notificação do job falhou")
                    }
                    delay(2_000)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // onStopJob/nova execução: não é falha do loop
            } catch (e: Exception) {
                if (isActive) {
                    Log.w(TAG, "loop do job falhou; reagendando", e)
                    finish(run, wantsReschedule = true)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        // Só o estado DESTA execução; a outra (UIDT/reserva) segue intacta.
        runs.remove(params.jobId)?.let { run ->
            run.finished.set(true) // loop não chama jobFinished depois daqui
            run.scope?.cancel()
        }
        val reason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.stopReason
        } else {
            -1
        }
        // Reagendar por padrão: snapshots podem estar vazios (reboot, motor
        // não inicializado) com pendentes no SQLite. Sem trabalho, a próxima
        // execução encerra com jobFinished(false). Ver shouldRescheduleOnStop.
        val reschedule = shouldRescheduleOnStop(reason)
        Log.w(TAG, "onStopJob id=${params.jobId} reason=$reason reschedule=$reschedule")
        return reschedule
    }

    private fun finish(run: RunState, wantsReschedule: Boolean) {
        if (run.finished.compareAndSet(false, true)) {
            runs.remove(run.params.jobId, run)
            // Policy REMOVE (no setNotification): a notificação some junto
            // com o job, sem órfã na gaveta de download que já acabou.
            jobFinished(run.params, wantsReschedule)
        }
        run.scope?.cancel()
    }

    /**
     * Entrega/atualiza a notificação obrigatória do job. Retorna false só se
     * nem a notificação mínima de reserva pôde ser entregue. Não reposta
     * notificação idêntica à anterior (o loop roda a cada 2 s).
     */
    private fun postJobNotification(run: RunState): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Job só é agendado no 14+, mas um job persistido de uma versão
            // anterior do sistema não pode derrubar o serviço aqui.
            return true
        }
        val list = DownloadRuntime.snapshots.value
        val showProgress =
            DownloadRuntime.settingsStore?.current?.notifications ?: true
        // Progresso desligado: notificação mínima idêntica, sem
        // repostar a cada tick de velocidade.
        val signature = if (!showProgress) {
            "minimal"
        } else {
            list.joinToString("|") {
                "${it.id}:${it.status}:${it.fileName}:${it.downloadedBytes}:" +
                    "${it.totalBytes}:${it.speedBps}:${it.etaSeconds}"
            } + "#" + (TorrentRuntime.notificationSummary() ?: "") +
                "#" + (SegmentRuntime.notificationSummary() ?: "") +
                "#wait=" + DownloadRuntime.waitingAutomationCount()
        }
        if (signature == run.lastNotificationSignature) return true
        val notification = try {
            DownloadNotifications.build(
                this, list,
                showProgress,
                TorrentRuntime.notificationSummary(),
                SegmentRuntime.notificationSummary(),
                SegmentRuntime.notificationActionId(),
                SegmentRuntime.notificationQueuedCount(),
                SegmentRuntime.notificationKind(),
                DownloadRuntime.waitingAutomationCount()
            )
        } catch (e: Exception) {
            Log.w(TAG, "build da notificação falhou; usando mínima", e)
            minimalNotification()
        }
        val delivered = try {
            setNotification(
                run.params,
                DownloadForegroundService.NOTIF_ID,
                notification,
                JOB_END_NOTIFICATION_POLICY_REMOVE,
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "setNotification falhou; tentando mínima", e)
            try {
                setNotification(
                    run.params,
                    DownloadForegroundService.NOTIF_ID,
                    minimalNotification(),
                    JOB_END_NOTIFICATION_POLICY_REMOVE,
                )
                true
            } catch (e2: Exception) {
                Log.w(TAG, "setNotification mínima também falhou", e2)
                false
            }
        }
        if (delivered) run.lastNotificationSignature = signature
        return delivered
    }

    private fun minimalNotification(): Notification =
        NotificationCompat.Builder(this, DownloadNotifications.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(getString(R.string.notif_preparing))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()

    companion object {
        private const val TAG = "FluxDL"
        private const val JOB_ID_UIDT = 4711
        private const val JOB_ID_FALLBACK = 4712

        /** Torna o "olhar o job atual e decidir" atômico entre threads. */
        private val scheduleLock = Any()

        // ---- Visibilidade real do app ----
        // Importância do processo NÃO serve: com FGS/job rodando ela fica
        // alta mesmo minimizado. Activity em started é a verdade: contamos
        // via ActivityLifecycleCallbacks registrado no Application.onCreate
        // (DownloadRuntime.init), antes de qualquer activity existir.
        private val startedActivities = AtomicInteger(0)
        private val visibilityTracked = AtomicBoolean(false)

        fun trackVisibility(context: Context) {
            val app = context.applicationContext as? Application ?: return
            if (!visibilityTracked.compareAndSet(false, true)) return
            app.registerActivityLifecycleCallbacks(
                object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityStarted(activity: Activity) {
                        if (startedActivities.incrementAndGet() == 1) {
                            // App ficou visível: promover reserva a UIDT já,
                            // sem esperar o próximo snapshot do motor.
                            DownloadRuntime.ensureBackground(app, force = true)
                        }
                    }

                    override fun onActivityStopped(activity: Activity) {
                        startedActivities.decrementAndGet()
                    }

                    override fun onActivityCreated(
                        activity: Activity,
                        savedInstanceState: Bundle?,
                    ) = Unit

                    override fun onActivityResumed(activity: Activity) = Unit
                    override fun onActivityPaused(activity: Activity) = Unit
                    override fun onActivitySaveInstanceState(
                        activity: Activity,
                        outState: Bundle,
                    ) = Unit

                    override fun onActivityDestroyed(activity: Activity) = Unit
                },
            )
        }

        private fun isAppVisible(): Boolean = startedActivities.get() > 0

        /**
         * Idempotente: chamado a cada poucos segundos pelo ensureBackground.
         * Reagendar o mesmo ID para o job em execução, então só agenda
         * quando não há job equivalente ou quando a rede (wifiOnly) mudou.
         * Sem visibilidade (boot/background), agenda a reserva — ver
         * [decideJobSchedule]. RESULT_FAILURE de UIDT agenda/garante a
         * reserva sem derrubar job bom existente (IDs separados + reconsulta).
         */
        fun schedule(context: Context, wifiOnly: Boolean) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            val appContext = context.applicationContext
            synchronized(scheduleLock) {
                try {
                    val scheduler =
                        appContext.getSystemService(JobScheduler::class.java)
                    if (scheduler == null) {
                        Log.w(TAG, "JobScheduler indisponível; sem job de background")
                        return
                    }
                    val network = if (wifiOnly) {
                        JobInfo.NETWORK_TYPE_UNMETERED
                    } else {
                        JobInfo.NETWORK_TYPE_ANY
                    }
                    val uidtJob = scheduler.getPendingJob(JOB_ID_UIDT)
                    val fallbackJob = scheduler.getPendingJob(JOB_ID_FALLBACK)
                    // Legado: reserva antiga morava no ID do UIDT.
                    val existingInfo = when {
                        uidtJob?.isUserInitiated == true -> uidtJob
                        fallbackJob != null -> fallbackJob
                        else -> uidtJob
                    }
                    val existing = existingInfo?.let {
                        ExistingJobState(it.networkType, it.isUserInitiated)
                    }
                    // Permissão E visibilidade: canRunUserInitiatedJobs()
                    // sozinho é true mesmo minimizado (só mede permissão).
                    val canScheduleUidtNow = isAppVisible() &&
                        scheduler.canRunUserInitiatedJobs()
                    val decision = decideJobSchedule(
                        existing = existing,
                        desiredNetworkType = network,
                        canScheduleUidtNow = canScheduleUidtNow,
                    )
                    when (decision) {
                        JobScheduleDecision.SKIP -> {
                            // UIDT bom + reserva sobrando: reserva sai.
                            if (existing?.userInitiated == true &&
                                fallbackJob != null
                            ) {
                                scheduler.cancel(JOB_ID_FALLBACK)
                            }
                        }
                        JobScheduleDecision.SCHEDULE_UIDT,
                        JobScheduleDecision.RESCHEDULE_UIDT -> {
                            val result = scheduler.schedule(
                                buildJob(appContext, JOB_ID_UIDT, true, network),
                            )
                            if (result == JobScheduler.RESULT_SUCCESS) {
                                if (fallbackJob != null) {
                                    scheduler.cancel(JOB_ID_FALLBACK)
                                }
                            } else {
                                Log.w(
                                    TAG,
                                    "schedule UIDT ($decision) retornou $result; " +
                                        "garantindo reserva",
                                )
                                ensureFallback(scheduler, appContext, network)
                            }
                        }
                        JobScheduleDecision.SCHEDULE_FALLBACK,
                        JobScheduleDecision.RESCHEDULE_FALLBACK -> {
                            val result = scheduler.schedule(
                                buildJob(appContext, JOB_ID_FALLBACK, false, network),
                            )
                            if (result != JobScheduler.RESULT_SUCCESS) {
                                Log.w(
                                    TAG,
                                    "schedule reserva ($decision) retornou " +
                                        "$result; downloads seguem no processo",
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    // Falha de agendamento não pode derrubar a UI, mas também
                    // não pode sumir em silêncio: era assim que o ANR passou.
                    Log.w(TAG, "falha ao agendar job de background", e)
                }
            }
        }

        /**
         * Após RESULT_FAILURE do UIDT: mantém o que já existe se for bom
         * (UIDT sobrevivente ou reserva com a rede certa — promoção que
         * falhou não derruba a reserva); senão agenda a reserva.
         */
        // isUserInitiated/buildJob são API 34; call site em schedule() já
        // está atrás da guarda SDK_INT >= UPSIDE_DOWN_CAKE.
        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        private fun ensureFallback(
            scheduler: JobScheduler,
            appContext: Context,
            network: Int,
        ) {
            val uidt = scheduler.getPendingJob(JOB_ID_UIDT)
            if (uidt?.isUserInitiated == true) return // UIDT bom sobreviveu
            val fallback = scheduler.getPendingJob(JOB_ID_FALLBACK)
            if (fallback != null && fallback.networkType == network) return
            if (uidt != null && !uidt.isUserInitiated &&
                uidt.networkType == network
            ) {
                return // reserva legada no ID antigo, rede certa: mantém
            }
            val result = scheduler.schedule(
                buildJob(appContext, JOB_ID_FALLBACK, false, network),
            )
            if (result != JobScheduler.RESULT_SUCCESS) {
                Log.w(TAG, "schedule reserva pós-falha UIDT retornou $result")
            }
        }

        // setUserInitiated é API 34; call sites já guardados em schedule().
        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        private fun buildJob(
            appContext: Context,
            jobId: Int,
            userInitiated: Boolean,
            network: Int,
        ): JobInfo = JobInfo.Builder(
            jobId,
            ComponentName(appContext, DownloadJobService::class.java),
        )
            .setUserInitiated(userInitiated)
            .setRequiredNetworkType(network)
            .setPersisted(true)
            .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_LINEAR)
            .build()

        fun cancel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            try {
                val scheduler = context.applicationContext
                    .getSystemService(JobScheduler::class.java)
                scheduler?.cancel(JOB_ID_UIDT)
                scheduler?.cancel(JOB_ID_FALLBACK)
            } catch (e: Exception) {
                Log.w(TAG, "falha ao cancelar job de background", e)
            }
        }
    }
}
