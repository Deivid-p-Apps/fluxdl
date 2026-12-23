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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.containsRedactedMarker
import com.deividpapps.fluxdl.data.humanizeEngineText
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.DownloadFilter
import com.deividpapps.fluxdl.data.SortMode
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatPercent
import com.deividpapps.fluxdl.data.formatDuration
import com.deividpapps.fluxdl.data.formatSpeed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: FluxUiState,
    vm: FluxViewModel,
    onOpenDetails: (String) -> Unit,
    onNewDownload: () -> Unit,
    onOpenFile: (UiDownload) -> Unit
) {
    if (state.loading) {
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
    val cardClick = remember(vm, onOpenDetails) {
        { item: UiDownload ->
            if (selectionModeNow) vm.toggleSelect(item.id) else onOpenDetails(item.id)
        }
    }
    val cardPause = remember(vm) { { id: String -> vm.pause(id) } }
    val cardResume = remember(vm) { { id: String -> vm.resume(id) } }
    val cardRetry = remember(vm) { { id: String -> vm.retry(id) } }
    val cardCancel = remember(vm) { { id: String -> vm.cancel(id) } }
    val cardPin = remember(vm) { { id: String -> vm.togglePin(id) } }
    val cardSelect = remember(vm) { { id: String -> vm.enterSelection(id) } }
    // Holders explícitos: os handlers abaixo são remember sem chaves e
    // escrevem sempre no mesmo MutableState, então o card inalterado
    // pula a recomposição do tick (lambda nova a cada recomposição da
    // Home impedia o skip, mesmo com os demais handlers estáveis).
    val updateLinkTarget = remember { mutableStateOf<UiDownload?>(null) }
    val deleteTarget = remember { mutableStateOf<UiDownload?>(null) }
    val cardDelete = remember { { item: UiDownload -> deleteTarget.value = item } }
    val cardUpdateLink = remember {
        { item: UiDownload -> updateLinkTarget.value = item }
    }
    var deleteSelection by remember { mutableStateOf(false) }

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
                        text = stringResource(R.string.speed_total),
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
                if (state.category != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = true,
                            onClick = { vm.setCategory(null) },
                            label = { Text(stringResource(categoryLabelRes(state.category))) },
                            trailingIcon = {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.all_categories))
                            }
                        )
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
            DownloadFilter.DOWNLOADING to R.string.downloading,
            DownloadFilter.QUEUED to R.string.queued,
            DownloadFilter.COMPLETED to R.string.completed,
            DownloadFilter.FAILED to R.string.with_error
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
                    label = { Text("${stringResource(labelRes)} (${filterCounts[filter] ?: 0})") }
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
                            TextButton(onClick = { vm.pauseSelected() }) {
                                Icon(
                                    Icons.Filled.Pause,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.selection_pause))
                            }
                            TextButton(onClick = { vm.resumeSelected() }) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.resume))
                            }
                            TextButton(
                                onClick = { deleteSelection = true },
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

        val list = state.filteredDownloads
        if (state.downloads.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.Download,
                title = stringResource(R.string.empty_title),
                description = stringResource(R.string.empty_desc),
                actionLabel = stringResource(R.string.new_download),
                actionIcon = Icons.Filled.Add,
                onAction = onNewDownload,
                modifier = Modifier.weight(1f)
            )
        } else if (list.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.Inbox,
                title = stringResource(R.string.empty_filtered_title),
                description = stringResource(R.string.empty_filtered_desc),
                actionLabel = stringResource(R.string.clear_filters),
                actionIcon = Icons.Filled.FilterListOff,
                onAction = {
                    vm.setFilter(DownloadFilter.ALL)
                    vm.setCategory(null)
                    vm.setQuery("")
                },
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(list, key = { it.id }, contentType = { "download" }) { item ->
                    DownloadRowCard(
                        modifier = Modifier.animateItem(),
                        item = item,
                        selected = item.id in state.selectedIds,
                        pinned = item.id in state.settings.pinnedIds,
                        selectionMode = state.selectionMode,
                        onClick = cardClick,
                        onLongClick = cardSelect,
                        onPause = cardPause,
                        onResume = cardResume,
                        onRetry = cardRetry,
                        onCancel = cardCancel,
                        onDelete = cardDelete,
                        onUpdateLink = cardUpdateLink,
                        onTogglePin = cardPin,
                        onOpenFile = onOpenFile,
                        onDetails = onOpenDetails
                    )
                }
            }
        }
    }

    // Status fresco, não o do toque: se concluiu com o diálogo
    // aberto, ele some em vez de rebaixar o arquivo pronto.
    updateLinkTarget.value?.takeIf { target ->
        state.downloads.firstOrNull { it.id == target.id }
            ?.status != "COMPLETED"
    }?.let { target ->
        UpdateLinkDialog(
            initialUrl = target.url,
            onDismiss = { updateLinkTarget.value = null },
            onConfirm = { newUrl ->
                vm.updateUrl(target.id, newUrl)
                updateLinkTarget.value = null
            }
        )
    }

    if (deleteSelection) {
        var deleteFiles by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deleteSelection = false },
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
                    Spacer(Modifier.height(8.dp))
                    DeleteFileCheckboxRow(deleteFiles) { deleteFiles = it }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.deleteSelected(deleteFiles)
                        deleteSelection = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteSelection = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    deleteTarget.value?.let { target ->
        var deleteFile by remember(target.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deleteTarget.value = null },
            title = { Text(stringResource(R.string.delete)) },
            text = {
                Column {
                    Text(
                        target.fileName,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(8.dp))
                    DeleteFileCheckboxRow(deleteFile) { deleteFile = it }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.delete(target.id, deleteFile)
                        deleteTarget.value = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget.value = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadRowCard(
    item: UiDownload,
    selected: Boolean,
    pinned: Boolean,
    selectionMode: Boolean,
    // Handlers por id/item estáveis do pai: lambda nova por card a cada
    // tick impedia o Compose de pular cards que não mudaram.
    onClick: (UiDownload) -> Unit,
    onLongClick: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDelete: (UiDownload) -> Unit,
    onUpdateLink: (UiDownload) -> Unit,
    onTogglePin: (String) -> Unit,
    onOpenFile: (UiDownload) -> Unit,
    onDetails: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var menu by remember(item.id) { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val selectedLabel = stringResource(R.string.selected_item)
    val pinnedLabel = stringResource(R.string.pinned_item)
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .semantics {
                stateDescription = listOfNotNull(
                    if (selected) selectedLabel else null,
                    if (pinned) pinnedLabel else null
                ).joinToString(", ")
            }
            .combinedClickable(
                onClick = { onClick(item) },
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick(item.id)
                }
            )
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryBadge(item.category)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = item.fileName,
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
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = metaLine(item),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                // Ação primária óbvia por estado, em botão tonal de 48dp.
                when (item.status) {
                    "DOWNLOADING", "VERIFYING" -> FilledTonalIconButton(
                        onClick = { onPause(item.id) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Filled.Pause, contentDescription = stringResource(R.string.pause))
                    }
                    "QUEUED", "SCHEDULED" -> FilledTonalIconButton(
                        // Na fila/agendado, "retomar" era no-op com
                        // ícone de play: a ação útil é pausar (sair da
                        // fila sem perder o item).
                        onClick = { onPause(item.id) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Filled.Pause, contentDescription = stringResource(R.string.pause))
                    }
                    "PAUSED" -> FilledTonalIconButton(
                        onClick = { onResume(item.id) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.resume))
                    }
                    "FAILED", "CANCELLED" -> FilledTonalIconButton(
                        onClick = { onRetry(item.id) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.retry))
                    }
                    "COMPLETED" -> FilledTonalIconButton(
                        onClick = { onOpenFile(item) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.open_file)
                        )
                    }
                    else -> Unit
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
                            onClick = { menu = false; onDetails(item.id) }
                        )
                        if (item.status == "COMPLETED") {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.open_file)) },
                                leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                                onClick = { menu = false; onOpenFile(item) }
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
                            onClick = { menu = false; onTogglePin(item.id) }
                        )
                        // Concluído não mostra "Atualizar link" (igual
                        // aos Detalhes): atualizar reenfileirava e
                        // baixava de novo por cima do arquivo pronto.
                        if (item.status != "COMPLETED") {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.update_link)) },
                                leadingIcon = { Icon(Icons.Filled.Link, null) },
                                onClick = { menu = false; onUpdateLink(item) }
                            )
                        }
                        if (item.status != "COMPLETED" &&
                            item.status != "CANCELLED"
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.cancel)) },
                                leadingIcon = {
                                    Icon(Icons.Filled.Close, null)
                                },
                                onClick = { menu = false; onCancel(item.id) }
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
            SegmentedProgress(item)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(item.status)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = progressText(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (item.totalBytes > 0 || item.status == "COMPLETED") {
                    Text(
                        text = formatPercent(item.percent),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = when (item.status) {
                            "FAILED" -> MaterialTheme.colorScheme.error
                            "COMPLETED" -> MaterialTheme.colorScheme.secondary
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
                        contentDescription = stringResource(
                            if (selected) {
                                R.string.selected_item
                            } else {
                                R.string.not_selected_item
                            }
                        ),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            val msg = item.error ?: item.message
            if (!msg.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                NoticeBanner(
                    text = humanizeEngineText(msg),
                    kind = if (item.status == "FAILED") NoticeKind.ERROR else NoticeKind.INFO
                )
            }
        }
    }
}

@Composable
private fun metaLine(item: UiDownload): String {
    val sizePart = if (item.totalBytes > 0) {
        "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}"
    } else {
        formatBytes(item.downloadedBytes)
    }
    val speedPart = if (item.isActive) formatSpeed(item.speedBps) else ""
    val etaPart = if (item.isActive && item.etaSeconds >= 0) {
        stringResource(R.string.eta_remaining, formatDuration(item.etaSeconds))
    } else {
        ""
    }
    return listOf(sizePart, speedPart, etaPart).filter { it.isNotBlank() }.joinToString(" • ")
}

@Composable
private fun progressText(item: UiDownload): String {
    return when (item.status) {
        "DOWNLOADING", "VERIFYING" -> if (item.totalBytes > 0) {
            "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}"
        } else {
            formatBytes(item.downloadedBytes)
        }
        "COMPLETED" -> formatBytes(
            if (item.totalBytes > 0) item.totalBytes else item.downloadedBytes
        )
        // Chip já anuncia o status; aqui vai o tamanho baixado, sem repetir.
        else -> formatBytes(item.downloadedBytes)
    }
}

@Composable
fun UpdateLinkDialog(initialUrl: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember(initialUrl) { mutableStateOf(initialUrl) }
    val trimmed = text.trim()
    // O snapshot exibe a URL com segredos mascarados (***), inclusive
    // como último segmento do caminho: salvar essa versão destruiria
    // o token real. Botão desabilitado SEM explicação deixava o
    // usuário preso — o motivo aparece sob o campo.
    val masked = containsRedactedMarker(trimmed)
    val valid = isHttpUrl(trimmed) && !masked
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update_link)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.new_link)) },
                isError = trimmed.isNotEmpty() && !valid,
                supportingText = when {
                    masked -> {
                        { Text(stringResource(R.string.masked_link)) }
                    }
                    trimmed.isNotEmpty() && !isHttpUrl(trimmed) -> {
                        { Text(stringResource(R.string.invalid_url)) }
                    }
                    else -> null
                },
                singleLine = false,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(trimmed) },
                enabled = valid
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}
