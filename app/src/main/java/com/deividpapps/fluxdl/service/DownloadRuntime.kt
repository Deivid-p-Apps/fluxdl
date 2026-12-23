package com.deividpapps.fluxdl.service

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.deividpapps.fluxdl.core.DownloadListener
import com.deividpapps.fluxdl.core.DownloadSnapshot
import com.deividpapps.fluxdl.core.Engine
import com.deividpapps.fluxdl.data.DownloadRepository
import com.deividpapps.fluxdl.data.EngineRepository
import com.deividpapps.fluxdl.data.OutputTargets
import com.deividpapps.fluxdl.data.SettingsStore
import com.deividpapps.fluxdl.data.wifiResumeRetryDelayMs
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

    // Retry da retomada por Wi-Fi (rodada 4): falhas seguidas e
    // instante da próxima tentativa por id (relógio MONOTÔNICO,
    // SystemClock.elapsedRealtime — rodada 5: currentTimeMillis é
    // relógio de parede e um ajuste para trás atrasava a retomada
    // pelo tamanho do ajuste), sempre sob o lock de
    // wifiPausedIds. Falha permanente (grant SAF revogado) retentava
    // a cada 10 s para sempre segurando esse lock (atrasando
    // pausa/cancel manual) e logando; agora backoff com teto e
    // desistência após 20 tentativas (wifiResumeRetryDelayMs) —
    // o item fica PAUSED p/ retomada manual.
    private val wifiResumeFailures = mutableMapOf<String, Int>()
    private val wifiResumeNextTryElapsedMs = mutableMapOf<String, Long>()

    // Terminais já tratados (markComplete/markFailed): snapshot
    // COMPLETED/FAILED repetido não refaz IPC no MediaStore.
    // terminalInFlightIds (mesmo lock) evita loops de retry
    // duplicados de snapshots terminais simultâneos.
    private val terminalHandledIds = linkedSetOf<String>()
    private val terminalInFlightIds = mutableSetOf<String>()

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
            onDeleted = { id -> removeSnapshot(id) },
            onManualPauseOrCancel = { id ->
                synchronized(wifiPausedIds) {
                    wifiPausedIds.remove(id)
                    wifiResumeFailures.remove(id)
                    wifiResumeNextTryElapsedMs.remove(id)
                }
            }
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
            val anyPending = _snapshots.value.any { isPendingStatus(it.status) } ||
                SegmentRuntime.hasActive.value
            val backgroundDue = if (anyPending) {
                System.currentTimeMillis() - lastBackgroundEnsureMs >= 5_000
            } else {
                backgroundEnsured
            }
            if (!backgroundDue) return
        }
        scope.launch {
            if (terminal) {
                val key = snapshot.id + ":" + snapshot.status
                val claimed = synchronized(terminalHandledIds) {
                    key !in terminalHandledIds &&
                        terminalInFlightIds.add(key)
                }
                if (claimed) {
                    try {
                    // Dedupe só DEPOIS do sucesso: marcar antes (como
                    // era) fazia uma falha transitória do MediaStore
                    // nunca ser retentada na sessão e o arquivo ficar
                    // IS_PENDING/invisível. Retry limitado aqui
                    // (snapshot terminal pode não se repetir); se
                    // ainda falhar, sem dedupe — um snapshot terminal
                    // futuro tenta de novo. O claim in-flight evita
                    // loops duplicados de snapshots simultâneos.
                    var marked: Boolean? = null
                    for (attempt in 0 until 3) {
                        if (attempt > 0) delay(2_000L * attempt)
                        // Status antes de cada tentativa (rodada 4):
                        // usuário pode retentar um FAILED dentro da
                        // janela de retry (2 s + 4 s) e o markFailed
                        // atrasado punha IS_PENDING=0 com o download
                        // rodando de novo. A fonte é o snapshot
                        // PUBLICADO (_snapshots), não o motor: a
                        // janela residual é "até o próximo emit
                        // publicar o status novo", não milissegundos
                        // (rodada 5 — a frase antiga exagerava).
                        // Se não está mais no mesmo terminal
                        // (retomado, excluído, concluído), aborta sem
                        // dedupe: o próximo snapshot terminal trata
                        // o arquivo.
                        val currentStatus = _snapshots.value
                            .firstOrNull { it.id == snapshot.id }?.status
                        if (currentStatus != snapshot.status) {
                            marked = null
                            break
                        }
                        marked = if (snapshot.status == "COMPLETED") {
                            targets?.markComplete(snapshot.outputUri)
                        } else {
                            targets?.markFailed(snapshot.outputUri)
                        }
                        if (marked == true) break
                    }
                    if (marked == true) {
                        synchronized(terminalHandledIds) {
                            terminalHandledIds.add(key)
                            while (terminalHandledIds.size > 512) {
                                terminalHandledIds.remove(
                                    terminalHandledIds.first()
                                )
                            }
                        }
                    } else if (
                        _snapshots.value
                            .firstOrNull { it.id == snapshot.id }?.status ==
                        snapshot.status
                    ) {
                        // Só loga falha se continua no mesmo terminal;
                        // abortado por mudança de status não é falha.
                        val markName = if (snapshot.status == "COMPLETED") {
                            "markComplete"
                        } else {
                            "markFailed"
                        }
                        Log.w(
                            "FluxDL",
                            "$markName falhou para ${snapshot.id}: " +
                                "arquivo pode ficar pendente no MediaStore"
                        )
                    }
                    } finally {
                        synchronized(terminalHandledIds) {
                            terminalInFlightIds.remove(key)
                        }
                    }
                }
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
        synchronized(wifiPausedIds) {
            wifiPausedIds.remove(id)
            wifiResumeFailures.remove(id)
            wifiResumeNextTryElapsedMs.remove(id)
        }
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
        }.onFailure { err -> Log.w("FluxDL", "refresh de snapshots falhou", err) }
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
        val appContext = context.applicationContext
        // Torrent/HLS ativos também mantêm o processo vivo (frentes
        // separadas, mesmo mecanismo de background — sem duplicar
        // FGS/job).
        val anyPending = _snapshots.value.any { isPendingStatus(it.status) } ||
            TorrentRuntime.hasActive.value ||
            SegmentRuntime.hasActive.value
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
        // Torrent não segue o "somente Wi-Fi" do HTTP (declarado na
        // tela/README): com torrent ativo, o job não pode exigir Wi-Fi
        // senão o processo morre na rede móvel com torrent baixando.
        val wifiOnly = (settingsStore?.current?.wifiOnly ?: false) &&
            !TorrentRuntime.hasActive.value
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
        // Sem "somente Wi-Fi" e ninguém pausado por ele: nada a fazer
        // (nem IPC de rede a cada 10 s para sempre).
        val hasWifiPaused = synchronized(wifiPausedIds) {
            wifiPausedIds.isNotEmpty()
        }
        if (!settings.wifiOnly && !hasWifiPaused) return
        val onWifi = isOnWifi(context)
        if (settings.wifiOnly && !onWifi) {
            synchronized(wifiPausedIds) {
                for (snap in _snapshots.value) {
                    if (snap.status == "DOWNLOADING") {
                        val paused = runCatching {
                            e.pauseDownload(snap.id)
                        }.onFailure { err ->
                            Log.w("FluxDL", "pausa por Wi-Fi falhou para ${snap.id}", err)
                        }.isSuccess
                        if (paused) {
                            wifiPausedIds.add(snap.id)
                            // Episódio novo zera o orçamento SEMPRE,
                            // mesmo com o id já no conjunto (rodada
                            // 5): id presente + status DOWNLOADING
                            // significa que ele saiu do PAUSED por
                            // fora (retomada manual) e está sendo
                            // re-pausado — herdar falhas/nextTry do
                            // episódio anterior fazia desistir cedo.
                            // Snapshot atrasado repetindo a pausa do
                            // mesmo episódio só zera contadores que
                            // ainda não começaram (tentativas só
                            // acontecem com Wi-Fi de volta, quando o
                            // status já é PAUSED e este ramo não roda).
                            wifiResumeFailures.remove(snap.id)
                            wifiResumeNextTryElapsedMs.remove(snap.id)
                        }
                    }
                }
            }
        } else if (onWifi || !settings.wifiOnly) {
            // Wi-Fi voltou (ou o usuário desligou "somente Wi-Fi"):
            // retoma SÓ quem continua PAUSED. Checagem + resume sob o
            // MESMO lock que pausa/cancelamento manual usa para tirar
            // o id da lista (onManualPauseOrCancel roda antes da ação
            // no motor): sem isso havia janela snapshot->resume em
            // que um cancel manual no meio era ressuscitado pelo
            // resume (o motor aceita CANCELLED p/ o toque manual).
            // Com o lock, ou o manual tirou o id antes (não retoma),
            // ou ele espera e a ação dele é a última palavra. O motor
            // ainda recusa resume de COMPLETED (defesa em
            // profundidade p/ snapshot atrasado). Segurar o lock
            // durante o resume só atrasa pausa/cancel em IO, nunca a
            // main; o callback de snapshot não pega este lock.
            val repo = repository(context)
            synchronized(wifiPausedIds) {
                // Id só sai da lista após resume com sucesso (ou se
                // não está mais PAUSED: ação manual/exclusão já
                // decidiu). Limpar tudo antes (como era) fazia uma
                // falha transitória — fd SAF indisponível no
                // requiredFd — nunca ser retentada: o download
                // ficava pausado com Wi-Fi de volta. Mantido na
                // lista, retenta com backoff (10 s dobrando até
                // 5 min, teto de 20 tentativas — rodada 4): falha
                // permanente não retenta a cada 10 s para sempre
                // segurando este lock e logando. Ao desistir, o id
                // sai da lista e o item fica PAUSED p/ retomada
                // manual; pausa/cancel manual e exclusão tiram o id
                // pelos caminhos próprios.
                // Monotônico: ajuste do relógio de parede não
                // atrasa nem antecipa a próxima tentativa.
                val nowMs = SystemClock.elapsedRealtime()
                for (id in wifiPausedIds.toList()) {
                    val status = _snapshots.value
                        .firstOrNull { it.id == id }?.status
                    if (status != "PAUSED") {
                        wifiPausedIds.remove(id)
                        wifiResumeFailures.remove(id)
                        wifiResumeNextTryElapsedMs.remove(id)
                        continue
                    }
                    if (nowMs < (wifiResumeNextTryElapsedMs[id] ?: 0L)) continue
                    val resumeResult = runCatching { repo.resume(id) }
                    if (resumeResult.isSuccess) {
                        wifiPausedIds.remove(id)
                        wifiResumeFailures.remove(id)
                        wifiResumeNextTryElapsedMs.remove(id)
                    } else {
                        val failures = (wifiResumeFailures[id] ?: 0) + 1
                        val delayMs = wifiResumeRetryDelayMs(failures)
                        if (delayMs == null) {
                            Log.w(
                                "FluxDL",
                                "retomada por Wi-Fi desistiu para $id " +
                                    "após $failures falhas; fica pausado"
                            )
                            wifiPausedIds.remove(id)
                            wifiResumeFailures.remove(id)
                            wifiResumeNextTryElapsedMs.remove(id)
                        } else {
                            // Log só na 1ª falha e ao desistir: as
                            // intermediárias são o mesmo erro.
                            if (failures == 1) {
                                Log.w(
                                    "FluxDL",
                                    "retomada por Wi-Fi falhou para $id; " +
                                        "retentando com backoff",
                                    resumeResult.exceptionOrNull()
                                )
                            }
                            wifiResumeFailures[id] = failures
                            wifiResumeNextTryElapsedMs[id] = nowMs + delayMs
                        }
                    }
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
