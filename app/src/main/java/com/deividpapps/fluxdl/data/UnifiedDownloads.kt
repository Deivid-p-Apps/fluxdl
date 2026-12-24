package com.deividpapps.fluxdl.data

import java.util.Locale

/**
 * Lista única: HTTP, torrent, HLS e DASH lado a lado na interface,
 * motores separados por dentro (Rust HTTP x librqbit x motor de
 * segmentos Kotlin, que baixa HLS e DASH com a mesma política).
 * Aqui vive só a
 * projeção comum que a lista/detalhe enxergam e as regras puras de
 * filtro, busca, ordenação e lote misto — testadas em JVM, sem
 * Android nem UniFFI. Quem executa continua sendo cada motor.
 */

enum class ItemKind { HTTP, TORRENT, HLS, DASH }

/** Chave única na lista/seleção: id HTTP e id torrent nunca colidem. */
fun httpItemKey(id: String): String = "http:$id"
fun torrentItemKey(id: Long): String = "torrent:$id"

/** Id HLS já nasce "hls-<uuid>"; a chave só prefixa o tipo. */
fun hlsItemKey(id: String): String = "hls:$id"

/** Id DASH já nasce "dash-<uuid>"; a chave só prefixa o tipo. */
fun dashItemKey(id: String): String = "dash:$id"

/**
 * Ids do motor de segmentos. Moram AQUI (arquivo sem Regex de
 * topo), não nos parsers: `isSegmentDownloadId` é chamado no
 * pause/detalhe de QUALQUER download, e inicializar a classe do
 * parser HLS por isso já derrubou o app inteiro quando um regex
 * dela era inválido no ICU do Android (QA 23/12, Edge 30 Fusion).
 */
fun isHlsDownloadId(id: String): Boolean = id.startsWith("hls-")
fun isDashDownloadId(id: String): Boolean = id.startsWith("dash-")

/** Item do motor de segmentos (HLS ou DASH), pelo id. */
fun isSegmentDownloadId(id: String): Boolean =
    isHlsDownloadId(id) || isDashDownloadId(id)

/**
 * Projeção comum de um item da lista única. [status] é o status cru
 * do motor de origem (DOWNLOADING, LIVE, SEEDING...); as regras
 * abaixo traduzem para os conceitos que o usuário vê (ativo,
 * concluído, com erro). [createdAtMs] do torrent é o instante em que
 * ele foi visto pela primeira vez neste processo (o snapshot do
 * motor não traz data de criação) — ordenação "recentes" honesta
 * dentro da sessão, sem inventar data persistida.
 */
data class UnifiedItem(
    val key: String,
    val kind: ItemKind,
    val name: String,
    val status: String,
    val totalBytes: Long,
    val doneBytes: Long,
    val downloadBps: Long,
    val uploadBps: Long,
    val etaSeconds: Long,
    val createdAtMs: Long,
    val category: DownloadCategory,
    /** Nome + URL (HTTP) ou nome + infohash/arquivos (torrent). */
    val searchText: String,
    val error: String?,
    val errorCode: String? = null,
    /**
     * DASH entregue em dois arquivos: nome real do áudio ao lado
     * do vídeo. A confirmação de exclusão (individual e em lote)
     * nomeia os dois arquivos que sairiam — sem este campo a
     * Home apagava o áudio sem dizer o nome dele.
     */
    val secondaryFileName: String? = null,
    /**
     * Segurado pela automação esperando janela/Wi-Fi/bateria
     * (status PAUSED por dentro, espera honesta por fora: o card
     * mostra o motivo, nunca "pausado" genérico nem erro).
     */
    val automationBlock: AutomationBlock? = null,
    /**
     * Torrent esperando na fila de simultâneos ou parado pelo teto
     * de seed: motivo visível no card/detalhe, nunca "pausado"
     * genérico. Coexiste com [automationBlock]; a tela mostra este
     * quando é ele quem segura agora.
     */
    val torrentWait: TorrentWaitReason? = null
) {
    val percent: Float
        get() = when {
            status == "COMPLETED" || status == "FINISHED" ||
                status == "SEEDING" -> 100f
            totalBytes > 0 ->
                (doneBytes.toFloat() / totalBytes.toFloat() * 100f)
                    .coerceIn(0f, 100f)
            else -> 0f
        }
    val isActive: Boolean get() = isActiveStatus(status)
    val isCompleted: Boolean get() = isCompletedStatus(status)
    val isFailed: Boolean get() = status == "FAILED" || status == "ERROR"
}

