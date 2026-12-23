package com.deividpapps.fluxdl.data

import java.text.Normalizer
import java.util.Locale

/**
 * Regras puras do detalhe rico do torrent (árvore de arquivos,
 * tempo ativo da sessão, proporção de peças). Sem UniFFI/Android:
 * testável isolado em JVM. A tela só exibe e roteia toques.
 *
 * Limites declarados da librqbit 8.0.0 (verificados na API pública
 * `Session`/`ManagedTorrent::stats`): não expõe seeders/leechers
 * separados, disponibilidade, peers individuais (endereço/%/
 * velocidade/cliente), estado por tracker, bitfield de peças nem
 * prioridade por arquivo (ordem interna é por nome). Nada disso é
 * inventado aqui: a UI declara o limite.
 *
 * AVISO private: a librqbit 8.0.0 IGNORA a flag `private` do
 * metainfo — DHT e PEX continuam ligados mesmo em torrent
 * privado (não há opção pública por torrent para desligar).
 * Nenhum texto pode afirmar o contrário: a UI avisa que o
 * private não é respeitado e que DHT/PEX continuam valendo.
 */

/** Busca sem acento/caixa: "acao" acha "Ação.mkv". */
fun normalizeTorrentSearch(text: String): String {
    // Sem Regex: remove marcas combinantes (Mn) por tipo Unicode —
    // mesmo resultado na JVM e no ICU, sem compilar padrão por
    // chamada (normalização roda por arquivo na construção).
    val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
    val out = StringBuilder(decomposed.length)
    for (ch in decomposed) {
        if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
            out.append(ch)
        }
    }
    // Letras que o NFD não decompõe: dobra manual (ß->ss, ø->o,
    // æ->ae, œ->oe, đ->d, ł->l, þ->th, ð->d) para a busca achar
    // "strasse" em "Straße.mkv" e "oresund" em "Øresund.mkv".
    val lowered = out.toString().lowercase(Locale.ROOT)
    val folded = StringBuilder(lowered.length)
    for (ch in lowered) {
        when (ch) {
            'ß' -> folded.append("ss")
            'ø' -> folded.append('o')
            'æ' -> folded.append("ae")
            'œ' -> folded.append("oe")
            'đ', 'ð' -> folded.append('d')
            'ł' -> folded.append('l')
            'þ' -> folded.append("th")
            else -> folded.append(ch)
        }
    }
    return folded.toString().trim()
}

/** Soma com saturação: tamanhos crafted não viram negativo. */
internal fun saturatingAdd(a: Long, b: Long): Long = when {
    b > 0 && a > Long.MAX_VALUE - b -> Long.MAX_VALUE
    b < 0 && a < Long.MIN_VALUE - b -> Long.MIN_VALUE
    else -> a + b
}

/**
 * Arquivo como a árvore precisa (desacoplado do binding UniFFI).
 * Normalização e chave de ordenação são pré-computadas UMA vez na
 * construção — nunca por comparação nem a cada poll.
 */
data class TorrentTreeFile(
    val index: Int,
    val path: String,
    val sizeBytes: Long,
    val progressBytes: Long,
    val normalizedPath: String = normalizeTorrentSearch(path),
    val sortKey: String = normalizeTorrentSearch(
        path.replace('\\', '/').substringAfterLast('/')
    ),
    /**
     * Partes do caminho pré-computadas UMA vez: estrutura,
     * expansão padrão e linha reusam sem reparsear por poll.
     */
    val pathParts: List<String> = torrentPathParts(path),
    /** Nome final pré-computado (linha não reparseia o caminho). */
    val fileName: String = pathParts.last()
) {
    /** Zero-byte com progress >= size (0) também está completo. */
    val isComplete: Boolean
        get() = progressBytes >= sizeBytes.coerceAtLeast(0L)
}

enum class TorrentFileFilter { ALL, DONE, PENDING }

enum class TorrentCheckState { ON, OFF, PARTIAL }

/** Teto de linhas renderizadas de uma vez (declarado na UI). */
const val TORRENT_TREE_MAX_ROWS = 2_000

/**
 * Teto de profundidade de pastas: caminho crafted com milhares de
 * níveis é achatado a partir daqui (sem recursão profunda nem
 * StackOverflow); o nome do arquivo é sempre preservado.
 */
const val TORRENT_TREE_MAX_DEPTH = 32

