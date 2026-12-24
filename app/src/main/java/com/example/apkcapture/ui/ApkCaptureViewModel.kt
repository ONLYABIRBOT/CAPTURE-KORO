package com.example.apkcapture.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.apkcapture.data.ApkScanner
import com.example.apkcapture.data.QuickFolderShortcut
import com.example.apkcapture.data.SafAccessManager
import com.example.apkcapture.data.SessionStorageRepository
import com.example.apkcapture.data.StoragePermissionHelper
import com.example.apkcapture.data.TextPreviewResult
import com.example.apkcapture.model.ApkFileEntry
import com.example.apkcapture.model.ApkSourceBucket
import com.example.apkcapture.model.CaptureEvent
import com.example.apkcapture.model.CaptureSessionMeta
import com.example.apkcapture.model.FileCategory
import com.example.apkcapture.model.LiveCaptureState
import com.example.apkcapture.service.CaptureSessionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class ApkSortOrder(val label: String) {
    NEWEST("Newest"),
    LARGEST("Largest"),
    NAME("Name")
}

enum class BrowserMode(val label: String) {
    FOLDERS("Folders"),
    ALL_FILES("All Files")
}

data class BrowserUiState(
    val hasStorageAccess: Boolean = false,
    val mode: BrowserMode = BrowserMode.FOLDERS,
    val isScanning: Boolean = false,
    val allApks: List<ApkFileEntry> = emptyList(),
    val filteredApks: List<ApkFileEntry> = emptyList(),
    val searchQuery: String = "",
    val selectedBucket: ApkSourceBucket? = null,
    val selectedCategory: FileCategory? = null,
    val sortOrder: ApkSortOrder = ApkSortOrder.NEWEST,
    val includeHidden: Boolean = true,
    val selectedApk: ApkFileEntry? = null,
    val isEnrichingSelection: Boolean = false,
    val lastScanCount: Int? = null,
    // Folder explorer state
    val currentFolderPath: String = "",
    val folderEntries: List<ApkFileEntry> = emptyList(),
    val isLoadingFolder: Boolean = false,
    val folderHintMessage: String? = null,
    val folderUsedSaf: Boolean = false,
    val folderCanRequestSaf: Boolean = false,
    val folderIsAndroidDataOrObbRoot: Boolean = false,
    val safGrantCount: Int = 0,
    val quickFolders: List<QuickFolderShortcut> = emptyList(),
    // File preview modal state
    val previewTarget: ApkFileEntry? = null,
    val previewResult: TextPreviewResult? = null,
    val isLoadingPreview: Boolean = false,
    val previewError: String? = null
)

data class SessionsUiState(
    val isLoading: Boolean = false,
    val sessions: List<CaptureSessionMeta> = emptyList(),
    val query: String = "",
    val activeDetail: CaptureSessionMeta? = null,
    val detailEvents: List<CaptureEvent> = emptyList(),
    val detailRawLines: List<String> = emptyList(),
    val isLoadingDetail: Boolean = false
)

class ApkCaptureViewModel(application: Application) : AndroidViewModel(application) {
    private val scanner = ApkScanner(application)
    private val storageRepo = SessionStorageRepository(application)

    private val _browserState = MutableStateFlow(
        BrowserUiState(
            hasStorageAccess = StoragePermissionHelper.hasAllFilesAccess(application),
            currentFolderPath = scanner.externalRootPath(),
            quickFolders = scanner.buildQuickFolders(),
            safGrantCount = SafAccessManager.getPersistedGrants(application).size
        )
    )
    val browserState: StateFlow<BrowserUiState> = _browserState.asStateFlow()

    private val _sessionsState = MutableStateFlow(SessionsUiState())
    val sessionsState: StateFlow<SessionsUiState> = _sessionsState.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    val liveState: StateFlow<LiveCaptureState> = CaptureSessionManager.liveState

    private val _isDarkTheme = MutableStateFlow(true)
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme.asStateFlow()

    init {
        if (_browserState.value.hasStorageAccess) {
            openFolder(scanner.externalRootPath())
            scanApks()
        }
        loadSessions()

        viewModelScope.launch {
            CaptureSessionManager.sessionsVersion.collectLatest {
                loadSessions()
            }
        }
    }

