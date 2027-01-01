package com.mattar.app.data

import android.content.Context
import android.os.StatFs
import com.mattar.app.R
import com.mattar.app.features.create.ScannerPageCache
import com.mattar.app.model.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class StoragePreflightResult(
    val hasEnoughSpace: Boolean,
    val requiredBytes: Long,
    val availableBytes: Long,
    val targetDir: File,
)

data class AppStorageUsage(
    val documentsBytes: Long,
    val tempCacheBytes: Long,
)

/**
 * Verifies free space via [StatFs] before large disk writes (PDF import, scan export, merge)
 * and computes/clears safe temporary cache directories without touching user documents,
 * metadata, saved signatures, or active scanner sessions.
 */
class StoragePreflightChecker(
    private val availableBytesProvider: (File) -> Long = ::defaultAvailableBytes,
) {
    suspend fun checkAvailableSpace(
        context: Context,
        estimatedOutputBytes: Long,
        safetyBufferBytes: Long = DEFAULT_SAFETY_BUFFER_BYTES,
    ): StoragePreflightResult = withContext(Dispatchers.IO) {
        checkAvailableSpaceSync(
            context = context,
            estimatedOutputBytes = estimatedOutputBytes,
            safetyBufferBytes = safetyBufferBytes,
        )
    }

    fun checkAvailableSpaceSync(
        context: Context,
        estimatedOutputBytes: Long,
        safetyBufferBytes: Long = DEFAULT_SAFETY_BUFFER_BYTES,
    ): StoragePreflightResult {
        val safeEstimate = estimatedOutputBytes.coerceAtLeast(0L)
        val safeBuffer = safetyBufferBytes.coerceAtLeast(0L)
        val required = safeEstimate + safeBuffer

        val filesDir = context.filesDir.apply { mkdirs() }
        val cacheDir = context.cacheDir.apply { mkdirs() }

        val filesAvailable = availableBytesProvider(filesDir)
        if (filesAvailable in 0L until required) {
            return StoragePreflightResult(
                hasEnoughSpace = false,
                requiredBytes = required,
                availableBytes = filesAvailable,
                targetDir = filesDir,
            )
        }
        val cacheAvailable = availableBytesProvider(cacheDir)
        if (cacheAvailable in 0L until required) {
            return StoragePreflightResult(
                hasEnoughSpace = false,
                requiredBytes = required,
                availableBytes = cacheAvailable,
                targetDir = cacheDir,
            )
        }
        val minAvailable = when {
            filesAvailable >= 0L && cacheAvailable >= 0L -> minOf(filesAvailable, cacheAvailable)
            filesAvailable >= 0L -> filesAvailable
            cacheAvailable >= 0L -> cacheAvailable
            else -> Long.MAX_VALUE
        }
        return StoragePreflightResult(
            hasEnoughSpace = true,
            requiredBytes = required,
            availableBytes = minAvailable,
            targetDir = filesDir,
        )
    }

    fun formatLowStorageMessage(
        context: Context,
        result: StoragePreflightResult,
    ): String {
        return if (result.requiredBytes > 0L && result.availableBytes >= 0L) {
            context.getString(
                R.string.error_insufficient_storage_detail,
                formatBytes(result.requiredBytes),
                formatBytes(result.availableBytes),
            )
        } else {
            context.getString(R.string.error_insufficient_storage)
        }
    }

    companion object {
        const val DEFAULT_SAFETY_BUFFER_BYTES: Long = 10L * 1024L * 1024L
        const val DEFAULT_FALLBACK_IMPORT_ESTIMATE_BYTES: Long = 1L * 1024L * 1024L
        const val ESTIMATED_BYTES_PER_SCAN_PAGE: Long = 512L * 1024L

        private val SAFE_CACHE_SUBDIRS = listOf(
            "thumbnails",
            "store_temp",
            "sig_temp",
            "shared",
        )

        private fun defaultAvailableBytes(dir: File): Long {
            return runSuspendCatching {
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                val statTarget = if (dir.exists()) dir else dir.parentFile ?: dir
                val statFs = StatFs(statTarget.absolutePath)
                if (statFs.totalBytes <= 0L) -1L else statFs.availableBytes
            }.getOrDefault(-1L)
        }

        private fun safeTempCacheDirectories(
            cacheDir: File,
            isActiveScanSessionDir: (File) -> Boolean = ScannerPageCache::isActiveSessionDir,
        ): List<File> {
            val dirs = mutableListOf<File>()
            for (name in SAFE_CACHE_SUBDIRS) {
                val sub = File(cacheDir, name)
                if (sub.exists() && sub.isDirectory) {
                    dirs.add(sub)
                }
            }
            cacheDir.listFiles { file ->
                file.isDirectory &&
                    file.name.startsWith("mattar_scan_") &&
                    !isActiveScanSessionDir(file)
            }?.forEach { dirs.add(it) }
            return dirs
        }

        private fun directoryBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            if (dir.isFile) return dir.length()
            var total = 0L
            val stack = ArrayDeque<File>()
            stack.add(dir)
            while (stack.isNotEmpty()) {
                val current = stack.removeLast()
                val children = current.listFiles() ?: continue
                for (child in children) {
                    if (child.isDirectory) {
                        stack.add(child)
                    } else if (child.isFile) {
                        total += child.length()
                    }
                }
            }
            return total
        }

        suspend fun computeStorageUsage(
            context: Context,
            isActiveScanSessionDir: (File) -> Boolean = ScannerPageCache::isActiveSessionDir,
        ): AppStorageUsage = withContext(Dispatchers.IO) {
            val docsDir = File(context.filesDir, "documents")
            val docsBytes = directoryBytes(docsDir)
            val cacheBytes = safeTempCacheDirectories(context.cacheDir, isActiveScanSessionDir)
                .sumOf(::directoryBytes)
            AppStorageUsage(
                documentsBytes = docsBytes,
                tempCacheBytes = cacheBytes,
            )
        }

        suspend fun clearTemporaryCache(
            context: Context,
            isActiveScanSessionDir: (File) -> Boolean = ScannerPageCache::isActiveSessionDir,
        ): Long = withContext(Dispatchers.IO) {
            var freedBytes = 0L
            val cacheDir = context.cacheDir
            for (name in SAFE_CACHE_SUBDIRS) {
                val sub = File(cacheDir, name)
                if (!sub.exists() || !sub.isDirectory) continue
                val children = sub.listFiles() ?: continue
                for (child in children) {
                    val size = directoryBytes(child)
                    val deleted = runSuspendCatching {
                        if (child.isDirectory) child.deleteRecursively() else child.delete()
                    }.getOrDefault(false)
                    if (deleted) {
                        freedBytes += size
                    }
                }
            }
            val inactiveScanDirs = cacheDir.listFiles { file ->
                file.isDirectory &&
                    file.name.startsWith("mattar_scan_") &&
                    !isActiveScanSessionDir(file)
            } ?: emptyArray()
            for (scanDir in inactiveScanDirs) {
                val size = directoryBytes(scanDir)
                if (runSuspendCatching { scanDir.deleteRecursively() }.getOrDefault(false)) {
                    freedBytes += size
                }
            }
            freedBytes
        }
    }
}
