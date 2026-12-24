package com.deividpapps.fluxdl.service

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import com.deividpapps.fluxdl.MainActivity
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.WidgetSummary
import com.deividpapps.fluxdl.data.formatSpeed
import com.deividpapps.fluxdl.data.widgetAuthoritative
import com.deividpapps.fluxdl.data.widgetDisplaySummary
import com.deividpapps.fluxdl.data.widgetSummary
import com.deividpapps.fluxdl.data.widgetUpdateBraked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Widget da tela inicial (AppWidgetProvider clássico + RemoteViews;
 * o projeto não tem Glance e não vale dependência nova só para
 * isto). Resumo agregado — ativos, velocidade total, esperando
 * automação, pausados — sem nome de arquivo nem link: nada
 * sensível na tela inicial.
 *
 * Atualização econômica: updatePeriodMillis=0 (sem polling do
 * sistema); quem atualiza são os snapshots dos motores, com
 * freio de 1,5 s ANTES de computar resumo/condições (snapshot de
 * progresso não gera churn; update forçado fura e uma atualização
 * trailing garante o estado final), assinatura para não repostar
 * igual e teto de 15 s para a velocidade enquanto há download
 * ativo. Existência de widget é cacheada (snapshot não faz IPC
 * getAppWidgetIds) e o último resumo AUTORITATIVO é persistido
 * (três motores listados sem erro; resumo parcial nunca
 * sobrescreve o persistido): com o processo recém-nascido o
 * widget mostra o último resumo real e sobe os motores
 * persistidos, nunca "0/Parado" com pausados.
 */
class FluxWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        FluxWidgetUpdater.onProviderUpdate(context, appWidgetIds)
    }

    override fun onEnabled(context: Context) {
        FluxWidgetUpdater.update(context, force = true)
        FluxWidgetUpdater.refreshFromPersisted(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        FluxWidgetUpdater.onWidgetsDeleted(appWidgetIds)
    }

    override fun onDisabled(context: Context) {
        FluxWidgetUpdater.onWidgetsDeleted(null)
    }
}

/**
 * Botões do widget. Receiver NÃO exportado: os PendingIntents são
 * criados pelo próprio app, então outro app não consegue disparar
 * "pausar tudo" forjando o broadcast.
 */
class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> AutomationRuntime.pauseAll(context)
            ACTION_RESUME_ALL -> AutomationRuntime.resumeAll(context)
        }
    }

    companion object {
        const val ACTION_PAUSE_ALL =
            "com.deividpapps.fluxdl.action.WIDGET_PAUSE_ALL"
        const val ACTION_RESUME_ALL =
            "com.deividpapps.fluxdl.action.WIDGET_RESUME_ALL"
    }
}

object FluxWidgetUpdater {

    private const val TAG = "FluxDL"
    private const val PREFS = "flux_widget_summary"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastSignature: String? = null

    @Volatile
    private var lastUpdateElapsedMs = 0L

    // Freio do updateSoon: última COMPUTAÇÃO (antes de widgetItems/
    // readConditions/persistir), não última postagem.
    @Volatile
    private var lastComputeElapsedMs = 0L

    private val trailingLock = Any()
    private var trailingJob: Job? = null

    @Volatile
    private var lastPersistedSignature: String? = null

    // Cache de existência: snapshot (250 ms) não faz IPC
    // getAppWidgetIds; só update forçado/provider re-consulta,
    // e remoção invalida na hora.
    @Volatile
    private var cachedIds: IntArray? = null

    @Volatile
    private var cachedIdsElapsedMs = 0L

    fun onProviderUpdate(context: Context, ids: IntArray) {
        cachedIds = ids.copyOf()
        cachedIdsElapsedMs = SystemClock.elapsedRealtime()
        update(context, force = true)
        refreshFromPersisted(context)
    }

    fun onWidgetsDeleted(ids: IntArray?) {
        cachedIds = if (ids == null) {
            intArrayOf()
        } else {
            cachedIds?.filterNot { it in ids }?.toIntArray()
                ?: intArrayOf()
        }
        cachedIdsElapsedMs = SystemClock.elapsedRealtime()
        lastSignature = null
    }

