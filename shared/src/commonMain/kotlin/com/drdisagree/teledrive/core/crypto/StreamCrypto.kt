package com.drdisagree.teledrive.core.crypto

import com.drdisagree.teledrive.core.io.readUpTo
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.EOFException

/**
 * Layout: MAGIC(4) VERSION(1) SALT(8), then length(4, top bit marks the last) and sealed bytes per
 * chunk; index and last flag are bound as AAD, so chunks cannot be dropped or reordered.
 */
class StreamCrypto {

    fun encryptStream(key: ByteArray, input: BufferedSource, output: BufferedSink) {
        val salt = CryptoPrimitives.randomBytes(SALT_LENGTH)
        output.write(MAGIC)
        output.writeByte(VERSION)
        output.write(salt)

        var current = ByteArray(CHUNK_SIZE)
        var next = ByteArray(CHUNK_SIZE)
        var currentSize = readFully(input, current)
        var chunkIndex = 0
        while (true) {
            val nextSize = if (currentSize < CHUNK_SIZE) 0 else readFully(input, next)
            val isFinal = nextSize <= 0
            writeChunk(key, salt, chunkIndex, current, currentSize, isFinal, output)
            if (isFinal) break
            val swap = current
            current = next
            next = swap
            currentSize = nextSize
            chunkIndex++
        }
        output.flush()
    }

    private fun writeChunk(
        key: ByteArray,
        salt: ByteArray,
        chunkIndex: Int,
        chunk: ByteArray,
        size: Int,
        isFinal: Boolean,
        output: BufferedSink
    ) {
        val sealed = CryptoPrimitives.aesGcmSeal(
            key = key,
            nonce = nonceFor(salt, chunkIndex),
            aad = aadFor(chunkIndex, isFinal),
            plaintext = chunk,
            offset = 0,
            length = size.coerceAtLeast(0)
        )
        val header = if (isFinal) sealed.size or FINAL_FLAG else sealed.size
        output.writeInt(header)
        output.write(sealed)
    }

