package com.mattar.app.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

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
    fun clearTemporaryCacheDeletesThumbnailsAndTempFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = UserPreferencesStore(context)

        val thumbDir = java.io.File(context.cacheDir, "thumbnails").apply { mkdirs() }
        val thumbFile = java.io.File(thumbDir, "doc_preview.png").apply { writeBytes(ByteArray(2048) { 1 }) }
        val tempDir = java.io.File(context.cacheDir, "working").apply { mkdirs() }
        val tempFile = java.io.File(tempDir, "temp_render.bin").apply { writeBytes(ByteArray(1024) { 2 }) }

        assertTrue(thumbFile.exists())
        assertTrue(tempFile.exists())

        val freed = store.clearTemporaryCache()
        assertTrue("Expected freed bytes >= 3072, got $freed", freed >= 3072L)
        assertTrue("Thumbnails directory should be deleted", !thumbFile.exists())
        assertTrue("Temporary cache file should be deleted", !tempFile.exists())

        val breakdown = store.computeStorageBreakdown()
        assertEquals(0L, breakdown.thumbnailsBytes)
        assertEquals(0L, breakdown.tempCacheBytes)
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
    }

    @Test
    fun reduceMotionPersistsAcrossRestartsAndBackupRestore() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("mattar_user_preferences", Context.MODE_PRIVATE).edit().clear().commit()

        val store = UserPreferencesStore(context)
        assertEquals(false, store.profile.value.reduceMotion)

        store.updateProfile { it.copy(reduceMotion = true) }
        val exported = store.exportPreferencesJson()
        assertTrue(exported.contains("\"reduceMotion\": true"))

        val afterRestart = UserPreferencesStore(context)
        assertEquals(true, afterRestart.profile.value.reduceMotion)

        // Legacy backup without reduceMotion defaults to false on replace restore
        afterRestart.restorePreferencesJson("""{"displayName":"Legacy"}""", replaceExisting = true)
        assertEquals(false, afterRestart.profile.value.reduceMotion)

        // Restoring exported backup re-enables reduceMotion
        afterRestart.restorePreferencesJson(exported, replaceExisting = true)
        assertEquals(true, afterRestart.profile.value.reduceMotion)
    }

    @Test
    fun computeStorageBreakdownScansThumbnailsOnceAndReturnsExactTotals() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val docsDir = java.io.File(context.filesDir, "documents")
        docsDir.deleteRecursively()
        docsDir.mkdirs()
        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }

        val docA = java.io.File(docsDir, "a.pdf").apply { writeBytes(ByteArray(4096) { 1 }) }
        val docB = java.io.File(docsDir, "b.pdf").apply { writeBytes(ByteArray(1024) { 2 }) }
        val thumbDir = java.io.File(context.cacheDir, "thumbnails").apply { mkdirs() }
        val thumbFile = java.io.File(thumbDir, "preview.png").apply { writeBytes(ByteArray(2048) { 3 }) }
        val nestedThumbDir = java.io.File(thumbDir, "nested").apply { mkdirs() }
        val nestedThumbFile = java.io.File(nestedThumbDir, "page2.png").apply { writeBytes(ByteArray(512) { 4 }) }
        val workingDir = java.io.File(context.cacheDir, "working").apply { mkdirs() }
        val workingFile = java.io.File(workingDir, "temp.bin").apply { writeBytes(ByteArray(1024) { 5 }) }
        val directCacheFile = java.io.File(context.cacheDir, "direct.tmp").apply { writeBytes(ByteArray(384) { 6 }) }

        val store = UserPreferencesStore(context)
        val visitCounts = mutableMapOf<String, Int>()
        store.directorySizeObserver = { file ->
            val key = file.absolutePath
            visitCounts[key] = (visitCounts[key] ?: 0) + 1
        }

        val breakdown = store.computeStorageBreakdown()

        assertEquals(5120L, breakdown.documentsBytes)
        assertEquals(2560L, breakdown.thumbnailsBytes)
        assertEquals(1408L, breakdown.tempCacheBytes)
        assertEquals(5120L + 2560L + 1408L, breakdown.totalUsedBytes)

        assertEquals(1, visitCounts[docA.absolutePath])
        assertEquals(1, visitCounts[docB.absolutePath])
        assertEquals(1, visitCounts[thumbDir.absolutePath])
        assertEquals(1, visitCounts[thumbFile.absolutePath])
        assertEquals(1, visitCounts[nestedThumbDir.absolutePath])
        assertEquals(1, visitCounts[nestedThumbFile.absolutePath])
        assertEquals(1, visitCounts[workingDir.absolutePath])
        assertEquals(1, visitCounts[workingFile.absolutePath])
        assertEquals(1, visitCounts[directCacheFile.absolutePath])

        assertTrue(
            "Expected totalDeviceFreeBytes >= 1 GiB, got ${breakdown.totalDeviceFreeBytes}",
            breakdown.totalDeviceFreeBytes >= 1024L * 1024L * 1024L,
        )
    }

    @Test
    fun computeStorageBreakdownFallsBackWhenStorageManagerUnavailableOrThrows() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val expectedFallback = 64L * 1024 * 1024 * 1024

        val nullStorageManagerContext = object : ContextWrapper(baseContext) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.STORAGE_SERVICE) null else super.getSystemService(name)
        }
        val nullServiceBreakdown = UserPreferencesStore(nullStorageManagerContext).computeStorageBreakdown()
        assertEquals(expectedFallback, nullServiceBreakdown.totalDeviceFreeBytes)

        val throwingStorageManagerContext = object : ContextWrapper(baseContext) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.STORAGE_SERVICE) {
                    throw java.io.IOException("Simulated storage service failure")
                } else {
                    super.getSystemService(name)
                }

            override fun getFilesDir(): File = baseContext.filesDir
        }
        val throwingServiceBreakdown = UserPreferencesStore(throwingStorageManagerContext).computeStorageBreakdown()
        assertEquals(expectedFallback, throwingServiceBreakdown.totalDeviceFreeBytes)
    }
}
