package com.deividpapps.fluxdl.data

import com.deividpapps.fluxdl.core.TorrentFileInfo
import com.deividpapps.fluxdl.core.TorrentSnapshot

/**
 * Regras puras da frente torrent (testadas em JVM). O motor de verdade
 * é o `TorrentEngine` Rust (librqbit); aqui só decisão de interface.
 */

/** Extrai um magnet de texto colado/compartilhado, ou null. */
fun extractMagnet(text: String?): String? {
    if (text.isNullOrBlank()) return null
    val start = text.indexOf("magnet:?", ignoreCase = true)
    if (start < 0) return null
    val candidate = text.substring(start).trim()
        .substringBefore(' ').substringBefore('\n').substringBefore('\t')
        .substringBefore('"').substringBefore(')').substringBefore(']')
        .substringBefore('>')
    if (candidate.length !in 20..8192) return null
    // Só sequestra o fluxo se tiver infohash v1 válido (hex40/base32).
    return candidate.takeIf { magnetInfoHashHex(it) != null }
}

/** Status que mantêm o processo vivo em segundo plano. */
fun isTorrentActive(status: String): Boolean =
    status == "LIVE" || status == "SEEDING" || status == "INITIALIZING"

/**
 * Poll leve (includeFiles=false) publica snapshot sem arquivos:
 * herda a lista conhecida do snapshot anterior para o card não
 * regredir total/% da seleção parcial nem perder a busca por
 * caminho nem o detalhe (trackers/peças/private). Valor novo
 * presente sempre vence;
 * torrent que saiu da lista não ressuscita arquivo nenhum.
 */
fun mergeTorrentFiles(
    previous: List<TorrentSnapshot>,
    current: List<TorrentSnapshot>
): List<TorrentSnapshot> {
    // Casa id + infoHash: id reciclado para outro torrent nunca
    // herda arquivos nem detalhe do anterior.
    val known = previous.associateBy {
        it.id to it.infoHash.lowercase(java.util.Locale.ROOT)
    }
    if (known.isEmpty()) return current
    return current.map { snap ->
        val key = snap.id to
            snap.infoHash.lowercase(java.util.Locale.ROOT)
        val prev = known[key] ?: return@map snap
        // Poll leve não traz arquivos nem detalhe (trackers/peças/
        // private): herda o conhecido em vez de apagar a seção do
        // detalhe a cada segundo. Valor novo presente sempre vence.
        snap.copy(
            files = snap.files.ifEmpty { prev.files },
            // null = desconhecido (poll leve/sem registro): herda.
            // Lista vazia = a fonte atual declarou nenhum tracker
            // (vazio-verdade): vence e nunca ressuscita o apagado.
            trackers = snap.trackers ?: prev.trackers,
            // hidden acompanha a lista: poll leve (null) herda;
            // lista presente traz o hidden autoritativo dela.
            trackersHidden = if (snap.trackers != null) {
                snap.trackersHidden
            } else {
                prev.trackersHidden
            },
            pieceLengthBytes = if (snap.pieceLengthBytes > 0) {
                snap.pieceLengthBytes
            } else {
                prev.pieceLengthBytes
            },
            totalPieces = if (snap.totalPieces > 0) {
                snap.totalPieces
            } else {
                prev.totalPieces
            },
            privateTorrent = if (snap.privateTorrent >= 0) {
                snap.privateTorrent
            } else {
                prev.privateTorrent
            }
        )
    }
}

/**
 * A tela precisa do poll completo (1 s, com arquivos)? Detalhe
 * sempre (seção de arquivos); Home só com torrent ativo, folha de
 * novo download aberta (adicionar pausado já nasce com arquivos) ou
 * restauração ainda não concluída (primeiro snapshot completo).
 * Tudo pausado/concluído na Home: poll para — retomar/adicionar
 * publica snapshot ativo e religa pelo mesmo estado.
 * [missingFilesForce] é a decisão já com gate de tela e teto de
 * [missingFilesPollDecision] (metadado conhecido sem arquivos);
 * aqui ela só entra como mais um motivo, nunca crua.
 */
