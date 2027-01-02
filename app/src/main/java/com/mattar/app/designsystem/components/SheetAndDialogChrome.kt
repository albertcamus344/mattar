package com.mattar.app.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.mattar.app.R
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarSegmentedGroupDefaults
import com.mattar.app.designsystem.theme.SegmentedGroupPosition
import com.mattar.app.designsystem.theme.groupSurface
import com.mattar.app.designsystem.theme.segmentedGroupItemShape
import com.mattar.app.designsystem.theme.segmentedGroupPosition
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.formatBytes

/**
 * Shared modal bottom sheet wrapper for Mattar.
 *
 * Enforces consistent `surfaceContainer` tone, `onSurface` content color, `extraLarge` top corners,
 * WCAG-compliant `outline` drag handle, navigation-bar inset padding, and `20.dp` horizontal margins.
 * For form or action sheets with a pinned header, scrollable body, and pinned footer, prefer
 * [MattarActionSheetScaffold]. Pass [bodyCanScroll] only when hosting a custom scroll container
 * that needs non-dismiss-interfering upward stretch overscroll.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MattarModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    bottomPadding: Dp = 20.dp,
    paneTitle: String? = null,
    bodyCanScroll: (() -> Boolean)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = scheme.surfaceContainer,
        contentColor = scheme.onSurface,
        shape = MaterialTheme.shapes.extraLarge.copy(
            bottomStart = CornerSize(0.dp),
            bottomEnd = CornerSize(0.dp),
        ),
        dragHandle = { BottomSheetDefaults.DragHandle(color = scheme.outline) },
    ) {
        // Keep the pane on the translated content. A title on the outer sheet
        // masks the accessible dismiss area above it during layout.
        val pane = if (paneTitle.isNullOrBlank()) Modifier else Modifier.semantics { this.paneTitle = paneTitle }
        val bodyModifier = pane
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .let {
                if (bodyCanScroll != null) {
                    it.alwaysVerticalStretchOverscroll(
                        allowDownwardOverscroll = false,
                        canScroll = bodyCanScroll,
                    )
                } else {
                    it
                }
            }
            .padding(horizontal = 20.dp)
            .padding(bottom = bottomPadding)
        Column(
            modifier = bodyModifier,
            content = content,
        )
    }
}

/**
 * Shared modal bottom sheet header with TalkBack heading semantics ([Modifier.sectionHeading]),
 * optional [leadingIcon] and [trailingAction] slots, and a 48.dp minimum touch-target close button.
 */
@Composable
fun MattarSheetHeader(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    closeContentDescription: String = stringResource(R.string.common_close),
    closeEnabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            leadingIcon()
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.sectionHeading(),
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailingAction != null) {
            trailingAction()
        }
        AccessibleIconAction(
            icon = MaterialSymbols.Close,
            contentDescription = closeContentDescription,
            onClick = onDismiss,
            enabled = closeEnabled,
            contentColor = scheme.onSurfaceVariant,
        )
    }
}

/**
 * Shared inline error banner with [LiveRegionMode.Assertive] semantics so TalkBack announces
 * validation or processing errors immediately without requiring manual focus navigation.
 */
@Composable
fun MattarErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.errorContainer)
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Assertive
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = MaterialSymbols.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Shared inline informational banner with [LiveRegionMode.Polite] semantics for neutral notices
 * such as already-optimized PDFs.
 */
@Composable
fun MattarInfoBanner(
    message: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = MaterialSymbols.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Shared 3-zone action sheet content layout (pinned [MattarSheetHeader], scrollable or custom body,
 * optional [MattarErrorBanner] / [MattarInfoBanner], and pinned footer) reusable inside
 * [MattarActionSheetScaffold] or standalone sheet content composables tested without a modal wrapper.
 */
@Composable
fun MattarActionSheetContent(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingHeaderAction: (@Composable () -> Unit)? = null,
    closeEnabled: Boolean = true,
    closeContentDescription: String = stringResource(R.string.close_sheet_cd, title),
    scrollableBody: Boolean = true,
    bodyVerticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(12.dp),
    errorMessage: String? = null,
    infoMessage: String? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        MattarSheetHeader(
            title = title,
            subtitle = subtitle,
            onDismiss = onDismissRequest,
            closeEnabled = closeEnabled,
            closeContentDescription = closeContentDescription,
            leadingIcon = leadingIcon,
            trailingAction = trailingHeaderAction,
        )
        Spacer(Modifier.height(12.dp))

        if (scrollableBody) {
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .alwaysVerticalStretchOverscroll(allowDownwardOverscroll = false) {
                        scrollState.canScrollForward || scrollState.canScrollBackward
                    }
                    .verticalScroll(scrollState),
                verticalArrangement = bodyVerticalArrangement,
                content = body,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = bodyVerticalArrangement,
                content = body,
            )
        }

        if (!errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            MattarErrorBanner(message = errorMessage)
        } else if (!infoMessage.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            MattarInfoBanner(message = infoMessage)
        }

        if (footer != null) {
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = footer,
            )
        }
    }
}

