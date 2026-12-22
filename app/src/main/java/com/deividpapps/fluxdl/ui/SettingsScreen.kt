package com.deividpapps.fluxdl.ui

import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.formatBytes

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: FluxUiState,
    vm: FluxViewModel,
    onChooseFolder: () -> Unit
) {
    val settings = state.settings
    val context = LocalContext.current
    var proxyText by remember(settings.proxy) { mutableStateOf(settings.proxy) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val freeSpace = remember {
        try {
            StatFs(Environment.getExternalStorageDirectory().path).availableBytes
        } catch (_: Exception) {
            -1L
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionCard(title = stringResource(R.string.appearance)) {
            Text(stringResource(R.string.theme_mode), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.themeMode == "SYSTEM",
                    onClick = { vm.updateSettings { it.copy(themeMode = "SYSTEM") } },
                    label = { Text(stringResource(R.string.mode_system)) }
                )
                FilterChip(
                    selected = settings.themeMode == "LIGHT",
                    onClick = { vm.updateSettings { it.copy(themeMode = "LIGHT") } },
                    label = { Text(stringResource(R.string.mode_light)) }
                )
                FilterChip(
                    selected = settings.themeMode == "DARK",
                    onClick = { vm.updateSettings { it.copy(themeMode = "DARK") } },
                    label = { Text(stringResource(R.string.mode_dark)) }
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.accent_color), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                AccentSwatch("VERDE", Color(0xFF66BB8A), stringResource(R.string.accent_green),
                    settings.accent == "VERDE") { vm.updateSettings { it.copy(accent = "VERDE") } }
                AccentSwatch("AZUL", Color(0xFF7AA8FF), stringResource(R.string.accent_blue),
                    settings.accent == "AZUL") { vm.updateSettings { it.copy(accent = "AZUL") } }
                AccentSwatch("ROXO", Color(0xFFB18CFF), stringResource(R.string.accent_purple),
                    settings.accent == "ROXO") { vm.updateSettings { it.copy(accent = "ROXO") } }
                AccentSwatch("AMBAR", Color(0xFFFFC46B), stringResource(R.string.accent_amber),
                    settings.accent == "AMBAR") { vm.updateSettings { it.copy(accent = "AMBAR") } }
            }
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.language), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.language_pt), Modifier.weight(1f))
                Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }

        SectionCard(title = stringResource(R.string.downloads_section)) {
            SwitchRow(
                title = stringResource(R.string.wifi_only),
                subtitle = stringResource(R.string.wifi_only_desc),
                checked = settings.wifiOnly,
                onCheckedChange = { v -> vm.updateSettings { it.copy(wifiOnly = v) } }
            )
            SwitchRow(
                title = stringResource(R.string.auto_resume),
                subtitle = stringResource(R.string.auto_resume_desc),
                checked = settings.autoResume,
                onCheckedChange = { v -> vm.updateSettings { it.copy(autoResume = v) } }
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "${stringResource(R.string.max_concurrent)}: ${settings.maxConcurrent}",
                style = MaterialTheme.typography.labelLarge
            )
            Slider(
                value = settings.maxConcurrent.toFloat(),
                onValueChange = { v ->
                    vm.updateSettings { it.copy(maxConcurrent = v.toInt().coerceIn(1, 8)) }
                },
                valueRange = 1f..8f,
                steps = 6
            )
            Text(
                "${stringResource(R.string.default_connections)}: ${settings.defaultConnections}",
                style = MaterialTheme.typography.labelLarge
            )
            Slider(
                value = settings.defaultConnections.toFloat(),
                onValueChange = { v ->
                    vm.updateSettings { it.copy(defaultConnections = v.toInt().coerceIn(1, 32)) }
                },
                valueRange = 1f..32f,
                steps = 30
            )
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.global_speed_limit), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val options = listOf(
                    0L to stringResource(R.string.unlimited),
                    512L * 1024 to "512 KB/s",
                    1024L * 1024 to "1 MB/s",
                    5L * 1024 * 1024 to "5 MB/s",
                    10L * 1024 * 1024 to "10 MB/s"
                )
                options.forEach { (bps, label) ->
                    FilterChip(
                        selected = settings.globalSpeedBps == bps,
                        onClick = { vm.updateSettings { it.copy(globalSpeedBps = bps) } },
                        label = { Text(label) }
                    )
                }
            }
        }

        SectionCard(title = stringResource(R.string.connections_section)) {
            OutlinedTextField(
                value = proxyText,
                onValueChange = { proxyText = it },
                label = { Text(stringResource(R.string.proxy)) },
                placeholder = { Text(stringResource(R.string.proxy_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                vm.updateSettings { it.copy(proxy = proxyText.trim()) }
                feedback = context.getString(R.string.save)
            }) {
                Text(stringResource(R.string.save))
            }
            Spacer(Modifier.height(12.dp))
            InfoRow(stringResource(R.string.user_agent), "FluxDL/0.1 (Android; Rust)")
        }

        SectionCard(title = stringResource(R.string.storage_section)) {
            InfoRow(stringResource(R.string.free_space), formatBytes(freeSpace))
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null)
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text(stringResource(R.string.folder), style = MaterialTheme.typography.labelLarge)
                    Text(
                        settings.safTreeUri.ifBlank { stringResource(R.string.folder_default) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = onChooseFolder) {
                    Text(stringResource(R.string.folder))
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    vm.clearCompleted { removed ->
                        feedback = context.getString(R.string.clear_completed_done, removed)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.clear_completed))
            }
        }

        SectionCard(title = stringResource(R.string.notifications_section)) {
            SwitchRow(
                title = stringResource(R.string.notifications_enabled),
                subtitle = stringResource(R.string.notifications_desc),
                checked = settings.notifications,
                onCheckedChange = { v -> vm.updateSettings { it.copy(notifications = v) } }
            )
        }

        SectionCard(title = stringResource(R.string.advanced_section)) {
            Text(stringResource(R.string.about_title), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.about_body),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (feedback != null) {
            Text(feedback!!, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun AccentSwatch(
    key: String,
    color: Color,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(color)
                .then(
                    if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    else Modifier
                )
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(Icons.Filled.Check, contentDescription = label, tint = Color(0xFF101410))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}
