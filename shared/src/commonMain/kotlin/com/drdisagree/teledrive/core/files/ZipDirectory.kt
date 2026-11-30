package com.drdisagree.teledrive.core.files

import com.drdisagree.teledrive.core.io.fileSystem
import okio.Buffer
import okio.FileHandle
import okio.IOException
import okio.Path
import okio.use

/** One central-directory record: what an archive preview lists without extracting anything. */
data class ZipEntryInfo(
    val name: String,
    val uncompressedSize: Long,
    val compressedSize: Long,
    val isDirectory: Boolean
)

/** Reads a ZIP's central directory, ZIP64 included, so listing works on every platform. */
object ZipDirectory {

    private const val EOCD_SIGNATURE = 0x06054b50
    private const val ZIP64_LOCATOR_SIGNATURE = 0x07064b50
    private const val ZIP64_EOCD_SIGNATURE = 0x06064b50
    private const val CENTRAL_SIGNATURE = 0x02014b50
    private const val EOCD_SIZE = 22
    private const val MAX_COMMENT = 0xFFFF
    private const val ZIP64_EXTRA_ID = 0x0001
    private const val UNSET32 = 0xFFFFFFFFL
    private const val FLAG_UTF8 = 1 shl 11

    fun list(path: Path): List<ZipEntryInfo> = fileSystem.openReadOnly(path).use { handle ->
        val size = handle.size()
        if (size < EOCD_SIZE) throw IOException("Not a ZIP archive")
        val tailLength = minOf(size, (EOCD_SIZE + MAX_COMMENT).toLong()).toInt()
        val tailStart = size - tailLength
        val tail = handle.readBytes(tailStart, tailLength)
        val eocd = (tailLength - EOCD_SIZE downTo 0).firstOrNull { intLe(tail, it) == EOCD_SIGNATURE }
            ?: throw IOException("Not a ZIP archive")

        var entryCount = shortLe(tail, eocd + 10).toLong()
        var directorySize = intLe(tail, eocd + 12).toLong() and UNSET32
        var directoryOffset = intLe(tail, eocd + 16).toLong() and UNSET32

        val locator = eocd - 20
        if (locator >= 0 && intLe(tail, locator) == ZIP64_LOCATOR_SIGNATURE) {
            val recordOffset = longLe(tail, locator + 8)
            val record = Buffer().write(handle.readBytes(recordOffset, 56))
            if (record.readIntLe() != ZIP64_EOCD_SIGNATURE) throw IOException("Broken ZIP64 record")
            record.skip(8 + 2 + 2 + 4 + 4 + 8)
            entryCount = record.readLongLe()
            directorySize = record.readLongLe()
            directoryOffset = record.readLongLe()
        }
        if (directoryOffset + directorySize > size) throw IOException("Truncated ZIP archive")

        val directory = Buffer().write(handle.readBytes(directoryOffset, directorySize.toInt()))
        List(entryCount.toInt()) { readEntry(directory) }
    }

    private fun readEntry(directory: Buffer): ZipEntryInfo {
        if (directory.readIntLe() != CENTRAL_SIGNATURE) throw IOException("Broken central directory")
        directory.skip(4)
        val flags = directory.readShortLe().toInt() and 0xFFFF
        directory.skip(2 + 4 + 4)
        var compressed = directory.readIntLe().toLong() and UNSET32
        var uncompressed = directory.readIntLe().toLong() and UNSET32
        val nameLength = directory.readShortLe().toInt() and 0xFFFF
        val extraLength = directory.readShortLe().toInt() and 0xFFFF
        val commentLength = directory.readShortLe().toInt() and 0xFFFF
        directory.skip(2 + 2 + 4 + 4)
        val nameBytes = directory.readByteArray(nameLength.toLong())
        val extra = Buffer().write(directory.readByteArray(extraLength.toLong()))
        directory.skip(commentLength.toLong())

        while (extra.size >= 4) {
            val id = extra.readShortLe().toInt() and 0xFFFF
            val length = (extra.readShortLe().toInt() and 0xFFFF).toLong()
            if (id != ZIP64_EXTRA_ID) {
                extra.skip(minOf(length, extra.size))
                continue
            }
            val field = Buffer().write(extra.readByteArray(minOf(length, extra.size)))
            if (uncompressed == UNSET32 && field.size >= 8) uncompressed = field.readLongLe()
            if (compressed == UNSET32 && field.size >= 8) compressed = field.readLongLe()
            break
        }

        val name = if (flags and FLAG_UTF8 != 0) nameBytes.decodeToString() else cp437(nameBytes)
        return ZipEntryInfo(
            name = name,
            uncompressedSize = uncompressed,
            compressedSize = compressed,
            isDirectory = name.endsWith('/')
        )
    }

    /** Names without the UTF-8 flag are CP437; ASCII covers nearly all of them, UTF-8 the rest. */
    private fun cp437(bytes: ByteArray): String = bytes.decodeToString()

    private fun FileHandle.readBytes(offset: Long, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var done = 0
        while (done < length) {
            val count = read(offset + done, bytes, done, length - done)
            if (count == -1) throw IOException("Truncated ZIP archive")
            done += count
        }
        return bytes
    }

    private fun shortLe(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun intLe(bytes: ByteArray, at: Int): Int =
        shortLe(bytes, at) or (shortLe(bytes, at + 2) shl 16)

    private fun longLe(bytes: ByteArray, at: Int): Long =
        (intLe(bytes, at).toLong() and UNSET32) or (intLe(bytes, at + 4).toLong() shl 32)
}
