package com.deividpapps.fluxdl.ui

import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatMinuteOfDay
import com.deividpapps.fluxdl.data.isDashDownloadId
import com.deividpapps.fluxdl.data.isValidProxy
import com.deividpapps.fluxdl.data.maskProxyForDisplay
import com.deividpapps.fluxdl.data.readableFolderName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Subcategorias de Configurações: cada uma abre sua própria tela. */
enum class SettingsCategory(val titleRes: Int, val icon: ImageVector) {
    APPEARANCE(R.string.appearance, Icons.Filled.Palette),
    DOWNLOADS(R.string.downloads_section, Icons.Filled.Download),
    AUTOMATION(R.string.settings_automation, Icons.Filled.Schedule),
    TORRENT(R.string.torrent, Icons.Filled.Hub),
    BROWSER(R.string.settings_browser, Icons.Filled.Language),
    AD_BLOCKER(R.string.settings_adblocker, Icons.Filled.Shield),
    CONNECTIONS(R.string.connections_section, Icons.Filled.SettingsEthernet),
    STORAGE(R.string.storage_section, Icons.Filled.Storage),
    NOTIFICATIONS(R.string.notifications_section, Icons.Filled.Notifications),
    BACKUP(R.string.settings_backup, Icons.Filled.SettingsBackupRestore),
    ABOUT(R.string.settings_about, Icons.Filled.Info)
}

@Composable
fun SettingsScreen(
    state: FluxUiState,
    vm: FluxViewModel,
    category: SettingsCategory?,
    onOpenCategory: (SettingsCategory) -> Unit,
    onChooseFolder: () -> Unit,
    onFeedback: (String) -> Unit
) {
    Crossfade(targetState = category, label = "settingsCategory") { current ->
        when (current) {
            null -> SettingsCategoryList(state, onOpenCategory)
            SettingsCategory.APPEARANCE -> AppearanceSettings(state, vm)
            SettingsCategory.DOWNLOADS -> DownloadsSettings(state, vm)
            SettingsCategory.AUTOMATION -> AutomationSettings(state, vm)
            SettingsCategory.TORRENT -> TorrentSettings(state, vm)
            SettingsCategory.BROWSER -> BrowserSettings(state, vm, onFeedback)
            SettingsCategory.AD_BLOCKER -> AdBlockerSettings(onFeedback)
            SettingsCategory.CONNECTIONS -> ConnectionsSettings(state, vm, onFeedback)
            SettingsCategory.STORAGE -> StorageSettings(state, vm, onChooseFolder, onFeedback)
            SettingsCategory.NOTIFICATIONS -> NotificationsSettings(state, vm)
            SettingsCategory.BACKUP -> BackupSettings(vm)
            SettingsCategory.ABOUT -> AboutSettings()
        }
    }
}

@Composable
internal fun SettingsPage(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        content()
        Spacer(Modifier.height(24.dp))
    }
}