/** Baixando, verificando, preparando ou semeando: trabalho em curso. */
fun isActiveStatus(status: String): Boolean = status in setOf(
    "DOWNLOADING", "VERIFYING", "LIVE", "INITIALIZING", "SEEDING"
)

/**
 * Download concluído. SEEDING entra aqui E em ativos: o arquivo já
 * baixou (concluído) e continua enviando (ativo) — os dois filtros
 * dizem a verdade sobre ele.
 */
fun isCompletedStatus(status: String): Boolean =
    status == "COMPLETED" || status == "FINISHED" || status == "SEEDING"

fun matchesUnifiedFilter(item: UnifiedItem, filter: DownloadFilter): Boolean =
    when (filter) {
        DownloadFilter.ALL -> true
        DownloadFilter.DOWNLOADING -> item.isActive
        // "Na fila" sempre incluiu pausado no HTTP; torrent pausado
        // segue a mesma leitura, e quem espera vaga na fila de
        // simultâneos entra pelo motivo mesmo se o status mudar.
        DownloadFilter.QUEUED -> item.status in
            setOf("QUEUED", "SCHEDULED", "PAUSED") ||
            item.torrentWait == TorrentWaitReason.QUEUE
        DownloadFilter.COMPLETED -> item.isCompleted
        DownloadFilter.FAILED -> item.isFailed
        DownloadFilter.TORRENT -> item.kind == ItemKind.TORRENT
    }

/**
 * Filtro + categoria + fixados + busca + ordenação da lista única
 * (função pura, testada). Busca vale para os dois tipos pelo
 * [UnifiedItem.searchText].
 */
fun applyUnifiedFilters(
    list: List<UnifiedItem>,
    filter: DownloadFilter,
    category: DownloadCategory?,
    query: String,
    sort: SortMode,
    pinnedKeys: Set<String> = emptySet(),
    pinnedOnly: Boolean = false
): List<UnifiedItem> {
    val q = query.trim().lowercase(Locale.ROOT)
    val filtered = list.filter { item ->
        matchesUnifiedFilter(item, filter) &&
            (category == null || item.category == category) &&
            (!pinnedOnly || isPinnedKey(pinnedKeys, item.key)) &&
            (q.isEmpty() || item.searchText.lowercase(Locale.ROOT).contains(q))
    }
    return when (sort) {
        // Desempate pela chave: ordem estável entre ticks iguais,
        // item não pula de lugar a cada atualização de progresso.
        SortMode.RECENT -> filtered.sortedWith(
            compareByDescending<UnifiedItem> { it.createdAtMs }
                .thenBy { it.key }
        )
        SortMode.NAME -> filtered.sortedWith(
            compareBy<UnifiedItem> { it.name.lowercase(Locale.ROOT) }
                .thenBy { it.key }
        )
        SortMode.SMALLER -> filtered.sortedWith(
            compareBy<UnifiedItem> { it.totalBytes }.thenBy { it.key }
        )
        SortMode.BIGGER -> filtered.sortedWith(
            compareByDescending<UnifiedItem> { it.totalBytes }
                .thenBy { it.key }
        )
    }
}

/**
 * Fixado? Aceita a chave única nova e o id HTTP cru gravado por
 * versões anteriores (migração sem perder os fixados do usuário).
 */
fun isPinnedKey(pinnedIds: Set<String>, key: String): Boolean =
    key in pinnedIds ||
        (key.startsWith("http:") && key.removePrefix("http:") in pinnedIds)

/** Ação primária do card por estado (a mesma anatomia nos dois tipos). */
enum class PrimaryAction { PAUSE, RESUME, RETRY, OPEN, NONE }

