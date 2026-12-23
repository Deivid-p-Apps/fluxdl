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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.DashDelivery
import com.deividpapps.fluxdl.data.dashDeliveryFor
import com.deividpapps.fluxdl.data.dashQualityLabel
import com.deividpapps.fluxdl.data.formatBytes
import com.deividpapps.fluxdl.data.hlsEstimatedBytes
import com.deividpapps.fluxdl.service.SegmentRuntime
import kotlinx.coroutines.launch

/**
 * Escolha de qualidade DASH (folha de vídeos do navegador e folha de
 * novo download): lê o manifesto, lista as qualidades com
 * resolução/bitrate/codecs e baixa vídeo+áudio de verdade na
 * qualidade escolhida. A entrega é declarada antes do toque: MP4
 * único quando o Android junta os codecs; dois arquivos (vídeo +
 * áudio ao lado) quando não junta — nunca vídeo mudo em silêncio.
 *
 * [headersProvider] é chamado no momento da leitura/adição (cookie
 * fresco do CookieManager), não na composição.
 */
@Composable
internal fun DashQualityPicker(
    vm: FluxViewModel,
    url: String,
    pageUrl: String,
    headersProvider: () -> Map<String, String>,
    fileNameBase: String,
    cookieProvider: ((String) -> String?)? = null,
    onAdded: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember(url) { mutableStateOf(true) }
    var inspect by remember(url) {
        mutableStateOf<SegmentRuntime.DashInspectResult?>(null)
    }
    var error by remember(url) { mutableStateOf<String?>(null) }
    var addError by remember(url) { mutableStateOf<String?>(null) }
    var selectedIndex by remember(url) { mutableIntStateOf(-1) }
    var adding by remember(url) { mutableStateOf(false) }
    var reloadTick by remember(url) { mutableIntStateOf(0) }

    LaunchedEffect(url, reloadTick) {
        if (reloadTick == 0) kotlinx.coroutines.delay(700)
        loading = true
        error = null
        addError = null
        val result = vm.inspectDash(
            context, url, headersProvider(), pageUrl, cookieProvider
        )
        loading = false
        result.onSuccess { found ->
            inspect = found
            selectedIndex =
                if (found.manifest.qualities.isNotEmpty()) 0 else -1
        }.onFailure { t ->
            error = t.message
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.dash_choose_quality),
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
                    text = stringResource(R.string.dash_loading_qualities),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            error != null -> {
                NoticeBanner(error!!, NoticeKind.ERROR)
                TextButton(
                    onClick = { reloadTick++ },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.dash_quality_retry))
                }
            }
            inspect != null -> {
                val found = inspect!!
                val qualities = found.manifest.qualities
                qualities.forEachIndexed { index, quality ->
                    val label = dashQualityLabel(quality)
                    val estimate = hlsEstimatedBytes(
                        quality.bandwidthBps,
                        found.manifest.durationSeconds
                    ).takeIf { it > 0 }
                    val qualityDescription = stringResource(
                        R.string.dash_quality_named, label
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable(
                                enabled = !adding,
                                role = Role.RadioButton,
                                onClick = { selectedIndex = index }
                            )
                            .semantics {
                                contentDescription = qualityDescription
                                selected = selectedIndex == index
                            }
                            .padding(vertical = 4.dp)
                    ) {
                        RadioButton(
                            selected = selectedIndex == index,
                            onClick = null,
                            enabled = !adding
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (estimate != null) {
                                    label + " • " + stringResource(
                                        R.string.dash_estimated_size,
                                        formatBytes(estimate)
                                    )
                                } else {
                                    label
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (dashDeliveryFor(quality) ==
                                DashDelivery.TWO_FILES
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.dash_two_files_note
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
                // Qualidades menores cortadas pelo teto de
                // segurança: avisa quantas ficaram de fora — a
                // lista não finge ser tudo que o manifesto tem.
                if (found.manifest.omittedQualityCount > 0) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = pluralStringResource(
                            R.plurals.dash_omitted_qualities_plural,
                            found.manifest.omittedQualityCount,
                            found.manifest.omittedQualityCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant
                    )
                }
                // Qualidades sem áudio embutido descartadas porque
                // o áudio separado é inutilizável: avisa quantas e
                // por quê — não somem em silêncio da lista.
                if (found.manifest.discardedNoAudioCount > 0) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = pluralStringResource(
                            R.plurals.dash_discarded_no_audio_plural,
                            found.manifest.discardedNoAudioCount,
                            found.manifest.discardedNoAudioCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant
                    )
                }
                // Vários idiomas de áudio: declara qual vai junto
                // (o principal) e que os outros não são baixados —
                // troca de idioma nunca é silenciosa.
                if (found.manifest.audioLanguages.size > 1) {
                    val chosen = qualities.getOrNull(selectedIndex)
                        ?.audio?.language
                        ?: stringResource(
                            R.string.dash_audio_language_unknown
                        )
                    val others = found.manifest.audioLanguages
                        .filter { it != chosen }
                        .joinToString(", ")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.dash_audio_language_note,
                            chosen, others
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant
                    )
                }
                addError?.let { message ->
                    Spacer(Modifier.height(8.dp))
                    NoticeBanner(message, NoticeKind.ERROR)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.dash_format_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !adding &&
                        selectedIndex in qualities.indices,
                    onClick = {
                        adding = true
                        addError = null
                        scope.launch {
                            val result = vm.addDashDownload(
                                context = context,
                                inspect = found,
                                quality = qualities[selectedIndex],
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
                        Text(stringResource(R.string.dash_adding))
                    } else {
                        Text(stringResource(R.string.dash_download_video))
                    }
                }
            }
        }
    }
}
