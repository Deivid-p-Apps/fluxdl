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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.platform.LocalContext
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
import com.deividpapps.fluxdl.data.isLocalOrPrivateHost
import com.deividpapps.fluxdl.data.browserPreviewAllowed
import com.deividpapps.fluxdl.data.isPlaylistBodyPrefix
import com.deividpapps.fluxdl.data.posterRedirectAllowed
import com.deividpapps.fluxdl.data.previewHeaders
import com.deividpapps.fluxdl.data.refererForDestination
import com.deividpapps.fluxdl.data.posterRequestHeaders
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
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
    onNewTab: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val tabsSearchLabel = stringResource(R.string.browser_tabs_search)
    // Guia nova sem título aparece como "Nova guia": a busca precisa
    // encontrar pelo nome exibido, não só por título/URL crus.
    val newTabLabel = stringResource(R.string.browser_new_tab)
    val shown = remember(tabs, query, newTabLabel) {
        filterBrowserTabs(tabs, query, newTabLabel)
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
            OutlinedButton(
                onClick = onNewTab,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.browser_new_tab))
            }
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
        stringResource(R.string.browser_new_tab)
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
        stringResource(R.string.browser_tab_description, tabTitle),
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
                            Icons.Filled.Movie,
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
 * (headers/cookies/referer), baixar só por ação do usuário. HLS/DASH são
 * playlist/manifesto — o aviso diz que o motor baixa esse arquivo, não os
 * segmentos unidos.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideosSheet(
    videos: List<DetectedVideo>,
    headersFor: (DetectedVideo) -> Map<String, String>,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onDownload: (DetectedVideo) -> Unit
) {
    var preview by remember { mutableStateOf<DetectedVideo?>(null) }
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
                        onDownload = { onDownload(video) }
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
    onDownload: () -> Unit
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
                        text = stringResource(R.string.browser_video_playlist_note),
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
                onClick = onDownload,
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
 * DNS rebinding: nome público resolvendo pra IP privado não é buscado
 * a partir de página pública. TOCTOU residual declarado: a conexão
 * resolve de novo e um TTL 0 pode trocar a resposta entre as duas —
 * fechar isso exigiria conectar no IP validado com SNI/Host manuais.
 */
private fun resolvesToPrivateFromPublicPage(
    url: String,
    pageUrl: String
): Boolean {
    if (isLocalOrPrivateHost(hostFromUrl(pageUrl))) return false
    return try {
        java.net.InetAddress.getAllByName(hostFromUrl(url))
            .any { isLocalOrPrivateHost(it.hostAddress) }
    } catch (_: Exception) {
        true
    }
}

/**
 * Resolve redirects da prévia MANUALMENTE (teto 3) com a mesma
 * política do poster: sem downgrade, sem público->local, DNS-check por
 * salto. O MediaPlayer recebe só a URL final já validada. GET Range
 * 0-4095 (não HEAD: servidor pode responder HEAD 200 e GET 302 pra LAN;
 * o método validado é o método que o player usa), corpo nunca lido.
 * Só arquivo direto: HLS/DASH NÃO têm prévia — segmento de playlist é
 * buscado pelo player sem política, então playlist público apontando
 * pra LAN ficaria fora do controle; Content-Type final de playlist
 * numa URL .mp4 também barra. Referer recalculado POR SALTO e pro
 * host final entregue ao player (redirect cross-host não recebe
 * caminho/query da página). Residual declarado: servidor que
 * diferencia Range 0-4095 do GET do player pode redirecionar só o
 * segundo — mesma classe do TOCTOU de DNS, sem garantia absoluta.
 * Null = barrada/falhou.
 */
private fun resolvePreviewUrl(
    video: DetectedVideo,
    headers: Map<String, String>
): Pair<String, Map<String, String>>? {
    if (video.kind != DetectedMediaKind.VIDEO) return null
    var current = video.url
    var hops = 0
    while (true) {
        if (!browserPreviewAllowed(current, video.pageUrl)) return null
        if (resolvesToPrivateFromPublicPage(current, video.pageUrl)) {
            return null
        }
        var conn: HttpURLConnection? = null
        try {
            val hopHeaders = headers.toMutableMap()
            val safeReferer = refererForDestination(
                headers["Referer"], current
            )
            if (safeReferer == null) {
                hopHeaders.remove("Referer")
            } else {
                hopHeaders["Referer"] = safeReferer
            }
            conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                instanceFollowRedirects = false
                setRequestProperty("Range", "bytes=0-4095")
                hopHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                if (hops >= 3) return null
                val location = conn.getHeaderField("Location")
                    ?: return null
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
            val contentType = conn.contentType
                ?.substringBefore(';')?.trim()?.lowercase()
            if (contentType == "application/vnd.apple.mpegurl" ||
                contentType == "application/x-mpegurl" ||
                contentType == "audio/mpegurl" ||
                contentType == "audio/x-mpegurl" ||
                contentType == "application/dash+xml"
            ) {
                return null
            }
            // Magic bytes: playlist com Content-Type forjado/ausente
            // (#EXTM3U / <MPD) também não vira prévia.
            val prefix = try {
                conn.inputStream.use { input ->
                    val buffer = ByteArray(4096)
                    var total = 0
                    while (total < buffer.size) {
                        val read = input.read(
                            buffer, total, buffer.size - total
                        )
                        if (read < 0) break
                        total += read
                    }
                    String(buffer, 0, total, Charsets.UTF_8)
                }
            } catch (_: Exception) {
                // Falha de leitura barra, nunca aprova (fail-closed).
                return null
            }
            if (isPlaylistBodyPrefix(prefix)) {
                return null
            }
            return current to hopHeaders
        } catch (_: Exception) {
            return null
        } finally {
            conn?.disconnect()
        }
    }
}

/**
 * Prévia com VideoView/MediaPlayer; para ao fechar, trocar ou sair.
 * Sem Cookie nos headers e sem salto público->local (ver
 * browserPreviewAllowed/previewHeaders).
 */
@Composable
private fun VideoPreview(
    video: DetectedVideo,
    headers: Map<String, String>,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var error by remember(video.url) { mutableStateOf(false) }
    // Redirect resolvido por nós antes do MediaPlayer (ver
    // resolvePreviewUrl e o residual declarado lá).
    val resolved by produceState<Pair<String, Map<String, String>>?>(
        null, video.url
    ) {
        value = withContext(Dispatchers.IO) {
            resolvePreviewUrl(video, headers)
        }
        if (value == null) error = true
    }
    val resolvedUrl = resolved?.first
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.medium)
                .background(Color.Black)
        ) {
            val playableUrl = resolvedUrl
            if (playableUrl != null) key(playableUrl) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            val controller = MediaController(ctx)
                            controller.setAnchorView(this)
                            setMediaController(controller)
                            setOnErrorListener { _, _, _ ->
                                error = true
                                true
                            }
                            setOnPreparedListener { it.start() }
                            // URL final já validada salto a salto;
                            // headers sem Cookie.
                            try {
                                setVideoURI(
                                    Uri.parse(playableUrl),
                                    resolved?.second ?: headers
                                )
                            } catch (_: Exception) {
                                error = true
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
            if (resolvedUrl == null && !error) {
                Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = Color.White)
                }
            }
            if (error) {
                Box(
                    Modifier.fillMaxSize().padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.browser_video_preview_error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White
                    )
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
    LaunchedEffect(video.url) { error = false }
}
