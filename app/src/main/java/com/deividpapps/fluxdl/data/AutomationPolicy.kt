package com.deividpapps.fluxdl.data

/**
 * Automação de downloads (janela de horário recorrente, somente
 * Wi-Fi e bateria) + resumo do widget: decisões puras, testadas em
 * JVM. Quem lê relógio/rede/bateria e pausa/retoma cada motor é o
 * AutomationRuntime (service); aqui só entra número e sai decisão.
 *
 * Sem WorkManager/Glance de propósito: o projeto não os tem e não
 * vale dependência pesada nova — o processo já é mantido pelo job
 * UIDT/FGS existentes enquanto há download ativo, e a borda da
 * janela acorda o app com um alarme inexato (sem permissão de
 * alarme exato; fabricante/economia de bateria podem atrasar, e a
 * tela de Configurações declara isso).
 */

/** Como um download se relaciona com a automação global. */
enum class ItemAutomationMode {
    /** Segue as regras globais (janela/bateria/somente Wi-Fi). */
    DEFAULT,

    /** Só baixa dentro da janela (mesmo com a janela global desligada). */
    SCHEDULED,

    /** Ignora janela e bateria; "somente Wi-Fi" continua valendo. */
    ANYTIME
}

/** Por que um download está esperando a automação liberar. */
enum class AutomationBlock {
    WINDOW, WIFI, BATTERY,

    /** Condição liberou, mas a retomada falhou e aguarda nova tentativa. */
    RETRY
}

/** Regras globais vindas das Configurações. */
data class AutomationRules(
    val windowEnabled: Boolean = false,
    /** Minuto do dia (0..1439) em que a janela abre. */
    val windowStartMinute: Int = 0,
    /** Minuto do dia (0..1439) em que a janela fecha (exclusivo). */
    val windowEndMinute: Int = 6 * 60,
    val batteryGuardEnabled: Boolean = false,
    /** Pausa com bateria <= limiar e sem carregar. */
    val batteryThresholdPercent: Int = 20,
    val wifiOnly: Boolean = false
)

/** Fotografia do aparelho no instante da avaliação. */
data class AutomationConditions(
    /** Minuto do dia local (fuso do aparelho), 0..1439. */
    val minuteOfDay: Int,
    val onWifi: Boolean,
    /** Null = bateria ilegível: nunca pausa por chute. */
    val batteryPercent: Int?,
    val charging: Boolean
)

/**
 * O minuto está dentro da janela [start, end)? Janela que cruza a
 * meia-noite (22h–06h) funciona: start > end significa "de start
 * até o fim do dia OU do começo do dia até end". start == end é
 * janela de 24 h (nunca uma janela vazia que travaria tudo).
 */
fun isMinuteInWindow(minute: Int, startMinute: Int, endMinute: Int): Boolean {
    val m = ((minute % 1440) + 1440) % 1440
    val start = ((startMinute % 1440) + 1440) % 1440
    val end = ((endMinute % 1440) + 1440) % 1440
    return when {
        start == end -> true
        start < end -> m in start until end
        else -> m >= start || m < end
    }
}

/** Minutos até a janela abrir (0 se já está dentro). */
fun minutesUntilWindowStart(minute: Int, startMinute: Int, endMinute: Int): Int {
    if (isMinuteInWindow(minute, startMinute, endMinute)) return 0
    val m = ((minute % 1440) + 1440) % 1440
    val start = ((startMinute % 1440) + 1440) % 1440
    return (start - m + 1440) % 1440
}

/**
 * Minutos até a próxima borda da janela (abrir ou fechar): é o
 * instante do alarme que acorda o app para reavaliar. Janela de
 * 24 h não tem borda (null = nenhum alarme).
 */
fun minutesUntilWindowBoundary(
    minute: Int,
    startMinute: Int,
    endMinute: Int
): Int? {
    val start = ((startMinute % 1440) + 1440) % 1440
    val end = ((endMinute % 1440) + 1440) % 1440
    if (start == end) return null
    val m = ((minute % 1440) + 1440) % 1440
    return if (isMinuteInWindow(m, start, end)) {
        (end - m + 1440) % 1440
    } else {
        (start - m + 1440) % 1440
    }
}