fun torrentPollNeedsFiles(
    onHome: Boolean,
    onDetails: Boolean,
    newSheetOpen: Boolean,
    anyActive: Boolean,
    restoreStarted: Boolean,
    loading: Boolean,
    missingFilesForce: Boolean
): Boolean = onDetails || newSheetOpen || missingFilesForce ||
    (onHome && (anyActive || !restoreStarted || loading))

/**
 * Chave do conjunto de torrents com metadado conhecido
 * (totalBytes > 0) mas sem arquivos — ex.: restauração concluída
 * fora da Home e o latch já fechou, então nenhum poll completo
 * traria os arquivos e o card ficava sem eles para sempre.
 * Null = ninguém faltando. Id + infoHash: id reciclado é outro
 * episódio, não herda o teto do anterior.
 */
fun missingFilesKey(torrents: List<TorrentSnapshot>): String? =
    torrents.filter { it.totalBytes > 0 && it.files.isEmpty() }
        .sortedBy { it.id }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(",") {
            "${it.id}:${it.infoHash.lowercase(java.util.Locale.ROOT)}"
        }

/** Janela de poll completo forçado por episódio de arquivos faltando. */
const val MISSING_FILES_WINDOW_MS = 15_000L

/**
 * Backoff entre janelas quando os arquivos nunca chegam: no
 * máximo `size + 1` janelas por episódio (a inicial + uma após
 * cada espera) e depois para até sair/voltar da tela ou o
 * conjunto faltante mudar. Arquivo com metadado conhecido vem
 * no primeiro poll completo; 15 s (~15 polls) já é folga larga.
 */
val MISSING_FILES_BACKOFF_MS = listOf(30_000L, 120_000L, 300_000L)

/** Estado do episódio de arquivos faltando (puro, relógio injetado). */
data class MissingFilesPollState(
    val key: String? = null,
    val windowsUsed: Int = 0,
    val phaseUntilMs: Long = 0L,
    val inBackoff: Boolean = false,
    val exhausted: Boolean = false
)

/**
 * [forceFull] = forçar o poll completo agora por causa dos
 * arquivos faltando; [recheckInMs] = quando reavaliar (fim da
 * janela ou do backoff), null = nada agendado.
 */
data class MissingFilesPollDecision(
    val forceFull: Boolean,
    val state: MissingFilesPollState,
    val recheckInMs: Long?
)

/**
 * Gate + teto do poll forçado por arquivos faltando:
 * - Só em tela relevante (Home/Detalhe/folha, em primeiro
 *   plano — quem chama inclui o foreground em [relevantScreen]):
 *   no navegador ou configurações, nunca força — e o episódio
 *   reseta, então voltar à Home abre janela nova e a
 *   restauração fora da Home completa ao voltar.
 * - Se outro motivo já força o completo (Detalhe, folha, torrent
 *   ativo/restaurando na Home), o episódio também reseta: os
 *   arquivos têm a chance deles nesse poll, e o teto só conta
 *   o esforço extra que este mecanismo causa na Home ociosa.
 * - Na Home ociosa, janelas de [MISSING_FILES_WINDOW_MS] com
 *   backoff [MISSING_FILES_BACKOFF_MS]; esgotadas, para (sem
 *   poll completo ilimitado drenando bateria se os arquivos
 *   nunca chegarem).
 * Esta decisão é pura e não conhece o lifecycle: desligar o
 * poll em background é do gate de lifecycle da UI
 * ([torrentPollLifecycleAction]), não do timer desta janela —
 * em background a recomposição pode nem rodar.
 * Idempotente para o mesmo [nowMs]/estado: a composição pode
 * consultar a decisão e o efeito grava o estado dela.
 */
