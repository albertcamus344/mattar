package com.mattar.app.data

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

internal data class IncomingUriClassification(
    val imageUris: List<Uri>,
    val pdfUris: List<Uri>,
    val unsupportedCount: Int,
)

data class PendingSharedImageBatch(
    val batchId: String,
    val batchDir: File,
    val uris: List<Uri>,
)

internal data class StagedImageImportResult(
    val batch: PendingSharedImageBatch?,
    val skippedCount: Int,
)

/**
 * Classifies incoming share intents (image vs PDF), immediately stages shared images into an
 * app-private cache directory while transient URI read grants are active, validates allowlisted
 * staged files without weakening [ImportUriValidator], and cleans up temporary staged batches.
 */
object SharedImageImportStaging {
    private const val TAG = "SharedImageImportStaging"
    internal const val STAGING_DIR_NAME = "shared_image_imports"
    private const val MAX_STAGED_FILE_BYTES = 64L * 1024L * 1024L

    private val IMAGE_EXTENSIONS = setOf(
        "jpg",
        "jpeg",
        "png",
        "webp",
        "bmp",
        "gif",
        "heic",
        "heif",
        "avif",
    )

    internal fun stagingRoot(context: Context): File = File(context.cacheDir, STAGING_DIR_NAME)

    /**
     * Classifies [uris] (already validated by [ImportUriValidator.isAllowedExternalUri]) into
     * image URIs, PDF URIs, and unsupported items.
     */
    internal fun classifyIncomingUris(
        context: Context,
        intent: Intent?,
        uris: List<Uri>,
    ): IncomingUriClassification {
        if (uris.isEmpty()) {
            return IncomingUriClassification(emptyList(), emptyList(), 0)
        }
        val intentMime = intent?.type?.trim()?.lowercase(Locale.US)
        val isViewIntent = intent?.action == Intent.ACTION_VIEW
        val imageUris = mutableListOf<Uri>()
        val pdfUris = mutableListOf<Uri>()
        var unsupportedCount = 0

        for (uri in uris) {
            val resolvedMime = runCatching { context.contentResolver.getType(uri) }
                .getOrNull()
                ?.trim()
                ?.lowercase(Locale.US)
            val inferredMime = inferMimeFromUriExtension(uri)
            val effectiveMime = resolvedMime?.takeUnless {
                it.isEmpty() || it == "*/*" || it == "application/octet-stream"
            } ?: inferredMime
                ?: if (!hasExplicitFileExtension(uri)) {
                    intentMime?.takeUnless { it.isEmpty() || it == "*/*" }
                } else {
                    null
                }

            when {
                effectiveMime != null && effectiveMime.startsWith("image/") -> {
                    if (isViewIntent) {
                        // Mattar never handles ACTION_VIEW for images.
                        unsupportedCount++
                    } else {
                        imageUris.add(uri)
                    }
                }
                effectiveMime == "application/pdf" -> pdfUris.add(uri)
                isViewIntent -> pdfUris.add(uri)
                else -> unsupportedCount++
            }
        }
        return IncomingUriClassification(
            imageUris = imageUris,
            pdfUris = pdfUris,
            unsupportedCount = unsupportedCount,
        )
    }

    private fun inferMimeFromUriExtension(uri: Uri): String? {
        val segment = uri.lastPathSegment?.trim()?.lowercase(Locale.US) ?: return null
        val dotIdx = segment.lastIndexOf('.')
        if (dotIdx < 0 || dotIdx == segment.lastIndex) return null
        val ext = segment.substring(dotIdx + 1)
        return when {
            ext == "pdf" -> "application/pdf"
            ext in IMAGE_EXTENSIONS -> "image/$ext"
            else -> null
        }
    }

    private fun hasExplicitFileExtension(uri: Uri): Boolean {
        val segment = uri.lastPathSegment?.trim() ?: return false
        val dotIdx = segment.lastIndexOf('.')
        return dotIdx > 0 && dotIdx < segment.lastIndex
    }

