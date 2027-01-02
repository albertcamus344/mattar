package com.mattar.app.features.create.scanner

import android.content.Context
import android.util.Log
import com.mattar.app.data.BoundedBitmapDecoder
import com.mattar.app.data.ScanExportFormat
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.features.create.ScanFilterPreset
import com.mattar.app.features.create.ScannedPageItem
import com.mattar.app.features.create.ScannerPageCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class ScanDraftSummary(
    val sessionId: String,
    val draftDir: File,
    val pageCount: Int,
    val outputTitle: String,
    val updatedAtMs: Long,
)

internal data class ScanDraftPageEntry(
    val id: String,
    val rawCacheKey: String,
    val filter: ScanFilterPreset,
    val rotationDeg: Int,
    val cropLeftPct: Float,
    val cropTopPct: Float,
    val cropRightPct: Float,
    val cropBottomPct: Float,
    val quad: DocumentQuad?,
    val cleanPage: Boolean,
    val cleanStrength: Float,
    val flattenPage: Boolean,
    val flattenStrength: Float,
    val removeFingers: Boolean,
    val autoCropConfidence: Float,
)

internal data class ScanDraftManifest(
    val sessionId: String,
    val updatedAtMs: Long,
    val outputTitle: String,
    val selectedPageIndex: Int,
    val reviewMode: Boolean,
    val captureMode: ScanCaptureMode,
    val exportOptions: ScanExportOptions,
    val pages: List<ScanDraftPageEntry>,
)

internal data class RehydratedScanDraft(
    val manifest: ScanDraftManifest,
    val pages: List<ScannedPageItem>,
    val skippedPages: Int,
)

/**
 * Non-evictable scan draft storage under `context.filesDir/scan_drafts/<session_id>/`.
 *
 * Writes `draft_manifest.json` atomically off the main thread (`tmp` -> `fsync` -> atomic move),
 * rehydrates pages safely by skipping missing/corrupt raw JPEGs, and sweeps abandoned drafts
 * older than 30 days along with legacy `cacheDir/mattar_scan_*` directories.
 */
object ScanDraftRepository {
    private const val TAG = "ScanDraftRepository"
    internal const val DRAFTS_ROOT_DIR_NAME = "scan_drafts"
    internal const val MANIFEST_FILE_NAME = "draft_manifest.json"
    private const val MANIFEST_VERSION = 1
    internal const val DRAFT_RETENTION_MS = 30L * 24L * 60L * 60L * 1000L

    fun draftsRoot(filesDir: File): File = File(filesDir, DRAFTS_ROOT_DIR_NAME)

    fun sessionDir(filesDir: File, sessionId: String): File =
        File(draftsRoot(filesDir), sessionId).apply { mkdirs() }

    internal fun serializeManifest(manifest: ScanDraftManifest): String {
        val root = JSONObject().apply {
            put("version", MANIFEST_VERSION)
            put("sessionId", manifest.sessionId)
            put("updatedAtMs", manifest.updatedAtMs)
            put("outputTitle", manifest.outputTitle)
            put("selectedPageIndex", manifest.selectedPageIndex)
            put("reviewMode", manifest.reviewMode)
            put("captureMode", manifest.captureMode.name)
            put(
                "exportOptions",
                JSONObject().apply {
                    put("format", manifest.exportOptions.format.name)
                    put("pageSize", manifest.exportOptions.pageSize.name)
                    put("quality", manifest.exportOptions.quality.name)
                    put("embedOcrText", manifest.exportOptions.embedOcrText)
                },
            )
            val pagesArray = JSONArray()
            manifest.pages.forEach { page ->
                pagesArray.put(
                    JSONObject().apply {
                        put("id", page.id)
                        put("rawCacheKey", page.rawCacheKey)
                        put("filter", page.filter.name)
                        put("rotationDeg", page.rotationDeg)
                        put("cropLeftPct", page.cropLeftPct.toDouble())
                        put("cropTopPct", page.cropTopPct.toDouble())
                        put("cropRightPct", page.cropRightPct.toDouble())
                        put("cropBottomPct", page.cropBottomPct.toDouble())
                        page.quad?.let { q ->
                            put(
                                "quad",
                                JSONObject().apply {
                                    put("tlX", q.topLeft.x.toDouble())
                                    put("tlY", q.topLeft.y.toDouble())
                                    put("trX", q.topRight.x.toDouble())
                                    put("trY", q.topRight.y.toDouble())
                                    put("brX", q.bottomRight.x.toDouble())
                                    put("brY", q.bottomRight.y.toDouble())
                                    put("blX", q.bottomLeft.x.toDouble())
                                    put("blY", q.bottomLeft.y.toDouble())
                                },
                            )
                        }
                        put("cleanPage", page.cleanPage)
                        put("cleanStrength", page.cleanStrength.toDouble())
                        put("flattenPage", page.flattenPage)
                        put("flattenStrength", page.flattenStrength.toDouble())
                        put("removeFingers", page.removeFingers)
                        put("autoCropConfidence", page.autoCropConfidence.toDouble())
                    },
                )
            }
            put("pages", pagesArray)
        }
        return root.toString()
    }