/**
 * Linha achatada da árvore. Agregados de pasta (contagem, tamanho,
 * progresso, selecionados, tri-state) são sobre TODOS os
 * descendentes — busca/filtro só escolhem quais linhas aparecem,
 * nunca mudam o significado do checkbox.
 */
data class TorrentTreeRow(
    val key: String,
    val depth: Int,
    val isFolder: Boolean,
    val name: String,
    val path: String,
    val fileIndex: Int?,
    val fileIndices: List<Int>,
    val fileCount: Int,
    val sizeBytes: Long,
    val progressBytes: Long,
    val selectedCount: Int,
    val checkState: TorrentCheckState,
    val expanded: Boolean,
    /** Conjunto pré-computado fora da main (toggle não reconstrói). */
    val fileIndicesSet: Set<Int> = fileIndices.toSet()
) {
    val percent: Float
        get() = when {
            sizeBytes > 0 -> (progressBytes.toFloat() /
                sizeBytes.toFloat() * 100f).coerceIn(0f, 100f)
            progressBytes >= sizeBytes -> 100f
            else -> 0f
        }
}

data class TorrentTreeResult(
    val rows: List<TorrentTreeRow>,
    /** Linhas que existiriam sem o teto (para declarar o corte). */
    val totalRows: Int,
    val matchedFiles: Int,
    val filtering: Boolean
)

internal fun torrentPathParts(path: String): List<String> {
    val parts = path.replace('\\', '/').split('/')
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != "." && it != ".." }
        .ifEmpty { listOf(path.ifBlank { "arquivo" }) }
    if (parts.size <= TORRENT_TREE_MAX_DEPTH + 1) return parts
    // Achata o meio numa pasta sintética ÚNICA por ramo: o nome
    // carrega trecho do meio + hash SHA-256 dele e contém '/',
    // que nenhum componente real pode conter — ramos distintos
    // além do teto nunca fundem na mesma pasta, e a sintética
    // nunca colide com pasta real do mesmo nível.
    val middle = parts.subList(
        TORRENT_TREE_MAX_DEPTH - 1, parts.lastIndex
    )
    val joined = middle.joinToString("/")
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(joined.toByteArray(Charsets.UTF_8))
    val hash = digest.take(8).joinToString("") { "%02x".format(it) }
    val preview = joined.take(60)
    val synthetic = "…/$preview…#$hash"
    return parts.take(TORRENT_TREE_MAX_DEPTH - 1) +
        synthetic + parts.last()
}

/**
 * Segmento do caminho-identidade de uma pasta (chave da linha
 * e conjunto de expansão — nunca exibido). A pasta sintética
 * do achatamento tem '/' no nome; juntar segmentos com '/'
 * sem marca faria o caminho dela poder igualar o de pastas
 * reais aninhadas (mesma chave no LazyColumn, expandir uma
 * expandiria a outra). Prefixo impossível resolve por
 * construção: sintética ganha "\u0000synthetic\u0000", pasta
 * real que já começa com NUL ganha "\u0000real\u0000" e as
 * demais vão cruas (nunca começam com NUL) — nenhum caminho
 * real produz o prefixo sintético, e a codificação real é
 * injetiva. O nome exibido continua o nome puro.
 */
internal fun torrentFolderPathSegment(name: String): String = when {
    '/' in name -> "\u0000synthetic\u0000$name"
    name.startsWith("\u0000") -> "\u0000real\u0000$name"
    else -> name
}

internal class TreeNode(val name: String, val path: String) {
    /** Chave de ordenação pré-computada uma vez (não por comparação). */
    val sortKey: String = normalizeTorrentSearch(name)
    val folders = LinkedHashMap<String, TreeNode>()
    val files = mutableListOf<TorrentTreeFile>()
    var sortedFolders: List<TreeNode> = emptyList()
    var sortedFiles: List<TorrentTreeFile> = emptyList()
    var fileIndices: List<Int> = emptyList()
    var sizeBytes: Long = 0L
    var selectedCount: Int = 0
    var progressBytes: Long = 0L
    var hasMatch: Boolean = false
}

/**
 * Estrutura imutável da árvore (hierarquia, ordenação, índices,
 * tamanhos): construída uma vez por metainfo e memoizada na UI.
 * Progresso/seleção/busca entram só em [rows], fora da main
 * thread — poll de 1 s não reconstrói a árvore.
 */
