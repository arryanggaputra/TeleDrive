package com.drdisagree.teledrive.core.io

import kotlinx.cinterop.ExperimentalForeignApi
import okio.Path
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey

@OptIn(ExperimentalForeignApi::class)
actual fun freeSpaceBytes(path: Path): Long? {
    // The "important usage" figure counts purgeable space iOS frees on demand, as Files does.
    val url = NSURL.fileURLWithPath(path.toString())
    val important = runCatching {
        url.resourceValuesForKeys(listOf(NSURLVolumeAvailableCapacityForImportantUsageKey), null)
            ?.get(NSURLVolumeAvailableCapacityForImportantUsageKey) as? NSNumber
    }.getOrNull()
    if (important != null) return important.longLongValue
    val attributes = NSFileManager.defaultManager.attributesOfFileSystemForPath(path.toString(), null)
    return (attributes?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue
}
