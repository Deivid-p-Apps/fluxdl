package com.deividpapps.fluxdl.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.extensionFromUrl
import com.deividpapps.fluxdl.data.fileNameFromUrl
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.headersToText
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.invalidHeaderLine
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.parseHeadersText
import com.deividpapps.fluxdl.data.resolveProbeOutcome
import com.deividpapps.fluxdl.data.schemeFromUrl
import com.deividpapps.fluxdl.data.shouldApplyProbeResult
import kotlinx.coroutines.launch
import org.json.JSONObject

private enum class ScheduleOption(val labelRes: Int, val delayMs: Long) {
    NOW(R.string.now, 0L),
    IN_1H(R.string.in_1h, 3_600_000L),
    IN_3H(R.string.in_3h, 10_800_000L)
}

/** Folha inferior "Novo download": link, nome, pasta, conexões, prioridade, agenda. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun NewDownloadSheet(
    vm: FluxViewModel,
    settings: com.deividpapps.fluxdl.data.AppSettings,
    initialUrl: String,
    onDismiss: () -> Unit,
    initialFileName: String? = null,
    initialHeaders: Map<String, String> = emptyMap(),
    initialNameFromDisposition: Boolean = false,
    cookieProvider: (String) -> String? = { null },
    autoProbe: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    var url by remember(initialUrl, initialFileName) { mutableStateOf(initialUrl) }
    var fileName by remember(initialUrl, initialFileName) {
        mutableStateOf(
            initialFileName?.takeIf { it.isNotBlank() } ?: fileNameFromUrl(initialUrl)
        )
    }
    var nameEdited by remember(initialUrl, initialFileName) {
        mutableStateOf(!initialFileName.isNullOrBlank())
    }
    // true apenas quando o usuário digitou/colou um nome manualmente.
    var userEditedName by remember(initialUrl, initialFileName) {
        mutableStateOf(false)
    }
    var connections by remember { mutableFloatStateOf(settings.defaultConnections.toFloat()) }
    var priority by remember { mutableIntStateOf(0) }
    var schedule by remember { mutableStateOf(ScheduleOption.NOW) }
    var sha by remember { mutableStateOf("") }
    var headersText by remember(initialUrl, initialFileName, initialHeaders) {
        mutableStateOf(headersToText(initialHeaders))
    }
    var probing by remember { mutableStateOf(false) }
    var probeInfo by remember { mutableStateOf<String?>(null) }
    var localError by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    // Em autoProbe=true o botão Adicionar aguarda o probe terminar (ou falhar).
    var probeResolved by remember(initialUrl, autoProbe) {
        mutableStateOf(!autoProbe || initialUrl.isBlank())
    }
    val rangesYes = stringResource(R.string.ranges_yes)
    val rangesNo = stringResource(R.string.ranges_no)
    val sizeDetectedFmt = stringResource(R.string.size_detected)
    val probeDetailsFmt = stringResource(R.string.probe_details)
    val invalidUrlMsg = stringResource(R.string.invalid_url)
    val searchingMsg = stringResource(R.string.searching)
    val probeFailedFmt = stringResource(R.string.probe_failed)
    val addFailedFmt = stringResource(R.string.add_failed)
    val invalidHeaderFmt = stringResource(R.string.invalid_header)
    val isManifest = extensionFromUrl(url) == "m3u8" || extensionFromUrl(url) == "mpd"

    LaunchedEffect(url) {
        if (!nameEdited && url.isNotBlank()) {
            fileName = fileNameFromUrl(url)
        }
    }

    fun reportError(message: String) {
        localError = message
        probeInfo = null
        scope.launch { scrollState.animateScrollTo(0) }
    }

    fun runProbe() {
        if (probing) return
        val trimmed = url.trim()
        if (!isHttpUrl(trimmed)) {
            probeResolved = true
            reportError(invalidUrlMsg)
            return
        }
        val badHeader = invalidHeaderLine(headersText)
        if (badHeader != null) {
            probeResolved = true
            reportError(invalidHeaderFmt.format(badHeader))
            return
        }
        localError = null
        probeInfo = null
        probing = true
        val headersAtStart = headersText
        scope.launch {
            val result = vm.probeResult(trimmed, parseHeadersText(headersText))
            probing = false
            probeResolved = true
            result.onSuccess { info ->
                // Descarta resultado obsoleto se o usuário mudou a URL no meio.
                if (shouldApplyProbeResult(url, trimmed)) {
                    val finalUrl = info.finalUrl.trim()
                        .takeIf { it.isNotEmpty() } ?: trimmed
                    val managerCookie = try {
                        cookieProvider(finalUrl)
                    } catch (_: Exception) {
                        null
                    }
                    val jarCookies = probeCookiesForUrl(info.cookiesJson, finalUrl)
                    val resolution = resolveProbeOutcome(
                        initialUrl = trimmed,
                        currentFileName = fileName,
                        userEditedName = userEditedName,
                        currentHeadersText = headersAtStart,
                        finalUrl = finalUrl,
                        contentDisposition = info.contentDisposition,
                        cookieForFinalHost = managerCookie,
                        probeCookies = jarCookies,
                        nameFromDisposition = initialNameFromDisposition
                    )
                    url = resolution.url
                    if (headersText == headersAtStart) {
                        headersText = resolution.headersText
                    }
                    if (!userEditedName) {
                        fileName = resolution.fileName
                        // Evita que LaunchedEffect(url) sobrescreva o nome resolvido.
                        nameEdited = true
                    }
                    val size = formatBytes(info.totalBytes)
                    val ranges = if (info.supportsRanges) rangesYes else rangesNo
                    val mime = info.contentType
                        ?.substringBefore(';')
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                    probeInfo = if (mime != null) {
                        probeDetailsFmt.format(size, ranges, mime)
                    } else {
                        sizeDetectedFmt.format(size, ranges)
                    }
                }
            }.onFailure { t ->
                reportError(probeFailedFmt.format(t.message ?: t.javaClass.simpleName))
            }
        }
    }

    LaunchedEffect(initialUrl, autoProbe) {
        if (autoProbe && initialUrl.isNotBlank()) {
            runProbe()
        }
    }

    fun pasteFromClipboard() {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip: ClipData? = cm?.primaryClip
            val text = clip?.getItemAt(0)?.coerceToText(context)?.toString()
            if (!text.isNullOrBlank()) {
                url = text.trim()
                nameEdited = false
                userEditedName = false
            }
        } catch (_: Exception) {
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                stringResource(R.string.new_download),
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(Modifier.height(14.dp))

            OutlinedTextField(
                value = url,
                onValueChange = { url = it; localError = null; probeInfo = null },
                label = { Text(stringResource(R.string.link_url)) },
                placeholder = { Text(stringResource(R.string.link_hint)) },
                trailingIcon = {
                    IconButton(onClick = { pasteFromClipboard() }) {
                        Icon(Icons.Filled.ContentPaste, contentDescription = stringResource(R.string.paste))
                    }
                },
                singleLine = false,
                modifier = Modifier.fillMaxWidth()
            )

            if (isManifest) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.hls_manifest_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (localError != null) {
                Spacer(Modifier.height(6.dp))
                Text(localError!!, color = MaterialTheme.colorScheme.error)
            }
            if (probeInfo != null) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Info, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        probeInfo!!,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            TextButton(
                enabled = !probing && url.isNotBlank(),
                onClick = { runProbe() }
            ) {
                if (probing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (probing) searchingMsg else stringResource(R.string.fetch_info))
            }

            OutlinedTextField(
                value = fileName,
                onValueChange = {
                    fileName = it
                    nameEdited = true
                    userEditedName = true
                },
                label = { Text(stringResource(R.string.file_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null)
                Column(Modifier.padding(start = 10.dp)) {
                    Text(stringResource(R.string.folder), style = MaterialTheme.typography.labelLarge)
                    Text(
                        if (settings.safTreeUri.isNotBlank()) settings.safTreeUri
                        else stringResource(R.string.folder_default),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                "${stringResource(R.string.connections)}: ${connections.toInt()}",
                style = MaterialTheme.typography.labelLarge
            )
            Slider(
                value = connections,
                onValueChange = { connections = it },
                valueRange = 1f..32f,
                steps = 30
            )

            Text(stringResource(R.string.priority), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = priority == -1,
                    onClick = { priority = -1 },
                    label = { Text(stringResource(R.string.priority_low)) }
                )
                FilterChip(
                    selected = priority == 0,
                    onClick = { priority = 0 },
                    label = { Text(stringResource(R.string.priority_normal)) }
                )
                FilterChip(
                    selected = priority == 1,
                    onClick = { priority = 1 },
                    label = { Text(stringResource(R.string.priority_high)) }
                )
            }

            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.schedule), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ScheduleOption.entries.forEach { option ->
                    FilterChip(
                        selected = schedule == option,
                        onClick = { schedule = option },
                        label = { Text(stringResource(option.labelRes)) }
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.advanced), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = sha,
                onValueChange = { sha = it },
                label = { Text(stringResource(R.string.optional_sha256)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = headersText,
                onValueChange = { headersText = it },
                label = { Text(stringResource(R.string.custom_headers)) },
                placeholder = { Text(stringResource(R.string.custom_headers_hint)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2
            )

            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.cancel))
                }
                Button(
                    enabled = !adding && (probeResolved || !autoProbe),
                    onClick = {
                        val trimmed = url.trim()
                        if (!isHttpUrl(trimmed)) {
                            reportError(invalidUrlMsg)
                            return@Button
                        }
                        val badHeader = invalidHeaderLine(headersText)
                        if (badHeader != null) {
                            reportError(invalidHeaderFmt.format(badHeader))
                            return@Button
                        }
                        localError = null
                        adding = true
                        scope.launch {
                            val scheduledAt = if (schedule.delayMs > 0) {
                                System.currentTimeMillis() + schedule.delayMs
                            } else {
                                0L
                            }
                            val result = vm.addDownloadResult(
                                url = trimmed,
                                fileName = fileName.ifBlank { fileNameFromUrl(trimmed) },
                                connections = connections.toInt().coerceIn(1, 32),
                                priority = priority,
                                perItemSpeedBps = 0L,
                                expectedSha256 = sha.ifBlank { null },
                                headers = parseHeadersText(headersText),
                                scheduledAtMs = scheduledAt,
                                proxy = null
                            )
                            adding = false
                            result.onSuccess { onDismiss() }.onFailure { t ->
                                reportError(addFailedFmt.format(t.message ?: t.javaClass.simpleName))
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        if (autoProbe && !probeResolved) searchingMsg
                        else stringResource(R.string.add)
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * Extrai do cookies_json (host -> nome -> {value, secure, path, expires_at})
 * os cookies aplicáveis à URL final (host exato, Secure/Path/expiração).
 */
