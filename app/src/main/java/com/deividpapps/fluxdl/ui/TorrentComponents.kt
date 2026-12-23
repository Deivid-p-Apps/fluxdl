package com.deividpapps.fluxdl.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.core.TorrentPreview
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.UserAction
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.selectionTotalBytes
import com.deividpapps.fluxdl.data.torrentErrorText
import com.deividpapps.fluxdl.service.TorrentRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Componentes do torrent reaproveitados na lista única: não há mais
 * tela de Torrents — prévia mora no fluxo único de novo download,
 * arquivos/peers no detalhe único e seed/limites em Configurações.
 * O motor continua separado (librqbit); isto é só interface.
 */

/** Aviso de IP exposto: sempre visível onde torrent é adicionado. */
@Composable
fun TorrentIpWarning(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth()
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

/** Seed e limites (Configurações -> Torrents). */
@Composable
fun TorrentSettingsCard(settings: AppSettings, vm: FluxViewModel) {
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
            }.heightIn(min = 48.dp).padding(vertical = 4.dp),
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

/**
 * Prévia de arquivos do fluxo único de adicionar: [source] é o
 * magnet/infohash do campo único e [bytes] o .torrent aberto.
 * Metadados só são buscados no toque explícito em Ver arquivos
 * (expõe o IP a peers/trackers/DHT) — nunca automático, mesmo
 * vindo de magnet compartilhado, clipboard ou intent.
 */
@Composable
fun TorrentPreviewSection(
    source: String,
    bytes: ByteArray?,
    onBytesChange: (ByteArray?) -> Unit,
    onBusyChange: (Boolean) -> Unit,
    onAdded: () -> Unit,
    onFeedback: (String) -> Unit,
    // Banner único da folha: erro da prévia/seletor/add sobe por
    // [onError] e sucesso limpa por [onClearError] — sem banner
    // próprio aqui (nada de ERROR + SUCCESS nem dois busy).
    onError: (String) -> Unit,
    onClearError: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Prévia/seleção/erro pertencem à fonte atual: trocar o magnet
    // no campo descarta a prévia velha em vez de baixar outro item.
    var preview by remember(source, bytes) {
        mutableStateOf<TorrentPreview?>(null)
    }
    var selected by remember(source, bytes) {
        mutableStateOf<Set<Int>>(emptySet())
    }
    var resolvedBytes by remember(source, bytes) { mutableStateOf(bytes) }
    // Busy FORA do remember(source, bytes): trocar a fonte no meio de
    // uma prévia/add resetava o busy, liberava um segundo toque e o
    // onBusyChange do pai ficava mentindo (folha fechava no meio).
    // Um único preview/add por vez, guardado também por geração:
    // resultado de geração velha nunca é aplicado.
    var busy by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    val addedMsg = stringResource(R.string.torrent_added)
    val fileBusyMsg = stringResource(R.string.torrent_file_busy_ignored)
    val noSpaceMsg = stringResource(R.string.torrent_no_space)
    val currentSource by rememberUpdatedState(source)
    val latestOnBusyChange by rememberUpdatedState(onBusyChange)

    fun setBusy(value: Boolean) {
        if (busy == value) return
        busy = value
        latestOnBusyChange(value)
    }

    // Saída da composição nunca deixa o pai preso em busy=true.
    DisposableEffect(Unit) {
        onDispose { latestOnBusyChange(false) }
    }

    fun startAdd(result: TorrentPreview, startPaused: Boolean) {
        if (busy) return
        val needed = selectionTotalBytes(result.files, selected)
        val available = runCatching {
            android.os.StatFs(TorrentRuntime.outputDir(context).absolutePath)
                .availableBytes
        }.getOrDefault(Long.MAX_VALUE)
        if (needed > available) {
            onError(noSpaceMsg)
            return
        }
        setBusy(true)
        val gen = ++generation
        val srcAtStart = source.trim()
        val dataAtStart = resolvedBytes
        val selectionAtStart = selected.sorted()
        scope.launch {
            try {
                TorrentRuntime.add(
                    context, srcAtStart, dataAtStart,
                    selectionAtStart, startPaused = startPaused
                )
                if (gen == generation) {
                    setBusy(false)
                    onClearError()
                    onFeedback(addedMsg)
                    onAdded()
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (gen == generation) {
                    onError(torrentErrorText(t, UserAction.ADD))
                }
            } finally {
                if (gen == generation) setBusy(false)
            }
        }
    }

    val latestBusy by rememberUpdatedState(busy)
    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        // Seletor aberto e busy ligado por outro caminho: o arquivo
        // escolhido não troca a fonte no meio da operação — e não
        // some em silêncio, o usuário é avisado.
        if (uri != null && latestBusy) {
            onError(fileBusyMsg)
        } else if (uri != null) {
            scope.launch {
                val read = withContext(Dispatchers.IO) {
                    readTorrentBytes(context, uri)
                }
                // Recheca ao concluir a leitura: busy pode ter ligado
                // durante o IO; aplicar trocaria a fonte no meio.
                when {
                    latestBusy -> onError(fileBusyMsg)
                    read != null -> onBytesChange(read)
                    else -> onError(
                        torrentErrorText(null, UserAction.ADD)
                    )
                }
            }
        }
    }

    fun loadPreview() {
        if (busy) return
        setBusy(true)
        onClearError()
        val gen = ++generation
        val srcAtStart = source.trim()
        val dataAtStart = resolvedBytes
        scope.launch {
            try {
                val result = TorrentRuntime.preview(
                    context, srcAtStart, dataAtStart
                )
                // Geração/fonte trocou durante a busca: resultado
                // velho fora (campo fica desabilitado em busy, isto
                // é a segunda trava).
                if (gen == generation &&
                    currentSource.trim() == srcAtStart
                ) {
                    onClearError()
                    preview = result
                    selected = result.files.filter { it.selected }
                        .map { it.index }.toSet()
                        .ifEmpty { result.files.map { it.index }.toSet() }
                    if (result.torrentBytes.isNotEmpty()) {
                        resolvedBytes = result.torrentBytes
                    }
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (gen == generation &&
                    currentSource.trim() == srcAtStart
                ) {
                    onError(torrentErrorText(t, UserAction.PROBE))
                }
            } finally {
                if (gen == generation) setBusy(false)
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        TorrentIpWarning()
        Spacer(Modifier.height(12.dp))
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
                modifier = Modifier.weight(1f).heightIn(min = 52.dp)
            ) {
                Text(
                    stringResource(R.string.torrent_open_file),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = { loadPreview() },
                enabled = !busy && (source.isNotBlank() || bytes != null),
                modifier = Modifier.weight(1f).heightIn(min = 52.dp)
            ) {
                Text(
                    stringResource(R.string.torrent_preview),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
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
                TextButton(
                    onClick = { selected = result.files.map { it.index }.toSet() },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.torrent_select_all)) }
                TextButton(
                    onClick = { selected = emptySet() },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.torrent_select_none)) }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                items(result.files, key = { it.index }) { file ->
                    Row(
                        Modifier.fillMaxWidth().toggleable(
                            value = file.index in selected,
                            enabled = !busy,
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
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    Text(
                        stringResource(R.string.torrent_start_paused),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = { startAdd(result, startPaused = false) },
                    enabled = !busy && selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    Text(
                        stringResource(R.string.torrent_start),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Arquivos do torrent no detalhe único: seleção com aplicar e
 * abrir arquivo concluído. Seleção local não reseta a cada poll:
 * null = segue o motor; toque fixa a escolha.
 */
@Composable
fun TorrentFilesSection(
    torrent: TorrentSnapshot,
    vm: FluxViewModel,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    var selectionOverride by remember(torrent.id) {
        mutableStateOf<Set<Int>?>(null)
    }
    val selection = selectionOverride
        ?: torrent.files.filter { it.selected }.map { it.index }.toSet()
    val selectionMsg = stringResource(R.string.torrent_selection_applied)

    if (torrent.files.isEmpty()) {
        Text(
            stringResource(R.string.torrent_files_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    Row {
        TextButton(
            onClick = {
                selectionOverride = torrent.files.map { it.index }.toSet()
            },
            modifier = Modifier.heightIn(min = 48.dp)
        ) { Text(stringResource(R.string.torrent_select_all)) }
        TextButton(
            onClick = { selectionOverride = emptySet() },
            modifier = Modifier.heightIn(min = 48.dp)
        ) { Text(stringResource(R.string.torrent_select_none)) }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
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
                if (file.sizeBytes > 0 && file.progressBytes >= file.sizeBytes) {
                    TextButton(
                        onClick = {
                            openTorrentFile(
                                context, torrent.outputFolder, file.path,
                                onFeedback
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.torrent_open_file_action))
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            vm.updateTorrentFiles(torrent.id, selection.sorted(), selectionMsg)
            selectionOverride = null
        },
        enabled = selection.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    ) {
        Text(stringResource(R.string.torrent_apply_selection))
    }
}

/** Abre arquivo concluído do torrent via FileProvider (pasta do app). */
fun openTorrentFile(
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
fun readTorrentBytes(context: android.content.Context, uri: Uri): ByteArray? =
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
