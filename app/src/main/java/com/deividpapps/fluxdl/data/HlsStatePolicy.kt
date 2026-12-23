package com.deividpapps.fluxdl.data

/**
 * Decisões puras (JVM, testáveis) do estado/caches do motor HLS:
 * geração monotônica state.txt × progress.txt, frescor dos caches
 * de cookie/DNS, invalidação do cookie capturado, desfecho de uma
 * falha do worker (pausa/cancelar nunca viram FAILED), limpeza de
 * estado órfão e quando vale rebuscar a chave AES-128 uma vez.
 * O runtime (service/SegmentRuntime.kt) só aplica; a regra mora aqui.
 */

// -----------------------------------------------------------------
// Geração de persistência (state.txt × progress.txt)
// -----------------------------------------------------------------

/**
 * Próxima geração de persistência: monotônica mesmo com o relógio
 * andando para trás ou duas gravações no mesmo milissegundo.
 * [previous] é a última geração gravada/lida deste job (0 = nenhuma).
 */
fun hlsNextPersistGeneration(previous: Long, nowMs: Long): Long {
    if (previous == Long.MAX_VALUE) return Long.MAX_VALUE
    return maxOf(nowMs, previous + 1)
}

/**
 * O progress.txt pode sobrepor o state.txt?
 *
 * - Ambos sem geração (estado legado, anterior a este campo): o
 *   progresso era, por construção, mais novo que o estado completo
 *   — mantém o comportamento antigo uma última vez; a próxima
 *   gravação já carimba geração nos dois.
 * - Estado com geração e progresso sem: o progresso é resíduo de
 *   antes do carimbo (ex.: delete que falhou) — nunca sobrepõe.
 * - Com geração nos dois: só sobrepõe se for ESTRITAMENTE mais novo.
 *   Crash entre gravar o state novo (PAUSED/FAILED/COMPLETED) e
 *   apagar o progress velho (DOWNLOADING) não ressuscita o status
 *   antigo, e delete do progress falhando também não.
 */
fun hlsProgressOverlaysState(
    stateGeneration: Long?,
    progressGeneration: Long?
): Boolean = when {
    stateGeneration == null && progressGeneration == null -> true
    progressGeneration == null -> false
    stateGeneration == null -> progressGeneration > 0
    else -> progressGeneration > stateGeneration
}

/**
 * doneBytes depois de descartar um pedaço que já contava no
 * progresso (init/segmento inválido em disco, apagado p/ rebaixar):
 * o tamanho velho sai da conta ANTES do rebaixamento somar o novo,
 * senão o pedaço contava duas vezes (velho + novo) e o progresso
 * passava do total. Nunca negativo.
 */
fun hlsDoneBytesAfterDiscardingPiece(
    doneBytes: Long,
    discardedBytes: Long
): Long = (doneBytes - discardedBytes.coerceAtLeast(0L))
    .coerceAtLeast(0L)

// -----------------------------------------------------------------
// Caches de cookie/DNS (TTL + invalidação)
// -----------------------------------------------------------------

/** Cookie de origem vale 5 min; depois relê do CookieManager. */
const val HLS_COOKIE_CACHE_TTL_MS = 5 * 60_000L

/** "Sem cookie" vale só 30 s: login feito depois não fica invisível. */
const val HLS_COOKIE_NULL_CACHE_TTL_MS = 30_000L

/** Resolução DNS (público × privado) vale 5 min por host. */
const val HLS_DNS_CACHE_TTL_MS = 5 * 60_000L

/** Entrada do cache de cookie por origem (só memória, nunca disco). */
data class HlsCookieCacheEntry(
    val cookie: String?,
    val fetchedAtMs: Long
)

/** Entrada do cache de DNS por host: resolve para IP privado? */
data class HlsDnsCacheEntry(
    val resolvesToPrivate: Boolean,
    val resolvedAtMs: Long
)

/** Frescor genérico: idade dentro do TTL (relógio p/ trás = fresco). */
fun hlsCacheFresh(fetchedAtMs: Long, nowMs: Long, ttlMs: Long): Boolean =
    nowMs - fetchedAtMs < ttlMs

