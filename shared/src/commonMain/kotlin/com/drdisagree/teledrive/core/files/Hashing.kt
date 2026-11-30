package com.drdisagree.teledrive.core.files

import com.drdisagree.teledrive.core.io.source
import okio.BufferedSource
import okio.HashingSink
import okio.Path
import okio.blackholeSink
import okio.use

object Hashing {

    fun sha256(file: Path): String? = runCatching { sha256(file.source()) }.getOrNull()

    fun sha256(stream: BufferedSource): String? = runCatching {
        val digest = HashingSink.sha256(blackholeSink())
        stream.use { input -> input.readAll(digest) }
        digest.hash.hex()
    }.getOrNull()
}
