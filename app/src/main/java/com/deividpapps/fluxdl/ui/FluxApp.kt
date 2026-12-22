package com.deividpapps.fluxdl.ui

import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.deividpapps.fluxdl.R
import com.deividpapps.fluxdl.data.DownloadCategory
import com.deividpapps.fluxdl.data.EmptyDownloadRepository
import com.deividpapps.fluxdl.data.OutputTargets
import com.deividpapps.fluxdl.data.SettingsStore
import com.deividpapps.fluxdl.data.UiDownload
import com.deividpapps.fluxdl.service.DownloadRuntime
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data object Browser : Screen
    data object Settings : Screen
    data class Details(val id: String) : Screen
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FluxAppRoute(
    pendingUrl: String?,
    onConsumePendingUrl: () -> Unit
) {
    val context = LocalContext.current
    val repo = remember {
        DownloadRuntime.init(context)
        DownloadRuntime.repository() ?: EmptyDownloadRepository()
    }
    val store = remember {
        DownloadRuntime.settingsStore ?: SettingsStore(context).also {
            // settingsStore é único no runtime; este fallback só evita nulo.
        }
    }
    val vm: FluxViewModel = viewModel(
        factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return FluxViewModel(repo, store) as T
            }
        }
    )
    val state by vm.state.collectAsStateWithLifecycle()

    FluxTheme(settings = state.settings) {
        if (DownloadRuntime.engine == null) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().padding(28.dp)) {
                    Text(
                        stringResource(R.string.engine_unavailable),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.engine_unavailable_desc),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            return@FluxTheme
        }

        var screen by remember { mutableStateOf<Screen>(Screen.Home) }
        var browserTitle by remember { mutableStateOf("") }
        var browserCanGoBack by remember { mutableStateOf(false) }
        var browserBackRequest by remember { mutableIntStateOf(0) }
        var showNew by remember { mutableStateOf(false) }
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val snackbarHost = remember { SnackbarHostState() }
        val targets = remember { OutputTargets(context) }

        // Pasta SAF opcional (Configurações -> Armazenamento).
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
                }
                vm.updateSettings { it.copy(safTreeUri = uri.toString()) }
            }
        }

        fun openDownloadFile(download: UiDownload) {
            val uri = targets.openableUri(download.outputUri, download.outputPath) ?: return
            val ext = download.fileName.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                context.startActivity(Intent.createChooser(intent, download.fileName))
            } catch (_: Exception) {
            }
        }

        LaunchedEffect(pendingUrl) {
            if (!pendingUrl.isNullOrBlank()) showNew = true
        }
        LaunchedEffect(state.message) {
            val msg = state.message
            if (!msg.isNullOrBlank()) {
                snackbarHost.showSnackbar(msg)
                vm.clearMessage()
            }
        }

        BackHandler(enabled = screen !is Screen.Home) {
            browserCanGoBack = false
            screen = Screen.Home
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(modifier = Modifier.width(300.dp)) {
                    DrawerContent(
                        state = state,
                        onHome = {
                            vm.setCategory(null)
                            screen = Screen.Home
                            scope.launch { drawerState.close() }
                        },
                        onCategory = { category ->
                            vm.setCategory(category)
                            screen = Screen.Home
                            scope.launch { drawerState.close() }
                        },
                        onBrowser = {
                            browserTitle = ""
                            browserCanGoBack = false
                            browserBackRequest = 0
                            screen = Screen.Browser
                            scope.launch { drawerState.close() }
                        },
                        onOpenDetails = { id ->
                            screen = Screen.Details(id)
                            scope.launch { drawerState.close() }
                        },
                        onSettings = {
                            screen = Screen.Settings
                            scope.launch { drawerState.close() }
                        }
                    )
                }
            }
        ) {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHost) },
                topBar = {
                    when (val current = screen) {
                        is Screen.Home -> TopAppBar(
                            title = { Text("FluxDL", fontWeight = FontWeight.Bold) },
                            navigationIcon = {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Filled.Menu, contentDescription = stringResource(R.string.home))
                                }
                            },
                            actions = {
                                IconButton(
                                    onClick = {
                                        browserTitle = ""
                                        browserCanGoBack = false
                                        browserBackRequest = 0
                                        screen = Screen.Browser
                                    }
                                ) {
                                    Icon(
                                        Icons.Filled.Language,
                                        contentDescription = stringResource(R.string.browser)
                                    )
                                }
                                IconButton(onClick = { screen = Screen.Settings }) {
                                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                                }
                            }
                        )
                        is Screen.Browser -> TopAppBar(
                            title = {
                                val shown = if (browserTitle.isBlank()) {
                                    stringResource(R.string.browser)
                                } else {
                                    browserTitle
                                }
                                Text(
                                    text = shown,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            navigationIcon = {
                                IconButton(
                                    onClick = {
                                        if (browserCanGoBack) {
                                            browserBackRequest++
                                        } else {
                                            screen = Screen.Home
                                        }
                                    }
                                ) {
                                    Icon(
                                        Icons.Filled.ArrowBack,
                                        contentDescription = if (browserCanGoBack) {
                                            stringResource(R.string.browser_back)
                                        } else {
                                            stringResource(R.string.home)
                                        }
                                    )
                                }
                            }
                        )
                        is Screen.Settings -> TopAppBar(
                            title = { Text(stringResource(R.string.settings)) },
                            navigationIcon = {
                                IconButton(onClick = { screen = Screen.Home }) {
                                    Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.home))
                                }
                            }
                        )
                        is Screen.Details -> TopAppBar(
                            title = { Text(stringResource(R.string.details)) },
                            navigationIcon = {
                                IconButton(onClick = { screen = Screen.Home }) {
                                    Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.home))
                                }
                            }
                        )
                    }
                },
                floatingActionButton = {
                    if (screen is Screen.Home) {
                        FloatingActionButton(
                            onClick = { showNew = true },
                            containerColor = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.new_download))
                        }
                    }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    when (val current = screen) {
                        is Screen.Home -> HomeScreen(
                            state = state,
                            vm = vm,
                            onOpenDetails = { screen = Screen.Details(it) },
                            onNewDownload = { showNew = true },
                            onOpenFile = { openDownloadFile(it) }
                        )
                        is Screen.Browser -> BrowserScreen(
                            vm = vm,
                            settings = state.settings,
                            backRequest = browserBackRequest,
                            onCanGoBackChange = { browserCanGoBack = it },
                            onPageTitleChange = { browserTitle = it }
                        )
                        is Screen.Settings -> SettingsScreen(
                            state = state,
                            vm = vm,
                            onChooseFolder = { folderLauncher.launch(null) }
                        )
                        is Screen.Details -> DetailsScreen(
                            state = state,
                            vm = vm,
                            downloadId = current.id,
                            onOpenFile = { openDownloadFile(it) }
                        )
                    }
                }
            }
        }

        if (showNew) {
            NewDownloadSheet(
                vm = vm,
                settings = state.settings,
                initialUrl = pendingUrl ?: "",
                onDismiss = {
                    showNew = false
                    onConsumePendingUrl()
                },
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

@Composable
private fun DrawerContent(
    state: FluxUiState,
    onHome: () -> Unit,
    onBrowser: () -> Unit,
    onCategory: (DownloadCategory?) -> Unit,
    onOpenDetails: (String) -> Unit,
    onSettings: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Text("FluxDL", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.speed_total) + ": " +
                com.deividpapps.fluxdl.data.formatSpeed(state.totalSpeedBps),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(Modifier.height(16.dp))

        NavigationDrawerItem(
            label = { Text(stringResource(R.string.home)) },
            icon = { Icon(Icons.Filled.Home, null) },
            selected = state.category == null,
            onClick = onHome
        )
        NavigationDrawerItem(
            label = { Text(stringResource(R.string.browser)) },
            icon = { Icon(Icons.Filled.Language, null) },
            selected = false,
            onClick = onBrowser
        )
        NavigationDrawerItem(
            label = { Text(stringResource(R.string.settings)) },
            icon = { Icon(Icons.Filled.Settings, null) },
            selected = false,
            onClick = onSettings
        )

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
            NavigationDrawerItem(
                label = { Text(stringResource(categoryLabelRes(category))) },
                icon = {
                    Icon(
                        categoryIcon(category), null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                selected = state.category == category,
                onClick = { onCategory(category) }
            )
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.pinned),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        val pinned = state.downloads.filter { it.id in state.settings.pinnedIds }
        if (pinned.isEmpty()) {
            Text(
                stringResource(R.string.no_pinned),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            pinned.forEach { download ->
                NavigationDrawerItem(
                    label = {
                        Text(download.fileName, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    },
                    selected = false,
                    onClick = { onOpenDetails(download.id) }
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.recent),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        state.downloads.sortedByDescending { it.createdAtMs }.take(6).forEach { download ->
            NavigationDrawerItem(
                label = {
                    Text(download.fileName, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                },
                selected = false,
                onClick = { onOpenDetails(download.id) }
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}
