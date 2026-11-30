package com.drdisagree.teledrive.core.proxy

/** A plain TCP connection with a read timeout, just enough for the proxy handshakes. */
internal interface ProbeConnection : AutoCloseable {

    suspend fun write(bytes: ByteArray)

    /** The next byte as 0..255, -1 at the end; throws [ProbeTimeoutException] when silent too long. */
    suspend fun read(): Int
}

internal class ProbeTimeoutException : Exception("Read timed out")

internal expect suspend fun openProbeConnection(
    host: String,
    port: Int,
    connectTimeoutMs: Int,
    readTimeoutMs: Int
): ProbeConnection