    /**
     * Update forçado pós-morte: sobe os motores persistidos (HTTP,
     * segmentos, torrent só se persistido) e republica. NÃO marca
     * autoritativo por decreto: se algum motor falhar ao subir/
     * listar, o resumo é parcial, não sobrescreve o persistido e
     * a exibição cai para o último resumo real quando o fresco
     * vem vazio (ver widgetAuthoritative/widgetDisplaySummary).
     */
    fun refreshFromPersisted(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching {
                DownloadRuntime.prepare(app)
                DownloadRuntime.init(app)
                SegmentRuntime.startIfPersisted(app).join()
                TorrentRuntime.startIfPersisted(app).join()
                AutomationRuntime.evaluate(app)
            }.onFailure {
                Log.w(TAG, "subir motores p/ widget falhou", it)
            }
            update(app, force = true)
        }
    }

    /** Chamado dos snapshots dos motores (barato quando sem widget). */
    fun updateSoon(context: Context) = update(context, force = false)

    fun update(
        context: Context,
        force: Boolean = false
    ) {
        val app = context.applicationContext
        // Sem widget conhecido: snapshot nem agenda trailing
        // (provider/onEnabled forçam e atualizam o cache ao surgir).
        if (!force && cachedIds?.isEmpty() == true) return
        // Freio ANTES de computar qualquer coisa (widgetItems,
        // readConditions, persistir, IPC de ids): snapshot a cada
        // 250 ms não gera churn. Force fura; o estado final pousa
        // numa atualização trailing coalescida.
        val computeNow = SystemClock.elapsedRealtime()
        if (widgetUpdateBraked(
                computeNow, lastComputeElapsedMs, force
            )
        ) {
            synchronized(trailingLock) {
                if (trailingJob?.isActive != true) {
                    val waitMs = 1_500L -
                        (computeNow - lastComputeElapsedMs)
                    trailingJob = scope.launch {
                        delay(waitMs.coerceAtLeast(1L))
                        update(app, force = true)
                    }
                }
            }
            return
        }
        lastComputeElapsedMs = computeNow
        try {
            val manager = AppWidgetManager.getInstance(app)
            val ids = resolveIds(app, manager, force)
            if (ids.isEmpty()) return
            DownloadRuntime.prepare(app)
            val fresh = widgetSummary(AutomationRuntime.widgetItems(app))
            // Autoritativo só com os três motores listados sem
            // erro; resumo parcial nunca sobrescreve o persistido.
            val freshAuthoritative = widgetAuthoritative(
                httpReady = DownloadRuntime.engineState.value ==
                    EngineState.READY,
                segmentLoadedOk =
                    SegmentRuntime.loadAuthoritative.value,
                torrentListedOk = TorrentRuntime.listedOk.value,
                torrentLoadError =
                    TorrentRuntime.loadError.value != null
            )
            val (summary, speedKnown) = widgetDisplaySummary(
                fresh, freshAuthoritative, loadPersistedSummary(app)
            )
            // Assinatura sem velocidade: contagem muda = atualiza já;
            // só velocidade mudando respeita o teto de 15 s.
            val signature = listOf(
                summary.activeCount, summary.queuedCount,
                summary.waitingCount, summary.pausedCount,
                summary.canPauseAll, summary.canResumeAll, speedKnown
            ).joinToString(":")
            val now = SystemClock.elapsedRealtime()
            if (!force && signature == lastSignature &&
                now - lastUpdateElapsedMs < 15_000
            ) {
                return
            }
            lastSignature = signature
            lastUpdateElapsedMs = now
            // Persiste só autoritativo e só quando as contagens
            // mudaram (velocidade não persiste): sem churn de prefs.
            if (freshAuthoritative &&
                signature != lastPersistedSignature
            ) {
                persistSummary(app, fresh)
                lastPersistedSignature = signature
            }

            val views = RemoteViews(app.packageName, R.layout.widget_flux)
            val speedText = when {
                !speedKnown && summary.activeCount > 0 ->
                    app.getString(R.string.widget_updating)
                summary.activeCount > 0 &&
                    summary.totalUploadBps > 0 -> app.getString(
                    R.string.widget_speed_down_up,
                    formatSpeed(summary.totalSpeedBps),
                    formatSpeed(summary.totalUploadBps)
                )
                summary.activeCount > 0 ->
                    formatSpeed(summary.totalSpeedBps)
                else -> app.getString(R.string.widget_idle)
            }
            views.setTextViewText(R.id.widget_speed, speedText)
            views.setTextViewText(
                R.id.widget_summary,
                app.resources.getQuantityString(
                    R.plurals.widget_active_plural,
                    summary.activeCount,
                    summary.activeCount
                ) + if (summary.queuedCount > 0) {
                    " • " + app.getString(
                        R.string.widget_queued, summary.queuedCount
                    )
                } else {
                    ""
                }
            )
            val secondary = when {
                summary.waitingCount > 0 -> app.getString(
                    R.string.widget_waiting, summary.waitingCount
                )
                summary.pausedCount > 0 -> app.getString(
                    R.string.widget_paused, summary.pausedCount
                )
                else -> app.getString(R.string.widget_no_waiting)
            }
            views.setTextViewText(R.id.widget_secondary, secondary)
            views.setContentDescription(
                R.id.widget_root,
                app.getString(
                    R.string.widget_content_description,
                    summary.activeCount,
                    speedText,
                    secondary
                )
            )

            val openApp = PendingIntent.getActivity(
                app, 4301,
                Intent(app, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openApp)
            views.setOnClickPendingIntent(
                R.id.widget_pause_all,
                actionPendingIntent(
                    app, WidgetActionReceiver.ACTION_PAUSE_ALL, 4302
                )
            )
            views.setOnClickPendingIntent(
                R.id.widget_resume_all,
                actionPendingIntent(
                    app, WidgetActionReceiver.ACTION_RESUME_ALL, 4303
                )
            )
            views.setBoolean(
                R.id.widget_pause_all, "setEnabled", summary.canPauseAll
            )
            views.setBoolean(
                R.id.widget_resume_all, "setEnabled", summary.canResumeAll
            )
            views.setFloat(
                R.id.widget_pause_all, "setAlpha",
                if (summary.canPauseAll) 1f else 0.45f
            )
            views.setFloat(
                R.id.widget_resume_all, "setAlpha",
                if (summary.canResumeAll) 1f else 0.45f
            )
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        } catch (e: Exception) {
            Log.w(TAG, "atualizar widget falhou", e)
        }
    }

    private fun resolveIds(
        app: Context,
        manager: AppWidgetManager,
        force: Boolean
    ): IntArray {
        val cached = cachedIds
        val now = SystemClock.elapsedRealtime()
        if (!force && cached != null &&
            now - cachedIdsElapsedMs < 5 * 60_000L
        ) {
            return cached
        }
        val ids = manager.getAppWidgetIds(
            ComponentName(app, FluxWidgetProvider::class.java)
        )
        cachedIds = ids.copyOf()
        cachedIdsElapsedMs = now
        return ids
    }

    private fun persistSummary(app: Context, summary: WidgetSummary) {
        runCatching {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt("active", summary.activeCount)
                .putInt("queued", summary.queuedCount)
                .putInt("waiting", summary.waitingCount)
                .putInt("paused", summary.pausedCount)
                .putBoolean("canPause", summary.canPauseAll)
                .putBoolean("canResume", summary.canResumeAll)
                .apply()
        }
    }

    private fun loadPersistedSummary(app: Context): WidgetSummary? =
        runCatching {
            val prefs = app.getSharedPreferences(
                PREFS, Context.MODE_PRIVATE
            )
            if (!prefs.contains("active")) return null
            WidgetSummary(
                activeCount = prefs.getInt("active", 0),
                queuedCount = prefs.getInt("queued", 0),
                waitingCount = prefs.getInt("waiting", 0),
                pausedCount = prefs.getInt("paused", 0),
                totalSpeedBps = 0L,
                canPauseAll = prefs.getBoolean("canPause", false),
                canResumeAll = prefs.getBoolean("canResume", false)
            )
        }.getOrNull()

    private fun actionPendingIntent(
        app: Context,
        action: String,
        requestCode: Int
    ): PendingIntent = PendingIntent.getBroadcast(
        app, requestCode,
        Intent(app, WidgetActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}
