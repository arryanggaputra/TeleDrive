package com.drdisagree.teledrive.ios.media

import com.drdisagree.teledrive.core.files.MimeTypes
import com.drdisagree.teledrive.core.media.CaptureTime
import com.drdisagree.teledrive.core.media.MediaInfo
import com.drdisagree.teledrive.core.media.MediaMetadataExtractor
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import okio.Path
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.creationDate
import platform.AVFoundation.dateValue
import platform.AVFoundation.tracksWithMediaType
import platform.AVFoundation.naturalSize
import platform.AVFoundation.preferredTransform
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFURLRef
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.timeIntervalSince1970
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateWithURL
import kotlin.math.abs

@OptIn(ExperimentalForeignApi::class)
class IosMediaMetadataExtractor : MediaMetadataExtractor {

    override fun extract(file: Path, mimeType: String): MediaInfo = when {
        MimeTypes.isImage(mimeType) -> runCatching { image(file.toString()) }
            .getOrDefault(MediaInfo(null, null, null))

        MimeTypes.isVideo(mimeType) -> runCatching { video(file.toString()) }
            .getOrDefault(MediaInfo(null, null, null))

        else -> MediaInfo(null, null, null)
    }

    private fun image(path: String): MediaInfo {
        val url = CFBridgingRetain(NSURL.fileURLWithPath(path))
        val source = CGImageSourceCreateWithURL(url as CFURLRef?, null)
        CFRelease(url)
        if (source == null) return MediaInfo(null, null, null)
        val raw: CFDictionaryRef? = CGImageSourceCopyPropertiesAtIndex(source, 0u, null)
        CFRelease(source)
        val properties = CFBridgingRelease(raw) as? Map<*, *> ?: return MediaInfo(null, null, null)
        var width = properties["PixelWidth"].asInt()
        var height = properties["PixelHeight"].asInt()
        if (properties["Orientation"].asInt() in 5..8) {
            width = height.also { height = width }
        }
        val exif = properties["{Exif}"] as? Map<*, *>
        val capturedAt = CaptureTime.plausible(
            CaptureTime.fromExif(
                exif?.get("DateTimeOriginal") as? String,
                exif?.get("OffsetTimeOriginal") as? String
            )
        )
        return MediaInfo(width, height, null, capturedAt)
    }

    private fun video(path: String): MediaInfo {
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
        val seconds = CMTimeGetSeconds(asset.duration)
        val durationMs = if (seconds.isFinite() && seconds > 0) (seconds * 1000).toLong() else null
        val track = asset.tracksWithMediaType(AVMediaTypeVideo).firstOrNull()
                as? platform.AVFoundation.AVAssetTrack
        var frameWidth: Int? = null
        var frameHeight: Int? = null
        if (track != null) {
            val (w, h) = track.naturalSize.useContents { width to height }
            // A quarter turn in the transform means the stored frame is sideways.
            val rotated = track.preferredTransform.useContents { abs(b) == 1.0 && abs(c) == 1.0 }
            frameWidth = (if (rotated) h else w).toInt().takeIf { it > 0 }
            frameHeight = (if (rotated) w else h).toInt().takeIf { it > 0 }
        }
        val created = asset.creationDate?.dateValue?.timeIntervalSince1970
            ?.let { (it * 1000).toLong() }
        return MediaInfo(frameWidth, frameHeight, durationMs, CaptureTime.plausible(created))
    }

    private fun Any?.asInt(): Int? = when (this) {
        is NSNumber -> intValue
        is Number -> toInt()
        else -> null
    }
}
