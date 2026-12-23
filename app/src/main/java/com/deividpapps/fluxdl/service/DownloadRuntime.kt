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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dono único do motor Rust no processo: cria o [Engine] UniFFI, mantém a
 * lista de fotografias (StateFlow), aplica limites/widget de rede e garante
 * o trabalho em segundo plano (job UDT no Android 14+, FGS antes disso).
 */
enum class EngineState { LOADING, READY, FAILED }

object DownloadRuntime {

    @Volatile
    var engine: Engine? = null
        private set

    private val _engineState = MutableStateFlow(EngineState.LOADING)
    val engineState: StateFlow<EngineState> = _engineState.asStateFlow()

    // Reivindicação da subida do motor: quem ganha o CAS é o único a
    // inicializar; os demais ou esperam (init, thread de fundo) ou só
    // registram a intenção (initAsync, pode vir da main no retry).
    // Fica true após READY; volta a false só após FAILED publicado.
    private val initStarted = AtomicBoolean(false)

    // Lock só do prepare(): chamado da composição, NÃO pode esperar o
    // init() (carga nativa/SQLite/SAF) terminar. Antes os dois eram
    // @Synchronized no mesmo objeto e a main ficava bloqueada no
    // monitor durante toda a subida do motor.
    private val prepareLock = Any()

    @Volatile
    private var prepared = false

    @Volatile
    var settingsStore: SettingsStore? = null
        private set

    @Volatile
    private var targets: OutputTargets? = null

    @Volatile
    private var appContext: Context? = null

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _snapshots = MutableStateFlow<List<DownloadSnapshot>>(emptyList())
    val snapshots: StateFlow<List<DownloadSnapshot>> = _snapshots.asStateFlow()

    private val byId = linkedMapOf<String, DownloadSnapshot>()

    // Ids excluídos nesta sessão: snapshot tardio (worker terminando,
    // pause/cancel durante o delete) nunca ressuscita o fantasma.
    // Id é UUID único, nunca reusado; teto evita crescer sem limite.
    private val removedIds = linkedSetOf<String>()
    private val wifiPausedIds = mutableSetOf<String>()

    @Volatile
    private var lastBackgroundEnsureMs = 0L

    /**
     * Parte barata e síncrona (visibilidade, settings, canal). O motor em
     * si — carga nativa, SQLite, listagem e retomada de cada item na fila
     * com abertura de fd SAF — NÃO roda aqui: era o gargalo de abertura do
     * app na main thread (Application.onCreate chamava init direto).
     */
    fun prepare(context: Context) {
        // Fast-path: já preparado (Application.onCreate) => nem entra no
        // lock nem refaz createChannel a cada chamada da UI.
        if (prepared) return
        synchronized(prepareLock) {
            if (prepared) return
            val appContext = context.applicationContext
            this.appContext = appContext
            // Antes de qualquer activity: visibilidade real p/ agendar UIDT.
            DownloadJobService.trackVisibility(appContext)
            if (settingsStore == null) settingsStore = SettingsStore(appContext)
            if (targets == null) targets = OutputTargets(appContext)
            DownloadNotifications.createChannel(appContext)
            prepared = true
        }
    }

    /**
     * Sobe o motor fora da main; a UI mostra loading até READY/FAILED.
     * Nunca bloqueia o chamador: o botão de retry chama da main e, se
     * um serviço já estiver subindo o motor, entrar num lock aqui
     * congelava a UI até a subida terminar. Quem perde o CAS delega a
     * espera para IO — init() lá espera a subida em curso e, se ela
     * falhar, faz a nova tentativa ele mesmo.
     */
    fun initAsync(context: Context) {
        prepare(context)
        val appContext = context.applicationContext
        if (initStarted.compareAndSet(false, true)) {
            _engineState.value = EngineState.LOADING
            scope.launch { initClaimed(appContext) }
        } else {
            scope.launch { init(appContext) }
        }
    }

    /**
     * Nova tentativa após FAILED (botão na tela de erro): sem isto, uma
     * falha transitória na subida deixava o app inutilizável até matar o
     * processo. Seguro repetir: init() descarta o engine parcial com
     * shutdown antes de recriar sobre o mesmo DB.
     */
    fun retryInit(context: Context) {
        if (_engineState.value != EngineState.FAILED) return
        initAsync(context)
    }

