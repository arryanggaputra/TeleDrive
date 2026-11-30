package com.drdisagree.teledrive.core.media

import com.drdisagree.teledrive.core.io.*
import com.drdisagree.teledrive.core.telegram.TelegramFileInfo
import okio.Path

internal val TelegramFileInfo.hasLocalCopy: Boolean
    get() = isDownloadingCompleted && localPath?.let { pathOf(it).isFile } == true
