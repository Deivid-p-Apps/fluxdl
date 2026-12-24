package com.deividpapps.fluxdl.ui

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Badge
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.CapturedLink
import com.deividpapps.fluxdl.data.ListDetailBackAction
import com.deividpapps.fluxdl.data.detailSelectionStale
import com.deividpapps.fluxdl.data.drawerEdgeGestureEnabled
import com.deividpapps.fluxdl.data.isExpandedListDetail
import com.deividpapps.fluxdl.data.listDetailBackAction
import com.deividpapps.fluxdl.data.listPaneWidthDp
import com.deividpapps.fluxdl.data.hiddenBrowserBlockerConsumes
import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.FeedbackActionOutcome
import com.deividpapps.fluxdl.data.exportLinksText
import com.deividpapps.fluxdl.data.feedbackActionInsertIndex
import com.deividpapps.fluxdl.data.feedbackActionOutcome
import com.deividpapps.fluxdl.data.isExistingIn
import com.deividpapps.fluxdl.data.OutputTargets
import com.deividpapps.fluxdl.data.outputUriUnderTree
import com.deividpapps.fluxdl.data.SettingsStore
import com.deividpapps.fluxdl.data.UnifiedItem
import com.deividpapps.fluxdl.data.MissingFilesPollState
import com.deividpapps.fluxdl.data.isTorrentActive
import com.deividpapps.fluxdl.data.missingFilesKey
import com.deividpapps.fluxdl.data.missingFilesPollDecision
import com.deividpapps.fluxdl.data.torrentPollLifecycleAction
import com.deividpapps.fluxdl.data.torrentPollNeedsFiles
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.service.DownloadRuntime
import com.deividpapps.fluxdl.service.TorrentRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface Screen {
    /** Downloads: lista única (HTTP + torrent). */
    data object Home : Screen
    data object Browser : Screen
    data object Settings : Screen
    /** Detalhe único; [id] é a chave da lista (http:/torrent:). */
    data class Details(val id: String) : Screen
}

/** Tela atual sobrevive à rotação/recriação (serializada como texto). */
private val ScreenSaver = Saver<Screen, String>(
    save = { screen ->
        when (screen) {
            Screen.Home -> "home"
            Screen.Browser -> "browser"
            Screen.Settings -> "settings"
            is Screen.Details -> "details:" + screen.id
        }
    },
    restore = { raw ->
        when {
            raw == "browser" -> Screen.Browser
            // Versão anterior tinha tela de Torrents: cai na lista única.
            raw == "torrent" -> Screen.Home
            raw == "settings" -> Screen.Settings
            raw.startsWith("details:") -> Screen.Details(raw.removePrefix("details:"))
            else -> Screen.Home
        }
    }
)

/**
 * Fila própria de Snackbar (a do SnackbarHostState apresentava o
 * que estivesse na fila, mesmo expirado). Regras:
 * - aviso comum espera a vez (dedupe de idêntico em voo);
 * - ação com prazo (desfazer) fura a fila de avisos comuns, mas
 *   NUNCA fura urgente já enfileirado (entra depois dos urgentes)
 *   e NUNCA é apresentada vencida: na hora de mostrar, prazo
 *   passado descarta e avisa onResult(false); apresentada, o
 *   timer dispensa exatamente no vencimento (toque tardio não
 *   restaura);
 * - ação nova substitui ação em fila/na tela (vale a mais recente);
 * - aviso urgente (teto de guias) não atrasa atrás de desfazer:
 *   fura a fila e dispensa o desfazer da tela, mas NÃO o mata em
 *   silêncio — o desfazer volta pra fila depois dos urgentes e é
 *   reapresentado com o prazo original (sem renovar) se ainda
 *   estiver na janela; onResult só é entregue no fim de verdade.
 * Regra de ordem/destino é pura em FeedbackQueuePolicy (testada).
 * Duração é timer próprio com Indefinite: Long do Material não
 * casa com o prazo real do desfazer quando ele esperou na fila.
 */