fun missingFilesPollDecision(
    state: MissingFilesPollState,
    key: String?,
    relevantScreen: Boolean,
    alreadyForced: Boolean,
    nowMs: Long
): MissingFilesPollDecision {
    if (key == null || !relevantScreen || alreadyForced) {
        return MissingFilesPollDecision(
            forceFull = false,
            state = MissingFilesPollState(),
            recheckInMs = null
        )
    }
    if (state.key != key) {
        return MissingFilesPollDecision(
            forceFull = true,
            state = MissingFilesPollState(
                key = key,
                windowsUsed = 1,
                phaseUntilMs = nowMs + MISSING_FILES_WINDOW_MS
            ),
            recheckInMs = MISSING_FILES_WINDOW_MS
        )
    }
    if (state.exhausted) {
        return MissingFilesPollDecision(false, state, null)
    }
    if (nowMs < state.phaseUntilMs) {
        return MissingFilesPollDecision(
            forceFull = !state.inBackoff,
            state = state,
            recheckInMs = state.phaseUntilMs - nowMs
        )
    }
    return if (!state.inBackoff) {
        // Janela acabou e os arquivos não vieram.
        if (state.windowsUsed > MISSING_FILES_BACKOFF_MS.size) {
            MissingFilesPollDecision(
                forceFull = false,
                state = state.copy(inBackoff = true, exhausted = true),
                recheckInMs = null
            )
        } else {
            // Guarda: estado degenerado (windowsUsed = 0 com a
            // chave já gravada) não pode indexar -1; cai no
            // primeiro backoff, como após a janela inicial.
            val backoff = MISSING_FILES_BACKOFF_MS[
                (state.windowsUsed - 1).coerceAtLeast(0)
            ]
            MissingFilesPollDecision(
                forceFull = false,
                state = state.copy(
                    inBackoff = true,
                    phaseUntilMs = nowMs + backoff
                ),
                recheckInMs = backoff
            )
        }
    } else {
        // Backoff acabou: nova janela.
        MissingFilesPollDecision(
            forceFull = true,
            state = state.copy(
                windowsUsed = state.windowsUsed + 1,
                inBackoff = false,
                phaseUntilMs = nowMs + MISSING_FILES_WINDOW_MS
            ),
            recheckInMs = MISSING_FILES_WINDOW_MS
        )
    }
}

/**
 * Ação do gate de lifecycle sobre o poll de torrents:
 * [screenVisible] é o valor a passar a
 * `TorrentRuntime.onScreenVisible`; [resetMissingFilesEpisode]
 * manda zerar o episódio de arquivos faltando.
 */
data class TorrentPollLifecycleAction(
    val screenVisible: Boolean,
    val resetMissingFilesEpisode: Boolean
)

/**
 * ON_STOP ([started] = false): desliga o poll na hora, fora da
 * recomposição (que pode não rodar em background), e reseta o
 * episódio — voltar ao app abre janela nova em vez de herdar
 * um teto consumido fora da tela. ON_START: religa conforme a
 * decisão atual da tela ([pollFullDecision]), sem resetar de
 * novo (o reset já foi no ON_STOP).
 */
fun torrentPollLifecycleAction(
    started: Boolean,
    pollFullDecision: Boolean
): TorrentPollLifecycleAction =
    if (started) {
        TorrentPollLifecycleAction(
            screenVisible = pollFullDecision,
            resetMissingFilesEpisode = false
        )
    } else {
        TorrentPollLifecycleAction(
            screenVisible = false,
            resetMissingFilesEpisode = true
        )
    }

/**
 * Percentual sobre os arquivos SELECIONADOS (progresso por arquivo da
 * lib), não sobre o total do torrent: selecionar 1 de 10 arquivos não
 * pode travar em ~10% depois de concluído.
 */
fun TorrentSnapshot.percent(): Float {
    // Concluído/semeando é 100% mesmo se a seleção atual soma menos
    // (mesma regra do card UnifiedItem.percent e do detalhe).
    if (status == "FINISHED" || status == "SEEDING") return 100f
    val selected = files.filter { it.selected }
    val total = if (selected.isNotEmpty()) {
        selected.fold(0L) { acc, f -> saturatingAdd(acc, f.sizeBytes) }
    } else {
        totalBytes
    }
    val done = if (selected.isNotEmpty()) {
        selected.fold(0L) { acc, f -> saturatingAdd(acc, f.progressBytes) }
    } else {
        progressBytes
    }
    return if (total > 0) {
        (done.toFloat() / total.toFloat() * 100f).coerceIn(0f, 100f)
    } else {
        0f
    }
}

/**
 * Restante + escopo do rótulo: [selectedScope] false quando não
 * há arquivo selecionado conhecido (files vazio no poll leve ou
 * nada marcado) e o número é do torrent inteiro — o rótulo
 * "(selecionados)" nesse caso mentiria.
 */
data class TorrentRemaining(val bytes: Long, val selectedScope: Boolean)