    /**
     * Streams each validated image URI into `cacheDir/shared_image_imports/<batch_id>/` on
     * [Dispatchers.IO] and verifies it is a decodable image within [BoundedBitmapDecoder] bounds.
     */
    internal suspend fun stageImageUris(
        context: Context,
        uris: List<Uri>,
    ): StagedImageImportResult = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext StagedImageImportResult(batch = null, skippedCount = 0)
        }
        val batchId = UUID.randomUUID().toString()
        val batchDir = File(stagingRoot(context), batchId).apply { mkdirs() }
        val stagedUris = mutableListOf<Uri>()
        var skippedCount = 0

        try {
            uris.forEachIndexed { index, uri ->
                coroutineContext.ensureActive()
                if (!ImportUriValidator.isAllowedExternalUri(context, uri)) {
                    skippedCount++
                    return@forEachIndexed
                }
                val destFile = File(batchDir, "shared_img_${index}_${UUID.randomUUID()}.img")
                val copied = copyBoundedStream(context, uri, destFile)
                if (!copied || !isDecodableImageFile(destFile)) {
                    runCatching { destFile.delete() }
                    skippedCount++
                    return@forEachIndexed
                }
                stagedUris.add(Uri.fromFile(destFile))
            }
        } catch (t: Throwable) {
            runCatching { batchDir.deleteRecursively() }
            throw t
        }

        if (stagedUris.isEmpty()) {
            runCatching { batchDir.deleteRecursively() }
            StagedImageImportResult(batch = null, skippedCount = skippedCount)
        } else {
            StagedImageImportResult(
                batch = PendingSharedImageBatch(
                    batchId = batchId,
                    batchDir = batchDir,
                    uris = stagedUris,
                ),
                skippedCount = skippedCount,
            )
        }
    }

    private fun copyBoundedStream(context: Context, uri: Uri, destFile: File): Boolean {
        return runCatching {
            val input = context.contentResolver.openInputStream(uri) ?: return false
            input.use { stream ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_STAGED_FILE_BYTES) {
                            return false
                        }
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                    total > 0L
                }
            }
        }.getOrDefault(false)
    }

    internal fun isDecodableImageFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }
        return BoundedBitmapDecoder.isWithinRawBounds(opts.outWidth, opts.outHeight)
    }

    /**
     * Strict allowlist check for app-owned staged image `file://` URIs inside
     * `cacheDir/shared_image_imports/`. Never weakens [ImportUriValidator] for arbitrary paths.
     */
    fun isAllowedStagedImageUri(context: Context, uri: Uri?): Boolean {
        if (uri == null) return false
        if (!uri.scheme.equals("file", ignoreCase = true)) return false
        val rawPath = uri.path
        if (rawPath.isNullOrBlank() || rawPath.contains('\u0000')) return false
        return try {
            val root = stagingRoot(context).canonicalFile.toPath()
            val targetFile = File(rawPath).canonicalFile
            val targetPath = targetFile.toPath()
            targetPath.startsWith(root) && targetPath != root && targetFile.isFile
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to validate staged image URI", e) }
            false
        }
    }

    /**
     * Deletes a single staged batch directory if it is confined inside `cacheDir/shared_image_imports/`.
     */
    fun cleanupBatchDir(context: Context, batchDirPath: String?) {
        if (batchDirPath.isNullOrBlank() || batchDirPath.contains('\u0000')) return
        runCatching {
            val root = stagingRoot(context).canonicalFile.toPath()
            val dir = File(batchDirPath).canonicalFile
            val dirPath = dir.toPath()
            if (dirPath.startsWith(root) && dirPath != root && dir.exists()) {
                dir.deleteRecursively()
            }
        }
    }

    /**
     * Sweeps abandoned staging folders under `cacheDir/shared_image_imports/` on startup.
     */
    fun sweepStaleStagingDirs(context: Context, activeBatchIds: Set<String> = emptySet()) {
        runCatching {
            val root = stagingRoot(context)
            if (!root.exists() || !root.isDirectory) return
            val children = root.listFiles() ?: return
            for (child in children) {
                if (child.name in activeBatchIds) continue
                runCatching { child.deleteRecursively() }
            }
        }
    }
}