class TorrentTreeStructure internal constructor(
    private val root: TreeNode,
    val fileCount: Int
) {
    fun rows(
        progressByIndex: Map<Int, Long>,
        selection: Set<Int>,
        expanded: Set<String>,
        query: String = "",
        filter: TorrentFileFilter = TorrentFileFilter.ALL,
        maxRows: Int = TORRENT_TREE_MAX_ROWS
    ): TorrentTreeResult = synchronized(this) {
        val needle = normalizeTorrentSearch(query)
        val filtering = needle.isNotEmpty() ||
            filter != TorrentFileFilter.ALL
        fun progressOf(base: TorrentTreeFile): Long =
            (progressByIndex[base.index] ?: base.progressBytes)
                .coerceIn(0L, base.sizeBytes.coerceAtLeast(0L))

        fun matches(base: TorrentTreeFile): Boolean {
            val complete = progressOf(base) >=
                base.sizeBytes.coerceAtLeast(0L)
            val byFilter = when (filter) {
                TorrentFileFilter.ALL -> true
                TorrentFileFilter.DONE -> complete
                TorrentFileFilter.PENDING -> !complete
            }
            return byFilter &&
                (needle.isEmpty() || base.normalizedPath.contains(needle))
        }

        // Agregados sobre TODOS os descendentes (profundidade
        // limitada; uma passada por nó). Match/progresso por
        // arquivo são memoizados aqui: a caminhada não recalcula.
        var matched = 0
        val matchedIndices = HashSet<Int>()
        val progressCache = HashMap<Int, Long>()
        fun cachedProgress(base: TorrentTreeFile): Long =
            progressCache.getOrPut(base.index) { progressOf(base) }
        fun aggregate(node: TreeNode) {
            var selected = 0
            var progress = 0L
            var anyMatch = false
            for (child in node.sortedFolders) {
                aggregate(child)
                selected += child.selectedCount
                progress = saturatingAdd(progress, child.progressBytes)
                if (child.hasMatch) anyMatch = true
            }
            for (base in node.sortedFiles) {
                if (base.index in selection) selected++
                progress = saturatingAdd(progress, cachedProgress(base))
                if (matches(base)) {
                    anyMatch = true
                    matched++
                    matchedIndices += base.index
                }
            }
            node.selectedCount = selected
            node.progressBytes = progress
            node.hasMatch = anyMatch
        }
        aggregate(root)

        val rows = mutableListOf<TorrentTreeRow>()
        var totalRows = 0
        // Linha além do teto NÃO é construída: só conta para o
        // total declarado (construir 100 mil linhas para mostrar
        // 2 mil era o custo escondido do teto).
        fun emit(make: () -> TorrentTreeRow) {
            totalRows++
            if (rows.size < maxRows) rows += make()
        }
        fun walk(node: TreeNode, depth: Int) {
            for (folder in node.sortedFolders) {
                if (filtering && !folder.hasMatch) continue
                // Sob busca/filtro os ancestrais de resultado abrem
                // sozinhos e o botão expandir fica desabilitado na
                // UI (estado manual volta ao limpar o filtro).
                val isOpen = filtering || folder.path in expanded
                emit {
                    TorrentTreeRow(
                        key = "d:${folder.path}",
                        depth = depth,
                        isFolder = true,
                        name = folder.name,
                        path = folder.path,
                        fileIndex = null,
                        fileIndices = folder.fileIndices,
                        fileCount = folder.fileIndices.size,
                        sizeBytes = folder.sizeBytes,
                        progressBytes = folder.progressBytes,
                        selectedCount = folder.selectedCount,
                        checkState = when {
                            folder.selectedCount == 0 ->
                                TorrentCheckState.OFF
                            folder.selectedCount ==
                                folder.fileIndices.size ->
                                TorrentCheckState.ON
                            else -> TorrentCheckState.PARTIAL
                        },
                        expanded = isOpen
                    )
                }
                if (isOpen) walk(folder, depth + 1)
            }
            for (base in node.sortedFiles) {
                if (filtering && !matches(base)) continue
                val selected = base.index in selection
                emit {
                    TorrentTreeRow(
                        key = "f:${base.index}",
                        depth = depth,
                        isFolder = false,
                        name = base.fileName,
                        path = base.path,
                        fileIndex = base.index,
                        fileIndices = listOf(base.index),
                        fileCount = 1,
                        sizeBytes = base.sizeBytes.coerceAtLeast(0L),
                        progressBytes = cachedProgress(base),
                        selectedCount = if (selected) 1 else 0,
                        checkState = if (selected) {
                            TorrentCheckState.ON
                        } else {
                            TorrentCheckState.OFF
                        },
                        expanded = false
                    )
                }
            }
        }
        walk(root, 0)
        TorrentTreeResult(rows, totalRows, matched, filtering)
    }
}

