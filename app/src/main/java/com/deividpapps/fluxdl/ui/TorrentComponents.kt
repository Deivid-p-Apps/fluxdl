package com.deividpapps.fluxdl.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.core.TorrentFileInfo
import com.deividpapps.fluxdl.core.TorrentPreview
import com.deividpapps.fluxdl.core.TorrentSnapshot
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.IdentityVersion
import com.deividpapps.fluxdl.data.TorrentCheckState
import com.deividpapps.fluxdl.data.TorrentFileFilter
import com.deividpapps.fluxdl.data.TorrentTreeResult
import com.deividpapps.fluxdl.data.TorrentTreePublish
import com.deividpapps.fluxdl.data.TorrentTreeStructure
import com.deividpapps.fluxdl.data.buildTorrentTreeStructure
import com.deividpapps.fluxdl.data.defaultExpandedFolders
import com.deividpapps.fluxdl.data.engineSelection
import com.deividpapps.fluxdl.data.torrentFilesStructureKey
import com.deividpapps.fluxdl.data.torrentTreePublishDecision
import com.deividpapps.fluxdl.data.torrentFileCanOpen
import com.deividpapps.fluxdl.data.toTreeFile
import com.deividpapps.fluxdl.data.toggleTorrentTreeRow
import com.deividpapps.fluxdl.data.UserAction
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatSeedRatioCapX100
import com.deividpapps.fluxdl.data.parseSeedRatioCapX100
import com.deividpapps.fluxdl.data.selectionTotalBytes
import com.deividpapps.fluxdl.data.torrentErrorText
import com.deividpapps.fluxdl.service.TorrentRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Componentes do torrent reaproveitados na lista única: não há mais
 * tela de Torrents — prévia mora no fluxo único de novo download,
 * arquivos/peers no detalhe único e seed/limites em Configurações.
 * O motor continua separado (librqbit); isto é só interface.
 */

