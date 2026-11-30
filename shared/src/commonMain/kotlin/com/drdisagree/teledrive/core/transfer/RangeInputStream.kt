package com.drdisagree.teledrive.core.transfer

import okio.Buffer
import okio.Source
import okio.Timeout

/** Passes through at most [limit] bytes of [delegate], then reports the end. */
internal class RangeSource(
    private val delegate: Source,
    private val limit: Long
) : Source {

    private var read = 0L

    override fun read(sink: Buffer, byteCount: Long): Long {
        if (read >= limit) return -1
        val allowed = minOf(byteCount, limit - read)
        val count = delegate.read(sink, allowed)
        if (count > 0) read += count
        return count
    }

    override fun timeout(): Timeout = delegate.timeout()

    /** The delegate belongs to the caller. */
    override fun close() = Unit
}
