package com.mattar.app.features

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.content.FileProvider
import com.mattar.app.R
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.model.PdfDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun shareFiles(
    context: Context,
    files: List<File>,
    chooserTitle: String,
    mimeType: String,
): Boolean {
    if (files.isEmpty()) return false
    return runCatching {
        val authority = "${context.packageName}.fileprovider"
        val uris = files.map { file ->
            FileProvider.getUriForFile(context, authority, file)
        }
        val intent = Intent(
            if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE,
        ).apply {
            type = mimeType
            if (uris.size == 1) {
                putExtra(Intent.EXTRA_STREAM, uris.first())
            } else {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            val clipData = ClipData.newRawUri(chooserTitle, uris.first())
            for (i in 1 until uris.size) {
                clipData.addItem(ClipData.Item(uris[i]))
            }
            this.clipData = clipData
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, chooserTitle))
        true
    }.getOrDefault(false)
}

fun shareFile(
    context: Context,
    file: File,
    chooserTitle: String,
    mimeType: String = "application/pdf",
): Boolean = shareFiles(
    context = context,
    files = listOf(file),
    chooserTitle = chooserTitle,
    mimeType = mimeType,
)

suspend fun exportTextFileAndShare(
    context: Context,
    baseName: String,
    extension: String,
    mimeType: String,
    content: String,
    chooserTitle: String,
): Boolean {
    val sanitizedBase = baseName
        .removeSuffix(".pdf")
        .removeSuffix(".PDF")
        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        .trim('_')
        .ifEmpty { "annotations" }
    val cleanExt = extension.trimStart('.').ifEmpty { "txt" }
    val file = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val sharedDir = File(context.cacheDir, "shared").apply { mkdirs() }
            File(sharedDir, "${sanitizedBase}_annotations.$cleanExt").apply {
                writeText(content, Charsets.UTF_8)
            }
        }.getOrNull()
    } ?: return false
    return withContext(Dispatchers.Main) {
        shareFile(
            context = context,
            file = file,
            chooserTitle = chooserTitle,
            mimeType = mimeType,
        )
    }
}

fun shareMultiplePdfs(
    context: Context,
    docs: List<PdfDocument>,
) {
    val existingFiles = docs.map { it.file }.filter { it.exists() }
    if (existingFiles.isEmpty()) return
    val chooserTitle = if (docs.size == 1) {
        context.getString(R.string.file_sharing_share_single, docs.first().name)
    } else {
        context.resources.getQuantityString(
            R.plurals.file_sharing_share_multiple_pdfs,
            existingFiles.size,
            existingFiles.size,
        )
    }
    shareFiles(
        context = context,
        files = existingFiles,
        chooserTitle = chooserTitle,
        mimeType = "application/pdf",
    )
}

internal fun writeExportedFileToUri(context: Context, targetUri: Uri, file: File): Boolean = runCatching {
    val resolver = context.contentResolver
    val out = resolver.openOutputStream(targetUri, "wt")
        ?: resolver.openOutputStream(targetUri)
        ?: return false
    out.use { output ->
        file.inputStream().use { input -> input.copyTo(output) }
        output.flush()
    }
    true
}.getOrDefault(false)

internal fun writeExportedFilesToTreeUri(
    context: Context,
    treeUri: Uri,
    files: List<File>,
    mimeType: String,
): Int {
    if (files.isEmpty()) return 0
    val resolver = context.contentResolver
    val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
    var savedCount = 0
    for (file in files) {
        if (!file.exists()) continue
        val createdUri = runCatching {
            DocumentsContract.createDocument(resolver, parentDocUri, mimeType, file.name)
        }.getOrNull() ?: continue
        if (writeExportedFileToUri(context, createdUri, file)) {
            savedCount++
        }
    }
    return savedCount
}

/**
 * Returns a save-to-storage trigger that opens a system Create Document dialog for single files
 * or a folder picker (`OpenDocumentTree`) for multi-file image exports.
 */
@Composable
fun rememberConvertedFilesSaver(
    onSaved: (count: Int) -> Unit,
    onError: (String) -> Unit,
): (files: List<File>, mimeType: String) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val latestOnSaved by rememberUpdatedState(onSaved)
    val latestOnError by rememberUpdatedState(onError)
    var pendingExport by remember { mutableStateOf<Pair<List<File>, String>?>(null) }

    val singleFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val pending = pendingExport
        pendingExport = null
        val targetUri = result.data?.data
        val file = pending?.first?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && targetUri != null && file != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    writeExportedFileToUri(context, targetUri, file)
                }
                if (ok) {
                    latestOnSaved(1)
                } else {
                    latestOnError(resources.getString(R.string.file_sharing_save_file_failed))
                }
            }
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        val pending = pendingExport
        pendingExport = null
        if (treeUri != null && pending != null && pending.first.isNotEmpty()) {
            scope.launch {
                val savedCount = withContext(Dispatchers.IO) {
                    writeExportedFilesToTreeUri(context, treeUri, pending.first, pending.second)
                }
                if (savedCount > 0) {
                    latestOnSaved(savedCount)
                } else {
                    latestOnError(resources.getString(R.string.file_sharing_save_folder_failed))
                }
            }
        }
    }

    return remember(singleFileLauncher, folderLauncher) {
        { files, mimeType ->
            if (files.isNotEmpty()) {
                pendingExport = files to mimeType
                if (files.size == 1) {
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = mimeType
                        putExtra(Intent.EXTRA_TITLE, files.first().name)
                    }
                    singleFileLauncher.launch(intent)
                } else {
                    folderLauncher.launch(null)
                }
            }
        }
    }
}
