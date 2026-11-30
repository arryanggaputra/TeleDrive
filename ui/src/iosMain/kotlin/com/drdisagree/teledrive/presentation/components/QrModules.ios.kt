package com.drdisagree.teledrive.presentation.components

import qrcode.raw.ErrorCorrectionLevel
import qrcode.raw.QRCodeProcessor

/** One cell per module; the image is scaled up without smoothing, so it stays sharp. */
internal actual fun qrModules(content: String, margin: Int, sizeHint: Int): Array<BooleanArray>? =
    runCatching {
        val squares = QRCodeProcessor(content, ErrorCorrectionLevel.MEDIUM).encode()
        val modules = squares.size
        val size = modules + margin * 2
        Array(size) { y ->
            BooleanArray(size) { x ->
                val row = y - margin
                val column = x - margin
                row in 0 until modules && column in 0 until modules && squares[row][column].dark
            }
        }
    }.getOrNull()
