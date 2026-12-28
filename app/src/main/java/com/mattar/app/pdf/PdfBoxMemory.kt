package com.mattar.app.pdf

import android.graphics.Bitmap
import com.mattar.app.data.BoundedBitmapDecoder
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Centralized PDFBox document loader that caps in-heap scratch memory using
 * [MemoryUsageSetting.setupMixed], preventing OutOfMemoryError spikes when loading
 * large multi-megabyte PDFs on mobile devices.
 */
object PdfBoxMemory {
    const val DEFAULT_MAIN_MEMORY_BYTES: Long = 32L * 1024L * 1024L // 32 MB
    const val DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE: Int = 4096
    const val DEFAULT_MAX_EMBEDDED_IMAGE_PIXELS: Long = 16_000_000L // ~64 MB ARGB_8888
    const val MAX_RAW_EMBEDDED_IMAGE_DIMENSION: Int = 32_768
    const val MAX_RAW_EMBEDDED_IMAGE_PIXELS: Long = 268_435_456L // 256 MP hard raw cap

    @Volatile
    internal var onLoadFile: ((File, Long) -> Unit)? = null

    @Volatile
    internal var onCreateDocument: ((MemoryUsageSetting) -> Unit)? = null

    @Volatile
    internal var onMergeDocuments: ((MemoryUsageSetting) -> Unit)? = null

    fun createMemoryUsageSetting(
        maxMainMemoryBytes: Long = DEFAULT_MAIN_MEMORY_BYTES,
        tempDir: File? = null,
    ): MemoryUsageSetting = MemoryUsageSetting.setupMixed(maxMainMemoryBytes).apply {
        if (tempDir != null) {
            tempDir.mkdirs()
            setTempDir(tempDir)
        }
    }

    fun createMergeMemoryUsageSetting(
        maxMainMemoryBytes: Long = DEFAULT_MAIN_MEMORY_BYTES,
        tempDir: File? = null,
    ): MemoryUsageSetting {
        PdfBoxRuntime.ensureInitialized()
        return createMemoryUsageSetting(maxMainMemoryBytes, tempDir).also { setting ->
            onMergeDocuments?.invoke(setting)
        }
    }

    fun createDocument(
        maxMainMemoryBytes: Long = DEFAULT_MAIN_MEMORY_BYTES,
        tempDir: File? = null,
    ): PDDocument {
        PdfBoxRuntime.ensureInitialized()
        val setting = createMemoryUsageSetting(maxMainMemoryBytes, tempDir)
        onCreateDocument?.invoke(setting)
        return PDDocument(setting)
    }

    fun load(
        file: File,
        maxMainMemoryBytes: Long = DEFAULT_MAIN_MEMORY_BYTES,
        tempDir: File? = null,
    ): PDDocument {
        PdfBoxRuntime.ensureInitialized()
        onLoadFile?.invoke(file, maxMainMemoryBytes)
        return PDDocument.load(file, createMemoryUsageSetting(maxMainMemoryBytes, tempDir))
    }

    fun load(bytes: ByteArray, maxMainMemoryBytes: Long = DEFAULT_MAIN_MEMORY_BYTES): PDDocument {
        PdfBoxRuntime.ensureInitialized()
        return PDDocument.load(bytes, "", null, null, createMemoryUsageSetting(maxMainMemoryBytes))
    }

    fun saveInPlace(doc: PDDocument, file: File) {
        val temp = File(file.parentFile, "${file.name}.${UUID.randomUUID()}.editing")
        try {
            doc.save(temp)
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            if (temp.exists()) {
                runCatching { temp.delete() }
            }
        }
    }

    fun load(
        file: File,
        password: String?,
        maxMainMemoryBytes: Long = DEFAULT_MAIN_MEMORY_BYTES,
        tempDir: File? = null,
    ): PDDocument {
        PdfBoxRuntime.ensureInitialized()
        onLoadFile?.invoke(file, maxMainMemoryBytes)
        val setting = createMemoryUsageSetting(maxMainMemoryBytes, tempDir)
        return if (password.isNullOrEmpty()) {
            PDDocument.load(file, setting)
        } else {
            PDDocument.load(file, password, setting)
        }
    }

    fun <T> withDocument(file: File, defaultValue: T, block: (PDDocument) -> T): T {
        return runCatching {
            load(file).use(block)
        }.getOrDefault(defaultValue)
    }

    fun <T> withDocument(file: File, password: String?, defaultValue: T, block: (PDDocument) -> T): T {
        return runCatching {
            load(file, password).use(block)
        }.getOrDefault(defaultValue)
    }

    fun editDocument(file: File, mutate: (PDDocument) -> Boolean): Boolean {
        return runCatching {
            load(file).use { doc ->
                if (!mutate(doc)) return@use false
                saveInPlace(doc, file)
                true
            }
        }.getOrDefault(false)
    }

