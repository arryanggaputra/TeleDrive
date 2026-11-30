package com.drdisagree.teledrive.core.update

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal actual suspend fun httpGetText(
    url: String,
    headers: Map<String, String>,
    timeoutMs: Int
): String = withContext(Dispatchers.IO) {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = timeoutMs
        readTimeout = timeoutMs
        headers.forEach { (name, value) -> setRequestProperty(name, value) }
    }
    try {
        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
            error("HTTP ${connection.responseCode}")
        }
        connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
        connection.disconnect()
    }
}
