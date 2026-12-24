package com.example.apkcapture.model

import org.json.JSONObject

enum class ApkSourceBucket(val label: String) {
    DOWNLOADS("Downloads"),
    DOCUMENTS("Documents"),
    DATA("Data"),
    STORAGE("Storage"),
    INTERNAL("App Storage")
}

enum class FileCategory(val label: String) {
    APK("APK"),
    TEXT("TXT / Docs"),
    CODE("Code / PY"),
    DATA("JSON / DB"),
    ARCHIVE("Archive"),
    OTHER("Other");

    companion object {
        private val textExts = setOf("txt", "md", "log", "csv", "rtf", "ini", "cfg", "conf", "env", "properties", "toml", "yaml", "yml", "pdf", "doc", "docx")
        private val codeExts = setOf("py", "pyw", "kt", "kts", "java", "js", "ts", "jsx", "tsx", "c", "cpp", "h", "hpp", "cs", "go", "rs", "rb", "php", "sh", "bash", "bat", "ps1", "html", "css", "scss", "sql", "smali", "gradle")
        private val dataExts = setOf("json", "jsonl", "xml", "db", "sqlite", "sqlite3", "realm", "pb", "bin", "dat", "plist", "prefs", "so", "dex", "arsc")
        private val archiveExts = setOf("zip", "tar", "gz", "tgz", "rar", "7z", "bz2", "xz", "jar", "aar", "obb", "xapk", "apks", "apkm")

        fun fromExtension(ext: String): FileCategory {
            val clean = ext.lowercase()
            return when {
                clean == "apk" -> APK
                clean in textExts -> TEXT
                clean in codeExts -> CODE
                clean in dataExts -> DATA
                clean in archiveExts -> ARCHIVE
                else -> OTHER
            }
        }

        fun isTextPreviewable(ext: String): Boolean {
            val clean = ext.lowercase()
            return clean in textExts ||
                clean in codeExts ||
                clean == "json" || clean == "jsonl" || clean == "xml" ||
                clean == "plist" || clean == "svg" || clean == "gitignore" ||
                clean == "pro" || clean == "txt"
        }
    }
}

data class ApkFileEntry(
    val name: String,
    val path: String,
    val parentDir: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val sourceBucket: ApkSourceBucket,
    val extension: String = name.substringAfterLast('.', "").lowercase(),
    val isDirectory: Boolean = false,
    val childCount: Int? = null,
    val isReadable: Boolean = true,
    val fileCategory: FileCategory = FileCategory.fromExtension(extension),
    val packageName: String? = null,
    val versionName: String? = null,
    val versionCode: Long? = null,
    val minSdk: Int? = null,
    val targetSdk: Int? = null,
    val permissionCount: Int? = null,
    val contentUri: String? = null,
    val needsSafGrant: Boolean = false
)

enum class CaptureEventType(val label: String, val isFileEvent: Boolean) {
    SESSION_START("START", false),
    SESSION_STOP("STOP", false),
    CREATE("CREATE", true),
    MODIFY("MODIFY", true),
    MOVED_TO("MOVED_TO", true),
    DELETE("DELETE", true),
    VERIFY("VERIFY", true),
    APP_FOREGROUND("FOREGROUND", false),
    APP_BACKGROUND("BACKGROUND", false),
    USER_TAG("TAG", false);

    companion object {
        fun fromRaw(raw: String): CaptureEventType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MODIFY
    }
}

enum class CorrelationConfidence(val label: String) {
    HIGH("HIGH"),
    MEDIUM("MEDIUM"),
    LOW("LOW"),
    NONE("NONE");

    companion object {
        fun fromRaw(raw: String?): CorrelationConfidence =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NONE
    }
}

data class CaptureEvent(
    val id: String,
    val timestampMs: Long,
    val type: CaptureEventType,
    val fileName: String? = null,
    val filePath: String? = null,
    val isTargetApk: Boolean = false,
    val sizeBefore: Long? = null,
    val sizeAfter: Long? = null,
    val sizeDelta: Long? = null,
    val sha256Before: String? = null,
    val sha256After: String? = null,
    val sha256Changed: Boolean? = null,
    val appState: String = "FOREGROUND",
    val activeForegroundMs: Long = 0L,
    val note: String? = null,
    val inferredReason: String? = null,
    val confidence: CorrelationConfidence = CorrelationConfidence.NONE,
    val correlatedEventId: String? = null
) {
    fun toJsonLine(): String {
        val obj = JSONObject()
        obj.put("id", id)
        obj.put("timestampMs", timestampMs)
        obj.put("type", type.name)
        fileName?.let { obj.put("fileName", it) }
        filePath?.let { obj.put("filePath", it) }
        obj.put("isTargetApk", isTargetApk)
        sizeBefore?.let { obj.put("sizeBefore", it) }
        sizeAfter?.let { obj.put("sizeAfter", it) }
        sizeDelta?.let { obj.put("sizeDelta", it) }
        sha256Before?.let { obj.put("sha256Before", it) }
        sha256After?.let { obj.put("sha256After", it) }
        sha256Changed?.let { obj.put("sha256Changed", it) }
        obj.put("appState", appState)
        obj.put("activeForegroundMs", activeForegroundMs)
        note?.let { obj.put("note", it) }
        inferredReason?.let { obj.put("inferredReason", it) }
        obj.put("confidence", confidence.name)
        correlatedEventId?.let { obj.put("correlatedEventId", it) }
        return obj.toString()
    }

    companion object {
        fun fromJsonLine(line: String): CaptureEvent? {
            if (line.isBlank()) return null
            return try {
                val obj = JSONObject(line)
                CaptureEvent(
                    id = obj.optString("id", ""),
                    timestampMs = obj.optLong("timestampMs", 0L),
                    type = CaptureEventType.fromRaw(obj.optString("type", "MODIFY")),
                    fileName = obj.optNullableString("fileName"),
                    filePath = obj.optNullableString("filePath"),
                    isTargetApk = obj.optBoolean("isTargetApk", false),
                    sizeBefore = obj.optNullableLong("sizeBefore"),
                    sizeAfter = obj.optNullableLong("sizeAfter"),
                    sizeDelta = obj.optNullableLong("sizeDelta"),
                    sha256Before = obj.optNullableString("sha256Before"),
                    sha256After = obj.optNullableString("sha256After"),
                    sha256Changed = if (obj.has("sha256Changed") && !obj.isNull("sha256Changed")) {
                        obj.optBoolean("sha256Changed")
                    } else null,
                    appState = obj.optString("appState", "FOREGROUND"),
                    activeForegroundMs = obj.optLong("activeForegroundMs", 0L),
                    note = obj.optNullableString("note"),
                    inferredReason = obj.optNullableString("inferredReason"),
                    confidence = CorrelationConfidence.fromRaw(obj.optNullableString("confidence")),
                    correlatedEventId = obj.optNullableString("correlatedEventId")
                )
            } catch (_: Exception) {
                null
            }
        }

        private fun JSONObject.optNullableString(key: String): String? =
            if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotEmpty() } else null

        private fun JSONObject.optNullableLong(key: String): Long? =
            if (has(key) && !isNull(key)) optLong(key) else null
    }
}

