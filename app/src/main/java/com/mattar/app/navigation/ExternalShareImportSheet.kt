package com.mattar.app.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.data.SharedPdfPreview
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MattarSheetPrimaryButton
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.features.PendingExternalShare

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExternalShareImportSheet(
    pendingShare: PendingExternalShare,
    onMergeIntoOne: () -> Unit,
    onImportSeparately: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val count = pendingShare.uris.size
    val isLoadingPreviews = pendingShare.isLoadingPreviews
    val hasLockedPdf = pendingShare.items.any { it.isEncrypted }

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = "$count PDFs shared with Mattar",
        scrollable = true,
        bottomPadding = 24.dp,
    ) {
        Text(
            text = "$count PDFs shared with Mattar",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = scheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Choose how to add these files to your library.",
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )

        if (isLoadingPreviews) {
            Spacer(modifier = Modifier.height(12.dp))
            MattarProgressBar(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("external_share_loading_progress"),
                activeColor = scheme.primary,
                trackColor = scheme.surfaceContainerHigh,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Inspecting shared PDFs…",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }

        if (hasLockedPdf) {
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = scheme.errorContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Warning,
                        contentDescription = null,
                        tint = scheme.onErrorContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Password-protected PDFs can't be merged here. Import them separately to unlock individually.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onErrorContainer,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = scheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                pendingShare.items.forEachIndexed { index, item ->
                    SharedPdfPreviewRow(item = item)
                    if (index < pendingShare.items.lastIndex) {
                        HorizontalDivider(
                            color = scheme.outlineVariant.copy(alpha = 0.3f),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        MattarSheetPrimaryButton(
            onClick = onMergeIntoOne,
            enabled = !isLoadingPreviews && !hasLockedPdf,
        ) {
            Icon(
                imageVector = MaterialSymbols.CallMerge,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Merge into one PDF",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        MattarSheetSecondaryButton(
            onClick = onImportSeparately,
        ) {
            Icon(
                imageVector = MaterialSymbols.DriveFileMove,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Import $count files separately",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = CircleShape,
            ) {
                Text(
                    text = "Cancel",
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SharedPdfPreviewRow(item: SharedPdfPreview) {
    val scheme = MaterialTheme.colorScheme
    val label = formatSharedPdfPreviewLabel(item)
    val badgeText = when {
        item.isEncrypted -> "Locked"
        item.pageCount != null && item.pageCount > 0 -> {
            val unit = if (item.pageCount == 1) "page" else "pages"
            "${item.pageCount} $unit"
        }
        else -> null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = label
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = MaterialSymbols.PictureAsPdf,
            contentDescription = null,
            tint = scheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = item.displayName,
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (badgeText != null) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = if (item.isEncrypted) scheme.errorContainer else scheme.secondaryContainer,
                contentColor = if (item.isEncrypted) scheme.onErrorContainer else scheme.onSecondaryContainer,
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

internal fun formatSharedPdfPreviewLabel(item: SharedPdfPreview): String = when {
    item.isEncrypted -> "${item.displayName} (Locked)"
    item.pageCount != null && item.pageCount > 0 -> {
        val unit = if (item.pageCount == 1) "page" else "pages"
        "${item.displayName} (${item.pageCount} $unit)"
    }
    else -> item.displayName
}