private fun probeCookiesForUrl(
    cookiesJson: String,
    url: String,
    nowSecs: Long = System.currentTimeMillis() / 1000
): Map<String, String> {
    if (cookiesJson.isBlank()) return emptyMap()
    val host = hostFromUrl(url) ?: return emptyMap()
    val scheme = schemeFromUrl(url) ?: return emptyMap()
    val path = try {
        Uri.parse(url).path ?: "/"
    } catch (_: Exception) {
        "/"
    }
    return try {
        val root = JSONObject(cookiesJson)
        val hostObj = root.optJSONObject(host) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = hostObj.keys()
        while (keys.hasNext()) {
            val name = keys.next()
            val obj = hostObj.optJSONObject(name) ?: continue
            val value = obj.optString("value", "")
            val secure = obj.optBoolean("secure", false)
            val cookiePath = obj.optString("path", "/").ifBlank { "/" }
            val hasExp = obj.has("expires_at") && !obj.isNull("expires_at")
            val expiresAt = if (hasExp) obj.optLong("expires_at") else null
            if (secure && scheme == "http") continue
            if (expiresAt != null && nowSecs >= expiresAt) continue
            if (!path.startsWith(cookiePath)) continue
            out[name] = value
        }
        out
    } catch (_: Exception) {
        emptyMap()
    }
}
