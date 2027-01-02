package com.mattar.app.features.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.components.MaterialSymbols
import java.util.Locale

@Composable
internal fun ReadAloudMiniPlayer(
    state: ReadAloudUiState,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onCycleSpeed: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val speedFormatted = "${formatReadAloudSpeed(state.speechRate)}×"
    val speedCd = stringResource(R.string.viewer_read_aloud_speed_cd, speedFormatted)
    val loadingCd = stringResource(R.string.viewer_read_aloud_loading_cd)
    val transportEnabled = !state.isLoading

    Surface(
        modifier = modifier
            .testTag("read_aloud_mini_player")
            .semantics {
                isTraversalGroup = true
                traversalIndex = 2f
            },
        shape = CircleShape,
        color = scheme.surfaceContainerHigh,
        contentColor = scheme.onSurface,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(FloatingToolbarPillPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FloatingToolbarItemSpacing),
        ) {
            CircularTonalToolbarButton(
                icon = MaterialSymbols.SkipPrevious,
                contentDescription = stringResource(R.string.viewer_read_aloud_prev_cd),
                selected = false,
                enabled = transportEnabled,
                tag = "read_aloud_prev",
                onClick = onPrevious,
            )
            if (state.isLoading) {
                Box(
                    modifier = Modifier
                        .size(FloatingToolbarItemSize)
                        .testTag("read_aloud_play_pause")
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = loadingCd
                            disabled()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(20.dp)
                            .testTag("read_aloud_loading_indicator"),
                        strokeWidth = 2.dp,
                        color = scheme.primary,
                    )
                }
            } else {
                CircularTonalToolbarButton(
                    icon = if (state.isPlaying) MaterialSymbols.Pause else MaterialSymbols.PlayArrow,
                    contentDescription = stringResource(
                        if (state.isPlaying) R.string.viewer_read_aloud_pause_cd else R.string.viewer_read_aloud_play_cd,
                    ),
                    selected = state.isPlaying,
                    enabled = transportEnabled,
                    tag = "read_aloud_play_pause",
                    onClick = onTogglePlayPause,
                )
            }
            CircularTonalToolbarButton(
                icon = MaterialSymbols.SkipNext,
                contentDescription = stringResource(R.string.viewer_read_aloud_next_cd),
                selected = false,
                enabled = transportEnabled,
                tag = "read_aloud_next",
                onClick = onNext,
            )
            Box(
                modifier = Modifier
                    .testTag("read_aloud_speed")
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .clip(CircleShape)
                    .semantics(mergeDescendants = true) {
                        contentDescription = speedCd
                    }
                    .clickable(role = Role.Button, onClick = onCycleSpeed)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = speedFormatted,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.primary,
                    maxLines = 1,
                )
            }
            CircularTonalToolbarButton(
                icon = MaterialSymbols.Close,
                contentDescription = stringResource(R.string.viewer_read_aloud_stop_cd),
                selected = false,
                tag = "read_aloud_stop",
                onClick = onStop,
            )
        }
    }
}

internal fun formatReadAloudSpeed(rate: Float): String {
    val rounded = kotlin.math.round(rate * 100f) / 100f
    return when {
        kotlin.math.abs(rounded - rounded.toInt()) < 0.01f -> String.format(Locale.US, "%d", rounded.toInt())
        kotlin.math.abs(rounded * 10f - kotlin.math.round(rounded * 10f)) < 0.05f -> String.format(Locale.US, "%.1f", rounded)
        else -> String.format(Locale.US, "%.2f", rounded)
    }
}
