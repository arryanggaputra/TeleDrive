package com.drdisagree.teledrive.core.media

import okio.Path

/** iOS cannot render Android packages; the archive's own images are used instead. */
internal actual fun platformApkIconBytes(file: Path): ByteArray? = null
