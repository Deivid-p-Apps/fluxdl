package com.deividpapps.fluxdl.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.AdBlockFilterStore
import com.deividpapps.fluxdl.data.AppSettings
import com.deividpapps.fluxdl.data.BROWSER_MAX_TABS
import com.deividpapps.fluxdl.data.BROWSER_PENDING_TTL_MS
import com.deividpapps.fluxdl.data.BrowserDownloadDisposition
import com.deividpapps.fluxdl.data.BrowserCaptureKind
import com.deividpapps.fluxdl.data.BrowserLiveSnapshot
import com.deividpapps.fluxdl.data.BrowserPageErrorKind
import com.deividpapps.fluxdl.data.addBoundedSeen
import com.deividpapps.fluxdl.data.browserErrorDismissible
import com.deividpapps.fluxdl.data.browserEvictionCandidates
import com.deividpapps.fluxdl.data.browserSaveMimeType
import com.deividpapps.fluxdl.data.isBrowserRouteFragmentChange
import com.deividpapps.fluxdl.data.isSameBrowserDocument
import com.deividpapps.fluxdl.data.parseBrowserFileChooserSpec
import com.deividpapps.fluxdl.data.sanitizeChooserFilenameHint
import com.deividpapps.fluxdl.data.BrowserPendingEnqueueAction
import com.deividpapps.fluxdl.data.BrowserPendingKind
import com.deividpapps.fluxdl.data.BrowserPopupLimiter
import com.deividpapps.fluxdl.data.BrowserPopupOutcome
import com.deividpapps.fluxdl.data.BrowserTabState
import com.deividpapps.fluxdl.data.BrowserTabsState
import com.deividpapps.fluxdl.data.BrowserDestinationSummary
import com.deividpapps.fluxdl.data.BrowserDestinationWarning
import com.deividpapps.fluxdl.data.browserDestinationSummary
import com.deividpapps.fluxdl.data.browserDownloadDisposition
import com.deividpapps.fluxdl.data.parseBrowserIntentUrl
import com.deividpapps.fluxdl.data.browserPendingCountsByTab
import com.deividpapps.fluxdl.data.browserPendingDownloadEnqueueDecision
import com.deividpapps.fluxdl.data.browserPopupOutcome
import com.deividpapps.fluxdl.data.canEnqueueBrowserPending
import com.deividpapps.fluxdl.data.frontBrowserPendingKind
import com.deividpapps.fluxdl.data.isBrowserPendingExpired
import com.deividpapps.fluxdl.data.isBrowserUserNavChainActive
import com.deividpapps.fluxdl.data.pruneExpiredBrowserPendings
import com.deividpapps.fluxdl.data.shouldStampUserNavigation
import com.deividpapps.fluxdl.data.DetectedVideo
import com.deividpapps.fluxdl.data.addDetectedVideo
import com.deividpapps.fluxdl.data.addDetectedVideos
import com.deividpapps.fluxdl.data.browserSuggestions
import com.deividpapps.fluxdl.data.BrowserFavorite
import com.deividpapps.fluxdl.data.FavoriteUndo
import com.deividpapps.fluxdl.data.FavoriteRestoreResult
import com.deividpapps.fluxdl.data.FavoriteWriteResult
import com.deividpapps.fluxdl.data.favoriteUndo
import com.deividpapps.fluxdl.data.favoriteUndoActive
import com.deividpapps.fluxdl.data.favoriteUndoRemainingMs
import com.deividpapps.fluxdl.data.browserChromeAutofillOff
import com.deividpapps.fluxdl.data.browserIncognitoSecureActive
import com.deividpapps.fluxdl.data.browserStoragePolicy
import com.deividpapps.fluxdl.data.closesIncognitoSession
import com.deividpapps.fluxdl.data.decodeBrowserFavorites
import com.deividpapps.fluxdl.data.incognitoForChildTab
import com.deividpapps.fluxdl.data.isFavoriteUrl
import com.deividpapps.fluxdl.data.sanitizeBrowserHistoryUrl
import com.deividpapps.fluxdl.data.sanitizeBrowserTitle
import com.deividpapps.fluxdl.data.shouldRecordBrowserHistory
import com.deividpapps.fluxdl.data.shouldRecordHistoryOnDisplay
import com.deividpapps.fluxdl.data.classifyDetectedMedia
import com.deividpapps.fluxdl.data.closeBrowserTab
import com.deividpapps.fluxdl.data.decodeBrowserTabs
import com.deividpapps.fluxdl.data.detectedMediaFormat
import com.deividpapps.fluxdl.data.encodeBrowserTabs
import com.deividpapps.fluxdl.data.extractDomVideos
import com.deividpapps.fluxdl.data.openBrowserTab
import com.deividpapps.fluxdl.data.rememberClosedTabId
import com.deividpapps.fluxdl.data.selectBrowserTab
import com.deividpapps.fluxdl.data.showHomeAfterPageStarted
import com.deividpapps.fluxdl.data.updateBrowserTab
import com.deividpapps.fluxdl.data.BrowserNavigationDecision
import com.deividpapps.fluxdl.data.DOM_SNIFF_SCRIPT
import com.deividpapps.fluxdl.data.GRABBER_SCAN_SCRIPT
import com.deividpapps.fluxdl.data.GrabberCandidate
import com.deividpapps.fluxdl.data.GrabberKind
import com.deividpapps.fluxdl.data.GrabberResult
import com.deividpapps.fluxdl.data.buildGrabberItems
import com.deividpapps.fluxdl.data.extractGrabberDom
import com.deividpapps.fluxdl.data.stripUrlUserInfo
import com.deividpapps.fluxdl.service.PageGrabberRuntime
import com.deividpapps.fluxdl.data.SniffedLink
import com.deividpapps.fluxdl.data.addSniffCandidate
import com.deividpapps.fluxdl.data.addSniffCandidates
import com.deividpapps.fluxdl.data.buildBrowserHeaders
import com.deividpapps.fluxdl.data.decideBrowserNavigation
import com.deividpapps.fluxdl.data.decodeBrowserHistory
import com.deividpapps.fluxdl.data.deriveDownloadFileName
import com.deividpapps.fluxdl.data.extractDomCandidates
import com.deividpapps.fluxdl.data.fileNameFromContentDisposition
import com.deividpapps.fluxdl.data.formatAddressForDisplay
import com.deividpapps.fluxdl.data.hostFromUrl
import com.deividpapps.fluxdl.data.BrowserContextTargetKind
import com.deividpapps.fluxdl.data.BrowserPermissionKind
import com.deividpapps.fluxdl.data.BrowserThrottleAction
import com.deividpapps.fluxdl.data.browserContextActionBlocked
import com.deividpapps.fluxdl.data.BrowserPermissionDeniedVariant
import com.deividpapps.fluxdl.data.browserPermissionDeniedVariant
import com.deividpapps.fluxdl.data.httpAuthCrossHost
import com.deividpapps.fluxdl.data.httpAuthInsecure
import com.deividpapps.fluxdl.data.isHttpUrl
import com.deividpapps.fluxdl.data.sanitizeHttpAuthRealm
import com.deividpapps.fluxdl.data.shouldExcludeSniffCandidate
import com.deividpapps.fluxdl.data.normalizeBrowserInput
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


