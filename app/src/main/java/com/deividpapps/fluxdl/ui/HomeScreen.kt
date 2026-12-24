package com.deividpapps.fluxdl.ui

import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.FilterListOff
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.humanizeCodedError
import com.deividpapps.fluxdl.data.humanizeEngineText
import com.deividpapps.fluxdl.data.humanizeTorrentErrorText
import com.deividpapps.fluxdl.data.torrentPeersKnown
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.isExpiredLinkError
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.DownloadFilter
import com.deividpapps.fluxdl.data.ItemKind
import com.deividpapps.fluxdl.data.PrimaryAction
import com.deividpapps.fluxdl.data.SortMode
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.UnifiedItem
import com.deividpapps.fluxdl.data.isPinnedKey
import com.deividpapps.fluxdl.data.primaryActionFor
import com.deividpapps.fluxdl.data.secondaryFileNamesForSelection
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatPercent
import com.deividpapps.fluxdl.data.formatDuration
import com.deividpapps.fluxdl.data.formatSpeed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Alvos dos diálogos da lista (excluir item/lote, automação,
 * atualizar link), içados para o FluxApp: cruzar o breakpoint
 * largo/compacto troca a posição da Home na composição (painel
 * ao lado do detalhe x tela cheia) e diálogo aberto não pode
 * morrer nem perder o checkbox marcado. Só chaves/ids — o item
 * exibido é sempre o fresco do estado, nunca snapshot do toque.
 * A renderização mora em [HomeDialogs], fora do ramo do layout.
 */
