package com.drdisagree.teledrive.presentation.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.layout.ContentScale

/**
 * Drawn black on white whatever the theme: scanners expect dark on light and many reject an
 * inverted code.
 */
@Composable
fun QrCode(content: String, contentDescription: String?, modifier: Modifier = Modifier) {
    val image: ImageBitmap? = remember(content) { encodeQr(content) }
    if (image == null) return
    Image(
        bitmap = image,
        contentDescription = contentDescription,
        filterQuality = FilterQuality.None,
        contentScale = ContentScale.Fit,
        modifier = modifier.aspectRatio(1f)
    )
}

/**
 * Dark modules of a QR code for [content] at error correction level M, including a quiet zone of
 * [margin] modules; rows are indexed [y][x]. Null when the content cannot be encoded.
 */
internal expect fun qrModules(content: String, margin: Int, sizeHint: Int): Array<BooleanArray>?

private fun encodeQr(content: String): ImageBitmap? = runCatching {
    val matrix = qrModules(content, QR_MARGIN, QR_SIZE) ?: return null
    val height = matrix.size
    val width = matrix.firstOrNull()?.size ?: return null
    val image = ImageBitmap(width, height)
    val canvas = Canvas(image)
    val white = Paint().apply { color = Color.White }
    val black = Paint().apply { color = Color.Black }
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), white)
    val module = Size(1f, 1f)
    for (y in 0 until height) {
        for (x in 0 until width) {
            if (matrix[y][x]) {
                canvas.drawRect(
                    x.toFloat(),
                    y.toFloat(),
                    x + module.width,
                    y + module.height,
                    black
                )
            }
        }
    }
    image
}.getOrNull()

private const val QR_SIZE = 512
private const val QR_MARGIN = 1