    /**
     * Bloqueante: só de thread de fundo (serviços/receivers/repositório em
     * IO). Quem chama da UI usa [initAsync] + [engineState].
     */
    fun init(context: Context): Engine? {
        val appContext = context.applicationContext
        while (true) {
            // Só devolve motor pronto: o fast-path antigo retornava o
            // engine ainda pela metade (atribuído antes de listDownloads
            // e do loop de retomada), e uma pausa nesse instante era
            // desfeita pelo resumeDownload do próprio init.
            if (_engineState.value == EngineState.READY) {
                engine?.let { return it }
            }
            if (initStarted.compareAndSet(false, true)) {
                _engineState.value = EngineState.LOADING
                return initClaimed(appContext)
            }
            // Outra thread está subindo: espera sem segurar lock
            // nenhum. Se a subida falhar, o loop reivindica e tenta
            // de novo nesta thread, como no @Synchronized antigo.
            try {
                Thread.sleep(25)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return engine?.takeIf {
                    _engineState.value == EngineState.READY
                }
            }
        }
    }

    /** Sobe o motor; só quem ganhou o CAS de [initStarted] entra aqui. */
    private fun initClaimed(appContext: Context): Engine? {
        if (_engineState.value == EngineState.READY) return engine
        prepare(appContext)
        var created: Engine? = null
        try {
            val listener = object : DownloadListener {
                override fun onSnapshot(snapshot: DownloadSnapshot) {
                    // Callback protegido: exceção aqui nunca derruba o
                    // worker do motor que emitiu o snapshot.
                    runCatching { onSnapshotInternal(appContext, snapshot) }
                        .onFailure { Log.w("FluxDL", "callback de snapshot falhou", it) }
                }
            }
            val dbFile = File(appContext.filesDir, "fluxdl.db")
            created = Engine(dbPath = dbFile.absolutePath, listener = listener)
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
            _engineState.value = EngineState.READY
            Log.i("FluxDL", "Motor Rust iniciado com ${initial.size} download(s)")
        } catch (t: Throwable) {
            Log.e("FluxDL", "Falha ao iniciar motor Rust", t)
            // Engine parcial não pode ficar vivo sobre o mesmo DB:
            // shutdown cancela workers/runtime antes de soltar a
            // referência, senão o retry criaria um segundo motor
            // disputando os mesmos downloads.
            engine = null
            created?.let { partial ->
                runCatching { partial.shutdown() }
                    .onFailure { Log.w("FluxDL", "shutdown do motor parcial falhou", it) }
            }
            _engineState.value = EngineState.FAILED
            // Libera nova tentativa (retryInit/initAsync/serviço) só
            // depois de publicar FAILED: quem espera em init() não
            // pode reivindicar e pôr LOADING antes deste FAILED.
            initStarted.set(false)
        }
        return engine
    }

