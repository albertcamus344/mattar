package com.mattar.app.pipelines

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.mattar.app.model.EncryptionConfig
import com.mattar.app.pdf.PdfBoxMemory
import com.mattar.app.pdf.PdfBoxRuntime
import com.mattar.app.pdf.PdfPasswordHelper
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import kotlin.math.roundToInt

enum class CompressionLevel(
    val label: String,
    val description: String,
    val imageQuality: Float,
    val maxDimension: Int,
) {
    LIGHT("Light", "Highest clarity", 0.85f, 2400),
    BALANCED("Balanced", "Clear text and smaller size", 0.65f, 1600),
    STRONG("Maximum", "Smallest file size", 0.45f, 1024),
}

data class CompressionConfig(
    val level: CompressionLevel = CompressionLevel.BALANCED,
    val removeMetadata: Boolean = false,
    val compressImages: Boolean = true,
    val targetDpi: Int = DEFAULT_TARGET_DPI,
) {
    companion object {
        const val DPI_PRINT = 300
        const val DPI_BALANCED = 150
        const val DPI_WEB = 96
        const val DEFAULT_TARGET_DPI = DPI_BALANCED
        val DPI_PRESETS = listOf(DPI_PRINT, DPI_BALANCED, DPI_WEB)
    }
}

data class CompressionResult(
    val originalSizeBytes: Long,
    val compressedSizeBytes: Long,
    val savingsPercent: Float,
    val wasAlreadyOptimized: Boolean = false,
)

/**
 * Pipeline to optimize and compress PDF documents through optional metadata stripping,
 * DPI-aware image downsampling, and size-guarded image re-encoding.
 */
