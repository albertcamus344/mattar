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
import com.mattar.app.pdf.PdfDocumentSession
import kotlinx.coroutines.Job
import java.io.File

sealed interface ActiveToolboxSheet {
    data class Merge(val initialDocs: List<PdfDocument>) : ActiveToolboxSheet

    data class Split(val doc: PdfDocument, val startWithPagePicker: Boolean) : ActiveToolboxSheet

    data class Compress(val doc: PdfDocument) : ActiveToolboxSheet

    data class Ocr(val doc: PdfDocument) : ActiveToolboxSheet

    data class Convert(val doc: PdfDocument) : ActiveToolboxSheet

    data class Protect(val doc: PdfDocument) : ActiveToolboxSheet

    data class Unlock(val doc: PdfDocument) : ActiveToolboxSheet

    data class Sign(val doc: PdfDocument) : ActiveToolboxSheet

    data class ImagePdf(val initialUris: List<Uri> = emptyList()) : ActiveToolboxSheet

    data class Crop(val doc: PdfDocument) : ActiveToolboxSheet

    data class Redact(val doc: PdfDocument) : ActiveToolboxSheet

    data class Watermark(val doc: PdfDocument) : ActiveToolboxSheet
}

data class ViewerToolboxConfig(
    val currentPageIndex: Int = 0,
    val previewPdfFile: File? = null,
    val activeSession: PdfDocumentSession? = null,
    val showSaveDestinationToggle: Boolean = false,
    val showFlattenCopyToggle: Boolean = false,
    val onCropCompleted: ((PdfDocument) -> Unit)? = null,
    val onProtectCompleted: ((PdfDocument) -> Unit)? = null,
    val onFlattenCompleted: (() -> Unit)? = null,
    val onWatermarkCompleted: (() -> Unit)? = null,
)

@Stable
class ToolOperationController {
    var isSubmitting: Boolean by mutableStateOf(false)
        private set
    var progress: Float? by mutableStateOf(null)
        private set
    var infoMessage: String? by mutableStateOf(null)
        private set
    var errorMessage: String? by mutableStateOf(null)
        private set
    var activeJob: Job? by mutableStateOf(null)
        private set

    fun start(initialProgress: Float? = null, launch: () -> Job) {
        activeJob?.cancel()
        isSubmitting = true
        progress = initialProgress
        infoMessage = null
        errorMessage = null
        activeJob = launch()
    }

    fun updateProgress(value: Float?) {
        if (isSubmitting) {
            progress = value
        }
    }

    fun onCancelled() {
        activeJob = null
        isSubmitting = false
        progress = null
    }

    fun cancel() {
        activeJob?.cancel()
        onCancelled()
    }

    fun completeSuccess() {
        activeJob = null
        isSubmitting = false
        progress = null
    }

    fun completeInfo(message: String) {
        activeJob = null
        isSubmitting = false
        progress = null
        infoMessage = message
    }

    fun completeError(message: String) {
        activeJob = null
        isSubmitting = false
        progress = null
        errorMessage = message
    }
}

