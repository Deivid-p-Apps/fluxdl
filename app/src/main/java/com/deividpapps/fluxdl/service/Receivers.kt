package com.deividpapps.fluxdl.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch

/** Retomada ao reiniciar o aparelho (se o usuário ativou nas Configurações). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }
        DownloadRuntime.init(context)
        DownloadRuntime.scope.launch {
            DownloadRuntime.resumeIncomplete(context, includePaused = true)
            DownloadRuntime.ensureBackground(context)
        }
    }
}

/** Ações pausar/retomar/cancelar da notificação. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_ID) ?: return
        DownloadRuntime.init(context)
        DownloadRuntime.scope.launch {
            val repo = DownloadRuntime.repository() ?: return@launch
            when (intent.action) {
                ACTION_PAUSE -> runCatching { repo.pause(id) }
                ACTION_RESUME -> runCatching { repo.resume(id) }
                ACTION_CANCEL -> runCatching { repo.cancel(id) }
            }
            DownloadRuntime.ensureBackground(context)
        }
    }

    companion object {
        const val EXTRA_ID = "com.deividpapps.fluxdl.extra.DOWNLOAD_ID"
        const val ACTION_PAUSE = "com.deividpapps.fluxdl.action.PAUSE"
        const val ACTION_RESUME = "com.deividpapps.fluxdl.action.RESUME"
        const val ACTION_CANCEL = "com.deividpapps.fluxdl.action.CANCEL"
    }
}