    internal fun parseManifest(jsonText: String): ScanDraftManifest? = runCatching {
        val root = JSONObject(jsonText)
        val sessionId = root.optString("sessionId").trim()
        if (sessionId.isEmpty()) return null
        val updatedAtMs = root.optLong("updatedAtMs", 0L)
        val outputTitle = root.optString("outputTitle", "Scanned Document.pdf")
        val selectedPageIndex = root.optInt("selectedPageIndex", 0)
        val reviewMode = root.optBoolean("reviewMode", true)
        val captureMode = ScanCaptureMode.entries.firstOrNull {
            it.name.equals(root.optString("captureMode"), ignoreCase = true)
        } ?: ScanCaptureMode.DOCUMENT
        val optsObj = root.optJSONObject("exportOptions")
        val exportOptions = if (optsObj != null) {
            ScanExportOptions(
                pageSize = ScanPdfPageSize.entries.firstOrNull {
                    it.name.equals(optsObj.optString("pageSize"), ignoreCase = true)
                } ?: ScanPdfPageSize.A4,
                quality = ScanPdfQuality.entries.firstOrNull {
                    it.name.equals(optsObj.optString("quality"), ignoreCase = true)
                } ?: ScanPdfQuality.STANDARD,
                embedOcrText = optsObj.optBoolean("embedOcrText", false),
                format = ScanExportFormat.entries.firstOrNull {
                    it.name.equals(optsObj.optString("format"), ignoreCase = true)
                } ?: ScanExportFormat.PDF,
            )
        } else {
            ScanExportOptions()
        }

        val pagesArray = root.optJSONArray("pages") ?: JSONArray()
        val pages = buildList {
            for (i in 0 until pagesArray.length()) {
                val obj = pagesArray.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val rawKey = obj.optString("rawCacheKey").trim()
                if (id.isEmpty() || rawKey.isEmpty()) continue
                val filter = ScanFilterPreset.entries.firstOrNull {
                    it.name.equals(obj.optString("filter"), ignoreCase = true)
                } ?: ScanFilterPreset.ENHANCED_COLOR
                val quadObj = obj.optJSONObject("quad")
                val quad = if (quadObj != null) {
                    DocumentQuad(
                        topLeft = NormalizedPoint(
                            quadObj.optDouble("tlX", 0.0).toFloat(),
                            quadObj.optDouble("tlY", 0.0).toFloat(),
                        ),
                        topRight = NormalizedPoint(
                            quadObj.optDouble("trX", 1.0).toFloat(),
                            quadObj.optDouble("trY", 0.0).toFloat(),
                        ),
                        bottomRight = NormalizedPoint(
                            quadObj.optDouble("brX", 1.0).toFloat(),
                            quadObj.optDouble("brY", 1.0).toFloat(),
                        ),
                        bottomLeft = NormalizedPoint(
                            quadObj.optDouble("blX", 0.0).toFloat(),
                            quadObj.optDouble("blY", 1.0).toFloat(),
                        ),
                    )
                } else {
                    null
                }
                add(
                    ScanDraftPageEntry(
                        id = id,
                        rawCacheKey = rawKey,
                        filter = filter,
                        rotationDeg = obj.optInt("rotationDeg", 0),
                        cropLeftPct = obj.optDouble("cropLeftPct", 0.04).toFloat(),
                        cropTopPct = obj.optDouble("cropTopPct", 0.04).toFloat(),
                        cropRightPct = obj.optDouble("cropRightPct", 0.96).toFloat(),
                        cropBottomPct = obj.optDouble("cropBottomPct", 0.96).toFloat(),
                        quad = quad,
                        cleanPage = obj.optBoolean("cleanPage", true),
                        cleanStrength = obj.optDouble("cleanStrength", 0.72).toFloat(),
                        flattenPage = obj.optBoolean("flattenPage", false),
                        flattenStrength = obj.optDouble("flattenStrength", 0.65).toFloat(),
                        removeFingers = obj.optBoolean("removeFingers", true),
                        autoCropConfidence = obj.optDouble("autoCropConfidence", 0.0).toFloat(),
                    ),
                )
            }
        }
        ScanDraftManifest(
            sessionId = sessionId,
            updatedAtMs = updatedAtMs,
            outputTitle = outputTitle,
            selectedPageIndex = selectedPageIndex,
            reviewMode = reviewMode,
            captureMode = captureMode,
            exportOptions = exportOptions,
            pages = pages,
        )
    }.getOrNull()

