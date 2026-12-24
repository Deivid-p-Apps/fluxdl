package com.deividpapps.fluxdl.service

import android.content.Context
import android.os.Environment
import android.util.Log
import com.deividpapps.fluxdl.core.TorrentEngine
import com.deividpapps.fluxdl.core.TorrentPreview
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.TorrentActivityState
import com.deividpapps.fluxdl.data.isTorrentActive
import com.deividpapps.fluxdl.data.torrentNotificationPeers
import com.deividpapps.fluxdl.data.updateTorrentActivity
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dono único do `TorrentEngine` Rust (librqbit), separado do motor
 * HTTP: quem só usa download comum nunca sobe sessão torrent, DHT ou
 * listener. A sessão Rust também é preguiçosa (primeiro uso).
 *
 * Saída: pasta do app em `Android/data/.../files/Download/Torrent`
 * (filesystem comum — o modelo da librqbit; SAF/MediaStore por fd não
 * se aplica). A tela declara o caminho; nada é escondido.
 */
object TorrentRuntime {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var engine: TorrentEngine? = null
    private var pollingStarted = false

    @Volatile
    private var screenVisible = false

    private val _snapshots = MutableStateFlow<List<TorrentSnapshot>>(emptyList())
    val snapshots: StateFlow<List<TorrentSnapshot>> = _snapshots.asStateFlow()

    private val _loading = MutableStateFlow(false)
    /** Sessão subindo/restaurando: tela mostra carregando, não vazio. */
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _loadError = MutableStateFlow<String?>(null)
    /** Falha ao subir/restaurar a sessão (nunca silêncio). */
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    private val refreshLock = Any()

    // Tempo ativo/semeando medido nesta sessão do app (a librqbit
    // não expõe): chave id+infoHash, episódio novo não herda.
    private val activity =
        mutableMapOf<String, TorrentActivityState>()

    private val _listedOk = MutableStateFlow(false)

    /**
     * Última listagem da sessão deu certo (ou não há torrent
     * persistido: vazio autoritativo). Falha de listagem/restauração
     * volta a false: snapshot vazio por erro não prova ausência —
     * poda de espera e widget não confiam nele.
     */
    val listedOk: StateFlow<Boolean> = _listedOk.asStateFlow()

    private val _hasActive = MutableStateFlow(false)
    /** Torrent baixando/semeando: FGS/job não podem encerrar. */
    val hasActive: StateFlow<Boolean> = _hasActive.asStateFlow()

