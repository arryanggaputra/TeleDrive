package com.drdisagree.teledrive.ios.files

import com.drdisagree.teledrive.core.files.DownloadWriter
import com.drdisagree.teledrive.core.files.FileNameUtils
import com.drdisagree.teledrive.core.files.FilePartialDownload
import com.drdisagree.teledrive.core.files.PartialDownload
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.freeSpaceBytes
import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.io.sink
import com.drdisagree.teledrive.ios.photos.PhotoLibrarySaver
import okio.BufferedSink
import okio.Path
import okio.buffer
import okio.use

/**
 * Downloads land in Documents/TeleDrive, which the Files app lists under On My iPhone. Photos and
 * videos are also added to the photo library.
 */
class IosDownloadWriter : DownloadWriter {

    override fun write(
        fileName: String,
        mimeType: String,
        folderPath: String?,
        body: (BufferedSink) -> Unit
    ): String? = runCatching {
        val target = directoryFor(folderPath)
        target.mkdirs()
        val unique = FileNameUtils.uniqueName(FileNameUtils.sanitize(fileName)) { candidate ->
            (target / candidate).exists()
        }
        val destination = target / unique
        destination.sink().buffer().use(body)
        destination.toString().also { PhotoLibrarySaver.saveIfMedia(it, fileName, mimeType) }
    }.getOrNull()

    override fun openPartial(
        fileName: String,
        mimeType: String,
        folderPath: String?,
        token: String?
    ): PartialDownload? = runCatching {
        val partial = FilePartialDownload.open(directoryFor(folderPath), fileName, token)
            ?: return@runCatching null
        object : PartialDownload by partial {
            override fun finish(): String? = partial.finish()
                ?.also { PhotoLibrarySaver.saveIfMedia(it, fileName, mimeType) }
        }
    }.getOrNull()

    override fun freeBytes(folderPath: String?): Long? = runCatching {
        val target = directoryFor(folderPath)
        target.mkdirs()
        freeSpaceBytes(target)?.takeIf { it > 0 }
    }.getOrNull()

    private fun directoryFor(folderPath: String?): Path {
        val root = IosStoragePaths.documents / ROOT_DIR
        return folderPath
            ?.split('/')
            ?.filter { it.isNotBlank() }
            ?.fold(root) { parent, segment -> parent / FileNameUtils.sanitize(segment) }
            ?: root
    }

    private companion object {
        const val ROOT_DIR = "TeleDrive"
    }
}
