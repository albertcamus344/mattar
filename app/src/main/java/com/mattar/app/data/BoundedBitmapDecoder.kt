package com.mattar.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.max

/**
 * Shared bounded bitmap decoder and PNG header dimension validator.
 *
 * Reads bounds with `inJustDecodeBounds = true` (or parses the PNG IHDR header directly),
 * rejects invalid or excessive raw dimensions using `Long` arithmetic to prevent overflow,
 * computes a power-of-two `inSampleSize`, and decodes within the caller's target long edge.
 */
object BoundedBitmapDecoder {
    const val DEFAULT_MAX_RAW_DIMENSION: Int = 8192
    const val DEFAULT_MAX_RAW_PIXELS: Long = 40_000_000L
    const val SIGNATURE_MAX_LONG_EDGE: Int = 1024
    const val PDF_IMAGE_MAX_LONG_EDGE: Int = 2400

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )
    private val IHDR_CHUNK_TYPE = byteArrayOf(0x49, 0x48, 0x44, 0x52) // "IHDR"
    private const val PNG_HEADER_BYTES = 24

    data class ImageBounds(
        val width: Int,
        val height: Int,
        val mimeType: String?,
    )

    /**
     * Validates that [rawWidth] and [rawHeight] are positive and within [maxRawDimension]
     * and [maxRawPixels] using `Long` arithmetic to prevent integer overflow.
     */
    fun isWithinRawBounds(
        rawWidth: Int,
        rawHeight: Int,
        maxRawDimension: Int = DEFAULT_MAX_RAW_DIMENSION,
        maxRawPixels: Long = DEFAULT_MAX_RAW_PIXELS,
    ): Boolean {
        if (rawWidth <= 0 || rawHeight <= 0 || maxRawDimension <= 0 || maxRawPixels <= 0L) {
            return false
        }
        if (rawWidth > maxRawDimension || rawHeight > maxRawDimension) {
            return false
        }
        return rawWidth.toLong() * rawHeight.toLong() <= maxRawPixels
    }

    /**
     * Computes the largest power-of-two `inSampleSize` such that the sampled long edge
     * stays at or above [maxLongEdge], matching [DocumentStore] image downsampling rules.
     */
    fun calculateInSampleSize(rawWidth: Int, rawHeight: Int, maxLongEdge: Int): Int {
        val rawLong = max(rawWidth, rawHeight)
        if (rawLong <= 0 || maxLongEdge <= 0) return 1
        var sampleSize = 1
        while (rawLong / (sampleSize * 2) >= maxLongEdge) {
            sampleSize *= 2
        }
        return sampleSize
    }

    /**
     * Parses the 24-byte PNG signature and IHDR chunk to extract `(width, height)` without
     * invoking native image decoders. Returns `null` for non-PNG, truncated, or malformed headers.
     */
    fun readPngDimensions(file: File): Pair<Int, Int>? {
        if (!file.isFile || file.length() < PNG_HEADER_BYTES) return null
        val header = ByteArray(PNG_HEADER_BYTES)
        val bytesRead = runCatching {
            FileInputStream(file).use { fis ->
                var offset = 0
                while (offset < PNG_HEADER_BYTES) {
                    val read = fis.read(header, offset, PNG_HEADER_BYTES - offset)
                    if (read <= 0) break
                    offset += read
                }
                offset
            }
        }.getOrDefault(0)
        if (bytesRead < PNG_HEADER_BYTES) return null

        for (i in PNG_SIGNATURE.indices) {
            if (header[i] != PNG_SIGNATURE[i]) return null
        }

        val ihdrLength = readBigEndianInt(header, 8)
        if (ihdrLength != 13) return null

        for (i in IHDR_CHUNK_TYPE.indices) {
            if (header[12 + i] != IHDR_CHUNK_TYPE[i]) return null
        }

        val width = readBigEndianInt(header, 16)
        val height = readBigEndianInt(header, 20)
        if (width <= 0 || height <= 0) return null
        return width to height
    }

    /**
     * Validates that [file] has a valid PNG header and IHDR pixel dimensions within
     * [maxRawDimension] and [maxRawPixels].
     */
    fun isValidBoundedPng(
        file: File,
        maxRawDimension: Int = DEFAULT_MAX_RAW_DIMENSION,
        maxRawPixels: Long = DEFAULT_MAX_RAW_PIXELS,
    ): Boolean {
        val (width, height) = readPngDimensions(file) ?: return false
        return isWithinRawBounds(
            rawWidth = width,
            rawHeight = height,
            maxRawDimension = maxRawDimension,
            maxRawPixels = maxRawPixels,
        )
    }

    /**
     * Reads EXIF orientation from [file], falling back to [defaultOrientation] on error or missing tag.
     */
    fun readExifOrientation(
        file: File,
        defaultOrientation: Int = ExifInterface.ORIENTATION_NORMAL,
    ): Int = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            defaultOrientation,
        )
    }.getOrDefault(defaultOrientation)

    /**
     * Reads EXIF orientation from encoded image [bytes], falling back to [defaultOrientation].
     */
    fun readExifOrientation(
        bytes: ByteArray,
        defaultOrientation: Int = ExifInterface.ORIENTATION_NORMAL,
    ): Int {
        if (bytes.isEmpty()) return defaultOrientation
        return readExifOrientation(ByteArrayInputStream(bytes), defaultOrientation)
    }

    /**
     * Reads EXIF orientation from [stream], falling back to [defaultOrientation].
     */
    fun readExifOrientation(
        stream: InputStream,
        defaultOrientation: Int = ExifInterface.ORIENTATION_NORMAL,
    ): Int = runCatching {
        ExifInterface(stream).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            defaultOrientation,
        )
    }.getOrDefault(defaultOrientation)

    /**
     * Returns true when [orientation] requires no rotation or mirroring.
     */
    fun isUprightExifOrientation(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED

    /**
     * Populates [matrix] with the transform required for [orientation] across all 8 EXIF cases.
     * When [orientation] is undefined or unrecognized, applies [fallbackRotationDegrees] if non-zero.
     * Returns `true` if a non-identity transform was applied.
     */
    fun applyExifOrientationToMatrix(
        matrix: Matrix,
        orientation: Int,
        fallbackRotationDegrees: Int = 0,
    ): Boolean {
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_NORMAL -> return false
            else -> {
                val deg = ((fallbackRotationDegrees % 360) + 360) % 360
                if (deg == 0) return false
                matrix.postRotate(deg.toFloat())
            }
        }
        return true
    }

    /**
     * Applies EXIF [orientation] (or [fallbackRotationDegrees] when undefined) to [bitmap].
     * When [recycleSource] is `true`, recycles [bitmap] if a new transformed bitmap was allocated.
     */
    fun applyExifOrientation(
        bitmap: Bitmap,
        orientation: Int,
        fallbackRotationDegrees: Int = 0,
        recycleSource: Boolean = true,
    ): Bitmap {
        val matrix = Matrix()
        if (!applyExifOrientationToMatrix(matrix, orientation, fallbackRotationDegrees)) {
            return bitmap
        }
        val transformed = runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
        if (recycleSource && transformed !== bitmap && !bitmap.isRecycled) {
            bitmap.recycle()
        }
        return transformed
    }

    /**
     * Scales [bitmap] down so its long edge does not exceed [maxLongEdge].
     * When [recycleSource] is `true`, recycles [bitmap] if a new scaled bitmap was allocated.
     */
    fun downscaleToMaxLongEdge(
        bitmap: Bitmap,
        maxLongEdge: Int,
        recycleSource: Boolean = true,
    ): Bitmap {
        val maxSide = max(bitmap.width, bitmap.height)
        if (maxLongEdge <= 0 || maxSide <= maxLongEdge) {
            return bitmap
        }
        val scale = maxLongEdge.toFloat() / maxSide.toFloat()
        val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
        val scaled = bitmap.scale(targetW, targetH)
        if (recycleSource && scaled !== bitmap && !bitmap.isRecycled) {
            bitmap.recycle()
        }
        return scaled
    }

    /**
     * Reads image bounds using `BitmapFactory` with `inJustDecodeBounds = true`.
     */
    fun readBounds(file: File): ImageBounds? {
        if (!file.isFile) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        return imageBoundsFromOptions(opts)
    }

    /**
     * Reads image bounds from encoded [bytes] using `BitmapFactory` with `inJustDecodeBounds = true`.
     */
    fun readBounds(bytes: ByteArray): ImageBounds? {
        if (bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return imageBoundsFromOptions(opts)
    }

    /**
     * Reads image bounds from [stream] using `BitmapFactory` with `inJustDecodeBounds = true`.
     */
    fun readBounds(stream: InputStream): ImageBounds? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(stream, null, opts)
        return imageBoundsFromOptions(opts)
    }

    /**
     * Safely decodes [file] after validating raw bounds (when [enforceRawBounds] is `true`) and
     * computing a power-of-two `inSampleSize` for [maxLongEdge].
     */
    fun decodeFile(
        file: File,
        maxLongEdge: Int,
        maxRawDimension: Int = DEFAULT_MAX_RAW_DIMENSION,
        maxRawPixels: Long = DEFAULT_MAX_RAW_PIXELS,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
        enforceRawBounds: Boolean = true,
    ): Bitmap? {
        if (!file.isFile || maxLongEdge <= 0) return null
        val bounds = readBounds(file) ?: return null
        return decodeBounded(
            bounds = bounds,
            maxLongEdge = maxLongEdge,
            maxRawDimension = maxRawDimension,
            maxRawPixels = maxRawPixels,
            preferredConfig = preferredConfig,
            enforceRawBounds = enforceRawBounds,
        ) { decodeOpts ->
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        }
    }

    /**
     * Safely decodes a bitmap from a reopenable [InputStream] provider [openStream].
     * Opens the stream once to inspect bounds and a second time to decode with `inSampleSize`.
     */
    fun decodeStream(
        openStream: () -> InputStream?,
        maxLongEdge: Int,
        maxRawDimension: Int = DEFAULT_MAX_RAW_DIMENSION,
        maxRawPixels: Long = DEFAULT_MAX_RAW_PIXELS,
        preferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
        enforceRawBounds: Boolean = true,
    ): Bitmap? {
        if (maxLongEdge <= 0) return null
        val bounds = openStream()?.use { stream ->
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(stream, null, opts)
            ImageBounds(
                width = opts.outWidth,
                height = opts.outHeight,
                mimeType = opts.outMimeType,
            )
        } ?: return null
        return decodeBounded(
            bounds = bounds,
            maxLongEdge = maxLongEdge,
            maxRawDimension = maxRawDimension,
            maxRawPixels = maxRawPixels,
            preferredConfig = preferredConfig,
            enforceRawBounds = enforceRawBounds,
        ) { decodeOpts ->
            openStream()?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        }
    }

    private fun decodeBounded(
        bounds: ImageBounds,
        maxLongEdge: Int,
        maxRawDimension: Int,
        maxRawPixels: Long,
        preferredConfig: Bitmap.Config,
        enforceRawBounds: Boolean,
        decode: (BitmapFactory.Options) -> Bitmap?,
    ): Bitmap? {
        if (enforceRawBounds && !isWithinRawBounds(bounds.width, bounds.height, maxRawDimension, maxRawPixels)) {
            return null
        }
        val sampleSize = calculateInSampleSize(bounds.width, bounds.height, maxLongEdge)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = preferredConfig
        }
        val decoded = decode(decodeOpts) ?: return null
        return downscaleToMaxLongEdge(decoded, maxLongEdge)
    }

    private fun imageBoundsFromOptions(opts: BitmapFactory.Options): ImageBounds? {
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        return ImageBounds(
            width = opts.outWidth,
            height = opts.outHeight,
            mimeType = opts.outMimeType,
        )
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }
}