/** Aviso de IP exposto: sempre visível onde torrent é adicionado. */
@Composable
fun TorrentIpWarning(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(14.dp)) {
            Icon(
                Icons.Filled.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    stringResource(R.string.torrent_ip_warning),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Text(
                        stringResource(
                            R.string.torrent_output_note,
                            TorrentRuntime.outputDir(context).absolutePath
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }
    }
}

/** Seed e limites (Configurações -> Torrents). */
@Composable
fun TorrentSettingsCard(settings: AppSettings, vm: FluxViewModel) {
    var downKbps by remember { mutableStateOf((settings.torrentDownloadBps / 1024).toString()) }
    var upKbps by remember { mutableStateOf((settings.torrentUploadBps / 1024).toString()) }
    var seedRatio by remember {
        mutableStateOf(formatSeedRatioCapX100(settings.torrentSeedRatioCapX100))
    }
    var seedMinutes by remember {
        mutableStateOf(settings.torrentSeedTimeCapMinutes.toString())
    }
    var maxActive by remember {
        mutableStateOf(settings.torrentMaxActiveDownloads.toString())
    }
    var capError by remember { mutableStateOf(false) }
    // Grava tetos/fila: inválido mantém o anterior e avisa (nunca
    // grava chute). Mudar o teto de seed limpa a isenção de quem
    // retomou à mão — o teto novo volta a valer pra todos.
    fun commitCaps() {
        val ratio = parseSeedRatioCapX100(seedRatio)
        val minutes = seedMinutes.toIntOrNull()
            ?.takeIf { it in 0..(7 * 24 * 60) }
        val active = maxActive.toIntOrNull()?.takeIf { it in 0..20 }
        if (ratio == null || minutes == null || active == null) {
            capError = true
            return
        }
        capError = false
        val capChanged = ratio != settings.torrentSeedRatioCapX100 ||
            minutes != settings.torrentSeedTimeCapMinutes
        vm.updateSettings {
            it.copy(
                torrentSeedRatioCapX100 = ratio,
                torrentSeedTimeCapMinutes = minutes,
                torrentMaxActiveDownloads = active,
                torrentSeedExemptKeys = if (capChanged) {
                    emptySet()
                } else {
                    it.torrentSeedExemptKeys
                }
            )
        }
        TorrentRuntime.applySettings()
    }
    val latestSettings by rememberUpdatedState(settings)
    val latestDown by rememberUpdatedState(downKbps)
    val latestUp by rememberUpdatedState(upKbps)
    val latestSeedRatio by rememberUpdatedState(seedRatio)
    val latestSeedMinutes by rememberUpdatedState(seedMinutes)
    val latestMaxActive by rememberUpdatedState(maxActive)
    DisposableEffect(Unit) {
        onDispose {
            val down = latestDown.toLongOrNull() ?: 0L
            val up = latestUp.toLongOrNull() ?: 0L
            if (down * 1024 != latestSettings.torrentDownloadBps ||
                up * 1024 != latestSettings.torrentUploadBps
            ) {
                vm.updateSettings {
                    it.copy(
                        torrentDownloadBps = down * 1024,
                        torrentUploadBps = up * 1024
                    )
                }
                TorrentRuntime.applySettings()
            }
            // Tetos/fila também salvam ao sair da tela (voltar sem
            // tirar o foco do campo não perde o valor digitado).
            // Inválido mantém o anterior, como no foco.
            val ratio = parseSeedRatioCapX100(latestSeedRatio)
            val minutes = latestSeedMinutes.toIntOrNull()
                ?.takeIf { it in 0..(7 * 24 * 60) }
            val active = latestMaxActive.toIntOrNull()
                ?.takeIf { it in 0..20 }
            if (ratio != null && minutes != null && active != null &&
                (ratio != latestSettings.torrentSeedRatioCapX100 ||
                    minutes != latestSettings.torrentSeedTimeCapMinutes ||
                    active != latestSettings.torrentMaxActiveDownloads)
            ) {
                val capChanged =
                    ratio != latestSettings.torrentSeedRatioCapX100 ||
                        minutes !=
                        latestSettings.torrentSeedTimeCapMinutes
                vm.updateSettings {
                    it.copy(
                        torrentSeedRatioCapX100 = ratio,
                        torrentSeedTimeCapMinutes = minutes,
                        torrentMaxActiveDownloads = active,
                        torrentSeedExemptKeys = if (capChanged) {
                            emptySet()
                        } else {
                            it.torrentSeedExemptKeys
                        }
                    )
                }
                TorrentRuntime.applySettings()
            }
        }
    }
    SectionCard(title = stringResource(R.string.torrent_seed_limits)) {
        Row(
            Modifier.fillMaxWidth().toggleable(
                value = settings.torrentSeed,
                role = Role.Switch
            ) { checked ->
                vm.updateSettings { it.copy(torrentSeed = checked) }
                TorrentRuntime.applySettings()
            }.heightIn(min = 48.dp).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.torrent_seed_setting),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    stringResource(R.string.torrent_seed_setting_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = settings.torrentSeed, onCheckedChange = null)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = downKbps,
                onValueChange = { raw ->
                    downKbps = raw.filter { it.isDigit() }.take(9)
                },
                label = { Text(stringResource(R.string.torrent_download_limit)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f).onFocusChanged { focus ->
                    if (!focus.isFocused) {
                        val kbps = downKbps.toLongOrNull() ?: 0L
                        vm.updateSettings { it.copy(torrentDownloadBps = kbps * 1024) }
                        TorrentRuntime.applySettings()
                    }
                }
            )
            OutlinedTextField(
                value = upKbps,
                onValueChange = { raw ->
                    upKbps = raw.filter { it.isDigit() }.take(9)
                },
                label = { Text(stringResource(R.string.torrent_upload_limit)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f).onFocusChanged { focus ->
                    if (!focus.isFocused) {
                        val kbps = upKbps.toLongOrNull() ?: 0L
                        vm.updateSettings { it.copy(torrentUploadBps = kbps * 1024) }
                        TorrentRuntime.applySettings()
                    }
                }
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.torrent_limits_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = seedRatio,
            onValueChange = { raw ->
                seedRatio = raw.filter {
                    it.isDigit() || it == ',' || it == '.'
                }.take(6)
            },
            label = { Text(stringResource(R.string.torrent_seed_ratio_cap)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal
            ),
            modifier = Modifier.fillMaxWidth().onFocusChanged { focus ->
                if (!focus.isFocused) commitCaps()
            }
        )
        Text(
            stringResource(R.string.torrent_seed_ratio_cap_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = seedMinutes,
                onValueChange = { raw ->
                    seedMinutes = raw.filter { it.isDigit() }.take(5)
                },
                label = {
                    Text(stringResource(R.string.torrent_seed_time_cap))
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number
                ),
                modifier = Modifier.weight(1f).onFocusChanged { focus ->
                    if (!focus.isFocused) commitCaps()
                }
            )
            OutlinedTextField(
                value = maxActive,
                onValueChange = { raw ->
                    maxActive = raw.filter { it.isDigit() }.take(2)
                },
                label = {
                    Text(stringResource(R.string.torrent_max_active))
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number
                ),
                modifier = Modifier.weight(1f).onFocusChanged { focus ->
                    if (!focus.isFocused) commitCaps()
                }
            )
        }
        Text(
            stringResource(R.string.torrent_seed_time_cap_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            stringResource(R.string.torrent_max_active_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (capError) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.torrent_cap_invalid),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.torrent_move_completed_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Barra de progresso do torrent com contraste provado (teste
 * TorrentContrastTest, regra AGENTS.md >= 4,5:1): o trilho é
 * borda sólida onSurfaceVariant sobre o cartão (8,1:1 escuro /
 * 6,3:1 claro) com interior transparente (= cartão), e o
 * preenchimento primary contrasta com esse interior (5,7:1 a
 * 9,6:1 nos 4 accents/temas). Trilho preenchido com alpha
 * (precedente antigo) dava 4,3:1/2,9:1 e primary x trilho
 * ~1,5:1 — nenhum trilho sólido satisfaz os dois pares com
 * primary pastel/escuro, por isso o trilho é contorno.
 * O % em texto ao lado é o sinal não-cromático.
 */
@Composable
fun TorrentProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier
) {
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier
            .height(8.dp)
            .border(
                BorderStroke(
                    1.dp, MaterialTheme.colorScheme.onSurfaceVariant
                ),
                MaterialTheme.shapes.extraSmall
            )
            .semantics {
                progressBarRangeInfo =
                    ProgressBarRangeInfo(clamped, 0f..1f)
            }
    ) {
        if (clamped > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(clamped)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

/**
 * Cache da árvore entre polls. Estrutura/progresso só são
 * tocados em Dispatchers.Default (sob synchronized); os
 * campos de toggle são a fila serializada dos toques:
 * seleção/expansão novas são calculadas fora da main (copiar
 * o conjunto inteiro no toque travava com milhares de
 * arquivos) e publicadas em ordem, cada uma sobre a
 * anterior ainda não refletida na composição (pending).
 */
private class TorrentTreeHolder {
    var lastFiles: List<TorrentFileInfo>? = null
    // Chave forte (SHA-256): Int de hashCode colidia crafted.
    var structureKey: String? = null
    var structure: TorrentTreeStructure? = null
    var defaultExpanded: Set<String> = emptySet()
    var allIndices: Set<Int> = emptySet()
    var progressByIndex: Map<Int, Long> = emptyMap()
    var expandedInitialized: Boolean = false
    val toggleMutex = Mutex()
    var latestSelection: Set<Int> = emptySet()
    var pendingSelection: Set<Int>? = null
    var pendingExpanded: Set<String>? = null
}

/**
 * Árvore de pastas/arquivos única da prévia e do detalhe:
 * checkbox tri-state (pasta parcial), expandir/recolher, busca
 * sem acento, filtro concluído/pendente, progresso por linha e
 * teto de linhas declarado. Regra pura em `TorrentDetailPolicy`;
 * aqui só exibição (LazyColumn, nada de O(n²) na composição).
 * [treeKey] identifica o torrent/prévia para o estado de
 * expansão não resetar a cada poll de progresso.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TorrentFileTree(
    files: List<TorrentFileInfo>,
    selection: Set<Int>,
    onSelectionChange: (Set<Int>) -> Unit,
    treeKey: Any,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showProgress: Boolean = true,
    maxHeight: androidx.compose.ui.unit.Dp = 340.dp,
    onOpenFile: ((TorrentFileInfo) -> Unit)? = null,
    // Seleção confirmada pelo motor (zero-byte só abre se o
    // motor o tem selecionado; marcação local não aplicada não
    // prova arquivo em disco). Null = usa [selection].
    engineSelection: Set<Int>? = null
) {
    var query by remember(treeKey) { mutableStateOf("") }
    // Debounce: digitar não reconstrói linhas a cada tecla.
    // Chaves de efeito por identidade/versão (O(1)): lista,
    // conjunto ou string longa como chave fariam o Compose
    // comparar com equals O(n) na main a cada recomposição.
    val queryVersion = remember(treeKey) { IdentityVersion() }
    val queryEffectKey = queryVersion.versionFor(query)
    var debouncedQuery by remember(treeKey) { mutableStateOf("") }
    LaunchedEffect(queryEffectKey) {
        val queryAtStart = query
        kotlinx.coroutines.delay(250L)
        debouncedQuery = queryAtStart
    }
    var filter by remember(treeKey) {
        mutableStateOf(TorrentFileFilter.ALL)
    }
    var expanded by remember(treeKey) {
        mutableStateOf<Set<String>>(
            emptySet(), referentialEqualityPolicy()
        )
    }
    var result by remember(treeKey) {
        mutableStateOf<TorrentTreeResult?>(
            null, referentialEqualityPolicy()
        )
    }
    // Índices de "selecionar todos" memoizados fora da main:
    // o toque é O(1), sem map/toSet por clique.
    var allIndices by remember(treeKey) {
        mutableStateOf<Set<Int>?>(
            null, referentialEqualityPolicy()
        )
    }
    // Derivados O(n) TODOS fora da main thread, num efeito só:
    // chave de estrutura, estrutura, expansão padrão, mapa de
    // progresso e linhas. A composição não faz fold/filter por
    // recomposição nem por poll; cache por identidade da lista
    // evita recalcular estrutura/progresso quando só seleção,
    // expansão, busca ou filtro mudam. Resultado anterior fica
    // na tela enquanto o novo calcula (sem piscar).
    val holder = remember(treeKey) { TorrentTreeHolder() }
    val scope = rememberCoroutineScope()
    // Composição só registra referências (O(1)): pending que
    // já virou a seleção atual sai da fila.
    if (holder.pendingSelection === selection) {
        holder.pendingSelection = null
    }
    holder.latestSelection = selection
    if (holder.pendingExpanded === expanded) {
        holder.pendingExpanded = null
    }
    // Toque (checkbox pasta/arquivo, selecionar todos/nenhum,
    // expandir/recolher): cálculo fora da main, serializado
    // pela fila — o toque em si não copia conjunto nenhum.
    fun enqueueSelection(transform: (Set<Int>) -> Set<Int>) {
        scope.launch {
            val next = holder.toggleMutex.withLock {
                val base = holder.pendingSelection
                    ?: holder.latestSelection
                val computed = withContext(Dispatchers.Default) {
                    transform(base)
                }
                holder.pendingSelection = computed
                computed
            }
            onSelectionChange(next)
        }
    }
    fun enqueueExpanded(transform: (Set<String>) -> Set<String>) {
        scope.launch {
            val next = holder.toggleMutex.withLock {
                val base = holder.pendingExpanded ?: expanded
                val computed = withContext(Dispatchers.Default) {
                    transform(base)
                }
                holder.pendingExpanded = computed
                computed
            }
            expanded = next
        }
    }
    val treeVersion = remember(treeKey) { IdentityVersion() }
    val treeEffectKey = treeVersion.versionFor(
        files, selection, expanded, debouncedQuery, filter
    )
    LaunchedEffect(treeEffectKey) {
        val snapshot = files
        val sel = selection
        val exp = expanded
        val q = debouncedQuery
        val f = filter
        val computed = withContext(Dispatchers.Default) {
            // Efeito cancelado pode terminar o bloco: o lock
            // serializa o cache entre gerações.
            synchronized(holder) {
            if (holder.lastFiles !== snapshot) {
                val structureKey = torrentFilesStructureKey(snapshot)
                if (structureKey != holder.structureKey ||
                    holder.structure == null
                ) {
                    val treeFiles = snapshot.map { it.toTreeFile() }
                    holder.structure = buildTorrentTreeStructure(treeFiles)
                    holder.defaultExpanded =
                        defaultExpandedFolders(treeFiles)
                    holder.allIndices =
                        snapshot.map { it.index }.toSet()
                    holder.structureKey = structureKey
                }
                holder.progressByIndex =
                    snapshot.associate { it.index to it.progressBytes }
                holder.lastFiles = snapshot
            }
            val structure = holder.structure
            val rows = structure?.rows(
                holder.progressByIndex, sel, exp, q, f
            )
            Triple(
                rows, holder.defaultExpanded,
                (structure?.fileCount ?: 0) to holder.allIndices
            )
            }
        }
        // Resultado calculado é SEMPRE publicado (regressão do
        // spinner eterno no torrent só-raiz, cuja expansão
        // padrão é vazia e não religa o efeito). A expansão
        // padrão entra junto quando é a primeira abertura.
        if (computed.first != null) result = computed.first
        allIndices = computed.third.second
        val decision = torrentTreePublishDecision(
            expandedInitialized = holder.expandedInitialized,
            fileCount = computed.third.first,
            expanded = expanded,
            defaultExpanded = computed.second
        )
        if (computed.third.first > 0) {
            holder.expandedInitialized = true
        }
        if (decision == TorrentTreePublish.PUBLISH_AND_EXPAND) {
            expanded = computed.second
        }
    }
    val filtering = debouncedQuery.isNotBlank() ||
        filter != TorrentFileFilter.ALL

    Column(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            enabled = enabled,
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = null)
            },
            placeholder = {
                Text(stringResource(R.string.torrent_files_search_hint))
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        )
        Spacer(Modifier.height(8.dp))
        // FlowRow: 320dp/fonte grande quebram linha sem estourar.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = filter == TorrentFileFilter.ALL,
                onClick = { filter = TorrentFileFilter.ALL },
                enabled = enabled,
                label = { Text(stringResource(R.string.torrent_filter_all)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = filter == TorrentFileFilter.DONE,
                onClick = { filter = TorrentFileFilter.DONE },
                enabled = enabled,
                label = { Text(stringResource(R.string.torrent_filter_done)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = filter == TorrentFileFilter.PENDING,
                onClick = { filter = TorrentFileFilter.PENDING },
                enabled = enabled,
                label = {
                    Text(stringResource(R.string.torrent_filter_pending))
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = {
                    // Memoizado fora da main (ver allIndices);
                    // entra na mesma fila dos toggles para um
                    // toque anterior não sobrescrever depois.
                    allIndices?.let { all ->
                        enqueueSelection { all }
                    }
                },
                enabled = enabled && allIndices != null,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(stringResource(R.string.torrent_select_all)) }
            TextButton(
                onClick = { enqueueSelection { emptySet() } },
                enabled = enabled,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(stringResource(R.string.torrent_select_none)) }
        }
        val currentResult = result
        if (currentResult == null) {
            Row(
                Modifier.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.torrent_files_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else if (currentResult.matchedFiles == 0) {
            Text(
                stringResource(R.string.torrent_files_no_match),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxHeight)) {
                items(currentResult.rows, key = { it.key }) { row ->
                    val indent = (row.depth.coerceAtMost(6) * 16).dp
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(start = indent)
                            .heightIn(min = 48.dp)
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val checkDesc = stringResource(
                            if (row.isFolder) {
                                R.string.torrent_select_folder
                            } else {
                                R.string.torrent_select_file
                            },
                            row.name
                        )
                        TriStateCheckbox(
                            state = when (row.checkState) {
                                TorrentCheckState.ON -> ToggleableState.On
                                TorrentCheckState.OFF -> ToggleableState.Off
                                TorrentCheckState.PARTIAL ->
                                    ToggleableState.Indeterminate
                            },
                            onClick = if (enabled) {
                                {
                                    // Fora da main e serializado:
                                    // copiar a seleção inteira no
                                    // toque travava pasta grande.
                                    enqueueSelection { base ->
                                        toggleTorrentTreeRow(base, row)
                                    }
                                }
                            } else {
                                null
                            },
                            modifier = Modifier.size(48.dp)
                                .semantics { contentDescription = checkDesc }
                        )
                        Icon(
                            if (row.isFolder) {
                                Icons.Filled.Folder
                            } else {
                                Icons.Filled.Description
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                row.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (row.isFolder) {
                                    pluralStringResource(
                                        R.plurals.torrent_folder_meta,
                                        row.fileCount,
                                        row.fileCount,
                                        formatBytes(row.sizeBytes)
                                    )
                                } else if (showProgress) {
                                    stringResource(
                                        R.string.torrent_file_meta,
                                        formatBytes(row.progressBytes),
                                        formatBytes(row.sizeBytes),
                                        row.percent.toInt()
                                    )
                                } else {
                                    formatBytes(row.sizeBytes)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme
                                    .colorScheme.onSurfaceVariant
                            )
                            if (showProgress && row.sizeBytes > 0) {
                                Spacer(Modifier.height(4.dp))
                                TorrentProgressBar(
                                    fraction = row.percent / 100f,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        if (row.isFolder) {
                            val expandDesc = stringResource(
                                if (row.expanded) {
                                    R.string.torrent_collapse_folder
                                } else {
                                    R.string.torrent_expand_folder
                                },
                                row.name
                            )
                            IconButton(
                                enabled = !filtering,
                                onClick = {
                                    enqueueExpanded { base ->
                                        if (row.path in base) {
                                            base - row.path
                                        } else {
                                            base + row.path
                                        }
                                    }
                                },
                                modifier = Modifier.size(48.dp)
                                    .semantics {
                                        contentDescription = expandDesc
                                    }
                            ) {
                                Icon(
                                    if (row.expanded) {
                                        Icons.Filled.ExpandLess
                                    } else {
                                        Icons.Filled.ExpandMore
                                    },
                                    contentDescription = null
                                )
                            }
                        } else {
                            // Abrir nasce da LINHA atual (progresso
                            // do poll mais recente), nunca de mapa
                            // congelado na construção da estrutura:
                            // arquivo que conclui com o detalhe
                            // aberto ganha o botão sem sair da tela.
                            val fileIndex = row.fileIndex
                            if (fileIndex != null && onOpenFile != null &&
                                torrentFileCanOpen(
                                    row.sizeBytes, row.progressBytes,
                                    selected = fileIndex in
                                        (engineSelection ?: selection)
                                )
                            ) {
                                TextButton(
                                    onClick = {
                                        onOpenFile(
                                            TorrentFileInfo(
                                                index = fileIndex,
                                                path = row.path,
                                                sizeBytes = row.sizeBytes,
                                                progressBytes =
                                                    row.progressBytes,
                                                selected = fileIndex in
                                                    (engineSelection
                                                        ?: selection)
                                            )
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.torrent_open_file_action
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (currentResult.totalRows > currentResult.rows.size) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(
                        R.string.torrent_tree_capped,
                        currentResult.rows.size, currentResult.totalRows
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Prévia de arquivos do fluxo único de adicionar: [source] é o
 * magnet/infohash do campo único e [bytes] o .torrent aberto.
 * Metadados só são buscados no toque explícito em Ver arquivos
 * (expõe o IP a peers/trackers/DHT) — nunca automático, mesmo
 * vindo de magnet compartilhado, clipboard ou intent.
 */
@Composable
fun TorrentPreviewSection(
    source: String,
    bytes: ByteArray?,
    onBytesChange: (ByteArray?) -> Unit,
    onBusyChange: (Boolean) -> Unit,
    onAdded: () -> Unit,
    onFeedback: (String) -> Unit,
    // Banner único da folha: erro da prévia/seletor/add sobe por
    // [onError] e sucesso limpa por [onClearError] — sem banner
    // próprio aqui (nada de ERROR + SUCCESS nem dois busy).
    onError: (String) -> Unit,
    onClearError: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Prévia/seleção/erro pertencem à fonte atual: trocar o magnet
    // no campo descarta a prévia velha em vez de baixar outro item.
    var preview by remember(source, bytes) {
        mutableStateOf<TorrentPreview?>(
            null, referentialEqualityPolicy()
        )
    }
    var selected by remember(source, bytes) {
        mutableStateOf<Set<Int>>(
            emptySet(), referentialEqualityPolicy()
        )
    }
    var resolvedBytes by remember(source, bytes) { mutableStateOf(bytes) }
    // Busy FORA do remember(source, bytes): trocar a fonte no meio de
    // uma prévia/add resetava o busy, liberava um segundo toque e o
    // onBusyChange do pai ficava mentindo (folha fechava no meio).
    // Um único preview/add por vez, guardado também por geração:
    // resultado de geração velha nunca é aplicado.
    var busy by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    val addedMsg = stringResource(R.string.torrent_added)
    val fileBusyMsg = stringResource(R.string.torrent_file_busy_ignored)
    val noSpaceMsg = stringResource(R.string.torrent_no_space)
    val currentSource by rememberUpdatedState(source)
    val latestOnBusyChange by rememberUpdatedState(onBusyChange)

    fun setBusy(value: Boolean) {
        if (busy == value) return
        busy = value
        latestOnBusyChange(value)
    }

    // Saída da composição nunca deixa o pai preso em busy=true.
    DisposableEffect(Unit) {
        onDispose { latestOnBusyChange(false) }
    }

    fun startAdd(result: TorrentPreview, startPaused: Boolean) {
        if (busy) return
        // Busy liga ANTES do trabalho O(n): total da seleção,
        // ordenação e StatFs rodam fora da main thread; o toque
        // não trava nem aceita segundo toque no meio.
        setBusy(true)
        val gen = ++generation
        val srcAtStart = source.trim()
        val dataAtStart = resolvedBytes
        val selectedAtStart = selected
        scope.launch {
            try {
                val (needed, selectionAtStart) =
                    withContext(Dispatchers.Default) {
                        selectionTotalBytes(
                            result.files, selectedAtStart
                        ) to selectedAtStart.sorted()
                    }
                val available = withContext(Dispatchers.IO) {
                    runCatching {
                        android.os.StatFs(
                            TorrentRuntime.outputDir(context).absolutePath
                        ).availableBytes
                    }.getOrDefault(Long.MAX_VALUE)
                }
                if (needed > available) {
                    if (gen == generation) onError(noSpaceMsg)
                    return@launch
                }
                TorrentRuntime.add(
                    context, srcAtStart, dataAtStart,
                    selectionAtStart, startPaused = startPaused,
                    expectedInfoHash = result.infoHash
                )
                if (gen == generation) {
                    setBusy(false)
                    onClearError()
                    onFeedback(addedMsg)
                    onAdded()
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (gen == generation) {
                    onError(torrentErrorText(t, UserAction.ADD))
                }
            } finally {
                if (gen == generation) setBusy(false)
            }
        }
    }

    val latestBusy by rememberUpdatedState(busy)
    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        // Seletor aberto e busy ligado por outro caminho: o arquivo
        // escolhido não troca a fonte no meio da operação — e não
        // some em silêncio, o usuário é avisado.
        if (uri != null && latestBusy) {
            onError(fileBusyMsg)
        } else if (uri != null) {
            scope.launch {
                val read = withContext(Dispatchers.IO) {
                    readTorrentBytes(context, uri)
                }
                // Recheca ao concluir a leitura: busy pode ter ligado
                // durante o IO; aplicar trocaria a fonte no meio.
                when {
                    latestBusy -> onError(fileBusyMsg)
                    read != null -> onBytesChange(read)
                    else -> onError(
                        torrentErrorText(null, UserAction.ADD)
                    )
                }
            }
        }
    }

    fun loadPreview() {
        if (busy) return
        setBusy(true)
        onClearError()
        val gen = ++generation
        val srcAtStart = source.trim()
        val dataAtStart = resolvedBytes
        scope.launch {
            try {
                val result = TorrentRuntime.preview(
                    context, srcAtStart, dataAtStart
                )
                // Geração/fonte trocou durante a busca: resultado
                // velho fora (campo fica desabilitado em busy, isto
                // é a segunda trava).
                // Seleção inicial derivada fora da main (O(n)).
                val initialSelection = withContext(Dispatchers.Default) {
                    result.files.filter { it.selected }
                        .map { it.index }.toSet()
                        .ifEmpty { result.files.map { it.index }.toSet() }
                }
                if (gen == generation &&
                    currentSource.trim() == srcAtStart
                ) {
                    onClearError()
                    preview = result
                    selected = initialSelection
                    if (result.torrentBytes.isNotEmpty()) {
                        resolvedBytes = result.torrentBytes
                    }
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (gen == generation &&
                    currentSource.trim() == srcAtStart
                ) {
                    onError(torrentErrorText(t, UserAction.PROBE))
                }
            } finally {
                if (gen == generation) setBusy(false)
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        TorrentIpWarning()
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.torrent_preview_tap_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (bytes != null && source.isBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.torrent_open_file) + " ✓",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { fileLauncher.launch(arrayOf("*/*")) },
                enabled = !busy,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp)
            ) {
                Text(
                    stringResource(R.string.torrent_open_file),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = { loadPreview() },
                enabled = !busy && (source.isNotBlank() || bytes != null),
                modifier = Modifier.weight(1f).heightIn(min = 52.dp)
            ) {
                Text(
                    stringResource(R.string.torrent_preview),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (busy) {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.torrent_previewing),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        preview?.let { result ->
            // Total da seleção calculado FORA da main thread
            // (remember executava o fold O(n) na composição a
            // cada mudança de seleção). Null = calculando;
            // o anterior fica até o novo publicar.
            var selectedTotal by remember(result.infoHash) {
                mutableStateOf<Long?>(null)
            }
            val totalVersion = remember(result.infoHash) {
                IdentityVersion()
            }
            val totalEffectKey = totalVersion.versionFor(
                result.files, selected
            )
            LaunchedEffect(totalEffectKey) {
                val filesAtStart = result.files
                val selectedAtStart = selected
                selectedTotal = withContext(Dispatchers.Default) {
                    selectionTotalBytes(filesAtStart, selectedAtStart)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                result.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                stringResource(R.string.torrent_select_files) + " • " +
                    stringResource(
                        R.string.torrent_selected_total,
                        selectedTotal?.let { formatBytes(it) } ?: "—",
                        formatBytes(result.totalBytes)
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TorrentFileTree(
                files = result.files,
                selection = selected,
                onSelectionChange = { selected = it },
                treeKey = result.infoHash,
                enabled = !busy,
                showProgress = false,
                maxHeight = 300.dp
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { startAdd(result, startPaused = true) },
                    enabled = !busy && selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    Text(
                        stringResource(R.string.torrent_start_paused),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = { startAdd(result, startPaused = false) },
                    enabled = !busy && selected.isNotEmpty(),
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    Text(
                        stringResource(R.string.torrent_start),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Arquivos do torrent no detalhe único: mesma árvore da prévia,
 * seleção local com aplicar via `only_files` (sem pausar — ver
 * motor Rust) e abrir arquivo concluído. Seleção local não
 * reseta a cada poll: null = segue o motor; toque fixa a escolha
 * e ela só limpa quando o motor confirma a mesma seleção (falha
 * mantém a escolha para tentar de novo, com o erro no banner).
 */
@Composable
fun TorrentFilesSection(
    torrent: TorrentSnapshot,
    vm: FluxViewModel,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    // Chave id + infoHash: id reciclado para outro torrent nunca
    // herda seleção/expansão do anterior.
    val torrentKey = "${torrent.id}:${torrent.infoHash.lowercase()}"
    var selectionOverride by remember(torrentKey) {
        mutableStateOf<Set<Int>?>(
            null, referentialEqualityPolicy()
        )
    }
    // Seleção do motor derivada fora da main thread a cada poll.
    // Semente é null (carregando): semear com engineSelection()
    // varria todos os arquivos na main no primeiro frame.
    var engineSelection by remember(torrentKey) {
        mutableStateOf<Set<Int>?>(
            null, referentialEqualityPolicy()
        )
    }
    val filesVersion = remember(torrentKey) { IdentityVersion() }
    val filesEffectKey = filesVersion.versionFor(torrent.files)
    LaunchedEffect(filesEffectKey) {
        val snapshot = torrent
        engineSelection = withContext(Dispatchers.Default) {
            snapshot.engineSelection()
        }
    }
    // Motor confirmou a mesma seleção: a local limpa (como o
    // comentário promete) e a tela volta a seguir o motor — um
    // update externo posterior não fica mascarado pelo override.
    // Igualdade de conjuntos é O(n): fora da main, junto do
    // cálculo de "pendente" (composição não compara sets).
    var pending by remember(torrentKey) { mutableStateOf(false) }
    val pendingVersion = remember(torrentKey) { IdentityVersion() }
    val pendingEffectKey = pendingVersion.versionFor(
        selectionOverride, engineSelection
    )
    LaunchedEffect(pendingEffectKey) {
        val overrideAtStart = selectionOverride
        val engineAtStart = engineSelection
        val confirmed = withContext(Dispatchers.Default) {
            overrideAtStart != null &&
                overrideAtStart == engineAtStart
        }
        pending = overrideAtStart != null && !confirmed
        if (confirmed) selectionOverride = null
    }
    val selectionMsg = stringResource(R.string.torrent_selection_applied)

    if (torrent.files.isEmpty()) {
        Text(
            stringResource(R.string.torrent_files_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    val engineSel = engineSelection
    if (engineSel == null && selectionOverride == null) {
        Row(
            Modifier.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.torrent_files_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    val selection = selectionOverride ?: engineSel.orEmpty()
    TorrentFileTree(
        files = torrent.files,
        selection = selection,
        onSelectionChange = { selectionOverride = it },
        treeKey = torrentKey,
        maxHeight = 380.dp,
        engineSelection = engineSel,
        onOpenFile = { file ->
            openTorrentFile(context, torrent.outputFolder, file.path, onFeedback)
        }
    )
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(R.string.torrent_apply_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (selection.isEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.torrent_select_at_least_one),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    } else if (pending) {
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.torrent_selection_pending),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            vm.updateTorrentFiles(torrent.id, selection, selectionMsg)
        },
        enabled = selection.isNotEmpty() && pending,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    ) {
        Text(stringResource(R.string.torrent_apply_selection))
    }
}

/** Abre arquivo concluído do torrent via FileProvider (pasta do app). */
fun openTorrentFile(
    context: android.content.Context,
    outputFolder: String,
    relativePath: String,
    onFeedback: (String) -> Unit
) {
    runCatching {
        val file = java.io.File(outputFolder, relativePath)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file
        )
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(ext) ?: "*/*"
        val intent = android.content.Intent(
            android.content.Intent.ACTION_VIEW
        ).apply {
            setDataAndType(uri, mime)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            android.content.Intent.createChooser(intent, file.name)
        )
    }.onFailure { onFeedback(torrentErrorText(it, UserAction.OPEN_FILE)) }
}

/** Lê um .torrent com teto de 16 MiB (mesmo teto do motor Rust). */
fun readTorrentBytes(context: android.content.Context, uri: Uri): ByteArray? =
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > 16 * 1024 * 1024) return@use null
                out.write(buffer, 0, read)
            }
            if (total == 0) null else out.toByteArray()
        }
    }.getOrNull()