fun TorrentSnapshot.torrentRemaining(): TorrentRemaining {
    val selected = files.filter { it.selected }
    return if (selected.isNotEmpty()) {
        TorrentRemaining(
            selected.fold(0L) { acc, f ->
                saturatingAdd(
                    acc, (f.sizeBytes - f.progressBytes).coerceAtLeast(0L)
                )
            },
            selectedScope = true
        )
    } else {
        TorrentRemaining(
            (totalBytes - progressBytes).coerceAtLeast(0L),
            selectedScope = false
        )
    }
}

/** Semente O(1) do restante (escopo total) p/ o 1º frame. */
fun TorrentSnapshot.torrentRemainingAggregate(): TorrentRemaining =
    TorrentRemaining(
        (totalBytes - progressBytes).coerceAtLeast(0L),
        selectedScope = false
    )

/** Seleção que o motor confirma agora (derivada fora da main). */
fun TorrentSnapshot.engineSelection(): Set<Int> =
    files.filter { it.selected }.map { it.index }.toSet()

/**
 * Erro de torrent para a tela: mensagens do motor Rust já vêm
 * humanizadas em PT-BR; o humanizador central (pensado para o HTTP)
 * reescrevia algumas errado. Só cai nele o que não for nosso.
 */
fun torrentErrorText(t: Throwable?, action: UserAction = UserAction.GENERIC): String {
    // Mesmo mecanismo do ErrorText: propriedade Kotlin `msg` do
    // UniFFI é campo privado + getter getMsg (getField não acha).
    val raw = runCatching {
        t?.javaClass?.methods
            ?.firstOrNull { it.name == "getMsg" && it.parameterCount == 0 }
            ?.invoke(t) as? String
    }.getOrNull()?.trim().orEmpty()
    return if (raw.isNotEmpty() && isOwnTorrentMessage(raw)) {
        raw
    } else {
        humanizeError(t, action)
    }
}

/** Prefixos das mensagens PT-BR já humanizadas do motor torrent. */
private fun isOwnTorrentMessage(raw: String): Boolean = listOf(
    "Link magnet", "Magnet sem", "Arquivo .torrent", "Cole um link",
    "Selecione pelo menos", "Arquivo selecionado", "Nenhum peer",
    "Sem espaço", "Sem permissão", "Tempo esgotado",
    "Não foi possível", "Torrent não encontrado", "A porta de entrada",
    "Este torrent tem nome", "O link do arquivo"
).any { raw.startsWith(it) }

/**
 * Erro já gravado no snapshot, para card e detalhe exibirem o MESMO
 * texto humanizado: frase nossa do motor passa, o resto cai no
 * humanizador central (nunca texto cru de lib/exceção na tela).
 */
fun humanizeTorrentErrorText(raw: String?): String {
    val text = raw?.trim().orEmpty()
    return if (text.isNotEmpty() && isOwnTorrentMessage(text)) {
        text
    } else {
        humanizeEngineText(text)
    }
}

/** Razão upload/download (seed); null quando ainda não baixou nada. */
fun TorrentSnapshot.ratio(): Float? =
    if (progressBytes > 0) uploadedBytes.toFloat() / progressBytes.toFloat() else null

/**
 * Projeção do torrent para a lista única. Totais são sobre os
 * arquivos SELECIONADOS quando há seleção (mesma regra do
 * percentual); [firstSeenMs] é quando o item foi visto pela
 * primeira vez neste processo (snapshot não traz data de criação).
 *
 * ETA ÚNICO: calculado aqui, sobre o restante do MESMO escopo
 * dos totais (selecionados, ou total no fallback), com a regra
 * de [torrentEtaSeconds] (teto, mínimo 1 s, teto de 365 dias).
 * Card, cabeçalho e seção do detalhe leem este valor — o
 * `etaSeconds` cru do snapshot (restante TOTAL / velocidade,
 * piso, sem teto) não é exibido em lugar nenhum.
 *
 * [includeFilePathsInSearch] false no detalhe: a busca por
 * caminho é da lista; reconstruir a string com todos os
 * caminhos a cada poll do detalhe era O(n) inútil.
 */