/**
 * Navegador interno reformulado: chrome único e mínimo (barra de endereço em
 * pill + barra inferior com rótulos), página inicial interna limpa, sheets
 * no lugar de diálogos apertados e proteção de verdade — anúncio/tracker
 * bloqueado na sub-requisição, popup sem gesto barrado, app externo só com
 * confirmação, contador de bloqueados no menu.
 *
 * Downloads nunca passam pelo WebView: interceptamos o pedido e abrimos
 * a folha de confirmação (que sonda o servidor e obtém o nome real antes
 * de enfileirar no motor Rust). Download automático/cross-host/popunder
 * confirma ANTES da folha e de qualquer probe, e o Cookie só é
 * recapturado no momento da confirmação — nada consome URL de uso único
 * nem vaza Cookie/Referer pra destino não aprovado. Popup idem: destino
 * capturado sem rede, decisão do usuário primeiro.
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    vm: FluxViewModel,
    settings: AppSettings,
    onExitToHome: () -> Unit = {},
    // Avisos pelo Snackbar padrão do app (nada de Toast fora do padrão).
    onFeedback: (String) -> Unit = {},
    // Aviso urgente (teto de guias): não atrasa atrás de desfazer.
    onFeedbackUrgent: (String) -> Unit = onFeedback,
    // Snackbar com ação (desfazer remoção de favorito) e prazo:
    // vencido na fila não é apresentado; urgente fura a vez mas o
    // desfazer reapresenta depois com o mesmo prazo; o Boolean
    // diz se a ação foi tocada (true) ou acabou de verdade
    // (dispensada/expirada/substituída).
    onFeedbackAction: (String, String, Long, (Boolean) -> Unit) -> Unit =
        { message, _, _, onResult ->
            onFeedback(message)
            onResult(false)
        },
    visible: Boolean = true
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val fileChooserHolder = remember { FileChooserHolder() }

    // Atalhos localizados (Wikipédia/Wikipedia de strings.xml).
    val shortcuts = browserShortcuts()
    val sslErrorMsg = stringResource(R.string.browser_ssl_error)
    val loadErrorMsg = stringResource(R.string.browser_load_error)
    val httpErrorMsg = stringResource(R.string.browser_http_error)
    val fileChooserBusyMsg = stringResource(R.string.browser_file_chooser_busy)
    val fileChooserFailedMsg =
        stringResource(R.string.browser_file_chooser_failed)
    val invalidAddressMsg = stringResource(R.string.browser_invalid_address)
    val blobUnsupportedMsg = stringResource(R.string.browser_blob_unsupported)
    val rendererGoneMsg = stringResource(R.string.browser_renderer_gone)
    val linkCopiedMsg = stringResource(R.string.browser_link_copied)
    val externalFailedMsg = stringResource(R.string.browser_external_failed)
    val addressFieldLabel = stringResource(R.string.browser_address_label)
    val tabsLimitMsg = stringResource(R.string.browser_tabs_limit, BROWSER_MAX_TABS)
    val pendingLimitMsg = stringResource(R.string.browser_pending_limit)
    val segmentAddedMsg = stringResource(R.string.hls_added)
    val dataClearedMsg = stringResource(R.string.settings_history_cleared)
    val grabberInvalidMsg = stringResource(R.string.grabber_paste_invalid)
    val grabberProxyMsg = stringResource(R.string.grabber_paste_proxy)
    val grabberBlockedMsg = stringResource(R.string.grabber_paste_blocked)
    val grabberNotHtmlMsg = stringResource(R.string.grabber_paste_not_html)
    val grabberFailedMsg = stringResource(R.string.grabber_paste_failed)
    val permissionDeniedFmt =
        stringResource(R.string.browser_permission_denied)
    val permissionDeniedOtherFmt =
        stringResource(R.string.browser_permission_denied_other)
    val permissionDeniedMixedFmt =
        stringResource(R.string.browser_permission_denied_mixed)
    val geolocationDeniedFmt =
        stringResource(R.string.browser_geolocation_denied)
    val permissionKindLabels = mapOf(
        BrowserPermissionKind.CAMERA to
            stringResource(R.string.browser_permission_camera),
        BrowserPermissionKind.MICROPHONE to
            stringResource(R.string.browser_permission_microphone),
        BrowserPermissionKind.PROTECTED_MEDIA to
            stringResource(R.string.browser_permission_protected_media),
        BrowserPermissionKind.MIDI to
            stringResource(R.string.browser_permission_midi),
        BrowserPermissionKind.OTHER to
            stringResource(R.string.browser_permission_other)
    )
    val contextBlockedMsg = stringResource(R.string.browser_context_blocked)
    val favoriteAddedMsg = stringResource(R.string.browser_favorite_added)
    val favoriteAlreadyMsg = stringResource(R.string.browser_favorite_already)
    val favoriteRemovedMsg = stringResource(R.string.browser_favorite_removed)
    val favoriteUndoLabel = stringResource(R.string.browser_favorite_undo)
    val favoriteLimitMsg = stringResource(
        R.string.browser_favorite_limit,
        com.deividpapps.fluxdl.data.BROWSER_MAX_FAVORITES
    )
    val favoriteNotFoundMsg =
        stringResource(R.string.browser_favorite_not_found)
    val favoriteUndoExpiredMsg =
        stringResource(R.string.browser_favorite_undo_expired)
    val favoriteUndoLimitMsg = stringResource(
        R.string.browser_favorite_undo_limit,
        com.deividpapps.fluxdl.data.BROWSER_MAX_FAVORITES
    )

    // Guias restauradas do processo anterior (URL/título/desktop por guia);
    // WebView de cada uma nasce preguiçosa ao ser exibida. Sem restauração,
    // uma guia inicial na home interna.
    val initialTabs = remember {
        decodeBrowserTabs(settings.browserTabs) ?: BrowserTabsState(
            listOf(
                BrowserTabState(
                    id = "tab-1",
                    desktopMode = settings.browserDesktopMode
                )
            ),
            activeId = "tab-1"
        )
    }
    var tabsState by rememberSaveable(stateSaver = BrowserTabsSaver) {
        mutableStateOf(initialTabs)
    }
    val activeTab = tabsState.active
    // Estado VIVO para callbacks da WebView: a factory roda uma vez e as
    // closures dela sobrevivem a recomposições — capturar activeTab/visible
    // daquela composição congelava o passado (guia de fundo sobrescrevia a
    // barra da ativa, popup sequestrava a guia errada). A composição
    // republica o snapshot a cada recomposição; callback só lê dele.
    val liveState = remember {
        BrowserLiveStateHolder(
            BrowserLiveSnapshot(
                activeId = activeTab.id,
                visible = visible,
                activeShowHome = activeTab.showHome
            )
        )
    }
    // SideEffect é re-registrado com closure fresca a cada recomposição e
    // roda ao aplicar o frame: callback da main nunca lê composição velha
    // além da janela de um frame inerente ao Compose.
    // Guia anônima: endereço dela não vai nem pro saved-state (o
    // saver da barra consulta este guard, atualizado a cada frame).
    val addressIncognitoGuard = remember { AtomicBoolean(false) }
    SideEffect {
        addressIncognitoGuard.set(activeTab.incognito)
        liveState.update(
            BrowserLiveSnapshot(
                activeId = activeTab.id,
                visible = visible,
                activeShowHome = activeTab.showHome
            )
        )
    }
    // Runtime por guia (WebView, dedupe, progresso): fora do estado
    // persistível. Só a guia ativa fica anexada; inativas pausadas.
    val holders = remember { mutableMapOf<String, WebViewHolder>() }
    // Guias fechadas: callback tardio não recria holder de guia morta.
    // Com teto (ordem de inserção): sessão longa não acumula id pra sempre.
    val closedTabIds = remember { linkedSetOf<String>() }
    val sniffedByTab = remember { mutableStateMapOf<String, List<SniffedLink>>() }
    val videosByTab = remember { mutableStateMapOf<String, List<DetectedVideo>>() }
    val thumbnails = remember { mutableStateMapOf<String, Bitmap>() }
    fun holderFor(tabId: String): WebViewHolder =
        if (tabId in closedTabIds || tabsState.tabs.none { it.id == tabId }) {
            // Transitório e descartável: escrita tardia cai no vazio.
            WebViewHolder()
        } else {
            holders.getOrPut(tabId) { WebViewHolder() }
        }
    val webViewHolder = holderFor(activeTab.id)
    val sniffed = sniffedByTab[activeTab.id] ?: emptyList()
    val detectedVideos = videosByTab[activeTab.id] ?: emptyList()

    // Estado sem delegação: onProgressChanged dispara por ponto percentual
    // e ler isso na composição recompunha a tela inteira do navegador.
    val progressState = remember { mutableIntStateOf(0) }
    // Pendências em fila POR GUIA: diálogo/folha só aparece com o navegador
    // visível; oculto, espera (nunca vaza sobre a Home do app) e fechar a
    // guia dona limpa as dela. Uma guia não sobrescreve a pendência da outra.
    // Fila com teto (por guia e global) e TTL: rajada de anúncio não lota
    // a fila e pendência esquecida vence sozinha (badge some junto).
    var pendingDownloads by remember {
        mutableStateOf<List<PendingBrowserDownload>>(emptyList())
    }
    var pendingExternals by remember {
        mutableStateOf<List<PendingExternal>>(emptyList())
    }
    var pendingCrossHosts by remember {
        mutableStateOf<List<PendingCrossHost>>(emptyList())
    }
    // Pedido de arquivo aguardando confirmação com origem visível:
    // seletor do sistema só abre depois do "Escolher arquivo".
    var pendingFileChooser by remember {
        mutableStateOf<PendingFileChooser?>(null)
    }
    // Teto global de WebViews de captura de popup vivas (todas as guias).
    val popupLimiter = remember { BrowserPopupLimiter() }
    // Contador atômico: shouldInterceptRequest roda em thread de fundo e
    // bloquear dezenas de recursos não pode postar pra main a cada um. O
    // total agregado é lido quando o menu abre.
    val blockedCounter = remember { AtomicInteger(0) }
    // Texto/seleção da barra sobrevivem a rotação/processo morto;
    // pendências NÃO são salvas (carregam URL/headers sensíveis e têm
    // TTL) — rotação não as destrói mais graças ao configChanges.
    // Saver sanitiza: URL completa com token na barra focada não vai
    // pro saved-state entre mortes de processo.
    val addressSaver = remember {
        Saver<TextFieldValue, List<Any>>(
            save = { value ->
                if (addressIncognitoGuard.get()) {
                    return@Saver listOf("", 0, 0)
                }
                val clean = sanitizeBrowserHistoryUrl(value.text)
                listOf(
                    clean,
                    value.selection.start.coerceIn(0, clean.length),
                    value.selection.end.coerceIn(0, clean.length)
                )
            },
            restore = { saved ->
                TextFieldValue(
                    saved[0] as String,
                    TextRange(saved[1] as Int, saved[2] as Int)
                )
            }
        )
    }
    var addressField by rememberSaveable(stateSaver = addressSaver) {
        mutableStateOf(
            TextFieldValue(formatAddressForDisplay(activeTab.url))
        )
    }
    var isAddressFocused by remember { mutableStateOf(false) }
    var clipboardText by remember { mutableStateOf<String?>(null) }
    var showLinks by rememberSaveable { mutableStateOf(false) }
    // Coletor de página: resultado da última varredura/busca e a
    // página de origem (Referer/headers do lote). URL com token
    // nunca vai pra saved-state — estado comum, morre com a tela.
    var grabberResult by remember { mutableStateOf<GrabberResult?>(null) }
    var grabberScanning by remember { mutableStateOf(false) }
    var grabberSourceHost by remember { mutableStateOf<String?>(null) }
    var grabberPageUrl by remember { mutableStateOf("") }
    var grabberPasteBusy by remember { mutableStateOf(false) }
    var grabberPasteError by remember { mutableStateOf<String?>(null) }
    val grabberGeneration = remember { AtomicInteger(0) }
    val grabberScope = rememberCoroutineScope()
    // Busca colada em voo: fechar a folha cancela de verdade.
    var grabberJob by remember {
        mutableStateOf<kotlinx.coroutines.Job?>(null)
    }
    var showVideos by rememberSaveable { mutableStateOf(false) }
    var showTabs by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showMenu by rememberSaveable { mutableStateOf(false) }
    var showFavorites by rememberSaveable { mutableStateOf(false) }
    // Desfazer de remoção de favorito: mora aqui em saved-state, não
    // na folha nem no Snackbar. Fechar a folha transfere pro
    // Snackbar do app, rotacionar reapresenta, segunda remoção
    // substitui a pendência (o desfazer vale pra última).
    var pendingFavoriteUndo by rememberSaveable(
        stateSaver = Saver<FavoriteUndo?, List<Any>>(
            save = { undo ->
                if (undo == null) {
                    emptyList()
                } else {
                    listOf(
                        undo.favorite.name,
                        undo.favorite.url,
                        undo.favorite.createdAtMs,
                        undo.index,
                        undo.expiresAtMs,
                        undo.id
                    )
                }
            },
            restore = { saved ->
                if (saved.size != 6) {
                    null
                } else {
                    FavoriteUndo(
                        favorite = BrowserFavorite(
                            name = saved[0] as String,
                            url = saved[1] as String,
                            createdAtMs = (saved[2] as Number).toLong()
                        ),
                        index = (saved[3] as Number).toInt(),
                        expiresAtMs = (saved[4] as Number).toLong(),
                        id = (saved[5] as Number).toLong()
                    )
                }
            }
        )
    ) { mutableStateOf<FavoriteUndo?>(null) }
    // Aviso do desfazer que não coube/expirou com a folha aberta:
    // Snackbar atrás do modal não aparece, então o aviso mora na
    // folha até a próxima remoção/fechamento.
    var favoriteUndoNotice by remember { mutableStateOf<String?>(null) }
    // Limpar histórico/dados nunca é 1 toque: confirmação nomeando o
    // que apaga (histórico, cookies, dados dos sites, cache).
    var showClearDataConfirm by rememberSaveable { mutableStateOf(false) }
    // Avisos disparados com folha/diálogo modal aberto (ou navegador
    // oculto): o Snackbar vive na janela principal e expiraria escondido
    // atrás do modal. Esperam aqui — sem duplicar idêntico — e saem
    // quando o modal fecha (efeito junto ao frontKind).
    var deferredMessages by remember {
        mutableStateOf<List<Pair<String, Boolean>>>(emptyList())
    }
    // Vídeo HTML5 em tela cheia (view da página + callback de saída).
    var fullscreen by remember { mutableStateOf<BrowserFullscreen?>(null) }
    // Desafio 401 aguardando diálogo (um por vez; novo cancela o velho).
    var pendingHttpAuth by remember { mutableStateOf<PendingHttpAuth?>(null) }
    // Menu de toque longo aguardando escolha.
    var pendingContextMenu by remember {
        mutableStateOf<PendingContextMenu?>(null)
    }

    val historyEntries = remember(settings.browserHistory) {
        decodeBrowserHistory(settings.browserHistory)
    }
    val favorites = remember(settings.browserFavorites) {
        decodeBrowserFavorites(settings.browserFavorites)
    }
    // Guia anônima não enxerga recentes/sugestões do histórico.
    val visibleHistory = if (
        browserStoragePolicy(activeTab.incognito).showHistorySuggestions
    ) {
        historyEntries
    } else {
        emptyList()
    }
    val isLoading by remember { derivedStateOf { progressState.intValue in 1..99 } }
    val hasPage = activeTab.hasPage
    val currentUrl = activeTab.url
    val showHome = activeTab.showHome

    // Persiste guias (só escreve se a codificação mudou: URL/título/ativa).
    LaunchedEffect(tabsState) {
        vm.saveBrowserTabs(encodeBrowserTabs(tabsState))
    }

    fun updateTab(tabId: String, transform: (BrowserTabState) -> BrowserTabState) {
        tabsState = updateBrowserTab(tabsState, tabId, transform)
    }

    fun updateActive(transform: (BrowserTabState) -> BrowserTabState) {
        // tabsState é delegate: leitura sempre atual, mesmo de closure
        // criada em composição antiga (activeTab capturado congelaria).
        updateTab(tabsState.activeId, transform)
    }

    fun tabById(tabId: String): BrowserTabState? =
        tabsState.tabs.firstOrNull { it.id == tabId }

    fun isTabAlive(tabId: String): Boolean =
        tabId !in closedTabIds && tabById(tabId) != null

    fun countBlocked() {
        blockedCounter.incrementAndGet()
    }

    /**
     * Um pendente por vez na guia ativa: o tipo cuja pendência mais
     * antiga chegou primeiro é o da frente (diálogo OU folha); os outros
     * esperam na fila. Null = nada pendente na guia ativa.
     */
    fun frontPendingKind(): BrowserPendingKind? {
        val activeId = tabsState.activeId
        return frontBrowserPendingKind(
            crossHostOldestAtMs = pendingCrossHosts
                .firstOrNull { it.tabId == activeId }?.enqueuedAtMs,
            externalOldestAtMs = pendingExternals
                .firstOrNull { it.tabId == activeId }?.enqueuedAtMs,
            downloadOldestAtMs = pendingDownloads
                .firstOrNull { it.tabId == activeId }?.enqueuedAtMs
        )
    }

    /**
     * Chooser é o diálogo da frente? Definição ÚNICA pra poda, timer,
     * voltar e renderização — divergir fazia o TTL acordar, não podar
     * nada e nunca mais disparar atrás de folha.
     */
    fun isFileChooserFront(): Boolean =
        liveState.snapshot().visible && frontPendingKind() == null &&
            pendingFileChooser?.tabId == tabsState.activeId &&
            !showLinks && !showVideos && !showTabs &&
            !showHistory && !showMenu && !showFavorites && !showClearDataConfirm &&
            pendingHttpAuth == null && pendingContextMenu == null &&
            fullscreen == null

    /** Pendências por guia (badge da grade e da barra de guias). */
    fun pendingCountsByTab(): Map<String, Int> = browserPendingCountsByTab(
        pendingDownloads.map { it.tabId },
        pendingExternals.map { it.tabId },
        pendingCrossHosts.map { it.tabId },
        listOfNotNull(pendingFileChooser?.tabId)
    )

    /**
     * Poda pendências vencidas (TTL). A da frente na guia ativa visível
     * é protegida: TTL derruba quem espera, não o diálogo/folha que o
     * usuário está vendo. Oculto ou em guia de fundo, vence normal.
     */
    fun pruneExpiredPendings(nowMs: Long = SystemClock.elapsedRealtime()) {
        val front = if (liveState.snapshot().visible) {
            frontPendingKind()
        } else {
            null
        }
        val activeId = tabsState.activeId
        val frontCross = if (front == BrowserPendingKind.CROSS_HOST) {
            pendingCrossHosts.firstOrNull { it.tabId == activeId }
        } else {
            null
        }
        val frontExternal = if (front == BrowserPendingKind.EXTERNAL) {
            pendingExternals.firstOrNull { it.tabId == activeId }
        } else {
            null
        }
        val frontDownload = if (front == BrowserPendingKind.DOWNLOAD) {
            pendingDownloads.firstOrNull { it.tabId == activeId }
        } else {
            null
        }
        pendingCrossHosts = pruneExpiredBrowserPendings(
            pendingCrossHosts, nowMs, { it.enqueuedAtMs }
        ) { it === frontCross }
        pendingExternals = pruneExpiredBrowserPendings(
            pendingExternals, nowMs, { it.enqueuedAtMs }
        ) { it === frontExternal }
        pendingDownloads = pruneExpiredBrowserPendings(
            pendingDownloads, nowMs, { it.enqueuedAtMs }
        ) { it === frontDownload }
        val chooser = pendingFileChooser
        if (chooser != null &&
            isBrowserPendingExpired(chooser.enqueuedAtMs, nowMs) &&
            !isFileChooserFront()
        ) {
            // Inline (deliverFileChooser é declarada depois; função
            // local não pode ser chamada antes da declaração).
            pendingFileChooser = null
            val callback = fileChooserHolder.callback
            fileChooserHolder.callback = null
            fileChooserHolder.tabId = null
            try { fileChooserHolder.captureFile?.delete() } catch (_: Exception) { }
            fileChooserHolder.captureFile = null
            fileChooserHolder.captureUri = null
            try {
                callback?.onReceiveValue(null)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Enfileira download com poda + teto. True = entrou (ou já estava,
     * dedupe); false = fila cheia/guia morta (quem chamou avisa ou conta
     * como bloqueado, conforme foi ação do usuário ou da página). Fila
     * cheia de automáticos não recusa ação explícita do usuário: o
     * automático mais antigo é despejado (contado como bloqueado), nunca
     * o que está exibido na frente.
     */
    fun enqueueDownload(download: PendingBrowserDownload): Boolean {
        if (!isTabAlive(download.tabId)) return false
        pruneExpiredPendings()
        // A exibida na frente nunca é despejada debaixo do usuário.
        val frontDownload = if (
            liveState.snapshot().visible &&
            frontPendingKind() == BrowserPendingKind.DOWNLOAD
        ) {
            pendingDownloads.firstOrNull { it.tabId == tabsState.activeId }
        } else {
            null
        }
        val decision = browserPendingDownloadEnqueueDecision(
            pendings = pendingDownloads,
            tabId = download.tabId,
            url = download.url,
            incomingNeedsConfirmation = download.needsConfirmation,
            tabIdOf = { it.tabId },
            urlOf = { it.url },
            needsConfirmationOf = { it.needsConfirmation },
            enqueuedAtMsOf = { it.enqueuedAtMs }
        ) { it === frontDownload }
        val stamped = download.copy(
            enqueuedAtMs = SystemClock.elapsedRealtime()
        )
        return when (decision.action) {
            BrowserPendingEnqueueAction.ENQUEUE -> {
                pendingDownloads = pendingDownloads + stamped
                true
            }
            BrowserPendingEnqueueAction.DEDUPE_KEEP -> true
            BrowserPendingEnqueueAction.DEDUPE_UPGRADE -> {
                // Ação explícita sobre URL que já esperava confirmação
                // automática: confirma no lugar (folha direto), sem
                // diálogo redundante.
                val index = decision.index ?: return true
                pendingDownloads = pendingDownloads.mapIndexed { i, pending ->
                    if (i == index) {
                        pending.copy(needsConfirmation = false)
                    } else {
                        pending
                    }
                }
                true
            }
            BrowserPendingEnqueueAction.EVICT_AND_ENQUEUE -> {
                val index = decision.index ?: return false
                pendingDownloads = pendingDownloads.filterIndexed { i, _ ->
                    i != index
                } + stamped
                countBlocked()
                true
            }
            BrowserPendingEnqueueAction.REFUSE -> false
        }
    }

    fun enqueueExternal(uri: Uri, tabId: String, sourceUrl: String = "") {
        if (!isTabAlive(tabId)) return
        pruneExpiredPendings()
        if (pendingExternals.any { it.tabId == tabId && it.uri == uri }) return
        if (!canEnqueueBrowserPending(
                pendingExternals, tabId, { it.tabId }
            )
        ) {
            countBlocked()
            return
        }
        pendingExternals = pendingExternals + PendingExternal(
            uri, tabId, SystemClock.elapsedRealtime(), sourceUrl
        )
    }

    fun enqueueCrossHost(pending: PendingCrossHost) {
        if (!isTabAlive(pending.tabId)) return
        pruneExpiredPendings()
        val existing = pendingCrossHosts.firstOrNull {
            it.tabId == pending.tabId && it.url == pending.url
        }
        if (existing != null) {
            // POST depois de GET no mesmo URL: a nota de formulário
            // não se perde no dedupe.
            if (pending.isPost && !existing.isPost) {
                pendingCrossHosts = pendingCrossHosts.map {
                    if (it === existing) it.copy(isPost = true) else it
                }
            }
            return
        }
        if (!canEnqueueBrowserPending(
                pendingCrossHosts, pending.tabId, { it.tabId }
            )
        ) {
            countBlocked()
            return
        }
        pendingCrossHosts = pendingCrossHosts + pending.copy(
            enqueuedAtMs = SystemClock.elapsedRealtime()
        )
    }

    /** Fecha pendências da guia (fechamento da dona limpa tudo dela). */
    fun dropPendingsOf(tabId: String) {
        pendingDownloads = pendingDownloads.filterNot { it.tabId == tabId }
        pendingExternals = pendingExternals.filterNot { it.tabId == tabId }
        pendingCrossHosts = pendingCrossHosts.filterNot { it.tabId == tabId }
    }

    fun showMessage(message: String, urgent: Boolean = false) {
        // Modal na frente (folha do usuário, diálogo/folha pendente da
        // guia ativa, chooser, limpar dados) ou navegador oculto atrás
        // da Home: adia em vez de nascer escondido e expirar. Quem já
        // fechou a folha antes de avisar (menu, links, vídeos, grade)
        // cai direto no Snackbar. Urgente (teto de guias) guarda a
        // urgência no adiamento e fura atrás de desfazer ao sair.
        val overlayOpen = !visible || showLinks || showVideos ||
            showTabs || showHistory || showMenu || showFavorites || showClearDataConfirm ||
            frontPendingKind() != null || isFileChooserFront() ||
            pendingHttpAuth != null || pendingContextMenu != null ||
            fullscreen != null
        if (overlayOpen) {
            val deferred = message to urgent
            if (deferred !in deferredMessages &&
                (message to false) !in deferredMessages
            ) {
                deferredMessages = deferredMessages + deferred
            }
        } else if (urgent) {
            onFeedbackUrgent(message)
        } else {
            onFeedback(message)
        }
    }

    fun clearFavoriteUndoIfCurrent(undo: FavoriteUndo) {
        if (pendingFavoriteUndo?.id == undo.id) {
            pendingFavoriteUndo = null
        }
    }

    /** Aviso do desfazer: na folha se ela está aberta (Snackbar
     *  atrás do modal não aparece), senão pelo Snackbar do app. */
    fun favoriteUndoWarning(message: String) {
        if (showFavorites) {
            favoriteUndoNotice = message
        } else {
            showMessage(message)
        }
    }

    fun performFavoriteUndo() {
        val undo = pendingFavoriteUndo ?: return
        pendingFavoriteUndo = null
        // Prazo conferido no toque, não só na apresentação: banner/
        // Snackbar visível com janela vencida não restaura calado.
        if (!favoriteUndoActive(undo, System.currentTimeMillis())) {
            favoriteUndoWarning(favoriteUndoExpiredMsg)
            return
        }
        when (vm.restoreBrowserFavorite(undo.favorite, undo.index)) {
            FavoriteRestoreResult.RESTORED -> favoriteUndoNotice = null
            FavoriteRestoreResult.LIMIT_REACHED ->
                favoriteUndoWarning(favoriteUndoLimitMsg)
            FavoriteRestoreResult.ALREADY_EXISTS ->
                favoriteUndoWarning(favoriteAlreadyMsg)
            FavoriteRestoreResult.INVALID_URL ->
                favoriteUndoWarning(favoriteNotFoundMsg)
        }
    }

    /** Mostra o desfazer no Snackbar do app (folha fechada/menu). */
    fun showFavoriteUndoSnackbar() {
        val pending = pendingFavoriteUndo ?: return
        if (!favoriteUndoActive(pending, System.currentTimeMillis())) {
            clearFavoriteUndoIfCurrent(pending)
            return
        }
        // Apresentar renova a janela: fechar a folha no fim da
        // janela não pode deixar Snackbar visível com desfazer
        // já expirado por baixo (toque sem efeito). O prazo vai
        // junto pra fila: se esperar atrás de outro aviso e
        // vencer, não é apresentado.
        val undo = pending.copy(
            expiresAtMs = System.currentTimeMillis() +
                com.deividpapps.fluxdl.data.FAVORITE_UNDO_WINDOW_MS
        )
        pendingFavoriteUndo = undo
        onFeedbackAction(
            favoriteRemovedMsg, favoriteUndoLabel, undo.expiresAtMs
        ) { performed ->
            if (performed) {
                // Só restaura se esta pendência ainda é a atual:
                // segunda remoção já substituiu o desfazer.
                if (pendingFavoriteUndo?.id == undo.id) {
                    performFavoriteUndo()
                }
            } else {
                clearFavoriteUndoIfCurrent(undo)
            }
        }
    }

    fun offerFavoriteUndo(removed: Pair<BrowserFavorite, Int>) {
        favoriteUndoNotice = null
        pendingFavoriteUndo = favoriteUndo(
            removed,
            System.currentTimeMillis(),
            id = System.nanoTime()
        )
    }

    /** Fecha a folha de favoritos sem matar o desfazer pendente. */
    fun closeFavoritesSheet() {
        showFavorites = false
        favoriteUndoNotice = null
        showFavoriteUndoSnackbar()
    }

    // Janela do desfazer: expira sozinho mesmo com a folha aberta
    // (banner some) ou fechada (Snackbar já expirou junto).
    LaunchedEffect(pendingFavoriteUndo) {
        val undo = pendingFavoriteUndo ?: return@LaunchedEffect
        delay(favoriteUndoRemainingMs(undo, System.currentTimeMillis()))
        clearFavoriteUndoIfCurrent(undo)
    }

    // Rotação/processo restaurado com desfazer pendente e folha
    // fechada: o Snackbar morreu com a Activity, reapresenta uma
    // vez nesta composição se ainda está na janela.
    LaunchedEffect(Unit) {
        if (!showFavorites) showFavoriteUndoSnackbar()
    }

    // Existindo guia anônima aberta e navegador visível:
    // FLAG_SECURE bloqueia miniatura de recentes e captura de tela
    // (declarado nos limites). Não basta a anônima estar ativa: a
    // grade de guias e as folhas expõem título/URL dela com uma
    // guia normal ativa. Fechou a última ou saiu do navegador,
    // limpa na hora.
    val incognitoSecure = browserIncognitoSecureActive(
        browserVisible = visible,
        tabs = tabsState.tabs
    )
    DisposableEffect(incognitoSecure) {
        var ctx: android.content.Context? = context
        while (ctx is android.content.ContextWrapper &&
            ctx !is android.app.Activity
        ) {
            ctx = ctx.baseContext
        }
        val window = (ctx as? android.app.Activity)?.window
        if (incognitoSecure) {
            window?.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            window?.clearFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE
            )
        }
        onDispose {
            if (incognitoSecure) {
                window?.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SECURE
                )
            }
        }
    }

    // Autofill do sistema desligado nos campos do chrome (barra
    // de endereço e busca da home) na guia anônima ativa: a
    // janela inteira sai do autofill enquanto ela está na frente
    // (a página anônima já roda sem autofill pela política da
    // WebView; aqui é o campo nosso). Compose não tem
    // importantForAutofill por campo — é na view hospedeira, e
    // nenhum contentType de autofill é declarado nesses campos.
    val chromeAutofillOff = browserChromeAutofillOff(
        browserVisible = visible,
        activeTabIncognito = activeTab.incognito
    )
    val hostView = LocalView.current
    DisposableEffect(chromeAutofillOff, hostView) {
        // importantForAutofill só existe da API 26 (minSdk 24): abaixo
        // disso não há autofill do sistema pra desligar — no-op honesto,
        // mesmo guard da WebView em BrowserWebView.kt.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            hostView.importantForAutofill = if (chromeAutofillOff) {
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            } else {
                View.IMPORTANT_FOR_AUTOFILL_AUTO
            }
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                hostView.importantForAutofill =
                    View.IMPORTANT_FOR_AUTOFILL_AUTO
            }
        }
    }

    /** Sai da tela cheia devolvendo o controle pra página. */
    fun exitFullscreen() {
        val current = fullscreen ?: return
        fullscreen = null
        (current.view.parent as? ViewGroup)?.removeView(current.view)
        try {
            current.callback.onCustomViewHidden()
        } catch (_: Exception) {
        }
    }

    /** Cancela o desafio 401 pendente (fechar guia, pedido novo, sair). */
    fun cancelPendingHttpAuth(tabId: String? = null) {
        val pending = pendingHttpAuth ?: return
        if (tabId != null && pending.tabId != tabId) return
        pendingHttpAuth = null
        try {
            pending.handler.cancel()
        } catch (_: Exception) {
        }
    }

    /**
     * Aviso de permissão negada com freio: página pedindo em loop não
     * vira spam de Snackbar (1 aviso a cada 10s por guia).
     */
    fun noticePermissionDenied(
        holder: WebViewHolder,
        message: String
    ) {
        val now = SystemClock.elapsedRealtime()
        if (now - holder.lastPermissionNoticeAtMs < 10_000L) return
        holder.lastPermissionNoticeAtMs = now
        showMessage(message)
    }

    fun clipboardTextOrNull(): String? = try {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    fun copyToClipboard(text: String) {
        try {
            val cm = context.getSystemService(ClipboardManager::class.java)
            val clip = ClipData.newPlainText("FluxDL", text)
            // Copiado de guia anônima: marca sensível pro sistema
            // não exibir prévia do clipboard (API 33+). O conteúdo
            // continua no clipboard do aparelho — limite declarado.
            if (tabsState.active.incognito &&
                android.os.Build.VERSION.SDK_INT >= 33
            ) {
                clip.description.extras = android.os.PersistableBundle()
                    .apply {
                        putBoolean(
                            android.content.ClipDescription
                                .EXTRA_IS_SENSITIVE,
                            true
                        )
                    }
            }
            cm?.setPrimaryClip(clip)
        } catch (_: Exception) {
        }
    }

    fun syncAddressDisplay() {
        if (!isAddressFocused) {
            addressField = TextFieldValue(
                formatAddressForDisplay(tabsState.active.url)
            )
        }
    }

    /**
     * Aplica JÁ título/URL pendentes do throttle de uma guia (dispose,
     * evicção): sair <300ms após um pushState/document.title não perde
     * o valor final persistido. Limpa o agendamento junto — runnable
     * atrasado depois disso cai no token velho e não reaplica nada.
     */
    fun flushPendingTabState(tabId: String, holder: WebViewHolder) {
        val now = SystemClock.elapsedRealtime()
        holder.visitedUrlThrottle.flushPendingNow(now)
        holder.titleThrottle.flushPendingNow(now)
        val pendingUrl = holder.pendingVisitedUrl
        val clearsError = holder.pendingVisitedClearsError
        holder.pendingVisitedUrl = null
        holder.pendingVisitedClearsError = false
        val pendingTitle = holder.pendingTitle
        holder.pendingTitle = null
        if (!isTabAlive(tabId)) return
        if (pendingUrl != null || pendingTitle != null) {
            updateTab(tabId) {
                it.copy(
                    url = pendingUrl ?: it.url,
                    title = pendingTitle ?: it.title,
                    error = if (clearsError) null else it.error,
                    errorKind = if (clearsError) null else it.errorKind,
                    canGoBack = holder.webView?.canGoBack() == true,
                    canGoForward = holder.webView?.canGoForward() == true
                )
            }
            if (tabId == tabsState.activeId) syncAddressDisplay()
        }
    }

    fun syncAddressFor(tab: BrowserTabState) {
        addressField = TextFieldValue(formatAddressForDisplay(tab.url))
        progressState.intValue = holderFor(tab.id).progress
    }

    /** Recicla depois da recomposição: bitmap em tela nunca é reciclado no ato. */
    fun recycleLater(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) return
        mainHandler.postDelayed({
            try {
                if (!bitmap.isRecycled) bitmap.recycle()
            } catch (_: Exception) {
            }
        }, 2_000L)
    }

    /**
     * Miniatura real só da guia ATIVA, visível, com página exibida e WebView
     * anexada — capturar inativa/desanexada substituía miniatura boa por
     * imagem vazia. Freio de 1s (onPageFinished + transições chamam muito)
     * Bitmap novo a cada captura: o antigo pode estar em exibição.
     */
    fun captureThumbnail(tabId: String, force: Boolean = false) {
        // Guia anônima nunca captura miniatura (rastro visual na grade).
        if (tabById(tabId)?.incognito == true) return
        // Estado vivo: miniatura só da guia ativa com página exibida AGORA,
        // não na composição que criou o callback que chamou.
        if (!liveState.snapshot().isPageVisible(tabId)) return
        val holder = holders[tabId] ?: return
        val webView = holder.webView ?: return
        if (webView.parent == null) return
        if (webView.width <= 0 || webView.height <= 0) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - holder.lastThumbnailAtMs < 1_000L) return
        holder.lastThumbnailAtMs = now
        try {
            val targetW = 270
            val targetH = (270f * webView.height / webView.width).toInt()
                .coerceIn(120, 480)
            val old = thumbnails[tabId]
            // Bitmap novo sempre: reusar o antigo desenhava por cima da
            // miniatura que a grade pode estar exibindo neste frame.
            val bitmap =
                Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(targetW.toFloat() / webView.width, targetH.toFloat() / webView.height)
            webView.draw(canvas)
            thumbnails[tabId] = bitmap
            recycleLater(old)
        } catch (_: Exception) {
        }
    }

    fun pauseTab(tabId: String, stampLastUsed: Boolean = false) {
        // Sair da guia é o último uso dela: sem este carimbo, a guia
        // recém-deixada parecia a mais antiga e a evicção LRU a
        // descartava antes de guias esquecidas (inversão na prática).
        // Pausa global (ON_STOP/ocultação) NÃO carimba: carimbar todas
        // em sequência transformava a ordem LRU em ordem do mapa.
        if (stampLastUsed) {
            holders[tabId]?.lastUsedAtMs = SystemClock.elapsedRealtime()
        }
        try {
            holders[tabId]?.webView?.onPause()
        } catch (_: Exception) {
        }
    }

    /**
     * Retoma só com a página REALMENTE exibida: navegador visível, guia
     * ativa e sem a home interna cobrindo — senão vídeo/áudio volta a tocar
     * escondido atrás da home ou da Home do app.
     */
    fun resumeTab(tabId: String) {
        // Grade de guias aberta: página atrás dela não retoma (áudio
        // escondido) por NENHUM caminho — efeito, factory ou closeTab.
        if (showTabs) return
        if (!liveState.snapshot().visible || tabId != tabsState.activeId) return
        val tab = tabById(tabId) ?: return
        if (tab.showHome || !tab.hasPage) return
        val holder = holders[tabId] ?: return
        holder.lastUsedAtMs = SystemClock.elapsedRealtime()
        // Load adiado (nasceu oculta/restaurada): só agora, com a página
        // exibida, a rede é tocada.
        try {
            holder.webView?.onResume()
        } catch (_: Exception) {
        }
        // Só limpa o adiado depois do load sair: se lançar, o próximo
        // resume tenta de novo em vez de deixar página em branco.
        val deferred = holder.deferredStartUrl
        val webView = holder.webView
        if (deferred != null && webView != null) {
            try {
                webView.loadUrl(deferred)
                holder.deferredStartUrl = null
            } catch (_: Exception) {
            }
        }
    }

    fun destroyTabWebView(tabId: String) {
        val holder = holders.remove(tabId) ?: return
        val webView = holder.webView
        holder.webView = null
        // Fecha ANTES de destruir: callback tardio (inclusive thread de
        // fundo do intercept) vê o holder fechado e não busca/escreve nada.
        holder.markClosed()
        holder.deferredStartUrl = null
        holder.progress = 0
        holder.finishedOkUrl = ""
        holder.mainFrameErrorInLoad = false
        destroyBrowserWebView(webView)
    }

    /**
     * Descarta a WebView de guia inativa antiga (memória): a guia continua
     * na grade com URL/título/miniatura e recarrega ao ser selecionada.
     */
    fun evictTabWebView(tabId: String) {
        val holder = holders[tabId] ?: return
        val webView = holder.webView ?: return
        // Valor final do throttle entra antes de descartar a WebView:
        // guia evictada volta com a URL/título certos, não os de 300ms atrás.
        flushPendingTabState(tabId, holder)
        holder.webView = null
        // Sem WebView, a URL da página não vale mais como referer/host de
        // decisão e callback tardio não pode ressuscitar a guia evictada:
        // marca fechada (limpa URL+host junto). Ao voltar, a factory
        // reabre o holder, recarrega a URL e onPageStarted repovoa.
        holder.markClosed()
        holder.lastDomScanUrl = ""
        updateTab(tabId) { it.copy(webViewCreated = false, canGoBack = false, canGoForward = false) }
        holder.deferredStartUrl = null
        holder.progress = 0
        holder.finishedOkUrl = ""
        holder.mainFrameErrorInLoad = false
        destroyBrowserWebView(webView)
    }

    /** No máximo [BROWSER_MAX_LIVE_WEBVIEWS] WebViews vivas; ativa nunca sai. */
    fun enforceLiveWebViewLimit() {
        val live = holders.entries
            .filter { it.value.webView != null }
            .associate { it.key to it.value.lastUsedAtMs }
        val active = tabsState.active
        browserEvictionCandidates(
            live, tabsState.activeId, BROWSER_MAX_LIVE_WEBVIEWS,
            activeWillCreateWebView = !active.rendererGone &&
                (active.webViewCreated ||
                    (active.hasPage && !active.showHome))
        ).forEach { evictTabWebView(it) }
    }

    fun selectTab(tabId: String) {
        if (tabId == tabsState.activeId) {
            showTabs = false
            return
        }
        val target = tabById(tabId) ?: return
        captureThumbnail(tabsState.activeId, force = true)
        pauseTab(tabsState.activeId, stampLastUsed = true)
        focusManager.clearFocus()
        keyboardController?.hide()
        tabsState = selectBrowserTab(tabsState, tabId)
        // Guia restaurada/inativa: WebView nasce ao ser exibida com a URL.
        if (!target.showHome && target.hasPage && !target.webViewCreated) {
            updateTab(tabId) { it.copy(webViewCreated = true) }
        }
        syncAddressFor(target)
        holderFor(tabId).lastUsedAtMs = SystemClock.elapsedRealtime()
        resumeTab(tabId)
        enforceLiveWebViewLimit()
        showTabs = false
    }

    fun navigateTo(raw: String, tabId: String = tabsState.activeId) {
        val normalized = normalizeBrowserInput(raw)
        if (normalized == null) {
            showMessage(invalidAddressMsg)
            return
        }
        val tab = tabById(tabId) ?: return
        if (!isTabAlive(tabId)) return
        focusManager.clearFocus()
        keyboardController?.hide()
        if (tabId == tabsState.activeId) {
            addressField = TextFieldValue(formatAddressForDisplay(normalized))
        }
        val holder = holderFor(tabId)
        holder.lastUsedAtMs = SystemClock.elapsedRealtime()
        holder.resetNavChain(normalized)
        when {
            tab.rendererGone -> updateTab(tabId) {
                it.copy(
                    url = normalized, showHome = false, homeReturnsToPage = false,
                    error = null, errorKind = null, rendererGone = false, webViewCreated = true,
                    generation = it.generation + 1,
                    lastUserNavAtMs = SystemClock.elapsedRealtime()
                )
            }
            holder.webView != null -> {
                updateTab(tabId) {
                    it.copy(
                        showHome = false, homeReturnsToPage = false, error = null, errorKind = null,
                        lastUserNavAtMs = SystemClock.elapsedRealtime()
                    )
                }
                holder.deferredStartUrl = null
                holder.webView?.loadUrl(normalized)
            }
            else -> updateTab(tabId) {
                // Primeira navegação: a factory nasce já com esta URL.
                it.copy(
                    url = normalized, showHome = false, homeReturnsToPage = false,
                    error = null, errorKind = null, webViewCreated = true,
                    lastUserNavAtMs = SystemClock.elapsedRealtime()
                )
            }
        }
        // Depois do estado (showHome=false): resumeTab exige página exibida.
        if (tabId == tabsState.activeId) resumeTab(tabId)
    }

    /**
     * Guia nova. [seedUserGesture] propaga gesto/decisão já tomados
     * (popup mesmo-site com gesto, popup cross-host confirmado pelo
     * usuário): a guia nasce com o carimbo de navegação do usuário, pra
     * attachment SEM extensão nessa URL abrir a folha direto em vez de
     * pedir uma segunda confirmação pelo que já foi decidido. O teto da
     * cadeia continua contando desse carimbo — redirect não renova.
     * True = guia aberta; false = limite atingido (nada abriu).
     */
    fun newTab(
        url: String? = null,
        refuseAtLimit: Boolean = false,
        seedUserGesture: Boolean = false,
        // Null herda o modo da guia atual (popup/toque longo de
        // anônima nunca nasce normal); menu/grade pedem explícito.
        incognito: Boolean? = null,
        // Grade de guias avisa por conta própria DEPOIS de fechar a
        // folha: aviso de dentro nasceria atrás dela.
        notifyAtLimit: Boolean = true
    ): Boolean {
        val id = "tab-" + System.nanoTime().toString(36)
        val tab = BrowserTabState(
            id = id,
            url = url.orEmpty(),
            showHome = url == null,
            webViewCreated = url != null,
            desktopMode = tabsState.active.desktopMode,
            incognito = incognito ?: tabsState.active.incognito,
            lastUserNavAtMs = if (seedUserGesture && url != null) {
                SystemClock.elapsedRealtime()
            } else {
                0L
            }
        )
        val next = openBrowserTab(tabsState, tab)
        if (next == null) {
            // Popup no limite é recusado com aviso: nunca sequestra a guia
            // que o usuário está lendo.
            if (notifyAtLimit) showMessage(tabsLimitMsg, urgent = true)
            if (url != null && !refuseAtLimit) navigateTo(url)
            return false
        }
        captureThumbnail(tabsState.activeId, force = true)
        pauseTab(tabsState.activeId, stampLastUsed = true)
        focusManager.clearFocus()
        keyboardController?.hide()
        tabsState = next
        syncAddressFor(tab)
        val holder = holderFor(tab.id)
        holder.lastUsedAtMs = SystemClock.elapsedRealtime()
        if (seedUserGesture && url != null) {
            // Holder novo nasce com página vazia e attachment pode não
            // disparar onPageStarted: sem semear a URL decidida, o
            // download julgaria contra host nenhum (cross-host) e
            // reconfirmaria. A semente fica PENDENTE no snapshot (não
            // em pageUrl, que o beginGeneration da factory zerava) e
            // só vira página na geração que carregar essa mesma URL;
            // onPageStarted/redirect atualizam por cima.
            holder.seedPageUrl(url)
        }
        enforceLiveWebViewLimit()
        showTabs = false
        showMenu = false
        showFavorites = false
        return true
    }

    fun deliverFileChooser(uris: Array<Uri>?) {
        pendingFileChooser = null
        val callback = fileChooserHolder.callback
        fileChooserHolder.callback = null
        fileChooserHolder.tabId = null
        // Captura cancelada: o temporário vazio não fica no cache.
        // Captura entregue: o arquivo fica (a página lê dele).
        val captureFile = fileChooserHolder.captureFile
        val captureUri = fileChooserHolder.captureUri
        fileChooserHolder.captureFile = null
        fileChooserHolder.captureUri = null
        if (captureFile != null &&
            (uris == null || captureUri == null || captureUri !in uris)
        ) {
            try { captureFile.delete() } catch (_: Exception) { }
        }
        try {
            callback?.onReceiveValue(uris)
        } catch (_: Exception) {
        }
    }

    fun closeTab(tabId: String) {
        if (tabById(tabId) == null) return
        // Última anônima fechando encerra a sessão: pendências/sniff/
        // vídeos/miniatura dela saem abaixo junto com a WebView e o
        // cache HTTP/dados de formulário globais são limpos (custo:
        // guia normal recarrega recurso; ninguém desloga). O jar de
        // cookies global fica — limite declarado na home anônima.
        val endsIncognitoSession =
            closesIncognitoSession(tabsState.tabs, tabId)
        val wasActive = tabId == tabsState.activeId
        // Marca morta ANTES de destruir: callback tardio não recria holder,
        // não enfileira pendência e não repovoa sniff/vídeos da guia.
        rememberClosedTabId(closedTabIds, tabId)
        dropPendingsOf(tabId)
        cancelPendingHttpAuth(tabId)
        if (fullscreen?.tabId == tabId) exitFullscreen()
        if (pendingContextMenu?.tabId == tabId) pendingContextMenu = null
        if (fileChooserHolder.tabId == tabId) {
            deliverFileChooser(null)
        }
        destroyTabWebView(tabId)
        sniffedByTab.remove(tabId)
        videosByTab.remove(tabId)
        recycleLater(thumbnails.remove(tabId))
        if (endsIncognitoSession) {
            clipboardText = null
            clearIncognitoSessionTraces(context, holders.values
                .mapNotNull { it.webView })
        }
        // Guia de reposição é sempre normal: fechar a última (mesmo
        // anônima) não mantém sessão anônima viva sem o usuário pedir.
        val fresh = BrowserTabState(
            id = "tab-" + System.nanoTime().toString(36),
            desktopMode = tabsState.active.desktopMode,
            incognito = false
        )
        tabsState = closeBrowserTab(tabsState, tabId, fresh)
        if (wasActive) {
            val target = tabsState.active
            if (!target.showHome && target.hasPage && !target.webViewCreated) {
                updateTab(target.id) { it.copy(webViewCreated = true) }
            }
            syncAddressFor(target)
            holderFor(target.id).lastUsedAtMs = SystemClock.elapsedRealtime()
            // Grade aberta: a nova ativa espera atrás dela pausada;
            // retomar aqui tocava áudio/vídeo escondido atrás da grade.
            // O efeito de fechar a grade retoma.
            if (!showTabs) resumeTab(target.id)
        }
        enforceLiveWebViewLimit()
    }

    fun buildHeadersFor(
        url: String,
        referer: String? = tabsState.active.url,
        tabId: String = tabsState.activeId
    ): Map<String, String> {
        val ref = referer?.takeIf { it.isNotBlank() && it != url }
        return buildBrowserHeaders(
            destinationUrl = url,
            userAgent = holders[tabId]?.webView?.settings?.userAgentString,
            cookie = try {
                CookieManager.getInstance().getCookie(url)
            } catch (_: Exception) {
                null
            },
            referer = ref
        )
    }

    /**
     * Headers da folha de download, montados no momento da confirmação:
     * Cookie RECAPTURADO do CookieManager agora (cookie capturado no
     * enqueue envelhece na fila e não vale), User-Agent/Referer guardados
     * na pendência. Antes da confirmação nenhum Cookie é sequer lido pra
     * montar header de destino não aprovado.
     */
    fun headersForConfirmedDownload(
        download: PendingBrowserDownload
    ): Map<String, String> = buildBrowserHeaders(
        destinationUrl = download.url,
        userAgent = download.userAgent
            ?: holders[download.tabId]?.webView?.settings?.userAgentString,
        cookie = try {
            CookieManager.getInstance().getCookie(download.url)
        } catch (_: Exception) {
            null
        },
        referer = download.referer
            ?.takeIf { it.isNotBlank() && it != download.url }
    )

    /** Zera sniff/vídeos da guia (troca de documento, reload, SPA). */
    fun resetSniffState(tabId: String, holder: WebViewHolder) {
        sniffedByTab.remove(tabId)
        videosByTab.remove(tabId)
        holder.sniffSeen.clear()
        holder.videoSeen.clear()
        holder.videoEnrichSeen.clear()
        holder.lastDomScanUrl = ""
    }

    /**
     * Vídeo detectado entra na lista da guia; anúncio/popunder nunca.
     * Chamável de thread de fundo (shouldInterceptRequest): recebe o holder
     * DIRETO da factory e só toca estado atômico/sincronizado aqui; mapa de
     * guias e estado Compose só na main, dentro do post.
     */
    fun offerDetectedVideo(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        video: DetectedVideo
    ) {
        if (!holder.isCurrent(generation)) return
        // Mesma decisão do bloqueio de sub-recurso (host da página
        // incluso): vídeo de anúncio/tracker não entra na lista.
        if (shouldExcludeSniffCandidate(
                video.url,
                video.pageUrl.ifBlank { holder.pageUrl },
                AdBlockFilterStore.snapshot()
            )
        ) {
            countBlocked()
            return
        }
        val key = video.url.substringBefore('#')
        val enriching = video.posterUrl != null || video.title.isNotBlank() ||
            video.durationSeconds != null
        // Teto no dedupe: página gerando .mp4?i=n sem parar para de
        // postar pra main e de inflar memória. Enrich (poster/título)
        // passa uma única vez por vídeo — repetir era flood igual.
        val isNew = addBoundedSeen(holder.videoSeen, key)
        if (!isNew &&
            !(enriching && addBoundedSeen(holder.videoEnrichSeen, key))
        ) {
            return
        }
        mainHandler.post {
            if (!holder.isCurrent(generation) || !isTabAlive(tabId)) return@post
            val pageUrl = holder.pageUrl
            if (video.pageUrl.isBlank() || video.pageUrl == pageUrl) {
                videosByTab[tabId] = addDetectedVideo(
                    videosByTab[tabId] ?: emptyList(), video
                )
            }
        }
    }

    fun offerMediaCandidate(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        url: String,
        pageUrl: String,
        mimeType: String? = null,
        sizeBytes: Long? = null
    ) {
        val kind = classifyDetectedMedia(url, mimeType) ?: return
        offerDetectedVideo(
            tabId, holder, generation,
            DetectedVideo(
                url = url, pageUrl = pageUrl, kind = kind,
                format = detectedMediaFormat(url, kind), sizeBytes = sizeBytes
            )
        )
    }

    /**
     * Scan do DOM. Normal: uma vez por URL. Forçado (abrir folha/badge de
     * vídeos): reescaneia a mesma página — vídeo que só aparece depois do
     * play é o caso 1DM — com freio de 1,5s contra martelada.
     */
    fun scanDom(
        tabId: String,
        view: WebView?,
        force: Boolean = false,
        knownHolder: WebViewHolder? = null,
        generation: Int? = null
    ) {
        val wv = view ?: return
        if (!isTabAlive(tabId)) return
        val holder = knownHolder ?: holders[tabId] ?: return
        val gen = generation ?: holder.pageSnapshot().generation
        if (!holder.isCurrent(gen)) return
        val pageUrl = holder.pageUrl
        if (pageUrl.isBlank()) return
        val now = SystemClock.elapsedRealtime()
        if (force) {
            if (now - holder.lastDomScanAtMs < 1_500L) return
        } else if (pageUrl == holder.lastDomScanUrl) {
            return
        }
        holder.lastDomScanUrl = pageUrl
        holder.lastDomScanAtMs = now
        try {
            wv.evaluateJavascript(DOM_SNIFF_SCRIPT) { raw ->
                if (holder.isCurrent(gen) && isTabAlive(tabId) &&
                    pageUrl == holder.pageUrl
                ) {
                    val json = raw.orEmpty()
                    val snapshot = AdBlockFilterStore.snapshot()
                    val urls = extractDomCandidates(json, pageUrl)
                        .filterNot {
                            shouldExcludeSniffCandidate(it, pageUrl, snapshot)
                        }
                    if (urls.isNotEmpty()) {
                        sniffedByTab[tabId] = addSniffCandidates(
                            sniffedByTab[tabId] ?: emptyList(), urls, pageUrl
                        )
                        urls.forEach { addBoundedSeen(holder.sniffSeen, it) }
                    }
                    val domVideos = extractDomVideos(json, pageUrl)
                        .filterNot {
                            shouldExcludeSniffCandidate(
                                it.url, pageUrl, snapshot
                            )
                        }
                    if (domVideos.isNotEmpty()) {
                        domVideos.forEach {
                            addBoundedSeen(
                                holder.videoSeen,
                                it.url.substringBefore('#')
                            )
                        }
                        videosByTab[tabId] = addDetectedVideos(
                            videosByTab[tabId] ?: emptyList(), domVideos
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    /** Abrir vídeos reescaneia o DOM (detecção tardia pós-play). */
    fun openVideos() {
        showVideos = true
        val activeId = tabsState.activeId
        scanDom(activeId, holders[activeId]?.webView, force = true)
    }

    /**
     * Coletor de página: varre o DOM da guia ativa (só neste toque),
     * junta o que o sniff/vídeos já detectaram e classifica pela
     * política pura (anúncio/popunder fora pela mesma decisão do
     * sniff). Nada baixa aqui — a folha só lista e o usuário escolhe.
     */
    fun openGrabber() {
        showLinks = true
        grabberPasteError = null
        val generation = grabberGeneration.incrementAndGet()
        val tabId = tabsState.activeId
        val holder = holders[tabId]
        val pageUrl = holder?.pageUrl?.takeIf { it.isNotBlank() }
            ?: tabsState.active.url
        if (!isHttpUrl(pageUrl) || holder?.webView == null) {
            // Home interna/sem página: folha abre vazia e o campo de
            // endereço colado continua disponível.
            grabberResult = GrabberResult(emptyList(), false, 0, 0, 0)
            grabberSourceHost = null
            grabberPageUrl = ""
            grabberScanning = false
            return
        }
        grabberScanning = true
        grabberSourceHost = hostFromUrl(pageUrl)
        // Referer sem userinfo: credencial da URL da página não
        // viaja em header nem fica guardada no estado da folha.
        grabberPageUrl = stripUrlUserInfo(pageUrl)
        val sniffedNow = sniffedByTab[tabId] ?: emptyList()
        val videosNow = videosByTab[tabId] ?: emptyList()
        // Detectados entram primeiro E com prioridade máxima na
        // política: mídia detectada nunca some atrás dos links.
        fun detectedCandidates(): List<GrabberCandidate> {
            val out = mutableListOf<GrabberCandidate>()
            videosNow.forEach { video ->
                out += GrabberCandidate(
                    rawUrl = video.url,
                    label = video.title,
                    sizeBytes = video.sizeBytes,
                    kindHint = GrabberKind.VIDEO,
                    detected = true
                )
            }
            sniffedNow.forEach { link ->
                out += GrabberCandidate(
                    rawUrl = link.url,
                    declaredDownload = true,
                    detected = true
                )
            }
            return out
        }
        fun publish(
            domCandidates: List<GrabberCandidate>,
            domTruncated: Boolean = false
        ) {
            val snapshot = AdBlockFilterStore.snapshot()
            val built = buildGrabberItems(
                candidates = detectedCandidates() + domCandidates,
                pageUrl = pageUrl,
                existingDedupeKeys = vm.state.value.existingDedupeKeys,
                isExcluded = { url ->
                    shouldExcludeSniffCandidate(url, pageUrl, snapshot)
                }
            )
            // Corte do DOM (balde/payload) declara igual ao teto
            // da lista: folha curta nunca é silenciosa.
            grabberResult = if (domTruncated && !built.truncated) {
                built.copy(truncated = true)
            } else {
                built
            }
            grabberScanning = false
        }
        try {
            holder.webView?.evaluateJavascript(GRABBER_SCAN_SCRIPT) { raw ->
                if (generation != grabberGeneration.get() || !showLinks) {
                    return@evaluateJavascript
                }
                val dom = extractGrabberDom(raw.orEmpty())
                publish(dom.candidates, dom.truncated)
            }
            // Página travada não deixa a folha girando pra sempre:
            // sem resposta em 5 s, lista o que a rede já detectou,
            // declarando incompleto (truncado).
            grabberScope.launch {
                delay(5_000L)
                if (generation == grabberGeneration.get() &&
                    showLinks && grabberScanning
                ) {
                    publish(emptyList(), domTruncated = true)
                }
            }
        } catch (_: Exception) {
            publish(emptyList(), domTruncated = true)
        }
    }

    /** Fechar a folha cancela busca colada e invalida varredura. */
    fun dismissGrabber() {
        showLinks = false
        grabberGeneration.incrementAndGet()
        grabberJob?.cancel()
        grabberJob = null
        grabberPasteBusy = false
        grabberScanning = false
    }

    /** Coletar de endereço colado: busca só o HTML público. */
    fun grabFromPastedUrl(rawInput: String) {
        val input = rawInput.trim()
        val url = when {
            isHttpUrl(input) -> input
            input.contains('.') && input.none { it.isWhitespace() } ->
                "https://$input"
            else -> {
                grabberPasteError = grabberInvalidMsg
                return
            }
        }
        val generation = grabberGeneration.incrementAndGet()
        grabberPasteBusy = true
        grabberPasteError = null
        grabberJob?.cancel()
        grabberJob = grabberScope.launch {
            try {
                val fetch = PageGrabberRuntime.fetchPage(
                    rawUrl = url,
                    invalidMessage = grabberInvalidMsg,
                    proxyMessage = grabberProxyMsg,
                    blockedMessage = grabberBlockedMsg,
                    notHtmlMessage = grabberNotHtmlMsg,
                    failedMessage = grabberFailedMsg
                )
                if (generation != grabberGeneration.get()) return@launch
                val snapshot = AdBlockFilterStore.snapshot()
                val built = buildGrabberItems(
                    candidates = fetch.candidates,
                    // Relativos resolvem contra <base href> quando a
                    // página declara; exclusão/Referer seguem a página.
                    pageUrl = fetch.baseUrl ?: fetch.finalUrl,
                    existingDedupeKeys = vm.state.value.existingDedupeKeys,
                    isExcluded = { candidate ->
                        shouldExcludeSniffCandidate(
                            candidate, fetch.finalUrl, snapshot
                        )
                    }
                )
                grabberResult = if (fetch.bodyTruncated) {
                    built.copy(truncated = true)
                } else {
                    built
                }
                grabberSourceHost = hostFromUrl(fetch.finalUrl)
                grabberPageUrl = fetch.finalUrl
            } catch (t: PageGrabberRuntime.GrabberException) {
                if (generation == grabberGeneration.get()) {
                    grabberPasteError = t.message
                }
            } catch (_: Exception) {
                if (generation == grabberGeneration.get()) {
                    grabberPasteError = grabberFailedMsg
                }
            } finally {
                if (generation == grabberGeneration.get()) {
                    grabberPasteBusy = false
                }
            }
        }
    }

    /**
     * Download attachment pedido pelo WebView. A decisão vem ANTES de
     * qualquer folha/probe: clique legítimo mesmo-site abre a folha
     * direto; automático sem gesto, cross-host, popunder/anúncio, guia
     * de fundo ou download de popup confirmam primeiro (diálogo nomeando
     * host + arquivo) — sem consumir URL de uso único e sem enviar
     * Cookie/Referer. Nenhum Cookie é capturado aqui: ele é recapturado
     * na confirmação, quando a folha abre.
     */
    fun onDownloadRequested(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String? = null,
        contentLength: Long = -1L,
        fromPopup: Boolean = false,
        hasGesture: Boolean = false
    ) {
        if (!holder.isCurrent(generation) || !isTabAlive(tabId)) return
        // DownloadListener não informa gesto: a evidência é a cadeia de
        // navegação iniciada pelo usuário (idade contada do gesto
        // original; redirect não renova) ou o gesto explícito do popup.
        val lastNav = tabById(tabId)?.lastUserNavAtMs ?: 0L
        val recentUserGesture = hasGesture ||
            isBrowserUserNavChainActive(
                lastNav, SystemClock.elapsedRealtime()
            )
        val disposition = browserDownloadDisposition(
            pageUrl = holder.pageUrl,
            downloadUrl = url,
            recentUserGesture = recentUserGesture,
            fromPopup = fromPopup,
            ownerPageVisible = liveState.snapshot().isPageVisible(tabId),
            snapshot = AdBlockFilterStore.snapshot()
        )
        if (disposition == BrowserDownloadDisposition.BLOCK) {
            // blob:/intent: do DownloadListener merece aviso, não
            // contador silencioso; popunder barrado conta como bloqueado.
            if (!isHttpUrl(url)) {
                showMessage(blobUnsupportedMsg)
            } else {
                countBlocked()
            }
            return
        }
        // Download de vídeo também aparece na lista de vídeos da página.
        offerMediaCandidate(
            tabId, holder, generation, url, holder.pageUrl, mimeType,
            contentLength.takeIf { it > 0 }
        )
        val dispositionName = fileNameFromContentDisposition(contentDisposition)
        val enqueued = enqueueDownload(PendingBrowserDownload(
            url = url,
            fileName = dispositionName
                ?: deriveDownloadFileName(url, contentDisposition),
            userAgent = userAgent
                ?: holder.webView?.settings?.userAgentString,
            referer = holder.pageUrl
                .takeIf { it.isNotBlank() && it != url },
            fileNameFromDisposition = dispositionName != null,
            tabId = tabId,
            needsConfirmation =
                disposition == BrowserDownloadDisposition.PEND_CONFIRMATION
        ))
        // Fila cheia: pedido da página é descartado e contado, sem aviso
        // (anúncio em rajada não vira spam de aviso).
        if (!enqueued) countBlocked()
    }

    /**
     * Limpar histórico = limpar dados do navegador de verdade: lista,
     * cookies, storage, cache e formulário de todas as guias vivas.
     * Guias abertas e downloads ficam; sessão de site cai (é o ponto).
     */
    fun clearBrowserData() {
        vm.clearBrowserHistory()
        showMessage(dataClearedMsg)
        // Pendências/sniff/vídeos saem pelo hook registrado abaixo —
        // o mesmo caminho de Configurações, sem divergência.
        clearBrowserWebData(
            context,
            holders.values.mapNotNull { it.webView }
        )
    }

    /** Recarregar: load adiado que falhou retenta o adiado, não o blank. */
    fun reloadActivePage() {
        val holder = holders[tabsState.activeId]
        val webView = holder?.webView
        when {
            holder?.deferredStartUrl != null -> resumeTab(tabsState.activeId)
            webView != null -> {
                holder.resetNavChain(tabsState.active.url)
                webView.reload()
            }
            tabsState.active.hasPage -> navigateTo(tabsState.active.url)
        }
    }

    fun downloadCurrentUrl() {
        val url = tabsState.active.url
        when {
            !isHttpUrl(url) -> openGrabber()
            // Ação explícita do usuário no menu: já confirmado, folha
            // direto (cookie recapturado ao abrir a folha).
            else -> if (!enqueueDownload(
                    PendingBrowserDownload(
                        url = url,
                        fileName = deriveDownloadFileName(url, null),
                        userAgent = holders[tabsState.activeId]?.webView
                            ?.settings?.userAgentString,
                        referer = null,
                        tabId = tabsState.activeId
                    )
                )
            ) {
                showMessage(pendingLimitMsg)
            }
        }
    }

    /**
     * Decide uma navegação (frame principal ou iframe) com gesto/redirect do
     * WebResourceRequest. True = tratada/bloqueada aqui. Anúncio e redirect
     * tardio pra outro site nunca sequestram a página sem confirmação; app
     * externo nunca abre sozinho; iframe nunca dispara diálogo.
     */
    fun handleNavigation(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        uri: Uri,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean,
        method: String = "GET"
    ): Boolean {
        val url = uri.toString()
        if (!holder.isCurrent(generation) || !isTabAlive(tabId)) return true
        val sourceUrl = holder.pageUrl
        val lastNav = tabById(tabId)?.lastUserNavAtMs ?: 0L
        val inUserChain = isBrowserUserNavChainActive(
            lastNav, SystemClock.elapsedRealtime()
        )
        // POST chega via shouldInterceptRequest (thread de fundo): a
        // DECISÃO é síncrona e pura, mas efeito em estado Compose só na
        // main — postar e responder barrado já, sem esperar o frame.
        fun onMain(block: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                block()
            } else {
                mainHandler.post {
                    if (holder.isCurrent(generation) && isTabAlive(tabId)) {
                        block()
                    }
                }
            }
        }
        return when (
            decideBrowserNavigation(
                currentPageUrl = sourceUrl,
                targetUrl = url,
                isForMainFrame = isForMainFrame,
                hasGesture = hasGesture,
                isRedirect = isRedirect,
                userInitiatedChain = inUserChain,
                snapshot = AdBlockFilterStore.snapshot(),
                isPost = !method.equals("GET", ignoreCase = true) &&
                    !method.equals("HEAD", ignoreCase = true)
            )
        ) {
            BrowserNavigationDecision.ALLOW -> {
                if (isForMainFrame && isHttpUrl(url)) {
                    // Cadeia do erro: redirect entra na cadeia atual;
                    // navegação pra documento novo recomeça a cadeia.
                    if (isRedirect) {
                        holder.noteNavUrl(url)
                    } else {
                        holder.resetNavChain(url)
                    }
                }
                // Só gesto real carimba: redirect dentro da cadeia NÃO
                // renova o carimbo (cadeia autorrenovável manteria o
                // gesto vivo pra attachment automático abrir folha+probe
                // sem toque, redirecionando a cada poucos segundos). A
                // idade da cadeia conta do gesto original.
                if (shouldStampUserNavigation(
                        isForMainFrame, hasGesture, isRedirect, url
                    )
                ) {
                    onMain {
                        updateTab(tabId) {
                            it.copy(
                                lastUserNavAtMs =
                                    SystemClock.elapsedRealtime()
                            )
                        }
                    }
                }
                false
            }
            BrowserNavigationDecision.BLOCK -> {
                countBlocked()
                true
            }
            BrowserNavigationDecision.IGNORE -> true
            BrowserNavigationDecision.CONFIRM_EXTERNAL -> {
                onMain { enqueueExternal(uri, tabId, sourceUrl) }
                true
            }
            BrowserNavigationDecision.CONFIRM_CROSS_HOST -> {
                onMain {
                    enqueueCrossHost(
                        PendingCrossHost(
                            url = url,
                            host = hostFromUrl(url) ?: url,
                            tabId = tabId,
                            sourceUrl = sourceUrl,
                            isPost = !method.equals(
                                "GET", ignoreCase = true
                            ) && !method.equals("HEAD", ignoreCase = true)
                        )
                    )
                }
                true
            }
        }
    }

    /**
     * Popup/janela nova: sem gesto é barrado (nem WebView é criada);
     * URL baixável é download (folha/confirmação de download, sem guia
     * vazia e sem confirmação dupla); página mesmo-site com gesto abre
     * em guia nova com o gesto propagado; outro site confirma com o host
     * visível — o toque em "Download" é o gesto que o popunder usa.
     */
    fun handlePopupUrl(
        tabId: String,
        holder: WebViewHolder,
        generation: Int,
        url: String,
        hasGesture: Boolean
    ) {
        if (!holder.isCurrent(generation) || !isTabAlive(tabId)) return
        // Estado VIVO, não o da composição que criou a WebView: popup de
        // guia de fundo/oculta vira pendência — nunca sequestra a guia que
        // o usuário está lendo nem abre guia escondida atrás da Home.
        val ownerPageVisible = liveState.snapshot().isPageVisible(tabId)
        when (
            browserPopupOutcome(
                pageUrl = holder.pageUrl,
                popupUrl = url,
                hasGesture = hasGesture,
                ownerPageVisible = ownerPageVisible,
                snapshot = AdBlockFilterStore.snapshot()
            )
        ) {
            BrowserPopupOutcome.DOWNLOAD_SHEET,
            BrowserPopupOutcome.DOWNLOAD_CONFIRMATION ->
                // Arquivo de popup entra na decisão de download JÁ, com
                // gesto e fromPopup: mesmo-site abre a folha, cross-host
                // confirma UMA vez (diálogo de download nomeando host e
                // arquivo) — nada de guia nova vazia + segunda confirmação
                // quando o DownloadListener disparasse lá dentro.
                onDownloadRequested(
                    tabId = tabId,
                    holder = holder,
                    generation = generation,
                    url = url,
                    userAgent = null,
                    contentDisposition = null,
                    fromPopup = true,
                    hasGesture = hasGesture
                )
            BrowserPopupOutcome.NEW_TAB ->
                newTab(
                    url,
                    refuseAtLimit = true,
                    seedUserGesture = true,
                    incognito = incognitoForChildTab(
                        tabById(tabId)?.incognito == true
                    )
                )
            BrowserPopupOutcome.POPUP_CONFIRMATION -> {
                enqueueCrossHost(
                    PendingCrossHost(
                        url = url,
                        host = hostFromUrl(url) ?: url,
                        tabId = tabId,
                        openInNewTab = true,
                        isPopup = true,
                        sourceUrl = holder.pageUrl
                    )
                )
            }
            BrowserPopupOutcome.EXTERNAL_CONFIRMATION -> {
                enqueueExternal(Uri.parse(url), tabId, holder.pageUrl)
            }
            BrowserPopupOutcome.BLOCK -> countBlocked()
        }
    }

    fun applyUserAgent(desktop: Boolean) {
        updateActive { it.copy(desktopMode = desktop) }
        val holder = holders[tabsState.activeId] ?: return
        val webView = holder.webView ?: return
        val ua = if (desktop) holder.desktopUserAgent else holder.mobileUserAgent
        if (ua.isNotBlank()) webView.settings.userAgentString = ua
        // Load adiado ainda não saiu: UA novo vale quando ele sair,
        // recarregar agora buscaria rede escondido.
        if (tabsState.active.hasPage && holder.deferredStartUrl == null) {
            webView.reload()
        }
    }

    /** Menu: home interna sobre a página da guia (voltar retorna a ela). */
    fun openInternalHome() {
        captureThumbnail(tabsState.activeId, force = true)
        pauseTab(tabsState.activeId, stampLastUsed = true)
        focusManager.clearFocus()
        keyboardController?.hide()
        updateActive {
            it.copy(
                showHome = true,
                homeReturnsToPage = it.hasPage && !it.rendererGone,
                // Home aberta pelo usuário: a cadeia de navegação anterior
                // não autoriza a página de fundo a derrubar a home depois.
                lastUserNavAtMs = 0L
            )
        }
    }

    /** Botão Downloads: volta pra Home do app sem perder as guias. */
    fun exitToAppHome() {
        captureThumbnail(tabsState.activeId, force = true)
        pauseTab(tabsState.activeId, stampLastUsed = true)
        focusManager.clearFocus()
        keyboardController?.hide()
        dismissGrabber()
        showVideos = false
        showTabs = false
        showHistory = false
        showMenu = false
        showFavorites = false
        onExitToHome()
    }

    fun handleBack() {
        // Tudo do estado atual: voltar nunca age sobre a guia/visibilidade
        // da composição que registrou o callback.
        val live = liveState.snapshot()
        val active = tabsState.active
        // Um pendente por vez: voltar só dispensa o da FRENTE (o exibido).
        // Download da frente é folha/diálogo com voltar próprio; pendência
        // atrás da folha nunca é dispensada no escuro pelo voltar.
        val front = if (live.visible && !showLinks && !showVideos &&
            !showTabs && !showHistory && !showMenu && !showFavorites
        ) {
            frontPendingKind()
        } else {
            null
        }
        when {
            fullscreen != null -> exitFullscreen()
            isFileChooserFront() -> deliverFileChooser(null)
            front == BrowserPendingKind.CROSS_HOST -> {
                pendingCrossHosts = pendingCrossHosts.filterNot {
                    it === pendingCrossHosts.first { p -> p.tabId == active.id }
                }
                countBlocked()
            }
            front == BrowserPendingKind.EXTERNAL ->
                pendingExternals = pendingExternals.filterNot {
                    it === pendingExternals.first { p -> p.tabId == active.id }
                }
            front == BrowserPendingKind.DOWNLOAD -> {
                // Confirmação de download da frente: voltar = recusar.
                // Folha já confirmada tem voltar próprio (ModalBottomSheet)
                // e não cai aqui porque o BackHandler dela é o mais recente.
                val download = pendingDownloads
                    .firstOrNull { it.tabId == active.id }
                if (download?.needsConfirmation == true) {
                    pendingDownloads = pendingDownloads - download
                    countBlocked()
                }
            }
            showTabs -> showTabs = false
            showVideos -> showVideos = false
            showLinks -> dismissGrabber()
            showHistory -> showHistory = false
            showFavorites -> closeFavoritesSheet()
            showMenu -> showMenu = false
            isAddressFocused -> {
                focusManager.clearFocus()
                keyboardController?.hide()
                addressField = TextFieldValue(formatAddressForDisplay(active.url))
            }
            active.rendererGone -> exitToAppHome()
            active.showHome && active.homeReturnsToPage && active.hasPage -> {
                updateActive {
                    it.copy(
                        showHome = false, homeReturnsToPage = false,
                        webViewCreated = true
                    )
                }
                resumeTab(active.id)
            }
            active.showHome -> exitToAppHome()
            active.canGoBack -> holders[active.id]?.webView?.goBack()
            else -> exitToAppHome()
        }
    }

    val fileChooserSingleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        deliverFileChooser(if (uri == null) null else arrayOf(uri))
    }
    val fileChooserMultipleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        deliverFileChooser(if (uris.isEmpty()) null else uris.toTypedArray())
    }
    // MODE_SAVE e captura (câmera/vídeo/áudio) via intent do sistema:
    // o resultado volta como Uri única pro callback da página.
    val fileChooserIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val dataUri = result.data?.data
        val captureUri = fileChooserHolder.captureUri
        val captureFile = fileChooserHolder.captureFile
        when {
            result.resultCode != android.app.Activity.RESULT_OK ->
                deliverFileChooser(null)
            // Arquivo do EXTRA_OUTPUT cheio vence a Uri do resultado
            // (OEM que devolve cópia/thumbnail não substitui o original).
            captureUri != null && (captureFile?.length() ?: 0L) > 0L ->
                deliverFileChooser(arrayOf(captureUri))
            dataUri != null -> deliverFileChooser(arrayOf(dataUri))
            captureUri != null -> {
                showMessage(fileChooserFailedMsg)
                deliverFileChooser(null)
            }
            else -> deliverFileChooser(null)
        }
    }

    fun launchFileChooserSave(chooser: PendingFileChooser) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = browserSaveMimeType(
                chooser.mimeTypes.toList(), chooser.filenameHint
            )
            putExtra(Intent.EXTRA_TITLE, chooser.filenameHint)
        }
        try {
            fileChooserIntentLauncher.launch(intent)
        } catch (_: Exception) {
            // Sem app de câmera/gravador: cai pro seletor de arquivo
            // em vez de derrubar o pedido inteiro.
            try {
                fileChooserSingleLauncher.launch(chooser.mimeTypes)
            } catch (_: Exception) {
                showMessage(fileChooserFailedMsg)
                deliverFileChooser(null)
            }
        }
    }

    fun launchFileChooserCapture(chooser: PendingFileChooser) {
        try {
            val dir = java.io.File(context.cacheDir, "capture")
            dir.mkdirs()
            // Varredura: captura entregue fica pra página ler, mas não
            // pra sempre no cache (privacidade/espaço).
            val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            dir.listFiles()?.forEach { old ->
                if (old.lastModified() < cutoff) {
                    try { old.delete() } catch (_: Exception) { }
                }
            }
            val (action, ext) = when (chooser.captureKind) {
                BrowserCaptureKind.IMAGE ->
                    MediaStore.ACTION_IMAGE_CAPTURE to "jpg"
                BrowserCaptureKind.VIDEO ->
                    MediaStore.ACTION_VIDEO_CAPTURE to "mp4"
                BrowserCaptureKind.AUDIO ->
                    MediaStore.Audio.Media.RECORD_SOUND_ACTION to "m4a"
                BrowserCaptureKind.NONE -> return
            }
            val intent = Intent(action)
            if (chooser.captureKind != BrowserCaptureKind.AUDIO) {
                // Câmera/vídeo gravam no nosso temporário via
                // FileProvider; áudio devolve a Uri no resultado.
                val file = java.io.File(
                    dir, "captura-" + System.nanoTime() + "." + ext
                )
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    context, context.packageName + ".fileprovider", file
                )
                fileChooserHolder.captureFile = file
                fileChooserHolder.captureUri = uri
                intent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
                // FLAG_GRANT_* sozinho não concede o EXTRA_OUTPUT em
                // vários OEMs: ClipData com a Uri é o que concede.
                intent.clipData = ClipData.newUri(
                    context.contentResolver, "captura", uri
                )
                intent.addFlags(
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            fileChooserIntentLauncher.launch(intent)
        } catch (_: Exception) {
            showMessage(fileChooserFailedMsg)
            deliverFileChooser(null)
        }
    }

    // Sair pra Home do app mantém esta composição viva (oculta) no FluxApp:
    // guias/WebViews sobrevivem. Dispose aqui é rotação/fim da Activity:
    // destrói todas as WebViews; guias voltam do estado salvo recarregando.
    DisposableEffect(Unit) {
        onDispose {
            // Pendentes do throttle aplicam e persistem ANTES de
            // remover os callbacks: sair <300ms após um pushState não
            // perde a URL/título final das guias salvas.
            holders.forEach { (tabId, holder) ->
                flushPendingTabState(tabId, holder)
            }
            vm.saveBrowserTabs(encodeBrowserTabs(tabsState))
            mainHandler.removeCallbacksAndMessages(null)
            cancelPendingHttpAuth()
            exitFullscreen()
            deliverFileChooser(null)
            flushBrowserCookies()
            holders.keys.toList().forEach { destroyTabWebView(it) }
        }
    }

    // App em segundo plano: pausa TODAS as WebViews (áudio/JS/timers
    // param) e persiste cookies. Downloads do motor Rust NÃO são
    // tocados — background robusto deles é outro caminho. Voltar:
    // retoma só a guia ativa com página exibida. File chooser aberto
    // (seletor do sistema) não é cancelado pelo pause.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // ON_PAUSE pode ser tela dividida/file chooser com a
                // página visível: só persiste cookie. Pausar de verdade
                // é no ON_STOP (app fora da tela).
                Lifecycle.Event.ON_PAUSE -> flushBrowserCookies()
                Lifecycle.Event.ON_STOP -> {
                    // Flush do throttle ANTES de pausar/persistir:
                    // pushState/título <300ms antes de ir pra segundo
                    // plano (e o processo morrer lá) não perde o valor
                    // final — aplica e grava as guias já.
                    holders.forEach { (tabId, holder) ->
                        flushPendingTabState(tabId, holder)
                    }
                    vm.saveBrowserTabs(encodeBrowserTabs(tabsState))
                    holders.keys.toList().forEach { pauseTab(it) }
                    flushBrowserCookies()
                }
                Lifecycle.Event.ON_RESUME -> resumeTab(tabsState.activeId)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Limpar dados (qualquer um dos 3 pontos) também derruba
    // pendências em fila (header pode carregar Cookie), sniff e vídeos.
    DisposableEffect(Unit) {
        val hook: () -> Unit = {
            pendingDownloads = emptyList()
            pendingExternals = emptyList()
            pendingCrossHosts = emptyList()
            sniffedByTab.clear()
            videosByTab.clear()
            thumbnails.values.forEach { recycleLater(it) }
            thumbnails.clear()
            addressField = TextFieldValue(
                formatAddressForDisplay(tabsState.active.url)
            )
            holders.values.forEach {
                it.sniffSeen.clear()
                it.videoSeen.clear()
                it.videoEnrichSeen.clear()
            }
        }
        BrowserDataClearHooks.register(hook)
        onDispose { BrowserDataClearHooks.unregister(hook) }
    }

    // Página revelada/escondida por qualquer caminho (home interna,
    // troca de guia, volta da Home do app): resume/pausa e dispara o
    // load adiado de quem nasceu oculta.
    LaunchedEffect(
        visible, activeTab.id, activeTab.showHome, activeTab.hasPage, showTabs
    ) {
        if (visible && !showTabs && !activeTab.showHome && activeTab.hasPage) {
            resumeTab(activeTab.id)
            // Página que terminou em guia de fundo não gravou histórico
            // escondida; ao ser exibida já pronta, grava agora (1x/URL).
            val holder = holders[activeTab.id]
            val tab = tabById(activeTab.id)
            if (holder != null && tab != null && isHttpUrl(tab.url) &&
                browserStoragePolicy(tab.incognito).recordHistory &&
                shouldRecordHistoryOnDisplay(
                    finishedOkUrl = holder.finishedOkUrl,
                    tabUrl = tab.url,
                    historyRecordedUrl = holder.historyRecordedUrl,
                    hasMainFrameError = holder.mainFrameErrorInLoad,
                    rendererGone = tab.rendererGone,
                    hasWebView = holder.webView != null,
                    hasDeferredLoad = holder.deferredStartUrl != null
                )
            ) {
                holder.historyRecordedUrl = tab.url
                vm.recordBrowserHistory(tab.url, tab.title.ifBlank { tab.url })
                scanDom(activeTab.id, holder.webView, knownHolder = holder)
                captureThumbnail(activeTab.id)
            }
        } else {
            pauseTab(activeTab.id)
        }
    }

    // Grade de guias: abrir pausa a ativa (nada tocando atrás dela);
    // fechar retoma — se um pendente estiver na frente, a retomada
    // espera ele resolver (este efeito relança quando as filas mudam).
    LaunchedEffect(
        showTabs, pendingDownloads, pendingExternals, pendingCrossHosts,
        pendingFileChooser
    ) {
        if (showTabs) {
            pauseTab(tabsState.activeId)
        } else if (visible && frontPendingKind() == null &&
            !isFileChooserFront() && !showLinks && !showVideos &&
            !showHistory && !showMenu && !showFavorites
        ) {
            resumeTab(tabsState.activeId)
        }
    }

    // Home interna abriu/fechou ou a página atrás dela trocou: a barra
    // de endereço ressincroniza com a guia (sem atropelar digitação).
    LaunchedEffect(activeTab.showHome, activeTab.url, activeTab.id) {
        if (!isAddressFocused) syncAddressDisplay()
    }

    // Oculto atrás da Home do app: pausa a guia ativa e fecha folhas;
    // voltar, retoma. Nada de vídeo/áudio tocando escondido.
    LaunchedEffect(visible) {
        if (visible) {
            resumeTab(tabsState.activeId)
        } else {
            pauseTab(tabsState.activeId)
            // File chooser pendente não sobrevive oculto (callback vazaria
            // pra guia errada); pendências em fila esperam a volta.
            if (fileChooserHolder.callback != null) deliverFileChooser(null)
            dismissGrabber()
            showVideos = false
            showTabs = false
            showHistory = false
            showMenu = false
            showFavorites = false
        }
    }

    // Guia ativa com página exibida SEMPRE tem WebView nascendo: restauração,
    // volta da home interna e evicção convergem aqui (nunca fundo vazio).
    LaunchedEffect(activeTab.id, activeTab.showHome, activeTab.hasPage,
        activeTab.webViewCreated, activeTab.rendererGone) {
        if (!activeTab.showHome && activeTab.hasPage &&
            !activeTab.webViewCreated && !activeTab.rendererGone
        ) {
            updateActive { it.copy(webViewCreated = true) }
        }
    }

    // TTL das filas de pendência: dorme até o próximo vencimento e poda
    // (a da frente exibida é protegida na poda). Sem pendência, sem timer.
    // Chaves = listas + visibilidade + guia ativa: qualquer mudança
    // recalcula o próximo vencimento.
    LaunchedEffect(pendingDownloads, pendingExternals, pendingCrossHosts,
        pendingFileChooser, visible, activeTab.id,
        showLinks, showVideos, showTabs, showHistory, showMenu, showFavorites) {
        // A da frente exibida é protegida na poda: o próximo vencimento
        // que importa é o das que ESPERAM (senão o timer acordaria no
        // vencimento dela, não podaria nada e nunca mais acordaria pras
        // de trás).
        val front = if (visible) frontPendingKind() else null
        val enqueuedAts = buildList {
            pendingCrossHosts.forEach { pending ->
                val isFront = front == BrowserPendingKind.CROSS_HOST &&
                    pending === pendingCrossHosts
                        .firstOrNull { it.tabId == activeTab.id }
                if (!isFront) add(pending.enqueuedAtMs)
            }
            pendingExternals.forEach { pending ->
                val isFront = front == BrowserPendingKind.EXTERNAL &&
                    pending === pendingExternals
                        .firstOrNull { it.tabId == activeTab.id }
                if (!isFront) add(pending.enqueuedAtMs)
            }
            pendingDownloads.forEach { pending ->
                val isFront = front == BrowserPendingKind.DOWNLOAD &&
                    pending === pendingDownloads
                        .firstOrNull { it.tabId == activeTab.id }
                if (!isFront) add(pending.enqueuedAtMs)
            }
            // Chooser exibido na frente (sem pendente maior) é
            // protegido; atrás de diálogo/folha/fundo, vence no TTL.
            pendingFileChooser?.let { chooser ->
                if (!isFileChooserFront()) add(chooser.enqueuedAtMs)
            }
        }
        if (enqueuedAts.isEmpty()) return@LaunchedEffect
        val now = SystemClock.elapsedRealtime()
        val nextExpiryInMs = enqueuedAts.minOf { it + BROWSER_PENDING_TTL_MS } - now
        // Já vencida (ex.: voltou de oculto após o TTL): poda já, sem
        // esperar outro ciclo.
        if (nextExpiryInMs > 0L) delay(nextExpiryInMs)
        pruneExpiredPendings()
    }

    // Um único voltar, previsível: diálogo -> sheet -> edição -> página ->
    // página inicial interna -> Home do app (guias preservadas).
    BackHandler(enabled = visible) { handleBack() }

    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(
                WindowInsets.ime.exclude(WindowInsets.navigationBars)
            )
    ) {
        if (!showHome) {
            // Barra única em pill: endereço ocupa quase toda a largura.
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceVariant,
                // Anel de foco visível: sem ele, quem usa teclado/
                // TalkBack não vê onde está o foco na pill.
                border = if (isAddressFocused) {
                    BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .height(56.dp)
            ) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val secure = currentUrl.startsWith("https://", ignoreCase = true)
                    // Cadeado decorativo: o estado da conexão vai no
                    // rótulo do campo (um nó só, sem fragmentar a pill).
                    val addressLabel = when {
                        activeTab.incognito && secure -> stringResource(
                            R.string
                                .browser_incognito_address_secure_label
                        )
                        activeTab.incognito && hasPage -> stringResource(
                            R.string
                                .browser_incognito_address_not_secure_label
                        )
                        activeTab.incognito -> stringResource(
                            R.string.browser_incognito_address_label
                        )
                        !hasPage -> addressFieldLabel
                        secure -> stringResource(
                            R.string.browser_address_secure_label
                        )
                        else -> stringResource(
                            R.string.browser_address_not_secure_label
                        )
                    }
                    Icon(
                        imageVector = when {
                            // Indicador anônimo sempre visível na barra,
                            // não só cor: ícone próprio + rótulo acima.
                            activeTab.incognito ->
                                Icons.Filled.VisibilityOff
                            secure -> Icons.Filled.Lock
                            hasPage -> Icons.Filled.LockOpen
                            else -> Icons.Filled.Language
                        },
                        contentDescription = null,
                        tint = if (activeTab.incognito) {
                            MaterialTheme.colorScheme.secondary
                        } else if (secure) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(start = 10.dp).size(20.dp)
                    )
                    BasicTextField(
                        value = addressField,
                        onValueChange = { addressField = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go
                        ),
                        keyboardActions = KeyboardActions(
                            onGo = { navigateTo(addressField.text) }
                        ),
                        decorationBox = { inner ->
                            Box(
                                Modifier.fillMaxSize(),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (addressField.text.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.browser_address_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                inner()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            // Alvo de toque de verdade: o campo ocupa a
                            // altura inteira da pill (antes ~20dp, só a
                            // linha do texto recebia o toque).
                            .fillMaxHeight()
                            .padding(horizontal = 10.dp)
                            .semantics {
                                contentDescription = addressLabel
                            }
                            .onFocusChanged { state ->
                                val gained = state.isFocused && !isAddressFocused
                                isAddressFocused = state.isFocused
                                if (gained) {
                                    // Focar mostra a URL completa, já selecionada.
                                    val full = if (hasPage) currentUrl else addressField.text
                                    addressField = TextFieldValue(
                                        full, TextRange(0, full.length)
                                    )
                                    clipboardText = clipboardTextOrNull()
                                        ?.takeIf { it != full }
                                } else if (!state.isFocused) {
                                    syncAddressDisplay()
                                }
                            }
                    )
                    if (hasPage && !isAddressFocused) {
                        IconButton(
                            modifier = Modifier.size(48.dp),
                            onClick = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, currentUrl)
                                    if (activeTab.title.isNotBlank()) {
                                        putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                                    }
                                }
                                try {
                                    context.startActivity(
                                        Intent.createChooser(
                                            share,
                                            activeTab.title.ifBlank { currentUrl }
                                        )
                                    )
                                } catch (_: Exception) {
                                    showMessage(externalFailedMsg)
                                }
                            }
                        ) {
                            Icon(
                                Icons.Filled.Share,
                                contentDescription = stringResource(
                                    R.string.browser_share_link
                                )
                            )
                        }
                    }
                    when {
                        isAddressFocused && addressField.text.isNotEmpty() -> IconButton(
                            onClick = { addressField = TextFieldValue("") },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.browser_clear_address)
                            )
                        }
                        isAddressFocused && clipboardText != null -> IconButton(
                            modifier = Modifier.size(48.dp),
                            onClick = {
                                val text = clipboardText.orEmpty()
                                addressField = TextFieldValue(
                                    text, TextRange(text.length)
                                )
                            }
                        ) {
                            Icon(
                                Icons.Filled.ContentPaste,
                                contentDescription = stringResource(R.string.browser_paste_address)
                            )
                        }
                        isLoading -> IconButton(
                            onClick = { webViewHolder.webView?.stopLoading() },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.browser_stop)
                            )
                        }
                        hasPage -> IconButton(
                            modifier = Modifier.size(48.dp),
                            onClick = {
                                updateActive { it.copy(error = null, errorKind = null) }
                                reloadActivePage()
                            }
                        ) {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.browser_reload)
                            )
                        }
                    }
                }
            }
            // Progresso fino integrado, sem empurrar o conteúdo.
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (isLoading) {
                    LinearProgressIndicator(
                        progress = { progressState.intValue / 100f },
                        color = MaterialTheme.colorScheme.primary,
                        // surfaceVariant sobre o fundo dava ~1,2:1; o
                        // trilho precisa ser visível (>= 3:1).
                        trackColor = MaterialTheme.colorScheme
                            .onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        val browserBg = MaterialTheme.colorScheme.background
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .background(browserBg)
        ) {
            if (activeTab.rendererGone) {
                BrowserErrorOverlay(
                    message = rendererGoneMsg,
                    onRetry = {
                        progressState.intValue = 0
                        updateActive {
                            it.copy(
                                rendererGone = false, error = null, errorKind = null,
                                canGoBack = false, canGoForward = false,
                                webViewCreated = true,
                                generation = it.generation + 1
                            )
                        }
                    },
                )
            } else if (activeTab.webViewCreated) {
                val tabId = activeTab.id
                key(tabId, activeTab.generation) {
                    AndroidView(
                        factory = { ctx ->
                            val holder = holderFor(tabId)
                            val existing = holder.webView
                            if (existing != null) {
                                // Guia já viva: reanexa a mesma WebView
                                // (histórico/scroll preservados).
                                (existing.parent as? ViewGroup)?.removeView(existing)
                                existing.setBackgroundColor(browserBg.toArgb())
                                holder.lastUsedAtMs = SystemClock.elapsedRealtime()
                                // Resume só com página exibida (sem home
                                // interna cobrindo e navegador visível).
                                if (liveState.snapshot().isPageVisible(tabId)) {
                                    resumeTab(tabId)
                                } else {
                                    try { existing.onPause() } catch (_: Exception) { }
                                }
                                existing
                            } else {
                                // Geração nova ANTES dos callbacks: eles
                                // capturam o token e morrem com esta
                                // WebView, mesmo se o holder reabrir depois.
                                // O startUrl só casa com semente de decisão
                                // propagada (popup confirmado): guia comum/
                                // restaurada nasce sem pageUrl/pageHost até
                                // o onPageStarted, como sempre.
                                val startUrl = tabById(tabId)?.url
                                    ?.takeIf { isHttpUrl(it) } ?: "about:blank"
                                val generation = holder.beginGeneration(startUrl)
                                holder.resetNavChain(
                                    if (isHttpUrl(startUrl)) startUrl else ""
                                )
                                createBrowserWebView(
                                    backgroundColor = browserBg.toArgb(),
                                    ctx = ctx,
                                    holder = holder,
                                    generation = generation,
                                    desktopMode = tabById(tabId)?.desktopMode
                                        ?: settings.browserDesktopMode,
                                    incognito = tabById(tabId)
                                        ?.incognito == true,
                                    startUrl = startUrl,
                                    // Oculta/restaurada: nasce pausada
                                    // sem rede; load no resume exibido.
                                    loadImmediately = liveState.snapshot()
                                        .isPageVisible(tabId) && !showTabs,
                                    popupLimiter = popupLimiter,
                                    callbacks = BrowserWebViewCallbacks(
                                        onNavigation = { uri, mainFrame, gesture, redirect, method ->
                                            handleNavigation(
                                                tabId, holder, generation, uri,
                                                mainFrame, gesture, redirect,
                                                method
                                            )
                                        },
                                        onPopupUrl = { url, gesture ->
                                            handlePopupUrl(tabId, holder, generation, url, gesture)
                                        },
                                        onPageStarted = { view, url ->
                                            if (url == "about:blank") {
                                                holder.pageUrl = ""
                                                holder.progress = 100
                                                holder.finishedOkUrl = ""
                                                holder.mainFrameErrorInLoad = false
                                                updateTab(tabId) {
                                                    it.copy(
                                                        showHome = true,
                                                        homeReturnsToPage = false,
                                                        url = ""
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) {
                                                    progressState.intValue = 100
                                                }
                                            } else if (url.isNotBlank()) {
                                                val tabBefore = tabById(tabId)
                                                val changed = url != tabBefore?.url
                                                // Home interna só sai em
                                                // navegação do usuário:
                                                // redirect/JS de fundo
                                                // troca a página atrás
                                                // dela, sem derrubá-la.
                                                val nextShowHome =
                                                    showHomeAfterPageStarted(
                                                        currentShowHome =
                                                            tabBefore?.showHome == true,
                                                        isHttpUrl = isHttpUrl(url),
                                                        lastUserNavAtMs =
                                                            tabBefore?.lastUserNavAtMs ?: 0L,
                                                        nowMs =
                                                            SystemClock.elapsedRealtime()
                                                    )
                                                if (url in holder.navChainSnapshot()) {
                                                    holder.noteNavUrl(url)
                                                } else {
                                                    holder.resetNavChain(url)
                                                }
                                                holder.pageUrl = url
                                                holder.pendingTitle = null
                                                holder.pendingVisitedUrl = null
                                                holder.pendingVisitedClearsError = false
                                                // Progresso da página anterior
                                                // não vale pra esta: histórico
                                                // ao exibir exige finish real.
                                                holder.progress = 0
                                                holder.finishedOkUrl = ""
                                                holder.mainFrameErrorInLoad = false
                                                holder.lastDomScanUrl = ""
                                                if (changed) {
                                                    resetSniffState(tabId, holder)
                                                }
                                                updateTab(tabId) {
                                                    it.copy(
                                                        url = url,
                                                        title = if (changed) "" else it.title,
                                                        showHome = nextShowHome,
                                                        homeReturnsToPage =
                                                            if (nextShowHome) {
                                                                it.homeReturnsToPage ||
                                                                    isHttpUrl(url)
                                                            } else {
                                                                false
                                                            },
                                                        error = null, errorKind = null,
                                                        canGoBack = view?.canGoBack() == true,
                                                        canGoForward =
                                                            view?.canGoForward() == true
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) syncAddressDisplay()
                                            }
                                        },
                                        onPageFinished = { view, url ->
                                            if (isHttpUrl(url)) {
                                                holder.titleThrottle.reset(
                                                    SystemClock.elapsedRealtime()
                                                )
                                                holder.pendingTitle = null
                                                holder.visitedUrlThrottle.reset(
                                                    SystemClock.elapsedRealtime()
                                                )
                                                holder.pendingVisitedUrl = null
                                                holder.pendingVisitedClearsError = false
                                                val title = view?.title?.trim().orEmpty()
                                                    .ifBlank {
                                                        tabById(tabId)?.title.orEmpty()
                                                    }
                                                holder.pageUrl = url
                                                holder.progress = 100
                                                holder.finishedOkUrl =
                                                    if (!holder.mainFrameErrorInLoad) {
                                                        url
                                                    } else {
                                                        ""
                                                    }
                                                updateTab(tabId) {
                                                    it.copy(
                                                        url = url,
                                                        title = sanitizeBrowserTitle(
                                                            title.ifBlank {
                                                                sanitizeBrowserHistoryUrl(url)
                                                            }
                                                        ),
                                                        canGoBack = view?.canGoBack() == true,
                                                        canGoForward =
                                                            view?.canGoForward() == true
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) {
                                                    progressState.intValue = 100
                                                    syncAddressDisplay()
                                                }
                                                // Histórico/scan só de página
                                                // exibida e sem erro: redirect
                                                // de fundo, página de erro e
                                                // guia oculta não gravam.
                                                val displayed =
                                                    browserStoragePolicy(
                                                        tabById(tabId)
                                                            ?.incognito == true
                                                    ).recordHistory &&
                                                    shouldRecordBrowserHistory(
                                                        browserVisible =
                                                            liveState.snapshot().visible,
                                                        isActiveTab =
                                                            tabId == liveState.snapshot().activeId,
                                                        showInternalHome =
                                                            tabById(tabId)?.showHome == true,
                                                        hasPage = true,
                                                        hasMainFrameError =
                                                            holder.mainFrameErrorInLoad
                                                    )
                                                if (displayed) {
                                                    holder.historyRecordedUrl = url
                                                    vm.recordBrowserHistory(
                                                        url, title.ifBlank { url }
                                                    )
                                                    scanDom(tabId, view, knownHolder = holder, generation = generation)
                                                    captureThumbnail(tabId)
                                                }
                                            }
                                        },
                                        onVisitedHistory = { view, url, isReload ->
                                            if (isHttpUrl(url)) {
                                                val previousUrl = holder.pageUrl
                                                val documentChanged =
                                                    previousUrl.isNotBlank() &&
                                                        (!isSameBrowserDocument(
                                                            previousUrl, url
                                                        ) ||
                                                            isBrowserRouteFragmentChange(
                                                                previousUrl, url
                                                            ))
                                                // pageUrl imediato (decisão de
                                                // segurança usa o atual); só a
                                                // UI/persistência tem freio.
                                                holder.pageUrl = url
                                                if (documentChanged || isReload) {
                                                    // SPA trocou de documento
                                                    // ou reload: links/vídeos
                                                    // da página anterior não
                                                    // valem pra esta (antes
                                                    // misturavam e o scan novo
                                                    // era barrado pelo dedupe).
                                                    resetSniffState(tabId, holder)
                                                }
                                                fun applyVisited(
                                                    visitedUrl: String,
                                                    clearsError: Boolean
                                                ) {
                                                    updateTab(tabId) {
                                                        it.copy(
                                                            url = visitedUrl,
                                                            error = if (clearsError) {
                                                                null
                                                            } else {
                                                                it.error
                                                            },
                                                            errorKind = if (clearsError) {
                                                                null
                                                            } else {
                                                                it.errorKind
                                                            },
                                                            canGoBack = holder.webView
                                                                ?.canGoBack() == true,
                                                            canGoForward = holder.webView
                                                                ?.canGoForward() == true
                                                        )
                                                    }
                                                    if (tabId == liveState.snapshot().activeId) syncAddressDisplay()
                                                }
                                                // Spam de pushState não
                                                // recompõe nem regrava as
                                                // guias a cada chamada; o
                                                // valor final aplica no flush.
                                                when (val action = holder
                                                    .visitedUrlThrottle
                                                    .offer(SystemClock.elapsedRealtime())
                                                ) {
                                                    BrowserThrottleAction.ApplyNow -> {
                                                        holder.pendingVisitedUrl = null
                                                        holder.pendingVisitedClearsError = false
                                                        applyVisited(url, documentChanged)
                                                    }
                                                    is BrowserThrottleAction.ScheduleFlush -> {
                                                        holder.pendingVisitedUrl = url
                                                        holder.pendingVisitedClearsError =
                                                            documentChanged
                                                        mainHandler.postDelayed({
                                                            // Flush do token é
                                                            // INCONDICIONAL:
                                                            // geração morta
                                                            // descarta valor
                                                            // velho (pageStarted
                                                            // já limpou o
                                                            // pendente dela),
                                                            // nunca deixa
                                                            // flushScheduled
                                                            // órfão. Pendente
                                                            // presente é o
                                                            // valor final do
                                                            // holder (pode ser
                                                            // da geração nova
                                                            // via
                                                            // AlreadyScheduled)
                                                            // e aplica se a
                                                            // guia vive.
                                                            val flushed = holder
                                                                .visitedUrlThrottle
                                                                .flush(
                                                                    SystemClock
                                                                        .elapsedRealtime(),
                                                                    action.token
                                                                )
                                                            if (flushed) {
                                                                val pending =
                                                                    holder.pendingVisitedUrl
                                                                val clears =
                                                                    holder.pendingVisitedClearsError
                                                                holder.pendingVisitedUrl = null
                                                                holder.pendingVisitedClearsError =
                                                                    false
                                                                if (pending != null &&
                                                                    isTabAlive(tabId)
                                                                ) {
                                                                    applyVisited(
                                                                        pending,
                                                                        clears
                                                                    )
                                                                }
                                                            }
                                                        }, action.delayMs)
                                                    }
                                                    BrowserThrottleAction.AlreadyScheduled -> {
                                                        holder.pendingVisitedUrl = url
                                                        holder.pendingVisitedClearsError =
                                                            holder.pendingVisitedClearsError ||
                                                                documentChanged
                                                    }
                                                }
                                                if (!isReload &&
                                                    holder.progress >= 100
                                                ) {
                                                    scanDom(tabId, view, knownHolder = holder, generation = generation)
                                                }
                                            }
                                        },
                                        onProgress = { progress ->
                                            holder.progress = progress
                                            if (tabId == liveState.snapshot().activeId) {
                                                progressState.intValue = progress
                                            }
                                        },
                                        onTitle = { title ->
                                            if (title.isNotBlank()) {
                                                val safeTitle =
                                                    sanitizeBrowserTitle(title)
                                                // Spam de document.title:
                                                // freio com flush do valor
                                                // final (nunca se perde).
                                                if (safeTitle ==
                                                    tabById(tabId)?.title
                                                ) {
                                                    holder.pendingTitle = null
                                                } else when (val action = holder
                                                    .titleThrottle
                                                    .offer(SystemClock.elapsedRealtime())
                                                ) {
                                                    BrowserThrottleAction.ApplyNow -> {
                                                        holder.pendingTitle = null
                                                        updateTab(tabId) {
                                                            it.copy(title = safeTitle)
                                                        }
                                                    }
                                                    is BrowserThrottleAction.ScheduleFlush -> {
                                                        holder.pendingTitle = safeTitle
                                                        mainHandler.postDelayed({
                                                            // Idem URL: flush
                                                            // do token sempre,
                                                            // mesmo com
                                                            // geração morta —
                                                            // órfão aqui fazia
                                                            // todo título
                                                            // seguinte virar
                                                            // AlreadyScheduled
                                                            // sem flush.
                                                            val flushed = holder
                                                                .titleThrottle
                                                                .flush(
                                                                    SystemClock
                                                                        .elapsedRealtime(),
                                                                    action.token
                                                                )
                                                            if (flushed) {
                                                                val pending =
                                                                    holder.pendingTitle
                                                                holder.pendingTitle = null
                                                                if (pending != null &&
                                                                    isTabAlive(tabId)
                                                                ) {
                                                                    updateTab(tabId) {
                                                                        it.copy(
                                                                            title = pending
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }, action.delayMs)
                                                    }
                                                    BrowserThrottleAction.AlreadyScheduled ->
                                                        holder.pendingTitle = safeTitle
                                                }
                                            }
                                        },
                                        onSslError = {
                                            holder.progress = 100
                                            holder.finishedOkUrl = ""
                                            holder.mainFrameErrorInLoad = true
                                            updateTab(tabId) {
                                                it.copy(
                                                    error = sslErrorMsg,
                                                    errorKind =
                                                        BrowserPageErrorKind.SSL
                                                )
                                            }
                                            if (tabId == liveState.snapshot().activeId) {
                                                progressState.intValue = 100
                                            }
                                        },
                                        onMainFrameError = {
                                            holder.progress = 100
                                            holder.finishedOkUrl = ""
                                            holder.mainFrameErrorInLoad = true
                                            updateTab(tabId) {
                                                it.copy(
                                                    error = loadErrorMsg,
                                                    errorKind =
                                                        BrowserPageErrorKind.LOAD
                                                )
                                            }
                                            if (tabId == liveState.snapshot().activeId) {
                                                progressState.intValue = 100
                                            }
                                        },
                                        onMainFrameHttpError = {
                                            holder.finishedOkUrl = ""
                                            holder.mainFrameErrorInLoad = true
                                            updateTab(tabId) {
                                                it.copy(
                                                    error = httpErrorMsg,
                                                    errorKind =
                                                        BrowserPageErrorKind.HTTP
                                                )
                                            }
                                        },
                                        onSniffCandidate = { url, pageUrl ->
                                            // Portão único do sniff: mesma
                                            // decisão do sub-recurso +
                                            // popunder, qualquer que seja a
                                            // fonte (intercept/DOM/erro).
                                            val excluded =
                                                shouldExcludeSniffCandidate(
                                                    url, pageUrl,
                                                    AdBlockFilterStore.snapshot()
                                                )
                                            // Fundo: holder direto + set
                                            // sincronizado; mapa só na main.
                                            if (!excluded &&
                                                holder.isCurrent(generation) &&
                                                addBoundedSeen(holder.sniffSeen, url)
                                            ) {
                                                mainHandler.post {
                                                    if (holder.isCurrent(generation) &&
                                                        isTabAlive(tabId) &&
                                                        pageUrl == holder.pageUrl
                                                    ) {
                                                        sniffedByTab[tabId] =
                                                            addSniffCandidate(
                                                                sniffedByTab[tabId]
                                                                    ?: emptyList(),
                                                                url, pageUrl
                                                            )
                                                    }
                                                }
                                            }
                                        },
                                        onMediaCandidate = { url, pageUrl, mime, size ->
                                            offerMediaCandidate(
                                                tabId, holder, generation,
                                                url, pageUrl, mime, size
                                            )
                                        },
                                        onBlockedRequest = { countBlocked() },
                                        // Holder direto da factory: fundo
                                        // lê snapshot atômico, sem mapa.
                                        pageSnapshotProvider = {
                                            holder.pageSnapshot()
                                        },
                                        onDownload = { url, ua, disposition, mime, length, fromPopup, gesture ->
                                            onDownloadRequested(
                                                tabId, holder, generation, url, ua,
                                                disposition, mime, length,
                                                fromPopup, gesture
                                            )
                                        },
                                        onRendererGone = { dead ->
                                            mainHandler.post {
                                                // Só a WebView dona atual do
                                                // holder pode derrubar a guia:
                                                // post de geração antiga não
                                                // toca a geração nova.
                                                if (holder.webView !== dead ||
                                                    !isTabAlive(tabId)
                                                ) {
                                                    destroyBrowserWebView(dead)
                                                    return@post
                                                }
                                                holder.progress = 0
                                                holder.finishedOkUrl = ""
                                                holder.mainFrameErrorInLoad = false
                                                updateTab(tabId) {
                                                    it.copy(
                                                        rendererGone = true, error = null, errorKind = null,
                                                        canGoBack = false,
                                                        canGoForward = false
                                                    )
                                                }
                                                if (tabId == liveState.snapshot().activeId) {
                                                    progressState.intValue = 100
                                                }
                                                holder.webView = null
                                                // Morta até a factory da nova
                                                // geração reabrir o holder.
                                                holder.markClosed()
                                                holder.deferredStartUrl = null
                                                destroyBrowserWebView(dead)
                                            }
                                        },
                                onFileChooser = { callback, params ->
                                    if (!holder.isCurrent(generation) ||
                                        !liveState.snapshot().isPageVisible(tabId) ||
                                        !isTabAlive(tabId) ||
                                        fileChooserHolder.callback != null
                                    ) {
                                        // Guia oculta/inativa/morta não abre
                                        // seletor sobre outra tela; segundo
                                        // pedido com um já em andamento é
                                        // recusado sem derrubar o primeiro
                                        // (antes substituía o callback e o
                                        // resultado ia pra página errada).
                                        if (fileChooserHolder.callback != null &&
                                            liveState.snapshot().isPageVisible(tabId)
                                        ) {
                                            showMessage(fileChooserBusyMsg)
                                        }
                                        try {
                                            callback.onReceiveValue(null)
                                        } catch (_: Exception) {
                                        }
                                        true
                                    } else {
                                    fileChooserHolder.callback = callback
                                    fileChooserHolder.tabId = tabId
                                    val spec = parseBrowserFileChooserSpec(
                                        rawAcceptTypes =
                                            params?.acceptTypes?.toList(),
                                        mode = params?.mode ?: 0,
                                        captureEnabled =
                                            params?.isCaptureEnabled == true
                                    )
                                    // Origem visível antes do seletor: o
                                    // FileChooserParams não diz se o pedido
                                    // veio de iframe cross-origin, então a
                                    // confirmação nomeia a página e declara
                                    // esse limite — arquivo não sai calado.
                                    pendingFileChooser = PendingFileChooser(
                                        tabId = tabId,
                                        originHost = hostFromUrl(
                                            holder.pageUrl
                                        ) ?: holder.pageUrl,
                                        mimeTypes =
                                            spec.mimeTypes.toTypedArray(),
                                        multiple = spec.multiple,
                                        enqueuedAtMs =
                                            SystemClock.elapsedRealtime(),
                                        save = spec.save,
                                        captureKind = spec.captureKind,
                                        filenameHint =
                                            sanitizeChooserFilenameHint(
                                                try {
                                                    params?.filenameHint
                                                } catch (_: Exception) {
                                                    null
                                                }
                                            )
                                    )
                                    true
                                    }
                                },
                                onPermissionDenied = { kinds, originHost ->
                                    if (holder.isCurrent(generation) &&
                                        isTabAlive(tabId)
                                    ) {
                                        val what = kinds.joinToString(", ") {
                                            permissionKindLabels[it].orEmpty()
                                        }
                                        val deniedFmt = when (
                                            browserPermissionDeniedVariant(kinds)
                                        ) {
                                            BrowserPermissionDeniedVariant
                                                .CAMERA_MICROPHONE ->
                                                permissionDeniedFmt
                                            BrowserPermissionDeniedVariant
                                                .OTHER_RESOURCE ->
                                                permissionDeniedOtherFmt
                                            BrowserPermissionDeniedVariant
                                                .MIXED ->
                                                permissionDeniedMixedFmt
                                        }
                                        noticePermissionDenied(
                                            holder,
                                            deniedFmt.format(
                                                originHost.ifBlank {
                                                    hostFromUrl(holder.pageUrl)
                                                        .orEmpty()
                                                },
                                                what
                                            )
                                        )
                                    }
                                },
                                onGeolocationDenied = { originHost ->
                                    if (holder.isCurrent(generation) &&
                                        isTabAlive(tabId)
                                    ) {
                                        noticePermissionDenied(
                                            holder,
                                            geolocationDeniedFmt.format(
                                                originHost.ifBlank {
                                                    hostFromUrl(holder.pageUrl)
                                                        .orEmpty()
                                                }
                                            )
                                        )
                                    }
                                },
                                onShowFullscreen = { view, callback ->
                                    if (holder.isCurrent(generation) &&
                                        isTabAlive(tabId) &&
                                        liveState.snapshot()
                                            .isPageVisible(tabId)
                                    ) {
                                        // Um fullscreen por vez: o
                                        // anterior sai antes.
                                        exitFullscreen()
                                        fullscreen = BrowserFullscreen(
                                            tabId, view, callback
                                        )
                                    } else {
                                        try {
                                            callback.onCustomViewHidden()
                                        } catch (_: Exception) {
                                        }
                                    }
                                },
                                onHideFullscreen = {
                                    if (fullscreen?.tabId == tabId) {
                                        val current = fullscreen
                                        fullscreen = null
                                        (current?.view?.parent as? ViewGroup)
                                            ?.removeView(current.view)
                                    }
                                },
                                onHttpAuth = { host, realm, savedUsername, handler ->
                                    if (!holder.isCurrent(generation) ||
                                        !isTabAlive(tabId)
                                    ) {
                                        try {
                                            handler.cancel()
                                        } catch (_: Exception) {
                                        }
                                    } else {
                                        // Um desafio por vez: o novo
                                        // cancela o anterior limpo.
                                        cancelPendingHttpAuth()
                                        pendingHttpAuth = PendingHttpAuth(
                                            tabId = tabId,
                                            host = host,
                                            realm = sanitizeHttpAuthRealm(realm),
                                            savedUsername = savedUsername,
                                            handler = handler,
                                            insecure = httpAuthInsecure(
                                                holder.pageUrl, host
                                            )
                                        )
                                    }
                                },
                                onLongPress = { target ->
                                    if (holder.isCurrent(generation) &&
                                        isTabAlive(tabId) &&
                                        liveState.snapshot()
                                            .isPageVisible(tabId)
                                    ) {
                                        pendingContextMenu =
                                            PendingContextMenu(tabId, target)
                                    }
                                }
                                    )
                                )
                            }
                        },
                        update = { view -> view.setBackgroundColor(browserBg.toArgb()) },
                        onRelease = { view ->
                            // Troca de guia/ocultar: desanexa e pausa, sem
                            // destruir (a guia continua viva no holder).
                            (view.parent as? ViewGroup)?.removeView(view)
                            try { view.onPause() } catch (_: Exception) { }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            if (showHome && !activeTab.rendererGone) {
                BrowserHome(
                    history = visibleHistory,
                    onNavigate = { navigateTo(it) },
                    onClearHistory = { showClearDataConfirm = true },
                    favorites = favorites,
                    incognito = activeTab.incognito,
                    tabId = activeTab.id,
                    onManageFavorites = { showFavorites = true }
                )
            }

            // Sugestões (histórico + atalhos) sob a barra, sem empurrar a página.
            if (isAddressFocused && !showHome) {
                val query = if (addressField.text == currentUrl) "" else addressField.text
                val suggestions = browserSuggestions(
                    visibleHistory,
                    favorites.map { it.name to it.url } +
                        shortcuts.map { it.label to it.url },
                    query
                )
                if (suggestions.isNotEmpty()) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Column(
                            Modifier
                                .heightIn(
                                    max = (LocalConfiguration.current
                                        .screenHeightDp * 0.45f).dp
                                )
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 4.dp)
                        ) {
                            suggestions.forEach { suggestion ->
                                SuggestionRow(
                                    title = suggestion.title,
                                    url = suggestion.url,
                                    isShortcut = suggestion.isShortcut
                                ) { navigateTo(suggestion.url) }
                            }
                        }
                    }
                }
            }

            val error = activeTab.error
            val errorKind = activeTab.errorKind
            if (error != null && !showHome && !activeTab.rendererGone) {
                if (errorKind != null && browserErrorDismissible(errorKind)) {
                    // HTTP: a página renderizou atrás — banner no topo,
                    // nunca overlay cobrindo o corpo do 404/500.
                    BrowserHttpErrorBanner(
                        message = error,
                        onRetry = {
                            updateActive {
                                it.copy(error = null, errorKind = null)
                            }
                            if (hasPage) reloadActivePage()
                        },
                        onDismiss = {
                            updateActive {
                                it.copy(error = null, errorKind = null)
                            }
                        }
                    )
                } else {
                    // Carga/SSL: sem página válida atrás e SEM "ver mesmo
                    // assim" (em SSL isso seria bypass de certificado).
                    BrowserErrorOverlay(
                        message = error,
                        onRetry = {
                            updateActive {
                                it.copy(error = null, errorKind = null)
                            }
                            if (hasPage) reloadActivePage()
                        },
                        )
                }
            }

            // Badge de vídeos estilo 1DM: só aparece quando há vídeo na
            // página; nunca baixa sozinho.
            if (detectedVideos.isNotEmpty() && !showHome) {
                val videosBadgeDescription = pluralStringResource(
                    R.plurals.browser_videos_badge_description,
                    detectedVideos.size, detectedVideos.size
                )
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 16.dp)
                        // Alvo de toque mínimo de 48dp (acessibilidade).
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.extraLarge)
                        .semantics(mergeDescendants = true) {
                            contentDescription = videosBadgeDescription
                        }
                        .clickable(role = Role.Button) { openVideos() }
                ) {
                    Row(
                        Modifier
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Filled.Movie,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = pluralStringResource(
                                R.plurals.browser_videos_count,
                                detectedVideos.size, detectedVideos.size
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        // Barra inferior flutuante, mesma anatomia dos cartões do app
        // (SectionCard): surfaceContainerHigh, borda outlineVariant
        // 1dp, raio large e sombra — em vez da faixa chapada colada
        // no fundo. Margem lateral de 8dp (não 12/16) é o que mantém
        // os 6 itens com >= 48dp em tela de 320dp: 320-16-2-8=294,
        // 49dp por item. Downloads (Home do app, guias preservadas)
        // é o destino principal e vai enfatizado; voltar/avançar da
        // guia, nova guia, guias com contador e menu completam.
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                1.dp, MaterialTheme.colorScheme.outlineVariant
            ),
            shadowElevation = 6.dp,
            modifier = Modifier.padding(
                start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp
            )
        ) {
            Row(
                Modifier.fillMaxWidth()
                    // Altura da linha = item mais alto (rótulo em 2
                    // linhas com fonte grande); todos esticam igual e
                    // os ícones ficam alinhados no topo.
                    .height(IntrinsicSize.Max)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BottomNavItem(
                    icon = Icons.Filled.Download,
                    label = stringResource(R.string.browser_app_home),
                    enabled = true,
                    emphasized = true,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { exitToAppHome() }
                )
                BottomNavItem(
                    icon = Icons.Filled.ArrowBack,
                    label = stringResource(R.string.browser_back),
                    enabled = true,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { handleBack() }
                )
                BottomNavItem(
                    icon = Icons.Filled.ArrowForward,
                    label = stringResource(R.string.browser_forward),
                    enabled = (showHome && activeTab.homeReturnsToPage && hasPage) ||
                        activeTab.canGoForward,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = {
                        if (showHome && activeTab.homeReturnsToPage && hasPage) {
                            updateActive {
                                it.copy(
                                    showHome = false, homeReturnsToPage = false,
                                    webViewCreated = true
                                )
                            }
                            resumeTab(activeTab.id)
                        } else {
                            webViewHolder.webView?.goForward()
                        }
                    }
                )
                BottomNavItem(
                    icon = Icons.Filled.Add,
                    label = stringResource(R.string.browser_new_tab),
                    enabled = true,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { newTab() }
                )
                // Pendência em guia de FUNDO: ponto de alerta nas Guias
                // (na grade, cada guia mostra seu contador). Sem isso a
                // pendência esperava invisível até o usuário trocar de guia.
                val backgroundPendingCount = pendingCountsByTab()
                    .filterKeys { it != activeTab.id }.values.sum()
                BottomNavItem(
                    icon = Icons.Filled.Tab,
                    label = stringResource(R.string.browser_tabs),
                    accessibilityLabel = if (backgroundPendingCount > 0) {
                        pluralStringResource(
                            R.plurals.browser_tabs_pending_description,
                            backgroundPendingCount, backgroundPendingCount
                        )
                    } else {
                        pluralStringResource(
                            R.plurals.browser_tabs_count_description,
                            tabsState.tabs.size, tabsState.tabs.size
                        )
                    },
                    enabled = true,
                    badgeCount = tabsState.tabs.size,
                    alertDot = backgroundPendingCount > 0,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = {
                        captureThumbnail(activeTab.id, force = true)
                        showTabs = true
                    }
                )
                BottomNavItem(
                    icon = Icons.Filled.MoreVert,
                    label = stringResource(R.string.browser_menu_short),
                    accessibilityLabel = stringResource(R.string.browser_menu),
                    enabled = true,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { showMenu = true }
                )
            }
        }
    }

    // UM pendente por vez: só o da frente (mais antigo da guia ativa)
    // aparece — diálogo de troca de site, app externo, confirmação de
    // download e folha nunca empilham. Os demais esperam na fila (com
    // badge na grade se forem de guia de fundo).
    // Folha aberta pelo usuário (links/vídeos/guias/histórico/menu)
    // também não empilha com pendente: ele espera a folha fechar.
    val frontKind = if (visible && !showLinks && !showVideos && !showTabs &&
        !showHistory && !showMenu && !showFavorites && !showClearDataConfirm
    ) {
        frontPendingKind()
    } else {
        null
    }

    // Aviso adiado atrás de modal sai assim que nada modal está na
    // frente (folha fechou e nenhum pendente tomou o lugar dela).
    val messageOverlayOpen = !visible || showLinks || showVideos ||
        showTabs || showHistory || showMenu || showFavorites || showClearDataConfirm ||
        frontKind != null || isFileChooserFront() ||
        pendingHttpAuth != null || pendingContextMenu != null ||
        fullscreen != null
    LaunchedEffect(messageOverlayOpen, deferredMessages) {
        if (!messageOverlayOpen && deferredMessages.isNotEmpty()) {
            val toShow = deferredMessages
            deferredMessages = emptyList()
            toShow.forEach { (message, urgent) ->
                if (urgent) onFeedbackUrgent(message)
                else onFeedback(message)
            }
        }
    }

    // Troca de site sem clique claro (redirect tardio/popunder): confirma
    // com o host visível antes de sair da página atual. Fila por guia e só
    // com o navegador visível: oculto, espera — nunca sobre a Home do app.
    if (frontKind == BrowserPendingKind.CROSS_HOST) {
        pendingCrossHosts.firstOrNull { it.tabId == activeTab.id }?.let { pendingHost ->
        AlertDialog(
            onDismissRequest = {
                pendingCrossHosts = pendingCrossHosts - pendingHost
                countBlocked()
            },
            title = {
                Text(
                    stringResource(
                        if (pendingHost.isPopup) {
                            R.string.browser_popup_title
                        } else {
                            R.string.browser_cross_host_title
                        }
                    )
                )
            },
            text = {
                val summary = browserDestinationSummary(
                    pendingHost.url, pendingHost.sourceUrl
                )
                val warnings = destinationWarningsText(summary)
                val postNote = if (pendingHost.isPost) {
                    stringResource(R.string.browser_post_confirm_note)
                } else {
                    ""
                }
                Text(
                    listOf(
                        stringResource(
                            if (pendingHost.isPopup) {
                                R.string.browser_popup_message
                            } else {
                                R.string.browser_cross_host_message
                            },
                            summary.destination
                        ),
                        warnings,
                        postNote
                    ).filter { it.isNotBlank() }.joinToString("\n\n")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCrossHosts = pendingCrossHosts - pendingHost
                        if (!isTabAlive(pendingHost.tabId)) {
                            countBlocked()
                        } else if (pendingHost.openInNewTab) {
                            // Confirmação explícita do usuário propaga pra
                            // guia nova: attachment sem extensão nessa URL
                            // não pede segunda confirmação.
                            newTab(
                                pendingHost.url,
                                refuseAtLimit = true,
                                seedUserGesture = true,
                                incognito = incognitoForChildTab(
                                    tabById(pendingHost.tabId)
                                        ?.incognito == true
                                )
                            )
                        } else {
                            navigateTo(pendingHost.url, pendingHost.tabId)
                        }
                    }
                ) {
                    Text(stringResource(R.string.browser_external_open))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingCrossHosts = pendingCrossHosts - pendingHost
                        countBlocked()
                    }
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
        }
    }

    // App externo nunca abre sozinho: confirmação explícita do usuário,
    // na fila da guia dona e só com o navegador visível.
    if (frontKind == BrowserPendingKind.EXTERNAL) {
        pendingExternals.firstOrNull { it.tabId == activeTab.id }?.let { pendingExt ->
        val uri = pendingExt.uri
        AlertDialog(
            onDismissRequest = { pendingExternals = pendingExternals - pendingExt },
            title = { Text(stringResource(R.string.browser_external_title)) },
            text = {
                val summary = browserDestinationSummary(
                    uri.toString(), pendingExt.sourceUrl
                )
                val warnings = destinationWarningsText(summary)
                Text(
                    listOf(
                        stringResource(
                            R.string.browser_external_message,
                            summary.destination
                        ),
                        warnings
                    ).filter { it.isNotBlank() }.joinToString("\n\n")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingExternals = pendingExternals - pendingExt
                        val raw = uri.toString()
                        val intentTarget = parseBrowserIntentUrl(raw)
                        var opened = false
                        val innerBlocked = intentTarget?.innerScheme in
                            setOf(
                                "javascript", "file", "content",
                                "view-source", "filesystem"
                            )
                        try {
                            if (innerBlocked) {
                                throw IllegalStateException("blocked")
                            }
                            val launch = if (intentTarget != null) {
                                // intent:// parseado e SANITIZADO:
                                // componente/seletor explícitos fora —
                                // página web não escolhe Activity interna
                                // de outro app.
                                Intent.parseUri(raw, Intent.URI_INTENT_SCHEME)
                                    .apply {
                                        component = null
                                        selector = null
                                        // Grant de URI declarado pela
                                        // página não vale: quem concede
                                        // acesso a arquivo somos nós.
                                        // Flags declaradas pela página
                                        // fora por inteiro (grant, clear
                                        // task, etc.): só a abertura
                                        // comum, decidida aqui.
                                        flags = 0
                                        // Extras/categorias/type da
                                        // página não viajam invisíveis
                                        // pro app alvo.
                                        extras?.keySet()?.toList()
                                            ?.forEach { removeExtra(it) }
                                        categories?.toList()
                                            ?.forEach { removeCategory(it) }
                                        // setType() limpa o data (e
                                        // vice-versa): reaplica o data
                                        // com type nulo pra não apagar o
                                        // destino interno do intent.
                                        setDataAndType(data, null)
                                        addCategory(Intent.CATEGORY_BROWSABLE)
                                    }
                            } else {
                                Intent(Intent.ACTION_VIEW, uri)
                            }
                            context.startActivity(launch)
                            opened = true
                        } catch (_: Exception) {
                        }
                        if (!opened) {
                            // Sem app pro intent: fallback web declarado
                            // abre na guia; sem fallback, aviso honesto.
                            // Inner bloqueado não abre NEM a reserva,
                            // como o aviso declara.
                            val fallback = if (innerBlocked) {
                                null
                            } else {
                                intentTarget?.fallbackUrl
                            }
                            if (fallback != null &&
                                isTabAlive(pendingExt.tabId)
                            ) {
                                navigateTo(fallback, pendingExt.tabId)
                            } else {
                                showMessage(externalFailedMsg)
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.browser_external_open))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingExternals = pendingExternals - pendingExt }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
        }
    }

    if (visible && showLinks) {
        PageGrabberSheet(
            result = grabberResult,
            scanning = grabberScanning,
            sourceHost = grabberSourceHost,
            pasteBusy = grabberPasteBusy,
            pasteError = grabberPasteError,
            onDismiss = { dismissGrabber() },
            onPasteUrl = { grabFromPastedUrl(it) },
            onDownload = { chosen ->
                dismissGrabber()
                // Toque explícito em baixar: headers montados AGORA
                // na main (cookie só do host de cada arquivo, via
                // CookieManager) e lote pela fila existente, com
                // resumo honesto sucesso/falha no fim.
                val headersByUrl = chosen.associate { item ->
                    item.url to buildHeadersFor(
                        item.url,
                        referer = grabberPageUrl.ifBlank { currentUrl }
                    )
                }
                vm.addDownloadBatch(
                    context = context,
                    urls = chosen.map { it.url },
                    headersFor = { url ->
                        headersByUrl[url] ?: emptyMap()
                    },
                    pageUrl = grabberPageUrl
                ) { summary, _ ->
                    if (!summary.isNullOrBlank()) showMessage(summary)
                }
            }
        )
    }

    if (visible && showVideos) {
        VideosSheet(
            vm = vm,
            videos = detectedVideos,
            headersFor = { video ->
                buildHeadersFor(
                    video.url,
                    referer = video.pageUrl.ifBlank { currentUrl }
                )
            },
            onDismiss = { showVideos = false },
            onClear = {
                videosByTab.remove(activeTab.id)
                webViewHolder.videoSeen.clear()
                webViewHolder.videoEnrichSeen.clear()
            },
            onDownload = { video ->
                showVideos = false
                // Toque explícito em Baixar (vídeo detectado/prévia):
                // já confirmado, folha direto, sem confirmação extra.
                if (!enqueueDownload(
                        PendingBrowserDownload(
                            url = video.url,
                            fileName = deriveDownloadFileName(video.url, null),
                            userAgent = webViewHolder.webView
                                ?.settings?.userAgentString,
                            referer = video.pageUrl.ifBlank { currentUrl },
                            tabId = activeTab.id
                        )
                    )
                ) {
                    showMessage(pendingLimitMsg)
                }
            },
            onSegmentAdded = {
                showVideos = false
                showMessage(segmentAddedMsg)
            }
        )
    }

    if (visible && showTabs) {
        TabsGridSheet(
            tabs = tabsState.tabs,
            activeId = activeTab.id,
            thumbnails = thumbnails,
            pendingCounts = pendingCountsByTab(),
            onDismiss = { showTabs = false },
            onSelect = { selectTab(it) },
            onClose = { closeTab(it) },
            onNewTab = {
                // No limite, fecha a grade ANTES do aviso: Snackbar
                // atrás da folha expiraria escondido e toque repetido
                // enfileiraria cópias (dedupe no FluxApp cobre o resto).
                if (!newTab(notifyAtLimit = false, incognito = false)) {
                    showTabs = false
                    showMessage(tabsLimitMsg, urgent = true)
                }
            },
            onNewIncognitoTab = {
                if (!newTab(notifyAtLimit = false, incognito = true)) {
                    showTabs = false
                    showMessage(tabsLimitMsg, urgent = true)
                }
            }
        )
    }

    if (visible && showFavorites) {
        FavoritesSheet(
            favorites = favorites,
            onDismiss = { closeFavoritesSheet() },
            onOpen = { favorite, inNewTab ->
                closeFavoritesSheet()
                if (inNewTab) {
                    // Nova guia herda o modo atual: favorito aberto de
                    // guia anônima não vaza pra guia normal persistida.
                    // No teto de guias RECUSA com aviso: nunca
                    // sequestra a guia atual navegando nela.
                    newTab(
                        favorite.url,
                        refuseAtLimit = true,
                        incognito = incognitoForChildTab(
                            activeTab.incognito
                        )
                    )
                } else {
                    navigateTo(favorite.url)
                }
            },
            onAdd = { name, url -> vm.addBrowserFavorite(name, url) },
            onUpdate = { originalUrl, name, url ->
                vm.updateBrowserFavorite(originalUrl, name, url)
            },
            onRemove = { favorite ->
                vm.removeBrowserFavorite(favorite.url)?.let { removed ->
                    offerFavoriteUndo(removed)
                }
            },
            pendingUndo = pendingFavoriteUndo,
            undoNotice = favoriteUndoNotice,
            onUndo = { performFavoriteUndo() }
        )
    }

    if (visible && showHistory) {
        HistorySheet(
            // Anônima não mostra o histórico das guias normais.
            entries = visibleHistory,
            onDismiss = { showHistory = false },
            // Confirmação por cima da folha; cancelar volta pra ela.
            onClear = { showClearDataConfirm = true },
            onOpen = { entry ->
                showHistory = false
                navigateTo(entry.url)
            },
            incognito = activeTab.incognito
        )
    }

    if (visible && showMenu) {
        MenuSheet(
            blockedCount = blockedCounter.get(),
            pageTitle = activeTab.title,
            pageHost = if (hasPage) formatAddressForDisplay(currentUrl) else "",
            canUsePage = hasPage && !showHome,
            desktopMode = activeTab.desktopMode,
            isFavorite = hasPage && isFavoriteUrl(favorites, currentUrl),
            favoriteCount = favorites.size,
            incognito = activeTab.incognito,
            onDismiss = { showMenu = false },
            onDownloadCurrent = {
                showMenu = false
                downloadCurrentUrl()
            },
            onCopyLink = {
                showMenu = false
                copyToClipboard(currentUrl)
                showMessage(linkCopiedMsg)
            },
            onShareLink = {
                showMenu = false
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, currentUrl)
                    if (activeTab.title.isNotBlank()) {
                        putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                    }
                }
                try {
                    context.startActivity(
                        Intent.createChooser(share, activeTab.title.ifBlank { currentUrl })
                    )
                } catch (_: Exception) {
                    showMessage(externalFailedMsg)
                }
            },
            onOpenExternal = {
                showMenu = false
                try {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl))
                    )
                } catch (_: Exception) {
                    showMessage(externalFailedMsg)
                }
            },
            onVideos = {
                showMenu = false
                openVideos()
            },
            videoCount = detectedVideos.size,
            onLinks = {
                showMenu = false
                openGrabber()
            },
            // Sem contador: o coletor varre na abertura e o total
            // real só existe lá (sniff sozinho mentiria o número).
            linkCount = 0,
            onTabs = {
                showMenu = false
                captureThumbnail(activeTab.id, force = true)
                showTabs = true
            },
            onNewTab = {
                showMenu = false
                newTab(incognito = false)
            },
            onNewIncognitoTab = {
                showMenu = false
                newTab(incognito = true)
            },
            onToggleFavorite = {
                showMenu = false
                if (hasPage && isFavoriteUrl(favorites, currentUrl)) {
                    val removed = vm.removeBrowserFavorite(currentUrl)
                    if (removed != null) {
                        offerFavoriteUndo(removed)
                        showFavoriteUndoSnackbar()
                    } else {
                        showMessage(favoriteNotFoundMsg)
                    }
                } else if (hasPage) {
                    // Título pode ser a própria URL: favorito guarda
                    // nome saneado e URL sem token (camada de dados).
                    when (vm.addBrowserFavorite(
                        activeTab.title, currentUrl
                    )) {
                        FavoriteWriteResult.OK ->
                            showMessage(favoriteAddedMsg)
                        FavoriteWriteResult.ALREADY_EXISTS ->
                            showMessage(favoriteAlreadyMsg)
                        FavoriteWriteResult.LIMIT_REACHED ->
                            showMessage(favoriteLimitMsg)
                        else -> showMessage(invalidAddressMsg)
                    }
                }
            },
            onFavorites = {
                showMenu = false
                showFavorites = true
            },
            onHistory = {
                showMenu = false
                showHistory = true
            },
            onHome = {
                showMenu = false
                openInternalHome()
            },
            onDesktopMode = { enabled ->
                // De guia anônima, modo desktop vale só nela: não
                // vira padrão persistido das guias normais.
                if (!activeTab.incognito) {
                    vm.setBrowserDesktopMode(enabled)
                }
                applyUserAgent(enabled)
            },
            onClearHistory = {
                showMenu = false
                showClearDataConfirm = true
            }
        )
    }

    // Limpar histórico e dados: confirmação nomeando o que apaga e o
    // que fica (guias abertas e downloads continuam).
    if (visible && showClearDataConfirm) {
        AlertDialog(
            onDismissRequest = { showClearDataConfirm = false },
            title = {
                Text(stringResource(R.string.browser_clear_data_title))
            },
            text = {
                Text(stringResource(R.string.browser_clear_data_message))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDataConfirm = false
                        showHistory = false
                        clearBrowserData()
                    }
                ) {
                    Text(
                        stringResource(R.string.browser_clear_data_confirm),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDataConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // Arquivo pedido pela página: confirmação com origem ANTES do
    // seletor do sistema abrir.
    if (isFileChooserFront()) {
        pendingFileChooser?.let { chooser ->
            AlertDialog(
                onDismissRequest = { deliverFileChooser(null) },
                title = {
                    Text(
                        stringResource(
                            if (chooser.save) {
                                R.string.browser_file_chooser_save_title
                            } else {
                                R.string.browser_file_chooser_title
                            }
                        )
                    )
                },
                text = {
                    Column {
                        Text(
                            stringResource(
                                if (chooser.save) {
                                    R.string.browser_file_chooser_save_message
                                } else {
                                    R.string.browser_file_chooser_message
                                },
                                chooser.originHost
                            )
                        )
                        if (chooser.captureKind != BrowserCaptureKind.NONE) {
                            TextButton(
                                onClick = {
                                    pendingFileChooser = null
                                    launchFileChooserCapture(chooser)
                                }
                            ) {
                                Text(
                                    stringResource(
                                        when (chooser.captureKind) {
                                            BrowserCaptureKind.IMAGE ->
                                                R.string.browser_file_chooser_camera
                                            BrowserCaptureKind.VIDEO ->
                                                R.string.browser_file_chooser_video
                                            else ->
                                                R.string.browser_file_chooser_audio
                                        }
                                    )
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingFileChooser = null
                            try {
                                when {
                                    chooser.save ->
                                        launchFileChooserSave(chooser)
                                    chooser.multiple ->
                                        fileChooserMultipleLauncher
                                            .launch(chooser.mimeTypes)
                                    else ->
                                        fileChooserSingleLauncher
                                            .launch(chooser.mimeTypes)
                                }
                            } catch (_: Exception) {
                                showMessage(fileChooserFailedMsg)
                                deliverFileChooser(null)
                            }
                        }
                    ) {
                        Text(
                            stringResource(
                                if (chooser.save) {
                                    R.string.browser_file_chooser_save_open
                                } else {
                                    R.string.browser_file_chooser_open
                                }
                            )
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deliverFileChooser(null) }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
    }

    // Download da frente: se precisa confirmação, o diálogo vem ANTES da
    // folha — nenhum probe, nenhum Cookie/Referer, URL de uso único
    // intacta até o usuário tocar em Baixar. Confirmado (ou clique
    // legítimo/ação explícita), a folha abre e só então sonda, com
    // Cookie recapturado neste momento.
    if (frontKind == BrowserPendingKind.DOWNLOAD) {
        pendingDownloads.firstOrNull { it.tabId == activeTab.id }
            ?.let { download ->
                if (download.needsConfirmation) {
                    AlertDialog(
                        onDismissRequest = {
                            pendingDownloads = pendingDownloads - download
                            countBlocked()
                        },
                        title = {
                            Text(
                                stringResource(
                                    R.string.browser_download_confirm_title
                                )
                            )
                        },
                        text = {
                            val summary = browserDestinationSummary(
                                download.url, download.referer
                            )
                            val warnings = destinationWarningsText(summary)
                            Text(
                                listOf(
                                    stringResource(
                                        R.string
                                            .browser_download_confirm_message,
                                        download.fileName,
                                        summary.destination
                                    ),
                                    warnings
                                ).filter { it.isNotBlank() }
                                    .joinToString("\n\n")
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    // Confirma no lugar, mantendo a posição
                                    // na fila: a folha é a próxima tela,
                                    // sem outro pendente furar a frente.
                                    pendingDownloads = pendingDownloads.map {
                                        if (it === download) {
                                            it.copy(needsConfirmation = false)
                                        } else {
                                            it
                                        }
                                    }
                                }
                            ) {
                                Text(
                                    stringResource(
                                        R.string.browser_download_action
                                    )
                                )
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = {
                                    pendingDownloads =
                                        pendingDownloads - download
                                    countBlocked()
                                }
                            ) {
                                Text(stringResource(R.string.cancel))
                            }
                        }
                    )
                } else {
                    key(download.tabId, download.url) {
                        // Cookie recapturado AGORA, na abertura da folha
                        // (confirmação), nunca o do enqueue.
                        val freshHeaders = remember(
                            download.tabId, download.url,
                            download.enqueuedAtMs
                        ) {
                            headersForConfirmedDownload(download)
                        }
                        NewDownloadSheet(
                            vm = vm,
                            settings = settings,
                            initialUrl = download.url,
                            onDismiss = {
                                pendingDownloads = pendingDownloads - download
                            },
                            initialFileName = download.fileName,
                            initialHeaders = freshHeaders,
                            initialNameFromDisposition =
                                download.fileNameFromDisposition,
                            cookieProvider = { url ->
                                try {
                                    CookieManager.getInstance().getCookie(url)
                                } catch (_: Exception) {
                                    null
                                }
                            },
                            onFeedback = onFeedback
                        )
                    }
                }
            }
    }

    // Vídeo HTML5 em tela cheia de verdade: view da página ocupando a
    // tela, botão de sair acessível (48dp) e voltar também sai.
    fullscreen?.let { current ->
        if (visible && current.tabId == activeTab.id) {
            Dialog(
                onDismissRequest = { exitFullscreen() },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false
                )
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .background(androidx.compose.ui.graphics.Color.Black)
                ) {
                    key(current.view) {
                        AndroidView(
                            factory = {
                                (current.view.parent as? ViewGroup)
                                    ?.removeView(current.view)
                                current.view
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    IconButton(
                        onClick = { exitFullscreen() },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .size(48.dp)
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(
                                R.string.browser_fullscreen_exit
                            ),
                            tint = androidx.compose.ui.graphics.Color.White
                        )
                    }
                }
            }
        }
    }

    // Desafio 401: diálogo nomeando o host que pede a senha (com aviso
    // se é outro site), usuário pré-preenchido só com o nome salvo,
    // senha nunca persistida por nós nem em saved-state. Espera a
    // frente livre como as outras pendências (não empilha).
    val authFront = pendingHttpAuth?.takeIf {
        visible && it.tabId == activeTab.id && frontKind == null &&
            !showLinks && !showVideos && !showTabs && !showHistory && !showFavorites &&
            !showMenu && !showClearDataConfirm && fullscreen == null &&
            pendingContextMenu == null && !isFileChooserFront()
    }
    authFront?.let { auth ->
        key(auth.tabId, auth.host, auth.realm) {
            var username by remember {
                mutableStateOf(auth.savedUsername.orEmpty())
            }
            var password by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { cancelPendingHttpAuth() },
                title = {
                    Text(stringResource(R.string.browser_http_auth_title))
                },
                text = {
                    Column {
                        // Autofill desligado no diálogo inteiro:
                        // senha de site não é credencial do app pra
                        // o sistema oferecer salvar/preencher (e na
                        // anônima, nada digitado vai pro serviço).
                        // LocalView aqui é a janela do diálogo.
                        val dialogView = LocalView.current
                        DisposableEffect(dialogView) {
                            // API 26+ apenas (minSdk 24): sem autofill
                            // do sistema abaixo disso, nada a desligar.
                            if (Build.VERSION.SDK_INT >=
                                Build.VERSION_CODES.O
                            ) {
                                dialogView.importantForAutofill =
                                    View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                            }
                            onDispose {
                                if (Build.VERSION.SDK_INT >=
                                    Build.VERSION_CODES.O
                                ) {
                                    dialogView.importantForAutofill =
                                        View.IMPORTANT_FOR_AUTOFILL_AUTO
                                }
                            }
                        }
                        Text(
                            stringResource(
                                R.string.browser_http_auth_message, auth.host
                            )
                        )
                        if (auth.realm.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(
                                    R.string.browser_http_auth_realm,
                                    auth.realm
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant
                            )
                        }
                        if (httpAuthCrossHost(
                                auth.host, hostFromUrl(currentUrl)
                            )
                        ) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(
                                    R.string.browser_http_auth_cross_host,
                                    auth.host
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (auth.insecure) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(
                                    R.string.browser_http_auth_insecure
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = username,
                            onValueChange = { username = it },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.browser_http_auth_username
                                    )
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.browser_http_auth_password
                                    )
                                )
                            },
                            singleLine = true,
                            visualTransformation =
                                PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val pending = pendingHttpAuth
                            pendingHttpAuth = null
                            // Proceed só neste handler (host/realm do
                            // desafio): credencial não vaza cross-host.
                            try {
                                pending?.handler?.proceed(
                                    username.trim(), password
                                )
                            } catch (_: Exception) {
                            }
                            password = ""
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                R.string.browser_http_auth_confirm
                            )
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { cancelPendingHttpAuth() },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
    }

    // Menu de toque longo: baixar pelo fluxo existente (ação explícita
    // com host visível = folha direta), abrir em nova guia ou copiar.
    // Popunder conhecido barra baixar/abrir (copiar continua).
    pendingContextMenu?.takeIf {
        visible && it.tabId == activeTab.id && fullscreen == null
    }?.let { menu ->
        val target = menu.target
        val targetHost = hostFromUrl(target.url) ?: target.url
        AlertDialog(
            onDismissRequest = { pendingContextMenu = null },
            title = {
                Text(
                    stringResource(
                        when (target.kind) {
                            BrowserContextTargetKind.LINK ->
                                R.string.browser_context_link_title
                            BrowserContextTargetKind.IMAGE ->
                                R.string.browser_context_image_title
                            BrowserContextTargetKind.IMAGE_LINK ->
                                R.string.browser_context_image_link_title
                        },
                        targetHost
                    )
                )
            },
            text = {
                Column {
                    Text(
                        text = formatAddressForDisplay(target.url),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = {
                            pendingContextMenu = null
                            if (browserContextActionBlocked(target.url)) {
                                countBlocked()
                                showMessage(contextBlockedMsg)
                            } else if (!enqueueDownload(
                                    PendingBrowserDownload(
                                        url = target.url,
                                        fileName = deriveDownloadFileName(
                                            target.url, null
                                        ),
                                        userAgent = holders[menu.tabId]
                                            ?.webView?.settings
                                            ?.userAgentString,
                                        referer = holders[menu.tabId]
                                            ?.pageUrl
                                            ?.takeIf {
                                                it.isNotBlank() &&
                                                    it != target.url
                                            },
                                        tabId = menu.tabId
                                    )
                                )
                            ) {
                                showMessage(pendingLimitMsg)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                if (target.kind ==
                                    BrowserContextTargetKind.LINK
                                ) {
                                    R.string.browser_context_download
                                } else {
                                    R.string.browser_context_download_image
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    TextButton(
                        onClick = {
                            pendingContextMenu = null
                            if (browserContextActionBlocked(target.url)) {
                                countBlocked()
                                showMessage(contextBlockedMsg)
                            } else {
                                newTab(
                                    target.url,
                                    refuseAtLimit = true,
                                    seedUserGesture = true,
                                    incognito = incognitoForChildTab(
                                        tabById(menu.tabId)
                                            ?.incognito == true
                                    )
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                R.string.browser_context_open_new_tab
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    TextButton(
                        onClick = {
                            pendingContextMenu = null
                            copyToClipboard(target.url)
                            showMessage(linkCopiedMsg)
                        },
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                if (target.kind ==
                                    BrowserContextTargetKind.LINK
                                ) {
                                    R.string.browser_context_copy_link
                                } else {
                                    R.string.browser_context_copy_image_link
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { pendingContextMenu = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

// Avisos do destino em PT-BR, um por linha, depois da mensagem.
@Composable
private fun destinationWarningsText(summary: BrowserDestinationSummary): String {
    val lines = mutableListOf<String>()
    for (warning in summary.warnings) {
        lines += stringResource(
            when (warning) {
                BrowserDestinationWarning.DOWNGRADE ->
                    R.string.browser_destination_warning_downgrade
                BrowserDestinationWarning.INSECURE_HTTP ->
                    R.string.browser_destination_warning_insecure
                BrowserDestinationWarning.LOCAL_NETWORK ->
                    R.string.browser_destination_warning_local
                BrowserDestinationWarning.NON_STANDARD_PORT ->
                    R.string.browser_destination_warning_port
                BrowserDestinationWarning.EMBEDDED_CREDENTIALS ->
                    R.string.browser_destination_warning_credentials
                BrowserDestinationWarning.LOOKALIKE_HOST ->
                    R.string.browser_destination_warning_lookalike
                BrowserDestinationWarning.BLOCKED_INNER_SCHEME ->
                    R.string.browser_destination_warning_blocked_scheme
            }
        )
    }
    return lines.joinToString("\n")
}
