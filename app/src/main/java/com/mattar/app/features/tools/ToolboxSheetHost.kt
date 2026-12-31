package com.mattar.app.features.tools

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mattar.app.R
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.CompressionOutcome
import com.mattar.app.features.rememberConvertedFilesSaver
import com.mattar.app.features.viewer.ProtectDocumentSheet
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.PdfDocument
import kotlinx.coroutines.Job

sealed interface ActiveToolboxSheet {
    data class Merge(val initialDocs: List<PdfDocument>) : ActiveToolboxSheet

    data class Split(val doc: PdfDocument, val startWithPagePicker: Boolean) : ActiveToolboxSheet

    data class Compress(val doc: PdfDocument) : ActiveToolboxSheet

    data class Ocr(val doc: PdfDocument) : ActiveToolboxSheet

    data class Convert(val doc: PdfDocument) : ActiveToolboxSheet

    data class Protect(val doc: PdfDocument) : ActiveToolboxSheet

    data class Sign(val doc: PdfDocument) : ActiveToolboxSheet

    data class ImagePdf(val initialUris: List<Uri> = emptyList()) : ActiveToolboxSheet

    data class Crop(val doc: PdfDocument) : ActiveToolboxSheet

    data class Redact(val doc: PdfDocument) : ActiveToolboxSheet

    data class Watermark(val doc: PdfDocument) : ActiveToolboxSheet
}

internal fun serializeActiveToolboxSheet(sheet: ActiveToolboxSheet?): List<String>? {
    return when (sheet) {
        null -> null
        is ActiveToolboxSheet.Merge -> buildList {
            add("merge")
            sheet.initialDocs.forEach { add(it.id) }
        }
        is ActiveToolboxSheet.Split -> listOf("split", sheet.doc.id, sheet.startWithPagePicker.toString())
        is ActiveToolboxSheet.Compress -> listOf("compress", sheet.doc.id)
        is ActiveToolboxSheet.Ocr -> listOf("ocr", sheet.doc.id)
        is ActiveToolboxSheet.Convert -> listOf("convert", sheet.doc.id)
        is ActiveToolboxSheet.Protect -> listOf("protect", sheet.doc.id)
        is ActiveToolboxSheet.Sign -> listOf("sign", sheet.doc.id)
        is ActiveToolboxSheet.ImagePdf -> buildList {
            add("image_pdf")
            sheet.initialUris.forEach { add(it.toString()) }
        }
        is ActiveToolboxSheet.Crop -> listOf("crop", sheet.doc.id)
        is ActiveToolboxSheet.Redact -> listOf("redact", sheet.doc.id)
        is ActiveToolboxSheet.Watermark -> listOf("watermark", sheet.doc.id)
    }
}

private val ToolboxPayloadSaver: Saver<List<String>?, ArrayList<String>> = Saver(
    save = { payload -> payload?.let(::ArrayList) },
    restore = { saved -> saved.toList() },
)

internal fun restoreActiveToolboxSheet(
    payload: List<String>?,
    documents: List<PdfDocument>,
): ActiveToolboxSheet? {
    val kind = payload?.firstOrNull() ?: return null
    val docsById = documents.associateBy { it.id }
    return when (kind) {
        "merge" -> {
            val docs = payload.drop(1).mapNotNull { docsById[it] }
            if (docs.isNotEmpty()) ActiveToolboxSheet.Merge(docs) else null
        }
        "split" -> {
            val doc = payload.getOrNull(1)?.let { docsById[it] } ?: return null
            val startWithPicker = payload.getOrNull(2)?.toBooleanStrictOrNull() ?: false
            ActiveToolboxSheet.Split(doc, startWithPicker)
        }
        "compress" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Compress(it) }
        "ocr" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Ocr(it) }
        "convert" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Convert(it) }
        "protect" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Protect(it) }
        "sign" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Sign(it) }
        "image_pdf" -> ActiveToolboxSheet.ImagePdf(payload.drop(1).map { it.toUri() })
        "crop" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Crop(it) }
        "redact" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Redact(it) }
        "watermark" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Watermark(it) }
        else -> null
    }
}

