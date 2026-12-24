package com.deividpapps.fluxdl.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.BackupError
import com.deividpapps.fluxdl.data.BackupPreview
import com.deividpapps.fluxdl.data.BackupSettingChange
import com.deividpapps.fluxdl.data.BackupSettingValue
import com.deividpapps.fluxdl.data.backupPreviewFavoriteSummary
import com.deividpapps.fluxdl.data.formatMinuteOfDay
import com.deividpapps.fluxdl.data.formatSpeed
import com.deividpapps.fluxdl.data.hostFromUrl
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Backup/restauração via SAF. O estado (prévia pendente, operação
 * em curso, feedback) mora no ViewModel: sair da tela ou rotacionar
 * não perde prévia nem resultado, e o feedback aparece pelo
 * Snackbar do app onde o usuário estiver (FluxApp coleta).
 * Lista de filtros baixa só depois do sim (nunca sozinho); lista
 * HTTP fica pra instalação manual com a confirmação de lá.
 */
@Composable
internal fun BackupSettings(vm: FluxViewModel) {
    val backupState by vm.backupState.collectAsStateWithLifecycle()

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) vm.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) vm.importBackup(uri)
    }

    SettingsPage {
        SectionCard(title = stringResource(R.string.settings_backup)) {
            Text(
                text = stringResource(R.string.backup_desc),
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(12.dp))
            NoticeBanner(
                text = stringResource(R.string.backup_excluded),
                kind = NoticeKind.INFO
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    // Valida tamanho/roundtrip ANTES do seletor:
                    // grande demais recusa sem criar/truncar arquivo.
                    vm.requestBackupExport {
                        val stamp = SimpleDateFormat(
                            "yyyyMMdd-HHmm", Locale.US
                        ).format(Date())
                        exportLauncher.launch(
                            "fluxdl-backup-$stamp.json"
                        )
                    }
                },
                enabled = !backupState.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Icon(Icons.Filled.FileUpload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.backup_export),
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    importLauncher.launch(
                        arrayOf(
                            "application/json",
                            "text/plain",
                            "application/octet-stream"
                        )
                    )
                },
                enabled = !backupState.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Icon(Icons.Filled.FileDownload, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.backup_import),
                    textAlign = TextAlign.Center
                )
            }
            if (backupState.busy) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(
                            if (backupState.restoring) {
                                R.string.backup_restoring_lists
                            } else {
                                R.string.backup_working
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }

    backupState.pendingImport?.let { pending ->
        AlertDialog(
            onDismissRequest = { vm.dismissBackupPreview() },
            title = {
                Text(stringResource(R.string.backup_preview_title))
            },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = stringResource(
                            R.string.backup_preview_intro
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(12.dp))
                    BackupPreviewLines(pending.preview)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { vm.confirmBackupRestore() },
                    enabled = !backupState.busy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.backup_restore_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { vm.dismissBackupPreview() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

/** Texto humano do feedback de backup (o FluxApp exibe). Parcial é
 *  parcial: o que falhou é nomeado, nunca escondido num "pronto". */
internal fun backupFeedbackText(
    context: Context,
    event: BackupFeedbackEvent
): String = when (event.kind) {
    BackupFeedbackKind.EXPORTED ->
        context.getString(R.string.backup_exported)
    BackupFeedbackKind.EXPORT_FAILED ->
        context.getString(R.string.backup_export_failed)
    BackupFeedbackKind.EXPORT_TOO_LARGE ->
        context.getString(R.string.backup_export_too_large)
    BackupFeedbackKind.IMPORT_FAILED ->
        context.getString(R.string.backup_import_failed)
    BackupFeedbackKind.DECODE_ERROR -> context.getString(
        when (event.error) {
            BackupError.NOT_BACKUP -> R.string.backup_error_not_backup
            BackupError.UNSUPPORTED_VERSION -> R.string.backup_error_version
            BackupError.TOO_LARGE -> R.string.backup_error_too_large
            else -> R.string.backup_error_malformed
        }
    )
    BackupFeedbackKind.RESTORED -> {
        val outcome = event.outcome
        if (outcome == null || outcome.fullyApplied) {
            context.getString(R.string.backup_restored)
        } else {
            val parts = mutableListOf<String>()
            parts += context.getString(
                if (outcome.settingsApplied) {
                    R.string.backup_restored_settings_ok
                } else {
                    R.string.backup_restored_settings_failed
                }
            )
            if (!outcome.togglesApplied) {
                parts += context.getString(
                    R.string.backup_restored_toggles_failed
                )
            }
            if (outcome.listsDownloaded > 0) {
                parts += context.getString(
                    R.string.backup_restored_lists_downloaded,
                    outcome.listsDownloaded
                )
            }
            if (outcome.listsFailedNames.isNotEmpty()) {
                parts += context.getString(
                    R.string.backup_restored_lists_failed,
                    outcome.listsFailedNames.joinToString(", ")
                )
            }
            if (outcome.renamedChangesFailed > 0) {
                parts += context.getString(
                    R.string.backup_restored_renamed_failed,
                    outcome.renamedChangesFailed
                )
            }
            if (outcome.enabledChangesFailed > 0) {
                parts += context.getString(
                    R.string.backup_restored_enabled_failed,
                    outcome.enabledChangesFailed
                )
            }
            if (outcome.httpPendingNames.isNotEmpty()) {
                parts += context.getString(
                    R.string.backup_restored_http_pending,
                    outcome.httpPendingNames.joinToString(", ")
                )
            }
            if (outcome.skippedNames.isNotEmpty()) {
                parts += context.getString(
                    R.string.backup_restored_skipped,
                    outcome.skippedNames.joinToString(", ")
                )
            }
            parts.joinToString(" ")
        }
    }
}

@Composable
private fun backupSettingValueText(
    key: String,
    value: BackupSettingValue
): String = when (value) {
    is BackupSettingValue.Bool -> stringResource(
        if (value.value) {
            R.string.torrent_seed_value_on
        } else {
            R.string.torrent_seed_value_off
        }
    )
    is BackupSettingValue.Number -> when {
        key.endsWith("Bps") && value.value == 0L ->
            stringResource(R.string.unlimited)
        key.endsWith("Bps") -> formatSpeed(value.value)
        key == "automationStartMinute" ||
            key == "automationEndMinute" ->
            formatMinuteOfDay(value.value.toInt())
        key == "batteryThresholdPercent" -> stringResource(
            R.string.percent_value, value.value.toInt()
        )
        else -> value.value.toString()
    }
    is BackupSettingValue.Text -> stringResource(
        when (key to value.value) {
            "themeMode" to "LIGHT" -> R.string.mode_light
            "themeMode" to "DARK" -> R.string.mode_dark
            "themeMode" to "SYSTEM" -> R.string.mode_system
            "accent" to "AZUL" -> R.string.accent_blue
            "accent" to "ROXO" -> R.string.accent_purple
            "accent" to "AMBAR" -> R.string.accent_amber
            "accent" to "VERDE" -> R.string.accent_green
            else -> R.string.mode_system
        }
    )
}

@Composable
private fun backupSettingLabel(key: String): String = stringResource(
    when (key) {
        "themeMode" -> R.string.backup_setting_theme
        "accent" -> R.string.backup_setting_accent
        "wifiOnly" -> R.string.backup_setting_wifi
        "maxConcurrent" -> R.string.backup_setting_concurrent
        "defaultConnections" -> R.string.backup_setting_connections
        "globalSpeedBps" -> R.string.backup_setting_speed
        "notifications" -> R.string.backup_setting_notifications
        "autoResume" -> R.string.backup_setting_auto_resume
        "browserDesktopMode" -> R.string.backup_setting_desktop
        "torrentSeed" -> R.string.backup_setting_torrent_seed
        "torrentDownloadBps" -> R.string.backup_setting_torrent_download
        "torrentUploadBps" -> R.string.backup_setting_torrent_upload
        "torrentSeedRatioCapX100" ->
            R.string.backup_setting_torrent_seed_ratio
        "torrentSeedTimeCapMinutes" ->
            R.string.backup_setting_torrent_seed_time
        "torrentMaxActiveDownloads" ->
            R.string.backup_setting_torrent_max_active
        "automationEnabled" -> R.string.backup_setting_automation
        "automationStartMinute" ->
            R.string.backup_setting_automation_start
        "automationEndMinute" -> R.string.backup_setting_automation_end
        "batteryGuardEnabled" -> R.string.backup_setting_battery_guard
        "batteryThresholdPercent" ->
            R.string.backup_setting_battery_threshold
        else -> R.string.backup_setting_clipboard
    }
)

@Composable
private fun BackupPreviewLines(preview: BackupPreview) {
    val lines = mutableListOf<String>()
    val nothingAtAll = !preview.hasAnyChange &&
        preview.filterListsHttpPending.isEmpty() &&
        preview.filterListsSkippedOverLimit.isEmpty() &&
        preview.droppedFavorites + preview.droppedFilterLists == 0
    if (nothingAtAll) {
        lines += stringResource(R.string.backup_preview_no_changes)
    }
    // Configurações com valor e direção, uma por linha.
    if (preview.settingsChanges.isEmpty()) {
        lines += stringResource(R.string.backup_preview_settings_none)
    } else {
        for (change: BackupSettingChange in preview.settingsChanges) {
            lines += stringResource(
                R.string.backup_preview_setting_change,
                backupSettingLabel(change.key),
                backupSettingValueText(change.key, change.current),
                backupSettingValueText(change.key, change.backup)
            )
        }
    }
    // Favoritos: contagem, nomes que entram/saem, renomeados, ordem.
    lines += stringResource(
        R.string.backup_preview_favorites,
        preview.favoritesCurrent,
        preview.favoritesBackup,
        preview.favoritesAdded.size,
        preview.favoritesRemoved.size
    )
    if (preview.favoritesAdded.isNotEmpty()) {
        lines += stringResource(
            R.string.backup_preview_favorites_added,
            preview.favoritesAdded.joinToString(", ") { favorite ->
                val summary = backupPreviewFavoriteSummary(favorite.url)
                if (summary == favorite.name) {
                    favorite.name
                } else {
                    "${favorite.name} ($summary)"
                }
            }
        )
    }
    if (preview.favoritesRemoved.isNotEmpty()) {
        lines += stringResource(
            R.string.backup_preview_favorites_removed,
            // Quem sai com domínio+caminho resumido (sem token):
            // nome sozinho não distingue homônimos do mesmo site.
            preview.favoritesRemoved.joinToString(", ") { favorite ->
                val summary = backupPreviewFavoriteSummary(favorite.url)
                if (summary == favorite.name) {
                    favorite.name
                } else {
                    "${favorite.name} ($summary)"
                }
            }
        )
    }
    for (rename in preview.favoritesRenamed) {
        lines += stringResource(
            R.string.backup_preview_favorite_renamed,
            rename.currentName,
            rename.backupName,
            backupPreviewFavoriteSummary(rename.url)
        )
    }
    if (preview.favoritesOrderChanged) {
        lines += stringResource(R.string.backup_preview_favorites_order)
    }
    // Bloqueador com direção.
    preview.adBlockEnabledChange?.let { backupValue ->
        lines += stringResource(
            R.string.backup_preview_adblock_change,
            stringResource(
                if (backupValue) {
                    R.string.torrent_seed_value_off
                } else {
                    R.string.torrent_seed_value_on
                }
            ),
            stringResource(
                if (backupValue) {
                    R.string.torrent_seed_value_on
                } else {
                    R.string.torrent_seed_value_off
                }
            )
        )
    }
    preview.adBlockBuiltinEnabledChange?.let { backupValue ->
        lines += stringResource(
            R.string.backup_preview_adblock_builtin_change,
            stringResource(
                if (backupValue) {
                    R.string.torrent_seed_value_off
                } else {
                    R.string.torrent_seed_value_on
                }
            ),
            stringResource(
                if (backupValue) {
                    R.string.torrent_seed_value_on
                } else {
                    R.string.torrent_seed_value_off
                }
            )
        )
    }
    // Listas com nome e domínio, separadas por destino.
    for (list in preview.filterListsToInstall) {
        lines += stringResource(
            R.string.backup_preview_list_install,
            list.name,
            hostFromUrl(list.url) ?: list.url
        )
    }
    for (list in preview.filterListsHttpPending) {
        lines += stringResource(
            R.string.backup_preview_list_http,
            list.name,
            hostFromUrl(list.url) ?: list.url
        )
    }
    for (change in preview.filterListsEnabledChanges) {
        lines += stringResource(
            R.string.backup_preview_list_enabled_change,
            change.list.name,
            hostFromUrl(change.list.url) ?: change.list.url,
            stringResource(
                if (change.currentEnabled) {
                    R.string.torrent_seed_value_on
                } else {
                    R.string.torrent_seed_value_off
                }
            ),
            stringResource(
                if (change.list.enabled) {
                    R.string.torrent_seed_value_on
                } else {
                    R.string.torrent_seed_value_off
                }
            )
        )
    }
    for (rename in preview.filterListsRenamed) {
        lines += stringResource(
            R.string.backup_preview_list_renamed,
            rename.currentName,
            rename.list.name,
            hostFromUrl(rename.list.url) ?: rename.list.url
        )
    }
    // "Continuam como estão" só pra quem de fato não muda: lista
    // com ativada/nome mudando já foi declarada acima.
    val changedListUrls = (
        preview.filterListsEnabledChanges.map { it.list.url } +
            preview.filterListsRenamed.map { it.list.url }
        ).toSet()
    val unchangedInstalled =
        preview.filterListsAlreadyInstalled - changedListUrls.size
    if (unchangedInstalled > 0) {
        lines += stringResource(
            R.string.backup_preview_lists_existing,
            unchangedInstalled
        )
    }
    for (list in preview.filterListsSkippedOverLimit) {
        lines += stringResource(
            R.string.backup_preview_list_over_limit,
            list.name,
            hostFromUrl(list.url) ?: list.url
        )
    }
    val dropped = preview.droppedFavorites + preview.droppedFilterLists
    if (dropped > 0) {
        lines += stringResource(R.string.backup_preview_dropped, dropped)
    }
    lines.forEach { line ->
        Row(Modifier.padding(vertical = 4.dp)) {
            Text(
                text = "•",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