fun hlsCookieCacheFresh(entry: HlsCookieCacheEntry, nowMs: Long): Boolean =
    hlsCacheFresh(
        entry.fetchedAtMs,
        nowMs,
        if (entry.cookie == null) {
            HLS_COOKIE_NULL_CACHE_TTL_MS
        } else {
            HLS_COOKIE_CACHE_TTL_MS
        }
    )

fun hlsDnsCacheFresh(entry: HlsDnsCacheEntry, nowMs: Long): Boolean =
    hlsCacheFresh(entry.resolvedAtMs, nowMs, HLS_DNS_CACHE_TTL_MS)

/**
 * 401/403 com cookie de origem invalidado merece UMA retentativa
 * imediata (cookie rotacionado no navegador entre a captura e o
 * segmento): a próxima tentativa relê o cookie. Sem invalidação
 * (nenhum cookie envolvido) ou já retentado, 401/403 continua
 * falhando na hora — repetir não conserta link expirado.
 */
fun hlsShouldRetryAfterAuthInvalidation(
    httpCode: Int,
    cookieInvalidated: Boolean,
    authRetryAlreadyUsed: Boolean
): Boolean =
    (httpCode == 401 || httpCode == 403) &&
        cookieInvalidated &&
        !authRetryAlreadyUsed

/**
 * O Cookie CAPTURADO (headers vindos do navegador, persistidos no
 * estado do job) foi recusado e precisa ser descartado?
 *
 * É o caminho principal do vídeo do navegador: segmento same-host
 * recebe o Cookie capturado e o provider nem é consultado — sem
 * descartar, cookie rotacionado vira 403 para sempre, inclusive em
 * toda retomada (o state.txt regravava o cookie velho). Descartar
 * só quando ele foi de fato ENVIADO neste salto same-host sem
 * downgrade e o provider não foi a fonte: cross-host/downgrade o
 * capturado nem viajou (quem foi recusado é o cookie do provider,
 * invalidado pelo cache), e descartá-lo ali jogaria fora um cookie
 * que pode continuar válido para o host da playlist. Descartado, a
 * retentativa única ([hlsShouldRetryAfterAuthInvalidation]) relê o
 * cookie do provider/CookieManager; segunda recusa falha humano.
 */
fun hlsShouldDiscardCapturedCookie(
    httpCode: Int,
    capturedCookieSent: Boolean,
    sameHostNoDowngrade: Boolean,
    providerCookieConsulted: Boolean
): Boolean =
    (httpCode == 401 || httpCode == 403) &&
        capturedCookieSent &&
        sameHostNoDowngrade &&
        !providerCookieConsulted

/** Headers sem o Cookie (qualquer caixa), ordem dos demais intacta. */
fun hlsHeadersWithoutCookie(
    headers: Map<String, String>
): Map<String, String> =
    headers.filterKeys { !it.equals("Cookie", ignoreCase = true) }

/**
 * A inspeção da playlist descartou o Cookie capturado? É o caso em
 * que a busca inicial tomou 401/403 same-host, a retentativa única
 * sem o Cookie funcionou e os headers EFETIVOS da inspeção não têm
 * mais Cookie — mas os headers originais (que a folha recaptura no
 * toque de baixar) ainda têm o cookie recusado.
 */
fun hlsInspectDroppedCookie(
    originalHeaders: Map<String, String>,
    effectiveHeaders: Map<String, String>
): Boolean =
    originalHeaders.keys.any { it.equals("Cookie", ignoreCase = true) } &&
        effectiveHeaders.keys.none {
            it.equals("Cookie", ignoreCase = true)
        }

