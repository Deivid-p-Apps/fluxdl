package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.LinkRefreshDecision
import com.deividpapps.fluxdl.data.LinkRefreshReason
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.data.containsRedactedMarker
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.isHttpUrl

private enum class UpdateLinkStep { INPUT, CHECKING, VERDICT, APPLYING }

/**
 * Atualizar link guiado (HTTP): colar o link novo, conferir no
 * servidor (probe) e só então trocar — mantendo o progresso apenas
 * com prova de mesmo arquivo (tamanho + ETag/Last-Modified).
 * Divergência/sem prova mostra o risco e oferece recomeçar do
 * zero; nunca mistura versões em silêncio. Torrent/HLS/DASH não
 * têm este fluxo (a tela nem oferece; o motivo está nas strings).
 */
@Composable
fun UpdateLinkDialog(
    item: UiDownload,
    vm: FluxViewModel,
    onDismiss: () -> Unit
) {
    var text by remember(item.id) { mutableStateOf(item.url) }
    var step by remember(item.id) { mutableStateOf(UpdateLinkStep.INPUT) }
    var check by remember(item.id) {
        mutableStateOf<LinkRefreshCheck?>(null)
    }
    val trimmed = text.trim()
    // O snapshot exibe a URL com segredos mascarados (***): salvar
    // essa versão destruiria o token real — motivo sob o campo.
    val masked = containsRedactedMarker(trimmed)
    val valid = isHttpUrl(trimmed) && !masked
    val verdict = check?.verdict
    val active = item.status == "DOWNLOADING" ||
        item.status == "VERIFYING"

    AlertDialog(
        onDismissRequest = {
            if (step != UpdateLinkStep.CHECKING &&
                step != UpdateLinkStep.APPLYING
            ) {
                onDismiss()
            }
        },
        title = { Text(stringResource(R.string.update_link)) },
        text = {
            Column {
                when (step) {
                    UpdateLinkStep.INPUT -> {
                        Text(
                            stringResource(R.string.update_link_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            label = {
                                Text(stringResource(R.string.new_link))
                            },
                            isError = trimmed.isNotEmpty() && !valid,
                            supportingText = when {
                                masked -> {
                                    {
                                        Text(
                                            stringResource(
                                                R.string.masked_link
                                            )
                                        )
                                    }
                                }
                                trimmed.isNotEmpty() &&
                                    !isHttpUrl(trimmed) -> {
                                    {
                                        Text(
                                            stringResource(
                                                R.string.invalid_url
                                            )
                                        )
                                    }
                                }
                                else -> null
                            },
                            singleLine = false,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    UpdateLinkStep.CHECKING,
                    UpdateLinkStep.APPLYING -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                stringResource(
                                    R.string.update_link_checking
                                ),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    UpdateLinkStep.VERDICT -> {
                        val result = check
                        if (result == null || verdict == null) {
                            Text(
                                stringResource(
                                    R.string.update_link_probe_failed,
                                    ""
                                )
                            )
                        } else when (verdict.decision) {
                            LinkRefreshDecision.SAFE_KEEP -> {
                                Text(
                                    stringResource(
                                        R.string.update_link_safe_title
                                    ),
                                    style = MaterialTheme.typography
                                        .titleMedium
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    if (verdict.reason ==
                                        LinkRefreshReason.NO_PROGRESS
                                    ) {
                                        stringResource(
                                            R.string
                                                .update_link_no_progress_desc
                                        )
                                    } else {
                                        stringResource(
                                            R.string
                                                .update_link_safe_desc,
                                            formatBytes(
                                                item.downloadedBytes
                                            )
                                        )
                                    },
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant
                                )
                            }
                            LinkRefreshDecision.RISK_RESTART -> {
                                Text(
                                    stringResource(
                                        R.string.update_link_risk_title
                                    ),
                                    style = MaterialTheme.typography
                                        .titleMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    when (verdict.reason) {
                                        LinkRefreshReason.SIZE_CHANGED ->
                                            stringResource(
                                                R.string
                                                    .update_link_risk_size,
                                                formatBytes(
                                                    result.probeTotalBytes
                                                ),
                                                formatBytes(
                                                    item.totalBytes
                                                )
                                            )
                                        LinkRefreshReason
                                            .VALIDATOR_CHANGED ->
                                            stringResource(
                                                R.string
                                                    .update_link_risk_validator
                                            )
                                        LinkRefreshReason.NO_VALIDATOR ->
                                            stringResource(
                                                R.string
                                                    .update_link_risk_no_validator
                                            )
                                        LinkRefreshReason.SIZE_UNKNOWN ->
                                            stringResource(
                                                R.string
                                                    .update_link_risk_size_unknown
                                            )
                                        LinkRefreshReason.NO_RANGES ->
                                            stringResource(
                                                R.string
                                                    .update_link_risk_no_ranges
                                            )
                                        else -> stringResource(
                                            R.string
                                                .update_link_risk_no_validator
                                        )
                                    },
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    if (active) {
                                        stringResource(
                                            R.string
                                                .update_link_active_restart,
                                            formatBytes(
                                                item.downloadedBytes
                                            )
                                        )
                                    } else {
                                        stringResource(
                                            R.string
                                                .update_link_restart_desc,
                                            formatBytes(
                                                item.downloadedBytes
                                            )
                                        )
                                    },
                                    style = MaterialTheme.typography
                                        .bodyMedium
                                )
                            }
                            LinkRefreshDecision.REFUSE -> {
                                Text(
                                    stringResource(
                                        R.string
                                            .update_link_probe_failed,
                                        result.errorText ?: ""
                                    ),
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (step) {
                UpdateLinkStep.INPUT -> {
                    Button(
                        onClick = {
                            step = UpdateLinkStep.CHECKING
                            vm.checkLinkRefresh(item, trimmed) { result ->
                                check = result
                                step = UpdateLinkStep.VERDICT
                            }
                        },
                        enabled = valid,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .padding(start = 8.dp)
                    ) {
                        Text(stringResource(R.string.update_link_check))
                    }
                }
                UpdateLinkStep.VERDICT -> {
                    when (verdict?.decision) {
                        LinkRefreshDecision.SAFE_KEEP -> {
                            Button(
                                onClick = {
                                    step = UpdateLinkStep.APPLYING
                                    vm.applyLinkRefresh(
                                        item.id, trimmed,
                                        restartFromZero = false
                                    ) { ok ->
                                        if (ok) {
                                            onDismiss()
                                        } else {
                                            step = UpdateLinkStep.INPUT
                                        }
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    stringResource(
                                        R.string
                                            .update_link_keep_progress
                                    )
                                )
                            }
                        }
                        LinkRefreshDecision.RISK_RESTART -> {
                            Button(
                                onClick = {
                                    step = UpdateLinkStep.APPLYING
                                    vm.applyLinkRefresh(
                                        item.id, trimmed,
                                        restartFromZero = true
                                    ) { ok ->
                                        if (ok) {
                                            onDismiss()
                                        } else {
                                            step = UpdateLinkStep.INPUT
                                        }
                                    }
                                },
                                enabled = !active,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme
                                        .colorScheme.error,
                                    contentColor = MaterialTheme
                                        .colorScheme.onError
                                ),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    stringResource(
                                        R.string.update_link_restart
                                    )
                                )
                            }
                        }
                        else -> Unit
                    }
                }
                else -> Unit
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (step == UpdateLinkStep.VERDICT) {
                        step = UpdateLinkStep.INPUT
                        check = null
                    } else {
                        onDismiss()
                    }
                },
                enabled = step != UpdateLinkStep.CHECKING &&
                    step != UpdateLinkStep.APPLYING,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    stringResource(
                        if (step == UpdateLinkStep.VERDICT) {
                            R.string.update_link_back
                        } else {
                            R.string.cancel
                        }
                    )
                )
            }
        }
    )
}
