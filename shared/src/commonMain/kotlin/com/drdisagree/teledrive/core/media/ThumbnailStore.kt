package com.drdisagree.teledrive.core.media

import com.drdisagree.teledrive.core.io.*
import okio.Path


interface ThumbnailStore {

    suspend fun thumbnailBytes(fileId: String): ByteArray?

    suspend fun uploadThumbnailFile(fileId: String): Path?

    suspend fun storeFromDecrypted(fileId: String, plain: Path)

    suspend fun storeFromStream(fileId: String, parts: List<MediaPart>, encrypted: Boolean)
}
