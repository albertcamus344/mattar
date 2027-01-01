package com.mattar.app.designsystem.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.model.PdfDocument
import kotlinx.coroutines.launch

/**
 * Shared modal bottom sheet for moving one or more documents into a folder (or back to Unfiled).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoveToFolderSheet(
    targetDocuments: List<PdfDocument>,
    allDocuments: List<PdfDocument>,
    customFolders: List<String>,
    onSelectFolder: (String?) -> Unit,
    onCreateFolder: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    if (targetDocuments.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    val sheetTitle = stringResource(R.string.folders_move_to_folder)
    val mergedFolders = remember(customFolders, allDocuments) {
        val seen = LinkedHashSet<String>()
        buildList {
            customFolders.forEach { raw ->
                val trimmed = raw.trim()
                if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase())) add(trimmed)
            }
            allDocuments.forEach { doc ->
                val trimmed = doc.folderName?.trim()?.takeIf(String::isNotEmpty) ?: return@forEach
                if (seen.add(trimmed.lowercase())) add(trimmed)
            }
        }
    }
    val unfiledCount = remember(allDocuments) {
        allDocuments.count { it.folderName.isNullOrBlank() }
    }
    val folderCounts = remember(allDocuments, mergedFolders) {
        mergedFolders.associateWith { folder ->
            allDocuments.count { it.folderName.equals(folder, ignoreCase = true) }
        }
    }
    val currentCommonFolder: String? = remember(targetDocuments) {
        val first = targetDocuments.first().folderName?.trim()?.takeIf { it.isNotEmpty() }
        if (targetDocuments.all {
                val f = it.folderName?.trim()?.takeIf { s -> s.isNotEmpty() }
                (f == null && first == null) || (f != null && first != null && f.equals(first, ignoreCase = true))
            }
        ) {
            first
        } else {
            ""
        }
    }

    var showNewFolderInput by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var newFolderError by remember { mutableStateOf<String?>(null) }
    val blankError = stringResource(R.string.folders_blank_error)
    val duplicateError = stringResource(R.string.folders_duplicate_error)

    fun submitNewFolder() {
        val clean = newFolderName.trim()
        when {
            clean.isEmpty() -> newFolderError = blankError
            mergedFolders.any { it.equals(clean, ignoreCase = true) } -> newFolderError = duplicateError
            else -> {
                onCreateFolder(clean)
                onSelectFolder(clean)
                onDismiss()
            }
        }
    }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        scrollable = true,
        bottomPadding = 20.dp,
        paneTitle = sheetTitle,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("move_to_folder_sheet"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MattarSheetHeader(
                title = sheetTitle,
                onDismiss = onDismiss,
            )

            FolderPickerRow(
                label = stringResource(R.string.folders_unfiled_all),
                count = unfiledCount,
                selected = currentCommonFolder == null,
                testTag = "move_folder_option_unfiled",
                onClick = {
                    onSelectFolder(null)
                    onDismiss()
                },
            )

            mergedFolders.forEach { folder ->
                FolderPickerRow(
                    label = folder,
                    count = folderCounts[folder] ?: 0,
                    selected = currentCommonFolder != null &&
                        currentCommonFolder.isNotEmpty() &&
                        currentCommonFolder.equals(folder, ignoreCase = true),
                    testTag = "move_folder_option_${folder.lowercase()}",
                    onClick = {
                        onSelectFolder(folder)
                        onDismiss()
                    },
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = scheme.outlineVariant.copy(alpha = 0.5f),
            )

            if (!showNewFolderInput) {
                FilledTonalButton(
                    onClick = {
                        showNewFolderInput = true
                        newFolderError = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("move_folder_new_button"),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.folders_new_folder), fontWeight = FontWeight.SemiBold)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MattarOutlinedTextField(
                        value = newFolderName,
                        onValueChange = {
                            newFolderName = it
                            newFolderError = null
                        },
                        label = { Text(stringResource(R.string.folders_folder_name_label)) },
                        singleLine = true,
                        errorText = newFolderError,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitNewFolder() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("move_folder_new_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(
                            onClick = {
                                showNewFolderInput = false
                                newFolderName = ""
                                newFolderError = null
                            },
                        ) {
                            Text(stringResource(R.string.common_cancel))
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = ::submitNewFolder,
                            modifier = Modifier.testTag("move_folder_create_confirm"),
                        ) {
                            Text(stringResource(R.string.folders_create_action), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderPickerRow(
    label: String,
    count: Int,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .clickable(role = Role.Button, onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = if (selected) scheme.secondaryContainer else scheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = if (selected) MaterialSymbols.FolderFilled else MaterialSymbols.Folder,
                contentDescription = null,
                tint = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = pluralStringResource(R.plurals.folders_file_count, count, count),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) {
                        scheme.onSecondaryContainer.copy(alpha = 0.78f)
                    } else {
                        scheme.onSurfaceVariant
                    },
                )
            }
            if (selected) {
                Icon(
                    imageVector = MaterialSymbols.Check,
                    contentDescription = null,
                    tint = scheme.onSecondaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/**
 * Modal bottom sheet for creating, renaming, and deleting custom folders from the Files tab.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageFoldersSheet(
    allDocuments: List<PdfDocument>,
    customFolders: List<String>,
    onAddFolder: (String) -> Boolean,
    onRenameFolder: (String, String) -> Boolean,
    onDeleteFolder: (String) -> Unit,
    onDismiss: () -> Unit,
    onUndoDeleteFolder: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollState = rememberScrollState()
    val sheetTitle = stringResource(R.string.folders_manage_title)
    val mergedFolders = remember(customFolders, allDocuments) {
        val seen = LinkedHashSet<String>()
        buildList {
            customFolders.forEach { raw ->
                val trimmed = raw.trim()
                if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase())) add(trimmed)
            }
            allDocuments.forEach { doc ->
                val trimmed = doc.folderName?.trim()?.takeIf(String::isNotEmpty) ?: return@forEach
                if (seen.add(trimmed.lowercase())) add(trimmed)
            }
        }
    }
    var newFolderName by remember { mutableStateOf("") }
    var newFolderError by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    val blankError = stringResource(R.string.folders_blank_error)
    val duplicateError = stringResource(R.string.folders_duplicate_error)

    fun submitCreate() {
        val clean = newFolderName.trim()
        when {
            clean.isEmpty() -> newFolderError = blankError
            mergedFolders.any { it.equals(clean, ignoreCase = true) } -> newFolderError = duplicateError
            else -> {
                if (onAddFolder(clean)) {
                    newFolderName = ""
                    newFolderError = null
                } else {
                    newFolderError = duplicateError
                }
            }
        }
    }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        scrollable = false,
        bottomPadding = 20.dp,
        paneTitle = sheetTitle,
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alwaysVerticalStretchOverscroll(allowDownwardOverscroll = false) {
                        scrollState.canScrollForward || scrollState.canScrollBackward
                    }
                    .verticalScroll(scrollState)
                    .testTag("manage_folders_sheet"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MattarSheetHeader(
                    title = sheetTitle,
                    onDismiss = onDismiss,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MattarOutlinedTextField(
                        value = newFolderName,
                        onValueChange = {
                            newFolderName = it
                            newFolderError = null
                        },
                        label = { Text(stringResource(R.string.folders_new_folder)) },
                        singleLine = true,
                        errorText = newFolderError,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitCreate() }),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manage_folders_new_input"),
                    )
                    Button(
                        onClick = ::submitCreate,
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .testTag("manage_folders_add_button"),
                    ) {
                        Text(stringResource(R.string.folders_create_action), fontWeight = FontWeight.SemiBold)
                    }
                }

                if (mergedFolders.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        color = scheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = stringResource(R.string.folders_manage_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else {
                    mergedFolders.forEach { folder ->
                        val count = allDocuments.count { it.folderName.equals(folder, ignoreCase = true) }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manage_folder_row_${folder.lowercase()}"),
                            shape = MaterialTheme.shapes.medium,
                            color = scheme.surfaceContainerLow,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Folder,
                                    contentDescription = null,
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folder,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        color = scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = pluralStringResource(R.plurals.folders_file_count, count, count),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        renameTarget = folder
                                        renameDraft = folder
                                        renameError = null
                                    },
                                    modifier = Modifier.testTag("rename_folder_${folder.lowercase()}"),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Edit,
                                        contentDescription = stringResource(R.string.folders_rename_title),
                                        tint = scheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        onDeleteFolder(folder)
                                        if (onUndoDeleteFolder != null) {
                                            val deletedMessage = resources.getString(R.string.vm_deleted_folder, folder)
                                            val undoLabel = resources.getString(R.string.common_undo)
                                            coroutineScope.launch {
                                                snackbarHostState.currentSnackbarData?.dismiss()
                                                val result = snackbarHostState.showSnackbar(
                                                    message = deletedMessage,
                                                    actionLabel = undoLabel,
                                                    duration = SnackbarDuration.Long,
                                                )
                                                if (result == SnackbarResult.ActionPerformed) {
                                                    onUndoDeleteFolder()
                                                }
                                            }
                                        }
                                    },
                                    modifier = Modifier.testTag("delete_folder_${folder.lowercase()}"),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Delete,
                                        contentDescription = stringResource(R.string.folders_delete_title),
                                        tint = scheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(top = 8.dp),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    shape = MaterialTheme.shapes.medium,
                    containerColor = scheme.inverseSurface,
                    contentColor = scheme.inverseOnSurface,
                    actionColor = scheme.inversePrimary,
                    dismissActionContentColor = scheme.inverseOnSurface.copy(alpha = 0.72f),
                )
            }
        }
    }

    val activeRename = renameTarget
    if (activeRename != null) {
        val renameTitle = stringResource(R.string.folders_rename_title)
        MattarAlertDialog(
            onDismissRequest = { renameTarget = null },
            paneTitle = renameTitle,
            title = { Text(renameTitle, fontWeight = FontWeight.Bold) },
            text = {
                MattarOutlinedTextField(
                    value = renameDraft,
                    onValueChange = {
                        renameDraft = it
                        renameError = null
                    },
                    label = { Text(stringResource(R.string.folders_folder_name_label)) },
                    singleLine = true,
                    errorText = renameError,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_folder_input"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clean = renameDraft.trim()
                        when {
                            clean.isEmpty() -> renameError = blankError
                            !clean.equals(activeRename, ignoreCase = true) &&
                                mergedFolders.any { it.equals(clean, ignoreCase = true) } -> {
                                renameError = duplicateError
                            }
                            else -> {
                                if (onRenameFolder(activeRename, clean)) {
                                    renameTarget = null
                                } else {
                                    renameError = duplicateError
                                }
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_rename_folder_button"),
                ) {
                    Text(stringResource(R.string.common_save), fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}