@Stable
class ToolboxSheetHostState(
    initialSheet: ActiveToolboxSheet? = null,
    private val onActiveSheetChanged: ((ActiveToolboxSheet?) -> Unit)? = null,
) {
    var activeSheet: ActiveToolboxSheet? by mutableStateOf(initialSheet)
        private set

    private fun update(sheet: ActiveToolboxSheet?) {
        activeSheet = sheet
        onActiveSheetChanged?.invoke(sheet)
    }

    fun openMerge(docs: List<PdfDocument>) {
        update(ActiveToolboxSheet.Merge(docs))
    }

    fun openSplit(doc: PdfDocument, startWithPagePicker: Boolean = false) {
        update(ActiveToolboxSheet.Split(doc, startWithPagePicker))
    }

    fun openCompress(doc: PdfDocument) {
        update(ActiveToolboxSheet.Compress(doc))
    }

    fun openOcr(doc: PdfDocument) {
        update(ActiveToolboxSheet.Ocr(doc))
    }

    fun openConvert(doc: PdfDocument) {
        update(ActiveToolboxSheet.Convert(doc))
    }

    fun openProtect(doc: PdfDocument) {
        update(ActiveToolboxSheet.Protect(doc))
    }

    fun openSign(doc: PdfDocument) {
        update(ActiveToolboxSheet.Sign(doc))
    }

    fun openImagePdf(initialUris: List<Uri> = emptyList()) {
        update(ActiveToolboxSheet.ImagePdf(initialUris))
    }

    fun openCrop(doc: PdfDocument) {
        update(ActiveToolboxSheet.Crop(doc))
    }

    fun openRedact(doc: PdfDocument) {
        update(ActiveToolboxSheet.Redact(doc))
    }

    fun openWatermark(doc: PdfDocument) {
        update(ActiveToolboxSheet.Watermark(doc))
    }

    internal fun restore(sheet: ActiveToolboxSheet?) {
        activeSheet = sheet
    }

    fun dismiss() {
        update(null)
    }
}

@Composable
fun rememberToolboxSheetHostState(
    documents: List<PdfDocument> = emptyList(),
    libraryLoaded: Boolean = true,
): ToolboxSheetHostState {
    var savedPayload by rememberSaveable(stateSaver = ToolboxPayloadSaver) {
        mutableStateOf<List<String>?>(null)
    }
    val state = remember {
        ToolboxSheetHostState(
            initialSheet = restoreActiveToolboxSheet(savedPayload, documents),
            onActiveSheetChanged = { sheet ->
                savedPayload = serializeActiveToolboxSheet(sheet)
            },
        )
    }
    LaunchedEffect(savedPayload, documents, libraryLoaded) {
        val payload = savedPayload
        if (payload == null) return@LaunchedEffect
        if (state.activeSheet == null) {
            val restored = restoreActiveToolboxSheet(payload, documents)
            if (restored != null) {
                state.restore(restored)
            } else if (libraryLoaded) {
                savedPayload = null
            }
        }
    }
    return state
}

