package com.deividpapps.fluxdl.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * User-Initiated Data Transfer job (Android 14+): o sistema não mata o
 * trabalho iniciado pelo usuário por limite de tempo de foreground service,
 * o que cobre downloads de muitas horas sem o teto do `dataSync`.
 */
class DownloadJobService : JobService() {

    private var scope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters): Boolean {
        DownloadRuntime.init(this)
        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = jobScope
        jobScope.launch {
            while (true) {
                val list = DownloadRuntime.snapshots.value
                val anyPending = list.any {
                    it.status == "DOWNLOADING" || it.status == "VERIFYING" ||
                        it.status == "QUEUED" || it.status == "SCHEDULED"
                }
                if (!anyPending) {
                    jobFinished(params, false)
                    cancel()
                    return@launch
                }
                DownloadNotifications.notify(applicationContext, list)
                delay(2_000)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope?.cancel()
        scope = null
        return true // reagendar
    }

    companion object {
        private const val JOB_ID = 4711

        fun schedule(context: Context, wifiOnly: Boolean) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            try {
                val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
                val network = if (wifiOnly) {
                    JobInfo.NETWORK_TYPE_UNMETERED
                } else {
                    JobInfo.NETWORK_TYPE_ANY
                }
                val info = JobInfo.Builder(JOB_ID, ComponentName(context, DownloadJobService::class.java))
                    .setUserInitiated(true)
                    .setRequiredNetworkType(network)
                    .setPersisted(true)
                    .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_LINEAR)
                    .build()
                scheduler.schedule(info)
                DownloadRuntime.scope.launch {
                    DownloadRuntime.ensureForegroundFallback(context)
                }
            } catch (_: Exception) {
                // Falha de agendamento não pode derrubar a UI.
            }
        }

        fun cancel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            try {
                context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            } catch (_: Exception) {
            }
        }
    }
}
