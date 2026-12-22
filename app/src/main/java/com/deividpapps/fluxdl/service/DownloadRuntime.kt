package com.deividpapps.fluxdl.service

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import com.deividpapps.fluxdl.core.DownloadListener
import com.deividpapps.fluxdl.core.DownloadSnapshot
import com.deividpapps.fluxdl.core.Engine
import com.deividpapps.fluxdl.data.DownloadRepository
import com.deividpapps.fluxdl.data.EngineRepository
import com.deividpapps.fluxdl.data.OutputTargets
import com.deividpapps.fluxdl.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Dono único do motor Rust no processo: cria o [Engine] UniFFI, mantém a
 * lista de fotografias (StateFlow), aplica limites/widget de rede e garante
 * o trabalho em segundo plano (job UDT no Android 14+, FGS antes disso).
 */
object DownloadRuntime {

    @Volatile
    var engine: Engine? = null
        private set

    @Volatile
    var settingsStore: SettingsStore? = null
        private set

    @Volatile
    private var targets: OutputTargets? = null

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _snapshots = MutableStateFlow<List<DownloadSnapshot>>(emptyList())
    val snapshots: StateFlow<List<DownloadSnapshot>> = _snapshots.asStateFlow()

    private val byId = linkedMapOf<String, DownloadSnapshot>()
    private val wifiPausedIds = mutableSetOf<String>()

    @Volatile
    private var lastBackgroundEnsureMs = 0L

    @Synchronized
    fun init(context: Context): Engine? {
        engine?.let { return it }
        val appContext = context.applicationContext
        if (settingsStore == null) settingsStore = SettingsStore(appContext)
        if (targets == null) targets = OutputTargets(appContext)
        DownloadNotifications.createChannel(appContext)
        try {
            val listener = object : DownloadListener {
                override fun onSnapshot(snapshot: DownloadSnapshot) {
                    onSnapshotInternal(appContext, snapshot)
                }
            }
            val dbFile = File(appContext.filesDir, "fluxdl.db")
            val created = Engine(dbPath = dbFile.absolutePath, listener = listener)
            engine = created
            val initial = created.listDownloads()
            synchronized(byId) {
                byId.clear()
                initial.forEach { byId[it.id] = it }
                publishLocked()
            }
            applySettingsLimits()
            // O motor já recolocou na fila o que estava DOWNLOADING.
            // Refornecemos os fds dos itens de mídia/SAF aguardando destino.
            for (snap in initial) {
                if (snap.status == "QUEUED") {
                    val fd = targets?.openFd(snap.outputUri) ?: -1
                    try {
                        runCatching {
                            created.resumeDownload(snap.id, fd)
                        }.onFailure { err ->
                            Log.w(
                                "FluxDL",
                                "resumeDownload falhou para ${snap.id}: ${err.message}",
                                err
                            )
                        }
                    } finally {
                        closeFdQuietly(fd)
                    }
                }
            }
            startWifiWatcher(appContext)
            Log.i("FluxDL", "Motor Rust iniciado com ${initial.size} download(s)")
        } catch (t: Throwable) {
            Log.e("FluxDL", "Falha ao iniciar motor Rust", t)
            engine = null
        }
        return engine
    }

    fun repository(): DownloadRepository? {
        val e = engine ?: return null
        val t = targets ?: return null
        return EngineRepository(e, t, _snapshots)
    }

    /** O Rust duplica o fd; o fd original devolvido por openFd é fechado aqui. */
    private fun closeFdQuietly(fd: Int) {
        if (fd < 0) return
        try {
            android.os.ParcelFileDescriptor.adoptFd(fd).close()
        } catch (_: Exception) {
        }
    }

    fun applySettingsLimits() {
        val settings = settingsStore?.current ?: return
        val e = engine ?: return
        scope.launch {
            runCatching {
                e.setLimits(
                    settings.maxConcurrent,
                    settings.globalSpeedBps,
                    settings.proxy.ifBlank { null }
                )
            }
        }
    }

