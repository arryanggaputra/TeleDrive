package com.drdisagree.teledrive.core.files

import com.drdisagree.teledrive.core.io.*
import okio.Path


interface AppStoragePaths {

    val filesDir: Path

    val cacheDir: Path

    val externalCacheDir: Path?

    val externalStorageRoot: Path?
}