    /**
     * Atomically writes `draft_manifest.json` (`tmp` -> `fd.sync()` -> atomic rename).
     */
    internal fun writeManifestAtomic(draftDir: File, manifest: ScanDraftManifest): Boolean {
        return runCatching {
            draftDir.mkdirs()
            val target = File(draftDir, MANIFEST_FILE_NAME)
            val tmp = File(draftDir, "$MANIFEST_FILE_NAME.tmp")
            val bytes = serializeManifest(manifest).toByteArray(Charsets.UTF_8)
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            true
        }.onFailure { err ->
            runCatching { Log.w(TAG, "Failed to write scan draft manifest", err) }
        }.getOrDefault(false)
    }

    internal suspend fun saveDraft(
        filesDir: File,
        pageCache: ScannerPageCache,
        sessionId: String,
        outputTitle: String,
        selectedPageIndex: Int,
        reviewMode: Boolean,
        captureMode: ScanCaptureMode,
        exportOptions: ScanExportOptions,
        pages: List<ScannedPageItem>,
    ): Boolean = withContext(Dispatchers.IO) {
        if (pages.isEmpty()) {
            deleteDraft(filesDir, sessionId)
            return@withContext true
        }
        // Ensure all pending raw JPEG writes finish flushing before committing manifest entries.
        pageCache.awaitPendingRawWrites(timeoutMs = 5_000L)
        val draftDir = sessionDir(filesDir, sessionId)
        val entries = pages.mapNotNull { item ->
            val rawKey = item.rawCacheKey?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val rawFile = pageCache.rawFileForKey(rawKey)
            if (!rawFile.exists() || rawFile.length() <= 0L) return@mapNotNull null
            ScanDraftPageEntry(
                id = item.id,
                rawCacheKey = rawKey,
                filter = item.filter,
                rotationDeg = item.rotationDeg,
                cropLeftPct = item.cropLeftPct,
                cropTopPct = item.cropTopPct,
                cropRightPct = item.cropRightPct,
                cropBottomPct = item.cropBottomPct,
                quad = item.quad,
                cleanPage = item.cleanPage,
                cleanStrength = item.cleanStrength,
                flattenPage = item.flattenPage,
                flattenStrength = item.flattenStrength,
                removeFingers = item.removeFingers,
                autoCropConfidence = item.autoCropConfidence,
            )
        }
        if (entries.isEmpty()) {
            return@withContext false
        }
        val manifest = ScanDraftManifest(
            sessionId = sessionId,
            updatedAtMs = System.currentTimeMillis(),
            outputTitle = outputTitle,
            selectedPageIndex = selectedPageIndex.coerceIn(0, entries.lastIndex),
            reviewMode = reviewMode,
            captureMode = captureMode,
            exportOptions = exportOptions,
            pages = entries,
        )
        writeManifestAtomic(draftDir, manifest)
    }

    fun findLatestRecoverableDraft(filesDir: File): ScanDraftSummary? {
        val root = draftsRoot(filesDir)
        if (!root.exists() || !root.isDirectory) return null
        val dirs = root.listFiles { file -> file.isDirectory } ?: return null
        var best: ScanDraftSummary? = null
        for (dir in dirs) {
            val manifestFile = File(dir, MANIFEST_FILE_NAME)
            if (!manifestFile.isFile) continue
            val manifest = runCatching { manifestFile.readText(Charsets.UTF_8) }
                .getOrNull()
                ?.let(::parseManifest)
                ?: continue
            val validPageCount = manifest.pages.count { entry ->
                val rawFile = File(dir, "raw_${entry.rawCacheKey}.jpg")
                rawFile.isFile && rawFile.length() > 0L
            }
            if (validPageCount <= 0) continue
            val timestamp = manifest.updatedAtMs.takeIf { it > 0L } ?: manifestFile.lastModified()
            val candidate = ScanDraftSummary(
                sessionId = manifest.sessionId,
                draftDir = dir,
                pageCount = validPageCount,
                outputTitle = manifest.outputTitle,
                updatedAtMs = timestamp,
            )
            if (best == null || candidate.updatedAtMs > best.updatedAtMs) {
                best = candidate
            }
        }
        return best
    }

