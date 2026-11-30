package com.drdisagree.teledrive.core.media

import com.drdisagree.teledrive.core.io.*
import okio.Path


interface MediaMetadataExtractor {

    fun extract(file: Path, mimeType: String): MediaInfo
}
