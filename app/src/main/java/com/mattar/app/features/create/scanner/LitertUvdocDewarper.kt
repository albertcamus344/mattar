package com.mattar.app.features.create.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.core.graphics.scale
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * On-device LiteRT neural document unwarping grid predictor powered by UVDoc (Apache-2.0,
 * SIGGRAPH Asia 2023).
 *
 * Model I/O contract (verified against assets/models/uvdoc_grid_fp16.tflite):
 * - Input:  [1, 720, 496, 3] NHWC float32, RGB normalized to [0, 1].
 * - Output: [1, 45, 31, 2] NHWC float32 backward sampling coordinate grid `(gx, gy)` in `[-1, 1]`.
 *
 * Designed to run once post-capture per cropped page (never on live camera preview frames) and
 * feed directly into Rust `scanner_process_page` for native-resolution bicubic unwarping.
 * Gracefully returns `null` when LiteRT native runtime is absent (e.g., host JVM tests).
 */
class LitertUvdocDewarper(
    private val context: Context,
    private val assetPath: String = DEFAULT_MODEL_ASSET_PATH,
    private val numThreads: Int = 4,
) : AutoCloseable {
    private val lock = Any()
    private var interpreter: Interpreter? = null
    private var loadAttempted = false
    private var closed = false

    private var inputBuffer: ByteBuffer? = null
    private var inputFloatBuffer: FloatBuffer? = null
    private var inputFloats: FloatArray? = null
    private var outputBuffer: ByteBuffer? = null
    private var bitmapPixels: IntArray? = null

    private fun ensureInterpreterLocked(): Interpreter? {
        if (closed) return null
        if (loadAttempted) return interpreter
        loadAttempted = true
        try {
            val interp = ScannerMlUtils.createLitertInterpreter(context, assetPath, numThreads, TAG) ?: return null
            val inBuf = ByteBuffer.allocateDirect(1 * INPUT_H * INPUT_W * 3 * 4)
                .order(ByteOrder.nativeOrder())
            inputBuffer = inBuf
            inputFloatBuffer = inBuf.asFloatBuffer()
            inputFloats = FloatArray(INPUT_W * INPUT_H * 3)
            outputBuffer = ByteBuffer.allocateDirect(1 * GRID_H * GRID_W * 2 * 4)
                .order(ByteOrder.nativeOrder())
            bitmapPixels = IntArray(INPUT_W * INPUT_H)
            interpreter = interp
            Log.i(TAG, "Loaded LiteRT UVDoc grid unwarper from $assetPath (threads=$numThreads)")
            return interp
        } catch (t: Throwable) {
            Log.w(TAG, "LiteRT UVDoc unavailable; falling back to Rust dual-cue dewarper: ${t.message}")
            return null
        }
    }

    /**
     * Backward sampling coordinate grid predicted by UVDoc in normalized `[-1, 1]` coordinates.
     * Portrait pages yield `gridW = 31, gridH = 45`; landscape pages yield `gridW = 45, gridH = 31`.
     */
    class PredictedGrid(
        val gridW: Int,
        val gridH: Int,
        val coords: FloatArray,
    )

    /**
     * Predicts the backward sampling grid in `[-1, 1]` for a perspective-cropped upright page
     * [bitmap]. Landscape bitmaps (`width > height`) are rotated 90° clockwise to portrait
     * before scaling to `496 × 720`, and the resulting `31 × 45` grid is rotated back to
     * `45 × 31` landscape orientation so aspect ratios remain undistorted.
     *
     * Returns `null` if LiteRT runtime is unavailable or the dewarper has been closed.
     */
    fun predictGrid(bitmap: Bitmap): PredictedGrid? {
        if (bitmap.width < 64 || bitmap.height < 64) return null
        synchronized(lock) {
            val interp = ensureInterpreterLocked() ?: return null
            val inBuf = inputBuffer ?: return null
            val inFloatBuf = inputFloatBuffer ?: return null
            val inFloats = inputFloats ?: return null
            val outBuf = outputBuffer ?: return null
            val pixels = bitmapPixels ?: return null

            val isLandscape = bitmap.width > bitmap.height
            val portraitBmp = if (isLandscape) {
                val matrix = Matrix().apply { postRotate(90f) }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            } else {
                bitmap
            }
            val scaled = if (portraitBmp.width == INPUT_W && portraitBmp.height == INPUT_H) {
                portraitBmp
            } else {
                portraitBmp.scale(INPUT_W, INPUT_H)
            }
            try {
                scaled.getPixels(pixels, 0, INPUT_W, 0, 0, INPUT_W, INPUT_H)
            } finally {
                if (scaled !== portraitBmp) {
                    scaled.recycle()
                }
                if (portraitBmp !== bitmap) {
                    portraitBmp.recycle()
                }
            }

            packPixelsToRgbFloats(pixels, inFloats, inFloatBuf)

            return try {
                inBuf.rewind()
                outBuf.rewind()
                interp.run(inBuf, outBuf)
                outBuf.rewind()
                val portraitCoords = FloatArray(GRID_H * GRID_W * 2)
                outBuf.asFloatBuffer().get(portraitCoords)
                if (isLandscape) {
                    rotatePortraitGridToLandscape(portraitCoords, GRID_W, GRID_H)
                } else {
                    PredictedGrid(gridW = GRID_W, gridH = GRID_H, coords = portraitCoords)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "UVDoc inference error: ${t.message}")
                null
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            try {
                interpreter?.close()
            } catch (e: Exception) {
                runCatching { Log.w(TAG, "Failed to close UVDoc interpreter", e) }
            }
            interpreter = null
            inputBuffer = null
            inputFloatBuffer = null
            inputFloats = null
            outputBuffer = null
            bitmapPixels = null
        }
    }

    companion object {
        private const val TAG = "LitertUvdocDewarper"
        const val DEFAULT_MODEL_ASSET_PATH = "models/uvdoc_grid_fp16.tflite"
        const val INPUT_W = 496
        const val INPUT_H = 720
        const val GRID_W = 31
        const val GRID_H = 45

        /**
         * Packs ARGB [pixels] into normalized RGB floats in `[0, 1]` inside [outFloats] and
         * transfers them into [targetBuffer] with a single bulk `FloatBuffer.put()` call.
         */
        internal fun packPixelsToRgbFloats(
            pixels: IntArray,
            outFloats: FloatArray,
            targetBuffer: FloatBuffer,
        ) {
            ScannerMlUtils.packArgbPixelsToRgbFloats(pixels, outFloats, targetBuffer)
        }

        /**
         * Rotates a portrait `[portraitH × portraitW × 2]` UVDoc backward sampling grid
         * (predicted from a 90° CW rotated landscape image) 90° CCW back into landscape
         * orientation `[portraitW × portraitH × 2]` (i.e. `gridW = 45, gridH = 31`).
         *
         * Forward 90° CW in normalized `[-1, 1]^2`: `(x_P, y_P) = (-y_L, x_L)`.
         * Inverse 90° CCW in normalized `[-1, 1]^2`: `(x_L, y_L) = (y_P, -x_P)`.
         */
        internal fun rotatePortraitGridToLandscape(
            portraitCoords: FloatArray,
            portraitW: Int = GRID_W,
            portraitH: Int = GRID_H,
        ): PredictedGrid {
            val landW = portraitH
            val landH = portraitW
            val out = FloatArray(landW * landH * 2)
            for (lj in 0 until landH) {
                val pi = (portraitW - 1) - lj
                for (li in 0 until landW) {
                    val pj = li
                    val srcOff = (pj * portraitW + pi) * 2
                    val dstOff = (lj * landW + li) * 2
                    val srcXP = portraitCoords[srcOff]
                    val srcYP = portraitCoords[srcOff + 1]
                    out[dstOff] = srcYP
                    out[dstOff + 1] = -srcXP
                }
            }
            return PredictedGrid(gridW = landW, gridH = landH, coords = out)
        }
    }
}
