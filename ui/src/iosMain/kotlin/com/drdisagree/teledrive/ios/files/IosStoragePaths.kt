package com.drdisagree.teledrive.ios.files

import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.io.pathOf
import okio.Path
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask

/**
 * App data sits in Application Support, which the Files app never shows; downloads go to Documents,
 * which it does.
 */
class IosStoragePaths : AppStoragePaths {

    private val root: Path = (directory(NSApplicationSupportDirectory) / "TeleDrive").also { root ->
        root.mkdirs()
        // TDLib's database and caches can be large and are rebuilt from Telegram.
        excludeFromBackup(root)
    }

    override val filesDir: Path
        get() = (root / "files").also { it.mkdirs() }

    override val cacheDir: Path
        get() = (directory(NSCachesDirectory) / "TeleDrive").also { it.mkdirs() }

    override val externalCacheDir: Path? = null

    /**
     * Without this, a backed-up file's folder is resolved from its full absolute path (there is no
     * other root to make it relative to), which embeds the container's UUID. Reinstalling moves the
     * container, so every reinstall created a fresh, differently-named folder chain for the same
     * camera folder instead of reusing it.
     */
    override val externalStorageRoot: Path = root / "photo-library"

    companion object {
        fun directory(kind: NSSearchPathDirectory): Path {
            val path = NSSearchPathForDirectoriesInDomains(kind, NSUserDomainMask, true)
                .firstOrNull() as? String ?: error("No directory for $kind")
            return pathOf(path)
        }

        val documents: Path get() = directory(NSDocumentDirectory)

        private fun excludeFromBackup(path: Path) {
            runCatching {
                NSURL.fileURLWithPath(path.toString())
                    .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
            }
        }

        @Suppress("unused")
        private val fileManager get() = NSFileManager.defaultManager
    }
}