/** Constrói a estrutura (ordenação/normalização uma única vez). */
fun buildTorrentTreeStructure(
    files: List<TorrentTreeFile>
): TorrentTreeStructure {
    val root = TreeNode("", "")
    for (file in files) {
        val parts = file.pathParts
        var node = root
        for (depth in 0 until parts.lastIndex) {
            val name = parts[depth]
            val segment = torrentFolderPathSegment(name)
            val path = if (node.path.isEmpty()) {
                segment
            } else {
                "${node.path}/$segment"
            }
            // Chave é o NOME no pai (não o caminho): pasta
            // sintética de achatamento contém '/' e nunca funde
            // com pasta real homônima de outro ramo.
            node = node.folders.getOrPut(name) { TreeNode(name, path) }
        }
        node.files += file
    }
    fun finish(node: TreeNode) {
        node.sortedFolders = node.folders.values
            .sortedBy { it.sortKey }
        node.sortedFiles = node.files.sortedBy { it.sortKey }
        val indices = mutableListOf<Int>()
        var size = 0L
        for (child in node.sortedFolders) {
            finish(child)
            indices += child.fileIndices
            size = saturatingAdd(size, child.sizeBytes)
        }
        for (file in node.sortedFiles) {
            indices += file.index
            size = saturatingAdd(size, file.sizeBytes.coerceAtLeast(0L))
        }
        node.fileIndices = indices
        node.sizeBytes = size
    }
    finish(root)
    return TorrentTreeStructure(root, files.size)
}

/** Atalho estrutura+linhas (testes e usos pontuais). */
fun buildTorrentTree(
    files: List<TorrentTreeFile>,
    selection: Set<Int>,
    expanded: Set<String>,
    query: String = "",
    filter: TorrentFileFilter = TorrentFileFilter.ALL,
    maxRows: Int = TORRENT_TREE_MAX_ROWS
): TorrentTreeResult = buildTorrentTreeStructure(files).rows(
    files.associate { it.index to it.progressBytes },
    selection, expanded, query, filter, maxRows
)

/**
 * Toque no checkbox de pasta/arquivo: tudo marcado desmarca;
 * parcial ou nada marca TODOS os descendentes (mesmo os fora da
 * busca/filtro — filtro é só vista, não escopo). O estado é
 * derivado da seleção-base recebida, não do checkState da
 * linha: toques rápidos em sequência (linhas ainda não
 * recalculadas) alternam de verdade. Custo O(descendentes +
 * seleção) na cópia do conjunto — quem chama roda fora da
 * main thread.
 */
fun toggleTorrentTreeRow(
    selection: Set<Int>,
    row: TorrentTreeRow
): Set<Int> {
    val indices = row.fileIndicesSet
    val allSelected = indices.isNotEmpty() &&
        indices.all { it in selection }
    return if (allSelected) selection - indices else selection + indices
}

/**
 * Versão por identidade para chave de efeito da árvore/
 * detalhe: lista/conjunto/snapshot como chave de
 * LaunchedEffect faz o Compose comparar com equals O(n) na
 * main a cada recomposição/poll (arquivos, seleção, expansão).
 * Aqui a comparação é só referência (===) de poucos valores:
 * mesma instância = mesma versão; instância nova (poll,
 * toggle) = versão nova, mesmo com conteúdo igual — o efeito
 * recalcula fora da main, que é o custo já esperado do poll.
 * Pressupõe valores imutáveis (snapshot/lista/conjunto novos
 * a cada mudança, como o motor e os toggles produzem).
 */
class IdentityVersion {
    private var refs: Array<Any?> = emptyArray()
    private var initialized = false
    private var version = 0L

    fun versionFor(vararg values: Any?): Long {
        val changed = !initialized || refs.size != values.size ||
            values.indices.any { refs[it] !== values[it] }
        if (changed) {
            refs = arrayOf(*values)
            initialized = true
            version++
        }
        return version
    }
}

/** O que a árvore faz com o resultado calculado fora da main. */
enum class TorrentTreePublish {
    /** Só publica as linhas calculadas. */
    PUBLISH,

    /** Publica E aplica a expansão padrão (primeira abertura). */
    PUBLISH_AND_EXPAND
}

