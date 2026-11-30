package com.drdisagree.teledrive.testing

import java.io.InputStream
import java.io.OutputStream
import okio.BufferedSink
import okio.BufferedSource
import okio.buffer
import okio.sink
import okio.source

/** Test fixtures keep using java.io; shared code takes okio streams. */
fun InputStream.okio(): BufferedSource = source().buffer()

fun OutputStream.okio(): BufferedSink = sink().buffer()