private class FeedbackQueue(
    private val scope: CoroutineScope,
    private val host: SnackbarHostState
) {
    private data class Entry(
        val message: String,
        val actionLabel: String? = null,
        val expiresAtMs: Long? = null,
        val urgent: Boolean = false,
        val onResult: ((Boolean) -> Unit)? = null
    ) {
        /** Urgente furou a vez: ao sair da tela, volta pra fila. */
        var preemptedByUrgent: Boolean = false

        /** Ação mais nova tomou o lugar: não volta, entrega false. */
        var superseded: Boolean = false
    }

    private val queue = ArrayDeque<Entry>()
    private var current: Entry? = null

    fun enqueuePlain(message: String, urgent: Boolean = false) {
        val duplicate = (current?.actionLabel == null &&
            current?.message == message) ||
            queue.any { it.actionLabel == null && it.message == message }
        if (duplicate) return
        val entry = Entry(message = message, urgent = urgent)
        if (urgent) {
            queue.addFirst(entry)
            val showing = current
            if (showing?.actionLabel != null) {
                // Dispensa pra mostrar o urgente já, mas marca a
                // ação pra voltar pra fila e ser reapresentada
                // depois (prazo original) — urgente não mata o
                // desfazer em silêncio.
                showing.preemptedByUrgent = true
                host.currentSnackbarData?.dismiss()
            }
        } else {
            queue.addLast(entry)
        }
        pump()
    }

    fun enqueueAction(
        message: String,
        actionLabel: String,
        expiresAtMs: Long,
        onResult: (Boolean) -> Unit
    ) {
        val replaced = queue.filter { it.actionLabel != null }
        queue.removeAll(replaced.toSet())
        replaced.forEach {
            it.superseded = true
            it.onResult?.invoke(false)
        }
        // Depois dos urgentes já enfileirados: ação nova fura
        // aviso comum, nunca urgente esperando a vez.
        queue.add(
            feedbackActionInsertIndex(queue.map { it.urgent }),
            Entry(
                message = message,
                actionLabel = actionLabel,
                expiresAtMs = expiresAtMs,
                onResult = onResult
            )
        )
        val showing = current
        if (showing?.actionLabel != null) {
            // Vale a mais recente: a da tela não volta nem se um
            // urgente também a dispensou (superseded manda).
            showing.superseded = true
            host.currentSnackbarData?.dismiss()
        }
        pump()
    }

    private fun pump() {
        if (current != null) return
        while (queue.isNotEmpty()) {
            val entry = queue.removeFirst()
            val expiresAt = entry.expiresAtMs
            if (expiresAt != null &&
                System.currentTimeMillis() >= expiresAt
            ) {
                // Vencido na fila: não apresenta, só encerra a
                // pendência de quem chamou.
                entry.onResult?.invoke(false)
                continue
            }
            current = entry
            scope.launch {
                val remainingMs = expiresAt?.let {
                    (it - System.currentTimeMillis()).coerceAtLeast(1L)
                }
                val durationMs = remainingMs
                    ?: if (entry.actionLabel != null) 10_000L else 4_000L
                val timer = launch {
                    delay(durationMs)
                    if (current === entry) {
                        host.currentSnackbarData?.dismiss()
                    }
                }
                var requeueAfterUrgent = false
                try {
                    val result = host.showSnackbar(
                        message = entry.message,
                        actionLabel = entry.actionLabel,
                        duration = SnackbarDuration.Indefinite
                    )
                    val performed =
                        result == SnackbarResult.ActionPerformed
                    val outcome = feedbackActionOutcome(
                        actionPerformed = performed,
                        preemptedByUrgent = entry.preemptedByUrgent,
                        superseded = entry.superseded,
                        expiresAtMs = entry.expiresAtMs,
                        nowMs = System.currentTimeMillis()
                    )
                    if (outcome ==
                        FeedbackActionOutcome.REQUEUE_AFTER_URGENT
                    ) {
                        // Urgente só furou a vez: resultado NÃO é
                        // entregue agora; a ação volta pra fila no
                        // finally e reapresenta com o prazo original
                        // (pump descarta se vencer esperando).
                        requeueAfterUrgent = true
                    } else {
                        entry.onResult?.invoke(performed)
                    }
                } finally {
                    timer.cancel()
                    if (current === entry) current = null
                    if (requeueAfterUrgent) {
                        entry.preemptedByUrgent = false
                        queue.add(
                            feedbackActionInsertIndex(
                                queue.map { it.urgent }
                            ),
                            entry
                        )
                    }
                    pump()
                }
            }
            return
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FluxAppRoute(
    pendingUrl: String?,
    onConsumePendingUrl: () -> Unit,
    pendingTorrent: String? = null,
    onConsumePendingTorrent: () -> Unit = {},
    clipboardOffer: CapturedLink? = null,
    onClipboardDownload: (CapturedLink) -> Unit = {},
    onClipboardIgnore: (CapturedLink) -> Unit = {},
    onClipboardDismiss: () -> Unit = {},
    /** Consome sem registrar sessão (link já existente). */
    onClipboardConsume: () -> Unit = {}
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    // Sem init bloqueante na composição: o motor sobe em IO desde a
    // Application; aqui só preparamos o barato e o repositório espera
    // o motor nas ações (em IO), nunca no toque.
    val repo = remember { DownloadRuntime.repository(context) }
    val store = remember {
        DownloadRuntime.prepare(context)
        DownloadRuntime.settingsStore ?: SettingsStore(context)
    }
    val vm: FluxViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return FluxViewModel(repo, store, context.applicationContext, DownloadRuntime.engineState) as T
            }
        }
    )
    val state by vm.state.collectAsStateWithLifecycle()

    FluxTheme(settings = state.settings) {
        if (state.engineFailed) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                EmptyState(
                    icon = Icons.Filled.Error,
                    title = stringResource(R.string.engine_unavailable),
                    description = stringResource(R.string.engine_unavailable_desc),
                    modifier = Modifier.fillMaxSize(),
                    actionLabel = stringResource(R.string.retry),
                    actionIcon = Icons.Filled.Refresh,
                    onAction = { DownloadRuntime.retryInit(context) }
                )
            }
            return@FluxTheme
        }

        var screen by rememberSaveable(stateSaver = ScreenSaver) {
            mutableStateOf<Screen>(Screen.Home)
        }
        // Layout largo lista+detalhe (ListDetailPolicy): a seleção
        // É a tela de detalhe — em largura expandida Home/Detalhe
        // mostram os dois painéis; girar/redimensionar preserva a
        // seleção porque ela já vive neste estado salvo. Largura da
        // janela (configuration), não do aparelho: multi-janela e
        // foldable respondem ao espaço real disponível.
        val windowWidthDp = LocalConfiguration.current.screenWidthDp
        val expandedListDetail = isExpandedListDetail(windowWidthDp)
        val listVisible = screen is Screen.Home ||
            (expandedListDetail && screen is Screen.Details)
        val selectedDetailId = (screen as? Screen.Details)?.id
        // Diálogos da lista/detalhe e rolagem do detalhe içados
        // pra cá: cruzar o breakpoint troca a posição da Home/
        // detalhe na composição e nada disso pode morrer (ver
        // HomeDialogState/DetailDialogState). Rolagem chaveada
        // pela seleção: trocar o item começa do topo, cruzar o
        // breakpoint com o mesmo item preserva a posição.
        val homeDialogs = remember { HomeDialogState() }
        val detailDialogState = remember {
            mutableStateOf<DetailDialogState?>(null)
        }
        val detailScrollState = remember(selectedDetailId) {
            ScrollState(0)
        }
        // Seleção fantasma: item excluído (lote, outro fluxo)
        // com o detalhe aberto limpa a seleção pós-loading —
        // painel/tela "não encontrado" não fica pra sempre.
        val selectedItemExists = remember(
            selectedDetailId, state.downloads,
            state.segmentDownloads, state.torrents
        ) {
            val id = selectedDetailId
            when {
                id == null -> false
                id.startsWith("torrent:") -> state.torrents.any {
                    it.id == id.removePrefix("torrent:").toLongOrNull()
                }
                id.startsWith("hls:") || id.startsWith("dash:") ->
                    state.segmentDownloads.any {
                        it.id == id.substringAfter(':')
                    }
                else -> state.downloads.any {
                    it.id == id.removePrefix("http:")
                }
            }
        }
        val selectionStale = detailSelectionStale(
            hasSelection = selectedDetailId != null,
            itemExists = selectedItemExists,
            isTorrent = selectedDetailId?.startsWith("torrent:") == true,
            isSegment = selectedDetailId?.startsWith("hls:") == true ||
                selectedDetailId?.startsWith("dash:") == true,
            loading = state.loading,
            torrentLoading = state.torrentLoading,
            torrentListedOk = state.torrentListedOk,
            segmentLoadAuthoritative = state.segmentLoadAuthoritative
        )
        LaunchedEffect(selectionStale) {
            if (selectionStale) screen = Screen.Home
        }
        // Diálogo do detalhe não sobrevive à troca/limpeza da
        // seleção (ressuscitaria ao reselecionar o item); cruzar
        // o breakpoint não muda a seleção, então não limpa.
        LaunchedEffect(selectedDetailId) {
            if (detailDialogState.value?.itemKey != selectedDetailId) {
                detailDialogState.value = null
            }
        }
        var settingsCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
        val settingsCategory = settingsCategoryName?.let { name ->
            SettingsCategory.entries.firstOrNull { it.name == name }
        }
        var showNew by remember { mutableStateOf(false) }
        var showImport by remember { mutableStateOf(false) }
        // Texto/seleção da importação vivem aqui (remember puro, NÃO
        // saveable: 256k chars no Bundle estoura a transação e a
        // seleção guarda hash, nunca chave com token): abrir um
        // magnet e voltar não joga a prévia fora; morte de processo
        // perder a prévia é aceitável. null = nunca tocou na seleção.
        var importText by remember { mutableStateOf("") }
        var importDeselectedHashes by remember {
            mutableStateOf<Set<String>?>(null)
        }
        var importTruncatedNotice by remember { mutableStateOf(false) }
        // Geração da importação: callback de lote antigo nunca
        // sobrescreve texto novo nem força a folha sobre outra tela.
        var importGeneration by remember { mutableStateOf(0) }
        // Falhos de lote supersedido aguardando a próxima abertura da
        // folha: nunca anexados num texto que a folha aberta vai
        // sobrescrever no saveState, nem apagados por outro lote.
        var pendingFailedLinks by remember {
            mutableStateOf<List<String>>(emptyList())
        }
        // Snapshot congelado ao abrir exportar: contagem confirmada
        // não muda sob o usuário com downloads atualizando.
        var exportSnapshot by remember { mutableStateOf<String?>(null) }
        var exportExcludedTorrents by remember { mutableIntStateOf(0) }
        var exportExcludedSegments by remember { mutableIntStateOf(0) }
        // Magnet vindo da importação: mesma fila do pendingTorrent,
        // abre o fluxo único de novo download sem buscar metadados
        // até o usuário tocar em Ver arquivos.
        var magnetRequest by remember { mutableStateOf<String?>(null) }
        // Navegador aberto uma vez fica vivo (oculto e pausado) atrás das
        // outras telas: voltar pra Home do app não perde guias/WebViews.
        var browserOpened by rememberSaveable { mutableStateOf(false) }
        val homeListState = rememberSaveable(saver = LazyListState.Saver) {
            LazyListState()
        }
        // Restauração da sessão já começou uma vez: depois disso,
        // Home com tudo pausado/concluído não precisa do poll
        // completo de 1 s com arquivos (ele para; retomar/adicionar
        // publica torrent ativo e religa pelo mesmo estado).
        var torrentRestoreStarted by remember { mutableStateOf(false) }
        // Latch: restauração observada (loading) ou snapshot já com
        // arquivos (primeiro torrent adicionado pausado não passa
        // pelo loading). Sem latch, Home ociosa ficaria em poll
        // completo para sempre; com latch cedo demais, o refresh
        // da restauração sairia leve e os arquivos nunca viriam.
        val torrentFilesKnown = state.torrents.any { it.files.isNotEmpty() }
        LaunchedEffect(state.torrentLoading, torrentFilesKnown) {
            if (state.torrentLoading || torrentFilesKnown) {
                torrentRestoreStarted = true
            }
        }
        // Gate de lifecycle do poll: em background a recomposição
        // pode não rodar, então quem desliga é o observer abaixo
        // (ação fora da composição), não o timer da janela.
        // appForeground/foregroundEpoch também entram na decisão
        // composta: o timer não avança o episódio fora da tela e
        // o epoch relança o timer na volta (as outras chaves do
        // efeito voltam iguais às de antes de sair).
        val lifecycleOwner = LocalLifecycleOwner.current
        var appForeground by remember {
            mutableStateOf(
                lifecycleOwner.lifecycle.currentState
                    .isAtLeast(Lifecycle.State.STARTED)
            )
        }
        var foregroundEpoch by remember { mutableIntStateOf(0) }
        // Metadado conhecido sem arquivos (restauração fora da
        // Home fechou o latch antes do snapshot completo): força
        // o poll completo só em tela relevante (Home/Detalhe/
        // folha, em primeiro plano) e com teto de janelas +
        // backoff — nunca ilimitado em qualquer tela se os
        // arquivos não vierem. Sair da tela relevante, ir pra
        // background ou outro motivo já forçar o completo reseta
        // o episódio: voltar abre janela nova e a restauração
        // completa.
        val missingKey = remember(state.torrents) {
            missingFilesKey(state.torrents)
        }
        var missingPollState by remember {
            mutableStateOf(MissingFilesPollState())
        }
        val missingRelevantScreen = appForeground &&
            (screen is Screen.Home || screen is Screen.Details || showNew)
        val anyTorrentActive =
            state.torrents.any { isTorrentActive(it.status) }
        val missingAlreadyForced = screen is Screen.Details || showNew ||
            (screen is Screen.Home && (anyTorrentActive ||
                !torrentRestoreStarted || state.torrentLoading))
        // Timer do episódio: grava cada transição e acorda no fim
        // da janela/backoff mesmo sem snapshot novo (poll parado
        // na Home ociosa). Em background ele NÃO avança nem
        // desliga nada: para na checagem de foreground e quem
        // desliga o poll é o observer de lifecycle; na volta, o
        // foregroundEpoch relança o timer sobre o episódio
        // resetado. Trocar tela/conjunto também reinicia.
        LaunchedEffect(
            missingKey, missingRelevantScreen, missingAlreadyForced,
            foregroundEpoch
        ) {
            while (true) {
                if (!appForeground) break
                val decision = missingFilesPollDecision(
                    state = missingPollState,
                    key = missingKey,
                    relevantScreen = missingRelevantScreen,
                    alreadyForced = missingAlreadyForced,
                    nowMs = SystemClock.elapsedRealtime()
                )
                missingPollState = decision.state
                val recheck = decision.recheckInMs ?: break
                delay(recheck)
            }
        }
        val missingFilesForce = missingFilesPollDecision(
            state = missingPollState,
            key = missingKey,
            relevantScreen = missingRelevantScreen,
            alreadyForced = missingAlreadyForced,
            nowMs = SystemClock.elapsedRealtime()
        ).forceFull
        // Foreground entra na decisão composta só como trava:
        // nenhum efeito religa o poll com o app parado. Desligar
        // na hora do ON_STOP é do observer abaixo, porque esta
        // recomposição pode não rodar em background.
        val torrentPollFull = appForeground && torrentPollNeedsFiles(
            onHome = screen is Screen.Home,
            onDetails = screen is Screen.Details,
            newSheetOpen = showNew,
            anyActive = anyTorrentActive,
            restoreStarted = torrentRestoreStarted,
            loading = state.torrentLoading,
            missingFilesForce = missingFilesForce
        )
        LaunchedEffect(screen, torrentPollFull) {
            if (screen is Screen.Browser) browserOpened = true
            // Detalhe sempre com arquivos; Home só ativo/restaurando/
            // folha aberta. Fora daqui (navegador/configurações) e
            // Home ociosa: polling para se nada ativo.
            TorrentRuntime.onScreenVisible(context, torrentPollFull)
        }
        // Gate de lifecycle, fora da recomposição: ON_STOP desliga
        // o poll e reseta o episódio de arquivos faltando na
        // hora; ON_START religa pela última decisão composta
        // (a recomposição da volta, já com o episódio resetado,
        // corrige pelo efeito acima se a decisão mudar).
        val latestTorrentPollFull by rememberUpdatedState(torrentPollFull)
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> if (appForeground) {
                        val action = torrentPollLifecycleAction(
                            started = false,
                            pollFullDecision = latestTorrentPollFull
                        )
                        appForeground = false
                        if (action.resetMissingFilesEpisode) {
                            missingPollState = MissingFilesPollState()
                        }
                        TorrentRuntime.onScreenVisible(
                            context, action.screenVisible
                        )
                    }
                    Lifecycle.Event.ON_START -> if (!appForeground) {
                        val action = torrentPollLifecycleAction(
                            started = true,
                            pollFullDecision = latestTorrentPollFull
                        )
                        appForeground = true
                        foregroundEpoch++
                        TorrentRuntime.onScreenVisible(
                            context, action.screenVisible
                        )
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                TorrentRuntime.onScreenVisible(context, false)
            }
        }
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val snackbarHost = remember { SnackbarHostState() }
        val targets = remember { OutputTargets(context) }
        // Callbacks estáveis: lambda nova a cada tick de progresso fazia
        // a tela inteira (inclusive a WebView) recompor junto.
        val goHome = remember { { screen = Screen.Home } }
        val openDetails = remember { { id: String -> screen = Screen.Details(id) } }
        val openNew = remember { { showNew = true } }

        // Fila própria de avisos: desfazer vencido nunca é
        // apresentado, urgente não atrasa atrás de desfazer e
        // aviso idêntico em voo não duplica (ver FeedbackQueue).
        val feedbackQueue = remember { FeedbackQueue(scope, snackbarHost) }
        val feedback = remember {
            { message: String ->
                feedbackQueue.enqueuePlain(message)
                Unit
            }
        }
        val feedbackUrgent = remember {
            { message: String ->
                feedbackQueue.enqueuePlain(message, urgent = true)
                Unit
            }
        }
        val feedbackAction = remember {
            { message: String, actionLabel: String, expiresAtMs: Long,
              onResult: (Boolean) -> Unit ->
                feedbackQueue.enqueueAction(
                    message, actionLabel, expiresAtMs, onResult
                )
                Unit
            }
        }
        // Feedback de backup mora no ViewModel: aparece aqui onde o
        // usuário estiver, mesmo se ele saiu de Configurações no
        // meio da restauração. Consome pelo id (uma vez só).
        val backupState by vm.backupState.collectAsStateWithLifecycle()
        LaunchedEffect(backupState.feedback?.id) {
            val event = backupState.feedback ?: return@LaunchedEffect
            feedback(backupFeedbackText(context, event))
            vm.consumeBackupFeedback(event.id)
        }

        // Pasta SAF opcional (Configurações -> Armazenamento).
        val folderAccessFailed = stringResource(R.string.folder_access_failed)
        val exportEmpty = stringResource(R.string.export_links_empty)
        val openFileFailed = stringResource(R.string.open_file_failed)
        val noAppForFile = stringResource(R.string.no_app_for_file)
        val folderLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree()
        ) { uri: Uri? ->
            if (uri != null) {
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (_: Exception) {
                    feedback(folderAccessFailed)
                    return@rememberLauncherForActivityResult
                }
                val previous = state.settings.safTreeUri
                vm.updateSettings { it.copy(safTreeUri = uri.toString()) }
                // Solta a permissão persistível da pasta anterior SÓ
                // se nenhum download (vivo ou concluído) ainda aponta
                // para dentro dela: o outputUri dos existentes é filho
                // da árvore antiga e liberar o grant quebrava
                // retomar/apagar/abrir esses arquivos. Grant a mais é
                // barato (teto é alto); arquivo inacessível não é.
                // Lista ainda carregando também não libera: "vazia"
                // ali é "não sei", não "ninguém usa".
                val previousStillUsed = state.loading ||
                    state.downloads.any {
                        outputUriUnderTree(it.outputUri, previous)
                    }
                if (!previous.isNullOrBlank() &&
                    previous != uri.toString() &&
                    !previousStillUsed
                ) {
                    runCatching {
                        context.contentResolver
                            .releasePersistableUriPermission(
                                Uri.parse(previous),
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            )
                    }
                }
            }
        }

        fun openDownloadFile(download: UiDownload) {
            val uri = targets.openableUri(download.outputUri, download.outputPath)
            if (uri == null) {
                feedback(openFileFailed)
                return
            }
            val ext = download.fileName.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                context.startActivity(Intent.createChooser(intent, download.fileName))
            } catch (_: Exception) {
                feedback(noAppForFile)
            }
        }

        val openFile = remember { { d: UiDownload -> openDownloadFile(d) } }
        val openCategory = remember {
            { c: SettingsCategory -> settingsCategoryName = c.name }
        }
        LaunchedEffect(pendingUrl) {
            if (!pendingUrl.isNullOrBlank()) showNew = true
        }
        LaunchedEffect(pendingTorrent) {
            // Magnet/.torrent de outro app, clipboard ou importação:
            // lista única + fluxo único de adicionar (prévia no toque).
            if (!pendingTorrent.isNullOrBlank()) {
                screen = Screen.Home
                showNew = true
            }
        }
        LaunchedEffect(magnetRequest) {
            if (!magnetRequest.isNullOrBlank()) {
                screen = Screen.Home
                showNew = true
            }
        }
        LaunchedEffect(state.message) {
            val msg = state.message
            if (!msg.isNullOrBlank()) {
                // Mesmo caminho do feedback: dedupe vale pra cá também.
                feedback(msg)
                vm.clearMessage()
            }
        }

        // No navegador quem decide o voltar é o BrowserScreen (sheet -> edição
        // -> página -> página inicial interna -> Home do app), sem conflito.
        // Em Configurações: categoria -> lista de categorias -> início.
        // Voltar na área lista+detalhe, ordem da policy: lote ->
        // detalhe -> sistema, nos dois layouts. Lote tem
        // precedência: no largo ele coexiste com o detalhe ao
        // lado (voltar sai do lote sem fechar o detalhe) e no
        // compacto vive na Home (voltar sai do lote em vez de
        // sair do app). Depois, detalhe aberto fecha a seleção
        // (no largo a lista fica ao lado do painel vazio; no
        // compacto volta pra lista). Sem lote nem seleção na
        // Home nada intercepta: sair é do sistema. Fora da área
        // (Configurações) o lote não é tocado: categoria ->
        // lista de categorias -> início, como sempre.
        val backAction = listDetailBackAction(
            expanded = expandedListDetail,
            hasSelection = screen is Screen.Details,
            batchSelectionMode = state.selectionMode && listVisible
        )
        BackHandler(
            enabled = screen !is Screen.Browser &&
                (backAction != ListDetailBackAction.SYSTEM ||
                    screen is Screen.Settings)
        ) {
            when {
                backAction ==
                    ListDetailBackAction.CLOSE_BATCH_SELECTION ->
                    vm.exitSelection()
                screen is Screen.Settings &&
                    settingsCategory != null ->
                    settingsCategoryName = null
                else -> screen = Screen.Home
            }
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            // Gesto de borda só na Home: no navegador ele brigava com a
            // rolagem da página e com o gesto de voltar do Android,
            // arrastando o drawer pela metade sobre o site (vídeo do
            // Deivid, 22/12/2026). Aberto, continua fechável por gesto.
            gesturesEnabled = drawerEdgeGestureEnabled(
                // Lista visível inclui o detalhe no layout largo
                // (painéis lado a lado): gesto de borda vale ali.
                onHome = listVisible,
                drawerOpen = drawerState.isOpen
            ),
            drawerContent = {
                ModalDrawerSheet(modifier = Modifier.width(300.dp)) {
                    // Derivados prontos do ViewModel (Default): o tick
                    // de progresso não recalcula nada aqui.
                    DrawerContent(
                        activeCount = state.activeCount,
                        categoryCounts = state.categoryCounts,
                        pinned = state.pinnedItems,
                        recent = state.recentItems,
                        totalSpeedBps = state.totalSpeedBps,
                        selectedCategory = state.category,
                        currentScreen = screen,
                        listVisible = listVisible,
                        onHome = {
                            vm.setCategory(null)
                            vm.setPinnedOnly(false)
                            screen = Screen.Home
                            scope.launch { drawerState.close() }
                        },
                        onCategory = { category ->
                            vm.setCategory(category)
                            vm.setPinnedOnly(false)
                            screen = Screen.Home
                            scope.launch { drawerState.close() }
                        },
                        onPinned = {
                            vm.setCategory(null)
                            vm.setPinnedOnly(true)
                            screen = Screen.Home
                            scope.launch { drawerState.close() }
                        },
                        onBrowser = {
                            screen = Screen.Browser
                            scope.launch { drawerState.close() }
                        },
                        onOpenDetails = { id ->
                            screen = Screen.Details(id)
                            scope.launch { drawerState.close() }
                        },
                        onSettings = {
                            settingsCategoryName = null
                            screen = Screen.Settings
                            scope.launch { drawerState.close() }
                        },
                        onImportLinks = {
                            importGeneration++
                            if (pendingFailedLinks.isNotEmpty()) {
                                val merge = com.deividpapps.fluxdl.data
                                    .mergePendingFailed(
                                        importText, pendingFailedLinks
                                    )
                                importText = merge.text
                                pendingFailedLinks = merge.remainingPending
                                if (merge.truncated) {
                                    importTruncatedNotice = true
                                }
                            }
                            showImport = true
                            scope.launch { drawerState.close() }
                        },
                        onExportLinks = {
                            scope.launch { drawerState.close() }
                            val text = exportLinksText(
                                state.downloads.map { it.url }
                            )
                            if (text.isBlank()) {
                                // Só torrent/HLS na lista: dizer que a
                                // exportação é só de link comum, não
                                // fingir que não há download nem omitir
                                // o HLS em silêncio.
                                feedback(
                                    when {
                                        state.torrents.isNotEmpty() &&
                                            state.segmentDownloads
                                                .isNotEmpty() ->
                                            resources.getString(
                                                R.string
                                                    .export_only_excluded
                                            )
                                        state.torrents.isNotEmpty() ->
                                            resources.getString(
                                                R.string
                                                    .export_only_torrents
                                            )
                                        state.segmentDownloads.isNotEmpty() ->
                                            resources.getString(
                                                R.string.export_only_hls
                                            )
                                        else -> exportEmpty
                                    }
                                )
                            } else {
                                exportExcludedTorrents =
                                    state.torrents.size
                                exportExcludedSegments =
                                    state.segmentDownloads.size
                                exportSnapshot = text
                            }
                        }
                    )
                }
            }
        ) {
            Scaffold(
                snackbarHost = {
                    // Teclado sem duplicar a barra de navegação que o
                    // Scaffold já reserva: aviso não some atrás do
                    // teclado nem flutua com padding dobrado.
                    SnackbarHost(
                        snackbarHost,
                        modifier = Modifier.windowInsetsPadding(
                            WindowInsets.ime.exclude(
                                WindowInsets.navigationBars
                            )
                        )
                    ) { data ->
                        Snackbar(
                            snackbarData = data,
                            shape = MaterialTheme.shapes.large,
                            // No largo com lista visível o aviso
                            // fica sobre o painel da lista (mesmo
                            // lado do FAB), nunca flutuando sobre
                            // o detalhe.
                            modifier = if (expandedListDetail &&
                                listVisible
                            ) {
                                Modifier.fillMaxWidth()
                                    .wrapContentWidth(
                                        androidx.compose.ui.Alignment.Start
                                    )
                                    .widthIn(
                                        max = listPaneWidthDp(
                                            windowWidthDp
                                        ).dp
                                    )
                                    .padding(
                                        horizontal = 16.dp, vertical = 8.dp
                                    )
                            } else {
                                Modifier.padding(
                                    horizontal = 16.dp, vertical = 8.dp
                                )
                            }
                        )
                    }
                },
                topBar = {
                    when {
                        // No layout largo o detalhe é painel ao lado
                        // da lista: a barra é a da Home (drawer,
                        // navegador, configurações), sem barra dupla.
                        listVisible -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background
                            ),
                            title = {
                                Row(
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                                ) {
                                    IconTile(
                                        icon = Icons.Filled.Download,
                                        contentDescription = null,
                                        size = 36.dp
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        "FluxDL",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(
                                        Icons.Filled.Menu,
                                        contentDescription = stringResource(R.string.open_menu)
                                    )
                                }
                            },
                            actions = {
                                IconButton(
                                    onClick = { screen = Screen.Browser }
                                ) {
                                    Icon(
                                        Icons.Filled.Language,
                                        contentDescription = stringResource(R.string.browser)
                                    )
                                }
                                IconButton(onClick = {
                                    settingsCategoryName = null
                                    screen = Screen.Settings
                                }) {
                                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                                }
                            }
                        )
                        // Navegador tem chrome próprio (barra pill + inferior):
                        // sem TopAppBar aqui, nada de barra dupla.
                        screen is Screen.Browser -> Unit
                        screen is Screen.Settings -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background
                            ),
                            title = {
                                Text(
                                    stringResource(
                                        settingsCategory?.titleRes ?: R.string.settings
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = {
                                    if (settingsCategory != null) {
                                        settingsCategoryName = null
                                    } else {
                                        screen = Screen.Home
                                    }
                                }) {
                                    Icon(
                                        Icons.Filled.ArrowBack,
                                        contentDescription = stringResource(
                                            if (settingsCategory != null) {
                                                R.string.settings
                                            } else {
                                                R.string.home
                                            }
                                        )
                                    )
                                }
                            }
                        )
                        screen is Screen.Details -> TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background
                            ),
                            title = {
                                Text(
                                    stringResource(R.string.details),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            navigationIcon = {
                                IconButton(onClick = { screen = Screen.Home }) {
                                    Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.home))
                                }
                            }
                        )
                    }
                },
                // No largo o FAB fica no lado da lista (Start, que
                // acompanha RTL junto com os painéis), não sobre o
                // detalhe; a lista já tem respiro inferior de 96dp.
                floatingActionButtonPosition = if (expandedListDetail) {
                    FabPosition.Start
                } else {
                    FabPosition.End
                },
                floatingActionButton = {
                    // Sem downloads, o estado vazio já tem o botão principal;
                    // FAB junto duplicava "Novo download" na mesma tela.
                    if (listVisible &&
                        (state.downloads.isNotEmpty() || state.torrents.isNotEmpty())
                    ) {
                        // derivedStateOf: colapso não invalida a
                        // composição a cada pixel de scroll.
                        val fabExpanded by remember {
                            derivedStateOf {
                                homeListState.firstVisibleItemIndex == 0 &&
                                    homeListState.firstVisibleItemScrollOffset < 24
                            }
                        }
                        ExtendedFloatingActionButton(
                            // Colapsa ao rolar a lista (só o ícone),
                            // expande no topo — padrão M3.
                            expanded = fabExpanded,
                            onClick = { showNew = true },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            shape = MaterialTheme.shapes.large,
                            icon = {
                                // Rótulo só colapsado: expandido o texto
                                // já nomeia (senão TalkBack anuncia 2x).
                                Icon(
                                    Icons.Filled.Add,
                                    contentDescription = if (fabExpanded) null else stringResource(R.string.new_download)
                                )
                            },
                            text = { Text(stringResource(R.string.new_download)) }
                        )
                    }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    val browserVisible = screen is Screen.Browser
                    if (browserOpened) {
                        Box(
                            Modifier.fillMaxSize()
                                .zIndex(if (browserVisible) 1f else 0f)
                                .alpha(if (browserVisible) 1f else 0f)
                                .then(
                                    if (browserVisible) {
                                        Modifier
                                    } else {
                                        // Oculto: sem acessibilidade. O
                                        // toque é barrado pela camada
                                        // irmã abaixo, não aqui: pai
                                        // consome no passe Main DEPOIS
                                        // dos filhos (botão invisível
                                        // clicaria antes) e consumir
                                        // movimento matava o arrasto
                                        // do drawer (bug 23/12/2026).
                                        Modifier.clearAndSetSemantics { }
                                    }
                                )
                        ) {
                            BrowserScreen(
                                vm = vm,
                                settings = state.settings,
                                onExitToHome = goHome,
                                onFeedback = feedback,
                                onFeedbackUrgent = feedbackUrgent,
                                onFeedbackAction = feedbackAction,
                                visible = browserVisible
                            )
                        }
                        if (!browserVisible) {
                            // Bloqueador entre o navegador oculto
                            // (z 0) e o conteúdo da tela (z 1): no
                            // passe Main ele recebe depois do
                            // conteúdo e antes do navegador, então
                            // consome só down/up que cairiam em
                            // botão/link invisível, sem tocar nos
                            // toques da Home. Movimento fica livre
                            // pro drawer reivindicar o arrasto da
                            // borda (DrawerGesturePolicy).
                            Box(
                                Modifier.fillMaxSize()
                                    .zIndex(0.5f)
                                    .pointerInput(Unit) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                awaitPointerEvent()
                                                    .changes
                                                    .forEach { change ->
                                                        if (
                                                            hiddenBrowserBlockerConsumes(
                                                                previousPressed =
                                                                    change.previousPressed,
                                                                pressed =
                                                                    change.pressed
                                                            )
                                                        ) {
                                                            change.consume()
                                                        }
                                                    }
                                            }
                                        }
                                    }
                            )
                        }
                    }
                    Box(
                        Modifier.fillMaxSize()
                            .zIndex(if (browserVisible) 0f else 1f)
                    ) {
                        when (val current = screen) {
                            is Screen.Home, is Screen.Details -> {
                                val selectedId =
                                    (current as? Screen.Details)?.id
                                if (expandedListDetail) {
                                    // Dois painéis: lista única à
                                    // esquerda (largura da policy),
                                    // detalhe à direita. Tocar num
                                    // item troca a seleção/painel;
                                    // sem seleção, painel vazio
                                    // honesto. Drawer, navegador e
                                    // configurações não mudam.
                                    Row(Modifier.fillMaxSize()) {
                                        Box(
                                            Modifier
                                                .width(
                                                    listPaneWidthDp(
                                                        windowWidthDp
                                                    ).dp
                                                )
                                                .fillMaxHeight()
                                        ) {
                                            HomeScreen(
                                                state = state,
                                                vm = vm,
                                                onOpenDetails = openDetails,
                                                onNewDownload = openNew,
                                                onOpenFile = openFile,
                                                listState = homeListState,
                                                detailSelectedKey = selectedId,
                                                dialogs = homeDialogs
                                            )
                                        }
                                        VerticalDivider(
                                            color = MaterialTheme
                                                .colorScheme.outlineVariant
                                        )
                                        DetailPane(
                                            state = state,
                                            vm = vm,
                                            selectedId = selectedId,
                                            onOpenFile = openFile,
                                            onClose = goHome,
                                            onFeedback = feedback,
                                            dialogState = detailDialogState,
                                            scrollState = detailScrollState,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                } else if (current is Screen.Home) {
                                    HomeScreen(
                                        state = state,
                                        vm = vm,
                                        onOpenDetails = openDetails,
                                        onNewDownload = openNew,
                                        onOpenFile = openFile,
                                        listState = homeListState,
                                        dialogs = homeDialogs
                                    )
                                } else if (selectedId != null) {
                                    DetailsScreen(
                                        state = state,
                                        vm = vm,
                                        itemKey = selectedId,
                                        onOpenFile = openFile,
                                        onBack = goHome,
                                        onFeedback = feedback,
                                        dialogState = detailDialogState,
                                        scrollState = detailScrollState
                                    )
                                }
                            }
                            is Screen.Browser -> Unit
                            is Screen.Settings -> SettingsScreen(
                                state = state,
                                vm = vm,
                                category = settingsCategory,
                                onOpenCategory = openCategory,
                                onChooseFolder = { folderLauncher.launch(null) },
                                onFeedback = feedback
                            )
                        }
                    }
                }
            }
        }

        // Diálogos içados da lista/detalhe: renderizados aqui,
        // fora do ramo largo/compacto, sobrevivem ao cruzamento
        // de breakpoint com checkbox/texto intactos.
        HomeDialogs(state = state, vm = vm, dialogs = homeDialogs)
        DetailDialogs(
            state = state,
            vm = vm,
            dialogState = detailDialogState,
            // Fora da área lista/detalhe (navegador/
            // configurações) o diálogo do detalhe não renderiza
            // nem sobrevive: DetailDialogs limpa o estado.
            inListDetailArea = screen is Screen.Home ||
                screen is Screen.Details,
            selectedDetailId = selectedDetailId,
            onBack = goHome
        )

        // Banner do clipboard: fora do navegador (não cobre a página),
        // escondido com drawer aberto ou captura desligada, e oferta
        // de link que já é download é CONSUMIDA (não fica travando as
        // próximas ofertas da sessão).
        val offer = clipboardOffer
        val existingKeys = state.existingDedupeKeys
        LaunchedEffect(
            offer, existingKeys, state.settings.clipboardCapture,
            state.loading
        ) {
            // Lista ainda carregando: não consome nem mostra (banner
            // de link já existente piscando era a corrida).
            // Captura desligada só ESCONDE (condição de exibição);
            // consumir registraria sessão sem decisão do usuário.
            if (offer != null && !state.loading &&
                offer.isExistingIn(existingKeys)
            ) {
                onClipboardConsume()
            }
        }
        if (offer != null && screen !is Screen.Browser && !state.loading &&
            drawerState.currentValue == DrawerValue.Closed &&
            drawerState.targetValue == DrawerValue.Closed &&
            state.settings.clipboardCapture &&
            !offer.isExistingIn(existingKeys)
        ) {
            // No largo com lista visível o banner fica sobre o
            // painel da lista, nunca sobre o detalhe.
            val bannerOnListPane = expandedListDetail && listVisible
            Box(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.navigationBars
                    ),
                contentAlignment = if (bannerOnListPane) {
                    androidx.compose.ui.Alignment.BottomStart
                } else {
                    androidx.compose.ui.Alignment.BottomCenter
                }
            ) {
                Box(
                    Modifier
                        .then(
                            if (bannerOnListPane) {
                                Modifier.width(
                                    listPaneWidthDp(windowWidthDp).dp
                                )
                            } else {
                                Modifier.fillMaxWidth()
                            }
                        )
                        .padding(
                            start = 16.dp, end = 16.dp, top = 16.dp,
                            // Acima do FAB das telas que têm um.
                            bottom = if (listVisible) {
                                96.dp
                            } else {
                                16.dp
                            }
                        )
                ) {
                    ClipboardOfferBanner(
                        link = offer,
                        onDownload = { onClipboardDownload(offer) },
                        onIgnore = {
                            vm.ignoreClipboardLink(offer.hash)
                            onClipboardIgnore(offer)
                        },
                        onDismiss = onClipboardDismiss
                    )
                }
            }
        }

        if (showImport) {
            ImportLinksSheet(
                initialText = importText,
                initialDeselectedHashes = importDeselectedHashes,
                initialTruncatedNotice = importTruncatedNotice,
                existingDedupeKeys = state.existingDedupeKeys,
                pendingFailedCount = pendingFailedLinks.size,
                onSaveState = { text, deselected, truncated ->
                    importText = text
                    importDeselectedHashes = deselected
                    importTruncatedNotice = truncated
                },
                onDismiss = { showImport = false },
                onAddHttpBatch = { urls ->
                    showImport = false
                    screen = Screen.Home
                    val generation = importGeneration
                    vm.addDownloadBatch(context, urls) { summary, failedUrls ->
                        if (!summary.isNullOrBlank()) feedback(summary)
                        val superseded = generation != importGeneration ||
                            showImport
                        if (superseded) {
                            // Usuário já abriu/editou outra importação:
                            // não sobrescreve nem força a folha; os
                            // falhos esperam na fila e entram na
                            // próxima abertura (dedupe + teto).
                            if (failedUrls.isNotEmpty()) {
                                pendingFailedLinks =
                                    (pendingFailedLinks + failedUrls)
                                        .distinct()
                                feedback(
                                    resources.getString(
                                        R.string.import_failed_queued,
                                        pendingFailedLinks.size
                                    )
                                )
                            }
                        } else if (failedUrls.isEmpty()) {
                            importText = ""
                            importDeselectedHashes = null
                            importTruncatedNotice = false
                        } else {
                            // Falha total/parcial não apaga a prévia:
                            // reabre só com os que falharam, para
                            // retry sem duplicar os que entraram.
                            val merge = com.deividpapps.fluxdl.data
                                .mergePendingFailed(
                                    "", failedUrls + pendingFailedLinks
                                )
                            importText = merge.text
                            pendingFailedLinks = merge.remainingPending
                            importDeselectedHashes = null
                            importTruncatedNotice = false
                            showImport = true
                        }
                    }
                },
                onOpenMagnet = { magnet ->
                    showImport = false
                    magnetRequest = magnet
                    screen = Screen.Home
                },
                onFeedback = feedback
            )
        }

        exportSnapshot?.let { exportText ->
            ExportLinksDialog(
                linkCount = exportText.count { it == '\n' } + 1,
                exportText = exportText,
                excludedTorrentCount = exportExcludedTorrents,
                excludedSegmentCount = exportExcludedSegments,
                onDismiss = { exportSnapshot = null },
                onFeedback = feedback
            )
        }

        if (showNew) {
            NewDownloadSheet(
                vm = vm,
                settings = state.settings,
                initialUrl = pendingTorrent ?: magnetRequest
                    ?: pendingUrl ?: "",
                onDismiss = {
                    showNew = false
                    onConsumePendingUrl()
                    onConsumePendingTorrent()
                    magnetRequest = null
                },
                onFeedback = feedback,
                cookieProvider = { url ->
                    try {
                        CookieManager.getInstance().getCookie(url)
                    } catch (_: Exception) {
                        null
                    }
                }
            )
        }
    }
}