@Composable
fun rememberToolOperationController(key: Any?): ToolOperationController {
    val controller = remember(key) { ToolOperationController() }
    DisposableEffect(controller) {
        onDispose {
            controller.cancel()
        }
    }
    return controller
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
        is ActiveToolboxSheet.Unlock -> listOf("unlock", sheet.doc.id)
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
        "unlock" -> payload.getOrNull(1)?.let { docsById[it] }?.let { ActiveToolboxSheet.Unlock(it) }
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

    fun openUnlock(doc: PdfDocument) {
        update(ActiveToolboxSheet.Unlock(doc))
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
    viewerConfig: ViewerToolboxConfig? = null,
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

    val controller = rememberToolOperationController(sheet)

    when (sheet) {
        is ActiveToolboxSheet.Merge -> {
            MergeOrderToolboxSheet(
                initialDocs = sheet.initialDocs,
                allLibraryDocs = documents,
                onImportExternalPdfs = { uris, cb -> vm.importExternalUris(uris = uris, onImported = cb) },
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onConfirmMerge = { ordered, title ->
                    controller.start {
                        vm.mergeDocumentsConfigured(
                            docs = ordered,
                            outputTitle = title,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                        ) { mergedDoc ->
                            if (mergedDoc != null) {
                                controller.completeSuccess()
                                state.dismiss()
                            } else {
                                controller.completeError("Could not merge the selected documents. Please try again.")
                            }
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
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onSplitRanges = { ranges, single ->
                    controller.start {
                        vm.splitDocumentByRanges(
                            doc = sheet.doc,
                            ranges = ranges,
                            extractIntoSingleDoc = single,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                        ) { created ->
                            val firstCreated = created.firstOrNull()
                            if (firstCreated != null) {
                                controller.completeSuccess()
                                state.dismiss()
                            } else {
                                controller.completeError("Could not save the selected pages. Please try again.")
                            }
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.Compress -> {
            CompressToolboxSheet(
                doc = sheet.doc,
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                infoMessage = controller.infoMessage,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onCompress = { config, saveAsCopy ->
                    controller.start(initialProgress = 0f) {
                        vm.compressDocumentWithConfig(
                            doc = sheet.doc,
                            config = config,
                            saveAsCopy = saveAsCopy,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                            onOutcome = { outcome ->
                                when (outcome) {
                                    is CompressionOutcome.Compressed -> {
                                        controller.completeSuccess()
                                        state.dismiss()
                                        onCompressCompleted?.invoke(outcome.document)
                                    }
                                    is CompressionOutcome.AlreadyOptimized -> {
                                        controller.completeInfo(outcome.message)
                                    }
                                    CompressionOutcome.Cancelled -> controller.onCancelled()
                                    is CompressionOutcome.Failed -> {
                                        controller.completeError(outcome.message)
                                    }
                                }
                            },
                        )
                    }
                },
            )
        }

        is ActiveToolboxSheet.Ocr -> {
            var ocrSubmittingAction by remember(sheet) { mutableStateOf(OcrSubmitAction.NONE) }
            OcrToolboxSheet(
                doc = sheet.doc,
                ocrPipeline = vm.ocrPipeline,
                password = vm.getCachedPassword(sheet.doc.id),
                onDismiss = { if (ocrSubmittingAction == OcrSubmitAction.NONE && !controller.isSubmitting) state.dismiss() },
                submittingAction = ocrSubmittingAction,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = {
                    if (ocrSubmittingAction != OcrSubmitAction.NONE || controller.isSubmitting) {
                        controller.cancel()
                        ocrSubmittingAction = OcrSubmitAction.NONE
                    } else {
                        state.dismiss()
                    }
                },
                dismissOnSubmit = false,
                onEmbedSearchablePdfWithCopy = { res, saveAsCopy ->
                    ocrSubmittingAction = OcrSubmitAction.EMBED_PDF
                    controller.start(initialProgress = 0f) {
                        vm.embedOcrLayerAsync(
                            doc = sheet.doc,
                            ocrResult = res,
                            saveAsCopy = saveAsCopy,
                            onProgress = controller::updateProgress,
                            onCancelled = {
                                ocrSubmittingAction = OcrSubmitAction.NONE
                                controller.onCancelled()
                            },
                        ) { updated ->
                            ocrSubmittingAction = OcrSubmitAction.NONE
                            if (updated != null) {
                                controller.completeSuccess()
                                state.dismiss()
                                onOpenDocumentWithMode(updated, EditorMode.Read)
                            } else {
                                controller.completeError("Could not make this PDF searchable. Please try again.")
                            }
                        }
                    }
                },
                onExportDocxResultWithSaveOption = { res, _ ->
                    ocrSubmittingAction = OcrSubmitAction.EXPORT_DOCX
                    controller.start(initialProgress = 0f) {
                        vm.exportOcrResultAsync(
                            doc = sheet.doc,
                            ocrResult = res,
                            formatKey = "docx",
                            onProgress = controller::updateProgress,
                            onCancelled = {
                                ocrSubmittingAction = OcrSubmitAction.NONE
                                controller.onCancelled()
                            },
                            onExportReady = { files, mime ->
                                ocrSubmittingAction = OcrSubmitAction.NONE
                                controller.completeSuccess()
                                state.dismiss()
                                saveConvertedFiles(files, mime)
                            },
                            onError = { err ->
                                ocrSubmittingAction = OcrSubmitAction.NONE
                                controller.completeError(err)
                            },
                        )
                    }
                },
                onExportTxtResultWithSaveOption = { res, _ ->
                    ocrSubmittingAction = OcrSubmitAction.EXPORT_TXT
                    controller.start(initialProgress = 0f) {
                        vm.exportOcrResultAsync(
                            doc = sheet.doc,
                            ocrResult = res,
                            formatKey = "txt",
                            onProgress = controller::updateProgress,
                            onCancelled = {
                                ocrSubmittingAction = OcrSubmitAction.NONE
                                controller.onCancelled()
                            },
                            onExportReady = { files, mime ->
                                ocrSubmittingAction = OcrSubmitAction.NONE
                                controller.completeSuccess()
                                state.dismiss()
                                saveConvertedFiles(files, mime)
                            },
                            onError = { err ->
                                ocrSubmittingAction = OcrSubmitAction.NONE
                                controller.completeError(err)
                            },
                        )
                    }
                },
                onNotify = vm::notify,
            )
        }

        is ActiveToolboxSheet.Convert -> {
            ConvertToolboxSheet(
                doc = sheet.doc,
                password = vm.getCachedPassword(sheet.doc.id),
                currentPageIndex = viewerConfig?.currentPageIndex,
                previewPdfFile = viewerConfig?.previewPdfFile,
                showFlattenCopyToggle = viewerConfig?.showFlattenCopyToggle ?: true,
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onConvertPages = { formatKey, dpi, saveAsCopy, _, pageIndices ->
                    if (viewerConfig != null && formatKey == "flatten") {
                        controller.start {
                            vm.flattenCurrentDocument(
                                onProgress = controller::updateProgress,
                                onCancelled = controller::onCancelled,
                                onComplete = { ok ->
                                    if (ok) {
                                        controller.completeSuccess()
                                        state.dismiss()
                                        viewerConfig.onFlattenCompleted?.invoke()
                                    } else {
                                        controller.completeError("Could not lock edits on this document. Please try again.")
                                    }
                                },
                            )
                        }
                    } else {
                        controller.start(initialProgress = 0f) {
                            vm.convertDocumentAsync(
                                doc = sheet.doc,
                                formatKey = formatKey,
                                dpi = dpi,
                                saveAsCopy = saveAsCopy,
                                pageIndices = pageIndices,
                                onProgress = controller::updateProgress,
                                onCancelled = controller::onCancelled,
                                onExportReady = { files, mime ->
                                    controller.completeSuccess()
                                    state.dismiss()
                                    saveConvertedFiles(files, mime)
                                },
                                onFlattenComplete = { updated ->
                                    if (updated != null) {
                                        controller.completeSuccess()
                                        state.dismiss()
                                        onOpenDocumentWithMode(updated, EditorMode.Read)
                                    } else {
                                        controller.completeError("Could not lock edits on this document. Please try again.")
                                    }
                                },
                                onError = { err ->
                                    controller.completeError(err)
                                },
                            )
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.Protect -> {
            val onProtectDone = viewerConfig?.onProtectCompleted ?: onProtectCompleted
            ProtectDocumentSheet(
                docName = sheet.doc.name,
                isAlreadyProtected = sheet.doc.isEncrypted,
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onRemovePassword = {
                    controller.start {
                        vm.removePasswordFromDocumentAsync(
                            doc = sheet.doc,
                            saveAsCopy = false,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                            onComplete = { updated ->
                                if (updated != null) {
                                    controller.completeSuccess()
                                    state.dismiss()
                                    onProtectDone?.invoke(updated)
                                } else {
                                    controller.completeError(resources.getString(R.string.vm_password_remove_failed))
                                }
                            },
                        )
                    }
                },
                onProtect = { config, saveAsCopy ->
                    controller.start {
                        vm.protectDocumentAsync(
                            doc = sheet.doc,
                            config = config,
                            saveAsCopy = saveAsCopy,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                            onComplete = { updated ->
                                if (updated != null) {
                                    controller.completeSuccess()
                                    state.dismiss()
                                    onProtectDone?.invoke(updated)
                                } else {
                                    controller.completeError("Could not lock this document. Please try again.")
                                }
                            },
                        )
                    }
                },
            )
        }

        is ActiveToolboxSheet.Unlock -> {
            val onUnlockDone = viewerConfig?.onProtectCompleted ?: onProtectCompleted
            UnlockDocumentSheet(
                doc = sheet.doc,
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onUnlock = { saveAsCopy ->
                    controller.start {
                        vm.removePasswordFromDocumentAsync(
                            doc = sheet.doc,
                            saveAsCopy = saveAsCopy,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                            onComplete = { updated ->
                                if (updated != null) {
                                    controller.completeSuccess()
                                    state.dismiss()
                                    if (onUnlockDone != null) {
                                        onUnlockDone(updated)
                                    } else {
                                        onOpenDocumentWithMode(updated, EditorMode.Read)
                                    }
                                } else {
                                    controller.completeError(resources.getString(R.string.vm_password_remove_failed))
                                }
                            },
                        )
                    }
                },
            )
        }

        is ActiveToolboxSheet.Sign -> {
            DigitalSignToolboxSheet(
                doc = sheet.doc,
                password = vm.getCachedPassword(sheet.doc.id),
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onCertifyDocumentWithCopy = { certConfig, saveAsCopy ->
                    controller.start {
                        vm.signDocumentWithCertAsync(
                            doc = sheet.doc,
                            config = certConfig,
                            saveAsCopy = saveAsCopy,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                        ) { updated ->
                            if (updated != null) {
                                controller.completeSuccess()
                                state.dismiss()
                                onOpenDocumentWithMode(updated, EditorMode.Read)
                            } else {
                                controller.completeError("Digital signing failed. Verify your certificate and try again.")
                            }
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.ImagePdf -> {
            ImagePdfToolboxSheet(
                initialUris = sheet.initialUris,
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onCreatePdfFromImages = { uris, title, preset, marginPt ->
                    controller.start(initialProgress = 0f) {
                        vm.createPdfFromImagesConfigured(
                            uris = uris,
                            title = title,
                            pageSize = preset.rectangle,
                            marginPt = marginPt,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                        ) { newDoc ->
                            if (newDoc != null) {
                                controller.completeSuccess()
                                state.dismiss()
                            } else {
                                controller.completeError("Could not create a PDF from the selected images.")
                            }
                        }
                    }
                },
            )
        }

        is ActiveToolboxSheet.Crop -> {
            val editorState by vm.editor.collectAsStateWithLifecycle()
            val activeCropSession = viewerConfig?.activeSession ?: remember(
                sheet.doc.id,
                editorState.doc?.id,
                editorState.dirty,
                editorState.session,
            ) {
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
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isApplying = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onApplyPerPage = { cropBoxesByPage, saveAsCopy ->
                    controller.start {
                        vm.cropDocumentPerPage(
                            doc = sheet.doc,
                            cropBoxesByPage = cropBoxesByPage,
                            saveAsCopy = saveAsCopy,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                        ) { updated ->
                            if (updated != null) {
                                controller.completeSuccess()
                                state.dismiss()
                                if (viewerConfig?.onCropCompleted != null) {
                                    viewerConfig.onCropCompleted.invoke(updated)
                                } else {
                                    onOpenDocumentWithMode(updated, EditorMode.Read)
                                }
                            } else {
                                controller.completeError("Could not apply crop to this document. Please try again.")
                            }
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
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onScrubPatternsWithPrecomputed = { regexes, query, saveAsCopy, precomputedMatches ->
                    controller.start {
                        vm.redactDocumentByPatternsAsync(
                            doc = sheet.doc,
                            regexes = regexes,
                            customQuery = query,
                            saveAsCopy = saveAsCopy,
                            precomputedMatches = precomputedMatches,
                            onProgress = controller::updateProgress,
                            onCancelled = controller::onCancelled,
                        ) { count, updated ->
                            if (count > 0 && updated != null) {
                                controller.completeSuccess()
                                state.dismiss()
                                onOpenDocumentWithMode(updated, EditorMode.Read)
                            } else {
                                controller.completeError("Could not redact the matched patterns. Please try again.")
                            }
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
                showSaveDestinationToggle = viewerConfig?.showSaveDestinationToggle ?: true,
                onDismiss = { if (!controller.isSubmitting) state.dismiss() },
                isSubmitting = controller.isSubmitting,
                progress = controller.progress,
                errorMessage = controller.errorMessage,
                onCancel = controller::cancel,
                dismissOnSubmit = false,
                onApplyWatermark = { wmConfig ->
                    if (viewerConfig != null) {
                        controller.start {
                            vm.addWatermark(
                                config = wmConfig,
                                onProgress = controller::updateProgress,
                                onCancelled = controller::onCancelled,
                                onComplete = { ok ->
                                    if (ok) {
                                        controller.completeSuccess()
                                        state.dismiss()
                                        viewerConfig.onWatermarkCompleted?.invoke()
                                    } else {
                                        controller.completeError("Could not apply watermark. Please try again.")
                                    }
                                },
                            )
                        }
                    }
                },
                onApplyBates = { batesConfig ->
                    if (viewerConfig != null) {
                        controller.start {
                            vm.addBatesNumberingInEditor(
                                config = batesConfig,
                                onProgress = controller::updateProgress,
                                onCancelled = controller::onCancelled,
                                onComplete = { ok ->
                                    if (ok) {
                                        controller.completeSuccess()
                                        state.dismiss()
                                        viewerConfig.onWatermarkCompleted?.invoke()
                                    } else {
                                        controller.completeError("Could not add page numbering. Please try again.")
                                    }
                                },
                            )
                        }
                    }
                },
                onApplyWatermarkWithCopy = if (viewerConfig == null) {
                    { wmConfig, saveAsCopy ->
                        controller.start {
                            vm.applyWatermarkAsync(
                                doc = sheet.doc,
                                config = wmConfig,
                                saveAsCopy = saveAsCopy,
                                onProgress = controller::updateProgress,
                                onCancelled = controller::onCancelled,
                            ) { updated ->
                                if (updated != null) {
                                    controller.completeSuccess()
                                    state.dismiss()
                                    onOpenDocumentWithMode(updated, EditorMode.Read)
                                } else {
                                    controller.completeError("Could not apply watermark. Please try again.")
                                }
                            }
                        }
                    }
                } else {
                    null
                },
                onApplyBatesWithCopy = if (viewerConfig == null) {
                    { batesConfig, saveAsCopy ->
                        controller.start {
                            vm.applyBatesToDocument(
                                doc = sheet.doc,
                                config = batesConfig,
                                saveAsCopy = saveAsCopy,
                                onProgress = controller::updateProgress,
                                onCancelled = controller::onCancelled,
                            ) { updated ->
                                if (updated != null) {
                                    controller.completeSuccess()
                                    state.dismiss()
                                    onOpenDocumentWithMode(updated, EditorMode.Read)
                                } else {
                                    controller.completeError("Could not add page numbering. Please try again.")
                                }
                            }
                        }
                    }
                } else {
                    null
                },
            )
        }
    }
}
