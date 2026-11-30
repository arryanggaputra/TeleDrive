package com.drdisagree.teledrive.core.files

import com.drdisagree.teledrive.core.io.*
import okio.BufferedSink
import okio.BufferedSource
import okio.Path
import okio.use

class FilePartialDownload private constructor(private val file: Path) : PartialDownload {

    override val token: String get() = file.absolutePath

    override fun length(): Long = if (file.exists()) file.length() else 0L

    override fun truncate(size: Long) {
        file.resize(size)
    }

    override fun append(body: (BufferedSink) -> Unit) {
        file.sink(append = true).use(body)
    }

    override fun read(): BufferedSource = file.source()

    override fun finish(): String? {
        val directory = file.parentFile ?: return null
        val name = FileNameUtils.uniqueName(file.name.removeSuffix(SUFFIX)) { candidate ->
            (directory / candidate).exists()
        }
        val destination = (directory / name)
        return if (file.renameTo(destination)) destination.absolutePath else null
    }

    override fun discard() {
        file.delete()
    }

    companion object {
        private const val SUFFIX = ".part"

        fun open(directory: Path, fileName: String, token: String?): FilePartialDownload? {
            token?.let(::pathOf)?.takeIf { it.isFile && it.name.endsWith(SUFFIX) }?.let {
                return FilePartialDownload(it)
            }
            if (!directory.exists() && !directory.mkdirs()) return null
            val name = FileNameUtils.uniqueName(FileNameUtils.sanitize(fileName)) { candidate ->
                (directory / candidate).exists() || (directory / (candidate + SUFFIX)).exists()
            }
            val file = directory / (name + SUFFIX)
            if (!file.exists() && !file.createNewFile()) return null
            return FilePartialDownload(file)
        }
    }
}
