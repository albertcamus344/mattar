package com.mattar.app.features.viewer

import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarDropdownMenu
import com.mattar.app.features.viewer.viewport.PageOverlayHostScope
import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.AcroFormFieldKind
import com.mattar.app.model.PdfPageColorTheme
import com.mattar.app.model.formatFormDateMillis

/**
 * Returns AcroForm fields ordered deterministically in visual tab order:
 * page ascending, then top-to-bottom (`y`), then left-to-right (`x`).
 */
internal fun orderedAcroFormFields(fields: List<AcroFormFieldInfo>): List<AcroFormFieldInfo> =
    fields
        .filter { !it.isReadOnly && it.fieldKind != AcroFormFieldKind.BUTTON && it.fieldKind != AcroFormFieldKind.SIGNATURE }
        .sortedWith(compareBy({ it.pageIndex }, { it.y }, { it.x }))

/**
 * Resolves the target value when tapping a radio button widget, respecting
 * mutually exclusive radio groups via `exportValue` / `options`.
 */
internal fun isRadioOptionSelected(field: AcroFormFieldInfo): Boolean {
    val selected = field.value.trim()
    if (selected.isEmpty() || selected.equals("Off", ignoreCase = true)) return false
    val widgetExport = field.selectedExportValue?.trim()?.takeIf {
        it.isNotEmpty() && !it.equals("Off", ignoreCase = true)
    }
    return if (widgetExport != null) {
        selected.equals(widgetExport, ignoreCase = true)
    } else {
        true
    }
}

internal fun resolveRadioToggleValue(field: AcroFormFieldInfo): String {
    val exportOption = field.selectedExportValue?.trim()?.takeIf {
        it.isNotEmpty() && !it.equals("Off", ignoreCase = true)
    }
        ?: field.options.firstOrNull { it.isNotBlank() && !it.equals("Off", ignoreCase = true) }
        ?: field.partialName.takeIf { it.isNotBlank() }
        ?: "Yes"
    val currentlySelected = isRadioOptionSelected(field)
    return if (currentlySelected) "Off" else exportOption
}

/**
 * Computes whether a form field is small enough on screen that focusing it should trigger
 * smooth auto-zoom for comfortable inline editing.
 */
internal fun shouldAutoZoomForFormField(fieldHeightDp: Float, currentZoom: Float): Boolean =
    fieldHeightDp < 24f && currentZoom < 2.0f

/**
 * Computes an aspect-ratio-preserving PDF-point placement rectangle for a signature bitmap
 * inside an AcroForm signature field, falling back to a default signature box when the
 * field rectangle is degenerate.
 */
internal fun computeSignatureFieldPlacementRect(
    field: AcroFormFieldInfo,
    bitmapWidth: Int,
    bitmapHeight: Int,
): RectF {
    val safeBmpW = bitmapWidth.coerceAtLeast(1).toFloat()
    val safeBmpH = bitmapHeight.coerceAtLeast(1).toFloat()
    val aspect = (safeBmpW / safeBmpH).coerceIn(0.25f, 8f)

    if (field.width < 8f || field.height < 8f) {
        val fallbackW = 160f
        val fallbackH = (fallbackW / aspect).coerceIn(32f, 90f)
        val left = (field.x - fallbackW / 2f).coerceAtLeast(0f)
        val top = (field.y - fallbackH / 2f).coerceAtLeast(0f)
        return RectF(left, top, left + fallbackW, top + fallbackH)
    }

    val pad = minOf(field.width, field.height) * 0.06f
    val availW = (field.width - 2f * pad).coerceAtLeast(4f)
    val availH = (field.height - 2f * pad).coerceAtLeast(4f)
    val boxAspect = availW / availH
    val (drawW, drawH) = if (aspect >= boxAspect) {
        availW to (availW / aspect)
    } else {
        (availH * aspect) to availH
    }
    val left = field.x + (field.width - drawW) / 2f
    val top = field.y + (field.height - drawH) / 2f
    return RectF(left, top, left + drawW, top + drawH)
}

/**
 * Pure in-place AcroForm field overlay used in Read mode (and Sign mode).
 *
 * - Checkboxes and radio buttons toggle immediately on tap (respecting radio group mutual exclusion).
 * - Dropdown / choice lists open an anchored dropdown menu positioned directly at the field box.
 * - Text fields open a transparent inline `BasicTextField` aligned directly over the PDF field box.
 */
