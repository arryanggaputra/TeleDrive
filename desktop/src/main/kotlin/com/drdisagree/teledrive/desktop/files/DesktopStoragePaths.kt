package com.drdisagree.teledrive.desktop.files

import com.drdisagree.teledrive.core.files.AppStoragePaths
import java.io.File
import okio.Path
import okio.Path.Companion.toOkioPath

class DesktopStoragePaths : AppStoragePaths {

    private val root: File = run {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val home = System.getProperty("user.home").orEmpty()
        val base = when {
            os.contains("win") -> System.getenv("APPDATA")?.let(::File)
                ?: File(home, "AppData/Roaming")

            os.contains("mac") -> File(home, "Library/Application Support")
            else -> System.getenv("XDG_DATA_HOME")?.let(::File)
                ?: File(home, ".local/share")
        }
        File(base, "TeleDrive").apply { mkdirs() }
    }

    override val filesDir: Path
        get() = File(root, "files").apply { mkdirs() }.toOkioPath()

    override val cacheDir: Path
        get() = File(root, "cache").apply { mkdirs() }.toOkioPath()

    override val externalCacheDir: Path? = null

    override val externalStorageRoot: Path? =
        System.getProperty("user.home")?.takeIf { it.isNotBlank() }?.let(::File)?.toOkioPath()
}
