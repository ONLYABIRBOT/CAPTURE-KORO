package com.example.apkcapture.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

object Formatters {
    private val timeMsFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val dateTimeFormat = SimpleDateFormat("MMM dd, yyyy • HH:mm", Locale.US)
    private val sessionStampFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    fun formatBytes(bytes: Long): String {
        val safe = abs(bytes)
        val prefix = if (bytes < 0) "-" else ""
        return when {
            safe < 1024L -> "$prefix$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%s%.1f KB", prefix, safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(
                Locale.US,
                "%s%.2f MB",
                prefix,
                safe / (1024.0 * 1024.0)
            )
            else -> String.format(
                Locale.US,
                "%s%.2f GB",
                prefix,
                safe / (1024.0 * 1024.0 * 1024.0)
            )
        }
    }

    fun formatByteDelta(delta: Long): String {
        return when {
            delta > 0L -> "+${formatBytes(delta)}"
            delta < 0L -> formatBytes(delta)
            else -> "0 B"
        }
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatTimestamp(ms: Long): String = synchronized(timeMsFormat) {
        timeMsFormat.format(Date(ms))
    }

    fun formatDateTime(ms: Long): String = synchronized(dateTimeFormat) {
        dateTimeFormat.format(Date(ms))
    }

    fun formatSessionStamp(ms: Long): String = synchronized(sessionStampFormat) {
        sessionStampFormat.format(Date(ms))
    }

    fun shortHash(hash: String?, head: Int = 8, tail: Int = 6): String {
        if (hash.isNullOrBlank()) return "—"
        if (hash.length <= head + tail + 1) return hash
        return "${hash.take(head)}…${hash.takeLast(tail)}"
    }

    fun sanitizeSessionName(apkName: String): String {
        val base = apkName.removeSuffix(".apk").removeSuffix(".APK")
        val cleaned = base.replace(Regex("[^a-zA-Z0-9._-]+"), "_").trim('_')
        return cleaned.ifEmpty { "capture" }.take(48)
    }

    fun compactPath(fullPath: String): String {
        val extRoot = "/storage/emulated/0/"
        return when {
            fullPath.startsWith(extRoot) -> "Internal/" + fullPath.removePrefix(extRoot)
            fullPath.startsWith("/sdcard/") -> "Internal/" + fullPath.removePrefix("/sdcard/")
            else -> fullPath
        }
    }
}
