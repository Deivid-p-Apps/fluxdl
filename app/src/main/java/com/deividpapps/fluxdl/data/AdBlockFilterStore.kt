package com.deividpapps.fluxdl.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Estado observável da tela de filtros do bloqueador. */
data class AdBlockFiltersState(
    val loading: Boolean = true,
    val enabled: Boolean = true,
    val builtinEnabled: Boolean = true,
    val lists: List<FilterListInfo> = emptyList(),
    /** Ids com download/atualização em curso ("install" = nova lista). */
    val busyIds: Set<String> = emptySet(),
    val loadError: String? = null,
    /**
     * Estatísticas do snapshot PUBLICADO (o que o WebView consulta de
     * verdade), não da soma dos metadados: lista com arquivo ausente,
     * duplicada entre listas ou geral desligado não infla o número.
     * Geral desligado publica zero.
     */
    val publishedListCount: Int = 0,
    val publishedRuleCount: Int = 0,
    /** Regras ativas fora do snapshot pelo teto agregado (>0 = parcial). */
    val publishedTruncatedRuleCount: Int = 0
) {
    val totalSizeBytes: Long get() = lists.sumOf { it.sizeBytes }
}

/**
 * Dono das listas de filtros instaladas: metadados em SharedPreferences
 * (leitura barata na abertura, toggles valem desde o primeiro frame) e o
 * texto de cada lista em `filesDir/adblock_filters/` — armazenamento
 * local, não cacheDir: lista que o usuário instalou não pode sumir numa
 * limpeza de cache do sistema sem aviso. Escrita atômica (tmp + fsync +
 * rename), download só HTTPS (HTTP só com confirmação explícita e sem
 * downgrade em redirect), teto de tamanho/regras e parse fora da main.
 *
 * A consulta do WebView lê [snapshot] (volátil, imutável): instalar,
 * desativar ou remover troca o snapshot na hora, sem IO nem lock no
 * caminho quente.
 */
object AdBlockFilterStore {
    private const val PREFS = "fluxdl_adblock_filters"
    private const val KEY_META = "meta_v1"
    private const val DIR_NAME = "adblock_filters"

    /** Deadline total do download de uma lista (redirects inclusos). */
    private const val DOWNLOAD_DEADLINE_MS = 60_000L

    /** Parse simultâneo na carga inicial (pico de memória). */
    private const val MAX_PARALLEL_PARSES: Int = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    /** Serializa instalar/atualizar/remover (download incluso). */
    private val operationMutex = Mutex()

    /** Torna marcar/desmarcar busy atômico em relação a outra operação. */
    private val busyLock = Any()

    /**
     * Marca [keys] como ocupadas já no enfileiramento (antes de esperar
     * o [operationMutex]): sair da tela e voltar mostra busy correto
     * mesmo pra operação ainda na fila, e remover/atualizar a mesma
     * lista em paralelo é recusado na hora. False se alguma já ocupada.
     */
    private fun tryMarkBusy(keys: Set<String>): Boolean =
        synchronized(busyLock) {
            if (keys.any { it in _state.value.busyIds }) {
                false
            } else {
                _state.update { it.copy(busyIds = it.busyIds + keys) }
                true
            }
        }

    private fun unmarkBusy(keys: Set<String>) {
        synchronized(busyLock) {
            _state.update { it.copy(busyIds = it.busyIds - keys) }
        }
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var currentSnapshot: AdBlockSnapshot = AdBlockSnapshot.builtinOnly()

    /**
     * Geração de rebuild/publicação: cada rebuild reivindica um número
     * antes de capturar estado/parse e só publica se o seu número for
     * maior que o último publicado. Rebuild velho que termina depois do
     * novo é descartado — estruturalmente incapaz de publicar snapshot
     * velho por cima do novo, sem serializar a montagem pesada.
     */
    private val rebuildGeneration = AtomicLong(0)
    private var publishedGeneration = 0L
    private val publishLock = Any()

    /** Snapshot ativo pro shouldInterceptRequest/navegação (sem lock). */
    fun snapshot(): AdBlockSnapshot = currentSnapshot

    private val _state = MutableStateFlow(AdBlockFiltersState())
    val state: StateFlow<AdBlockFiltersState> = _state.asStateFlow()

    /** Listas já parseadas em memória (ativas ou não), por id. */
    private val parsedById = mutableMapOf<String, ParsedFilterList>()
    private val parsedLock = Any()

    /** Carga inicial/recarga em curso (instalar espera ela terminar). */
    @Volatile
    private var loadJob: Job? = null

    /**
     * Espera a carga das listas salvas terminar: instalar/atualizar
     * durante a carga lia parsedById vazio e o teto agregado de regras
     * passava batido (só o truncamento do snapshot segurava depois).
     * Loop porque uma recarga pode começar enquanto esperávamos a
     * anterior. Carga que falhou põe loading=false e libera.
     */
    private suspend fun awaitListsLoaded() {
        while (_state.value.loading) {
            val job = loadJob ?: break
            job.join()
        }
    }

    /**
     * Prepara o barato na main (metadados/toggles) e carrega o texto das
     * listas em IO. Idempotente: chamadas seguintes não recarregam.
     */
    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        val meta = readMeta(ctx)
        // Toggles já valem antes das listas carregarem: quem desligou o
        // bloqueador não volta a bloquear só porque o app reabriu. As
        // estatísticas nascem do snapshot publicado aqui (só embutida,
        // ou zero desligado), não dos metadados ainda não conferidos.
        val initial = buildAdBlockSnapshot(
            meta.enabled, meta.builtinEnabled, emptyList()
        )
        currentSnapshot = initial
        _state.value = AdBlockFiltersState(
            loading = true,
            enabled = meta.enabled,
            builtinEnabled = meta.builtinEnabled,
            lists = meta.lists,
            publishedListCount = initial.activeListCount,
            publishedRuleCount = initial.activeBlockRuleCount
        )
        loadJob = scope.launch { loadCachedLists() }
    }