internal class HomeDialogState {
    var updateLinkId by mutableStateOf<String?>(null)
    var deleteTargetKey by mutableStateOf<String?>(null)
    var deleteFile by mutableStateOf(false)
    var automationTargetKey by mutableStateOf<String?>(null)
    var deleteSelection by mutableStateOf(false)
    var deleteSelectionFiles by mutableStateOf(false)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun HomeScreen(
    state: FluxUiState,
    vm: FluxViewModel,
    onOpenDetails: (String) -> Unit,
    onNewDownload: () -> Unit,
    onOpenFile: (UiDownload) -> Unit,
    // Rolagem preservada ao trocar de destino no drawer e voltar.
    listState: LazyListState = rememberLazyListState(),
    // Layout largo (lista+detalhe): chave do item com o detalhe
    // aberto no painel ao lado, pra marcar o card. Null no
    // compacto/sem seleção — card idêntico ao de sempre.
    detailSelectedKey: String? = null,
    // Diálogos içados (ver HomeDialogState): sobrevivem ao
    // cruzamento de breakpoint; renderizados pelo FluxApp.
    dialogs: HomeDialogState
) {
    // Índices por id derivados uma vez por snapshot (remember),
    // incondicionais: dentro do ramo da lista eles nasciam/morriam
    // com o estado vazio e o card buscava no mapa errado no tick.
    val httpById = remember(state.downloads) {
        state.downloads.associateBy { it.id }
    }
    val segmentById = remember(state.segmentDownloads) {
        state.segmentDownloads.associateBy { it.id }
    }
    val torrentById = remember(state.torrents) {
        state.torrents.associateBy { it.id }
    }
    // Loading único: tela cheia só enquanto nenhum dos motores
    // respondeu; com item na lista, restaurar torrent é uma linha
    // discreta (nunca esconde o que já está baixando).
    if (state.loading && state.downloads.isEmpty() && state.torrents.isEmpty() &&
        state.segmentDownloads.isEmpty()
    ) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            IconTile(icon = Icons.Filled.Download, contentDescription = null, size = 72.dp)
            Spacer(Modifier.height(20.dp))
            Text(
                "FluxDL",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.loading_downloads),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator()
        }
        return
    }

    // StatFs é syscall de IO: fora da main, valor chega sem travar frame.
    val freeSpace by produceState(initialValue = -1L) {
        value = withContext(Dispatchers.IO) {
            try {
                StatFs(Environment.getExternalStorageDirectory().path).availableBytes
            } catch (_: Exception) {
                -1L
            }
        }
    }
    // Derivados vêm prontos do ViewModel (Dispatchers.Default): nada de
    // refazer filtro/contagem/velocidade na composição a cada tick.
    val activeCount = state.activeCount
    val queuedCount = state.queuedCount
    val filterCounts = state.filterCounts
    val totalSpeed = state.totalSpeedBps
    val selectionModeNow by rememberUpdatedState(state.selectionMode)
    val seedEnabledMsg = stringResource(R.string.torrent_seed_enabled_feedback)
    val pauseNothingMsg = stringResource(R.string.selection_pause_nothing)
    val resumeNothingMsg = stringResource(R.string.selection_resume_nothing)
    // Verbos do resumo do lote vêm de strings.xml (a tela passa,
    // o ViewModel nunca monta texto de UI).
    val batchPausedVerb = stringResource(R.string.batch_verb_paused)
    val batchResumedVerb = stringResource(R.string.batch_verb_resumed)
    // Callbacks do pai chegam como lambda nova a cada recomposição:
    // rememberUpdatedState + handler remember sem chaves = handler
    // estável de verdade para o card pular o tick sem mudança.
    val latestOnOpenDetails by rememberUpdatedState(onOpenDetails)
    val latestOnOpenFile by rememberUpdatedState(onOpenFile)
    val latestSeedMsg by rememberUpdatedState(seedEnabledMsg)
    val cardClick = remember(vm) {
        { item: UnifiedItem ->
            if (selectionModeNow) {
                vm.toggleSelect(item.key)
            } else {
                latestOnOpenDetails(item.key)
            }
        }
    }
    val cardDetails = remember { { key: String -> latestOnOpenDetails(key) } }
    val cardOpenFile = remember { { http: UiDownload -> latestOnOpenFile(http) } }
    val cardCancelHttp = remember(vm) { { id: String -> vm.cancel(id) } }
    // Ação primária roteia pelo tipo; o card não sabe de motor.
    val cardPrimary = remember(vm) {
        { item: UnifiedItem, http: UiDownload? ->
            when (item.kind) {
                ItemKind.HTTP -> {
                    val id = item.key.removePrefix("http:")
                    when (primaryActionFor(item)) {
                        PrimaryAction.PAUSE -> vm.pause(id)
                        PrimaryAction.RESUME -> vm.resume(id)
                        PrimaryAction.RETRY -> vm.retry(id)
                        PrimaryAction.OPEN -> http?.let { latestOnOpenFile(it) }
                        PrimaryAction.NONE -> Unit
                    }
                }
                ItemKind.TORRENT -> {
                    val id = item.key.removePrefix("torrent:").toLongOrNull()
                    if (id != null) {
                        when (primaryActionFor(item)) {
                            PrimaryAction.PAUSE -> vm.pauseTorrent(id)
                            PrimaryAction.RESUME, PrimaryAction.RETRY ->
                                vm.resumeTorrent(id, latestSeedMsg)
                            else -> Unit
                        }
                    }
                }
                ItemKind.HLS, ItemKind.DASH -> {
                    // vm.pause/resume/retry roteiam pelo id hls-/dash-.
                    val id = item.key.substringAfter(':')
                    when (primaryActionFor(item)) {
                        PrimaryAction.PAUSE -> vm.pause(id)
                        PrimaryAction.RESUME -> vm.resume(id)
                        PrimaryAction.RETRY -> vm.retry(id)
                        PrimaryAction.OPEN -> http?.let { latestOnOpenFile(it) }
                        PrimaryAction.NONE -> Unit
                    }
                }
            }
            Unit
        }
    }
    val cardPin = remember(vm) { { key: String -> vm.togglePin(key) } }
    val cardSelect = remember(vm) { { key: String -> vm.enterSelection(key) } }
    // Handlers estáveis escrevendo no holder içado: o card
    // inalterado pula a recomposição do tick (lambda nova a cada
    // recomposição da Home impedia o skip) e o alvo do diálogo
    // sobrevive ao cruzamento de breakpoint.
    val cardDelete = remember(dialogs) {
        { item: UnifiedItem ->
            dialogs.deleteFile = false
            dialogs.deleteTargetKey = item.key
        }
    }
    val cardUpdateLink = remember(dialogs) {
        { item: UiDownload -> dialogs.updateLinkId = item.id }
    }
    val cardAutomation = remember(dialogs) {
        { key: String -> dialogs.automationTargetKey = key }
    }
    val cardDownloadNow = remember(vm) {
        { key: String -> vm.downloadNow(key) }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        // Painel superior: gráfico de velocidade + números.
        Card(
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (activeCount > 0) {
                        LiveDot()
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        text = stringResource(R.string.download_speed_total),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = formatSpeed(totalSpeed),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
                // Ocioso sem histórico: sem gráfico de pontinhos vazio
                // ocupando o card; ele aparece quando há velocidade.
                val showGraph = activeCount > 0 ||
                    state.totalSpeedHistory.any { it > 0 }
                AnimatedVisibility(
                    visible = showGraph,
                    enter = fadeIn(tween(220)) + expandVertically(tween(260)),
                    exit = fadeOut(tween(150)) + shrinkVertically(tween(200))
                ) {
                    Column {
                        Spacer(Modifier.height(8.dp))
                        DotSpeedGraph(state.totalSpeedHistory, height = 92.dp)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth()) {
                    StatCell(
                        label = stringResource(R.string.active_now),
                        value = activeCount.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    StatCell(
                        label = stringResource(R.string.queued),
                        value = queuedCount.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    StatCell(
                        label = stringResource(R.string.free_space),
                        value = formatBytes(freeSpace),
                        modifier = Modifier.weight(1f)
                    )
                }
                if (state.category != null || state.pinnedOnly) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.category != null) {
                            FilterChip(
                                selected = true,
                                onClick = { vm.setCategory(null) },
                                label = { Text(stringResource(categoryLabelRes(state.category))) },
                                trailingIcon = {
                                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.all_categories))
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        if (state.pinnedOnly) {
                            FilterChip(
                                selected = true,
                                onClick = { vm.setPinnedOnly(false) },
                                label = { Text(stringResource(R.string.pinned)) },
                                trailingIcon = {
                                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.all))
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Busca + ordenação.
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = state.query,
                onValueChange = { vm.setQuery(it) },
                placeholder = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null
                    )
                },
                trailingIcon = if (state.query.isNotEmpty()) {
                    {
                        IconButton(onClick = { vm.setQuery("") }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.clear_search)
                            )
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            var sortMenu by remember { mutableStateOf(false) }
            Box {
                FilledTonalIconButton(
                    onClick = { sortMenu = true },
                    modifier = Modifier.size(52.dp)
                ) {
                    Icon(Icons.Filled.Sort, contentDescription = stringResource(R.string.sort))
                }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    SortMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            leadingIcon = if (state.sort == mode) {
                                { Icon(Icons.Filled.Check, contentDescription = null) }
                            } else {
                                null
                            },
                            text = {
                                Text(
                                    stringResource(
                                        when (mode) {
                                            SortMode.RECENT -> R.string.sort_recent
                                            SortMode.NAME -> R.string.sort_name
                                            SortMode.SMALLER -> R.string.sort_size_asc
                                            SortMode.BIGGER -> R.string.sort_size_desc
                                        }
                                    )
                                )
                            },
                            onClick = {
                                vm.setSort(mode)
                                sortMenu = false
                            }
                        )
                    }
                }
            }
        }

        // Filtros.
        Spacer(Modifier.height(8.dp))
        val filterDefs = listOf(
            DownloadFilter.ALL to R.string.all,
            DownloadFilter.DOWNLOADING to R.string.filter_active,
            DownloadFilter.QUEUED to R.string.queued,
            DownloadFilter.COMPLETED to R.string.completed,
            DownloadFilter.FAILED to R.string.with_error,
            DownloadFilter.TORRENT to R.string.torrent_kind
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filterDefs) { (filter, labelRes) ->
                FilterChip(
                    selected = state.filter == filter,
                    onClick = { vm.setFilter(filter) },
                    leadingIcon = if (state.filter == filter) {
                        {
                            Icon(
                                Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    } else {
                        null
                    },
                    label = { Text("${stringResource(labelRes)} (${filterCounts[filter] ?: 0})") },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = state.selectionMode,
            enter = fadeIn(tween(180)) + expandVertically(tween(220)),
            exit = fadeOut(tween(150)) + shrinkVertically(tween(180))
        ) {
            Column {
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                pluralStringResource(
                                    R.plurals.selected_count_plural,
                                    state.selectedIds.size,
                                    state.selectedIds.size
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { vm.exitSelection() }) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.close)
                                )
                            }
                        }
                        // FlowRow: com fonte grande as ações quebram de linha
                        // em vez de estourar a largura.
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    vm.pauseSelected(pauseNothingMsg, batchPausedVerb)
                                }
                            ) {
                                Icon(
                                    Icons.Filled.Pause,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.selection_pause))
                            }
                            TextButton(
                                onClick = {
                                    vm.resumeSelected(resumeNothingMsg, batchResumedVerb)
                                }
                            ) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.resume))
                            }
                            TextButton(
                                onClick = {
                                    dialogs.deleteSelectionFiles = false
                                    dialogs.deleteSelection = true
                                },
                                enabled = state.selectedIds.isNotEmpty(),
                                colors = ButtonDefaults.textButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.delete))
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Erro ao restaurar a sessão torrent: banner honesto na
        // lista única (downloads comuns continuam visíveis).
        state.torrentLoadError?.let { torrentError ->
            NoticeBanner(torrentError, NoticeKind.ERROR)
            Spacer(Modifier.height(8.dp))
        }
        if (state.torrentLoading && state.torrents.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.torrent_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(4.dp))
        }

        val list = state.filteredItems
        val totalItems = state.downloads.size + state.torrents.size +
            state.segmentDownloads.size
        if (totalItems == 0 && !state.loading && !state.torrentLoading) {
            EmptyState(
                icon = Icons.Filled.Download,
                title = stringResource(R.string.empty_title),
                description = stringResource(R.string.empty_desc),
                actionLabel = stringResource(R.string.new_download),
                actionIcon = Icons.Filled.Add,
                onAction = onNewDownload,
                modifier = Modifier.weight(1f)
            )
        } else if (list.isEmpty() && totalItems > 0) {
            EmptyState(
                icon = Icons.Filled.Inbox,
                title = stringResource(R.string.empty_filtered_title),
                description = stringResource(R.string.empty_filtered_desc),
                actionLabel = stringResource(R.string.clear_filters),
                actionIcon = Icons.Filled.FilterListOff,
                onAction = {
                    vm.setFilter(DownloadFilter.ALL)
                    vm.setCategory(null)
                    vm.setPinnedOnly(false)
                    vm.setQuery("")
                },
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(list, key = { it.key }, contentType = { it.kind }) { item ->
                    UnifiedRowCard(
                        modifier = Modifier.animateItem(),
                        item = item,
                        // HLS/DASH reusam a anatomia HTTP do card
                        // (progresso segmentado, abrir, cancelar);
                        // atualizar link é escondido pelo tipo.
                        http = when (item.kind) {
                            ItemKind.HTTP ->
                                httpById[item.key.removePrefix("http:")]
                            ItemKind.HLS, ItemKind.DASH ->
                                segmentById[item.key.substringAfter(':')]
                            ItemKind.TORRENT -> null
                        },
                        torrent = if (item.kind == ItemKind.TORRENT) {
                            torrentById[
                                item.key.removePrefix("torrent:")
                                    .toLongOrNull()
                            ]
                        } else {
                            null
                        },
                        selected = item.key in state.selectedIds,
                        detailSelected = item.key == detailSelectedKey,
                        pinned = isPinnedKey(state.settings.pinnedIds, item.key),
                        selectionMode = state.selectionMode,
                        onClick = cardClick,
                        onLongClick = cardSelect,
                        onPrimary = cardPrimary,
                        onCancelHttp = cardCancelHttp,
                        onDelete = cardDelete,
                        onUpdateLink = cardUpdateLink,
                        onAutomation = cardAutomation,
                        onDownloadNow = cardDownloadNow,
                        settings = state.settings,
                        onTogglePin = cardPin,
                        onOpenFile = cardOpenFile,
                        onDetails = cardDetails
                    )
                }
            }
        }
    }
}

