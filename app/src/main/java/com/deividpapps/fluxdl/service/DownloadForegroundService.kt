package com.deividpapps.fluxdl.service

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/**
 * Foreground service das versões < Android 14 (e reserva).
 * No Android 15+ o tipo dataSync tem limite de tempo de execução (6 h/24 h
 * para targetSdk 35+); nesses casos quem mantém o trabalho é o
 * [DownloadJobService] (UIDT job). Downloads longos sobrevivem via SQLite
 * no Rust: ao voltar, validam Range/ETag e continuam de onde pararam.
 *
 * Contrato: quem chama startForegroundService exige startForeground em
 * poucos segundos, senão ANR/crash ("did not then call startForeground").
 * Por isso startForeground é a primeira coisa do onStartCommand, ANTES de
 * iniciar o motor Rust; se ele falhar nas duas tentativas, o serviço para
 * na hora em vez de ficar pendurado esperando o ANR.
 *
 * POST_NOTIFICATIONS negada (Android 13+): startForeground continua
 * funcionando e o serviço roda; a notificação pode não aparecer na gaveta,
 * mas consta no gerenciador de tarefas. Não é erro e não derruba nada.
 */
class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Um único coletor, mesmo com onStartCommand repetido. */
    private var collectJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DownloadNotifications.createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val initial = DownloadNotifications.build(
            this, DownloadRuntime.snapshots.value,
            DownloadRuntime.settingsStore?.current?.notifications ?: true,
            TorrentRuntime.notificationSummary(),
            SegmentRuntime.notificationSummary(),
            SegmentRuntime.notificationActionId(),
            SegmentRuntime.notificationQueuedCount(),
            SegmentRuntime.notificationKind(),
            DownloadRuntime.waitingAutomationCount()
        )
        if (!startForegroundCompat(initial)) {
            Log.w(TAG, "startForeground falhou nas duas tentativas; parando serviço")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (collectJob?.isActive != true) {
            collectJob = scope.launch {
                // Motor fora da main thread e depois do startForeground.
                DownloadRuntime.init(applicationContext)
                combine(
                    DownloadRuntime.snapshots,
                    TorrentRuntime.snapshots,
                    SegmentRuntime.downloads
                ) { http, torrents, hls -> Triple(http, torrents, hls) }
                    .distinctUntilChangedBy { (list, torrents, hls) ->
                        // Status + percentual: progresso atualiza a
                        // notificação sem postar a cada snapshot do motor.
                        list.map { snap ->
                            val pct = if (snap.totalBytes > 0) {
                                (snap.downloadedBytes * 100 / snap.totalBytes).toInt()
                            } else {
                                -1
                            }
                            Triple(snap.id, snap.status, pct)
                        }.toSet() to torrents.map {
                            listOf(it.id, it.status, it.progressBytes, it.downloadBps / 1024, it.uploadBps / 1024, it.peersLive)
                        }.toSet() to hls.map {
                            listOf(it.id, it.status, it.segmentsDone)
                        }.toSet()
                    }
                    .collect { (list, torrents, hls) ->
                        // Decisão pelos dados do combine, nunca por
                        // StateFlow lido fora (valor velho parava o
                        // FGS com torrent ativo ou nunca parava).
                        if (list.none { isPendingStatus(it.status) } &&
                            torrents.none {
                                com.deividpapps.fluxdl.data
                                    .isTorrentActive(it.status)
                            } &&
                            hls.none { isPendingStatus(it.status) }) {
                            // Só espera de automação não segura o FGS.
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        } else {
                            DownloadNotifications.notify(
                                applicationContext, list,
                                DownloadRuntime.settingsStore?.current
                                    ?.notifications ?: true,
                                TorrentRuntime.notificationSummary(torrents),
                                SegmentRuntime.notificationSummary(),
                                SegmentRuntime.notificationActionId(),
                                SegmentRuntime.notificationQueuedCount(),
                                SegmentRuntime.notificationKind(),
                                DownloadRuntime.waitingAutomationCount()
                            )
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+ (API 35): orçamento do dataSync esgotado. Parar em poucos
     * segundos ou o sistema mata com ForegroundServiceDidNotStopInTime.
     * O override só é chamado em API 35+; em versões antigas nunca dispara.
     * O trabalho pendente é entregue ao job (UIDT ou reserva) e o estado
     * dos downloads já está no SQLite do motor.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "onTimeout dataSync (startId=$startId type=$fgsType); parando FGS")
        try {
            DownloadRuntime.ensureBackground(applicationContext, force = true)
        } catch (e: Exception) {
            Log.w(TAG, "ensureBackground no onTimeout falhou", e)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            return true
        } catch (e: Exception) {
            Log.w(TAG, "startForeground tipado falhou; tentando sem tipo", e)
        }
        return try {
            startForeground(NOTIF_ID, notification)
            true
        } catch (e: Exception) {
            Log.w(TAG, "startForeground sem tipo também falhou", e)
            false
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FluxDL"
        const val NOTIF_ID = 1001
    }
}