    internal suspend fun rehydrateDraft(
        draftDir: File,
        pageCache: ScannerPageCache,
    ): RehydratedScanDraft? = withContext(Dispatchers.IO) {
        val manifestFile = File(draftDir, MANIFEST_FILE_NAME)
        if (!manifestFile.isFile) return@withContext null
        val manifest = runCatching { manifestFile.readText(Charsets.UTF_8) }
            .getOrNull()
            ?.let(::parseManifest)
            ?: return@withContext null

        val restoredPages = mutableListOf<ScannedPageItem>()
        var skippedPages = 0
        for (entry in manifest.pages) {
            val rawFile = pageCache.rawFileForKey(entry.rawCacheKey)
            if (!rawFile.isFile || rawFile.length() <= 0L) {
                skippedPages++
                continue
            }
            val bounds = BoundedBitmapDecoder.readBounds(rawFile)
            if (bounds == null || !BoundedBitmapDecoder.isWithinRawBounds(bounds.width, bounds.height)) {
                skippedPages++
                continue
            }
            val thumb = BoundedBitmapDecoder.decodeFile(
                file = rawFile,
                maxLongEdge = 480,
            )
            if (thumb == null || thumb.isRecycled) {
                skippedPages++
                continue
            }
            restoredPages.add(
                ScannedPageItem(
                    id = entry.id,
                    rawBitmap = thumb,
                    thumbnailBitmap = thumb,
                    filter = entry.filter,
                    rotationDeg = entry.rotationDeg,
                    cropLeftPct = entry.cropLeftPct,
                    cropTopPct = entry.cropTopPct,
                    cropRightPct = entry.cropRightPct,
                    cropBottomPct = entry.cropBottomPct,
                    quad = entry.quad,
                    cleanPage = entry.cleanPage,
                    cleanStrength = entry.cleanStrength,
                    flattenPage = entry.flattenPage,
                    flattenStrength = entry.flattenStrength,
                    removeFingers = entry.removeFingers,
                    autoCropConfidence = entry.autoCropConfidence,
                    rawCacheKey = entry.rawCacheKey,
                    isPendingProcessing = false,
                ),
            )
        }
        RehydratedScanDraft(
            manifest = manifest,
            pages = restoredPages,
            skippedPages = skippedPages,
        )
    }

    fun deleteDraft(filesDir: File, sessionId: String) {
        if (sessionId.isBlank() || sessionId.contains('/') || sessionId.contains('\\')) return
        runCatching {
            val dir = File(draftsRoot(filesDir), sessionId)
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        }
    }

    /**
     * Sweeps drafts older than 30 days under `filesDir/scan_drafts/` and legacy
     * `cacheDir/mattar_scan_*` directories.
     */
    fun sweepAbandonedDraftsAndLegacyCache(
        filesDir: File,
        cacheDir: File,
        activeSessionId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val cutoffMs = nowMs - DRAFT_RETENTION_MS
        runCatching {
            val root = draftsRoot(filesDir)
            if (root.exists() && root.isDirectory) {
                root.listFiles()?.forEach { dir ->
                    if (!dir.isDirectory) return@forEach
                    if (activeSessionId != null && dir.name == activeSessionId) return@forEach
                    val manifestFile = File(dir, MANIFEST_FILE_NAME)
                    val lastTouched = if (manifestFile.isFile) {
                        val parsed = runCatching { manifestFile.readText(Charsets.UTF_8) }
                            .getOrNull()
                            ?.let(::parseManifest)
                        parsed?.updatedAtMs?.takeIf { it > 0L } ?: manifestFile.lastModified()
                    } else {
                        dir.lastModified()
                    }
                    if (lastTouched < cutoffMs) {
                        runCatching { dir.deleteRecursively() }
                    }
                }
            }
        }
        runCatching {
            val legacyDirs = cacheDir.listFiles { file ->
                file.isDirectory && file.name.startsWith("mattar_scan_")
            } ?: return@runCatching
            for (dir in legacyDirs) {
                if (ScannerPageCache.isActiveSessionDir(dir)) continue
                runCatching { dir.deleteRecursively() }
            }
        }
    }

    fun sweepAbandonedDraftsAndLegacyCache(
        context: Context,
        activeSessionId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) = sweepAbandonedDraftsAndLegacyCache(
        filesDir = context.filesDir,
        cacheDir = context.cacheDir,
        activeSessionId = activeSessionId,
        nowMs = nowMs,
    )
}