/**
 * Decisão central: null = pode baixar agora; senão o motivo da
 * espera (janela vence Wi-Fi, que vence bateria — o motivo mais
 * "estrutural" primeiro, para a tela não trocar de explicação a
 * cada avaliação).
 *
 * Torrent não segue o "somente Wi-Fi" (comportamento declarado do
 * app desde o motor torrent), mas segue janela e bateria quando a
 * automação está ligada para ele.
 */
fun automationBlock(
    mode: ItemAutomationMode,
    rules: AutomationRules,
    conditions: AutomationConditions,
    isTorrent: Boolean = false
): AutomationBlock? {
    val windowApplies = when (mode) {
        ItemAutomationMode.SCHEDULED -> true
        ItemAutomationMode.DEFAULT -> rules.windowEnabled
        ItemAutomationMode.ANYTIME -> false
    }
    if (windowApplies && !isMinuteInWindow(
            conditions.minuteOfDay,
            rules.windowStartMinute,
            rules.windowEndMinute
        )
    ) {
        return AutomationBlock.WINDOW
    }
    if (rules.wifiOnly && !isTorrent && !conditions.onWifi) {
        return AutomationBlock.WIFI
    }
    val batteryApplies = mode != ItemAutomationMode.ANYTIME &&
        rules.batteryGuardEnabled
    val percent = conditions.batteryPercent
    if (batteryApplies && !conditions.charging && percent != null &&
        percent <= rules.batteryThresholdPercent
    ) {
        return AutomationBlock.BATTERY
    }
    return null
}

/** "00:00".."23:59" a partir do minuto do dia (24 h, PT-BR). */
fun formatMinuteOfDay(minute: Int): String {
    val m = ((minute % 1440) + 1440) % 1440
    val h = m / 60
    val min = m % 60
    return h.toString().padStart(2, '0') + ":" +
        min.toString().padStart(2, '0')
}

// ---------------------------------------------------------------------------
// Modo por download + itens segurados pela automação (persistidos)
// ---------------------------------------------------------------------------

/**
 * Chave da lista única válida para persistir modo/espera:
 * http:<id>, torrent:<número>, hls:<id>, dash:<id>. Sem espaço,
 * ';' nem '=' (são os separadores da codificação) e com teto —
 * prefs/backup adulterado não injeta chave gigante nem quebra o
 * parse. Id nunca é URL: nenhum token mora aqui.
 */
fun isAutomationKey(key: String): Boolean {
    if (key.length !in 6..160) return false
    if (key.any { it.isWhitespace() || it == ';' || it == '=' }) {
        return false
    }
    val prefix = key.substringBefore(':')
    val rest = key.substringAfter(':', "")
    if (rest.isEmpty()) return false
    return when (prefix) {
        "http", "hls", "dash" -> true
        "torrent" -> rest.all { it in '0'..'9' }
        else -> false
    }
}

/** "chave=SCHEDULED;chave2=ANYTIME" (DEFAULT não é gravado). */
fun encodeAutomationModes(modes: Map<String, ItemAutomationMode>): String =
    modes.entries
        .filter { it.value != ItemAutomationMode.DEFAULT && isAutomationKey(it.key) }
        .sortedBy { it.key }
        .take(AUTOMATION_KEYS_CAP)
        .joinToString(";") { "${it.key}=${it.value.name}" }

fun decodeAutomationModes(encoded: String): Map<String, ItemAutomationMode> {
    if (encoded.isBlank()) return emptyMap()
    val out = LinkedHashMap<String, ItemAutomationMode>()
    for (part in encoded.split(';')) {
        if (out.size >= AUTOMATION_KEYS_CAP) break
        val key = part.substringBefore('=', "")
        val mode = ItemAutomationMode.entries.firstOrNull {
            it.name == part.substringAfter('=', "")
        } ?: continue
        if (mode == ItemAutomationMode.DEFAULT) continue
        if (!isAutomationKey(key)) continue
        out[key] = mode
    }
    return out
}

/** Conjunto de chaves seguradas, só com chave válida e teto. */
fun sanitizeAutomationKeys(keys: Set<String>): Set<String> =
    keys.filter { isAutomationKey(it) }
        .take(AUTOMATION_KEYS_CAP).toSet()