@Composable
fun InPlaceAcroFormFieldOverlay(
    field: AcroFormFieldInfo,
    hostScope: PageOverlayHostScope,
    pageColorTheme: PdfPageColorTheme,
    isActive: Boolean,
    draftTextProvider: () -> String,
    onDraftTextChange: (String) -> Unit,
    onActivateField: (AcroFormFieldInfo) -> Unit,
    onCommitValue: (AcroFormFieldInfo, String) -> Unit,
    onAdvanceNext: () -> Unit,
    onDismissActive: () -> Unit,
) {
    val x = hostScope.toScreenDp(field.x)
    val y = hostScope.toScreenDp(field.y)
    val width = hostScope.toScreenDp(field.width).coerceAtLeast(18.dp)
    val height = hostScope.toScreenDp(field.height).coerceAtLeast(18.dp)
    val isCheckbox = field.isCheckbox
    val isRadio = field.isRadio
    val isChoice = field.isChoice
    val isSignature = field.isSignature
    val isChecked = isAcroFormCheckboxChecked(field.value)
    val primaryColor = MaterialTheme.colorScheme.primary
    val checkboxDefaultLabel = stringResource(R.string.checkbox_default_label)
    val fieldLabel = field.partialName.ifBlank { if (isCheckbox) checkboxDefaultLabel else "Form field" }
    var dropdownExpanded by remember(field.fullyQualifiedName) { mutableStateOf(false) }

    val focusRequester = remember(field.fullyQualifiedName) { FocusRequester() }
    LaunchedEffect(isActive, isChoice, isCheckbox, isRadio, isSignature) {
        if (isActive && !isCheckbox && !isRadio && !isSignature) {
            if (isChoice) {
                dropdownExpanded = true
            } else {
                runCatching { focusRequester.requestFocus() }
            }
        } else {
            dropdownExpanded = false
        }
    }

    val baseFieldInk = com.mattar.app.designsystem.theme.LocalMattarExtendedColors.current.onDocumentPaper
    val fieldInkColor = remember(pageColorTheme, baseFieldInk) {
        transformColorForPageTheme(baseFieldInk, pageColorTheme)
    }
    val activeFieldBackdrop = remember(pageColorTheme) {
        transformColorForPageTheme(Color.White, pageColorTheme)
    }
    val isRadioSelected = isRadioOptionSelected(field)

    Box(
        modifier = Modifier
            .zIndex(if (isActive) 26f else 12f)
            .offset(x, y)
            .size(width, height)
            .testTag("acroform_field_${field.fullyQualifiedName}")
            .drawBehind {
                val radius = CornerRadius(2.dp.toPx())
                if (isActive && !isCheckbox && !isRadio && !isChoice && !isSignature) {
                    // Mask underlying rendered PDF text while inline BasicTextField is active.
                    drawRoundRect(
                        color = activeFieldBackdrop,
                        cornerRadius = radius,
                    )
                }
                val fillAlpha = when {
                    isActive -> 0.16f
                    else -> 0.10f
                }
                drawRoundRect(
                    color = primaryColor.copy(alpha = fillAlpha),
                    cornerRadius = radius,
                )
                drawRoundRect(
                    color = primaryColor.copy(alpha = if (isActive) 0.95f else 0.55f),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                    style = if (isActive) {
                        Stroke(width = 1.6.dp.toPx())
                    } else {
                        Stroke(
                            width = 1.0.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
                        )
                    },
                )
            }
            .then(
                when {
                    field.isReadOnly -> Modifier
                    isCheckbox -> {
                        Modifier
                            .toggleable(
                                value = isChecked,
                                role = Role.Checkbox,
                                onValueChange = {
                                    onCommitValue(field, if (isChecked) "Off" else "Yes")
                                },
                            )
                            .semantics { contentDescription = fieldLabel }
                    }
                    isRadio -> {
                        Modifier
                            .clickable(role = Role.RadioButton) {
                                onCommitValue(field, resolveRadioToggleValue(field))
                            }
                            .semantics { contentDescription = fieldLabel }
                    }
                    isChoice -> {
                        Modifier
                            .clickable(role = Role.DropdownList) {
                                onActivateField(field)
                                dropdownExpanded = true
                            }
                            .semantics { contentDescription = fieldLabel }
                    }
                    else -> {
                        Modifier
                            .clickable(role = Role.Button) {
                                onActivateField(field)
                            }
                            .semantics { contentDescription = fieldLabel }
                    }
                },
            )
            .padding(horizontal = 3.dp, vertical = 1.dp),
        contentAlignment = if (isCheckbox || isRadio) Alignment.Center else Alignment.CenterStart,
    ) {
        when {
            isCheckbox -> {
                if (isChecked) {
                    Icon(
                        imageVector = MaterialSymbols.Check,
                        contentDescription = stringResource(R.string.viewer_form_checked_cd),
                        tint = primaryColor,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            isRadio -> {
                Icon(
                    imageVector = if (isRadioSelected) {
                        MaterialSymbols.CheckCircle
                    } else {
                        MaterialSymbols.RadioButtonUnchecked
                    },
                    contentDescription = null,
                    tint = primaryColor,
                    modifier = Modifier.size(14.dp),
                )
            }
            isChoice -> {
                MattarDropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = {
                        dropdownExpanded = false
                        onDismissActive()
                    },
                ) {
                    val options = field.options.ifEmpty { listOfNotNull(field.value.takeIf { it.isNotBlank() }) }
                    options.forEach { option ->
                        val isSelected = option == field.value
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = option,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) primaryColor else MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            trailingIcon = if (isSelected) {
                                { Icon(MaterialSymbols.Check, contentDescription = null, tint = primaryColor) }
                            } else {
                                null
                            },
                            onClick = {
                                dropdownExpanded = false
                                onCommitValue(field, option)
                                onDismissActive()
                            },
                        )
                    }
                }
            }
            isSignature -> {
                Icon(
                    imageVector = MaterialSymbols.Draw,
                    contentDescription = null,
                    tint = primaryColor.copy(alpha = 0.75f),
                    modifier = Modifier.size(16.dp),
                )
            }
            isActive -> {
                InPlaceAcroFormInlineTextField(
                    field = field,
                    hostScope = hostScope,
                    fieldInkColor = fieldInkColor,
                    primaryColor = primaryColor,
                    focusRequester = focusRequester,
                    draftTextProvider = draftTextProvider,
                    onDraftTextChange = onDraftTextChange,
                    onCommitValue = onCommitValue,
                    onAdvanceNext = onAdvanceNext,
                    onDismissActive = onDismissActive,
                )
            }
        }
    }
}