    /** Pasta onde os arquivos do torrent ficam (para declarar na UI). */
    fun outputDir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "Download")
        return File(base, "Torrent")
    }

    private fun engine(context: Context): TorrentEngine = synchronized(lock) {
        engine?.let { return it }
        val app = context.applicationContext
        val settings = DownloadRuntime.settingsStore?.current
        val created = TorrentEngine(
            File(app.filesDir, "torrent").absolutePath,
            outputDir(app).absolutePath,
            settings?.torrentDownloadBps ?: 0L,
            settings?.torrentUploadBps ?: 0L,
            settings?.torrentSeed ?: true
        )
        engine = created
        startPolling(app)
        created
    }

    private fun startPolling(appContext: Context) {
        synchronized(lock) {
            if (pollingStarted) return
            pollingStarted = true
        }
        scope.launch {
            while (true) {
                refreshNow(appContext)
                // Sem tela e sem torrent ativo, polling para: snapshot
                // completo a cada 5 s para sempre é bateria jogada fora.
                // Volta ao abrir a tela ou numa ação.
                if (!screenVisible && !_hasActive.value) {
                    synchronized(lock) { pollingStarted = false }
                    // Corrida: tela abriu durante o encerramento.
                    if (screenVisible) startPolling(appContext)
                    break
                }
                delay(1_000L)
            }
        }
    }

    private fun refreshNow(context: Context) {
        val current = synchronized(lock) { engine } ?: return
        // Serializado: polling + ação concorrentes não podem publicar
        // lista velha sobre a nova nem oscilar o hasActive.
        synchronized(refreshLock) {
            runCatching { current.list(includeFiles = screenVisible) }
                .onSuccess { rawList ->
                    val nowMs = System.currentTimeMillis()
                    val seenKeys = rawList.map {
                        "${it.id}:${it.infoHash.lowercase()}"
                    }.toSet()
                    activity.keys.retainAll(seenKeys)
                    val list = rawList.map { snap ->
                        val key = "${snap.id}:${snap.infoHash.lowercase()}"
                        val state = updateTorrentActivity(
                            activity[key], snap.status, nowMs
                        )
                        activity[key] = state
                        snap.copy(
                            activeSeconds = state.activeSeconds,
                            seedingSeconds = state.seedingSeconds
                        )
                    }
                    _snapshots.value = list
                    _loadError.value = null
                    _listedOk.value = true
                    val active = list.any { isTorrentActive(it.status) }
                    _hasActive.value = active
                    FluxWidgetUpdater.updateSoon(context)
                    AutomationRuntime.evaluateSoon(context)
                    if (active) DownloadRuntime.ensureBackground(context)
                }
                .onFailure {
                    Log.w("FluxDL", "torrent list falhou", it)
                    _loadError.value =
                        com.deividpapps.fluxdl.data.torrentErrorText(it)
                    // Sessão quebrada não segura FGS/job para sempre:
                    // snapshot LIVE velho também sai (o FGS decide
                    // pelo snapshot do combine).
                    _hasActive.value = false
                    _snapshots.value = emptyList()
                    _listedOk.value = false
                }
        }
    }

    /** Resumo para a notificação de background (null = nada ativo). */
    fun notificationSummary(
        torrents: List<TorrentSnapshot> = _snapshots.value
    ): String? {
        val active = torrents.filter { isTorrentActive(it.status) }
        if (active.isEmpty()) return null
        val first = active.first()
        val speed = active.sumOf { it.downloadBps + it.uploadBps }
        return if (active.size == 1) {
            // INITIALIZING sem stats.live: "peers —", não zero.
            "${first.name} • ${com.deividpapps.fluxdl.data.formatSpeed(speed)}" +
                " • " + torrentNotificationPeers(
                    first.peersLive, first.fetchedBytes
                )
        } else {
            "${active.size} torrents • " +
                com.deividpapps.fluxdl.data.formatSpeed(speed)
        }
    }

    /**
     * Retomada após boot/morte do processo: só sobe a sessão se já
     * existe persistência (quem nunca usou torrent não paga nada).
     */
    fun startIfPersisted(
        context: Context,
        gateAfterRestore: Boolean = true
    ): kotlinx.coroutines.Job {
        val app = context.applicationContext
        return scope.launch {
            // Checagem de persistência em IO, nunca na main thread
            // (Application.onCreate chama isto a cada abertura).
            if (!hasPersistedTorrents(app)) {
                // Sem persistido e sem sessão: vazio autoritativo.
                if (synchronized(lock) { engine } == null) {
                    _listedOk.value = true
                }
                return@launch
            }
            _loading.value = true
            runCatching { engine(app) }
                .onFailure {
                    Log.w("FluxDL", "torrent restore falhou", it)
                    _loadError.value =
                        com.deividpapps.fluxdl.data.torrentErrorText(it)
                    _listedOk.value = false
                }
            refreshNow(app)
            _loading.value = false
            // Gate pós-restore: a sessão librqbit retoma torrent que
            // estava vivo na morte do processo; avaliar já pausa o
            // bloqueado/segurado antes de qualquer ensureBackground.
            // (Quem já chama de dentro da avaliação passa false: ela
            // mesma pausa logo em seguida, sem recursão no mutex.)
            if (gateAfterRestore) {
                runCatching { AutomationRuntime.evaluate(app) }
                    .onFailure {
                        Log.w("FluxDL", "gate torrent pós-restore falhou", it)
                    }
            }
            if (_hasActive.value) {
                DownloadRuntime.ensureBackground(app, force = true)
            }
        }
    }

    /**
     * Há torrent persistido de verdade? Pasta com arquivo vazio/depois
     * de excluir todos não ressuscita DHT a cada abertura do app.
     */
    fun hasPersistedTorrents(context: Context): Boolean {
        val sessionDir = File(context.filesDir, "torrent/session")
        val files = sessionDir.listFiles() ?: return false
        return files.any { file ->
            file.isFile && file.length() > 2 && runCatching {
                // Só o começo do arquivo: JSON de sessão pode crescer.
                val head = file.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    val read = input.read(buffer)
                    if (read <= 0) "" else String(buffer, 0, read)
                }
                head.contains("info_hash") || head.contains("magnet")
            }.getOrDefault(false)
        }
    }

    /** Tela de torrents aberta: sobe a sessão (restaura persistidos). */
    fun onScreenVisible(context: Context, visible: Boolean) {
        screenVisible = visible
        if (visible) {
            val app = context.applicationContext
            scope.launch {
                // Abrir a tela NÃO sobe sessão/DHT sem consentimento:
                // só restaura se já há torrent persistido; sessão nova
                // nasce na prévia/adicionar (toque explícito).
                if (synchronized(lock) { engine } == null &&
                    !hasPersistedTorrents(app)
                ) {
                    _snapshots.value = emptyList()
                    _listedOk.value = true
                    return@launch
                }
                _loading.value = true
                runCatching { engine(app) }
                    .onFailure {
                        Log.w("FluxDL", "torrent engine falhou", it)
                        _loadError.value =
                            com.deividpapps.fluxdl.data.torrentErrorText(it)
                        _listedOk.value = false
                    }
                refreshNow(app)
                _loading.value = false
                // Polling pode ter parado (tela fechada sem ativo).
                synchronized(lock) { engine }?.let { startPolling(app) }
            }
        }
    }

    suspend fun preview(
        context: Context,
        source: String,
        torrentBytes: ByteArray?
    ): TorrentPreview = withContext(Dispatchers.IO) {
        engine(context).preview(source, torrentBytes)
    }

    suspend fun add(
        context: Context,
        source: String,
        torrentBytes: ByteArray?,
        onlyFiles: List<Int>,
        startPaused: Boolean
    ): TorrentSnapshot = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        // Gate de automação na adição: fora da janela/bateria nasce
        // pausado esperando (torrent não segue somente Wi-Fi).
        val gateBlock = AutomationRuntime.gateBlockForNew(app, true)
        val snap = engine(context).add(
            source, torrentBytes, onlyFiles,
            startPaused || gateBlock != null
        )
        refreshNow(app)
        if (gateBlock != null && !startPaused) {
            val key = com.deividpapps.fluxdl.data.torrentItemKey(snap.id)
            // Re-add de item ANYTIME: bloqueio real é null e a
            // avaliação retoma; só marca espera se bloqueado de fato.
            val realBlock = AutomationRuntime.gateBlockFor(app, key, true)
            if (realBlock != null) {
                AutomationRuntime.markHeld(app, key, realBlock)
            } else {
                AutomationRuntime.evaluateSoon(app, force = true)
            }
        }
        snap
    }

    suspend fun pause(
        context: Context,
        id: Long,
        manual: Boolean = true
    ) {
        // Pausa da automação não limpa a espera que ela cria.
        if (manual) {
            AutomationRuntime.clearHeld(
                context, com.deividpapps.fluxdl.data.torrentItemKey(id)
            )
        }
        io(context) { it.pause(id) }
    }

    suspend fun resume(context: Context, id: Long) = io(context) { it.resume(id) }

    suspend fun delete(context: Context, id: Long, deleteFiles: Boolean) {
        AutomationRuntime.clearItem(
            context, com.deividpapps.fluxdl.data.torrentItemKey(id)
        )
        io(context) { it.delete(id, deleteFiles) }
    }

    suspend fun updateOnlyFiles(context: Context, id: Long, onlyFiles: List<Int>) =
        io(context) { it.updateOnlyFiles(id, onlyFiles) }

    private suspend fun io(context: Context, block: (TorrentEngine) -> Unit) {
        withContext(Dispatchers.IO) {
            block(engine(context))
            refreshNow(context.applicationContext)
        }
    }

    /** Aplica seed/limites das configurações (se a sessão já subiu). */
    /** Aplica e espera (seed antes de retomar, sem corrida). */
    suspend fun applySettingsNow() {
        val settings = DownloadRuntime.settingsStore?.current ?: return
        val current = synchronized(lock) { engine } ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                current.setSeedEnabled(settings.torrentSeed)
                current.setLimits(
                    settings.torrentDownloadBps, settings.torrentUploadBps
                )
            }.onFailure { Log.w("FluxDL", "torrent settings falhou", it) }
        }
    }

    fun applySettings() {
        val settings = DownloadRuntime.settingsStore?.current ?: return
        val current = synchronized(lock) { engine } ?: return
        // Fora da main thread: toggle/tecla nunca esperam o motor.
        scope.launch {
            runCatching {
                current.setSeedEnabled(settings.torrentSeed)
                current.setLimits(
                    settings.torrentDownloadBps, settings.torrentUploadBps
                )
            }.onFailure { Log.w("FluxDL", "torrent settings falhou", it) }
        }
    }
}
