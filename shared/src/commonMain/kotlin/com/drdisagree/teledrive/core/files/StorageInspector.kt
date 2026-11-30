package com.drdisagree.teledrive.core.files

import com.drdisagree.teledrive.core.io.*
import okio.Path


class StorageInspector(
    private val storagePaths: AppStoragePaths
) {

    fun availableBytes(directory: Path = storagePaths.filesDir): Long = runCatching {
        freeSpaceBytes(directory) ?: 0L
    }.getOrDefault(0L)

    fun cacheSizeBytes(): Long = directorySize(storagePaths.cacheDir) +
            (storagePaths.externalCacheDir?.let(::directorySize) ?: 0L)

    fun directorySize(directory: Path): Long {
        if (!directory.exists()) return 0L
        return directory.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }
}
