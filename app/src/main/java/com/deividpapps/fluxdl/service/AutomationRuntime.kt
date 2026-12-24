package com.deividpapps.fluxdl.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.SystemClock
import android.util.Log
import com.deividpapps.fluxdl.data.AutomationBlock
import com.deividpapps.fluxdl.data.AutomationConditions
import com.deividpapps.fluxdl.data.ItemAutomationMode
import com.deividpapps.fluxdl.data.WidgetItemState
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.AUTOMATION_KEYS_CAP
import com.deividpapps.fluxdl.data.automationBlock
import com.deividpapps.fluxdl.data.automationPausable
import com.deividpapps.fluxdl.data.automationRelevant
import com.deividpapps.fluxdl.data.capTombstones
import com.deividpapps.fluxdl.data.clearedDuringKeys
import com.deividpapps.fluxdl.data.pruneOrphanHeld
import com.deividpapps.fluxdl.data.automationRules
import com.deividpapps.fluxdl.data.blockAfterAnytime
import com.deividpapps.fluxdl.data.mergeHeldKeys
import com.deividpapps.fluxdl.data.decodeAutomationModes
import com.deividpapps.fluxdl.data.encodeAutomationModes
import com.deividpapps.fluxdl.data.httpItemKey
import com.deividpapps.fluxdl.data.isDashDownloadId
import com.deividpapps.fluxdl.data.minutesUntilWindowBoundary
import com.deividpapps.fluxdl.data.pauseAllKeys
import com.deividpapps.fluxdl.data.resumeAllKeys
import com.deividpapps.fluxdl.data.torrentItemKey
import com.deividpapps.fluxdl.data.wifiResumeRetryDelayMs
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordenador da automação (janela recorrente, somente Wi-Fi,
 * bateria) sobre os três motores, sem misturá-los: a decisão é
 * pura ([automationBlock]); aqui lê-se relógio/rede/bateria e
 * pausa/retoma cada motor pela sua API.
 *
 * Item segurado fica PAUSED no motor + chave em
 * `automationHeldKeys` (persistido): sobrevive à morte do
 * processo, aparece na lista como "aguardando …" e só retoma
 * quando a condição libera — pausa manual tira a chave, então a
 * automação nunca retoma o que o usuário pausou à mão.
 *
 * Sem WorkManager (não existe no projeto; dependência pesada nova
 * não se justifica) e sem segurar FGS/job só pela espera (dataSync
 * tem teto e esperar janela não é transferir dados): a borda da
 * janela agenda um alarme inexato (setWindow, sem permissão de
 * alarme exato), ligar/desligar o carregador reavalia via receiver
 * e a volta do Wi-Fi reavalia via NetworkCallback enquanto o
 * processo vive. Se o sistema matar o processo com espera só de
 * Wi-Fi, a retomada acontece ao abrir o app (declarado na tela).
 * Fabricante/economia de bateria podem atrasar o alarme — a tela
 * declara isso em vez de prometer pontualidade.
 */
object AutomationRuntime {

    private const val TAG = "FluxDL"
    const val ACTION_EVALUATE =
        "com.deividpapps.fluxdl.action.AUTOMATION_EVALUATE"
    private const val ALARM_REQUEST = 4201

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** Motivo da espera por chave (só itens segurados). */
    private val _blocks =
        MutableStateFlow<Map<String, AutomationBlock>>(emptyMap())
    val blocks: StateFlow<Map<String, AutomationBlock>> =
        _blocks.asStateFlow()

    @Volatile
    private var networkCallbackRegistered = false

    @Volatile
    private var lastEvaluateSoonMs = 0L

    // Laço de 20 s só existe enquanto há regra/espera relevante;
    // sem regra ele encerra e só volta num evaluateSoon relevante.
    private val loopLock = Any()
    private var loopJob: Job? = null
    private var evaluateJob: Job? = null
    private var trailingJob: Job? = null
    @Volatile
    private var pendingEvaluate = false

    // Cache de relevância por identidade das configurações: snapshot
    // a cada 250 ms não decodifica modos nem relê regras à toa.
    // Pair único @Volatile: configurações e relevância são lidos/
    // escritos atomicamente — nunca relevância de outra configuração.
    @Volatile
    private var cachedRelevant: Pair<AppSettings, Boolean>? = null

    // Corrida avaliação × pausa manual/exclusão: clearHeld/clearItem
    // rodam fora do mutex (chamados da UI/notificação) e registram
    // uma geração; a avaliação exclui do merge só o que foi limpo
    // DURANTE ela (geração > início), então espera cancelada à mão
    // no meio da avaliação nunca ressuscita pela escrita do
    // conjunto inteiro — e limpeza anterior não apaga espera
    // legítima recriada depois dela. Teto de 512 tombstones
    // (mais antigo descartado, logado e declarado no README).
    // Toda leitura/escrita do mapa passa por tombstoneLock:
    // snapshot do teto + retainAll sem sincronização apagaria
    // tombstone novo registrado entre os dois, e poda concorrente
    // com registro idem. O lock é curto e nunca envolve settings
    // nem motor (record/revoke/prune são folhas).
    private val tombstoneLock = Any()
    private val clearGeneration = AtomicLong(0L)
    private val clearedAtGeneration = ConcurrentHashMap<String, Long>()
    private var lastSettledClearGeneration = 0L

