package com.example.apkcapture.data

import com.example.apkcapture.model.CaptureEvent
import com.example.apkcapture.model.CaptureEventType
import com.example.apkcapture.model.CorrelationConfidence
import com.example.apkcapture.model.CorrelationResult
import java.util.Locale

class CorrelationEngine {
    private val lock = Any()
    private val activityWindow = ArrayDeque<CaptureEvent>()
    private val maxHistory = 64

    fun clear() {
        synchronized(lock) {
            activityWindow.clear()
        }
    }

    fun recordActivity(event: CaptureEvent) {
        synchronized(lock) {
            activityWindow.addLast(event)
            while (activityWindow.size > maxHistory) {
                activityWindow.removeFirst()
            }
        }
    }

    fun correlateFileEvent(
        type: CaptureEventType,
        fileName: String,
        timestampMs: Long,
        sizeDelta: Long?,
        sha256Changed: Boolean?,
        appState: String
    ): CorrelationResult {
        val recentTags: List<CaptureEvent>
        val recentLifecycle: List<CaptureEvent>
        synchronized(lock) {
            recentTags = activityWindow
                .filter { it.type == CaptureEventType.USER_TAG && (timestampMs - it.timestampMs) in 0L..60_000L }
                .sortedByDescending { it.timestampMs }
            recentLifecycle = activityWindow
                .filter {
                    (it.type == CaptureEventType.APP_BACKGROUND || it.type == CaptureEventType.APP_FOREGROUND) &&
                        (timestampMs - it.timestampMs) in 0L..35_000L
                }
                .sortedByDescending { it.timestampMs }
        }

        val nearestTag = recentTags.firstOrNull()
        if (nearestTag != null) {
            val deltaSec = ((timestampMs - nearestTag.timestampMs) / 1000.0).coerceAtLeast(0.0)
            val label = nearestTag.note?.take(48) ?: "user tag"
            val confidence = if (deltaSec <= 15.0) CorrelationConfidence.HIGH else CorrelationConfidence.MEDIUM
            val suffix = when {
                type == CaptureEventType.DELETE -> "removed file"
                sha256Changed == true && sizeDelta == 0L -> "rewrote content in-place"
                sha256Changed == true -> "changed bytes (${Formatters.formatByteDelta(sizeDelta ?: 0L)})"
                else -> "triggered ${type.label.lowercase(Locale.US)}"
            }
            return CorrelationResult(
                inferredReason = "Correlated with tag \"$label\" (${String.format(Locale.US, "%.1f", deltaSec)}s prior) — $suffix.",
                confidence = confidence,
                correlatedEventId = nearestTag.id
            )
        }

        val nearestLifecycle = recentLifecycle.firstOrNull()
        if (nearestLifecycle != null && nearestLifecycle.type == CaptureEventType.APP_BACKGROUND) {
            val deltaSec = ((timestampMs - nearestLifecycle.timestampMs) / 1000.0).coerceAtLeast(0.0)
            return CorrelationResult(
                inferredReason = "Changed ${String.format(Locale.US, "%.1f", deltaSec)}s after moving app to background — likely external installer, build push, or file manager.",
                confidence = CorrelationConfidence.MEDIUM,
                correlatedEventId = nearestLifecycle.id
            )
        }

        if (type == CaptureEventType.MOVED_TO) {
            return CorrelationResult(
                inferredReason = "Atomic rename/move into watched directory — typical of build deploy, download finish, or safe file replace.",
                confidence = CorrelationConfidence.HIGH
            )
        }

        if (type == CaptureEventType.DELETE) {
            return CorrelationResult(
                inferredReason = if (appState == "BACKGROUND") {
                    "Deleted while app was in background — likely removed by external tool or replaced via temp copy."
                } else {
                    "File deleted from watched folder (${Formatters.formatByteDelta(sizeDelta ?: 0L)})."
                },
                confidence = CorrelationConfidence.MEDIUM
            )
        }

        if (type == CaptureEventType.MODIFY && sizeDelta == 0L && sha256Changed == false) {
            return CorrelationResult(
                inferredReason = "Timestamp or metadata touch only — byte size and SHA-256 remain identical.",
                confidence = CorrelationConfidence.HIGH
            )
        }

        if (type == CaptureEventType.MODIFY && sizeDelta == 0L && sha256Changed == true) {
            return CorrelationResult(
                inferredReason = "In-place content rewrite with identical byte length (SHA-256 changed).",
                confidence = CorrelationConfidence.HIGH
            )
        }

        if (type == CaptureEventType.CREATE && (fileName.endsWith(".tmp", true) || fileName.endsWith(".part", true))) {
            return CorrelationResult(
                inferredReason = "Staging/temporary file created — likely part of an atomic download or APK copy.",
                confidence = CorrelationConfidence.HIGH
            )
        }

        if (nearestLifecycle != null && nearestLifecycle.type == CaptureEventType.APP_FOREGROUND) {
            val deltaSec = ((timestampMs - nearestLifecycle.timestampMs) / 1000.0).coerceAtLeast(0.0)
            return CorrelationResult(
                inferredReason = "Observed ${String.format(Locale.US, "%.1f", deltaSec)}s after returning to foreground.",
                confidence = CorrelationConfidence.MEDIUM,
                correlatedEventId = nearestLifecycle.id
            )
        }

        if (type == CaptureEventType.VERIFY) {
            return CorrelationResult(
                inferredReason = if (sha256Changed == true) {
                    "Manual hash check detected content drift since last snapshot."
                } else {
                    "Manual hash check confirmed file integrity matches baseline."
                },
                confidence = CorrelationConfidence.HIGH
            )
        }

        return CorrelationResult(
            inferredReason = "Unattributed ${type.label.lowercase(Locale.US)} event — add an action tag to improve time-window correlation.",
            confidence = CorrelationConfidence.LOW
        )
    }
}
