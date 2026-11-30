package com.drdisagree.teledrive.core.telegram.tdjson

/**
 * TDLib's JSON interface (td_json_client.h). The iOS app implements it in Swift over the TDLib
 * framework, which keeps the Kotlin side free of C interop.
 */
interface TdJsonTransport {

    /** td_create_client_id: a new TDLib instance; it starts once it receives its first request. */
    fun createClientId(): Int

    /** td_send: queues [request] for the client; the answer arrives through [receive]. */
    fun send(clientId: Int, request: String)

    /**
     * td_receive: the next response or update for any client, or null after [timeoutSeconds].
     * Called from one thread only, as TDLib requires.
     */
    fun receive(timeoutSeconds: Double): String?

    /** td_execute: the few synchronous requests, such as setLogVerbosityLevel. */
    fun execute(request: String): String?
}
