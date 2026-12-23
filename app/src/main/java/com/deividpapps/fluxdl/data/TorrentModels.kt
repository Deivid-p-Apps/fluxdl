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
 * caminho. Snapshot com arquivos sempre vence (seleção nova);
 * torrent que saiu da lista não ressuscita arquivo nenhum.
 */
fun mergeTorrentFiles(
    previous: List<TorrentSnapshot>,
    current: List<TorrentSnapshot>
): List<TorrentSnapshot> {
    if (current.all { it.files.isNotEmpty() }) return current
    // Casa id + infoHash: id reciclado para outro torrent nunca
    // herda os arquivos do anterior.
    val known = previous.filter { it.files.isNotEmpty() }
        .associate {
            (it.id to it.infoHash.lowercase(java.util.Locale.ROOT)) to
                it.files
        }
    if (known.isEmpty()) return current
    return current.map { snap ->
        if (snap.files.isEmpty()) {
            val key = snap.id to
                snap.infoHash.lowercase(java.util.Locale.ROOT)
            known[key]?.let { snap.copy(files = it) } ?: snap
        } else {
            snap
        }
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
        selected.sumOf { it.sizeBytes }
    } else {
        totalBytes
    }
    val done = if (selected.isNotEmpty()) {
        selected.sumOf { it.progressBytes }
    } else {
        progressBytes
    }
    return if (total > 0) {
        (done.toFloat() / total.toFloat() * 100f).coerceIn(0f, 100f)
    } else {
        0f
    }
}

/** Bytes restantes dos selecionados (ETA honesto com seleção parcial). */
fun TorrentSnapshot.remainingBytes(): Long {
    val selected = files.filter { it.selected }
    return if (selected.isNotEmpty()) {
        selected.sumOf { (it.sizeBytes - it.progressBytes).coerceAtLeast(0L) }
    } else {
        (totalBytes - progressBytes).coerceAtLeast(0L)
    }
}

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
 */
fun TorrentSnapshot.toUnified(firstSeenMs: Long): UnifiedItem {
    val selected = files.filter { it.selected }
    val total = if (selected.isNotEmpty()) {
        selected.sumOf { it.sizeBytes }
    } else {
        totalBytes
    }
    val done = if (selected.isNotEmpty()) {
        selected.sumOf { it.progressBytes }
    } else {
        progressBytes
    }
    return UnifiedItem(
        key = torrentItemKey(id),
        kind = ItemKind.TORRENT,
        name = name,
        status = status,
        totalBytes = total,
        doneBytes = done,
        downloadBps = if (status == "LIVE" || status == "INITIALIZING") {
            downloadBps
        } else {
            0L
        },
        uploadBps = uploadBps,
        etaSeconds = etaSeconds,
        createdAtMs = firstSeenMs,
        category = categoryOf(name),
        searchText = buildString {
            append(name).append(' ').append(infoHash)
            files.forEach { append(' ').append(it.path) }
        },
        error = error
    )
}

/** Total dos arquivos marcados na prévia/seleção. */
fun selectionTotalBytes(files: List<TorrentFileInfo>, selected: Set<Int>): Long =
    files.filter { it.index in selected }.sumOf { it.sizeBytes }
