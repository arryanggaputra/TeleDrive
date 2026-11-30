package com.drdisagree.teledrive.core.files

import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.HashingSink
import okio.Source
import okio.blackholeSink
import okio.buffer

/**
 * Hashes bytes already being streamed elsewhere, so the file is not read twice; feed chunks in file
 * order.
 */
class HashAccumulator {
    private val digest = HashingSink.sha256(blackholeSink())
    private var abandoned = false

    fun wrap(input: BufferedSource): BufferedSource = Tee(input).buffer()

    fun abandon() {
        abandoned = true
    }

    fun result(): String? = if (abandoned) null else digest.hash.hex()

    private inner class Tee(delegate: Source) : ForwardingSource(delegate) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val count = super.read(sink, byteCount)
            if (count > 0) {
                val copy = Buffer()
                sink.copyTo(copy, sink.size - count, count)
                digest.write(copy, count)
            }
            return count
        }
    }
}
