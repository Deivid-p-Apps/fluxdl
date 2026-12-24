package com.deividpapps.fluxdl.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Hub
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.core.ProbeResult
import com.deividpapps.fluxdl.data.buildRetryAfterProbeRedirect
import com.deividpapps.fluxdl.data.extensionFromUrl
import com.deividpapps.fluxdl.data.fileNameFromUrl
import com.deividpapps.fluxdl.data.headersAfterUrlChange
import com.deividpapps.fluxdl.data.headersToText
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.UserAction
import com.deividpapps.fluxdl.data.humanizeEngineText
import com.deividpapps.fluxdl.data.humanizeError
import com.deividpapps.fluxdl.data.invalidHeaderLine
import com.deividpapps.fluxdl.data.NewDownloadKind
import com.deividpapps.fluxdl.data.classifyNewDownloadInput
import com.deividpapps.fluxdl.data.torrentErrorText
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.isValidSha256
import com.deividpapps.fluxdl.data.isProbablyCompleteHttpUrl
import com.deividpapps.fluxdl.data.mergeProbeJarCookies
import com.deividpapps.fluxdl.data.parseHeadersText
import com.deividpapps.fluxdl.data.parseProbeCookiesForUrl
import com.deividpapps.fluxdl.data.probeInfoText
import com.deividpapps.fluxdl.data.readableFolderName
import com.deividpapps.fluxdl.data.resolveProbeOutcome
import com.deividpapps.fluxdl.data.shouldApplyProbeResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class ScheduleOption(val labelRes: Int, val delayMs: Long) {
    NOW(R.string.now, 0L),
    IN_1H(R.string.in_1h, 3_600_000L),
    IN_3H(R.string.in_3h, 10_800_000L)
}

