package com.drdisagree.teledrive.core.common

// NSLog is variadic: Kotlin/Native does not bridge Kotlin String varargs to the `%@` NSString
// the format expects, so NSLog("%@", kotlinString) reads a bad pointer and crashes. Passing the
// message as the format is no better, because any `%` in it is parsed as a specifier. println
// writes to stdout, which Xcode's console shows, with no format string involved.

internal actual fun logDebug(tag: String, message: String) {
    println("D/$tag: $message")
}

internal actual fun logWarn(tag: String, message: String, throwable: Throwable?) {
    println("W/$tag: $message")
    throwable?.let { println(it.stackTraceToString()) }
}

internal actual fun logError(tag: String, message: String, throwable: Throwable?) {
    println("E/$tag: $message")
    throwable?.let { println(it.stackTraceToString()) }
}
