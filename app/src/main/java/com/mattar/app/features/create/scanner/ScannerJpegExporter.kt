package com.mattar.app.features.create.scanner

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import com.mattar.app.data.ScanExportProgress
import com.mattar.app.data.ScanExportStage
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.data.ScannedPageSource
import com.mattar.app.data.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Streaming JPEG exporter for Camera Scanner pages.
 *
 * Streams one page at a time through [ScannedPageSource.renderPage] so bitmap memory stays O(1),
 * recycles only bitmaps owned by the export (`recycleAfterEmbed == true`), performs storage
 * preflight checks, and supports MediaStore (`Pictures/Mattar` on API 29+) as well as temp
 * files for SAF saving (API 26–28) and sharing (`cacheDir/shared`).
 */
internal object ScannerJpegExporter {
    private val WHITESPACE_REGEX = Regex("\\s+")
    private const val MIN_REQUIRED_BYTES_PER_PAGE = 512L * 1024L
    private const val MIN_STORAGE_HEADROOM_BYTES = 2L * 1024L * 1024L

    internal class InsufficientStorageException : IOException("Insufficient storage for JPEG export")

    fun sanitizeBaseName(rawInput: String): String {
        val cleaned = rawInput
            .map { ch ->
                when {
                    ch.isISOControl() -> ' '
                    ch == '/' || ch == '\\' || ch == ':' || ch == '*' || ch == '?' || ch == '"' || ch == '<' || ch == '>' || ch == '|' -> ' '
                    else -> ch
                }
            }
            .joinToString("")
            .trim()
            .replace(WHITESPACE_REGEX, " ")
        val withoutExt = when {
            cleaned.endsWith(".pdf", ignoreCase = true) -> cleaned.dropLast(4).trim()
            cleaned.endsWith(".jpeg", ignoreCase = true) -> cleaned.dropLast(5).trim()
            cleaned.endsWith(".jpg", ignoreCase = true) -> cleaned.dropLast(4).trim()
            else -> cleaned
        }
        return withoutExt.trimStart('.').trim().ifEmpty { "Scan" }
    }

    fun buildFileName(
        baseName: String,
        pageIndex: Int,
        totalPages: Int,
    ): String {
        val safeBase = sanitizeBaseName(baseName)
        return if (totalPages <= 1) {
            "$safeBase.jpg"
        } else {
            "${safeBase}_page_${pageIndex + 1}.jpg"
        }
    }

    @android.annotation.SuppressLint("UsableSpace")
    internal fun hasSufficientStorage(
        directory: File,
        pageCount: Int,
        usableBytesOverride: Long? = null,
    ): Boolean {
        val needed = pageCount.coerceAtLeast(1).toLong() * MIN_REQUIRED_BYTES_PER_PAGE + MIN_STORAGE_HEADROOM_BYTES
        val available = usableBytesOverride ?: runCatching {
            val target = if (directory.exists()) directory else (directory.parentFile ?: directory)
            StatFs(target.absolutePath).availableBytes.takeIf { it > 0L } ?: target.usableSpace
        }.getOrDefault(Long.MAX_VALUE)
        return available >= needed
    }

    suspend fun exportPagesToMediaStoreJpegs(
        context: Context,
        source: ScannedPageSource,
        baseName: String,
        quality: ScanPdfQuality = ScanPdfQuality.STANDARD,
        onProgress: (ScanExportProgress) -> Unit = {},
        checkCancelled: () -> Unit = {},
        usableBytesOverride: Long? = null,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "MediaStore RELATIVE_PATH JPEG export requires API 29+"
            }
            val totalPages = source.pageCount
            require(totalPages > 0) { "No scanned pages to export" }
            if (!hasSufficientStorage(context.cacheDir, totalPages, usableBytesOverride)) {
                throw InsufficientStorageException()
            }
            val jpegQualityInt = (quality.jpegQuality * 100f).roundToInt().coerceIn(50, 100)
            val resolver = context.contentResolver
            val insertedUris = mutableListOf<Uri>()
            var savedCount = 0

