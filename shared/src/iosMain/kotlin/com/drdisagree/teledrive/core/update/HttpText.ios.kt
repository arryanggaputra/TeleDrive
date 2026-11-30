package com.drdisagree.teledrive.core.update

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode

internal actual suspend fun httpGetText(
    url: String,
    headers: Map<String, String>,
    timeoutMs: Int
): String {
    val client = HttpClient(Darwin) {
        engine {
            configureRequest {
                setTimeoutInterval(timeoutMs / 1000.0)
            }
        }
    }
    return client.use {
        val response = it.get(url) {
            headers.forEach { (name, value) -> header(name, value) }
        }
        if (response.status != HttpStatusCode.OK) error("HTTP ${response.status.value}")
        response.bodyAsText()
    }
}