    fun decryptStream(key: ByteArray, input: BufferedSource, output: BufferedSink) {
        val header = ByteArray(MAGIC.size + 1 + SALT_LENGTH)
        if (readFully(input, header) != header.size) throw EOFException("Truncated header")
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) throw IllegalArgumentException("Not an encrypted file")
        }
        if (header[MAGIC.size] != VERSION.toByte()) {
            throw IllegalArgumentException("Unsupported encryption version")
        }
        val salt = header.copyOfRange(MAGIC.size + 1, header.size)

        val lengthBytes = ByteArray(4)
        var chunkIndex = 0
        var sawFinalChunk = false
        while (!sawFinalChunk) {
            val lengthRead = readFully(input, lengthBytes)
            if (lengthRead == 0) throw EOFException("Encrypted stream is truncated")
            if (lengthRead != 4) throw EOFException("Truncated chunk length")
            val marker = intAt(lengthBytes, 0)
            val isFinal = marker and FINAL_FLAG != 0
            val sealedLength = marker and FINAL_FLAG.inv()
            if (sealedLength < TAG_BYTES || sealedLength > CHUNK_SIZE + TAG_BYTES) {
                throw IllegalArgumentException("Invalid chunk length")
            }
            val sealed = ByteArray(sealedLength)
            if (readFully(input, sealed) != sealedLength) throw EOFException("Truncated chunk")

            output.write(
                CryptoPrimitives.aesGcmOpen(
                    key = key,
                    nonce = nonceFor(salt, chunkIndex),
                    aad = aadFor(chunkIndex, isFinal),
                    sealed = sealed
                )
            )
            sawFinalChunk = isFinal
            chunkIndex++
        }
        if (!input.exhausted()) throw IllegalArgumentException("Data after the final chunk")
        output.flush()
    }

    /**
     * Fixed-size frames let a seek locate the sealed bytes for any plaintext offset by arithmetic.
     */
    fun headerSize(): Int = MAGIC.size + 1 + SALT_LENGTH

    fun frameIndexOf(plainOffset: Long): Int = (plainOffset / CHUNK_SIZE).toInt()

    fun frameStart(frameIndex: Int): Long =
        headerSize() + frameIndex.toLong() * (LENGTH_BYTES + CHUNK_SIZE + TAG_BYTES)

    fun frameStoredSize(plainLength: Int): Int = LENGTH_BYTES + plainLength + TAG_BYTES

    fun storedSize(plainSize: Long): Long {
        if (plainSize <= 0) return headerSize().toLong() + frameStoredSize(0)
        val whole = plainSize / CHUNK_SIZE
        val remainder = (plainSize % CHUNK_SIZE).toInt()
        var total = headerSize().toLong() + whole * frameStoredSize(CHUNK_SIZE)
        if (remainder > 0) total += frameStoredSize(remainder)
        return total
    }

    fun saltOf(header: ByteArray): ByteArray {
        require(header.size >= headerSize()) { "Header too short" }
        for (i in MAGIC.indices) {
            if (header[i] != MAGIC[i]) throw IllegalArgumentException("Not an encrypted file")
        }
        if (header[MAGIC.size] != VERSION.toByte()) {
            throw IllegalArgumentException("Unsupported encryption version")
        }
        return header.copyOfRange(MAGIC.size + 1, headerSize())
    }

    fun decryptFrame(
        key: ByteArray,
        salt: ByteArray,
        frameIndex: Int,
        frame: ByteArray
    ): ByteArray {
        require(frame.size > LENGTH_BYTES) { "Frame too short" }
        val marker = intAt(frame, 0)
        val isFinal = marker and FINAL_FLAG != 0
        val sealedLength = marker and FINAL_FLAG.inv()
        if (sealedLength < TAG_BYTES || sealedLength > CHUNK_SIZE + TAG_BYTES) {
            throw IllegalArgumentException("Invalid frame length")
        }
        if (frame.size < LENGTH_BYTES + sealedLength) throw EOFException("Truncated frame")

        return CryptoPrimitives.aesGcmOpen(
            key = key,
            nonce = nonceFor(salt, frameIndex),
            aad = aadFor(frameIndex, isFinal),
            sealed = frame,
            offset = LENGTH_BYTES,
            length = sealedLength
        )
    }

    fun encryptBytes(key: ByteArray, plaintext: ByteArray): ByteArray {
        val nonce = CryptoPrimitives.randomBytes(NONCE_LENGTH)
        return nonce + CryptoPrimitives.aesGcmSeal(key, nonce, aad = null, plaintext = plaintext)
    }

    fun decryptBytes(key: ByteArray, blob: ByteArray): ByteArray {
        require(blob.size > NONCE_LENGTH + TAG_BYTES) { "Blob too short" }
        return CryptoPrimitives.aesGcmOpen(
            key = key,
            nonce = blob.copyOfRange(0, NONCE_LENGTH),
            aad = null,
            sealed = blob,
            offset = NONCE_LENGTH,
            length = blob.size - NONCE_LENGTH
        )
    }

    private fun nonceFor(salt: ByteArray, chunkIndex: Int): ByteArray =
        Buffer().write(salt).writeInt(chunkIndex).readByteArray()

    private fun aadFor(chunkIndex: Int, isFinal: Boolean): ByteArray = Buffer()
        .writeInt(VERSION)
        .writeInt(chunkIndex)
        .writeByte(if (isFinal) 1 else 0)
        .readByteArray()

    private fun readFully(input: BufferedSource, buffer: ByteArray): Int = input.readUpTo(buffer)

    private fun intAt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF shl 24) or
            (bytes[offset + 1].toInt() and 0xFF shl 16) or
            (bytes[offset + 2].toInt() and 0xFF shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    companion object {
        private val MAGIC = byteArrayOf(0x54, 0x44, 0x45, 0x31) // "TDE1"
        private const val VERSION = 1
        private const val FINAL_FLAG = 1 shl 31
        const val CHUNK_SIZE = 1024 * 1024
        private const val LENGTH_BYTES = 4
        private const val SALT_LENGTH = 8
        private const val NONCE_LENGTH = 12
        private const val TAG_BYTES = 16
    }
}