    // Backoff de retomada que falhou (ex.: grant SAF revogado):
    // relógio monotônico, mesmo orçamento do antigo vigia Wi-Fi.
    // ConcurrentHashMap: clearHeld remove fora do mutex.
    private val resumeFailures = ConcurrentHashMap<String, Int>()
    private val resumeNextTryElapsedMs = ConcurrentHashMap<String, Long>()

    private data class ItemRef(
        val key: String,
        val kind: String, // http | torrent | segment
        val status: String,
        val speedBps: Long,
        val uploadBps: Long = 0L
    )

    /** Liga a avaliação (idempotente, fora da main). */
    fun start(context: Context) {
        val app = context.applicationContext
        DownloadRuntime.prepare(app)
        registerNetworkCallback(app)
        ensureLoop(app)
        evaluateSoon(app, force = true)
    }

    private fun ensureLoop(app: Context) {
        if (!relevant()) return
        synchronized(loopLock) {
            if (loopJob?.isActive == true) return
            loopJob = scope.launch {
                while (relevant()) {
                    delay(20_000)
                    if (!relevant()) break
                    runCatching { evaluate(app) }
                        .onFailure { Log.w(TAG, "automação falhou", it) }
                }
            }
        }
    }

    /** Volta do Wi-Fi reavalia na hora (processo vivo). */
    private fun registerNetworkCallback(app: Context) {
        if (networkCallbackRegistered) return
        networkCallbackRegistered = true
        runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            cm?.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        evaluateSoon(app, force = true)
                    }

