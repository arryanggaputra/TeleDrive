package com.drdisagree.teledrive.core.media

import com.drdisagree.teledrive.core.common.currentTimeMillis
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toInstant
import kotlin.time.ExperimentalTime

object CaptureTime {

    private const val EARLIEST = 631_152_000_000L
    private const val FUTURE_SLACK_MS = 86_400_000L
    private val offsetPattern = Regex("""^([+-])(\d{2}):(\d{2})$""")
    private val exifPattern = Regex("""^(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})$""")
    private val mediaPattern = Regex("""^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})(?:\.(\d{3}))?(Z?)$""")

    fun fromExif(
        value: String?,
        offset: String?,
        zone: TimeZone = TimeZone.currentSystemDefault()
    ): Long? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parsedZone = offset?.trim()?.let(::zoneOf) ?: zone
        val match = exifPattern.matchEntire(text) ?: return null
        val (year, month, day, hour, minute, second) = match.destructured
        return toMillis(year, month, day, hour, minute, second, "0", parsedZone)
    }

    /** Accepts yyyyMMdd'T'HHmmss with optional .SSS and Z, always read as UTC. */
    fun fromMediaDate(value: String?): Long? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val match = mediaPattern.matchEntire(text) ?: return null
        val groups = match.groupValues
        // The millisecond form is only valid with a trailing Z, as the original patterns required.
        if (groups[7].isNotEmpty() && groups[8].isEmpty()) return null
        return toMillis(
            groups[1], groups[2], groups[3], groups[4], groups[5], groups[6],
            groups[7].ifEmpty { "0" },
            TimeZone.UTC
        )
    }

    fun plausible(millis: Long?, now: Long = currentTimeMillis()): Long? =
        millis?.takeIf { it >= EARLIEST && it <= now + FUTURE_SLACK_MS }

    @OptIn(ExperimentalTime::class)
    private fun toMillis(
        year: String,
        month: String,
        day: String,
        hour: String,
        minute: String,
        second: String,
        millis: String,
        zone: TimeZone
    ): Long? {
        // Strict like a non-lenient SimpleDateFormat: out-of-range fields are rejected.
        val local = runCatching {
            LocalDateTime(
                year.toInt(), month.toInt(), day.toInt(),
                hour.toInt(), minute.toInt(), second.toInt(),
                millis.toInt() * 1_000_000
            )
        }.getOrNull() ?: return null
        return plausible(local.toInstant(zone).toEpochMilliseconds())
    }

    private fun zoneOf(offset: String): TimeZone? {
        val match = offsetPattern.matchEntire(offset) ?: return null
        val (sign, hours, minutes) = match.destructured
        val signum = if (sign == "-") -1 else 1
        return runCatching {
            UtcOffset(hours = signum * hours.toInt(), minutes = signum * minutes.toInt()).asTimeZone()
        }.getOrNull()
    }
}
