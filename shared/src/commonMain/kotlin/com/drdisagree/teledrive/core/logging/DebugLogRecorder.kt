package com.drdisagree.teledrive.core.logging

import com.drdisagree.teledrive.core.common.LogSink
import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.io.*
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import okio.Path
import okio.use
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

class DebugLogRecorder(private val storagePaths: AppStoragePaths) : LogSink {

    private val lock = SynchronizedObject()
    private val directory get() = (storagePaths.filesDir / LOG_DIR)
    private val current get() = (directory / CURRENT_FILE)
    private val previous get() = (directory / PREVIOUS_FILE)

    override fun write(level: Char, tag: String, message: String, throwable: Throwable?) {
        synchronized(lock) {
            runCatching {
                val line = buildString {
                    append(timestamp()).append(' ')
                    append(level).append('/').append(tag).append(": ").append(message).append('\n')
                    throwable?.let { append(it.stackTraceToString()).append('\n') }
                }
                directory.mkdirs()
                if (current.length() > MAX_FILE_BYTES) {
                    previous.delete()
                    current.renameTo(previous)
                }
                current.appendText(line)
            }
        }
    }

    fun export(): Path? = synchronized(lock) {
        val sources = listOf(previous, current).filter { it.isFile && it.length() > 0 }
        if (sources.isEmpty()) return null
        val target = (storagePaths.cacheDir / EXPORT_FILE)
        target.sink().use { output ->
            sources.forEach { source -> source.source().use { it.copyTo(output) } }
        }
        target
    }

    fun clear() = synchronized(lock) {
        directory.deleteRecursively()
        (storagePaths.cacheDir / EXPORT_FILE).delete()
    }

    /** yyyy-MM-dd HH:mm:ss.SSS in the device's zone. */
    @OptIn(ExperimentalTime::class)
    private fun timestamp(): String {
        val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        fun Int.pad(width: Int = 2) = toString().padStart(width, '0')
        return "${now.year.pad(4)}-${now.month.ordinal.plus(1).pad()}-${now.day.pad()} " +
            "${now.hour.pad()}:${now.minute.pad()}:${now.second.pad()}." +
            (now.nanosecond / 1_000_000).pad(3)
    }

    private companion object {
        const val LOG_DIR = "logs"
        const val CURRENT_FILE = "teledrive.log"
        const val PREVIOUS_FILE = "teledrive.1.log"
        const val EXPORT_FILE = "teledrive-log.txt"
        const val MAX_FILE_BYTES = 1024L * 1024
    }
}
