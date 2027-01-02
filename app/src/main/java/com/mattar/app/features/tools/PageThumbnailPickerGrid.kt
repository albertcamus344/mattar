package com.mattar.app.features.tools

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mattar.app.R
import com.mattar.app.designsystem.components.AccessibleIconAction
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarFullScreenDialog
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.components.MiniLoader
import com.mattar.app.designsystem.components.sectionHeading
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Strictly memory-bounded LRU cache for lazy page picker thumbnails.
 * Caps both total entry count ([maxEntries]) and total bitmap byte footprint ([maxBytes])
 * so large multi-page PDFs never cause unbounded memory growth.
 */
class BoundedPageThumbnailCache(
    val maxEntries: Int = 32,
    val maxBytes: Long = 8L * 1024L * 1024L,
) {
    private val map = object : LinkedHashMap<Int, Bitmap>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Bitmap>?): Boolean = false
    }
    private var currentBytes: Long = 0L

    @Synchronized
    fun get(pageIndex: Int): Bitmap? = map[pageIndex]?.takeIf { !it.isRecycled }

    @Synchronized
    fun put(pageIndex: Int, bitmap: Bitmap) {
        val prev = map.remove(pageIndex)
        if (prev != null) {
            currentBytes = (currentBytes - estimateBytes(prev)).coerceAtLeast(0L)
        }
        val addedBytes = estimateBytes(bitmap)
        map[pageIndex] = bitmap
        currentBytes += addedBytes
        trimToBounds()
    }

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun totalBytes(): Long = currentBytes

    @Synchronized
    fun clear() {
        map.clear()
        currentBytes = 0L
    }

    private fun trimToBounds() {
        val iter = map.entries.iterator()
        while (iter.hasNext() && (map.size > maxEntries || (map.size > 1 && currentBytes > maxBytes))) {
            val evicted = iter.next()
            iter.remove()
            currentBytes = (currentBytes - estimateBytes(evicted.value)).coerceAtLeast(0L)
        }
    }

    private fun estimateBytes(bitmap: Bitmap): Long {
        val allocated = runCatching { bitmap.allocationByteCount.toLong() }.getOrDefault(0L)
        if (allocated > 0L) return allocated
        return bitmap.width.toLong().coerceAtLeast(1L) * bitmap.height.toLong().coerceAtLeast(1L) * 4L
    }
}

/**
 * Reusable lazy-loaded, memory-bounded page thumbnail grid used by Split PDF ("Pick pages"),
 * Convert PDF-to-PNG/JPG ("Pick pages"), and Organize ("Insert from another PDF").
 *
 * - Tap any tile to toggle selection.
 * - Long-press any tile to open a larger full-page preview overlay.
 */
@Composable
fun PageThumbnailPickerGrid(
    pdfFile: File?,
    pageCount: Int,
    selectedPages: Set<Int>,
    onTogglePage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    password: String? = null,
    maxGridHeight: Dp = 280.dp,
    renderThumbnailOverride: (suspend (pageIndex: Int, targetWidthPx: Int) -> Bitmap?)? = null,
) {
    val context = LocalContext.current
    val cache = remember(pdfFile?.absolutePath, pageCount) { BoundedPageThumbnailCache() }
    val appContext = context.applicationContext
    val session by androidx.compose.runtime.produceState<PdfDocumentSession?>(
        initialValue = null,
        key1 = pdfFile?.absolutePath,
        key2 = password,
        key3 = renderThumbnailOverride,
    ) {
        if (renderThumbnailOverride != null || pdfFile == null) {
            value = null
            return@produceState
        }
        val opened = withContext(Dispatchers.IO) {
            if (!pdfFile.exists()) return@withContext null
            runCatching {
                PdfDocumentSession(
                    context = appContext,
                    file = pdfFile,
                    password = password,
                    textBackend = null,
                )
            }.getOrNull()
        }
        value = opened
        try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                runCatching { opened?.close() }
            }
        }
    }

    DisposableEffect(cache) {
        onDispose {
            cache.clear()
        }
    }

    var previewPageIndex by remember { mutableStateOf<Int?>(null) }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(88.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxGridHeight)
            .testTag("page_thumbnail_picker_grid"),
    ) {
        items(count = pageCount.coerceAtLeast(0), key = { it }) { idx ->
            val isSelected = idx in selectedPages
            var thumb by remember(idx, pdfFile?.absolutePath) { mutableStateOf(cache.get(idx)) }

            LaunchedEffect(idx, session, renderThumbnailOverride) {
                val cached = cache.get(idx)
                if (cached != null) {
                    thumb = cached
                    return@LaunchedEffect
                }
                val rendered = withContext(Dispatchers.IO) {
                    try {
                        if (renderThumbnailOverride != null) {
                            renderThumbnailOverride(idx, 180)
                        } else {
                            session?.renderPageSuspend(idx, 180)
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (oom: OutOfMemoryError) {
                        runCatching { android.util.Log.w("PageThumbnailPickerGrid", "OutOfMemoryError rendering thumbnail $idx", oom) }
                        null
                    } catch (e: Exception) {
                        runCatching { android.util.Log.w("PageThumbnailPickerGrid", "Failed to render thumbnail $idx", e) }
                        null
                    }
                }
                if (rendered != null) {
                    cache.put(idx, rendered)
                    thumb = rendered
                }
            }

            PageThumbnailPickerTile(
                pageIndex = idx,
                bitmap = thumb,
                isSelected = isSelected,
                enabled = enabled,
                onClick = { onTogglePage(idx) },
                onLongClick = { previewPageIndex = idx },
            )
        }
    }

    val activePreview = previewPageIndex
    if (activePreview != null && activePreview in 0 until pageCount) {
        PageThumbnailPreviewDialog(
            pageIndex = activePreview,
            pageCount = pageCount,
            isSelected = activePreview in selectedPages,
            onToggleSelect = { onTogglePage(activePreview) },
            onDismiss = { previewPageIndex = null },
            renderHighRes = {
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (renderThumbnailOverride != null) {
                            renderThumbnailOverride(activePreview, 720)
                        } else {
                            session?.renderPageSuspend(activePreview, 720)
                        }
                    }.getOrNull()
                } ?: cache.get(activePreview)
            },
        )
    }
}

