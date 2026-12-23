package com.example.apkcapture.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.apkcapture.model.ApkFileEntry
import com.example.apkcapture.model.ApkSourceBucket
import com.example.apkcapture.model.FileCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets

object StoragePermissionHelper {
    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun buildManageAllFilesIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val packageIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            if (packageIntent.resolveActivity(context.packageManager) != null) {
                packageIntent
            } else {
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }
    }
}

data class QuickFolderShortcut(
    val label: String,
    val path: String
)

data class TextPreviewResult(
    val fileName: String,
    val filePath: String,
    val content: String,
    val truncated: Boolean,
    val totalBytes: Long
)

class ApkScanner(private val context: Context) {
    private val maxDepth = 10
    private val maxEntries = 1500
    private val maxPreviewBytes = 64 * 1024

    fun externalRootPath(): String = Environment.getExternalStorageDirectory().absolutePath

    fun buildQuickFolders(): List<QuickFolderShortcut> {
        val extRoot = Environment.getExternalStorageDirectory()
        val items = mutableListOf(
            QuickFolderShortcut("Root", extRoot.absolutePath),
            QuickFolderShortcut("Downloads", File(extRoot, "Download").absolutePath),
            QuickFolderShortcut("Documents", File(extRoot, "Documents").absolutePath),
            QuickFolderShortcut("Android/data", File(extRoot, "Android/data").absolutePath),
            QuickFolderShortcut("Android/media", File(extRoot, "Android/media").absolutePath)
        )
        context.getExternalFilesDir(null)?.let {
            items += QuickFolderShortcut("App Files", it.absolutePath)
        }
        items += QuickFolderShortcut("Internal", context.filesDir.absolutePath)
        return items
    }

    suspend fun scanAllApks(includeHidden: Boolean = false): List<ApkFileEntry> =
        scanAllFiles(includeHidden = includeHidden)

    suspend fun scanAllFiles(includeHidden: Boolean = false): List<ApkFileEntry> = withContext(Dispatchers.IO) {
        val discovered = LinkedHashMap<String, ApkFileEntry>()
        val roots = buildScanRoots()

        for ((root, bucket) in roots) {
            currentCoroutineContext().ensureActive()
            if (!root.exists() || !root.isDirectory || !root.canRead()) continue
            scanDirectory(root, bucket, depth = 0, includeHidden = includeHidden, out = discovered)
            if (discovered.size >= maxEntries) break
        }

        discovered.values.sortedByDescending { it.lastModifiedMs }
    }

