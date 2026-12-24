package com.deividpapps.fluxdl.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.launch

private const val TAG = "FluxDL"

/**
 * Retomada ao reiniciar o aparelho (se o usuário ativou nas Configurações).
 *
 * goAsync + trabalho fora da main thread: iniciar o motor Rust dentro do
 * onReceive travava a main thread (risco de ANR) e, sem goAsync, o processo
 * podia ser morto assim que o onReceive retornasse, antes de agendar o job.
 *
 * No Android 14+ o UIDT não pode ser agendado a partir do boot (app não
 * está visível); o schedule cai para o job comum de reserva e é promovido
 * a UIDT quando o usuário abrir o app. Nada aqui pode crashar: toda falha
 * vira Log.w e os downloads continuam retomáveis do SQLite.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }
        val appContext = context.applicationContext
        val pending = goAsync()
        DownloadRuntime.scope.launch {
            try {
                DownloadRuntime.init(appContext)
                // Gate antes de retomar: avaliação primeiro (segura
                // o bloqueado, retoma o segurado liberado); só depois
                // a retomada de boot, que também filtra held ∪
                // bloqueados. Torrent/segmento sobem com gate próprio
                // (segmento nem inicia worker bloqueado; torrent
                // avalia logo após restaurar a sessão).
                AutomationRuntime.start(appContext)
                AutomationRuntime.evaluate(appContext)
                DownloadRuntime.resumeIncomplete(appContext, includePaused = true)
                SegmentRuntime.startIfPersisted(appContext).join()
                TorrentRuntime.startIfPersisted(appContext).join()
                AutomationRuntime.evaluate(appContext)
                DownloadRuntime.ensureBackground(appContext, force = true)
            } catch (e: Exception) {
                Log.w(TAG, "retomada no boot falhou", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Ações pausar/retomar/cancelar da notificação. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_ID) ?: return
        val action = intent.action
        if (action != ACTION_PAUSE && action != ACTION_RESUME &&
            action != ACTION_CANCEL
        ) {
            return
        }
        val appContext = context.applicationContext
        val pending = goAsync()
        DownloadRuntime.scope.launch {
            try {
                DownloadRuntime.init(appContext)
                val repo = DownloadRuntime.repository(appContext)
                val isSegment =
                    com.deividpapps.fluxdl.data.isSegmentDownloadId(id)
                if (isSegment) {
                    SegmentRuntime.startIfPersisted(appContext).join()
                }
                val result = when {
                    isSegment && action == ACTION_PAUSE ->
                        runCatching { SegmentRuntime.pause(id) }
                    isSegment && action == ACTION_RESUME ->
                        runCatching { SegmentRuntime.resume(id) }
                    isSegment -> runCatching { SegmentRuntime.cancel(id) }
                    action == ACTION_PAUSE -> runCatching { repo.pause(id) }
                    action == ACTION_RESUME -> runCatching { repo.resume(id) }
                    else -> runCatching { repo.cancel(id) }
                }
                result.onFailure { e ->
                    Log.w(TAG, "ação de notificação falhou ($action, id=$id)", e)
                }
                if (action == ACTION_RESUME) {
                    AutomationRuntime.evaluateSoon(
                        appContext, force = true
                    )
                }
                DownloadRuntime.ensureBackground(appContext, force = true)
            } catch (e: Exception) {
                Log.w(TAG, "ação de notificação falhou ($action)", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_ID = "com.deividpapps.fluxdl.extra.DOWNLOAD_ID"
        const val ACTION_PAUSE = "com.deividpapps.fluxdl.action.PAUSE"
        const val ACTION_RESUME = "com.deividpapps.fluxdl.action.RESUME"
        const val ACTION_CANCEL = "com.deividpapps.fluxdl.action.CANCEL"
    }
}

/**
 * Automação: alarme da borda da janela, carregador ligado/desligado,
 * bateria baixa/ok e mudança de relógio/fuso. Só reavalia as regras
 * que o próprio usuário configurou (segurar/retomar download que
 * ele já pediu) — nunca inicia download novo.
 */
class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != AutomationRuntime.ACTION_EVALUATE &&
            action != Intent.ACTION_POWER_CONNECTED &&
            action != Intent.ACTION_POWER_DISCONNECTED &&
            action != Intent.ACTION_BATTERY_LOW &&
            action != Intent.ACTION_BATTERY_OKAY &&
            action != Intent.ACTION_TIME_CHANGED &&
            action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }
        val appContext = context.applicationContext
        val pending = goAsync()
        DownloadRuntime.scope.launch {
            try {
                AutomationRuntime.start(appContext)
                AutomationRuntime.evaluate(appContext)
                DownloadRuntime.ensureBackground(appContext, force = true)
            } catch (e: Exception) {
                Log.w(TAG, "avaliação de automação falhou", e)
            } finally {
                pending.finish()
            }
        }
    }
}