                    override fun onLost(network: android.net.Network) {
                        evaluateSoon(app, force = true)
                    }
                }
            )
        }.onFailure {
            networkCallbackRegistered = false
            Log.w(TAG, "callback de rede da automação falhou", it)
        }
    }

    /**
     * Reavalia já (mudança de configuração, alarme, carregador).
     * Sem force (snapshot dos motores) há freio real de 5 s com
     * UMA avaliação trailing agendada e coalescência se já houver
     * avaliação em curso — snapshot de progresso não vira
     * reavaliação/decodificação a cada 1,5 s.
     */
    fun evaluateSoon(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        DownloadRuntime.prepare(app)
        if (!force && !relevant()) return
        registerNetworkCallback(app)
        ensureLoop(app)
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastEvaluateSoonMs < 5_000) {
            synchronized(loopLock) {
                if (trailingJob?.isActive != true) {
                    val waitMs = 5_000 - (now - lastEvaluateSoonMs)
                    trailingJob = scope.launch {
                        delay(waitMs)
                        evaluateSoon(app, force = true)
                    }
                }
            }
            return
        }
        lastEvaluateSoonMs = now
        synchronized(loopLock) {
            if (evaluateJob?.isActive == true) {
                pendingEvaluate = true
                return
            }
            evaluateJob = scope.launch {
                try {
                    runCatching { evaluate(app) }
                        .onFailure { Log.w(TAG, "automação falhou", it) }
                } finally {
                    val again = synchronized(loopLock) {
                        val pending = pendingEvaluate
                        pendingEvaluate = false
                        pending
                    }
                    if (again) evaluateSoon(app, force = true)
                }
            }
        }
    }

    private fun relevant(): Boolean {
        val settings = DownloadRuntime.settingsStore?.current
            ?: return false
        cachedRelevant?.let { (cachedSettings, result) ->
            if (settings === cachedSettings) return result
        }
        val result = automationRelevant(
            windowEnabled = settings.automationEnabled,
            batteryGuardEnabled = settings.batteryGuardEnabled,
            wifiOnly = settings.wifiOnly,
            heldKeys = settings.automationHeldKeys,
            modes = decodeAutomationModes(settings.automationModes)
        )
        cachedRelevant = settings to result
        return result
    }

    /**
     * Tombstones desta avaliação: só limpezas DURANTE ela (geração
     * maior que o início). Limpeza anterior já está na leitura
     * base — honrá-la de novo apagaria espera legítima recriada
     * (pausa manual → retomada manual fora da janela → avaliação
     * segura de novo e a espera tem de ficar).
     */
    private fun clearedDuring(
        evaluateStartGeneration: Long
    ): Set<String> = synchronized(tombstoneLock) {
        clearedDuringKeys(
            clearedAtGeneration, evaluateStartGeneration
        )
    }

    /** Registra tombstone com teto (descarta o mais antigo). */
    private fun recordCleared(key: String) {
        synchronized(tombstoneLock) {
            clearedAtGeneration[key] =
                clearGeneration.incrementAndGet()
            if (clearedAtGeneration.size > AUTOMATION_KEYS_CAP) {
                val capped = capTombstones(clearedAtGeneration)
                val dropped =
                    clearedAtGeneration.size - capped.size
                clearedAtGeneration.keys.retainAll(capped.keys)
                Log.w(
                    TAG,
                    "tombstones de automação no teto " +
                        "$AUTOMATION_KEYS_CAP: $dropped mais " +
                        "antigo(s) descartado(s)"
                )
            }
        }
    }

    /** Espera (re)criada revoga tombstone antigo da mesma chave. */
    private fun revokeTombstone(key: String) {
        synchronized(tombstoneLock) {
            clearedAtGeneration.remove(key)
        }
    }

    /**
     * Poda tombstones assentados até [generation] (retorno cedo da
     * avaliação também poda: sem regra relevante nenhuma avaliação
     * futura os honraria, e o mapa não cresce sem limite). Quem
     * chama segura o mutex da avaliação: podar fora dele apagaria
     * tombstone de pausa manual feita DURANTE uma avaliação em
     * curso, e o merge dela ressuscitaria a espera cancelada.
     */
    private fun pruneTombstones(generation: Long) {
        synchronized(tombstoneLock) {
            if (generation > lastSettledClearGeneration) {
                lastSettledClearGeneration = generation
            }
            clearedAtGeneration.entries.removeIf {
                it.value <= lastSettledClearGeneration
            }
        }
    }

    suspend fun evaluate(context: Context) {
        val app = context.applicationContext
        DownloadRuntime.prepare(app)
        mutex.withLock {
            // O teste de relevância e a poda ficam DENTRO do mutex:
            // fora, uma avaliação "sem regra" podaria o tombstone
            // de pausa manual registrada durante outra avaliação em
            // curso (que segura o mutex), e o merge dela
            // ressuscitaria a espera que o usuário cancelou — item
            // retomando sozinho. Esperando o mutex, a poda só roda
            // depois que aquela avaliação já honrou o tombstone.
            if (!relevant()) {
                if (_blocks.value.isNotEmpty()) {
                    _blocks.value = emptyMap()
                }
                pruneTombstones(clearGeneration.get())
                scheduleWindowAlarm(app)
                return
            }
            val evaluateStartGeneration = clearGeneration.get()
            val settings = DownloadRuntime.settingsStore?.current
                ?: run {
                    pruneTombstones(evaluateStartGeneration)
                    return
                }
            // Motores só sobem quando há o que avaliar: HTTP sempre
            // (é o motor principal e já sobe na abertura), segmentos
            // se houver estado persistido, torrent só se já houver
            // snapshot ou item segurado (nunca sobe DHT à toa).
            DownloadRuntime.init(app)
            SegmentRuntime.startIfPersisted(app).join()
            if (settings.automationHeldKeys.any {
                    it.startsWith("torrent:")
                } || TorrentRuntime.hasActive.value
            ) {
                // Sem gate pós-restore aqui: esta avaliação já
                // pausa o bloqueado logo abaixo (gate recursivo
                // travaria no mutex).
                TorrentRuntime.startIfPersisted(
                    app, gateAfterRestore = false
                ).join()
            }

            val conditions = readConditions(app)
            val rules = settings.automationRules()
            val modes = decodeAutomationModes(settings.automationModes)
            // Base da leitura: o merge da escrita parte daqui para
            // não ressuscitar espera limpa à mão durante a avaliação.
            val baseHeld = settings.automationHeldKeys.toSet()
            val held = baseHeld.toMutableSet()
            var acted = false
            val newBlocks = mutableMapOf<String, AutomationBlock>()

            val items = collectItems()
            // Poda de espera órfã (item excluído com o processo
            // morto) POR TIPO: só poda chave cujo motor dono
            // carregou/listou sem erro (HTTP READY, segmento com
            // carga concluída sem falha transitória, torrent
            // listado sem loadError). Falha de listagem/carga de
            // um motor nunca apaga espera dele nem dos outros.
            val prunedHeld = pruneOrphanHeld(
                held = held.toSet(),
                knownKeys = items.map { it.key }.toSet(),
                httpReady = DownloadRuntime.engineState.value ==
                    EngineState.READY,
                segmentLoadedOk =
                    SegmentRuntime.loadAuthoritative.value,
                torrentListedOk = TorrentRuntime.listedOk.value &&
                    TorrentRuntime.loadError.value == null
            )
            held.retainAll(prunedHeld)
            for (item in items) {
                val mode = modes[item.key]
                    ?: ItemAutomationMode.DEFAULT
                val block = automationBlock(
                    mode, rules, conditions,
                    isTorrent = item.kind == "torrent"
                )
                val isHeld = item.key in held
                when {
                    block != null && isPausable(item) -> {
                        val paused = runCatching {
                            pauseItem(app, item)
                        }.onFailure {
                            Log.w(
                                TAG,
                                "pausa por automação falhou (${item.key})",
                                it
                            )
                        }.isSuccess
                        if (paused) {
                            held.add(item.key)
                            newBlocks[item.key] = block
                            acted = true
                        }
                    }
                    block != null && isHeld &&
                        item.status == "PAUSED" -> {
                        newBlocks[item.key] = block
                    }
                    block == null && isHeld &&
                        item.status == "PAUSED" &&
                        item.kind == "torrent" &&
                        TorrentRuntime.waitReasonFor(
                            item.key.removePrefix("torrent:")
                                .toLongOrNull() ?: -1L
                        ) != null -> {
                        // Fila/teto de seed segura agora: automação
                        // não fura. A espera dela continua (quando a
                        // fila promover, a promoção confere o gate);
                        // o motivo visível é o da fila/teto.
                    }
                    block == null && isHeld &&
                        item.status == "PAUSED" -> {
                        val nowMs = SystemClock.elapsedRealtime()
                        if (nowMs >=
                            (resumeNextTryElapsedMs[item.key] ?: 0L)
                        ) {
                            val resumed = runCatching {
                                resumeItem(app, item)
                            }
                            if (resumed.isSuccess) {
                                held.remove(item.key)
                                acted = true
                                resumeFailures.remove(item.key)
                                resumeNextTryElapsedMs.remove(item.key)
                            } else {
                                val failures =
                                    (resumeFailures[item.key] ?: 0) + 1
                                val delayMs =
                                    wifiResumeRetryDelayMs(failures)
                                if (delayMs == null) {
                                    // Desiste: fica pausado para
                                    // retomada manual, sem segurar
                                    // a espera para sempre.
                                    Log.w(
                                        TAG,
                                        "automação desistiu de retomar " +
                                            "${item.key} após $failures " +
                                            "falhas; fica pausado"
                                    )
                                    held.remove(item.key)
                                    resumeFailures.remove(item.key)
                                    resumeNextTryElapsedMs.remove(item.key)
                                } else {
                                    if (failures == 1) {
                                        Log.w(
                                            TAG,
                                            "retomada por automação " +
                                                "falhou (${item.key}); " +
                                                "retentando com espera",
                                            resumed.exceptionOrNull()
                                        )
                                    }
                                    if (item.key !in
                                        clearedDuring(evaluateStartGeneration)
                                    ) {
                                        resumeFailures[item.key] =
                                            failures
                                        resumeNextTryElapsedMs[item.key] =
                                            nowMs + delayMs
                                    }
                                    // Continua esperando (motivo
                                    // some: a condição liberou, a
                                    // falha é do destino/motor).
                                    newBlocks[item.key] =
                                        AutomationBlock.RETRY
                                }
                            }
                        } else {
                            newBlocks[item.key] = AutomationBlock.RETRY
                        }
                    }
                    isHeld && item.status !in setOf(
                        "PAUSED", "DOWNLOADING", "QUEUED", "VERIFYING",
                        "LIVE", "INITIALIZING", "SEEDING", "SCHEDULED"
                    ) -> {
                        // Concluiu/falhou/cancelou: a espera acabou.
                        held.remove(item.key)
                        resumeFailures.remove(item.key)
                        resumeNextTryElapsedMs.remove(item.key)
                    }
                    isHeld && block == null &&
                        item.status != "PAUSED" -> {
                        // Retomado à mão: a automação solta o item.
                        held.remove(item.key)
                    }
                }
            }

            // Escrita por merge dentro do lock das configurações:
            // pausa manual/exclusão concorrente (fora do mutex)
            // nunca é sobrescrita pelo conjunto calculado aqui.
            var mergedHeld: Set<String> = held.toSet()
            DownloadRuntime.settingsStore?.update { current ->
                mergedHeld = mergeHeldKeys(
                    base = baseHeld,
                    computed = held.toSet(),
                    current = current.automationHeldKeys,
                    clearedDuring = clearedDuring(evaluateStartGeneration)
                )
                if (mergedHeld == current.automationHeldKeys) {
                    current
                } else {
                    current.copy(automationHeldKeys = mergedHeld)
                }
            }
            // Backoff só de quem continua esperando.
            resumeFailures.keys.retainAll(mergedHeld)
            resumeNextTryElapsedMs.keys.retainAll(mergedHeld)
            _blocks.update {
                newBlocks - clearedDuring(evaluateStartGeneration)
            }
            // Limpezas até o início desta avaliação estão assentadas
            // e podadas; as de durante ela já foram honradas no
            // merge acima e a próxima avaliação as vê na leitura.
            pruneTombstones(evaluateStartGeneration)
            scheduleWindowAlarm(app)
            FluxWidgetUpdater.update(app)
            if (acted) {
                DownloadRuntime.ensureBackground(app, force = true)
            }
            ensureLoop(app)
        }
    }

    private fun isPausable(item: ItemRef): Boolean =
        automationPausable(item.kind, item.status)

    private fun collectItems(): List<ItemRef> {
        val items = mutableListOf<ItemRef>()
        for (snap in DownloadRuntime.snapshots.value) {
            items += ItemRef(
                httpItemKey(snap.id), "http", snap.status, snap.speedBps
            )
        }
        for (snap in SegmentRuntime.downloads.value) {
            val prefix = if (isDashDownloadId(snap.id)) "dash" else "hls"
            items += ItemRef(
                "$prefix:${snap.id}", "segment", snap.status,
                snap.speedBps
            )
        }
        for (snap in TorrentRuntime.snapshots.value) {
            items += ItemRef(
                torrentItemKey(snap.id), "torrent", snap.status,
                snap.downloadBps, uploadBps = snap.uploadBps
            )
        }
        return items
    }

    /** Itens p/ o widget (resumo agregado, sem nome de arquivo). */
    fun widgetItems(context: Context? = null): List<WidgetItemState> {
        val settings = DownloadRuntime.settingsStore?.current
        val held = settings?.automationHeldKeys ?: emptySet()
        val modes = settings?.let {
            decodeAutomationModes(it.automationModes)
        } ?: emptyMap()
        val rules = settings?.automationRules()
        val conditions = context?.let { readConditions(it) }
        return collectItems().map { item ->
            WidgetItemState(
                key = item.key,
                status = item.status,
                speedBps = item.speedBps,
                held = item.key in held,
                block = if (rules != null && conditions != null) {
                    automationBlock(
                        modes[item.key] ?: ItemAutomationMode.DEFAULT,
                        rules, conditions,
                        isTorrent = item.kind == "torrent"
                    )
                } else {
                    null
                },
                uploadBps = item.uploadBps,
                torrentWait = item.kind == "torrent" &&
                    TorrentRuntime.waitReasonFor(
                        item.key.removePrefix("torrent:")
                            .toLongOrNull() ?: -1L
                    ) != null
            )
        }
    }

    /**
     * Bloqueio atual de uma chave (gate de boot/adição/link):
     * held OU bloqueado não retoma fora da avaliação.
     */
    fun gateBlockFor(
        context: Context,
        key: String,
        isTorrent: Boolean
    ): AutomationBlock? = gateBlocksFor(
        context, listOf(key to isTorrent)
    )[key]

    /** Bloqueio de item NOVO (modo DEFAULT) antes de ele existir. */
    fun gateBlockForNew(
        context: Context,
        isTorrent: Boolean
    ): AutomationBlock? {
        val app = context.applicationContext
        DownloadRuntime.prepare(app)
        val settings = DownloadRuntime.settingsStore?.current
            ?: return null
        return automationBlock(
            ItemAutomationMode.DEFAULT,
            settings.automationRules(),
            readConditions(app),
            isTorrent = isTorrent
        )
    }

    /** Bloqueios de várias chaves com uma leitura só das condições. */
    fun gateBlocksFor(
        context: Context,
        keys: List<Pair<String, Boolean>>
    ): Map<String, AutomationBlock> {
        val app = context.applicationContext
        DownloadRuntime.prepare(app)
        val settings = DownloadRuntime.settingsStore?.current
            ?: return emptyMap()
        val modes = decodeAutomationModes(settings.automationModes)
        val rules = settings.automationRules()
        val conditions = readConditions(app)
        val out = mutableMapOf<String, AutomationBlock>()
        for ((key, isTorrent) in keys) {
            automationBlock(
                modes[key] ?: ItemAutomationMode.DEFAULT,
                rules, conditions, isTorrent = isTorrent
            )?.let { out[key] = it }
        }
        return out
    }

    fun isHeld(key: String): Boolean =
        DownloadRuntime.settingsStore?.current
            ?.automationHeldKeys?.contains(key) == true

    /**
     * Marca espera (gate de adição/boot/link): item nasce/parado
     * PAUSED e só a avaliação retoma quando liberar.
     */
    fun markHeld(context: Context, key: String, block: AutomationBlock) {
        val app = context.applicationContext
        DownloadRuntime.prepare(app)
        // Espera nova revoga tombstone antigo da mesma chave.
        revokeTombstone(key)
        DownloadRuntime.settingsStore?.update {
            if (key in it.automationHeldKeys) {
                it
            } else {
                it.copy(automationHeldKeys = it.automationHeldKeys + key)
            }
        }
        _blocks.update { it + (key to block) }
        ensureLoop(app)
        evaluateSoon(app, force = true)
    }

    private suspend fun pauseItem(app: Context, item: ItemRef) {
        when (item.kind) {
            "http" -> {
                val engine = DownloadRuntime.init(app)
                    ?: throw IllegalStateException("motor indisponível")
                engine.pauseDownload(item.key.removePrefix("http:"))
            }
            // Pausa da automação NÃO é manual: não limpa a espera
            // que a própria avaliação está criando.
            "segment" -> SegmentRuntime.pause(
                item.key.substringAfter(':'), manual = false
            )
            "torrent" -> TorrentRuntime.pause(
                app, item.key.removePrefix("torrent:").toLong(),
                manual = false
            )
        }
    }

    private suspend fun resumeItem(
        app: Context,
        item: ItemRef,
        manual: Boolean = false
    ) {
        when (item.kind) {
            "http" -> DownloadRuntime.repository(app)
                .resume(item.key.removePrefix("http:"))
            "segment" -> SegmentRuntime.resume(
                item.key.substringAfter(':')
            )
            // Retomada da avaliação não é manual (não limpa fila/
            // isenção); "baixar agora"/ANYTIME é decisão do usuário.
            "torrent" -> TorrentRuntime.resume(
                app, item.key.removePrefix("torrent:").toLong(),
                manual = manual
            )
        }
    }

    private fun itemRefForKey(app: Context, key: String): ItemRef? =
        collectItems().firstOrNull { it.key == key }

    /**
     * Pausa/cancelamento/exclusão manual: a espera deixa de valer.
     * Roda fora do mutex (UI/notificação); o tombstone de geração
     * impede a avaliação concorrente de ressuscitar a espera na
     * escrita por merge (ver mergeHeldKeys).
     */
    fun clearHeld(context: Context, key: String) {
        DownloadRuntime.prepare(context)
        recordCleared(key)
        DownloadRuntime.settingsStore?.update {
            if (key in it.automationHeldKeys) {
                it.copy(
                    automationHeldKeys = it.automationHeldKeys - key
                )
            } else {
                it
            }
        }
        _blocks.update { it - key }
        resumeFailures.remove(key)
        resumeNextTryElapsedMs.remove(key)
    }

    /** Item excluído: espera e modo por download somem junto. */
    fun clearItem(context: Context, key: String) {
        DownloadRuntime.prepare(context)
        recordCleared(key)
        DownloadRuntime.settingsStore?.update { settings ->
            val modes = decodeAutomationModes(
                settings.automationModes
            ).toMutableMap()
            modes.remove(key)
            settings.copy(
                automationModes = encodeAutomationModes(modes),
                automationHeldKeys = settings.automationHeldKeys - key
            )
        }
        _blocks.update { it - key }
        resumeFailures.remove(key)
        resumeNextTryElapsedMs.remove(key)
    }

    /**
     * "Baixar agora" de um item esperando: vira ANYTIME (decisão
     * explícita do usuário, gravada) e retoma na hora — EXCETO se
     * o somente Wi-Fi ainda bloqueia: ANYTIME ignora janela e
     * bateria, nunca o Wi-Fi. Bloqueado, segue esperando (held)
     * com motivo WIFI até o Wi-Fi voltar.
     */
    fun resumeNow(context: Context, key: String) {
        val app = context.applicationContext
        scope.launch {
            runCatching {
                mutex.withLock {
                    DownloadRuntime.prepare(app)
                    DownloadRuntime.init(app)
                    SegmentRuntime.startIfPersisted(app).join()
                    if (key.startsWith("torrent:")) {
                        TorrentRuntime.startIfPersisted(
                            app, gateAfterRestore = false
                        ).join()
                    }
                    val settings = DownloadRuntime.settingsStore
                        ?.current
                    val remaining = settings?.let {
                        blockAfterAnytime(
                            it.automationRules(),
                            readConditions(app),
                            isTorrent = key.startsWith("torrent:")
                        )
                    }
                    if (remaining != null) {
                        // Espera (re)adicionada revoga tombstone
                        // antigo, como markHeld: sem isto o merge
                        // da avaliação seguinte apagaria a espera.
                        revokeTombstone(key)
                        setModeLocked(
                            app, key, ItemAutomationMode.ANYTIME,
                            clearHeld = false
                        )
                        DownloadRuntime.settingsStore?.update {
                            it.copy(
                                automationHeldKeys =
                                    it.automationHeldKeys + key
                            )
                        }
                        _blocks.update { it + (key to remaining) }
                    } else {
                        setModeLocked(
                            app, key, ItemAutomationMode.ANYTIME,
                            clearHeld = true
                        )
                        itemRefForKey(app, key)?.let { item ->
                            if (item.status == "PAUSED") {
                                resumeItem(app, item, manual = true)
                            }
                        }
                    }
                }
                DownloadRuntime.ensureBackground(app, force = true)
                evaluate(app)
                FluxWidgetUpdater.update(app)
            }.onFailure {
                Log.w(TAG, "baixar agora falhou ($key)", it)
            }
        }
    }

    /** Troca o modo por download e reavalia (ANYTIME retoma). */
    fun setMode(
        context: Context,
        key: String,
        mode: ItemAutomationMode
    ) {
        val app = context.applicationContext
        scope.launch {
            runCatching {
                mutex.withLock {
                    DownloadRuntime.prepare(app)
                    val wasHeld = DownloadRuntime.settingsStore
                        ?.current?.automationHeldKeys
                        ?.contains(key) == true
                    if (mode == ItemAutomationMode.ANYTIME && wasHeld) {
                        DownloadRuntime.init(app)
                        SegmentRuntime.startIfPersisted(app).join()
                        if (key.startsWith("torrent:")) {
                            TorrentRuntime.startIfPersisted(
                                app, gateAfterRestore = false
                            ).join()
                        }
                        val settings = DownloadRuntime.settingsStore
                            ?.current
                        val remaining = settings?.let {
                            blockAfterAnytime(
                                it.automationRules(),
                                readConditions(app),
                                isTorrent = key.startsWith("torrent:")
                            )
                        }
                        if (remaining != null) {
                            // Somente Wi-Fi continua: modo vira
                            // ANYTIME, espera segue com motivo WIFI.
                            // Revoga tombstone e garante a chave em
                            // held, como markHeld/resumeNow.
                            revokeTombstone(key)
                            setModeLocked(
                                app, key, mode, clearHeld = false
                            )
                            DownloadRuntime.settingsStore?.update {
                                it.copy(
                                    automationHeldKeys =
                                        it.automationHeldKeys + key
                                )
                            }
                            _blocks.update { it + (key to remaining) }
                        } else {
                            setModeLocked(
                                app, key, mode, clearHeld = true
                            )
                            itemRefForKey(app, key)?.let { item ->
                                if (item.status == "PAUSED") {
                                    resumeItem(app, item, manual = true)
                                }
                            }
                        }
                    } else {
                        setModeLocked(
                            app, key, mode,
                            clearHeld = mode ==
                                ItemAutomationMode.ANYTIME
                        )
                    }
                }
                evaluate(app)
            }.onFailure {
                Log.w(TAG, "trocar modo de automação falhou ($key)", it)
            }
        }
    }

    private fun setModeLocked(
        app: Context,
        key: String,
        mode: ItemAutomationMode,
        clearHeld: Boolean
    ) {
        val store = DownloadRuntime.settingsStore ?: return
        store.update { settings ->
            val modes = decodeAutomationModes(
                settings.automationModes
            ).toMutableMap()
            if (mode == ItemAutomationMode.DEFAULT) {
                modes.remove(key)
            } else {
                modes[key] = mode
            }
            settings.copy(
                automationModes = encodeAutomationModes(modes),
                automationHeldKeys = if (clearHeld) {
                    settings.automationHeldKeys - key
                } else {
                    settings.automationHeldKeys
                }
            )
        }
        if (clearHeld) {
            _blocks.update { it - key }
        }
    }

    /**
     * Backup restaurado: regras globais vieram do arquivo, mas
     * modo por download e espera são deste aparelho e não viajam
     * no backup — limpar os antigos (podem apontar para downloads
     * de outro aparelho) e reavaliar na hora com as regras novas.
     * Item que esperava fica pausado manual, nunca retoma sozinho
     * por regra restaurada sem o usuário ver.
     */
    fun onBackupRestored(context: Context) {
        val app = context.applicationContext
        DownloadRuntime.prepare(app)
        // Dentro do mutex: avaliação em curso não pode gravar por
        // merge um held/modo antigo por cima da limpeza do restore
        // (nem a limpeza atropelar o merge dela).
        scope.launch {
            runCatching {
                mutex.withLock {
                    DownloadRuntime.settingsStore?.update {
                        it.copy(
                            automationModes = "",
                            automationHeldKeys = emptySet()
                        )
                    }
                    _blocks.update { emptyMap() }
                    resumeFailures.clear()
                    resumeNextTryElapsedMs.clear()
                }
                evaluate(app)
                FluxWidgetUpdater.update(app, force = true)
            }.onFailure {
                Log.w(TAG, "reavaliar pós-restore falhou", it)
            }
        }
    }

    /** Widget: pausa tudo (inclusive solta quem esperava). */
    fun pauseAll(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching {
                mutex.withLock {
                    DownloadRuntime.prepare(app)
                    DownloadRuntime.init(app)
                    SegmentRuntime.startIfPersisted(app).join()
                    // Ordem explícita do usuário no widget: sobe o
                    // torrent persistido p/ enxergar pausados também.
                    TorrentRuntime.startIfPersisted(
                        app, gateAfterRestore = false
                    ).join()
                    // Pausar tudo segura a fila ANTES de pausar os
                    // ativos: quem esperava vaga vira pausa manual,
                    // senão a vaga liberada promoveria a fila contra
                    // a ordem de pausar tudo.
                    TorrentRuntime.holdQueueForPauseAll()
                    val items = collectItems()
                    val widgetStates = widgetItems(app)
                    val byKey = items.associateBy { it.key }
                    for (key in pauseAllKeys(widgetStates)) {
                        byKey[key]?.let { item ->
                            runCatching { pauseItem(app, item) }
                                .onFailure {
                                    Log.w(
                                        TAG,
                                        "pausar tudo falhou ($key)", it
                                    )
                                }
                        }
                    }
                    // Pausar tudo é ordem manual: quem esperava a
                    // automação vira pausado manual e não retoma
                    // sozinho quando a janela abrir.
                    DownloadRuntime.settingsStore?.update {
                        it.copy(automationHeldKeys = emptySet())
                    }
                    _blocks.update { emptyMap() }
                }
                // Avalia depois (como resumeAll): blocos/alarme/
                // widget refletem o estado pós-pausa; pausado manual
                // não vira espera de novo na avaliação.
                evaluate(app)
                DownloadRuntime.ensureBackground(app, force = true)
                FluxWidgetUpdater.update(app)
            }.onFailure { Log.w(TAG, "pausar tudo falhou", it) }
        }
    }

    /** Widget: retoma quem o usuário pausou (não fura a automação). */
    fun resumeAll(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching {
                mutex.withLock {
                    DownloadRuntime.prepare(app)
                    DownloadRuntime.init(app)
                    SegmentRuntime.startIfPersisted(app).join()
                    TorrentRuntime.startIfPersisted(
                        app, gateAfterRestore = false
                    ).join()
                    val items = collectItems()
                    // block por item: retomar tudo só retoma quem
                    // pode baixar agora (sem furo de Wi-Fi/janela)
                    // e não converte pausa manual em espera.
                    val widgetStates = widgetItems(app)
                    val byKey = items.associateBy { it.key }
                    for (key in resumeAllKeys(widgetStates)) {
                        // Widget não fura fila/teto de seed: quem
                        // espera neles não foi pausado pelo usuário.
                        if (key.startsWith("torrent:") &&
                            TorrentRuntime.waitReasonFor(
                                key.removePrefix("torrent:")
                                    .toLongOrNull() ?: -1L
                            ) != null
                        ) {
                            continue
                        }
                        byKey[key]?.let { item ->
                            runCatching { resumeItem(app, item) }
                                .onFailure {
                                    Log.w(
                                        TAG,
                                        "retomar tudo falhou ($key)", it
                                    )
                                }
                        }
                    }
                }
                DownloadRuntime.ensureBackground(app, force = true)
                evaluate(app)
                FluxWidgetUpdater.update(app)
            }.onFailure { Log.w(TAG, "retomar tudo falhou", it) }
        }
    }

    private fun readConditions(app: Context): AutomationConditions {
        val calendar = Calendar.getInstance()
        val minute = calendar.get(Calendar.HOUR_OF_DAY) * 60 +
            calendar.get(Calendar.MINUTE)
        val onWifi = try {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val network = cm?.activeNetwork
            val caps = network?.let { cm.getNetworkCapabilities(it) }
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } catch (_: Exception) {
            false
        }
        var percent: Int? = null
        var charging = false
        try {
            val battery = app.registerReceiver(
                null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
            if (battery != null) {
                val level = battery.getIntExtra(
                    BatteryManager.EXTRA_LEVEL, -1
                )
                val scale = battery.getIntExtra(
                    BatteryManager.EXTRA_SCALE, -1
                )
                if (level >= 0 && scale > 0) {
                    percent = (level * 100 / scale).coerceIn(0, 100)
                }
                val status = battery.getIntExtra(
                    BatteryManager.EXTRA_STATUS, -1
                )
                val plugged = battery.getIntExtra(
                    BatteryManager.EXTRA_PLUGGED, 0
                )
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL ||
                    plugged != 0
            }
        } catch (_: Exception) {
            // Bateria ilegível: percent null nunca pausa por chute.
        }
        return AutomationConditions(
            minuteOfDay = minute,
            onWifi = onWifi,
            batteryPercent = percent,
            charging = charging
        )
    }

    /**
     * Alarme inexato na próxima borda da janela (abrir/fechar):
     * acorda o app para segurar/retomar mesmo com o processo morto.
     * setWindow não exige permissão de alarme exato; a entrega pode
     * atrasar alguns minutos (declarado na tela).
     */
    private fun scheduleWindowAlarm(app: Context) {
        val settings = DownloadRuntime.settingsStore?.current ?: return
        val alarm = app.getSystemService(AlarmManager::class.java)
            ?: return
        val intent = Intent(app, AutomationReceiver::class.java)
            .setAction(ACTION_EVALUATE)
        val pending = PendingIntent.getBroadcast(
            app, ALARM_REQUEST, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )
        val windowRelevant = settings.automationEnabled ||
            decodeAutomationModes(settings.automationModes).values
                .any { it == ItemAutomationMode.SCHEDULED }
        if (!windowRelevant) {
            alarm.cancel(pending)
            return
        }
        val calendar = Calendar.getInstance()
        val minute = calendar.get(Calendar.HOUR_OF_DAY) * 60 +
            calendar.get(Calendar.MINUTE)
        val boundary = minutesUntilWindowBoundary(
            minute,
            settings.automationStartMinute,
            settings.automationEndMinute
        ) ?: run {
            alarm.cancel(pending)
            return
        }
        val trigger = Calendar.getInstance().apply {
            add(Calendar.MINUTE, boundary.coerceAtLeast(1))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        runCatching {
            alarm.setWindow(
                AlarmManager.RTC_WAKEUP, trigger, 10 * 60_000L, pending
            )
        }.onFailure {
            Log.w(TAG, "alarme da janela falhou", it)
        }
    }
}
