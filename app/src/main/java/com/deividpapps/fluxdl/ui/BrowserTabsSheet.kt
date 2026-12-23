package com.deividpapps.fluxdl.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.BrowserTabState
import com.deividpapps.fluxdl.data.DetectedMediaKind
import com.deividpapps.fluxdl.data.DetectedVideo
import com.deividpapps.fluxdl.data.filterBrowserTabs
import com.deividpapps.fluxdl.data.formatAddressForDisplay
import com.deividpapps.fluxdl.data.formatVideoDuration
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.BrowserPreviewBlockReason
import com.deividpapps.fluxdl.data.browserPreviewAllowed
import com.deividpapps.fluxdl.data.browserPreviewBlockReason
import com.deividpapps.fluxdl.data.browserPreviewRetryable
import com.deividpapps.fluxdl.data.isPlaylistContentType
import com.deividpapps.fluxdl.data.PREVIEW_PLAYLIST_SCAN_MAX_BYTES
import com.deividpapps.fluxdl.data.PlaylistPrefixVerdict
import com.deividpapps.fluxdl.data.posterRedirectAllowed
import com.deividpapps.fluxdl.data.previewContentEncodingAcceptable
import com.deividpapps.fluxdl.data.previewHeaders
import com.deividpapps.fluxdl.data.previewUpstreamHeaders
import com.deividpapps.fluxdl.data.posterRequestHeaders
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Grade de guias estilo Chrome: miniatura capturada da página (quando há),
 * senão inicial do host — nunca imagem inventada. Busca nas guias, fechar
 * individual e nova guia.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TabsGridSheet(
    tabs: List<BrowserTabState>,
    activeId: String,
    thumbnails: Map<String, Bitmap>,
    // Pendências aguardando decisão por guia: badge no cartão da guia
    // dona (guia de fundo com pendência não espera invisível).
    pendingCounts: Map<String, Int> = emptyMap(),
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onNewTab: () -> Unit,
    onNewIncognitoTab: () -> Unit = {}
) {
    var query by remember { mutableStateOf("") }
    val tabsSearchLabel = stringResource(R.string.browser_tabs_search)
    // Guia nova sem título aparece como "Nova guia": a busca precisa
    // encontrar pelo nome exibido, não só por título/URL crus.
    val newTabLabel = stringResource(R.string.browser_new_tab)
    val incognitoTabLabel = stringResource(R.string.browser_new_incognito_tab)
    val shown = remember(tabs, query, newTabLabel, incognitoTabLabel) {
        filterBrowserTabs(tabs, query, newTabLabel, incognitoTabLabel)
    }
    val sheetMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = sheetMaxHeight)
                .padding(horizontal = 20.dp).padding(bottom = 24.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.browser_tabs_title, tabs.size),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onNewTab, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.browser_new_tab)
                    )
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(
                            R.string.browser_close_named,
                            stringResource(R.string.browser_tabs)
                        )
                    )
                }
            }
            if (tabs.size > 3) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.browser_tabs_search)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = tabsSearchLabel
                        }
                )
            }
            if (shown.isEmpty()) {
                // Rolável e encolhível como as listas de links/histórico:
                // em paisagem/tela baixa o vazio (~390dp com cabeçalho,
                // busca e botão) estourava os 88% e cortava o Nova guia.
                Column(
                    Modifier.weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                ) {
                    BrowserEmptyState(
                        icon = Icons.Filled.Search,
                        title = stringResource(
                            R.string.browser_tabs_no_result_title
                        ),
                        description = stringResource(
                            R.string.browser_tabs_no_result
                        )
                    )
                }
            } else {
                LazyVerticalGrid(
                    // 132dp: em 320dp (280dp úteis) cabem 2 colunas;
                    // com 150dp caía pra 1 coluna gigante.
                    columns = GridCells.Adaptive(minSize = 132.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f, fill = false).padding(top = 8.dp)
                ) {
                    items(shown, key = { it.id }) { tab ->
                        TabCard(
                            tab = tab,
                            selected = tab.id == activeId,
                            thumbnail = thumbnails[tab.id],
                            pendingCount = pendingCounts[tab.id] ?: 0,
                            onSelect = { onSelect(tab.id) },
                            onClose = { onClose(tab.id) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            // 320dp: dois botões lado a lado espremiam "Nova guia
            // anônima" até virar reticências; estreito empilha.
            val narrowTabsFooter =
                LocalConfiguration.current.screenWidthDp < 380
            val newTabButton: @Composable (Modifier) -> Unit = { modifier ->
                OutlinedButton(
                    onClick = onNewTab,
                    modifier = modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.browser_new_tab),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val newIncognitoButton: @Composable (Modifier) -> Unit =
                { modifier ->
                    OutlinedButton(
                        onClick = onNewIncognitoTab,
                        modifier = modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Filled.VisibilityOff,
                            contentDescription = null
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                R.string.browser_new_incognito_tab
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            if (narrowTabsFooter) {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    newTabButton(Modifier.fillMaxWidth())
                    newIncognitoButton(Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    newTabButton(Modifier.weight(1f))
                    newIncognitoButton(Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(8.dp))
            // Limites da anônima também neste caminho de entrada,
            // antes de abrir (não só na home da guia nova).
            Text(
                text = stringResource(
                    R.string.browser_incognito_limits_short
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TabCard(
    tab: BrowserTabState,
    selected: Boolean,
    thumbnail: Bitmap?,
    pendingCount: Int = 0,
    onSelect: () -> Unit,
    onClose: () -> Unit
) {
    val host = hostFromUrl(tab.url)
    val tabTitle = tab.displayTitle.ifBlank {
        stringResource(
            if (tab.incognito) {
                R.string.browser_new_incognito_tab
            } else {
                R.string.browser_new_tab
            }
        )
    }
    val pendingDescription = if (pendingCount > 0) {
        pluralStringResource(
            R.plurals.browser_pending_badge_description,
            pendingCount, pendingCount
        )
    } else {
        null
    }
    val cardDescription = listOfNotNull(
        // "Atual" quem anuncia é o selected abaixo: repetir "Guia
        // atual," na descrição fazia o TalkBack falar duas vezes.
        // Anônima é anunciada no nome, não só pela cor/ícone.
        stringResource(
            if (tab.incognito) {
                R.string.browser_tab_incognito_description
            } else {
                R.string.browser_tab_description
            },
            tabTitle
        ),
        host?.takeIf { it != tabTitle },
        pendingDescription
    ).joinToString(", ")
    Box(Modifier.fillMaxWidth()) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier.border(
                        2.dp, MaterialTheme.colorScheme.primary,
                        MaterialTheme.shapes.medium
                    )
                } else {
                    Modifier
                }
            )
            .clip(MaterialTheme.shapes.medium)
            // Um nó só: título, host, pendências e o estado "atual"
            // (selected) — antes a guia ativa era só a borda. O fechar
            // fica fora da fusão, como irmão sobreposto abaixo.
            .semantics(mergeDescendants = true) {
                contentDescription = cardDescription
                if (selected) this.selected = true
            }
            .clickable(role = Role.Button, onClick = onSelect)
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .padding(start = 12.dp, end = 50.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
                    Box(
                        Modifier.size(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = (host ?: "F").removePrefix("www.")
                                .take(1).uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = tabTitle,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Box(
                Modifier.fillMaxWidth().aspectRatio(4f / 3f)
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                if (thumbnail != null && !thumbnail.isRecycled) {
                    Image(
                        bitmap = thumbnail.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        Modifier.fillMaxSize().padding(12.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            if (tab.incognito) {
                                Icons.Filled.VisibilityOff
                            } else {
                                Icons.Filled.Movie
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (tab.hasPage) {
                                formatAddressForDisplay(tab.url)
                            } else {
                                stringResource(R.string.browser_new_tab)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (tab.incognito) {
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(8.dp)
                    ) {
                        Row(
                            Modifier.padding(
                                horizontal = 8.dp, vertical = 4.dp
                            ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Filled.VisibilityOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme
                                    .onSecondaryContainer,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(
                                    R.string.browser_incognito_badge
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme
                                    .onSecondaryContainer
                            )
                        }
                    }
                }
                if (pendingCount > 0) {
                    Badge(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                    ) {
                        Text(
                            if (pendingCount > 99) {
                                "99+"
                            } else {
                                pendingCount.toString()
                            }
                        )
                    }
                }
            }
        }
    }
    IconButton(
        onClick = onClose,
        modifier = Modifier.align(Alignment.TopEnd).size(48.dp)
    ) {
        Icon(
            Icons.Filled.Close,
            contentDescription = stringResource(
                R.string.browser_close_tab, tabTitle
            ),
            modifier = Modifier.size(18.dp)
        )
    }
    }
}

/**
 * Folha de vídeos detectados (estilo 1DM): prévia tocável com VideoView
 * (headers/cookies/referer), baixar só por ação do usuário. HLS e
 * DASH abrem a escolha de qualidade e baixam os segmentos de
 * verdade ([HlsQualityPicker]/[DashQualityPicker]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideosSheet(
    vm: FluxViewModel,
    videos: List<DetectedVideo>,
    headersFor: (DetectedVideo) -> Map<String, String>,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onDownload: (DetectedVideo) -> Unit,
    onSegmentAdded: () -> Unit
) {
    var preview by remember { mutableStateOf<DetectedVideo?>(null) }
    var expandedStreamUrl by remember { mutableStateOf<String?>(null) }
    val sheetMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.9f).dp
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        // Folha inteira rolável (cabeçalho + prévia + lista): em tela baixa
        // ou fonte grande nada fica empurrado pra fora.
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = sheetMaxHeight)
                .padding(horizontal = 20.dp).padding(bottom = 24.dp)
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.browser_videos_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(
                                R.string.browser_close_named,
                                stringResource(R.string.browser_videos_title)
                            )
                        )
                    }
                }
            }
            if (videos.isEmpty()) {
                item {
                    BrowserEmptyState(
                        icon = Icons.Filled.Movie,
                        title = stringResource(R.string.browser_videos_empty_title),
                        description = stringResource(R.string.browser_videos_empty)
                    )
                }
            } else {
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.browser_videos_count,
                                videos.size, videos.size
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        val clearVideosDescription = stringResource(
                            R.string.browser_clear_videos_named
                        )
                        TextButton(
                            onClick = {
                                preview = null
                                onClear()
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = clearVideosDescription
                                }
                        ) {
                            Text(stringResource(R.string.browser_clear_links))
                        }
                    }
                }
                val current = preview
                if (current != null) {
                    item {
                        VideoPreview(
                            video = current,
                            headers = remember(current.url) { previewHeaders(headersFor(current)) },
                            onClose = { preview = null }
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }
                items(videos, key = { it.url }) { video ->
                    VideoRow(
                        video = video,
                        headers = remember(video.url) { headersFor(video) },
                        isPreviewing = preview?.url == video.url,
                        onPreview = { preview = video },
                        onDownload = { onDownload(video) },
                        streamExpanded = expandedStreamUrl == video.url,
                        onToggleStream = {
                            expandedStreamUrl =
                                if (expandedStreamUrl == video.url) {
                                    null
                                } else {
                                    video.url
                                }
                        },
                        streamPicker = {
                            // Headers recapturados no toque (cookie
                            // fresco), não os da composição da linha.
                            if (video.kind == DetectedMediaKind.DASH) {
                                DashQualityPicker(
                                    vm = vm,
                                    url = video.url,
                                    pageUrl = video.pageUrl,
                                    headersProvider = {
                                        headersFor(video)
                                    },
                                    fileNameBase =
                                        com.deividpapps.fluxdl.data
                                            .hlsFileNameBase(
                                                video.title, video.url
                                            ),
                                    onAdded = onSegmentAdded
                                )
                            } else {
                                HlsQualityPicker(
                                    vm = vm,
                                    url = video.url,
                                    pageUrl = video.pageUrl,
                                    headersProvider = {
                                        headersFor(video)
                                    },
                                    fileNameBase =
                                        com.deividpapps.fluxdl.data
                                            .hlsFileNameBase(
                                                video.title, video.url
                                            ),
                                    durationSeconds =
                                        video.durationSeconds,
                                    onAdded = onSegmentAdded
                                )
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoRow(
    video: DetectedVideo,
    headers: Map<String, String>,
    isPreviewing: Boolean,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    streamExpanded: Boolean = false,
    onToggleStream: () -> Unit = {},
    streamPicker: @Composable () -> Unit = {}
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PosterThumb(video = video, headers = headers)
            Spacer(Modifier.width(12.dp))
            Column(
                Modifier.weight(1f).semantics(mergeDescendants = true) {}
            ) {
                Text(
                    text = video.displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = listOfNotNull(
                    video.format.ifBlank { null },
                    video.host,
                    formatVideoDuration(video.durationSeconds),
                    video.sizeBytes?.takeIf { it > 0 }?.let { formatBytes(it) }
                ).joinToString(" • ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (video.kind != DetectedMediaKind.VIDEO) {
                    Text(
                        text = stringResource(
                            if (video.kind == DetectedMediaKind.HLS) {
                                R.string.browser_video_hls_note
                            } else {
                                R.string.browser_video_playlist_note
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Prévia só de arquivo direto: playlist HLS/DASH buscaria
            // segmentos sem política (ver resolvePreviewUrl).
            val previewDescription = stringResource(
                R.string.browser_video_preview_named, video.displayTitle
            )
            OutlinedButton(
                onClick = onPreview,
                enabled = !isPreviewing &&
                    video.kind == DetectedMediaKind.VIDEO,
                modifier = Modifier.heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = previewDescription
                    }
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.browser_video_preview))
            }
            Spacer(Modifier.width(8.dp))
            val downloadDescription = stringResource(
                R.string.browser_download_named, video.displayTitle
            )
            Button(
                onClick = {
                    if (video.kind == DetectedMediaKind.HLS ||
                        video.kind == DetectedMediaKind.DASH
                    ) {
                        onToggleStream()
                    } else {
                        onDownload()
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = downloadDescription
                    }
            ) {
                Icon(
                    Icons.Filled.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(
                        if (video.kind == DetectedMediaKind.HLS) {
                            R.string.browser_video_download_m3u8
                        } else if (video.kind == DetectedMediaKind.DASH) {
                            R.string.browser_video_download_mpd
                        } else {
                            R.string.browser_download_action
                        }
                    )
                )
            }
        }
        if (video.kind != DetectedMediaKind.VIDEO && streamExpanded) {
            Spacer(Modifier.height(8.dp))
            streamPicker()
        }
    }
}

/** Poster real do DOM quando houver; senão ícone. Carga fora da main, teto. */
@Composable
private fun PosterThumb(video: DetectedVideo, headers: Map<String, String>) {
    val posterUrl = video.posterUrl
    val bitmap by produceState<Bitmap?>(null, posterUrl) {
        value = if (posterUrl.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { loadPosterBitmap(posterUrl, video, headers) }
        }
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.size(width = 72.dp, height = 48.dp)
    ) {
        val bmp = bitmap
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/**
 * Poster com headers POR DESTINO (cookie só same-host, ver
 * [posterRequestHeaders]) e redirect manual: sem downgrade, sem salto
 * público -> local, teto de saltos e de bytes.
 */
private fun loadPosterBitmap(
    posterUrl: String,
    video: DetectedVideo,
    videoHeaders: Map<String, String>
): Bitmap? {
    var current = posterUrl
    var hops = 0
    while (true) {
        val headers = posterRequestHeaders(
            posterUrl = current,
            videoUrl = video.url,
            pageUrl = video.pageUrl,
            videoHeaders = videoHeaders
        ) ?: return null
        if (resolvesToPrivateFromPublicPage(current, video.pageUrl)) {
            return null
        }
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                instanceFollowRedirects = false
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                if (hops >= 3) return null
                val location = conn.getHeaderField("Location") ?: return null
                val next = try {
                    URI(current).resolve(location).toString()
                } catch (_: Exception) {
                    return null
                }
                if (!posterRedirectAllowed(current, next, video.pageUrl)) {
                    return null
                }
                current = next
                hops++
                continue
            }
            if (code !in 200..299) return null
            val bytes = conn.inputStream.use { input ->
                val buffer = ByteArray(512 * 1024)
                var total = 0
                while (total < buffer.size) {
                    val read = input.read(buffer, total, buffer.size - total)
                    if (read < 0) break
                    total += read
                }
                buffer.copyOf(total)
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / sample > 288 || bounds.outHeight / sample > 192) {
                sample *= 2
            }
            return BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (_: Exception) {
            return null
        } finally {
            conn?.disconnect()
        }
    }
}


/**
 * Probe da prévia (classificação rápida pra UI): resolve redirects
 * MANUALMENTE (teto 3) com a política do poster — sem downgrade, sem
 * público->local, DNS-check por salto — via GET Range do início até
 * o teto de varredura de playlist (não
 * HEAD: servidor pode responder HEAD 200 e GET 302 pra LAN). Só
 * arquivo direto: HLS/DASH NÃO têm prévia (Content-Type de playlist
 * ou magic bytes #EXTM3U/<MPD numa URL .mp4 barram com motivo
 * próprio, sem retry).
 *
 * O probe NÃO é a barreira do player: quem toca é o
 * [BrowserPreviewProxy] loopback, que reaplica esta política em CADA
 * pedido do MediaPlayer (inicial e seek) — redirect só-para-o-player
 * pra http:// ou LAN é barrado lá, não aqui. URL nula = barrada/
 * falhou no probe, com o motivo pra UI explicar sem nem abrir player.
 */
private data class PreviewResolution(
    val url: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val blockReason: BrowserPreviewBlockReason =
        BrowserPreviewBlockReason.NOT_ALLOWED
)

private fun resolvePreviewUrl(
    video: DetectedVideo,
    headers: Map<String, String>
): PreviewResolution {
    if (video.kind != DetectedMediaKind.VIDEO) return PreviewResolution()
    var current = video.url
    // Motivo calculado do salto que barrou (downgrade/local/genérico),
    // mapeado no ponto do bloqueio: DNS público->privado é
    // LOCAL_FROM_PUBLIC e http não confirmado é NOT_ALLOWED, ambos
    // sem retry — nunca o NONE do host textual.
    fun blocked(
        url: String = current,
        dnsResolvesToPrivate: Boolean = false
    ): PreviewResolution = PreviewResolution(
        blockReason = browserPreviewBlockReason(
            url, video.pageUrl,
            dnsResolvesToPrivate = dnsResolvesToPrivate
        )
    )
    var hops = 0
    while (true) {
        if (!browserPreviewAllowed(current, video.pageUrl)) {
            return blocked()
        }
        if (resolvesToPrivateFromPublicPage(current, video.pageUrl)) {
            return blocked(dnsResolvesToPrivate = true)
        }
        var conn: HttpURLConnection? = null
        try {
            // Mesma allowlist do proxy (UA + Referer recalculado +
            // Range + Accept-Encoding identity): Authorization/
            // X-Api-Key/Cookie não saem nem no probe.
            val hopHeaders = previewUpstreamHeaders(
                headers, current,
                "bytes=0-${PREVIEW_PLAYLIST_SCAN_MAX_BYTES - 1}"
            )
            conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                instanceFollowRedirects = false
                hopHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                if (hops >= 3) {
                    return PreviewResolution(
                        blockReason =
                            BrowserPreviewBlockReason.NOT_ALLOWED
                    )
                }
                val location = conn.getHeaderField("Location")
                    ?: return PreviewResolution(
                        blockReason =
                            BrowserPreviewBlockReason.NOT_ALLOWED
                    )
                val next = try {
                    URI(current).resolve(location).toString()
                } catch (_: Exception) {
                    return PreviewResolution(
                        blockReason =
                            BrowserPreviewBlockReason.NOT_ALLOWED
                    )
                }
                if (!posterRedirectAllowed(current, next, video.pageUrl)) {
                    // Motivo do DESTINO barrado, não do salto atual.
                    return blocked(next)
                }
                current = next
                hops++
                continue
            }
            if (code !in 200..299) return blocked()
            if (!previewContentEncodingAcceptable(
                    conn.getHeaderField("Content-Encoding")
                )
            ) {
                // Gzip apesar do identity pedido: prévia não serve
                // corpo codificado como vídeo cru.
                return blocked()
            }
            if (isPlaylistContentType(conn.contentType)) {
                return PreviewResolution(
                    blockReason =
                        BrowserPreviewBlockReason.PLAYLIST_DISGUISED
                )
            }
            // Magic bytes: playlist com Content-Type forjado/ausente
            // (#EXTM3U / <MPD) também não vira prévia, mesmo com
            // padding/comentário XML antes do magic (varredura até o
            // teto, igual à do proxy).
            val verdict = try {
                conn.inputStream.use { input ->
                    readPlaylistScanPrefix(input).verdict
                }
            } catch (_: Exception) {
                // Falha de leitura barra, nunca aprova (fail-closed).
                return blocked()
            }
            if (verdict == PlaylistPrefixVerdict.PLAYLIST) {
                return PreviewResolution(
                    blockReason =
                        BrowserPreviewBlockReason.PLAYLIST_DISGUISED
                )
            }
            return PreviewResolution(
                current, hopHeaders, BrowserPreviewBlockReason.NONE
            )
        } catch (_: Exception) {
            return blocked()
        } finally {
            conn?.disconnect()
        }
    }
}

/** Sessão de prévia: proxy loopback vivo ou motivo do bloqueio. */
private data class PreviewSession(
    val proxy: BrowserPreviewProxy? = null,
    val blockReason: BrowserPreviewBlockReason =
        BrowserPreviewBlockReason.NOT_ALLOWED
)

/**
 * Prévia com VideoView/MediaPlayer via proxy loopback
 * ([BrowserPreviewProxy]): o player só conhece 127.0.0.1 com token de
 * sessão, nunca a URL real — redirect do GET do player pra downgrade/
 * LAN é validado salto a salto por nós e barrado. Sem Cookie nos
 * headers upstream. Para ao fechar, trocar ou sair: o proxy fecha no
 * dispose da sessão (listener, sockets e upstreams derrubados).
 */
@Composable
private fun VideoPreview(
    video: DetectedVideo,
    headers: Map<String, String>,
    onClose: () -> Unit
) {
    var attempt by remember(video.url) { mutableIntStateOf(0) }
    var playerError by remember(video.url, attempt) { mutableStateOf(false) }
    var playerBlockReason by remember(video.url, attempt) {
        mutableStateOf<BrowserPreviewBlockReason?>(null)
    }
    var buffering by remember(video.url, attempt) { mutableStateOf(true) }
    // Probe classifica (motivo rápido sem abrir player); aprovado, o
    // proxy nasce e é ele quem busca de verdade, por pedido do player.
    // Retry refaz probe + proxy novo (token novo), sem Cookie.
    val session by produceState<PreviewSession?>(
        null, video.url, attempt
    ) {
        // Retry/troca: sessão velha sai já (DisposableEffect fecha o
        // proxy dela) em vez de tocar pelo proxy antigo até o novo nascer.
        value = null
        var created: BrowserPreviewProxy? = null
        try {
            value = withContext(Dispatchers.IO) {
                val probe = resolvePreviewUrl(video, headers)
                if (probe.url == null) {
                    PreviewSession(blockReason = probe.blockReason)
                } else {
                    val proxy = try {
                        BrowserPreviewProxy(video, headers)
                    } catch (_: Exception) {
                        null
                    }
                    created = proxy
                    if (proxy == null) {
                        PreviewSession(
                            blockReason =
                                BrowserPreviewBlockReason.NOT_ALLOWED
                        )
                    } else {
                        PreviewSession(
                            proxy = proxy,
                            blockReason = BrowserPreviewBlockReason.NONE
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            // Saiu da tela no meio da criação: proxy sem dono fecha já,
            // nunca fica escutando loopback órfão.
            created?.close()
            throw e
        }
    }
    // Proxy vive exatamente enquanto a sessão está na tela: troca de
    // sessão (retry/troca de vídeo) e dispose fecham o anterior.
    DisposableEffect(session) {
        val proxy = session?.proxy
        onDispose { proxy?.close() }
    }
    val proxy = session?.proxy
    val blockReason = playerBlockReason ?: session?.blockReason
    val failed = playerError || (session != null && proxy == null)
    // Retry só pra falha que pode mudar (rede/player); motivo de
    // política/formato (cleartext/local/playlist) não muda com retry.
    val retryable = failed &&
        browserPreviewRetryable(blockReason, playerError)
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.medium)
                .background(Color.Black)
        ) {
            if (proxy != null && !playerError) {
                key(proxy.url, attempt) {
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                val controller = MediaController(ctx)
                                controller.setAnchorView(this)
                                setMediaController(controller)
                                setOnErrorListener { _, _, _ ->
                                    // Motivo de política barrado no
                                    // proxy (redirect do player) vira
                                    // mensagem própria, sem retry morto.
                                    playerBlockReason = proxy.lastBlockReason
                                        .takeIf {
                                            it != BrowserPreviewBlockReason
                                                .NONE
                                        }
                                    playerError = true
                                    buffering = false
                                    true
                                }
                                setOnPreparedListener {
                                    buffering = false
                                    it.start()
                                }
                                setOnInfoListener { _, what, _ ->
                                    when (what) {
                                        android.media.MediaPlayer
                                            .MEDIA_INFO_BUFFERING_START ->
                                            buffering = true
                                        android.media.MediaPlayer
                                            .MEDIA_INFO_BUFFERING_END ->
                                            buffering = false
                                    }
                                    false
                                }
                                // Só loopback com token: a URL real e
                                // os headers nunca chegam ao player.
                                try {
                                    setVideoURI(Uri.parse(proxy.url))
                                } catch (_: Exception) {
                                    playerError = true
                                    buffering = false
                                }
                            }
                        },
                        onRelease = { view ->
                            try {
                                view.stopPlayback()
                            } catch (_: Exception) {
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            if (!failed && (proxy == null || buffering)) {
                // Buffering visível e nomeado (TalkBack), nunca tela
                // preta fingindo que está tocando. Caixa só no centro:
                // não cobre a área do MediaController (pausar/seek
                // continuam tocáveis durante o buffering).
                val bufferingDescription = stringResource(
                    R.string.browser_video_preview_buffering
                )
                Box(
                    Modifier.align(Alignment.Center)
                        .semantics(mergeDescendants = true) {
                            contentDescription = bufferingDescription
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = bufferingDescription,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White
                        )
                    }
                }
            }
            if (failed) {
                Box(
                    Modifier.fillMaxSize().padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(
                                when (blockReason) {
                                    BrowserPreviewBlockReason
                                        .CLEARTEXT_DOWNGRADE ->
                                        R.string
                                            .browser_video_preview_cleartext_error
                                    BrowserPreviewBlockReason
                                        .LOCAL_FROM_PUBLIC ->
                                        R.string
                                            .browser_video_preview_local_error
                                    BrowserPreviewBlockReason
                                        .PLAYLIST_DISGUISED ->
                                        R.string
                                            .browser_video_preview_playlist_error
                                    else ->
                                        R.string.browser_video_preview_error
                                }
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White
                        )
                        if (retryable) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = { attempt++ },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    stringResource(
                                        R.string.browser_video_preview_retry
                                    ),
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = video.displayTitle,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            val closePreviewDescription = stringResource(
                R.string.browser_video_close_preview_named, video.displayTitle
            )
            TextButton(
                onClick = onClose,
                modifier = Modifier.heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = closePreviewDescription
                    }
            ) {
                Text(stringResource(R.string.close))
            }
        }
    }
}
