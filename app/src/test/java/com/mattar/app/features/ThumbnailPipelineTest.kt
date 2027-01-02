package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import coil.size.Dimension
import coil.size.Precision
import coil.size.Size
import com.mattar.app.data.DocumentStore
import com.mattar.app.designsystem.components.ThumbnailPathProvider
import com.mattar.app.designsystem.components.buildThumbnailImageRequest
import com.mattar.app.designsystem.components.readThumbnailAspectRatio
import com.mattar.app.model.PdfDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThumbnailPipelineTest {
    private lateinit var app: Application
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        viewModelStore = ViewModelStore()
        File(app.filesDir, "documents").deleteRecursively()
        File(app.filesDir, "documents.json").delete()
        File(app.filesDir, "documents.json.bak").delete()
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    private fun createViewModel(): AppViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AppViewModel(app, Dispatchers.IO) as T
            }
        }
        return ViewModelProvider(viewModelStore, factory)[AppViewModel::class.java]
    }

    private suspend fun awaitStartup(vm: AppViewModel) {
        withTimeout(10_000L) {
            vm.libraryLoaded.first { it }
            com.mattar.app.testing.awaitCondition(timeoutMs = 10_000L) {
                vm.deferredMaintenanceJob != null
            }
            vm.deferredMaintenanceJob?.join()
        }
    }

    @Test
    fun generating50ThumbnailsEmitsZeroDocumentListUpdatesAndBatchesMetadataFlush() = runBlocking(Dispatchers.IO) {
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val thumbDir = File(app.cacheDir, "thumbnails").apply { mkdirs() }
        val entries = JSONArray()
        for (i in 0 until 50) {
            val id = "thumb-doc-$i"
            val pdf = File(docsDir, "$id.pdf").apply { writeText("stub-$i") }
            entries.put(
                JSONObject()
                    .put("id", id)
                    .put("name", "Doc $i.pdf")
                    .put("filePath", pdf.absolutePath)
                    .put("sizeBytes", pdf.length())
                    .put("pageCount", 1)
                    .put("addedAt", 1_700_000_000_000L + i)
                    .put("modifiedAt", 1_700_000_000_000L + i)
                    .put("thumbnailPath", ""),
            )
        }
        File(app.filesDir, "documents.json").writeText(entries.toString())

        val vm = createViewModel()
        awaitStartup(vm)
        assertEquals(50, vm.documents.value.size)

        vm.thumbnailIdleFlushDelayMs = 1_500L
        vm.thumbnailDrainFlushDelayMs = 150L
        vm.thumbnailRendererOverride = { doc ->
            File(thumbDir, "${doc.id}.webp").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        }

        val docEmissions = AtomicInteger(0)
        val docCollector = launch(start = CoroutineStart.UNDISPATCHED) {
            vm.documents.collect { docEmissions.incrementAndGet() }
        }
        com.mattar.app.testing.awaitCondition(timeoutMs = 5_000L) {
            docEmissions.get() > 0
        }
        val baselineDocEmissions = docEmissions.get()

        val metadataFile = File(app.filesDir, "documents.json")
        val initialModified = metadataFile.lastModified()

        for (doc in vm.documents.value) {
            vm.requestThumbnailIfMissing(doc)
        }

        withTimeout(10_000L) {
            vm.thumbnailPaths.first { it.size == 50 }
        }
        // Wait for the single drained flush job to complete
        com.mattar.app.testing.awaitCondition(timeoutMs = 5_000L) {
            vm.pendingThumbnailPaths.isEmpty() && vm.thumbnailFlushJob?.isActive != true
        }

        docCollector.cancel()

        assertEquals(
            "Thumbnail generation must emit zero updates to _documents",
            baselineDocEmissions,
            docEmissions.get(),
        )
        assertTrue(metadataFile.lastModified() >= initialModified)
        val persisted = vm.store.listDocuments().associateBy { it.id }
        assertEquals(50, persisted.size)
        for (i in 0 until 50) {
            val expectedPath = File(thumbDir, "thumb-doc-$i.webp").absolutePath
            assertEquals(expectedPath, vm.thumbnailPaths.value["thumb-doc-$i"])
            assertEquals(expectedPath, persisted["thumb-doc-$i"]?.thumbnailPath)
        }
    }

    @Test
    fun onClearedFlushesPendingThumbnailPathsSynchronously() = runBlocking(Dispatchers.IO) {
        val docsDir = File(app.filesDir, "documents").apply { mkdirs() }
        val pdf = File(docsDir, "clear-doc.pdf").apply { writeText("stub") }
        File(app.filesDir, "documents.json").writeText(
            JSONArray().put(
                JSONObject()
                    .put("id", "clear-doc")
                    .put("name", "Clear.pdf")
                    .put("filePath", pdf.absolutePath)
                    .put("sizeBytes", pdf.length())
                    .put("pageCount", 1)
                    .put("thumbnailPath", ""),
            ).toString(),
        )

        val vm = createViewModel()
        awaitStartup(vm)
        val thumbPath = File(app.cacheDir, "thumbnails/clear-doc.webp").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(9, 8, 7))
        }.absolutePath

        vm.thumbnailIdleFlushDelayMs = 60_000L
        vm.thumbnailDrainFlushDelayMs = 60_000L
        vm.pendingThumbnailPaths["clear-doc"] = thumbPath
        vm.scheduleThumbnailMetadataFlush()

        // Clearing ViewModel must flush pending paths immediately despite long timer
        viewModelStore.clear()

        val reloadedStore = DocumentStore(app, textBackend = null)
        assertEquals(thumbPath, reloadedStore.getDocument("clear-doc")?.thumbnailPath)
    }

    @Test
    fun api30PlusEncodesWebpLossyCleansStalePngAndPreservesLegacyPngRead() {
        val store = DocumentStore(app, textBackend = null)
        val spec = store.thumbnailEncodingSpec()
        assertEquals(Bitmap.CompressFormat.WEBP_LOSSY, spec.format)
        assertEquals("webp", spec.extension)
        assertEquals(82, spec.quality)

        val thumbDir = File(app.cacheDir, "thumbnails").apply { mkdirs() }
        val stalePng = File(thumbDir, "locked-doc.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(stalePng.exists())

        val lockedDoc = PdfDocument(
            id = "locked-doc",
            name = "Secret.pdf",
            filePath = File(app.filesDir, "documents/secret.pdf").absolutePath,
            sizeBytes = 128L,
            pageCount = 1,
            addedAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_000_000L,
            isEncrypted = true,
        )
        val rendered = store.renderThumbnailFile(lockedDoc)
        assertNotNull(rendered)
        assertTrue("Expected .webp thumbnail on API 34, got ${rendered!!.name}", rendered.name.endsWith(".webp"))
        assertTrue(rendered.exists() && rendered.length() > 0L)
        assertFalse("Stale .png thumbnail must be cleaned up on regeneration", stalePng.exists())

        // Backward compatibility: existing legacy .png path in documents.json still loads cleanly
        val legacyPng = File(thumbDir, "legacy-doc.png")
        val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        try {
            FileOutputStream(legacyPng).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        } finally {
            bmp.recycle()
        }
        val legacyPdf = File(app.filesDir, "documents/legacy-doc.pdf").apply {
            parentFile?.mkdirs()
            writeText("legacy")
        }
        File(app.filesDir, "documents.json").writeText(
            JSONArray().put(
                JSONObject()
                    .put("id", "legacy-doc")
                    .put("name", "Legacy.pdf")
                    .put("filePath", legacyPdf.absolutePath)
                    .put("sizeBytes", legacyPdf.length())
                    .put("pageCount", 1)
                    .put("thumbnailPath", legacyPng.absolutePath),
            ).toString(),
        )
        val freshStore = DocumentStore(app, textBackend = null)
        assertEquals(legacyPng.absolutePath, freshStore.getDocument("legacy-doc")?.thumbnailPath)
        assertEquals(0.75f, readThumbnailAspectRatio(legacyPng.absolutePath), 0.01f)
    }

    @Test
    @Config(sdk = [29])
    fun api26To29EncodesJpegAtQuality82AndCleansStalePng() {
        val store = DocumentStore(app, textBackend = null)
        val spec = store.thumbnailEncodingSpec()
        assertEquals(Bitmap.CompressFormat.JPEG, spec.format)
        assertEquals("jpg", spec.extension)
        assertEquals(82, spec.quality)

        val thumbDir = File(app.cacheDir, "thumbnails").apply { mkdirs() }
        val stalePng = File(thumbDir, "legacy-api29.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(stalePng.exists())

        val lockedDoc = PdfDocument(
            id = "legacy-api29",
            name = "Legacy29.pdf",
            filePath = File(app.filesDir, "documents/legacy29.pdf").absolutePath,
            sizeBytes = 128L,
            pageCount = 1,
            addedAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_000_000L,
            isEncrypted = true,
        )
        val rendered = store.renderThumbnailFile(lockedDoc)
        assertNotNull(rendered)
        assertTrue("Expected .jpg thumbnail on API 29, got ${rendered!!.name}", rendered.name.endsWith(".jpg"))
        assertTrue(rendered.exists() && rendered.length() > 0L)
        assertFalse("Stale .png thumbnail must be cleaned up on API 29 regeneration", stalePng.exists())
    }

    @Test
    fun thumbnailPathProviderIsolatesPerDocEmissionsAndImageRequestSetsPixelSize() = runBlocking {
        val flow = MutableStateFlow<Map<String, String>>(emptyMap())
        val provider = ThumbnailPathProvider(flow)

        val docAEmissions = mutableListOf<String?>()
        val job = launch(Dispatchers.Unconfined) {
            provider.pathFlow("docA").collect { docAEmissions.add(it) }
        }

        // Updating docB must NOT trigger emission for docA
        flow.value = mapOf("docB" to "/tmp/docB.webp")
        flow.value = mapOf("docB" to "/tmp/docB.webp", "docC" to "/tmp/docC.webp")
        assertEquals(listOf<String?>(null), docAEmissions)

        // Updating docA triggers exactly one emission for docA
        flow.value = mapOf("docA" to "/tmp/docA.webp", "docB" to "/tmp/docB.webp")
        assertEquals(listOf(null, "/tmp/docA.webp"), docAEmissions)
        job.cancel()

        // Coil ImageRequest carries explicit pixel dimensions and File model
        val request = buildThumbnailImageRequest(
            context = app,
            thumbnailPath = "/tmp/docA.webp",
            targetWidthPx = 156,
            targetHeightPx = 174,
        )
        assertEquals(File("/tmp/docA.webp"), request.data)
        assertEquals(Precision.INEXACT, request.precision)
        assertEquals(
            Size(Dimension.Pixels(156), Dimension.Pixels(174)),
            request.sizeResolver.size(),
        )
    }
}
