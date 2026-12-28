package com.mattar.app.document.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfNotificationHelperTest {
    @Test
    fun ensureChannel_registersPlainLanguageDescriptionAndUpdatesExistingInstall() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Simulate an existing install that still has the legacy "OCR" channel description.
        val legacyChannel = NotificationChannel(
            PdfNotificationHelper.CHANNEL_ID,
            "PDF Operations & Exports",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Completion updates for PDF merges, OCR, compression, and exports"
        }
        manager.createNotificationChannel(legacyChannel)

        PdfNotificationHelper.ensureChannel(context)

        val updated = manager.getNotificationChannel(PdfNotificationHelper.CHANNEL_ID)
        assertNotNull(updated)
        assertEquals("mattar_pdf_tasks", updated.id)
        assertEquals(
            "Completion updates for PDF merges, text recognition, compression, and exports",
            updated.description,
        )
        assertFalse(updated.description.contains("OCR"))
    }

    @Test
    fun postTaskCompleted_usesMonochromeMattarSmallIcon() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        PdfNotificationHelper.postTaskCompleted(
            context = context,
            title = "PDF compressed",
            body = "Saved smaller copy",
        )

        val notifications = shadowOf(manager).allNotifications
        assertEquals(1, notifications.size)
        val posted = notifications.first()
        assertEquals(R.drawable.ic_notification_mattar, posted.smallIcon.resId)
        assertEquals(PdfNotificationHelper.CHANNEL_ID, posted.channelId)
    }
}
