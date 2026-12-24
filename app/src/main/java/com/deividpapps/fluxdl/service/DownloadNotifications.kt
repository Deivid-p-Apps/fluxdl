package com.deividpapps.fluxdl.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.deividpapps.fluxdl.MainActivity
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.core.DownloadSnapshot
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatDuration
import com.deividpapps.fluxdl.data.formatSpeed

object DownloadNotifications {
    const val CHANNEL_ID = "downloads_fluxdl"

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = context.getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun actionPi(context: Context, action: String, downloadId: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
            putExtra(NotificationActionReceiver.EXTRA_ID, downloadId)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, (action + downloadId).hashCode(), intent, flags)
    }

    /**
     * [showProgress] = ajuste "Mostrar progresso" do usuário. Desligado,
     * a notificação continua existindo (FGS/UIDT exigem uma), mas sem
     * nome de arquivo, velocidade nem botões — antes o ajuste era só
     * persistido e não mudava nada.
     */
    fun build(
        context: Context,
        list: List<DownloadSnapshot>,
        showProgress: Boolean = true,
        torrentSummary: String? = null,
        segmentSummary: String? = null,
        segmentActionId: String? = null,
        segmentQueuedCount: Int = 0,
        segmentKind: String? = null,
        waitingAutomationCount: Int = 0
    ): Notification {
        val actives = list.filter { it.status == "DOWNLOADING" || it.status == "VERIFYING" }
        val current = actives.maxByOrNull { it.speedBps } ?: actives.firstOrNull()
        val paused = list.filter { it.status == "PAUSED" }
        // Fila conta HTTP + segmentos: QUEUED não some nem finge ativo.
        val queued = list.count {
            it.status == "QUEUED" || it.status == "SCHEDULED"
        } + segmentQueuedCount
        val segmentQueuedSuffix = if (segmentQueuedCount > 0) {
            " • " + context.getString(
                R.string.notif_hls_queued, segmentQueuedCount
            )
        } else {
            ""
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, 0,
                    Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )

        when {
            !showProgress -> {
                builder.setContentTitle(
                    context.getString(R.string.notif_preparing)
                )
                builder.setProgress(0, 0, true)
            }
            actives.size == 1 && current != null -> {
                builder.setContentTitle(
                    context.getString(R.string.notif_title_one, current.fileName)
                )
                val pct = if (current.totalBytes > 0) {
                    (current.downloadedBytes * 100 / current.totalBytes).toInt()
                } else {
                    0
                }
                builder.setContentText(
                    "${formatBytes(current.downloadedBytes)} / ${formatBytes(current.totalBytes)}" +
                        " • ${formatSpeed(current.speedBps)} • ${formatDuration(current.etaSeconds)}" +
                        segmentQueuedSuffix
                )
                if (current.totalBytes > 0) {
                    builder.setProgress(100, pct, false)
                } else {
                    builder.setProgress(0, 0, true)
                }
            }
            actives.size > 1 -> {
                builder.setContentTitle(context.getString(R.string.notif_title_many, actives.size))
                val totalSpeed = actives.sumOf { it.speedBps }
                builder.setContentText(
                    "${formatSpeed(totalSpeed)} • $queued ${context.getString(R.string.queued)}" +
                        segmentQueuedSuffix
                )
                builder.setProgress(0, 0, true)
            }
            torrentSummary != null && actives.isEmpty() -> {
                builder.setContentTitle(context.getString(R.string.torrent))
                builder.setContentText(torrentSummary)
                builder.setProgress(0, 0, true)
            }
            segmentSummary != null && actives.isEmpty() -> {
                // Título pelo tipo real: DASH não é "Vídeo HLS", e
                // HLS+DASH juntos ("MIXED") ganham título genérico
                // — nunca o tipo do primeiro ativo da lista.
                builder.setContentTitle(
                    context.getString(
                        when (segmentKind) {
                            "DASH" -> R.string.dash_video_title
                            "MIXED" -> R.string.segment_video_title
                            else -> R.string.hls_video_title
                        }
                    )
                )
                builder.setContentText(segmentSummary + segmentQueuedSuffix)
                builder.setProgress(0, 0, true)
            }
            queued > 0 -> {
                builder.setContentTitle(context.getString(R.string.notif_queued))
                builder.setContentText("$queued ${context.getString(R.string.queued)}")
                builder.setProgress(0, 0, true)
            }
            waitingAutomationCount > 0 -> {
                // Esperando janela/Wi-Fi/bateria: estado honesto,
                // não "pausado" genérico nem progresso fingido.
                builder.setContentTitle(
                    context.getString(R.string.notif_waiting_automation)
                )
                builder.setContentText(
                    context.getString(
                        R.string.notif_waiting_count,
                        waitingAutomationCount
                    )
                )
                builder.setProgress(0, 0, false)
            }
            paused.isNotEmpty() -> {
                builder.setContentTitle(context.getString(R.string.notif_paused))
                builder.setContentText("${paused.size} ${context.getString(R.string.status_paused)}")
                builder.setProgress(0, 0, false)
            }
            else -> {
                // Lista vazia: notificação inicial do job/FGS antes de o
                // motor publicar os snapshots. Nunca "0 pausados".
                builder.setContentTitle(context.getString(R.string.notif_preparing))
                builder.setProgress(0, 0, true)
            }
        }

        if (showProgress && current != null) {
            builder.addAction(
                0, context.getString(R.string.notif_action_pause),
                actionPi(context, NotificationActionReceiver.ACTION_PAUSE, current.id)
            )
            builder.addAction(
                0, context.getString(R.string.notif_action_cancel),
                actionPi(context, NotificationActionReceiver.ACTION_CANCEL, current.id)
            )
        }
        // Só vídeo em partes ativo: pausar/cancelar pela notificação.
        if (showProgress && current == null && segmentActionId != null) {
            builder.addAction(
                0, context.getString(R.string.notif_action_pause),
                actionPi(context, NotificationActionReceiver.ACTION_PAUSE, segmentActionId)
            )
            builder.addAction(
                0, context.getString(R.string.notif_action_cancel),
                actionPi(context, NotificationActionReceiver.ACTION_CANCEL, segmentActionId)
            )
        }
        if (showProgress) paused.firstOrNull()?.let { firstPaused ->
            builder.addAction(
                0, context.getString(R.string.notif_action_resume),
                actionPi(context, NotificationActionReceiver.ACTION_RESUME, firstPaused.id)
            )
        }
        return builder.build()
    }

    fun notify(
        context: Context,
        list: List<DownloadSnapshot>,
        showProgress: Boolean = true,
        torrentSummary: String? = null,
        segmentSummary: String? = null,
        segmentActionId: String? = null,
        segmentQueuedCount: Int = 0,
        segmentKind: String? = null,
        waitingAutomationCount: Int = 0
    ) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        try {
            nm.notify(
                DownloadForegroundService.NOTIF_ID,
                build(
                    context, list, showProgress, torrentSummary,
                    segmentSummary, segmentActionId,
                    segmentQueuedCount, segmentKind,
                    waitingAutomationCount
                )
            )
        } catch (e: Exception) {
            // POST_NOTIFICATIONS negada não lança aqui (só não exibe);
            // exceção de verdade fica logada em vez de sumir.
            Log.w("FluxDL", "notify de progresso falhou", e)
        }
    }
}
