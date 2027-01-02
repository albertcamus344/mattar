package com.mattar.app.features.tools

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.mattar.app.R
import com.mattar.app.designsystem.components.DocumentPickerDialog
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument

internal data class ToolDocumentPickerSpec(
    @param:StringRes val titleRes: Int,
    val multiSelect: Boolean = false,
    val requiresUnlock: Boolean = false,
    @param:StringRes val unlockActionLabelRes: Int? = null,
)

internal object ToolDocumentPickerCatalog {
    @StringRes val FALLBACK_TITLE_RES: Int = R.string.tools_picker_select_file

    private val specsByKey: Map<String, ToolDocumentPickerSpec> = mapOf(
        "organize" to ToolDocumentPickerSpec(titleRes = R.string.tools_picker_organize_title),
        "crop" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_crop_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_crop,
        ),
        "merge" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_merge_title,
            multiSelect = true,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_merge,
        ),
        "split" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_split_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_split,
        ),
        "compress" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_compress_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_compress,
        ),
        "convert" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_convert_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_convert,
        ),
        "ocr" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_ocr_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_ocr,
        ),
        "protect" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_protect_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_protect,
        ),
        "unlock" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_unlock_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_unlock,
        ),
        "redact" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_redact_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_redact,
        ),
        "watermark" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_watermark_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_watermark,
        ),
        "sign" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_sign_title,
        ),
        "digital_sign" to ToolDocumentPickerSpec(
            titleRes = R.string.tools_picker_digital_sign_title,
            requiresUnlock = true,
            unlockActionLabelRes = R.string.tools_unlock_action_certify,
        ),
    )

    val documentBackedToolKeys: Set<String> = specsByKey.keys

    fun specFor(toolKey: String): ToolDocumentPickerSpec =
        specsByKey[toolKey] ?: ToolDocumentPickerSpec(titleRes = FALLBACK_TITLE_RES)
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
    val resources = LocalResources.current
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
        title = stringResource(spec.titleRes),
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
                val unlockLabel = spec.unlockActionLabelRes?.let { resources.getString(it) }.orEmpty()
                vm.requireUnlockedForTool(docs, unlockLabel) {
                    dispatchUnlocked()
                }
            } else {
                dispatchUnlocked()
            }
        },
    )
}