/**
 * Diálogos da lista renderizados pelo FluxApp, fora do ramo
 * largo/compacto: cruzar o breakpoint (girar, dobrar, multi-
 * janela) não fecha diálogo aberto nem perde checkbox/texto —
 * inclusive com o detalhe em tela cheia no compacto, onde a
 * Home nem está composta. Alvo que some da lista pós-loading
 * limpa sozinho (nada de excluir/automatizar fantasma).
 */
@Composable
internal fun HomeDialogs(
    state: FluxUiState,
    vm: FluxViewModel,
    dialogs: HomeDialogState
) {
    val batchDeletedVerb = stringResource(R.string.batch_verb_deleted)
    val torrentDeletedMsg = stringResource(R.string.torrent_deleted)
    LaunchedEffect(
        dialogs.updateLinkId, state.downloads, state.loading
    ) {
        val id = dialogs.updateLinkId
        if (id != null && !state.loading) {
            val fresh = state.downloads.firstOrNull { it.id == id }
            if (fresh == null || fresh.status == "COMPLETED") {
                dialogs.updateLinkId = null
            }
        }
    }
    LaunchedEffect(
        dialogs.deleteTargetKey, dialogs.automationTargetKey,
        state.unifiedItems, state.loading, state.torrentLoading
    ) {
        // Sem diálogo aberto (caso comum a cada tick da lista):
        // nada a limpar e nenhum HashSet de todas as chaves
        // reconstruído à toa. Com alvo, no máximo duas buscas
        // lineares na lista já derivada — mais barato que montar
        // o conjunto inteiro pra responder 1–2 perguntas.
        val deleteKey = dialogs.deleteTargetKey
        val automationKey = dialogs.automationTargetKey
        if ((deleteKey == null && automationKey == null) ||
            state.loading || state.torrentLoading
        ) {
            return@LaunchedEffect
        }
        if (deleteKey != null &&
            state.unifiedItems.none { it.key == deleteKey }
        ) {
            dialogs.deleteTargetKey = null
        }
        if (automationKey != null &&
            state.unifiedItems.none { it.key == automationKey }
        ) {
            dialogs.automationTargetKey = null
        }
    }
    LaunchedEffect(dialogs.deleteSelection, state.selectedIds) {
        if (dialogs.deleteSelection && state.selectedIds.isEmpty()) {
            dialogs.deleteSelection = false
        }
    }
    // Status fresco, não o do toque: se concluiu com o diálogo
    // aberto, ele some em vez de rebaixar o arquivo pronto.
    dialogs.updateLinkId?.let { id ->
        // Item fresco: progresso/ETag do toque podem ter mudado.
        val fresh = state.downloads.firstOrNull { it.id == id }
        if (fresh != null && fresh.status != "COMPLETED") {
            UpdateLinkDialog(
                item = fresh,
                vm = vm,
                onDismiss = { dialogs.updateLinkId = null }
            )
        }
    }
    dialogs.automationTargetKey?.let { key ->
        AutomationModeDialog(
            itemKey = key,
            settings = state.settings,
            onSelect = { mode ->
                vm.setAutomationMode(key, mode)
                dialogs.automationTargetKey = null
            },
            onDismiss = { dialogs.automationTargetKey = null }
        )
    }

    if (dialogs.deleteSelection) {
        // DASH em dois arquivos na seleção: o áudio ao lado sai
        // junto com "excluir arquivo" — a confirmação nomeia cada
        // um (regra: confirmação nomeando o que sai), não só a
        // contagem de downloads.
        val secondaryNames = remember(
            state.unifiedItems, state.selectedIds
        ) {
            secondaryFileNamesForSelection(
                state.unifiedItems, state.selectedIds
            )
        }
        AlertDialog(
            onDismissRequest = { dialogs.deleteSelection = false },
            title = { Text(stringResource(R.string.delete_selected_title)) },
            text = {
                Column {
                    Text(
                        pluralStringResource(
                            R.plurals.delete_selected_plural,
                            state.selectedIds.size,
                            state.selectedIds.size
                        )
                    )
                    if (secondaryNames.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Column(
                            Modifier
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            secondaryNames.forEach { secondary ->
                                Text(
                                    stringResource(
                                        R.string.delete_secondary_file_note,
                                        secondary
                                    ),
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    DeleteFileCheckboxRow(dialogs.deleteSelectionFiles) {
                        dialogs.deleteSelectionFiles = it
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteSelected(
                            dialogs.deleteSelectionFiles, batchDeletedVerb
                        )
                        dialogs.deleteSelection = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { dialogs.deleteSelection = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    dialogs.deleteTargetKey?.let { key ->
        // Item fresco da lista única: nome/arquivo secundário do
        // estado atual, nunca snapshot do toque. Sumiu da lista
        // (pós-loading) o efeito acima limpa o alvo e o diálogo
        // fecha em vez de excluir fantasma.
        val target = state.unifiedItems.firstOrNull { it.key == key }
        if (target != null) {
            AlertDialog(
                onDismissRequest = { dialogs.deleteTargetKey = null },
                title = { Text(stringResource(R.string.delete)) },
                text = {
                    Column {
                        Text(
                            target.name,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (target.kind == ItemKind.TORRENT) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                stringResource(R.string.torrent_delete_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        // DASH em dois arquivos: o áudio ao lado também
                        // sai com "excluir arquivo" — nomeia (idem
                        // detalhe), nunca apaga arquivo sem dizer qual.
                        target.secondaryFileName?.let { secondary ->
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
                        DeleteFileCheckboxRow(dialogs.deleteFile) {
                            dialogs.deleteFile = it
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            when (target.kind) {
                                ItemKind.HTTP -> vm.delete(
                                    target.key.removePrefix("http:"), dialogs.deleteFile
                                )
                                ItemKind.TORRENT ->
                                    target.key.removePrefix("torrent:")
                                        .toLongOrNull()?.let { id ->
                                            vm.deleteTorrent(
                                                id, dialogs.deleteFile, torrentDeletedMsg
                                            )
                                        }
                                ItemKind.HLS, ItemKind.DASH -> vm.delete(
                                    target.key.substringAfter(':'), dialogs.deleteFile
                                )
                            }
                            dialogs.deleteTargetKey = null
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) { Text(stringResource(R.string.delete)) }
                },
                dismissButton = {
                    TextButton(onClick = { dialogs.deleteTargetKey = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Ponto pulsante discreto: há download ativo agora. */
@Composable
private fun LiveDot() {
    val transition = rememberInfiniteTransition(label = "liveDot")
    val alphaState = transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "liveDotAlpha"
    )
    Box(
        Modifier
            .size(10.dp)
            // Alpha lido na fase de desenho: pulso sem recomposição.
            .graphicsLayer { alpha = alphaState.value }
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(MaterialTheme.colorScheme.primary)
    )
}

/**
 * Card único da lista (HTTP e torrent, mesma anatomia): badge de
 * categoria, nome, meta, ação primária por estado, menu, progresso
 * e chip de status. O tipo aparece só como detalhe discreto
 * (chip Torrent + upload/peers na meta) — nunca outra tela.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UnifiedRowCard(
    item: UnifiedItem,
    http: UiDownload?,
    torrent: TorrentSnapshot?,
    selected: Boolean,
    // Detalhe deste item aberto no painel ao lado (layout largo):
    // marca visual de selecionado + semântica selected, distinta
    // da seleção múltipla de lote (selectionMode).
    detailSelected: Boolean = false,
    pinned: Boolean,
    selectionMode: Boolean,
    // Handlers estáveis do pai: lambda nova por card a cada tick
    // impedia o Compose de pular cards que não mudaram.
    onClick: (UnifiedItem) -> Unit,
    onLongClick: (String) -> Unit,
    onPrimary: (UnifiedItem, UiDownload?) -> Unit,
    onCancelHttp: (String) -> Unit,
    onDelete: (UnifiedItem) -> Unit,
    onUpdateLink: (UiDownload) -> Unit,
    onAutomation: (String) -> Unit,
    onDownloadNow: (String) -> Unit,
    settings: AppSettings,
    onTogglePin: (String) -> Unit,
    onOpenFile: (UiDownload) -> Unit,
    onDetails: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var menu by remember(item.key) { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val detailSelectedLabel = stringResource(R.string.detail_selected_item)
    // Destacado = lote selecionado ou detalhe aberto ao lado:
    // fundo primaryContainer nos dois. Texto secundário e
    // percentual viram onPrimaryContainer nesse estado —
    // onSurfaceVariant/primary/secondary/error caíam abaixo de
    // 4,5:1 sobre o container no escuro (teste de contraste).
    val highlighted = selected || detailSelected
    val secondaryTextColor = if (highlighted) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val pinnedLabel = stringResource(R.string.pinned_item)
    val kindLabel = stringResource(
        when (item.kind) {
            ItemKind.TORRENT -> R.string.torrent_kind
            ItemKind.HLS -> R.string.hls_kind
            ItemKind.DASH -> R.string.dash_kind
            ItemKind.HTTP -> R.string.download_kind
        }
    )
    val statusLabel = stringResource(
        item.torrentWait?.let { torrentWaitLabelRes(it) }
            ?: item.automationBlock?.let { automationBlockLabelRes(it) }
            ?: statusResId(item.status)
    )
    val detailsLabel = stringResource(R.string.details)
    val selectLabel = stringResource(R.string.select_item)
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        border = BorderStroke(
            width = if (highlighted) 2.dp else 1.dp,
            color = if (highlighted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .semantics {
                contentDescription = item.name
                // Semântica selected coerente e sem anúncio
                // duplicado: no modo lote ela é a seleção de lote
                // (verdadeiro/falso, como lista selecionável) e o
                // detalhe aberto vai no stateDescription; fora do
                // lote ela marca o detalhe aberto ao lado (só
                // quando verdadeiro: selected=false em todo card
                // faria o TalkBack anunciar "não selecionado" na
                // lista toda) e o stateDescription não repete.
                if (selectionMode) {
                    this.selected = selected
                } else if (detailSelected) {
                    this.selected = true
                }
                stateDescription = listOfNotNull(
                    kindLabel,
                    statusLabel,
                    if (selectionMode && detailSelected) {
                        detailSelectedLabel
                    } else {
                        null
                    },
                    if (pinned) pinnedLabel else null
                ).joinToString(", ")
            }
            .combinedClickable(
                onClick = { onClick(item) },
                onClickLabel = if (selectionMode) {
                    selectLabel
                } else {
                    detailsLabel
                },
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick(item.key)
                },
                onLongClickLabel = selectLabel,
                role = Role.Button
            )
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryBadge(item.category)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (pinned) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Filled.Star,
                                contentDescription = pinnedLabel,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        if (detailSelected) {
                            // Distingue detalhe aberto (olho) de
                            // seleção de lote (check no rodapé do
                            // card): mesmo fundo/borda, sinal
                            // diferente. Só visual — TalkBack já
                            // anuncia pela semântica do card.
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                Icons.Filled.Visibility,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme
                                    .onPrimaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = metaLine(item, torrent),
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                // Ação primária óbvia por estado, em botão tonal de 48dp.
                // Esperando automação: baixar agora (decisão explícita
                // que vira "a qualquer hora" para este item).
                if (item.automationBlock != null) {
                    FilledTonalIconButton(
                        onClick = { onDownloadNow(item.key) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = stringResource(
                                R.string.automation_download_now_desc
                            )
                        )
                    }
                } else when (primaryActionFor(item)) {
                    PrimaryAction.PAUSE -> FilledTonalIconButton(
                        onClick = { onPrimary(item, http) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Filled.Pause,
                            contentDescription = stringResource(
                                if (item.status == "SEEDING") {
                                    R.string.torrent_seed_stop
                                } else {
                                    R.string.pause
                                }
                            )
                        )
                    }
                    PrimaryAction.RESUME -> FilledTonalIconButton(
                        onClick = { onPrimary(item, http) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        // Torrent concluído: mesmo ícone/rótulo do
                        // detalhe (Upload/"Semear"), não Play/"Retomar".
                        val seeding = item.kind == ItemKind.TORRENT &&
                            item.status == "FINISHED"
                        Icon(
                            if (seeding) {
                                Icons.Filled.Upload
                            } else {
                                Icons.Filled.PlayArrow
                            },
                            contentDescription = stringResource(
                                if (seeding) {
                                    R.string.torrent_seed_start
                                } else {
                                    R.string.resume
                                }
                            )
                        )
                    }
                    PrimaryAction.RETRY -> FilledTonalIconButton(
                        onClick = { onPrimary(item, http) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.retry)
                        )
                    }
                    PrimaryAction.OPEN -> FilledTonalIconButton(
                        onClick = { onPrimary(item, http) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.open_file)
                        )
                    }
                    PrimaryAction.NONE -> Unit
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.more_options)
                        )
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.details)) },
                            leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                            onClick = { menu = false; onDetails(item.key) }
                        )
                        if (http != null && item.status == "COMPLETED") {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.open_file)) },
                                leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                                onClick = { menu = false; onOpenFile(http) }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(if (pinned) stringResource(R.string.unpin) else stringResource(R.string.pin)) },
                            leadingIcon = {
                                Icon(
                                    if (pinned) Icons.Filled.Star else Icons.Filled.StarBorder,
                                    null
                                )
                            },
                            onClick = { menu = false; onTogglePin(item.key) }
                        )
                        if (!item.isCompleted) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            R.string
                                                .automation_per_download
                                        )
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Filled.Schedule, null)
                                },
                                onClick = {
                                    menu = false
                                    onAutomation(item.key)
                                }
                            )
                        }
                        // Só HTTP: atualizar link. Concluído não mostra
                        // (reenfileirava por cima do arquivo pronto) e
                        // HLS não tem atualizar link (qualidade e
                        // segmentos nascem da playlist). Cancelar vale
                        // HTTP e HLS (vm.cancel roteia pelo id).
                        if (http != null && item.kind == ItemKind.HTTP &&
                            item.status != "COMPLETED"
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.update_link)) },
                                leadingIcon = { Icon(Icons.Filled.Link, null) },
                                onClick = { menu = false; onUpdateLink(http) }
                            )
                        }
                        if (http != null && item.status != "COMPLETED" &&
                            item.status != "CANCELLED"
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.cancel)) },
                                leadingIcon = { Icon(Icons.Filled.Close, null) },
                                onClick = {
                                    menu = false
                                    onCancelHttp(http.id)
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(R.string.delete),
                                    color = MaterialTheme.colorScheme.error
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Delete, null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = { menu = false; onDelete(item) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (http != null) {
                SegmentedProgress(http, highlighted = highlighted)
            } else {
                SegmentedProgress(
                    status = item.status,
                    downloadedBytes = item.doneBytes,
                    totalBytes = item.totalBytes,
                    segments = 0,
                    isActive = item.isActive,
                    highlighted = highlighted
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Destacado: chips ganham contorno (fundo deles
                // sumia contra o primaryContainer no claro).
                StatusChip(
                    item.status, item.automationBlock, item.torrentWait,
                    highlighted = highlighted
                )
                if (item.kind == ItemKind.TORRENT) {
                    Spacer(Modifier.width(6.dp))
                    TorrentKindChip(highlighted = highlighted)
                }
                if (item.kind == ItemKind.HLS) {
                    Spacer(Modifier.width(6.dp))
                    HlsKindChip(highlighted = highlighted)
                }
                if (item.kind == ItemKind.DASH) {
                    Spacer(Modifier.width(6.dp))
                    DashKindChip(highlighted = highlighted)
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = progressText(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (item.totalBytes > 0 || item.isCompleted) {
                    Text(
                        text = formatPercent(item.percent),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        // Destacado: onPrimaryContainer (status
                        // continua no chip; cor do % não é o
                        // único sinal e as cores de status não
                        // passavam 4,5:1 sobre o container).
                        color = when {
                            highlighted -> MaterialTheme.colorScheme
                                .onPrimaryContainer
                            item.isFailed -> MaterialTheme.colorScheme.error
                            item.isCompleted ->
                                MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.primary
                        }
                    )
                }
                if (selectionMode) {
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = if (selected) {
                            Icons.Filled.CheckCircle
                        } else {
                            Icons.Filled.RadioButtonUnchecked
                        },
                        // Sem descrição própria: a semântica
                        // selected do card já anuncia o lote
                        // (não duplicar no TalkBack).
                        contentDescription = null,
                        tint = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            val msg = item.error
            if (!msg.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                NoticeBanner(
                    // Mesmo texto humanizado do detalhe, nos dois tipos.
                    text = if (item.kind == ItemKind.TORRENT) {
                        humanizeTorrentErrorText(msg)
                    } else {
                        humanizeCodedError(item.errorCode, msg)
                    },
                    kind = if (item.isFailed) NoticeKind.ERROR else NoticeKind.INFO
                )
            }
            // Espera de torrent (fila/teto) é quem segura agora:
            // descrição dela vence a da automação no card.
            val torrentWait = item.torrentWait
            if (torrentWait != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = torrentWaitDescription(torrentWait, settings),
                    style = MaterialTheme.typography.bodySmall,
                    color = secondaryTextColor
                )
            } else {
                item.automationBlock?.let { block ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = automationBlockDescription(block, settings),
                        style = MaterialTheme.typography.bodySmall,
                        color = secondaryTextColor
                    )
                }
            }
            // Link expirado (403/410/assinatura): ação guiada direto
            // no card, sem caçar no menu. Só HTTP.
            if (http != null && item.kind == ItemKind.HTTP &&
                isExpiredLinkError(item.status, item.error)
            ) {
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = { onUpdateLink(http) },
                    colors = if (highlighted) {
                        ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme
                                .onPrimaryContainer
                        )
                    } else {
                        ButtonDefaults.textButtonColors()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        Icons.Filled.Link,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.link_expired_action))
                }
            }
        }
    }
}

@Composable
private fun metaLine(item: UnifiedItem, torrent: TorrentSnapshot?): String {
    val sizePart = if (item.totalBytes > 0) {
        "${formatBytes(item.doneBytes)} / ${formatBytes(item.totalBytes)}"
    } else {
        formatBytes(item.doneBytes)
    }
    val speedPart = if (item.isActive && item.downloadBps > 0) {
        formatSpeed(item.downloadBps)
    } else {
        ""
    }
    val uploadPart = if (torrent != null && torrent.uploadBps > 0) {
        "↑ " + formatSpeed(torrent.uploadBps)
    } else {
        ""
    }
    // Sem stats.live (INITIALIZING, fetchedBytes < 0) peers é
    // desconhecido: "peers: —", nunca zero inventado no card.
    val peersPart = if (torrent != null && item.isActive) {
        if (torrentPeersKnown(torrent.fetchedBytes)) {
            stringResource(
                R.string.torrent_peers_detail,
                torrent.peersLive, torrent.peersConnecting
            )
        } else {
            stringResource(R.string.torrent_peers_unknown_short)
        }
    } else {
        ""
    }
    val etaPart = if (item.isActive && item.etaSeconds > 0 &&
        !item.isCompleted
    ) {
        stringResource(R.string.eta_remaining, formatDuration(item.etaSeconds))
    } else {
        ""
    }
    return listOf(sizePart, speedPart, uploadPart, peersPart, etaPart)
        .filter { it.isNotBlank() }.joinToString(" • ")
}

@Composable
private fun progressText(item: UnifiedItem): String {
    return when {
        item.isActive && !item.isCompleted -> if (item.totalBytes > 0) {
            "${formatBytes(item.doneBytes)} / ${formatBytes(item.totalBytes)}"
        } else {
            formatBytes(item.doneBytes)
        }
        item.isCompleted -> formatBytes(
            if (item.totalBytes > 0) item.totalBytes else item.doneBytes
        )
        // Chip já anuncia o status; aqui vai o tamanho baixado, sem repetir.
        else -> formatBytes(item.doneBytes)
    }
}
