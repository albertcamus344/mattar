package com.mattar.app.features

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.mattar.app.designsystem.components.BrowseDocumentActionDialogs
import com.mattar.app.designsystem.components.DocumentRowActions
import com.mattar.app.designsystem.components.DocumentSelectionState
import com.mattar.app.features.tools.ToolboxSheetHostState
import com.mattar.app.model.PdfDocument

/**
 * Shared feature-layer controller coordinating document row actions, batch selection actions,
 * and rename/move-to-folder dialog state across browse screens (Home and Files).
 */
@Stable
class BrowseDocumentActionController internal constructor(
    private val context: Context,
    private val vm: AppViewModel?,
    private val selectionState: DocumentSelectionState,
    private val toolboxHostState: ToolboxSheetHostState,
    private val onOpenDocument: (PdfDocument) -> Unit,
    private val onToggleFavorite: (PdfDocument) -> Unit,
    private val onDuplicate: (PdfDocument) -> Unit,
    private val onDelete: (PdfDocument) -> Unit,
    private val onMergeFallback: ((List<PdfDocument>) -> Unit)? = null,
) {
    var renameTarget by mutableStateOf<PdfDocument?>(null)
        internal set

    var moveToFolderTargets by mutableStateOf<List<PdfDocument>?>(null)
        internal set

    val canMoveSelected: Boolean
        get() = vm != null

    val documentRowActions: DocumentRowActions = DocumentRowActions(
        onOpen = onOpenDocument,
        onToggleFavorite = onToggleFavorite,
        onDuplicate = onDuplicate,
        onDelete = { doc ->
            if (vm != null) {
                vm.moveToTrash(doc)
            } else {
                onDelete(doc)
            }
        },
        onShare = { doc -> shareFile(context, doc.file, "Share ${doc.name}") },
        onRename = if (vm != null) {
            { doc -> renameTarget = doc }
        } else {
            null
        },
        onMoveToFolder = if (vm != null) {
            { doc -> moveToFolderTargets = listOf(doc) }
        } else {
            null
        },
        onExportAs = if (vm != null) {
            { doc -> toolboxHostState.openConvert(doc) }
        } else {
            null
        },
        onCompress = if (vm != null) {
            { doc -> toolboxHostState.openCompress(doc) }
        } else {
            null
        },
        onProtect = if (vm != null) {
            { doc -> toolboxHostState.openProtect(doc) }
        } else {
            null
        },
    )

    fun toggleSelectAll(visible: List<PdfDocument>) {
        selectionState.toggleAll(visible.map { it.id })
    }

    fun mergeSelected(selectedDocs: List<PdfDocument>) {
        if (selectedDocs.size >= 2) {
            if (vm != null) {
                toolboxHostState.openMerge(selectedDocs)
            } else {
                onMergeFallback?.invoke(selectedDocs)
            }
            selectionState.clear()
        }
    }

    fun shareSelected(selectedDocs: List<PdfDocument>) {
        if (selectedDocs.isEmpty()) return
        shareMultiplePdfs(context, selectedDocs)
        selectionState.clear()
    }

    fun requestMoveSelected(selectedDocs: List<PdfDocument>) {
        if (vm != null && selectedDocs.isNotEmpty()) {
            moveToFolderTargets = selectedDocs
        }
    }

    fun deleteSelected(selectedDocs: List<PdfDocument>) {
        if (selectedDocs.isEmpty()) return
        selectionState.clear()
        if (vm != null) {
            if (selectedDocs.size == 1) {
                vm.moveToTrash(selectedDocs.first())
            } else {
                vm.moveToTrashBatch(selectedDocs)
            }
        } else {
            selectedDocs.forEach(onDelete)
        }
    }

    fun dismissRename() {
        renameTarget = null
    }

    fun dismissMoveToFolder() {
        moveToFolderTargets = null
    }
}

@Composable
fun rememberBrowseDocumentActionController(
    vm: AppViewModel?,
    selectionState: DocumentSelectionState,
    toolboxHostState: ToolboxSheetHostState,
    onOpenDocument: (PdfDocument) -> Unit,
    onToggleFavorite: (PdfDocument) -> Unit,
    onDuplicate: (PdfDocument) -> Unit,
    onDelete: (PdfDocument) -> Unit,
    onMergeFallback: ((List<PdfDocument>) -> Unit)? = null,
): BrowseDocumentActionController {
    val context = LocalContext.current
    return remember(
        context,
        vm,
        selectionState,
        toolboxHostState,
        onOpenDocument,
        onToggleFavorite,
        onDuplicate,
        onDelete,
        onMergeFallback,
    ) {
        BrowseDocumentActionController(
            context = context,
            vm = vm,
            selectionState = selectionState,
            toolboxHostState = toolboxHostState,
            onOpenDocument = onOpenDocument,
            onToggleFavorite = onToggleFavorite,
            onDuplicate = onDuplicate,
            onDelete = onDelete,
            onMergeFallback = onMergeFallback,
        )
    }
}

@Composable
fun BrowseDocumentActionDialogHost(
    controller: BrowseDocumentActionController,
    vm: AppViewModel?,
    documents: List<PdfDocument>,
    customFolders: List<String>,
    selectionState: DocumentSelectionState,
) {
    BrowseDocumentActionDialogs(
        documents = documents,
        customFolders = customFolders,
        selectionState = selectionState,
        renameTarget = controller.renameTarget,
        onDismissRename = controller::dismissRename,
        onRenameDocument = vm?.let { viewModel -> { doc, newName -> viewModel.renameDocument(doc, newName) } },
        moveToFolderTargets = controller.moveToFolderTargets,
        onDismissMoveToFolder = controller::dismissMoveToFolder,
        onMoveDocumentsToFolder = vm?.let { viewModel ->
            { targets, folderName ->
                if (targets.size == 1) {
                    viewModel.moveDocumentToFolder(targets.first(), folderName)
                } else {
                    viewModel.moveDocumentsToFolder(targets, folderName)
                }
            }
        },
        onCreateFolder = vm?.let { viewModel -> { name -> viewModel.addFolder(name) } },
    )
}
