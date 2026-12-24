package com.deividpapps.fluxdl.data

import java.util.Locale

/**
 * Torrent ciclo 2 — teto de seed (razão/tempo) e fila de simultâneos:
 * decisões puras, testadas em JVM. Quem executa é o TorrentRuntime
 * (pausa/retoma no motor); aqui só entra snapshot real e sai decisão.
 *
 * Interação declarada com o que já existe:
 * - Seed desligado continua mandando (motor pausa ao concluir); o
 *   teto só age sobre quem está SEMEANDO com seed ligado.
 * - Automação (janela/bateria) continua mandando na espera dela:
 *   promoção da fila não retoma torrent que a automação segura, e a
 *   automação não retoma quem a fila/teto segura (guarda no
 *   AutomationRuntime). Os motivos coexistem; a tela mostra o da
 *   fila/teto quando ele é o que segura agora.
 * - Retomar à mão vence a fila; isenção do teto de seed SÓ nasce ao
 *   retomar um seed que o próprio teto parou (retomar download
 *   pausado/fila não isenta seed futuro) e vale até mudar o teto.
 * - Razão usa upload ACUMULADO entre episódios/aberturas: o
 *   uploaded_bytes do motor zera a cada pausa/retomada/reabertura,
 *   então o runtime acumula por delta e persiste (ver
 *   [updateUploadedAccumulator]); o item que chega aqui já traz o
 *   acumulado em [TorrentQueueItem.uploadedBytes].
 * - Baixar o teto de simultâneos não pausa quem já está baixando
 *   (vale para próximos e promoções); subir o teto promove na hora.
 */

enum class TorrentWaitReason { QUEUE, SEED_RATIO, SEED_TIME }

/** Fotografia mínima e real de um torrent para a decisão. */
data class TorrentQueueItem(
    val id: Long,
    val infoHash: String,
    val status: String,
    val progressBytes: Long,
    val uploadedBytes: Long,
    /** Tempo semeando medido nesta abertura do app (a lib não expõe
     *  tempo de seed persistido; declarado na tela). */
    val seedingSeconds: Long
) {
    /** Chave persistida id+infoHash: id reciclado é outro torrent. */
    val stateKey: String
        get() = "$id:${infoHash.lowercase(Locale.ROOT)}"

    /** Baixando de verdade (semeando não ocupa vaga da fila). */
    val isDownloading: Boolean
        get() = status == "LIVE" || status == "INITIALIZING"
}

data class TorrentQueueDecision(
    /** Pausar agora (teto de seed atingido semeando). */
    val pauseIds: List<Long>,
    /** Retomar agora (promoção da fila / seed liberado). */
    val resumeIds: List<Long>,
    /**
     * Novo conjunto persistido de espera na fila. Quem foi
     * promovido neste ciclo CONTINUA no conjunto até o próximo
     * snapshot confirmar LIVE/SEEDING: se o resume falhar ou o
     * processo morrer entre persistir e executar, a espera (e o
     * motivo) não se perde e a promoção tenta de novo.
     */
    val queueHeld: Set<String>,
    /** Isenções podadas (torrent excluído/id reciclado fora). */
    val seedExempt: Set<String>,
    /** Novo mapa persistido de seed parado pelo teto, com motivo. */
    val seedStopped: Map<String, TorrentWaitReason>,
    /** Motivo visível por chave da lista única (torrent:<id>). */
    val waits: Map<String, TorrentWaitReason>
)

/** Chave persistida válida (id:infohash hex40), senão fora. */
fun isTorrentStateKey(key: String): Boolean {
    val colon = key.indexOf(':')
    if (colon <= 0) return false
    val id = key.substring(0, colon)
    val hash = key.substring(colon + 1)
    return id.all { it in '0'..'9' } &&
        hash.length == 40 &&
        hash.all { it in '0'..'9' || it in 'a'..'f' }
}

fun sanitizeTorrentStateKeys(keys: Set<String>): Set<String> =
    keys.filter { isTorrentStateKey(it) }.take(512).toSet()