/**
 * Painel de detalhe do layout largo: mesmo detalhe único de
 * sempre (HTTP/torrent/HLS/DASH), com cabeçalho próprio e botão
 * de fechar a seleção. Sem seleção, estado vazio honesto — nunca
 * um detalhe inventado nem o último item fantasma. Conteúdo com
 * largura máxima pra linha não esticar em tablet muito grande.
 */
@Composable
private fun DetailPane(
    state: FluxUiState,
    vm: FluxViewModel,
    selectedId: String?,
    onOpenFile: (UiDownload) -> Unit,
    onClose: () -> Unit,
    onFeedback: (String) -> Unit,
    dialogState: androidx.compose.runtime.MutableState<DetailDialogState?>,
    scrollState: ScrollState,
    modifier: Modifier = Modifier
) {
    Box(
        modifier.fillMaxHeight(),
        contentAlignment = androidx.compose.ui.Alignment.TopCenter
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                .widthIn(max = 880.dp)
                .fillMaxWidth()
        ) {
            if (selectedId != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, top = 8.dp, end = 8.dp),
                    verticalAlignment =
                        androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.details),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(
                                R.string.close_detail
                            )
                        )
                    }
                }
                Box(Modifier.weight(1f)) {
                    DetailsScreen(
                        state = state,
                        vm = vm,
                        itemKey = selectedId,
                        onOpenFile = onOpenFile,
                        onBack = onClose,
                        onFeedback = onFeedback,
                        dialogState = dialogState,
                        scrollState = scrollState
                    )
                }
            } else {
                EmptyState(
                    icon = Icons.Filled.Download,
                    title = stringResource(
                        R.string.detail_pane_empty_title
                    ),
                    description = stringResource(
                        R.string.detail_pane_empty_desc
                    ),
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun DrawerContent(
    activeCount: Int,
    categoryCounts: Map<DownloadCategory, Int>,
    pinned: List<UnifiedItem>,
    recent: List<UnifiedItem>,
    totalSpeedBps: Long,
    selectedCategory: DownloadCategory?,
    currentScreen: Screen,
    // Lista visível (Home ou detalhe no layout largo): Downloads/
    // categoria continuam marcados com o detalhe aberto ao lado.
    listVisible: Boolean = currentScreen is Screen.Home,
    onHome: () -> Unit,
    onBrowser: () -> Unit,
    onCategory: (DownloadCategory?) -> Unit,
    onPinned: () -> Unit = {},
    onOpenDetails: (String) -> Unit,
    onSettings: () -> Unit,
    onImportLinks: () -> Unit = {},
    onExportLinks: () -> Unit = {}
) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            IconTile(icon = Icons.Filled.Download, contentDescription = null, size = 48.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "FluxDL",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    stringResource(R.string.download_speed_total) + ": " +
                        com.deividpapps.fluxdl.data.formatSpeed(totalSpeedBps),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        NavigationDrawerItem(
            label = { Text(stringResource(R.string.downloads_section)) },
            icon = { Icon(Icons.Filled.Home, null) },
            badge = if (activeCount > 0) {
                {
                    Badge {
                        Text(activeCount.toString())
                    }
                }
            } else {
                null
            },
            selected = listVisible && selectedCategory == null,
            onClick = onHome
        )
        NavigationDrawerItem(
            label = { Text(stringResource(R.string.browser)) },
            icon = { Icon(Icons.Filled.Language, null) },
            selected = currentScreen is Screen.Browser,
            onClick = onBrowser
        )
        NavigationDrawerItem(
            label = { Text(stringResource(R.string.import_links)) },
            icon = { Icon(Icons.Filled.PlaylistAdd, null) },
            selected = false,
            onClick = onImportLinks
        )
        NavigationDrawerItem(
            label = { Text(stringResource(R.string.export_links)) },
            icon = { Icon(Icons.Filled.Share, null) },
            selected = false,
            onClick = onExportLinks
        )
        NavigationDrawerItem(
            label = { Text(stringResource(R.string.settings)) },
            icon = { Icon(Icons.Filled.Settings, null) },
            selected = currentScreen is Screen.Settings,
            onClick = onSettings
        )

        if (pinned.isNotEmpty()) {
            NavigationDrawerItem(
                label = { Text(stringResource(R.string.pinned)) },
                icon = {
                    Icon(
                        Icons.Filled.Star,
                        null
                    )
                },
                badge = {
                    Text(
                        pinned.size.toString(),
                        style = MaterialTheme.typography.labelMedium
                    )
                },
                selected = false,
                onClick = onPinned
            )
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.categories),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        DownloadCategory.entries.forEach { category ->
            val count = categoryCounts[category] ?: 0
            NavigationDrawerItem(
                label = { Text(stringResource(categoryLabelRes(category))) },
                icon = {
                    Icon(
                        categoryIcon(category), null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                badge = if (count > 0) {
                    { Text(count.toString(), style = MaterialTheme.typography.labelMedium) }
                } else {
                    null
                },
                selected = listVisible && selectedCategory == category,
                onClick = { onCategory(category) }
            )
        }

        if (pinned.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.pinned),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            pinned.forEach { download ->
                NavigationDrawerItem(
                    label = {
                        Text(
                            download.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    icon = {
                        Icon(
                            categoryIcon(download.category), null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    badge = {
                        Icon(
                            statusIcon(download.status),
                            contentDescription = stringResource(statusResId(download.status)),
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    selected = currentScreen is Screen.Details &&
                        currentScreen.id == download.key,
                    onClick = { onOpenDetails(download.key) }
                )
            }
        }

        if (recent.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.recent),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            recent.forEach { download ->
                NavigationDrawerItem(
                    label = {
                        Text(
                            download.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    icon = {
                        Icon(
                            categoryIcon(download.category), null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    badge = {
                        Icon(
                            statusIcon(download.status),
                            contentDescription = stringResource(statusResId(download.status)),
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    selected = currentScreen is Screen.Details &&
                        currentScreen.id == download.key,
                    onClick = { onOpenDetails(download.key) }
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
