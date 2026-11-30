package com.drdisagree.teledrive.core.io

import okio.Path

actual fun freeSpaceBytes(path: Path): Long? = runCatching { path.toFile().usableSpace }.getOrNull()
