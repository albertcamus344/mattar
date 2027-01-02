package com.mattar.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.DocumentBrowseTabKey
import com.mattar.app.model.PdfDocument
import com.mattar.app.model.buildDocumentBrowseTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UserPreferencesStoreTest {
    @Test
    fun freshInstallUsesMattarDefaults() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE).edit().clear().commit()

        val store = UserPreferencesStore(context)
        assertEquals("", store.profile.value.displayName)
        assertEquals("", store.profile.value.email)
        assertEquals("", store.profile.value.organization)
    }

    @Test
    fun profileDisplayNameCanBeClearedAndPersistedPreferencesSurviveRestart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE).edit().clear().commit()

        val first = UserPreferencesStore(context)
        first.updateProfile { it.copy(displayName = "Ada Lovelace", email = "ada@example.com", organization = "Analytical") }

        first.updateProfile { it.copy(displayName = "") }
        assertEquals("", first.profile.value.displayName)

        first.setFilesSortOrder(com.mattar.app.model.DocumentSortField.SIZE, true)
        first.markNotificationPromptShown()

        val second = UserPreferencesStore(context)
        assertEquals("", second.profile.value.displayName)
        assertEquals("ada@example.com", second.profile.value.email)
        assertEquals("Analytical", second.profile.value.organization)
        assertEquals(com.mattar.app.model.DocumentSortField.SIZE, second.filesSortField.value)
        assertTrue(second.filesSortAscending.value)
        assertTrue(second.notificationPromptShown.value)
    }

    @Test
    fun customFoldersPersistAcrossRestarts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE).edit().clear().commit()

        val firstLaunch = UserPreferencesStore(context)
        assertTrue(firstLaunch.addFolder("Work"))
        assertTrue(firstLaunch.addFolder("Contracts"))
        assertTrue(firstLaunch.addFolder("Receipts"))
        assertTrue(firstLaunch.addFolder("Personal"))
        assertTrue(firstLaunch.addFolder("Clients"))

        val afterRestart = UserPreferencesStore(context)
        assertEquals(
            listOf("Work", "Contracts", "Receipts", "Personal", "Clients"),
            afterRestart.folders.value,
        )

        // Rename and delete folder with case-insensitive uniqueness
        assertFalse(afterRestart.renameFolder("Work", "   "))
        assertFalse(afterRestart.renameFolder("Work", "contracts"))
        assertTrue(afterRestart.renameFolder("Work", "Projects"))
        assertTrue(afterRestart.deleteFolder("Receipts"))

        val afterMutate = UserPreferencesStore(context)
        assertEquals(
            listOf("Projects", "Contracts", "Personal", "Clients"),
            afterMutate.folders.value,
        )

        // buildDocumentBrowseTabs merges empty custom folders, document folders, and optional Trash
        val docs = listOf(
            PdfDocument(
                id = "1",
                name = "Invoice.pdf",
                filePath = "/tmp/Invoice.pdf",
                sizeBytes = 100L,
                pageCount = 1,
                addedAt = 1L,
                modifiedAt = 1L,
                folderName = "projects",
            ),
            PdfDocument(
                id = "2",
                name = "Tax.pdf",
                filePath = "/tmp/Tax.pdf",
                sizeBytes = 100L,
                pageCount = 1,
                addedAt = 1L,
                modifiedAt = 1L,
                folderName = "Taxes",
            ),
        )
        val tabs = buildDocumentBrowseTabs(
            documents = docs,
            customFolders = listOf("Projects", "EmptyFolder"),
            includeTrash = true,
        )
        assertEquals(
            listOf(
                DocumentBrowseTabKey.All to "All",
                DocumentBrowseTabKey.Folder("Projects") to "Projects",
                DocumentBrowseTabKey.Folder("EmptyFolder") to "EmptyFolder",
                DocumentBrowseTabKey.Folder("Taxes") to "Taxes",
                DocumentBrowseTabKey.Trash to "Trash",
            ),
            tabs,
        )
    }

    @Test
    fun reduceMotionPersistsAcrossRestarts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE).edit().clear().commit()

        val store = UserPreferencesStore(context)
        assertEquals(false, store.profile.value.reduceMotion)

        store.updateProfile { it.copy(reduceMotion = true) }

        val afterRestart = UserPreferencesStore(context)
        assertEquals(true, afterRestart.profile.value.reduceMotion)
    }

    @Test
    fun scanExportDefaultsPersistAndFallbackSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val initial = UserPreferencesStore(context)
        assertEquals(
            ScanExportOptions(
                pageSize = ScanPdfPageSize.A4,
                quality = ScanPdfQuality.STANDARD,
                embedOcrText = false,
            ),
            initial.profile.value.resolveScanExportOptions(),
        )

        // When scanExportPageSize is null, defaultPageSize drives page size resolution.
        initial.updateProfile { it.copy(defaultPageSize = "US Letter", scanExportPageSize = null) }
        assertEquals(ScanPdfPageSize.LETTER, initial.profile.value.resolveScanExportOptions().pageSize)

        // Explicit scan export defaults persist across restarts.
        initial.updateProfile {
            it.copy(
                scanExportPageSize = ScanPdfPageSize.FIT_SCAN.name,
                scanExportQuality = ScanPdfQuality.HIGH.name,
                scanEmbedOcrText = true,
            )
        }
        val afterRestart = UserPreferencesStore(context)
        assertEquals(
            ScanExportOptions(
                pageSize = ScanPdfPageSize.FIT_SCAN,
                quality = ScanPdfQuality.HIGH,
                embedOcrText = true,
            ),
            afterRestart.profile.value.resolveScanExportOptions(),
        )

        // Corrupt stored enum strings fall back safely to defaultPageSize / STANDARD.
        prefs.edit()
            .putString("scan_export_page_size", "NOT_A_SIZE")
            .putString("scan_export_quality", "NOT_A_QUALITY")
            .commit()
        val recovered = UserPreferencesStore(context)
        assertEquals(
            ScanExportOptions(
                pageSize = ScanPdfPageSize.LETTER,
                quality = ScanPdfQuality.STANDARD,
                embedOcrText = true,
            ),
            recovered.profile.value.resolveScanExportOptions(),
        )
    }

    @Test
    fun welcomeSampleSeededDefaultsFalseAndPersistsAcrossRestarts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE).edit().clear().commit()

        val fresh = UserPreferencesStore(context)
        assertFalse("Fresh install should default welcomeSampleSeeded to false", fresh.welcomeSampleSeeded.value)

        fresh.markWelcomeSampleSeeded()
        assertTrue(fresh.welcomeSampleSeeded.value)

        val afterRestart = UserPreferencesStore(context)
        assertTrue("welcomeSampleSeeded must persist across restarts", afterRestart.welcomeSampleSeeded.value)
    }

    @Test
    fun withScanExportDefaults_preservesNullScanPageSizeWhenUnchangedAndPersistsExplicitOverride() {
        val base = com.mattar.app.model.UserProfilePreferences(
            defaultPageSize = "US Letter",
            scanExportPageSize = null,
            scanExportQuality = ScanPdfQuality.STANDARD.name,
            scanEmbedOcrText = false,
        )

        // Updating quality/OCR while keeping the inherited page size (LETTER) preserves scanExportPageSize = null
        val updatedQuality = base.withScanExportDefaults(
            ScanExportOptions(
                pageSize = ScanPdfPageSize.LETTER,
                quality = ScanPdfQuality.HIGH,
                embedOcrText = true,
            ),
        )
        assertEquals(null, updatedQuality.scanExportPageSize)
        assertEquals(ScanPdfQuality.HIGH.name, updatedQuality.scanExportQuality)
        assertTrue(updatedQuality.scanEmbedOcrText)

        // Changing defaultPageSize afterward still flows through when scanExportPageSize remained null
        val afterDefaultChange = updatedQuality.copy(defaultPageSize = "A4")
        assertEquals(ScanPdfPageSize.A4, afterDefaultChange.resolveScanExportOptions().pageSize)

        // Choosing a different page size stores an explicit override
        val explicitOverride = base.withScanExportDefaults(
            ScanExportOptions(
                pageSize = ScanPdfPageSize.FIT_SCAN,
                quality = ScanPdfQuality.STANDARD,
                embedOcrText = false,
            ),
        )
        assertEquals(ScanPdfPageSize.FIT_SCAN.name, explicitOverride.scanExportPageSize)

        // Once explicitly overridden, saving even the same size as defaultPageSize keeps an explicit value
        val keptExplicit = explicitOverride.withScanExportDefaults(
            ScanExportOptions(
                pageSize = ScanPdfPageSize.LETTER,
                quality = ScanPdfQuality.COMPACT,
                embedOcrText = false,
            ),
        )
        assertEquals(ScanPdfPageSize.LETTER.name, keptExplicit.scanExportPageSize)
    }

    @Test
    fun ocrScriptAndMarginTrimPreferencesPersistAndFallbackSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val initial = UserPreferencesStore(context)
        assertEquals(com.mattar.app.pipelines.OcrScript.LATIN, initial.profile.value.resolveScanExportOptions().ocrScript)
        assertEquals(com.mattar.app.model.MarginTrimMode.OFF.key, initial.profile.value.marginTrimMode)

        initial.updateProfile {
            it.copy(
                scanOcrScript = com.mattar.app.pipelines.OcrScript.KOREAN.name,
                marginTrimMode = com.mattar.app.model.MarginTrimMode.AUTO.key,
                marginTrimPaddingFraction = 0.04f,
            )
        }

        val afterRestart = UserPreferencesStore(context)
        assertEquals(com.mattar.app.pipelines.OcrScript.KOREAN, afterRestart.profile.value.resolveScanExportOptions().ocrScript)
        assertEquals(com.mattar.app.model.MarginTrimMode.AUTO.key, afterRestart.profile.value.marginTrimMode)
        assertEquals(0.04f, afterRestart.profile.value.marginTrimPaddingFraction, 0.001f)

        prefs.edit()
            .putString("scan_ocr_script", "CORRUPT_SCRIPT")
            .putString("margin_trim_mode", "CORRUPT_MODE")
            .commit()
        val recovered = UserPreferencesStore(context)
        assertEquals(com.mattar.app.pipelines.OcrScript.LATIN, recovered.profile.value.resolveScanExportOptions().ocrScript)
        assertEquals(com.mattar.app.model.MarginTrimMode.OFF, com.mattar.app.model.MarginTrimMode.fromKey(recovered.profile.value.marginTrimMode))
    }
}
