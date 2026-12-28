package com.mattar.app.document.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mattar.app.MainActivity
import com.mattar.app.R
import java.util.concurrent.atomic.AtomicInteger

/**
 * system notification helper for Mattar operations.
 * Posts non-blocking completion notifications for PDF merges, compressions, OCR, conversions,
 * camera scans, and backups when notification permissions are granted.
 */
object PdfNotificationHelper {
    const val CHANNEL_ID = "mattar_pdf_tasks"
    private const val CHANNEL_NAME = "PDF Operations & Exports"
    internal const val CHANNEL_DESCRIPTION =
        "Completion updates for PDF merges, text recognition, compression, and exports"
    private val nextNotificationId = AtomicInteger(2100)

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = CHANNEL_DESCRIPTION
            enableVibration(true)
        }
        // Calling createNotificationChannel on an existing channel ID updates its name and
        // description while preserving user-customized importance and vibration settings.
        manager.createNotificationChannel(channel)
    }

    fun postTaskCompleted(
        context: Context,
        title: String,
        body: String,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching {
            ensureChannel(context)
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val contentIntent = PendingIntent.getActivity(context, 0, launchIntent, pendingFlags)

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_mattar)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .build()

            NotificationManagerCompat.from(context)
                .notify(nextNotificationId.incrementAndGet(), notification)
        }
    }
}
