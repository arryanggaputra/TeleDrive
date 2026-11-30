package com.drdisagree.teledrive.presentation.common

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970

actual object PlatformFormats {

    private var locale: NSLocale = NSLocale.currentLocale

    actual fun overrideLocale(languageTag: String?) {
        locale = languageTag?.let { NSLocale(localeIdentifier = it.replace('-', '_')) }
            ?: NSLocale.currentLocale
    }

    actual fun oneDecimal(value: Double): String {
        val formatter = NSNumberFormatter().apply {
            numberStyle = NSNumberFormatterDecimalStyle
            locale = this@PlatformFormats.locale
            minimumFractionDigits = 1u
            maximumFractionDigits = 1u
            usesGroupingSeparator = false
        }
        return formatter.stringFromNumber(NSNumber(double = value)) ?: value.toString()
    }

    actual fun mediumDate(epochMillis: Long): String =
        styled(epochMillis, NSDateFormatterMediumStyle, NSDateFormatterNoStyle)

    actual fun mediumDateShortTime(epochMillis: Long): String =
        styled(epochMillis, NSDateFormatterMediumStyle, NSDateFormatterShortStyle)

    actual fun monthDayYear(epochMillis: Long): String {
        val formatter = NSDateFormatter().apply {
            locale = this@PlatformFormats.locale
            setLocalizedDateFormatFromTemplate("MMMdyyyy")
        }
        return formatter.stringFromDate(dateOf(epochMillis))
    }

    private fun styled(epochMillis: Long, date: ULong, time: ULong): String {
        val formatter = NSDateFormatter().apply {
            locale = this@PlatformFormats.locale
            dateStyle = date
            timeStyle = time
        }
        return formatter.stringFromDate(dateOf(epochMillis))
    }

    private fun dateOf(epochMillis: Long): NSDate =
        NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0)
}
