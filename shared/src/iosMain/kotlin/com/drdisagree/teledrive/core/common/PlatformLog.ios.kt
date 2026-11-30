package com.drdisagree.teledrive.core.common

import platform.Foundation.NSLog

internal actual fun logDebug(tag: String, message: String) {
    NSLog("D/%@: %@", tag, message)
}

internal actual fun logWarn(tag: String, message: String, throwable: Throwable?) {
    NSLog("W/%@: %@", tag, message)
    throwable?.let { NSLog("%@", it.stackTraceToString()) }
}

internal actual fun logError(tag: String, message: String, throwable: Throwable?) {
    NSLog("E/%@: %@", tag, message)
    throwable?.let { NSLog("%@", it.stackTraceToString()) }
}