/** Lista limpa de categorias com resumo do valor atual de cada uma. */
@Composable
private fun SettingsCategoryList(
    state: FluxUiState,
    onOpenCategory: (SettingsCategory) -> Unit
) {
    val settings = state.settings
    val themeLabel = stringResource(
        when (settings.themeMode) {
            "LIGHT" -> R.string.mode_light
            "DARK" -> R.string.mode_dark
            else -> R.string.mode_system
        }
    )
    val accentLabel = stringResource(
        when (settings.accent) {
            "AZUL" -> R.string.accent_blue
            "ROXO" -> R.string.accent_purple
            "AMBAR" -> R.string.accent_amber
            else -> R.string.accent_green
        }
    )
    val adBlockState by AdBlockFilterStore.state
        .collectAsStateWithLifecycle()
    val summaries = mapOf(
        SettingsCategory.APPEARANCE to "$themeLabel • $accentLabel",
        SettingsCategory.DOWNLOADS to (
            stringResource(
                if (settings.wifiOnly) {
                    R.string.settings_wifi_only_on
                } else {
                    R.string.settings_any_network
                }
            ) + " • " + stringResource(
                R.string.settings_simultaneous, settings.maxConcurrent
            )
            ),
        SettingsCategory.AUTOMATION to when {
            settings.automationEnabled -> stringResource(
                R.string.settings_automation_summary_window,
                formatMinuteOfDay(settings.automationStartMinute),
                formatMinuteOfDay(settings.automationEndMinute)
            )
            settings.batteryGuardEnabled -> stringResource(
                R.string.settings_automation_summary_battery,
                settings.batteryThresholdPercent
            )
            else -> stringResource(
                R.string.settings_automation_summary_off
            )
        },
        SettingsCategory.TORRENT to stringResource(
            if (settings.torrentSeed) {
                R.string.torrent_seed_summary_on
            } else {
                R.string.torrent_seed_summary_off
            }
        ),
        SettingsCategory.BROWSER to stringResource(
            if (settings.browserDesktopMode) {
                R.string.settings_desktop_on
            } else {
                R.string.settings_desktop_off
            }
        ),
        SettingsCategory.AD_BLOCKER to if (!adBlockState.enabled) {
            stringResource(R.string.adblocker_summary_off)
        } else {
            stringResource(
                R.string.adblocker_summary_on,
                adBlockState.publishedListCount,
                adBlockState.publishedRuleCount
            )
        },
        SettingsCategory.CONNECTIONS to maskProxyForDisplay(settings.proxy).ifBlank {
            stringResource(R.string.settings_proxy_direct)
        },
        SettingsCategory.STORAGE to readableFolderName(
            settings.safTreeUri, stringResource(R.string.folder_default)
        ),
        SettingsCategory.NOTIFICATIONS to stringResource(
            if (settings.notifications) {
                R.string.settings_notifications_on
            } else {
                R.string.settings_notifications_off
            }
        ),
        SettingsCategory.BACKUP to stringResource(
            R.string.settings_backup_summary
        ),
        SettingsCategory.ABOUT to "FluxDL 0.1.0"
    )
    SettingsPage {
        SectionCard(title = null) {
            SettingsCategory.entries.forEachIndexed { index, category ->
                if (index > 0) RowDivider()
                val scheme = MaterialTheme.colorScheme
                val (iconContainer, iconContent) = when (category) {
                    SettingsCategory.APPEARANCE, SettingsCategory.BROWSER,
                    SettingsCategory.AD_BLOCKER ->
                        scheme.tertiaryContainer to scheme.onTertiaryContainer
                    SettingsCategory.DOWNLOADS, SettingsCategory.AUTOMATION,
                    SettingsCategory.NOTIFICATIONS ->
                        scheme.primaryContainer to scheme.onPrimaryContainer
                    else -> scheme.secondaryContainer to scheme.onSecondaryContainer
                }
                SettingsRow(
                    title = stringResource(category.titleRes),
                    subtitle = summaries[category],
                    icon = category.icon,
                    showChevron = true,
                    iconContainerColor = iconContainer,
                    iconContentColor = iconContent,
                    onClick = { onOpenCategory(category) }
                )
            }
        }
    }
}