    /**
     * Computes a safe integer subsampling factor (>= 1) for decoding an embedded PDF image
     * of raw dimensions [rawWidth] x [rawHeight] so the decoded bitmap stays within
     * [maxDecodedDimension] per side and [maxDecodedPixels] total pixels, while targeting
     * [targetMaxLongEdge] for downsampling.
     *
     * Uses `Long` arithmetic to prevent integer overflow. Returns `null` if raw dimensions
     * are non-positive or exceed [maxRawDimension] / [maxRawPixels].
     */
    fun computeSafeImageSubsampling(
        rawWidth: Int,
        rawHeight: Int,
        targetMaxLongEdge: Int = DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE,
        maxDecodedPixels: Long = DEFAULT_MAX_EMBEDDED_IMAGE_PIXELS,
        maxDecodedDimension: Int = DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE,
        maxRawDimension: Int = MAX_RAW_EMBEDDED_IMAGE_DIMENSION,
        maxRawPixels: Long = MAX_RAW_EMBEDDED_IMAGE_PIXELS,
    ): Int? {
        if (rawWidth <= 0 || rawHeight <= 0) return null
        if (targetMaxLongEdge <= 0 || maxDecodedPixels <= 0L || maxDecodedDimension <= 0) return null
        if (maxRawDimension <= 0 || maxRawPixels <= 0L) return null
        if (rawWidth > maxRawDimension || rawHeight > maxRawDimension) return null

        val rawPixels = rawWidth.toLong() * rawHeight.toLong()
        if (rawPixels > maxRawPixels) return null

        val effectiveTargetLongEdge = targetMaxLongEdge.coerceAtMost(maxDecodedDimension)
        var subsampling = BoundedBitmapDecoder.calculateInSampleSize(rawWidth, rawHeight, effectiveTargetLongEdge)

        val minForWidth = ceilDiv(rawWidth.toLong(), maxDecodedDimension.toLong()).toInt()
        val minForHeight = ceilDiv(rawHeight.toLong(), maxDecodedDimension.toLong()).toInt()
        val minForPixels = ceil(sqrt(rawPixels.toDouble() / maxDecodedPixels.toDouble())).toInt().coerceAtLeast(1)
        subsampling = maxOf(subsampling, minForWidth, minForHeight, minForPixels).coerceAtLeast(1)

        // Refine if ceiling rounding pushes decoded dimensions or pixels slightly above the cap.
        while (subsampling <= maxRawDimension) {
            val decodedW = ceilDiv(rawWidth.toLong(), subsampling.toLong())
            val decodedH = ceilDiv(rawHeight.toLong(), subsampling.toLong())
            if (decodedW <= maxDecodedDimension.toLong() &&
                decodedH <= maxDecodedDimension.toLong() &&
                decodedW * decodedH <= maxDecodedPixels
            ) {
                return subsampling
            }
            subsampling++
        }
        return null
    }

    /**
     * Safely decodes an embedded [PDImageXObject] after inspecting its raw dimensions and
     * computing a safe subsampling factor. Returns `null` if the image has invalid or extreme
     * dimensions or if the decoded bitmap still exceeds [maxDecodedPixels].
     */
    fun decodeImageSafely(
        xImage: PDImageXObject,
        targetMaxLongEdge: Int = DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE,
        maxDecodedPixels: Long = DEFAULT_MAX_EMBEDDED_IMAGE_PIXELS,
        maxDecodedDimension: Int = DEFAULT_MAX_EMBEDDED_IMAGE_LONG_EDGE,
    ): Bitmap? {
        val rawWidth = runCatching { xImage.width }.getOrDefault(0)
        val rawHeight = runCatching { xImage.height }.getOrDefault(0)
        val subsampling = computeSafeImageSubsampling(
            rawWidth = rawWidth,
            rawHeight = rawHeight,
            targetMaxLongEdge = targetMaxLongEdge,
            maxDecodedPixels = maxDecodedPixels,
            maxDecodedDimension = maxDecodedDimension,
        ) ?: return null

        val bmp = runCatching {
            if (subsampling <= 1) {
                xImage.image
            } else {
                xImage.getImage(null, subsampling)
            }
        }.getOrNull() ?: return null

        val decodedPixels = bmp.width.toLong() * bmp.height.toLong()
        if (bmp.width <= 0 || bmp.height <= 0 || decodedPixels > maxDecodedPixels) {
            if (!bmp.isRecycled) {
                bmp.recycle()
            }
            return null
        }
        return bmp
    }

    private fun ceilDiv(numerator: Long, denominator: Long): Long =
        (numerator + denominator - 1L) / denominator
}