/**
 * Shared 3-zone action sheet scaffold wrapping [MattarModalBottomSheet] with a pinned
 * [MattarSheetHeader], a scrollable (or custom lazy) body slot, an optional [MattarErrorBanner],
 * and a pinned footer for primary CTAs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MattarActionSheetScaffold(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingHeaderAction: (@Composable () -> Unit)? = null,
    closeEnabled: Boolean = true,
    closeContentDescription: String = stringResource(R.string.close_sheet_cd, title),
    paneTitle: String = title,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    scrollableBody: Boolean = true,
    bodyCanScroll: (() -> Boolean)? = null,
    bodyVerticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(12.dp),
    infoMessage: String? = null,
    errorMessage: String? = null,
    bottomPadding: Dp = 20.dp,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    MattarModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        bottomPadding = bottomPadding,
        paneTitle = paneTitle,
        bodyCanScroll = if (scrollableBody) null else bodyCanScroll,
    ) {
        MattarActionSheetContent(
            title = title,
            onDismissRequest = onDismissRequest,
            subtitle = subtitle,
            leadingIcon = leadingIcon,
            trailingHeaderAction = trailingHeaderAction,
            closeEnabled = closeEnabled,
            closeContentDescription = closeContentDescription,
            scrollableBody = scrollableBody,
            bodyVerticalArrangement = bodyVerticalArrangement,
            infoMessage = infoMessage,
            errorMessage = errorMessage,
            footer = footer,
            body = body,
        )
    }
}

/**
 * Shared alert dialog wrapper for Mattar.
 *
 * Enforces `surfaceContainerHigh` container color, `MaterialTheme.shapes.extraLarge`, a required
 * [paneTitle] for TalkBack modal context announcements, and [scrollable] body content (enabled by
 * default) for 200% font scaling compliance.
 */
@Composable
fun MattarAlertDialog(
    onDismissRequest: () -> Unit,
    paneTitle: String,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    scrollable: Boolean = true,
    properties: DialogProperties = DialogProperties(),
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier.then(
            if (paneTitle.isNotBlank()) {
                Modifier.semantics { this.paneTitle = paneTitle }
            } else {
                Modifier
            },
        ),
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = if (text != null && scrollable) {
            {
                val scrollState = rememberScrollState()
                Column(
                    modifier = Modifier
                        .alwaysVerticalStretchOverscroll(allowDownwardOverscroll = false) {
                            scrollState.canScrollForward || scrollState.canScrollBackward
                        }
                        .verticalScroll(scrollState),
                ) {
                    text()
                }
            }
        } else {
            text
        },
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        properties = properties,
    )
}

/**
 * Shared rename dialog for existing PDF documents across browsing screens.
 *
 * Initializes the single-line input from [document]'s name without the `.pdf` suffix, disables
 * confirmation when blank, supports keyboard Done submission, and trims input on confirmation.
 */
