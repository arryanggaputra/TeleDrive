package com.drdisagree.teledrive.core.common

import com.drdisagree.teledrive.core.common.currentTimeMillis
import com.drdisagree.teledrive.core.common.monotonicNanos
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Wall-clock time in epoch milliseconds, the common stand-in for currentTimeMillis(). */
@OptIn(ExperimentalTime::class)
fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()

private val monotonicStart = kotlin.time.TimeSource.Monotonic.markNow()

/** Monotonic nanoseconds for measuring intervals, the stand-in for monotonicNanos(). */
fun monotonicNanos(): Long = monotonicStart.elapsedNow().inWholeNanoseconds
