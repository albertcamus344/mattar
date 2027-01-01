package com.mattar.app.model

import android.content.Context
import android.content.res.Resources
import com.mattar.app.R
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

private val SHORT_MONTH_DAY_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d", Locale.US)

private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d HHmm", Locale.US)

private val SCAN_RECORD_TIMESTAMP_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

private val DEFAULT_FORM_DATE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.US)

private val SIGNATURE_TIMESTAMP_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm:ss Z", Locale.US)

private val CERTIFICATE_EXPIRY_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM yyyy", Locale.US)

private val BACKUP_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("h:mm a")

private val BACKUP_DATE_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, h:mm a")

private val SIGN_DATE_FORMATTERS: Map<String, DateTimeFormatter> = mapOf(
    "MMM dd, yyyy" to DateTimeFormatter.ofPattern("MMM dd, yyyy", Locale.US),
    "MM/dd/yyyy" to DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.US),
    "yyyy-MM-dd" to DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US),
    "dd MMM yyyy" to DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.US),
)

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (ln(bytes.toDouble()) / ln(1024.0)).toInt().coerceIn(0, units.lastIndex)
    val value = bytes / 1024.0.pow(digitGroups.toDouble())
    return if (digitGroups == 0) "$bytes B" else String.format(Locale.US, "%.1f %s", value, units[digitGroups])
}

fun relativeTimeText(
    timestamp: Long,
    nowMs: Long = System.currentTimeMillis(),
): UiText {
    val delta = nowMs - timestamp
    val minute = 60_000L
    val hour = 60 * minute
    val day = 24 * hour
    return when {
        delta < minute -> UiText.StringResource(R.string.time_just_now)
        delta < hour -> {
            val minutes = (delta / minute).toInt()
            UiText.PluralResource(R.plurals.time_minutes_ago, minutes, minutes)
        }
        delta < day -> {
            val hours = (delta / hour).toInt()
            UiText.PluralResource(R.plurals.time_hours_ago, hours, hours)
        }
        delta < 2 * day -> UiText.StringResource(R.string.time_yesterday)
        delta < 7 * day -> {
            val days = (delta / day).toInt()
            UiText.PluralResource(R.plurals.time_days_ago, days, days)
        }
        else -> UiText.DynamicString(formatShortMonthDay(timestamp))
    }
}

fun relativeTime(
    resources: Resources,
    timestamp: Long,
    nowMs: Long = System.currentTimeMillis(),
): String = relativeTimeText(timestamp, nowMs).asString(resources)

fun relativeTime(
    context: Context,
    timestamp: Long,
    nowMs: Long = System.currentTimeMillis(),
): String = relativeTimeText(timestamp, nowMs).asString(context)

fun formatShortMonthDay(
    timestampMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String = Instant.ofEpochMilli(timestampMs).atZone(zoneId).format(SHORT_MONTH_DAY_FORMATTER)

fun formatFileTimestamp(
    instant: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String = instant.atZone(zoneId).format(FILE_TIMESTAMP_FORMATTER)

fun formatScanRecordTimestamp(
    instant: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String = instant.atZone(zoneId).format(SCAN_RECORD_TIMESTAMP_FORMATTER)

private val customDateFormatterCache = java.util.concurrent.ConcurrentHashMap<String, DateTimeFormatter>()

private fun cachedDateFormatter(pattern: String): DateTimeFormatter =
    customDateFormatterCache.getOrPut(pattern) { DateTimeFormatter.ofPattern(pattern, Locale.US) }

fun formatFormDateMillis(
    epochMillis: Long,
    pattern: String?,
): String {
    val utcDateTime = Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC)
    val requestedPattern = pattern?.takeIf { it.isNotBlank() }
    if (requestedPattern == null || requestedPattern == "MM/dd/yyyy") {
        return utcDateTime.format(DEFAULT_FORM_DATE_FORMATTER)
    }
    return runCatching {
        utcDateTime.format(cachedDateFormatter(requestedPattern))
    }.getOrElse {
        utcDateTime.format(DEFAULT_FORM_DATE_FORMATTER)
    }
}

fun formatSignDate(
    pattern: String,
    instant: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val formatter = SIGN_DATE_FORMATTERS[pattern] ?: cachedDateFormatter(pattern)
    return instant.atZone(zoneId).format(formatter)
}

fun formatSignatureTimestamp(
    instant: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String = ZonedDateTime.ofInstant(instant, zoneId).format(SIGNATURE_TIMESTAMP_FORMATTER)

fun formatCertificateExpiry(
    instant: Instant,
    zoneId: ZoneId = ZoneId.systemDefault(),
): String = instant.atZone(zoneId).format(CERTIFICATE_EXPIRY_FORMATTER)

fun formatBackupTimestampText(
    timestampMs: Long,
    now: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): UiText {
    val nowZdt = now.atZone(zoneId)
    val targetZdt = Instant.ofEpochMilli(timestampMs).atZone(zoneId)
    return if (nowZdt.toLocalDate() == targetZdt.toLocalDate()) {
        UiText.StringResource(
            R.string.time_today_at,
            targetZdt.format(BACKUP_TIME_FORMATTER.withLocale(locale)),
        )
    } else {
        UiText.DynamicString(targetZdt.format(BACKUP_DATE_TIME_FORMATTER.withLocale(locale)))
    }
}

fun formatBackupTimestamp(
    resources: Resources,
    timestampMs: Long,
    now: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = formatBackupTimestampText(
    timestampMs = timestampMs,
    now = now,
    zoneId = zoneId,
    locale = locale,
).asString(resources)

fun formatBackupTimestamp(
    context: Context,
    timestampMs: Long,
    now: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = formatBackupTimestampText(
    timestampMs = timestampMs,
    now = now,
    zoneId = zoneId,
    locale = locale,
).asString(context)

fun pageLabelText(count: Int): UiText = UiText.PluralResource(R.plurals.page_count, count, count)

fun pageLabel(resources: Resources, count: Int): String = pageLabelText(count).asString(resources)

fun pageLabel(context: Context, count: Int): String = pageLabelText(count).asString(context)

fun itemLabelText(count: Int): UiText = UiText.PluralResource(R.plurals.item_count, count, count)

fun itemLabel(resources: Resources, count: Int): String = itemLabelText(count).asString(resources)

fun itemLabel(context: Context, count: Int): String = itemLabelText(count).asString(context)

fun formatDisplayFontName(fontName: String): String =
    if (fontName.contains("+")) {
        fontName.substringAfter("+")
    } else {
        fontName
    }
