package com.mattar.app.pdf

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.mattar.app.R
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Print-ready PDF artifact prepared from the current viewer state (including unsaved edits
 * and password-unlocked sessions).
 */
data class PreparedPrintDocument(
    val file: File,
    val jobName: String,
    val isTemporary: Boolean = false,
    val pageCount: Int = PrintDocumentInfo.PAGE_COUNT_UNKNOWN,
)

/**
 * Android system [PrintDocumentAdapter] that streams a prepared PDF file to the print spooler.
 */
class PdfFilePrintDocumentAdapter(
    private val pdfFile: File,
    private val documentName: String,
    private val deleteOnFinish: Boolean = false,
    private val pageCount: Int = PrintDocumentInfo.PAGE_COUNT_UNKNOWN,
    private val documentUnavailableError: String = "Document is unavailable for printing",
    private val outputStreamError: String = "Unable to open print output stream",
    private val writeFailedError: String = "Failed to write PDF to print spooler",
    private val defaultDocumentName: String = "Document.pdf",
) : PrintDocumentAdapter() {
    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback?,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback?.onLayoutCancelled()
            return
        }
        if (!pdfFile.exists() || pdfFile.length() <= 0L) {
            callback?.onLayoutFailed(documentUnavailableError)
            return
        }
        val safeName = documentName.ifBlank { defaultDocumentName }
        val resolvedPageCount = if (pageCount > 0) pageCount else PrintDocumentInfo.PAGE_COUNT_UNKNOWN
        val info = PrintDocumentInfo.Builder(safeName)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(resolvedPageCount)
            .build()
        callback?.onLayoutFinished(info, true)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor?,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback?.onWriteCancelled()
            return
        }
        if (destination == null || !pdfFile.exists()) {
            callback?.onWriteFailed(outputStreamError)
            return
        }
        try {
            val completed = FileOutputStream(destination.fileDescriptor).use { output ->
                streamPdfFileToOutput(pdfFile, output) { cancellationSignal?.isCanceled == true }
            }
            if (completed) {
                callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } else {
                callback?.onWriteCancelled()
            }
        } catch (t: Throwable) {
            callback?.onWriteFailed(t.message ?: writeFailedError)
        }
    }

    override fun onFinish() {
        if (deleteOnFinish && pdfFile.exists()) {
            runCatching { pdfFile.delete() }
        }
    }
}

/**
 * Launches Android's native system print dialog for [prepared].
 * Returns `true` when the print job was handed off to [PrintManager].
 */
fun printPdfDocument(
    context: Context,
    prepared: PreparedPrintDocument,
): Boolean {
    val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
    val jobName = prepared.jobName.ifBlank { context.getString(R.string.print_default_job_name) }
    val documentFileName = if (jobName.endsWith(".pdf", ignoreCase = true)) jobName else "$jobName.pdf"
    val adapter = PdfFilePrintDocumentAdapter(
        pdfFile = prepared.file,
        documentName = documentFileName,
        deleteOnFinish = prepared.isTemporary,
        pageCount = prepared.pageCount,
        documentUnavailableError = context.getString(R.string.print_error_document_unavailable),
        outputStreamError = context.getString(R.string.print_error_output_stream),
        writeFailedError = context.getString(R.string.print_error_write_failed),
        defaultDocumentName = context.getString(R.string.print_default_document_name),
    )
    printManager.print(jobName, adapter, PrintAttributes.Builder().build())
    return true
}

internal fun streamPdfFileToOutput(
    pdfFile: File,
    output: OutputStream,
    isCanceled: () -> Boolean = { false },
): Boolean {
    FileInputStream(pdfFile).use { input ->
        val buffer = ByteArray(16 * 1024)
        while (true) {
            if (isCanceled()) return false
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
        output.flush()
    }
    return true
}
