package com.mattar.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
}