    /**
     * Repositório sempre válido: as ações (chamadas em IO) esperam o motor
     * subir em vez de a UI bloquear na criação ou receber repositório vazio
     * porque o init assíncrono ainda não terminou.
     */
    fun repository(context: Context): DownloadRepository {
        prepare(context)
        val appContext = context.applicationContext
        return EngineRepository(
            engineProvider = {
                init(appContext)
                    ?: throw IllegalStateException("Motor Rust indisponível neste aparelho")
            },
            targetsProvider = { targets ?: OutputTargets(appContext) },
            snapshots = _snapshots,
            onDeleted = { id -> removeSnapshot(id) }
        )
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
            }.onFailure { err ->
                Log.w("FluxDL", "setLimits falhou", err)
            }
        }
    }

    private fun onSnapshotInternal(context: Context, snapshot: DownloadSnapshot) {
        synchronized(byId) {
            if (snapshot.id in removedIds) return
            byId[snapshot.id] = snapshot
            publishLocked()
        }
        // MediaStore/IPC fora da thread de callback do Rust: bloquear ela
        // atrasava os próximos snapshots de progresso. Mas snapshot de
        // progresso comum (~250 ms/download) não lança coroutine só para
        // cair no freio de 5 s do ensureBackground: as mesmas portas dele
        // são checadas aqui antes, e ele recheca dentro (corrida benigna
        // no máximo lança uma coroutine a mais).
        val terminal = snapshot.status == "COMPLETED" ||
            snapshot.status == "FAILED"
        if (!terminal) {
            if (engine == null) return
            val anyPending = _snapshots.value.any { isPendingStatus(it.status) }
            val backgroundDue = if (anyPending) {
                System.currentTimeMillis() - lastBackgroundEnsureMs >= 5_000
            } else {
                backgroundEnsured
            }
            if (!backgroundDue) return
        }
        scope.launch {
            if (snapshot.status == "COMPLETED") {
                targets?.markComplete(snapshot.outputUri)
            } else if (snapshot.status == "FAILED") {
                targets?.markFailed(snapshot.outputUri)
            }
            ensureBackground(context)
        }
    }

    private fun publishLocked() {
        val sorted = byId.values.sortedWith(
            compareByDescending<DownloadSnapshot> { it.priority }
                .thenByDescending { it.createdAtMs }
        )
        _snapshots.value = sorted
    }

    /**
     * Remove o item excluído da lista publicada na hora. Era o bug do
     * fantasma: o motor não emite snapshot de remoção e byId só
     * inseria/atualizava, então o excluído continuava na Home/detalhes
     * até reiniciar o processo — e excluir de novo dava erro.
     */
    fun removeSnapshot(id: String) {
        val removed = synchronized(byId) {
            removedIds += id
            while (removedIds.size > 512) {
                removedIds.remove(removedIds.first())
            }
            val existed = byId.remove(id) != null
            if (existed) publishLocked()
            existed
        }
        synchronized(wifiPausedIds) { wifiPausedIds.remove(id) }
        if (removed) {
            // Último pendente excluído: background pode parar já.
            appContext?.let { ensureBackground(it, force = true) }
        }
    }

    fun refresh() {
        val e = engine ?: return
        runCatching {
            val list = e.listDownloads()
            synchronized(byId) {
                byId.clear()
                list.filterNot { it.id in removedIds }
                    .forEach { byId[it.id] = it }
                publishLocked()
            }
        }
    }

    /** Retoma itens pendentes (e pausados, no boot) se o usuário permitiu. */
    fun resumeIncomplete(context: Context, includePaused: Boolean) {
        init(context) ?: return
        val settings = settingsStore?.current ?: return
        if (!settings.autoResume) return
        val repo = repository(context)
        for (snap in _snapshots.value) {
            val should = snap.status == "QUEUED" ||
                (includePaused && snap.status == "PAUSED") ||
                (includePaused && snap.status == "FAILED")
            if (should) {
                runCatching { repo.resume(snap.id) }.onFailure { e ->
                    Log.w("FluxDL", "resumeIncomplete falhou para ${snap.id}", e)
                }
            }
        }
        ensureBackground(context, force = true)
    }

    /** Evita cancel/stopService a cada snapshot quando nada está rodando. */
    @Volatile
    private var backgroundEnsured = false

    /**
     * Garante o mecanismo que mantém o processo vivo com download pendente:
     * job UIDT no Android 14+ (com job comum de reserva quando o app não
     * está visível), foreground service antes disso. Chamado de callbacks
     * do motor a cada snapshot, daí o freio de 5 s; [force] fura o freio
     * em boot/ação de notificação/timeout do FGS, onde não haverá outro
     * snapshot tão cedo para tentar de novo.
     *
     * Nenhuma falha aqui pode derrubar quem chamou — mas toda falha é
     * logada: engolir em silêncio foi o que escondeu o ANR de background.
     */
    fun ensureBackground(context: Context, force: Boolean = false) {
        engine ?: return
        val appContext = context.applicationContext
        val anyPending = _snapshots.value.any { isPendingStatus(it.status) }
        if (!anyPending) {
            if (backgroundEnsured) {
                backgroundEnsured = false
                stopBackground(appContext)
            }
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastBackgroundEnsureMs < 5_000) return
        lastBackgroundEnsureMs = now
        backgroundEnsured = true
        val wifiOnly = settingsStore?.current?.wifiOnly ?: false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            DownloadJobService.schedule(appContext, wifiOnly)
        } else {
            try {
                val intent = Intent(appContext, DownloadForegroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appContext.startForegroundService(intent)
                } else {
                    appContext.startService(intent)
                }
            } catch (e: Exception) {
                // Android 12+: startForegroundService de background sem
                // isenção lança ForegroundServiceStartNotAllowedException.
                // O download segue no processo; o próximo snapshot/boot
                // tenta de novo. Logado, nunca silencioso.
                Log.w("FluxDL", "startForegroundService recusado", e)
            }
        }
    }

    fun stopBackground(context: Context) {
        val appContext = context.applicationContext
        DownloadJobService.cancel(appContext)
        try {
            appContext.stopService(
                Intent(appContext, DownloadForegroundService::class.java),
            )
        } catch (e: Exception) {
            Log.w("FluxDL", "stopService do FGS falhou", e)
        }
    }

    // ---------- Somente Wi-Fi ----------

    // Só é chamado pelo dono da reivindicação de init: flag simples basta.
    private var wifiWatcherStarted = false

    private fun startWifiWatcher(context: Context) {
        if (wifiWatcherStarted) return
        wifiWatcherStarted = true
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
                        runCatching { e.pauseDownload(snap.id) }.onFailure { err ->
                            Log.w("FluxDL", "pausa por Wi-Fi falhou para ${snap.id}", err)
                        }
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
            val repo = repository(context)
            for (id in toResume) {
                runCatching { repo.resume(id) }.onFailure { err ->
                    Log.w("FluxDL", "retomada por Wi-Fi falhou para $id", err)
                }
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
