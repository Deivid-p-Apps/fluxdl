package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatDuration
import com.deividpapps.fluxdl.data.formatSpeed
import com.deividpapps.fluxdl.data.maskSensitiveHeaders
import org.json.JSONObject

@Composable
fun DetailsScreen(
    state: FluxUiState,
    vm: FluxViewModel,
    downloadId: String,
    onOpenFile: (UiDownload) -> Unit
) {
    val item = state.downloads.firstOrNull { it.id == downloadId }
    LaunchedEffect(downloadId) { vm.loadChunkMap(downloadId) }

    if (item == null) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator()
        }
        return
    }

    var showUpdate by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var deleteFile by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard(title = item.fileName) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryBadge(item.category)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    StatusChip(item.status)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${formatBytes(item.downloadedBytes)} / ${formatBytes(item.totalBytes)}" +
                            " • %.1f%%".format(item.percent),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            SegmentedProgress(item, height = 12.dp)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "${formatSpeed(item.speedBps)} • ${formatDuration(item.etaSeconds)}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${item.connectionsActive}/${item.connections} " +
                        stringResource(R.string.current_connections).substringBefore(" /"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            item.error?.let { err ->
                Spacer(Modifier.height(8.dp))
                Text(err, color = MaterialTheme.colorScheme.error)
            }
            item.message?.let { msg ->
                Spacer(Modifier.height(4.dp))
                Text(msg, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        SectionCard(title = stringResource(R.string.connection_map)) {
            SpeedLineGraph(state.histories[item.id].orEmpty(), Modifier.padding(bottom = 8.dp))
            val chunks = state.chunks
            if (chunks.isEmpty()) {
                Text(
                    text = if (item.segmentsTotal > 0) {
                        "${item.segmentsDone}/${item.segmentsTotal}"
                    } else {
                        "—"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (chunk in chunks) {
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
            }
        }

        SectionCard(title = stringResource(R.string.details)) {
            InfoRow(stringResource(R.string.url), item.url)
            InfoRow(
                stringResource(R.string.folder),
                item.outputUri ?: item.outputPath ?: "—"
            )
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
            if (item.scheduledAtMs > 0) {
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
            Text(
                text = item.logText.ifBlank { stringResource(R.string.no_log) },
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Ações com hierarquia: uma primária, secundárias tonais, excluir
        // em cor de erro (nada de sopa de botões com o mesmo peso).
        when (item.status) {
            "DOWNLOADING", "VERIFYING", "QUEUED", "SCHEDULED" -> {
                Button(onClick = { vm.pause(item.id) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Pause, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.pause))
                }
            }
            "PAUSED", "FAILED" -> {
                Button(onClick = { vm.resume(item.id) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.resume))
                }
            }
            "COMPLETED" -> {
                Button(onClick = { onOpenFile(item) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.OpenInNew, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.open_file))
                }
            }
            else -> Unit
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { showUpdate = true }, modifier = Modifier.weight(1f)) {
                Icon(
                    Icons.Filled.Link,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.update_link))
            }
            FilledTonalButton(onClick = { vm.retry(item.id) }, modifier = Modifier.weight(1f)) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.retry))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item.status != "COMPLETED" && item.status != "CANCELLED") {
                OutlinedButton(onClick = { vm.cancel(item.id) }, modifier = Modifier.weight(1f)) {
                    Icon(
                        Icons.Filled.Cancel,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cancel))
                }
            }
            OutlinedButton(
                onClick = { showDelete = true },
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.delete))
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showUpdate) {
        UpdateLinkDialog(
            initialUrl = item.url,
            onDismiss = { showUpdate = false },
            onConfirm = { newUrl ->
                vm.updateUrl(item.id, newUrl)
                showUpdate = false
            }
        )
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text(stringResource(R.string.delete)) },
            text = {
                Column {
                    Text(item.fileName)
                    Spacer(Modifier.height(8.dp))
                    DeleteFileCheckboxRow(deleteFile) { deleteFile = it }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        vm.delete(item.id, deleteFile)
                        showDelete = false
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

private fun parseHeaders(json: String): List<Pair<String, String>> {
    return try {
        val obj = JSONObject(json)
        obj.keys().asSequence().sorted().map { key -> key to obj.optString(key) }.toList()
    } catch (_: Exception) {
        if (json.isBlank() || json == "{}") emptyList() else listOf("headers" to json)
    }
}
