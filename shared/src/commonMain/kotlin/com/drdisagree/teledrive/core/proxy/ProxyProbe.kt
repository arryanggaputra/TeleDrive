package com.drdisagree.teledrive.core.proxy

import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.core.telegram.TelegramProxy
import com.drdisagree.teledrive.core.telegram.TelegramProxyType
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlinx.coroutines.withContext
import okio.Buffer

/** Runs without TDLib, which refuses every request until it has API credentials. */
class ProxyProbe(
    private val dispatchers: DispatcherProvider
) {

    suspend fun probe(proxy: TelegramProxy): ProxyProbeResult = withContext(dispatchers.io) {
        runCatching {
            openProbeConnection(proxy.host, proxy.port, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS).use { socket ->
                when (proxy.type) {
                    TelegramProxyType.SOCKS5 -> socks5(socket, proxy)
                    TelegramProxyType.HTTP -> http(socket, proxy)
                    TelegramProxyType.MTPROTO -> mtproto(socket)
                }
            }
        }.getOrDefault(ProxyProbeResult.UNREACHABLE)
    }

    private suspend fun socks5(socket: ProbeConnection, proxy: TelegramProxy): ProxyProbeResult {
        val output = socket
        val input = socket
        val username = proxy.username.orEmpty()
        val password = proxy.password.orEmpty()
        val offersLogin = username.isNotEmpty() || password.isNotEmpty()

        output.writeAll(
            if (offersLogin) {
                byteArrayOf(SOCKS_VERSION, 2, AUTH_NONE, AUTH_LOGIN)
            } else {
                byteArrayOf(SOCKS_VERSION, 1, AUTH_NONE)
            }
        )
        val greeting = input.readExactly(2) ?: return ProxyProbeResult.REACHABLE
        if (greeting[0] != SOCKS_VERSION) return ProxyProbeResult.REACHABLE

        when (greeting[1]) {
            AUTH_NONE -> Unit
            AUTH_LOGIN -> {
                if (!offersLogin) return ProxyProbeResult.REACHABLE
                val login = Buffer()
                login.writeByte(1)
                username.encodeToByteArray().let {
                    login.writeByte(it.size)
                    login.write(it)
                }
                password.encodeToByteArray().let {
                    login.writeByte(it.size)
                    login.write(it)
                }
                output.writeAll(login.readByteArray())
                val accepted = input.readExactly(2) ?: return ProxyProbeResult.REACHABLE
                if (accepted[1] != STATUS_OK) return ProxyProbeResult.REACHABLE
            }

            else -> return ProxyProbeResult.REACHABLE
        }

        val request = Buffer()
        request.write(byteArrayOf(SOCKS_VERSION, CMD_CONNECT, 0, ADDRESS_IPV4))
        request.write(ipv4Bytes(DC_HOST))
        request.writeByte((DC_PORT shr 8) and 0xFF)
        request.writeByte(DC_PORT and 0xFF)
        output.writeAll(request.readByteArray())

        val reply = input.readExactly(4) ?: return ProxyProbeResult.REACHABLE
        return if (reply[1] == STATUS_OK) {
            ProxyProbeResult.ANSWERED
        } else {
            ProxyProbeResult.REACHABLE
        }
    }

    private suspend fun http(socket: ProbeConnection, proxy: TelegramProxy): ProxyProbeResult {
        val target = "$DC_HOST:$DC_PORT"
        val request = StringBuilder()
            .append("CONNECT ").append(target).append(" HTTP/1.1\r\n")
            .append("Host: ").append(target).append("\r\n")
        val username = proxy.username.orEmpty()
        val password = proxy.password.orEmpty()
        if (username.isNotEmpty() || password.isNotEmpty()) {
            val credentials = Base64.encode("$username:$password".encodeToByteArray())
            request.append("Proxy-Authorization: Basic ").append(credentials).append("\r\n")
        }
        request.append("\r\n")
        socket.writeAll(request.toString().encodeToByteArray())

        val status = socket.readLine() ?: return ProxyProbeResult.REACHABLE
        return if (status.contains(" $HTTP_OK ") || status.endsWith(" $HTTP_OK")) {
            ProxyProbeResult.ANSWERED
        } else {
            ProxyProbeResult.REACHABLE
        }
    }

    /**
     * The real handshake is keyed with the secret, so this only shows something holds the
     * connection; silence is success.
     */
    private suspend fun mtproto(socket: ProbeConnection): ProxyProbeResult {
        socket.writeAll(Random.nextBytes(MTPROTO_FRAME))
        return try {
            if (socket.read() == -1) {
                ProxyProbeResult.UNREACHABLE
            } else {
                ProxyProbeResult.REACHABLE
            }
        } catch (_: ProbeTimeoutException) {
            ProxyProbeResult.REACHABLE
        }
    }

    private suspend fun ProbeConnection.writeAll(bytes: ByteArray) = write(bytes)

    private suspend fun ProbeConnection.readExactly(count: Int): ByteArray? {
        val buffer = ByteArray(count)
        for (index in 0 until count) {
            val byte = read()
            if (byte == -1) return null
            buffer[index] = byte.toByte()
        }
        return buffer
    }

    private suspend fun ProbeConnection.readLine(): String? {
        val line = StringBuilder()
        while (line.length < MAX_STATUS_LINE) {
            val byte = read()
            // ISO-8859-1: every byte maps to the char of the same value.
            if (byte == -1) return line.takeIf { it.isNotEmpty() }?.toString()
            if (byte == '\n'.code) break
            if (byte != '\r'.code) line.append(byte.toChar())
        }
        return line.toString()
    }

    private fun ipv4Bytes(address: String): ByteArray =
        address.split('.').map { it.toInt().toByte() }.toByteArray()

    private companion object {
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 8_000
        const val DC_HOST = "149.154.167.51"
        const val DC_PORT = 443
        const val SOCKS_VERSION: Byte = 5
        const val AUTH_NONE: Byte = 0
        const val AUTH_LOGIN: Byte = 2
        const val CMD_CONNECT: Byte = 1
        const val ADDRESS_IPV4: Byte = 1
        const val STATUS_OK: Byte = 0
        const val HTTP_OK = 200
        const val MTPROTO_FRAME = 64
        const val MAX_STATUS_LINE = 256
    }
}
