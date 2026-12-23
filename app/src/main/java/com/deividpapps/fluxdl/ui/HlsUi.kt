package com.deividpapps.fluxdl.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.formatVideoDuration
import com.deividpapps.fluxdl.data.hlsEstimatedBytes
import com.deividpapps.fluxdl.data.hlsVariantLabel
import com.deividpapps.fluxdl.service.SegmentRuntime
import kotlinx.coroutines.launch

/**
 * Escolha de qualidade HLS (folha de vídeos do navegador e folha de
 * novo download): lê a playlist, lista as variantes com
 * resolução/bitrate legíveis e baixa de verdade na qualidade
 * escolhida. Variante com áudio separado aparece desabilitada com o
 * motivo — nunca como download completo que sairia mudo.
 *
 * [headersProvider] é chamado no momento da leitura/adição (cookie
 * fresco do CookieManager), não na composição.
 */
@Composable
internal fun HlsQualityPicker(
    vm: FluxViewModel,
    url: String,
    pageUrl: String,
    headersProvider: () -> Map<String, String>,
    fileNameBase: String,
    durationSeconds: Double? = null,
    cookieProvider: ((String) -> String?)? = null,
    onAdded: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember(url) { mutableStateOf(true) }
    var inspect by remember(url) {
        mutableStateOf<SegmentRuntime.InspectResult?>(null)
    }
    var error by remember(url) { mutableStateOf<String?>(null) }
    // Erro ao adicionar não apaga a seleção nem a lista de qualidades.
    var addError by remember(url) { mutableStateOf<String?>(null) }
    var selectedIndex by remember(url) { mutableIntStateOf(-1) }
    var adding by remember(url) { mutableStateOf(false) }
    var reloadTick by remember(url) { mutableIntStateOf(0) }

    LaunchedEffect(url, reloadTick) {
        // Debounce: digitar o link não dispara inspect por tecla.
        if (reloadTick == 0) kotlinx.coroutines.delay(700)
        loading = true
        error = null
        addError = null
        val result = vm.inspectHls(
            context, url, headersProvider(), pageUrl, cookieProvider
        )
        loading = false
        result.onSuccess { found ->
            inspect = found
            val variants = found.variants
            selectedIndex = variants?.indexOfFirst {
                !it.requiresSeparateAudio
            } ?: -1
        }.onFailure { t ->
            error = t.message
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.hls_choose_quality),
            style = MaterialTheme.typography.titleSmall
        )
        Spacer(Modifier.height(4.dp))
        when {
            loading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.heightIn(min = 48.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.hls_loading_qualities),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            error != null -> {
                NoticeBanner(error!!, NoticeKind.ERROR)
                TextButton(
                    onClick = { reloadTick++ },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.hls_quality_retry))
                }
            }
            inspect != null -> {
                val found = inspect!!
                val variants = found.variants
                if (variants == null) {
                    val media = found.media
                    if (media != null) {
                        Text(
                            text = stringResource(
                                R.string.hls_single_quality_info,
                                media.segments.size,
                                formatVideoDuration(
                                    media.totalDurationSeconds
                                ) ?: "—"
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else if (variants.all { it.requiresSeparateAudio }) {
                    NoticeBanner(
                        stringResource(R.string.hls_all_separate_audio),
                        NoticeKind.INFO
                    )
                } else {
                    variants.forEachIndexed { index, variant ->
                        val label = hlsVariantLabel(variant)
                        val estimate = durationSeconds?.let {
                            hlsEstimatedBytes(
                                variant.averageBandwidthBps
                                    ?: variant.bandwidthBps, it
                            )
                        }?.takeIf { it > 0 }
                        val qualityDescription = stringResource(
                            R.string.hls_quality_named, label
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clickable(
                                    enabled = !variant.requiresSeparateAudio &&
                                        !adding,
                                    role = Role.RadioButton,
                                    onClick = { selectedIndex = index }
                                )
                                .semantics {
                                    contentDescription = qualityDescription
                                    selected = selectedIndex == index
                                }
                                .padding(vertical = 4.dp)
                        ) {
                            // Sem foco duplo: quem recebe o toque e o
                            // foco do TalkBack é a linha inteira.
                            RadioButton(
                                selected = selectedIndex == index,
                                onClick = null,
                                enabled = !variant.requiresSeparateAudio &&
                                    !adding
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = if (estimate != null) {
                                        label + " • " + stringResource(
                                            R.string.hls_estimated_size,
                                            formatBytes(estimate)
                                        )
                                    } else {
                                        label
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (
                                        variant.requiresSeparateAudio
                                    ) {
                                        MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                if (variant.requiresSeparateAudio) {
                                    Text(
                                        text = stringResource(
                                            R.string.hls_separate_audio_note
                                        ),
                                        style = MaterialTheme.typography
                                            .bodySmall,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
                addError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    NoticeBanner(message, NoticeKind.ERROR)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.hls_format_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                val canDownload = !adding && when {
                    found.variants == null -> found.media != null
                    else -> selectedIndex in found.variants.indices &&
                        !found.variants[selectedIndex]
                            .requiresSeparateAudio
                }
                Button(
                    enabled = canDownload,
                    onClick = {
                        adding = true
                        addError = null
                        scope.launch {
                            val variant = found.variants
                                ?.getOrNull(selectedIndex)
                            val result = vm.addHlsDownload(
                                context = context,
                                inspect = found,
                                variant = variant,
                                headers = headersProvider(),
                                pageUrl = pageUrl,
                                fileNameBase = fileNameBase,
                                cookieProvider = cookieProvider
                            )
                            adding = false
                            result.onSuccess { onAdded() }
                                .onFailure { t -> addError = t.message }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                ) {
                    if (adding) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.hls_adding))
                    } else {
                        Text(stringResource(R.string.hls_download_video))
                    }
                }
            }
        }
    }
}
