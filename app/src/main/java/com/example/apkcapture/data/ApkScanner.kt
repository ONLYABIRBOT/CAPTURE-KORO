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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

object StoragePermissionHelper {
    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val read = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            read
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

class ApkScanner(private val context: Context) {
    private val maxDepth = 6
    private val maxEntries = 500

    suspend fun scanAllApks(): List<ApkFileEntry> = withContext(Dispatchers.IO) {
        val discovered = LinkedHashMap<String, ApkFileEntry>()
        val roots = buildScanRoots()

        for ((root, bucket) in roots) {
            currentCoroutineContext().ensureActive()
            if (!root.exists() || !root.isDirectory || !root.canRead()) continue
            scanDirectory(root, bucket, depth = 0, out = discovered)
            if (discovered.size >= maxEntries) break
        }

        discovered.values.sortedByDescending { it.lastModifiedMs }
    }

    private fun buildScanRoots(): List<Pair<File, ApkSourceBucket>> {
        val list = mutableListOf<Pair<File, ApkSourceBucket>>()
        val externalRoot = Environment.getExternalStorageDirectory()

        list += File(externalRoot, "Download") to ApkSourceBucket.DOWNLOADS
        list += File(externalRoot, "Downloads") to ApkSourceBucket.DOWNLOADS
        list += File(externalRoot, "Documents") to ApkSourceBucket.DOCUMENTS
        list += File(externalRoot, "APKs") to ApkSourceBucket.STORAGE
        list += File(externalRoot, "Android/data") to ApkSourceBucket.DATA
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
        out: MutableMap<String, ApkFileEntry>
    ) {
        if (depth > maxDepth || out.size >= maxEntries) return
        currentCoroutineContext().ensureActive()

        val name = dir.name
        // Skip internal capture logs and hidden system thumbnail caches
        if (name.equals("captures", ignoreCase = true) && dir.parentFile == context.filesDir) return
        if (name.equals(".thumbnails", ignoreCase = true)) return

        val children = try {
            dir.listFiles()
        } catch (_: SecurityException) {
            null
        } ?: return

        for (child in children) {
            if (out.size >= maxEntries) return
            currentCoroutineContext().ensureActive()

            if (child.isDirectory) {
                val childBucket = classifyBucket(child, defaultBucket)
                scanDirectory(child, childBucket, depth + 1, out)
            } else if (child.isFile && child.name.endsWith(".apk", ignoreCase = true)) {
                val canonical = try {
                    child.canonicalPath
                } catch (_: Exception) {
                    child.absolutePath
                }
                if (!out.containsKey(canonical)) {
                    val bucket = classifyBucket(child, defaultBucket)
                    out[canonical] = ApkFileEntry(
                        name = child.name,
                        path = canonical,
                        parentDir = child.parent ?: canonical,
                        sizeBytes = child.length(),
                        lastModifiedMs = child.lastModified(),
                        sourceBucket = bucket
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
            path.contains("/android/data") -> ApkSourceBucket.DATA
            path.startsWith(context.filesDir.absolutePath.lowercase()) -> ApkSourceBucket.INTERNAL
            context.getExternalFilesDir(null)?.let {
                path.startsWith(it.absolutePath.lowercase())
            } == true -> ApkSourceBucket.INTERNAL
            else -> fallback
        }
    }

    suspend fun enrichMetadata(entry: ApkFileEntry): ApkFileEntry = withContext(Dispatchers.IO) {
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