@Composable
fun RenameDocumentDialog(
    document: PdfDocument,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var renameInput by remember(document.id) {
        mutableStateOf(document.name.removeSuffix(".pdf"))
    }
    val canConfirm = renameInput.isNotBlank()
    val submitRename = {
        val cleaned = renameInput.trim()
        if (cleaned.isNotEmpty()) {
            onConfirm(cleaned)
            onDismiss()
        }
    }
    MattarAlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        paneTitle = stringResource(R.string.components_rename_document_title),
        scrollable = true,
        title = {
            Text(
                stringResource(R.string.components_rename_document_title),
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            MattarOutlinedTextField(
                value = renameInput,
                onValueChange = { renameInput = it },
                label = { Text(stringResource(R.string.components_document_name_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submitRename() }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = submitRename,
                enabled = canConfirm,
            ) {
                Text(
                    stringResource(R.string.common_save),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

/**
 * Shared confirmation dialog for removing one or more PDF documents from the library.
 *
 * Always includes the formatted total file size via [formatBytes] and allows callers to preserve
 * screen-specific test tags via [confirmButtonTestTag].
 */
@Composable
fun RemoveDocumentsDialog(
    documents: List<PdfDocument>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    confirmButtonTestTag: String = "confirm_remove_documents_button",
) {
    if (documents.isEmpty()) return
    val totalBytes = documents.sumOf { it.sizeBytes }
    val isSingle = documents.size == 1
    MattarAlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        paneTitle = pluralStringResource(
            R.plurals.components_remove_documents_pane_title,
            documents.size,
            documents.size,
        ),
        title = {
            Text(
                text = pluralStringResource(
                    R.plurals.components_remove_documents_title,
                    documents.size,
                    documents.size,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            val trashRetentionNotice = stringResource(R.string.trash_banner_message)
            Text(
                text = if (isSingle) {
                    stringResource(
                        R.string.components_move_single_to_trash_body,
                        documents.first().name,
                        formatBytes(totalBytes),
                        trashRetentionNotice,
                    )
                } else {
                    pluralStringResource(
                        R.plurals.components_move_documents_to_trash_body,
                        documents.size,
                        documents.size,
                        formatBytes(totalBytes),
                        trashRetentionNotice,
                    )
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            MattarDestructiveDialogButton(
                label = stringResource(R.string.components_move_to_trash_action),
                onClick = onConfirm,
                modifier = Modifier.testTag(confirmButtonTestTag),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

/**
 * Shared confirmation dialog for permanently removing a saved signature or initials asset.
 */
@Composable
fun DeleteSavedSignatureDialog(
    isInitials: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(
        if (isInitials) {
            R.string.components_delete_saved_initials_title
        } else {
            R.string.components_delete_saved_signature_title
        },
    )
    MattarAlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        paneTitle = title,
        scrollable = true,
        title = {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                text = stringResource(
                    if (isInitials) {
                        R.string.components_delete_saved_initials_body
                    } else {
                        R.string.components_delete_saved_signature_body
                    },
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            MattarDestructiveDialogButton(
                label = stringResource(R.string.action_delete),
                onClick = onConfirm,
                modifier = Modifier.testTag("confirm_delete_signature_button"),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

/**
 * Shared 48dp accessible toggleable checkbox row with single-node TalkBack semantics.
 *
 * Applies [Modifier.toggleable] with [Role.Checkbox] at the row level and passes `onCheckedChange = null`
 * to the child [Checkbox] so screen readers announce label, role, and state once without double focus.
 */
@Composable
fun MattarCheckboxSelectionRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingCheckbox: Boolean = true,
    shape: Shape = MaterialTheme.shapes.medium,
    containerColor: Color = Color.Transparent,
    contentPadding: PaddingValues = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(containerColor)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingCheckbox) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = CheckboxDefaults.colors(checkedColor = scheme.primary),
            )
            Spacer(Modifier.width(8.dp))
            content()
        } else {
            content()
            Spacer(Modifier.width(8.dp))
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = CheckboxDefaults.colors(checkedColor = scheme.primary),
            )
        }
    }
}

/**
 * Shared 48dp accessible text checkbox row built on [MattarCheckboxSelectionRow].
 */
@Composable
fun MattarCheckboxRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    leadingCheckbox: Boolean = true,
    titleStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    titleFontWeight: FontWeight = FontWeight.Normal,
    shape: Shape = MaterialTheme.shapes.medium,
    containerColor: Color = Color.Transparent,
    contentPadding: PaddingValues = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
) {
    val scheme = MaterialTheme.colorScheme
    MattarCheckboxSelectionRow(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        leadingCheckbox = leadingCheckbox,
        shape = shape,
        containerColor = containerColor,
        contentPadding = contentPadding,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = titleStyle,
                fontWeight = titleFontWeight,
                color = scheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Shared 48dp accessible selectable row for radio and single-select list options.
 *
 * Applies [Modifier.selectable] at the row level and passes `onClick = null` to the optional child
 * [RadioButton] so TalkBack announces the row as a single focusable selection node.
 */
@Composable
fun MattarSelectableOptionRow(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    showRadioButton: Boolean = true,
    shape: Shape = MaterialTheme.shapes.small,
    containerColor: Color = Color.Transparent,
    contentPadding: PaddingValues = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(containerColor)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = role,
                onClick = onClick,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showRadioButton) {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
            )
            Spacer(Modifier.width(8.dp))
        }
        content()
    }
}

/**
 * Shared full-screen dialog wrapper with unified Android-default predictive back support.
 *
 * Disables the platform dialog dim and default window animations via [DialogWindowProvider]
 * so that [PredictiveBackContainer] drives a consistent, non-morphing system-style back
 * gesture matching `NavHost` routes across every full-screen dialog in the app.
 */
@Composable
fun MattarFullScreenDialog(
    onDismissRequest: () -> Unit,
    predictiveBackEnabled: Boolean = true,
    resetOnCommit: Boolean = false,
    paneTitle: String? = null,
    onBack: () -> Unit = onDismissRequest,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window
            if (window != null) {
                if (window.attributes.dimAmount != 0f) {
                    window.setDimAmount(0f)
                }
                if (window.attributes.windowAnimations != 0) {
                    window.setWindowAnimations(0)
                }
            }
        }
        Box(
            modifier = if (!paneTitle.isNullOrBlank()) {
                Modifier.semantics { this.paneTitle = paneTitle }
            } else {
                Modifier
            },
        ) {
            PredictiveBackContainer(
                enabled = predictiveBackEnabled,
                resetOnCommit = resetOnCommit,
                onBack = onBack,
                content = content,
            )
        }
    }
}

/**
 * Shared [OutlinedTextField] wrapper with accessible inline error semantics.
 *
 * When [errorText] is non-null, sets `isError = true`, attaches `SemanticsProperties.Error` for
 * TalkBack, and renders a high-contrast supporting error row with an error icon.
 */
@Composable
fun MattarOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    errorText: String? = null,
    showInlineErrorDetails: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    shape: Shape = MaterialTheme.shapes.medium,
    colors: TextFieldColors = mattarTextFieldColors(),
) {
    val scheme = MaterialTheme.colorScheme
    val hasError = !errorText.isNullOrBlank()
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.semantics {
            if (hasError) {
                error(errorText)
            }
        },
        enabled = enabled,
        readOnly = readOnly,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = if (hasError && showInlineErrorDetails && trailingIcon == null) {
            {
                Icon(
                    imageVector = MaterialSymbols.Warning,
                    contentDescription = null,
                    tint = scheme.error,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else {
            trailingIcon
        },
        supportingText = if (hasError && showInlineErrorDetails) {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Warning,
                        contentDescription = null,
                        tint = scheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.error,
                    )
                }
            }
        } else {
            supportingText
        },
        isError = hasError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        shape = shape,
        colors = colors,
    )
}

/**
 * Shared primary pill button for modal bottom sheets.
 *
 * Uses [CircleShape], `52.dp` minimum touch height, full width by default (set [fillMaxWidth] to
 * `false` when placing inside a weighted `Row`), and optional destructive `error` container colors.
 */
@Composable
fun MattarSheetPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillMaxWidth: Boolean = true,
    isDestructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val buttonModifier = if (fillMaxWidth) {
        modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
    } else {
        modifier.heightIn(min = 52.dp)
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = buttonModifier,
        shape = CircleShape,
        colors = if (isDestructive) {
            ButtonDefaults.buttonColors(
                containerColor = scheme.error,
                contentColor = scheme.onError,
            )
        } else {
            ButtonDefaults.buttonColors(
                containerColor = scheme.primary,
                contentColor = scheme.onPrimary,
            )
        },
        content = content,
    )
}

/**
 * Convenience overload of [MattarSheetPrimaryButton] for text-only sheet CTAs.
 *
 * Renders [label] without overriding [androidx.compose.material3.LocalContentColor] so enabled and
 * disabled states automatically inherit Material 3 contrast tokens.
 */
@Composable
fun MattarSheetPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillMaxWidth: Boolean = true,
    isDestructive: Boolean = false,
) {
    MattarSheetPrimaryButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        fillMaxWidth = fillMaxWidth,
        isDestructive = isDestructive,
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Shared tonal secondary pill button for modal bottom sheets and tool actions.
 *
 * Uses [FilledTonalButton] with [CircleShape] and zero hairline border, keeping secondary actions
 * visually distinct from primary filled CTAs without introducing inconsistent outline strokes.
 */
@Composable
fun MattarSheetSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillMaxWidth: Boolean = true,
    minHeight: Dp = 52.dp,
    isDestructive: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val buttonModifier = if (fillMaxWidth) {
        modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
    } else {
        modifier.heightIn(min = minHeight)
    }
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = buttonModifier,
        shape = CircleShape,
        colors = if (isDestructive) {
            ButtonDefaults.filledTonalButtonColors(
                containerColor = scheme.errorContainer,
                contentColor = scheme.onErrorContainer,
            )
        } else {
            ButtonDefaults.filledTonalButtonColors(
                containerColor = scheme.secondaryContainer,
                contentColor = scheme.onSecondaryContainer,
            )
        },
        content = content,
    )
}

/**
 * Shared horizontal action row for paired secondary and primary sheet buttons.
 *
 * Enforces `10.dp` spacing and equal `52.dp` minimum heights across both buttons.
 */
@Composable
fun MattarSheetActionRow(
    secondaryLabel: String,
    onSecondaryClick: () -> Unit,
    primaryLabel: String,
    onPrimaryClick: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryEnabled: Boolean = true,
    primaryEnabled: Boolean = true,
    secondaryDestructive: Boolean = false,
    primaryDestructive: Boolean = false,
    secondaryModifier: Modifier = Modifier,
    primaryModifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MattarSheetSecondaryButton(
            onClick = onSecondaryClick,
            enabled = secondaryEnabled,
            fillMaxWidth = false,
            minHeight = 52.dp,
            isDestructive = secondaryDestructive,
            modifier = secondaryModifier.weight(1f),
        ) {
            Text(
                text = secondaryLabel,
                fontWeight = FontWeight.SemiBold,
            )
        }
        MattarSheetPrimaryButton(
            onClick = onPrimaryClick,
            enabled = primaryEnabled,
            fillMaxWidth = false,
            isDestructive = primaryDestructive,
            modifier = primaryModifier.weight(1f),
        ) {
            Text(
                text = primaryLabel,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/**
 * Shared visual-only selection badge matching Mattar check-badge tokens.
 *
 * Renders a `24.dp` rounded-square badge (`extraSmall` shape) with `primary` fill and `onPrimary`
 * checkmark when [selected] is `true`, or a `1.5.dp` `outline` border when unselected.
 * Intended for use inside containers that own their own selection/toggle semantics.
 */
@Composable
fun MattarSelectionBadge(
    selected: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    unselectedContainerColor: Color = Color.Transparent,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(size)
            .clip(MaterialTheme.shapes.extraSmall)
            .background(if (selected) scheme.primary else unselectedContainerColor)
            .border(
                width = if (selected) 0.dp else 1.5.dp,
                color = if (selected) Color.Transparent else scheme.outline,
                shape = MaterialTheme.shapes.extraSmall,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = MaterialSymbols.Check,
                contentDescription = null,
                tint = scheme.onPrimary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * Shared destructive confirmation button for [MattarAlertDialog] actions.
 *
 * Uses [CircleShape], `48.dp` minimum touch height, `error` container color, and `onError` content
 * color so every irreversible dialog confirmation matches across the app.
 */
@Composable
fun MattarDestructiveDialogButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = scheme.error,
            contentColor = scheme.onError,
        ),
    ) {
        Text(
            text = label,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * Standardized filled/tonal text field colors for Mattar.
 *
 * Uses a recessed `surfaceContainerLow` tonal fill with a WCAG 2.2 SC 1.4.11 compliant `outline`
 * unfocused border, retaining clear `primary` focus and `error` validation indicators in both
 * light and dark themes.
 */
@Composable
fun mattarTextFieldColors(): TextFieldColors {
    val scheme = MaterialTheme.colorScheme
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = scheme.primary,
        unfocusedBorderColor = scheme.outline,
        disabledBorderColor = scheme.outline.copy(alpha = 0.38f),
        errorBorderColor = scheme.error,
        focusedContainerColor = scheme.surfaceContainerLow,
        unfocusedContainerColor = scheme.surfaceContainerLow,
        disabledContainerColor = scheme.surfaceContainerLow.copy(alpha = 0.6f),
        errorContainerColor = scheme.surfaceContainerLow,
        focusedTextColor = scheme.onSurface,
        unfocusedTextColor = scheme.onSurface,
        disabledTextColor = scheme.onSurface.copy(alpha = 0.5f),
        errorTextColor = scheme.onSurface,
        focusedLabelColor = scheme.primary,
        unfocusedLabelColor = scheme.onSurfaceVariant,
        disabledLabelColor = scheme.onSurfaceVariant.copy(alpha = 0.5f),
        errorLabelColor = scheme.error,
        focusedPlaceholderColor = scheme.onSurfaceVariant,
        unfocusedPlaceholderColor = scheme.onSurfaceVariant,
        disabledPlaceholderColor = scheme.onSurfaceVariant.copy(alpha = 0.45f),
        errorPlaceholderColor = scheme.onSurfaceVariant,
        focusedLeadingIconColor = scheme.onSurfaceVariant,
        unfocusedLeadingIconColor = scheme.onSurfaceVariant,
        focusedTrailingIconColor = scheme.onSurfaceVariant,
        unfocusedTrailingIconColor = scheme.onSurfaceVariant,
        cursorColor = scheme.primary,
        errorCursorColor = scheme.error,
        errorSupportingTextColor = scheme.error,
    )
}

/**
 * Shared selectable option card used across tool sheets and settings
 * (e.g., Convert formats, Compression levels, Restore modes).
 *
 * Standardizes selected tonal container (`secondaryContainer` / `onSecondaryContainer`, or
 * `errorContainer` / `onErrorContainer` when [isDestructive]), unselected surface
 * (`surfaceContainerLow`), `MaterialTheme.shapes.large`, and a trailing [MaterialSymbols.CheckCircle]
 * selection indicator.
 */
@Composable
fun MattarSelectableOptionCard(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    isDestructive: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val containerColor by animateColorAsState(
        targetValue = when {
            selected && isDestructive -> scheme.errorContainer
            selected -> scheme.secondaryContainer
            else -> scheme.surfaceContainerLow
        },
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "mattar_selectable_option_container",
    )
    val titleColor = when {
        selected && isDestructive -> scheme.onErrorContainer
        selected -> scheme.onSecondaryContainer
        else -> scheme.onSurface
    }
    val subtitleColor = when {
        selected && isDestructive -> scheme.onErrorContainer.copy(alpha = 0.85f)
        selected -> scheme.onSecondaryContainer.copy(alpha = 0.85f)
        else -> scheme.onSurfaceVariant
    }
    val checkTint = if (isDestructive) scheme.onErrorContainer else scheme.onSecondaryContainer

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(containerColor)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                color = titleColor,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(12.dp))
            Icon(
                imageVector = MaterialSymbols.CheckCircle,
                contentDescription = null,
                tint = checkTint,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/**
 * Shared segmented card surface for grouped settings, tools, create, and
 * search rows (`24.dp` outer / `6.dp` inner corners, [groupSurface], no hairline dividers).
 */
@Composable
fun MattarSegmentedCard(
    position: SegmentedGroupPosition,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.groupSurface,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = segmentedGroupItemShape(position)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape),
        color = containerColor,
        shape = shape,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = content,
        )
    }
}

/**
 * Index-based overload of [MattarSegmentedCard] resolving corner geometry from [index] and [count].
 */
@Composable
fun MattarSegmentedCard(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.groupSurface,
    content: @Composable ColumnScope.() -> Unit,
) {
    MattarSegmentedCard(
        position = segmentedGroupPosition(index = index, count = count),
        modifier = modifier,
        containerColor = containerColor,
        content = content,
    )
}

/**
 * Shared grouped section combining a grouped [SectionHeader] with a
 * `2.dp`-spaced column of [MattarSegmentedCard] items (`groupSurface`, no dividers).
 */
@Composable
fun MattarSegmentedSection(
    title: String,
    modifier: Modifier = Modifier,
    headerTopPadding: Dp = 16.dp,
    headerBottomPadding: Dp = 10.dp,
    liveRegion: LiveRegionMode? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        SectionHeader(
            title = title,
            grouped = true,
            topPadding = headerTopPadding,
            bottomPadding = headerBottomPadding,
            liveRegion = liveRegion,
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MattarSegmentedGroupDefaults.Gap),
            content = content,
        )
    }
}
