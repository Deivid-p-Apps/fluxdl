package com.deividpapps.fluxdl.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.CapturedLink
import com.deividpapps.fluxdl.data.CapturedLinkKind
import com.deividpapps.fluxdl.data.MAX_IMPORT_LINKS
import com.deividpapps.fluxdl.data.MAX_IMPORT_TEXT_CHARS
import com.deividpapps.fluxdl.data.extractAllLinks
import com.deividpapps.fluxdl.data.isExistingIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Captura sem fricção na tela: banner do clipboard inteligente, folha
 * de importar links (colar/.txt com prévia e seleção) e diálogo de
 * exportar. Rótulo exibido é sempre o seguro (`CapturedLink.label`):
 * query/token/userinfo nunca aparecem aqui.
 */

/** Banner discreto "Link copiado: host/arquivo — Baixar / Ignorar". */
@Composable
fun ClipboardOfferBanner(
    link: CapturedLink,
    onDownload: () -> Unit,
    onIgnore: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            // TalkBack anuncia o banner sem roubar o foco.
            .semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (link.kind == CapturedLinkKind.MAGNET) {
                        Icons.Filled.Hub
                    } else {
                        Icons.Filled.Link
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.clipboard_link_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1
                    )
                    Text(
                        link.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(
                            R.string.clipboard_dismiss
                        )
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onIgnore,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.clipboard_ignore))
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onDownload,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.clipboard_download))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImportLinksSheet(
    initialText: String,
    initialDeselectedHashes: Set<String>?,
    initialTruncatedNotice: Boolean,
    existingDedupeKeys: Set<String>,
    pendingFailedCount: Int = 0,
    onSaveState: (String, Set<String>?, Boolean) -> Unit,
    onDismiss: () -> Unit,
    onAddHttpBatch: (List<String>) -> Unit,
    onOpenMagnet: (String) -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(initialText) }
    // Seleção como DESMARCADOS por HASH (nunca chave com token):
    // editar o texto preserva o que foi desmarcado e link novo entra
    // marcado. null = nunca tocou: "já existe" nasce desmarcado sem
    // persistir esse derivado como decisão explícita.
    var deselectedHashes by remember {
        mutableStateOf<Set<String>?>(initialDeselectedHashes)
    }
    var truncatedNotice by remember { mutableStateOf(initialTruncatedNotice) }
    // Extração vinculada ao texto+flag que a gerou: Add/seleção ficam
    // desabilitados enquanto ela não corresponde ao texto atual
    // (debounce não pode adicionar a lista anterior). Inicial síncrona
    // só para texto pequeno; grande nasce stale e resolve em Default
    // uma vez só, sem duplicar a varredura.
    var extractionFor by remember {
        mutableStateOf(
            if (initialText.length <= 20_000) {
                (initialText to initialTruncatedNotice) to extractAllLinks(
                    initialText, inputTruncated = initialTruncatedNotice
                )
            } else {
                null
            }
        )
    }
    val extractionStale = extractionFor?.first != (text to truncatedNotice)
    val extraction = extractionFor?.second
        ?: com.deividpapps.fluxdl.data.LinkExtraction(emptyList(), 0, false)
    LaunchedEffect(text, truncatedNotice) {
        if (!extractionStale) return@LaunchedEffect
        if (text.length > 20_000) {
            kotlinx.coroutines.delay(200)
        }
        val key = text to truncatedNotice
        val result = withContext(Dispatchers.Default) {
            extractAllLinks(key.first, inputTruncated = key.second)
        }
        extractionFor = key to result
    }
    val httpLinks = extraction.links.filter { it.kind == CapturedLinkKind.HTTP }
    val magnetLinks = extraction.links.filter { it.kind == CapturedLinkKind.MAGNET }
    val existingHttpHashes = httpLinks
        .filter { it.isExistingIn(existingDedupeKeys) }
        .map { it.hash }.toSet()
    val deselected = deselectedHashes ?: existingHttpHashes
    val selectedHttp = httpLinks.filter { it.hash !in deselected }

    fun saveState() {
        onSaveState(text, deselectedHashes, truncatedNotice)
    }

    /** Substituição completa (colar/arquivo): flag recalculada. */
    fun applyText(newText: String, forceTruncated: Boolean = false) {
        truncatedNotice = forceTruncated ||
            newText.length > MAX_IMPORT_TEXT_CHARS
        text = newText.take(MAX_IMPORT_TEXT_CHARS)
    }

    /**
     * Edição manual: flag de corte é STICKY — editar um caractere não
     * pode revalidar a candidata que foi cortada no meio. Só limpar
     * tudo ou substituir o texto reseta.
     */
    fun editText(newText: String) {
        // Colar por cima (selecionar tudo + colar) é substituição,
        // não edição: flag reseta. Edição pequena mantém sticky.
        truncatedNotice = if (
            com.deividpapps.fluxdl.data.isWholesaleReplacement(text, newText)
        ) {
            newText.length > MAX_IMPORT_TEXT_CHARS
        } else {
            (truncatedNotice && newText.isNotEmpty()) ||
                newText.length > MAX_IMPORT_TEXT_CHARS
        }
        text = newText.take(MAX_IMPORT_TEXT_CHARS)
    }

    val fileFailed = stringResource(R.string.import_file_failed)
    val clipboardEmpty = stringResource(R.string.import_clipboard_empty)
    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val content = withContext(Dispatchers.IO) {
                readImportText(context, uri)
            }
            if (content == null) {
                onFeedback(fileFailed)
            } else {
                applyText(content.first, forceTruncated = content.second)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            saveState()
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        // Folha inteira rolável (paisagem/fonte grande): Adicionar
        // nunca fica inalcançável.
        LazyColumn(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            item {
                Text(
                    stringResource(R.string.import_links),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.import_links_desc),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (pendingFailedCount > 0) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(
                            R.string.import_failed_queued,
                            pendingFailedCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { editText(it) },
                    label = { Text(stringResource(R.string.import_paste_hint)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp, max = 160.dp),
                    minLines = 3,
                    maxLines = 6
                )
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val clip = readClipboardText(context)
                            if (clip.isNullOrBlank()) {
                                onFeedback(clipboardEmpty)
                            } else {
                                applyText(clip)
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Filled.ContentPaste, contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.import_paste_clipboard))
                    }
                    OutlinedButton(
                        onClick = {
                            fileLauncher.launch(
                                arrayOf(
                                    "text/plain", "text/*",
                                    "application/octet-stream"
                                )
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Filled.Description, contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.import_choose_file))
                    }
                }
            }

            if (text.isNotBlank()) {
                item {
                    Spacer(Modifier.height(14.dp))
                    if (extractionStale) {
                        Text(
                            stringResource(R.string.import_extracting),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (extraction.links.isEmpty()) {
                        Text(
                            stringResource(R.string.import_none_found),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            stringResource(
                                R.string.import_found_summary,
                                extraction.links.size,
                                httpLinks.size, magnetLinks.size
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (extraction.duplicatesRemoved > 0) {
                            Text(
                                stringResource(
                                    R.string.import_duplicates_removed,
                                    extraction.duplicatesRemoved
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (extraction.truncated || truncatedNotice) {
                            Text(
                                stringResource(
                                    R.string.import_truncated,
                                    MAX_IMPORT_LINKS, MAX_IMPORT_TEXT_CHARS
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (httpLinks.isNotEmpty()) {
                            Row {
                                TextButton(
                                    enabled = !extractionStale,
                                    onClick = { deselectedHashes = emptySet() },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.import_select_all
                                        )
                                    )
                                }
                                TextButton(
                                    enabled = !extractionStale,
                                    onClick = {
                                        deselectedHashes = httpLinks
                                            .map { it.hash }.toSet()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.import_select_none
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                items(httpLinks, key = { it.dedupeKey }) { link ->
                    val checked = link.hash !in deselected
                    val alreadyExists = link.isExistingIn(existingDedupeKeys)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = checked,
                                enabled = !extractionStale,
                                role = Role.Checkbox
                            ) { now ->
                                deselectedHashes = if (now) {
                                    deselected - link.hash
                                } else {
                                    deselected + link.hash
                                }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Filled.Download, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                link.label,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val notes = listOfNotNull(
                                if (alreadyExists) {
                                    stringResource(
                                        R.string.import_already_exists
                                    )
                                } else {
                                    null
                                },
                                if ('?' in link.value) {
                                    stringResource(
                                        R.string.import_link_params
                                    )
                                } else {
                                    null
                                }
                            )
                            if (notes.isNotEmpty()) {
                                Text(
                                    notes.joinToString(" • "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                items(magnetLinks, key = { it.dedupeKey }) { link ->
                    // Mesmo dedupe do HTTP: magnet já na lista é
                    // marcado, não oferecido como se fosse novo.
                    val alreadyExists = link.isExistingIn(existingDedupeKeys)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Hub, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                link.label,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (alreadyExists) {
                                Text(
                                    stringResource(
                                        R.string.import_already_exists
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        val openDesc = stringResource(
                            R.string.import_magnet_open, link.label
                        )
                        TextButton(
                            enabled = !extractionStale,
                            onClick = {
                                saveState()
                                onOpenMagnet(link.value)
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = openDesc }
                        ) {
                            Text(stringResource(R.string.torrent))
                        }
                    }
                }
                if (magnetLinks.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.import_magnet_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item {
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            saveState()
                            onDismiss()
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            saveState()
                            onAddHttpBatch(selectedHttp.map { it.value })
                        },
                        enabled = selectedHttp.isNotEmpty() &&
                            !extractionStale,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                R.string.import_add_selected,
                                selectedHttp.size
                            )
                        )
                    }
                }
            }
        }
    }
}

/** Confirmação de exportação: destino é escolha do usuário, com aviso. */
@Composable
fun ExportLinksDialog(
    linkCount: Int,
    exportText: String,
    // Exportação é só de links HTTP (snapshot do torrent não traz
    // magnet/trackers e a fonte HLS guardada é só exibível, sem
    // token): quem fica fora é dito na tela, nunca omitido.
    excludedTorrentCount: Int = 0,
    excludedSegmentCount: Int = 0,
    onDismiss: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val copied = stringResource(R.string.export_copied)
    val exportTitle = stringResource(R.string.export_links_title)
    val shareFailed = stringResource(R.string.share_failed)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.export_links_title)) },
        text = {
            Column {
                Text(stringResource(R.string.export_links_desc, linkCount))
                if (excludedTorrentCount > 0) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(
                            R.string.export_torrents_excluded,
                            excludedTorrentCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (excludedSegmentCount > 0) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(
                            R.string.export_hls_excluded,
                            excludedSegmentCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, exportText)
                    }
                    try {
                        context.startActivity(
                            Intent.createChooser(
                                intent,
                                exportTitle
                            )
                        )
                        onDismiss()
                    } catch (_: Exception) {
                        // Falhou: diálogo fica aberto para copiar.
                        onFeedback(shareFailed)
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(stringResource(R.string.export_share)) }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(
                            Context.CLIPBOARD_SERVICE
                        ) as? ClipboardManager
                        try {
                            if (cm == null) throw IllegalStateException()
                            cm.setPrimaryClip(
                                ClipData.newPlainText("FluxDL", exportText)
                            )
                            onFeedback(copied)
                            onDismiss()
                        } catch (_: Exception) {
                            // Lista grande pode estourar o Binder.
                            onFeedback(shareFailed)
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.export_copy)) }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.cancel)) }
            }
        }
    )
}

private fun readClipboardText(context: Context): String? = try {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
        as? ClipboardManager
    if (cm?.hasPrimaryClip() == true && (cm.primaryClip?.itemCount ?: 0) > 0) {
        cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
    } else {
        null
    }
} catch (_: Exception) {
    null
}

/**
 * Lê o .txt escolhido com teto de bytes: arquivo gigante/binário não
 * entra na memória nem vira texto lixo na prévia. UTF-16 com BOM
 * (Bloco de Notas) é decodificado; binário disfarçado é recusado.
 * null = não deu.
 */
private fun readImportText(
    context: Context,
    uri: Uri
): Pair<String, Boolean>? = try {
    context.contentResolver.openInputStream(uri)?.use { input ->
        val maxBytes = MAX_IMPORT_TEXT_CHARS * 2
        val buffer = ByteArray(maxBytes + 1)
        var total = 0
        while (total <= maxBytes) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        val truncatedBytes = total > maxBytes
        val bytes = buffer.copyOf(minOf(total, maxBytes))
        val decoded = when {
            bytes.size >= 2 &&
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                String(bytes, Charsets.UTF_16LE)
            bytes.size >= 2 &&
                bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes, Charsets.UTF_16BE)
            bytes.count { it == 0.toByte() } > 8 -> null
            else -> String(bytes, Charsets.UTF_8)
        }
        decoded?.let { it to truncatedBytes }
    }
} catch (_: Exception) {
    null
}
