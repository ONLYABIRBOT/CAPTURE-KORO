package com.example.apkcapture.ui.screens

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.apkcapture.data.Formatters
import com.example.apkcapture.data.SafAccessManager
import com.example.apkcapture.model.ApkFileEntry
import com.example.apkcapture.model.ApkSourceBucket
import com.example.apkcapture.model.FileCategory
import com.example.apkcapture.ui.ApkSortOrder
import com.example.apkcapture.ui.BrowserMode
import com.example.apkcapture.ui.BrowserUiState
import com.example.apkcapture.ui.components.FilePreviewBottomSheet
import com.example.apkcapture.ui.components.StorageEntryCard
import com.example.apkcapture.ui.components.ZeroScreenCapturePill
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun ApkBrowserScreen(
    state: BrowserUiState,
    isCapturing: Boolean,
    activeApkPath: String?,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onModeChange: (BrowserMode) -> Unit,
    onToggleHidden: () -> Unit,
    onRescan: () -> Unit,
    onSearchChange: (String) -> Unit,
    onBucketSelect: (ApkSourceBucket?) -> Unit,
    onCategorySelect: (FileCategory?) -> Unit,
    onSortSelect: (ApkSortOrder) -> Unit,
    onSelectApk: (ApkFileEntry) -> Unit,
    onClearSelection: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onNavigateUpFolder: () -> Boolean,
    onSafTreeGranted: (Uri, String) -> Unit,
    onStartCapture: (ApkFileEntry) -> Unit,
    onWatchFolder: (String) -> Unit,
    onPreviewFile: (ApkFileEntry) -> Unit,
    onClosePreview: () -> Unit,
    onCopyMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var pendingStartAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingSafTargetPath by remember { mutableStateOf<String?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        pendingStartAction?.invoke()
        pendingStartAction = null
    }

    val safTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        val target = pendingSafTargetPath ?: state.currentFolderPath
        pendingSafTargetPath = null
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            onSafTreeGranted(uri, target)
        }
    }

    fun requestSafAccessFor(targetPath: String) {
        pendingSafTargetPath = targetPath
        try {
            val intent = SafAccessManager.buildOpenDocumentTreeIntent(targetPath)
            safTreeLauncher.launch(intent)
        } catch (_: Exception) {
            onCopyMessage("Unable to open folder permission picker on this device.")
        }
    }

    fun runWithNotificationPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingStartAction = action
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        action()
    }

    val rootPath = remember { SafAccessManager.externalRootPath().trimEnd('/') }
    BackHandler(
        enabled = state.mode == BrowserMode.FOLDERS &&
            state.currentFolderPath.trimEnd('/') != rootPath &&
            state.currentFolderPath.trimEnd('/') != "/"
    ) {
        onNavigateUpFolder()
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize()
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Storage Browser",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    ZeroScreenCapturePill()
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onToggleHidden,
                        modifier = Modifier.testTag("toggle_hidden_button")
                    ) {
                        Icon(
                            imageVector = if (state.includeHidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                            contentDescription = if (state.includeHidden) "Hide dotfiles" else "Show hidden files",
                            tint = if (state.includeHidden) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onToggleTheme,
                        modifier = Modifier.testTag("toggle_theme_button")
                    ) {
                        Icon(
                            imageVector = if (isDarkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = if (isDarkTheme) "Switch to light theme" else "Switch to dark theme"
                        )
                    }
                    if (state.mode == BrowserMode.ALL_FILES) {
                        Box {
                            IconButton(
                                onClick = { sortMenuExpanded = true },
                                modifier = Modifier.testTag("sort_apks_button")
                            ) {
                                Icon(Icons.Rounded.Sort, contentDescription = "Sort files")
                            }
                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false }
                            ) {
                                ApkSortOrder.entries.forEach { order ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "Sort by ${order.label}",
                                                fontWeight = if (state.sortOrder == order) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        onClick = {
                                            onSortSelect(order)
                                            sortMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            if (state.mode == BrowserMode.FOLDERS) onOpenFolder(state.currentFolderPath)
                            else onRescan()
                        },
                        modifier = Modifier.testTag("rescan_apks_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh storage")
                    }
                }
            }

            // Mode toggle: Folders (default) / All Files
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                BrowserMode.entries.forEachIndexed { idx, mode ->
                    SegmentedButton(
                        selected = state.mode == mode,
                        onClick = { onModeChange(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = BrowserMode.entries.size),
                        modifier = Modifier.testTag("browser_mode_${mode.name.lowercase()}")
                    ) {
                        Text(
                            text = if (mode == BrowserMode.ALL_FILES) {
                                "All Files (${state.allApks.size})"
                            } else {
                                "Folders"
                            },
                            maxLines = 1
                        )
                    }
                }
            }

            if (state.isScanning || state.isLoadingFolder) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (state.mode == BrowserMode.FOLDERS) {
                FoldersContent(
                    state = state,
                    isCapturing = isCapturing,
                    activeApkPath = activeApkPath,
                    onOpenFolder = onOpenFolder,
                    onNavigateUp = { onNavigateUpFolder() },
                    onRequestSafAccess = { path -> requestSafAccessFor(path) },
                    onWatchCurrentFolder = {
                        runWithNotificationPermission { onWatchFolder(state.currentFolderPath) }
                    },
                    onSelectEntry = { entry ->
                        when {
                            entry.isDirectory && entry.needsSafGrant -> requestSafAccessFor(entry.path)
                            entry.isDirectory -> onOpenFolder(entry.path)
                            state.selectedApk?.path == entry.path -> onClearSelection()
                            else -> onSelectApk(entry)
                        }
                    },
                    onPreviewFile = onPreviewFile,
                    modifier = Modifier.weight(1f)
                )
            } else {
                AllFilesContent(
                    state = state,
                    isCapturing = isCapturing,
                    activeApkPath = activeApkPath,
                    onSearchChange = onSearchChange,
                    onCategorySelect = onCategorySelect,
                    onBucketSelect = onBucketSelect,
                    onRescan = onRescan,
                    onSelectEntry = { entry ->
                        if (state.selectedApk?.path == entry.path) onClearSelection() else onSelectApk(entry)
                    },
                    onPreviewFile = onPreviewFile,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Sticky capture CTA bar when any file is selected
        AnimatedVisibility(
            visible = state.selectedApk != null,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 840.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            state.selectedApk?.let { selected ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(18.dp),
                    tonalElevation = 6.dp,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selected.name,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${Formatters.formatBytes(selected.sizeBytes)} • Watches parent folder",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = { runWithNotificationPermission { onStartCapture(selected) } },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("start_capture_button")
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Watch", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                        }
                    }
                }
            }
        }
    }

    state.previewTarget?.let { target ->
        FilePreviewBottomSheet(
            fileName = target.name,
            filePath = target.path,
            preview = state.previewResult,
            isLoading = state.isLoadingPreview,
            errorMessage = state.previewError,
            onDismiss = onClosePreview,
            onCopied = onCopyMessage
        )
    }
}