fun primaryActionFor(item: UnifiedItem): PrimaryAction = when (item.kind) {
    ItemKind.HTTP, ItemKind.HLS, ItemKind.DASH -> when (item.status) {
        "DOWNLOADING", "VERIFYING", "QUEUED", "SCHEDULED" ->
            PrimaryAction.PAUSE
        "PAUSED" -> PrimaryAction.RESUME
        "FAILED", "CANCELLED" -> PrimaryAction.RETRY
        "COMPLETED" -> PrimaryAction.OPEN
        else -> PrimaryAction.NONE
    }
    ItemKind.TORRENT -> when (item.status) {
        "LIVE", "INITIALIZING", "SEEDING" -> PrimaryAction.PAUSE
        // Concluído: retomar = semear (com o aviso/seed ligado pela
        // tela); abrir arquivo é ação do detalhe, porque torrent
        // pode ter vários arquivos.
        "PAUSED", "FINISHED" -> PrimaryAction.RESUME
        "ERROR" -> PrimaryAction.RETRY
        else -> PrimaryAction.NONE
    }
}

/** Pode pausar neste estado? (lote não conta quem já está parado) */
fun canPause(item: UnifiedItem): Boolean = when (item.kind) {
    ItemKind.HTTP, ItemKind.HLS, ItemKind.DASH -> item.status in
        setOf("QUEUED", "SCHEDULED", "DOWNLOADING", "VERIFYING")
    ItemKind.TORRENT -> item.status in
        setOf("LIVE", "INITIALIZING", "SEEDING")
}

/**
 * Pode retomar em lote? Torrent concluído fica fora do lote:
 * retomar em massa ligaria seed de vários sem o usuário ver o
 * aviso de cada um — semear continua sendo ação individual.
 */
fun canResumeInBatch(item: UnifiedItem): Boolean = when (item.kind) {
    ItemKind.HTTP, ItemKind.HLS, ItemKind.DASH -> item.status in setOf("PAUSED", "FAILED", "CANCELLED")
    ItemKind.TORRENT -> item.status in setOf("PAUSED", "ERROR")
}

/**
 * Plano de lote misto: quais chaves pausar/retomar/excluir, já
 * filtradas por estado. Quem executa roteia pela chave
 * (http: -> motor HTTP, torrent: -> librqbit, hls:/dash: -> motor
 * de segmentos).
 */
data class BatchPlan(
    val pauseKeys: List<String>,
    val resumeKeys: List<String>,
    val deleteKeys: List<String>
)

fun batchPlan(items: List<UnifiedItem>, selectedKeys: Set<String>): BatchPlan {
    val selected = items.filter { it.key in selectedKeys }
    return BatchPlan(
        pauseKeys = selected.filter { canPause(it) }.map { it.key },
        resumeKeys = selected.filter { canResumeInBatch(it) }.map { it.key },
        deleteKeys = selected.map { it.key }
    )
}

/**
 * Áudios secundários (DASH em dois arquivos) dos itens
 * selecionados, na ordem da lista: a confirmação de exclusão em
 * lote nomeia cada um que sairia junto, não só a contagem.
 */
fun secondaryFileNamesForSelection(
    items: List<UnifiedItem>,
    selectedKeys: Set<String>
): List<String> = items
    .filter { it.key in selectedKeys }
    .mapNotNull { it.secondaryFileName?.takeIf { name -> name.isNotBlank() } }

/**
 * Tipo p/ o título da notificação de vídeo em partes, pelos ids
 * ATIVOS: só HLS, só DASH, ou "MIXED" quando os dois baixam
 * juntos — título pelo primeiro ativo chamava DASH de HLS (ou o
 * contrário) conforme a ordem da lista. Null sem ativo.
 */
fun segmentNotificationKind(activeIds: List<String>): String? {
    val hasDash = activeIds.any { isDashDownloadId(it) }
    val hasHls = activeIds.any { isHlsDownloadId(it) }
    return when {
        hasDash && hasHls -> "MIXED"
        hasDash -> "DASH"
        hasHls -> "HLS"
        else -> null
    }
}

/** O que o campo único de "Novo download" reconheceu no texto. */
enum class NewDownloadKind { HTTP, MAGNET, INFOHASH, UNKNOWN }

data class ClassifiedInput(val kind: NewDownloadKind, val value: String)

/**
 * Detecção do fluxo único de adicionar: magnet (mesmo no meio de
 * texto compartilhado), infohash puro (hex40/base32) ou link
 * http(s). Magnet vence link http do mesmo texto — tracker dentro
 * do magnet nunca vira download comum.
 */