class CompressionPipeline(private val context: Context? = null) {
    suspend fun compress(
        inputFile: File,
        outputFile: File,
        config: CompressionConfig = CompressionConfig(),
        onProgress: ((Float) -> Unit)? = null,
        password: String? = null,
        encryptionConfig: EncryptionConfig? = null,
    ): Result<CompressionResult> = withContext(Dispatchers.IO) {
        runCatching {
            PdfBoxRuntime.ensureInitialized(context)
            require(inputFile.exists()) { "Input file does not exist: ${inputFile.absolutePath}" }
            val originalSize = inputFile.length()
            onProgress?.invoke(0.1f)

            outputFile.parentFile?.mkdirs()
            val tempOutput = File(outputFile.parentFile, "${outputFile.name}.compressing")
            val reencryptedOutput = File(outputFile.parentFile, "${outputFile.name}.reenc")
            val scratchBase = context?.cacheDir
                ?: outputFile.parentFile
                ?: inputFile.parentFile
                ?: File(System.getProperty("java.io.tmpdir") ?: ".")
            val scratchDir = File(scratchBase, ".tmp_compress_scratch_${UUID.randomUUID()}").apply { mkdirs() }
            val effectiveTargetDpi = config.targetDpi.coerceAtLeast(72)

            try {
                coroutineContext.ensureActive()
                var wasEncrypted = encryptionConfig != null
                var effectiveEncConfig = encryptionConfig
                val loadedDoc = PdfBoxMemory.load(inputFile, password, tempDir = scratchDir)
                loadedDoc.use { doc ->
                    coroutineContext.ensureActive()
                    if (doc.isEncrypted) {
                        wasEncrypted = true
                        if (effectiveEncConfig == null && !password.isNullOrEmpty()) {
                            effectiveEncConfig = PdfPasswordHelper.extractEncryptionConfig(doc, password)
                        }
                    }
                    onProgress?.invoke(0.25f)

                    if (config.removeMetadata) {
                        doc.documentInformation.title = null
                        doc.documentInformation.author = null
                        doc.documentInformation.subject = null
                        doc.documentInformation.keywords = null
                        doc.documentCatalog.metadata = null
                    }

                    if (config.compressImages) {
                        val pageCount = doc.numberOfPages
                        val processedImages = IdentityHashMap<COSStream, PDImageXObject?>()
                        val visitedForms: MutableSet<COSStream> =
                            Collections.newSetFromMap(IdentityHashMap<COSStream, Boolean>())
                        val streamMaxDimensions = IdentityHashMap<COSStream, MaxPixelDimensions>()

                        val pageBounds = Array(pageCount) { pageIdx ->
                            coroutineContext.ensureActive()
                            val page = doc.getPage(pageIdx)
                            val pageBox = page.cropBox ?: page.mediaBox
                            val dpiMaxW = if (pageBox != null && pageBox.width > 0f) {
                                ((pageBox.width / 72f) * effectiveTargetDpi).roundToInt().coerceAtLeast(1)
                            } else {
                                config.level.maxDimension
                            }
                            val dpiMaxH = if (pageBox != null && pageBox.height > 0f) {
                                ((pageBox.height / 72f) * effectiveTargetDpi).roundToInt().coerceAtLeast(1)
                            } else {
                                config.level.maxDimension
                            }
                            MaxPixelDimensions(dpiMaxW, dpiMaxH)
                        }

                        for (pageIdx in 0 until pageCount) {
                            coroutineContext.ensureActive()
                            val resources = doc.getPage(pageIdx).resources ?: continue
                            val pageVisitedForms: MutableSet<COSStream> =
                                Collections.newSetFromMap(IdentityHashMap<COSStream, Boolean>())
                            collectStreamMaxDimensions(
                                resources = resources,
                                pageDimensions = pageBounds[pageIdx],
                                streamMaxDimensions = streamMaxDimensions,
                                visitedForms = pageVisitedForms,
                            )
                        }

                        for (pageIdx in 0 until pageCount) {
                            coroutineContext.ensureActive()
                            val page = doc.getPage(pageIdx)
                            val resources = page.resources ?: continue
                            val bounds = pageBounds[pageIdx]
                            compressResources(
                                doc = doc,
                                resources = resources,
                                dpiMaxW = bounds.width,
                                dpiMaxH = bounds.height,
                                config = config,
                                streamMaxDimensions = streamMaxDimensions,
                                processedImages = processedImages,
                                visitedForms = visitedForms,
                            )
                            val stepProgress = 0.25f + (0.55f * ((pageIdx + 1).toFloat() / pageCount.toFloat()))
                            onProgress?.invoke(stepProgress)
                        }
                    }

                    coroutineContext.ensureActive()
                    onProgress?.invoke(0.85f)
                    if (doc.isEncrypted) {
                        doc.isAllSecurityToBeRemoved = true
                    }
                    doc.save(tempOutput)
                }

                coroutineContext.ensureActive()
                val finalCandidate = if (wasEncrypted) {
                    val encCfg = effectiveEncConfig
                        ?: throw IllegalStateException("Cannot preserve encryption without encryption config")
                    val reencOk = PdfPasswordHelper.encryptFile(
                        source = tempOutput,
                        destination = reencryptedOutput,
                        config = encCfg,
                    )
                    runCatching { tempOutput.delete() }
                    if (!reencOk || !reencryptedOutput.exists()) {
                        throw IllegalStateException("Failed to re-encrypt compressed PDF")
                    }
                    reencryptedOutput
                } else {
                    tempOutput
                }

                val tempSize = if (finalCandidate.exists()) finalCandidate.length() else 0L
                if (originalSize > 0L && (tempSize <= 0L || tempSize >= originalSize)) {
                    runCatching { finalCandidate.delete() }
                    onProgress?.invoke(1.0f)
                    return@runCatching CompressionResult(
                        originalSizeBytes = originalSize,
                        compressedSizeBytes = originalSize,
                        savingsPercent = 0f,
                        wasAlreadyOptimized = true,
                    )
                }

                if (finalCandidate.exists()) {
                    if (outputFile.exists()) outputFile.delete()
                    if (!finalCandidate.renameTo(outputFile)) {
                        finalCandidate.copyTo(outputFile, overwrite = true)
                        finalCandidate.delete()
                    }
                }

                val compressedSize = outputFile.length()
                val savings = if (originalSize > 0) {
                    ((originalSize - compressedSize).toFloat() / originalSize.toFloat()) * 100f
                } else {
                    0f
                }

                onProgress?.invoke(1.0f)

                CompressionResult(
                    originalSizeBytes = originalSize,
                    compressedSizeBytes = compressedSize,
                    savingsPercent = savings.coerceAtLeast(0f),
                    wasAlreadyOptimized = false,
                )
            } finally {
                if (tempOutput.exists()) {
                    runCatching { tempOutput.delete() }
                }
                if (reencryptedOutput.exists()) {
                    runCatching { reencryptedOutput.delete() }
                }
                if (scratchDir.exists()) {
                    runCatching { scratchDir.deleteRecursively() }
                }
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun collectStreamMaxDimensions(
        resources: PDResources,
        pageDimensions: MaxPixelDimensions,
        streamMaxDimensions: IdentityHashMap<COSStream, MaxPixelDimensions>,
        visitedForms: MutableSet<COSStream>,
    ) {
        for (name in resources.xObjectNames.toList()) {
            if (resources.isImageXObject(name)) {
                val xImage = runCatching { resources.getXObject(name) as? PDImageXObject }.getOrNull() ?: continue
                val cosStream = xImage.cosObject
                val existing = streamMaxDimensions[cosStream]
                if (existing == null) {
                    streamMaxDimensions[cosStream] = pageDimensions
                } else if (pageDimensions.width > existing.width || pageDimensions.height > existing.height) {
                    streamMaxDimensions[cosStream] = MaxPixelDimensions(
                        width = maxOf(existing.width, pageDimensions.width),
                        height = maxOf(existing.height, pageDimensions.height),
                    )
                }
            } else {
                val form = runCatching { resources.getXObject(name) as? PDFormXObject }.getOrNull() ?: continue
                if (visitedForms.add(form.cosObject)) {
                    form.resources?.let { formResources ->
                        collectStreamMaxDimensions(
                            resources = formResources,
                            pageDimensions = pageDimensions,
                            streamMaxDimensions = streamMaxDimensions,
                            visitedForms = visitedForms,
                        )
                    }
                }
            }
        }
    }

    private fun compressResources(
        doc: PDDocument,
        resources: PDResources,
        dpiMaxW: Int,
        dpiMaxH: Int,
        config: CompressionConfig,
        streamMaxDimensions: IdentityHashMap<COSStream, MaxPixelDimensions>,
        processedImages: IdentityHashMap<COSStream, PDImageXObject?>,
        visitedForms: MutableSet<COSStream>,
    ) {
        for (name in resources.xObjectNames.toList()) {
            if (resources.isImageXObject(name)) {
                val xImage = runCatching { resources.getXObject(name) as? PDImageXObject }.getOrNull() ?: continue
                val cosStream = xImage.cosObject
                if (processedImages.containsKey(cosStream)) {
                    val cached = processedImages[cosStream]
                    if (cached != null) {
                        resources.put(name, cached)
                    }
                    continue
                }

                val effectiveBounds = streamMaxDimensions[cosStream]
                val targetMaxW = effectiveBounds?.width ?: dpiMaxW
                val targetMaxH = effectiveBounds?.height ?: dpiMaxH
                var replacement: PDImageXObject? = null
                runCatching {
                    val bmp = PdfBoxMemory.decodeImageSafely(
                        xImage = xImage,
                        targetMaxLongEdge = maxOf(targetMaxW, targetMaxH),
                    ) ?: return@runCatching
                    var scaledBmp: Bitmap? = null
                    try {
                        val w = bmp.width
                        val h = bmp.height
                        val factor = minOf(
                            targetMaxW.toFloat() / w.toFloat(),
                            targetMaxH.toFloat() / h.toFloat(),
                        )
                        val candidateBmp = if (factor < 1f) {
                            val targetW = (w * factor).roundToInt().coerceAtLeast(1)
                            val targetH = (h * factor).roundToInt().coerceAtLeast(1)
                            bmp.scale(targetW, targetH).also {
                                scaledBmp = it
                            }
                        } else {
                            bmp
                        }

                        val newImage = if (candidateBmp.hasAlpha()) {
                            LosslessFactory.createFromImage(doc, candidateBmp)
                        } else {
                            JPEGFactory.createFromImage(doc, candidateBmp, config.level.imageQuality)
                        }

                        val originalImageBytes = xImage.encodedStreamSizeBytes()
                        val newImageBytes = newImage.encodedStreamSizeBytes()
                        if (originalImageBytes <= 0L || newImageBytes < originalImageBytes) {
                            replacement = newImage
                        }
                    } finally {
                        if (scaledBmp != null && scaledBmp !== bmp) {
                            scaledBmp?.recycle()
                        }
                        bmp.recycle()
                    }
                }

                processedImages[cosStream] = replacement
                if (replacement != null) {
                    resources.put(name, replacement)
                }
            } else {
                val form = runCatching { resources.getXObject(name) as? PDFormXObject }.getOrNull() ?: continue
                if (visitedForms.add(form.cosObject)) {
                    form.resources?.let { formResources ->
                        compressResources(
                            doc = doc,
                            resources = formResources,
                            dpiMaxW = dpiMaxW,
                            dpiMaxH = dpiMaxH,
                            config = config,
                            streamMaxDimensions = streamMaxDimensions,
                            processedImages = processedImages,
                            visitedForms = visitedForms,
                        )
                    }
                }
            }
        }
    }

    private fun PDImageXObject.encodedStreamSizeBytes(): Long {
        val baseBytes = cosObject.length.coerceAtLeast(0L)
        val maskBytes = runCatching { softMask?.cosObject?.length?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L)
        return baseBytes + maskBytes
    }

    private data class MaxPixelDimensions(
        val width: Int,
        val height: Int,
    )
}
