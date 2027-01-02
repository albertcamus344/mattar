package com.mattar.app.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.model.DocumentSortField

@Composable
fun DocumentSortViewBar(
    sortField: DocumentSortField,
    sortAscending: Boolean,
    isGridView: Boolean,
    onSortOrderChange: (DocumentSortField, Boolean) -> Unit,
    onToggleGridView: (Boolean) -> Unit,
    listButtonTestTag: String,
    gridButtonTestTag: String,
    modifier: Modifier = Modifier,
    arrowRotationLabel: String = "sort_arrow_rotation",
    showViewToggle: Boolean = true,
) {
    var sortMenuOpen by remember { mutableStateOf(false) }
    val sortOrderLabel = stringResource(
        if (sortAscending) sortField.ascendingLabelRes else sortField.descendingLabelRes,
    )
    val sortClickLabel = stringResource(R.string.sort_options_click_label)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val reducedMotion = LocalReducedMotion.current
        val arrowRotation by animateFloatAsState(
            targetValue = if (sortAscending) 180f else 0f,
            animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
            label = arrowRotationLabel,
        )
        Box(modifier = Modifier.weight(1f, fill = false)) {
            Row(
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .semantics(mergeDescendants = true) {
                        stateDescription = sortOrderLabel
                    }
                    .clickable(
                        role = Role.Button,
                        onClickLabel = sortClickLabel,
                        onClick = { sortMenuOpen = true },
                    )
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(sortField.labelRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.ArrowDownward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier
                            .size(16.dp)
                            .graphicsLayer { rotationZ = arrowRotation },
                    )
                }
            }

            MattarDropdownMenu(
                expanded = sortMenuOpen,
                onDismissRequest = { sortMenuOpen = false },
                modifier = Modifier.widthIn(min = 220.dp),
            ) {
                Text(
                    text = stringResource(R.string.components_sort_by),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
                Column(modifier = Modifier.selectableGroup()) {
                    DocumentSortField.entries.forEach { field ->
                        MattarSelectableMenuItem(
                            text = stringResource(field.labelRes),
                            selected = sortField == field,
                            onClick = {
                                onSortOrderChange(field, field.defaultAscending)
                                sortMenuOpen = false
                            },
                        )
                    }
                }
                MattarMenuDivider()
                val orderOptions = if (sortField.defaultAscending) {
                    listOf(true to sortField.ascendingLabelRes, false to sortField.descendingLabelRes)
                } else {
                    listOf(false to sortField.descendingLabelRes, true to sortField.ascendingLabelRes)
                }
                Column(modifier = Modifier.selectableGroup()) {
                    orderOptions.forEach { (isAsc, labelRes) ->
                        MattarSelectableMenuItem(
                            text = stringResource(labelRes),
                            selected = sortAscending == isAsc,
                            onClick = {
                                onSortOrderChange(sortField, isAsc)
                                sortMenuOpen = false
                            },
                        )
                    }
                }
            }
        }

        if (showViewToggle) {
            ViewModeButtonGroup(
                isGridView = isGridView,
                onToggleGridView = onToggleGridView,
                listButtonTestTag = listButtonTestTag,
                gridButtonTestTag = gridButtonTestTag,
            )
        }
    }
}
