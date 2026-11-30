package com.drdisagree.teledrive.core.update

/** A GET that returns the body of a 200 response and throws on anything else. */
internal expect suspend fun httpGetText(url: String, headers: Map<String, String>, timeoutMs: Int): String
