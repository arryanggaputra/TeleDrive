package com.drdisagree.teledrive.core.media

import org.koin.core.module.Module

/**
 * Serves a drive file over a URL another app can play from. Platforms that can't hand a
 * local stream to another app (iOS suspends the server once the player app takes over)
 * return null from [serve].
 */
interface ExternalStreamServer {

    fun serve(fileName: String, mimeType: String, source: MediaByteSource): String?
}

internal expect val externalStreamServerModule: Module
