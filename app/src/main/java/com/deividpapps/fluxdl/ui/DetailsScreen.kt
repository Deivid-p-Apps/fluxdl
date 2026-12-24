package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.IdentityVersion
import com.deividpapps.fluxdl.data.ItemKind
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.UnifiedItem
import com.deividpapps.fluxdl.data.httpItemKey
import com.deividpapps.fluxdl.data.humanizeTorrentErrorText
import com.deividpapps.fluxdl.data.pieceCellsFilled
import com.deividpapps.fluxdl.data.ratio
import com.deividpapps.fluxdl.data.TorrentTrackersMessage
import com.deividpapps.fluxdl.data.piecePercent
import com.deividpapps.fluxdl.data.torrentPeersKnown
import com.deividpapps.fluxdl.data.torrentRemaining
import com.deividpapps.fluxdl.data.torrentRemainingAggregate
import com.deividpapps.fluxdl.data.torrentTrackersMessage
import com.deividpapps.fluxdl.data.toUnified
import com.deividpapps.fluxdl.data.toUnifiedAggregate
import com.deividpapps.fluxdl.data.hlsItemKey
import com.deividpapps.fluxdl.data.toUnifiedHls
import com.deividpapps.fluxdl.data.dashItemKey
import com.deividpapps.fluxdl.data.toUnifiedDash
import com.deividpapps.fluxdl.data.torrentItemKey
import com.deividpapps.fluxdl.data.folderDisplayName
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatLogText
import com.deividpapps.fluxdl.data.humanizeCodedError
import com.deividpapps.fluxdl.data.humanizeEngineText
import com.deividpapps.fluxdl.data.isExpiredLinkError
import com.deividpapps.fluxdl.data.formatPercent
import com.deividpapps.fluxdl.data.formatDuration
import com.deividpapps.fluxdl.data.formatSpeed
import com.deividpapps.fluxdl.data.maskSensitiveHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Detalhe único da lista: mesma tela para HTTP, torrent, HLS e
 * DASH, com seções condicionais por tipo (segmentos/SHA/headers/URL
 * no HTTP; peers/seed/arquivos/ratio no torrent; segmentos/formato
 * no HLS/DASH, sem atualizar link). [itemKey] é a chave da lista
 * única (http:<id> / torrent:<id> / hls:<id> / dash:<id>).
 */
