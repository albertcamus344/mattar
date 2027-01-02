package com.mattar.app.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mattar.app.MainActivity
import com.mattar.app.R
import com.mattar.app.designsystem.components.LoadingOverlay
import com.mattar.app.designsystem.components.LocalThumbnailPathProvider
import com.mattar.app.designsystem.components.LocalThumbnailRequester
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarAlertDialog
import com.mattar.app.designsystem.components.MattarBottomBar
import com.mattar.app.designsystem.components.MattarNavigationRail
import com.mattar.app.designsystem.components.MattarOutlinedTextField
import com.mattar.app.designsystem.components.MoveToFolderSheet
import com.mattar.app.designsystem.components.ThumbnailPathProvider
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.designsystem.theme.MattarTheme
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.create.CameraScannerSheet
import com.mattar.app.features.create.CreateScreen
import com.mattar.app.features.create.ScanDraftRecoveryDialog
import com.mattar.app.features.home.HomeScreen
import com.mattar.app.features.library.FilesImportFab
import com.mattar.app.features.library.FilesScreen
import com.mattar.app.features.search.GlobalSearchSheet
import com.mattar.app.features.settings.ProfileSettingsSheet
import com.mattar.app.features.shareFile
import com.mattar.app.features.tools.ToolDocumentPickerCatalog
import com.mattar.app.features.tools.ToolDocumentPickerHost
import com.mattar.app.features.tools.ToolboxSheetHost
import com.mattar.app.features.tools.ToolsScreen
import com.mattar.app.features.tools.rememberToolboxSheetHostState
import com.mattar.app.features.viewer.ViewerScreen
import com.mattar.app.model.AppTab
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import kotlinx.coroutines.launch

fun AppTab.route(): String = when (this) {
    AppTab.Home -> "home"
    AppTab.Create -> "create"
    AppTab.Files -> "files"
    AppTab.Tools -> "tools"
}

fun tabForRoute(route: String?): AppTab = when (route) {
    "create" -> AppTab.Create
    "files" -> AppTab.Files
    "tools" -> AppTab.Tools
    else -> AppTab.Home
}

internal fun parseEditorMode(modeName: String?): EditorMode =
    modeName?.let { runCatching { EditorMode.valueOf(it) }.getOrNull() } ?: EditorMode.Edit

fun editorRoute(
    docId: String,
    mode: EditorMode = EditorMode.Edit,
    initialPage: Int = -1,
    searchQuery: String = "",
): String {
    val params = buildList {
        if (initialPage > 0 || (initialPage == 0 && searchQuery.isNotBlank())) add("initialPage=$initialPage")
        if (searchQuery.isNotBlank()) add("searchQuery=${android.net.Uri.encode(searchQuery)}")
    }
    return if (params.isEmpty()) {
        "editor/$docId/${mode.name}"
    } else {
        "editor/$docId/${mode.name}?${params.joinToString("&")}"
    }
}

