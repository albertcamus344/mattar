package com.mattar.app.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.data.SharedPdfPreview
import com.mattar.app.designsystem.components.MaterialSymbols
import com.mattar.app.designsystem.components.MattarErrorBanner
import com.mattar.app.designsystem.components.MattarModalBottomSheet
import com.mattar.app.designsystem.components.MattarProgressBar
import com.mattar.app.designsystem.components.MattarSegmentedCard
import com.mattar.app.designsystem.components.MattarSheetHeader
import com.mattar.app.designsystem.components.MattarSheetPrimaryButton
import com.mattar.app.designsystem.components.MattarSheetSecondaryButton
import com.mattar.app.designsystem.theme.MattarSegmentedGroupDefaults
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
        MattarSheetHeader(
            title = "$count PDFs shared with Mattar",
            subtitle = "Choose how to add these files to your library.",
            onDismiss = onDismiss,
            closeContentDescription = "Close import options",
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
            MattarErrorBanner(
                message = "Password-protected PDFs can't be merged here. Import them separately to unlock individually.",
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MattarSegmentedGroupDefaults.Gap),
        ) {
            pendingShare.items.forEachIndexed { index, item ->
                MattarSegmentedCard(
                    index = index,
                    count = pendingShare.items.size,
                    containerColor = scheme.surfaceContainerLow,
                ) {
                    SharedPdfPreviewRow(item = item)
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
    }
}

@Composable
private fun SharedPdfPreviewRow(item: SharedPdfPreview) {
    val scheme = MaterialTheme.colorScheme
    val badgeText = formatSharedPdfPreviewBadge(item)
    val label = formatSharedPdfPreviewLabel(item)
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

private fun formatSharedPdfPreviewBadge(item: SharedPdfPreview): String? = when {
    item.isEncrypted -> "Locked"
    item.pageCount != null && item.pageCount > 0 -> {
        val unit = if (item.pageCount == 1) "page" else "pages"
        "${item.pageCount} $unit"
    }
    else -> null
}

internal fun formatSharedPdfPreviewLabel(item: SharedPdfPreview): String =
    formatSharedPdfPreviewBadge(item)?.let { "${item.displayName} ($it)" } ?: item.displayName
