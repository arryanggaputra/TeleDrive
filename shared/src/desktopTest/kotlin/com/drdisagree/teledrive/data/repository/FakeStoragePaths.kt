package com.drdisagree.teledrive.data.repository

import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.testing.unused
import java.io.File
import okio.Path
import okio.Path.Companion.toOkioPath

internal class FakeStoragePaths : AppStoragePaths by unused() {
    private val root = File.createTempFile("teledrive-paths", "").also {
        it.delete()
        it.mkdirs()
    }
    override val cacheDir: Path = (File(root, "cache").also { it.mkdirs() }).toOkioPath()
    override val filesDir: Path = (File(root, "files").also { it.mkdirs() }).toOkioPath()
}