/**
 * Headers que o `add` usa/persiste a partir da inspeção: base são os
 * headers EFETIVOS da inspeção (os que de fato funcionaram), com os
 * headers frescos recapturados no toque por cima (cookie rotacionado
 * de verdade, User-Agent/Referer atualizados vencem) — EXCETO o
 * Cookie quando a inspeção o descartou por recusa: reintroduzi-lo
 * persistia o cookie velho no job (playlist direta) ou o reenviava
 * na busca da variante, e segmento same-host tomava 403 de novo.
 * Vale nos dois caminhos do add (direta e variante, inclusive
 * cross-host, onde a busca da variante nem envia o capturado e por
 * isso não o descartaria sozinha). Cookie do provider/CookieManager
 * continua sendo relido por destino no runtime.
 */
fun hlsHeadersForAdd(
    inspectEffectiveHeaders: Map<String, String>,
    freshHeaders: Map<String, String>,
    cookieDroppedInInspect: Boolean
): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    fun put(name: String, value: String) {
        val existing = out.keys.firstOrNull {
            it.equals(name, ignoreCase = true)
        }
        out[existing ?: name] = value
    }
    for ((name, value) in inspectEffectiveHeaders) {
        if (cookieDroppedInInspect &&
            name.equals("Cookie", ignoreCase = true)
        ) {
            continue
        }
        put(name, value)
    }
    for ((name, value) in freshHeaders) {
        if (cookieDroppedInInspect &&
            name.equals("Cookie", ignoreCase = true)
        ) {
            continue
        }
        // Valor fresco em branco não apaga o que a inspeção provou
        // (header em branco nem viajaria p/ o destino).
        if (value.isBlank()) continue
        put(name, value)
    }
    return out
}

/**
 * Erro humano de status HTTP no HLS. [itemExists] distingue o job já
 * na lista (orientar excluir e baixar de novo faz sentido) da
 * inspeção/adição, onde ainda NÃO há item: mandar "exclua este
 * item" ali é orientação impossível, e o que falhou foi o vídeo/
 * playlist, não "um pedaço".
 */
fun hlsHttpErrorMessage(code: Int, itemExists: Boolean): String =
    when (code) {
        401, 403 -> if (itemExists) {
            "O servidor recusou um pedaço do vídeo ($code). " +
                "O link pode ter expirado ou exigir login; exclua " +
                "este item e baixe de novo pela página."
        } else {
            "O servidor recusou o vídeo ($code). O link pode ter " +
                "expirado ou exigir login; abra o vídeo na página " +
                "e tente baixar de novo."
        }
        404, 410 -> if (itemExists) {
            "Um pedaço do vídeo não existe mais no servidor " +
                "($code). Exclua este item e baixe de novo " +
                "pela página."
        } else {
            "Este vídeo não existe mais no servidor ($code). " +
                "Abra o vídeo na página e tente baixar de novo."
        }
        429 -> if (itemExists) {
            "O servidor pediu para esperar (429) e o vídeo parou. " +
                "Toque em tentar de novo em alguns minutos."
        } else {
            "O servidor pediu para esperar (429). Tente de novo " +
                "em alguns minutos."
        }
        in 500..599 -> if (itemExists) {
            "O servidor falhou ao entregar um pedaço do vídeo " +
                "($code). Toque em tentar de novo em instantes."
        } else {
            "O servidor falhou ao entregar o vídeo ($code). " +
                "Tente de novo em instantes."
        }
        else -> if (itemExists) {
            "O servidor respondeu com erro ($code) num pedaço " +
                "do vídeo. Toque em tentar de novo."
        } else {
            "O servidor respondeu com erro ($code) ao buscar o " +
                "vídeo. Tente de novo."
        }
    }

// -----------------------------------------------------------------
// Desfecho de falha do worker (pausa/cancelar nunca viram FAILED)
// -----------------------------------------------------------------

/** O que o catch do worker faz com o status do job. */
enum class HlsRunOutcome {
    /** Excluído: nada muda, nada persiste. */
    DELETED,

    /** Pausa de verdade (pedida ou proxy ligado): PAUSED + persiste. */
    PAUSED,

    /** Cancelamento: CANCELLED com scrub de segredos. */
    CANCELLED,

    /**
     * Status já aplicado (PAUSED/CANCELLED pelo checkStop, ou QUEUED
     * de uma retomada enquanto o worker velho desmontava): manter
     * como está e NÃO persistir — persistir aqui regravava URLs/
     * headers por cima do scrub do cancelamento.
     */
    KEEP_CURRENT,