            try {
                for (index in 0 until totalPages) {
                    coroutineContext.ensureActive()
                    checkCancelled()
                    onProgress(
                        ScanExportProgress(
                            completedPages = index,
                            totalPages = totalPages,
                            currentPage = index + 1,
                            stage = ScanExportStage.RENDERING,
                        ),
                    )
                    val payload = source.renderPage(index)
                        ?: throw IOException("Failed to render scanned page ${index + 1}")
                    var pendingUri: Uri? = null
                    try {
                        coroutineContext.ensureActive()
                        checkCancelled()
                        val displayName = buildFileName(baseName, index, totalPages)
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            put(
                                MediaStore.Images.Media.RELATIVE_PATH,
                                "${Environment.DIRECTORY_PICTURES}/Mattar",
                            )
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        pendingUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            ?: throw IOException("Unable to create MediaStore entry for $displayName")
                        val wrote = resolver.openOutputStream(pendingUri)?.use { out ->
                            val compressed = payload.bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQualityInt, out)
                            out.flush()
                            compressed
                        } ?: false
                        if (!wrote) {
                            throw IOException("Failed to write JPEG bytes for $displayName")
                        }
                        coroutineContext.ensureActive()
                        checkCancelled()
                        val publishValues = ContentValues().apply {
                            put(MediaStore.Images.Media.IS_PENDING, 0)
                        }
                        resolver.update(pendingUri, publishValues, null, null)
                        insertedUris.add(pendingUri)
                        pendingUri = null
                        savedCount++
                        onProgress(
                            ScanExportProgress(
                                completedPages = savedCount,
                                totalPages = totalPages,
                                currentPage = index + 1,
                                stage = ScanExportStage.RENDERING,
                            ),
                        )
                    } catch (t: Throwable) {
                        pendingUri?.let { uri ->
                            runCatching { resolver.delete(uri, null, null) }
                        }
                        throw t
                    } finally {
                        if (payload.recycleAfterEmbed && !payload.bitmap.isRecycled) {
                            payload.bitmap.recycle()
                        }
                    }
                }
                onProgress(
                    ScanExportProgress(
                        completedPages = totalPages,
                        totalPages = totalPages,
                        currentPage = totalPages,
                        stage = ScanExportStage.FINALIZING,
                    ),
                )
                savedCount
            } catch (ce: CancellationException) {
                insertedUris.forEach { uri ->
                    runCatching { resolver.delete(uri, null, null) }
                }
                throw ce
            } finally {
                runCatching { source.close() }
            }
        }
    }

    suspend fun exportPagesToTempJpegFiles(
        targetDir: File,
        source: ScannedPageSource,
        baseName: String,
        quality: ScanPdfQuality = ScanPdfQuality.STANDARD,
        onProgress: (ScanExportProgress) -> Unit = {},
        checkCancelled: () -> Unit = {},
        usableBytesOverride: Long? = null,
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val totalPages = source.pageCount
            require(totalPages > 0) { "No scanned pages to export" }
            targetDir.mkdirs()
            if (!hasSufficientStorage(targetDir, totalPages, usableBytesOverride)) {
                throw InsufficientStorageException()
            }
            val jpegQualityInt = (quality.jpegQuality * 100f).roundToInt().coerceIn(50, 100)
            val exportedFiles = mutableListOf<File>()

            try {
                for (index in 0 until totalPages) {
                    coroutineContext.ensureActive()
                    checkCancelled()
                    onProgress(
                        ScanExportProgress(
                            completedPages = index,
                            totalPages = totalPages,
                            currentPage = index + 1,
                            stage = ScanExportStage.RENDERING,
                        ),
                    )
                    val payload = source.renderPage(index)
                        ?: throw IOException("Failed to render scanned page ${index + 1}")
                    val outFile = File(targetDir, buildFileName(baseName, index, totalPages))
                    try {
                        coroutineContext.ensureActive()
                        checkCancelled()
                        val wrote = FileOutputStream(outFile).use { fos ->
                            val ok = payload.bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQualityInt, fos)
                            fos.flush()
                            ok
                        }
                        if (!wrote || !outFile.exists() || outFile.length() <= 0L) {
                            throw IOException("Failed to write JPEG file ${outFile.name}")
                        }
                        exportedFiles.add(outFile)
                        onProgress(
                            ScanExportProgress(
                                completedPages = exportedFiles.size,
                                totalPages = totalPages,
                                currentPage = index + 1,
                                stage = ScanExportStage.RENDERING,
                            ),
                        )
                    } catch (t: Throwable) {
                        runCatching { outFile.delete() }
                        throw t
                    } finally {
                        if (payload.recycleAfterEmbed && !payload.bitmap.isRecycled) {
                            payload.bitmap.recycle()
                        }
                    }
                }
                onProgress(
                    ScanExportProgress(
                        completedPages = totalPages,
                        totalPages = totalPages,
                        currentPage = totalPages,
                        stage = ScanExportStage.FINALIZING,
                    ),
                )
                exportedFiles
            } catch (t: Throwable) {
                exportedFiles.forEach { file -> runCatching { file.delete() } }
                throw t
            } finally {
                runCatching { source.close() }
            }
        }
    }
}