    /** Recarrega do disco (retry da tela após erro de leitura). */
    fun reload() {
        if (appContext == null) return
        _state.update { it.copy(loading = true, loadError = null) }
        loadJob = scope.launch { loadCachedLists() }
    }

    /**
     * Carrega as listas salvas o mais cedo possível (init na
     * Application) e em PARALELO (parse de cada uma em Default): a
     * janela inicial em que só a embutida bloqueia é a do parse da
     * maior lista, não a soma de todas. Não trava a abertura do app;
     * enquanto carrega, a tela de filtros declara isso e a embutida
     * já vale. Teto agregado também aqui: lista salva além do teto
     * (instalada antes dele existir) não é parseada/carregada e o
     * card dela explica — arquivo fica, remover outra e recarregar
     * recupera.
     */
    private suspend fun loadCachedLists() {
        val ctx = appContext ?: return
        mutex.withLock {
            try {
                // Pré-seleção pelo metadado: quem já estoura o teto
                // agregado nem é parseado (memória). Contagem real é
                // reconferida depois do parse, na ordem das listas.
                var metaBudget = AD_FILTER_MAX_TOTAL_RULES
                val fitsByMeta = _state.value.lists.associate { info ->
                    // Arquivo ausente/oversize não consome orçamento:
                    // ele nem vai ser parseado.
                    val file = listFile(ctx, info.id)
                    val loadable = file.isFile &&
                        file.length() <= AD_FILTER_MAX_BYTES
                    val fits = !loadable ||
                        info.supportedRuleCount <= metaBudget
                    if (fits && loadable) {
                        metaBudget -= info.supportedRuleCount
                    }
                    info.id to fits
                }
                // Parse novo montado à parte e trocado de uma vez no fim:
                // falha no meio não deixa o snapshot seguinte sem listas.
                // Paralelismo limitado (3): 20 listas parseando juntas
                // estouravam o pico de memória em aparelho fraco — texto
                // + conjuntos de cada uma vivos ao mesmo tempo.
                val parsePermits = Semaphore(MAX_PARALLEL_PARSES)
                val loaded = coroutineScope {
                    _state.value.lists.map { info ->
                        async(Dispatchers.Default) {
                            parsePermits.withPermit {
                                loadOneCachedList(
                                    ctx, info,
                                    fitsByMeta[info.id] == true
                                )
                            }
                        }
                    }.awaitAll()
                }
                val loadedParsed = mutableMapOf<String, ParsedFilterList>()
                var parsedBudget = AD_FILTER_MAX_TOTAL_RULES
                val lists = loaded.map { (info, parsed) ->
                    when {
                        parsed == null -> info
                        parsed.supportedRuleCount > parsedBudget -> info.copy(
                            blockRuleCount = 0,
                            exceptionRuleCount = 0,
                            lastError = totalRulesCapMessage()
                        )
                        else -> {
                            parsedBudget -= parsed.supportedRuleCount
                            loadedParsed[info.id] = parsed
                            info
                        }
                    }
                }
                val loadedIds = lists.map { it.id }.toSet()
                synchronized(parsedLock) {
                    // Lista instalada DURANTE a carga (recarga em
                    // paralelo) não some: parse dela é preservado.
                    val preserved = parsedById.filterKeys {
                        it !in loadedIds
                    }
                    parsedById.clear()
                    parsedById.putAll(loadedParsed)
                    parsedById.putAll(preserved)
                }
                _state.update { st ->
                    // Toggle mexido durante a carga vence o metadado
                    // capturado no início; lista removida não ressuscita;
                    // lista instalada durante a carga fica.
                    val enabledById = st.lists.associate { it.id to it.enabled }
                    val kept = lists
                        .filter { it.id in enabledById }
                        .map { it.copy(enabled = enabledById.getValue(it.id)) }
                    val installedDuringLoad = st.lists
                        .filter { it.id !in loadedIds }
                    st.copy(
                        loading = false,
                        lists = (kept + installedDuringLoad)
                            .sortedBy { it.name.lowercase() },
                        loadError = null
                    )
                }
                rebuildSnapshot()
                persistMetaLocked()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        loading = false,
                        loadError = "Não foi possível ler as listas salvas. " +
                            "Toque em tentar de novo; se continuar, " +
                            "reinstale as listas."
                    )
                }
            }
        }
    }

    private fun totalRulesCapMessage(): String =
        "Lista acima do limite total de regras " +
            "($AD_FILTER_MAX_TOTAL_RULES somando todas as listas) e " +
            "não foi carregada. Remova outra lista e atualize esta."

    /** Uma lista salva -> metadado conferido + parse (null = ignorada). */
    private fun loadOneCachedList(
        ctx: Context,
        info: FilterListInfo,
        fitsTotalCap: Boolean
    ): Pair<FilterListInfo, ParsedFilterList?> {
        val file = listFile(ctx, info.id)
        return when {
            // Arquivo ausente não mente tamanho nem regras:
            // zera os dois até baixar de novo.
            !file.isFile -> info.copy(
                sizeBytes = 0L,
                blockRuleCount = 0,
                exceptionRuleCount = 0,
                ignoredRuleCount = 0,
                cosmeticRuleCount = 0,
                lastError = "Arquivo da lista não encontrado " +
                    "no armazenamento local. Atualize para baixar de novo."
            ) to null
            file.length() > AD_FILTER_MAX_BYTES -> info.copy(
                sizeBytes = file.length(),
                blockRuleCount = 0,
                exceptionRuleCount = 0,
                ignoredRuleCount = 0,
                cosmeticRuleCount = 0,
                lastError = "Arquivo da lista acima do limite " +
                    "de tamanho e foi ignorado."
            ) to null
            !fitsTotalCap -> info.copy(
                sizeBytes = file.length(),
                blockRuleCount = 0,
                exceptionRuleCount = 0,
                lastError = totalRulesCapMessage()
            ) to null
            else -> {
                val parsed = parseFilterList(file.readText(Charsets.UTF_8))
                if (parsed.supportedRuleCount == 0) {
                    info.copy(
                        sizeBytes = file.length(),
                        blockRuleCount = 0,
                        exceptionRuleCount = 0,
                        ignoredRuleCount = parsed.ignoredRuleCount,
                        cosmeticRuleCount = parsed.cosmeticRuleCount,
                        lastError = "A lista salva não tem " +
                            "regras suportadas e foi ignorada."
                    ) to null
                } else {
                    info.copy(
                        sizeBytes = file.length(),
                        blockRuleCount = parsed.blockRuleCount,
                        exceptionRuleCount = parsed.exceptionRuleCount,
                        ignoredRuleCount = parsed.ignoredRuleCount,
                        cosmeticRuleCount = parsed.cosmeticRuleCount,
                        lastError = null
                    ) to parsed
                }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        _state.update { it.copy(enabled = enabled) }
        scheduleRebuildAndPersist()
    }

    fun setBuiltinEnabled(enabled: Boolean) {
        _state.update { it.copy(builtinEnabled = enabled) }
        scheduleRebuildAndPersist()
    }

    fun setListEnabled(id: String, enabled: Boolean) {
        _state.update { st ->
            st.copy(
                lists = st.lists.map {
                    if (it.id == id) it.copy(enabled = enabled) else it
                }
            )
        }
        scheduleRebuildAndPersist()
    }

    /** Renomeia lista instalada (restauração de backup). Nome já
     *  vem saneado da camada de backup; vazio não apaga o atual. */
    fun setListName(id: String, name: String) {
        val clean = name.trim().take(80)
        if (clean.isEmpty()) return
        _state.update { st ->
            st.copy(
                lists = st.lists.map {
                    if (it.id == id) it.copy(name = clean) else it
                }
            )
        }
        scheduleRebuildAndPersist()
    }

    /**
     * Rebuild fora da main: unir dezenas de milhares de domínios no
     * toque roubaria frame. Com o geral desligado o snapshot é o
     * singleton vazio, então publica na hora (desligar vale já) e só a
     * persistência vai pra background.
     */
    private fun scheduleRebuildAndPersist() {
        if (!_state.value.enabled) {
            rebuildSnapshot()
            scope.launch { mutex.withLock { persistMetaLocked() } }
        } else {
            scope.launch(Dispatchers.Default) {
                rebuildSnapshot()
                mutex.withLock { persistMetaLocked() }
            }
        }
    }

    /**
     * Instala uma lista nova. Se a URL já existe, é reinstalação
     * explícita pedida na tela e reativa a lista. Falha nunca destrói
     * cache bom: download/parse validados antes de qualquer escrita no
     * arquivo definitivo.
     *
     * A operação é do store, não da tela: roda no escopo próprio (IO)
     * e quem chama só aguarda o resultado — sair da tela cancela a
     * espera, nunca a instalação, que conclui e publica estado,
     * snapshot e metadados em background. Idem atualizar/remover.
     */
    suspend fun install(
        rawUrl: String,
        allowHttp: Boolean
    ): Result<FilterListInfo> {
        val ctx = appContext
            ?: return Result.failure(IllegalStateException("App não iniciado."))
        val url = validateFilterListUrl(rawUrl, allowHttp)
            .getOrElse { return Result.failure(it) }
        val id = idForUrl(url)
        val existing = _state.value.lists.firstOrNull { it.id == id }
        if (existing == null && _state.value.lists.size >= AD_FILTER_MAX_LISTS) {
            return Result.failure(
                IllegalStateException(
                    "Limite de $AD_FILTER_MAX_LISTS listas instaladas. " +
                        "Remova uma para instalar outra."
                )
            )
        }
        val busyKeys = setOf("install", id)
        if (!tryMarkBusy(busyKeys)) {
            return Result.failure(
                IllegalStateException("Já há um download em andamento.")
            )
        }
        return scope.async {
            try {
                operationMutex.withLock {
                    downloadAndStore(
                        ctx, id, url, existing, explicitInstall = true
                    )
                }
            } finally {
                unmarkBusy(busyKeys)
            }
        }.await()
    }

    /**
     * Atualiza uma lista instalada preservando ativada/desativada;
     * erro mantém o cache anterior.
     */
    suspend fun update(id: String): Result<FilterListInfo> {
        val ctx = appContext
            ?: return Result.failure(IllegalStateException("App não iniciado."))
        val existing = _state.value.lists.firstOrNull { it.id == id }
            ?: return Result.failure(
                IllegalStateException("Lista não encontrada.")
            )
        // Lista instalada via HTTP confirmado continua atualizável; o
        // download em si nunca aceita downgrade de HTTPS pra HTTP.
        val busyKeys = setOf(id)
        if (!tryMarkBusy(busyKeys)) {
            return Result.failure(
                IllegalStateException("Já há um download em andamento.")
            )
        }
        return scope.async {
            try {
                operationMutex.withLock {
                    downloadAndStore(
                        ctx, id, existing.url, existing,
                        explicitInstall = false,
                        allowHttp = isPlainHttpFilterUrl(existing.url)
                    )
                }
            } finally {
                unmarkBusy(busyKeys)
            }
        }.await()
    }

    /**
     * Atualiza todas as instaladas, sequencial no escopo do store:
     * sair da tela não interrompe a fila, todas já nascem marcadas
     * busy (voltar mostra o estado certo e nenhuma pode ser removida
     * ou atualizada em paralelo no meio da fila). Falha de uma fica
     * no card dela e não para as outras.
     */
    fun updateAll() {
        val ctx = appContext ?: return
        val queued = _state.value.lists.filter { tryMarkBusy(setOf(it.id)) }
        if (queued.isEmpty()) return
        scope.launch {
            for (info in queued) {
                try {
                    operationMutex.withLock {
                        downloadAndStore(
                            ctx, info.id, info.url, info,
                            explicitInstall = false,
                            allowHttp = isPlainHttpFilterUrl(info.url)
                        )
                    }
                } finally {
                    unmarkBusy(setOf(info.id))
                }
            }
        }
    }

    /** Atualiza em background as ativadas vencidas (> 7 dias). */
    fun refreshStaleIfNeeded() {
        val now = System.currentTimeMillis()
        val stale = _state.value.lists.filter { isFilterListStale(it, now) }
        if (stale.isEmpty()) return
        scope.launch {
            for (info in stale) {
                // Sequencial e silencioso: falha fica no card da lista,
                // sem interromper as outras nem bloquear a tela.
                update(info.id)
            }
        }
    }

    /**
     * Remove a lista: sai do snapshot e libera o arquivo. Como as
     * outras operações, é do store (escopo IO próprio): rebuild em
     * Default e persistência/apagar em IO, nunca na thread de quem
     * chamou, e sair da tela não cancela a remoção enfileirada.
     */
    suspend fun remove(id: String): Result<Unit> {
        val ctx = appContext
            ?: return Result.failure(IllegalStateException("App não iniciado."))
        val busyKeys = setOf(id)
        if (!tryMarkBusy(busyKeys)) {
            return Result.failure(
                IllegalStateException(
                    "Aguarde a operação em andamento nesta lista."
                )
            )
        }
        return scope.async {
            try {
                operationMutex.withLock {
                    mutex.withLock {
                        synchronized(parsedLock) { parsedById.remove(id) }
                        _state.update { st ->
                            st.copy(
                                lists = st.lists.filterNot { it.id == id }
                            )
                        }
                        withContext(Dispatchers.Default) {
                            rebuildSnapshot()
                        }
                        // Já estamos em IO (escopo do store): commit()
                        // síncrono aqui nunca toca a main.
                        persistMetaLocked()
                        try {
                            listFile(ctx, id).delete()
                            tmpFile(ctx, id).delete()
                        } catch (_: Exception) {
                            // Arquivo órfão sem metadados não é relido.
                        }
                        Result.success(Unit)
                    }
                }
            } finally {
                unmarkBusy(busyKeys)
            }
        }.await()
    }

    private suspend fun downloadAndStore(
        ctx: Context,
        id: String,
        url: String,
        @Suppress("UNUSED_PARAMETER") existingHint: FilterListInfo?,
        explicitInstall: Boolean,
        allowHttp: Boolean = isPlainHttpFilterUrl(url)
    ): Result<FilterListInfo> {
        // Re-resolve sob operationMutex: a lista pode ter sido removida
        // ou instalada enquanto esta operação esperava a vez.
        val existing = _state.value.lists.firstOrNull { it.id == id }
        if (existing == null && _state.value.lists.size >= AD_FILTER_MAX_LISTS) {
            return Result.failure(
                IllegalStateException(
                    "Limite de $AD_FILTER_MAX_LISTS listas instaladas. " +
                        "Remova uma para instalar outra."
                )
            )
        }
        // Atualização de lista que sumiu enquanto esperava a vez não
        // ressuscita como instalação nova.
        if (!explicitInstall && existing == null) {
            return Result.failure(
                IllegalStateException("Lista não encontrada.")
            )
        }
        // Busy já marcado por quem enfileirou (install/update/updateAll)
        // e desmarcado no finally da operação no escopo do store.
        try {
            // Cleartext pela política única: lista HTTP só baixa com a
            // confirmação explícita já dada na tela (allowHttp); sem
            // ela, nem tenta — o manifesto libera a plataforma, quem
            // trava é esta decisão.
            if (!cleartextFetchAllowed(
                    url, userConfirmedHttp = allowHttp
                )
            ) {
                val error = IllegalStateException(
                    "Link HTTP precisa de confirmação."
                )
                markError(id, error.message)
                return Result.failure(error)
            }
            val bytes = withContext(Dispatchers.IO) {
                downloadFilterBytes(url, allowHttp)
            }.getOrElse { error ->
                markError(id, error.message)
                return Result.failure(error)
            }
            // Download bloqueante tem deadline próprio; se a coroutine
            // foi cancelada enquanto ele rodava, nada é gravado.
            currentCoroutineContext().ensureActive()
            val text = decodeFilterListText(bytes).getOrElse { error ->
                markError(id, error.message)
                return Result.failure(error)
            }
            val parsed = withContext(Dispatchers.Default) {
                parseFilterList(text)
            }
            currentCoroutineContext().ensureActive()
            if (parsed.supportedRuleCount == 0) {
                val error = IllegalStateException(
                    "Nenhuma regra suportada encontrada. Confira se o link " +
                        "é de uma lista de filtros (EasyList/hosts)."
                )
                markError(id, error.message)
                return Result.failure(error)
            }
            // Teto/sanidade só com a carga inicial terminada: antes
            // dela parsedById está vazio e a contagem lia zero.
            awaitListsLoaded()
            currentCoroutineContext().ensureActive()
            // Piso de sanidade antes de tocar no cache: queda drástica
            // de regras ou conteúdo que não é lista mantém o arquivo bom.
            // A base da queda é o parse realmente em memória (cache
            // quebrado/ausente não bloqueia a recuperação).
            val existingSupported = synchronized(parsedLock) {
                parsedById[id]?.supportedRuleCount ?: 0
            }
            filterListSanityError(
                existingSupportedRules = existingSupported,
                newSupportedRules = parsed.supportedRuleCount,
                meaningfulLines = meaningfulFilterLineCount(text)
            )?.let { message ->
                val error = IllegalStateException(message)
                markError(id, error.message)
                return Result.failure(error)
            }
            // Teto agregado de regras parseadas: recusar com números,
            // mantendo o cache bom, em vez de instalar truncando
            // escondido ou estourar memória com 20 listas grandes.
            // Conta ativadas E desativadas (parse ocupa memória dos
            // dois jeitos); por lista, maior entre parse e metadado.
            val otherListsRules = filterCapOtherRules(
                otherListIds = _state.value.lists
                    .map { it.id }.filter { it != id },
                parsedRuleCounts = synchronized(parsedLock) {
                    parsedById.mapValues { it.value.supportedRuleCount }
                },
                metadataRuleCounts = _state.value.lists.associate {
                    it.id to it.supportedRuleCount
                }
            )
            filterTotalRulesError(
                otherListsRules, parsed.supportedRuleCount
            )?.let { message ->
                val error = IllegalStateException(message)
                markError(id, error.message)
                return Result.failure(error)
            }
            val totalAfter = _state.value.totalSizeBytes -
                (existing?.sizeBytes ?: 0L) + bytes.size
            if (totalAfter > AD_FILTER_MAX_TOTAL_BYTES) {
                val error = IllegalStateException(
                    "Limite de armazenamento das listas atingido. " +
                        "Remova uma lista para liberar espaço."
                )
                markError(id, error.message)
                return Result.failure(error)
            }
            return mutex.withLock {
                // Escrita atômica: tmp no mesmo diretório + fsync + rename.
                // Queda no meio nunca deixa arquivo definitivo truncado.
                withContext(Dispatchers.IO) {
                    val dir = filtersDir(ctx)
                    dir.mkdirs()
                    val tmp = tmpFile(ctx, id)
                    FileOutputStream(tmp).use { out ->
                        out.write(bytes)
                        out.fd.sync()
                    }
                    if (!tmp.renameTo(listFile(ctx, id))) {
                        tmp.delete()
                        throw IllegalStateException(
                            "Não foi possível salvar a lista no aparelho."
                        )
                    }
                }
                // Estado ativado mais recente: toggle mexido durante o
                // download vence; atualização preserva, só instalação
                // explícita reativa.
                val latest = _state.value.lists.firstOrNull { it.id == id }
                val info = FilterListInfo(
                    id = id,
                    name = parsed.title ?: latest?.name ?: existing?.name
                        ?: fallbackFilterListName(url),
                    url = url,
                    enabled = enabledAfterFilterListDownload(
                        existingEnabled = latest?.enabled ?: existing?.enabled,
                        explicitInstall = explicitInstall
                    ),
                    updatedAtMs = System.currentTimeMillis(),
                    sizeBytes = bytes.size.toLong(),
                    blockRuleCount = parsed.blockRuleCount,
                    exceptionRuleCount = parsed.exceptionRuleCount,
                    ignoredRuleCount = parsed.ignoredRuleCount,
                    cosmeticRuleCount = parsed.cosmeticRuleCount,
                    lastError = null
                )
                synchronized(parsedLock) { parsedById[id] = parsed }
                _state.update { st ->
                    st.copy(
                        lists = (st.lists.filterNot { it.id == id } + info)
                            .sortedBy { it.name.lowercase() }
                    )
                }
                // Conclusão independente do chamador: esta função só
                // roda no escopo do store, e mesmo assim o rebuild
                // (união de dezenas de milhares de domínios) vai pra
                // Default e o commit() síncrono pra IO — nunca main,
                // nem quando a tela disparou e já saiu.
                withContext(Dispatchers.Default) { rebuildSnapshot() }
                withContext(Dispatchers.IO) { persistMetaLocked() }
                Result.success(info)
            }
        } catch (e: CancellationException) {
            // Cancelamento não é erro da lista nem grava lastError.
            throw e
        } catch (e: Exception) {
            val human = humanizeError(e, UserAction.FILTER)
            markError(id, human)
            return Result.failure(IllegalStateException(human))
        }
    }

    private fun markError(id: String, message: String?) {
        if (message.isNullOrBlank()) return
        // Persistido já humanizado: erro cru velho não sobrevive a update.
        val human = humanizeEngineText(message, UserAction.FILTER)
        _state.update { st ->
            st.copy(
                lists = st.lists.map {
                    if (it.id == id) it.copy(lastError = human) else it
                }
            )
        }
        scope.launch { mutex.withLock { persistMetaLocked() } }
    }

    /**
     * Monta e publica o snapshot. A geração é reivindicada ANTES de
     * capturar estado/parse e a publicação só acontece se ela for maior
     * que a última publicada: rebuild velho terminando depois do novo é
     * descartado, nunca sobrescreve. A montagem pesada roda fora de
     * qualquer lock (toggles chamam em Dispatchers.Default); o lock de
     * publicação é só comparar geração, trocar a referência volátil e
     * sincronizar as estatísticas exibidas com o snapshot publicado.
     */
    private fun rebuildSnapshot() {
        val generation = rebuildGeneration.incrementAndGet()
        val st = _state.value
        val active = if (!st.enabled) {
            emptyList()
        } else {
            synchronized(parsedLock) {
                st.lists.filter { it.enabled }.mapNotNull { parsedById[it.id] }
            }
        }
        val snapshot = buildAdBlockSnapshot(
            st.enabled, st.builtinEnabled, active
        )
        synchronized(publishLock) {
            if (generation <= publishedGeneration) return
            publishedGeneration = generation
            currentSnapshot = snapshot
            _state.update {
                it.copy(
                    publishedListCount = snapshot.activeListCount,
                    publishedRuleCount = snapshot.activeBlockRuleCount,
                    publishedTruncatedRuleCount = snapshot.truncatedRuleCount
                )
            }
        }
    }

    // ---- download ----

    /**
     * Baixa o texto da lista com teto de bytes, deadline total e
     * redirects controlados: só http(s), nunca downgrade HTTPS->HTTP,
     * no máximo 5 saltos e redirect pra host local/privado só quando
     * o salto atual já é local (julgado salto a salto: servidor
     * público nunca manda o app bater na rede do usuário, mesmo se a
     * lista começou local e passou por um host público no meio).
     * Só HTTP 200 inteiro vale: 206/truncado nunca substitui cache bom.
     * Sem descompressão manual: pedimos identidade, corpo compactado
     * (gzip/deflate/br) é erro claro e zip/bomba não têm caminho aqui.
     * Bloqueante em IO, no escopo do store.
     *
     * Limite declarado: o julgamento é pelo host da URL, sem resolver
     * DNS antes — nome público que resolve pra IP local (DNS
     * rebinding) não é detectado aqui; fechar isso exigiria resolver
     * e fixar o IP da conexão, fora do escopo desta tela.
     */
    private fun downloadFilterBytes(
        url: String,
        allowHttp: Boolean
    ): Result<ByteArray> {
        val deadlineNanos = System.nanoTime() + DOWNLOAD_DEADLINE_MS * 1_000_000L
        fun remainingMs(): Long =
            (deadlineNanos - System.nanoTime()) / 1_000_000L
        fun timeoutFailure(): Result<ByteArray> = Result.failure(
            IllegalStateException(
                "Tempo esgotado ao baixar a lista; a salva foi mantida."
            )
        )
        var current = url
        var redirects = 0
        while (true) {
            if (remainingMs() <= 0) return timeoutFailure()
            val connection = try {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = minOf(10_000L, remainingMs())
                        .coerceAtLeast(1L).toInt()
                    readTimeout = minOf(20_000L, remainingMs())
                        .coerceAtLeast(1L).toInt()
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "FluxDL/0.1 (Android)")
                    setRequestProperty("Accept", "text/plain, */*;q=0.1")
                    setRequestProperty("Accept-Encoding", "identity")
                }
            } catch (e: Exception) {
                return Result.failure(
                    IllegalStateException(
                        humanizeError(e, UserAction.FILTER)
                    )
                )
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                        ?: return Result.failure(
                            IllegalStateException(
                                "O servidor redirecionou sem destino (HTTP $code)."
                            )
                        )
                    if (++redirects > 5) {
                        return Result.failure(
                            IllegalStateException(
                                "Redirecionamentos demais ao baixar a lista."
                            )
                        )
                    }
                    val next = try {
                        URL(URL(current), location).toString()
                    } catch (_: Exception) {
                        return Result.failure(
                            IllegalStateException(
                                "Redirecionamento inválido do servidor."
                            )
                        )
                    }
                    val wasHttps = current.startsWith("https://", true)
                    val nextValid = validateFilterListUrl(
                        next, allowHttp = allowHttp && !wasHttps
                    ).getOrElse {
                        return Result.failure(
                            IllegalStateException(
                                "Redirecionamento para endereço não " +
                                    "permitido foi barrado."
                            )
                        )
                    }
                    // Por salto: só quem já está na rede local pode
                    // redirecionar pra dentro dela. Local -> público
                    // -> local é barrado no segundo salto.
                    if (!filterRedirectToLocalAllowed(current, nextValid)) {
                        return Result.failure(
                            IllegalStateException(
                                "Redirecionamento para endereço da rede " +
                                    "local foi barrado."
                            )
                        )
                    }
                    current = nextValid
                    continue
                }
                // Pedimos identidade; compactado mesmo assim é erro
                // claro, nunca corpo binário fingindo ser texto.
                filterContentEncodingError(connection.contentEncoding)?.let {
                    return Result.failure(IllegalStateException(it))
                }
                val declared = connection.contentLengthLong
                filterDownloadIntegrityError(code, declared, null)?.let {
                    return Result.failure(IllegalStateException(it))
                }
                if (declared > AD_FILTER_MAX_BYTES) {
                    return Result.failure(
                        IllegalStateException(
                            "Lista maior que o limite de " +
                                "${AD_FILTER_MAX_BYTES / (1024 * 1024)} MB."
                        )
                    )
                }
                val bytes = connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        if (remainingMs() <= 0) return timeoutFailure()
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > AD_FILTER_MAX_BYTES) {
                            return Result.failure(
                                IllegalStateException(
                                    "Lista maior que o limite de " +
                                        "${AD_FILTER_MAX_BYTES / (1024 * 1024)} MB."
                                )
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                    out.toByteArray()
                }
                if (bytes.isEmpty()) {
                    return Result.failure(
                        IllegalStateException("A lista baixada está vazia.")
                    )
                }
                // Corpo menor/maior que o declarado é truncado/excesso:
                // erro, cache anterior intacto.
                filterDownloadIntegrityError(code, declared, bytes.size)
                    ?.let { return Result.failure(IllegalStateException(it)) }
                return Result.success(bytes)
            } catch (e: Exception) {
                return Result.failure(
                    IllegalStateException(
                        humanizeError(e, UserAction.FILTER)
                    )
                )
            } finally {
                connection.disconnect()
            }
        }
    }

    // ---- persistência ----

    private data class Meta(
        val enabled: Boolean,
        val builtinEnabled: Boolean,
        val lists: List<FilterListInfo>
    )

    private fun readMeta(ctx: Context): Meta {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_META, null)
        if (raw.isNullOrBlank()) return Meta(true, true, emptyList())
        return try {
            val root = JSONObject(raw)
            val array = root.optJSONArray("lists") ?: JSONArray()
            val lists = buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("id")
                    val url = item.optString("url")
                    if (id.isBlank() || url.isBlank()) continue
                    add(
                        FilterListInfo(
                            id = id,
                            name = item.optString("name")
                                .ifBlank { fallbackFilterListName(url) },
                            url = url,
                            enabled = item.optBoolean("enabled", true),
                            updatedAtMs = item.optLong("updatedAtMs"),
                            sizeBytes = item.optLong("sizeBytes"),
                            blockRuleCount = item.optInt("blockRuleCount"),
                            exceptionRuleCount =
                                item.optInt("exceptionRuleCount"),
                            ignoredRuleCount = item.optInt("ignoredRuleCount"),
                            cosmeticRuleCount =
                                item.optInt("cosmeticRuleCount"),
                            // Sanitiza também o já persistido por
                            // versões antigas (erro cru na tela).
                            lastError = item.optString("lastError")
                                .ifBlank { null }
                                ?.let {
                                    humanizeEngineText(
                                        it, UserAction.FILTER
                                    )
                                }
                        )
                    )
                }
            }
            Meta(
                enabled = root.optBoolean("enabled", true),
                builtinEnabled = root.optBoolean("builtinEnabled", true),
                lists = lists
            )
        } catch (_: Exception) {
            Meta(true, true, emptyList())
        }
    }

    /** Chamado sob [mutex] (ou no load): commit síncrono fora da main. */
    private fun persistMetaLocked() {
        val ctx = appContext ?: return
        val st = _state.value
        val array = JSONArray()
        for (info in st.lists) {
            array.put(
                JSONObject()
                    .put("id", info.id)
                    .put("name", info.name)
                    .put("url", info.url)
                    .put("enabled", info.enabled)
                    .put("updatedAtMs", info.updatedAtMs)
                    .put("sizeBytes", info.sizeBytes)
                    .put("blockRuleCount", info.blockRuleCount)
                    .put("exceptionRuleCount", info.exceptionRuleCount)
                    .put("ignoredRuleCount", info.ignoredRuleCount)
                    .put("cosmeticRuleCount", info.cosmeticRuleCount)
                    .put("lastError", info.lastError ?: "")
            )
        }
        val root = JSONObject()
            .put("enabled", st.enabled)
            .put("builtinEnabled", st.builtinEnabled)
            .put("lists", array)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_META, root.toString()).commit()
    }

    private fun filtersDir(ctx: Context): File = File(ctx.filesDir, DIR_NAME)

    private fun listFile(ctx: Context, id: String): File =
        File(filtersDir(ctx), "$id.txt")

    private fun tmpFile(ctx: Context, id: String): File =
        File(filtersDir(ctx), "$id.tmp")

    private fun idForUrl(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }
}
