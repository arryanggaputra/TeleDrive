package com.drdisagree.teledrive.core.proxy

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readByte
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

internal actual suspend fun openProbeConnection(
    host: String,
    port: Int,
    connectTimeoutMs: Int,
    readTimeoutMs: Int
): ProbeConnection {
    val selector = SelectorManager(Dispatchers.IO)
    val socket = try {
        withTimeout(connectTimeoutMs.toLong()) {
            aSocket(selector).tcp().connect(host, port)
        }
    } catch (e: Throwable) {
        selector.close()
        throw e
    }
    return KtorProbeConnection(selector, socket, readTimeoutMs.toLong())
}

private class KtorProbeConnection(
    private val selector: SelectorManager,
    private val socket: Socket,
    private val readTimeoutMs: Long
) : ProbeConnection {

    private val input: ByteReadChannel = socket.openReadChannel()
    private val output: ByteWriteChannel = socket.openWriteChannel(autoFlush = true)

    override suspend fun write(bytes: ByteArray) {
        output.writeFully(bytes)
        output.flush()
    }

    override suspend fun read(): Int = try {
        withTimeout(readTimeoutMs) {
            if (!input.awaitContent(1)) -1 else input.readByte().toInt() and 0xFF
        }
    } catch (_: TimeoutCancellationException) {
        throw ProbeTimeoutException()
    }

    override fun close() {
        socket.close()
        selector.close()
    }
}
