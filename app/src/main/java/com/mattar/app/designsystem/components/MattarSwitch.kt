package com.mattar.app.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared switch with a check/close thumb glyph and Mattar color tokens.
 */
@Composable
fun MattarSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        thumbContent = {
            Icon(
                imageVector = if (checked) MaterialSymbols.Check else MaterialSymbols.Close,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
        },
        colors = SwitchDefaults.colors(
            checkedThumbColor = scheme.onPrimary,
            checkedTrackColor = scheme.primary,
            checkedIconColor = scheme.primary,
            uncheckedThumbColor = scheme.outline,
            uncheckedTrackColor = scheme.surfaceContainerHigh,
            uncheckedBorderColor = scheme.outline,
            uncheckedIconColor = scheme.surfaceContainerHigh,
        ),
    )
}

/**
 * Shared accessible toggle row primitive.
 *
 * Enforces a `48.dp` minimum touch height, row-level [Modifier.toggleable] with [Role.Switch],
 * and renders [MattarSwitch] with `onCheckedChange = null` so TalkBack announces a
 * single switch control across the entire row.
 */
@Composable
fun MattarSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    enabled: Boolean = true,
    titleStyle: TextStyle = MaterialTheme.typography.titleMedium,
    titleFontWeight: FontWeight = FontWeight.Medium,
    shape: Shape = MaterialTheme.shapes.medium,
    minHeight: Dp = 48.dp,
    contentPadding: PaddingValues = PaddingValues(vertical = 4.dp),
    leadingIcon: (@Composable () -> Unit)? = null,
    switchModifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val contentAlpha = if (enabled) 1f else 0.38f
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(shape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (leadingIcon != null) {
                Box(modifier = Modifier.alpha(contentAlpha)) {
                    leadingIcon()
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = titleStyle,
                    fontWeight = titleFontWeight,
                    color = scheme.onSurface.copy(alpha = contentAlpha),
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (enabled) {
                            subtitleColor
                        } else {
                            subtitleColor.copy(alpha = subtitleColor.alpha * contentAlpha)
                        },
                    )
                }
            }
        }
        MattarSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = switchModifier,
        )
    }
}
