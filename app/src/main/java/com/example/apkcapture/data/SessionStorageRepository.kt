package com.example.apkcapture.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.apkcapture.model.CaptureEvent
import com.example.apkcapture.model.CaptureSessionMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

class SessionStorageRepository(private val context: Context) {
    private val writeLock = Any()

    val capturesRootDir: File
        get() = File(context.filesDir, "captures").apply {
            if (!exists()) mkdirs()
        }

    fun createSessionDir(apkName: String, startedAtMs: Long): File {
        val sanitized = Formatters.sanitizeSessionName(apkName)
        val stamp = Formatters.formatSessionStamp(startedAtMs)
        var candidate = File(capturesRootDir, "${sanitized}_$stamp")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(capturesRootDir, "${sanitized}_${stamp}_$suffix")
            suffix++
        }
        candidate.mkdirs()
        return candidate
    }

    fun eventsFile(sessionDir: File): File = File(sessionDir, "events.jsonl")

    private fun metaFile(sessionDir: File): File = File(sessionDir, "session.json")

    fun appendEvent(sessionDir: File, event: CaptureEvent) {
        synchronized(writeLock) {
            if (!sessionDir.exists()) sessionDir.mkdirs()
            val file = eventsFile(sessionDir)
            BufferedWriter(
                OutputStreamWriter(FileOutputStream(file, true), StandardCharsets.UTF_8)
            ).use { writer ->
                writer.write(event.toJsonLine())
                writer.newLine()
                writer.flush()
            }
        }
    }

    fun writeSessionMeta(sessionDir: File, meta: CaptureSessionMeta) {
        synchronized(writeLock) {
            if (!sessionDir.exists()) sessionDir.mkdirs()
            val logFile = eventsFile(sessionDir)
            val updated = meta.copy(
                logFileSizeBytes = if (logFile.exists()) logFile.length() else 0L,
                eventsJsonlPath = logFile.absolutePath
            )
            val target = metaFile(sessionDir)
            val tmp = File(sessionDir, "session.json.tmp")
            try {
                tmp.writeText(updated.toJson(), StandardCharsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    target.writeText(updated.toJson(), StandardCharsets.UTF_8)
                    tmp.delete()
                }
            } catch (_: Exception) {
                tmp.delete()
                target.writeText(updated.toJson(), StandardCharsets.UTF_8)
            }
        }
    }

    suspend fun listSessions(): List<CaptureSessionMeta> = withContext(Dispatchers.IO) {
        val root = capturesRootDir
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return@withContext emptyList()
        dirs.mapNotNull { dir -> loadSessionMeta(dir) }
            .sortedByDescending { it.startedAtMs }
    }

    private fun loadSessionMeta(dir: File): CaptureSessionMeta? {
        val logFile = eventsFile(dir)
        val meta = metaFile(dir)
        val logSize = if (logFile.exists()) logFile.length() else 0L
        if (meta.exists()) {
            val parsed = try {
                CaptureSessionMeta.fromJson(
                    meta.readText(StandardCharsets.UTF_8),
                    fallbackLogSize = logSize,
                    fallbackLogPath = logFile.absolutePath
                )
            } catch (_: Exception) {
                null
            }
            if (parsed != null) return parsed
        }
        if (!logFile.exists()) return null

        // Fallback: derive summary directly from events.jsonl if session.json is missing.
        val events = readEventsFromFile(logFile)
        val first = events.firstOrNull()
        val last = events.lastOrNull()
        return CaptureSessionMeta(
            sessionId = dir.name,
            apkName = first?.fileName ?: dir.name,
            apkPath = first?.filePath ?: "",
            watchDir = first?.filePath?.let { File(it).parent } ?: "",
            startedAtMs = first?.timestampMs ?: dir.lastModified(),
            endedAtMs = last?.timestampMs,
            eventCount = events.size,
            fileEventCount = events.count { it.type.isFileEvent },
            hashChangeCount = events.count { it.sha256Changed == true },
            tagCount = events.count { it.type.name == "USER_TAG" },
            activeForegroundMs = last?.activeForegroundMs ?: 0L,
            initialSha256 = first?.sha256After,
            finalSha256 = events.lastOrNull { it.sha256After != null }?.sha256After,
            initialSizeBytes = first?.sizeAfter ?: 0L,
            finalSizeBytes = events.lastOrNull { it.sizeAfter != null }?.sizeAfter,
            isActive = false,
            logFileSizeBytes = logSize,
            eventsJsonlPath = logFile.absolutePath
        )
    }

    suspend fun readSessionEvents(sessionId: String): List<CaptureEvent> = withContext(Dispatchers.IO) {
        val file = getEventsFile(sessionId) ?: return@withContext emptyList()
        readEventsFromFile(file)
    }

    private fun readEventsFromFile(file: File): List<CaptureEvent> {
        if (!file.exists() || !file.canRead()) return emptyList()
        val result = mutableListOf<CaptureEvent>()
        try {
            file.useLines(StandardCharsets.UTF_8) { lines ->
                lines.forEach { line ->
                    CaptureEvent.fromJsonLine(line)?.let { result += it }
                }
            }
        } catch (_: Exception) {
            // Return whatever valid lines were read.
        }
        return result
    }

    suspend fun readRawJsonl(sessionId: String): List<String> = withContext(Dispatchers.IO) {
        val file = getEventsFile(sessionId) ?: return@withContext emptyList()
        if (!file.exists() || !file.canRead()) return@withContext emptyList()
        try {
            file.readLines(StandardCharsets.UTF_8)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getEventsFile(sessionId: String): File? {
        val dir = File(capturesRootDir, sessionId)
        // Guard against path traversal
        if (dir.parentFile?.canonicalPath != capturesRootDir.canonicalPath) return null
        val file = eventsFile(dir)
        return file.takeIf { it.exists() }
    }

    suspend fun deleteSession(sessionId: String): Boolean = withContext(Dispatchers.IO) {
        val dir = File(capturesRootDir, sessionId)
        if (dir.parentFile?.canonicalPath != capturesRootDir.canonicalPath) return@withContext false
        if (!dir.exists()) return@withContext false
        dir.deleteRecursively()
    }

    fun buildShareIntent(context: Context, session: CaptureSessionMeta): Intent? {
        val file = getEventsFile(session.sessionId) ?: return null
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/x-ndjson"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "APK Capture Log • ${session.apkName}")
            putExtra(
                Intent.EXTRA_TEXT,
                "APK Capture session '${session.sessionId}' (${session.eventCount} events, ${session.hashChangeCount} SHA-256 changes)."
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
