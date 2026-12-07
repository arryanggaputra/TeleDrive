package com.drdisagree.teledrive.core.media

import okio.Path

interface ChannelPhotoPreparer {

    fun prepare(source: Path, target: Path): Boolean

    fun encode(pixels: IntArray, width: Int, height: Int, target: Path): Boolean

    companion object {
        const val SIZE = 640
        const val JPEG_QUALITY = 90
    }
}
