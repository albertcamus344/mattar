package com.mattar.app.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
class FormattersTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val utc: ZoneId = ZoneOffset.UTC
    private val sampleInstant: Instant = Instant.parse("2026-04-07T15:30:45Z")

    @Test
    fun testFormatBytes() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("500 B", formatBytes(500))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("2.0 MB", formatBytes(2 * 1024 * 1024))
    }

    @Test
    fun testPageLabel() {
        assertEquals("1 page", pageLabel(context, 1))
        assertEquals("5 pages", pageLabel(context, 5))
    }

    @Test
    fun testItemLabel() {
        assertEquals("1 item", itemLabel(context, 1))
        assertEquals("0 items", itemLabel(context, 0))
        assertEquals("5 items", itemLabel(context, 5))
    }

    @Test
    fun testRelativeTime() {
        val now = System.currentTimeMillis()
        assertEquals("Just now", relativeTime(context, now - 1000L, nowMs = now))
        assertEquals("5 min ago", relativeTime(context, now - 5 * 60_000L, nowMs = now))
        assertEquals("2h ago", relativeTime(context, now - 2 * 3600_000L, nowMs = now))
        assertEquals("Yesterday", relativeTime(context, now - 30 * 3600_000L, nowMs = now))
        assertEquals("3 days ago", relativeTime(context, now - 3 * 24 * 3600_000L, nowMs = now))
        assertEquals("Just now", relativeTimeText(now - 1000L, nowMs = now).asString(context.resources))
    }

    @Test
    fun testFormatDisplayFontName() {
        assertEquals("Calibri-Bold", formatDisplayFontName("ABCDEF+Calibri-Bold"))
        assertEquals("Helvetica-Bold", formatDisplayFontName("Helvetica-Bold"))
    }

    @Test
    fun formatShortMonthDay_formatsExpectedDate() {
        assertEquals("Apr 7", formatShortMonthDay(sampleInstant.toEpochMilli(), zoneId = utc))
    }

    @Test
    fun formatFileTimestamp_formatsExpectedPattern() {
        assertEquals("Apr 7 1530", formatFileTimestamp(sampleInstant, zoneId = utc))
    }

    @Test
    fun formatScanRecordTimestamp_formatsExpectedPatternInFixedTimezones() {
        assertEquals("2026-04-07 15:30", formatScanRecordTimestamp(sampleInstant, zoneId = utc))
        assertEquals(
            "2026-04-07 17:30",
            formatScanRecordTimestamp(sampleInstant, zoneId = ZoneOffset.ofHours(2)),
        )
        assertEquals(
            "2026-04-07 10:30",
            formatScanRecordTimestamp(sampleInstant, zoneId = ZoneOffset.ofHours(-5)),
        )
    }

    @Test
    fun formatFormDateMillis_supportsValidPatternsNullBlankAndInvalidFallback() {
        val utcMidnightMillis = Instant.parse("2026-04-07T00:00:00Z").toEpochMilli()

        assertEquals("2026-04-07", formatFormDateMillis(utcMidnightMillis, "yyyy-MM-dd"))
        assertEquals("07/04/2026", formatFormDateMillis(utcMidnightMillis, "dd/MM/yyyy"))
        assertEquals("Apr 07, 2026", formatFormDateMillis(utcMidnightMillis, "MMM dd, yyyy"))
        assertEquals("04/07/2026", formatFormDateMillis(utcMidnightMillis, "MM/dd/yyyy"))
        assertEquals("04/07/2026", formatFormDateMillis(utcMidnightMillis, null))
        assertEquals("04/07/2026", formatFormDateMillis(utcMidnightMillis, ""))
        assertEquals("04/07/2026", formatFormDateMillis(utcMidnightMillis, "   "))
        assertEquals("04/07/2026", formatFormDateMillis(utcMidnightMillis, "invalid-pattern-Q"))
        assertEquals("04/07/2026", formatFormDateMillis(utcMidnightMillis, "yyyy-MM-dd'unclosed"))
    }

    @Test
    fun formatFormDateMillis_preservesUtcMidnightAcrossNegativeLocalTimezone() {
        val utcMidnightMillis = Instant.parse("2026-04-07T00:00:00Z").toEpochMilli()
        val previousTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            assertEquals("04/07/2026", formatFormDateMillis(utcMidnightMillis, null))
            assertEquals("2026-04-07", formatFormDateMillis(utcMidnightMillis, "yyyy-MM-dd"))
        } finally {
            TimeZone.setDefault(previousTimeZone)
        }
    }

    @Test
    fun formatSignDate_supportsAllPresetsAndCustomFallback() {
        assertEquals("Apr 07, 2026", formatSignDate("MMM dd, yyyy", sampleInstant, zoneId = utc))
        assertEquals("04/07/2026", formatSignDate("MM/dd/yyyy", sampleInstant, zoneId = utc))
        assertEquals("2026-04-07", formatSignDate("yyyy-MM-dd", sampleInstant, zoneId = utc))
        assertEquals("07 Apr 2026", formatSignDate("dd MMM yyyy", sampleInstant, zoneId = utc))
        assertEquals("2026/04/07", formatSignDate("yyyy/MM/dd", sampleInstant, zoneId = utc))
    }

    @Test
    fun formatSignatureTimestamp_includesRfc822Offset() {
        assertEquals("2026.04.07 15:30:45 +0000", formatSignatureTimestamp(sampleInstant, zoneId = utc))
        val plusTwo = ZoneOffset.ofHours(2)
        assertEquals("2026.04.07 17:30:45 +0200", formatSignatureTimestamp(sampleInstant, zoneId = plusTwo))
    }

    @Test
    fun formatCertificateExpiry_formatsMonthAndYear() {
        assertEquals("Apr 2026", formatCertificateExpiry(sampleInstant, zoneId = utc))
    }

    @Test
    fun formatBackupTimestamp_handlesSameDayPriorDayAndDynamicLocale() {
        val sameDayNow = Instant.parse("2026-04-07T18:00:00Z")
        val sameDay = formatBackupTimestamp(
            context = context,
            timestampMs = sampleInstant.toEpochMilli(),
            now = sameDayNow,
            zoneId = utc,
            locale = Locale.US,
        )
        assertEquals("Today, 3:30 PM", sameDay)
        assertEquals(
            "Today, 3:30 PM",
            formatBackupTimestampText(
                timestampMs = sampleInstant.toEpochMilli(),
                now = sameDayNow,
                zoneId = utc,
                locale = Locale.US,
            ).asString(context.resources),
        )

        val nextDayNow = Instant.parse("2026-04-08T09:00:00Z")
        val priorDayUs = formatBackupTimestamp(
            context = context,
            timestampMs = sampleInstant.toEpochMilli(),
            now = nextDayNow,
            zoneId = utc,
            locale = Locale.US,
        )
        assertEquals("Apr 7, 3:30 PM", priorDayUs)

        val priorDayFr = formatBackupTimestamp(
            context = context,
            timestampMs = sampleInstant.toEpochMilli(),
            now = nextDayNow,
            zoneId = utc,
            locale = Locale.FRENCH,
        )
        assertTrue(
            "French locale should format localized month name, got: $priorDayFr",
            priorDayFr.contains("avr", ignoreCase = true),
        )
    }
}
