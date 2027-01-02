package com.mattar.app.features.create.scanner

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.camera.core.Camera
import androidx.camera.core.ImageCapture
import androidx.camera.view.PreviewView
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.core.content.ContextCompat
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanExportProgress
import com.mattar.app.data.ScannedPageSource
import com.mattar.app.features.create.PendingCaptureUserOverrides
import com.mattar.app.features.create.ScannedPageItem
import com.mattar.app.model.UiText
import com.mattar.app.model.formatFileTimestamp
import kotlinx.coroutines.Job

/**
 * Remembered UI and camera session state holder for [com.mattar.app.features.create.CameraScannerSheet],
 * shared between the viewfinder and review screens.
 */
@Stable
internal class CameraScannerState(
    initialHasCameraPermission: Boolean,
    initialExportOptions: ScanExportOptions,
    initialOutputTitle: String,
    initialDraftSessionId: String = java.util.UUID.randomUUID().toString(),
) {
    var draftSessionId by mutableStateOf(initialDraftSessionId)
    var hasCompletedOrDiscardedSession by mutableStateOf(false)
    var pendingDraftPromptOnEntry by mutableStateOf<ScanDraftSummary?>(null)
    var hasCameraPermission by mutableStateOf(initialHasCameraPermission)
    var isPermissionPermanentlyDenied by mutableStateOf(false)
    var cameraError by mutableStateOf<UiText?>(null)
    var captureError by mutableStateOf<String?>(null)
    var cameraBindAttempt by mutableIntStateOf(0)
    var flashMode by mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO)
    var torchEnabled by mutableStateOf(false)
    var showGrid by mutableStateOf(false)
    var autoScanEnabled by mutableStateOf(true)
    var batchMode by mutableStateOf(true)
    var captureMode by mutableStateOf(ScanCaptureMode.DOCUMENT)
    var idCardState by mutableStateOf(IdCardCaptureState())
    var isCapturing by mutableStateOf(false)

    fun clearPendingIdCardFront(recycleBitmaps: Boolean = true) {
        idCardState = idCardState.reset(recycleBitmaps = recycleBitmaps)
    }

    var isImportingGallery by mutableStateOf(false)
    var galleryImportProgress by mutableStateOf<Pair<Int, Int>?>(null)
    var galleryImportJob by mutableStateOf<Job?>(null)
    var isSavingPdf by mutableStateOf(false)
    var isExportingJpeg by mutableStateOf(false)
    var activeJpegExportJob by mutableStateOf<Job?>(null)
    var isCancellingExport by mutableStateOf(false)
    var activeExportSource by mutableStateOf<ScannedPageSource?>(null)
    var exportProgress by mutableStateOf<ScanExportProgress?>(null)
    var captureFlashAlpha by mutableFloatStateOf(0f)
    var sessionDefaultExportOptions by mutableStateOf(initialExportOptions)
    var exportOptions by mutableStateOf(initialExportOptions)
    var showExportOptionsDialog by mutableStateOf(false)

    val pages = mutableStateListOf<ScannedPageItem>()
    var selectedPageIndex by mutableIntStateOf(0)
    var reviewMode by mutableStateOf(false)
    var retakeTargetPageId by mutableStateOf<String?>(null)
    var viewfinderZoomRatio by mutableFloatStateOf(1f)
    var viewfinderMinZoomRatio by mutableFloatStateOf(1f)
    var viewfinderMaxZoomRatio by mutableFloatStateOf(1f)
    var isPinchZooming by mutableStateOf(false)
    var activeTool by mutableStateOf(ScanEditorTool.FILTERS)
    var compareOriginal by mutableStateOf(false)
    var showRenameDialog by mutableStateOf(false)
    var showDiscardDialog by mutableStateOf(false)
    val snackbarHostState = SnackbarHostState()
    var outputTitle by mutableStateOf(initialOutputTitle)

    var previewSize by mutableStateOf(IntSize.Zero)
    var liveQuad by mutableStateOf(DocumentQuad.DEFAULT_INSET)
    var liveSecondaryQuad by mutableStateOf<DocumentQuad?>(null)
    var liveSpineX by mutableStateOf<Float?>(null)
    var liveDetected by mutableStateOf(false)
    var livePhase by mutableStateOf(AutoScanPhase.SEARCHING)
    var liveStability by mutableFloatStateOf(0f)
    var liveHint by mutableStateOf(ScannerStatusHint.POSITION_PAGE.fallbackText)
    var liveHintKind by mutableStateOf(ScannerStatusHint.POSITION_PAGE)
    var liveIsDuplicate by mutableStateOf(false)
    var showCaptureCheckmark by mutableStateOf(false)
    var flyCardBitmaps by mutableStateOf<List<Bitmap>>(emptyList())
    var flyCardAnimKey by mutableIntStateOf(0)
    var boundCamera by mutableStateOf<Camera?>(null)
    var previewViewRef by mutableStateOf<PreviewView?>(null)
    var focusTapPoint by mutableStateOf<Offset?>(null)
    var focusTapToken by mutableIntStateOf(0)
    val pendingUserOverrides = HashMap<String, PendingCaptureUserOverrides>()

    val isViewfinderActive: Boolean
        get() = hasCameraPermission && cameraError == null && (!reviewMode || pages.isEmpty())
}

@Composable
internal fun rememberCameraScannerState(
    initialExportOptions: ScanExportOptions,
    initialDraftSessionId: String? = null,
): CameraScannerState {
    val context = LocalContext.current
    return remember {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        CameraScannerState(
            initialHasCameraPermission = granted,
            initialExportOptions = initialExportOptions,
            initialOutputTitle = "Scan ${formatFileTimestamp()}.pdf",
            initialDraftSessionId = initialDraftSessionId ?: java.util.UUID.randomUUID().toString(),
        )
    }
}