    private fun onSnapshotInternal(context: Context, snapshot: DownloadSnapshot) {
        synchronized(byId) {
            byId[snapshot.id] = snapshot
            publishLocked()
        }
        if (snapshot.status == "COMPLETED") {
            targets?.markComplete(snapshot.outputUri)
        } else if (snapshot.status == "FAILED") {
            targets?.markFailed(snapshot.outputUri)
        }
        ensureBackground(context)
    }

    private fun publishLocked() {
        val sorted = byId.values.sortedWith(
            compareByDescending<DownloadSnapshot> { it.priority }
                .thenByDescending { it.createdAtMs }
        )
        _snapshots.value = sorted
    }

    fun refresh() {
        val e = engine ?: return
        runCatching {
            val list = e.listDownloads()
            synchronized(byId) {
                byId.clear()
                list.forEach { byId[it.id] = it }
                publishLocked()
            }
        }
    }

    /** Retoma itens pendentes (e pausados, no boot) se o usuário permitiu. */
    fun resumeIncomplete(context: Context, includePaused: Boolean) {
        val e = init(context) ?: return
        val settings = settingsStore?.current ?: return
        if (!settings.autoResume) return
        val repo = repository() ?: return
        for (snap in _snapshots.value) {
            val should = snap.status == "QUEUED" ||
                (includePaused && snap.status == "PAUSED") ||
                (includePaused && snap.status == "FAILED")
            if (should) {
                runCatching { repo.resume(snap.id) }
            }
        }
        val _unused = e
        ensureBackground(context)
    }

    fun ensureBackground(context: Context) {
        engine ?: return
        val list = _snapshots.value
        val anyPending = list.any {
            it.status == "DOWNLOADING" || it.status == "VERIFYING" ||
                it.status == "QUEUED" || it.status == "SCHEDULED"
        }
        if (!anyPending) {
            stopBackground(context)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastBackgroundEnsureMs < 5_000) return
        lastBackgroundEnsureMs = now
        val wifiOnly = settingsStore?.current?.wifiOnly ?: false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            DownloadJobService.schedule(context.applicationContext, wifiOnly)
        } else {
            try {
                val intent = Intent(context, DownloadForegroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                // Restrição de background: o job/serviço tenta de novo na próxima.
            }
        }
    }

    /** Chamado pelo JobService do Android 14+: ali, quem notifica é o próprio job. */
    fun ensureForegroundFallback(context: Context) {
        // Nada adicional: DownloadJobService publica a notificação de progresso.
        val _ctx = context
    }

    fun stopBackground(context: Context) {
        DownloadJobService.cancel(context.applicationContext)
        try {
            context.stopService(Intent(context, DownloadForegroundService::class.java))
        } catch (_: Exception) {
        }
    }

    // ---------- Somente Wi-Fi ----------

    private var wifiWatcherStarted = false

    private fun startWifiWatcher(context: Context) {
        synchronized(this) {
            if (wifiWatcherStarted) return
            wifiWatcherStarted = true
        }
        scope.launch {
            while (true) {
                delay(10_000)
                evaluateWifi(context)
            }
        }
    }

    private fun evaluateWifi(context: Context) {
        val settings = settingsStore?.current ?: return
        val e = engine ?: return
        val onWifi = isOnWifi(context)
        if (settings.wifiOnly && !onWifi) {
            synchronized(wifiPausedIds) {
                for (snap in _snapshots.value) {
                    if (snap.status == "DOWNLOADING") {
                        runCatching { e.pauseDownload(snap.id) }
                        wifiPausedIds.add(snap.id)
                    }
                }
            }
        } else if (onWifi) {
            val toResume: List<String>
            synchronized(wifiPausedIds) {
                toResume = wifiPausedIds.toList()
                wifiPausedIds.clear()
            }
            val repo = repository() ?: return
            for (id in toResume) {
                runCatching { repo.resume(id) }
            }
        }
    }

    private fun isOnWifi(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Exception) {
            false
        }
    }
}
