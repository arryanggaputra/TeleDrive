package com.drdisagree.teledrive.core.files

import com.drdisagree.teledrive.core.io.*
import okio.BufferedSink


interface DownloadWriter {

    fun write(
        fileName: String,
        mimeType: String,
        folderPath: String? = null,
        body: (BufferedSink) -> Unit
    ): String?

    fun openPartial(
        fileName: String,
        mimeType: String,
        folderPath: String?,
        token: String?
    ): PartialDownload?

    fun freeBytes(folderPath: String?): Long?
}
