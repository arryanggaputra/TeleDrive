package com.drdisagree.teledrive.ios.media

import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.io.writeBytes
import com.drdisagree.teledrive.core.media.ChannelPhotoPreparer
import com.drdisagree.teledrive.ios.crypto.toByteArray
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.useContents
import okio.Path
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIRectFill

/** UIKit decoding honors EXIF orientation, so pictures taken sideways come out upright. */
@OptIn(ExperimentalForeignApi::class)
class IosChannelPhotoPreparer : ChannelPhotoPreparer {

    override fun prepare(source: Path, target: Path): Boolean = runCatching {
        val image = UIImage.imageWithContentsOfFile(source.toString()) ?: return false
        val (width, height) = image.size.useContents { width to height }
        if (width <= 0.0 || height <= 0.0) return false
        val side = minOf(width, height)
        val size = minOf(side, ChannelPhotoPreparer.SIZE.toDouble()).toInt().coerceAtLeast(1).toDouble()
        val scale = size / side
        val format = UIGraphicsImageRendererFormat.preferredFormat().apply {
            this.scale = 1.0
            opaque = true
        }
        val renderer = UIGraphicsImageRenderer(size = CGSizeMake(size, size), format = format)
        val rendered = renderer.imageWithActions { _ ->
            UIColor.whiteColor.setFill()
            UIRectFill(CGRectMake(0.0, 0.0, size, size))
            // Center crop: the image overhangs the square equally on the long side.
            image.drawInRect(
                CGRectMake(
                    -(width - side) / 2 * scale,
                    -(height - side) / 2 * scale,
                    width * scale,
                    height * scale
                )
            )
        }
        write(rendered, target)
    }.getOrDefault(false)

    override fun encode(pixels: IntArray, width: Int, height: Int, target: Path): Boolean =
        runCatching {
            if (width <= 0 || height <= 0 || pixels.size < width * height) return false
            val colorSpace = CGColorSpaceCreateDeviceRGB()
            try {
                // ARGB ints laid out little-endian are BGRA bytes: 32-bit little-endian, alpha first.
                pixels.usePinned { pinned ->
                    val context = CGBitmapContextCreate(
                        data = pinned.addressOf(0),
                        width = width.toULong(),
                        height = height.toULong(),
                        bitsPerComponent = 8u,
                        bytesPerRow = (width * 4).toULong(),
                        space = colorSpace,
                        bitmapInfo = CGImageAlphaInfo.kCGImageAlphaNoneSkipFirst.value or
                            kCGBitmapByteOrder32Little
                    ) ?: return false
                    try {
                        val cgImage = CGBitmapContextCreateImage(context) ?: return false
                        try {
                            write(UIImage.imageWithCGImage(cgImage), target)
                        } finally {
                            CGImageRelease(cgImage)
                        }
                    } finally {
                        CGContextRelease(context)
                    }
                }
            } finally {
                CGColorSpaceRelease(colorSpace)
            }
        }.getOrDefault(false)

    private fun write(image: UIImage, target: Path): Boolean {
        val bytes = UIImageJPEGRepresentation(image, ChannelPhotoPreparer.JPEG_QUALITY / 100.0)
            ?.toByteArray() ?: return false
        target.parent?.mkdirs()
        target.writeBytes(bytes)
        return true
    }
}
