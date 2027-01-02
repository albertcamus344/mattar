package com.mattar.app.pdf

import android.content.Context
import android.graphics.Bitmap
import com.mattar.app.features.AppViewModel
import com.mattar.app.model.InkPath
import com.mattar.app.model.InkPoint
import com.mattar.app.model.PdfHighlightAnnotation
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfStrikeoutAnnotation
import com.mattar.app.model.PdfUnderlineAnnotation
import com.mattar.app.model.ShapeType
import com.mattar.app.model.StampType
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EditorMetadataLoaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var contentEngine: PdfBoxContentEngine
    private lateinit var pdfOps: PdfDocumentOperations
    private lateinit var loader: EditorMetadataLoader

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        contentEngine = PdfBoxContentEngine(context)
        pdfOps = PdfDocumentOperations(context)
        loader = EditorMetadataLoader(contentEngine, pdfOps)
    }

    private fun buildRichMultiPageFixture(name: String, pageCount: Int): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            val acroForm = PDAcroForm(doc)
            val dr = PDResources()
            dr.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
            acroForm.defaultResources = dr
            acroForm.defaultAppearance = "/Helv 12 Tf 0 g"
            doc.documentCatalog.acroForm = acroForm

            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            val pdImage = LosslessFactory.createFromImage(doc, bitmap)

            for (p in 0 until pageCount) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)

                PDPageContentStream(doc, page).use { cs ->
                    cs.drawImage(pdImage, 60f + (p % 3) * 15f, 520f, 80f, 80f)
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(60f, 700f)
                    cs.showText("Fixture Page ${p + 1}")
                    cs.endText()
                }

                // Add an AcroForm text field on even pages
                if (p % 2 == 0) {
                    val field = PDTextField(acroForm)
                    field.partialName = "field_page_$p"
                    field.defaultAppearance = "/Helv 12 Tf 0 g"
                    val widget = field.widgets[0]
                    widget.rectangle = PDRectangle(100f, 400f, 180f, 24f)
                    widget.page = page
                    page.annotations.add(widget)
                    acroForm.fields.add(field)
                    field.value = "Value $p"
                }
            }
            doc.save(file)
        }

        // Add ink, shape, and stamp annotations across pages using the production engine methods
        assertTrue(
            pdfOps.addInkAnnotation(
                file,
                PdfInkAnnotation(
                    id = "ink_p0",
                    pageIndex = 0,
                    paths = listOf(
                        InkPath(
                            points = listOf(InkPoint(50f, 120f), InkPoint(120f, 160f), InkPoint(180f, 140f)),
                            color = 0xFF1D4ED8.toInt(),
                            strokeWidth = 3.5f,
                            isHighlighter = false,
                            opacity = 1f,
                        ),
                    ),
                ),
            ),
        )
        if (pageCount > 1) {
            assertTrue(
                pdfOps.addInkAnnotation(
                    file,
                    PdfInkAnnotation(
                        id = "ink_p1_hl",
                        pageIndex = 1,
                        paths = listOf(
                            InkPath(
                                points = listOf(InkPoint(40f, 200f), InkPoint(220f, 200f)),
                                color = 0xFFFFEB3B.toInt(),
                                strokeWidth = 14f,
                                isHighlighter = true,
                                opacity = 0.4f,
                            ),
                        ),
                    ),
                ),
            )
        }

        assertTrue(
            pdfOps.addShapeAnnotation(
                file,
                PdfShapeAnnotation(
                    id = "shape_rect_p0",
                    pageIndex = 0,
                    type = ShapeType.Rectangle,
                    x = 80f,
                    y = 240f,
                    width = 140f,
                    height = 60f,
                    strokeColor = 0xFFDC2626.toInt(),
                    fillColor = 0x33DC2626,
                    strokeWidth = 2.5f,
                ),
            ),
        )
        assertTrue(
            pdfOps.addShapeAnnotation(
                file,
                PdfShapeAnnotation(
                    id = "shape_arrow_last",
                    pageIndex = pageCount - 1,
                    type = ShapeType.Arrow,
                    x = 100f,
                    y = 300f,
                    width = 120f,
                    height = 40f,
                    strokeColor = 0xFF059669.toInt(),
                    fillColor = null,
                    strokeWidth = 3f,
                ),
            ),
        )

        assertTrue(
            pdfOps.addStampAnnotation(
                file,
                PdfStampAnnotation(
                    id = "stamp_p0",
                    pageIndex = 0,
                    x = 260f,
                    y = 120f,
                    width = 130f,
                    height = 44f,
                    stampType = StampType.APPROVED,
                    customText = null,
                ),
            ),
        )
        if (pageCount > 2) {
            assertTrue(
                pdfOps.addStampAnnotation(
                    file,
                    PdfStampAnnotation(
                        id = "stamp_p2_custom",
                        pageIndex = 2,
                        x = 200f,
                        y = 180f,
                        width = 150f,
                        height = 48f,
                        stampType = StampType.CONFIDENTIAL,
                        customText = "INTERNAL ONLY",
                    ),
                ),
            )
        }

        return file
    }

    @Test
    fun unifiedSnapshotMatchesStandaloneExtractors() {
        val fixture = buildRichMultiPageFixture("snapshot_5pages.pdf", pageCount = 5)
        val bytesBefore = fixture.readBytes()

        val expectedImages = contentEngine.extractImageBlocks(fixture)
        val expectedInks = pdfOps.extractInkAnnotations(fixture)
        val expectedShapes = pdfOps.extractShapeAnnotations(fixture)
        val expectedStamps = pdfOps.extractStampAnnotations(fixture)
        val expectedForms = pdfOps.getAcroFormFields(fixture)

        assertEquals(5, expectedImages.size)
        assertEquals(2, expectedInks.size)
        assertEquals(2, expectedShapes.size)
        assertEquals(2, expectedStamps.size)
        assertEquals(3, expectedForms.size)

        val snapshot = loader.load(fixture)

        assertEquals(expectedImages, snapshot.imageBlocks)
        assertEquals(expectedInks, snapshot.inkAnnotations)
        assertEquals(expectedShapes, snapshot.shapeAnnotations)
        assertEquals(expectedStamps, snapshot.stampAnnotations)
        assertEquals(expectedForms, snapshot.formFields)

        // Extraction must not mutate the working file on disk
        assertArrayEquals(bytesBefore, fixture.readBytes())
    }

    @Test
    fun singleMemoryCappedLoadInLoaderAndViewModel() {
        val fixture = buildRichMultiPageFixture("single_load.pdf", pageCount = 4)
        val recordedLoads = mutableListOf<Pair<File, Long>>()

        PdfBoxMemory.onLoadFile = { file, maxBytes ->
            recordedLoads += file to maxBytes
        }
        try {
            val snapshot = loader.load(fixture)
            assertEquals(
                "EditorMetadataLoader.load must parse the PDF exactly once via PdfBoxMemory.load",
                1,
                recordedLoads.size,
            )
            assertEquals(fixture, recordedLoads[0].first)
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, recordedLoads[0].second)
            assertTrue(snapshot.imageBlocks.isNotEmpty())
            assertTrue(snapshot.inkAnnotations.isNotEmpty())
            assertTrue(snapshot.shapeAnnotations.isNotEmpty())
            assertTrue(snapshot.stampAnnotations.isNotEmpty())
            assertTrue(snapshot.formFields.isNotEmpty())

            recordedLoads.clear()
            val viewModel = AppViewModel(RuntimeEnvironment.getApplication())
            val vmSnapshot = viewModel.metadataLoader.load(fixture)
            assertEquals(
                "AppViewModel.metadataLoader.load must parse the PDF exactly once via PdfBoxMemory.load",
                1,
                recordedLoads.size,
            )
            assertEquals(PdfBoxMemory.DEFAULT_MAIN_MEMORY_BYTES, recordedLoads[0].second)
            assertEquals(snapshot, vmSnapshot)
        } finally {
            PdfBoxMemory.onLoadFile = null
        }
    }

    @Test
    fun faultIsolationReturnsEmptyListOnlyForFailingDomain() {
        val fixture = buildRichMultiPageFixture("fault_isolation.pdf", pageCount = 3)
        val baseline = loader.load(fixture)
        assertTrue(baseline.imageBlocks.isNotEmpty())
        assertTrue(baseline.inkAnnotations.isNotEmpty())
        assertTrue(baseline.shapeAnnotations.isNotEmpty())
        assertTrue(baseline.stampAnnotations.isNotEmpty())
        assertTrue(baseline.formFields.isNotEmpty())

        val failImages = EditorMetadataLoader(
            documentLoader = { PdfBoxMemory.load(it) },
            extractImages = { throw IllegalStateException("simulated image failure") },
            extractInk = { pdfOps.extractInkAnnotations(it) },
            extractShapes = { pdfOps.extractShapeAnnotations(it) },
            extractStamps = { pdfOps.extractStampAnnotations(it) },
            extractFormFields = { pdfOps.getAcroFormFields(it) },
        ).load(fixture)
        assertTrue(failImages.imageBlocks.isEmpty())
        assertEquals(baseline.inkAnnotations, failImages.inkAnnotations)
        assertEquals(baseline.shapeAnnotations, failImages.shapeAnnotations)
        assertEquals(baseline.stampAnnotations, failImages.stampAnnotations)
        assertEquals(baseline.formFields, failImages.formFields)

        val failInk = EditorMetadataLoader(
            documentLoader = { PdfBoxMemory.load(it) },
            extractImages = { contentEngine.extractImageBlocks(it) },
            extractInk = { throw IllegalStateException("simulated ink failure") },
            extractShapes = { pdfOps.extractShapeAnnotations(it) },
            extractStamps = { pdfOps.extractStampAnnotations(it) },
            extractFormFields = { pdfOps.getAcroFormFields(it) },
        ).load(fixture)
        assertEquals(baseline.imageBlocks, failInk.imageBlocks)
        assertTrue(failInk.inkAnnotations.isEmpty())
        assertEquals(baseline.shapeAnnotations, failInk.shapeAnnotations)
        assertEquals(baseline.stampAnnotations, failInk.stampAnnotations)
        assertEquals(baseline.formFields, failInk.formFields)

        val failShapes = EditorMetadataLoader(
            documentLoader = { PdfBoxMemory.load(it) },
            extractImages = { contentEngine.extractImageBlocks(it) },
            extractInk = { pdfOps.extractInkAnnotations(it) },
            extractShapes = { throw IllegalStateException("simulated shape failure") },
            extractStamps = { pdfOps.extractStampAnnotations(it) },
            extractFormFields = { pdfOps.getAcroFormFields(it) },
        ).load(fixture)
        assertEquals(baseline.imageBlocks, failShapes.imageBlocks)
        assertEquals(baseline.inkAnnotations, failShapes.inkAnnotations)
        assertTrue(failShapes.shapeAnnotations.isEmpty())
        assertEquals(baseline.stampAnnotations, failShapes.stampAnnotations)
        assertEquals(baseline.formFields, failShapes.formFields)

        val failStamps = EditorMetadataLoader(
            documentLoader = { PdfBoxMemory.load(it) },
            extractImages = { contentEngine.extractImageBlocks(it) },
            extractInk = { pdfOps.extractInkAnnotations(it) },
            extractShapes = { pdfOps.extractShapeAnnotations(it) },
            extractStamps = { throw IllegalStateException("simulated stamp failure") },
            extractFormFields = { pdfOps.getAcroFormFields(it) },
        ).load(fixture)
        assertEquals(baseline.imageBlocks, failStamps.imageBlocks)
        assertEquals(baseline.inkAnnotations, failStamps.inkAnnotations)
        assertEquals(baseline.shapeAnnotations, failStamps.shapeAnnotations)
        assertTrue(failStamps.stampAnnotations.isEmpty())
        assertEquals(baseline.formFields, failStamps.formFields)

        val failForms = EditorMetadataLoader(
            documentLoader = { PdfBoxMemory.load(it) },
            extractImages = { contentEngine.extractImageBlocks(it) },
            extractInk = { pdfOps.extractInkAnnotations(it) },
            extractShapes = { pdfOps.extractShapeAnnotations(it) },
            extractStamps = { pdfOps.extractStampAnnotations(it) },
            extractFormFields = { throw IllegalStateException("simulated form failure") },
        ).load(fixture)
        assertEquals(baseline.imageBlocks, failForms.imageBlocks)
        assertEquals(baseline.inkAnnotations, failForms.inkAnnotations)
        assertEquals(baseline.shapeAnnotations, failForms.shapeAnnotations)
        assertEquals(baseline.stampAnnotations, failForms.stampAnnotations)
        assertTrue(failForms.formFields.isEmpty())
    }

    @Test
    fun staticGuardNoDirectPdDocumentLoadInEnginesAndUnifiedLoaderInViewModel() {
        val userDir = File(System.getProperty("user.dir") ?: ".")
        val repoRoot = if (File(userDir, "src/main/java").exists()) userDir.parentFile else userDir
        val contentEngineFile = File(repoRoot, "app/src/main/java/com/mattar/app/pdf/PdfBoxContentEngine.kt")
        val advEngineFile = File(repoRoot, "app/src/main/java/com/mattar/app/pdf/PdfDocumentOperations.kt")
        val viewModelFile = File(repoRoot, "app/src/main/java/com/mattar/app/features/AppViewModel.kt")

        assertTrue("PdfBoxContentEngine.kt must exist", contentEngineFile.exists())
        assertTrue("PdfDocumentOperations.kt must exist", advEngineFile.exists())
        assertTrue("AppViewModel.kt must exist", viewModelFile.exists())

        val contentSource = contentEngineFile.readText()
        val advSource = advEngineFile.readText()
        val vmSource = viewModelFile.readText()

        assertEquals(
            "PdfBoxContentEngine.kt must not contain direct PDDocument.load( calls",
            0,
            Regex("""PDDocument\.load\(""").findAll(contentSource).count(),
        )
        assertEquals(
            "PdfDocumentOperations.kt must not contain direct PDDocument.load( calls",
            0,
            Regex("""PDDocument\.load\(""").findAll(advSource).count(),
        )
        assertEquals(
            "AppViewModel.kt must route all 3 editor metadata load paths through metadataLoader.load(work)",
            3,
            Regex("""metadataLoader\.load\(work\)""").findAll(vmSource).count(),
        )
        val forbiddenVmCalls = listOf(
            "extractImageBlocks(",
            "extractInkAnnotations(",
            "extractShapeAnnotations(",
            "extractStampAnnotations(",
            "getAcroFormFields(",
        )
        forbiddenVmCalls.forEach { call ->
            assertTrue(
                "AppViewModel.kt should not call $call directly",
                !vmSource.contains(call),
            )
        }
    }

    @Test
    fun benchmarkUnifiedParseReducesLatencyVersusFiveSeparateParses() {
        val fixture = buildRichMultiPageFixture("benchmark_20pages.pdf", pageCount = 20)

        // Warm up PDFBox and JIT
        repeat(2) {
            loader.load(fixture)
            contentEngine.extractImageBlocks(fixture)
            pdfOps.extractInkAnnotations(fixture)
            pdfOps.extractShapeAnnotations(fixture)
            pdfOps.extractStampAnnotations(fixture)
            pdfOps.getAcroFormFields(fixture)
        }

        val iterations = 7
        val separateTimesNs = LongArray(iterations)
        val unifiedTimesNs = LongArray(iterations)

        var separateLoadsPerRun = 0
        var unifiedLoadsPerRun = 0

        for (i in 0 until iterations) {
            var count = 0
            val prevOnLoad = PdfBoxMemory.onLoadFile
            var separateLoadsPerRunLocal = 0
            var unifiedLoadsPerRunLocal = 0
            try {
                PdfBoxMemory.onLoadFile = { _, _ -> count++ }
                val startSep = System.nanoTime()
                val sepImages = contentEngine.extractImageBlocks(fixture)
                val sepInks = pdfOps.extractInkAnnotations(fixture)
                val sepShapes = pdfOps.extractShapeAnnotations(fixture)
                val sepStamps = pdfOps.extractStampAnnotations(fixture)
                val sepForms = pdfOps.getAcroFormFields(fixture)
                separateTimesNs[i] = System.nanoTime() - startSep
                separateLoadsPerRunLocal = count

                count = 0
                val startUni = System.nanoTime()
                val result = loader.load(fixture)
                unifiedTimesNs[i] = System.nanoTime() - startUni
                unifiedLoadsPerRunLocal = count

                assertEquals(sepImages, result.imageBlocks)
                assertEquals(sepInks, result.inkAnnotations)
                assertEquals(sepShapes, result.shapeAnnotations)
                assertEquals(sepStamps, result.stampAnnotations)
                assertEquals(sepForms, result.formFields)
            } finally {
                PdfBoxMemory.onLoadFile = prevOnLoad
            }
            separateLoadsPerRun = separateLoadsPerRunLocal
            unifiedLoadsPerRun = unifiedLoadsPerRunLocal

            assertEquals(5, separateLoadsPerRun)
            assertEquals(1, unifiedLoadsPerRun)
        }

        val medianSepMs = separateTimesNs.sorted()[iterations / 2] / 1_000_000.0
        val medianUniMs = unifiedTimesNs.sorted()[iterations / 2] / 1_000_000.0
        val speedup = medianSepMs / medianUniMs.coerceAtLeast(0.001)
        val reductionPct = ((medianSepMs - medianUniMs) / medianSepMs) * 100.0

        println(
            "BENCHMARK EditorMetadataLoader (20-page rich fixture): " +
                "5-parse median=%.2f ms, 1-parse median=%.2f ms, speedup=%.2fx, reduction=%.1f%%"
                    .format(medianSepMs, medianUniMs, speedup, reductionPct),
        )

        assertTrue(
            "Unified single-parse median (%.2f ms) should be faster than 5 separate parses (%.2f ms)"
                .format(medianUniMs, medianSepMs),
            medianUniMs < medianSepMs,
        )
    }

    @Test
    fun loadPagesSplicedMatchesFullLoadAfterSinglePageEdits() {
        val fixture = buildRichMultiPageFixture("scoped_reload_5pages.pdf", pageCount = 5)
        var current = loader.load(fixture)

        // Verify stable per-page image IDs (i{pageIndex}_{pageLocalIndex})
        assertEquals(
            listOf("i0_0", "i1_0", "i2_0", "i3_0", "i4_0"),
            current.imageBlocks.map { it.id },
        )

        // 1. Single-page image edit on page 2 (add a second image + move an image)
        val extraBitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        assertTrue(contentEngine.addImage(fixture, pageIndex = 2, bitmap = extraBitmap, x = 200f, y = 200f, width = 40f, height = 40f))
        val refreshedImages = loader.loadPages(fixture, setOf(2), setOf(EditorRefreshDomain.IMAGES))
        current = current.copy(
            imageBlocks = splicePageItems(current.imageBlocks, refreshedImages.imageBlocks, setOf(2)) { it.pageIndex },
        )
        assertEquals("Image add splice must match full load", loader.load(fixture), current)

        val page2FirstImage = current.imageBlocks.first { it.pageIndex == 2 }
        assertTrue(contentEngine.moveImage(fixture, page2FirstImage, 25f, 15f))
        val refreshedMoved = loader.loadPages(fixture, setOf(2), setOf(EditorRefreshDomain.IMAGES))
        current = current.copy(
            imageBlocks = splicePageItems(current.imageBlocks, refreshedMoved.imageBlocks, setOf(2)) { it.pageIndex },
        )
        assertEquals("Image move splice must match full load", loader.load(fixture), current)

        // 2. Single-page ink edit on page 3
        assertTrue(
            pdfOps.addInkAnnotation(
                fixture,
                PdfInkAnnotation(
                    id = "ink_p3_added",
                    pageIndex = 3,
                    paths = listOf(
                        InkPath(
                            points = listOf(InkPoint(30f, 80f), InkPoint(90f, 110f)),
                            color = 0xFF1D4ED8.toInt(),
                            strokeWidth = 3f,
                        ),
                    ),
                ),
            ),
        )
        val refreshedInk = loader.loadPages(fixture, setOf(3), setOf(EditorRefreshDomain.INK))
        current = current.copy(
            inkAnnotations = splicePageItems(current.inkAnnotations, refreshedInk.inkAnnotations, setOf(3)) { it.pageIndex },
        )
        assertEquals("Ink add splice must match full load", loader.load(fixture), current)

        // 3. Single-page shape edit on page 1
        assertTrue(
            pdfOps.addShapeAnnotation(
                fixture,
                PdfShapeAnnotation(
                    id = "shape_p1_added",
                    pageIndex = 1,
                    type = ShapeType.Circle,
                    x = 120f,
                    y = 140f,
                    width = 80f,
                    height = 80f,
                    strokeColor = 0xFF059669.toInt(),
                    fillColor = null,
                    strokeWidth = 2f,
                ),
            ),
        )
        val refreshedShapes = loader.loadPages(fixture, setOf(1), setOf(EditorRefreshDomain.SHAPES))
        current = current.copy(
            shapeAnnotations = splicePageItems(current.shapeAnnotations, refreshedShapes.shapeAnnotations, setOf(1)) { it.pageIndex },
        )
        assertEquals("Shape add splice must match full load", loader.load(fixture), current)

        // 4. Single-page stamp edit on page 4
        assertTrue(
            pdfOps.addStampAnnotation(
                fixture,
                PdfStampAnnotation(
                    id = "stamp_p4_added",
                    pageIndex = 4,
                    x = 150f,
                    y = 220f,
                    width = 120f,
                    height = 42f,
                    stampType = StampType.DRAFT,
                ),
            ),
        )
        val refreshedStamps = loader.loadPages(fixture, setOf(4), setOf(EditorRefreshDomain.STAMPS))
        current = current.copy(
            stampAnnotations = splicePageItems(current.stampAnnotations, refreshedStamps.stampAnnotations, setOf(4)) { it.pageIndex },
        )
        assertEquals("Stamp add splice must match full load", loader.load(fixture), current)

        // 5. Single-page rotation on page 0 (all domains refreshed on page 0)
        assertTrue(contentEngine.rotatePage(fixture, pageIndex = 0, deltaDegrees = 90))
        val refreshedRotate = loader.loadPages(fixture, setOf(0), EditorRefreshDomain.ALL)
        current = EditorMetadataSnapshot(
            imageBlocks = splicePageItems(current.imageBlocks, refreshedRotate.imageBlocks, setOf(0)) { it.pageIndex },
            inkAnnotations = splicePageItems(current.inkAnnotations, refreshedRotate.inkAnnotations, setOf(0)) { it.pageIndex },
            shapeAnnotations = splicePageItems(current.shapeAnnotations, refreshedRotate.shapeAnnotations, setOf(0)) { it.pageIndex },
            stampAnnotations = splicePageItems(current.stampAnnotations, refreshedRotate.stampAnnotations, setOf(0)) { it.pageIndex },
            formFields = splicePageItems(current.formFields, refreshedRotate.formFields, setOf(0)) { it.pageIndex },
        )
        assertEquals("Rotate page splice must match full load", loader.load(fixture), current)
    }

    @Test
    fun loadPagesSkipsPdfBoxOpenWhenNoPdfBoxDomainRequested() {
        val fixture = buildRichMultiPageFixture("skip_pdfbox.pdf", pageCount = 3)
        var loadCount = 0
        val instrumented = EditorMetadataLoader(
            contentEngine = contentEngine,
            advancedEngine = pdfOps,
            documentLoader = { file ->
                loadCount++
                PdfBoxMemory.load(file)
            },
        )

        val emptyDomainResult = instrumented.loadPages(fixture, setOf(1), emptySet())
        assertEquals(EditorMetadataSnapshot(), emptyDomainResult)
        assertEquals("Empty domains should not open PDFBox", 0, loadCount)

        val textAndVectorsResult = instrumented.loadPages(
            fixture,
            setOf(1),
            setOf(EditorRefreshDomain.TEXT, EditorRefreshDomain.VECTORS),
        )
        assertEquals(EditorMetadataSnapshot(), textAndVectorsResult)
        assertEquals("TEXT/VECTORS-only domains should not open PDFBox", 0, loadCount)
    }

    @Test
    fun benchmark50PageSinglePageScopedReloadVsFullReloadAndConstantPageWork() {
        val fixture10 = buildRichMultiPageFixture("benchmark_10pages.pdf", pageCount = 10)
        val fixture50 = buildRichMultiPageFixture("benchmark_50pages.pdf", pageCount = 50)

        // Verify constant O(1) extracted page count as document size grows from 10 -> 50 pages
        val extractedPages10 = mutableSetOf<Int>()
        val extractedPages50 = mutableSetOf<Int>()
        val trackingLoader10 = EditorMetadataLoader(
            documentLoader = { PdfBoxMemory.load(it) },
            extractImages = { contentEngine.extractImageBlocks(it) },
            extractInk = { pdfOps.extractInkAnnotations(it) },
            extractShapes = { pdfOps.extractShapeAnnotations(it) },
            extractStamps = { pdfOps.extractStampAnnotations(it) },
            extractFormFields = { pdfOps.getAcroFormFields(it) },
            extractImagesForPages = { doc, pages ->
                extractedPages10.addAll(pages)
                contentEngine.extractImageBlocks(doc, pages)
            },
        )
        val trackingLoader50 = EditorMetadataLoader(
            documentLoader = { PdfBoxMemory.load(it) },
            extractImages = { contentEngine.extractImageBlocks(it) },
            extractInk = { pdfOps.extractInkAnnotations(it) },
            extractShapes = { pdfOps.extractShapeAnnotations(it) },
            extractStamps = { pdfOps.extractStampAnnotations(it) },
            extractFormFields = { pdfOps.getAcroFormFields(it) },
            extractImagesForPages = { doc, pages ->
                extractedPages50.addAll(pages)
                contentEngine.extractImageBlocks(doc, pages)
            },
        )

        val res10 = trackingLoader10.loadPages(fixture10, setOf(4), setOf(EditorRefreshDomain.IMAGES))
        val res50 = trackingLoader50.loadPages(fixture50, setOf(12), setOf(EditorRefreshDomain.IMAGES))
        assertEquals("10-page scoped load must extract only 1 page", setOf(4), extractedPages10)
        assertEquals("50-page scoped load must extract only 1 page", setOf(12), extractedPages50)
        assertEquals(1, res10.imageBlocks.size)
        assertEquals(1, res50.imageBlocks.size)

        // Warm up JIT & PDFBox on 50-page fixture
        repeat(2) {
            loader.load(fixture50)
            loader.loadPages(fixture50, setOf(12), setOf(EditorRefreshDomain.IMAGES))
        }

        val iterations = 7
        val fullTimesNs = LongArray(iterations)
        val scopedTimesNs = LongArray(iterations)

        for (i in 0 until iterations) {
            val startFull = System.nanoTime()
            val full = loader.load(fixture50)
            fullTimesNs[i] = System.nanoTime() - startFull
            assertEquals(50, full.imageBlocks.size)

            val startScoped = System.nanoTime()
            val scoped = loader.loadPages(fixture50, setOf(12), setOf(EditorRefreshDomain.IMAGES))
            scopedTimesNs[i] = System.nanoTime() - startScoped
            assertEquals(1, scoped.imageBlocks.size)
            assertEquals(12, scoped.imageBlocks.single().pageIndex)
        }

        val medianFullMs = fullTimesNs.sorted()[iterations / 2] / 1_000_000.0
        val medianScopedMs = scopedTimesNs.sorted()[iterations / 2] / 1_000_000.0
        val speedup = medianFullMs / medianScopedMs.coerceAtLeast(0.001)
        val reductionPct = ((medianFullMs - medianScopedMs) / medianFullMs) * 100.0

        println(
            "BENCHMARK EditorMetadataLoader 50-page single-page refresh: " +
                "full-doc median=%.2f ms, page-scoped median=%.2f ms, speedup=%.2fx, reduction=%.1f%%"
                    .format(medianFullMs, medianScopedMs, speedup, reductionPct),
        )

        assertTrue(
            "Page-scoped 50-page reload (%.2f ms) must be faster than full-document reload (%.2f ms)"
                .format(medianScopedMs, medianFullMs),
            medianScopedMs < medianFullMs,
        )
    }

    private fun buildMixedAllDomainsAnnotationFixture(name: String, pageCount: Int): File {
        val file = buildRichMultiPageFixture(name, pageCount = pageCount)
        for (p in 0 until pageCount) {
            assertTrue(
                pdfOps.addNoteAnnotation(
                    file,
                    PdfNoteAnnotation(
                        id = "note_p$p",
                        pageIndex = p,
                        x = 120f + (p % 4) * 20f,
                        y = 140f,
                        contents = "Sticky note on page $p",
                        color = 0xFFFFD54F.toInt(),
                    ),
                ),
            )
            assertTrue(
                pdfOps.addHighlight(
                    file,
                    PdfHighlightAnnotation(
                        id = "hl_p$p",
                        pageIndex = p,
                        x = 60f,
                        y = 80f,
                        width = 160f,
                        height = 14f,
                        color = 0xFFFFEB3B.toInt(),
                        opacity = 0.45f,
                    ),
                ),
            )
            if (p % 2 == 0) {
                assertTrue(
                    pdfOps.addUnderline(
                        file,
                        PdfUnderlineAnnotation(
                            id = "ul_p$p",
                            pageIndex = p,
                            x = 60f,
                            y = 104f,
                            width = 140f,
                            height = 12f,
                            color = 0xFF2196F3.toInt(),
                        ),
                    ),
                )
            } else {
                assertTrue(
                    pdfOps.addStrikeout(
                        file,
                        PdfStrikeoutAnnotation(
                            id = "so_p$p",
                            pageIndex = p,
                            x = 60f,
                            y = 124f,
                            width = 140f,
                            height = 12f,
                            color = 0xFFF44336.toInt(),
                        ),
                    ),
                )
            }
        }
        return file
    }

    @Test
    fun unifiedSinglePassAnnotationsMatchAllFiveStandaloneExtractorsAndDomainSubsets() {
        val fixture = buildMixedAllDomainsAnnotationFixture("mixed_all_5_domains.pdf", pageCount = 4)

        PdfBoxMemory.load(fixture).use { doc ->
            val expectedInk = pdfOps.extractInkAnnotations(doc)
            val expectedShapes = pdfOps.extractShapeAnnotations(doc)
            val expectedStamps = pdfOps.extractStampAnnotations(doc)
            val expectedNotes = pdfOps.extractNoteAnnotations(doc)
            val expectedMarkups = pdfOps.extractTextMarkupAnnotations(doc)

            assertTrue(expectedInk.isNotEmpty())
            assertTrue(expectedShapes.isNotEmpty())
            assertTrue(expectedStamps.isNotEmpty())
            assertEquals(4, expectedNotes.size)
            assertEquals(8, expectedMarkups.size)

            val unified = pdfOps.extractAnnotations(doc)
            assertEquals(expectedInk, unified.inkAnnotations)
            assertEquals(expectedShapes, unified.shapeAnnotations)
            assertEquals(expectedStamps, unified.stampAnnotations)
            assertEquals(expectedNotes, unified.noteAnnotations)
            assertEquals(expectedMarkups, unified.markupAnnotations)

            // Verify subset domain filtering skips non-requested domains
            val subsetPages = setOf(0, 2)
            val subset = pdfOps.extractAnnotations(
                doc = doc,
                pageIndices = subsetPages,
                domains = setOf(EditorRefreshDomain.NOTES, EditorRefreshDomain.MARKUPS),
            )
            assertTrue(subset.inkAnnotations.isEmpty())
            assertTrue(subset.shapeAnnotations.isEmpty())
            assertTrue(subset.stampAnnotations.isEmpty())
            assertEquals(pdfOps.extractNoteAnnotations(doc, subsetPages), subset.noteAnnotations)
            assertEquals(pdfOps.extractTextMarkupAnnotations(doc, subsetPages), subset.markupAnnotations)
        }
    }

    @Test
    fun unifiedSinglePassIsolatesFaultInSingleAnnotationDomain() {
        val fixture = buildMixedAllDomainsAnnotationFixture("unified_fault_isolation.pdf", pageCount = 2)

        PdfBoxMemory.load(fixture).use { baseDoc ->
            val baseline = pdfOps.extractAnnotations(baseDoc)
            assertTrue(baseline.inkAnnotations.isNotEmpty())
            assertTrue(baseline.shapeAnnotations.isNotEmpty())
            assertTrue(baseline.stampAnnotations.isNotEmpty())
            assertTrue(baseline.noteAnnotations.isNotEmpty())
            assertTrue(baseline.markupAnnotations.isNotEmpty())

            val throwingShapeAnnot = object : PDAnnotationMarkup(
                COSDictionary().apply {
                    setName(COSName.TYPE, "Annot")
                    setName(COSName.SUBTYPE, "Square")
                },
            ) {
                override fun getRectangle(): PDRectangle {
                    throw IllegalStateException("simulated corrupt shape rect")
                }
            }

            val wrappedDoc = object : PDDocument(baseDoc.document) {
                override fun getPage(pageIndex: Int): PDPage {
                    val original = super.getPage(pageIndex)
                    return object : PDPage(original.cosObject) {
                        override fun getAnnotations(): MutableList<PDAnnotation> {
                            val list = super.getAnnotations().toMutableList()
                            if (pageIndex == 0) {
                                list.add(throwingShapeAnnot)
                            }
                            return list
                        }
                    }
                }
            }

            val isolated = pdfOps.extractAnnotations(wrappedDoc)
            assertTrue(
                "Failing shape domain must return empty list in unified pass",
                isolated.shapeAnnotations.isEmpty(),
            )
            assertEquals(baseline.inkAnnotations, isolated.inkAnnotations)
            assertEquals(baseline.stampAnnotations, isolated.stampAnnotations)
            assertEquals(baseline.noteAnnotations, isolated.noteAnnotations)
            assertEquals(baseline.markupAnnotations, isolated.markupAnnotations)
        }
    }

    @Test
    fun pageAnnotationsReadAtMostOncePerTargetPageAcrossLoadLoadAnnotationsAndLoadPages() {
        val fixture = buildMixedAllDomainsAnnotationFixture("single_pass_read_count.pdf", pageCount = 4)

        fun runWithCountingDoc(block: (EditorMetadataLoader, IntArray) -> Unit) {
            val readsPerPage = IntArray(4)
            val countingLoader = EditorMetadataLoader(
                contentEngine = contentEngine,
                advancedEngine = pdfOps,
                documentLoader = { file ->
                    val realDoc = PdfBoxMemory.load(file)
                    object : PDDocument(realDoc.document) {
                        override fun getPage(pageIndex: Int): PDPage {
                            val original = super.getPage(pageIndex)
                            return object : PDPage(original.cosObject) {
                                override fun getAnnotations(): MutableList<PDAnnotation> {
                                    readsPerPage[pageIndex]++
                                    return super.getAnnotations()
                                }
                            }
                        }

                        override fun close() {
                            realDoc.close()
                        }
                    }
                },
            )
            block(countingLoader, readsPerPage)
        }

        // 1. Full EditorMetadataLoader.load
        runWithCountingDoc { countingLoader, readsPerPage ->
            val snapshot = countingLoader.load(fixture)
            assertTrue(snapshot.inkAnnotations.isNotEmpty())
            assertTrue(snapshot.shapeAnnotations.isNotEmpty())
            assertTrue(snapshot.stampAnnotations.isNotEmpty())
            assertEquals(4, snapshot.noteAnnotations.size)
            assertEquals(8, snapshot.markupAnnotations.size)
            readsPerPage.forEachIndexed { pageIdx, count ->
                assertTrue(
                    "load() must read page.annotations at most once for page $pageIdx, got $count",
                    count <= 1,
                )
            }
        }

        // 2. EditorMetadataLoader.loadAnnotations
        runWithCountingDoc { countingLoader, readsPerPage ->
            val snapshot = countingLoader.loadAnnotations(fixture)
            assertTrue(snapshot.inkAnnotations.isNotEmpty())
            assertEquals(4, snapshot.noteAnnotations.size)
            readsPerPage.forEachIndexed { pageIdx, count ->
                assertTrue(
                    "loadAnnotations() must read page.annotations at most once for page $pageIdx, got $count",
                    count <= 1,
                )
            }
        }

        // 3. Multi-domain EditorMetadataLoader.loadPages
        val targetPages = setOf(0, 2)
        runWithCountingDoc { countingLoader, readsPerPage ->
            val snapshot = countingLoader.loadPages(
                file = fixture,
                pageIndices = targetPages,
                domains = EditorRefreshDomain.ANNOTATION_DOMAINS,
            )
            assertEquals(2, snapshot.noteAnnotations.size)
            for (pageIdx in 0 until 4) {
                val expectedMax = if (pageIdx in targetPages) 1 else 0
                assertTrue(
                    "loadPages() must read page.annotations at most $expectedMax time(s) for page $pageIdx, got ${readsPerPage[pageIdx]}",
                    readsPerPage[pageIdx] <= expectedMax,
                )
            }
        }
    }

    @Test
    fun benchmarkUnifiedSinglePassAnnotationsVsFiveSequentialExtractors() {
        val fixture = buildMixedAllDomainsAnnotationFixture("benchmark_annotations_20pages.pdf", pageCount = 20)

        PdfBoxMemory.load(fixture).use { doc ->
            // Warm up JIT and PDFBox internals
            repeat(3) {
                pdfOps.extractInkAnnotations(doc)
                pdfOps.extractShapeAnnotations(doc)
                pdfOps.extractStampAnnotations(doc)
                pdfOps.extractNoteAnnotations(doc)
                pdfOps.extractTextMarkupAnnotations(doc)
                pdfOps.extractAnnotations(doc)
            }

            val iterations = 11
            val fivePassNs = LongArray(iterations)
            val onePassNs = LongArray(iterations)

            for (i in 0 until iterations) {
                val startFive = System.nanoTime()
                val inks = pdfOps.extractInkAnnotations(doc)
                val shapes = pdfOps.extractShapeAnnotations(doc)
                val stamps = pdfOps.extractStampAnnotations(doc)
                val notes = pdfOps.extractNoteAnnotations(doc)
                val markups = pdfOps.extractTextMarkupAnnotations(doc)
                fivePassNs[i] = System.nanoTime() - startFive

                val startOne = System.nanoTime()
                val unified = pdfOps.extractAnnotations(doc)
                onePassNs[i] = System.nanoTime() - startOne

                assertEquals(inks, unified.inkAnnotations)
                assertEquals(shapes, unified.shapeAnnotations)
                assertEquals(stamps, unified.stampAnnotations)
                assertEquals(notes, unified.noteAnnotations)
                assertEquals(markups, unified.markupAnnotations)
            }

            val medianFiveMs = fivePassNs.sorted()[iterations / 2] / 1_000_000.0
            val medianOneMs = onePassNs.sorted()[iterations / 2] / 1_000_000.0
            val speedup = medianFiveMs / medianOneMs.coerceAtLeast(0.001)
            val reductionPct = ((medianFiveMs - medianOneMs) / medianFiveMs) * 100.0

            println(
                "BENCHMARK Single-Pass Annotations (20-page annotated fixture): " +
                    "5-pass median=%.3f ms, 1-pass median=%.3f ms, speedup=%.2fx, reduction=%.1f%%"
                        .format(medianFiveMs, medianOneMs, speedup, reductionPct),
            )

            assertTrue(
                "Single-pass annotation extraction median (%.3f ms) should be faster than 5 sequential extractors (%.3f ms)"
                    .format(medianOneMs, medianFiveMs),
                medianOneMs < medianFiveMs,
            )
        }
    }
}
