package com.example.apkcapture.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.apkcapture.data.StoragePermissionHelper
import com.example.apkcapture.model.CaptureSessionMeta
import com.example.apkcapture.ui.screens.ApkBrowserScreen
import com.example.apkcapture.ui.screens.LiveCaptureScreen
import com.example.apkcapture.ui.screens.PermissionGateScreen
import com.example.apkcapture.ui.screens.SavedSessionsScreen
import com.example.apkcapture.ui.screens.SessionDetailScreen
import com.example.ui.theme.LocalTelemetryColors

private const val ROUTE_BROWSER = "apk_browser"
private const val ROUTE_LIVE = "live_capture"
private const val ROUTE_SESSIONS = "saved_sessions"
private const val ROUTE_SESSION_DETAIL = "session_detail"
private const val ARG_SESSION_ID = "sessionId"

private data class NavDestination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val TopDestinations = listOf(
    NavDestination(
        route = ROUTE_BROWSER,
        label = "Browser",
        selectedIcon = Icons.Rounded.Folder,
        unselectedIcon = Icons.Outlined.Folder,
        testTag = "nav_browser"
    ),
    NavDestination(
        route = ROUTE_LIVE,
        label = "Live",
        selectedIcon = Icons.Rounded.Radar,
        unselectedIcon = Icons.Outlined.Radar,
        testTag = "nav_live"
    ),
    NavDestination(
        route = ROUTE_SESSIONS,
        label = "Sessions",
        selectedIcon = Icons.Rounded.History,
        unselectedIcon = Icons.Outlined.History,
        testTag = "nav_sessions"
    )
)

