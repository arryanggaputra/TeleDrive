package com.drdisagree.teledrive.presentation.common

/** Locale-aware formatting the platform does best; every output follows [overrideLocale]. */
expect object PlatformFormats {

    /** A BCP 47 tag the user picked in settings, or null to follow the system again. */
    fun overrideLocale(languageTag: String?)

    /** One fractional digit with the locale's decimal separator, like "%.1f". */
    fun oneDecimal(value: Double): String

    fun mediumDate(epochMillis: Long): String

    fun mediumDateShortTime(epochMillis: Long): String

    /** "MMM d, yyyy" in the locale's month names. */
    fun monthDayYear(epochMillis: Long): String
}