fun TorrentSnapshot.toUnified(
    firstSeenMs: Long,
    includeFilePathsInSearch: Boolean = true
): UnifiedItem {
    var selectedCount = 0
    var selectedTotal = 0L
    var selectedDone = 0L
    var selectedRemaining = 0L
    for (file in files) {
        if (!file.selected) continue
        selectedCount++
        selectedTotal = saturatingAdd(selectedTotal, file.sizeBytes)
        selectedDone = saturatingAdd(selectedDone, file.progressBytes)
        selectedRemaining = saturatingAdd(
            selectedRemaining,
            (file.sizeBytes - file.progressBytes).coerceAtLeast(0L)
        )
    }
    val hasSelection = selectedCount > 0
    return buildUnified(
        firstSeenMs = firstSeenMs,
        total = if (hasSelection) selectedTotal else totalBytes,
        done = if (hasSelection) selectedDone else progressBytes,
        remaining = if (hasSelection) {
            selectedRemaining
        } else {
            (totalBytes - progressBytes).coerceAtLeast(0L)
        },
        searchText = if (includeFilePathsInSearch) {
            buildString {
                append(name).append(' ').append(infoHash)
                files.forEach { append(' ').append(it.path) }
            }
        } else {
            "$name $infoHash"
        }
    )
}

/**
 * Semente O(1) da projeção (primeiro frame do detalhe, na main
 * thread): só os agregados que o snapshot já traz, sem varrer
 * arquivos nem montar searchText de caminhos. O escopo é o
 * TOTAL — o rótulo "Baixado" correspondente é o de total até o
 * derivado completo (fora da main) publicar o escopo
 * selecionado. Nada é inventado: total/progresso são os reais
 * do torrent inteiro.
 */
fun TorrentSnapshot.toUnifiedAggregate(firstSeenMs: Long): UnifiedItem =
    buildUnified(
        firstSeenMs = firstSeenMs,
        total = totalBytes,
        done = progressBytes,
        remaining = (totalBytes - progressBytes).coerceAtLeast(0L),
        searchText = "$name $infoHash"
    )

private fun TorrentSnapshot.buildUnified(
    firstSeenMs: Long,
    total: Long,
    done: Long,
    remaining: Long,
    searchText: String
): UnifiedItem {
    val activeBps = if (status == "LIVE" || status == "INITIALIZING") {
        downloadBps
    } else {
        0L
    }
    return UnifiedItem(
        key = torrentItemKey(id),
        kind = ItemKind.TORRENT,
        name = name,
        status = status,
        totalBytes = total,
        doneBytes = done,
        downloadBps = activeBps,
        uploadBps = uploadBps,
        etaSeconds = torrentEtaSeconds(remaining, activeBps),
        createdAtMs = firstSeenMs,
        category = categoryOf(name),
        searchText = searchText,
        error = error
    )
}

/**
 * Chave FORTE da estrutura de arquivos (SHA-256 de
 * índice/tamanho/caminho com prefixos de comprimento): decide
 * se a árvore precisa ser reconstruída entre polls. A chave
 * Int antiga (fold de hashCode) colidia com caminhos crafted
 * (ex.: "Aa"/"BB" têm o mesmo hashCode) e a árvore velha era
 * exibida para arquivos novos. Roda fora da main thread.
 */
fun torrentFilesStructureKey(files: List<TorrentFileInfo>): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    fun putLong(value: Long) {
        for (shift in 56 downTo 0 step 8) {
            digest.update((value ushr shift).toByte())
        }
    }
    putLong(files.size.toLong())
    for (file in files) {
        putLong(file.index.toLong())
        putLong(file.sizeBytes)
        val pathBytes = file.path.toByteArray(Charsets.UTF_8)
        putLong(pathBytes.size.toLong())
        digest.update(pathBytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Total dos arquivos marcados na prévia/seleção. */
fun selectionTotalBytes(files: List<TorrentFileInfo>, selected: Set<Int>): Long =
    files.filter { it.index in selected }
        .fold(0L) { acc, f -> saturatingAdd(acc, f.sizeBytes) }

/** Projeção para a árvore pura (prévia e detalhe usam a mesma). */
fun TorrentFileInfo.toTreeFile(): TorrentTreeFile =
    TorrentTreeFile(index, path, sizeBytes, progressBytes)
