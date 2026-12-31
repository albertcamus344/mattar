package com.mattar.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UiTextTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun stringResource_resolvesWithoutArgs() {
        val text = UiText.StringResource(R.string.common_cancel)
        assertEquals("Cancel", text.asString(context))
        assertEquals("Cancel", text.asString(context.resources))
    }

    @Test
    fun stringResource_resolvesWithPositionalArgs() {
        val text = UiText.StringResource(R.string.vm_saved_document, "Report.pdf")
        assertEquals("Saved Report.pdf", text.asString(context))
    }

    @Test
    fun pluralResource_resolvesZeroOneAndMany() {
        assertEquals("0 pages", UiText.PluralResource(R.plurals.page_count, 0, 0).asString(context))
        assertEquals("1 page", UiText.PluralResource(R.plurals.page_count, 1, 1).asString(context))
        assertEquals("5 pages", UiText.PluralResource(R.plurals.page_count, 5, 5).asString(context))
    }

    @Test
    fun stringResource_resolvesNestedUiTextArgs() {
        val nested = UiText.PluralResource(R.plurals.page_count, 3, 3)
        val composed = UiText.StringResource(R.string.vm_created_from_images, "Photos.pdf", nested)
        assertEquals("Created Photos.pdf (3 pages)", composed.asString(context))
    }

    @Test
    fun dynamicString_returnsLiteralValue() {
        val text = UiText.DynamicString("Custom message")
        assertEquals("Custom message", text.asString(context))
        assertEquals("Custom message", text.asString(context.resources))
    }
}
