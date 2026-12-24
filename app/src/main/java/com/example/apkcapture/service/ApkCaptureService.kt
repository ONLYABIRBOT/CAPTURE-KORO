package com.example.apkcapture.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.FileObserver
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.MainActivity
import com.example.R
import com.example.apkcapture.data.CorrelationEngine
import com.example.apkcapture.data.Formatters
import com.example.apkcapture.data.HashAndFileUtils
import com.example.apkcapture.data.SafAccessManager
import com.example.apkcapture.data.SessionStorageRepository
import com.example.apkcapture.model.CaptureEvent
import com.example.apkcapture.model.CaptureEventType
import com.example.apkcapture.model.CaptureSessionMeta
import com.example.apkcapture.model.CorrelationConfidence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ApkCaptureService : Service() {

    private data class FileSnapshot(
        val sizeBytes: Long,
        val sha256: String?
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var storageRepo: SessionStorageRepository
    private val correlationEngine = CorrelationEngine()

    private var fileObserver: FileObserver? = null
    private var safPollJob: Job? = null
    private var sessionDir: File? = null
    private var currentMeta: CaptureSessionMeta? = null
    private var targetApkFile: File? = null
    private var watchDirFile: File? = null

    private val isCapturing = AtomicBoolean(false)
    private val fileSnapshots = ConcurrentHashMap<String, FileSnapshot>()
    private val debounceJobs = ConcurrentHashMap<String, Job>()
    private val eventCounter = AtomicInteger(0)
    private val fileEventCounter = AtomicInteger(0)
    private val hashChangeCounter = AtomicInteger(0)
    private val tagCounter = AtomicInteger(0)
    private val netTargetDelta = AtomicLong(0L)

    override fun onCreate() {
        super.onCreate()
        storageRepo = SessionStorageRepository(applicationContext)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val apkPath = intent.getStringExtra(EXTRA_APK_PATH)
                val apkName = intent.getStringExtra(EXTRA_APK_NAME)
                if (!apkPath.isNullOrBlank()) {
                    startCaptureSession(apkPath, apkName ?: File(apkPath).name)
                }
            }
            ACTION_STOP -> stopCaptureSession()
            ACTION_ADD_TAG -> {
                val tagText = intent.getStringExtra(EXTRA_TAG_TEXT)
                if (!tagText.isNullOrBlank() && isCapturing.get()) {
                    serviceScope.launch { recordUserTag(tagText) }
                }
            }
            ACTION_VERIFY_NOW -> {
                if (isCapturing.get()) {
                    serviceScope.launch { performManualVerify() }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopObserverAndCallbacks()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startCaptureSession(apkPath: String, apkName: String) {
        if (isCapturing.get()) {
            stopObserverAndCallbacks()
        }

        val targetFile = File(apkPath)
        val watchingDirectory = targetFile.isDirectory
        val parentDir = if (watchingDirectory) {
            targetFile
        } else {
            targetFile.parentFile ?: run {
                CaptureSessionManager.onError("Unable to resolve parent directory for $apkName.")
                stopSelf()
                return
            }
        }

        targetApkFile = targetFile
        watchDirFile = parentDir
        isCapturing.set(true)
        fileSnapshots.clear()
        correlationEngine.clear()
        eventCounter.set(0)
        fileEventCounter.set(0)
        hashChangeCounter.set(0)
        tagCounter.set(0)
        netTargetDelta.set(0L)

        // Immediately enter foreground with dataSync type before launching IO work.
        val initialNotification = buildNotification(apkName, 0, "Initializing baseline…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        serviceScope.launch {
            val startedAt = System.currentTimeMillis()
            val dir = storageRepo.createSessionDir(apkName, startedAt)
            sessionDir = dir

            val exists = targetFile.exists() && targetFile.isFile
            val initialSize = if (exists) targetFile.length() else 0L
            val initialHash = if (exists) HashAndFileUtils.computeSha256(targetFile) else null

            // Snapshot sibling files' sizes immediately; compute hashes lazily on change for speed.
            parentDir.listFiles()?.forEach { sibling ->
                if (sibling.isFile) {
                    val key = canonicalOrAbsolute(sibling)
                    val hash = if (!watchingDirectory && key == canonicalOrAbsolute(targetFile)) initialHash else null
                    fileSnapshots[key] = FileSnapshot(sibling.length(), hash)
                }
            }
            if (exists) {
                fileSnapshots[canonicalOrAbsolute(targetFile)] = FileSnapshot(initialSize, initialHash)
            }

            val startNote = if (watchingDirectory) {
                "Watching ALL files in folder ${parentDir.absolutePath} (FileObserver + SHA-256, no screen recording)"
            } else {
                "Watching ${targetFile.name} & siblings in ${parentDir.absolutePath} (FileObserver + SHA-256, no screen recording)"
            }

            val startEvent = CaptureEvent(
                id = newEventId(),
                timestampMs = startedAt,
                type = CaptureEventType.SESSION_START,
                fileName = apkName,
                filePath = targetFile.absolutePath,
                isTargetApk = !watchingDirectory,
                sizeAfter = initialSize,
                sha256After = initialHash,
                appState = CaptureSessionManager.currentAppStateLabel(),
                activeForegroundMs = 0L,
                note = startNote,
                inferredReason = "Session initialized with baseline snapshot.",
                confidence = CorrelationConfidence.NONE
            )

            eventCounter.incrementAndGet()
            val meta = CaptureSessionMeta(
                sessionId = dir.name,
                apkName = apkName,
                apkPath = targetFile.absolutePath,
                watchDir = parentDir.absolutePath,
                startedAtMs = startedAt,
                eventCount = 1,
                fileEventCount = 0,
                hashChangeCount = 0,
                tagCount = 0,
                activeForegroundMs = 0L,
                initialSha256 = initialHash,
                finalSha256 = initialHash,
                initialSizeBytes = initialSize,
                finalSizeBytes = initialSize,
                isActive = true,
                eventsJsonlPath = storageRepo.eventsFile(dir).absolutePath
            )
            currentMeta = meta
            storageRepo.appendEvent(dir, startEvent)
            storageRepo.writeSessionMeta(dir, meta)
            correlationEngine.recordActivity(startEvent)
            CaptureSessionManager.onSessionStarted(meta, startEvent)

            CaptureSessionManager.onLifecycleChanged = { isFg, activeMs ->
                if (isCapturing.get()) {
                    serviceScope.launch { recordLifecycleTransition(isFg, activeMs) }
                }
            }

            if (SafAccessManager.isProtectedAndroidDir(parentDir.absolutePath) &&
                SafAccessManager.hasGrantCovering(applicationContext, parentDir.absolutePath)
            ) {
                startSafPolling(parentDir, targetFile)
                updateNotification(apkName, 1, "SAF monitoring ${Formatters.compactPath(parentDir.absolutePath)}")
            } else {
                startFileObserver(parentDir)
                updateNotification(apkName, 1, "Monitoring ${Formatters.compactPath(parentDir.absolutePath)}")
            }
        }
    }

    private fun startSafPolling(watchDir: File, targetFile: File) {
        safPollJob?.cancel()
        safPollJob = serviceScope.launch {
            val initialChildren = SafAccessManager.listSafChildren(applicationContext, watchDir.absolutePath, includeHidden = true).orEmpty()
            val lastSeen = ConcurrentHashMap<String, Triple<Long, Long, String?>>() // path -> (size, lastMod, sha256)
            initialChildren.filter { !it.isDirectory }.forEach { child ->
                val hash = if (!targetFile.isDirectory && child.path == targetFile.absolutePath) {
                    HashAndFileUtils.computeSha256(applicationContext, child.documentUri.toString(), child.sizeBytes)
                } else null
                lastSeen[child.path] = Triple(child.sizeBytes, child.lastModifiedMs, hash)
            }

            while (isCapturing.get()) {
                delay(3000L)
                if (!isCapturing.get()) break
                val currentChildren = SafAccessManager.listSafChildren(applicationContext, watchDir.absolutePath, includeHidden = true)
                    ?.filter { !it.isDirectory } ?: continue
                val currentPaths = HashSet<String>(currentChildren.size)

                for (child in currentChildren) {
                    currentPaths.add(child.path)
                    val prev = lastSeen[child.path]
                    if (prev == null) {
                        val newHash = HashAndFileUtils.computeSha256(applicationContext, child.documentUri.toString(), child.sizeBytes)
                        lastSeen[child.path] = Triple(child.sizeBytes, child.lastModifiedMs, newHash)
                        emitSafEvent(
                            type = CaptureEventType.CREATE,
                            fileName = child.name,
                            filePath = child.path,
                            isTarget = targetFile.isDirectory || child.path == targetFile.absolutePath,
                            sizeBefore = null,
                            sizeAfter = child.sizeBytes,
                            shaBefore = null,
                            shaAfter = newHash
                        )
                    } else if (prev.first != child.sizeBytes || prev.second != child.lastModifiedMs) {
                        val newHash = HashAndFileUtils.computeSha256(applicationContext, child.documentUri.toString(), child.sizeBytes)
                        lastSeen[child.path] = Triple(child.sizeBytes, child.lastModifiedMs, newHash)
                        emitSafEvent(
                            type = CaptureEventType.MODIFY,
                            fileName = child.name,
                            filePath = child.path,
                            isTarget = targetFile.isDirectory || child.path == targetFile.absolutePath,
                            sizeBefore = prev.first,
                            sizeAfter = child.sizeBytes,
                            shaBefore = prev.third,
                            shaAfter = newHash
                        )
                    }
                }

                val removedPaths = lastSeen.keys.filter { it !in currentPaths }
                for (removed in removedPaths) {
                    val prev = lastSeen.remove(removed)
                    emitSafEvent(
                        type = CaptureEventType.DELETE,
                        fileName = File(removed).name,
                        filePath = removed,
                        isTarget = targetFile.isDirectory || removed == targetFile.absolutePath,
                        sizeBefore = prev?.first,
                        sizeAfter = 0L,
                        shaBefore = prev?.third,
                        shaAfter = null
                    )
                }
            }
        }
    }

    private fun emitSafEvent(
        type: CaptureEventType,
        fileName: String,
        filePath: String,
        isTarget: Boolean,
        sizeBefore: Long?,
        sizeAfter: Long,
        shaBefore: String?,
        shaAfter: String?
    ) {
        val dir = sessionDir ?: return
        val meta = currentMeta ?: return
        val now = System.currentTimeMillis()
        val appState = CaptureSessionManager.currentAppStateLabel()
        val activeMs = CaptureSessionManager.currentActiveForegroundMs()
        val sizeDelta = if (sizeBefore != null) sizeAfter - sizeBefore else sizeAfter
        val shaChanged = when {
            type == CaptureEventType.DELETE && shaBefore != null -> true
            shaBefore != null && shaAfter != null -> !shaBefore.equals(shaAfter, ignoreCase = true)
            type == CaptureEventType.CREATE && shaAfter != null -> true
            else -> null
        }

        if (shaChanged == true) hashChangeCounter.incrementAndGet()
        if (isTarget) netTargetDelta.addAndGet(sizeDelta)

        val correlation = correlationEngine.correlateFileEvent(
            type = type,
            fileName = fileName,
            timestampMs = now,
            sizeDelta = sizeDelta,
            sha256Changed = shaChanged,
            appState = appState
        )

        val event = CaptureEvent(
            id = newEventId(),
            timestampMs = now,
            type = type,
            fileName = fileName,
            filePath = filePath,
            isTargetApk = isTarget,
            sizeBefore = sizeBefore,
            sizeAfter = sizeAfter,
            sizeDelta = sizeDelta,
            sha256Before = shaBefore,
            sha256After = shaAfter,
            sha256Changed = shaChanged,
            appState = appState,
            activeForegroundMs = activeMs,
            note = "SAF Android/data monitor",
            inferredReason = correlation.inferredReason,
            confidence = correlation.confidence,
            correlatedEventId = correlation.correlatedEventId
        )

        val totalEvents = eventCounter.incrementAndGet()
        val totalFileEvents = fileEventCounter.incrementAndGet()
        val updatedMeta = meta.copy(
            eventCount = totalEvents,
            fileEventCount = totalFileEvents,
            hashChangeCount = hashChangeCounter.get(),
            tagCount = tagCounter.get(),
            activeForegroundMs = activeMs
        )
        currentMeta = updatedMeta
        storageRepo.appendEvent(dir, event)
        storageRepo.writeSessionMeta(dir, updatedMeta)
        CaptureSessionManager.onEventRecorded(updatedMeta, event, netTargetDelta.get())
        updateNotification(updatedMeta.apkName, totalEvents, "SAF ${type.label} • $fileName")
    }

    private fun startFileObserver(watchDir: File) {
        val mask = FileObserver.CREATE or
            FileObserver.MODIFY or
            FileObserver.MOVED_TO or
            FileObserver.DELETE or
            FileObserver.DELETE_SELF or
            FileObserver.MOVE_SELF

        val observer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(watchDir, mask) {
                override fun onEvent(event: Int, path: String?) {
                    handleRawObserverEvent(event, path)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            object : FileObserver(watchDir.absolutePath, mask) {
                override fun onEvent(event: Int, path: String?) {
                    handleRawObserverEvent(event, path)
                }
            }
        }
        fileObserver = observer
        observer.startWatching()
    }

    private fun handleRawObserverEvent(rawMask: Int, relativeName: String?) {
        if (!isCapturing.get()) return
        val watchDir = watchDirFile ?: return
        val targetFile = targetApkFile ?: return
        val masked = rawMask and FileObserver.ALL_EVENTS

        val eventType = when {
            masked and FileObserver.MOVED_TO != 0 -> CaptureEventType.MOVED_TO
            masked and FileObserver.CREATE != 0 -> CaptureEventType.CREATE
            masked and FileObserver.DELETE != 0 -> CaptureEventType.DELETE
            masked and FileObserver.DELETE_SELF != 0 -> CaptureEventType.DELETE
            masked and FileObserver.MOVE_SELF != 0 -> CaptureEventType.DELETE
            masked and FileObserver.MODIFY != 0 -> CaptureEventType.MODIFY
            else -> return
        }

        val resolvedFile = if (!relativeName.isNullOrBlank()) {
            File(watchDir, relativeName)
        } else {
            watchDir
        }

        val key = "${eventType.name}:${resolvedFile.absolutePath}"
        val debounceMs = if (eventType == CaptureEventType.MODIFY) 350L else 80L

        debounceJobs[key]?.cancel()
        debounceJobs[key] = serviceScope.launch {
            delay(debounceMs)
            processFileEvent(eventType, resolvedFile, targetFile)
            debounceJobs.remove(key)
        }
    }

    private fun processFileEvent(
        type: CaptureEventType,
        file: File,
        targetFile: File
    ) {
        if (!isCapturing.get()) return
        val dir = sessionDir ?: return
        val meta = currentMeta ?: return

        val fileKey = canonicalOrAbsolute(file)
        val watchingDirectory = targetFile.isDirectory
        val isTarget = watchingDirectory ||
            fileKey == canonicalOrAbsolute(targetFile) ||
            file.name.equals(targetFile.name, ignoreCase = true)

        val previous = fileSnapshots[fileKey]
        val now = System.currentTimeMillis()
        val appState = CaptureSessionManager.currentAppStateLabel()
        val activeMs = CaptureSessionManager.currentActiveForegroundMs()

        val existsNow = type != CaptureEventType.DELETE && file.exists() && file.isFile
        val newSize = if (existsNow) file.length() else 0L
        val newHash = if (existsNow) HashAndFileUtils.computeSha256(file) else null

        val sizeBefore = previous?.sizeBytes
        val sizeDelta = if (sizeBefore != null) newSize - sizeBefore else if (existsNow) newSize else null
        val shaBefore = previous?.sha256
        val shaChanged = when {
            type == CaptureEventType.DELETE && shaBefore != null -> true
            shaBefore != null && newHash != null -> !shaBefore.equals(newHash, ignoreCase = true)
            type == CaptureEventType.CREATE && newHash != null -> true
            else -> null
        }

        if (existsNow) {
            fileSnapshots[fileKey] = FileSnapshot(newSize, newHash)
        } else if (type == CaptureEventType.DELETE) {
            fileSnapshots.remove(fileKey)
        }

        if (shaChanged == true) hashChangeCounter.incrementAndGet()
        if (isTarget && sizeDelta != null) {
            netTargetDelta.addAndGet(sizeDelta)
        }

        val correlation = correlationEngine.correlateFileEvent(
            type = type,
            fileName = file.name,
            timestampMs = now,
            sizeDelta = sizeDelta,
            sha256Changed = shaChanged,
            appState = appState
        )

        val event = CaptureEvent(
            id = newEventId(),
            timestampMs = now,
            type = type,
            fileName = file.name,
            filePath = file.absolutePath,
            isTargetApk = isTarget,
            sizeBefore = sizeBefore,
            sizeAfter = newSize,
            sizeDelta = sizeDelta,
            sha256Before = shaBefore,
            sha256After = newHash,
            sha256Changed = shaChanged,
            appState = appState,
            activeForegroundMs = activeMs,
            note = if (watchingDirectory) "Watched folder file" else if (isTarget) "Selected target file" else "Sibling file in watched directory",
            inferredReason = correlation.inferredReason,
            confidence = correlation.confidence,
            correlatedEventId = correlation.correlatedEventId
        )

        val totalEvents = eventCounter.incrementAndGet()
        val totalFileEvents = fileEventCounter.incrementAndGet()
        val updatedMeta = meta.copy(
            eventCount = totalEvents,
            fileEventCount = totalFileEvents,
            hashChangeCount = hashChangeCounter.get(),
            tagCount = tagCounter.get(),
            activeForegroundMs = activeMs,
            finalSha256 = if (!watchingDirectory && isTarget) newHash ?: meta.finalSha256 else meta.finalSha256,
            finalSizeBytes = if (!watchingDirectory && isTarget) newSize else meta.finalSizeBytes
        )
        currentMeta = updatedMeta

        storageRepo.appendEvent(dir, event)
        storageRepo.writeSessionMeta(dir, updatedMeta)
        CaptureSessionManager.onEventRecorded(updatedMeta, event, netTargetDelta.get())
        updateNotification(
            updatedMeta.apkName,
            totalEvents,
            "${type.label} • ${file.name}"
        )
    }

    private fun performManualVerify() {
        val dir = sessionDir ?: return
        val meta = currentMeta ?: return
        val targetFile = targetApkFile ?: return

        if (targetFile.isDirectory) {
            val files = targetFile.listFiles()?.filter { it.isFile }.orEmpty()
            val currentKeys = files.map { canonicalOrAbsolute(it) }.toSet()
            var changedAny = false
            for (f in files) {
                val k = canonicalOrAbsolute(f)
                val prev = fileSnapshots[k]
                val sz = f.length()
                if (prev == null) {
                    changedAny = true
                    processFileEvent(CaptureEventType.CREATE, f, targetFile)
                } else if (prev.sizeBytes != sz) {
                    changedAny = true
                    processFileEvent(CaptureEventType.MODIFY, f, targetFile)
                }
            }
            val deletedKeys = fileSnapshots.keys.filter { it !in currentKeys }
            for (dk in deletedKeys) {
                changedAny = true
                processFileEvent(CaptureEventType.DELETE, File(dk), targetFile)
            }
            if (!changedAny) {
                val now = System.currentTimeMillis()
                val verifyEvent = CaptureEvent(
                    id = newEventId(),
                    timestampMs = now,
                    type = CaptureEventType.VERIFY,
                    fileName = targetFile.name,
                    filePath = targetFile.absolutePath,
                    isTargetApk = false,
                    appState = CaptureSessionManager.currentAppStateLabel(),
                    activeForegroundMs = CaptureSessionManager.currentActiveForegroundMs(),
                    note = "Folder scan complete (${files.size} files unchanged)",
                    inferredReason = "All files in watched folder match baseline sizes.",
                    confidence = CorrelationConfidence.HIGH
                )
                val totalEvents = eventCounter.incrementAndGet()
                val totalFileEvents = fileEventCounter.incrementAndGet()
                val updatedMeta = meta.copy(
                    eventCount = totalEvents,
                    fileEventCount = totalFileEvents,
                    activeForegroundMs = CaptureSessionManager.currentActiveForegroundMs()
                )
                currentMeta = updatedMeta
                storageRepo.appendEvent(dir, verifyEvent)
                storageRepo.writeSessionMeta(dir, updatedMeta)
                CaptureSessionManager.onEventRecorded(updatedMeta, verifyEvent, netTargetDelta.get())
                updateNotification(updatedMeta.apkName, totalEvents, "Folder verified (${files.size} files)")
            }
            return
        }

        val key = canonicalOrAbsolute(targetFile)
        val previous = fileSnapshots[key]
        val now = System.currentTimeMillis()
        val appState = CaptureSessionManager.currentAppStateLabel()
        val activeMs = CaptureSessionManager.currentActiveForegroundMs()
        val exists = targetFile.exists() && targetFile.isFile
        val newSize = if (exists) targetFile.length() else 0L
        val newHash = if (exists) HashAndFileUtils.computeSha256(targetFile) else null

        val sizeDelta = previous?.let { newSize - it.sizeBytes } ?: 0L
        val shaChanged = when {
            !exists -> previous != null
            previous?.sha256 != null && newHash != null -> !previous.sha256.equals(newHash, ignoreCase = true)
            else -> false
        }

        if (exists) {
            fileSnapshots[key] = FileSnapshot(newSize, newHash)
        }
        if (shaChanged) {
            hashChangeCounter.incrementAndGet()
            netTargetDelta.addAndGet(sizeDelta)
        }

        val correlation = correlationEngine.correlateFileEvent(
            type = CaptureEventType.VERIFY,
            fileName = targetFile.name,
            timestampMs = now,
            sizeDelta = sizeDelta,
            sha256Changed = shaChanged,
            appState = appState
        )

        val event = CaptureEvent(
            id = newEventId(),
            timestampMs = now,
            type = CaptureEventType.VERIFY,
            fileName = targetFile.name,
            filePath = targetFile.absolutePath,
            isTargetApk = true,
            sizeBefore = previous?.sizeBytes,
            sizeAfter = newSize,
            sizeDelta = sizeDelta,
            sha256Before = previous?.sha256,
            sha256After = newHash,
            sha256Changed = shaChanged,
            appState = appState,
            activeForegroundMs = activeMs,
            note = if (!exists) "Target APK no longer present" else "On-demand SHA-256 verification",
            inferredReason = correlation.inferredReason,
            confidence = correlation.confidence,
            correlatedEventId = correlation.correlatedEventId
        )

        val totalEvents = eventCounter.incrementAndGet()
        val totalFileEvents = fileEventCounter.incrementAndGet()
        val updatedMeta = meta.copy(
            eventCount = totalEvents,
            fileEventCount = totalFileEvents,
            hashChangeCount = hashChangeCounter.get(),
            tagCount = tagCounter.get(),
            activeForegroundMs = activeMs,
            finalSha256 = newHash ?: meta.finalSha256,
            finalSizeBytes = newSize
        )
        currentMeta = updatedMeta

        storageRepo.appendEvent(dir, event)
        storageRepo.writeSessionMeta(dir, updatedMeta)
        CaptureSessionManager.onEventRecorded(updatedMeta, event, netTargetDelta.get())
        updateNotification(updatedMeta.apkName, totalEvents, "SHA-256 verified")
    }

    private fun recordLifecycleTransition(isForeground: Boolean, activeMs: Long) {
        val dir = sessionDir ?: return
        val meta = currentMeta ?: return
        val now = System.currentTimeMillis()
        val type = if (isForeground) CaptureEventType.APP_FOREGROUND else CaptureEventType.APP_BACKGROUND

        val event = CaptureEvent(
            id = newEventId(),
            timestampMs = now,
            type = type,
            appState = if (isForeground) "FOREGROUND" else "BACKGROUND",
            activeForegroundMs = activeMs,
            note = if (isForeground) "App returned to foreground" else "App moved to background — watching external writes",
            inferredReason = "Lightweight lifecycle telemetry checkpoint.",
            confidence = CorrelationConfidence.NONE
        )

        val totalEvents = eventCounter.incrementAndGet()
        val updatedMeta = meta.copy(
            eventCount = totalEvents,
            activeForegroundMs = activeMs
        )
        currentMeta = updatedMeta

        correlationEngine.recordActivity(event)
        storageRepo.appendEvent(dir, event)
        storageRepo.writeSessionMeta(dir, updatedMeta)
        CaptureSessionManager.onEventRecorded(updatedMeta, event, netTargetDelta.get())
    }

    private fun recordUserTag(tagText: String) {
        val dir = sessionDir ?: return
        val meta = currentMeta ?: return
        val now = System.currentTimeMillis()
        val activeMs = CaptureSessionManager.currentActiveForegroundMs()
        val appState = CaptureSessionManager.currentAppStateLabel()

        val event = CaptureEvent(
            id = newEventId(),
            timestampMs = now,
            type = CaptureEventType.USER_TAG,
            appState = appState,
            activeForegroundMs = activeMs,
            note = tagText,
            inferredReason = "User action marker anchored for 60s time-window correlation.",
            confidence = CorrelationConfidence.NONE
        )

        val totalEvents = eventCounter.incrementAndGet()
        val totalTags = tagCounter.incrementAndGet()
        val updatedMeta = meta.copy(
            eventCount = totalEvents,
            tagCount = totalTags,
            activeForegroundMs = activeMs
        )
        currentMeta = updatedMeta

        correlationEngine.recordActivity(event)
        storageRepo.appendEvent(dir, event)
        storageRepo.writeSessionMeta(dir, updatedMeta)
        CaptureSessionManager.onEventRecorded(updatedMeta, event, netTargetDelta.get())
        updateNotification(updatedMeta.apkName, totalEvents, "Tagged: $tagText")
    }

    private fun stopCaptureSession() {
        val dir = sessionDir
        val meta = currentMeta
        isCapturing.set(false)
        stopObserverAndCallbacks()

        if (dir != null && meta != null) {
            val endedAt = System.currentTimeMillis()
            val activeMs = CaptureSessionManager.currentActiveForegroundMs()
            val stopEvent = CaptureEvent(
                id = newEventId(),
                timestampMs = endedAt,
                type = CaptureEventType.SESSION_STOP,
                fileName = meta.apkName,
                filePath = meta.apkPath,
                isTargetApk = true,
                sizeAfter = meta.finalSizeBytes,
                sha256After = meta.finalSha256,
                appState = CaptureSessionManager.currentAppStateLabel(),
                activeForegroundMs = activeMs,
                note = "Capture stopped cleanly. Log saved to events.jsonl.",
                confidence = CorrelationConfidence.NONE
            )
            val totalEvents = eventCounter.incrementAndGet()
            val finalMeta = meta.copy(
                endedAtMs = endedAt,
                eventCount = totalEvents,
                fileEventCount = fileEventCounter.get(),
                hashChangeCount = hashChangeCounter.get(),
                tagCount = tagCounter.get(),
                activeForegroundMs = activeMs,
                isActive = false
            )
            storageRepo.appendEvent(dir, stopEvent)
            storageRepo.writeSessionMeta(dir, finalMeta)
            CaptureSessionManager.onSessionStopped(finalMeta, stopEvent)
        } else {
            CaptureSessionManager.onSessionStopped(null, null)
        }

        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopObserverAndCallbacks() {
        CaptureSessionManager.onLifecycleChanged = null
        safPollJob?.cancel()
        safPollJob = null
        fileObserver?.let {
            try {
                it.stopWatching()
            } catch (_: Exception) {
            }
        }
        fileObserver = null
        debounceJobs.values.forEach { it.cancel() }
        debounceJobs.clear()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.capture_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.capture_channel_description)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(apkName: String, eventCount: Int, statusLine: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(apkName, eventCount, statusLine))
    }

    private fun buildNotification(apkName: String, eventCount: Int, statusLine: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, ApkCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_capture)
            .setContentTitle("Watching $apkName ($eventCount events)")
            .setContentText(statusLine)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_stop_action),
                stopPending
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun canonicalOrAbsolute(file: File): String = try {
        file.canonicalPath
    } catch (_: Exception) {
        file.absolutePath
    }

    private fun newEventId(): String = UUID.randomUUID().toString().take(8)

    companion object {
        const val CHANNEL_ID = "apk_capture_live"
        const val NOTIFICATION_ID = 4201
        const val ACTION_START = "com.example.apkcapture.action.START"
        const val ACTION_STOP = "com.example.apkcapture.action.STOP"
        const val ACTION_ADD_TAG = "com.example.apkcapture.action.ADD_TAG"
        const val ACTION_VERIFY_NOW = "com.example.apkcapture.action.VERIFY_NOW"
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_APK_NAME = "extra_apk_name"
        const val EXTRA_TAG_TEXT = "extra_tag_text"
    }
}
