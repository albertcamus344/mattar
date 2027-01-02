package com.mattar.app.features.create.scanner

import android.graphics.Bitmap
import android.graphics.Color
import com.mattar.app.data.ScanExportFormat
import com.mattar.app.data.ScanExportOptions
import com.mattar.app.data.ScanPdfPageSize
import com.mattar.app.data.ScanPdfQuality
import com.mattar.app.features.create.ScanFilterPreset
import com.mattar.app.features.create.ScannedPageItem
import com.mattar.app.features.create.ScannerPageCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScanDraftRepositoryTest {
    private fun writeValidJpeg(file: File) {
        val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        FileOutputStream(file).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()
    }

    @Test
    fun manifestRoundTripsAllPageEditsAndExportOptions() {
        val manifest = ScanDraftManifest(
            sessionId = "sess-123",
            updatedAtMs = 1_750_000_000_000L,
            outputTitle = "Taxes 2026.pdf",
            selectedPageIndex = 1,
            reviewMode = true,
            captureMode = ScanCaptureMode.BOOK,
            exportOptions = ScanExportOptions(
                pageSize = ScanPdfPageSize.LETTER,
                quality = ScanPdfQuality.HIGH,
                embedOcrText = true,
                format = ScanExportFormat.JPEG,
            ),
            pages = listOf(
                ScanDraftPageEntry(
                    id = "p1",
                    rawCacheKey = "k1",
                    filter = ScanFilterPreset.BW_DOCUMENT,
                    rotationDeg = 90,
                    cropLeftPct = 0.1f,
                    cropTopPct = 0.15f,
                    cropRightPct = 0.9f,
                    cropBottomPct = 0.85f,
                    quad = DocumentQuad.fromRectPct(0.1f, 0.15f, 0.9f, 0.85f),
                    cleanPage = true,
                    cleanStrength = 0.8f,
                    flattenPage = true,
                    flattenStrength = 0.55f,
                    removeFingers = false,
                    autoCropConfidence = 0.92f,
                ),
            ),
        )

        val json = ScanDraftRepository.serializeManifest(manifest)
        val parsed = ScanDraftRepository.parseManifest(json)
        assertNotNull(parsed)
        assertEquals(manifest.sessionId, parsed!!.sessionId)
        assertEquals(manifest.outputTitle, parsed.outputTitle)
        assertEquals(manifest.exportOptions, parsed.exportOptions)
        assertEquals(manifest.captureMode, parsed.captureMode)
        assertEquals(1, parsed.pages.size)
        assertEquals(ScanFilterPreset.BW_DOCUMENT, parsed.pages[0].filter)
        assertEquals(90, parsed.pages[0].rotationDeg)
        assertEquals(false, parsed.pages[0].removeFingers)
    }

    @Test
    fun saveRehydrateSkipsMissingPagesAndDeletesCleanly() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val filesDir = File(ctx.cacheDir, "test_draft_files_${System.nanoTime()}").apply { mkdirs() }
        val cacheDir = File(ctx.cacheDir, "test_draft_cache_${System.nanoTime()}").apply { mkdirs() }
        val sessionId = "draft_session_1"
        val draftDir = ScanDraftRepository.sessionDir(filesDir, sessionId)
        val pageCache = ScannerPageCache(cacheDir = cacheDir, rawDirOverride = draftDir)
        val placeholder = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)

        try {
            val raw1 = pageCache.rawFileForKey("page_1")
            val raw2 = pageCache.rawFileForKey("page_2")
            writeValidJpeg(raw1)
            writeValidJpeg(raw2)

            val pages = listOf(
                ScannedPageItem(id = "p1", rawBitmap = placeholder, rawCacheKey = "page_1", rotationDeg = 90),
                ScannedPageItem(id = "p2", rawBitmap = placeholder, rawCacheKey = "page_2", filter = ScanFilterPreset.GRAYSCALE),
            )
            val saved = ScanDraftRepository.saveDraft(
                filesDir = filesDir,
                pageCache = pageCache,
                sessionId = sessionId,
                outputTitle = "Contract.pdf",
                selectedPageIndex = 1,
                reviewMode = true,
                captureMode = ScanCaptureMode.DOCUMENT,
                exportOptions = ScanExportOptions(format = ScanExportFormat.JPEG),
                pages = pages,
            )
            assertTrue(saved)

            val latest = ScanDraftRepository.findLatestRecoverableDraft(filesDir)
            assertNotNull(latest)
            assertEquals(sessionId, latest!!.sessionId)
            assertEquals(2, latest.pageCount)

            // Delete page_2 raw JPEG to simulate partial corruption/missing file.
            assertTrue(raw2.delete())

            val rehydrated = ScanDraftRepository.rehydrateDraft(draftDir, pageCache)
            assertNotNull(rehydrated)
            assertEquals(1, rehydrated!!.pages.size)
            assertEquals(1, rehydrated.skippedPages)
            assertEquals("p1", rehydrated.pages[0].id)
            assertEquals(90, rehydrated.pages[0].rotationDeg)
            assertEquals(ScanExportFormat.JPEG, rehydrated.manifest.exportOptions.format)

            // Delete draft and verify no recoverable draft remains.
            ScanDraftRepository.deleteDraft(filesDir, sessionId)
            assertNull(ScanDraftRepository.findLatestRecoverableDraft(filesDir))
        } finally {
            pageCache.clear()
            if (!placeholder.isRecycled) placeholder.recycle()
            filesDir.deleteRecursively()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun sweepRemovesExpiredDraftsAndLegacyCacheDirsWhilePreservingRecentDrafts() {
        val ctx = RuntimeEnvironment.getApplication()
        val oldSessionDir = ScanDraftRepository.sessionDir(ctx.filesDir, "old_draft_${System.nanoTime()}")
        val freshSessionDir = ScanDraftRepository.sessionDir(ctx.filesDir, "fresh_draft_${System.nanoTime()}")
        val legacyCacheDir = File(ctx.cacheDir, "mattar_scan_legacy_${System.nanoTime()}").apply { mkdirs() }

        try {
            val oldTime = System.currentTimeMillis() - (ScanDraftRepository.DRAFT_RETENTION_MS + 60_000L)
            File(oldSessionDir, ScanDraftRepository.MANIFEST_FILE_NAME).apply {
                writeText("""{"sessionId":"${oldSessionDir.name}","updatedAtMs":$oldTime,"pages":[{"id":"p1","rawCacheKey":"k1"}]}""")
                setLastModified(oldTime)
            }
            oldSessionDir.setLastModified(oldTime)

            val freshTime = System.currentTimeMillis()
            File(freshSessionDir, ScanDraftRepository.MANIFEST_FILE_NAME).apply {
                writeText("""{"sessionId":"${freshSessionDir.name}","updatedAtMs":$freshTime,"pages":[{"id":"p1","rawCacheKey":"k1"}]}""")
                setLastModified(freshTime)
            }
            freshSessionDir.setLastModified(freshTime)

            ScanDraftRepository.sweepAbandonedDraftsAndLegacyCache(ctx)
            assertFalse("Expired draft should be swept", oldSessionDir.exists())
            assertTrue("Fresh draft should be preserved", freshSessionDir.exists())
            assertFalse("Legacy cacheDir/mattar_scan_* should be swept", legacyCacheDir.exists())
        } finally {
            oldSessionDir.deleteRecursively()
            freshSessionDir.deleteRecursively()
            legacyCacheDir.deleteRecursively()
        }
    }
}
