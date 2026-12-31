package com.mattar.app.navigation

import android.content.Context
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mattar.app.R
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
import com.mattar.app.model.pageLabel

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
    val sheetTitle = pluralStringResource(R.plurals.external_share_title, count, count)

    MattarModalBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = sheetTitle,
        scrollable = true,
        bottomPadding = 24.dp,
    ) {
        MattarSheetHeader(
            title = sheetTitle,
            subtitle = stringResource(R.string.external_share_subtitle),
            onDismiss = onDismiss,
            closeContentDescription = stringResource(R.string.external_share_close_cd),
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
                text = stringResource(R.string.external_share_inspecting),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
        }

        if (hasLockedPdf) {
            Spacer(modifier = Modifier.height(12.dp))
            MattarErrorBanner(
                message = stringResource(R.string.external_share_locked_warning),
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
                text = stringResource(R.string.external_share_merge_button),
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
                text = pluralStringResource(R.plurals.external_share_import_separately_button, count, count),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun SharedPdfPreviewRow(item: SharedPdfPreview) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val badgeText = formatSharedPdfPreviewBadge(context, item)
    val label = formatSharedPdfPreviewLabel(context, item)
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

private fun formatSharedPdfPreviewBadge(context: Context, item: SharedPdfPreview): String? = when {
    item.isEncrypted -> context.getString(R.string.common_locked)
    item.pageCount != null && item.pageCount > 0 -> pageLabel(context, item.pageCount)
    else -> null
}

internal fun formatSharedPdfPreviewLabel(context: Context, item: SharedPdfPreview): String =
    formatSharedPdfPreviewBadge(context, item)?.let { badge ->
        context.getString(R.string.external_share_preview_label_with_badge, item.displayName, badge)
    } ?: item.displayName