/** Codifica seed parado: "id:hash:RATIO" / "id:hash:TIME". */
fun encodeSeedStopped(
    stopped: Map<String, TorrentWaitReason>
): Set<String> = stopped.entries.mapNotNull { (key, reason) ->
    if (!isTorrentStateKey(key)) {
        null
    } else {
        key + ":" + when (reason) {
            TorrentWaitReason.SEED_RATIO -> "RATIO"
            TorrentWaitReason.SEED_TIME -> "TIME"
            TorrentWaitReason.QUEUE -> return@mapNotNull null
        }
    }
}.toSet()

fun decodeSeedStopped(
    encoded: Set<String>
): Map<String, TorrentWaitReason> {
    val out = LinkedHashMap<String, TorrentWaitReason>()
    for (entry in encoded) {
        val reason = when {
            entry.endsWith(":RATIO") -> TorrentWaitReason.SEED_RATIO
            entry.endsWith(":TIME") -> TorrentWaitReason.SEED_TIME
            else -> continue
        }
        val key = entry.substringBeforeLast(':')
        if (isTorrentStateKey(key)) out[key] = reason
        if (out.size >= 512) break
    }
    return out
}

/**
 * Upload acumulado de um torrent entre episódios: [accumulatedBytes]
 * é o total que a razão enxerga; [lastEpisodeBytes] é o último
 * uploaded_bytes cru do motor (zera a cada pausa/retomada/reabertura).
 */
data class TorrentUploadedState(
    val accumulatedBytes: Long,
    val lastEpisodeBytes: Long
)

data class UploadedAccumulatorResult(
    /** Estado por chave id:infoHash, órfãos podados. */
    val states: Map<String, TorrentUploadedState>,
    /** Upload acumulado por id (o que a razão/detalhe mostram). */
    val accumulatedById: Map<Long, Long>,
    /** Algum episódio terminou (ativo -> parado): persistir já. */
    val episodeEnded: Boolean
)

/**
 * Acumula upload por delta de episódio: contador cru subiu => soma a
 * diferença; contador caiu/zerou => episódio novo, soma o valor cru
 * inteiro (o que ele já enviou neste episódio). Primeira vez que o
 * torrent é visto: o cru entra como acumulado inicial (upload deste
 * episódio não é descartado). Órfão (excluído/id reciclado) poda.
 * Limite honesto: upload entre o último poll persistido e a morte
 * súbita do processo pode não entrar (o runtime persiste com
 * throttle curto e ao fim de episódio).
 */
fun updateUploadedAccumulator(
    previous: Map<String, TorrentUploadedState>,
    items: List<TorrentQueueItem>
): UploadedAccumulatorResult {
    val states = LinkedHashMap<String, TorrentUploadedState>()
    val byId = LinkedHashMap<Long, Long>()
    var episodeEnded = false
    for (item in items) {
        val raw = item.uploadedBytes.coerceAtLeast(0L)
        val prev = previous[item.stateKey]
        val accumulated = when {
            prev == null -> raw
            raw >= prev.lastEpisodeBytes ->
                saturatingAdd(
                    prev.accumulatedBytes, raw - prev.lastEpisodeBytes
                )
            else -> saturatingAdd(prev.accumulatedBytes, raw)
        }
        // Episódio ativo que parou: o contador cru vai zerar no
        // próximo resume; quem chama persiste antes disso.
        if (prev != null && prev.lastEpisodeBytes > 0L &&
            item.status in setOf("PAUSED", "FINISHED", "ERROR")
        ) {
            episodeEnded = true
        }
        states[item.stateKey] = TorrentUploadedState(accumulated, raw)
        byId[item.id] = accumulated
    }
    return UploadedAccumulatorResult(states, byId, episodeEnded)
}

/** Codifica acumulado: "id:hash:acumulado:ultimoEpisodio". */
fun encodeUploadedAccumulator(
    states: Map<String, TorrentUploadedState>
): Set<String> = states.entries.mapNotNull { (key, state) ->
    if (!isTorrentStateKey(key)) {
        null
    } else {
        key + ":" + state.accumulatedBytes.coerceAtLeast(0L) +
            ":" + state.lastEpisodeBytes.coerceAtLeast(0L)
    }
}.toSet()

