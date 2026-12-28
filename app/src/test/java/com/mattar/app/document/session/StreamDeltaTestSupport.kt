package com.mattar.app.document.session

import com.mattar.app.pdf.PdfBoxMemory
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

// Synthetic stream-delta commands for command-journal tests.

/**
 * Page-level PDF content-stream delta used by [StreamDeltaTextEditCommand] for lightweight undo/redo.
 */
object PdfPageStreamDelta {
    data class CapturedDelta(
        val pageIndex: Int,
        val beforeStreams: Map<String, ByteArray>,
        val afterStreams: Map<String, ByteArray>,
        val addedFontNamesByStream: Map<String, Set<String>> = emptyMap(),
        val addedFontCarrierBytes: ByteArray? = null,
    ) {
        val payloadBytes: Long
            get() = beforeStreams.values.sumOf { it.size.toLong() } +
                afterStreams.values.sumOf { it.size.toLong() } +
                (addedFontCarrierBytes?.size?.toLong() ?: 0L)
    }

    internal fun readPageContentBytes(file: File, pageIndex: Int): ByteArray {
        return PdfBoxMemory.load(file).use { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@use ByteArray(0)
            doc.getPage(pageIndex).contents?.use { it.readBytes() } ?: ByteArray(0)
        }
    }

    internal fun writePageContentBytes(file: File, pageIndex: Int, bytes: ByteArray): Boolean {
        return runCatching {
            PdfBoxMemory.load(file).use { doc ->
                if (pageIndex !in 0 until doc.numberOfPages) return@use false
                val page = doc.getPage(pageIndex)
                val stream = PDStream(doc, ByteArrayInputStream(bytes), COSName.FLATE_DECODE)
                page.setContents(stream)
                val tmp = File(file.parentFile, ".tmp_delta_${UUID.randomUUID()}.pdf")
                doc.save(tmp)
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
                true
            }
        }.getOrDefault(false)
    }
}

/**
 * Stream-delta text edit command storing only changed page stream bytes instead of whole-file copies.
 */
class StreamDeltaTextEditCommand(
    override val pageIndex: Int,
    override val label: String,
    val blockId: String,
    val isFormatChange: Boolean = false,
    val formattingSignature: String = "default",
    private val sessionDir: File? = null,
    initialDelta: PdfPageStreamDelta.CapturedDelta? = null,
    private val forwardMutation: (suspend (File) -> Boolean)? = null,
    override val id: String = UUID.randomUUID().toString(),
    override val timestamp: Long = System.currentTimeMillis(),
) : EditCommand {
    private var capturedDelta: PdfPageStreamDelta.CapturedDelta? = initialDelta

    override val payloadBytes: Long
        get() = capturedDelta?.payloadBytes ?: 0L

    override suspend fun execute(workingPdfFile: File): Boolean {
        val existing = capturedDelta
        if (existing != null) {
            val after = existing.afterStreams[""] ?: existing.afterStreams.values.firstOrNull() ?: return false
            return PdfPageStreamDelta.writePageContentBytes(workingPdfFile, pageIndex, after)
        }
        val before = PdfPageStreamDelta.readPageContentBytes(workingPdfFile, pageIndex)
        val ok = forwardMutation?.invoke(workingPdfFile) ?: false
        if (!ok) return false
        val after = PdfPageStreamDelta.readPageContentBytes(workingPdfFile, pageIndex)
        capturedDelta = PdfPageStreamDelta.CapturedDelta(
            pageIndex = pageIndex,
            beforeStreams = mapOf("" to before),
            afterStreams = mapOf("" to after),
        )
        return true
    }

    override suspend fun undo(workingPdfFile: File): Boolean {
        val delta = capturedDelta ?: return false
        val before = delta.beforeStreams[""] ?: delta.beforeStreams.values.firstOrNull() ?: return false
        return PdfPageStreamDelta.writePageContentBytes(workingPdfFile, pageIndex, before)
    }

    override fun cleanup() {
        sessionDir?.listFiles()?.forEach { f ->
            if (f.name != "working.pdf" && f.name != "journal.json" && f.name.contains(id)) {
                runCatching { f.delete() }
            }
        }
    }
}
