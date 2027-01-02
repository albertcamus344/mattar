package com.mattar.app.pdf

import android.graphics.Bitmap
import android.graphics.RectF
import java.util.LinkedHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Unique cache key for a single high-DPI rendered tile of a PDF page.
 */
data class TileKey(
    val pageIndex: Int,
    val docVersion: Int,
    val zoomBucket: Int,
    val col: Int,
    val row: Int,
    val fullPageWidthPx: Int = 0,
    val fullPageHeightPx: Int = 0,
)

/**
 * Pixel-accurate description of a bounded tile inside a zoomed full page.
 *
 * All coordinates are expressed in target zoomed-page pixel space:
 * - `[srcX], [srcY]` is the top-left origin of the tile inside `[fullPageWidthPx] x [fullPageHeightPx]`
 * - `[widthPx], [heightPx]` is the actual tile bitmap size (edge tiles are clipped to page bounds)
 */
data class TileSpec(
    val key: TileKey,
    val srcX: Int,
    val srcY: Int,
    val widthPx: Int,
    val heightPx: Int,
    val fullPageWidthPx: Int,
    val fullPageHeightPx: Int,
) {
    val normLeft: Float get() = if (fullPageWidthPx > 0) srcX.toFloat() / fullPageWidthPx else 0f
    val normTop: Float get() = if (fullPageHeightPx > 0) srcY.toFloat() / fullPageHeightPx else 0f
    val normRight: Float get() = if (fullPageWidthPx > 0) (srcX + widthPx).toFloat() / fullPageWidthPx else 1f
    val normBottom: Float get() = if (fullPageHeightPx > 0) (srcY + heightPx).toFloat() / fullPageHeightPx else 1f
}

/**
 * Pure geometry and budgeting logic for viewport-tiled high-zoom rendering.
 */
object TiledPageLayout {
    /** Resting zoom threshold above which high-DPI viewport tiles are composited over the base page. */
    const val TILED_RENDER_MIN_ZOOM: Float = 1.4f

    /** Maximum resting zoom ratio supported by the viewer. */
    const val MAX_ZOOM_RESTING: Float = 8.0f

    /** Maximum overscroll pinch zoom ratio during active gesture. */
    const val MAX_ZOOM_OVERSCROLL: Float = 8.4f

    /** Edge dimension in pixels for each rendered tile bitmap (512x512 = ~1 MB ARGB_8888). */
    const val TILE_SIZE_PX: Int = 512

    /** Maximum single-axis pixel size of a virtual zoomed page canvas (guards against overflow). */
    const val MAX_VIRTUAL_PAGE_DIM_PX: Int = 16_384

    /** Hard cap on concurrent visible tiles returned in a single frame request. */
    const val MAX_VISIBLE_TILES_PER_PAGE: Int = 24

    /**
     * Quantizes continuous zoom values into discrete buckets so tiny pinch wobble
     * does not invalidate the entire tile cache.
     */
    fun quantizeZoomBucket(zoom: Float): Int {
        val z = zoom.coerceIn(1f, MAX_ZOOM_RESTING)
        return when {
            z < TILED_RENDER_MIN_ZOOM -> 1
            z <= 2.0f -> 2
            z <= 3.0f -> 3
            z <= 4.5f -> 4
            z <= 6.25f -> 6
            else -> 8
        }
    }

