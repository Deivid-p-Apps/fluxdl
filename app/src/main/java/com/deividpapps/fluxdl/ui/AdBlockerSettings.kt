package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.UserAction
import com.deividpapps.fluxdl.data.humanizeEngineText
import com.deividpapps.fluxdl.data.humanizeError
import com.deividpapps.fluxdl.data.AD_FILTER_MAX_TOTAL_RULES
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.data.BUILTIN_FILTER_DOMAINS
import com.deividpapps.fluxdl.data.FilterListInfo
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.isPlainHttpFilterUrl
import com.deividpapps.fluxdl.data.validateFilterListUrl
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/** Lista pública conhecida oferecida como atalho de instalação. */
private data class SuggestedFilterList(
    val name: String,
    val descriptionRes: Int,
    val url: String
)

// Só URLs oficiais estáveis (easylist.to é o site oficial do projeto
// EasyList/Fanboy). Nada de espelho inventado.
private val SUGGESTED_FILTER_LISTS = listOf(
    SuggestedFilterList(
        "EasyList", R.string.adblocker_easylist_desc,
        "https://easylist.to/easylist/easylist.txt"
    ),
    SuggestedFilterList(
        "EasyPrivacy", R.string.adblocker_easyprivacy_desc,
        "https://easylist.to/easylist/easyprivacy.txt"
    ),
    SuggestedFilterList(
        "Fanboy's Annoyance List", R.string.adblocker_annoyance_desc,
        "https://easylist.to/easylist/fanboy-annoyance.txt"
    )
)

