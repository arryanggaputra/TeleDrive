package com.drdisagree.teledrive.presentation.components

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal actual fun qrModules(content: String, margin: Int, sizeHint: Int): Array<BooleanArray>? =
    runCatching {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to margin
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizeHint, sizeHint, hints)
        Array(matrix.height) { y -> BooleanArray(matrix.width) { x -> matrix.get(x, y) } }
    }.getOrNull()
