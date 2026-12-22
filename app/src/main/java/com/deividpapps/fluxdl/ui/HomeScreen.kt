package com.deividpapps.fluxdl.ui

import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.DownloadFilter
import com.deividpapps.fluxdl.data.SortMode
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatDuration
import com.deividpapps.fluxdl.data.formatSpeed

@Composable
fun HomeScreen(
    state: FluxUiState,
    vm: FluxViewModel,
    onOpenDetails: (String) -> Unit,
    onNewDownload: () -> Unit,
    onOpenFile: (UiDownload) -> Unit
) {
    if (state.loading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val freeSpace = remember {
        try {
            StatFs(Environment.getExternalStorageDirectory().path).availableBytes
        } catch (_: Exception) {
            -1L
        }
    }
    var updateLinkTarget by remember { mutableStateOf<UiDownload?>(null) }
    var deleteTarget by remember { mutableStateOf<UiDownload?>(null) }
    var deleteSelection by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        // Painel superior: gráfico de velocidade + números.
        Card(
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.speed_total),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = formatSpeed(state.totalSpeedBps),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(Modifier.height(8.dp))
                DotSpeedGraph(state.totalSpeedHistory)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth()) {
                    StatCell(
                        label = stringResource(R.string.active_now),
                        value = state.downloads.count { it.isActive }.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    StatCell(
                        label = stringResource(R.string.queued),
                        value = state.downloads.count {
                            it.status == "QUEUED" || it.status == "SCHEDULED"
                        }.toString(),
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
                singleLine = true,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            var sortMenu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { sortMenu = true }) {
                    Icon(Icons.Filled.Sort, contentDescription = stringResource(R.string.sort))
                }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    SortMode.entries.forEach { mode ->
                        DropdownMenuItem(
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
                    label = { Text("${stringResource(labelRes)} (${state.count(filter)})") }
                )
            }
        }

        if (state.selectionMode) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.selected_count, state.selectedIds.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { vm.pauseSelected() }) {
                    Text(stringResource(R.string.selection_pause))
                }
                TextButton(onClick = { vm.resumeSelected() }) {
                    Text(stringResource(R.string.resume))
                }
                TextButton(
                    onClick = { deleteSelection = true },
                    enabled = state.selectedIds.isNotEmpty()
                ) {
                    Text(stringResource(R.string.delete))
                }
                IconButton(onClick = { vm.exitSelection() }) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close))
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        val list = state.filtered
        if (state.downloads.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.Download,
                title = stringResource(R.string.empty_title),
                description = stringResource(R.string.empty_desc),
                actionLabel = stringResource(R.string.new_download),
                onAction = onNewDownload,
                modifier = Modifier.weight(1f)
            )
        } else if (list.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.Inbox,
                title = stringResource(R.string.empty_filtered_title),
                description = stringResource(R.string.empty_filtered_desc),
                actionLabel = stringResource(R.string.clear_filters),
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
                items(list, key = { it.id }) { item ->
                    DownloadRowCard(
                        item = item,
                        selected = item.id in state.selectedIds,
                        pinned = item.id in state.settings.pinnedIds,
                        selectionMode = state.selectionMode,
                        onClick = {
                            if (state.selectionMode) vm.toggleSelect(item.id)
                            else onOpenDetails(item.id)
                        },
                        onLongClick = { vm.enterSelection(item.id) },
                        onPause = { vm.pause(item.id) },
                        onResume = { vm.resume(item.id) },
                        onRetry = { vm.retry(item.id) },
                        onCancel = { vm.cancel(item.id) },
                        onDelete = { deleteTarget = item },
                        onUpdateLink = { updateLinkTarget = item },
                        onTogglePin = { vm.togglePin(item.id) },
                        onOpenFile = { onOpenFile(item) },
                        onDetails = { onOpenDetails(item.id) }
                    )
                }
            }
        }
    }

    updateLinkTarget?.let { target ->
        UpdateLinkDialog(
            initialUrl = target.url,
            onDismiss = { updateLinkTarget = null },
            onConfirm = { newUrl ->
                vm.updateUrl(target.id, newUrl)
                updateLinkTarget = null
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
                        stringResource(
                            R.string.delete_selected_message,
                            state.selectedIds.size
                        )
                    )
                    Spacer(Modifier.height(8.dp))
                    DeleteFileCheckboxRow(deleteFiles) { deleteFiles = it }
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.deleteSelected(deleteFiles)
                    deleteSelection = false
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteSelection = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    deleteTarget?.let { target ->
        var deleteFile by remember(target.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.delete)) },
            text = {
                Column {
                    Text(target.fileName)
                    Spacer(Modifier.height(8.dp))
                    DeleteFileCheckboxRow(deleteFile) { deleteFile = it }
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.delete(target.id, deleteFile)
                    deleteTarget = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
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
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadRowCard(
    item: UiDownload,
    selected: Boolean,
    pinned: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onUpdateLink: () -> Unit,
    onTogglePin: () -> Unit,
    onOpenFile: () -> Unit,
    onDetails: () -> Unit
) {
    var menu by remember(item.id) { mutableStateOf(false) }
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryBadge(item.category)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = metaLine(item),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                // Ação rápida por estado.
                when (item.status) {
                    "DOWNLOADING", "VERIFYING" -> IconButton(onClick = onPause) {
                        Icon(Icons.Filled.Pause, contentDescription = stringResource(R.string.pause))
                    }
                    "PAUSED", "QUEUED", "SCHEDULED" -> IconButton(onClick = onResume) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.resume))
                    }
                    "FAILED" -> IconButton(onClick = onRetry) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.retry))
                    }
                    else -> Unit
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.details))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.details)) },
                            leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                            onClick = { menu = false; onDetails() }
                        )
                        if (item.status == "COMPLETED") {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.open_file)) },
                                onClick = { menu = false; onOpenFile() }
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
                            onClick = { menu = false; onTogglePin() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.update_link)) },
                            leadingIcon = { Icon(Icons.Filled.Link, null) },
                            onClick = { menu = false; onUpdateLink() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete)) },
                            leadingIcon = { Icon(Icons.Filled.Delete, null) },
                            onClick = { menu = false; onDelete() }
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            SegmentedProgress(item)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(item.status)
                Spacer(Modifier.width(8.dp))
                val msg = item.error ?: item.message
                Text(
                    text = if (!msg.isNullOrBlank()) msg else progressText(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.status == "FAILED") {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (selectionMode) {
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
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

private fun metaLine(item: UiDownload): String {
    val sizePart = if (item.totalBytes > 0) {
        "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}"
    } else {
        formatBytes(item.downloadedBytes)
    }
    val speedPart = if (item.isActive) formatSpeed(item.speedBps) else ""
    val etaPart = if (item.isActive && item.etaSeconds >= 0) formatDuration(item.etaSeconds) else ""
    return listOf(sizePart, speedPart, etaPart).filter { it.isNotBlank() }.joinToString(" • ")
}

private fun progressText(item: UiDownload): String {
    return when (item.status) {
        "DOWNLOADING", "VERIFYING" -> "%.1f%%".format(item.percent)
        "COMPLETED" -> formatBytes(item.totalBytes)
        else -> item.status.lowercase()
    }
}

@Composable
fun UpdateLinkDialog(initialUrl: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember(initialUrl) { mutableStateOf(initialUrl) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update_link)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.new_link)) },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(text.trim()) },
                enabled = text.startsWith("http://") || text.startsWith("https://")
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    )
}
