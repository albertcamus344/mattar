package com.mattar.app.designsystem.components

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.mattar.app.R
import com.mattar.app.designsystem.theme.LocalReducedMotion
import com.mattar.app.designsystem.theme.MattarMotion
import com.mattar.app.designsystem.theme.groupSurface
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.formatBytes
import com.mattar.app.model.relativeTimeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Material 3 Swipeable + Multi-Selectable Document Row.
 * - Swipe start-to-end: Star / Unstar document with spring bounce-back.
 * - Swipe end-to-start: Prompt to remove document from library.
 * - Long-press: Enters contextual multi-selection mode.
 */
@Composable
fun DocumentRow(
    doc: PdfDocument,
    onOpen: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onToggleFavorite: (() -> Unit)? = null,
    onDuplicate: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onMoveToFolder: (() -> Unit)? = null,
    onExportAs: (() -> Unit)? = null,
    onCompress: (() -> Unit)? = null,
    onProtect: (() -> Unit)? = null,
    isSelectMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: (() -> Unit)? = null,
    onLongPressSelect: (() -> Unit)? = null,
    enableSwipeActions: Boolean = false,
    showDivider: Boolean = false,
    subtitleOverride: String? = null,
    trailingActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val reducedMotion = LocalReducedMotion.current
    val hasMenuActions = hasDocumentMenuActions(
        onToggleFavorite = onToggleFavorite,
        onRename = onRename,
        onMoveToFolder = onMoveToFolder,
        onExportAs = onExportAs,
        onCompress = onCompress,
        onProtect = onProtect,
        onDuplicate = onDuplicate,
        onShare = onShare,
        onDelete = onDelete,
    )
    val cardBg by animateColorAsState(
        targetValue = if (isSelected) scheme.secondaryContainer else Color.Transparent,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "doc_row_bg",
    )

    val selectedStateLabel = stringResource(R.string.selected_state)
    val notSelectedStateLabel = stringResource(R.string.not_selected_state)
    val isRowInteractive = onOpen != null || onToggleSelect != null || onLongPressSelect != null
    val rowContent: @Composable () -> Unit = {
        val baseModifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(cardBg)
            .then(
                if (isRowInteractive) {
                    Modifier.combinedClickable(
                        onClick = {
                            if (isSelectMode && onToggleSelect != null) {
                                onToggleSelect()
                            } else {
                                onOpen?.invoke()
                            }
                        },
                        onLongClick = {
                            when {
                                onLongPressSelect != null -> onLongPressSelect()
                                onToggleSelect != null -> onToggleSelect()
                            }
                        },
                    )
                } else {
                    Modifier
                },
            )
            .semantics(mergeDescendants = true) {
                if (isSelectMode || isSelected) {
                    selected = isSelected
                    stateDescription = if (isSelected) selectedStateLabel else notSelectedStateLabel
                }
            }
        Row(
            modifier = baseModifier
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DocumentThumbnail(doc)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = doc.name.removeSuffix(".pdf"),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isSelected) scheme.onSecondaryContainer else scheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                val subtitleColor = if (isSelected) scheme.onSecondaryContainer else scheme.onSurfaceVariant
                if (subtitleOverride != null) {
                    Text(
                        text = subtitleOverride,
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (doc.isEncrypted) {
                            Icon(
                                imageVector = MaterialSymbols.Lock,
                                contentDescription = stringResource(R.string.components_password_protected_cd),
                                tint = subtitleColor,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        if (doc.isFavorite) {
                            Icon(
                                imageVector = MaterialSymbols.StarFilled,
                                contentDescription = stringResource(R.string.components_starred_cd),
                                tint = subtitleColor,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.components_doc_meta_edited,
                                formatBytes(doc.sizeBytes),
                                relativeTimeText(doc.modifiedAt).asString(),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = subtitleColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (isSelected || isSelectMode) {
                val selectDocCd = stringResource(
                    if (isSelected) {
                        R.string.components_deselect_document_cd
                    } else {
                        R.string.components_select_document_cd
                    },
                    doc.name,
                )
                Box(
                    modifier = Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .toggleable(
                                value = isSelected,
                                enabled = onToggleSelect != null,
                                role = Role.Checkbox,
                                onValueChange = { onToggleSelect?.invoke() },
                            )
                            .semantics {
                                contentDescription = selectDocCd
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(if (isSelected) scheme.primary else Color.Transparent)
                                .border(
                                    width = if (isSelected) 0.dp else 1.5.dp,
                                    color = if (isSelected) Color.Transparent else scheme.outline,
                                    shape = MaterialTheme.shapes.extraSmall,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = MaterialSymbols.Check,
                                    contentDescription = null,
                                    tint = scheme.onPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            } else if (trailingActions != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    content = trailingActions,
                )
            } else if (hasMenuActions) {
                DocumentOverflowMenu(
                    doc = doc,
                    onToggleFavorite = onToggleFavorite,
                    onRename = onRename,
                    onMoveToFolder = onMoveToFolder,
                    onExportAs = onExportAs,
                    onCompress = onCompress,
                    onProtect = onProtect,
                    onDuplicate = onDuplicate,
                    onShare = onShare,
                    onDelete = onDelete,
                )
            }
        }
    }

    val divider = scheme.outlineVariant.copy(alpha = 0.4f)
    val rowModifier = if (showDivider) {
        modifier.drawBehind {
            val stroke = 1.dp.toPx()
            val y = size.height - stroke / 2
            drawLine(divider, Offset(0f, y), Offset(size.width, y), stroke)
        }
    } else {
        modifier
    }
    val canSwipeStartToEnd = onToggleFavorite != null
    val canSwipeEndToStart = onDelete != null
    if (!enableSwipeActions || isSelectMode || (!canSwipeStartToEnd && !canSwipeEndToStart)) {
        Box(modifier = rowModifier) {
            rowContent()
        }
    } else {
        val dismissState = rememberSwipeToDismissBoxState()
        val coroutineScope = rememberCoroutineScope()
        SwipeToDismissBox(
            state = dismissState,
            modifier = rowModifier,
            enableDismissFromStartToEnd = canSwipeStartToEnd,
            enableDismissFromEndToStart = canSwipeEndToStart,
            onDismiss = { value ->
                when (value) {
                    SwipeToDismissBoxValue.StartToEnd -> {
                        onToggleFavorite?.invoke()
                        coroutineScope.launch { dismissState.reset() }
                    }
                    SwipeToDismissBoxValue.EndToStart -> {
                        onDelete?.invoke()
                        coroutineScope.launch { dismissState.reset() }
                    }
                    SwipeToDismissBoxValue.Settled -> Unit
                }
            },
            backgroundContent = {
                val direction = dismissState.dismissDirection
                val bgColor by animateColorAsState(
                    targetValue = when (direction) {
                        SwipeToDismissBoxValue.StartToEnd -> MaterialTheme.colorScheme.primaryContainer
                        SwipeToDismissBoxValue.EndToStart -> MaterialTheme.colorScheme.errorContainer
                        SwipeToDismissBoxValue.Settled -> Color.Transparent
                    },
                    animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(),
                    label = "swipe_bg",
                )
                val alignment = when (direction) {
                    SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
                    else -> Alignment.CenterEnd
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(bgColor)
                        .padding(horizontal = 20.dp),
                    contentAlignment = alignment,
                ) {
                    when (direction) {
                        SwipeToDismissBoxValue.StartToEnd -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = if (doc.isFavorite) MaterialSymbols.Star else MaterialSymbols.StarFilled,
                                    contentDescription = stringResource(
                                        if (doc.isFavorite) R.string.components_remove_star else R.string.components_add_star,
                                    ),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    text = stringResource(
                                        if (doc.isFavorite) R.string.components_remove_star else R.string.components_add_star,
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                        SwipeToDismissBoxValue.EndToStart -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.components_remove),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Icon(
                                    imageVector = MaterialSymbols.Delete,
                                    contentDescription = stringResource(R.string.components_remove_document_cd),
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                        SwipeToDismissBoxValue.Settled -> {}
                    }
                }
            },
            content = { rowContent() },
        )
    }
}

@Composable
fun DocumentRow(
    doc: PdfDocument,
    actions: DocumentRowActions,
    modifier: Modifier = Modifier,
    isSelectMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: (() -> Unit)? = null,
    onLongPressSelect: (() -> Unit)? = null,
    enableSwipeActions: Boolean = false,
    showDivider: Boolean = false,
    subtitleOverride: String? = null,
    trailingActions: (@Composable RowScope.() -> Unit)? = null,
) {
    DocumentRow(
        doc = doc,
        onOpen = { actions.onOpen(doc) },
        modifier = modifier,
        onToggleFavorite = { actions.onToggleFavorite(doc) },
        onDuplicate = { actions.onDuplicate(doc) },
        onDelete = { actions.onDelete(doc) },
        onShare = { actions.onShare(doc) },
        onRename = actions.onRename?.let { handler -> { handler(doc) } },
        onMoveToFolder = actions.onMoveToFolder?.let { handler -> { handler(doc) } },
        onExportAs = actions.onExportAs?.let { handler -> { handler(doc) } },
        onCompress = actions.onCompress?.let { handler -> { handler(doc) } },
        onProtect = actions.onProtect?.let { handler -> { handler(doc) } },
        isSelectMode = isSelectMode,
        isSelected = isSelected,
        onToggleSelect = onToggleSelect,
        onLongPressSelect = onLongPressSelect,
        enableSwipeActions = enableSwipeActions,
        showDivider = showDivider,
        subtitleOverride = subtitleOverride,
        trailingActions = trailingActions,
    )
}

/**
 * Thumbnail preview for documents:
 * Sharp-cornered page preview sized to the actual first-page aspect ratio within a uniform slot.
 */
val LocalThumbnailRequester = staticCompositionLocalOf<((PdfDocument) -> Unit)?> { null }

@Stable
class ThumbnailPathProvider(
    private val pathsFlow: StateFlow<Map<String, String>>,
) {
    fun currentPath(docId: String): String? = pathsFlow.value[docId]

    fun pathFlow(docId: String): Flow<String?> =
        pathsFlow.map { it[docId] }.distinctUntilChanged()
}

val LocalThumbnailPathProvider = staticCompositionLocalOf<ThumbnailPathProvider?> { null }

@Composable
internal fun rememberResolvedThumbnailPath(doc: PdfDocument): String? {
    val provider = LocalThumbnailPathProvider.current
    val livePath by remember(provider, doc.id) {
        provider?.pathFlow(doc.id) ?: flowOf(null)
    }.collectAsStateWithLifecycle(initialValue = provider?.currentPath(doc.id))
    return livePath ?: doc.thumbnailPath
}

internal fun buildThumbnailImageRequest(
    context: Context,
    thumbnailPath: String,
    targetWidthPx: Int,
    targetHeightPx: Int,
): ImageRequest = ImageRequest.Builder(context)
    .data(File(thumbnailPath))
    .size(targetWidthPx.coerceAtLeast(1), targetHeightPx.coerceAtLeast(1))
    .precision(Precision.INEXACT)
    .build()

internal const val DefaultPdfAspectRatio = 0.77f

private const val MAX_THUMBNAIL_RATIO_CACHE_ENTRIES = 256

private val thumbnailAspectRatioCache = object : LinkedHashMap<String, Float>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?): Boolean =
        size > MAX_THUMBNAIL_RATIO_CACHE_ENTRIES
}

internal fun readThumbnailAspectRatio(thumbnailPath: String?): Float {
    if (thumbnailPath.isNullOrBlank()) return DefaultPdfAspectRatio
    synchronized(thumbnailAspectRatioCache) {
        thumbnailAspectRatioCache[thumbnailPath]?.let { return it }
    }
    val file = File(thumbnailPath)
    if (!file.exists()) return DefaultPdfAspectRatio
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, options)
    val w = options.outWidth
    val h = options.outHeight
    if (w <= 0 || h <= 0) return DefaultPdfAspectRatio
    val ratio = (w.toFloat() / h.toFloat()).coerceIn(0.45f, 1.85f)
    synchronized(thumbnailAspectRatioCache) {
        thumbnailAspectRatioCache[thumbnailPath] = ratio
    }
    return ratio
}

@Composable
fun rememberThumbnailAspectRatio(thumbnailPath: String?): Float {
    val cached = remember(thumbnailPath) {
        if (thumbnailPath.isNullOrBlank()) {
            DefaultPdfAspectRatio
        } else {
            synchronized(thumbnailAspectRatioCache) {
                thumbnailAspectRatioCache[thumbnailPath]
            }
        }
    }
    val ratio by produceState(initialValue = cached ?: DefaultPdfAspectRatio, key1 = thumbnailPath) {
        if (thumbnailPath.isNullOrBlank() || cached != null) return@produceState
        value = withContext(Dispatchers.IO) {
            readThumbnailAspectRatio(thumbnailPath)
        }
    }
    return ratio
}

/**
 * Shared sharp-cornered PDF page preview frame used by [DocumentThumbnail] and [DocumentGridCard].
 */
@Composable
fun PdfPageThumbnailFrame(
    doc: PdfDocument,
    modifier: Modifier = Modifier,
    lockBadgeSize: Dp = 28.dp,
    lockIconSize: Dp = 16.dp,
    fallbackIconSize: Dp = 21.dp,
    resolvedThumbnailPath: String? = rememberResolvedThumbnailPath(doc),
    targetWidth: Dp = 160.dp,
    targetHeight: Dp = 208.dp,
) {
    val scheme = MaterialTheme.colorScheme
    val thumbnailRequester = LocalThumbnailRequester.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val targetWidthPx = with(density) { targetWidth.roundToPx().coerceAtLeast(1) }
    val targetHeightPx = with(density) { targetHeight.roundToPx().coerceAtLeast(1) }
    val imageRequest = remember(context, resolvedThumbnailPath, targetWidthPx, targetHeightPx) {
        resolvedThumbnailPath?.let { path ->
            buildThumbnailImageRequest(
                context = context,
                thumbnailPath = path,
                targetWidthPx = targetWidthPx,
                targetHeightPx = targetHeightPx,
            )
        }
    }
    Box(
        modifier = modifier
            .clip(RectangleShape)
            .background(scheme.surfaceContainerLow)
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.6f), RectangleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (doc.isEncrypted) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(lockBadgeSize)
                        .clip(CircleShape)
                        .background(scheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Lock,
                        contentDescription = null,
                        tint = scheme.onPrimaryContainer,
                        modifier = Modifier.size(lockIconSize),
                    )
                }
            }
        } else if (imageRequest != null) {
            var loadFailed by remember(doc.id, resolvedThumbnailPath) { mutableStateOf(false) }
            if (loadFailed) {
                Icon(
                    imageVector = MaterialSymbols.Description,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(fallbackIconSize),
                )
            } else {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    onError = {
                        loadFailed = true
                        thumbnailRequester?.invoke(doc)
                    },
                )
            }
        } else {
            LaunchedEffect(doc.id, resolvedThumbnailPath) {
                thumbnailRequester?.invoke(doc)
            }
            Icon(
                imageVector = MaterialSymbols.Description,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(fallbackIconSize),
            )
        }
    }
}

