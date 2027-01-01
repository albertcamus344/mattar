package com.mattar.app.features.create.scanner

import android.content.Context
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.sqrt

/**
 * Shared LiteRT model loading, pixel packing, and luma quality metric utilities
 * deduplicated across [LitertDocumentDetector], [LitertUvdocDewarper], and [DocumentEdgeDetector].
 */
internal object ScannerMlUtils {
    /**
     * Loads a `.tflite` model asset as a zero-copy memory-mapped [ByteBuffer] when uncompressed,
     * falling back to reading the asset stream into a direct [ByteBuffer] if compressed.
     */
    fun loadTfliteModelBuffer(
        context: Context,
        assetPath: String,
        tag: String,
    ): ByteBuffer? {
        try {
            context.assets.openFd(assetPath).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    return fis.channel.map(
                        FileChannel.MapMode.READ_ONLY,
                        afd.startOffset,
                        afd.declaredLength,
                    )
                }
            }
        } catch (e: Exception) {
            // Fallback: read stream into a direct ByteBuffer if the asset is compressed.
            runCatching { Log.d(tag, "Falling back to stream load for model asset $assetPath", e) }
        }
        return try {
            context.assets.open(assetPath).use { input ->
                val bytes = input.readBytes()
                ByteBuffer.allocateDirect(bytes.size).apply {
                    order(ByteOrder.nativeOrder())
                    put(bytes)
                    rewind()
                }
            }
        } catch (t: Throwable) {
            Log.w(tag, "Failed to read model asset $assetPath: ${t.message}")
            null
        }
    }

    /**
     * Creates a LiteRT [Interpreter] configured with XNNPACK and bounded thread count.
     */
    fun createLitertInterpreter(
        context: Context,
        assetPath: String,
        numThreads: Int,
        tag: String,
    ): Interpreter? {
        val modelBuffer = loadTfliteModelBuffer(context, assetPath, tag) ?: return null
        val options = Interpreter.Options().apply {
            setNumThreads(numThreads.coerceIn(1, 6))
            setUseXNNPACK(true)
        }
        return Interpreter(modelBuffer, options)
    }

    /**
     * Packs ARGB [pixels] into normalized RGB floats in `[0, 1]` inside [outFloats] and
     * transfers them into [targetBuffer] with a single bulk `FloatBuffer.put()` call.
     */
    fun packArgbPixelsToRgbFloats(
        pixels: IntArray,
        outFloats: FloatArray,
        targetBuffer: FloatBuffer,
        count: Int = pixels.size,
    ) {
        val inv255 = 1f / 255f
        val n = count.coerceAtMost(pixels.size).coerceAtMost(outFloats.size / 3)
        var dst = 0
        for (i in 0 until n) {
            val px = pixels[i]
            outFloats[dst] = ((px shr 16) and 0xFF) * inv255
            outFloats[dst + 1] = ((px shr 8) and 0xFF) * inv255
            outFloats[dst + 2] = (px and 0xFF) * inv255
            dst += 3
        }
        targetBuffer.clear()
        targetBuffer.put(outFloats, 0, dst)
    }

    /**
     * Computes Laplacian variance sharpness inside [quad] over an unsigned-byte luma grid.
     */
    fun computeLumaSharpness(luma: ByteArray, w: Int, h: Int, quad: DocumentQuad): Float {
        if (w < 8 || h < 8 || luma.size < w * h) return 0f
        return computeLumaSharpnessCore(w, h, quad) { idx -> luma[idx].toInt() and 0xFF }
    }

    /**
     * Computes Laplacian variance sharpness inside [quad] over an int luma grid.
     */
    fun computeLumaSharpness(luma: IntArray, w: Int, h: Int, quad: DocumentQuad): Float {
        if (w < 8 || h < 8 || luma.size < w * h) return 0f
        return computeLumaSharpnessCore(w, h, quad) { idx -> luma[idx] }
    }

    private inline fun computeLumaSharpnessCore(
        w: Int,
        h: Int,
        quad: DocumentQuad,
        lumaAt: (Int) -> Int,
    ): Float {
        val pts = quad.points()
        val minX = pts.minOf { it.x }.coerceIn(0f, 1f)
        val maxX = pts.maxOf { it.x }.coerceIn(0f, 1f)
        val minY = pts.minOf { it.y }.coerceIn(0f, 1f)
        val maxY = pts.maxOf { it.y }.coerceIn(0f, 1f)
        val x0 = (minX * (w - 1)).toInt().coerceIn(1, w - 2)
        val x1 = (maxX * (w - 1)).toInt().coerceIn(1, w - 2)
        val y0 = (minY * (h - 1)).toInt().coerceIn(1, h - 2)
        val y1 = (maxY * (h - 1)).toInt().coerceIn(1, h - 2)
        if (x1 <= x0 || y1 <= y0) return 0f
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in y0..y1) {
            val row = y * w
            for (x in x0..x1) {
                val lap = -4.0 * lumaAt(row + x) +
                    lumaAt(row + x - 1) + lumaAt(row + x + 1) +
                    lumaAt(row - w + x) + lumaAt(row + w + x)
                sum += lap
                sumSq += lap * lap
                count++
            }
        }
        if (count < 16) return 0f
        val mean = sum / count
        return ((sumSq / count) - mean * mean).coerceAtLeast(0.0).toFloat()
    }

    /**
     * Computes interior luminance standard deviation sampled on a 20x20 grid inside `[0.14..0.86]^2`
     * of [quad] over an unsigned-byte luma grid.
     */
    fun computeInteriorContrast(luma: ByteArray, w: Int, h: Int, quad: DocumentQuad): Float {
        if (w < 8 || h < 8 || luma.size < w * h) return Float.NaN
        return computeInteriorContrastCore(w, h, quad) { idx -> (luma[idx].toInt() and 0xFF).toDouble() }
    }

    /**
     * Computes interior luminance standard deviation sampled on a 20x20 grid inside `[0.14..0.86]^2`
     * of [quad] over an int luma grid.
     */
    fun computeInteriorContrast(luma: IntArray, w: Int, h: Int, quad: DocumentQuad): Float {
        if (w < 8 || h < 8 || luma.size < w * h) return Float.NaN
        return computeInteriorContrastCore(w, h, quad) { idx -> luma[idx].toDouble() }
    }

    private inline fun computeInteriorContrastCore(
        w: Int,
        h: Int,
        quad: DocumentQuad,
        lumaAt: (Int) -> Double,
    ): Float {
        val grid = 20
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (gy in 0 until grid) {
            val v = 0.14f + 0.72f * (gy.toFloat() / (grid - 1))
            val lx = quad.topLeft.x + (quad.bottomLeft.x - quad.topLeft.x) * v
            val ly = quad.topLeft.y + (quad.bottomLeft.y - quad.topLeft.y) * v
            val rx = quad.topRight.x + (quad.bottomRight.x - quad.topRight.x) * v
            val ry = quad.topRight.y + (quad.bottomRight.y - quad.topRight.y) * v
            for (gx in 0 until grid) {
                val u = 0.14f + 0.72f * (gx.toFloat() / (grid - 1))
                val nx = (lx + (rx - lx) * u).coerceIn(0f, 1f)
                val ny = (ly + (ry - ly) * u).coerceIn(0f, 1f)
                val x = (nx * (w - 1)).toInt().coerceIn(0, w - 1)
                val y = (ny * (h - 1)).toInt().coerceIn(0, h - 1)
                val vLuma = lumaAt(y * w + x)
                sum += vLuma
                sumSq += vLuma * vLuma
                count++
            }
        }
        if (count < 16) return Float.NaN
        val mean = sum / count
        return sqrt(((sumSq / count) - mean * mean).coerceAtLeast(0.0)).toFloat()
    }
}