/**
 * Tela própria do bloqueador de anúncios: geral liga/desliga, lista
 * embutida visível, listas instaladas com regras/tamanho/atualização,
 * instalar por link ou por atalho conhecido. Tudo salvo no aparelho.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdBlockerSettings(onFeedback: (String) -> Unit) {
    val state by AdBlockFilterStore.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var urlText by rememberSaveable { mutableStateOf("") }
    var urlError by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingHttpUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRemove by remember { mutableStateOf<FilterListInfo?>(null) }

    val toggleMainDescription =
        stringResource(R.string.adblocker_toggle_main)
    val toggleBuiltinDescription =
        stringResource(R.string.adblocker_toggle_builtin)
    val installedOkFmt = stringResource(R.string.adblocker_installed_ok)
    val updatedOkFmt = stringResource(R.string.adblocker_updated_ok)
    val removedOk = stringResource(R.string.adblocker_removed_ok)

    // Vencidas (> 7 dias) atualizam em background ao abrir a tela, sem
    // bloquear nada; falha fica registrada no card da lista.
    LaunchedEffect(Unit) { AdBlockFilterStore.refreshStaleIfNeeded() }

    // Canais de erro separados: link colado mostra o erro no campo do
    // link; atalho conhecido mostra no feedback geral, sem sujar o campo
    // nem apagar o que o usuário já tinha digitado.
    fun install(url: String, allowHttp: Boolean, fromShortcut: Boolean = false) {
        if (!fromShortcut) urlError = null
        scope.launch {
            AdBlockFilterStore.install(url, allowHttp)
                .onSuccess { info ->
                    if (!fromShortcut) urlText = ""
                    onFeedback(
                        installedOkFmt.format(info.name, info.blockRuleCount)
                    )
                }
                .onFailure { error ->
                    val message = humanizeError(error, UserAction.FILTER)
                    if (fromShortcut) onFeedback(message) else urlError = message
                }
        }
    }

    fun tryInstall(raw: String) {
        val trimmed = raw.trim()
        if (isPlainHttpFilterUrl(trimmed)) {
            // HTTP só com confirmação explícita: sem criptografia, a
            // lista poderia ser trocada no caminho.
            pendingHttpUrl = trimmed
            return
        }
        validateFilterListUrl(trimmed, allowHttp = false)
            .onSuccess { install(it, allowHttp = false) }
            .onFailure { urlError = humanizeError(it, UserAction.FILTER) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Hero: estado geral + números reais do que está ativo.
        SectionCard(title = null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = Icons.Filled.Shield,
                    contentDescription = null,
                    size = 52.dp
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.adblocker_enabled),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.adblocker_enabled_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = state.enabled,
                    onCheckedChange = { AdBlockFilterStore.setEnabled(it) },
                    modifier = Modifier.semantics {
                        contentDescription = toggleMainDescription
                    }
                )
            }
            Spacer(Modifier.height(14.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Números do snapshot publicado (o que bloqueia de
                // verdade); geral desligado mostra zero.
                StatPill(
                    label = stringResource(R.string.adblocker_stats_lists),
                    value = (if (state.enabled) {
                        state.publishedListCount
                    } else {
                        0
                    }).toString()
                )
                StatPill(
                    label = stringResource(R.string.adblocker_stats_rules),
                    value = (if (state.enabled) {
                        state.publishedRuleCount
                    } else {
                        0
                    }).toString()
                )
                StatPill(
                    label = stringResource(R.string.adblocker_stats_storage),
                    // Durante a carga o tamanho ainda não foi conferido
                    // no disco; não exibe metadado que pode não existir.
                    value = if (state.loading) {
                        "—"
                    } else {
                        formatBytes(state.totalSizeBytes)
                    }
                )
            }
            if (!state.enabled) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.adblocker_stats_off_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.adblocker_navigation_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Janela inicial declarada: embutida já vale, listas
            // instaladas entram ao fim do parse (sem travar a abertura).
            if (state.loading && state.enabled) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.adblocker_loading_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // Teto agregado estourado: bloqueio parcial declarado com
            // o número de regras que ficaram fora.
            if (state.enabled && state.publishedTruncatedRuleCount > 0) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(
                        R.string.adblocker_truncated_note,
                        state.publishedTruncatedRuleCount,
                        AD_FILTER_MAX_TOTAL_RULES
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        state.loadError?.let { error ->
            NoticeBanner(
                text = humanizeEngineText(error, UserAction.FILTER),
                kind = NoticeKind.ERROR
            )
            OutlinedButton(
                onClick = { AdBlockFilterStore.reload() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.adblocker_load_retry))
            }
        }

        // Lista embutida: visível, com contagem real, desativável sem
        // desligar a proteção de navegação.
        SectionCard(title = stringResource(R.string.adblocker_builtin_origin)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = Icons.Filled.Shield,
                    contentDescription = null,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.adblocker_builtin_name),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.adblocker_builtin_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    MetaPill(
                        stringResource(
                            R.string.adblocker_domains_count,
                            BUILTIN_FILTER_DOMAINS.size
                        )
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = state.builtinEnabled,
                    onCheckedChange = {
                        AdBlockFilterStore.setBuiltinEnabled(it)
                    },
                    modifier = Modifier.semantics {
                        contentDescription = toggleBuiltinDescription
                    }
                )
            }
        }

        // Listas instaladas pelo usuário.
        SectionCard(title = stringResource(R.string.adblocker_installed_title)) {
            when {
                state.loading -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.adblocker_loading),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                state.lists.isEmpty() -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                            .padding(vertical = 12.dp)
                    ) {
                        Icon(
                            Icons.Filled.FilterList,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(40.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.adblocker_empty_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.adblocker_empty_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                else -> {
                    if (state.lists.size > 1) {
                        OutlinedButton(
                            // Fila é do store: sair da tela não
                            // interrompe o atualizar-todas.
                            onClick = { AdBlockFilterStore.updateAll() },
                            enabled = state.busyIds.isEmpty(),
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null)
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.adblocker_update_all))
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    state.lists.forEachIndexed { index, info ->
                        if (index > 0) {
                            Spacer(Modifier.height(12.dp))
                            RowDivider()
                            Spacer(Modifier.height(12.dp))
                        }
                        InstalledFilterRow(
                            info = info,
                            busy = info.id in state.busyIds,
                            onToggle = { enabled ->
                                AdBlockFilterStore.setListEnabled(
                                    info.id, enabled
                                )
                            },
                            onUpdate = {
                                scope.launch {
                                    AdBlockFilterStore.update(info.id)
                                        .onSuccess {
                                            onFeedback(
                                                updatedOkFmt.format(it.name)
                                            )
                                        }
                                }
                            },
                            onRemove = { pendingRemove = info }
                        )
                    }
                }
            }
        }

        // Instalar por link.
        SectionCard(title = stringResource(R.string.adblocker_install_title)) {
            Text(
                stringResource(R.string.adblocker_install_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = urlText,
                onValueChange = {
                    urlText = it
                    urlError = null
                },
                label = { Text(stringResource(R.string.adblocker_url_label)) },
                placeholder = {
                    Text(stringResource(R.string.adblocker_url_hint))
                },
                isError = urlError != null,
                supportingText = urlError?.let { error -> { Text(error) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        clipboard.getText()?.text?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?.let {
                                urlText = it
                                urlError = null
                            }
                    },
                    modifier = Modifier.heightIn(min = 52.dp)
                ) {
                    Icon(Icons.Filled.ContentPaste, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.adblocker_paste))
                }
                val installing = "install" in state.busyIds
                Button(
                    onClick = { tryInstall(urlText) },
                    enabled = !installing && urlText.isNotBlank(),
                    modifier = Modifier.heightIn(min = 52.dp)
                ) {
                    if (installing) {
                        CircularProgressIndicator(
                            Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.adblocker_installing))
                    } else {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.adblocker_install))
                    }
                }
            }
        }

        // Atalhos conhecidos (URLs oficiais).
        SectionCard(title = stringResource(R.string.adblocker_suggested_title)) {
            Text(
                stringResource(R.string.adblocker_suggested_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            SUGGESTED_FILTER_LISTS.forEachIndexed { index, suggested ->
                if (index > 0) RowDivider()
                val installedInfo =
                    state.lists.firstOrNull { it.url == suggested.url }
                val busy = "install" in state.busyIds
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .padding(vertical = 8.dp)
                ) {
                    IconTile(
                        icon = Icons.Filled.FilterList,
                        contentDescription = null,
                        containerColor =
                            MaterialTheme.colorScheme.secondaryContainer,
                        contentColor =
                            MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            suggested.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            stringResource(suggested.descriptionRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    when {
                        installedInfo != null && installedInfo.enabled ->
                            MetaPill(
                                stringResource(
                                    R.string.adblocker_already_installed
                                ),
                                icon = Icons.Filled.Check
                            )
                        // Instalada mas desativada: reativar é ação
                        // explícita (reinstala e ativa), nunca efeito
                        // colateral de uma atualização.
                        installedInfo != null -> Button(
                            onClick = {
                                install(
                                    suggested.url, false,
                                    fromShortcut = true
                                )
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.adblocker_reactivate))
                        }
                        else -> Button(
                            onClick = {
                                install(
                                    suggested.url, false,
                                    fromShortcut = true
                                )
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.adblocker_install))
                        }
                    }
                }
            }
        }

        SectionCard(title = stringResource(R.string.adblocker_support_title)) {
            Text(
                stringResource(R.string.adblocker_support_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Limites reais declarados: WebSocket/cache/cosmética não são
        // prometidos como bloqueados.
        SectionCard(title = stringResource(R.string.adblocker_limits_title)) {
            Text(
                stringResource(R.string.adblocker_limits_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(24.dp))
    }

    pendingHttpUrl?.let { url ->
        AlertDialog(
            onDismissRequest = { pendingHttpUrl = null },
            title = { Text(stringResource(R.string.adblocker_http_title)) },
            text = { Text(stringResource(R.string.adblocker_http_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingHttpUrl = null
                        install(url, allowHttp = true)
                    }
                ) {
                    Text(stringResource(R.string.adblocker_http_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingHttpUrl = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    pendingRemove?.let { info ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(stringResource(R.string.adblocker_remove_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.adblocker_remove_message, info.name
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemove = null
                        scope.launch {
                            AdBlockFilterStore.remove(info.id)
                                .onSuccess { onFeedback(removedOk) }
                                .onFailure { error ->
                                    onFeedback(
                                        humanizeError(
                                            error, UserAction.FILTER
                                        )
                                    )
                                }
                        }
                    }
                ) {
                    Text(
                        stringResource(R.string.adblocker_remove),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemove = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

/** Linha de uma lista instalada: nome, origem, números e ações. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledFilterRow(
    info: FilterListInfo,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onUpdate: () -> Unit,
    onRemove: () -> Unit
) {
    val toggleLabel = stringResource(R.string.adblocker_toggle_list, info.name)
    val updatedLabel = remember(info.updatedAtMs) {
        if (info.updatedAtMs > 0) {
            DateFormat.getDateTimeInstance(
                DateFormat.SHORT, DateFormat.SHORT
            ).format(Date(info.updatedAtMs))
        } else {
            null
        }
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                icon = Icons.Filled.FilterList,
                contentDescription = null,
                containerColor = if (info.enabled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                contentColor = if (info.enabled) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    info.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                SelectionContainer {
                    Text(
                        info.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = info.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.semantics {
                    contentDescription = toggleLabel
                }
            )
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MetaPill(
                stringResource(
                    if (info.enabled) {
                        R.string.adblocker_active
                    } else {
                        R.string.adblocker_inactive
                    }
                ),
                icon = if (info.enabled) Icons.Filled.Check else null
            )
            MetaPill(
                stringResource(
                    R.string.adblocker_rules_count, info.blockRuleCount
                )
            )
            if (info.exceptionRuleCount > 0) {
                MetaPill(
                    stringResource(
                        R.string.adblocker_exceptions_count,
                        info.exceptionRuleCount
                    )
                )
            }
            if (info.ignoredRuleCount > 0) {
                MetaPill(
                    stringResource(
                        R.string.adblocker_ignored_count,
                        info.ignoredRuleCount
                    )
                )
            }
            MetaPill(formatBytes(info.sizeBytes))
            MetaPill(
                if (updatedLabel != null) {
                    stringResource(R.string.adblocker_updated_at, updatedLabel)
                } else {
                    stringResource(R.string.adblocker_never_updated)
                }
            )
        }
        info.lastError?.let { error ->
            Spacer(Modifier.height(10.dp))
            NoticeBanner(
                text = humanizeEngineText(error, UserAction.FILTER),
                kind = NoticeKind.ERROR
            )
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onUpdate,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.adblocker_updating))
                } else {
                    Icon(Icons.Filled.Refresh, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.adblocker_update))
                }
            }
            OutlinedButton(
                onClick = onRemove,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    stringResource(R.string.adblocker_remove),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/** Número em destaque com rótulo (listas/regras/armazenamento). */
@Composable
private fun StatPill(label: String, value: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Etiqueta compacta de metadado (regras, tamanho, estado). */
@Composable
private fun MetaPill(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = MaterialTheme.shapes.small
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(text, style = MaterialTheme.typography.labelSmall)
        }
    }
}
