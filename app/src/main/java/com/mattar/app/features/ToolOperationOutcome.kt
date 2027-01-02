package com.mattar.app.features

import com.mattar.app.model.PdfDocument
import java.io.File

sealed interface ToolOperationOutcome<out T> {
    data class Success<out T>(val value: T) : ToolOperationOutcome<T>

    data class Info(val message: String) : ToolOperationOutcome<Nothing>

    data object Cancelled : ToolOperationOutcome<Nothing>

    data class Failed(val message: String) : ToolOperationOutcome<Nothing>
}

data class ToolExportFiles(
    val files: List<File>,
    val mimeType: String,
)

sealed interface ToolConversionResult {
    data class Exported(val files: List<File>, val mimeType: String) : ToolConversionResult

    data class Flattened(val document: PdfDocument) : ToolConversionResult
}

fun CompressionOutcome.toToolOperationOutcome(): ToolOperationOutcome<PdfDocument> = when (this) {
    is CompressionOutcome.Compressed -> ToolOperationOutcome.Success(document)
    is CompressionOutcome.AlreadyOptimized -> ToolOperationOutcome.Info(message)
    CompressionOutcome.Cancelled -> ToolOperationOutcome.Cancelled
    is CompressionOutcome.Failed -> ToolOperationOutcome.Failed(message)
}