data class CaptureSessionMeta(
    val sessionId: String,
    val apkName: String,
    val apkPath: String,
    val watchDir: String,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val eventCount: Int = 0,
    val fileEventCount: Int = 0,
    val hashChangeCount: Int = 0,
    val tagCount: Int = 0,
    val activeForegroundMs: Long = 0L,
    val initialSha256: String? = null,
    val finalSha256: String? = null,
    val initialSizeBytes: Long = 0L,
    val finalSizeBytes: Long? = null,
    val isActive: Boolean = false,
    val logFileSizeBytes: Long = 0L,
    val eventsJsonlPath: String = ""
) {
    fun toJson(): String {
        val obj = JSONObject()
        obj.put("sessionId", sessionId)
        obj.put("apkName", apkName)
        obj.put("apkPath", apkPath)
        obj.put("watchDir", watchDir)
        obj.put("startedAtMs", startedAtMs)
        endedAtMs?.let { obj.put("endedAtMs", it) }
        obj.put("eventCount", eventCount)
        obj.put("fileEventCount", fileEventCount)
        obj.put("hashChangeCount", hashChangeCount)
        obj.put("tagCount", tagCount)
        obj.put("activeForegroundMs", activeForegroundMs)
        initialSha256?.let { obj.put("initialSha256", it) }
        finalSha256?.let { obj.put("finalSha256", it) }
        obj.put("initialSizeBytes", initialSizeBytes)
        finalSizeBytes?.let { obj.put("finalSizeBytes", it) }
        obj.put("isActive", isActive)
        obj.put("logFileSizeBytes", logFileSizeBytes)
        obj.put("eventsJsonlPath", eventsJsonlPath)
        return obj.toString(2)
    }

    companion object {
        fun fromJson(json: String, fallbackLogSize: Long, fallbackLogPath: String): CaptureSessionMeta? {
            return try {
                val obj = JSONObject(json)
                CaptureSessionMeta(
                    sessionId = obj.getString("sessionId"),
                    apkName = obj.optString("apkName", "unknown.apk"),
                    apkPath = obj.optString("apkPath", ""),
                    watchDir = obj.optString("watchDir", ""),
                    startedAtMs = obj.optLong("startedAtMs", 0L),
                    endedAtMs = if (obj.has("endedAtMs") && !obj.isNull("endedAtMs")) obj.optLong("endedAtMs") else null,
                    eventCount = obj.optInt("eventCount", 0),
                    fileEventCount = obj.optInt("fileEventCount", 0),
                    hashChangeCount = obj.optInt("hashChangeCount", 0),
                    tagCount = obj.optInt("tagCount", 0),
                    activeForegroundMs = obj.optLong("activeForegroundMs", 0L),
                    initialSha256 = if (obj.has("initialSha256") && !obj.isNull("initialSha256")) obj.optString("initialSha256") else null,
                    finalSha256 = if (obj.has("finalSha256") && !obj.isNull("finalSha256")) obj.optString("finalSha256") else null,
                    initialSizeBytes = obj.optLong("initialSizeBytes", 0L),
                    finalSizeBytes = if (obj.has("finalSizeBytes") && !obj.isNull("finalSizeBytes")) obj.optLong("finalSizeBytes") else null,
                    isActive = obj.optBoolean("isActive", false),
                    logFileSizeBytes = fallbackLogSize,
                    eventsJsonlPath = fallbackLogPath
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

data class LiveCaptureState(
    val isRunning: Boolean = false,
    val sessionMeta: CaptureSessionMeta? = null,
    val events: List<CaptureEvent> = emptyList(),
    val isAppForeground: Boolean = true,
    val activeForegroundMs: Long = 0L,
    val netSizeDelta: Long = 0L,
    val lastError: String? = null
)

data class CorrelationResult(
    val inferredReason: String,
    val confidence: CorrelationConfidence,
    val correlatedEventId: String? = null
)
