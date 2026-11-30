package com.drdisagree.teledrive.ios.media

import com.drdisagree.teledrive.core.media.ThumbnailMemoryCache

class NoopThumbnailMemoryCache : ThumbnailMemoryCache {
    override fun remove(fileId: String) {
    }

    override fun clear() {
    }
}