@Composable
private fun FoldersContent(
    state: BrowserUiState,
    isCapturing: Boolean,
    activeApkPath: String?,
    onOpenFolder: (String) -> Unit,
    onNavigateUp: () -> Unit,
    onRequestSafAccess: (String) -> Unit,
    onWatchCurrentFolder: () -> Unit,
    onSelectEntry: (ApkFileEntry) -> Unit,
    onPreviewFile: (ApkFileEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        // Quick folder shortcuts
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            state.quickFolders.forEach { shortcut ->
                AssistChip(
                    onClick = { onOpenFolder(shortcut.path) },
                    label = { Text(shortcut.label) }
                )
            }
        }

        // Current path bar + Up + Watch Folder CTA
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onNavigateUp,
                    modifier = Modifier.testTag("folder_up_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Go to parent folder"
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = Formatters.compactPath(state.currentFolderPath),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (state.folderUsedSaf) {
                        Text(
                            text = "SAF UNLOCKED",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                OutlinedButton(
                    onClick = onWatchCurrentFolder,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("watch_current_folder_button")
                ) {
                    Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Watch", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // Inline SAF Permission Grant banner for Android/data, Android/obb, or protected app subfolders
        if (state.folderCanRequestSaf && state.folderHintMessage != null) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = state.folderHintMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onRequestSafAccess(state.currentFolderPath) },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("grant_folder_saf_button")
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (state.folderIsAndroidDataOrObbRoot) "Grant Access" else "Grant Folder Access"
                            )
                        }
                    }
                }
            }
        }

        if (!state.isLoadingFolder && state.folderEntries.isEmpty() && !state.folderCanRequestSaf) {
            EmptyStorageView(
                title = "Empty Folder",
                body = "This folder currently has no visible files or subfolders.",
                onAction = { onOpenFolder(state.currentFolderPath) },
                actionLabel = "Refresh",
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = if (state.selectedApk != null) 112.dp else 20.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.folderEntries, key = { it.path }) { entry ->
                    val isSelected = state.selectedApk?.path == entry.path
                    StorageEntryCard(
                        entry = entry,
                        isSelected = isSelected,
                        isActivelyWatched = isCapturing && activeApkPath == entry.path,
                        isEnriching = isSelected && state.isEnrichingSelection,
                        onClick = { onSelectEntry(entry) },
                        onPreview = { onPreviewFile(entry) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AllFilesContent(
    state: BrowserUiState,
    isCapturing: Boolean,
    activeApkPath: String?,
    onSearchChange: (String) -> Unit,
    onCategorySelect: (FileCategory?) -> Unit,
    onBucketSelect: (ApkSourceBucket?) -> Unit,
    onRescan: () -> Unit,
    onSelectEntry: (ApkFileEntry) -> Unit,
    onPreviewFile: (ApkFileEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = onSearchChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("apk_search_input"),
            placeholder = {
                Text(
                    text = "Search .apk, .txt, .py, .json, path…",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (state.searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
            )
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = state.selectedCategory == null,
                onClick = { onCategorySelect(null) },
                label = { Text("All Types (${state.allApks.size})") }
            )
            FileCategory.entries.forEach { category ->
                val count = state.allApks.count { it.fileCategory == category }
                FilterChip(
                    selected = state.selectedCategory == category,
                    onClick = { onCategorySelect(if (state.selectedCategory == category) null else category) },
                    label = { Text("${category.label} ($count)") }
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = state.selectedBucket == null,
                onClick = { onBucketSelect(null) },
                label = { Text("All Folders") }
            )
            ApkSourceBucket.entries.forEach { bucket ->
                val count = state.allApks.count { it.sourceBucket == bucket }
                FilterChip(
                    selected = state.selectedBucket == bucket,
                    onClick = { onBucketSelect(if (state.selectedBucket == bucket) null else bucket) },
                    label = { Text("${bucket.label} ($count)") }
                )
            }
        }

        if (!state.isScanning && state.filteredApks.isEmpty()) {
            EmptyStorageView(
                title = if (state.allApks.isEmpty()) "No Files Found" else "No Matching Files",
                body = if (state.allApks.isEmpty()) {
                    "Grant folder access in the Folders tab (especially for Android/data) or tap Rescan to index storage files."
                } else {
                    "Try clearing your search or choosing a different file type or folder filter."
                },
                onAction = onRescan,
                actionLabel = "Rescan",
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = if (state.selectedApk != null) 112.dp else 20.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.filteredApks, key = { it.path }) { entry ->
                    val isSelected = state.selectedApk?.path == entry.path
                    StorageEntryCard(
                        entry = entry,
                        isSelected = isSelected,
                        isActivelyWatched = isCapturing && activeApkPath == entry.path,
                        isEnriching = isSelected && state.isEnrichingSelection,
                        onClick = { onSelectEntry(entry) },
                        onPreview = { onPreviewFile(entry) }
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyStorageView(
    title: String,
    body: String,
    onAction: () -> Unit,
    actionLabel: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.size(72.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
            Text(text = title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(text = body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.testTag("empty_rescan_button")
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(actionLabel)
            }
        }
    }
}