/** Seed/limites do torrent (antes na tela separada de Torrents). */
@Composable
private fun TorrentSettings(state: FluxUiState, vm: FluxViewModel) {
    SettingsPage {
        TorrentIpWarning()
        TorrentSettingsCard(settings = state.settings, vm = vm)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppearanceSettings(state: FluxUiState, vm: FluxViewModel) {
    val settings = state.settings
    SettingsPage {
        SectionCard(title = stringResource(R.string.appearance_preview)) {
            AppearancePreview()
        }
        SectionCard(title = stringResource(R.string.theme_mode)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "SYSTEM" to R.string.mode_system,
                    "LIGHT" to R.string.mode_light,
                    "DARK" to R.string.mode_dark
                ).forEach { (mode, labelRes) ->
                    FilterChip(
                        selected = settings.themeMode == mode,
                        onClick = { vm.updateSettings { it.copy(themeMode = mode) } },
                        leadingIcon = if (settings.themeMode == mode) {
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
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
        SectionCard(title = stringResource(R.string.accent_color)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                listOf(
                    "VERDE" to R.string.accent_green,
                    "AZUL" to R.string.accent_blue,
                    "ROXO" to R.string.accent_purple,
                    "AMBAR" to R.string.accent_amber
                ).forEach { (accent, labelRes) ->
                    AccentSwatch(
                        color = accentColorFor(accent),
                        label = stringResource(labelRes),
                        selected = settings.accent == accent
                    ) { vm.updateSettings { it.copy(accent = accent) } }
                }
            }
        }
        SectionCard(title = stringResource(R.string.language)) {
            // Sem seletor próprio: o app segue a lista de idiomas
            // do aparelho pela resolução de recursos do Android.
            // O idioma em uso vem do marcador resolvido
            // (ui_language_code: pt em values/, en em values-en/),
            // nunca do primeiro idioma do aparelho — francês +
            // inglês resolve inglês, e locales[0] diria português.
            // A linha mostra o idioma em uso, sem fingir uma
            // escolha que não existe aqui.
            val englishUi =
                stringResource(R.string.ui_language_code) == "en"
            SettingsRow(
                title = stringResource(
                    if (englishUi) {
                        R.string.language_en
                    } else {
                        R.string.language_pt
                    }
                ),
                subtitle = stringResource(
                    R.string.language_follows_system
                ),
                trailing = {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            )
        }
    }
}

@Composable
private fun AccentSwatch(
    color: Color,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val scaleState = animateFloatAsState(
        targetValue = if (selected) 1.08f else 1f,
        animationSpec = tween(180),
        label = "accentSwatchScale"
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                // Escala lida na fase de desenho: sem recomposição por frame.
                .graphicsLayer {
                    scaleX = scaleState.value
                    scaleY = scaleState.value
                }
                .size(52.dp)
                .clip(CircleShape)
                .background(color)
                .then(
                    if (selected) {
                        Modifier.border(
                            3.dp, MaterialTheme.colorScheme.onSurface, CircleShape
                        )
                    } else {
                        Modifier
                    }
                )
                // Sempre rotulada pro TalkBack (selecionada ou não), com
                // papel de radio e estado selecionado anunciado.
                .semantics(mergeDescendants = true) {
                    contentDescription = label
                }
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = AccentSwatchCheckColor
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        // Rótulo visual só: quem anuncia pro TalkBack é o radio acima,
        // senão o nome da cor é lido duas vezes.
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}

/**
 * Slider com commit ao soltar, sem perder o valor: estado salvável
 * sobrevive à rotação no meio do arrasto e o dispose (rotação/saída da
 * tela antes do fim do gesto) comita se o valor local difere do
 * persistido. Commit repetido é inofensivo (diff de settings ignora
 * update sem mudança).
 */
@Composable
private fun PersistedSlider(
    value: Float,
    persisted: Int,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    onCommit: (Int) -> Unit
) {
    var dragging by rememberSaveable { mutableStateOf(false) }
    val latestValue by rememberUpdatedState(value)
    val latestPersisted by rememberUpdatedState(persisted)
    val latestCommit by rememberUpdatedState(onCommit)
    // Mudança externa (ex.: commit do dispose após rotação) reflete no
    // slider quando não há arrasto em curso.
    LaunchedEffect(persisted) {
        if (!dragging && value.toInt() != persisted) {
            onValueChange(persisted.toFloat())
        }
    }
    // Rotação no meio do arrasto restaura dragging=true sem gesto
    // nenhum em curso (o dispose já comitou o valor): sem resetar, o
    // ressync acima ficava travado até o próximo arrasto completo.
    // Roda depois do efeito de persisted na primeira composição, que
    // ainda vê dragging=true e não atropela o valor restaurado antes
    // de o commit do dispose refletir em persisted.
    LaunchedEffect(Unit) {
        if (dragging) dragging = false
    }
    DisposableEffect(Unit) {
        onDispose {
            val local = latestValue.toInt()
            if (local != latestPersisted) latestCommit(local)
        }
    }
    Slider(
        value = value,
        onValueChange = {
            dragging = true
            onValueChange(it)
        },
        onValueChangeFinished = {
            dragging = false
            val local = value.toInt()
            if (local != persisted) onCommit(local)
        },
        valueRange = valueRange,
        steps = steps
    )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun DownloadsSettings(state: FluxUiState, vm: FluxViewModel) {
    val settings = state.settings
    SettingsPage {
        SectionCard(title = stringResource(R.string.downloads_section)) {
            SettingsRow(
                title = stringResource(R.string.wifi_only),
                subtitle = stringResource(R.string.wifi_only_desc),
                trailing = {
                    Switch(
                        checked = settings.wifiOnly,
                        onCheckedChange = { v ->
                            vm.updateSettings { it.copy(wifiOnly = v) }
                        }
                    )
                }
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.auto_resume),
                subtitle = stringResource(R.string.auto_resume_desc),
                trailing = {
                    Switch(
                        checked = settings.autoResume,
                        onCheckedChange = { v ->
                            vm.updateSettings { it.copy(autoResume = v) }
                        }
                    )
                }
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.clipboard_capture),
                subtitle = stringResource(R.string.clipboard_capture_desc),
                trailing = {
                    Switch(
                        checked = settings.clipboardCapture,
                        onCheckedChange = { v ->
                            vm.updateSettings { it.copy(clipboardCapture = v) }
                        }
                    )
                }
            )
            if (settings.ignoredClipboardHashes.isNotEmpty()) {
                RowDivider()
                SettingsRow(
                    title = stringResource(
                        R.string.clipboard_ignored_count,
                        settings.ignoredClipboardHashes.size
                    ),
                    subtitle = null,
                    trailing = {
                        androidx.compose.material3.TextButton(
                            onClick = { vm.clearIgnoredClipboardLinks() },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.clipboard_ignored_clear))
                        }
                    }
                )
            }
        }
        SectionCard(title = stringResource(R.string.connections)) {
            // Estado local durante o arrasto; salvar+FFI só ao soltar
            // (antes: prefs + setLimits + recomposição geral por passo).
            var maxConcurrentLocal by rememberSaveable {
                mutableFloatStateOf(settings.maxConcurrent.toFloat())
            }
            SliderLabel(
                label = stringResource(R.string.max_concurrent),
                value = maxConcurrentLocal.toInt().toString()
            )
            PersistedSlider(
                value = maxConcurrentLocal,
                persisted = settings.maxConcurrent,
                valueRange = 1f..8f,
                steps = 6,
                onValueChange = { maxConcurrentLocal = it },
                onCommit = { v ->
                    vm.updateSettings { it.copy(maxConcurrent = v.coerceIn(1, 8)) }
                }
            )
            Spacer(Modifier.height(8.dp))
            var connectionsLocal by rememberSaveable {
                mutableFloatStateOf(settings.defaultConnections.toFloat())
            }
            SliderLabel(
                label = stringResource(R.string.default_connections),
                value = connectionsLocal.toInt().toString()
            )
            PersistedSlider(
                value = connectionsLocal,
                persisted = settings.defaultConnections,
                valueRange = 1f..32f,
                steps = 30,
                onValueChange = { connectionsLocal = it },
                onCommit = { v ->
                    vm.updateSettings {
                        it.copy(defaultConnections = v.coerceIn(1, 32))
                    }
                }
            )
        }
        SectionCard(title = stringResource(R.string.global_speed_limit)) {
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
                        leadingIcon = if (settings.globalSpeedBps == bps) {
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
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

/**
 * Automação: janela recorrente + bateria (o somente Wi-Fi mora em
 * Downloads e vale junto). Limites de OEM/economia declarados na
 * própria tela, sem promessa de pontualidade.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutomationSettings(state: FluxUiState, vm: FluxViewModel) {
    val settings = state.settings
    var pickingStart by rememberSaveable { mutableStateOf<Boolean?>(null) }
    SettingsPage {
        SectionCard(title = stringResource(R.string.settings_automation)) {
            SettingsRow(
                title = stringResource(R.string.automation_window),
                subtitle = stringResource(
                    R.string.automation_window_desc
                ),
                trailing = {
                    Switch(
                        checked = settings.automationEnabled,
                        onCheckedChange = { v ->
                            vm.updateSettings {
                                it.copy(automationEnabled = v)
                            }
                        }
                    )
                }
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.automation_window_start),
                subtitle = formatMinuteOfDay(
                    settings.automationStartMinute
                ),
                showChevron = true,
                onClick = { pickingStart = true }
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.automation_window_end),
                subtitle = formatMinuteOfDay(
                    settings.automationEndMinute
                ),
                showChevron = true,
                onClick = { pickingStart = false }
            )
            val overnight = settings.automationStartMinute >
                settings.automationEndMinute
            val allDay = settings.automationStartMinute ==
                settings.automationEndMinute
            if (overnight || allDay) {
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(
                        if (allDay) {
                            R.string.automation_window_all_day
                        } else {
                            R.string.automation_window_overnight
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        SectionCard(title = stringResource(R.string.automation_battery)) {
            SettingsRow(
                title = stringResource(R.string.automation_battery),
                subtitle = stringResource(
                    R.string.automation_battery_desc
                ),
                trailing = {
                    Switch(
                        checked = settings.batteryGuardEnabled,
                        onCheckedChange = { v ->
                            vm.updateSettings {
                                it.copy(batteryGuardEnabled = v)
                            }
                        }
                    )
                }
            )
            Spacer(Modifier.height(8.dp))
            var thresholdLocal by rememberSaveable {
                mutableFloatStateOf(
                    settings.batteryThresholdPercent.toFloat()
                )
            }
            SliderLabel(
                label = stringResource(
                    R.string.automation_battery_threshold,
                    thresholdLocal.toInt()
                ),
                value = stringResource(
                    R.string.percent_value, thresholdLocal.toInt()
                )
            )
            PersistedSlider(
                value = thresholdLocal,
                persisted = settings.batteryThresholdPercent,
                valueRange = 5f..80f,
                steps = 14,
                onValueChange = { thresholdLocal = it },
                onCommit = { v ->
                    vm.updateSettings {
                        it.copy(
                            batteryThresholdPercent = v.coerceIn(5, 80)
                        )
                    }
                }
            )
        }
        NoticeBanner(
            stringResource(R.string.automation_wifi_note),
            NoticeKind.INFO
        )
        NoticeBanner(
            stringResource(R.string.automation_limits),
            NoticeKind.INFO
        )
    }
    pickingStart?.let { isStart ->
        val initial = if (isStart) {
            settings.automationStartMinute
        } else {
            settings.automationEndMinute
        }
        val pickerState = rememberTimePickerState(
            initialHour = initial / 60,
            initialMinute = initial % 60,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { pickingStart = null },
            title = {
                Text(
                    stringResource(
                        if (isStart) {
                            R.string.automation_window_start
                        } else {
                            R.string.automation_window_end
                        }
                    )
                )
            },
            text = { TimePicker(state = pickerState) },
            confirmButton = {
                Button(
                    onClick = {
                        val minute = pickerState.hour * 60 +
                            pickerState.minute
                        vm.updateSettings {
                            if (isStart) {
                                it.copy(automationStartMinute = minute)
                            } else {
                                it.copy(automationEndMinute = minute)
                            }
                        }
                        pickingStart = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pickingStart = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun BrowserSettings(
    state: FluxUiState,
    vm: FluxViewModel,
    onFeedback: (String) -> Unit
) {
    val settings = state.settings
    val historyCount = remember(settings.browserHistory) {
        decodeBrowserHistory(settings.browserHistory).size
    }
    val clearedMsg = stringResource(R.string.settings_history_cleared)
    val context = LocalContext.current
    var showClearConfirm by rememberSaveable { mutableStateOf(false) }
    SettingsPage {
        SectionCard(title = stringResource(R.string.settings_browser)) {
            SettingsRow(
                title = stringResource(R.string.browser_desktop_mode),
                subtitle = stringResource(
                    if (settings.browserDesktopMode) {
                        R.string.settings_desktop_on
                    } else {
                        R.string.settings_desktop_off
                    }
                ),
                icon = Icons.Filled.Language,
                trailing = {
                    Switch(
                        checked = settings.browserDesktopMode,
                        onCheckedChange = { vm.setBrowserDesktopMode(it) }
                    )
                }
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.browser_history),
                subtitle = when (historyCount) {
                    0 -> stringResource(R.string.browser_history_empty)
                    1 -> stringResource(R.string.settings_history_count_one)
                    else -> stringResource(
                        R.string.settings_history_count_many, historyCount
                    )
                },
                icon = Icons.Filled.History
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                // Destrutivo nunca em 1 toque: confirma nomeando o que
                // apaga, igual aos pontos dentro do navegador.
                onClick = { showClearConfirm = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.browser_clear_history))
            }
        }
    }
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = {
                Text(stringResource(R.string.browser_clear_data_title))
            },
            text = {
                Text(stringResource(R.string.browser_clear_data_message))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        // Histórico + cookies/storage/cache de verdade
                        // (WebViews vivas do navegador limpam junto pelo
                        // cache global; sessão de site cai).
                        vm.clearBrowserHistory()
                        clearBrowserWebData(context, emptyList())
                        onFeedback(clearedMsg)
                    }
                ) {
                    Text(
                        stringResource(R.string.browser_clear_data_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun ConnectionsSettings(
    state: FluxUiState,
    vm: FluxViewModel,
    onFeedback: (String) -> Unit
) {
    val settings = state.settings
    var proxyText by remember(settings.proxy) { mutableStateOf(settings.proxy) }
    var proxyError by remember { mutableStateOf(false) }
    val savedMsg = stringResource(R.string.settings_saved)
    SettingsPage {
        SectionCard(title = stringResource(R.string.proxy)) {
            OutlinedTextField(
                value = proxyText,
                onValueChange = {
                    proxyText = it
                    proxyError = false
                },
                label = { Text(stringResource(R.string.proxy)) },
                placeholder = { Text(stringResource(R.string.proxy_hint)) },
                singleLine = true,
                isError = proxyError,
                supportingText = if (proxyError) {
                    { Text(stringResource(R.string.proxy_invalid)) }
                } else {
                    null
                },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    // "Salvo" com proxy inválido só falhava no próximo
                    // download, longe daqui: validar antes de gravar.
                    if (!isValidProxy(proxyText)) {
                        proxyError = true
                        return@Button
                    }
                    vm.updateSettings { it.copy(proxy = proxyText.trim()) }
                    onFeedback(savedMsg)
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Text(stringResource(R.string.save))
            }
        }
        SectionCard(title = stringResource(R.string.connections_section)) {
            InfoRow(stringResource(R.string.user_agent), "FluxDL/0.1 (Android; Rust)")
        }
    }
}

@Composable
private fun StorageSettings(
    state: FluxUiState,
    vm: FluxViewModel,
    onChooseFolder: () -> Unit,
    onFeedback: (String) -> Unit
) {
    val settings = state.settings
    val storageStats by produceState(initialValue = -1L to -1L) {
        value = withContext(Dispatchers.IO) {
            try {
                val stat = StatFs(Environment.getExternalStorageDirectory().path)
                stat.availableBytes to stat.totalBytes
            } catch (_: Exception) {
                -1L to -1L
            }
        }
    }
    val freeSpace = storageStats.first
    SettingsPage {
        SectionCard(title = stringResource(R.string.storage_section)) {
            SettingsRow(
                title = stringResource(R.string.folder),
                subtitle = readableFolderName(
                    settings.safTreeUri, stringResource(R.string.folder_default)
                ),
                icon = Icons.Filled.FolderOpen,
                showChevron = true,
                onClick = onChooseFolder
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.free_space),
                subtitle = formatBytes(freeSpace),
                icon = Icons.Filled.Storage
            )
            if (freeSpace >= 0 && storageStats.second > 0) {
                val used = (storageStats.second - freeSpace).coerceAtLeast(0)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { used.toFloat() / storageStats.second.toFloat() },
                    modifier = Modifier.fillMaxWidth().height(8.dp)
                        .clip(MaterialTheme.shapes.small)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(
                        R.string.storage_used,
                        formatBytes(used), formatBytes(storageStats.second)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        SectionCard(title = stringResource(R.string.clear_completed)) {
            // Destrutivo de verdade (apaga os ARQUIVOS concluídos):
            // nunca em um toque só, e nomeando quantos são.
            var showClearCompletedConfirm by rememberSaveable { mutableStateOf(false) }
            // Conta cada tipo: o ViewModel apaga também HLS e DASH
            // concluídos com os arquivos — a confirmação nomeia
            // cada um (DASH não conta como HLS).
            val completedHttp = state.downloads.count { it.isFinished }
            val completedDash = state.segmentDownloads.count {
                it.isFinished && isDashDownloadId(it.id)
            }
            val completedSegments = state.segmentDownloads.count {
                it.isFinished && !isDashDownloadId(it.id)
            }
            val completedTorrents =
                state.torrents.count { it.status == "FINISHED" }
            val completedCount = completedHttp + completedSegments +
                completedDash + completedTorrents
            val emptyMsg = stringResource(R.string.clear_completed_empty)
            OutlinedButton(
                onClick = {
                    if (completedCount == 0) {
                        onFeedback(emptyMsg)
                    } else {
                        showClearCompletedConfirm = true
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.clear_completed))
            }
            if (showClearCompletedConfirm) {
                AlertDialog(
                    onDismissRequest = { showClearCompletedConfirm = false },
                    title = {
                        Text(stringResource(R.string.clear_completed_title))
                    },
                    text = {
                        Text(
                            stringResource(
                                R.string.clear_completed_message,
                                completedCount,
                                completedHttp,
                                completedSegments,
                                completedTorrents,
                                completedDash
                            )
                        )
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                showClearCompletedConfirm = false
                                vm.clearCompleted(emptyMsg) { summary ->
                                    if (summary != null) onFeedback(summary)
                                }
                            },
                            colors = androidx.compose.material3.ButtonDefaults
                                .buttonColors(
                                    containerColor =
                                        MaterialTheme.colorScheme.error,
                                    contentColor =
                                        MaterialTheme.colorScheme.onError
                                )
                        ) {
                            Text(stringResource(R.string.delete))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { showClearCompletedConfirm = false }
                        ) {
                            Text(stringResource(R.string.cancel))
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun NotificationsSettings(state: FluxUiState, vm: FluxViewModel) {
    val settings = state.settings
    SettingsPage {
        SectionCard(title = stringResource(R.string.notifications_section)) {
            SettingsRow(
                title = stringResource(R.string.notifications_enabled),
                subtitle = stringResource(R.string.notifications_desc),
                icon = Icons.Filled.Notifications,
                trailing = {
                    Switch(
                        checked = settings.notifications,
                        onCheckedChange = { v ->
                            vm.updateSettings { it.copy(notifications = v) }
                        }
                    )
                }
            )
        }
    }
}

@Composable
private fun AboutSettings() {
    SettingsPage {
        SectionCard(title = stringResource(R.string.about_title)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = Icons.Filled.Download,
                    contentDescription = null,
                    size = 56.dp
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    text = "FluxDL",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(12.dp))
            InfoRow(stringResource(R.string.settings_version), "0.1.0")
            InfoRow(
                stringResource(R.string.settings_engine),
                stringResource(R.string.settings_engine_value)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.about_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Rótulo de slider com valor atual em pill (leitura rápida, fonte grande ok). */
@Composable
private fun SliderLabel(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f)
        )
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = MaterialTheme.shapes.small
        ) {
            Text(
                value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

/** Miniatura viva do tema/accent atuais: card, progresso e botão de exemplo. */
@Composable
private fun AppearancePreview() {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        // Prévia decorativa: nada aqui é anunciável (o progresso de 65%
        // é fictício e não pode ir pro TalkBack como download real).
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = Icons.Filled.Download,
                    contentDescription = null,
                    size = 40.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "FluxDL",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.status_downloading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusChip("DOWNLOADING")
            }
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(
                progress = { 0.65f },
                modifier = Modifier.fillMaxWidth().height(8.dp)
                    .clip(MaterialTheme.shapes.small)
            )
            Spacer(Modifier.height(12.dp))
            // Pill decorativa (não é botão de verdade: nada focável na prévia).
            Surface(
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = MaterialTheme.shapes.extraLarge
            ) {
                Text(
                    stringResource(R.string.new_download),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
            }
        }
    }
}
