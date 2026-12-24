package com.deividpapps.fluxdl.service

import android.content.Context
import android.os.Environment
import android.util.Log
import com.deividpapps.fluxdl.core.TorrentEngine
import com.deividpapps.fluxdl.core.TorrentPreview
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.TorrentActivityState
import com.deividpapps.fluxdl.data.TorrentQueueItem
import com.deividpapps.fluxdl.data.TorrentQueuePersistedState
import com.deividpapps.fluxdl.data.filterQueueActionsToExecute
import com.deividpapps.fluxdl.data.mergeTorrentQueueState
import com.deividpapps.fluxdl.data.mergeUploadedAccumulator
import com.deividpapps.fluxdl.data.queueResumeBackoffMs
import com.deividpapps.fluxdl.data.TorrentUploadedState
import com.deividpapps.fluxdl.data.TorrentWaitReason
import com.deividpapps.fluxdl.data.decodeSeedStopped
import com.deividpapps.fluxdl.data.decodeUploadedAccumulator
import com.deividpapps.fluxdl.data.encodeSeedStopped
import com.deividpapps.fluxdl.data.encodeUploadedAccumulator
import com.deividpapps.fluxdl.data.updateUploadedAccumulator
import com.deividpapps.fluxdl.data.isTorrentActive
import com.deividpapps.fluxdl.data.torrentAddEntersQueue
import com.deividpapps.fluxdl.data.torrentItemKey
import com.deividpapps.fluxdl.data.torrentQueueDecision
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

    @Volatile
    private var appContextRef: Context? = null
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

    /**
     * Serializa quem escreve o estado da fila/teto (ciclo de
     * enforcement, clearWaitState manual, pauseAll, add) com a
     * rechecagem+execução de pause/resume: ordem manual que chega
     * durante o ciclo ou espera a execução terminar (e depois
     * pausa por cima) ou entra antes e a rechecagem a enxerga —
     * nunca é atropelada por resume decidido antes dela. O motor
     * só é chamado dentro dele no enforcement (pause/resume
     * pontuais); listagem fica fora.
     */
    private val stateLock = Any()

    // Backoff de promoção que falhou, por id: falhas seguidas e
    // próximo instante de tentativa. Só o enforcement (refreshLock)
    // mexe; sucesso limpa.
    private val resumeFailures = mutableMapOf<Long, Int>()
    private val resumeNextTryMs = mutableMapOf<Long, Long>()

    // Upload acumulado entre episódios/aberturas (o uploaded_bytes
    // do motor zera a cada pausa/retomada/reabertura): estado em
    // memória carregado do persistido, gravado com throttle curto
    // e ao fim de episódio/teto — nunca a cada poll de 1 s.
    private var uploadedStates: Map<String, TorrentUploadedState>? = null
    private var uploadedPersistedEncoded: Set<String>? = null
    private var uploadedLastPersistMs = 0L
    @Volatile
    private var uploadedFlushRequested = false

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

    private val _waits =
        MutableStateFlow<Map<String, TorrentWaitReason>>(emptyMap())
    /**
     * Espera honesta por chave da lista única: fila de simultâneos
     * ou teto de seed. Persistido nas configurações (sobrevive à
     * morte do processo); aqui é a projeção do último ciclo.
     */
    val waits: StateFlow<Map<String, TorrentWaitReason>> =
        _waits.asStateFlow()

    /**
     * Motivo que segura este torrent agora, lido do estado
     * persistido (não só do último ciclo): a automação consulta
     * antes de retomar pra não furar fila/teto.
     */
    fun waitReasonFor(id: Long): TorrentWaitReason? {
        _waits.value[torrentItemKey(id)]?.let { return it }
        val settings = DownloadRuntime.settingsStore?.current
            ?: return null
        val snap = _snapshots.value.firstOrNull { it.id == id }
            ?: return null
        val stateKey = "$id:${snap.infoHash.lowercase()}"
        if (stateKey in settings.torrentQueueHeldKeys &&
            snap.status == "PAUSED"
        ) {
            return TorrentWaitReason.QUEUE
        }
        return decodeSeedStopped(settings.torrentSeedStoppedKeys)[stateKey]
            ?.takeIf { snap.status == "FINISHED" || snap.status == "PAUSED" }
    }

    /** Pasta onde os arquivos do torrent ficam (para declarar na UI). */
    fun outputDir(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "Download")
        return File(base, "Torrent")
    }

    private fun engine(context: Context): TorrentEngine = synchronized(lock) {
        appContextRef = context.applicationContext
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
                    val enforced = enforceQueueAndSeed(
                        context, current, list
                    )
                    _snapshots.value = enforced
                    _loadError.value = null
                    _listedOk.value = true
                    val active = enforced.any { isTorrentActive(it.status) }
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

    /**
     * Fila de simultâneos + teto de seed, decididos pela política
     * pura sobre o snapshot real e executados no motor. Roda no
     * polling (1 s com tela/ativo) e após cada ação (refreshNow):
     * concluir/pausar promove o próximo no mesmo ciclo. Falha ao
     * pausar/retomar não derruba a listagem — o próximo ciclo
     * tenta de novo e o motivo continua visível.
     */
    private fun enforceQueueAndSeed(
        context: Context,
        engine: TorrentEngine,
        list: List<TorrentSnapshot>
    ): List<TorrentSnapshot> {
        val store = DownloadRuntime.settingsStore ?: return list
        val settings = store.current
        // Acumulado por delta de episódio ANTES da decisão: a razão
        // enxerga o total entre pausas/aberturas, não o episódio.
        val previousStates = synchronized(stateLock) {
            uploadedStates
                ?: decodeUploadedAccumulator(
                    settings.torrentUploadedAccumKeys
                ).also {
                    uploadedStates = it
                    uploadedPersistedEncoded =
                        settings.torrentUploadedAccumKeys
                }
        }
        val rawItems = list.map { snap ->
            TorrentQueueItem(
                id = snap.id,
                infoHash = snap.infoHash,
                status = snap.status,
                progressBytes = snap.progressBytes,
                uploadedBytes = snap.uploadedBytes,
                seedingSeconds = snap.seedingSeconds
            )
        }
        val accumulated = updateUploadedAccumulator(
            previousStates, rawItems
        )
        // Merge, não sobrescrita: exclusão concorrente que tirou a
        // chave do mapa em memória não ressuscita pelo ciclo.
        synchronized(stateLock) {
            uploadedStates = mergeUploadedAccumulator(
                previousStates, accumulated.states,
                uploadedStates ?: previousStates
            )
        }
        val items = rawItems.map { item ->
            item.copy(
                uploadedBytes = accumulated.accumulatedById[item.id]
                    ?: item.uploadedBytes
            )
        }
        // Snapshot publicado mostra o acumulado (detalhe/razão
        // consistentes com o teto), não o episódio cru.
        val overlaid = list.map { snap ->
            val total = accumulated.accumulatedById[snap.id]
            if (total == null || total == snap.uploadedBytes) {
                snap
            } else {
                snap.copy(uploadedBytes = total)
            }
        }
        // Bloqueio da automação AGORA (gate por item, modo incluso):
        // promoção não fura janela/bateria. Usar o conjunto de
        // espera travaria pra sempre quem está nas duas esperas —
        // a automação não retoma quem a fila segura e vice-versa.
        val automationHeld = AutomationRuntime.gateBlocksFor(
            context,
            settings.torrentQueueHeldKeys.mapNotNull { stateKey ->
                stateKey.substringBefore(':').toLongOrNull()
                    ?.let { torrentItemKey(it) to true }
            }
        ).keys
        val decision = torrentQueueDecision(
            items = items,
            maxActiveDownloads = settings.torrentMaxActiveDownloads,
            seedEnabled = settings.torrentSeed,
            seedRatioCapX100 = settings.torrentSeedRatioCapX100,
            seedTimeCapMinutes = settings.torrentSeedTimeCapMinutes,
            queueHeld = settings.torrentQueueHeldKeys,
            seedStopped = decodeSeedStopped(
                settings.torrentSeedStoppedKeys
            ),
            seedExempt = settings.torrentSeedExemptKeys,
            automationHeldKeys = automationHeld
        )
        val baseState = TorrentQueuePersistedState(
            queueHeld = settings.torrentQueueHeldKeys,
            seedStopped = decodeSeedStopped(
                settings.torrentSeedStoppedKeys
            ),
            seedExempt = settings.torrentSeedExemptKeys
        )
        val encodedAccum = encodeUploadedAccumulator(
            accumulated.states
        )
        val nowMs = System.currentTimeMillis()
        // Persistir acumulado: fim de episódio, teto pausando,
        // flush pedido (pausa/exclusão manual) ou throttle de 10 s
        // com mudança. Morte súbita perde no máximo esse throttle.
        val persistAccum = encodedAccum != uploadedPersistedEncoded &&
            (accumulated.episodeEnded ||
                decision.pauseIds.isNotEmpty() ||
                uploadedFlushRequested ||
                nowMs - uploadedLastPersistMs >= 10_000L)
        // Gate da automação relido perto da execução (janela pode
        // ter fechado durante o ciclo); o estado persistido é
        // rechecado dentro do stateLock, junto da execução.
        val automationHeldNow = if (decision.resumeIds.isEmpty()) {
            automationHeld
        } else {
            AutomationRuntime.gateBlocksFor(
                context,
                decision.resumeIds.map { torrentItemKey(it) to true }
            ).keys
        }
        var executedAny = false
        synchronized(stateLock) {
            // Merge por delta dentro do lock de escrita: add/
            // clearWaitState/commitCaps/pauseAll que escreveram
            // depois do snapshot `settings` não são perdidos nem
            // ressuscitados pela decisão (ver mergeTorrentQueueState).
            var merged = baseState
            var persistedAccumEncoded: Set<String>? = null
            store.update { current ->
                merged = mergeTorrentQueueState(
                    baseState, decision,
                    TorrentQueuePersistedState(
                        queueHeld = current.torrentQueueHeldKeys,
                        seedStopped = decodeSeedStopped(
                            current.torrentSeedStoppedKeys
                        ),
                        seedExempt = current.torrentSeedExemptKeys
                    )
                )
                val accumKeys = if (persistAccum) {
                    encodeUploadedAccumulator(
                        mergeUploadedAccumulator(
                            previousStates, accumulated.states,
                            decodeUploadedAccumulator(
                                current.torrentUploadedAccumKeys
                            )
                        )
                    ).also { persistedAccumEncoded = it }
                } else {
                    current.torrentUploadedAccumKeys
                }
                current.copy(
                    torrentQueueHeldKeys = merged.queueHeld,
                    torrentSeedStoppedKeys = encodeSeedStopped(
                        merged.seedStopped
                    ),
                    torrentSeedExemptKeys = merged.seedExempt,
                    torrentUploadedAccumKeys = accumKeys
                )
            }
            if (persistAccum) {
                uploadedPersistedEncoded =
                    persistedAccumEncoded ?: encodedAccum
                uploadedLastPersistMs = nowMs
                uploadedFlushRequested = false
            }
            // Rechecagem com o estado de AGORA, ainda sob o lock:
            // pauseAll/manual/exclusão no meio do ciclo tiraram a
            // chave da fila => resume não executa; teto mudou =>
            // nada executa e o próximo ciclo redecide.
            val current = store.current
            val capsChanged =
                current.torrentSeed != settings.torrentSeed ||
                    current.torrentSeedRatioCapX100 !=
                    settings.torrentSeedRatioCapX100 ||
                    current.torrentSeedTimeCapMinutes !=
                    settings.torrentSeedTimeCapMinutes ||
                    current.torrentMaxActiveDownloads !=
                    settings.torrentMaxActiveDownloads
            val actions = filterQueueActionsToExecute(
                items = items,
                pauseIds = decision.pauseIds,
                resumeIds = decision.resumeIds,
                current = TorrentQueuePersistedState(
                    queueHeld = current.torrentQueueHeldKeys,
                    seedStopped = decodeSeedStopped(
                        current.torrentSeedStoppedKeys
                    ),
                    seedExempt = current.torrentSeedExemptKeys
                ),
                capsChanged = capsChanged,
                automationHeldKeys = automationHeldNow
            )
            // Motivo visível só do que continua segurado no estado
            // mesclado (ordem manual no meio do ciclo não deixa
            // espera fantasma); pause que não executou não mostra
            // teto sobre quem segue semeando.
            val stateKeyById = items.associate { it.id to it.stateKey }
            val skippedPauses = decision.pauseIds.toSet() -
                actions.pauseIds.toSet()
            _waits.value = decision.waits.filter { (key, _) ->
                val id = key.removePrefix("torrent:")
                    .toLongOrNull() ?: return@filter false
                if (id in skippedPauses) return@filter false
                val stateKey = stateKeyById[id] ?: return@filter false
                stateKey in merged.queueHeld ||
                    stateKey in merged.seedStopped
            }
            // Backoff de promoção: resume que falhou espera a
            // janela (motivo continua visível), sem martelar o
            // motor a cada poll.
            val liveIds = items.mapTo(HashSet()) { it.id }
            resumeFailures.keys.retainAll(liveIds)
            resumeNextTryMs.keys.retainAll(liveIds)
            for (id in actions.pauseIds) {
                executedAny = true
                runCatching { engine.pause(id) }
                    .onFailure {
                        Log.w("FluxDL", "teto de seed falhou", it)
                    }
            }
            for (id in actions.resumeIds) {
                if ((resumeNextTryMs[id] ?: 0L) > nowMs) continue
                executedAny = true
                runCatching { engine.resume(id) }
                    .onSuccess {
                        resumeFailures.remove(id)
                        resumeNextTryMs.remove(id)
                    }
                    .onFailure {
                        Log.w("FluxDL", "promoção da fila falhou", it)
                        val failures = (resumeFailures[id] ?: 0) + 1
                        resumeFailures[id] = failures
                        resumeNextTryMs[id] =
                            nowMs + queueResumeBackoffMs(failures)
                    }
            }
        }
        if (!executedAny) {
            return overlaid
        }
        // Relista uma vez pra publicar o estado real pós-ação
        // (promovido LIVE, seed parado FINISHED), sem recursão:
        // a decisão sobre a lista nova é do próximo ciclo. Falha de
        // resume mantém queueHeld (a decisão não tirou ninguém da
        // fila): tenta de novo após o backoff, motivo visível.
        return runCatching {
            engine.list(includeFiles = screenVisible)
        }.getOrDefault(list).map { snap ->
            val key = "${snap.id}:${snap.infoHash.lowercase()}"
            val state = activity[key]
            val total = accumulated.accumulatedById[snap.id]
            snap.copy(
                activeSeconds = state?.activeSeconds
                    ?: snap.activeSeconds,
                seedingSeconds = state?.seedingSeconds
                    ?: snap.seedingSeconds,
                uploadedBytes = total ?: snap.uploadedBytes
            )
        }
    }

    /**
     * Limpa espera/isenção de um torrent (excluir/retomar à mão).
     * [exemptSeed] só true ao retomar seed parado pelo teto.
     * [dropAccumulated] só na exclusão (pausar mantém o acumulado).
     */
    private fun clearWaitState(
        id: Long,
        infoHash: String?,
        exemptSeed: Boolean = false,
        dropAccumulated: Boolean = false
    ) {
        val store = DownloadRuntime.settingsStore ?: return
        val hash = infoHash?.lowercase()
            ?: _snapshots.value.firstOrNull { it.id == id }
                ?.infoHash?.lowercase()
            ?: return
        val stateKey = "$id:$hash"
        // Sob o stateLock: ou entra antes da rechecagem do ciclo
        // (que então não executa resume/pause contra esta ordem)
        // ou depois da execução (e a pausa manual que vem em
        // seguida no motor vence).
        synchronized(stateLock) {
            store.update { current ->
                current.copy(
                    torrentQueueHeldKeys =
                        current.torrentQueueHeldKeys - stateKey,
                    torrentSeedStoppedKeys =
                        current.torrentSeedStoppedKeys.filterNot {
                            it.startsWith("$stateKey:")
                        }.toSet(),
                    torrentSeedExemptKeys = if (exemptSeed) {
                        current.torrentSeedExemptKeys + stateKey
                    } else if (dropAccumulated) {
                        current.torrentSeedExemptKeys - stateKey
                    } else {
                        // Pausar/retomar comum não mexe na isenção:
                        // ela só nasce de seed parado pelo teto e só
                        // morre mudando o teto ou excluindo.
                        current.torrentSeedExemptKeys
                    },
                    torrentUploadedAccumKeys = if (dropAccumulated) {
                        current.torrentUploadedAccumKeys.filterNot {
                            it.startsWith("$stateKey:")
                        }.toSet()
                    } else {
                        current.torrentUploadedAccumKeys
                    }
                )
            }
            if (dropAccumulated) {
                uploadedStates = uploadedStates?.minus(stateKey)
                uploadedPersistedEncoded = DownloadRuntime
                    .settingsStore?.current?.torrentUploadedAccumKeys
            }
            _waits.value = _waits.value - torrentItemKey(id)
        }
    }

    /** Este torrent está parado pelo teto de seed agora? */
    private fun isSeedStoppedByCap(id: Long): Boolean {
        val settings = DownloadRuntime.settingsStore?.current
            ?: return false
        val snap = _snapshots.value.firstOrNull { it.id == id }
            ?: return false
        val stateKey = "$id:${snap.infoHash.lowercase()}"
        return stateKey in decodeSeedStopped(
            settings.torrentSeedStoppedKeys
        )
    }

    /**
     * "Pausar tudo" do widget segura a fila: quem esperava vaga
     * vira pausa manual ANTES de pausar os ativos — senão pausar o
     * ativo liberaria vaga e a fila promoveria no mesmo ciclo,
     * contra a ordem de pausar tudo.
     */
    fun holdQueueForPauseAll() {
        val store = DownloadRuntime.settingsStore ?: return
        // Sob o stateLock: ciclo em andamento ou recheca depois
        // disto (fila vazia => nenhum resume executa) ou já
        // executou antes da ordem — nunca no meio.
        synchronized(stateLock) {
            if (store.current.torrentQueueHeldKeys.isEmpty()) {
                return
            }
            store.update { current ->
                current.copy(torrentQueueHeldKeys = emptySet())
            }
            _waits.value = _waits.value.filterValues {
                it != TorrentWaitReason.QUEUE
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
        startPaused: Boolean,
        expectedInfoHash: String? = null
    ): TorrentSnapshot = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        // Gate de automação na adição: fora da janela/bateria nasce
        // pausado esperando (torrent não segue somente Wi-Fi).
        val gateBlock = AutomationRuntime.gateBlockForNew(app, true)
        // Fila de simultâneos: vaga cheia => nasce pausado na fila
        // (motivo visível, promoção automática). Re-adicionar um
        // torrent que já existe nunca o pausa pela fila.
        val settings = DownloadRuntime.settingsStore?.current
        val alreadyManaged = expectedInfoHash != null &&
            _snapshots.value.any {
                it.infoHash.equals(expectedInfoHash, ignoreCase = true)
            }
        val entersQueue = !alreadyManaged && settings != null &&
            torrentAddEntersQueue(
                items = _snapshots.value.map { snap ->
                    TorrentQueueItem(
                        snap.id, snap.infoHash, snap.status,
                        snap.progressBytes, snap.uploadedBytes,
                        snap.seedingSeconds
                    )
                },
                maxActiveDownloads = settings.torrentMaxActiveDownloads,
                startPaused = startPaused,
                automationBlocked = gateBlock != null
            )
        val snap = engine(context).add(
            source, torrentBytes, onlyFiles,
            startPaused || gateBlock != null || entersQueue
        )
        if (entersQueue) {
            val stateKey = "${snap.id}:${snap.infoHash.lowercase()}"
            // Sob o stateLock + merge por delta no ciclo: torrent
            // novo na fila não some se um enforcement estava no meio.
            synchronized(stateLock) {
                DownloadRuntime.settingsStore?.update { current ->
                    current.copy(
                        torrentQueueHeldKeys =
                            current.torrentQueueHeldKeys + stateKey
                    )
                }
            }
        }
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
            // Pausar à mão quem esperava na fila: a espera vira
            // pausa do usuário (não promove sozinho depois).
            clearWaitState(id, null)
        }
        // Fim de episódio: acumulado persiste no próximo refresh.
        uploadedFlushRequested = true
        io(context) { it.pause(id) }
    }

    /**
     * Retomar à mão vence a fila. Isenção do teto de seed SÓ nasce
     * se quem retoma estava parado pelo próprio teto — retomar um
     * download pausado ou da fila não isenta o seed futuro dele.
     * A automação retoma pelo caminho dela, que consulta
     * [waitReasonFor] antes — nunca por aqui.
     */
    suspend fun resume(
        context: Context,
        id: Long,
        manual: Boolean = true
    ) {
        if (manual) {
            clearWaitState(
                id, null, exemptSeed = isSeedStoppedByCap(id)
            )
        }
        io(context) { it.resume(id) }
    }

    suspend fun delete(context: Context, id: Long, deleteFiles: Boolean) {
        AutomationRuntime.clearItem(
            context, com.deividpapps.fluxdl.data.torrentItemKey(id)
        )
        clearWaitState(id, null, dropAccumulated = true)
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
            // Teto de seed/fila novo vale já (promove/pausa no ciclo).
            appContextRef?.let { refreshNow(it) }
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
            appContextRef?.let { refreshNow(it) }
        }
    }
}
