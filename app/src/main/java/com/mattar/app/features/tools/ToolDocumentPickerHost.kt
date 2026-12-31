package com.mattar.app.features.tools

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.mattar.app.R
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument

internal data class ToolDocumentPickerSpec(
    val title: String,
    val multiSelect: Boolean = false,
    val requiresUnlock: Boolean = false,
    val unlockActionLabel: String = "",
)

internal object ToolDocumentPickerCatalog {
    const val FALLBACK_TITLE = "Select file"

    private val specsByKey: Map<String, ToolDocumentPickerSpec> = mapOf(
        "organize" to ToolDocumentPickerSpec(title = "Select file to organize"),
        "crop" to ToolDocumentPickerSpec(
            title = "Select file to crop",
            requiresUnlock = true,
            unlockActionLabel = "crop",
        ),
        "merge" to ToolDocumentPickerSpec(title = "Select files to merge", multiSelect = true),
        "split" to ToolDocumentPickerSpec(
            title = "Select file to split",
            requiresUnlock = true,
            unlockActionLabel = "split",
        ),
        "compress" to ToolDocumentPickerSpec(title = "Select file to compress"),
        "convert" to ToolDocumentPickerSpec(
            title = "Select file to convert",
            requiresUnlock = true,
            unlockActionLabel = "convert",
        ),
        "ocr" to ToolDocumentPickerSpec(
            title = "Select file to scan text",
            requiresUnlock = true,
            unlockActionLabel = "scan text",
        ),
        "protect" to ToolDocumentPickerSpec(title = "Select file to protect"),
        "unlock" to ToolDocumentPickerSpec(
            title = "Select file to unlock",
            requiresUnlock = true,
            unlockActionLabel = "unlock",
        ),
        "redact" to ToolDocumentPickerSpec(
            title = "Select file to redact",
            requiresUnlock = true,
            unlockActionLabel = "redact",
        ),
        "watermark" to ToolDocumentPickerSpec(
            title = "Select file to watermark",
            requiresUnlock = true,
            unlockActionLabel = "watermark",
        ),
        "sign" to ToolDocumentPickerSpec(
            title = "Select file to sign",
        ),
        "digital_sign" to ToolDocumentPickerSpec(
            title = "Select file to certify",
            requiresUnlock = true,
            unlockActionLabel = "certify",
        ),
    )

    val documentBackedToolKeys: Set<String> = specsByKey.keys

    fun specFor(toolKey: String): ToolDocumentPickerSpec =
        specsByKey[toolKey] ?: ToolDocumentPickerSpec(title = FALLBACK_TITLE)
}

@Composable
internal fun ToolDocumentPickerHost(
    activeToolKey: String?,
    onDismiss: () -> Unit,
    toolboxHostState: ToolboxSheetHostState,
    vm: AppViewModel?,
    documents: List<PdfDocument>,
    onOpenDocumentWithMode: (PdfDocument, EditorMode) -> Unit = { _, _ -> },
    onMergeDocuments: ((List<PdfDocument>) -> Unit)? = null,
    onCompressDocument: ((PdfDocument) -> Unit)? = null,
    onSplitDocument: ((PdfDocument) -> Unit)? = null,
    onRedactDocument: ((PdfDocument) -> Unit)? = null,
    onOpenCrop: ((PdfDocument) -> Unit)? = null,
    onOpenRedact: ((PdfDocument) -> Unit)? = null,
    onOpenWatermark: ((PdfDocument) -> Unit)? = null,
) {
    val currentToolKey = activeToolKey ?: return
    val spec = ToolDocumentPickerCatalog.specFor(currentToolKey)
    val pickerDocuments = remember(documents, currentToolKey) {
        if (currentToolKey == "unlock") {
            documents.filter { it.isEncrypted }
        } else {
            documents
        }
    }
    val emptyMessage = if (currentToolKey == "unlock") {
        stringResource(R.string.tools_unlock_picker_empty)
    } else {
        null
    }
    DocumentPickerDialog(
        documents = pickerDocuments,
        title = spec.title,
        multiSelect = spec.multiSelect,
        onDismiss = onDismiss,
        emptyMessage = emptyMessage,
        onImportExternalUris = if (vm != null) {
            { uris, cb -> vm.importExternalUris(uris = uris, onImported = cb) }
        } else {
            null
        },
        onConfirm = { docs ->
            onDismiss()
            val first = docs.firstOrNull() ?: return@DocumentPickerDialog

            fun dispatchUnlocked() {
                when (currentToolKey) {
                    "organize" -> onOpenDocumentWithMode(first, EditorMode.Organize)
                    "crop" -> {
                        if (vm != null) {
                            onOpenCrop?.invoke(first) ?: toolboxHostState.openCrop(first)
                        } else {
                            onOpenDocumentWithMode(first, EditorMode.Edit)
                        }
                    }
                    "merge" -> {
                        if (vm != null) {
                            toolboxHostState.openMerge(docs)
                        } else {
                            onMergeDocuments?.invoke(docs)
                        }
                    }
                    "split" -> {
                        if (vm != null) toolboxHostState.openSplit(first) else onSplitDocument?.invoke(first)
                    }
                    "compress" -> {
                        if (vm != null) toolboxHostState.openCompress(first) else onCompressDocument?.invoke(first)
                    }
                    "ocr" -> {
                        if (vm != null) {
                            toolboxHostState.openOcr(first)
                        } else {
                            onOpenDocumentWithMode(first, EditorMode.Read)
                        }
                    }
                    "convert" -> {
                        if (vm != null) toolboxHostState.openConvert(first) else onOpenDocumentWithMode(first, EditorMode.Edit)
                    }
                    "protect" -> {
                        if (vm != null) toolboxHostState.openProtect(first) else onOpenDocumentWithMode(first, EditorMode.Edit)
                    }
                    "unlock" -> {
                        if (vm != null) {
                            toolboxHostState.openUnlock(first)
                        } else {
                            onOpenDocumentWithMode(first, EditorMode.Read)
                        }
                    }
                    "redact" -> {
                        if (vm != null) {
                            onOpenRedact?.invoke(first) ?: toolboxHostState.openRedact(first)
                        } else {
                            onRedactDocument?.invoke(first)
                        }
                    }
                    "watermark" -> {
                        if (vm != null) {
                            onOpenWatermark?.invoke(first) ?: toolboxHostState.openWatermark(first)
                        } else {
                            onOpenDocumentWithMode(first, EditorMode.Edit)
                        }
                    }
                    "sign" -> onOpenDocumentWithMode(first, EditorMode.Sign)
                    "digital_sign" -> {
                        if (vm != null) toolboxHostState.openSign(first) else onOpenDocumentWithMode(first, EditorMode.Sign)
                    }
                }
            }

            if (vm != null && spec.requiresUnlock) {
                vm.requireUnlockedForTool(listOf(first), spec.unlockActionLabel) {
                    dispatchUnlocked()
                }
            } else {
                dispatchUnlocked()
            }
        },
    )
}