fun decodeUploadedAccumulator(
    encoded: Set<String>
): Map<String, TorrentUploadedState> {
    val out = LinkedHashMap<String, TorrentUploadedState>()
    for (entry in encoded) {
        val parts = entry.split(":")
        if (parts.size != 4) continue
        val key = parts[0] + ":" + parts[1]
        val accumulated = parts[2].toLongOrNull() ?: continue
        val last = parts[3].toLongOrNull() ?: continue
        if (!isTorrentStateKey(key) || accumulated < 0L || last < 0L) {
            continue
        }
        out[key] = TorrentUploadedState(accumulated, last)
        if (out.size >= 512) break
    }
    return out
}

/**
 * Teto de seed atingido? Razão só com dado real do snapshot
 * (upload/progresso; progresso 0 = razão desconhecida, nunca pausa
 * por razão). Tempo usa o semeando medido nesta abertura.
 * Caps 0 = desligado. Retorna o motivo ou null.
 */
fun seedCapReason(
    item: TorrentQueueItem,
    ratioCapX100: Int,
    timeCapMinutes: Int
): TorrentWaitReason? {
    if (ratioCapX100 > 0 && item.progressBytes > 0) {
        // uploaded/progress >= cap/100 sem float:
        // uploaded*100 >= progress*cap, com saturação.
        val left = saturatingMultiply(item.uploadedBytes, 100L)
        val right = saturatingMultiply(
            item.progressBytes, ratioCapX100.toLong()
        )
        if (left >= right) return TorrentWaitReason.SEED_RATIO
    }
    if (timeCapMinutes > 0 &&
        item.seedingSeconds >= timeCapMinutes.toLong() * 60L
    ) {
        return TorrentWaitReason.SEED_TIME
    }
    return null
}

