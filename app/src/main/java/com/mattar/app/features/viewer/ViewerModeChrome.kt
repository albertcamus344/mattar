package com.mattar.app.features.viewer

import android.graphics.RectF
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.EditorUiState
import com.mattar.app.features.viewer.viewport.ContentEditingCoordinator
import com.mattar.app.features.viewer.viewport.ContentSelectionSummary
import com.mattar.app.features.viewer.viewport.PdfViewportController
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.SignTool

@Composable
internal fun BoxScope.ViewerModeChrome(
    vm: AppViewModel,
    editor: EditorUiState,
    uiState: ViewerUiState,
    viewportController: PdfViewportController,
    contentEditingCoordinator: ContentEditingCoordinator,
    contentSelection: ContentSelectionSummary,
    actions: ViewerScreenActions,
    isFormattingDocked: Boolean,
    readAloudState: ReadAloudUiState,
    readAloudController: ReadAloudController,
    availablePopoverMaxHeight: Dp,
    bottomChromeEnter: EnterTransition,
    bottomChromeExit: ExitTransition,
) {
    fun enterMode(
        targetMode: EditorMode,
        preservedSelection: ViewerAnnotationSelection? = null,
    ) = actions.enterMode(targetMode, preservedSelection)
    val commitNewTextDraftIfPresent = actions.commitNewTextDraftIfPresent
    val reducedMotion = LocalReducedMotion.current
    val resolvedBottomEnter = MattarMotion.enter(reducedMotion, bottomChromeEnter)
    val resolvedBottomExit = MattarMotion.exit(reducedMotion, bottomChromeExit)
    val jumpBackPage by viewportController.previousPageBeforeJump.collectAsStateWithLifecycle()

    val showFillFormChip = shouldShowFillFormChip(
        mode = editor.mode,
        readChromeVisible = uiState.readChromeVisible,
        hasFormFields = editor.formFields.isNotEmpty(),
        dismissed = uiState.dismissFillFormChip,
        showSplitMenu = uiState.showSplitMenu,
        showInlineSearch = uiState.showInlineSearch,
    )
    val showReadSplitButton = editor.mode == EditorMode.Read && uiState.readChromeVisible && !uiState.showInlineSearch
    val showEditingToolbar = editor.mode != EditorMode.Read &&
        !contentSelection.isEditingInPlace &&
        uiState.newTextDraft == null &&
        !uiState.showInlineSearch

    ViewerBottomOverlayStack(
        mode = editor.mode,
        readChromeVisible = uiState.readChromeVisible,
        isFormattingDocked = isFormattingDocked,
        jumpBackPage = jumpBackPage,
        onJumpBack = { target ->
            viewportController.clearJumpBack()
            actions.jumpToPage(target)
        },
        onDismissJumpBack = { viewportController.clearJumpBack() },
        readAloudState = readAloudState,
        onReadAloudPrevious = { readAloudController.previousParagraph() },
        onReadAloudTogglePlayPause = { readAloudController.togglePlayPause() },
        onReadAloudNext = { readAloudController.nextParagraph() },
        onReadAloudCycleSpeed = { readAloudController.cycleSpeed() },
        onReadAloudStop = { readAloudController.stop() },
        bottomChromeEnter = resolvedBottomEnter,
        bottomChromeExit = resolvedBottomExit,
    ) {
        // View Mode: Shared bottom row for optional Fill Form chip and Edit split button
        if (showFillFormChip || showReadSplitButton) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showFillFormChip,
                        enter = resolvedBottomEnter,
                        exit = resolvedBottomExit,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            shadowElevation = 4.dp,
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { enterMode(EditorMode.Sign) }
                                    .padding(start = 14.dp, end = 0.dp)
                                    .testTag("viewer_fill_form_chip"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(MaterialSymbols.ListAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(R.string.viewer_fill_form),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                IconButton(
                                    onClick = { uiState.dismissFillFormChip = true },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("viewer_fill_form_dismiss"),
                                ) {
                                    Icon(MaterialSymbols.Close, contentDescription = stringResource(R.string.viewer_dismiss_fill_form_hint_cd), modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.width(8.dp))

                AnimatedVisibility(
                    visible = showReadSplitButton,
                    enter = resolvedBottomEnter,
                    exit = resolvedBottomExit,
                ) {
                    EditorViewSplitButton(
                        primaryMode = uiState.lastEditingMode,
                        expanded = uiState.showSplitMenu,
                        onPrimaryClick = { enterMode(uiState.lastEditingMode) },
                        onToggleMenu = { uiState.showSplitMenu = !uiState.showSplitMenu },
                        onDismiss = { uiState.showSplitMenu = false },
                        onSelectMode = { selectedMode -> enterMode(selectedMode) },
                    )
                }
            }
        }

        // Active Editing Modes: Single Floating Toolbar + On-Demand Style Popover
        if (showEditingToolbar) {
            val activeImage = uiState.selectedImage
            val scheme = MaterialTheme.colorScheme

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (activeImage != null && (editor.mode == EditorMode.Edit || (editor.mode == EditorMode.Sign && activeImage.id in uiState.trackedSignatureImageIds))) {
                    ImageSelectionActionBar(
                        cropMode = uiState.imageCropMode,
                        aspectLocked = uiState.imageAspectLocked,
                        onToggleCrop = {
                            if (uiState.imageCropMode) {
                                uiState.imageCropMode = false
                                uiState.imageCropRectPt = RectF(
                                    activeImage.x,
                                    activeImage.y,
                                    activeImage.x + activeImage.width,
                                    activeImage.y + activeImage.height,
                                )
                            } else {
                                uiState.imageCropRectPt = RectF(
                                    activeImage.x,
                                    activeImage.y,
                                    activeImage.x + activeImage.width,
                                    activeImage.y + activeImage.height,
                                )
                                uiState.imageCropMode = true
                            }
                        },
                        onApplyCrop = {
                            val rect = uiState.imageCropRectPt
                            if (rect != null && rect.width() >= 12f && rect.height() >= 12f) {
                                vm.cropImage(activeImage, rect.left, rect.top, rect.width(), rect.height())
                            }
                            uiState.imageCropMode = false
                            uiState.imageCropRectPt = null
                        },
                        onResetCrop = {
                            uiState.imageCropRectPt = RectF(
                                activeImage.x,
                                activeImage.y,
                                activeImage.x + activeImage.width,
                                activeImage.y + activeImage.height,
                            )
                        },
                        onRotate90 = { vm.rotateImage(activeImage, 90f) },
                        onFlipHorizontal = { vm.flipImage(activeImage, horizontal = true, vertical = false) },
                        onToggleAspectLock = { uiState.imageAspectLocked = !uiState.imageAspectLocked },
                        onReplace = {
                            uiState.pendingReplace = activeImage
                            uiState.pendingAddImage = false
                            uiState.pendingImportSignatureImage = false
                            actions.launchImagePicker()
                        },
                        onDelete = {
                            vm.deleteImage(activeImage)
                            uiState.selectedImage = null
                            contentEditingCoordinator.selectImage(null)
                            uiState.imageCropMode = false
                            uiState.imageCropRectPt = null
                        },
                    )
                } else {
                    // On-demand Style Popover (ONLY visible when user explicitly taps Tune or re-taps active tool)
                    val placedStyleTarget: PlacedAnnotationStyleTarget? = if (uiState.showAnnotationStylePopover) {
                        uiState.selectedInkId?.let { id ->
                            editor.inkAnnotations.firstOrNull { it.id == id }?.let { PlacedAnnotationStyleTarget.Ink(it) }
                        } ?: uiState.selectedShapeId?.let { id ->
                            editor.shapeAnnotations.firstOrNull { it.id == id }?.let { PlacedAnnotationStyleTarget.Shape(it) }
                        } ?: uiState.selectedStampId?.let { id ->
                            editor.stampAnnotations.firstOrNull { it.id == id }?.let { PlacedAnnotationStyleTarget.Stamp(it) }
                        } ?: uiState.selectedFreeTextId?.let { id ->
                            editor.freeTextAnnotations.firstOrNull { it.id == id }?.let { PlacedAnnotationStyleTarget.FreeText(it) }
                        }
                    } else {
                        null
                    }
                    AnimatedVisibility(
                        visible = placedStyleTarget != null,
                        enter = MattarMotion.enter(
                            reducedMotion,
                            expandVertically(
                                expandFrom = Alignment.Bottom,
                                animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                            ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        ),
                        exit = MattarMotion.exit(
                            reducedMotion,
                            shrinkVertically(
                                shrinkTowards = Alignment.Bottom,
                                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                            ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        ),
                    ) {
                        placedStyleTarget?.let { target ->
                            PlacedAnnotationStylePopover(
                                target = target,
                                onUpdateInk = vm::updateInkAnnotation,
                                onUpdateShape = vm::updateShapeAnnotation,
                                onUpdateStamp = vm::updateStampAnnotation,
                                onUpdateFreeText = vm::updateFreeTextAnnotation,
                                onClose = { uiState.showAnnotationStylePopover = false },
                                maxHeight = availablePopoverMaxHeight,
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = uiState.showStylePopover && editor.mode == EditorMode.Annotate,
                        enter = MattarMotion.enter(
                            reducedMotion,
                            expandVertically(
                                expandFrom = Alignment.Bottom,
                                animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                            ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        ),
                        exit = MattarMotion.exit(
                            reducedMotion,
                            shrinkVertically(
                                shrinkTowards = Alignment.Bottom,
                                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                            ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        ),
                    ) {
                        AnnotateStylePopover(
                            tool = editor.annotateTool,
                            penColor = editor.penColor,
                            penWidth = editor.penStrokeWidth,
                            penOpacity = editor.penOpacity,
                            highlighterColor = editor.highlighterColor,
                            highlighterWidth = editor.highlighterStrokeWidth,
                            highlighterOpacity = editor.highlighterOpacity,
                            underlineColor = editor.underlineColor,
                            strikeoutColor = editor.strikeoutColor,
                            shapeColor = editor.shapeColor,
                            shapeWidth = editor.shapeStrokeWidth,
                            shapeType = editor.shapeType,
                            onPenColor = vm::setPenColor,
                            onPenWidth = vm::setPenStrokeWidth,
                            onPenOpacity = vm::setPenOpacity,
                            onHighlighterColor = vm::setHighlighterColor,
                            onHighlighterWidth = vm::setHighlighterStrokeWidth,
                            onHighlighterOpacity = vm::setHighlighterOpacity,
                            onUnderlineColor = vm::setUnderlineColor,
                            onStrikeoutColor = vm::setStrikeoutColor,
                            onShapeColor = vm::setShapeColor,
                            onShapeWidth = vm::setShapeStrokeWidth,
                            onShapeType = vm::setShapeType,
                            onSelectHighlightMode = { hlTool -> vm.setAnnotateTool(hlTool) },
                            stylusOnlyMode = editor.stylusOnlyMode,
                            onStylusOnlyModeChange = vm::setStylusOnlyMode,
                            shapeFillColor = editor.shapeFillColor,
                            shapeOpacity = editor.shapeOpacity,
                            onShapeFillColor = vm::setShapeFillColor,
                            onShapeOpacity = vm::setShapeOpacity,
                            freeTextColor = editor.freeTextColor,
                            freeTextFontSize = editor.freeTextFontSize,
                            freeTextFontFamily = editor.freeTextFontFamily,
                            freeTextAlignment = editor.freeTextAlignment,
                            freeTextFillColor = editor.freeTextFillColor,
                            freeTextBorderColor = editor.freeTextBorderColor,
                            freeTextBorderWidth = editor.freeTextBorderWidth,
                            freeTextOpacity = editor.freeTextOpacity,
                            onFreeTextColor = vm::setFreeTextColor,
                            onFreeTextFontSize = vm::setFreeTextFontSize,
                            onFreeTextFontFamily = vm::setFreeTextFontFamily,
                            onFreeTextAlignment = vm::setFreeTextAlignment,
                            onFreeTextFillColor = vm::setFreeTextFillColor,
                            onFreeTextBorderColor = vm::setFreeTextBorderColor,
                            onFreeTextBorderWidth = vm::setFreeTextBorderWidth,
                            onFreeTextOpacity = vm::setFreeTextOpacity,
                            onClose = { uiState.showStylePopover = false },
                            maxHeight = availablePopoverMaxHeight,
                        )
                    }

                    val showStylusOnlyPill = editor.mode == EditorMode.Annotate &&
                        editor.stylusOnlyMode &&
                        (
                            editor.annotateTool == AnnotateTool.Pen ||
                                editor.annotateTool == AnnotateTool.Highlighter ||
                                editor.annotateTool == AnnotateTool.Eraser
                        )
                    AnimatedVisibility(
                        visible = showStylusOnlyPill,
                        enter = MattarMotion.enter(
                            reducedMotion,
                            fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        ),
                        exit = MattarMotion.exit(
                            reducedMotion,
                            fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        ),
                    ) {
                        val stylusIndicatorCd = stringResource(R.string.viewer_stylus_only_indicator_cd)
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(CircleShape)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = stylusIndicatorCd,
                                    onClick = { uiState.showStylePopover = true },
                                )
                                .semantics { contentDescription = stylusIndicatorCd }
                                .testTag("viewer_stylus_only_indicator"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = scheme.secondaryContainer,
                                contentColor = scheme.onSecondaryContainer,
                                shadowElevation = 2.dp,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Draw,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.editor_stylus_only),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = uiState.showStylePopover && editor.mode == EditorMode.Sign,
                        enter = MattarMotion.enter(
                            reducedMotion,
                            expandVertically(
                                expandFrom = Alignment.Bottom,
                                animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                            ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        ),
                        exit = MattarMotion.exit(
                            reducedMotion,
                            shrinkVertically(
                                shrinkTowards = Alignment.Bottom,
                                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                            ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                        ),
                    ) {
                        SignStylePopover(
                            signTool = editor.signTool,
                            signDateFormat = editor.signDateFormat,
                            signMarkColor = editor.signMarkColor,
                            signMarkSize = editor.signMarkSize,
                            onSelectSignTool = { tool ->
                                actions.commitPendingFormMarkDraftIfPresent()
                                uiState.activePlacedSignature = null
                                vm.setSignTool(tool)
                            },
                            onSelectDateFormat = vm::setSignDateFormat,
                            onSelectMarkColor = vm::setSignMarkColor,
                            onSelectMarkSize = vm::setSignMarkSize,
                            onClose = { uiState.showStylePopover = false },
                            maxHeight = availablePopoverMaxHeight,
                        )
                    }

                    // Determine companion Style/Forms Orb state
                    val isAnnotateCustomizable = editor.mode == EditorMode.Annotate && editor.annotateTool in listOf(
                        AnnotateTool.Highlight,
                        AnnotateTool.Highlighter,
                        AnnotateTool.Pen,
                        AnnotateTool.Underline,
                        AnnotateTool.Strikeout,
                        AnnotateTool.Eraser,
                        AnnotateTool.Shape,
                        AnnotateTool.Rectangle,
                        AnnotateTool.Circle,
                        AnnotateTool.Arrow,
                        AnnotateTool.Line,
                        AnnotateTool.FreeText,
                    )
                    val isSignCustomizable = editor.mode == EditorMode.Sign && (
                        editor.signTool in listOf(SignTool.Check, SignTool.Cross, SignTool.Dot, SignTool.Circle, SignTool.Line, SignTool.Date)
                    )
                    val showFormsOrb = editor.mode == EditorMode.Sign && editor.formFields.isNotEmpty()

                    // Two floating surfaces: Floating Toolbar (with integrated style/forms trigger) + Companion Mode Selector
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            modifier = Modifier
                                .weight(1f, fill = false),
                            shape = CircleShape,
                            color = scheme.surfaceContainerHigh,
                            contentColor = scheme.onSurface,
                            tonalElevation = 0.dp,
                            shadowElevation = 6.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(FloatingToolbarPillPadding),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val toolbarFadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                                AnimatedContent(
                                    targetState = editor.mode,
                                    modifier = Modifier.weight(1f, fill = false),
                                    transitionSpec = {
                                        MattarMotion.fadeContentTransform(reducedMotion, toolbarFadeSpec)
                                    },
                                    label = "editor_floating_toolbar",
                                ) { activeMode ->
                                    if (activeMode == EditorMode.Annotate) {
                                        AnnotateToolStrip(
                                            activeTool = editor.annotateTool,
                                            hasCompanionTuneButton = isAnnotateCustomizable,
                                            highlighterColor = editor.highlighterColor,
                                            penColor = editor.penColor,
                                            underlineColor = editor.underlineColor,
                                            strikeoutColor = editor.strikeoutColor,
                                            shapeColor = editor.shapeColor,
                                            freeTextColor = editor.freeTextColor,
                                            onSelectTool = { tool, toggleStyleIfSame ->
                                                uiState.selectedInkId = null
                                                uiState.selectedShapeId = null
                                                uiState.selectedStampId = null
                                                uiState.selectedMarkupId = null
                                                uiState.selectedFreeTextId = null
                                                uiState.showAnnotationStylePopover = false
                                                val isSameGroup = when (tool) {
                                                    AnnotateTool.Highlight -> editor.annotateTool == AnnotateTool.Highlight || editor.annotateTool == AnnotateTool.Highlighter
                                                    AnnotateTool.Shape -> editor.annotateTool in listOf(
                                                        AnnotateTool.Shape,
                                                        AnnotateTool.Rectangle,
                                                        AnnotateTool.Circle,
                                                        AnnotateTool.Arrow,
                                                        AnnotateTool.Line,
                                                    )
                                                    else -> editor.annotateTool == tool
                                                }
                                                if (toggleStyleIfSame && isSameGroup) {
                                                    uiState.showStylePopover = !uiState.showStylePopover
                                                } else {
                                                    uiState.showStylePopover = false
                                                    vm.setAnnotateTool(tool)
                                                }
                                            },
                                        )
                                    } else {
                                        Row(
                                            modifier = Modifier
                                                .horizontalScroll(rememberScrollState()),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            when (activeMode) {
                                                EditorMode.Edit -> {
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.TouchApp,
                                                        contentDescription = stringResource(R.string.viewer_tool_select_cd),
                                                        selected = editor.editTool == EditTool.Select,
                                                        tag = "tool_edit_select",
                                                        onClick = { vm.setEditTool(EditTool.Select) },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.TextFields,
                                                        contentDescription = stringResource(R.string.viewer_tool_add_text_cd),
                                                        selected = editor.editTool == EditTool.Text,
                                                        tag = "tool_edit_text",
                                                        onClick = {
                                                            uiState.showStylePopover = false
                                                            uiState.selectedText = null
                                                            uiState.selectedImage = null
                                                            contentEditingCoordinator.selectImage(null)
                                                            uiState.imageCropMode = false
                                                            uiState.imageCropRectPt = null
                                                            contentEditingCoordinator.cancelEditing()
                                                            if (editor.editTool == EditTool.Text) {
                                                                commitNewTextDraftIfPresent()
                                                                vm.setEditTool(EditTool.Select)
                                                            } else {
                                                                vm.setEditTool(EditTool.Text)
                                                            }
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.Image,
                                                        contentDescription = stringResource(R.string.viewer_tool_add_image_cd),
                                                        selected = false,
                                                        tag = "tool_edit_image",
                                                        onClick = {
                                                            uiState.pendingAddImage = true
                                                            uiState.pendingReplace = null
                                                            uiState.pendingImportSignatureImage = false
                                                            actions.launchImagePicker()
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.Security,
                                                        contentDescription = stringResource(R.string.viewer_tool_redact_cd),
                                                        selected = editor.editTool == EditTool.Redact,
                                                        tag = "tool_edit_redact",
                                                        onClick = {
                                                            if (editor.editTool == EditTool.Redact) {
                                                                vm.setEditTool(EditTool.Select)
                                                            } else {
                                                                vm.setEditTool(EditTool.Redact)
                                                            }
                                                        },
                                                    )
                                                }

                                                EditorMode.Sign -> {
                                                    val isMarkActive = editor.signTool in listOf(
                                                        SignTool.Check,
                                                        SignTool.Cross,
                                                        SignTool.Dot,
                                                        SignTool.Circle,
                                                        SignTool.Line,
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.InkPen,
                                                        contentDescription = stringResource(R.string.viewer_signatures_item_signature_cd),
                                                        selected = uiState.activePlacedSignature != null ||
                                                            editor.signTool == SignTool.Signature ||
                                                            editor.signTool == SignTool.Initials,
                                                        tag = "tool_sign_signature",
                                                        onClick = {
                                                            actions.commitPendingFormMarkDraftIfPresent()
                                                            uiState.showStylePopover = false
                                                            vm.setSignTool(SignTool.Signature)
                                                            uiState.fillSignInitialIsInitials = false
                                                            uiState.isDrawingInitials = false
                                                            uiState.showFillSignPicker = true
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.TextFields,
                                                        contentDescription = stringResource(R.string.viewer_tool_fill_text_cd),
                                                        selected = uiState.activePlacedSignature == null && editor.signTool == SignTool.Text,
                                                        tag = "tool_sign_text",
                                                        onClick = {
                                                            actions.commitPendingFormMarkDraftIfPresent()
                                                            uiState.showStylePopover = false
                                                            uiState.activePlacedSignature = null
                                                            vm.setSignTool(SignTool.Text)
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.CheckBox,
                                                        contentDescription = stringResource(R.string.viewer_tool_form_marks_cd),
                                                        selected = uiState.activePlacedSignature == null && isMarkActive,
                                                        colorDotArgb = editor.signMarkColor,
                                                        tag = "tool_sign_marks",
                                                        onClick = {
                                                            actions.commitPendingFormMarkDraftIfPresent()
                                                            uiState.activePlacedSignature = null
                                                            if (isMarkActive) {
                                                                uiState.showStylePopover = !uiState.showStylePopover
                                                            } else {
                                                                uiState.showStylePopover = false
                                                                vm.setSignTool(SignTool.Check)
                                                            }
                                                        },
                                                    )
                                                    FloatingToolbarIconButton(
                                                        icon = MaterialSymbols.DateRange,
                                                        contentDescription = stringResource(R.string.viewer_tool_date_stamp_cd),
                                                        selected = uiState.activePlacedSignature == null && editor.signTool == SignTool.Date,
                                                        tag = "tool_sign_date",
                                                        onClick = {
                                                            actions.commitPendingFormMarkDraftIfPresent()
                                                            uiState.activePlacedSignature = null
                                                            if (editor.signTool == SignTool.Date) {
                                                                uiState.showStylePopover = !uiState.showStylePopover
                                                            } else {
                                                                uiState.showStylePopover = false
                                                                vm.setSignTool(SignTool.Date)
                                                            }
                                                        },
                                                    )
                                                }

                                                else -> Unit
                                            }
                                        }
                                    }
                                }

                                // Pinned integrated Style trigger inside the Floating Toolbar
                                AnimatedVisibility(
                                    visible = isAnnotateCustomizable || isSignCustomizable,
                                    enter = MattarMotion.enter(
                                        reducedMotion,
                                        expandHorizontally(
                                            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                        ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                    ),
                                    exit = MattarMotion.exit(
                                        reducedMotion,
                                        shrinkHorizontally(
                                            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                        ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                    ),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(start = 4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.dp)
                                                .height(22.dp)
                                                .background(scheme.outlineVariant.copy(alpha = 0.45f)),
                                        )
                                        CircularTonalToolbarButton(
                                            icon = MaterialSymbols.Tune,
                                            contentDescription = stringResource(R.string.viewer_tool_customize_style_cd),
                                            selected = uiState.showStylePopover,
                                            tag = "editor_style_orb",
                                            role = Role.Button,
                                            onClick = {
                                                uiState.showModePicker = false
                                                uiState.showAnnotationStylePopover = false
                                                uiState.showStylePopover = !uiState.showStylePopover
                                            },
                                        )
                                    }
                                }

                                // Pinned integrated AcroForm Fields trigger inside the Floating Toolbar (Sign mode)
                                AnimatedVisibility(
                                    visible = showFormsOrb,
                                    enter = MattarMotion.enter(
                                        reducedMotion,
                                        expandHorizontally(
                                            animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                        ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                    ),
                                    exit = MattarMotion.exit(
                                        reducedMotion,
                                        shrinkHorizontally(
                                            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                                        ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                                    ),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(start = 4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(1.dp)
                                                .height(22.dp)
                                                .background(scheme.outlineVariant.copy(alpha = 0.45f)),
                                        )
                                        CircularTonalToolbarButton(
                                            icon = MaterialSymbols.ListAlt,
                                            contentDescription = stringResource(R.string.viewer_tool_fill_form_fields_cd),
                                            selected = uiState.showFillAcroForm,
                                            tag = "editor_forms_orb",
                                            role = Role.Button,
                                            onClick = {
                                                uiState.showModePicker = false
                                                uiState.showFillAcroForm = true
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        // Single trailing companion button: Mode Selector (icon + ^)
                        EditorModeMenuButton(
                            currentMode = editor.mode,
                            expanded = uiState.showModePicker,
                            onToggle = {
                                uiState.showStylePopover = false
                                uiState.showModePicker = !uiState.showModePicker
                            },
                            onDismiss = { uiState.showModePicker = false },
                            onSelectMode = { selectedMode -> enterMode(selectedMode) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.ViewerBottomOverlayStack(
    mode: EditorMode,
    readChromeVisible: Boolean,
    isFormattingDocked: Boolean,
    jumpBackPage: Int?,
    onJumpBack: (Int) -> Unit,
    onDismissJumpBack: () -> Unit,
    readAloudState: ReadAloudUiState,
    onReadAloudPrevious: () -> Unit,
    onReadAloudTogglePlayPause: () -> Unit,
    onReadAloudNext: () -> Unit,
    onReadAloudCycleSpeed: () -> Unit,
    onReadAloudStop: () -> Unit,
    bottomChromeEnter: EnterTransition,
    bottomChromeExit: ExitTransition,
    primaryBottomContent: @Composable () -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val resolvedBottomEnter = MattarMotion.enter(reducedMotion, bottomChromeEnter)
    val resolvedBottomExit = MattarMotion.exit(reducedMotion, bottomChromeExit)

    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = if (mode == EditorMode.Read) 20.dp else 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AnimatedVisibility(
            visible = jumpBackPage != null && !isFormattingDocked && (mode != EditorMode.Read || readChromeVisible),
            enter = resolvedBottomEnter,
            exit = resolvedBottomExit,
            modifier = Modifier
                .align(Alignment.Start)
                .padding(start = 16.dp),
        ) {
            val targetJumpBack = jumpBackPage
            if (targetJumpBack != null) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shadowElevation = 4.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable { onJumpBack(targetJumpBack) }
                            .padding(start = 12.dp, end = 0.dp)
                            .testTag("viewer_jump_back_chip"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(MaterialSymbols.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(
                            text = stringResource(R.string.viewer_jump_back_to_page, targetJumpBack + 1),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        IconButton(
                            onClick = onDismissJumpBack,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("viewer_jump_back_dismiss"),
                        ) {
                            Icon(
                                MaterialSymbols.Close,
                                contentDescription = stringResource(R.string.common_dismiss_cd),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = readAloudState.isActive && mode == EditorMode.Read,
            enter = resolvedBottomEnter,
            exit = resolvedBottomExit,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            ReadAloudMiniPlayer(
                state = readAloudState,
                onPrevious = onReadAloudPrevious,
                onTogglePlayPause = onReadAloudTogglePlayPause,
                onNext = onReadAloudNext,
                onCycleSpeed = onReadAloudCycleSpeed,
                onStop = onReadAloudStop,
            )
        }

        primaryBottomContent()
    }
}
