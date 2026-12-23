package com.deividpapps.fluxdl.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.core.TorrentPreview
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.UserAction
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatDuration
import com.deividpapps.fluxdl.data.formatPercent
import com.deividpapps.fluxdl.data.formatSpeed
import com.deividpapps.fluxdl.data.remainingBytes
import com.deividpapps.fluxdl.data.torrentErrorText
import com.deividpapps.fluxdl.data.percent
import com.deividpapps.fluxdl.data.ratio
import com.deividpapps.fluxdl.data.selectionTotalBytes
import com.deividpapps.fluxdl.service.TorrentRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Torrents: frente separada do motor HTTP (librqbit no Rust). Magnet/
 * .torrent com prévia e seleção de arquivos, progresso/peers/velo-
 * cidades, pausar/retomar/excluir, seed e limites. O aviso de IP
 * exposto fica sempre visível — é a natureza do BitTorrent.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TorrentScreen(
    settings: AppSettings,
    vm: FluxViewModel,
    initialSource: String?,
    onConsumeInitialSource: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val torrents by TorrentRuntime.snapshots.collectAsStateWithLifecycle()
    val torrentLoading by TorrentRuntime.loading.collectAsStateWithLifecycle()
    val torrentLoadError by TorrentRuntime.loadError.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }
    var addSource by remember { mutableStateOf("") }
    var addBytes by remember { mutableStateOf<ByteArray?>(null) }

    DisposableEffect(Unit) {
        TorrentRuntime.onScreenVisible(context, true)
        onDispose { TorrentRuntime.onScreenVisible(context, false) }
    }
    LaunchedEffect(initialSource) {
        val source = initialSource ?: return@LaunchedEffect
        if (source.startsWith("content://") || source.startsWith("file://")) {
            val bytes = withContext(Dispatchers.IO) {
                readTorrentBytes(context, Uri.parse(source))
            }
            if (bytes != null) {
                addBytes = bytes
                addSource = ""
                showAdd = true
            } else {
                onFeedback(torrentErrorText(null, UserAction.ADD))
            }
        } else {
            addSource = source
            addBytes = null
            showAdd = true
        }
        onConsumeInitialSource()
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Spacer(Modifier.height(4.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    shape = MaterialTheme.shapes.large
                ) {
                    Row(Modifier.padding(14.dp)) {
                        Icon(
                            Icons.Filled.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                stringResource(R.string.torrent_ip_warning),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Spacer(Modifier.height(4.dp))
                            SelectionContainer {
                            Text(
                                stringResource(
                                    R.string.torrent_output_note,
                                    TorrentRuntime.outputDir(context).absolutePath
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            }
                        }
                    }
                }
            }
            item {
                TorrentSettingsCard(settings = settings, vm = vm)
            }
            if (torrentLoadError != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Text(
                            torrentLoadError ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }
            if (torrents.isEmpty() && torrentLoading) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 24.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.torrent_loading))
                    }
                }
            }
            if (torrents.isEmpty() && !torrentLoading && torrentLoadError == null) {
                item {
                    EmptyState(
                        icon = Icons.Filled.Hub,
                        title = stringResource(R.string.torrent_empty_title),
                        description = stringResource(R.string.torrent_empty_desc),
                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                        actionLabel = stringResource(R.string.torrent_add),
                        actionIcon = Icons.Filled.Add,
                        onAction = { showAdd = true }
                    )
                }
            }
            items(torrents, key = { it.id }) { torrent ->
                TorrentCard(torrent = torrent, settings = settings, vm = vm, onFeedback = onFeedback)
            }
            item { Spacer(Modifier.height(88.dp)) }
        }
        if (torrents.isNotEmpty()) {
            ExtendedFloatingActionButton(
                onClick = { showAdd = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = MaterialTheme.shapes.large,
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.torrent_add)) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
            )
        }
    }

    if (showAdd) {
        AddTorrentSheet(
            initialSource = addSource,
            initialBytes = addBytes,
            onDismiss = {
                showAdd = false
                addSource = ""
                addBytes = null
            },
            onFeedback = onFeedback
        )
    }
}