fun classifyNewDownloadInput(text: String?): ClassifiedInput {
    val trimmed = text?.trim().orEmpty()
    if (trimmed.isEmpty()) return ClassifiedInput(NewDownloadKind.UNKNOWN, "")
    extractMagnet(trimmed)?.let {
        return ClassifiedInput(NewDownloadKind.MAGNET, it)
    }
    if (isInfoHash(trimmed)) {
        return ClassifiedInput(
            NewDownloadKind.INFOHASH, trimmed.lowercase(Locale.ROOT)
        )
    }
    if (isHttpUrl(trimmed)) return ClassifiedInput(NewDownloadKind.HTTP, trimmed)
    extractHttpUrl(trimmed)?.let {
        return ClassifiedInput(NewDownloadKind.HTTP, it)
    }
    return ClassifiedInput(NewDownloadKind.UNKNOWN, trimmed)
}

/** Infohash v1 puro: 40 hex ou 32 base32, sem magnet em volta. */
fun isInfoHash(text: String): Boolean {
    val t = text.trim()
    return (t.length == 40 && t.all {
        it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
    }) || (t.length == 32 && t.all {
        it in 'a'..'z' || it in 'A'..'Z' || it in '2'..'7'
    })
}

/** Projeção do download HTTP para a lista única. */
fun UiDownload.toUnified(): UnifiedItem = UnifiedItem(
    key = httpItemKey(id),
    kind = ItemKind.HTTP,
    name = fileName,
    status = status,
    totalBytes = totalBytes,
    doneBytes = downloadedBytes,
    downloadBps = if (isActive) speedBps else 0L,
    uploadBps = 0L,
    etaSeconds = etaSeconds,
    createdAtMs = createdAtMs,
    category = category,
    searchText = "$fileName $url",
    error = error ?: message,
    // Código só acompanha erro de verdade: parear código velho com
    // message informativa fazia o card mostrar frase enlatada errada.
    errorCode = if (error != null) errorCode else null,
    secondaryFileName = secondaryFileName
)

/**
 * Projeção do download HLS para a lista única: mesmo card/detalhe do
 * HTTP (o [UiDownload] do SegmentRuntime já traz segmentos/progresso),
 * tipo marcado para chip/roteamento. A URL aqui é a exibível (sem
 * query/token), então a busca nunca expõe segredo.
 */
fun UiDownload.toUnifiedHls(): UnifiedItem = UnifiedItem(
    key = hlsItemKey(id),
    kind = ItemKind.HLS,
    name = fileName,
    status = status,
    totalBytes = totalBytes,
    doneBytes = downloadedBytes,
    downloadBps = if (isActive) speedBps else 0L,
    uploadBps = 0L,
    etaSeconds = etaSeconds,
    createdAtMs = createdAtMs,
    category = category,
    searchText = "$fileName $url",
    error = error ?: message,
    // Código só acompanha erro de verdade: parear código velho com
    // message informativa fazia o card mostrar frase enlatada errada.
    errorCode = if (error != null) errorCode else null,
    secondaryFileName = secondaryFileName
)

/**
 * Projeção do download DASH para a lista única: mesmo card/detalhe
 * do HLS (o [UiDownload] do motor de segmentos já traz segmentos/
 * progresso das duas trilhas), tipo marcado para chip/roteamento.
 * A URL aqui é a exibível (sem query/token).
 */
fun UiDownload.toUnifiedDash(): UnifiedItem = UnifiedItem(
    key = dashItemKey(id),
    kind = ItemKind.DASH,
    name = fileName,
    status = status,
    totalBytes = totalBytes,
    doneBytes = downloadedBytes,
    downloadBps = if (isActive) speedBps else 0L,
    uploadBps = 0L,
    etaSeconds = etaSeconds,
    createdAtMs = createdAtMs,
    category = category,
    searchText = "$fileName $url",
    error = error ?: message,
    // Código só acompanha erro de verdade: parear código velho com
    // message informativa fazia o card mostrar frase enlatada errada.
    errorCode = if (error != null) errorCode else null,
    secondaryFileName = secondaryFileName
)
