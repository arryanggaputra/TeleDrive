package com.drdisagree.teledrive.core.proxy

import java.io.BufferedInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal actual suspend fun openProbeConnection(
    host: String,
    port: Int,
    connectTimeoutMs: Int,
    readTimeoutMs: Int
): ProbeConnection = withContext(Dispatchers.IO) {
    val socket = Socket()
    try {
        socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
        socket.soTimeout = readTimeoutMs
    } catch (e: Exception) {
        socket.close()
        throw e
    }
    SocketProbeConnection(socket)
}

private class SocketProbeConnection(private val socket: Socket) : ProbeConnection {

    private val input = BufferedInputStream(socket.getInputStream())
    private val output = socket.getOutputStream()

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        output.write(bytes)
        output.flush()
    }

    override suspend fun read(): Int = withContext(Dispatchers.IO) {
        try {
            input.read()
        } catch (_: SocketTimeoutException) {
            throw ProbeTimeoutException()
        }
    }

    override fun close() = socket.close()
}
