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

data class FolderListingResult(
    val entries: List<ApkFileEntry>,
    val usedSaf: Boolean = false,
    val canRequestSafHere: Boolean = false,
    val isAndroidDataOrObbRoot: Boolean = false,
    val hasRootSafGrant: Boolean = false,
    val message: String? = null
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
            QuickFolderShortcut("Android", File(extRoot, "Android").absolutePath),
            QuickFolderShortcut("Android/data", File(extRoot, "Android/data").absolutePath),
            QuickFolderShortcut("Android/obb", File(extRoot, "Android/obb").absolutePath),
            QuickFolderShortcut("Downloads", File(extRoot, "Download").absolutePath),
            QuickFolderShortcut("Documents", File(extRoot, "Documents").absolutePath)
        )
        context.getExternalFilesDir(null)?.let {
            items += QuickFolderShortcut("App Files", it.absolutePath)
        }
        items += QuickFolderShortcut("Internal", context.filesDir.absolutePath)
        return items
    }

    suspend fun scanAllFiles(includeHidden: Boolean = true): List<ApkFileEntry> = withContext(Dispatchers.IO) {
        val discovered = LinkedHashMap<String, ApkFileEntry>()
        val roots = buildScanRoots()

        for ((root, bucket) in roots) {
            currentCoroutineContext().ensureActive()
            if (!root.exists() || !root.isDirectory || !root.canRead()) continue
            scanDirectory(root, bucket, depth = 0, includeHidden = includeHidden, out = discovered)
            if (discovered.size >= maxEntries) break
        }

        // Also index files inside any SAF-granted Android/data or Android/obb trees.
        for (grant in SafAccessManager.getPersistedGrants(context)) {
            if (discovered.size >= maxEntries) break
            val abs = SafAccessManager.toAbsolutePath(grant.relativePath)
            scanSafTree(abs, depth = 0, includeHidden = includeHidden, out = discovered)
        }

        discovered.values.sortedByDescending { it.lastModifiedMs }
    }

    private suspend fun scanSafTree(
        absDirPath: String,
        depth: Int,
        includeHidden: Boolean,
        out: MutableMap<String, ApkFileEntry>
    ) {
        if (depth > 5 || out.size >= maxEntries) return
        currentCoroutineContext().ensureActive()
        val children = SafAccessManager.listSafChildren(context, absDirPath, includeHidden) ?: return
        for (child in children) {
            if (out.size >= maxEntries) return
            currentCoroutineContext().ensureActive()
            if (child.isDirectory) {
                scanSafTree(child.path, depth + 1, includeHidden, out)
            } else if (!out.containsKey(child.path)) {
                out[child.path] = SafAccessManager.toApkFileEntry(child, absDirPath)
            }
        }
    }

    suspend fun listDirectoryContents(
        dirPath: String,
        includeHidden: Boolean = true
    ): FolderListingResult = withContext(Dispatchers.IO) {
        val cleanPath = dirPath.trimEnd('/').ifBlank { "/" }
        val extRoot = externalRootPath().trimEnd('/')
        val androidRoot = "$extRoot/Android"
        val isAndroidRoot = cleanPath.equals(androidRoot, ignoreCase = true)
        val isDataOrObbRoot = SafAccessManager.isExactAndroidDataOrObbRoot(cleanPath)
        val isProtected = SafAccessManager.isProtectedAndroidDir(cleanPath)
        val hasSafGrant = SafAccessManager.hasGrantCovering(context, cleanPath)

        // 1. Try direct File.listFiles() first
        val dir = File(cleanPath)
        val directChildren = try {
            if (dir.exists() && dir.isDirectory) dir.listFiles() else null
        } catch (_: SecurityException) {
            null
        }

        // Special handling for /storage/emulated/0/Android — ALWAYS expose data, obb, media!
        if (isAndroidRoot) {
            val map = LinkedHashMap<String, ApkFileEntry>()
            directChildren?.forEach { child ->
                if (includeHidden || !child.name.startsWith(".")) {
                    val entry = fileToEntry(child)
                    map[entry.path] = entry
                }
            }
            listOf("data", "obb", "media").forEach { sub ->
                val subPath = "$androidRoot/$sub"
                if (map.keys.none { it.equals(subPath, ignoreCase = true) }) {
                    val subFile = File(subPath)
                    val granted = SafAccessManager.hasGrantCovering(context, subPath)
                    val readable = sub == "media" || granted || (subFile.exists() && subFile.listFiles() != null)
                    map[subPath] = ApkFileEntry(
                        name = sub,
                        path = subPath,
                        parentDir = androidRoot,
                        sizeBytes = 0L,
                        lastModifiedMs = if (subFile.exists()) subFile.lastModified() else 0L,
                        sourceBucket = ApkSourceBucket.DATA,
                        isDirectory = true,
                        isReadable = readable,
                        needsSafGrant = sub != "media" && !granted && !readable
                    )
                }
            }
            val sorted = map.values.sortedWith(
                compareByDescending<ApkFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() }
            )
            return@withContext FolderListingResult(
                entries = sorted,
                usedSaf = false,
                canRequestSafHere = false
            )
        }

        // 2. If direct listing succeeded with contents (or non-protected folder is genuinely empty), return it!
        if (directChildren != null && (!isProtected || directChildren.isNotEmpty())) {
            val entries = directChildren
                .asSequence()
                .filter { includeHidden || !it.name.startsWith(".") }
                .map { child -> fileToEntry(child) }
                .sortedWith(compareByDescending<ApkFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
                .toList()
            return@withContext FolderListingResult(
                entries = entries,
                usedSaf = false,
                canRequestSafHere = isDataOrObbRoot && !hasSafGrant,
                isAndroidDataOrObbRoot = isDataOrObbRoot,
                hasRootSafGrant = hasSafGrant
            )
        }

        // 3. Try SAF tree listing if user granted access covering this folder
        if (hasSafGrant) {
            val safChildren = SafAccessManager.listSafChildren(context, cleanPath, includeHidden)
            if (safChildren != null) {
                val entries = safChildren.map { SafAccessManager.toApkFileEntry(it, cleanPath) }
                return@withContext FolderListingResult(
                    entries = entries,
                    usedSaf = true,
                    canRequestSafHere = false,
                    isAndroidDataOrObbRoot = isDataOrObbRoot,
                    hasRootSafGrant = true
                )
            }
        }

        // 4. For Android/data or Android/obb root when OS blocks direct File.listFiles(), show ALL app folders!
        if (isDataOrObbRoot) {
            val pkgEntries = SafAccessManager.discoverAndroidDataPackageEntries(context, cleanPath)
            return@withContext FolderListingResult(
                entries = pkgEntries,
                usedSaf = false,
                canRequestSafHere = true,
                isAndroidDataOrObbRoot = true,
                hasRootSafGrant = false,
                message = "Tap \"Grant Access\" to unlock all subfolders at once, or tap any app folder below to allow its data & cache."
            )
        }

        // 5. For any specific subfolder (e.g. Android/data/com.example.app) without SAF grant yet
        if (isProtected) {
            return@withContext FolderListingResult(
                entries = emptyList(),
                usedSaf = false,
                canRequestSafHere = true,
                isAndroidDataOrObbRoot = false,
                hasRootSafGrant = false,
                message = "Android protects this app folder. Tap \"Grant Folder Access\" and choose \"Use this folder\" to browse and watch all files, cache, and subfolders inside."
            )
        }

        // 6. Standard unreadable folder fallback
        return@withContext FolderListingResult(
            entries = emptyList(),
            usedSaf = false,
            canRequestSafHere = true,
            message = "Tap \"Grant Folder Access\" to allow Android to read this directory."
        )
    }

    private fun fileToEntry(child: File): ApkFileEntry {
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
        val hasSaf = if (child.isDirectory) SafAccessManager.hasGrantCovering(context, canonical) else false
        val directReadable = child.canRead() && (!child.isDirectory || child.listFiles() != null)
        return ApkFileEntry(
            name = child.name,
            path = canonical,
            parentDir = child.parent ?: canonical,
            sizeBytes = if (child.isDirectory) 0L else child.length(),
            lastModifiedMs = child.lastModified(),
            sourceBucket = classifyBucket(child, ApkSourceBucket.STORAGE),
            extension = ext,
            isDirectory = child.isDirectory,
            childCount = childCount,
            isReadable = directReadable || hasSaf,
            fileCategory = FileCategory.fromExtension(ext),
            contentUri = if (hasSaf && !child.isDirectory) {
                SafAccessManager.buildDocumentUriForPath(context, canonical)?.toString()
            } else null,
            needsSafGrant = child.isDirectory && !directReadable && !hasSaf && SafAccessManager.isProtectedAndroidDir(canonical)
        )
    }

    suspend fun readTextPreview(entry: ApkFileEntry): Result<TextPreviewResult> = withContext(Dispatchers.IO) {
        if (entry.contentUri != null || SafAccessManager.hasGrantCovering(context, entry.path)) {
            val file = File(entry.path)
            if (!file.canRead()) {
                return@withContext SafAccessManager.readSafTextPreview(context, entry, maxPreviewBytes)
            }
        }
        try {
            val file = File(entry.path)
            if (!file.exists() || !file.isFile || !file.canRead()) {
                return@withContext SafAccessManager.readSafTextPreview(context, entry, maxPreviewBytes)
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
            path.contains("/android/data") || path.contains("/android/media") || path.contains("/android/obb") -> ApkSourceBucket.DATA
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