@Composable
fun ToolboxSheetHost(
    state: ToolboxSheetHostState,
    vm: AppViewModel?,
    documents: List<PdfDocument> = emptyList(),
    onOpenDocument: (PdfDocument) -> Unit = {},
    onOpenDocumentWithMode: (PdfDocument, EditorMode) -> Unit = { doc, _ -> onOpenDocument(doc) },
    onCompressCompleted: ((PdfDocument) -> Unit)? = null,
    onProtectCompleted: ((PdfDocument) -> Unit)? = null,
) {
    val resources = LocalResources.current
    val saveConvertedFiles = rememberConvertedFilesSaver(
        onSaved = { count ->
            vm?.notify(
                resources.getQuantityString(
                    R.plurals.viewer_saved_converted_files,
                    count,
                    count,
                ),
            )
        },
        onError = { msg -> vm?.notify(msg) },
    )
    val sheet = state.activeSheet ?: return
    if (vm == null) return

    var isSubmitting by remember(sheet) { mutableStateOf(false) }
    var progress by remember(sheet) { mutableStateOf<Float?>(null) }
    var infoMessage by remember(sheet) { mutableStateOf<String?>(null) }
    var errorMessage by remember(sheet) { mutableStateOf<String?>(null) }
    var activeJob by remember(sheet) { mutableStateOf<Job?>(null) }

    DisposableEffect(sheet) {
        onDispose {
            activeJob?.cancel()
            activeJob = null
        }
    }

    when (sheet) {
        is ActiveToolboxSheet.Merge -> {
            MergeOrderToolboxSheet(
                initialDocs = sheet.initialDocs,
                allLibraryDocs = documents,
                onImportExternalPdfs = { uris, cb -> vm.importExternalUris(uris = uris, onImported = cb) },
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onConfirmMerge = { ordered, title ->
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.mergeDocumentsConfigured(
                        docs = ordered,
                        outputTitle = title,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                    ) { mergedDoc ->
                        activeJob = null
                        isSubmitting = false
                        progress = null
                        if (mergedDoc != null) {
                            state.dismiss()
                        } else {
                            errorMessage = "Could not merge the selected documents. Please try again."
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.Split -> {
            SplitExtractToolboxSheet(
                doc = sheet.doc,
                startWithPagePicker = sheet.startWithPagePicker,
                password = vm.getCachedPassword(sheet.doc.id),
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onSplitRanges = { ranges, single ->
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.splitDocumentByRanges(
                        doc = sheet.doc,
                        ranges = ranges,
                        extractIntoSingleDoc = single,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                    ) { created ->
                        activeJob = null
                        isSubmitting = false
                        progress = null
                        val firstCreated = created.firstOrNull()
                        if (firstCreated != null) {
                            state.dismiss()
                        } else {
                            errorMessage = "Could not save the selected pages. Please try again."
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.Compress -> {
            CompressToolboxSheet(
                doc = sheet.doc,
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                infoMessage = infoMessage,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onCompress = { config, saveAsCopy ->
                    isSubmitting = true
                    progress = 0f
                    infoMessage = null
                    errorMessage = null
                    activeJob = vm.compressDocumentWithConfig(
                        doc = sheet.doc,
                        config = config,
                        saveAsCopy = saveAsCopy,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                        onOutcome = { outcome ->
                            activeJob = null
                            isSubmitting = false
                            progress = null
                            when (outcome) {
                                is CompressionOutcome.Compressed -> {
                                    state.dismiss()
                                    onCompressCompleted?.invoke(outcome.document)
                                }
                                is CompressionOutcome.AlreadyOptimized -> {
                                    infoMessage = outcome.message
                                }
                                CompressionOutcome.Cancelled -> Unit
                                is CompressionOutcome.Failed -> {
                                    errorMessage = outcome.message
                                }
                            }
                        },
                    )
                },
            )
        }

        is ActiveToolboxSheet.Ocr -> {
            var ocrSubmittingAction by remember(sheet) { mutableStateOf(OcrSubmitAction.NONE) }
            OcrToolboxSheet(
                doc = sheet.doc,
                ocrPipeline = vm.ocrPipeline,
                password = vm.getCachedPassword(sheet.doc.id),
                onDismiss = { if (ocrSubmittingAction == OcrSubmitAction.NONE) state.dismiss() },
                submittingAction = ocrSubmittingAction,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    if (ocrSubmittingAction != OcrSubmitAction.NONE) {
                        activeJob?.cancel()
                        activeJob = null
                        ocrSubmittingAction = OcrSubmitAction.NONE
                        progress = null
                    } else {
                        state.dismiss()
                    }
                },
                dismissOnSubmit = false,
                onEmbedSearchablePdfWithCopy = { res, saveAsCopy ->
                    ocrSubmittingAction = OcrSubmitAction.EMBED_PDF
                    progress = 0f
                    errorMessage = null
                    activeJob = vm.embedOcrLayerAsync(
                        doc = sheet.doc,
                        ocrResult = res,
                        saveAsCopy = saveAsCopy,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            ocrSubmittingAction = OcrSubmitAction.NONE
                            progress = null
                        },
                    ) { updated ->
                        activeJob = null
                        ocrSubmittingAction = OcrSubmitAction.NONE
                        progress = null
                        if (updated != null) {
                            state.dismiss()
                            onOpenDocumentWithMode(updated, EditorMode.Read)
                        } else {
                            errorMessage = "Could not make this PDF searchable. Please try again."
                        }
                    }
                },
                onExportDocxResultWithSaveOption = { res, _ ->
                    ocrSubmittingAction = OcrSubmitAction.EXPORT_DOCX
                    progress = 0f
                    errorMessage = null
                    activeJob = vm.exportOcrResultAsync(
                        doc = sheet.doc,
                        ocrResult = res,
                        formatKey = "docx",
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            ocrSubmittingAction = OcrSubmitAction.NONE
                            progress = null
                        },
                        onExportReady = { files, mime ->
                            activeJob = null
                            ocrSubmittingAction = OcrSubmitAction.NONE
                            progress = null
                            state.dismiss()
                            saveConvertedFiles(files, mime)
                        },
                        onError = { err ->
                            activeJob = null
                            ocrSubmittingAction = OcrSubmitAction.NONE
                            progress = null
                            errorMessage = err
                        },
                    )
                },
                onExportTxtResultWithSaveOption = { res, _ ->
                    ocrSubmittingAction = OcrSubmitAction.EXPORT_TXT
                    progress = 0f
                    errorMessage = null
                    activeJob = vm.exportOcrResultAsync(
                        doc = sheet.doc,
                        ocrResult = res,
                        formatKey = "txt",
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            ocrSubmittingAction = OcrSubmitAction.NONE
                            progress = null
                        },
                        onExportReady = { files, mime ->
                            activeJob = null
                            ocrSubmittingAction = OcrSubmitAction.NONE
                            progress = null
                            state.dismiss()
                            saveConvertedFiles(files, mime)
                        },
                        onError = { err ->
                            activeJob = null
                            ocrSubmittingAction = OcrSubmitAction.NONE
                            progress = null
                            errorMessage = err
                        },
                    )
                },
                onNotify = vm::notify,
            )
        }

        is ActiveToolboxSheet.Convert -> {
            ConvertToolboxSheet(
                doc = sheet.doc,
                password = vm.getCachedPassword(sheet.doc.id),
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onConvertPages = { formatKey, dpi, saveAsCopy, _, pageIndices ->
                    isSubmitting = true
                    progress = 0f
                    errorMessage = null
                    activeJob = vm.convertDocumentAsync(
                        doc = sheet.doc,
                        formatKey = formatKey,
                        dpi = dpi,
                        saveAsCopy = saveAsCopy,
                        pageIndices = pageIndices,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                        onExportReady = { files, mime ->
                            activeJob = null
                            isSubmitting = false
                            progress = null
                            state.dismiss()
                            saveConvertedFiles(files, mime)
                        },
                        onFlattenComplete = { updated ->
                            activeJob = null
                            isSubmitting = false
                            progress = null
                            if (updated != null) {
                                state.dismiss()
                                onOpenDocumentWithMode(updated, EditorMode.Read)
                            } else {
                                errorMessage = "Could not lock edits on this document. Please try again."
                            }
                        },
                        onError = { err ->
                            activeJob = null
                            isSubmitting = false
                            progress = null
                            errorMessage = err
                        },
                    )
                },
            )
        }

        is ActiveToolboxSheet.Protect -> {
            ProtectDocumentSheet(
                docName = sheet.doc.name,
                isAlreadyProtected = sheet.doc.isEncrypted,
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onRemovePassword = {
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.removePasswordFromDocumentAsync(
                        doc = sheet.doc,
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                        onComplete = { updated ->
                            activeJob = null
                            isSubmitting = false
                            progress = null
                            if (updated != null) {
                                state.dismiss()
                                onProtectCompleted?.invoke(updated)
                            } else {
                                errorMessage = resources.getString(R.string.vm_password_remove_failed)
                            }
                        },
                    )
                },
                onProtect = { config, saveAsCopy ->
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.protectDocumentAsync(
                        doc = sheet.doc,
                        config = config,
                        saveAsCopy = saveAsCopy,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                        onComplete = { updated ->
                            activeJob = null
                            isSubmitting = false
                            progress = null
                            if (updated != null) {
                                state.dismiss()
                                onProtectCompleted?.invoke(updated)
                            } else {
                                errorMessage = "Could not lock this document. Please try again."
                            }
                        },
                    )
                },
            )
        }

        is ActiveToolboxSheet.Sign -> {
            DigitalSignToolboxSheet(
                doc = sheet.doc,
                password = vm.getCachedPassword(sheet.doc.id),
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onCertifyDocumentWithCopy = { certConfig, saveAsCopy ->
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.signDocumentWithCertAsync(
                        doc = sheet.doc,
                        config = certConfig,
                        saveAsCopy = saveAsCopy,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                    ) { updated ->
                        activeJob = null
                        isSubmitting = false
                        progress = null
                        if (updated != null) {
                            state.dismiss()
                            onOpenDocumentWithMode(updated, EditorMode.Read)
                        } else {
                            errorMessage = "Digital signing failed. Verify your certificate and try again."
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.ImagePdf -> {
            ImagePdfToolboxSheet(
                initialUris = sheet.initialUris,
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onCreatePdfFromImages = { uris, title, preset, marginPt ->
                    isSubmitting = true
                    progress = 0f
                    errorMessage = null
                    activeJob = vm.createPdfFromImagesConfigured(
                        uris = uris,
                        title = title,
                        pageSize = preset.rectangle,
                        marginPt = marginPt,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                    ) { newDoc ->
                        activeJob = null
                        isSubmitting = false
                        progress = null
                        if (newDoc != null) {
                            state.dismiss()
                        } else {
                            errorMessage = "Could not create a PDF from the selected images."
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.Crop -> {
            val editorState by vm.editor.collectAsStateWithLifecycle()
            val activeCropSession = remember(sheet.doc.id, editorState.doc?.id, editorState.dirty, editorState.session) {
                if (editorState.doc?.id == sheet.doc.id && !editorState.dirty) {
                    editorState.session?.takeUnless { it.isSessionClosed }
                } else {
                    null
                }
            }
            CropToolFullScreenDialog(
                doc = sheet.doc,
                password = vm.getCachedPassword(sheet.doc.id),
                activeSession = activeCropSession,
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isApplying = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onApplyPerPage = { cropBoxesByPage, saveAsCopy ->
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.cropDocumentPerPage(
                        doc = sheet.doc,
                        cropBoxesByPage = cropBoxesByPage,
                        saveAsCopy = saveAsCopy,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                    ) { updated ->
                        activeJob = null
                        isSubmitting = false
                        progress = null
                        if (updated != null) {
                            state.dismiss()
                            onOpenDocumentWithMode(updated, EditorMode.Read)
                        } else {
                            errorMessage = "Could not apply crop to this document. Please try again."
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.Redact -> {
            RedactToolboxSheet(
                doc = sheet.doc,
                pdfOps = vm.pdfOps,
                extractBlocks = { vm.extractRedactionTextBlocksForDocument(sheet.doc) },
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onScrubPatternsWithPrecomputed = { regexes, query, saveAsCopy, precomputedMatches ->
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.redactDocumentByPatternsAsync(
                        doc = sheet.doc,
                        regexes = regexes,
                        customQuery = query,
                        saveAsCopy = saveAsCopy,
                        precomputedMatches = precomputedMatches,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                    ) { count, updated ->
                        activeJob = null
                        isSubmitting = false
                        progress = null
                        if (count > 0 && updated != null) {
                            state.dismiss()
                            onOpenDocumentWithMode(updated, EditorMode.Read)
                        } else {
                            errorMessage = "Could not redact the matched patterns. Please try again."
                        }
                    }
                },
                onOpenInteractiveRedact = {
                    state.dismiss()
                    vm.setEditTool(EditTool.Redact)
                    onOpenDocumentWithMode(sheet.doc, EditorMode.Edit)
                },
            )
        }

        is ActiveToolboxSheet.Watermark -> {
            WatermarkBatesToolboxSheet(
                doc = sheet.doc,
                pdfOps = vm.pdfOps,
                password = vm.getCachedPassword(sheet.doc.id),
                onDismiss = { if (!isSubmitting) state.dismiss() },
                isSubmitting = isSubmitting,
                progress = progress,
                errorMessage = errorMessage,
                onCancel = {
                    activeJob?.cancel()
                    activeJob = null
                    isSubmitting = false
                    progress = null
                },
                dismissOnSubmit = false,
                onApplyWatermarkWithCopy = { wmConfig, saveAsCopy ->
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.applyWatermarkAsync(
                        doc = sheet.doc,
                        config = wmConfig,
                        saveAsCopy = saveAsCopy,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                    ) { updated ->
                        activeJob = null
                        isSubmitting = false
                        progress = null
                        if (updated != null) {
                            state.dismiss()
                            onOpenDocumentWithMode(updated, EditorMode.Read)
                        } else {
                            errorMessage = "Could not apply watermark. Please try again."
                        }
                    }
                },
                onApplyBatesWithCopy = { batesConfig, saveAsCopy ->
                    isSubmitting = true
                    progress = null
                    errorMessage = null
                    activeJob = vm.applyBatesToDocument(
                        doc = sheet.doc,
                        config = batesConfig,
                        saveAsCopy = saveAsCopy,
                        onProgress = { progress = it },
                        onCancelled = {
                            activeJob = null
                            isSubmitting = false
                            progress = null
                        },
                    ) { updated ->
                        activeJob = null
                        isSubmitting = false
                        progress = null
                        if (updated != null) {
                            state.dismiss()
                            onOpenDocumentWithMode(updated, EditorMode.Read)
                        } else {
                            errorMessage = "Could not add page numbering. Please try again."
                        }
                    }
                },
            )
        }
    }
}