/** Folha inferior "Novo download" (fluxo único): link http, magnet,
 * infohash ou arquivo .torrent no mesmo campo — o tipo é detectado
 * e roteado (prévia de arquivos do torrent antes de baixar; probe
 * HTTP como sempre). Nunca baixa sozinho. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun NewDownloadSheet(
    vm: FluxViewModel,
    settings: com.deividpapps.fluxdl.data.AppSettings,
    initialUrl: String,
    onDismiss: () -> Unit,
    initialFileName: String? = null,
    initialHeaders: Map<String, String> = emptyMap(),
    initialNameFromDisposition: Boolean = false,
    cookieProvider: (String) -> String? = { null },
    onFeedback: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    // Texto compartilhado com link/magnet embutido já entra extraído
    // (mesma regra do botão Colar); content:// de .torrent não casa
    // com classify e segue cru para o LaunchedEffect abaixo.
    var url by remember(initialUrl, initialFileName) {
        mutableStateOf(
            classifyNewDownloadInput(initialUrl)
                .takeIf { it.kind != NewDownloadKind.UNKNOWN }?.value
                ?: initialUrl
        )
    }
    var fileName by remember(initialUrl, initialFileName) {
        mutableStateOf(
            initialFileName?.takeIf { it.isNotBlank() } ?: fileNameFromUrl(initialUrl)
        )
    }
    // true quando o nome já veio de Content-Disposition ou do probe: a
    // derivação automática a partir do slug da URL não pode sobrescrever.
    // Nome inicial derivado de slug NÃO trava a troca pelo nome real.
    var nameEdited by remember(initialUrl, initialFileName) {
        mutableStateOf(initialNameFromDisposition && !initialFileName.isNullOrBlank())
    }
    // true apenas quando o usuário digitou/colou um nome manualmente.
    var userEditedName by remember(initialUrl, initialFileName) {
        mutableStateOf(false)
    }
    var connections by remember { mutableFloatStateOf(settings.defaultConnections.toFloat()) }
    var priority by remember { mutableIntStateOf(0) }
    var schedule by remember { mutableStateOf(ScheduleOption.NOW) }
    var sha by remember { mutableStateOf("") }
    val inheritedHeadersText = remember(initialUrl, initialFileName, initialHeaders) {
        headersToText(initialHeaders)
    }
    var headersText by remember(initialUrl, initialFileName, initialHeaders) {
        mutableStateOf(inheritedHeadersText)
    }
    // Headers herdados (Cookie/Referer do site de origem) só valem pro host
    // de onde vieram; editados manualmente pelo usuário nunca são apagados.
    var userEditedHeaders by remember(initialUrl, initialFileName) {
        mutableStateOf(false)
    }
    var headersOriginHost by remember(initialUrl, initialFileName, initialHeaders) {
        mutableStateOf(
            if (initialHeaders.isEmpty()) null else hostFromUrl(initialUrl)
        )
    }
    // Job do probe automático num escopo próprio: trocar a URL não pode
    // cancelar a sondagem que precisa justamente tratar a troca.
    var autoProbeJob by remember { mutableStateOf<Job?>(null) }
    var probing by remember { mutableStateOf(false) }
    var probeInfo by remember { mutableStateOf<String?>(null) }
    // false = fallback não confirmado: banner INFO (não SUCCESS) e
    // tamanho exibido como dica, nunca como fato.
    var probeConfirmed by remember { mutableStateOf(true) }
    var localError by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    // URL já sondada (sucesso ou falha): evita re-sondar e permite ao botão
    // Adicionar saber se ainda precisa conectar pra obter o nome real.
    var probedUrl by remember(initialUrl, initialFileName) { mutableStateOf("") }
    var lastProbeFailedUrl by remember(initialUrl, initialFileName) {
        mutableStateOf<String?>(null)
    }
    val rangesYes = stringResource(R.string.ranges_yes)
    val rangesNo = stringResource(R.string.ranges_no)
    val sizeDetectedFmt = stringResource(R.string.size_detected)
    val probeDetailsFmt = stringResource(R.string.probe_details)
    val probeUnconfirmedSizeFmt = stringResource(R.string.probe_unconfirmed_size)
    val probeUnconfirmedSizeMimeFmt =
        stringResource(R.string.probe_unconfirmed_size_mime)
    val probeUnconfirmedUnknownFmt =
        stringResource(R.string.probe_unconfirmed_unknown)
    val probeUnconfirmedUnknownMimeFmt =
        stringResource(R.string.probe_unconfirmed_unknown_mime)
    val invalidUrlMsg = stringResource(R.string.invalid_url)
    val shaInvalidMsg = stringResource(R.string.sha256_invalid)
    val pasteNoLinkMsg = stringResource(R.string.paste_no_link)
    val headerInvalidMsg = stringResource(R.string.header_invalid_generic)
    val probeFailedFmt = stringResource(R.string.probe_failed_can_add)
    val probeFailedGenericMsg = stringResource(R.string.probe_failed_generic)
    val torrentFileBusyMsg =
        stringResource(R.string.torrent_file_busy_ignored)
    val fetchingRealNameMsg = stringResource(R.string.fetching_real_name)
    val probeChangedMsg = stringResource(R.string.probe_url_changed)
    val addFailedFmt = stringResource(R.string.add_failed)
    val invalidHeaderFmt = stringResource(R.string.invalid_header)
    val isHls = extensionFromUrl(url) == "m3u8"
    val isDash = extensionFromUrl(url) == "mpd"
    // HLS/DASH têm fluxo próprio (qualidade/segmentos): sem probe do
    // manifesto, sem opções do motor HTTP, sem botão Adicionar comum.
    val isSegmentStream = isHls || isDash
    // Fluxo único: magnet/infohash no campo ou .torrent aberto
    // roteia para a prévia do torrent dentro desta mesma folha.
    var torrentBytes by remember(initialUrl) { mutableStateOf<ByteArray?>(null) }
    var torrentBusy by remember { mutableStateOf(false) }
    val classified = classifyNewDownloadInput(url)
    val isTorrentUri = url.startsWith("content://") ||
        url.startsWith("file://")
    val isTorrentMode = torrentBytes != null || isTorrentUri ||
        classified.kind == NewDownloadKind.MAGNET ||
        classified.kind == NewDownloadKind.INFOHASH
    // Erro da folha é banner interno (localError): snackbar do pai
    // fica atrás do ModalBottomSheet e ninguém vê. Rola ao topo,
    // onde o banner mora.
    fun reportError(message: String) {
        localError = message
        probeInfo = null
        scope.launch { scrollState.animateScrollTo(0) }
    }

    // Banner único da folha: todo erro passa por reportError
    // (limpa o SUCCESS/INFO do probe) e todo sucesso passa por
    // aqui (limpa o ERROR) — nunca os dois ao mesmo tempo, nunca
    // dois banners de busy (a prévia de torrent reporta pra cá).
    fun clearBanner() {
        localError = null
        probeInfo = null
    }

    // .torrent vindo de intent (content:// ou file://): lê os bytes
    // (teto de 16 MiB) e cai na prévia — metadados só no toque.
    LaunchedEffect(initialUrl) {
        if (initialUrl.startsWith("content://") ||
            initialUrl.startsWith("file://")
        ) {
            val read = withContext(Dispatchers.IO) {
                readTorrentBytes(context, android.net.Uri.parse(initialUrl))
            }
            if (read != null) {
                torrentBytes = read
                url = ""
                clearBanner()
            } else {
                url = ""
                reportError(torrentErrorText(null, UserAction.ADD))
            }
        }
    }
    // Leitura assíncrona do .torrent recheca busy ao concluir:
    // operação que ligou durante o IO não tem a fonte trocada, e o
    // arquivo ignorado gera aviso (nunca some em silêncio).
    val latestTorrentBusy by rememberUpdatedState(torrentBusy || adding)
    val torrentFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: android.net.Uri? ->
        if (uri != null && latestTorrentBusy) {
            reportError(torrentFileBusyMsg)
        } else if (uri != null) {
            scope.launch {
                val read = withContext(Dispatchers.IO) {
                    readTorrentBytes(context, uri)
                }
                when {
                    latestTorrentBusy -> reportError(torrentFileBusyMsg)
                    read != null -> {
                        torrentBytes = read
                        url = ""
                        clearBanner()
                    }
                    else -> reportError(
                        torrentErrorText(null, UserAction.ADD)
                    )
                }
            }
        }
    }

    // Nome provisório derivado da URL enquanto o probe não resolve o real.
    LaunchedEffect(url) {
        if (!isTorrentMode && !nameEdited && !userEditedName &&
            url.isNotBlank() && url.trim() != probedUrl
        ) {
            val keepInitial = url.trim() == initialUrl.trim() &&
                !initialFileName.isNullOrBlank()
            if (!keepInitial) fileName = fileNameFromUrl(url)
        }
    }

    fun safeCookieFor(targetUrl: String): String? {
        return try {
            cookieProvider(targetUrl)
        } catch (_: Exception) {
            null
        }
    }

    fun applyProbeSuccess(
        info: ProbeResult,
        confirmed: Boolean,
        unconfirmedReason: String?,
        cookiesJson: String,
        probedInputUrl: String,
        headersStart: String,
        carryCookiesJson: String = ""
    ): Boolean {
        // URL mudou durante o probe: descarta o resultado velho.
        if (!shouldApplyProbeResult(url, probedInputUrl)) return false
        val finalUrl = info.finalUrl.trim().takeIf { it.isNotEmpty() } ?: probedInputUrl
        val nowSecs = System.currentTimeMillis() / 1000
        // Jar da 1ª fase (carry) + 2ª fase, ambos filtrados pela URL final;
        // precedência: jar 2º probe > jar 1º probe > CookieManager > existente.
        val mergedProbeCookies = mergeProbeJarCookies(
            firstCookiesJson = carryCookiesJson,
            secondCookiesJson = cookiesJson.ifBlank { info.cookiesJson },
            targetUrl = finalUrl,
            nowEpochSeconds = nowSecs
        )
        // Se o usuário editou headers durante o probe, aplica a resolução
        // sobre os headers atuais (mescla cookies e mantém a edição).
        val headersBase = if (headersText == headersStart) headersStart else headersText
        val resolution = resolveProbeOutcome(
            initialUrl = probedInputUrl,
            currentFileName = fileName,
            userEditedName = userEditedName,
            currentHeadersText = headersBase,
            finalUrl = finalUrl,
            contentDisposition = info.contentDisposition,
            cookieForFinalHost = safeCookieFor(finalUrl),
            probeCookies = mergedProbeCookies,
            // Nome de Content-Disposition herdado só vale pra URL inicial:
            // colar outro link não pode manter o nome do arquivo anterior.
            nameFromDisposition = initialNameFromDisposition &&
                probedInputUrl.trim() == initialUrl.trim()
        )
        url = resolution.url
        probedUrl = resolution.url
        lastProbeFailedUrl = null
        headersText = resolution.headersText
        if (!userEditedHeaders) {
            headersOriginHost = hostFromUrl(resolution.url)
        }
        if (!userEditedName) {
            fileName = resolution.fileName
            // Evita que LaunchedEffect(url) sobrescreva o nome resolvido.
            nameEdited = true
        }
        // Sucesso do probe limpa erro anterior: SUCCESS/INFO e
        // ERROR nunca dividem a folha.
        localError = null
        probeConfirmed = confirmed
        probeInfo = probeInfoText(
            totalBytes = info.totalBytes,
            supportsRanges = info.supportsRanges,
            contentType = info.contentType,
            confirmed = confirmed,
            unconfirmedReason = unconfirmedReason?.let {
                humanizeEngineText(it, UserAction.PROBE)
            },
            rangesYes = rangesYes,
            rangesNo = rangesNo,
            sizeDetectedFmt = sizeDetectedFmt,
            probeDetailsFmt = probeDetailsFmt,
            unconfirmedSizeFmt = probeUnconfirmedSizeFmt,
            unconfirmedSizeMimeFmt = probeUnconfirmedSizeMimeFmt,
            unconfirmedUnknownFmt = probeUnconfirmedUnknownFmt,
            unconfirmedUnknownMimeFmt = probeUnconfirmedUnknownMimeFmt
        )
        return true
    }

    fun reportProbeFailure(trimmed: String, message: String) {
        // Marca como tentado: o usuário vê o erro e pode adicionar com o
        // nome atual (fallback), sem ficar preso nem adicionar no escuro.
        if (shouldApplyProbeResult(url, trimmed)) {
            probedUrl = trimmed
            lastProbeFailedUrl = trimmed
            reportError(
                probeFailedFmt.format(
                    humanizeEngineText(message, UserAction.PROBE)
                )
            )
        }
    }

    /** Uma sondagem de [trimmed]; quem chama gerencia o estado [probing]. */
    suspend fun probeOnce(trimmed: String): Boolean {
        if (!isHttpUrl(trimmed)) {
            reportError(invalidUrlMsg)
            return false
        }
        val badHeader = invalidHeaderLine(headersText)
        if (badHeader != null) {
            reportError(
                if (badHeader.length <= 40 &&
                    badHeader.all { it.isLetterOrDigit() || it in " _-" }
                ) {
                    invalidHeaderFmt.format(badHeader)
                } else {
                    headerInvalidMsg
                }
            )
            return false
        }
        clearBanner()
        val headersAtStart = headersText
        val headersMap = parseHeadersText(headersAtStart)
        val first = vm.probeOutcome(trimmed, headersMap)
        val firstOutcome = first.getOrNull()
        if (firstOutcome == null) {
            reportProbeFailure(
                trimmed,
                first.exceptionOrNull()?.message ?: probeFailedGenericMsg
            )
            return false
        }
        val firstProbe = firstOutcome.probe
        if (firstProbe != null) {
            return applyProbeSuccess(
                firstProbe, firstOutcome.confirmed,
                firstOutcome.unconfirmedReason,
                firstOutcome.cookiesJson, trimmed, headersAtStart
            )
        }
        val failureFinalUrl = firstOutcome.finalUrl.trim()
        val firstError = firstOutcome.error ?: probeFailedGenericMsg
        if (failureFinalUrl.isEmpty() || failureFinalUrl == trimmed ||
            !shouldApplyProbeResult(url, trimmed)
        ) {
            reportProbeFailure(trimmed, firstError)
            return false
        }
        // Segunda fase: probe direto no host final com CookieManager +
        // jar do redirect (precedência de cookies preservada).
        val nowSecs = System.currentTimeMillis() / 1000
        val retry = buildRetryAfterProbeRedirect(
            currentUrl = trimmed,
            currentHeadersText = headersAtStart,
            finalUrl = failureFinalUrl,
            cookieForFinalHost = safeCookieFor(failureFinalUrl),
            probeCookies = parseProbeCookiesForUrl(
                firstOutcome.cookiesJson, failureFinalUrl, nowSecs
            )
        )
        val second = vm.probeOutcome(retry.url, retry.headers)
        val secondOutcome = second.getOrNull()
        if (secondOutcome == null) {
            reportProbeFailure(
                trimmed,
                second.exceptionOrNull()?.message ?: firstError
            )
            return false
        }
        val secondProbe = secondOutcome.probe
        if (secondProbe == null) {
            reportProbeFailure(trimmed, secondOutcome.error ?: firstError)
            return false
        }
        return applyProbeSuccess(
            info = secondProbe,
            confirmed = secondOutcome.confirmed,
            unconfirmedReason = secondOutcome.unconfirmedReason,
            cookiesJson = secondOutcome.cookiesJson,
            probedInputUrl = trimmed,
            headersStart = headersAtStart,
            carryCookiesJson = firstOutcome.cookiesJson
        )
    }

    /**
     * Sonda o servidor (HEAD/GET Range no motor Rust, com 2ª fase cross-host)
     * pra obter nome real, tamanho e tipo. True se aplicou o resultado.
     *
     * Sem race: se já há probe em andamento, espera ele terminar (em vez de
     * desistir e deixar a URL nova sem sondar); se a URL mudou durante a
     * sondagem, sonda a URL atual em seguida, até estabilizar.
     */
    suspend fun probeNow(force: Boolean = false): Boolean {
        currentCoroutineContext().ensureActive()
        while (probing) delay(100)
        var trimmed = url.trim()
        if (!force && trimmed == probedUrl) return lastProbeFailedUrl != trimmed
        probing = true
        try {
            var result = probeOnce(trimmed)
            while (true) {
                // Cancelamento nunca vira "falha" nem marca probedUrl.
                currentCoroutineContext().ensureActive()
                val current = url.trim()
                if (current == trimmed || current == probedUrl) break
                if (!isProbablyCompleteHttpUrl(current)) break
                trimmed = current
                result = probeOnce(trimmed)
            }
            return result
        } finally {
            probing = false
        }
    }

    // Probe automático em QUALQUER fluxo: ao abrir com URL, ao colar e ao
    // digitar uma URL completa (debounce curto; URL incompleta não dispara).
    // O LaunchedEffect só agenda (debounce); a sondagem roda no escopo da
    // folha, então trocar a URL no meio NÃO cancela o probe — o loop do
    // probeNow percebe a troca e sonda a URL nova de verdade.
    LaunchedEffect(url) {
        val trimmed = url.trim()
        // Magnet/infohash não sonda servidor HTTP: prévia é no toque.
        if (isTorrentMode) return@LaunchedEffect
        // HLS/DASH têm fluxo próprio (qualidade/segmentos): sondar o
        // manifesto como arquivo só traria o tamanho dele.
        if (extensionFromUrl(trimmed) in setOf("m3u8", "mpd")) {
            return@LaunchedEffect
        }
        if (trimmed.isEmpty() || trimmed == probedUrl) return@LaunchedEffect
        if (!isProbablyCompleteHttpUrl(trimmed)) return@LaunchedEffect
        if (trimmed != initialUrl.trim()) delay(600)
        if (url.trim() != trimmed || trimmed == probedUrl) return@LaunchedEffect
        // Lança sempre: probeNow espera um probe em andamento e desiste se a
        // URL já foi sondada — nunca deixa a URL nova sem conectar.
        autoProbeJob = scope.launch { probeNow() }
    }

    // Ajusta headers herdados quando o link muda de host (ver
    // headersAfterUrlChange): cookie do site anterior não vaza pro novo.
    fun onUrlChanged(newValue: String) {
        val adjusted = headersAfterUrlChange(
            currentHeadersText = headersText,
            userEditedHeaders = userEditedHeaders,
            originHost = headersOriginHost,
            initialUrl = initialUrl,
            inheritedHeadersText = inheritedHeadersText,
            newUrl = newValue
        )
        headersText = adjusted.headersText
        headersOriginHost = adjusted.originHost
    }

    fun pasteFromClipboard() {
        // Colar no meio de prévia/add trocaria a fonte sob a
        // operação; durante o probe, um colar sem link reportava
        // erro com o "buscando" ainda na tela (erro + spinner ao
        // mesmo tempo) e um colar válido trocava a URL sob a
        // sondagem em andamento. Espera o probe terminar — o
        // campo continua editável pra digitar outra URL.
        if (torrentBusy || adding || probing) return
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip: ClipData? = cm?.primaryClip
            val text = clip?.getItemAt(0)?.coerceToText(context)?.toString()
            // Texto compartilhado ("baixa isso: https://...") colava o
            // texto inteiro como URL inválida; sem link, o toque era
            // silencioso. Extrair o link e avisar quando não há.
            val found = classifyNewDownloadInput(text)
            if (found.kind == NewDownloadKind.UNKNOWN) {
                reportError(pasteNoLinkMsg)
            } else {
                url = found.value
                torrentBytes = null
                onUrlChanged(url)
                fileName = fileNameFromUrl(url)
                nameEdited = false
                userEditedName = false
                probedUrl = ""
                lastProbeFailedUrl = null
                clearBanner()
            }
        } catch (_: Exception) {
            reportError(pasteNoLinkMsg)
        }
    }

    // Fechar no meio do "adicionar" cancelava a coroutine com o
    // download talvez já criado e nenhum feedback: durante o add, o
    // sheet não fecha (nem por swipe, nem por toque fora).
    val addingNow by rememberUpdatedState(adding || torrentBusy)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            !addingNow ||
                target != androidx.compose.material3.SheetValue.Hidden
        }
    )
    ModalBottomSheet(
        onDismissRequest = { if (!adding && !torrentBusy) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(icon = Icons.Filled.Download, contentDescription = null, size = 48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.new_download),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.new_download_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(16.dp))

            // Link + nome real em destaque (o resto fica recolhido).
            OutlinedTextField(
                value = url,
                // Desabilitado durante prévia/add de torrent (e add
                // HTTP): trocar a fonte no meio era a corrida que
                // liberava um segundo preview/add e fechava a folha
                // sob a operação em andamento.
                enabled = !torrentBusy && !adding,
                onValueChange = { newValue ->
                    if (torrentBusy || adding) return@OutlinedTextField
                    val pasted = kotlin.math.abs(newValue.length - url.length) > 1
                    // Colagem manual de texto com link/magnet embutido
                    // extrai como o botão Colar (classify), em vez de
                    // deixar o texto inteiro como URL inválida.
                    val effective = if (pasted) {
                        classifyNewDownloadInput(newValue)
                            .takeIf { it.kind != NewDownloadKind.UNKNOWN }
                            ?.value ?: newValue
                    } else {
                        newValue
                    }
                    url = effective
                    if (effective.isNotBlank()) torrentBytes = null
                    onUrlChanged(effective)
                    clearBanner()
                    nameEdited = false
                    if (pasted) {
                        userEditedName = false
                        fileName = fileNameFromUrl(effective)
                    }
                },
                label = { Text(stringResource(R.string.link_url)) },
                placeholder = { Text(stringResource(R.string.link_hint)) },
                trailingIcon = {
                    IconButton(
                        onClick = { pasteFromClipboard() },
                        // Mesmo gate de pasteFromClipboard: sem
                        // colar durante prévia/add/probe.
                        enabled = !torrentBusy && !adding && !probing
                    ) {
                        Icon(
                            Icons.Filled.ContentPaste,
                            contentDescription = stringResource(R.string.paste)
                        )
                    }
                },
                singleLine = false,
                isError = localError != null,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )

            // Banner único de erro da folha (probe, .torrent, busy):
            // visível nos dois modos, sem duplicar com o do probe.
            localError?.let { error ->
                Spacer(Modifier.height(12.dp))
                NoticeBanner(error, NoticeKind.ERROR)
            }

            if (isTorrentMode) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TorrentKindChip()
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.torrent_detected_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(12.dp))
                TorrentPreviewSection(
                    source = if (isTorrentUri) "" else classified.value,
                    bytes = torrentBytes,
                    onBytesChange = { read ->
                        // Segunda trava: fonte nunca troca com operação
                        // em andamento; ignorado com aviso, não silêncio.
                        if (torrentBusy || adding) {
                            reportError(torrentFileBusyMsg)
                        } else {
                            torrentBytes = read
                            if (read != null) {
                                url = ""
                                clearBanner()
                            }
                        }
                    },
                    onBusyChange = { torrentBusy = it },
                    // Erro/sucesso da prévia moram no banner único
                    // da folha (reportError/clearBanner).
                    onError = { reportError(it) },
                    onClearError = { clearBanner() },
                    onAdded = onDismiss,
                    onFeedback = onFeedback
                )
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onDismiss,
                    enabled = !torrentBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                ) {
                    Text(stringResource(R.string.cancel))
                }
                Spacer(Modifier.height(24.dp))
            } else {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { torrentFileLauncher.launch(arrayOf("*/*")) },
                // Durante add/prévia o seletor nem abre (o aviso de
                // busy continua como segunda trava no callback).
                enabled = !adding && !torrentBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Icon(
                    Icons.Filled.Hub,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.torrent_open_file))
            }
            if (isHls || isDash) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(
                        if (isHls) {
                            R.string.hls_manifest_warning
                        } else {
                            R.string.dash_manifest_warning
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Estado do probe: buscando / sucesso (tamanho+tipo) / erro claro,
            // sempre em banner com ícone, nunca texto solto.
            AnimatedVisibility(
                visible = probing || probeInfo != null,
                enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(180))
            ) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    when {
                        probing -> Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(
                                    horizontal = 12.dp, vertical = 10.dp
                                )
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    fetchingRealNameMsg,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                        probeInfo != null -> NoticeBanner(
                            probeInfo.orEmpty(),
                            if (probeConfirmed) NoticeKind.SUCCESS
                            else NoticeKind.INFO
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = fileName,
                onValueChange = {
                    fileName = it
                    nameEdited = true
                    userEditedName = true
                },
                label = { Text(stringResource(R.string.file_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
            if (!isSegmentStream) TextButton(
                enabled = !probing && url.isNotBlank(),
                onClick = { scope.launch { probeNow(force = true) } },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.fetch_info))
            }

            if (isDash) {
                Spacer(Modifier.height(12.dp))
                DashQualityPicker(
                    vm = vm,
                    url = url.trim(),
                    pageUrl = parseHeadersText(headersText)["Referer"]
                        .orEmpty(),
                    headersProvider = { parseHeadersText(headersText) },
                    fileNameBase =
                        com.deividpapps.fluxdl.data.hlsFileNameBase(
                            fileName, url.trim()
                        ),
                    onAdded = onDismiss
                )
            }

            if (isHls) {
                Spacer(Modifier.height(12.dp))
                // Qualidade + baixar de verdade; o nome acima é a base
                // do arquivo final (extensão real vem dos pedaços).
                // Cookie por host vem do AndroidCookieProvider no
                // runtime, não de lambda crua da folha.
                HlsQualityPicker(
                    vm = vm,
                    url = url.trim(),
                    pageUrl = parseHeadersText(headersText)["Referer"]
                        .orEmpty(),
                    headersProvider = { parseHeadersText(headersText) },
                    fileNameBase =
                        com.deividpapps.fluxdl.data.hlsFileNameBase(
                            fileName, url.trim()
                        ),
                    onAdded = onDismiss
                )
            }

            Spacer(Modifier.height(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconTile(
                    icon = Icons.Filled.FolderOpen,
                    contentDescription = null,
                    size = 40.dp,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.folder),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        readableFolderName(
                            settings.safTreeUri,
                            stringResource(R.string.folder_default)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            }
            }

            // Conexões/prioridade/agendamento são do motor HTTP e não
            // valem para HLS/DASH; headers (avançado) valem e ficam.
            if (!isSegmentStream) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ExpandableHeader(
                title = stringResource(R.string.options_section),
                expanded = showOptions,
                onToggle = { showOptions = !showOptions }
            )
            AnimatedVisibility(
                visible = showOptions,
                enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(180))
            ) {
              Column {
                Spacer(Modifier.height(8.dp))
                Text(
                    "${stringResource(R.string.connections)}: ${connections.toInt()}",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = connections,
                    onValueChange = { connections = it },
                    valueRange = 1f..32f,
                    steps = 30
                )
                Text(
                    stringResource(R.string.priority),
                    style = MaterialTheme.typography.labelLarge
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        -1 to R.string.priority_low,
                        0 to R.string.priority_normal,
                        1 to R.string.priority_high
                    ).forEach { (value, labelRes) ->
                        FilterChip(
                            selected = priority == value,
                            onClick = { priority = value },
                            leadingIcon = if (priority == value) {
                                {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            } else {
                                null
                            },
                            label = { Text(stringResource(labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.schedule),
                    style = MaterialTheme.typography.labelLarge
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScheduleOption.entries.forEach { option ->
                        FilterChip(
                            selected = schedule == option,
                            onClick = { schedule = option },
                            leadingIcon = if (schedule == option) {
                                {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            } else {
                                null
                            },
                            label = { Text(stringResource(option.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
              }
            }

            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ExpandableHeader(
                title = stringResource(R.string.advanced),
                expanded = showAdvanced,
                onToggle = { showAdvanced = !showAdvanced }
            )
            AnimatedVisibility(
                visible = showAdvanced,
                enter = fadeIn(tween(180)) + expandVertically(tween(220)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(180))
            ) {
              Column {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = sha,
                    onValueChange = { sha = it },
                    label = { Text(stringResource(R.string.optional_sha256)) },
                    singleLine = true,
                    isError = !isValidSha256(sha),
                    supportingText = if (!isValidSha256(sha)) {
                        { Text(shaInvalidMsg) }
                    } else {
                        null
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = headersText,
                    onValueChange = {
                        headersText = it
                        userEditedHeaders = true
                    },
                    label = { Text(stringResource(R.string.custom_headers)) },
                    placeholder = { Text(stringResource(R.string.custom_headers_hint)) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
                Spacer(Modifier.height(8.dp))
              }
            }

            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !adding,
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    Text(stringResource(R.string.cancel))
                }
                if (!isSegmentStream) Button(
                    enabled = !adding && !probing,
                    onClick = {
                        val trimmed = url.trim()
                        if (!isHttpUrl(trimmed)) {
                            reportError(invalidUrlMsg)
                            return@Button
                        }
                        if (!isValidSha256(sha)) {
                            reportError(shaInvalidMsg)
                            return@Button
                        }
                        val badHeader = invalidHeaderLine(headersText)
                        if (badHeader != null) {
                            reportError(
                                if (badHeader.length <= 40 &&
                                    badHeader.all {
                                        it.isLetterOrDigit() || it in " _-"
                                    }
                                ) {
                                    invalidHeaderFmt.format(badHeader)
                                } else {
                                    headerInvalidMsg
                                }
                            )
                            return@Button
                        }
                        localError = null
                        adding = true
                        scope.launch {
                            // Ainda não sondou esta URL: conecta primeiro pra
                            // obter o nome real. Se falhar, avisa e NÃO adiciona
                            // no escuro — o próximo toque adiciona com fallback.
                            if (probedUrl != trimmed) {
                                val ok = probeNow()
                                if (!ok) {
                                    adding = false
                                    // Falha de verdade já mostrou o erro; se o
                                    // resultado foi descartado porque o link
                                    // mudou no meio, avisa em vez de só
                                    // reabilitar o botão calado.
                                    if (lastProbeFailedUrl != url.trim()) {
                                        reportError(probeChangedMsg)
                                    }
                                    return@launch
                                }
                            }
                            val finalUrl = url.trim()
                            val scheduledAt = if (schedule.delayMs > 0) {
                                System.currentTimeMillis() + schedule.delayMs
                            } else {
                                0L
                            }
                            val result = vm.addDownloadResult(
                                url = finalUrl,
                                fileName = fileName.ifBlank {
                                    fileNameFromUrl(finalUrl)
                                },
                                connections = connections.toInt().coerceIn(1, 32),
                                priority = priority,
                                perItemSpeedBps = 0L,
                                expectedSha256 = sha.trim().ifBlank { null },
                                headers = parseHeadersText(headersText),
                                scheduledAtMs = scheduledAt,
                                proxy = null
                            )
                            adding = false
                            result.onSuccess { onDismiss() }.onFailure { t ->
                                reportError(
                                    addFailedFmt.format(
                                        humanizeError(t, UserAction.ADD)
                                    )
                                )
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) {
                    if (adding || probing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.add))
                }
            }
            Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ExpandableHeader(title: String, expanded: Boolean, onToggle: () -> Unit) {
    val expandedLabel = stringResource(
        if (expanded) R.string.expanded else R.string.collapsed
    )
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                stateDescription = expandedLabel
            }
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        val rotationState = animateFloatAsState(
            targetValue = if (expanded) 180f else 0f,
            animationSpec = tween(200),
            label = "expandChevron"
        )
        Icon(
            imageVector = Icons.Filled.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.graphicsLayer { rotationZ = rotationState.value }
        )
    }
}
