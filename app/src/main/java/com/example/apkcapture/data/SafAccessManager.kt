package com.example.apkcapture.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import com.example.apkcapture.model.ApkFileEntry
import com.example.apkcapture.model.ApkSourceBucket
import com.example.apkcapture.model.FileCategory
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets

data class SafTreeGrant(
    val treeUri: Uri,
    val relativePath: String // e.g., "Android/data" or "Android/data/com.whatsapp"
)

data class SafChildEntry(
    val documentId: String,
    val documentUri: Uri,
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String
)

object SafAccessManager {
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    fun externalRootPath(): String = Environment.getExternalStorageDirectory().absolutePath

    fun toRelativePath(absolutePath: String): String? {
        val root = externalRootPath().trimEnd('/')
        val clean = absolutePath.trimEnd('/')
        return when {
            clean == root -> ""
            clean.startsWith("$root/") -> clean.removePrefix("$root/")
            clean.startsWith("/sdcard/") -> clean.removePrefix("/sdcard/")
            clean == "/sdcard" -> ""
            else -> null
        }
    }

    fun toAbsolutePath(relativePath: String): String {
        val root = externalRootPath().trimEnd('/')
        return if (relativePath.isBlank()) root else "$root/${relativePath.trim('/')}"
    }

    fun extractRelativePathFromTreeUri(treeUri: Uri): String? {
        if (treeUri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            when {
                docId.startsWith("primary:") -> docId.removePrefix("primary:").trim('/')
                docId == "primary" -> ""
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getPersistedGrants(context: Context): List<SafTreeGrant> {
        return context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }
            .mapNotNull { perm ->
                val rel = extractRelativePathFromTreeUri(perm.uri) ?: return@mapNotNull null
                SafTreeGrant(treeUri = perm.uri, relativePath = rel)
            }
            .sortedByDescending { it.relativePath.length }
    }

    fun hasGrantCovering(context: Context, absolutePath: String): Boolean {
        val rel = toRelativePath(absolutePath)?.trim('/') ?: return false
        return findGrantForRelativePath(context, rel) != null
    }

    fun hasExactOrParentGrant(context: Context, absolutePath: String): SafTreeGrant? {
        val rel = toRelativePath(absolutePath)?.trim('/') ?: return null
        return findGrantForRelativePath(context, rel)
    }

    private fun findGrantForRelativePath(context: Context, targetRel: String): SafTreeGrant? {
        val normalized = targetRel.trim('/')
        return getPersistedGrants(context).firstOrNull { grant ->
            val g = grant.relativePath.trim('/')
            g.isEmpty() ||
                normalized.equals(g, ignoreCase = true) ||
                normalized.startsWith("$g/", ignoreCase = true)
        }
    }

    fun persistTreePermission(context: Context, treeUri: Uri): Boolean {
        val flagsReadWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        return try {
            context.contentResolver.takePersistableUriPermission(treeUri, flagsReadWrite)
            true
        } catch (_: SecurityException) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                true
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun buildOpenDocumentTreeIntent(targetAbsolutePath: String): Intent {
        val rel = toRelativePath(targetAbsolutePath)?.trim('/') ?: "Android/data"
        val docId = if (rel.isEmpty()) "primary:" else "primary:$rel"
        val initialUri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, docId)
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri)
            }
        }
    }

    fun buildDocumentUriForPath(context: Context, absolutePath: String): Uri? {
        val rel = toRelativePath(absolutePath)?.trim('/') ?: return null
        val grant = findGrantForRelativePath(context, rel) ?: return null
        val docId = if (rel.isEmpty()) "primary:" else "primary:$rel"
        return try {
            DocumentsContract.buildDocumentUriUsingTree(grant.treeUri, docId)
        } catch (_: Exception) {
            null
        }
    }

    fun listSafChildren(
        context: Context,
        absoluteDirPath: String,
        includeHidden: Boolean
    ): List<SafChildEntry>? {
        val rel = toRelativePath(absoluteDirPath)?.trim('/') ?: return null
        val grant = findGrantForRelativePath(context, rel) ?: return null
        val parentDocId = if (rel.isEmpty()) "primary:" else "primary:$rel"
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(grant.treeUri, parentDocId)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        val results = mutableListOf<SafChildEntry>()
        return try {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    val childDocId = if (idIdx >= 0) cursor.getString(idIdx) ?: continue else continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: continue else continue
                    if (!includeHidden && name.startsWith(".")) continue
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val lastMod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    val childRel = if (rel.isEmpty()) name else "$rel/$name"
                    val childDocUri = DocumentsContract.buildDocumentUriUsingTree(grant.treeUri, childDocId)
                    results += SafChildEntry(
                        documentId = childDocId,
                        documentUri = childDocUri,
                        name = name,
                        path = toAbsolutePath(childRel),
                        isDirectory = isDir,
                        sizeBytes = if (isDir) 0L else size,
                        lastModifiedMs = lastMod,
                        mimeType = mime
                    )
                }
            }
            results.sortedWith(compareByDescending<SafChildEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        } catch (_: Exception) {
            null
        }
    }

    fun openSafInputStream(context: Context, docUriString: String): InputStream? {
        return try {
            context.contentResolver.openInputStream(Uri.parse(docUriString))
        } catch (_: Exception) {
            null
        }
    }

    fun readSafTextPreview(
        context: Context,
        entry: ApkFileEntry,
        maxBytes: Int = 64 * 1024
    ): Result<TextPreviewResult> {
        val uriStr = entry.contentUri
            ?: buildDocumentUriForPath(context, entry.path)?.toString()
            ?: return Result.failure(IllegalStateException("Grant folder access to read this file."))
        return try {
            val stream = context.contentResolver.openInputStream(Uri.parse(uriStr))
                ?: return Result.failure(IllegalStateException("Unable to open file stream."))
            val buffer = ByteArray(maxBytes)
            val readBytes = stream.use { input ->
                var offset = 0
                while (offset < maxBytes) {
                    val n = input.read(buffer, offset, maxBytes - offset)
                    if (n <= 0) break
                    offset += n
                }
                offset
            }
            val text = String(buffer, 0, readBytes, StandardCharsets.UTF_8)
            Result.success(
                TextPreviewResult(
                    fileName = entry.name,
                    filePath = entry.path,
                    content = text,
                    truncated = entry.sizeBytes > maxBytes || readBytes >= maxBytes,
                    totalBytes = if (entry.sizeBytes > 0) entry.sizeBytes else readBytes.toLong()
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun toApkFileEntry(child: SafChildEntry, parentDir: String): ApkFileEntry {
        val ext = if (child.isDirectory) "" else child.name.substringAfterLast('.', "").lowercase()
        return ApkFileEntry(
            name = child.name,
            path = child.path,
            parentDir = parentDir,
            sizeBytes = child.sizeBytes,
            lastModifiedMs = child.lastModifiedMs,
            sourceBucket = ApkSourceBucket.DATA,
            extension = ext,
            isDirectory = child.isDirectory,
            isReadable = true,
            fileCategory = FileCategory.fromExtension(ext),
            contentUri = child.documentUri.toString(),
            needsSafGrant = false
        )
    }

    fun discoverAndroidDataPackageEntries(
        context: Context,
        baseDirPath: String // .../Android/data or .../Android/obb
    ): List<ApkFileEntry> {
        val pm = context.packageManager
        val discovered = LinkedHashMap<String, String>() // pkg -> label

        // 1. Add packages that already have a persisted SAF grant under baseDirPath
        val baseRel = toRelativePath(baseDirPath)?.trim('/') ?: "Android/data"
        getPersistedGrants(context).forEach { grant ->
            val gRel = grant.relativePath.trim('/')
            if (gRel.startsWith("$baseRel/", ignoreCase = true)) {
                val pkg = gRel.removePrefix("$baseRel/").substringBefore('/')
                if (pkg.isNotBlank()) {
                    val label = try {
                        val ai = pm.getApplicationInfo(pkg, 0)
                        pm.getApplicationLabel(ai).toString()
                    } catch (_: Exception) {
                        pkg
                    }
                    discovered[pkg] = label
                }
            }
        }

        // 2. Discover launchable installed apps via <queries> (no QUERY_ALL_PACKAGES needed)
        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = try {
            pm.queryIntentActivities(launcherIntent, 0)
        } catch (_: Exception) {
            emptyList()
        }
        resolveInfos.forEach { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@forEach
            val label = try {
                ri.loadLabel(pm).toString()
            } catch (_: Exception) {
                pkg
            }
            discovered.putIfAbsent(pkg, label)
        }

        // 3. Always include this app itself
        discovered.putIfAbsent(context.packageName, "APK Capture")

        val baseClean = baseDirPath.trimEnd('/')
        return discovered.entries
            .sortedBy { it.key.lowercase() }
            .map { (pkg, appLabel) ->
                val fullPath = "$baseClean/$pkg"
                val hasGrant = hasGrantCovering(context, fullPath)
                val file = File(fullPath)
                val directReadable = file.exists() && file.canRead() && file.listFiles() != null
                ApkFileEntry(
                    name = pkg,
                    path = fullPath,
                    parentDir = baseClean,
                    sizeBytes = 0L,
                    lastModifiedMs = if (file.exists()) file.lastModified() else 0L,
                    sourceBucket = ApkSourceBucket.DATA,
                    extension = "",
                    isDirectory = true,
                    isReadable = hasGrant || directReadable,
                    fileCategory = FileCategory.OTHER,
                    packageName = appLabel.takeIf { it != pkg },
                    contentUri = if (hasGrant) buildDocumentUriForPath(context, fullPath)?.toString() else null,
                    needsSafGrant = !hasGrant && !directReadable
                )
            }
    }

    fun isProtectedAndroidDir(absolutePath: String): Boolean {
        val rel = toRelativePath(absolutePath)?.trim('/')?.lowercase() ?: return false
        return rel == "android/data" ||
            rel.startsWith("android/data/") ||
            rel == "android/obb" ||
            rel.startsWith("android/obb/")
    }

    fun isExactAndroidDataOrObbRoot(absolutePath: String): Boolean {
        val rel = toRelativePath(absolutePath)?.trim('/')?.lowercase() ?: return false
        return rel == "android/data" || rel == "android/obb"
    }
}