@Composable
fun MattarApp(
    vm: AppViewModel = viewModel(),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val documents by vm.documents.collectAsStateWithLifecycle()
    val userProfile by vm.userProfile.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val busyStatus by vm.busyStatus.collectAsStateWithLifecycle()
    val libraryLoaded by vm.libraryLoaded.collectAsStateWithLifecycle()
    val passwordPrompt by vm.passwordPrompt.collectAsStateWithLifecycle()
    val pendingExternalShare by vm.pendingExternalShare.collectAsStateWithLifecycle()
    val pendingDuplicateImport by vm.pendingDuplicateImport.collectAsStateWithLifecycle()
    val pendingCrashRecovery by vm.pendingCrashRecovery.collectAsStateWithLifecycle()
    var dismissedCrashRecoveryPath by remember { mutableStateOf<String?>(null) }
    val pendingSharedImages by vm.pendingSharedImages.collectAsStateWithLifecycle()
    val pendingScanDraft by vm.pendingScanDraft.collectAsStateWithLifecycle()
    var dismissedScanDraftId by remember { mutableStateOf<String?>(null) }

    var pendingScanExportCancelHook by remember { mutableStateOf<(() -> Unit)?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        pendingScanExportCancelHook = null
        vm.executePendingNotificationAction()
    }

    fun runWithNotificationCheck(
        stagePending: () -> Unit,
        executeImmediately: () -> Unit,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted && !vm.prefsStore.notificationPromptShown.value) {
                vm.prefsStore.markNotificationPromptShown()
                stagePending()
                val launched = runCatching {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }.isSuccess
                if (!launched) {
                    pendingScanExportCancelHook = null
                    vm.clearPendingNotificationAction()
                    executeImmediately()
                }
                return
            }
        }
        executeImmediately()
    }

    MattarTheme(
        themeMode = userProfile.themeMode,
        useDynamicColor = userProfile.useDynamicColor,
        accentPalette = userProfile.accentPalette,
        reduceMotion = userProfile.reduceMotion,
    ) {
        val thumbnailPathProvider = remember(vm) { ThumbnailPathProvider(vm.thumbnailPaths) }
        CompositionLocalProvider(
            LocalThumbnailRequester provides vm::requestThumbnailIfMissing,
            LocalThumbnailPathProvider provides thumbnailPathProvider,
        ) {
            var rootActiveToolPicker by rememberSaveable { mutableStateOf<String?>(null) }
            val rootToolboxHostState = rememberToolboxSheetHostState(
                documents = documents,
                libraryLoaded = libraryLoaded,
            )

            val topLevelRoutes = remember { setOf("home", "create", "files", "tools") }
            var filesFabAction by remember { mutableStateOf<(() -> Unit)?>(null) }

            val nav = rememberNavController()
            val scope = rememberCoroutineScope()
            val snackbar = remember { SnackbarHostState() }
            val backStack by nav.currentBackStackEntryAsState()
            val visibleEntries by nav.visibleEntries.collectAsStateWithLifecycle()
            val route = backStack?.destination?.route
            val showBottomBar = route == null || (
                !route.startsWith("editor/") &&
                    route != "settings" &&
                    route != "search" &&
                    route != "scanner"
            )
            val allVisibleAreTopLevel = visibleEntries.isEmpty() ||
                visibleEntries.all { it.destination.route in topLevelRoutes }

            fun openDocument(
                doc: PdfDocument,
                mode: EditorMode = userProfile.defaultEditorMode,
                initialPage: Int = -1,
                searchQuery: String = "",
            ) {
                nav.navigate(editorRoute(doc.id, mode, initialPage, searchQuery)) {
                    launchSingleTop = true
                }
            }

            fun message(text: String) {
                vm.notify(text)
            }

            LaunchedEffect(Unit) {
                var activeSnackbarJob: kotlinx.coroutines.Job? = null
                vm.snackbarEvents.collect { event ->
                    activeSnackbarJob?.cancel()
                    snackbar.currentSnackbarData?.dismiss()
                    activeSnackbarJob = launch {
                        val result = snackbar.showSnackbar(
                            message = event.message,
                            actionLabel = event.actionLabel,
                            withDismissAction = event.actionLabel != null,
                            duration = if (event.actionLabel != null) {
                                SnackbarDuration.Long
                            } else {
                                SnackbarDuration.Short
                            },
                        )
                        if (result == SnackbarResult.ActionPerformed) {
                            event.onAction?.invoke()
                        }
                    }
                }
            }

            LaunchedEffect(Unit) {
                vm.openDocumentEvents.collect { doc ->
                    openDocument(doc)
                }
            }

            LaunchedEffect(pendingSharedImages) {
                val batch = vm.consumePendingSharedImages() ?: return@LaunchedEffect
                rootToolboxHostState.openImagePdf(
                    initialUris = batch.uris,
                    stagedBatchDirPath = batch.batchDir.absolutePath,
                )
            }

            val activeSystemSave by vm.activeSystemSave.collectAsStateWithLifecycle()

            val systemSavePdfLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/pdf"),
            ) { targetUri ->
                vm.onSystemSavePdfResult(
                    targetUri = targetUri,
                    defaultMode = userProfile.defaultEditorMode,
                    onOpenDocument = { doc, mode -> openDocument(doc, mode) },
                )
            }

            val systemSaveTreeLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocumentTree(),
            ) { treeUri ->
                vm.onSystemSaveTreeResult(
                    treeUri = treeUri,
                    defaultMode = userProfile.defaultEditorMode,
                    onOpenDocument = { doc, mode -> openDocument(doc, mode) },
                )
            }

            LaunchedEffect(activeSystemSave) {
                val next = activeSystemSave ?: return@LaunchedEffect
                if (next.launchDispatched) return@LaunchedEffect
                vm.markActiveSystemSaveDispatched()
                val launched = if (next.docIds.size == 1) {
                    val suggested = next.suggestedFileName ?: "Document.pdf"
                    runCatching { systemSavePdfLauncher.launch(suggested) }.isSuccess
                } else {
                    runCatching { systemSaveTreeLauncher.launch(null) }.isSuccess
                }
                if (!launched) {
                    vm.onSystemSaveLaunchFailed(
                        defaultMode = userProfile.defaultEditorMode,
                        onOpenDocument = { doc, mode -> openDocument(doc, mode) },
                    )
                }
            }

            val importLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri != null) {
                    val writable = MainActivity.takePersistableUriPermissionAndCheckWritable(context, uri)
                    scope.launch {
                        val doc = vm.importAndOpen(uri, sourceWritable = writable)
                        if (doc != null) openDocument(doc)
                    }
                }
            }

            fun launchSharedTool(key: String) {
                when (key) {
                    "search" -> nav.navigate("search") { launchSingleTop = true }
                    "settings", "profile" -> nav.navigate("settings") { launchSingleTop = true }
                    "scan" -> nav.navigate("scanner") { launchSingleTop = true }
                    "image_pdf" -> {
                        vm.prefsStore.recordToolUsed(key)
                        rootToolboxHostState.openImagePdf()
                    }
                    in ToolDocumentPickerCatalog.documentBackedToolKeys -> {
                        vm.prefsStore.recordToolUsed(key)
                        rootActiveToolPicker = key
                    }
                    else -> {
                        vm.prefsStore.recordToolUsed(key)
                        nav.navigate(AppTab.Tools.route()) {
                            popUpTo(nav.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                }
            }

            fun handleToolAction(key: String) {
                launchSharedTool(key)
            }

            fun selectTopTab(tab: AppTab) {
                val targetRoute = tab.route()
                val liveRoute = nav.currentDestination?.route
                if (liveRoute == targetRoute) return
                nav.navigate(targetRoute) {
                    popUpTo(nav.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useNavigationRail = maxWidth >= 600.dp
                val showRootBottomBar = showBottomBar && !useNavigationRail && allVisibleAreTopLevel
                val showEmbeddedBottomBar = !useNavigationRail && !showRootBottomBar
                val activeFilesFabAction = if (route == "files") filesFabAction else null

                Scaffold(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (busy) {
                                Modifier.semantics { hideFromAccessibility() }
                            } else {
                                Modifier
                            },
                        ),
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    floatingActionButton = {
                        if (activeFilesFabAction != null) {
                            FilesImportFab(
                                onClick = activeFilesFabAction,
                                modifier = Modifier
                                    .then(
                                        if (useNavigationRail) {
                                            Modifier.navigationBarsPadding()
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .windowInsetsPadding(
                                        WindowInsets.displayCutout.only(WindowInsetsSides.End),
                                    ),
                            )
                        }
                    },
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier
                                .then(
                                    if (activeFilesFabAction == null && (!showRootBottomBar || useNavigationRail)) {
                                        Modifier.navigationBarsPadding()
                                    } else {
                                        Modifier
                                    },
                                )
                                .imePadding()
                                .windowInsetsPadding(
                                    WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal),
                                ),
                        ) { data ->
                            val scheme = MaterialTheme.colorScheme
                            Snackbar(
                                snackbarData = data,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                shape = MaterialTheme.shapes.medium,
                                containerColor = scheme.inverseSurface,
                                contentColor = scheme.inverseOnSurface,
                                actionColor = scheme.inversePrimary,
                                dismissActionContentColor = scheme.inverseOnSurface.copy(alpha = 0.72f),
                            )
                        }
                    },
                    bottomBar = {
                        if (showRootBottomBar) {
                            MattarBottomBar(
                                selected = tabForRoute(route),
                                onSelect = ::selectTopTab,
                            )
                        }
                    },
                ) { padding ->
                    val navMotion = MaterialTheme.motionScheme
                    val navEffectsFast = navMotion.fastEffectsSpec<Float>()
                    val reducedMotion = LocalReducedMotion.current
                    val showNavigationRail = showBottomBar && useNavigationRail
                    val layoutDir = LocalLayoutDirection.current
                    val rootBottomBarPad = if (showRootBottomBar) {
                        padding.calculateBottomPadding()
                    } else {
                        0.dp
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                start = padding.calculateStartPadding(layoutDir),
                                top = padding.calculateTopPadding(),
                                end = padding.calculateEndPadding(layoutDir),
                            ),
                    ) {
                        AnimatedVisibility(
                            visible = showNavigationRail,
                            enter = MattarMotion.enter(
                                reducedMotion,
                                expandHorizontally(animationSpec = navMotion.defaultSpatialSpec()) +
                                    fadeIn(navEffectsFast),
                            ),
                            exit = MattarMotion.exit(
                                reducedMotion,
                                shrinkHorizontally(animationSpec = navMotion.fastSpatialSpec()) +
                                    fadeOut(navEffectsFast),
                            ),
                        ) {
                            MattarNavigationRail(
                                selected = tabForRoute(route),
                                onSelect = ::selectTopTab,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxSize()
                                .windowInsetsPadding(
                                    WindowInsets.displayCutout.only(
                                        navHostDisplayCutoutSides(showNavigationRail),
                                    ),
                                )
                                .windowInsetsPadding(
                                    WindowInsets.navigationBars.only(
                                        navHostNavigationBarSides(showNavigationRail),
                                    ),
                                )
                                .semantics {
                                    isTraversalGroup = true
                                    traversalIndex = 0f
                                },
                        ) {
                            NavHost(
                                navController = nav,
                                startDestination = "home",
                                modifier = Modifier.fillMaxSize(),
                                enterTransition = {
                                    val fromTop = initialState.destination.route in topLevelRoutes
                                    val toTop = targetState.destination.route in topLevelRoutes
                                    if (fromTop && toTop) {
                                        MattarMotion.PredictiveBack.tabEnterTransition(reducedMotion)
                                    } else {
                                        MattarMotion.PredictiveBack.enterTransition(reducedMotion)
                                    }
                                },
                                exitTransition = {
                                    val fromTop = initialState.destination.route in topLevelRoutes
                                    val toTop = targetState.destination.route in topLevelRoutes
                                    if (fromTop && toTop) {
                                        MattarMotion.PredictiveBack.tabExitTransition(reducedMotion)
                                    } else {
                                        MattarMotion.PredictiveBack.exitTransition(reducedMotion)
                                    }
                                },
                                popEnterTransition = {
                                    val fromTop = initialState.destination.route in topLevelRoutes
                                    val toTop = targetState.destination.route in topLevelRoutes
                                    if (fromTop && toTop) {
                                        MattarMotion.PredictiveBack.tabEnterTransition(reducedMotion)
                                    } else {
                                        MattarMotion.PredictiveBack.popEnterTransition(reducedMotion)
                                    }
                                },
                                popExitTransition = {
                                    val fromTop = initialState.destination.route in topLevelRoutes
                                    val toTop = targetState.destination.route in topLevelRoutes
                                    if (fromTop && toTop) {
                                        MattarMotion.PredictiveBack.tabExitTransition(reducedMotion)
                                    } else {
                                        MattarMotion.PredictiveBack.popExitTransition(reducedMotion)
                                    }
                                },
                            ) {
                                composable("home") {
                                    RouteSurface {
                                        TopLevelRouteChrome(
                                            tab = AppTab.Home,
                                            showEmbeddedBottomBar = showEmbeddedBottomBar,
                                            rootBottomBarPadding = rootBottomBarPad,
                                        ) {
                                            HomeScreen(
                                                vm = vm,
                                                documents = documents,
                                                onOpenDocument = { openDocument(it) },
                                                onOpenDocumentWithMode = { doc, mode -> openDocument(doc, mode) },
                                                onTool = ::handleToolAction,
                                                onLaunchTool = ::launchSharedTool,
                                                toolboxHostState = rootToolboxHostState,
                                                onToggleFavorite = vm::toggleFavorite,
                                                onDuplicate = vm::duplicateDocument,
                                                onDelete = vm::deleteDocument,
                                                onMergeDocuments = { docs ->
                                                    runWithNotificationCheck(
                                                        stagePending = { vm.stagePendingMergeAction(docs) },
                                                        executeImmediately = { vm.executeMergeQuickAction(docs) },
                                                    )
                                                },
                                                onCompressDocument = { doc ->
                                                    runWithNotificationCheck(
                                                        stagePending = { vm.stagePendingCompressAction(doc) },
                                                        executeImmediately = { vm.executeCompressQuickAction(doc) },
                                                    )
                                                },
                                                onSearchClick = { nav.navigate("search") { launchSingleTop = true } },
                                                onProfileClick = { nav.navigate("settings") { launchSingleTop = true } },
                                                isLoading = !libraryLoaded,
                                                onOpenPdf = { importLauncher.launch(arrayOf("application/pdf")) },
                                                onScanDocument = { nav.navigate("scanner") { launchSingleTop = true } },
                                            )
                                        }
                                    }
                                }
                                composable("create") {
                                    RouteSurface {
                                        TopLevelRouteChrome(
                                            tab = AppTab.Create,
                                            showEmbeddedBottomBar = showEmbeddedBottomBar,
                                            rootBottomBarPadding = rootBottomBarPad,
                                        ) {
                                            CreateScreen(
                                                onBlankPage = {
                                                    scope.launch {
                                                        val doc = vm.createBlankNow()
                                                        if (doc != null) openDocument(doc) else message(resources.getString(R.string.nav_create_document_failed))
                                                    }
                                                },
                                                onImages = { uris ->
                                                    if (uris.isNotEmpty()) {
                                                        rootToolboxHostState.openImagePdf(uris)
                                                    }
                                                },
                                                onOpenScanner = { nav.navigate("scanner") { launchSingleTop = true } },
                                                onLaunchTool = ::launchSharedTool,
                                                defaultPageSize = userProfile.defaultPageSize,
                                                onCreateTemplateWithOptions = { template, options ->
                                                    scope.launch {
                                                        val doc = vm.createTemplateNow(
                                                            template = template,
                                                            pageCount = options.pageCount,
                                                            pageSize = options.pageSize,
                                                            isLandscape = options.isLandscape,
                                                            customTitle = options.title,
                                                        )
                                                        if (doc != null) openDocument(doc) else message(resources.getString(R.string.nav_create_document_failed))
                                                    }
                                                },
                                                onSearchClick = { nav.navigate("search") { launchSingleTop = true } },
                                                onProfileClick = { nav.navigate("settings") { launchSingleTop = true } },
                                            )
                                        }
                                    }
                                }
                                composable("files") {
                                    RouteSurface {
                                        TopLevelRouteChrome(
                                            tab = AppTab.Files,
                                            showEmbeddedBottomBar = showEmbeddedBottomBar,
                                            rootBottomBarPadding = rootBottomBarPad,
                                        ) {
                                            FilesScreen(
                                                vm = vm,
                                                documents = documents,
                                                onOpenDocument = { openDocument(it) },
                                                onToggleFavorite = vm::toggleFavorite,
                                                onDuplicate = vm::duplicateDocument,
                                                onDelete = vm::deleteDocument,
                                                onSearchClick = { nav.navigate("search") { launchSingleTop = true } },
                                                onProfileClick = { nav.navigate("settings") { launchSingleTop = true } },
                                                isLoading = !libraryLoaded,
                                                onOpenPdf = { importLauncher.launch(arrayOf("application/pdf")) },
                                                onScanDocument = { nav.navigate("scanner") { launchSingleTop = true } },
                                                onRegisterFabAction = { filesFabAction = it },
                                                toolboxHostState = rootToolboxHostState,
                                            )
                                        }
                                    }
                                }
                                composable("tools") {
                                    RouteSurface {
                                        TopLevelRouteChrome(
                                            tab = AppTab.Tools,
                                            showEmbeddedBottomBar = showEmbeddedBottomBar,
                                            rootBottomBarPadding = rootBottomBarPad,
                                        ) {
                                            ToolsScreen(
                                                vm = vm,
                                                documents = documents,
                                                onOpenDocumentWithMode = { doc, mode -> openDocument(doc, mode) },
                                                onMergeDocuments = { docs ->
                                                    runWithNotificationCheck(
                                                        stagePending = { vm.stagePendingMergeAction(docs) },
                                                        executeImmediately = { vm.executeMergeQuickAction(docs) },
                                                    )
                                                },
                                                onCompressDocument = { doc ->
                                                    runWithNotificationCheck(
                                                        stagePending = { vm.stagePendingCompressAction(doc) },
                                                        executeImmediately = { vm.executeCompressQuickAction(doc) },
                                                    )
                                                },
                                                onSplitDocument = { doc ->
                                                    runWithNotificationCheck(
                                                        stagePending = { vm.stagePendingSplitAction(doc) },
                                                        executeImmediately = { vm.executeSplitQuickAction(doc) },
                                                    )
                                                },
                                                onRedactDocument = { doc ->
                                                    vm.setEditTool(EditTool.Redact)
                                                    openDocument(doc, EditorMode.Edit)
                                                },
                                                onTool = ::handleToolAction,
                                                onLaunchTool = ::launchSharedTool,
                                                onSearchClick = { nav.navigate("search") { launchSingleTop = true } },
                                                onProfileClick = { nav.navigate("settings") { launchSingleTop = true } },
                                            )
                                        }
                                    }
                                }
                                composable("search") {
                                    RouteSurface {
                                        val searchIndexRevision by vm.store.searchIndexRevision.collectAsStateWithLifecycle()
                                        val searchIndexSyncState by vm.store.searchIndexSyncState.collectAsStateWithLifecycle()
                                        val customFolders by vm.customFolders.collectAsStateWithLifecycle()
                                        var moveToFolderTarget by remember { mutableStateOf<PdfDocument?>(null) }
                                        GlobalSearchSheet(
                                            documents = documents,
                                            onSearchDeepContent = { q ->
                                                vm.store.searchDocumentsDeepSuspend(
                                                    query = q,
                                                    syncBeforeSearch = false,
                                                    allowSubstringFallback = false,
                                                )
                                            },
                                            onSubmitDeepContentSearch = { q ->
                                                vm.store.searchDocumentsDeepSuspend(
                                                    query = q,
                                                    syncBeforeSearch = false,
                                                    allowSubstringFallback = true,
                                                )
                                            },
                                            searchIndexRevision = searchIndexRevision,
                                            searchIndexSyncState = searchIndexSyncState,
                                            onOpenSearch = { vm.store.scheduleLibraryIndexSync() },
                                            onRetrySearchIndex = { vm.store.scheduleLibraryIndexSync() },
                                            onOpenDocument = { doc -> openDocument(doc) },
                                            onOpenDocumentAtPage = { doc, pageIndex ->
                                                openDocument(doc, initialPage = pageIndex)
                                            },
                                            onOpenDocumentAtPageWithQuery = { doc, pageIndex, q ->
                                                openDocument(doc, initialPage = pageIndex, searchQuery = q)
                                            },
                                            onLaunchTool = { key ->
                                                handleToolAction(key)
                                            },
                                            onToggleFavorite = vm::toggleFavorite,
                                            onDuplicate = vm::duplicateDocument,
                                            onDelete = vm::deleteDocument,
                                            onShare = { doc -> shareFile(context, doc.file, resources.getString(R.string.nav_share_chooser_title, doc.name)) },
                                            onRename = vm::renameDocument,
                                            onMoveToFolder = { doc -> moveToFolderTarget = doc },
                                            onExportAs = { doc -> rootToolboxHostState.openConvert(doc) },
                                            onCompress = { doc -> rootToolboxHostState.openCompress(doc) },
                                            onProtect = { doc -> rootToolboxHostState.openProtect(doc) },
                                            onDismiss = { nav.popBackStack() },
                                        )
                                        moveToFolderTarget?.let { target ->
                                            MoveToFolderSheet(
                                                targetDocuments = listOf(target),
                                                allDocuments = documents,
                                                customFolders = customFolders,
                                                onSelectFolder = { folderName ->
                                                    vm.moveDocumentToFolder(target, folderName)
                                                    moveToFolderTarget = null
                                                },
                                                onCreateFolder = { name -> vm.addFolder(name) },
                                                onDismiss = { moveToFolderTarget = null },
                                            )
                                        }
                                    }
                                }
                                composable("settings") {
                                    RouteSurface {
                                        val savedSignatures by vm.sigStore.signaturesFlow.collectAsStateWithLifecycle()
                                        val homeGrid by vm.prefsStore.homeGridView.collectAsStateWithLifecycle()
                                        val filesGrid by vm.prefsStore.filesGridView.collectAsStateWithLifecycle()
                                        ProfileSettingsSheet(
                                            profile = userProfile,
                                            savedSignatures = savedSignatures,
                                            homeGridView = homeGrid,
                                            filesGridView = filesGrid,
                                            onSetHomeGridView = { vm.prefsStore.setHomeGridView(it) },
                                            onSetFilesGridView = { vm.prefsStore.setFilesGridView(it) },
                                            onUpdateProfile = { transform -> vm.prefsStore.updateProfile(transform) },
                                            onDeleteSignature = { id ->
                                                vm.deleteSignatureFromLibrary(id)
                                            },
                                            onLoadSignatureBitmap = vm.sigStore::loadBitmapAsync,
                                            onMessage = ::message,
                                            onOpenWelcomeGuide = {
                                                vm.openWelcomeGuide { welcomeDoc ->
                                                    nav.popBackStack()
                                                    openDocument(welcomeDoc, userProfile.defaultEditorMode)
                                                }
                                            },
                                            onDismiss = { nav.popBackStack() },
                                        )
                                    }
                                }
                                composable("scanner") {
                                    RouteSurface {
                                        val initialDraft = remember { vm.consumeScanDraftToResume() }
                                        CameraScannerSheet(
                                            onDismiss = { nav.popBackStack() },
                                            onDecodeUri = { uri -> vm.store.decodeBitmapFromUri(uri) },
                                            onStageGalleryUri = { uri, targetFile ->
                                                vm.store.stageGalleryImageUri(uri, targetFile)
                                            },
                                            onSaveScannedPdf = { source, title, onFinished ->
                                                runWithNotificationCheck(
                                                    stagePending = {
                                                        pendingScanExportCancelHook = {
                                                            pendingScanExportCancelHook = null
                                                            vm.clearPendingNotificationAction()
                                                            runCatching { source.close() }
                                                            onFinished(false)
                                                        }
                                                        vm.stagePendingScanExportAction(
                                                            source = source,
                                                            title = title,
                                                            onFinished = onFinished,
                                                        )
                                                    },
                                                    executeImmediately = {
                                                        vm.createScannedDocument(source, title, suppressFailureNotification = true) { doc ->
                                                            onFinished(doc != null)
                                                        }
                                                    },
                                                )
                                            },
                                            onSaveScannedPdfWithOptions = { source, title, exportOptions, onFinished ->
                                                runWithNotificationCheck(
                                                    stagePending = {
                                                        pendingScanExportCancelHook = {
                                                            pendingScanExportCancelHook = null
                                                            vm.clearPendingNotificationAction()
                                                            runCatching { source.close() }
                                                            onFinished(false)
                                                        }
                                                        vm.stagePendingScanExportAction(
                                                            source = source,
                                                            title = title,
                                                            exportOptions = exportOptions,
                                                            onFinished = onFinished,
                                                        )
                                                    },
                                                    executeImmediately = {
                                                        vm.createScannedDocument(
                                                            source = source,
                                                            title = title,
                                                            exportOptions = exportOptions,
                                                            suppressFailureNotification = true,
                                                        ) { doc ->
                                                            onFinished(doc != null)
                                                        }
                                                    },
                                                )
                                            },
                                            onSaveScannedPdfWithProgress = { source, title, exportOptions, onProgress, onFinished ->
                                                runWithNotificationCheck(
                                                    stagePending = {
                                                        pendingScanExportCancelHook = {
                                                            pendingScanExportCancelHook = null
                                                            vm.clearPendingNotificationAction()
                                                            runCatching { source.close() }
                                                            onFinished(false)
                                                        }
                                                        vm.stagePendingScanExportAction(
                                                            source = source,
                                                            title = title,
                                                            exportOptions = exportOptions,
                                                            onProgress = onProgress,
                                                            onFinished = onFinished,
                                                        )
                                                    },
                                                    executeImmediately = {
                                                        vm.createScannedDocument(
                                                            source = source,
                                                            title = title,
                                                            exportOptions = exportOptions,
                                                            suppressFailureNotification = true,
                                                            onProgress = onProgress,
                                                        ) { doc ->
                                                            onFinished(doc != null)
                                                        }
                                                    },
                                                )
                                            },
                                            onSaveScannedPdfWithProgressAndError = { source, title, exportOptions, onProgress, onFinished ->
                                                var failureMessage: String? = null
                                                runWithNotificationCheck(
                                                    stagePending = {
                                                        pendingScanExportCancelHook = {
                                                            pendingScanExportCancelHook = null
                                                            vm.clearPendingNotificationAction()
                                                            runCatching { source.close() }
                                                            onFinished(false, null)
                                                        }
                                                        vm.stagePendingScanExportAction(
                                                            source = source,
                                                            title = title,
                                                            exportOptions = exportOptions,
                                                            onProgress = onProgress,
                                                            onFailureMessage = { failureMessage = it },
                                                            onFinished = { saved ->
                                                                onFinished(saved, if (saved) null else failureMessage)
                                                            },
                                                        )
                                                    },
                                                    executeImmediately = {
                                                        vm.createScannedDocument(
                                                            source = source,
                                                            title = title,
                                                            exportOptions = exportOptions,
                                                            suppressFailureNotification = true,
                                                            onProgress = onProgress,
                                                            onFailureMessage = { failureMessage = it },
                                                        ) { doc ->
                                                            onFinished(doc != null, if (doc == null) failureMessage else null)
                                                        }
                                                    },
                                                )
                                            },
                                            onCancelScannedPdfExport = {
                                                val cancelPending = pendingScanExportCancelHook
                                                if (cancelPending != null) {
                                                    cancelPending()
                                                } else {
                                                    vm.cancelScannedDocumentExport()
                                                }
                                            },
                                            initialExportOptions = userProfile.resolveScanExportOptions(),
                                            onSaveExportDefaults = { opts ->
                                                vm.prefsStore.updateProfile { it.withScanExportDefaults(opts) }
                                            },
                                            initialDraftToResume = initialDraft,
                                            recoverableDraftOnEntry = if (initialDraft == null) pendingScanDraft else null,
                                            onDraftChanged = { vm.refreshPendingScanDraft() },
                                            onDraftDeletedOrCompleted = { sessionId ->
                                                if (dismissedScanDraftId == sessionId) {
                                                    dismissedScanDraftId = null
                                                }
                                                vm.onScanDraftCompletedOrDiscarded(sessionId)
                                            },
                                            onDiscardExternalDraft = { sessionId ->
                                                if (dismissedScanDraftId == sessionId) {
                                                    dismissedScanDraftId = null
                                                }
                                                vm.discardPendingScanDraft(sessionId)
                                            },
                                        )
                                    }
                                }
                                composable(
                                    route = "editor/{docId}/{mode}?initialPage={initialPage}&searchQuery={searchQuery}",
                                    arguments = listOf(
                                        navArgument("initialPage") {
                                            type = NavType.IntType
                                            defaultValue = -1
                                        },
                                        navArgument("searchQuery") {
                                            type = NavType.StringType
                                            defaultValue = ""
                                        },
                                    ),
                                ) { entry ->
                                    RouteSurface {
                                        val docId = entry.arguments?.getString("docId")
                                        val initialPage = entry.arguments?.getInt("initialPage") ?: -1
                                        val initialSearchQuery = entry.arguments?.getString("searchQuery").orEmpty()
                                        val mode = parseEditorMode(entry.arguments?.getString("mode"))
                                        val doc = documents.firstOrNull { it.id == docId }
                                        val editorState by vm.editor.collectAsStateWithLifecycle()
                                        val openTabs by vm.openTabs.collectAsStateWithLifecycle()
                                        val isActiveTabInSession = editorState.doc != null &&
                                            openTabs.any { it.docId == editorState.doc?.id }
                                        val ready = doc != null &&
                                            (editorState.doc?.id == docId || isActiveTabInSession || editorState.isLoading)

                                        LaunchedEffect(docId, doc?.id, initialPage, mode) {
                                            val targetMode = if (mode == EditorMode.Organize) EditorMode.Edit else mode
                                            if (doc != null && vm.editor.value.doc?.id != docId) {
                                                val effectiveInitialPage = if (initialPage >= 0) {
                                                    initialPage
                                                } else {
                                                    vm.resolveLastReadPage(doc)
                                                }
                                                vm.openEditor(
                                                    doc = doc,
                                                    mode = targetMode,
                                                    initialPage = effectiveInitialPage,
                                                )
                                            } else if (doc != null && vm.editor.value.mode != targetMode && !vm.editor.value.isLoading) {
                                                vm.setMode(targetMode)
                                            }
                                        }

                                        when {
                                            doc == null && !libraryLoaded -> LoadingPane(onBack = { nav.popBackStack() })
                                            doc == null -> MissingDocumentPane(onBack = { nav.popBackStack() })
                                            !ready -> LoadingPane(onBack = { nav.popBackStack() })
                                            else -> ViewerScreen(
                                                vm = vm,
                                                openOrganizerOnStart = mode == EditorMode.Organize,
                                                initialDocId = docId,
                                                initialPage = initialPage,
                                                initialSearchQuery = initialSearchQuery,
                                                onBack = { nav.popBackStack() },
                                                onOpenDocument = { updatedDoc, updatedMode, targetPage ->
                                                    nav.navigate(
                                                        editorRoute(
                                                            docId = updatedDoc.id,
                                                            mode = updatedMode,
                                                            initialPage = targetPage,
                                                        ),
                                                    ) {
                                                        popUpTo(entry.destination.id) { inclusive = true }
                                                        launchSingleTop = true
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            ToolDocumentPickerHost(
                                activeToolKey = rootActiveToolPicker,
                                onDismiss = { rootActiveToolPicker = null },
                                toolboxHostState = rootToolboxHostState,
                                vm = vm,
                                documents = documents,
                                onOpenDocumentWithMode = { doc, mode -> openDocument(doc, mode) },
                            )

                            ToolboxSheetHost(
                                state = rootToolboxHostState,
                                vm = vm,
                                documents = documents,
                                onOpenDocument = { openDocument(it) },
                                onOpenDocumentWithMode = { doc, mode -> openDocument(doc, mode) },
                                onCompressCompleted = { openDocument(it, EditorMode.Read) },
                                onProtectCompleted = { openDocument(it, EditorMode.Read) },
                            )

                            pendingExternalShare?.let { share ->
                                ExternalShareImportSheet(
                                    pendingShare = share,
                                    onMergeIntoOne = { vm.confirmExternalShareMerge() },
                                    onImportSeparately = { vm.confirmExternalShareImportSeparately() },
                                    onDismiss = { vm.dismissPendingExternalShare() },
                                )
                            }

                            pendingDuplicateImport?.let { dup ->
                                MattarAlertDialog(
                                    onDismissRequest = { vm.dismissPendingDuplicateImport() },
                                    paneTitle = stringResource(R.string.nav_duplicate_import_pane_title),
                                    title = {
                                        Text(
                                            text = stringResource(R.string.nav_duplicate_import_title),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    },
                                    text = {
                                        Text(
                                            text = stringResource(R.string.nav_duplicate_import_body, dup.existingDocument.name),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    },
                                    confirmButton = {
                                        TextButton(onClick = { vm.confirmOpenExistingDuplicate() }) {
                                            Text(stringResource(R.string.nav_duplicate_open_edited), fontWeight = FontWeight.Bold)
                                        }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { vm.confirmImportFreshDuplicate() }) {
                                            Text(
                                                stringResource(R.string.nav_duplicate_import_fresh),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    },
                                )
                            }

                            passwordPrompt?.let { prompt ->
                                ToolPasswordPromptDialog(
                                    docName = prompt.doc.name,
                                    actionLabel = prompt.actionLabel,
                                    errorMessage = prompt.error,
                                    isVerifying = prompt.isVerifying,
                                    onSubmit = { password -> vm.submitToolPassword(password) },
                                    onDismiss = { vm.dismissToolPasswordPrompt() },
                                )
                            }

                            val activeCrashRecovery = pendingCrashRecovery
                                ?.takeIf { it.workingPdfPath != dismissedCrashRecoveryPath }
                            activeCrashRecovery?.let { recovery ->
                                CrashRecoveryDialog(
                                    documentName = recovery.documentName,
                                    summary = recovery.summary,
                                    onRestore = {
                                        dismissedCrashRecoveryPath = null
                                        vm.restoreCrashRecovery()
                                    },
                                    onDiscard = {
                                        dismissedCrashRecoveryPath = null
                                        vm.discardCrashRecovery()
                                    },
                                    onDismissForSession = {
                                        dismissedCrashRecoveryPath = recovery.workingPdfPath
                                    },
                                )
                            }

                            if (activeCrashRecovery == null && route != "scanner") {
                                pendingScanDraft
                                    ?.takeIf { it.sessionId != dismissedScanDraftId }
                                    ?.let { draft ->
                                        ScanDraftRecoveryDialog(
                                            draft = draft,
                                            onResume = {
                                                dismissedScanDraftId = null
                                                vm.requestResumeScanDraft(draft)
                                                nav.navigate("scanner") { launchSingleTop = true }
                                            },
                                            onDiscard = {
                                                dismissedScanDraftId = null
                                                vm.discardPendingScanDraft(draft.sessionId)
                                            },
                                            onDismiss = {
                                                dismissedScanDraftId = draft.sessionId
                                            },
                                        )
                                    }
                            }
                        }
                    }
                }

                if (busy) {
                    LoadingOverlay(
                        status = busyStatus,
                        blockBack = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolPasswordPromptDialog(
    docName: String,
    actionLabel: String,
    errorMessage: String?,
    isVerifying: Boolean,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var password by remember(docName, actionLabel) { mutableStateOf("") }
    var showPassword by remember(docName, actionLabel) { mutableStateOf(false) }
    val unlockTitle = stringResource(R.string.nav_unlock_to_action, actionLabel)

    MattarAlertDialog(
        onDismissRequest = { if (!isVerifying) onDismiss() },
        paneTitle = unlockTitle,
        scrollable = true,
        icon = {
            Icon(
                imageVector = MaterialSymbols.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                unlockTitle,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.nav_unlock_enter_password, docName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                MattarOutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.common_password)) },
                    singleLine = true,
                    enabled = !isVerifying,
                    errorText = errorMessage,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (password.isNotEmpty() && !isVerifying) onSubmit(password) },
                    ),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) MaterialSymbols.VisibilityOff else MaterialSymbols.Visibility,
                                contentDescription = stringResource(
                                    if (showPassword) R.string.common_hide_password else R.string.common_show_password,
                                ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(password) },
                enabled = password.isNotEmpty() && !isVerifying,
            ) {
                Text(
                    stringResource(
                        if (isVerifying) R.string.common_unlocking else R.string.common_unlock,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isVerifying) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
private fun RouteSurface(
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        content()
    }
}

@Composable
private fun TopLevelRouteChrome(
    tab: AppTab,
    showEmbeddedBottomBar: Boolean,
    rootBottomBarPadding: Dp,
    content: @Composable () -> Unit,
) {
    if (showEmbeddedBottomBar) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                content()
            }
            Box(modifier = Modifier.semantics { hideFromAccessibility() }) {
                MattarBottomBar(
                    selected = tab,
                    onSelect = {},
                )
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = rootBottomBarPadding),
        ) {
            content()
        }
    }
}

internal fun navHostDisplayCutoutSides(showNavigationRail: Boolean): WindowInsetsSides =
    if (showNavigationRail) {
        WindowInsetsSides.End
    } else {
        WindowInsetsSides.Horizontal
    }

internal fun navHostNavigationBarSides(showNavigationRail: Boolean): WindowInsetsSides =
    if (showNavigationRail) {
        WindowInsetsSides.End + WindowInsetsSides.Bottom
    } else {
        WindowInsetsSides.Horizontal
    }

@Composable
private fun LoadingPane(onBack: (() -> Unit)? = null) {
    Box(modifier = Modifier.fillMaxSize()) {
        LoadingOverlay(
            status = stringResource(R.string.nav_opening_document),
            blockBack = false,
        )
        if (onBack != null) {
            TextButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .systemBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(stringResource(R.string.common_back), color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun MissingDocumentPane(onBack: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.padding(28.dp), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.nav_document_not_found_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    stringResource(R.string.nav_document_not_found_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                TextButton(onClick = onBack) {
                    Text(stringResource(R.string.common_go_back), color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
internal fun CrashRecoveryDialog(
    documentName: String,
    summary: String,
    onRestore: () -> Unit,
    onDiscard: () -> Unit,
    onDismissForSession: () -> Unit,
) {
    val recoveryTitle = stringResource(R.string.nav_crash_recovery_title)
    MattarAlertDialog(
        onDismissRequest = onDismissForSession,
        paneTitle = recoveryTitle,
        icon = {
            Icon(
                imageVector = MaterialSymbols.Undo,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                recoveryTitle,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Text(
                stringResource(R.string.nav_crash_recovery_body, documentName, summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(onClick = onRestore) {
                Text(stringResource(R.string.common_restore))
            }
        },
        dismissButton = {
            TextButton(onClick = onDiscard) {
                Text(stringResource(R.string.common_discard))
            }
        },
    )
}