    /** Falha de verdade: FAILED com erro humano. */
    FAILED
}

/**
 * Desfecho de uma exceção do worker. A ordem é a regra:
 * - excluído manda em tudo;
 * - cancelar vence pausa (pedir os dois enquanto o worker
 *   desmonta não pode perder o cancelamento);
 * - PAUSED/CANCELLED já aplicados nunca viram FAILED nem são
 *   regravados, mesmo se a exceção veio depois (ex.: rebusca de
 *   chave que consumiu a pausa no checkStop e falhou em seguida);
 * - pausa pedida e proxy ligado na rebusca de chave são PAUSED de
 *   verdade, nunca FAILED com mensagem de pausa;
 * - parada de montagem com o item já retomado (QUEUED) mantém a
 *   retomada; o worker novo relança pelo finally.
 */
fun hlsRunFailureOutcome(
    deleted: Boolean,
    pauseRequested: Boolean,
    cancelRequested: Boolean,
    currentStatus: String,
    assemblyStopped: Boolean,
    proxyPaused: Boolean
): HlsRunOutcome = when {
    deleted -> HlsRunOutcome.DELETED
    cancelRequested -> HlsRunOutcome.CANCELLED
    currentStatus == "PAUSED" || currentStatus == "CANCELLED" ->
        HlsRunOutcome.KEEP_CURRENT
    pauseRequested -> HlsRunOutcome.PAUSED
    proxyPaused -> HlsRunOutcome.PAUSED
    assemblyStopped && currentStatus == "QUEUED" ->
        HlsRunOutcome.KEEP_CURRENT
    else -> HlsRunOutcome.FAILED
}

// -----------------------------------------------------------------
// Estado persistido órfão/inválido
// -----------------------------------------------------------------

/**
 * Idade mínima da pasta para limpar estado inválido: pasta recém-
 * criada pode ser um download sendo adicionado agora (state.txt
 * ainda não gravado); órfão de verdade espera o próximo boot.
 */
const val HLS_ORPHAN_STATE_MIN_AGE_MS = 60_000L

/**
 * Pasta de estado que não virou job pode ser apagada? Só a nossa
 * (nome UUID), sem job carregado dela, invalidade DEFINITIVA
 * (state.txt ausente/corrompido/índices insanos — erro de leitura
 * transitório mantém para o próximo boot) e velha o bastante para
 * não ser uma adição em andamento. Sem limpar, a pasta órfã com
 * URLs/headers era relida a cada boot e nunca saía da lista —
 * invisível para o usuário excluir.
 */
fun hlsShouldCleanOrphanHlsState(
    dirNameIsUuid: Boolean,
    jobAlreadyLoaded: Boolean,
    definitivelyInvalid: Boolean,
    dirAgeMs: Long
): Boolean =
    dirNameIsUuid &&
        !jobAlreadyLoaded &&
        definitivelyInvalid &&
        dirAgeMs >= HLS_ORPHAN_STATE_MIN_AGE_MS

// -----------------------------------------------------------------
// Chave AES-128 suspeita
// -----------------------------------------------------------------

/**
 * Segmento cifrado que não valida (padding não fecha ou assinatura
 * errada) pode ser chave de 16 bytes errada/rotacionada em cache —
 * condenar o segmento e rebaixá-lo com a mesma chave é loop. Vale
 * apagar a chave e rebuscá-la UMA vez por chave nesta execução,
 * revalidando o segmento antes de condená-lo. Sucesso posterior
 * limpa a marca no runtime, então rotação futura pode rebuscar de
 * novo; sem sucesso, não há segunda rebusca nesta execução.
 */
fun hlsShouldRefreshKey(
    segmentEncrypted: Boolean,
    validationPassed: Boolean,
    refreshAlreadyAttemptedForKey: Boolean
): Boolean =
    segmentEncrypted && !validationPassed &&
        !refreshAlreadyAttemptedForKey
