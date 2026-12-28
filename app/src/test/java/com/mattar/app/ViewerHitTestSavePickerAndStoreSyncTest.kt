package com.mattar.app

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.data.DocumentStore
import com.mattar.app.features.AppViewModel
import com.mattar.app.features.create.scanner.DocumentQuad
import com.mattar.app.features.create.scanner.LiveDetectionSnapshot
import com.mattar.app.features.create.scanner.NormalizedPoint
import com.mattar.app.features.create.scanner.PageDetectionResult
import com.mattar.app.features.create.scanner.computeCapturedFlyCardSize
import com.mattar.app.features.viewer.PageHitTarget
import com.mattar.app.features.viewer.StickyNoteSheet
import com.mattar.app.features.viewer.collectPageHitStack
import com.mattar.app.features.viewer.computeFloatingPillPlacement
import com.mattar.app.features.viewer.shouldPromptDestinationOnSave
import com.mattar.app.model.AnnotateTool
import com.mattar.app.model.EditTool
import com.mattar.app.model.EditorMode
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PageTemplate
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextBlock
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfVectorBlock
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.mattar.app.model.TextMarkupType
import com.mattar.app.pdf.PdfDocumentOperations
import com.mattar.app.pdf.TiledPageLayout
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerHitTestSavePickerAndStoreSyncTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun collectPageHitStack_ordersOverlappingLayersTopToBottomAndRespectsToolFilters() {
        val stamp = PdfStampAnnotation("st1", 0, 100f, 100f, 80f, 40f, StampType.APPROVED)
        val shape = PdfShapeAnnotation("sh1", 0, ShapeType.Rectangle, 90f, 90f, 100f, 80f)
        val ink = PdfInkAnnotation(
            "ik1",
            0,
            listOf(InkPath(listOf(InkPoint(100f, 100f), InkPoint(160f, 140f)), color = 0xFF0000FF.toInt(), strokeWidth = 2f)),
        )
        val markup = PdfTextMarkupAnnotation(
            id = "mk1",
            pageIndex = 0,
            type = TextMarkupType.HIGHLIGHT,
            x = 100f,
            y = 105f,
            width = 80f,
            height = 20f,
            color = 0xFFFFEB3B.toInt(),
        )
        val image = PdfImageBlock("im1", 0, "Im1", 80f, 80f, 120f, 100f)
        val text = PdfTextBlock("tx1", 0, "Hello", 95f, 95f, 90f, 40f, 12f, "Helvetica", lineCount = 1)
        val vector = PdfVectorBlock(
            id = "vc1",
            pageIndex = 0,
            leftPt = 70f,
            topPt = 70f,
            rightPt = 230f,
            bottomPt = 210f,
            fillColorArgb = 0xFFCCCCCC.toInt(),
            strokeColorArgb = null,
            strokeWidthPt = 0f,
        )

        val selectStack = collectPageHitStack(
            ptX = 120f,
            ptY = 115f,
            minHitSizePt = 10f,
            mode = EditorMode.Edit,
            editTool = EditTool.Select,
            annotateTool = AnnotateTool.Select,
            hasNewTextDraft = false,
            stamps = listOf(stamp),
            shapes = listOf(shape),
            inks = listOf(ink),
            markups = listOf(markup),
            nonBackdropImages = listOf(image),
            textBlocks = listOf(text),
            nonBackdropVectors = listOf(vector),
        )
        assertEquals(
            listOf(
                "stamp:st1",
                "shape:sh1",
                "ink:ik1",
                "markup:mk1",
                "image:im1",
                "text:tx1",
                "vector:vc1",
            ),
            selectStack.map { it.key },
        )
        assertTrue(selectStack.first() is PageHitTarget.Stamp)

        val annotateStack = collectPageHitStack(
            ptX = 120f,
            ptY = 115f,
            minHitSizePt = 10f,
            mode = EditorMode.Annotate,
            editTool = EditTool.Select,
            annotateTool = AnnotateTool.Select,
            hasNewTextDraft = false,
            stamps = listOf(stamp),
            shapes = listOf(shape),
            inks = listOf(ink),
            markups = listOf(markup),
            nonBackdropImages = listOf(image),
            textBlocks = listOf(text),
            nonBackdropVectors = listOf(vector),
        )
        assertEquals(
            listOf("stamp:st1", "shape:sh1", "ink:ik1", "markup:mk1"),
            annotateStack.map { it.key },
        )

        val redactStack = collectPageHitStack(
            ptX = 120f,
            ptY = 115f,
            minHitSizePt = 10f,
            mode = EditorMode.Edit,
            editTool = EditTool.Redact,
            annotateTool = AnnotateTool.Select,
            hasNewTextDraft = false,
            nonBackdropImages = listOf(image),
            textBlocks = listOf(text),
            nonBackdropVectors = listOf(vector),
        )
        assertEquals(listOf("text:tx1"), redactStack.map { it.key })
    }

    @Test
    fun computeFloatingPillPlacement_prefersSidePlacementWhenAboveAndBelowDoNotFit() {
        val placement = computeFloatingPillPlacement(
            blockLeftDp = 40f,
            blockTopDp = 12f,
            blockWidthDp = 100f,
            blockHeightDp = 280f,
            pillWidthDp = 140f,
            pillHeightDp = 48f,
            pageWidthDp = 360f,
            pageHeightDp = 304f,
            visibleBoundsDp = Rect(0f, 0f, 360f, 304f),
        )
        assertTrue(
            "Expected pill placed cleanly to the right of tall anchor block, got $placement",
            placement.xDp >= 140f + 10f - 0.5f,
        )
    }

    @Test
    fun scannerFlyCardAndSnapshot_preservePrimaryQuadAndWarpedAspectRatio() {
        val quad = DocumentQuad(
            topLeft = NormalizedPoint(0.1f, 0.1f),
            topRight = NormalizedPoint(0.9f, 0.12f),
            bottomRight = NormalizedPoint(0.88f, 0.9f),
            bottomLeft = NormalizedPoint(0.12f, 0.88f),
        )
        val snapshot = LiveDetectionSnapshot.fromDetection(
            detection = PageDetectionResult(quad = quad, confidence = 0.95f, detected = true),
            capturedAtMs = 1_000L,
        )
        assertEquals(quad, snapshot.freshPrimaryQuadAt(1_200L))
        assertNull(snapshot.freshPrimaryQuadAt(1_600L))
        assertNull(LiveDetectionSnapshot.EMPTY.freshPrimaryQuadAt(1_200L))

        val landscapeSize = computeCapturedFlyCardSize(
            containerWidth = 400.dp,
            containerHeight = 700.dp,
            isSpread = false,
            contentAspect = 1.5f,
        )
        val portraitSize = computeCapturedFlyCardSize(
            containerWidth = 400.dp,
            containerHeight = 700.dp,
            isSpread = false,
            contentAspect = 0.6f,
        )
        assertTrue("Landscape fly card should be wider than tall: $landscapeSize", landscapeSize.width > landscapeSize.height)
        assertTrue("Portrait fly card should be taller than wide: $portraitSize", portraitSize.height > portraitSize.width)
    }

    @Test
    fun stickyNoteAnnotations_roundTripAccuratelyOnRotatedAndCroppedPages() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(app)
        val engine = PdfDocumentOperations(context = app, textBackend = null)

        val rotations = listOf(0, 90, 180, 270)
        for (rotation in rotations) {
            val file = tempFolder.newFile("note_rot_$rotation.pdf")
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle(0f, 0f, 400f, 600f))
                page.cropBox = PDRectangle(20f, 30f, 360f, 540f)
                page.rotation = rotation
                doc.addPage(page)
                doc.save(file)
            }

            val targetX = 95f
            val targetY = 140f
            val note = PdfNoteAnnotation(
                id = "n-$rotation",
                pageIndex = 0,
                x = targetX,
                y = targetY,
                contents = "Pinned note $rotation",
            )
            assertTrue("addNoteAnnotation failed for rotation=$rotation", engine.addNoteAnnotation(file, note))

            val extracted = PDDocument.load(file).use { engine.extractNoteAnnotations(it, setOf(0)) }
            assertEquals("Expected 1 note for rotation=$rotation", 1, extracted.size)
            val placed = extracted.first()
            assertTrue(
                "Expected x≈$targetX for rotation=$rotation, got ${placed.x}",
                abs(placed.x - targetX) <= 1.5f,
            )
            assertTrue(
                "Expected y≈$targetY for rotation=$rotation, got ${placed.y}",
                abs(placed.y - targetY) <= 1.5f,
            )

            val movedX = 210f
            val movedY = 260f
            assertTrue(
                "updateNoteAnnotation failed for rotation=$rotation",
                engine.updateNoteAnnotation(file, placed.copy(x = movedX, y = movedY)),
            )
            val reExtracted = PDDocument.load(file).use { engine.extractNoteAnnotations(it, setOf(0)) }
            assertNotNull(reExtracted.firstOrNull())
            val moved = reExtracted.first()
            assertTrue(
                "Expected moved x≈$movedX for rotation=$rotation, got ${moved.x}",
                abs(moved.x - movedX) <= 1.5f,
            )
            assertTrue(
                "Expected moved y≈$movedY for rotation=$rotation, got ${moved.y}",
                abs(moved.y - movedY) <= 1.5f,
            )
        }
    }

    @Test
    fun stickyNoteSheet_invokesOnSaveBeforeOnDismiss_soPendingCoordinatesSurvive() {
        val events = mutableListOf<String>()
        var savedText: String? = null
        composeRule.setContent {
            StickyNoteSheet(
                existingNote = null,
                onDismiss = { events.add("dismiss") },
                onSave = { text, _ ->
                    savedText = text
                    events.add("save")
                },
            )
        }
        composeRule.onNodeWithText("Note comment").performTextInput("Pinned right here")
        composeRule.onNodeWithText("Save note").performClick()
        composeRule.waitForIdle()
        assertEquals("Pinned right here", savedText)
        assertEquals(listOf("save", "dismiss"), events)
    }

    @Test
    fun tiledPageLayout_usesTighterBucketsStartingAt1_4x() {
        assertEquals(1.4f, TiledPageLayout.TILED_RENDER_MIN_ZOOM, 0.0001f)
        assertEquals(1, TiledPageLayout.quantizeZoomBucket(1.0f))
        assertEquals(1, TiledPageLayout.quantizeZoomBucket(1.39f))
        assertEquals(2, TiledPageLayout.quantizeZoomBucket(1.4f))
        assertEquals(2, TiledPageLayout.quantizeZoomBucket(2.0f))
        assertEquals(3, TiledPageLayout.quantizeZoomBucket(2.5f))
        assertEquals(3, TiledPageLayout.quantizeZoomBucket(3.0f))
        assertEquals(4, TiledPageLayout.quantizeZoomBucket(4.2f))
        assertEquals(6, TiledPageLayout.quantizeZoomBucket(6.0f))
        assertEquals(8, TiledPageLayout.quantizeZoomBucket(8.0f))
    }

    @Test
    fun systemSavePicker_defersPickerForEditorFirstNewFilesAndPromptsOnSave() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(app)
        val vm = AppViewModel(app, bootstrapDispatcher = Dispatchers.Unconfined)

        // 1. Blank/template creation opens straight in the editor without prematurely emitting a picker event
        val created = vm.createTemplateNow(PageTemplate.BLANK, pageCount = 2, customTitle = "Field Notes")
        assertNotNull(created)
        assertNull(created!!.sourceUri)
        val prematureEvent = kotlinx.coroutines.withTimeoutOrNull(150L) { vm.systemSaveEvents.first() }
        assertNull("Creating a blank PDF must not launch the file picker before editing/saving", prematureEvent)

        // 2. Editor-first duplicate (openAfterSave = true) also defers the picker until Save
        val editorCopy = vm.duplicateDocumentNow(created, openAfterSave = true)
        assertNotNull(editorCopy)
        val prematureCopyEvent = kotlinx.coroutines.withTimeoutOrNull(150L) { vm.systemSaveEvents.first() }
        assertNull("Make a copy into editor must not launch the file picker before Save", prematureCopyEvent)

        // 3. Clicking Save on an unlinked file prompts the destination picker; already-linked files save directly
        assertTrue(shouldPromptDestinationOnSave(forceSaveEvenIfClean = true, needsSaveAsFallback = false, sourceUri = null))
        assertTrue(shouldPromptDestinationOnSave(forceSaveEvenIfClean = true, needsSaveAsFallback = false, sourceUri = ""))
        assertFalse(shouldPromptDestinationOnSave(forceSaveEvenIfClean = false, needsSaveAsFallback = false, sourceUri = null))
        assertFalse(shouldPromptDestinationOnSave(forceSaveEvenIfClean = true, needsSaveAsFallback = false, sourceUri = "content://downloads/123"))
        assertTrue(shouldPromptDestinationOnSave(forceSaveEvenIfClean = false, needsSaveAsFallback = true, sourceUri = "content://downloads/123"))

        // 4. Saving via the picked URI writes PDF bytes and links sourceUri on the document
        val destinationFile = tempFolder.newFile("saved_from_picker.pdf")
        var linkedDocResult: com.mattar.app.model.PdfDocument? = null
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        vm.saveDocumentToUri(created, Uri.fromFile(destinationFile)) { linked ->
            linkedDocResult = linked
            done.complete(Unit)
        }
        withTimeout(5_000L) {
            while (!done.isCompleted) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(10L)
            }
        }
        assertNotNull(linkedDocResult)
        assertEquals(Uri.fromFile(destinationFile).toString(), linkedDocResult!!.sourceUri)
        assertArrayEquals(created.file.readBytes(), destinationFile.readBytes())

        // 5. Non-editor duplicate (Files/Home menu) emits a system save request immediately
        val libraryCopy = vm.duplicateDocumentNow(created, openAfterSave = false)
        assertNotNull(libraryCopy)
        val dupSave = withTimeout(5_000L) { vm.systemSaveEvents.first() }
        assertEquals(listOf(libraryCopy!!.id), dupSave.documents.map { it.id })
        assertNull(dupSave.openAfterSave)

        // 6. Multi-range split emits a single multi-file system save request (folder picker)
        val splitDone = kotlinx.coroutines.CompletableDeferred<List<com.mattar.app.model.PdfDocument>>()
        vm.splitDocumentByRanges(created, listOf(0..0, 1..1), extractIntoSingleDoc = false) { parts ->
            splitDone.complete(parts)
        }
        val parts = withTimeout(5_000L) {
            while (!splitDone.isCompleted) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(10L)
            }
            splitDone.await()
        }
        assertEquals(2, parts.size)
        val splitSave = withTimeout(5_000L) { vm.systemSaveEvents.first() }
        assertEquals(parts.map { it.id }, splitSave.documents.map { it.id })
        assertEquals(parts.first().id, splitSave.openAfterSave?.id)
        assertEquals(EditorMode.Read, splitSave.modeAfterSave)
    }

    @Test
    fun multiInstanceDocumentStore_syncsExternalImportAndPreventsStaleOverwrite() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(app)
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val fileA = File(docsDir, "doc-a_Initial.pdf")
        val fileB = File(docsDir, "doc-b_External.pdf")
        val fileC = File(docsDir, "doc-c_External2.pdf")
        listOf(fileA, fileB, fileC).forEach { target ->
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.LETTER))
                doc.save(target)
            }
        }
        val storeA = DocumentStore(app, textBackend = null)
        val storeB = DocumentStore(app, textBackend = null)
        val docA = storeA.registerNewDocument("doc-a", "Initial.pdf", fileA, knownPageCount = 1, isEncrypted = false)
        assertNotNull(docA)
        storeA.bootstrapIndex(forceReload = true)
        assertFalse(storeA.isMetadataStale())

        // Simulate singleTop Task B importing a PDF from Android Files while Task A stays paused.
        val docB = storeB.registerNewDocument("doc-b", "External.pdf", fileB, knownPageCount = 1, isEncrypted = false)
        assertNotNull(docB)
        assertTrue(storeA.isMetadataStale())
        assertTrue(storeA.reloadIfChangedExternally())
        assertTrue(storeA.listDocuments().any { it.id == "doc-b" })
        assertFalse(storeA.isMetadataStale())

        // Simulate a mutation on Task A even before onResume() runs after another import on Task B.
        val docC = storeB.registerNewDocument("doc-c", "External2.pdf", fileC, knownPageCount = 1, isEncrypted = false)
        assertNotNull(docC)
        assertNotNull(storeA.toggleFavorite("doc-a"))
        val afterMutationIds = storeA.listDocuments().map { it.id }.toSet()
        assertTrue("Expected doc-a preserved", "doc-a" in afterMutationIds)
        assertTrue("Expected doc-b preserved", "doc-b" in afterMutationIds)
        assertTrue("Expected doc-c preserved", "doc-c" in afterMutationIds)
    }
}
