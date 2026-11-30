package com.drdisagree.teledrive.core.files

import com.drdisagree.teledrive.core.io.*
import okio.BufferedSink
import okio.BufferedSource


interface PartialDownload {

    val token: String

    fun length(): Long

    fun truncate(size: Long)

    fun append(body: (BufferedSink) -> Unit)

    fun read(): BufferedSource

    fun finish(): String?

    fun discard()
}