@Composable
fun DetailsScreen(
    state: FluxUiState,
    vm: FluxViewModel,
    itemKey: String,
    onOpenFile: (UiDownload) -> Unit,
    onBack: () -> Unit = {},
    onFeedback: (String) -> Unit = {}
) {
    // Sem prefixo = id HTTP cru gravado por versão anterior.
    val httpItem = if (!itemKey.startsWith("torrent:") &&
        !itemKey.startsWith("hls:") && !itemKey.startsWith("dash:")
    ) {
        val id = itemKey.removePrefix("http:")
        state.downloads.firstOrNull { it.id == id }
    } else {
        null
    }
    val segmentItem = if (itemKey.startsWith("hls:") ||
        itemKey.startsWith("dash:")
    ) {
        val id = itemKey.substringAfter(':')
        state.segmentDownloads.firstOrNull { it.id == id }
    } else {
        null
    }
    val torrentItem = if (itemKey.startsWith("torrent:")) {
        val id = itemKey.removePrefix("torrent:").toLongOrNull()
        state.torrents.firstOrNull { it.id == id }
    } else {
        null
    }
    when {
        httpItem != null -> HttpDetails(state, vm, httpItem, onOpenFile, onBack)
        segmentItem != null -> HttpDetails(
            state, vm, segmentItem, onOpenFile, onBack,
            isHls = itemKey.startsWith("hls:"),
            isDash = itemKey.startsWith("dash:")
        )
        torrentItem != null -> TorrentDetails(
            state, vm, torrentItem, onBack, onFeedback
        )
        state.loading || state.torrentLoading -> {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.loading_downloads),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        else -> {
            // Item excluído com a tela aberta: estado claro com
            // saída, nunca spinner eterno.
            EmptyState(
                icon = Icons.Filled.Download,
                title = stringResource(R.string.download_not_found),
                description = stringResource(R.string.download_not_found_desc),
                actionLabel = stringResource(R.string.back_to_downloads),
                onAction = onBack,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun HttpDetails(
    state: FluxUiState,
    vm: FluxViewModel,
    item: UiDownload,
    onOpenFile: (UiDownload) -> Unit,
    onBack: () -> Unit,
    isHls: Boolean = false,
    isDash: Boolean = false
) {
    val isSegment = isHls || isDash
    // Mapa de segmentos vivo enquanto baixa: carregar uma vez só
    // congelava o mapa no instante em que a tela abriu. HLS não tem
    // mapa de chunks: o resumo de segmentos abaixo é a verdade dele.
    LaunchedEffect(item.id, item.status) {
        if (isSegment) return@LaunchedEffect
        vm.loadChunkMap(item.id)
        while (item.isActive) {
            kotlinx.coroutines.delay(1_000)
            vm.loadChunkMap(item.id)
        }
    }

    var showUpdate by remember { mutableStateOf(false) }
    var showRetryCompleted by remember { mutableStateOf(false) }
    var showAutomation by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    val itemKey = when {
        isDash -> dashItemKey(item.id)
        isHls -> hlsItemKey(item.id)
        else -> httpItemKey(item.id)
    }
    val automationBlock = state.automationBlocks[itemKey]
        ?.takeIf { item.status == "PAUSED" }
    var deleteFile by remember { mutableStateOf(false) }

    UnifiedDetailLayout(
        item = when {
            isDash -> item.toUnifiedDash()
            isHls -> item.toUnifiedHls()
            else -> item.toUnified()
        }.copy(automationBlock = automationBlock),
        segments = item.segmentsTotal,
        errorText = item.error?.let { humanizeCodedError(item.errorCode, it) },
        infoText = item.message?.let { humanizeEngineText(it) },
        headerExtra = {
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (isSegment) {
                    stringResource(
                        R.string.segments_summary,
                        item.segmentsDone, item.segmentsTotal
                    )
                } else {
                    stringResource(
                        R.string.current_connections,
                        item.connectionsActive, item.connections
                    )
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
            automationBlock?.let { block ->
                Spacer(Modifier.height(10.dp))
                NoticeBanner(
                    automationBlockDescription(block, state.settings),
                    NoticeKind.INFO
                )
            }
            if (!isSegment && isExpiredLinkError(item.status, item.error)) {
                Spacer(Modifier.height(10.dp))
                NoticeBanner(
                    stringResource(R.string.link_expired_action),
                    NoticeKind.ERROR
                )
            }
        },
        sections = {
            SectionCard(title = stringResource(R.string.connection_map)) {
                SpeedLineGraph(
                    state.histories[
                        when {
                            isDash -> dashItemKey(item.id)
                            isHls -> hlsItemKey(item.id)
                            else -> httpItemKey(item.id)
                        }
                    ].orEmpty(),
                    Modifier.padding(bottom = 8.dp)
                )
                // Só o mapa DESTE download (troca de tela não mostra o anterior).
                val chunks = if (state.chunksOwnerId == item.id) {
                    state.chunks
                } else {
                    emptyList()
                }
                if (chunks.isEmpty()) {
                    Text(
                        text = if (item.segmentsTotal > 0) {
                            stringResource(
                                R.string.segments_summary,
                                item.segmentsDone, item.segmentsTotal
                            )
                        } else {
                            "—"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = stringResource(
                            R.string.segments_summary,
                            item.segmentsDone, item.segmentsTotal
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    var showAllChunks by remember(item.id) { mutableStateOf(false) }
                    val visibleChunks = if (showAllChunks) chunks else chunks.take(12)
                    for (chunk in visibleChunks) {
                        val len = (chunk.endBytes - chunk.startBytes + 1).coerceAtLeast(1)
                        val pct = (chunk.doneBytes * 100 / len).toInt().coerceIn(0, 100)
                        Column(Modifier.padding(vertical = 4.dp)) {
                            Row(Modifier.fillMaxWidth()) {
                                Text(
                                    stringResource(R.string.segment_label, chunk.idx + 1),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "${formatBytes(chunk.doneBytes)} / ${formatBytes(len)} • $pct%",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            // Reusa a barra segmentada com um download fictício de 1 segmento.
                            SegmentedProgress(
                                download = item.copy(
                                    downloadedBytes = chunk.doneBytes,
                                    totalBytes = len,
                                    segmentsTotal = 1
                                ),
                                height = 6.dp
                            )
                        }
                    }
                    if (chunks.size > 12) {
                        TextButton(onClick = { showAllChunks = !showAllChunks }) {
                            Icon(
                                if (showAllChunks) {
                                    Icons.Filled.ExpandLess
                                } else {
                                    Icons.Filled.ExpandMore
                                },
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (showAllChunks) {
                                    stringResource(R.string.show_fewer_segments)
                                } else {
                                    stringResource(R.string.show_all_segments, chunks.size)
                                }
                            )
                        }
                    }
                }
            }

            SectionCard(title = stringResource(R.string.details)) {
                InfoRow(stringResource(R.string.url), item.url)
                InfoRow(
                    stringResource(R.string.folder),
                    folderDisplayName(item.outputUri, item.outputPath)
                )
                if (isSegment) {
                    // Formato/qualidade/duração vão no log abaixo;
                    // ETag/SHA/prioridade são do motor HTTP e não
                    // fingimos que existem aqui.
                    InfoRow(
                        stringResource(R.string.segments_summary_label),
                        stringResource(
                            R.string.segments_summary,
                            item.segmentsDone, item.segmentsTotal
                        )
                    )
                } else {
                    InfoRow(
                        stringResource(R.string.connections),
                        "${item.connections} (${if (item.supportsRanges) stringResource(R.string.ranges_yes) else stringResource(R.string.ranges_no)})"
                    )
                    InfoRow("ETag", item.etag ?: "—")
                    InfoRow("Last-Modified", item.lastModified ?: "—")
                    InfoRow("SHA-256", item.actualSha256 ?: item.expectedSha256 ?: "—")
                    InfoRow(
                        stringResource(R.string.priority),
                        when (item.priority) {
                            1 -> stringResource(R.string.priority_high)
                            -1 -> stringResource(R.string.priority_low)
                            else -> stringResource(R.string.priority_normal)
                        }
                    )
                }
                if (!isSegment && item.scheduledAtMs > 0) {
                    InfoRow(
                        stringResource(R.string.schedule),
                        java.text.DateFormat.getDateTimeInstance().format(item.scheduledAtMs)
                    )
                }
            }

            val headers = remember(item.headersJson) {
                parseHeaders(item.headersJson).map { (name, value) ->
                    val masked = maskSensitiveHeaders(mapOf(name to value))[name] ?: value
                    name to masked
                }
            }
            if (headers.isNotEmpty()) {
                SectionCard(title = stringResource(R.string.headers)) {
                    headers.forEach { (name, value) ->
                        InfoRow(name, value)
                    }
                }
            }

            SectionCard(title = stringResource(R.string.error_log)) {
                androidx.compose.material3.Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(
                            text = if (item.logText.isBlank()) {
                                stringResource(R.string.no_log)
                            } else {
                                formatLogText(item.logText)
                            },
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp)
                        )
                    }
                }
            }
        },
        actions = {
            // Ações com hierarquia: uma primária, secundárias tonais, excluir
            // em cor de erro (nada de sopa de botões com o mesmo peso).
            if (automationBlock != null) {
                Button(
                    onClick = { vm.downloadNow(itemKey) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.automation_download_now))
                }
            }
            when (item.status) {
                "DOWNLOADING", "VERIFYING", "QUEUED", "SCHEDULED" -> {
                    Button(onClick = { vm.pause(item.id) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Icon(Icons.Filled.Pause, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.pause))
                    }
                }
                "PAUSED", "FAILED", "CANCELLED" -> {
                    Button(onClick = { vm.resume(item.id) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.resume))
                    }
                }
                "COMPLETED" -> {
                    Button(onClick = { onOpenFile(item) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Icon(Icons.Filled.OpenInNew, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.open_file))
                    }
                }
                else -> Unit
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // HLS/DASH sem atualizar link: qualidade/segmentos
                // nascem do manifesto; baixar de novo é pela página.
                if (!isSegment) FilledTonalButton(
                    onClick = { showUpdate = true },
                    // Concluído: atualizar o link reenfileirava e baixava
                    // de novo por cima do arquivo pronto.
                    enabled = item.status != "COMPLETED",
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    Icon(
                        Icons.Filled.Link,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.update_link), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilledTonalButton(
                    onClick = {
                        // Concluído: baixar de novo por cima do arquivo
                        // pronto exige confirmação explícita.
                        if (item.status == "COMPLETED") {
                            showRetryCompleted = true
                        } else {
                            vm.retry(item.id)
                        }
                    },
                    // Segmento (HLS/DASH) concluído não tem retry
                    // forçado: baixar de novo é pela página.
                    enabled = item.status in
                        setOf("PAUSED", "FAILED", "CANCELLED") ||
                        (item.status == "COMPLETED" && !isSegment),
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.retry), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (item.status != "COMPLETED") {
                FilledTonalButton(
                    onClick = { showAutomation = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Icon(
                        Icons.Filled.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.automation_per_download))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.status != "COMPLETED" && item.status != "CANCELLED") {
                    OutlinedButton(onClick = { vm.cancel(item.id) }, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                        Icon(
                            Icons.Filled.Cancel,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.cancel), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedButton(
                    onClick = { showDelete = true },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.delete), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        dialogs = {
        // Se concluiu com o diálogo aberto, não confirma por cima do
        // arquivo pronto (o botão já desabilita em COMPLETED).
        if (showRetryCompleted) {
            AlertDialog(
                onDismissRequest = { showRetryCompleted = false },
                title = { Text(stringResource(R.string.retry_completed_title)) },
                text = { Text(stringResource(R.string.retry_completed_text)) },
                confirmButton = {
                    TextButton(onClick = {
                        showRetryCompleted = false
                        vm.retry(item.id)
                    }) { Text(stringResource(R.string.retry)) }
                },
                dismissButton = {
                    TextButton(onClick = { showRetryCompleted = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
        if (showUpdate && !isSegment && item.status != "COMPLETED") {
            UpdateLinkDialog(
                item = item,
                vm = vm,
                onDismiss = { showUpdate = false }
            )
        }

        if (showAutomation) {
            AutomationModeDialog(
                itemKey = itemKey,
                settings = state.settings,
                onSelect = { mode ->
                    vm.setAutomationMode(itemKey, mode)
                    showAutomation = false
                },
                onDismiss = { showAutomation = false }
            )
        }
        if (showDelete) {
            AlertDialog(
                onDismissRequest = { showDelete = false },
                title = { Text(stringResource(R.string.delete), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                text = {
                    Column {
                        Text(item.fileName, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        // DASH em dois arquivos: o áudio ao lado
                        // também sai com "excluir arquivo" — nomeia.
                        item.secondaryFileName?.let { secondary ->
                            Spacer(Modifier.height(4.dp))
                            Text(
                                stringResource(
                                    R.string.delete_secondary_file_note,
                                    secondary
                                ),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        DeleteFileCheckboxRow(deleteFile) { deleteFile = it }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            vm.delete(item.id, deleteFile)
                            showDelete = false
                            // Item some da lista ao excluir: volta pra Home
                            // em vez de cair na tela vazia de não encontrado.
                            onBack()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) { Text(stringResource(R.string.delete), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                },
                dismissButton = {
                    TextButton(onClick = { showDelete = false }) {
                        Text(stringResource(R.string.cancel), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            )
        }
        }
    )
}

@Composable
private fun TorrentDetails(
    state: FluxUiState,
    vm: FluxViewModel,
    torrent: TorrentSnapshot,
    onBack: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val torrentKey = "${torrent.id}:${torrent.infoHash.lowercase()}"
    var showDelete by remember(torrentKey) { mutableStateOf(false) }
    var showAutomation by remember(torrentKey) { mutableStateOf(false) }
    val automationBlock = state.automationBlocks[
        torrentItemKey(torrent.id)
    ]?.takeIf { torrent.status == "PAUSED" }
    var deleteFiles by remember(torrentKey) { mutableStateOf(false) }
    val seedEnabledMsg = stringResource(R.string.torrent_seed_enabled_feedback)
    val deletedMsg = stringResource(R.string.torrent_deleted)
    // Derivados O(n) (projeção unificada e restante do escopo
    // selecionado) fora da main thread a cada poll. A semente
    // do primeiro frame é O(1) (agregados do snapshot, escopo
    // total, rótulo correspondente) — semear com a projeção
    // completa varria todos os arquivos na main. searchText
    // de caminhos não é reconstruído aqui: é da lista/busca,
    // não do detalhe.
    var derived by remember(torrentKey) {
        // Referencial: publicar derivado do poll não compara
        // equals da projeção na main.
        mutableStateOf(
            torrent.toUnifiedAggregate(firstSeenMs = 0L) to
                torrent.torrentRemainingAggregate(),
            referentialEqualityPolicy()
        )
    }
    // Chave por identidade/versão (O(1)): o snapshot como
    // chave compararia arquivos/trackers com equals O(n) na
    // main a cada recomposição do poll.
    val torrentVersion = remember(torrentKey) { IdentityVersion() }
    val torrentEffectKey = torrentVersion.versionFor(torrent)
    LaunchedEffect(torrentEffectKey) {
        val snapshot = torrent
        derived = withContext(Dispatchers.Default) {
            snapshot.toUnified(
                firstSeenMs = 0L,
                includeFilePathsInSearch = false
            ) to snapshot.torrentRemaining()
        }
    }
    val unified = derived.first
    val remaining = derived.second

    val torrentWait = state.torrentWaits[torrentItemKey(torrent.id)]
    UnifiedDetailLayout(
        item = unified.copy(
            automationBlock = automationBlock,
            torrentWait = torrentWait
        ),
        infoText = torrentWait?.let {
            torrentWaitDescription(it, state.settings)
        },
        segments = 0,
        errorText = torrent.error?.let { humanizeTorrentErrorText(it) },
        sections = {
            SectionCard(title = stringResource(R.string.torrent_status_section)) {
                SpeedLineGraph(
                    state.histories[torrentItemKey(torrent.id)].orEmpty(),
                    Modifier.padding(bottom = 8.dp)
                )
                if (torrent.status == "SEEDING") {
                    // Semeando, o gráfico plota o upload — declarado.
                    Text(
                        stringResource(R.string.torrent_graph_upload_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
                InfoRow(
                    // Rótulo segue o escopo real do número:
                    // fallback/semente é total, nunca
                    // "(selecionados)" mentindo.
                    stringResource(
                        if (remaining.selectedScope) {
                            R.string.torrent_downloaded_selected
                        } else {
                            R.string.torrent_downloaded_total
                        }
                    ),
                    formatBytes(unified.doneBytes) + " / " +
                        formatBytes(unified.totalBytes)
                )
                InfoRow(
                    stringResource(R.string.torrent_total_all),
                    formatBytes(torrent.totalBytes)
                )
                InfoRow(
                    stringResource(
                        if (remaining.selectedScope) {
                            R.string.torrent_remaining_label
                        } else {
                            R.string.torrent_remaining_total_label
                        }
                    ),
                    formatBytes(remaining.bytes)
                )
                InfoRow(
                    stringResource(R.string.torrent_eta_label),
                    // ETA único: o da projeção (mesmo do card e
                    // do cabeçalho), escopo selecionado.
                    unified.etaSeconds.takeIf { it >= 0 }
                        ?.let { formatDuration(it) } ?: "—"
                )
                InfoRow(
                    stringResource(R.string.torrent_down_speed_label),
                    formatSpeed(torrent.downloadBps)
                )
                InfoRow(
                    stringResource(R.string.torrent_up_speed_label),
                    formatSpeed(torrent.uploadBps)
                )
                InfoRow(
                    stringResource(R.string.torrent_uploaded_label),
                    formatBytes(torrent.uploadedBytes)
                )
                if (torrent.fetchedBytes >= 0) {
                    InfoRow(
                        stringResource(R.string.torrent_fetched_label),
                        formatBytes(torrent.fetchedBytes)
                    )
                }
                InfoRow(
                    stringResource(R.string.torrent_ratio_label),
                    torrent.ratio()?.let { ratio ->
                        String.format(
                            androidx.compose.ui.platform.LocalConfiguration
                                .current.locales[0],
                            "%.2f", ratio
                        )
                    } ?: "—"
                )
                if (torrent.activeSeconds >= 0) {
                    InfoRow(
                        stringResource(R.string.torrent_active_time_label),
                        formatDuration(torrent.activeSeconds)
                    )
                    InfoRow(
                        stringResource(R.string.torrent_seeding_time_label),
                        formatDuration(torrent.seedingSeconds)
                    )
                }
                InfoRow(
                    stringResource(R.string.torrent_seed_setting),
                    stringResource(
                        if (state.settings.torrentSeed) {
                            R.string.torrent_seed_value_on
                        } else {
                            R.string.torrent_seed_value_off
                        }
                    )
                )
                InfoRow(
                    stringResource(R.string.torrent_seed_cap_label),
                    when {
                        // 0 = sem teto, declarado por parte: nunca
                        // "razão 0" fingindo teto zerado.
                        state.settings.torrentSeedRatioCapX100 <= 0 &&
                            state.settings.torrentSeedTimeCapMinutes <= 0 ->
                            stringResource(
                                R.string.torrent_seed_cap_none
                            )
                        state.settings.torrentSeedTimeCapMinutes <= 0 ->
                            stringResource(
                                R.string.torrent_seed_cap_ratio_only,
                                com.deividpapps.fluxdl.data
                                    .formatSeedRatioCapX100(
                                        state.settings
                                            .torrentSeedRatioCapX100
                                    )
                            )
                        state.settings.torrentSeedRatioCapX100 <= 0 ->
                            stringResource(
                                R.string.torrent_seed_cap_time_only,
                                state.settings.torrentSeedTimeCapMinutes
                            )
                        else -> stringResource(
                            R.string.torrent_seed_cap_value,
                            com.deividpapps.fluxdl.data
                                .formatSeedRatioCapX100(
                                    state.settings.torrentSeedRatioCapX100
                                ),
                            state.settings.torrentSeedTimeCapMinutes
                        )
                    }
                )
                if (state.settings.torrentMaxActiveDownloads > 0) {
                    InfoRow(
                        stringResource(R.string.torrent_queue_label),
                        stringResource(
                            R.string.torrent_queue_value,
                            state.settings.torrentMaxActiveDownloads
                        )
                    )
                }
            }

            SectionCard(
                title = stringResource(R.string.torrent_files) +
                    " (${torrent.files.size})"
            ) {
                TorrentFilesSection(torrent, vm, onFeedback)
            }

            SectionCard(
                title = stringResource(R.string.torrent_trackers_section)
            ) {
                InfoRow(
                    stringResource(R.string.torrent_dht_label),
                    stringResource(
                        when (torrent.privateTorrent) {
                            1 -> R.string.torrent_dht_private
                            0 -> R.string.torrent_dht_on
                            else -> R.string.torrent_discovery_unknown
                        }
                    )
                )
                InfoRow(
                    stringResource(R.string.torrent_pex_label),
                    stringResource(
                        when (torrent.privateTorrent) {
                            1 -> R.string.torrent_pex_private
                            0 -> R.string.torrent_pex_on
                            else -> R.string.torrent_discovery_unknown
                        }
                    )
                )
                InfoRow(
                    stringResource(R.string.torrent_lsd_label),
                    stringResource(R.string.torrent_lsd_off)
                )
                if (torrent.privateTorrent == 1) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(
                            R.string.torrent_private_warning
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(6.dp))
                // null = desconhecido; vazio só é "nenhum" com
                // hidden = 0. hidden > 0 = declarado não
                // exibível (IDN/teto de 64); hidden = -2 =
                // lista pode estar incompleta (legado/corte).
                // Private NÃO desliga DHT/PEX nesta biblioteca:
                // as variantes privadas são o aviso disso.
                val trackersMessage = torrentTrackersMessage(
                    torrent.trackers, torrent.privateTorrent,
                    torrent.trackersHidden
                )
                if (trackersMessage == TorrentTrackersMessage.LIST) {
                    torrent.trackers.orEmpty().forEach { tracker ->
                        InfoRow(
                            stringResource(R.string.torrent_tracker_label),
                            tracker
                        )
                    }
                    if (torrent.trackersHidden > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            pluralStringResource(
                                R.plurals.torrent_trackers_hidden,
                                torrent.trackersHidden,
                                torrent.trackersHidden
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme
                                .colorScheme.onSurfaceVariant
                        )
                    } else if (torrent.trackersHidden == -2) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(
                                R.string.torrent_trackers_incomplete
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme
                                .colorScheme.onSurfaceVariant
                        )
                    }
                } else if (
                    trackersMessage ==
                    TorrentTrackersMessage.HIDDEN_ONLY
                ) {
                    Text(
                        pluralStringResource(
                            R.plurals.torrent_trackers_hidden,
                            torrent.trackersHidden,
                            torrent.trackersHidden
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        stringResource(
                            when (trackersMessage) {
                                TorrentTrackersMessage.UNKNOWN_PRIVATE ->
                                    R.string.torrent_trackers_unknown_private
                                TorrentTrackersMessage.UNKNOWN_PUBLIC ->
                                    R.string.torrent_trackers_unknown_public
                                TorrentTrackersMessage.NONE_PRIVATE ->
                                    R.string.torrent_trackers_none_private
                                TorrentTrackersMessage.NONE_PUBLIC ->
                                    R.string.torrent_trackers_none_public
                                TorrentTrackersMessage.NONE_NEUTRAL ->
                                    R.string.torrent_trackers_none
                                else -> R.string.torrent_trackers_unknown
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.torrent_tracker_state_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            SectionCard(title = stringResource(R.string.torrent_peers_section)) {
                // Sem stats.live (fetchedBytes < 0) é
                // desconhecido — inclusive INITIALIZING, que
                // mostrava zero inventado.
                val peersKnown = torrentPeersKnown(torrent.fetchedBytes)
                InfoRow(
                    stringResource(R.string.torrent_peers_label),
                    if (peersKnown) {
                        stringResource(
                            R.string.torrent_peers_detail_full,
                            torrent.peersLive, torrent.peersConnecting,
                            torrent.peersQueued, torrent.peersDead,
                            torrent.peersSeen
                        )
                    } else {
                        "—"
                    }
                )
                if (!peersKnown) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.torrent_peers_paused_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.torrent_seeders_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(
                        R.string.torrent_peers_individual_unknown
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            SectionCard(title = stringResource(R.string.torrent_pieces_section)) {
                if (torrent.totalPieces > 0) {
                    InfoRow(
                        stringResource(R.string.torrent_pieces_label),
                        if (torrent.checkedPieces >= 0) {
                            stringResource(
                                R.string.torrent_pieces_value,
                                torrent.checkedPieces, torrent.totalPieces
                            )
                        } else {
                            stringResource(
                                R.string.torrent_pieces_partial_unknown,
                                torrent.totalPieces
                            )
                        }
                    )
                    InfoRow(
                        stringResource(R.string.torrent_piece_size_label),
                        formatBytes(torrent.pieceLengthBytes)
                    )
                    val cells = 50
                    val filled = pieceCellsFilled(
                        torrent.checkedPieces, torrent.totalPieces, cells
                    )
                    if (filled >= 0) {
                        Spacer(Modifier.height(8.dp))
                        val piecesDesc = stringResource(
                            R.string.torrent_pieces_graph_desc,
                            piecePercent(
                                torrent.checkedPieces, torrent.totalPieces
                            ).coerceAtLeast(0)
                        )
                        Row(
                            Modifier.fillMaxWidth().semantics {
                                contentDescription = piecesDesc
                            },
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            repeat(cells) { index ->
                                // Mesma regra da barra de arquivo:
                                // célula vazia é contorno sólido
                                // onSurfaceVariant (trilho >= 4,5:1
                                // sobre o cartão) com interior do
                                // cartão, contra o qual o primary
                                // também passa de 4,5:1.
                                if (index < filled) {
                                    androidx.compose.material3.Surface(
                                        color = MaterialTheme
                                            .colorScheme.primary,
                                        shape = MaterialTheme.shapes
                                            .extraSmall,
                                        modifier = Modifier.weight(1f)
                                            .height(14.dp)
                                    ) {}
                                } else {
                                    Box(
                                        Modifier.weight(1f).height(14.dp)
                                            .border(
                                                BorderStroke(
                                                    1.dp,
                                                    MaterialTheme.colorScheme
                                                        .onSurfaceVariant
                                                ),
                                                MaterialTheme.shapes
                                                    .extraSmall
                                            )
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.torrent_pieces_unknown),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.torrent_pieces_map_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        stringResource(R.string.torrent_pieces_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            SectionCard(title = stringResource(R.string.details)) {
                InfoRow(
                    stringResource(R.string.torrent_infohash_label),
                    torrent.infoHash
                )
                InfoRow(
                    stringResource(R.string.folder),
                    torrent.outputFolder
                )
            }

            TorrentIpWarning()
        },
        actions = {
            if (automationBlock != null) {
                NoticeBanner(
                    automationBlockDescription(
                        automationBlock, state.settings
                    ),
                    NoticeKind.INFO
                )
                Button(
                    onClick = {
                        vm.downloadNow(torrentItemKey(torrent.id))
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.automation_download_now))
                }
            }
            // Mesma hierarquia de ações do detalhe HTTP.
            when (torrent.status) {
                "LIVE", "INITIALIZING", "SEEDING" -> {
                    Button(
                        onClick = { vm.pauseTorrent(torrent.id) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    ) {
                        Icon(Icons.Filled.Pause, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                if (torrent.status == "SEEDING") {
                                    R.string.torrent_seed_stop
                                } else {
                                    R.string.pause
                                }
                            )
                        )
                    }
                }
                else -> {
                    Button(
                        onClick = { vm.resumeTorrent(torrent.id, seedEnabledMsg) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    ) {
                        Icon(
                            when (torrent.status) {
                                "FINISHED" -> Icons.Filled.Upload
                                // Mesmo rótulo do card em ERROR.
                                "ERROR" -> Icons.Filled.Refresh
                                else -> Icons.Filled.PlayArrow
                            },
                            contentDescription = null
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                when (torrent.status) {
                                    "FINISHED" -> R.string.torrent_seed_start
                                    "ERROR" -> R.string.retry
                                    else -> R.string.resume
                                }
                            )
                        )
                    }
                }
            }
            if (torrent.status != "FINISHED") {
                FilledTonalButton(
                    onClick = { showAutomation = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Icon(
                        Icons.Filled.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.automation_per_download))
                }
            }
            OutlinedButton(
                onClick = { showDelete = true },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.delete))
            }
        },
        dialogs = {
        if (showAutomation) {
            AutomationModeDialog(
                itemKey = torrentItemKey(torrent.id),
                settings = state.settings,
                onSelect = { mode ->
                    vm.setAutomationMode(torrentItemKey(torrent.id), mode)
                    showAutomation = false
                },
                onDismiss = { showAutomation = false }
            )
        }
        if (showDelete) {
            AlertDialog(
                onDismissRequest = { showDelete = false },
                title = { Text(stringResource(R.string.torrent_delete_title)) },
                text = {
                    Column {
                        Text(
                            torrent.name,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.torrent_delete_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        DeleteFileCheckboxRow(deleteFiles) { deleteFiles = it }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            vm.deleteTorrent(torrent.id, deleteFiles, deletedMsg)
                            showDelete = false
                            onBack()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) { Text(stringResource(R.string.delete)) }
                },
                dismissButton = {
                    TextButton(onClick = { showDelete = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
        }
    )
}

/**
 * Anatomia única do detalhe (HTTP e torrent): mesmo cabeçalho,
 * mesmas regras de %/erro/stats do card; só as seções e ações
 * condicionais por tipo mudam. [item] é a projeção UnifiedItem —
 * total/baixado do torrent já caem para o total quando nenhum
 * arquivo está selecionado, igual ao card (nada de 0/0).
 */
@Composable
private fun UnifiedDetailLayout(
    item: UnifiedItem,
    segments: Int,
    errorText: String?,
    infoText: String? = null,
    headerExtra: (@Composable () -> Unit)? = null,
    sections: @Composable ColumnScope.() -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
    dialogs: @Composable () -> Unit = {}
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            border = androidx.compose.foundation.BorderStroke(
                1.dp, MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CategoryBadge(item.category, size = 52.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusChip(item.status, item.automationBlock, item.torrentWait)
                            if (item.kind == ItemKind.TORRENT) {
                                Spacer(Modifier.width(6.dp))
                                TorrentKindChip()
                            }
                            if (item.kind == ItemKind.HLS) {
                                Spacer(Modifier.width(6.dp))
                                HlsKindChip()
                            }
                            if (item.kind == ItemKind.DASH) {
                                Spacer(Modifier.width(6.dp))
                                DashKindChip()
                            }
                        }
                    }
                    // Mesma visibilidade do card: % só com total
                    // conhecido ou concluído (100% em
                    // COMPLETED/FINISHED/SEEDING via UnifiedItem).
                    if (item.totalBytes > 0 || item.isCompleted) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatPercent(item.percent),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = when {
                                item.isFailed ->
                                    MaterialTheme.colorScheme.error
                                item.isCompleted ->
                                    MaterialTheme.colorScheme.secondary
                                else -> MaterialTheme.colorScheme.primary
                            }
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                SegmentedProgress(
                    status = item.status,
                    downloadedBytes = item.doneBytes,
                    totalBytes = item.totalBytes,
                    segments = segments,
                    isActive = item.isActive,
                    height = 12.dp
                )
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth()) {
                    DetailStat(
                        label = stringResource(R.string.downloaded_label),
                        value = if (item.totalBytes > 0) {
                            "${formatBytes(item.doneBytes)} / " +
                                formatBytes(item.totalBytes)
                        } else {
                            formatBytes(item.doneBytes)
                        },
                        modifier = Modifier.weight(1.3f)
                    )
                    DetailStat(
                        label = stringResource(R.string.download_speed_item),
                        value = if (item.downloadBps > 0) {
                            formatSpeed(item.downloadBps)
                        } else {
                            "—"
                        },
                        modifier = Modifier.weight(1f)
                    )
                    DetailStat(
                        label = stringResource(R.string.eta_label),
                        value = if (item.isActive && !item.isCompleted &&
                            item.etaSeconds >= 0
                        ) {
                            formatDuration(item.etaSeconds)
                        } else {
                            "—"
                        },
                        modifier = Modifier.weight(0.8f)
                    )
                }
                headerExtra?.invoke()
                errorText?.let { err ->
                    Spacer(Modifier.height(10.dp))
                    NoticeBanner(err, NoticeKind.ERROR)
                }
                infoText?.let { msg ->
                    Spacer(Modifier.height(8.dp))
                    NoticeBanner(msg, NoticeKind.INFO)
                }
            }
        }
        sections()
        actions()
        Spacer(Modifier.height(24.dp))
    }
    dialogs()
}

@Composable
private fun DetailStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun parseHeaders(json: String): List<Pair<String, String>> {
    return try {
        val obj = JSONObject(json)
        obj.keys().asSequence().sorted().map { key -> key to obj.optString(key) }.toList()
    } catch (_: Exception) {
        // JSON inválido nunca vira texto cru na tela.
        emptyList()
    }
}