@Composable
private fun InPlaceAcroFormInlineTextField(
    field: AcroFormFieldInfo,
    hostScope: PageOverlayHostScope,
    fieldInkColor: Color,
    primaryColor: Color,
    focusRequester: FocusRequester,
    draftTextProvider: () -> String,
    onDraftTextChange: (String) -> Unit,
    onCommitValue: (AcroFormFieldInfo, String) -> Unit,
    onAdvanceNext: () -> Unit,
    onDismissActive: () -> Unit,
) {
    val draftText = draftTextProvider()
    val targetFontSp = (field.height * hostScope.scaleFactor * 0.56f)
        .coerceIn(9f, 18f)
        .sp
    BasicTextField(
        value = draftText,
        onValueChange = onDraftTextChange,
        singleLine = !(field.height > 28f || field.value.contains("\n")),
        textStyle = TextStyle(
            color = fieldInkColor,
            fontSize = targetFontSp,
            lineHeight = (targetFontSp.value * 1.2f).sp,
        ),
        cursorBrush = SolidColor(primaryColor),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (field.fieldKind == AcroFormFieldKind.DATE) KeyboardType.Number else KeyboardType.Text,
            imeAction = if ((field.height > 28f || field.value.contains("\n"))) ImeAction.Default else ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(
            onNext = {
                onCommitValue(field, draftTextProvider())
                onAdvanceNext()
            },
            onDone = {
                onCommitValue(field, draftTextProvider())
                onDismissActive()
            },
        ),
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .background(Color.Transparent)
            .testTag("acroform_inline_input_${field.fullyQualifiedName}"),
    )
}

/**
 * Compact accessory bar docked directly above the soft keyboard while editing an AcroForm field
 * in place. Steps smoothly through fields in tab order (Previous / Next / Done).
 */
@Composable
fun FormFieldKeyboardAccessoryBar(
    fieldLabel: String,
    currentIndex: Int,
    totalFields: Int,
    canGoPrev: Boolean,
    canGoNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    isDateField: Boolean = false,
    dateFormatHint: String? = null,
    onDateSelected: ((String) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    var showDatePicker by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .testTag("form_field_accessory_bar"),
        color = scheme.surfaceContainerHigh,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                IconButton(
                    onClick = onPrev,
                    enabled = canGoPrev,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("form_accessory_prev"),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.ChevronLeft,
                        contentDescription = stringResource(R.string.viewer_form_previous_field_cd),
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onNext,
                    enabled = canGoNext,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("form_accessory_next"),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.ChevronRight,
                        contentDescription = stringResource(R.string.viewer_form_next_field_cd),
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (totalFields > 0) "${currentIndex + 1}/$totalFields · $fieldLabel" else fieldLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isDateField && onDateSelected != null) {
                    IconButton(
                        onClick = { showDatePicker = true },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("form_accessory_date_picker"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.DateRange,
                            contentDescription = stringResource(R.string.viewer_form_pick_date_cd),
                            tint = scheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            TextButton(
                onClick = onDone,
                shape = CircleShape,
                modifier = Modifier.testTag("form_accessory_done"),
            ) {
                Text(stringResource(R.string.common_done), fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (showDatePicker && onDateSelected != null) {
        val datePickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            onDateSelected(formatFormDateMillis(millis, dateFormatHint))
                        }
                        showDatePicker = false
                    },
                ) {
                    Text(stringResource(R.string.common_ok), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }
}
