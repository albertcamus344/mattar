package com.mattar.app.designsystem.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.groupSurface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Wavy Progress Bar delegating to native [LinearWavyProgressIndicator].
 * Supports both determinate [progress] in `0f..1f` and indeterminate animated wave motion.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MattarProgressBar(
    modifier: Modifier = Modifier,
    progress: Float? = null,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
) {
    val reducedMotion = LocalReducedMotion.current
    val barModifier = modifier
        .fillMaxWidth()
        .semantics {
            contentDescription = if (progress != null) {
                "Progress ${(progress * 100).toInt()} percent"
            } else {
                "Operation in progress"
            }
        }
    if (reducedMotion) {
        Canvas(
            modifier = barModifier.height(6.dp),
        ) {
            val strokePx = size.height
            val y = size.height / 2f
            val capInset = strokePx / 2f
            val trackStart = capInset
            val trackEnd = (size.width - capInset).coerceAtLeast(trackStart)
            drawLine(
                color = trackColor,
                start = Offset(trackStart, y),
                end = Offset(trackEnd, y),
                strokeWidth = strokePx,
                cap = StrokeCap.Round,
            )
            val usableWidth = (trackEnd - trackStart).coerceAtLeast(0f)
            if (progress != null) {
                val clamped = progress.coerceIn(0f, 1f)
                if (clamped > 0f) {
                    drawLine(
                        color = activeColor,
                        start = Offset(trackStart, y),
                        end = Offset(trackStart + usableWidth * clamped, y),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                }
            } else {
                // Static centered indeterminate segment when reduced motion is active
                val segStart = trackStart + usableWidth * 0.30f
                val segEnd = trackStart + usableWidth * 0.70f
                drawLine(
                    color = activeColor,
                    start = Offset(segStart, y),
                    end = Offset(segEnd, y),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round,
                )
            }
        }
        return
    }
    if (progress != null) {
        val clamped = progress.coerceIn(0f, 1f)
        LinearWavyProgressIndicator(
            progress = { clamped },
            modifier = barModifier,
            color = activeColor,
            trackColor = trackColor,
        )
    } else {
        LinearWavyProgressIndicator(
            modifier = barModifier,
            color = activeColor,
            trackColor = trackColor,
        )
    }
}

/**
 * Static 6-lobed geometric badge rendered when reduced motion is active,
 * allocating zero infinite transitions.
 */
@Composable
private fun StaticLoaderBadge(
    size: Dp,
    primaryColor: Color,
    containerColor: Color,
    modifier: Modifier = Modifier,
    contentDescription: String = "Loading",
) {
    Canvas(
        modifier = modifier
            .size(size)
            .semantics { this.contentDescription = contentDescription },
    ) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val outerRadius = this.size.minDimension / 2f
        if (containerColor != Color.Transparent) {
            drawCircle(
                color = containerColor,
                radius = outerRadius,
                center = Offset(cx, cy),
            )
        }
        val baseRadius = outerRadius * (if (containerColor != Color.Transparent) 0.56f else 0.76f)
        val lobeAmplitude = baseRadius * 0.16f
        val lobes = 6
        val steps = 72
        val path = Path()
        for (i in 0..steps) {
            val theta = (2.0 * PI * i) / steps
            val r = baseRadius + lobeAmplitude * cos(lobes * theta).toFloat()
            val x = cx + r * cos(theta).toFloat()
            val y = cy + r * sin(theta).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(path = path, color = primaryColor)
    }
}

/**
 * Shape-Morphing Loading Indicator delegating to native [ContainedLoadingIndicator],
 * with a static 6-lobed geometric badge fallback when [LocalReducedMotion] is active.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MorphingLoader(
    modifier: Modifier = Modifier,
    size: Dp = 92.dp,
    primaryColor: Color = MaterialTheme.colorScheme.primary,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentDescription: String = "Loading",
) {
    if (LocalReducedMotion.current) {
        StaticLoaderBadge(
            size = size,
            primaryColor = primaryColor,
            containerColor = containerColor,
            modifier = modifier,
            contentDescription = contentDescription,
        )
        return
    }
    ContainedLoadingIndicator(
        modifier = modifier
            .size(size)
            .semantics { this.contentDescription = contentDescription },
        containerColor = containerColor,
        indicatorColor = primaryColor,
    )
}

/**
 * Compact inline Shape-Morphing Loader for thumbnails, pages, and cards,
 * delegating to native [LoadingIndicator] with a static fallback when [LocalReducedMotion] is active.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MiniLoader(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    primaryColor: Color = MaterialTheme.colorScheme.primary,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentDescription: String = "Loading",
) {
    if (LocalReducedMotion.current) {
        StaticLoaderBadge(
            size = size,
            primaryColor = primaryColor,
            containerColor = containerColor,
            modifier = modifier,
            contentDescription = contentDescription,
        )
        return
    }
    if (containerColor == Color.Transparent) {
        LoadingIndicator(
            modifier = modifier
                .size(size)
                .semantics { this.contentDescription = contentDescription },
            color = primaryColor,
        )
    } else {
        ContainedLoadingIndicator(
            modifier = modifier
                .size(size)
                .semantics { this.contentDescription = contentDescription },
            containerColor = containerColor,
            indicatorColor = primaryColor,
        )
    }
}

/**
 * Delays showing a loading indicator by [delayMillis] (default 200ms) so fast actions
 * completing under 200ms never flash a spinner or progress overlay.
 */
@Composable
fun DelayedIndicator(
    delayMillis: Long = 200L,
    content: @Composable () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(delayMillis)
        visible = true
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = motion.fastEffectsSpec()),
        exit = fadeOut(animationSpec = motion.fastEffectsSpec()),
    ) {
        content()
    }
}

