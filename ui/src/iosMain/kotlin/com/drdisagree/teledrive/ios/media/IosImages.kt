package com.drdisagree.teledrive.ios.media

import com.drdisagree.teledrive.ios.crypto.toByteArray
import com.drdisagree.teledrive.ios.crypto.toNSData
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVURLAsset
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSURL
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIRectFill

/** UIKit decoding honors EXIF orientation, so thumbnails come out upright. */
@OptIn(ExperimentalForeignApi::class)
internal object IosImages {

    fun thumbnailJpeg(path: String, maxDimension: Int): ByteArray? =
        UIImage.imageWithContentsOfFile(path)?.let { scaledJpeg(it, maxDimension) }

    fun thumbnailJpeg(bytes: ByteArray, maxDimension: Int): ByteArray? =
        UIImage.imageWithData(bytes.toNSData())?.let { scaledJpeg(it, maxDimension) }

    /**
     * A frame from one second in, or the first frame for shorter clips, turned upright by the
     * track's transform.
     */
    fun videoThumbnailJpeg(path: String, maxDimension: Int): ByteArray? {
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
        val generator = AVAssetImageGenerator(asset = asset).apply {
            appliesPreferredTrackTransform = true
            maximumSize = CGSizeMake(maxDimension.toDouble(), maxDimension.toDouble())
        }
        for (seconds in VIDEO_FRAME_SECONDS) {
            val frame = generator.copyCGImageAtTime(
                CMTimeMakeWithSeconds(seconds, VIDEO_TIMESCALE),
                actualTime = null,
                error = null
            ) ?: continue
            try {
                return scaledJpeg(UIImage.imageWithCGImage(frame), maxDimension)
            } finally {
                CGImageRelease(frame)
            }
        }
        return null
    }

    fun pixelSize(path: String): Pair<Int, Int>? {
        val image = UIImage.imageWithContentsOfFile(path) ?: return null
        return image.size.useContents {
            (width * image.scale).toInt() to (height * image.scale).toInt()
        }
    }

    private fun scaledJpeg(image: UIImage, maxDimension: Int): ByteArray? {
        val (width, height) = image.size.useContents { width to height }
        if (width <= 0.0 || height <= 0.0) return null
        val scale = minOf(1.0, maxDimension / width, maxDimension / height)
        val targetW = (width * scale).toInt().coerceAtLeast(1).toDouble()
        val targetH = (height * scale).toInt().coerceAtLeast(1).toDouble()
        val format = UIGraphicsImageRendererFormat.preferredFormat().apply {
            this.scale = 1.0
            opaque = true
        }
        val renderer = UIGraphicsImageRenderer(size = CGSizeMake(targetW, targetH), format = format)
        val rendered = renderer.imageWithActions { _ ->
            // JPEG has no alpha; transparent pixels become white rather than black.
            UIColor.whiteColor.setFill()
            UIRectFill(CGRectMake(0.0, 0.0, targetW, targetH))
            image.drawInRect(CGRectMake(0.0, 0.0, targetW, targetH))
        }
        return UIImageJPEGRepresentation(rendered, JPEG_QUALITY)?.toByteArray()
    }

    private const val JPEG_QUALITY = 0.85
    private const val VIDEO_TIMESCALE = 600
    private val VIDEO_FRAME_SECONDS = doubleArrayOf(1.0, 0.0)
}