@Composable
fun DocumentThumbnail(
    doc: PdfDocument,
    modifier: Modifier = Modifier,
    slotWidth: androidx.compose.ui.unit.Dp = 52.dp,
    slotHeight: androidx.compose.ui.unit.Dp = 58.dp,
) {
    val thumbnailPath = rememberResolvedThumbnailPath(doc)
    val pageRatio = if (doc.isEncrypted) DefaultPdfAspectRatio else rememberThumbnailAspectRatio(thumbnailPath)
    val slotRatio = slotWidth.value / slotHeight.value
    val (thumbW, thumbH) = if (pageRatio >= slotRatio) {
        slotWidth to (slotWidth / pageRatio).coerceIn(26.dp, slotHeight)
    } else {
        (slotHeight * pageRatio).coerceIn(26.dp, slotWidth) to slotHeight
    }

    Box(
        modifier = modifier.size(width = slotWidth, height = slotHeight),
        contentAlignment = Alignment.Center,
    ) {
        PdfPageThumbnailFrame(
            doc = doc,
            modifier = Modifier.size(width = thumbW, height = thumbH),
            lockBadgeSize = 28.dp,
            lockIconSize = 16.dp,
            fallbackIconSize = 21.dp,
            resolvedThumbnailPath = thumbnailPath,
            targetWidth = thumbW,
            targetHeight = thumbH,
        )
    }
}