/**
 * Loading Screen & Overlay with Morphing Geometric Shape Indicator.
 * Automatically suppresses display for fast actions that finish under 200ms.
 */
@Composable
fun LoadingOverlay(
    modifier: Modifier = Modifier,
    status: String = "Opening document…",
    subtitle: String = "Preparing PDF pages and text layers",
    progress: Float? = null,
    delayMillis: Long = 200L,
) {
    val motion = MaterialTheme.motionScheme
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(delayMillis)
        visible = true
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = motion.fastEffectsSpec()),
        exit = fadeOut(animationSpec = motion.fastEffectsSpec()),
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.88f))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    }
                }
                .semantics(mergeDescendants = true) {
                    isTraversalGroup = true
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = "$status. $subtitle"
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 36.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MorphingLoader(
                    size = 104.dp,
                    primaryColor = MaterialTheme.colorScheme.primary,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                )
                Spacer(Modifier.height(22.dp))
                Text(
                    text = status,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (progress != null) {
                    Spacer(Modifier.height(20.dp))
                    MattarProgressBar(
                        progress = progress,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
            }
        }
    }
}

/**
 * Tonal Filter Chip with spring-animated color transitions, borderless tonal fill,
 * and full 48.dp accessible touch target height.
 */
@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val bgColor by animateColorAsState(
        targetValue = if (selected) scheme.secondaryContainer else scheme.surfaceContainerLow,
        animationSpec = motion.defaultEffectsSpec(),
        label = "chip_bg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
        animationSpec = motion.defaultEffectsSpec(),
        label = "chip_fg",
    )

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .selectable(
                selected = selected,
                role = Role.Checkbox,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .clip(MaterialTheme.shapes.small)
                .background(bgColor)
                .animateContentSize(animationSpec = motion.defaultSpatialSpec())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = MaterialSymbols.Check,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier
                        .padding(end = 5.dp)
                        .size(16.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor,
            )
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .weight(1f)
                .sectionHeading(),
        )
        if (action != null) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .clickable(enabled = onAction != null, role = Role.Button) { onAction?.invoke() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = action,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * Shared grouped-section header used above Settings-style grouped containers
 * across Tools, Create, and Global Search.
 */
@Composable
fun GroupedSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    topPadding: Dp = 16.dp,
    bottomPadding: Dp = 10.dp,
    liveRegion: LiveRegionMode? = null,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = bottomPadding)
            .semantics {
                heading()
                if (liveRegion != null) {
                    this.liveRegion = liveRegion
                }
            },
    )
}

/**
 * Horizontal Quick Action Button Card:
 * Uses chromatic M3 Neutral / Neutral Variant tonal surface (`MaterialTheme.colorScheme.groupSurface`)
 * with leading 24.dp icon and bold label.
 */
@Composable
fun ActionTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .heightIn(min = 58.dp)
            .springContainerClick(
                shape = MaterialTheme.shapes.large,
                color = scheme.groupSurface,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = scheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = scheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Shared Material 3 [FilterChip] with consistent leading checkmark when [selected] across
 * Crop, Extract pages, Scan text, and Watermark tool controls.
 */
@Composable
fun MattarFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        label = {
            Text(
                text = label,
                maxLines = 1,
            )
        },
        leadingIcon = if (selected) {
            {
                Icon(
                    imageVector = MaterialSymbols.Check,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        } else {
            null
        },
    )
}