    fun toggleTheme() {
        _isDarkTheme.update { !it }
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun postMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun refreshStoragePermission() {
        val granted = StoragePermissionHelper.hasAllFilesAccess(getApplication())
        val previouslyGranted = _browserState.value.hasStorageAccess
        val grantCount = SafAccessManager.getPersistedGrants(getApplication()).size
        _browserState.update { it.copy(hasStorageAccess = granted, safGrantCount = grantCount) }
        if (granted && (!previouslyGranted || _browserState.value.lastScanCount == null)) {
            openFolder(_browserState.value.currentFolderPath.ifBlank { scanner.externalRootPath() })
            scanApks()
        }
    }

    fun onSafTreeGranted(treeUri: Uri, targetPath: String) {
        val app = getApplication<Application>()
        val persisted = SafAccessManager.persistTreePermission(app, treeUri)
        val grantCount = SafAccessManager.getPersistedGrants(app).size
        _browserState.update { it.copy(safGrantCount = grantCount) }
        if (persisted) {
            val grantedRel = SafAccessManager.extractRelativePathFromTreeUri(treeUri)
            val openPath = if (!grantedRel.isNullOrBlank()) {
                SafAccessManager.toAbsolutePath(grantedRel)
            } else {
                targetPath
            }
            _snackbarMessage.value = "Folder access granted & saved"
            openFolder(openPath)
            scanApks()
        } else {
            _snackbarMessage.value = "Could not persist folder permission. Please try again."
        }
    }

    fun setBrowserMode(mode: BrowserMode) {
        _browserState.update { it.copy(mode = mode, selectedApk = null) }
        if (mode == BrowserMode.FOLDERS) {
            openFolder(_browserState.value.currentFolderPath.ifBlank { scanner.externalRootPath() })
        } else if (_browserState.value.lastScanCount == null) {
            scanApks()
        }
    }

    fun toggleHiddenFiles() {
        val nextHidden = !_browserState.value.includeHidden
        _browserState.update { it.copy(includeHidden = nextHidden) }
        if (_browserState.value.mode == BrowserMode.FOLDERS) {
            openFolder(_browserState.value.currentFolderPath)
        } else {
            scanApks()
        }
    }

    fun scanApks() {
        if (_browserState.value.isScanning) return
        val includeHidden = _browserState.value.includeHidden
        viewModelScope.launch {
            _browserState.update { it.copy(isScanning = true) }
            try {
                val results = scanner.scanAllFiles(includeHidden = includeHidden)
                val currentSelection = _browserState.value.selectedApk?.path
                val updatedSelection = results.firstOrNull { it.path == currentSelection }
                _browserState.update { state ->
                    val next = state.copy(
                        isScanning = false,
                        allApks = results,
                        selectedApk = updatedSelection ?: state.selectedApk?.takeIf { sel ->
                            results.any { it.path == sel.path }
                        },
                        lastScanCount = results.size
                    )
                    next.copy(filteredApks = applyFilters(next))
                }
            } catch (e: Exception) {
                _browserState.update { it.copy(isScanning = false) }
                _snackbarMessage.value = "Scan failed: ${e.localizedMessage ?: "unknown error"}"
            }
        }
    }

    fun openFolder(path: String) {
        val includeHidden = _browserState.value.includeHidden
        _browserState.update {
            it.copy(
                currentFolderPath = path,
                isLoadingFolder = true,
                folderHintMessage = null,
                selectedApk = null
            )
        }
        viewModelScope.launch {
            val listing = scanner.listDirectoryContents(path, includeHidden = includeHidden)
            _browserState.update { state ->
                if (state.currentFolderPath == path) {
                    state.copy(
                        folderEntries = listing.entries,
                        isLoadingFolder = false,
                        folderUsedSaf = listing.usedSaf,
                        folderCanRequestSaf = listing.canRequestSafHere,
                        folderIsAndroidDataOrObbRoot = listing.isAndroidDataOrObbRoot,
                        folderHintMessage = listing.message,
                        safGrantCount = SafAccessManager.getPersistedGrants(getApplication()).size
                    )
                } else state
            }
        }
    }

    fun navigateUpFolder(): Boolean {
        val current = _browserState.value.currentFolderPath.trimEnd('/')
        val parent = File(current).parent ?: return false
        if (parent == current || current.isEmpty()) return false
        openFolder(parent)
        return true
    }

    fun updateSearchQuery(query: String) {
        _browserState.update { state ->
            val next = state.copy(searchQuery = query)
            next.copy(filteredApks = applyFilters(next))
        }
    }

    fun selectBucket(bucket: ApkSourceBucket?) {
        _browserState.update { state ->
            val next = state.copy(selectedBucket = bucket)
            next.copy(filteredApks = applyFilters(next))
        }
    }

    fun selectCategory(category: FileCategory?) {
        _browserState.update { state ->
            val next = state.copy(selectedCategory = category)
            next.copy(filteredApks = applyFilters(next))
        }
    }

    fun setSortOrder(order: ApkSortOrder) {
        _browserState.update { state ->
            val next = state.copy(sortOrder = order)
            next.copy(filteredApks = applyFilters(next))
        }
    }

    fun selectApk(entry: ApkFileEntry) {
        if (entry.isDirectory) {
            openFolder(entry.path)
            return
        }
        _browserState.update { it.copy(selectedApk = entry, isEnrichingSelection = entry.fileCategory == FileCategory.APK) }
        if (entry.fileCategory == FileCategory.APK) {
            viewModelScope.launch {
                val enriched = scanner.enrichMetadata(entry)
                _browserState.update { state ->
                    val updatedList = state.allApks.map { if (it.path == enriched.path) enriched else it }
                    val updatedSelected = if (state.selectedApk?.path == enriched.path) enriched else state.selectedApk
                    val next = state.copy(
                        allApks = updatedList,
                        selectedApk = updatedSelected,
                        isEnrichingSelection = false
                    )
                    next.copy(filteredApks = applyFilters(next))
                }
            }
        }
    }

    fun clearSelection() {
        _browserState.update { it.copy(selectedApk = null, isEnrichingSelection = false) }
    }

    fun openTextPreview(entry: ApkFileEntry) {
        _browserState.update {
            it.copy(
                previewTarget = entry,
                previewResult = null,
                isLoadingPreview = true,
                previewError = null
            )
        }
        viewModelScope.launch {
            val result = scanner.readTextPreview(entry)
            result.fold(
                onSuccess = { preview ->
                    _browserState.update {
                        it.copy(previewResult = preview, isLoadingPreview = false)
                    }
                },
                onFailure = { err ->
                    _browserState.update {
                        it.copy(
                            isLoadingPreview = false,
                            previewError = err.localizedMessage ?: "Unable to read file content."
                        )
                    }
                }
            )
        }
    }

    fun closeTextPreview() {
        _browserState.update {
            it.copy(
                previewTarget = null,
                previewResult = null,
                isLoadingPreview = false,
                previewError = null
            )
        }
    }

    private fun applyFilters(state: BrowserUiState): List<ApkFileEntry> {
        val q = state.searchQuery.trim().lowercase()
        val filtered = state.allApks.filter { entry ->
            val matchesBucket = state.selectedBucket == null || entry.sourceBucket == state.selectedBucket
            val matchesCategory = state.selectedCategory == null || entry.fileCategory == state.selectedCategory
            val matchesQuery = q.isEmpty() ||
                entry.name.lowercase().contains(q) ||
                entry.path.lowercase().contains(q) ||
                entry.extension.lowercase().contains(q) ||
                (entry.packageName?.lowercase()?.contains(q) == true)
            matchesBucket && matchesCategory && matchesQuery
        }
        return when (state.sortOrder) {
            ApkSortOrder.NEWEST -> filtered.sortedByDescending { it.lastModifiedMs }
            ApkSortOrder.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
            ApkSortOrder.NAME -> filtered.sortedBy { it.name.lowercase() }
        }
    }

    fun startCapture(context: Context, entry: ApkFileEntry) {
        CaptureSessionManager.startCapture(context, entry.path, entry.name)
        _snackbarMessage.value = "Monitoring ${entry.name}"
    }

    fun startWatchingFolder(context: Context, folderPath: String) {
        val folderName = File(folderPath).name.ifBlank { "storage_root" }
        CaptureSessionManager.startCapture(context, folderPath, folderName)
        _snackbarMessage.value = "Watching all files in $folderName"
    }

    fun stopCapture(context: Context) {
        CaptureSessionManager.stopCapture(context)
        _snackbarMessage.value = "Capture stopped and saved to events.jsonl"
    }

    fun addUserTag(context: Context, tagText: String) {
        if (!liveState.value.isRunning) return
        CaptureSessionManager.sendUserTag(context, tagText)
    }

    fun verifyHashNow(context: Context) {
        if (!liveState.value.isRunning) return
        CaptureSessionManager.requestVerifyNow(context)
    }

    fun loadSessions() {
        viewModelScope.launch {
            _sessionsState.update { it.copy(isLoading = true) }
            val list = storageRepo.listSessions()
            _sessionsState.update { state ->
                val refreshedDetail = state.activeDetail?.let { active ->
                    list.firstOrNull { it.sessionId == active.sessionId } ?: active
                }
                state.copy(
                    isLoading = false,
                    sessions = list,
                    activeDetail = refreshedDetail
                )
            }
        }
    }

    fun updateSessionsQuery(query: String) {
        _sessionsState.update { it.copy(query = query) }
    }

    fun openSession(session: CaptureSessionMeta) {
        _sessionsState.update {
            it.copy(
                activeDetail = session,
                isLoadingDetail = true,
                detailEvents = emptyList(),
                detailRawLines = emptyList()
            )
        }
        viewModelScope.launch {
            val events = storageRepo.readSessionEvents(session.sessionId)
            val raw = storageRepo.readRawJsonl(session.sessionId)
            _sessionsState.update { state ->
                if (state.activeDetail?.sessionId == session.sessionId) {
                    state.copy(
                        detailEvents = events,
                        detailRawLines = raw,
                        isLoadingDetail = false
                    )
                } else state
            }
        }
    }

    fun openSessionById(sessionId: String) {
        viewModelScope.launch {
            val list = storageRepo.listSessions()
            val match = list.firstOrNull { it.sessionId == sessionId }
            _sessionsState.update { it.copy(sessions = list) }
            if (match != null) openSession(match)
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            val deleted = storageRepo.deleteSession(sessionId)
            if (deleted) {
                _sessionsState.update { state ->
                    state.copy(
                        sessions = state.sessions.filterNot { it.sessionId == sessionId },
                        activeDetail = state.activeDetail?.takeIf { it.sessionId != sessionId }
                    )
                }
                _snackbarMessage.value = "Session deleted"
            } else {
                _snackbarMessage.value = "Could not delete session"
            }
        }
    }

    fun buildShareIntent(context: Context, session: CaptureSessionMeta) =
        storageRepo.buildShareIntent(context, session)
}