/**
 * Merge da escrita de itens segurados (corrida avaliação × pausa
 * manual/exclusão): a avaliação lê [base], calcula [computed] e,
 * na hora de gravar, o conjunto persistido já pode ser [current]
 * (pausa manual tirou chave fora do mutex da avaliação). Gravar
 * [computed] inteiro ressuscitaria a espera que o usuário acabou
 * de cancelar; o merge aplica só a DIFERENÇA da avaliação sobre
 * [current] e ainda exclui [clearedDuring] (chaves limpas à mão
 * DURANTE a avaliação — ver [clearedDuringKeys]).
 */
fun mergeHeldKeys(
    base: Set<String>,
    computed: Set<String>,
    current: Set<String>,
    clearedDuring: Set<String>
): Set<String> =
    ((current + (computed - base)) - (base - computed) - clearedDuring)

/**
 * Tombstones que valem para ESTA avaliação: só os limpos DURANTE
 * ela (geração > início). Limpeza anterior ao início já está
 * refletida na leitura base/current — incluí-la aqui apagaria a
 * espera legítima recriada quando o usuário pausa à mão, retoma
 * à mão fora da janela e a avaliação segura de novo (item ficaria
 * PAUSED sem espera e nunca retomaria sozinho).
 */
fun clearedDuringKeys(
    clearedAtGeneration: Map<String, Long>,
    evaluateStartGeneration: Long
): Set<String> = clearedAtGeneration.entries
    .filter { it.value > evaluateStartGeneration }
    .map { it.key }
    .toSet()

/** Teto de tombstones/modos/esperas persistidos (declarado). */
const val AUTOMATION_KEYS_CAP = 512

/**
 * Aplica o teto aos tombstones descartando os de geração mais
 * antiga (os mais recentes são os que protegem a corrida atual).
 * Descarte é declarado no README e logado por quem chama.
 */
fun capTombstones(
    clearedAtGeneration: Map<String, Long>,
    cap: Int = AUTOMATION_KEYS_CAP
): Map<String, Long> {
    if (clearedAtGeneration.size <= cap) return clearedAtGeneration
    return clearedAtGeneration.entries
        .sortedByDescending { it.value }
        .take(cap)
        .associate { it.key to it.value }
}

/**
 * Poda de espera órfã por tipo de motor: chave só sai se o motor
 * DONO dela carregou/listou sem erro e o item não está na lista.
 * Falha de listagem/carga de um motor nunca apaga espera de outro
 * (nem a dele): snapshot vazio por erro não é ausência de verdade.
 */
fun pruneOrphanHeld(
    held: Set<String>,
    knownKeys: Set<String>,
    httpReady: Boolean,
    segmentLoadedOk: Boolean,
    torrentListedOk: Boolean
): Set<String> = held.filter { key ->
    if (key in knownKeys) return@filter true
    val ownerLoadedOk = when (key.substringBefore(':')) {
        "http" -> httpReady
        "hls", "dash" -> segmentLoadedOk
        "torrent" -> torrentListedOk
        // Prefixo desconhecido: não apaga o que não se entende.
        else -> false
    }
    !ownerLoadedOk
}.toSet()

/**
 * O que a avaliação pode pausar por bloqueio. VERIFYING é
 * conferência/montagem local (sem rede): nunca pausa no meio.
 * SCHEDULED (agendamento único HTTP) pausa e vira espera: retomar
 * depois restaura SCHEDULED se o horário ainda é futuro (motor),
 * e segurar antes do vencimento fecha o furo de baixar fora da
 * regra entre o claim e a avaliação.
 */
fun automationPausable(kind: String, status: String): Boolean =
    when (kind) {
        "http" -> status == "DOWNLOADING" || status == "QUEUED" ||
            status == "SCHEDULED"
        "segment" -> status == "DOWNLOADING" || status == "QUEUED"
        "torrent" -> status == "LIVE" || status == "INITIALIZING" ||
            status == "SEEDING"
        else -> false
    }

/**
 * Gate de carga de segmento (boot/morte do processo): bloqueado ou
 * segurado não inicia worker — EXCETO VERIFYING, que é montagem
 * local sem rede e não pode ser pausado no meio pelo gate.
 */
fun segmentGateShouldPause(
    status: String,
    block: AutomationBlock?,
    held: Boolean
): Boolean = status != "VERIFYING" &&
    status in setOf("QUEUED", "DOWNLOADING") &&
    (block != null || held)