/**
 * Shared 2-button split-pill List / Grid view toggle group.
 */
@Composable
fun ViewModeButtonGroup(
    isGridView: Boolean,
    onToggleGridView: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    listButtonTestTag: String = "view_list_button",
    gridButtonTestTag: String = "view_grid_button",
) {
    val options = remember(listButtonTestTag, gridButtonTestTag) {
        listOf(
            Triple(MaterialSymbols.FormatListBulleted, "List view", listButtonTestTag),
            Triple(MaterialSymbols.GridView, "Grid view", gridButtonTestTag),
        )
    }
    ConnectedButtonGroup(
        items = options,
        selectedIndex = if (isGridView) 1 else 0,
        onSelect = { idx -> onToggleGridView(idx == 1) },
        modifier = modifier,
        equalWeight = false,
        itemContentPadding = PaddingValues(0.dp),
        itemModifier = { _, (_, _, tag) ->
            Modifier
                .width(50.dp)
                .height(48.dp)
                .testTag(tag)
        },
        itemLabel = { _, (_, desc, _) -> desc },
    ) { _, (icon, desc, _), _ ->
        Icon(
            imageVector = icon,
            contentDescription = desc,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * Shared big-thumbnail document grid card used in both Home and Files tabs.
 */
@Composable
fun DocumentGridCard(
    doc: PdfDocument,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    isSelectMode: Boolean = false,
    isSelected: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onToggleSelect: (() -> Unit)? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onDuplicate: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onMoveToFolder: (() -> Unit)? = null,
    onExportAs: (() -> Unit)? = null,
    onCompress: (() -> Unit)? = null,
    onProtect: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val hasMenuActions = hasDocumentMenuActions(
        onToggleFavorite = onToggleFavorite,
        onRename = onRename,
        onMoveToFolder = onMoveToFolder,
        onExportAs = onExportAs,
        onCompress = onCompress,
        onProtect = onProtect,
        onDuplicate = onDuplicate,
        onShare = onShare,
        onDelete = onDelete,
    )

    val reducedMotion = LocalReducedMotion.current
    val cardBg by animateColorAsState(
        targetValue = if (isSelected) scheme.secondaryContainer else Color.Transparent,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "doc_grid_bg",
    )
    val selectedStateLabel = stringResource(R.string.selected_state)
    val notSelectedStateLabel = stringResource(R.string.not_selected_state)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(cardBg)
            .combinedClickable(
                onClick = onOpen,
                onLongClick = { onLongPress?.invoke() },
            )
            .semantics(mergeDescendants = true) {
                if (isSelectMode || isSelected) {
                    selected = isSelected
                    stateDescription = if (isSelected) selectedStateLabel else notSelectedStateLabel
                }
            }
            .padding(6.dp),
    ) {
        val thumbnailPath = rememberResolvedThumbnailPath(doc)
        val pageRatio = if (doc.isEncrypted) DefaultPdfAspectRatio else rememberThumbnailAspectRatio(thumbnailPath)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.78f),
            contentAlignment = Alignment.Center,
        ) {
            val slotRatio = 0.78f
            val (thumbW, thumbH) = if (pageRatio >= slotRatio) {
                maxWidth to (maxWidth / pageRatio).coerceAtMost(maxHeight)
            } else {
                (maxHeight * pageRatio).coerceAtMost(maxWidth) to maxHeight
            }
            PdfPageThumbnailFrame(
                doc = doc,
                modifier = Modifier.size(width = thumbW, height = thumbH),
                lockBadgeSize = 44.dp,
                lockIconSize = 22.dp,
                fallbackIconSize = 28.dp,
                resolvedThumbnailPath = thumbnailPath,
                targetWidth = thumbW,
                targetHeight = thumbH,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = doc.name.removeSuffix(".pdf"),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isSelected) scheme.onSecondaryContainer else scheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitleColor = if (isSelected) scheme.onSecondaryContainer else scheme.onSurfaceVariant
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (doc.isEncrypted) {
                        Icon(
                            imageVector = MaterialSymbols.Lock,
                            contentDescription = stringResource(R.string.components_password_protected_cd),
                            tint = subtitleColor,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (doc.isFavorite) {
                        Icon(
                            imageVector = MaterialSymbols.StarFilled,
                            contentDescription = stringResource(R.string.components_starred_cd),
                            tint = subtitleColor,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.components_doc_meta_edited,
                            formatBytes(doc.sizeBytes),
                            relativeTimeText(doc.modifiedAt).asString(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (isSelected || isSelectMode) {
                val gridSelectDocCd = stringResource(
                    if (isSelected) {
                        R.string.components_deselect_document_cd
                    } else {
                        R.string.components_select_document_cd
                    },
                    doc.name,
                )
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .toggleable(
                            value = isSelected,
                            role = Role.Checkbox,
                            onValueChange = { (onToggleSelect ?: onOpen).invoke() },
                        )
                        .semantics {
                            contentDescription = gridSelectDocCd
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(if (isSelected) scheme.primary else Color.Transparent)
                            .border(
                                width = if (isSelected) 0.dp else 1.5.dp,
                                color = if (isSelected) Color.Transparent else scheme.outline,
                                shape = MaterialTheme.shapes.extraSmall,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = MaterialSymbols.Check,
                                contentDescription = null,
                                tint = scheme.onPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            } else if (hasMenuActions) {
                DocumentOverflowMenu(
                    doc = doc,
                    buttonTestTag = "grid_card_menu_${doc.id}",
                    deleteDividerTestTag = "grid_card_delete_divider_${doc.id}",
                    onToggleFavorite = onToggleFavorite,
                    onRename = onRename,
                    onMoveToFolder = onMoveToFolder,
                    onExportAs = onExportAs,
                    onCompress = onCompress,
                    onProtect = onProtect,
                    onDuplicate = onDuplicate,
                    onShare = onShare,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@Composable
fun DocumentGridCard(
    doc: PdfDocument,
    actions: DocumentRowActions,
    modifier: Modifier = Modifier,
    isSelectMode: Boolean = false,
    isSelected: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onToggleSelect: (() -> Unit)? = null,
) {
    DocumentGridCard(
        doc = doc,
        onOpen = {
            if (isSelectMode && onToggleSelect != null) {
                onToggleSelect()
            } else {
                actions.onOpen(doc)
            }
        },
        modifier = modifier,
        isSelectMode = isSelectMode,
        isSelected = isSelected,
        onLongPress = onLongPress,
        onToggleSelect = onToggleSelect,
        onToggleFavorite = { actions.onToggleFavorite(doc) },
        onDuplicate = { actions.onDuplicate(doc) },
        onDelete = { actions.onDelete(doc) },
        onShare = { actions.onShare(doc) },
        onRename = actions.onRename?.let { handler -> { handler(doc) } },
        onMoveToFolder = actions.onMoveToFolder?.let { handler -> { handler(doc) } },
        onExportAs = actions.onExportAs?.let { handler -> { handler(doc) } },
        onCompress = actions.onCompress?.let { handler -> { handler(doc) } },
        onProtect = actions.onProtect?.let { handler -> { handler(doc) } },
    )
}

private fun hasDocumentNonDestructiveMenuActions(
    onToggleFavorite: (() -> Unit)?,
    onRename: (() -> Unit)?,
    onMoveToFolder: (() -> Unit)?,
    onExportAs: (() -> Unit)?,
    onCompress: (() -> Unit)?,
    onProtect: (() -> Unit)?,
    onDuplicate: (() -> Unit)?,
    onShare: (() -> Unit)?,
): Boolean = onToggleFavorite != null ||
    onRename != null ||
    onMoveToFolder != null ||
    onExportAs != null ||
    onCompress != null ||
    onProtect != null ||
    onDuplicate != null ||
    onShare != null

private fun hasDocumentMenuActions(
    onToggleFavorite: (() -> Unit)?,
    onRename: (() -> Unit)?,
    onMoveToFolder: (() -> Unit)?,
    onExportAs: (() -> Unit)?,
    onCompress: (() -> Unit)?,
    onProtect: (() -> Unit)?,
    onDuplicate: (() -> Unit)?,
    onShare: (() -> Unit)?,
    onDelete: (() -> Unit)?,
): Boolean = hasDocumentNonDestructiveMenuActions(
    onToggleFavorite = onToggleFavorite,
    onRename = onRename,
    onMoveToFolder = onMoveToFolder,
    onExportAs = onExportAs,
    onCompress = onCompress,
    onProtect = onProtect,
    onDuplicate = onDuplicate,
    onShare = onShare,
) || onDelete != null

@Composable
private fun DocumentOverflowMenu(
    doc: PdfDocument,
    modifier: Modifier = Modifier,
    buttonTestTag: String? = null,
    deleteDividerTestTag: String? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onMoveToFolder: (() -> Unit)? = null,
    onExportAs: (() -> Unit)? = null,
    onCompress: (() -> Unit)? = null,
    onProtect: (() -> Unit)? = null,
    onDuplicate: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }
    val hasNonDestructiveActions = hasDocumentNonDestructiveMenuActions(
        onToggleFavorite = onToggleFavorite,
        onRename = onRename,
        onMoveToFolder = onMoveToFolder,
        onExportAs = onExportAs,
        onCompress = onCompress,
        onProtect = onProtect,
        onDuplicate = onDuplicate,
        onShare = onShare,
    )
    Box(
        modifier = modifier.size(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        IconButton(
            onClick = { menuOpen = true },
            modifier = Modifier
                .size(48.dp)
                .then(if (buttonTestTag != null) Modifier.testTag(buttonTestTag) else Modifier),
        ) {
            Icon(
                imageVector = MaterialSymbols.MoreVert,
                contentDescription = stringResource(R.string.components_more_actions_for_cd, doc.name),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        MattarDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            modifier = Modifier.widthIn(min = 224.dp),
        ) {
            if (onToggleFavorite != null) {
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (doc.isFavorite) R.string.components_remove_star else R.string.components_add_star,
                            ),
                            color = scheme.onSurface,
                        )
                    },
                    onClick = {
                        menuOpen = false
                        onToggleFavorite()
                    },
                )
            }
            if (onRename != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.components_rename), color = scheme.onSurface) },
                    onClick = {
                        menuOpen = false
                        onRename()
                    },
                )
            }
            if (onMoveToFolder != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.components_move_to_folder), color = scheme.onSurface) },
                    onClick = {
                        menuOpen = false
                        onMoveToFolder()
                    },
                )
            }
            if (onExportAs != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.components_export_as), color = scheme.onSurface) },
                    onClick = {
                        menuOpen = false
                        onExportAs()
                    },
                )
            }

            if (onCompress != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.tools_compress_action), color = scheme.onSurface) },
                    onClick = {
                        menuOpen = false
                        onCompress()
                    },
                )
            }
            if (onProtect != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.components_protect_pdf), color = scheme.onSurface) },
                    onClick = {
                        menuOpen = false
                        onProtect()
                    },
                )
            }
            if (onDuplicate != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.components_duplicate), color = scheme.onSurface) },
                    onClick = {
                        menuOpen = false
                        onDuplicate()
                    },
                )
            }
            if (onShare != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.components_share), color = scheme.onSurface) },
                    onClick = {
                        menuOpen = false
                        onShare()
                    },
                )
            }
            if (onDelete != null) {
                if (hasNonDestructiveActions) {
                    MattarMenuDivider(
                        modifier = if (deleteDividerTestTag != null) Modifier.testTag(deleteDividerTestTag) else Modifier,
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.components_remove), color = scheme.error) },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

