package com.drdisagree.teledrive.core.files

import android.content.Context
import android.os.Environment
import okio.Path
import okio.Path.Companion.toOkioPath

class AndroidStoragePaths(
    private val context: Context
) : AppStoragePaths {

    override val filesDir: Path
        get() = context.filesDir.toOkioPath()

    override val cacheDir: Path
        get() = context.cacheDir.toOkioPath()

    override val externalCacheDir: Path?
        get() = context.externalCacheDir?.toOkioPath()

    override val externalStorageRoot: Path?
        get() = Environment.getExternalStorageDirectory()?.toOkioPath()
}
