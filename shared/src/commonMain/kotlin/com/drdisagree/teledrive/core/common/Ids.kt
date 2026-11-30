package com.drdisagree.teledrive.core.common

import com.drdisagree.teledrive.core.common.randomUuidString
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** A random version 4 UUID in the same lowercase hex form as java.util.UUID.toString(). */
@OptIn(ExperimentalUuidApi::class)
fun randomUuidString(): String = Uuid.random().toString()