/**
 * Transição que exige avaliação imediata sem freio: agendamento
 * único vencido claimado pelo motor (SCHEDULED → DOWNLOADING/
 * QUEUED) fora da regra baixaria até o freio de 5 s do snapshot
 * deixar a avaliação pausar.
 */
fun shouldForceEvaluateOnSnapshot(
    previousStatus: String?,
    newStatus: String
): Boolean = previousStatus == "SCHEDULED" &&
    (newStatus == "DOWNLOADING" || newStatus == "QUEUED")

/** Há regra/espera que justifique o laço de avaliação rodando? */
fun automationRelevant(
    windowEnabled: Boolean,
    batteryGuardEnabled: Boolean,
    wifiOnly: Boolean,
    heldKeys: Set<String>,
    modes: Map<String, ItemAutomationMode>
): Boolean = windowEnabled || batteryGuardEnabled || wifiOnly ||
    heldKeys.isNotEmpty() ||
    modes.values.any { it == ItemAutomationMode.SCHEDULED }

/**
 * Bloqueio restante depois de "Baixar agora"/modo ANYTIME: janela
 * e bateria são ignoradas por decisão explícita, mas o somente
 * Wi-Fi continua valendo — retomar só com retorno null.
 */
fun blockAfterAnytime(
    rules: AutomationRules,
    conditions: AutomationConditions,
    isTorrent: Boolean = false
): AutomationBlock? = automationBlock(
    ItemAutomationMode.ANYTIME, rules, conditions, isTorrent
)

/**
 * Gate de retomada automática (boot/início): item segurado ou
 * bloqueado pela regra NUNCA retoma por este caminho — quem
 * retoma é a avaliação quando a condição liberar. Sem bloqueio,
 * vale a regra antiga (QUEUED sempre; PAUSED/FAILED só no boot
 * com includePaused), sempre sob autoResume do usuário.
 */
fun shouldAutoResume(
    status: String,
    held: Boolean,
    block: AutomationBlock?,
    includePaused: Boolean,
    autoResume: Boolean
): Boolean {
    if (!autoResume || held || block != null) return false
    return status == "QUEUED" ||
        (includePaused && (status == "PAUSED" || status == "FAILED"))
}

// ---------------------------------------------------------------------------
// Widget da tela inicial (resumo agregado, sem nome de arquivo)
// ---------------------------------------------------------------------------

/** Estado mínimo de um item para o resumo do widget. */
data class WidgetItemState(
    val key: String,
    val status: String,
    /** Velocidade de DOWNLOAD (torrent: só download, sem upload). */
    val speedBps: Long,
    /** Segurado pela automação (esperando janela/Wi-Fi/bateria). */
    val held: Boolean = false,
    /** Bloqueio atual da automação (null = pode baixar agora). */
    val block: AutomationBlock? = null,
    /** Torrent esperando na fila de simultâneos ou parado pelo
     *  teto de seed: espera, não pausa do usuário — "retomar tudo"
     *  não fura e o resumo não conta como pausado retomável. */
    val torrentWait: Boolean = false,
    /** Velocidade de upload (torrent semeando/baixando). */
    val uploadBps: Long = 0L
)

data class WidgetSummary(
    val activeCount: Int,
    val queuedCount: Int,
    val waitingCount: Int,
    val pausedCount: Int,
    /** Soma de download dos ativos. */
    val totalSpeedBps: Long,
    val canPauseAll: Boolean,
    val canResumeAll: Boolean,
    /** Soma de upload dos ativos (torrent), exibida separada. */
    val totalUploadBps: Long = 0L
)

private val WIDGET_ACTIVE_STATUSES = setOf(
    "DOWNLOADING", "VERIFYING", "LIVE", "INITIALIZING", "SEEDING"
)
private val WIDGET_QUEUED_STATUSES = setOf("QUEUED", "SCHEDULED")

// "Pausar tudo" não pausa VERIFYING: é conferência local do
// arquivo (sem rede) e interromper no meio só atrasa a conclusão.
private val WIDGET_PAUSABLE_STATUSES = setOf(
    "DOWNLOADING", "LIVE", "INITIALIZING", "SEEDING",
    "QUEUED", "SCHEDULED"
)