@Composable
fun ApkCaptureRoot(
    viewModel: ApkCaptureViewModel,
    isDarkTheme: Boolean
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val browserState by viewModel.browserState.collectAsStateWithLifecycle()
    val liveState by viewModel.liveState.collectAsStateWithLifecycle()
    val sessionsState by viewModel.sessionsState.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    // Re-check All Files Access every time the app resumes from Settings.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshStoragePermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    if (!browserState.hasStorageAccess) {
        PermissionGateScreen(
            onGrantClick = {
                try {
                    context.startActivity(StoragePermissionHelper.buildManageAllFilesIntent(context))
                } catch (_: Exception) {
                    viewModel.postMessage("Unable to open storage settings on this device.")
                }
            },
            onRecheckClick = { viewModel.refreshStoragePermission() }
        )
        return
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showTopLevelNav = currentRoute in TopDestinations.map { it.route }
    val tc = LocalTelemetryColors.current

    fun shareSession(session: CaptureSessionMeta) {
        val intent = viewModel.buildShareIntent(context, session)
        if (intent == null) {
            viewModel.postMessage("events.jsonl file not found for this session.")
            return
        }
        try {
            context.startActivity(Intent.createChooser(intent, "Share ${session.apkName} Capture Log"))
        } catch (_: Exception) {
            viewModel.postMessage("No app available to share this log file.")
        }
    }

    fun navigateTopLevel(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val useRail = maxWidth >= 840.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (showTopLevelNav && !useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 0.dp
                    ) {
                        TopDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTopLevel(dest.route) },
                                modifier = Modifier.testTag(dest.testTag),
                                icon = {
                                    if (dest.route == ROUTE_LIVE && liveState.isRunning) {
                                        BadgedBox(
                                            badge = { Badge(containerColor = tc.create) }
                                        ) {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = dest.label
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = dest.label
                                        )
                                    }
                                },
                                label = { Text(dest.label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                if (showTopLevelNav && useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        TopDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTopLevel(dest.route) },
                                modifier = Modifier.testTag(dest.testTag),
                                icon = {
                                    if (dest.route == ROUTE_LIVE && liveState.isRunning) {
                                        BadgedBox(
                                            badge = { Badge(containerColor = tc.create) }
                                        ) {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = dest.label
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = dest.label
                                        )
                                    }
                                },
                                label = { Text(dest.label) }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = ROUTE_BROWSER
                    ) {
                        composable(ROUTE_BROWSER) {
                            ApkBrowserScreen(
                                state = browserState,
                                isCapturing = liveState.isRunning,
                                activeApkPath = liveState.sessionMeta?.apkPath,
                                isDarkTheme = isDarkTheme,
                                onToggleTheme = { viewModel.toggleTheme() },
                                onModeChange = { viewModel.setBrowserMode(it) },
                                onToggleHidden = { viewModel.toggleHiddenFiles() },
                                onRescan = { viewModel.scanApks() },
                                onSearchChange = { viewModel.updateSearchQuery(it) },
                                onBucketSelect = { viewModel.selectBucket(it) },
                                onCategorySelect = { viewModel.selectCategory(it) },
                                onSortSelect = { viewModel.setSortOrder(it) },
                                onSelectApk = { viewModel.selectApk(it) },
                                onClearSelection = { viewModel.clearSelection() },
                                onOpenFolder = { viewModel.openFolder(it) },
                                onNavigateUpFolder = { viewModel.navigateUpFolder() },
                                onSafTreeGranted = { uri, target -> viewModel.onSafTreeGranted(uri, target) },
                                onStartCapture = { entry ->
                                    viewModel.startCapture(context, entry)
                                    navigateTopLevel(ROUTE_LIVE)
                                },
                                onWatchFolder = { folderPath ->
                                    viewModel.startWatchingFolder(context, folderPath)
                                    navigateTopLevel(ROUTE_LIVE)
                                },
                                onPreviewFile = { viewModel.openTextPreview(it) },
                                onClosePreview = { viewModel.closeTextPreview() },
                                onCopyMessage = { viewModel.postMessage(it) }
                            )
                        }

                        composable(ROUTE_LIVE) {
                            LiveCaptureScreen(
                                state = liveState,
                                onStopCapture = { viewModel.stopCapture(context) },
                                onVerifyNow = { viewModel.verifyHashNow(context) },
                                onAddTag = { viewModel.addUserTag(context, it) },
                                onGoToBrowser = { navigateTopLevel(ROUTE_BROWSER) },
                                onOpenSavedSession = { sessionId ->
                                    viewModel.openSessionById(sessionId)
                                    navController.navigate("$ROUTE_SESSION_DETAIL/$sessionId")
                                },
                                onCopyMessage = { viewModel.postMessage(it) }
                            )
                        }

                        composable(ROUTE_SESSIONS) {
                            SavedSessionsScreen(
                                state = sessionsState,
                                onRefresh = { viewModel.loadSessions() },
                                onQueryChange = { viewModel.updateSessionsQuery(it) },
                                onOpenSession = { session ->
                                    viewModel.openSession(session)
                                    navController.navigate("$ROUTE_SESSION_DETAIL/${session.sessionId}")
                                },
                                onShareSession = { shareSession(it) },
                                onDeleteSession = { viewModel.deleteSession(it) }
                            )
                        }

                        composable(
                            route = "$ROUTE_SESSION_DETAIL/{$ARG_SESSION_ID}",
                            arguments = listOf(navArgument(ARG_SESSION_ID) { type = NavType.StringType })
                        ) { entry ->
                            val sessionId = entry.arguments?.getString(ARG_SESSION_ID)
                            LaunchedEffect(sessionId) {
                                if (sessionId != null && sessionsState.activeDetail?.sessionId != sessionId) {
                                    viewModel.openSessionById(sessionId)
                                }
                            }
                            SessionDetailScreen(
                                session = sessionsState.activeDetail,
                                events = sessionsState.detailEvents,
                                rawLines = sessionsState.detailRawLines,
                                isLoading = sessionsState.isLoadingDetail,
                                onBack = { navController.popBackStack() },
                                onShare = { shareSession(it) },
                                onMessage = { viewModel.postMessage(it) }
                            )
                        }
                    }
                }
            }
        }
    }
}
