package com.deividpapps.fluxdl.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/**
 * Foreground service das versões < Android 14 (e reserva).
 * No Android 15+ o tipo dataSync tem limite de tempo de execução; nesses
 * casos quem mantém o trabalho é o [DownloadJobService] (UDT job), que
 * reagenda ao parar. Downloads longos (> 9 h) sobrevivem via SQLite no Rust:
 * ao voltar, validam Range/ETag e continuam de onde pararam.
 */
class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DownloadRuntime.init(this)
        DownloadNotifications.createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DownloadRuntime.init(this)
        val initial = DownloadNotifications.build(this, DownloadRuntime.snapshots.value)
        startForegroundCompat(initial)

        scope.launch {
            DownloadRuntime.snapshots
                .distinctUntilChangedBy { list ->
                    list.map { it.id to it.status }.toSet()
                }
                .collect { list ->
                    val anyActive = list.any {
                        it.status == "DOWNLOADING" || it.status == "VERIFYING" ||
                            it.status == "QUEUED" || it.status == "SCHEDULED"
                    }
                    if (!anyActive) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        DownloadNotifications.notify(applicationContext, list)
                    }
                }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: android.app.Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            Log.w("FluxDL", "startForeground falhou (limite dataSync?): ${e.message}")
            try {
                startForeground(NOTIF_ID, notification)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val NOTIF_ID = 1001
    }
}