    suspend fun listDirectoryContents(
        dirPath: String,
        includeHidden: Boolean = true
    ): Result<List<ApkFileEntry>> = withContext(Dispatchers.IO) {
        try {
            val dir = File(dirPath)
            if (!dir.exists() || !dir.isDirectory) {
                return@withContext Result.failure(IllegalArgumentException("Folder not found: $dirPath"))
            }
            val children = try {
                dir.listFiles()
            } catch (se: SecurityException) {
                return@withContext Result.failure(se)
            }
            if (children == null) {
                return@withContext Result.failure(
                    SecurityException("Access restricted by Android OS for this folder.")
                )
            }

            val entries = children
                .asSequence()
                .filter { includeHidden || !it.name.startsWith(".") }
                .map { child ->
                    val canonical = try {
                        child.canonicalPath
                    } catch (_: Exception) {
                        child.absolutePath
                    }
                    val ext = if (child.isDirectory) "" else child.name.substringAfterLast('.', "").lowercase()
                    val childCount = if (child.isDirectory) {
                        try {
                            child.list()?.size
                        } catch (_: Exception) {
                            null
                        }
                    } else null
                    ApkFileEntry(
                        name = child.name,
                        path = canonical,
                        parentDir = child.parent ?: canonical,
                        sizeBytes = if (child.isDirectory) 0L else child.length(),
                        lastModifiedMs = child.lastModified(),
                        sourceBucket = classifyBucket(child, ApkSourceBucket.STORAGE),
                        extension = ext,
                        isDirectory = child.isDirectory,
                        childCount = childCount,
                        isReadable = child.canRead(),
                        fileCategory = FileCategory.fromExtension(ext)
                    )
                }
                .sortedWith(compareByDescending<ApkFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
                .toList()

            Result.success(entries)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun readTextPreview(entry: ApkFileEntry): Result<TextPreviewResult> = withContext(Dispatchers.IO) {
        try {
            val file = File(entry.path)
            if (!file.exists() || !file.isFile || !file.canRead()) {
                return@withContext Result.failure(IllegalStateException("File cannot be read."))
            }
            val total = file.length()
            val toRead = total.coerceAtMost(maxPreviewBytes.toLong()).toInt()
            val buffer = ByteArray(toRead)
            val readBytes = FileInputStream(file).use { input ->
                var offset = 0
                while (offset < toRead) {
                    val n = input.read(buffer, offset, toRead - offset)
                    if (n <= 0) break
                    offset += n
                }
                offset
            }
            val text = String(buffer, 0, readBytes, StandardCharsets.UTF_8)
            Result.success(
                TextPreviewResult(
                    fileName = file.name,
                    filePath = file.absolutePath,
                    content = text,
                    truncated = total > maxPreviewBytes,
                    totalBytes = total
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildScanRoots(): List<Pair<File, ApkSourceBucket>> {
        val list = mutableListOf<Pair<File, ApkSourceBucket>>()
        val externalRoot = Environment.getExternalStorageDirectory()

        list += File(externalRoot, "Download") to ApkSourceBucket.DOWNLOADS
        list += File(externalRoot, "Downloads") to ApkSourceBucket.DOWNLOADS
        list += File(externalRoot, "Documents") to ApkSourceBucket.DOCUMENTS
        list += File(externalRoot, "Android/data") to ApkSourceBucket.DATA
        list += File(externalRoot, "Android/media") to ApkSourceBucket.DATA
        list += externalRoot to ApkSourceBucket.STORAGE
        context.getExternalFilesDir(null)?.let {
            list += it to ApkSourceBucket.INTERNAL
        }
        list += context.filesDir to ApkSourceBucket.INTERNAL
        return list
    }

    private suspend fun scanDirectory(
        dir: File,
        defaultBucket: ApkSourceBucket,
        depth: Int,
        includeHidden: Boolean,
        out: MutableMap<String, ApkFileEntry>
    ) {
        if (depth > maxDepth || out.size >= maxEntries) return
        currentCoroutineContext().ensureActive()

        val name = dir.name
        // Skip internal capture logs and system thumbnail caches to prevent self-flooding.
        if (name.equals("captures", ignoreCase = true) && dir.parentFile == context.filesDir) return
        if (name.equals(".thumbnails", ignoreCase = true)) return
        if (!includeHidden && name.startsWith(".")) return

        val children = try {
            dir.listFiles()
        } catch (_: SecurityException) {
            null
        } ?: return

        for (child in children) {
            if (out.size >= maxEntries) return
            currentCoroutineContext().ensureActive()

            if (!includeHidden && child.name.startsWith(".")) continue

            if (child.isDirectory) {
                val childBucket = classifyBucket(child, defaultBucket)
                scanDirectory(child, childBucket, depth + 1, includeHidden, out)
            } else if (child.isFile) {
                val canonical = try {
                    child.canonicalPath
                } catch (_: Exception) {
                    child.absolutePath
                }
                if (!out.containsKey(canonical)) {
                    val ext = child.name.substringAfterLast('.', "").lowercase()
                    val bucket = classifyBucket(child, defaultBucket)
                    out[canonical] = ApkFileEntry(
                        name = child.name,
                        path = canonical,
                        parentDir = child.parent ?: canonical,
                        sizeBytes = child.length(),
                        lastModifiedMs = child.lastModified(),
                        sourceBucket = bucket,
                        extension = ext,
                        isDirectory = false,
                        isReadable = child.canRead(),
                        fileCategory = FileCategory.fromExtension(ext)
                    )
                }
            }
        }
    }

    private fun classifyBucket(file: File, fallback: ApkSourceBucket): ApkSourceBucket {
        val path = file.absolutePath.lowercase()
        return when {
            path.contains("/download") -> ApkSourceBucket.DOWNLOADS
            path.contains("/documents") -> ApkSourceBucket.DOCUMENTS
            path.contains("/android/data") || path.contains("/android/media") -> ApkSourceBucket.DATA
            path.startsWith(context.filesDir.absolutePath.lowercase()) -> ApkSourceBucket.INTERNAL
            context.getExternalFilesDir(null)?.let {
                path.startsWith(it.absolutePath.lowercase())
            } == true -> ApkSourceBucket.INTERNAL
            else -> fallback
        }
    }

    suspend fun enrichMetadata(entry: ApkFileEntry): ApkFileEntry = withContext(Dispatchers.IO) {
        if (entry.isDirectory || !entry.extension.equals("apk", ignoreCase = true)) {
            return@withContext entry
        }
        val info = HashAndFileUtils.readApkArchiveMetadata(context, File(entry.path))
        if (info == null) entry else entry.copy(
            packageName = info.packageName,
            versionName = info.versionName,
            versionCode = info.versionCode,
            minSdk = info.minSdk,
            targetSdk = info.targetSdk,
            permissionCount = info.permissionCount
        )
    }
}
