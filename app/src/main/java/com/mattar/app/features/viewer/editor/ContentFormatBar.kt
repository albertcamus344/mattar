package com.mattar.app.features.viewer.editor

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.components.AccessibleColorSwatch
import com.mattar.app.designsystem.components.ConnectedButtonGroup
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarSheetHeader
import com.mattar.app.designsystem.components.MattarSheetPrimaryButton
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarEditorSwatches
import com.mattar.app.features.viewer.CircularTonalToolbarButton
import com.mattar.app.model.TextAlignment
import com.mattar.app.pdf.InlineStyleOp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@StringRes
internal fun TextAlignment.labelRes(): Int = when (this) {
    TextAlignment.Left -> R.string.editor_align_left
    TextAlignment.Center -> R.string.editor_align_center
    TextAlignment.Right -> R.string.editor_align_right
    TextAlignment.Justified -> R.string.editor_align_justify
}

internal fun TextAlignment.icon(): ImageVector = when (this) {
    TextAlignment.Left -> MaterialSymbols.FormatAlignLeft
    TextAlignment.Center -> MaterialSymbols.FormatAlignCenter
    TextAlignment.Right -> MaterialSymbols.FormatAlignRight
    TextAlignment.Justified -> MaterialSymbols.FormatAlignJustify
}

internal data class TextAlignmentControlItem(
    val alignment: TextAlignment,
    val icon: ImageVector,
    val label: String,
)

@Composable
internal fun textAlignmentControlItems(): List<TextAlignmentControlItem> =
    TextAlignment.entries.map { alignment ->
        TextAlignmentControlItem(
            alignment = alignment,
            icon = alignment.icon(),
            label = stringResource(alignment.labelRes()),
        )
    }

/**
 * Text formatting attributes for the contextual format bar and live editing.
 */
data class TextFormattingState(
    val fontSize: Float = 14f,
    val fontName: String = "Helvetica",
    val color: Int = 0x1A1A1E,
    val backgroundColor: Int = 0xFFFFFFFF.toInt(),
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val isStrikethrough: Boolean = false,
    val highlightColor: Int? = null,
    val alignment: TextAlignment = TextAlignment.Left,
    val letterSpacingPt: Float = 0f,
    val lineSpacingScale: Float = 1.25f,
    val hasMixedStyles: Boolean = false,
    val isBoldMixed: Boolean = false,
    val isItalicMixed: Boolean = false,
    val isUnderlineMixed: Boolean = false,
    val isStrikethroughMixed: Boolean = false,
    val inlineStyleOps: List<InlineStyleOp> = emptyList(),
)

private val colorSwatches = MattarEditorSwatches.textPalette.map { it.argb to it.label }

private val highlightFillSwatches: List<Pair<Int?, String>> = MattarEditorSwatches.textHighlightFillPalette

private val standardFonts = listOf(
    "Helvetica" to "Sans",
    "Times-Roman" to "Serif",
    "Courier" to "Mono",
    "Inter" to "Inter",
    "NotoSans" to "Noto Sans",
)

internal data class TextStylePreset(
    val label: String,
    val fontSizePt: Float,
    val isBold: Boolean,
)

internal val textStylePresets = listOf(
    TextStylePreset("Title", 22f, true),
    TextStylePreset("Heading 1", 18f, true),
    TextStylePreset("Heading 2", 15f, true),
    TextStylePreset("Normal text", 14f, false),
    TextStylePreset("Caption", 10f, false),
)

internal fun resolveDisplayFontName(fontName: String, fontLabel: String): String {
    val active = fontName.ifBlank { fontLabel }.ifBlank { "Inter" }
    return when {
        active.equals("Helvetica", ignoreCase = true) -> "Helvetica"
        active.equals("Times-Roman", ignoreCase = true) -> "Times"
        active.equals("Courier", ignoreCase = true) -> "Courier"
        active.equals("Inter", ignoreCase = true) -> "Inter"
        active.equals("NotoSans", ignoreCase = true) -> "Noto Sans"
        else -> active
    }
}

internal fun resolvePresetLabel(formatState: TextFormattingState): String = when {
    formatState.isBold && formatState.fontSize >= 20.5f -> "Title"
    formatState.isBold && formatState.fontSize >= 17f -> "Heading 1"
    formatState.isBold && formatState.fontSize >= 14.5f -> "Heading 2"
    !formatState.isBold && formatState.fontSize <= 10.5f -> "Caption"
    else -> "Normal text"
}

