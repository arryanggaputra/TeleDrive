package com.drdisagree.teledrive.core.crypto

import com.drdisagree.teledrive.core.io.delete
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.fileSystem
import com.drdisagree.teledrive.core.io.isFile
import com.drdisagree.teledrive.core.io.length
import okio.Path
import okio.use

/** Best effort: wear leveling on flash storage can keep the old bytes physically. */
class SecureFileDeleter {

    fun delete(file: Path): Boolean {
        if (!file.exists()) return true
        runCatching {
            if (file.isFile) {
                fileSystem.openReadWrite(file).use { handle ->
                    val size = file.length()
                    var position = 0L
                    while (position < size) {
                        val toWrite = minOf(size - position, OVERWRITE_BUFFER.toLong()).toInt()
                        handle.write(position, CryptoPrimitives.randomBytes(toWrite), 0, toWrite)
                        position += toWrite
                    }
                    // Syncs to the device, as FileDescriptor.sync() did.
                    handle.flush()
                }
            }
        }
        return file.delete()
    }

    companion object {
        private const val OVERWRITE_BUFFER = 64 * 1024
    }
}