/**
 * Tool row supporting standalone and grouped category cards.
 */
@Composable
fun ToolRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    grouped: Boolean = false,
    showChevron: Boolean = false,
    shape: Shape = if (grouped) RectangleShape else MaterialTheme.shapes.extraLarge,
    containerColor: Color = if (grouped) Color.Transparent else MaterialTheme.colorScheme.groupSurface,
) {
    val scheme = MaterialTheme.colorScheme
    val rowModifier = modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 74.dp)
        .then(if (grouped) Modifier else Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
        .springContainerClick(
            shape = shape,
            color = containerColor,
            pressedScale = 0.985f,
            role = Role.Button,
            onClick = onClick,
        )
        .semantics(mergeDescendants = true) {}
        .padding(horizontal = 20.dp, vertical = 16.dp)
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = scheme.onSurface,
            modifier = Modifier.size(24.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showChevron) {
            Icon(
                imageVector = MaterialSymbols.KeyboardArrowRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
fun DocumentRowSkeleton(modifier: Modifier = Modifier) {
    val reducedMotion = LocalReducedMotion.current
    val alpha = if (reducedMotion) {
        MattarMotion.SkeletonStaticAlpha
    } else {
        val infiniteTransition = rememberInfiniteTransition(label = "doc_row_skeleton")
        infiniteTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.75f,
            animationSpec = MattarMotion.shimmerSpec(),
            label = "skeleton_alpha",
        ).value
    }
    val placeholder = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = alpha)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(width = 48.dp, height = 58.dp)
                .clip(RectangleShape)
                .background(placeholder),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.72f)
                    .height(16.dp)
                    .clip(CircleShape)
                    .background(placeholder),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.45f)
                    .height(12.dp)
                    .clip(CircleShape)
                    .background(placeholder),
            )
        }
    }
}