    /**
     * Computes only the tiles intersecting [visibleNormRect] (normalized 0..1 page coordinates),
     * ordered by distance to the viewport center so the focal area sharpens first.
     */
    fun computeVisibleTileSpecs(
        pageIndex: Int,
        docVersion: Int,
        zoom: Float,
        basePageWidthPx: Int,
        basePageHeightPx: Int,
        visibleNormRect: RectF,
        tileSizePx: Int = TILE_SIZE_PX,
        maxTiles: Int = MAX_VISIBLE_TILES_PER_PAGE,
        viewCropNorm: RectF? = null,
    ): List<TileSpec> {
        if (zoom < TILED_RENDER_MIN_ZOOM) return emptyList()
        if (basePageWidthPx <= 0 || basePageHeightPx <= 0 || tileSizePx <= 0) return emptyList()

        val bucket = quantizeZoomBucket(zoom)
        val uniformScale = minOf(
            bucket.toDouble(),
            MAX_VIRTUAL_PAGE_DIM_PX.toDouble() / basePageWidthPx.toDouble(),
            MAX_VIRTUAL_PAGE_DIM_PX.toDouble() / basePageHeightPx.toDouble(),
        ).coerceAtLeast(1.0)
        val fullW = (basePageWidthPx.toDouble() * uniformScale).toInt().coerceIn(1, MAX_VIRTUAL_PAGE_DIM_PX)
        val fullH = (basePageHeightPx.toDouble() * uniformScale).toInt().coerceIn(1, MAX_VIRTUAL_PAGE_DIM_PX)

        var l = visibleNormRect.left.coerceIn(0f, 1f)
        var t = visibleNormRect.top.coerceIn(0f, 1f)
        var r = visibleNormRect.right.coerceIn(l, 1f)
        var b = visibleNormRect.bottom.coerceIn(t, 1f)
        if (viewCropNorm != null) {
            val cl = viewCropNorm.left.coerceIn(0f, 0.9f)
            val ct = viewCropNorm.top.coerceIn(0f, 0.9f)
            val cr = viewCropNorm.right.coerceIn(cl + 0.05f, 1f)
            val cb = viewCropNorm.bottom.coerceIn(ct + 0.05f, 1f)
            l = max(l, cl)
            t = max(t, ct)
            r = min(r, cr)
            b = min(b, cb)
        }
        if (r - l <= 0.001f || b - t <= 0.001f) return emptyList()

        val numCols = ceil(fullW.toDouble() / tileSizePx).toInt().coerceAtLeast(1)
        val numRows = ceil(fullH.toDouble() / tileSizePx).toInt().coerceAtLeast(1)

        val startCol = floor((l * fullW) / tileSizePx).toInt().coerceIn(0, numCols - 1)
        val endCol = floor(((r * fullW) - 0.01f) / tileSizePx).toInt().coerceIn(startCol, numCols - 1)
        val startRow = floor((t * fullH) / tileSizePx).toInt().coerceIn(0, numRows - 1)
        val endRow = floor(((b * fullH) - 0.01f) / tileSizePx).toInt().coerceIn(startRow, numRows - 1)

        val centerX = (l + r) * 0.5f * fullW
        val centerY = (t + b) * 0.5f * fullH

        val result = ArrayList<TileSpec>((endCol - startCol + 1) * (endRow - startRow + 1))
        for (row in startRow..endRow) {
            for (col in startCol..endCol) {
                val srcX = col * tileSizePx
                val srcY = row * tileSizePx
                val w = min(tileSizePx, fullW - srcX).coerceAtLeast(1)
                val h = min(tileSizePx, fullH - srcY).coerceAtLeast(1)
                result.add(
                    TileSpec(
                        key = TileKey(
                            pageIndex = pageIndex,
                            docVersion = docVersion,
                            zoomBucket = bucket,
                            col = col,
                            row = row,
                            fullPageWidthPx = fullW,
                            fullPageHeightPx = fullH,
                        ),
                        srcX = srcX,
                        srcY = srcY,
                        widthPx = w,
                        heightPx = h,
                        fullPageWidthPx = fullW,
                        fullPageHeightPx = fullH,
                    ),
                )
            }
        }

        return result
            .sortedBy { spec ->
                val dx = (spec.srcX + spec.widthPx * 0.5f) - centerX
                val dy = (spec.srcY + spec.heightPx * 0.5f) - centerY
                dx * dx + dy * dy
            }
            .take(max(1, maxTiles))
    }
}

/**
 * Thread-safe, strictly byte-bounded LRU cache for high-zoom PDF page tile bitmaps.
 */
class TiledPageBitmapCache(
    val maxBytes: Long = 48L * 1024L * 1024L,
) {
    private val map = LinkedHashMap<TileKey, Bitmap>(32, 0.75f, true)
    private var currentBytes: Long = 0L

    @Synchronized
    fun get(key: TileKey): Bitmap? {
        val bmp = map[key] ?: return null
        if (bmp.isRecycled) {
            map.remove(key)
            currentBytes = (currentBytes - estimateBytes(bmp)).coerceAtLeast(0L)
            return null
        }
        return bmp
    }

    @Synchronized
    fun put(key: TileKey, bitmap: Bitmap) {
        val existing = map.remove(key)
        if (existing != null) {
            currentBytes = (currentBytes - estimateBytes(existing)).coerceAtLeast(0L)
        }
        map[key] = bitmap
        currentBytes += estimateBytes(bitmap)
        trimToBudget()
    }

    @Synchronized
    fun evictVersionMismatch(activeDocVersion: Int) {
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val (k, bmp) = it.next()
            if (k.docVersion != activeDocVersion) {
                currentBytes = (currentBytes - estimateBytes(bmp)).coerceAtLeast(0L)
                it.remove()
            }
        }
    }

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun totalBytes(): Long = currentBytes

    @Synchronized
    fun clear() {
        map.clear()
        currentBytes = 0L
    }

    private fun trimToBudget() {
        val it = map.entries.iterator()
        while (currentBytes > maxBytes && it.hasNext()) {
            val entry = it.next()
            currentBytes = (currentBytes - estimateBytes(entry.value)).coerceAtLeast(0L)
            it.remove()
        }
    }

    private fun estimateBytes(bitmap: Bitmap): Long {
        val bpp = when (bitmap.config) {
            Bitmap.Config.ALPHA_8 -> 1L
            Bitmap.Config.RGB_565 -> 2L
            else -> 4L
        }
        return bitmap.width.toLong() * bitmap.height.toLong() * bpp
    }
}
