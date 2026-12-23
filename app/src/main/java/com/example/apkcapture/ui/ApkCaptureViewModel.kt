package com.example.apkcapture.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.apkcapture.data.ApkScanner
import com.example.apkcapture.data.SessionStorageRepository
import com.example.apkcapture.data.StoragePermissionHelper
import com.example.apkcapture.model.ApkFileEntry
import com.example.apkcapture.model.ApkSourceBucket
import com.example.apkcapture.model.CaptureEvent
import com.example.apkcapture.model.CaptureSessionMeta
import com.example.apkcapture.model.LiveCaptureState
import com.example.apkcapture.service.CaptureSessionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ApkSortOrder(val label: String) {
    NEWEST("Newest"),
    LARGEST("Largest"),
    NAME("Name")
}

data class BrowserUiState(
    val hasStorageAccess: Boolean = false,
    val isScanning: Boolean = false,
    val allApks: List<ApkFileEntry> = emptyList(),
    val filteredApks: List<ApkFileEntry> = emptyList(),
    val searchQuery: String = "",
    val selectedBucket: ApkSourceBucket? = null,
    val sortOrder: ApkSortOrder = ApkSortOrder.NEWEST,
    val selectedApk: ApkFileEntry? = null,
    val isEnrichingSelection: Boolean = false,
    val lastScanCount: Int? = null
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
        BrowserUiState(hasStorageAccess = StoragePermissionHelper.hasAllFilesAccess(application))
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
        _browserState.update { it.copy(hasStorageAccess = granted) }
        if (granted && (!previouslyGranted || _browserState.value.lastScanCount == null)) {
            scanApks()
        }
    }

    fun scanApks() {
        if (_browserState.value.isScanning) return
        viewModelScope.launch {
            _browserState.update { it.copy(isScanning = true) }
            try {
                val results = scanner.scanAllApks()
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

    fun setSortOrder(order: ApkSortOrder) {
        _browserState.update { state ->
            val next = state.copy(sortOrder = order)
            next.copy(filteredApks = applyFilters(next))
        }
    }

    fun selectApk(entry: ApkFileEntry) {
        _browserState.update { it.copy(selectedApk = entry, isEnrichingSelection = true) }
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

    fun clearSelection() {
        _browserState.update { it.copy(selectedApk = null, isEnrichingSelection = false) }
    }

    private fun applyFilters(state: BrowserUiState): List<ApkFileEntry> {
        val q = state.searchQuery.trim().lowercase()
        val filtered = state.allApks.filter { entry ->
            val matchesBucket = state.selectedBucket == null || entry.sourceBucket == state.selectedBucket
            val matchesQuery = q.isEmpty() ||
                entry.name.lowercase().contains(q) ||
                entry.path.lowercase().contains(q) ||
                (entry.packageName?.lowercase()?.contains(q) == true)
            matchesBucket && matchesQuery
        }
        return when (state.sortOrder) {
            ApkSortOrder.NEWEST -> filtered.sortedByDescending { it.lastModifiedMs }
            ApkSortOrder.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
            ApkSortOrder.NAME -> filtered.sortedBy { it.name.lowercase() }
        }
    }

    fun startCapture(context: Context, entry: ApkFileEntry) {
        CaptureSessionManager.startCapture(context, entry.path, entry.name)
        _snackbarMessage.value = "Monitoring ${entry.name} (FileObserver active)"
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