@Composable
fun DocumentGridCardSkeleton(modifier: Modifier = Modifier) {
    val reducedMotion = LocalReducedMotion.current
    val alpha = if (reducedMotion) {
        MattarMotion.SkeletonStaticAlpha
    } else {
        val infiniteTransition = rememberInfiniteTransition(label = "doc_grid_skeleton")
        infiniteTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.75f,
            animationSpec = MattarMotion.shimmerSpec(),
            label = "grid_skeleton_alpha",
        ).value
    }
    val placeholder = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = alpha)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.78f)
                .clip(RectangleShape)
                .background(placeholder),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.8f)
                .height(14.dp)
                .clip(CircleShape)
                .background(placeholder),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.5f)
                .height(11.dp)
                .clip(CircleShape)
                .background(placeholder),
        )
    }
}

object DocumentGridDefaults {
    val AdaptiveMinCellSize = 136.dp
    val Columns = GridCells.Adaptive(minSize = AdaptiveMinCellSize)
    val HorizontalContentPadding = 12.dp
    val TopContentPadding = 4.dp
    val HorizontalSpacing = 10.dp
    val VerticalSpacing = 8.dp

    fun contentPadding(bottom: androidx.compose.ui.unit.Dp): PaddingValues = PaddingValues(
        start = HorizontalContentPadding,
        end = HorizontalContentPadding,
        top = TopContentPadding,
        bottom = bottom,
    )
}

