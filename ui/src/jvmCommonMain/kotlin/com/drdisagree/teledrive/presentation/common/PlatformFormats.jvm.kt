package com.drdisagree.teledrive.presentation.common

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

actual object PlatformFormats {

    private val systemDefault: Locale = Locale.getDefault()

    actual fun overrideLocale(languageTag: String?) {
        Locale.setDefault(languageTag?.let(Locale::forLanguageTag) ?: systemDefault)
    }

    actual fun oneDecimal(value: Double): String =
        String.format(Locale.getDefault(), "%.1f", value)

    actual fun mediumDate(epochMillis: Long): String =
        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(epochMillis))

    actual fun mediumDateShortTime(epochMillis: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMillis))

    actual fun monthDayYear(epochMillis: Long): String =
        SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(epochMillis))
}
