package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.AutomationBlock
import com.deividpapps.fluxdl.data.ItemAutomationMode
import com.deividpapps.fluxdl.data.automationModeFor
import com.deividpapps.fluxdl.data.formatMinuteOfDay

/** Rótulo curto do motivo da espera (card/chip). */
fun automationBlockLabelRes(block: AutomationBlock): Int = when (block) {
    AutomationBlock.WINDOW -> R.string.automation_waiting_window
    AutomationBlock.WIFI -> R.string.automation_waiting_wifi
    AutomationBlock.BATTERY -> R.string.automation_waiting_battery
    AutomationBlock.RETRY -> R.string.automation_waiting_retry
}

/** Explicação da espera com a janela atual (detalhe/card). */
@Composable
fun automationBlockDescription(
    block: AutomationBlock,
    settings: AppSettings
): String = when (block) {
    AutomationBlock.WINDOW -> stringResource(
        R.string.automation_waiting_window_desc,
        formatMinuteOfDay(settings.automationStartMinute),
        formatMinuteOfDay(settings.automationEndMinute)
    )
    AutomationBlock.WIFI ->
        stringResource(R.string.automation_waiting_wifi_desc)
    AutomationBlock.BATTERY ->
        stringResource(R.string.automation_waiting_battery_desc)
    AutomationBlock.RETRY ->
        stringResource(R.string.automation_waiting_retry_desc)
}

/**
 * Agendamento por download: seguir o global, só na janela ou a
 * qualquer hora. Mesmo diálogo no menu do card e no detalhe, para
 * HTTP, torrent, HLS e DASH (lista única).
 */
@Composable
fun AutomationModeDialog(
    itemKey: String,
    settings: AppSettings,
    onSelect: (ItemAutomationMode) -> Unit,
    onDismiss: () -> Unit
) {
    val current = settings.automationModeFor(itemKey)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.automation_per_download)) },
        text = {
            Column {
                AutomationModeRow(
                    title = stringResource(
                        R.string.automation_mode_default
                    ),
                    description = stringResource(
                        R.string.automation_mode_default_desc
                    ),
                    selected = current == ItemAutomationMode.DEFAULT
                ) { onSelect(ItemAutomationMode.DEFAULT) }
                AutomationModeRow(
                    title = stringResource(
                        R.string.automation_mode_scheduled
                    ),
                    description = stringResource(
                        R.string.automation_mode_scheduled_desc,
                        formatMinuteOfDay(
                            settings.automationStartMinute
                        ),
                        formatMinuteOfDay(settings.automationEndMinute)
                    ),
                    selected = current == ItemAutomationMode.SCHEDULED
                ) { onSelect(ItemAutomationMode.SCHEDULED) }
                AutomationModeRow(
                    title = stringResource(
                        R.string.automation_mode_anytime
                    ),
                    description = stringResource(
                        R.string.automation_mode_anytime_desc
                    ),
                    selected = current == ItemAutomationMode.ANYTIME
                ) { onSelect(ItemAutomationMode.ANYTIME) }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.close))
            }
        }
    )
}

@Composable
private fun AutomationModeRow(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.padding(horizontal = 4.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    Spacer(Modifier.height(2.dp))
}
