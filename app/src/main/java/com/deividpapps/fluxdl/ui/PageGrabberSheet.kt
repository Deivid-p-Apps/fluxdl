package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.GrabberItem
import com.deividpapps.fluxdl.data.GrabberKind
import com.deividpapps.fluxdl.data.GrabberResult
import com.deividpapps.fluxdl.data.MAX_GRABBER_ITEMS
import com.deividpapps.fluxdl.data.MAX_GRABBER_SCAN
import com.deividpapps.fluxdl.data.filterGrabberItems
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.grabberKindCounts
import com.deividpapps.fluxdl.data.grabberSelectAll
import com.deividpapps.fluxdl.data.grabberToggleKind

/**
 * Coletor de página: lista o que a página expõe, com seleção em
 * lote (tudo/nenhum/por tipo), filtro e busca. Prévia honesta —
 * nome sem token, host, tipo e tamanho só quando conhecido. Baixar
 * só no toque, pela fila existente (quem chama monta headers com
 * cookie same-host e chama o lote do ViewModel).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PageGrabberSheet(
    result: GrabberResult?,
    scanning: Boolean,
    sourceHost: String?,
    pasteBusy: Boolean,
    pasteError: String?,
    onDismiss: () -> Unit,
    onPasteUrl: (String) -> Unit,
    onDownload: (List<GrabberItem>) -> Unit
) {
    val sheetMaxHeight =
        (LocalConfiguration.current.screenHeightDp * 0.92f).dp
    val items = result?.items ?: emptyList()
    var query by remember { mutableStateOf("") }
    var kindFilter by remember { mutableStateOf<GrabberKind?>(null) }
    // Seleção nasce vazia a cada lista nova: baixar é sempre escolha.
    var selected by remember(result) { mutableStateOf<Set<String>>(emptySet()) }
    var pastedUrl by remember { mutableStateOf("") }
    val visible = remember(items, kindFilter, query) {
        filterGrabberItems(items, kindFilter, query)
    }
    val counts = remember(items) { grabberKindCounts(items) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true
        )
    ) {
        // Cabeçalho fixo, miolo rolável, botão de baixar fixo no
        // rodapé: paisagem/fonte grande/320dp nunca empurram o
        // baixar pra fora da tela.
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = sheetMaxHeight)
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            SheetHeader(
                stringResource(R.string.browser_found_links), onDismiss
            )
            LazyColumn(Modifier.weight(1f, fill = false)) {
                item(key = "grabber-head") {
                    Text(
                        text = stringResource(R.string.grabber_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!sourceHost.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(
                                R.string.grabber_source_page, sourceHost
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    // 320dp: campo e botão empilham, nunca espremem.
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if (maxWidth < 400.dp) {
                            Column {
                                OutlinedTextField(
                                    value = pastedUrl,
                                    onValueChange = {
                                        pastedUrl = it.take(2048)
                                    },
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string.grabber_paste_url_hint
                                            )
                                        )
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { onPasteUrl(pastedUrl) },
                                    enabled = pastedUrl.isNotBlank() &&
                                        !pasteBusy,
                                    modifier = Modifier.fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.grabber_paste_url_action
                                        )
                                    )
                                }
                            }
                        } else {
                            Row(
                                verticalAlignment =
                                    Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = pastedUrl,
                                    onValueChange = {
                                        pastedUrl = it.take(2048)
                                    },
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string.grabber_paste_url_hint
                                            )
                                        )
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    onClick = { onPasteUrl(pastedUrl) },
                                    enabled = pastedUrl.isNotBlank() &&
                                        !pasteBusy,
                                    modifier = Modifier.heightIn(min = 52.dp)
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.grabber_paste_url_action
                                        )
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = stringResource(
                            R.string.grabber_paste_url_note
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (pasteError != null) {
                        Spacer(Modifier.height(6.dp))
                        NoticeBanner(pasteError, NoticeKind.ERROR)
                    }
                    Spacer(Modifier.height(10.dp))
                }
                when {
                    scanning || pasteBusy -> item(key = "grabber-scan") {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(vertical = 24.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                stringResource(R.string.grabber_scanning),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    items.isEmpty() -> item(key = "grabber-empty") {
                        BrowserEmptyState(
                            icon = Icons.Filled.Download,
                            title = stringResource(
                                R.string.grabber_empty_title
                            ),
                            description = stringResource(
                                R.string.grabber_empty_desc
                            )
                        )
                    }
                    else -> {
                        item(key = "grabber-controls") {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it.take(120) },
                                label = {
                                    Text(
                                        stringResource(
                                            R.string.grabber_search_hint
                                        )
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Filled.Search,
                                        contentDescription = null
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(Modifier.height(8.dp))
                            // Chip de tipo SÓ filtra (tocar de novo
                            // limpa o filtro); selecionar é ação
                            // separada nos botões abaixo.
                            FlowRow(
                                horizontalArrangement =
                                    Arrangement.spacedBy(8.dp),
                                verticalArrangement =
                                    Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = kindFilter == null,
                                    onClick = { kindFilter = null },
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string.grabber_kind_all
                                            ) + " (${items.size})"
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                for (kind in GrabberKind.entries) {
                                    val count = counts[kind] ?: continue
                                    FilterChip(
                                        selected = kindFilter == kind,
                                        onClick = {
                                            kindFilter =
                                                if (kindFilter == kind) {
                                                    null
                                                } else {
                                                    kind
                                                }
                                        },
                                        label = {
                                            Text(
                                                stringResource(
                                                    grabberKindLabelRes(kind)
                                                ) + " ($count)"
                                            )
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                    )
                                }
                            }
                            FlowRow(
                                horizontalArrangement =
                                    Arrangement.spacedBy(4.dp),
                                verticalArrangement =
                                    Arrangement.spacedBy(4.dp)
                            ) {
                                TextButton(
                                    onClick = {
                                        selected = selected +
                                            grabberSelectAll(visible)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.grabber_select_all
                                        )
                                    )
                                }
                                val activeKind = kindFilter
                                if (activeKind != null) {
                                    val kindKeys = visible.filter {
                                        it.kind == activeKind &&
                                            !it.alreadyExists
                                    }.map { it.dedupeKey }
                                    val allKindSelected =
                                        kindKeys.isNotEmpty() &&
                                            kindKeys.all {
                                                it in selected
                                            }
                                    TextButton(
                                        onClick = {
                                            selected = grabberToggleKind(
                                                selected, visible,
                                                activeKind
                                            )
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text(
                                            stringResource(
                                                if (allKindSelected) {
                                                    R.string.grabber_deselect_kind
                                                } else {
                                                    R.string.grabber_select_kind
                                                }
                                            )
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = { selected = emptySet() },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.grabber_select_none
                                        )
                                    )
                                }
                            }
                            if (result?.truncated == true) {
                                NoticeBanner(
                                    stringResource(
                                        R.string.grabber_truncated,
                                        MAX_GRABBER_ITEMS, MAX_GRABBER_SCAN
                                    ),
                                    NoticeKind.INFO
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                            if (visible.isEmpty()) {
                                Text(
                                    text = stringResource(
                                        R.string.grabber_no_match
                                    ),
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    modifier = Modifier
                                        .padding(vertical = 16.dp)
                                )
                            }
                        }
                        items(visible, key = { it.dedupeKey }) { item ->
                            GrabberRow(
                                item = item,
                                checked = item.dedupeKey in selected,
                                onToggle = { checked ->
                                    selected = if (checked) {
                                        selected + item.dedupeKey
                                    } else {
                                        selected - item.dedupeKey
                                    }
                                }
                            )
                        }
                    }
                }
            }
            if (items.isNotEmpty() && !scanning && !pasteBusy) {
                Spacer(Modifier.height(10.dp))
                val chosen = items.filter {
                    it.dedupeKey in selected && !it.alreadyExists
                }
                Button(
                    onClick = { onDownload(chosen) },
                    enabled = chosen.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 52.dp)
                ) {
                    Icon(
                        Icons.Filled.Download,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            R.string.grabber_download_selected,
                            chosen.size
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun GrabberRow(
    item: GrabberItem,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    val kindLabel = stringResource(grabberKindLabelRes(item.kind))
    val sizeLabel = item.sizeBytes?.let { formatBytes(it) }
        ?: stringResource(R.string.grabber_size_unknown)
    val meta = buildString {
        append(item.host)
        append(" • ")
        append(kindLabel)
        item.extension?.let { append(" • .").append(it) }
        append(" • ")
        append(sizeLabel)
        if (item.alreadyExists) {
            append(" • ")
            append(stringResource(R.string.grabber_already_exists))
        }
    }
    val rowDescription = stringResource(
        R.string.grabber_item_desc, item.displayName, item.host, kindLabel
    )
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                enabled = !item.alreadyExists,
                role = Role.Checkbox,
                onValueChange = onToggle
            )
            .semantics(mergeDescendants = true) {
                contentDescription = rowDescription
            }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = !item.alreadyExists,
            modifier = Modifier.size(48.dp)
        )
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    grabberKindIcon(item.kind),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.displayName,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun grabberKindLabelRes(kind: GrabberKind): Int = when (kind) {
    GrabberKind.IMAGE -> R.string.grabber_kind_image
    GrabberKind.VIDEO -> R.string.grabber_kind_video
    GrabberKind.AUDIO -> R.string.grabber_kind_audio
    GrabberKind.DOCUMENT -> R.string.grabber_kind_document
    GrabberKind.ARCHIVE -> R.string.grabber_kind_archive
    GrabberKind.OTHER -> R.string.grabber_kind_other
}

private fun grabberKindIcon(kind: GrabberKind): ImageVector = when (kind) {
    GrabberKind.IMAGE -> Icons.Filled.Image
    GrabberKind.VIDEO -> Icons.Filled.Movie
    GrabberKind.AUDIO -> Icons.Filled.AudioFile
    GrabberKind.DOCUMENT -> Icons.Filled.Description
    GrabberKind.ARCHIVE -> Icons.Filled.Archive
    GrabberKind.OTHER -> Icons.Filled.InsertDriveFile
}