/**
 * Decisão da primeira abertura da árvore — regressão do spinner
 * eterno: torrent só com arquivos na raiz tem expansão padrão
 * VAZIA; o caminho antigo retornava sem publicar esperando um
 * novo efeito com `expanded` igual ao atual (que nunca roda,
 * pois a chave do efeito não muda) e a tela ficava em
 * "Carregando arquivos…" para sempre, na prévia e no detalhe
 * pausado. Regra: o resultado calculado é SEMPRE publicado;
 * a expansão padrão, quando existe e nada foi expandido ainda,
 * é aplicada junto (o efeito seguinte republica já expandido).
 */
fun torrentTreePublishDecision(
    expandedInitialized: Boolean,
    fileCount: Int,
    expanded: Set<String>,
    defaultExpanded: Set<String>
): TorrentTreePublish =
    if (!expandedInitialized && fileCount > 0 &&
        expanded.isEmpty() && defaultExpanded.isNotEmpty()
    ) {
        TorrentTreePublish.PUBLISH_AND_EXPAND
    } else {
        TorrentTreePublish.PUBLISH
    }

/** Pastas do primeiro nível (abertura padrão sem explodir a lista). */
fun defaultExpandedFolders(files: List<TorrentTreeFile>): Set<String> {
    // Poucos arquivos: abrir tudo é o comportamento esperado.
    // Milhares: só o primeiro nível, o resto sob demanda.
    val openAll = files.size <= 200
    val out = mutableSetOf<String>()
    for (file in files) {
        val parts = file.pathParts
        var path = ""
        val limit = if (openAll) parts.lastIndex else minOf(1, parts.lastIndex)
        for (depth in 0 until limit) {
            // Mesma codificação da estrutura: expansão padrão
            // da sintética nunca casa com caminho real.
            val segment = torrentFolderPathSegment(parts[depth])
            path = if (path.isEmpty()) segment else "$path/$segment"
            out += path
        }
    }
    return out
}

/**
 * ETA honesto: -1 sem velocidade/restante; senão teto da divisão
 * com mínimo de 1 s e teto de 365 dias (velocidade ínfima não
 * vira número absurdo nem 0 s com bytes restantes).
 */
fun torrentEtaSeconds(remainingBytes: Long, downloadBps: Long): Long {
    if (remainingBytes <= 0 || downloadBps <= 0) return -1L
    // (remaining - 1) / bps + 1: teto da divisão sem overflow
    // quando remaining está perto de Long.MAX_VALUE.
    val eta = (remainingBytes - 1) / downloadBps + 1
    return eta.coerceIn(1L, 365L * 24 * 3600)
}

/**
 * Tempo ativo/semeando medido NESTA sessão do app (a lib não
 * expõe): acumula só enquanto o status é ativo; relógio injetado.
 */
data class TorrentActivityState(
    val activeMs: Long = 0L,
    val seedingMs: Long = 0L,
    val lastStatus: String? = null,
    val lastSeenMs: Long = 0L
) {
    val activeSeconds: Long get() = activeMs / 1_000L
    val seedingSeconds: Long get() = seedingMs / 1_000L
}

fun updateTorrentActivity(
    previous: TorrentActivityState?,
    status: String,
    nowMs: Long
): TorrentActivityState {
    val prev = previous ?: return TorrentActivityState(
        lastStatus = status, lastSeenMs = nowMs
    )
    // Intervalo conta para o status ANTERIOR (foi nele que o
    // torrent passou o tempo); teto de 10 s por amostra para um
    // poll suspenso (tela apagada) não inventar horas ativas.
    val elapsed = (nowMs - prev.lastSeenMs).coerceIn(0L, 10_000L)
    val wasActive = prev.lastStatus == "LIVE" ||
        prev.lastStatus == "SEEDING" || prev.lastStatus == "INITIALIZING"
    return TorrentActivityState(
        activeMs = prev.activeMs + if (wasActive) elapsed else 0L,
        seedingMs = prev.seedingMs +
            if (prev.lastStatus == "SEEDING") elapsed else 0L,
        lastStatus = status,
        lastSeenMs = nowMs
    )
}

/**
 * Células preenchidas do gráfico de peças: PROPORÇÃO real
 * (verificadas/total), não mapa — o bitfield não é exposto pela
 * lib, então a posição de cada peça seria invenção.
 */
fun pieceCellsFilled(checkedPieces: Long, totalPieces: Long, cells: Int): Int {
    if (checkedPieces < 0 || totalPieces <= 0 || cells <= 0) return -1
    val ratio = (checkedPieces.toDouble() / totalPieces.toDouble())
        .coerceIn(0.0, 1.0)
    return (ratio * cells).toInt().coerceIn(0, cells)
}