private fun saturatingMultiply(a: Long, b: Long): Long {
    if (a <= 0 || b <= 0) return 0L
    return if (a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b
}

/**
 * Decisão completa de um ciclo de polling:
 * 1. Seed semeando que atingiu o teto (sem isenção) pausa e o
 *    motivo fica persistido/visível.
 * 2. Espera órfã (torrent excluído, id reciclado, já retomado à mão,
 *    concluído) é podada dos conjuntos persistidos.
 * 3. Fila: com vaga (baixando < teto; teto 0 = sem fila), promove
 *    os mais antigos (menor id) que a automação não segura — sem
 *    tirar da fila até o snapshot confirmar a retomada.
 *    Sem vaga, quem espera continua esperando com motivo visível.
 *
 * [automationHeldKeys] são chaves da lista única (torrent:<id>)
 * bloqueadas pela automação AGORA (gate, não o conjunto de espera:
 * espera sem bloqueio não pode travar a promoção pra sempre) —
 * promoção nunca fura a janela.
 */
fun torrentQueueDecision(
    items: List<TorrentQueueItem>,
    maxActiveDownloads: Int,
    seedEnabled: Boolean,
    seedRatioCapX100: Int,
    seedTimeCapMinutes: Int,
    queueHeld: Set<String>,
    seedStopped: Map<String, TorrentWaitReason>,
    seedExempt: Set<String>,
    automationHeldKeys: Set<String> = emptySet()
): TorrentQueueDecision {
    val byStateKey = items.associateBy { it.stateKey }
    val pauseIds = mutableListOf<Long>()
    val resumeIds = mutableListOf<Long>()

    // Seed parado: só continua valendo pra torrent existente e
    // parado/concluído. Semeando de novo (retomado à mão) limpa o
    // motivo — a isenção de quem retomou é registrada por quem chama.
    val nextSeedStopped = LinkedHashMap<String, TorrentWaitReason>()
    for ((key, reason) in seedStopped) {
        val item = byStateKey[key] ?: continue
        if (item.status == "FINISHED" || item.status == "PAUSED") {
            nextSeedStopped[key] = reason
        }
    }

    // Teto de seed sobre quem está semeando agora.
    if (seedEnabled) {
        for (item in items) {
            if (item.status != "SEEDING") continue
            if (item.stateKey in seedExempt) continue
            val reason = seedCapReason(
                item, seedRatioCapX100, seedTimeCapMinutes
            ) ?: continue
            pauseIds += item.id
            nextSeedStopped[item.stateKey] = reason
        }
    }

    // Fila: poda órfã/retomado/concluído. Concluído esperando na
    // fila (seleção mudou pra só arquivos prontos) sai da fila e,
    // com seed ligado e teto não atingido, retoma pra semear —
    // semear não ocupa vaga de download.
    val nextQueueHeld = LinkedHashSet<String>()
    for (key in queueHeld) {
        val item = byStateKey[key] ?: continue
        when (item.status) {
            "PAUSED" -> nextQueueHeld += key
            "FINISHED" -> {
                if (torrentItemKey(item.id) in automationHeldKeys) {
                    // Automação segura: nem seed retoma por aqui.
                    nextQueueHeld += key
                } else if (seedEnabled && key !in nextSeedStopped &&
                    item.stateKey !in seedExempt
                ) {
                    val reason = seedCapReason(
                        item, seedRatioCapX100, seedTimeCapMinutes
                    )
                    if (reason != null) {
                        // Teto parou: sai da fila, motivo é o teto.
                        nextSeedStopped[key] = reason
                    } else {
                        // Promoção pra semear: continua na fila até
                        // o snapshot confirmar SEEDING (falha/morte
                        // do processo não perde a espera).
                        nextQueueHeld += key
                        resumeIds += item.id
                    }
                } else if (seedEnabled && key !in nextSeedStopped) {
                    nextQueueHeld += key
                    resumeIds += item.id
                }
            }
            // LIVE/INITIALIZING/SEEDING/ERROR: espera acabou
            // (retomado à mão, promovido, falhou) — poda.
            else -> Unit
        }
    }

    // Promoção: vaga = teto - baixando (quem vai pausar por seed
    // não baixava; semeando não conta). Ordem: menor id primeiro
    // (mais antigo na sessão).
    if (maxActiveDownloads > 0) {
        var downloading = items.count { it.isDownloading }
        val waiting = nextQueueHeld
            .mapNotNull { byStateKey[it] }
            .sortedBy { it.id }
        for (item in waiting) {
            if (downloading >= maxActiveDownloads) break
            if (torrentItemKey(item.id) in automationHeldKeys) continue
            if (item.status != "PAUSED") continue
            // Promove mas NÃO sai da fila neste ciclo: só o próximo
            // snapshot (LIVE) confirma e poda. Resume que falhar ou
            // morte do processo entre persistir/executar mantém a
            // espera e o motivo, e o próximo ciclo tenta de novo.
            resumeIds += item.id
            downloading++
        }
    } else {
        // Sem teto: ninguém espera na fila.
        val waiting = nextQueueHeld
            .mapNotNull { byStateKey[it] }
            .sortedBy { it.id }
        for (item in waiting) {
            if (torrentItemKey(item.id) in automationHeldKeys) continue
            if (item.status != "PAUSED") continue
            resumeIds += item.id
        }
    }

    val waits = LinkedHashMap<String, TorrentWaitReason>()
    for (key in nextQueueHeld) {
        val item = byStateKey[key] ?: continue
        if (item.status == "PAUSED" || item.status == "FINISHED") {
            waits[torrentItemKey(item.id)] = TorrentWaitReason.QUEUE
        }
    }
    for ((key, reason) in nextSeedStopped) {
        val item = byStateKey[key] ?: continue
        // Quem acabou de pausar neste ciclo ainda aparece SEEDING
        // no snapshot: o motivo já é visível sem esperar o próximo.
        if (item.status == "FINISHED" || item.status == "PAUSED" ||
            item.id in pauseIds
        ) {
            waits[torrentItemKey(item.id)] = reason
        }
    }

    // Isenção órfã (excluído/id reciclado) poda junto: isenção
    // velha não pode isentar um torrent novo com id reaproveitado.
    val nextSeedExempt = seedExempt.filter { it in byStateKey }.toSet()

    return TorrentQueueDecision(
        pauseIds = pauseIds.distinct(),
        resumeIds = resumeIds.distinct(),
        queueHeld = nextQueueHeld,
        seedStopped = nextSeedStopped,
        seedExempt = nextSeedExempt,
        waits = waits
    )
}

/** Conjuntos persistidos da fila/teto num instante. */
data class TorrentQueuePersistedState(
    val queueHeld: Set<String>,
    val seedStopped: Map<String, TorrentWaitReason>,
    val seedExempt: Set<String>
)

/**
 * Merge por DELTA da decisão sobre o estado ATUAL (dentro do lock
 * de escrita): a decisão foi calculada sobre [base], mas add/
 * clearWaitState/commitCaps/pauseAll podem ter escrito no meio do
 * ciclo — gravar os conjuntos da decisão por cima perderia a
 * escrita nova (torrent novo fora da fila) ou ressuscitaria a
 * removida (pauseAll/manual desfeito). Só o delta da decisão
 * (o que ela podou/adicionou em relação a [base]) é aplicado
 * sobre [current]:
 * - chave que a decisão manteve e o concorrente removeu continua
 *   removida; chave nova do concorrente continua presente;
 * - seedStopped que a decisão mudou mas o concorrente já tinha
 *   removido (retomada manual) não ressuscita;
 * - limite honesto: remover e re-adicionar a MESMA chave no meio
 *   do ciclo é indistinguível de "nunca removeu" — a poda da
 *   decisão vence esse caso raro.
 */
fun mergeTorrentQueueState(
    base: TorrentQueuePersistedState,
    decision: TorrentQueueDecision,
    current: TorrentQueuePersistedState
): TorrentQueuePersistedState {
    fun mergeSet(
        baseSet: Set<String>,
        decided: Set<String>,
        currentSet: Set<String>
    ): Set<String> =
        (currentSet - (baseSet - decided)) + (decided - baseSet)
    val stopped = current.seedStopped.toMutableMap()
    for (key in base.seedStopped.keys - decision.seedStopped.keys) {
        stopped.remove(key)
    }
    for ((key, reason) in decision.seedStopped) {
        if (base.seedStopped[key] == reason) continue
        // Mudança sobre chave que o concorrente removeu não
        // ressuscita; parada NOVA (fora de base) entra.
        if (key in base.seedStopped && key !in current.seedStopped) {
            continue
        }
        stopped[key] = reason
    }
    return TorrentQueuePersistedState(
        queueHeld = mergeSet(
            base.queueHeld, decision.queueHeld, current.queueHeld
        ),
        seedStopped = stopped,
        seedExempt = mergeSet(
            base.seedExempt, decision.seedExempt, current.seedExempt
        )
    )
}

/**
 * Mesmo merge por delta pro acumulador de upload: exclusão
 * concorrente (removeu a chave) não ressuscita pelo ciclo, e
 * chave nova do concorrente não some. [base]/[next] são os mapas
 * antes/depois do ciclo; [current] é o persistido agora.
 */
fun mergeUploadedAccumulator(
    base: Map<String, TorrentUploadedState>,
    next: Map<String, TorrentUploadedState>,
    current: Map<String, TorrentUploadedState>
): Map<String, TorrentUploadedState> {
    val merged = current.toMutableMap()
    for (key in base.keys - next.keys) merged.remove(key)
    for ((key, state) in next) {
        if (base[key] == state) continue
        if (key in base && key !in current) continue
        merged[key] = state
    }
    return merged
}

/** Ações da decisão que ainda podem executar após a rechecagem. */
data class TorrentQueueActions(
    val pauseIds: List<Long>,
    val resumeIds: List<Long>
)

/**
 * Rechecagem imediatamente antes de executar pause/resume: o
 * mundo pode ter mudado entre decidir e executar.
 * - Tetos/seed mudaram ([capsChanged]): nada executa neste ciclo;
 *   o próximo (1 s) redecide com o teto novo — pausar pelo teto
 *   velho ou promover acima do teto novo de simultâneos, não.
 * - Resume só se a chave CONTINUA na fila persistida (pauseAll/
 *   pausa manual/exclusão no meio do ciclo tiraram: não retoma),
 *   não foi parada pelo teto e a automação não segura agora.
 * - Pause só se a parada continua persistida e nenhuma isenção
 *   nasceu no meio (retomada manual vence o teto).
 */
fun filterQueueActionsToExecute(
    items: List<TorrentQueueItem>,
    pauseIds: List<Long>,
    resumeIds: List<Long>,
    current: TorrentQueuePersistedState,
    capsChanged: Boolean,
    automationHeldKeys: Set<String> = emptySet()
): TorrentQueueActions {
    if (capsChanged) return TorrentQueueActions(emptyList(), emptyList())
    val byId = items.associateBy { it.id }
    val pauses = pauseIds.filter { id ->
        val key = byId[id]?.stateKey ?: return@filter false
        key in current.seedStopped && key !in current.seedExempt
    }
    val resumes = resumeIds.filter { id ->
        val key = byId[id]?.stateKey ?: return@filter false
        key in current.queueHeld &&
            key !in current.seedStopped &&
            torrentItemKey(id) !in automationHeldKeys
    }
    return TorrentQueueActions(pauses, resumes)
}

/**
 * Backoff da promoção que falhou: resume de fila que erra não
 * martela o motor a cada poll de 1 s pra sempre. 2 s, 4 s, 8 s…
 * teto de 60 s; sucesso zera (quem chama limpa o contador). A
 * espera/motivo continuam visíveis durante o backoff.
 */
fun queueResumeBackoffMs(consecutiveFailures: Int): Long {
    if (consecutiveFailures <= 0) return 0L
    val shift = (consecutiveFailures - 1).coerceAtMost(5)
    return (2_000L shl shift).coerceAtMost(60_000L)
}

/**
 * Adicionar agora entra na fila? Só com teto ligado, vaga cheia e
 * torrent que começaria baixando (pausado à mão ou segurado pela
 * automação não entra na fila — a espera dele já tem dono/motivo).
 */
fun torrentAddEntersQueue(
    items: List<TorrentQueueItem>,
    maxActiveDownloads: Int,
    startPaused: Boolean,
    automationBlocked: Boolean
): Boolean {
    if (maxActiveDownloads <= 0 || startPaused || automationBlocked) {
        return false
    }
    return items.count { it.isDownloading } >= maxActiveDownloads
}

/**
 * Razão de seed digitada ("1,5" / "1.50" / "2") -> centésimos.
 * Vazio/0 = desligado. Inválido = null (a tela mantém o anterior e
 * avisa; nunca grava chute).
 */
fun parseSeedRatioCapX100(text: String): Int? {
    val clean = text.trim().replace(',', '.')
    if (clean.isEmpty()) return 0
    val dot = clean.indexOf('.')
    val whole = if (dot < 0) clean else clean.substring(0, dot)
    val fraction = if (dot < 0) "" else clean.substring(dot + 1)
    if (whole.isEmpty() && fraction.isEmpty()) return null
    if (!whole.all { it in '0'..'9' } ||
        !fraction.all { it in '0'..'9' } ||
        fraction.length > 2
    ) {
        return null
    }
    val wholeValue = whole.ifEmpty { "0" }.toLongOrNull() ?: return null
    if (wholeValue > 100L) return null
    val fractionValue = fraction.padEnd(2, '0').toIntOrNull() ?: 0
    val total = wholeValue.toInt() * 100 + fractionValue
    return total.takeIf { it in 0..10_000 }
}

/**
 * Centésimos -> texto da tela ("0" desligado, "1,50" em pt-BR,
 * "1.50" em inglês): separador decimal do locale em uso, nunca
 * vírgula fixa com a interface em inglês. O parse aceita os dois.
 */
fun formatSeedRatioCapX100(
    x100: Int,
    decimalSeparator: Char =
        java.text.DecimalFormatSymbols.getInstance(Locale.getDefault())
            .decimalSeparator
): String {
    if (x100 <= 0) return "0"
    val whole = x100 / 100
    val fraction = x100 % 100
    return if (fraction == 0) {
        whole.toString()
    } else {
        "$whole$decimalSeparator" +
            fraction.toString().padStart(2, '0')
    }
}
