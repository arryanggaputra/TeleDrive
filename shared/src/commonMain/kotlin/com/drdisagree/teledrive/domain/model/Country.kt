package com.drdisagree.teledrive.domain.model

data class Country(
    val isoCode: String,
    val name: String,
    val callingCode: String
) {

    val flag: String
        get() = isoCode
            .uppercase()
            .filter { it in 'A'..'Z' }
            .takeIf { it.length == 2 }
            ?.map { codePointToString(REGIONAL_INDICATOR_BASE + (it - 'A')) }
            ?.joinToString("")
            .orEmpty()

    private companion object {
        const val REGIONAL_INDICATOR_BASE = 0x1F1E6

        fun codePointToString(codePoint: Int): String {
            val offset = codePoint - 0x10000
            val high = (0xD800 + (offset shr 10)).toChar()
            val low = (0xDC00 + (offset and 0x3FF)).toChar()
            return charArrayOf(high, low).concatToString()
        }
    }
}