fun widgetSummary(items: List<WidgetItemState>): WidgetSummary {
    var active = 0
    var queued = 0
    var waiting = 0
    var paused = 0
    var speed = 0L
    var upload = 0L
    for (item in items) {
        when {
            item.status in WIDGET_ACTIVE_STATUSES -> {
                active++
                if (item.speedBps > 0) speed += item.speedBps
                if (item.uploadBps > 0) upload += item.uploadBps
            }
            item.status in WIDGET_QUEUED_STATUSES -> queued++
            item.status == "PAUSED" && (item.held || item.torrentWait) ->
                waiting++
            // Seed parado pelo teto (FINISHED) também é espera,
            // nunca pausado retomável pelo widget.
            item.torrentWait && item.status == "FINISHED" -> waiting++
            item.status == "PAUSED" -> paused++
        }
    }
    return WidgetSummary(
        activeCount = active,
        queuedCount = queued,
        waitingCount = waiting,
        pausedCount = paused,
        totalSpeedBps = speed,
        canPauseAll = items.any { it.status in WIDGET_PAUSABLE_STATUSES },
        // "Retomar tudo" não fura automação nem fila/teto de seed:
        // quem espera continua esperando (o resumo mostra a
        // contagem); retoma quem o usuário pausou e pode baixar
        // agora (sem bloqueio restante).
        canResumeAll = items.any {
            it.status == "PAUSED" && !it.held && it.block == null &&
                !it.torrentWait
        },
        totalUploadBps = upload
    )
}

/**
 * O que o widget exibe: resumo fresco dos motores quando ele é
 * autoritativo (motores subiram e listaram) ou tem itens; com o
 * processo recém-nascido e snapshots ainda vazios, o último
 * resumo persistido — nunca "0/Parado" mentindo com pausados
 * existentes. Velocidade persistida não é exibida como atual
 * (speedKnown=false: a tela mostra "atualizando").
 */
/**
 * Resumo do widget só é autoritativo com os TRÊS motores listados
 * sem erro (HTTP pronto, segmentos carregados, torrent listado —
 * ou autoritativamente vazio, sem persistido). Resumo parcial
 * pode ser exibido, mas nunca sobrescreve o persistido.
 */
fun widgetAuthoritative(
    httpReady: Boolean,
    segmentLoadedOk: Boolean,
    torrentListedOk: Boolean,
    torrentLoadError: Boolean
): Boolean = httpReady && segmentLoadedOk && torrentListedOk &&
    !torrentLoadError

/**
 * Freio do updateSoon do widget: snapshot de progresso (250 ms)
 * não computa resumo/condições nem persiste a cada tick; só uma
 * computação a cada [brakeMs]. Update forçado (ação do usuário,
 * provider, avaliação) fura o freio.
 */
fun widgetUpdateBraked(
    nowElapsedMs: Long,
    lastComputeElapsedMs: Long,
    force: Boolean,
    brakeMs: Long = 1_500L
): Boolean = !force && lastComputeElapsedMs > 0L &&
    nowElapsedMs - lastComputeElapsedMs < brakeMs

fun widgetDisplaySummary(
    fresh: WidgetSummary,
    freshAuthoritative: Boolean,
    persisted: WidgetSummary?
): Pair<WidgetSummary, Boolean> = when {
    freshAuthoritative -> fresh to true
    fresh.activeCount + fresh.queuedCount + fresh.waitingCount +
        fresh.pausedCount > 0 -> fresh to true
    persisted != null -> persisted to false
    else -> fresh to true
}

/** Chaves que "pausar tudo" pausa (ativos e na fila, sem VERIFYING). */
fun pauseAllKeys(items: List<WidgetItemState>): List<String> =
    items.filter { it.status in WIDGET_PAUSABLE_STATUSES }
        .map { it.key }

/**
 * Chaves que "retomar tudo" retoma: pausados pelo usuário E sem
 * bloqueio restante da automação. Pausado manual fora da janela/
 * sem Wi-Fi NÃO retoma aqui e NÃO vira espera automática — segue
 * pausado manual até o usuário retomar ou a regra liberar e ele
 * tocar de novo.
 */
fun resumeAllKeys(items: List<WidgetItemState>): List<String> =
    items.filter {
        it.status == "PAUSED" && !it.held && it.block == null &&
            !it.torrentWait
    }.map { it.key }