@Composable
fun EmptyDocuments(
    modifier: Modifier = Modifier,
    title: String = "No documents yet",
    subtitle: String = "",
    icon: ImageVector = MaterialSymbols.Files,
    onOpenPdf: (() -> Unit)? = null,
    onScanDocument: (() -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 42.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        val customActionLabel = actionLabel?.takeIf { it.isNotBlank() }
        val hasCustomAction = customActionLabel != null && onAction != null
        if (onOpenPdf != null || onScanDocument != null || hasCustomAction) {
            Spacer(Modifier.height(20.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (customActionLabel != null && onAction != null) {
                    androidx.compose.material3.FilledTonalButton(
                        onClick = onAction,
                        modifier = Modifier.testTag("empty_state_action_button"),
                    ) {
                        Text(customActionLabel)
                    }
                }
                if (onOpenPdf != null) {
                    androidx.compose.material3.FilledTonalButton(
                        onClick = onOpenPdf,
                        modifier = Modifier.testTag("empty_state_open_pdf"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.components_open_pdf))
                    }
                }
                if (onScanDocument != null) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = onScanDocument,
                        modifier = Modifier.testTag("empty_state_scan_document"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.DocumentScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.components_scan_document))
                    }
                }
            }
        }
    }
}

@Composable
fun DocumentPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            .clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.groupSurface),
        content = content,
    )
}
