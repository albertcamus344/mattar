package com.mattar.app.features

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfDocument
import com.mattar.app.pipelines.CompressionConfig
import com.mattar.app.pipelines.CompressionLevel
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppViewModelCompressTest {
    private lateinit var app: Application
    private lateinit var vm: AppViewModel

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(app)
        val vm = AppViewModel(app)
        runBlocking {
            withTimeout(10_000L) { vm.libraryLoaded.first { it } }
        }
        this.vm = vm
    }

    private fun registerVectorOnlyPdf(name: String): PdfDocument {
        val id = UUID.randomUUID().toString()
        val dest = File(app.filesDir, "documents/${id}_$name").apply { parentFile?.mkdirs() }
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.setNonStrokingColor(0.1f, 0.1f, 0.1f)
                cs.addRect(50f, 750f, 200f, 20f)
                cs.fill()
            }
            doc.save(dest)
        }
        return requireNotNull(vm.store.registerNewDocument(id, name, dest, knownPageCount = 1))
    }

    private fun registerLosslessImagePdf(name: String): PdfDocument {
        val id = UUID.randomUUID().toString()
        val dest = File(app.filesDir, "documents/${id}_$name").apply { parentFile?.mkdirs() }
        val bitmap = Bitmap.createBitmap(1800, 1200, Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        for (i in 0 until 18) {
            paint.color = Color.rgb((i * 19) % 255, (i * 31) % 255, (i * 43) % 255)
            canvas.drawRect(i * 100f, 0f, (i + 1) * 100f, 1200f, paint)
        }
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val xImage = LosslessFactory.createFromImage(doc, bitmap)
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(xImage, 0f, 0f, PDRectangle.A4.width, PDRectangle.A4.height * 0.5f)
            }
            doc.save(dest)
        }
        bitmap.recycle()
        return requireNotNull(vm.store.registerNewDocument(id, name, dest, knownPageCount = 1))
    }

    @Test
    fun alreadyOptimizedPdfSkipsOverwriteAndCopyAndNotifiesUser() = runBlocking {
        val doc = registerVectorOnlyPdf("TinyVector.pdf")
        val originalBytes = doc.file.readBytes()
        val initialDocCount = vm.store.listDocuments().size

        val capturedMessages = Collections.synchronizedList(mutableListOf<String>())
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            vm.snackbarEvents.collect { capturedMessages.add(it.message) }
        }

        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<PdfDocument?>(doc)

        vm.compressDocumentWithConfig(
            doc = doc,
            config = CompressionConfig(level = CompressionLevel.STRONG, targetDpi = CompressionConfig.DPI_WEB),
            saveAsCopy = false,
            onComplete = { out ->
                resultRef.set(out)
                latch.countDown()
            },
        )

        // Wait for background IO coroutine and pump Main looper for onComplete
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (latch.count > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(25)
        }
        shadowOf(Looper.getMainLooper()).idle()
        collectJob.cancel()
        assertTrue("compressDocumentWithConfig should finish", latch.await(1, TimeUnit.SECONDS))

        assertNull("Already-optimized PDF must not produce a replacement or copy", resultRef.get())
        assertEquals("Library document count must remain unchanged", initialDocCount, vm.store.listDocuments().size)
        assertTrue("Original file bytes must remain untouched", doc.file.readBytes().contentEquals(originalBytes))
        assertTrue(
            "Expected 'Already optimized: no smaller file produced', got: $capturedMessages",
            capturedMessages.any { it == "Already optimized: no smaller file produced" },
        )
    }

    @Test
    fun compressDocumentWithConfigDefaultsToSaveAsCopyTrue() = runBlocking {
        val doc = registerLosslessImagePdf("HighResScan.pdf")
        val originalSize = doc.file.length()
        val initialDocCount = vm.store.listDocuments().size

        val capturedMessages = Collections.synchronizedList(mutableListOf<String>())
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            vm.snackbarEvents.collect { capturedMessages.add(it.message) }
        }

        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<PdfDocument?>(null)

        // Omit saveAsCopy to verify safe default = true
        vm.compressDocumentWithConfig(
            doc = doc,
            config = CompressionConfig(level = CompressionLevel.BALANCED, targetDpi = CompressionConfig.DPI_WEB),
            onComplete = { out ->
                resultRef.set(out)
                latch.countDown()
            },
        )

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (latch.count > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(25)
        }
        shadowOf(Looper.getMainLooper()).idle()
        collectJob.cancel()
        assertTrue("compressDocumentWithConfig should finish", latch.await(1, TimeUnit.SECONDS))

        val createdCopy = resultRef.get()
        assertNotNull("Shrunk PDF should create a new compressed copy", createdCopy)
        assertTrue("New copy should have a distinct document ID", createdCopy!!.id != doc.id)
        assertEquals("Compressed - HighResScan.pdf", createdCopy.name)
        assertEquals("Original file size must remain intact", originalSize, doc.file.length())
        assertTrue("Compressed copy must be smaller than original", createdCopy.file.length() < originalSize)
        assertEquals("Library count should increase by 1 for the new copy", initialDocCount + 1, vm.store.listDocuments().size)
        assertTrue(
            "Notification should report exact saved bytes, got: $capturedMessages",
            capturedMessages.any { it.contains("Saved ") },
        )
    }

    @Test
    fun compressDocumentWithConfig_emitsAlreadyOptimizedOutcomeAndProgress() = runBlocking {
        val doc = registerVectorOnlyPdf("AlreadyCompact.pdf")
        val latch = CountDownLatch(1)
        val outcomeRef = AtomicReference<CompressionOutcome?>(null)
        val progressValues = Collections.synchronizedList(mutableListOf<Float>())

        val job = vm.compressDocumentWithConfig(
            doc = doc,
            config = CompressionConfig(level = CompressionLevel.BALANCED, targetDpi = CompressionConfig.DPI_WEB),
            saveAsCopy = true,
            onProgress = { progressValues.add(it) },
            onOutcome = { outcome ->
                outcomeRef.set(outcome)
                latch.countDown()
            },
        )

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (latch.count > 0 && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(25)
        }
        shadowOf(Looper.getMainLooper()).idle()
        job.join()

        assertTrue("onOutcome should be invoked", latch.await(1, TimeUnit.SECONDS))
        val outcome = outcomeRef.get()
        assertTrue(
            "Expected CompressionOutcome.AlreadyOptimized, got: $outcome",
            outcome is CompressionOutcome.AlreadyOptimized,
        )
        assertTrue("Progress callbacks should be emitted", progressValues.isNotEmpty())
        assertTrue("Progress values should stay within 0..1", progressValues.all { it in 0f..1f })
    }

    @Test
    fun compressDocumentWithConfig_cancellingReturnedJobSuppressesErrorAndEmitsCancelledOutcome() = runBlocking {
        val doc = registerLosslessImagePdf("CancelTarget.pdf")
        val capturedMessages = Collections.synchronizedList(mutableListOf<String>())
        val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
            vm.snackbarEvents.collect { capturedMessages.add(it.message) }
        }

        val outcomeRef = AtomicReference<CompressionOutcome?>(null)
        val job = vm.compressDocumentWithConfig(
            doc = doc,
            config = CompressionConfig(level = CompressionLevel.STRONG, targetDpi = CompressionConfig.DPI_WEB),
            saveAsCopy = true,
            onOutcome = { outcome -> outcomeRef.set(outcome) },
        )
        job.cancel()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!job.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(25)
        }
        shadowOf(Looper.getMainLooper()).idle()
        job.join()
        collectJob.cancel()

        assertTrue("Job must be cancelled", job.isCancelled)
        assertTrue(
            "Cancelling compression should not emit an error toast, got: $capturedMessages",
            capturedMessages.none { it.contains("Couldn't compress") },
        )
        val outcome = outcomeRef.get()
        assertTrue(
            "Outcome should either be null (cancelled before launch) or Cancelled, got: $outcome",
            outcome == null || outcome is CompressionOutcome.Cancelled,
        )
    }
}