/**
 * Decluttered docked bottom formatting toolbar and expandable format sheet used for both
 * in-place editing of existing PDF text blocks and live on-canvas text creation.
 *
 * Shows a sleek single-row inline bar (format panel toggle on the right + `B I U S`) directly
 * above the keyboard while typing, and smoothly swaps with the keyboard to reveal font, size,
 * style preset, alignment, letter/line spacing, and text/highlight swatches.
 */
@Composable
fun ContentFormatBar(
    formatState: TextFormattingState,
    onFormatChange: (TextFormattingState) -> Unit,
    modifier: Modifier = Modifier,
    fontLabel: String = "Helvetica",
    onRequestKeyboard: (() -> Unit)? = null,
    onFormatPanelExpandedChange: ((Boolean) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val keyboardController = LocalSoftwareKeyboardController.current

    var showFormatPanel by remember { mutableStateOf(false) }
    var awaitingKeyboardHide by remember { mutableStateOf(false) }
    var showColorPicker by remember { mutableStateOf(false) }

    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)

    LaunchedEffect(awaitingKeyboardHide, imeBottomPx, navBottomPx) {
        if (!awaitingKeyboardHide) return@LaunchedEffect
        if (imeBottomPx <= navBottomPx + 8) {
            awaitingKeyboardHide = false
        } else {
            delay(450)
            awaitingKeyboardHide = false
        }
    }
    LaunchedEffect(imeBottomPx, navBottomPx, awaitingKeyboardHide) {
        if (!awaitingKeyboardHide && showFormatPanel && imeBottomPx > navBottomPx + 40) {
            showFormatPanel = false
        }
    }
    LaunchedEffect(showFormatPanel) {
        onFormatPanelExpandedChange?.invoke(showFormatPanel)
    }

    val reducedMotion = LocalReducedMotion.current
    val imeHandOffAnim = remember { Animatable(0f) }
    LaunchedEffect(showFormatPanel, reducedMotion) {
        if (showFormatPanel && !reducedMotion) {
            val currentGapPx = (imeBottomPx - navBottomPx).coerceAtLeast(0).toFloat()
            if (currentGapPx > 0f) {
                imeHandOffAnim.snapTo(currentGapPx)
                imeHandOffAnim.animateTo(0f, animationSpec = tween(durationMillis = 180))
            } else {
                imeHandOffAnim.snapTo(0f)
            }
        } else {
            imeHandOffAnim.snapTo(0f)
        }
    }
    val containerShape = MaterialTheme.shapes.large.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp))
    val imeModifier = if (showFormatPanel) {
        val gapDp = with(density) { imeHandOffAnim.value.toDp() }
        if (gapDp > 0.dp) Modifier.padding(bottom = gapDp) else Modifier
    } else {
        Modifier.imePadding()
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(imeModifier)
            .semantics {
                isTraversalGroup = true
                traversalIndex = 3f
            },
        shape = containerShape,
        color = scheme.surfaceContainerHigh,
        border = BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.28f)),
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.navigationBars
                        .exclude(WindowInsets.ime)
                        .only(WindowInsetsSides.Bottom),
                ),
        ) {
            // Compact Header Row: B I U S on the left + Format tuner / keyboard toggle on the right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    StyleToggleButton(
                        active = formatState.isBold,
                        onClick = {
                            val nextBold = if (formatState.isBoldMixed) true else !formatState.isBold
                            onFormatChange(
                                formatState.copy(
                                    isBold = nextBold,
                                    isBoldMixed = false,
                                ),
                            )
                        },
                        kind = StyleButtonKind.Toggle,
                        mixed = formatState.isBoldMixed,
                    ) {
                        Icon(MaterialSymbols.FormatBold, contentDescription = stringResource(R.string.viewer_format_bold_cd), modifier = Modifier.size(20.dp))
                    }
                    StyleToggleButton(
                        active = formatState.isItalic,
                        onClick = {
                            val nextItalic = if (formatState.isItalicMixed) true else !formatState.isItalic
                            onFormatChange(
                                formatState.copy(
                                    isItalic = nextItalic,
                                    isItalicMixed = false,
                                ),
                            )
                        },
                        kind = StyleButtonKind.Toggle,
                        mixed = formatState.isItalicMixed,
                    ) {
                        Icon(MaterialSymbols.FormatItalic, contentDescription = stringResource(R.string.viewer_format_italic_cd), modifier = Modifier.size(20.dp))
                    }
                    StyleToggleButton(
                        active = formatState.isUnderline,
                        onClick = {
                            val nextUnderline = if (formatState.isUnderlineMixed) true else !formatState.isUnderline
                            onFormatChange(
                                formatState.copy(
                                    isUnderline = nextUnderline,
                                    isUnderlineMixed = false,
                                ),
                            )
                        },
                        kind = StyleButtonKind.Toggle,
                        mixed = formatState.isUnderlineMixed,
                    ) {
                        Icon(MaterialSymbols.FormatUnderlined, contentDescription = stringResource(R.string.viewer_format_underline_cd), modifier = Modifier.size(20.dp))
                    }
                    StyleToggleButton(
                        active = formatState.isStrikethrough,
                        onClick = {
                            val nextStrike = if (formatState.isStrikethroughMixed) true else !formatState.isStrikethrough
                            onFormatChange(
                                formatState.copy(
                                    isStrikethrough = nextStrike,
                                    isStrikethroughMixed = false,
                                ),
                            )
                        },
                        kind = StyleButtonKind.Toggle,
                        mixed = formatState.isStrikethroughMixed,
                    ) {
                        Icon(MaterialSymbols.FormatStrikethrough, contentDescription = stringResource(R.string.viewer_format_strikethrough_cd), modifier = Modifier.size(20.dp))
                    }
                }
                CircularTonalToolbarButton(
                    icon = if (showFormatPanel) MaterialSymbols.Keyboard else MaterialSymbols.TextFormatTune,
                    contentDescription = stringResource(if (showFormatPanel) R.string.viewer_format_show_keyboard_cd else R.string.viewer_format_options_cd),
                    selected = showFormatPanel,
                    tag = "format_bar_more",
                    role = Role.Button,
                    iconSize = 20.dp,
                    innerCircleSize = 40.dp,
                    onClick = {
                        if (showFormatPanel) {
                            awaitingKeyboardHide = false
                            showFormatPanel = false
                            onRequestKeyboard?.invoke()
                            keyboardController?.show()
                        } else {
                            awaitingKeyboardHide = true
                            showFormatPanel = true
                            keyboardController?.hide()
                        }
                    },
                )
            }

            AnimatedVisibility(
                visible = showFormatPanel,
                enter = expandVertically(
                    expandFrom = Alignment.Bottom,
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                ) + fadeIn(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = shrinkVertically(
                    shrinkTowards = Alignment.Bottom,
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                ) + fadeOut(animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = scheme.outlineVariant.copy(alpha = 0.28f),
                    )
                    FormatExpandedPanel(
                        formatState = formatState,
                        fontLabel = fontLabel,
                        onFormatChange = onFormatChange,
                        onOpenCustomColor = { showColorPicker = true },
                    )
                }
            }
        }
    }

    if (showColorPicker) {
        CustomTextColorSheet(
            initialColor = formatState.color,
            onDismiss = { showColorPicker = false },
            onApply = { newArgb ->
                onFormatChange(formatState.copy(color = newArgb))
                showColorPicker = false
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomTextColorSheet(
    initialColor: Int,
    onDismiss: () -> Unit,
    onApply: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val currentArgb = initialColor or (0xFF shl 24)
    var red by remember(currentArgb) { mutableFloatStateOf(((currentArgb ushr 16) and 0xFF) / 255f) }
    var green by remember(currentArgb) { mutableFloatStateOf(((currentArgb ushr 8) and 0xFF) / 255f) }
    var blue by remember(currentArgb) { mutableFloatStateOf((currentArgb and 0xFF) / 255f) }
    val previewColor = Color(red, green, blue)
    val sheetTitle = stringResource(R.string.editor_custom_text_color_title)

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = sheetTitle,
        scrollable = true,
    ) {
        MattarSheetHeader(
            title = sheetTitle,
            onDismiss = onDismiss,
        )
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(previewColor)
                    .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.medium),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Ink" to MattarEditorSwatches.Ink, "White" to MattarEditorSwatches.White).forEach { (name, preset) ->
                    TextButton(
                        onClick = {
                            red = ((preset ushr 16) and 0xFF) / 255f
                            green = ((preset ushr 8) and 0xFF) / 255f
                            blue = (preset and 0xFF) / 255f
                        },
                    ) {
                        Text(name, color = scheme.primary)
                    }
                }
            }
            Text(stringResource(R.string.editor_color_red_value, (red * 255).roundToInt()), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Slider(value = red, onValueChange = { red = it })
            Text(stringResource(R.string.editor_color_green_value, (green * 255).roundToInt()), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Slider(value = green, onValueChange = { green = it })
            Text(stringResource(R.string.editor_color_blue_value, (blue * 255).roundToInt()), color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Slider(value = blue, onValueChange = { blue = it })
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MattarSheetSecondaryButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
            MattarSheetPrimaryButton(
                onClick = {
                    val r = (red * 255).roundToInt().coerceIn(0, 255)
                    val g = (green * 255).roundToInt().coerceIn(0, 255)
                    val b = (blue * 255).roundToInt().coerceIn(0, 255)
                    val newArgb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    onApply(newArgb)
                },
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.common_apply), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun FormatExpandedPanel(
    formatState: TextFormattingState,
    fontLabel: String,
    onFormatChange: (TextFormattingState) -> Unit,
    onOpenCustomColor: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val maxPanelHeight = with(LocalDensity.current) {
        if (windowHeightPx > 0) {
            (windowHeightPx.toDp() * 0.4f).coerceIn(120.dp, 360.dp)
        } else {
            280.dp
        }
    }
    var fontMenuExpanded by remember { mutableStateOf(false) }
    var presetMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxPanelHeight)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 14.dp)
            .testTag("format_expanded_panel"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Row 1: Font family dropdown pill (left) + Font size stepper pill (right)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                val activeFontDisplay = resolveDisplayFontName(formatState.fontName, fontLabel)
                val fontFamilyCd = stringResource(R.string.viewer_format_font_family_cd, activeFontDisplay)
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .background(scheme.surfaceContainerHighest)
                        .clickable(role = Role.DropdownList) { fontMenuExpanded = true }
                        .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
                        .semantics { contentDescription = fontFamilyCd },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.FontDownload,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp),
                    )
                    Text(
                        text = activeFontDisplay,
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = MaterialSymbols.KeyboardArrowDown,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                MattarDropdownMenu(
                    expanded = fontMenuExpanded,
                    onDismissRequest = { fontMenuExpanded = false },
                ) {
                    standardFonts.forEach { (fontId, shortLabel) ->
                        val isCurrent = formatState.fontName.equals(fontId, ignoreCase = true) ||
                            (formatState.fontName.isBlank() && fontLabel.equals(fontId, ignoreCase = true))
                        val menuLabel = shortLabel
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = menuLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isCurrent) scheme.primary else scheme.onSurface,
                                )
                            },
                            trailingIcon = if (isCurrent) {
                                {
                                    Icon(
                                        imageVector = MaterialSymbols.Check,
                                        contentDescription = null,
                                        tint = scheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                fontMenuExpanded = false
                                onFormatChange(formatState.copy(fontName = fontId, hasMixedStyles = false))
                            },
                        )
                    }
                }
            }

            CompactStepperPill(
                valueText = "${formatState.fontSize.roundToInt()} pt",
                contentDescription = stringResource(R.string.viewer_format_font_size_cd),
                onDecrease = {
                    onFormatChange(formatState.copy(fontSize = (formatState.fontSize - 1f).coerceAtLeast(6f)))
                },
                onIncrease = {
                    onFormatChange(formatState.copy(fontSize = (formatState.fontSize + 1f).coerceAtMost(120f)))
                },
            )
        }

        // Row 2: Text style preset dropdown pill on the left + Alignment segmented pill on the right
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                val activePresetLabel = resolvePresetLabel(formatState)
                val textStyleCd = stringResource(R.string.viewer_format_text_style_cd, activePresetLabel)
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .background(scheme.surfaceContainerHighest)
                        .clickable(role = Role.DropdownList) { presetMenuExpanded = true }
                        .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
                        .semantics { contentDescription = textStyleCd },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = activePresetLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurface,
                        maxLines = 1,
                    )
                    Icon(
                        imageVector = MaterialSymbols.KeyboardArrowDown,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                MattarDropdownMenu(
                    expanded = presetMenuExpanded,
                    onDismissRequest = { presetMenuExpanded = false },
                ) {
                    textStylePresets.forEach { preset ->
                        val isCurrent = activePresetLabel == preset.label
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = preset.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isCurrent) scheme.primary else scheme.onSurface,
                                )
                            },
                            trailingIcon = {
                                Text(
                                    text = stringResource(R.string.common_points_unit, preset.fontSizePt.roundToInt()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            },
                            onClick = {
                                presetMenuExpanded = false
                                onFormatChange(
                                    formatState.copy(
                                        fontSize = preset.fontSizePt,
                                        isBold = preset.isBold,
                                    ),
                                )
                            },
                        )
                    }
                }
            }

            val alignmentItems = textAlignmentControlItems()
            ConnectedButtonGroup(
                items = alignmentItems,
                selectedIndex = alignmentItems.indexOfFirst { it.alignment == formatState.alignment }.coerceAtLeast(0),
                onSelect = { idx ->
                    onFormatChange(formatState.copy(alignment = alignmentItems[idx].alignment))
                },
                equalWeight = false,
                itemLabel = { _, item -> item.label },
            ) { _, item, _ ->
                Icon(
                    imageVector = item.icon,
                    contentDescription = item.label,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // Row 3: Compact Letter spacing (left) & Line spacing (right) side by side
        val currentLocale = LocalLocale.current.platformLocale
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LabeledSpacingStepper(
                label = stringResource(R.string.viewer_format_spacing_letter),
                contentDescription = stringResource(R.string.viewer_format_letter_spacing_cd),
                valueText = String.format(currentLocale, "%+.1f", formatState.letterSpacingPt),
                onDecrease = {
                    val next = (formatState.letterSpacingPt - 0.5f).coerceAtLeast(-1f)
                    onFormatChange(formatState.copy(letterSpacingPt = next))
                },
                onIncrease = {
                    val next = (formatState.letterSpacingPt + 0.5f).coerceAtMost(4f)
                    onFormatChange(formatState.copy(letterSpacingPt = next))
                },
                modifier = Modifier.weight(1f),
            )
            LabeledSpacingStepper(
                label = stringResource(R.string.viewer_format_spacing_line),
                contentDescription = stringResource(R.string.viewer_format_line_spacing_cd),
                valueText = String.format(currentLocale, "%.2f×", formatState.lineSpacingScale),
                onDecrease = {
                    val next = (formatState.lineSpacingScale - 0.15f).coerceAtLeast(0.95f)
                    onFormatChange(formatState.copy(lineSpacingScale = next))
                },
                onIncrease = {
                    val next = (formatState.lineSpacingScale + 0.15f).coerceAtMost(2.5f)
                    onFormatChange(formatState.copy(lineSpacingScale = next))
                },
                modifier = Modifier.weight(1f),
            )
        }

        // Row 4: Text Color Swatches
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.form_field_kind_text),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.widthIn(min = 76.dp),
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            ) {
                val activeColorArgb = formatState.color or (0xFF shl 24)
                val matchesPreset = colorSwatches.any { (c, _) -> (c or (0xFF shl 24)) == activeColorArgb }
                colorSwatches.forEach { (colorVal, label) ->
                    val isSelectedColor = activeColorArgb == (colorVal or (0xFF shl 24))
                    AccessibleColorSwatch(
                        color = Color(colorVal or (0xFF shl 24)),
                        selected = isSelectedColor,
                        contentDescription = stringResource(R.string.viewer_format_text_color_cd, label),
                        onClick = { onFormatChange(formatState.copy(color = colorVal)) },
                        visualSize = 32.dp,
                    )
                }
                val customColorPickerCd = stringResource(R.string.viewer_format_custom_color_picker_cd)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onOpenCustomColor)
                        .semantics { contentDescription = customColorPickerCd },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .then(
                                if (!matchesPreset) {
                                    Modifier.border(2.dp, scheme.primary, CircleShape)
                                } else {
                                    Modifier
                                },
                            )
                            .padding(3.dp)
                            .clip(CircleShape)
                            .background(scheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Palette,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        // Row 5: Highlight Swatches
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.editor_highlight),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.widthIn(min = 76.dp),
            )
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            ) {
                highlightFillSwatches.forEach { (bgArgb, label) ->
                    val isSelectedBg = formatState.highlightColor == bgArgb
                    val highlightCd = stringResource(R.string.viewer_format_background_highlight_cd, label)
                    if (bgArgb == null) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .selectable(
                                    selected = isSelectedBg,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onFormatChange(formatState.copy(highlightColor = null))
                                    },
                                )
                                .semantics { contentDescription = highlightCd },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .then(
                                        if (isSelectedBg) {
                                            Modifier.border(2.dp, scheme.primary, CircleShape)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(3.dp)
                                    .clip(CircleShape)
                                    .background(scheme.surfaceContainerHighest),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Close,
                                    contentDescription = null,
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    } else {
                        AccessibleColorSwatch(
                            color = Color(bgArgb),
                            selected = isSelectedBg,
                            contentDescription = highlightCd,
                            onClick = { onFormatChange(formatState.copy(highlightColor = bgArgb)) },
                            visualSize = 32.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactStepperPill(
    valueText: String,
    contentDescription: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val valueCd = stringResource(R.string.viewer_format_stepper_value_cd, contentDescription, valueText)
    val decreaseCd = stringResource(R.string.viewer_format_stepper_decrease_cd, contentDescription)
    val increaseCd = stringResource(R.string.viewer_format_stepper_increase_cd, contentDescription)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(scheme.surfaceContainerHighest)
            .padding(horizontal = 4.dp)
            .semantics { this.contentDescription = valueCd },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onDecrease)
                .semantics { this.contentDescription = decreaseCd },
            contentAlignment = Alignment.Center,
        ) {
            Icon(MaterialSymbols.Remove, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = scheme.onSurface,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onIncrease)
                .semantics { this.contentDescription = increaseCd },
            contentAlignment = Alignment.Center,
        ) {
            Icon(MaterialSymbols.Add, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun LabeledSpacingStepper(
    label: String,
    contentDescription: String,
    valueText: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val valueCd = stringResource(R.string.viewer_format_stepper_value_cd, contentDescription, valueText)
    val decreaseCd = stringResource(R.string.viewer_format_stepper_decrease_cd, contentDescription)
    val increaseCd = stringResource(R.string.viewer_format_stepper_increase_cd, contentDescription)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(scheme.surfaceContainerHighest)
            .semantics { this.contentDescription = valueCd },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onDecrease)
                .semantics { this.contentDescription = decreaseCd },
            contentAlignment = Alignment.Center,
        ) {
            Icon(MaterialSymbols.Remove, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onIncrease)
                .semantics { this.contentDescription = increaseCd },
            contentAlignment = Alignment.Center,
        ) {
            Icon(MaterialSymbols.Add, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
    }
}

/** How a [StyleToggleButton] is announced by screen readers. */
internal enum class StyleButtonKind {
    Action,
    Toggle,
    Choice,
}

@Composable
internal fun StyleToggleButton(
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: StyleButtonKind = StyleButtonKind.Action,
    mixed: Boolean = false,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = when (kind) {
        StyleButtonKind.Action -> Modifier.clickable(role = Role.Button, onClick = onClick)
        StyleButtonKind.Toggle -> Modifier.toggleable(
            value = active,
            role = Role.Switch,
            onValueChange = { onClick() },
        )
        StyleButtonKind.Choice -> Modifier.selectable(
            selected = active,
            role = Role.RadioButton,
            onClick = onClick,
        )
    }
    val toggleStateDesc = if (kind == StyleButtonKind.Toggle) {
        stringResource(
            when {
                mixed -> R.string.viewer_format_state_mixed
                active -> R.string.viewer_format_state_on
                else -> R.string.viewer_format_state_off
            },
        )
    } else {
        null
    }
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .then(interaction)
            .semantics {
                if (toggleStateDesc != null) {
                    stateDescription = toggleStateDesc
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (active) scheme.primaryContainer else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            val contentColor = if (active) scheme.onPrimaryContainer else scheme.onSurfaceVariant
            CompositionLocalProvider(
                LocalContentColor provides contentColor,
            ) {
                content()
            }
        }
    }
}