/**
 * Percentual inteiro de peças sem overflow: `checked * 100`
 * estourava com checked perto de Long.MAX_VALUE (metainfo
 * crafted). -1 = desconhecido (checked < 0 ou total <= 0).
 */
fun piecePercent(checkedPieces: Long, totalPieces: Long): Int {
    if (checkedPieces < 0 || totalPieces <= 0) return -1
    val ratio = (checkedPieces.toDouble() / totalPieces.toDouble())
        .coerceIn(0.0, 1.0)
    return (ratio * 100.0).toInt().coerceIn(0, 100)
}

/**
 * Botão Abrir do arquivo: completo pelo progresso ATUAL da linha.
 * Zero-byte só abre se selecionado: desmarcado nunca foi baixado
 * (progresso 0 == tamanho 0 não prova existência em disco).
 * Arquivo com bytes completo abre mesmo desmarcado depois — os
 * bytes já estão no aparelho.
 */
fun torrentFileCanOpen(
    sizeBytes: Long,
    progressBytes: Long,
    selected: Boolean
): Boolean = when {
    sizeBytes < 0 -> false
    progressBytes < sizeBytes -> false
    sizeBytes == 0L -> selected
    else -> true
}

/**
 * Peers conhecidos de verdade: só com stats.live da lib, que o
 * motor sinaliza por fetchedBytes >= 0. INITIALIZING sem live
 * (e pausado/erro) é desconhecido ("—"), nunca zero inventado.
 */
fun torrentPeersKnown(fetchedBytes: Long): Boolean = fetchedBytes >= 0

/**
 * Segmento de peers da notificação: sem stats.live (ex.:
 * INITIALIZING, fetchedBytes < 0) é "peers —", nunca o zero
 * inventado que o snapshot carrega nesse estado.
 */
fun torrentNotificationPeers(peersLive: Int, fetchedBytes: Long): String =
    if (torrentPeersKnown(fetchedBytes)) {
        "$peersLive peers"
    } else {
        "peers —"
    }

/** Mensagem da seção de trackers (null = desconhecido). */
enum class TorrentTrackersMessage {
    LIST, UNKNOWN_PRIVATE, UNKNOWN_PUBLIC, UNKNOWN_NEUTRAL,
    NONE_PRIVATE, NONE_PUBLIC, NONE_NEUTRAL,
    /** Há tracker declarado, mas nenhum é exibível. */
    HIDDEN_ONLY
}

/**
 * Distingue vazio-desconhecido (null: poll leve ou torrent sem
 * registro; ou hidden < 0: registro legado/incompleto) de
 * vazio-verdade (lista vazia e hidden = 0: a fonte atual não
 * declarou tracker) e de declarado-não-exibível (lista vazia
 * e hidden > 0: IDN ou teto de 64 — nunca "nenhum tracker"). As variantes *_PRIVATE NÃO significam
 * DHT/PEX desligados: a librqbit 8.0.0 ignora a flag private,
 * então a mensagem dessas variantes é o AVISO de que DHT/PEX
 * continuam ligados apesar do private (ver strings.xml).
 */
fun torrentTrackersMessage(
    trackers: List<String>?,
    privateTorrent: Int,
    trackersHidden: Int = 0
): TorrentTrackersMessage = when {
    !trackers.isNullOrEmpty() -> TorrentTrackersMessage.LIST
    // Declarado mas não exibível (IDN, teto de 64): nunca
    // vira "nenhum tracker".
    trackers != null && trackersHidden > 0 ->
        TorrentTrackersMessage.HIDDEN_ONLY
    // null = sem registro; hidden < 0 com lista vazia =
    // registro legado/incompleto: não dá para afirmar vazio.
    trackers == null || trackersHidden < 0 -> when (privateTorrent) {
        1 -> TorrentTrackersMessage.UNKNOWN_PRIVATE
        0 -> TorrentTrackersMessage.UNKNOWN_PUBLIC
        else -> TorrentTrackersMessage.UNKNOWN_NEUTRAL
    }
    else -> when (privateTorrent) {
        1 -> TorrentTrackersMessage.NONE_PRIVATE
        0 -> TorrentTrackersMessage.NONE_PUBLIC
        else -> TorrentTrackersMessage.NONE_NEUTRAL
    }
}