@Composable
private fun PageThumbnailPickerTile(
    pageIndex: Int,
    bitmap: Bitmap?,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val thumbnailCd = stringResource(
        if (isSelected) R.string.tools_thumbnail_page_selected_cd else R.string.tools_thumbnail_page_not_selected_cd,
        pageIndex + 1,
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.75f)
            .clip(shape)
            .background(if (isSelected) scheme.secondaryContainer.copy(alpha = 0.35f) else scheme.surfaceContainerLow)
            .border(
                width = if (isSelected) 2.5.dp else 1.dp,
                color = if (isSelected) scheme.primary else scheme.outlineVariant.copy(alpha = 0.55f),
                shape = shape,
            )
            .semantics {
                selected = isSelected
                contentDescription = thumbnailCd
            }
            .combinedClickable(
                enabled = enabled,
                role = Role.Checkbox,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .testTag("page_thumb_tile_$pageIndex"),
    ) {
        if (bitmap != null && !bitmap.isRecycled) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scheme.surfaceContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${pageIndex + 1}",
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.55f),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Page number badge (bottom-start)
        Surface(
            shape = CircleShape,
            color = scheme.surfaceContainerHighest.copy(alpha = 0.90f),
            contentColor = scheme.onSurface,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(6.dp),
        ) {
            Text(
                text = "${pageIndex + 1}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }

        // Selection checkmark badge (top-end)
        if (isSelected) {
            Surface(
                shape = CircleShape,
                color = scheme.primary,
                contentColor = scheme.onPrimary,
                shadowElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .testTag("page_thumb_check_$pageIndex"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = MaterialSymbols.Check,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PageThumbnailPreviewDialog(
    pageIndex: Int,
    pageCount: Int,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onDismiss: () -> Unit,
    renderHighRes: suspend () -> Bitmap?,
) {
    val scheme = MaterialTheme.colorScheme
    var highResBitmap by remember(pageIndex) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(pageIndex) { mutableStateOf(true) }

    LaunchedEffect(pageIndex) {
        isLoading = true
        highResBitmap = renderHighRes()
        isLoading = false
    }

    MattarFullScreenDialog(
        onDismissRequest = onDismiss,
        paneTitle = stringResource(R.string.tools_page_preview_pane_title, pageIndex + 1, pageCount),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scheme.scrim.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = scheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .padding(16.dp)
                    .testTag("page_thumbnail_preview_dialog"),
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.page_indicator_cd, pageIndex + 1, pageCount),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.onSurface,
                            modifier = Modifier
                                .weight(1f)
                                .sectionHeading(),
                        )
                        AccessibleIconAction(
                            icon = MaterialSymbols.Close,
                            contentDescription = stringResource(R.string.tools_thumbnail_close_preview_cd),
                            onClick = onDismiss,
                            contentColor = scheme.onSurfaceVariant,
                            modifier = Modifier.testTag("page_preview_close_button"),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 240.dp, max = 460.dp)
                            .clip(MaterialTheme.shapes.large)
                            .background(scheme.surfaceContainerLowest),
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = highResBitmap
                        if (bmp != null && !bmp.isRecycled) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = stringResource(R.string.tools_thumbnail_preview_of_page_cd, pageIndex + 1),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else if (isLoading) {
                            MiniLoader(
                                size = 28.dp,
                                primaryColor = scheme.primary,
                                containerColor = Color.Transparent,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.tools_preview_unavailable),
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MattarSheetSecondaryButton(
                            onClick = onDismiss,
                            fillMaxWidth = false,
                            minHeight = 48.dp,
                        ) {
                            Text(stringResource(R.string.common_close))
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                onToggleSelect()
                                onDismiss()
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("page_preview_toggle_select"),
                        ) {
                            Text(
                                stringResource(
                                    if (isSelected) R.string.tools_deselect_page else R.string.tools_select_page,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
