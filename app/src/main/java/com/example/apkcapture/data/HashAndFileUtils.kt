package com.example.apkcapture.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class ApkArchiveInfo(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int?,
    val targetSdk: Int?,
    val permissionCount: Int
)

object HashAndFileUtils {
    private const val HASH_BUFFER_SIZE = 64 * 1024
    // Avoid freezing IO on giant unrelated multi-GB blobs in the same folder.
    private const val MAX_HASH_BYTES = 512L * 1024L * 1024L

    fun computeSha256(file: File): String? {
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        if (file.length() > MAX_HASH_BYTES) return null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(HASH_BUFFER_SIZE)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val bytes = digest.digest()
            val hex = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                hex.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
                hex.append(Character.forDigit(b.toInt() and 0xF, 16))
            }
            hex.toString()
        } catch (_: Exception) {
            null
        }
    }

    fun computeSha256(context: Context, uriString: String, knownSizeBytes: Long = 0L): String? {
        if (knownSizeBytes > MAX_HASH_BYTES) return null
        return try {
            val stream = SafAccessManager.openSafInputStream(context, uriString) ?: return null
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(HASH_BUFFER_SIZE)
            stream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val bytes = digest.digest()
            val hex = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                hex.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
                hex.append(Character.forDigit(b.toInt() and 0xF, 16))
            }
            hex.toString()
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    fun readApkArchiveMetadata(context: Context, apkFile: File): ApkArchiveInfo? {
        if (!apkFile.exists() || !apkFile.isFile || !apkFile.canRead()) return null
        return try {
            val pm = context.packageManager
            val flags = PackageManager.GET_PERMISSIONS
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(flags.toLong())
                )
            } else {
                pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            } ?: return null

            val appInfo = info.applicationInfo
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
            ApkArchiveInfo(
                packageName = info.packageName,
                versionName = info.versionName,
                versionCode = vCode,
                minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) appInfo?.minSdkVersion else null,
                targetSdk = appInfo?.targetSdkVersion,
                permissionCount = info.requestedPermissions?.size ?: 0
            )
        } catch (_: Exception) {
            null
        }
    }
}