@Composable
private fun TorrentSettingsCard(settings: AppSettings, vm: FluxViewModel) {
    var downKbps by remember { mutableStateOf((settings.torrentDownloadBps / 1024).toString()) }
    var upKbps by remember { mutableStateOf((settings.torrentUploadBps / 1024).toString()) }
    val latestSettings by rememberUpdatedState(settings)
    val latestDown by rememberUpdatedState(downKbps)
    val latestUp by rememberUpdatedState(upKbps)
    DisposableEffect(Unit) {
        onDispose {
            val down = latestDown.toLongOrNull() ?: 0L
            val up = latestUp.toLongOrNull() ?: 0L
            if (down * 1024 != latestSettings.torrentDownloadBps ||
                up * 1024 != latestSettings.torrentUploadBps
            ) {
                vm.updateSettings {
                    it.copy(
                        torrentDownloadBps = down * 1024,
                        torrentUploadBps = up * 1024
                    )
                }
                TorrentRuntime.applySettings()
            }
        }
    }
    SectionCard(title = stringResource(R.string.torrent_seed_limits)) {
        Row(
            Modifier.fillMaxWidth().toggleable(
                value = settings.torrentSeed,
                role = Role.Switch
            ) { checked ->
                vm.updateSettings { it.copy(torrentSeed = checked) }
                TorrentRuntime.applySettings()
            }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.torrent_seed_setting),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    stringResource(R.string.torrent_seed_setting_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = settings.torrentSeed, onCheckedChange = null)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = downKbps,
                onValueChange = { raw ->
                    downKbps = raw.filter { it.isDigit() }.take(9)
                },
                label = { Text(stringResource(R.string.torrent_download_limit)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f).onFocusChanged { focus ->
                    if (!focus.isFocused) {
                        val kbps = downKbps.toLongOrNull() ?: 0L
                        vm.updateSettings { it.copy(torrentDownloadBps = kbps * 1024) }
                        TorrentRuntime.applySettings()
                    }
                }
            )
            OutlinedTextField(
                value = upKbps,
                onValueChange = { raw ->
                    upKbps = raw.filter { it.isDigit() }.take(9)
                },
                label = { Text(stringResource(R.string.torrent_upload_limit)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f).onFocusChanged { focus ->
                    if (!focus.isFocused) {
                        val kbps = upKbps.toLongOrNull() ?: 0L
                        vm.updateSettings { it.copy(torrentUploadBps = kbps * 1024) }
                        TorrentRuntime.applySettings()
                    }
                }
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.torrent_limits_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TorrentCard(
    torrent: TorrentSnapshot,
    settings: AppSettings,
    vm: FluxViewModel,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showDelete by remember(torrent.id) { mutableStateOf(false) }
    var expanded by remember(torrent.id) { mutableStateOf(false) }
    // Seleção local NÃO pode resetar a cada poll (file_progress muda
    // a cada segundo): null = segue o motor; toque fixa a escolha.
    var selectionOverride by remember(torrent.id) {
        mutableStateOf<Set<Int>?>(null)
    }
    val selection = selectionOverride
        ?: torrent.files.filter { it.selected }.map { it.index }.toSet()
    val deletedMsg = stringResource(R.string.torrent_deleted)
    val seedEnabledMsg = stringResource(R.string.torrent_seed_enabled_feedback)
    val selectionMsg = stringResource(R.string.torrent_selection_applied)

    fun act(action: UserAction, block: suspend () -> Unit) {
        scope.launch {
            runCatching { block() }
                .onFailure { onFeedback(torrentErrorText(it, action)) }
        }
    }

    Card(shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(icon = Icons.Filled.Hub, contentDescription = null, size = 40.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        torrent.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        torrentStatusText(torrent.status) + " • " +
                            formatBytes(
                                torrent.files.filter { it.selected }
                                    .sumOf { it.progressBytes }
                                    .takeIf { torrent.files.isNotEmpty() }
                                    ?: torrent.progressBytes
                            ) + " / " +
                            formatBytes(
                                torrent.files.filter { it.selected }
                                    .sumOf { it.sizeBytes }
                                    .takeIf { torrent.files.isNotEmpty() }
                                    ?: torrent.totalBytes
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    formatPercent(torrent.percent()),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { (torrent.percent() / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Download, contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    formatSpeed(torrent.downloadBps),
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.width(12.dp))
                Icon(
                    Icons.Filled.Upload, contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    formatSpeed(torrent.uploadBps),
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(
                        R.string.torrent_peers_detail,
                        torrent.peersLive, torrent.peersConnecting
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (torrent.downloadBps > 0 && torrent.remainingBytes() > 0) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        formatDuration(torrent.remainingBytes() / torrent.downloadBps),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                torrent.ratio()?.let { ratio ->
                    Spacer(Modifier.width(12.dp))
                    Text(
                        stringResource(
                            R.string.torrent_ratio,
                            String.format(LocalConfiguration.current.locales[0], "%.2f", ratio)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            torrent.error?.let { error ->
                Spacer(Modifier.height(6.dp))
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (torrent.status) {
                    "INITIALIZING" -> {
                        TextButton(onClick = {
                            act(UserAction.PAUSE) {
                                TorrentRuntime.pause(context, torrent.id)
                            }
                        }) {
                            Icon(Icons.Filled.Pause, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.torrent_pause))
                        }
                    }
                    "LIVE" -> TextButton(onClick = {
                        act(UserAction.PAUSE) { TorrentRuntime.pause(context, torrent.id) }
                    }) {
                        Icon(Icons.Filled.Pause, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.torrent_pause))
                    }
                    "SEEDING" -> TextButton(onClick = {
                        act(UserAction.PAUSE) { TorrentRuntime.pause(context, torrent.id) }
                    }) {
                        Icon(Icons.Filled.Pause, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.torrent_seed_stop))
                    }
                    else -> TextButton(onClick = {
                        // Concluído com seed desligado: retomar = semear.
                        // Liga o seed (declarado no feedback) em vez de
                        // retomar e o polling pausar de novo em 1 s.
                        val enablingSeed =
                            torrent.status == "FINISHED" && !settings.torrentSeed
                        if (enablingSeed) {
                            vm.updateSettings { it.copy(torrentSeed = true) }
                            onFeedback(seedEnabledMsg)
                        }
                        act(UserAction.RESUME) {
                            if (enablingSeed) TorrentRuntime.applySettingsNow()
                            TorrentRuntime.resume(context, torrent.id)
                        }
                    }) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.torrent_resume))
                    }
                }
                if (torrent.files.isNotEmpty()) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(
                            stringResource(R.string.torrent_files) +
                                " (${torrent.files.size})"
                        )
                        Icon(
                            if (expanded) Icons.Filled.ExpandLess
                            else Icons.Filled.ExpandMore,
                            contentDescription = null
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { showDelete = true }) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.torrent_delete),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
            if (expanded && torrent.files.isNotEmpty()) {
                Row {
                    TextButton(onClick = {
                        selectionOverride = torrent.files.map { it.index }.toSet()
                    }) { Text(stringResource(R.string.torrent_select_all)) }
                    TextButton(onClick = { selectionOverride = emptySet() }) {
                        Text(stringResource(R.string.torrent_select_none))
                    }
                }
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 280.dp)
                ) {
                    items(torrent.files, key = { it.index }) { file ->
                        Row(
                            Modifier.fillMaxWidth().toggleable(
                                value = file.index in selection,
                                role = Role.Checkbox
                            ) { checked ->
                                selectionOverride = if (checked) {
                                    selection + file.index
                                } else {
                                    selection - file.index
                                }
                            }.heightIn(min = 48.dp).padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = file.index in selection,
                                onCheckedChange = null
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    file.path,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    formatBytes(file.progressBytes) + " / " +
                                        formatBytes(file.sizeBytes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (file.sizeBytes > 0 &&
                                file.progressBytes >= file.sizeBytes
                            ) {
                                TextButton(onClick = {
                                    openTorrentFile(
                                        context, torrent.outputFolder, file.path,
                                        onFeedback
                                    )
                                }) {
                                    Text(stringResource(R.string.torrent_open_file_action))
                                }
                            }
                        }
                    }
                }
                Button(
                    onClick = {
                        act(UserAction.ADD) {
                            TorrentRuntime.updateOnlyFiles(
                                context, torrent.id, selection.sorted()
                            )
                            selectionOverride = null
                            onFeedback(selectionMsg)
                        }
                    },
                    enabled = selection.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.torrent_apply_selection))
                }
            }
        }
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.torrent_delete_title)) },
            text = { Text(stringResource(R.string.torrent_delete_desc)) },
            confirmButton = {
                TextButton(onClick = {
                    showDelete = false
                    act(UserAction.DELETE) {
                        TorrentRuntime.delete(context, torrent.id, deleteFiles = true)
                        onFeedback(deletedMsg)
                    }
                }) {
                    Text(
                        stringResource(R.string.torrent_delete_with_files),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showDelete = false }) {
                        Text(stringResource(R.string.torrent_cancel))
                    }
                    TextButton(onClick = {
                        showDelete = false
                        act(UserAction.DELETE) {
                            TorrentRuntime.delete(context, torrent.id, deleteFiles = false)
                            onFeedback(deletedMsg)
                        }
                    }) {
                        Text(stringResource(R.string.torrent_delete_list_only))
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddTorrentSheet(
    initialSource: String,
    initialBytes: ByteArray?,
    onDismiss: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(initialSource) }
    var bytes by remember { mutableStateOf(initialBytes) }
    var preview by remember { mutableStateOf<TorrentPreview?>(null) }
    var selected by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var generation by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val addedMsg = stringResource(R.string.torrent_added)
    val noSpaceMsg = stringResource(R.string.torrent_no_space)

    fun startAdd(result: TorrentPreview, startPaused: Boolean) {
        val needed = selectionTotalBytes(result.files, selected)
        val available = runCatching {
            android.os.StatFs(TorrentRuntime.outputDir(context).absolutePath)
                .availableBytes
        }.getOrDefault(Long.MAX_VALUE)
        if (needed > available) {
            error = noSpaceMsg
            return
        }
        busy = true
        scope.launch {
            runCatching {
                TorrentRuntime.add(
                    context, source.trim(), bytes,
                    selected.sorted(), startPaused = startPaused
                )
            }.onSuccess {
                onFeedback(addedMsg)
                onDismiss()
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                error = torrentErrorText(it, UserAction.ADD)
                busy = false
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val read = withContext(Dispatchers.IO) {
                    readTorrentBytes(context, uri)
                }
                if (read != null) {
                    bytes = read
                    source = ""
                    preview = null
                    error = null
                } else {
                    error = torrentErrorText(null, UserAction.ADD)
                }
            }
        }
    }

    fun loadPreview() {
        busy = true
        error = null
        val gen = ++generation
        val src = source.trim()
        val data = bytes
        scope.launch {
            runCatching { TorrentRuntime.preview(context, src, data) }
                .onSuccess { result ->
                    if (gen != generation) return@onSuccess
                    preview = result
                    selected = result.files.filter { it.selected }
                        .map { it.index }.toSet()
                        .ifEmpty { result.files.map { it.index }.toSet() }
                    if (result.torrentBytes.isNotEmpty()) {
                        bytes = result.torrentBytes
                    }
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    if (gen == generation) {
                        error = torrentErrorText(it, UserAction.PROBE)
                    }
                }
            busy = false
        }
    }

    // Sem prévia automática: buscar metadados expõe o IP a peers/
    // trackers/DHT — só depois do toque explícito em Ver arquivos,
    // mesmo vindo de magnet compartilhado ou .torrent aberto.

    ModalBottomSheet(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                stringResource(R.string.torrent_add),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.torrent_ip_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = source,
                onValueChange = {
                    source = it
                    bytes = null
                    preview = null
                    generation++
                },
                enabled = !busy,
                label = { Text(stringResource(R.string.torrent_source_label)) },
                placeholder = { Text(stringResource(R.string.torrent_source_hint)) },
                singleLine = false,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.torrent_preview_tap_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (bytes != null && source.isBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.torrent_open_file) + " ✓",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { fileLauncher.launch(arrayOf("*/*")) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.torrent_open_file))
                }
                Button(
                    onClick = { loadPreview() },
                    enabled = !busy && (source.isNotBlank() || bytes != null),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.torrent_preview))
                }
            }
            if (busy) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.torrent_previewing),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            error?.let {
                Spacer(Modifier.height(12.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
            preview?.let { result ->
                Spacer(Modifier.height(16.dp))
                Text(
                    result.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    stringResource(R.string.torrent_select_files) + " • " +
                        stringResource(
                            R.string.torrent_selected_total,
                            formatBytes(selectionTotalBytes(result.files, selected)),
                            formatBytes(result.totalBytes)
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row {
                    TextButton(onClick = {
                        selected = result.files.map { it.index }.toSet()
                    }) { Text(stringResource(R.string.torrent_select_all)) }
                    TextButton(onClick = { selected = emptySet() }) {
                        Text(stringResource(R.string.torrent_select_none))
                    }
                }
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 300.dp)
                ) {
                    items(result.files, key = { it.index }) { file ->
                        Row(
                            Modifier.fillMaxWidth().toggleable(
                                value = file.index in selected,
                                role = Role.Checkbox
                            ) { checked ->
                                selected = if (checked) {
                                    selected + file.index
                                } else {
                                    selected - file.index
                                }
                            }.heightIn(min = 48.dp).padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = file.index in selected,
                                onCheckedChange = null
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    file.path,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    formatBytes(file.sizeBytes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = { startAdd(result, startPaused = true) },
                        enabled = !busy && selected.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.torrent_start_paused))
                    }
                    Button(
                        onClick = { startAdd(result, startPaused = false) },
                        enabled = !busy && selected.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.torrent_start))
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun torrentStatusText(status: String): String = stringResource(
    when (status) {
        "INITIALIZING" -> R.string.torrent_status_initializing
        "LIVE" -> R.string.torrent_status_live
        "SEEDING" -> R.string.torrent_status_seeding
        "FINISHED" -> R.string.torrent_status_finished
        "ERROR" -> R.string.torrent_status_error
        else -> R.string.torrent_status_paused
    }
)

/** Abre arquivo concluído do torrent via FileProvider (pasta do app). */
private fun openTorrentFile(
    context: android.content.Context,
    outputFolder: String,
    relativePath: String,
    onFeedback: (String) -> Unit
) {
    runCatching {
        val file = java.io.File(outputFolder, relativePath)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file
        )
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(ext) ?: "*/*"
        val intent = android.content.Intent(
            android.content.Intent.ACTION_VIEW
        ).apply {
            setDataAndType(uri, mime)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            android.content.Intent.createChooser(intent, file.name)
        )
    }.onFailure { onFeedback(torrentErrorText(it, UserAction.OPEN_FILE)) }
}

/** Lê um .torrent com teto de 16 MiB (mesmo teto do motor Rust). */
private fun readTorrentBytes(context: android.content.Context, uri: Uri): ByteArray? =
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > 16 * 1024 * 1024) return@use null
                out.write(buffer, 0, read)
            }
            if (total == 0) null else out.toByteArray()
        }
    }.getOrNull()
