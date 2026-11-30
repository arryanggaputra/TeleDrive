package com.drdisagree.teledrive.core.dispatchers

import kotlinx.coroutines.CoroutineDispatcher

/** Dispatchers.IO is public per platform but not in common code. */
expect val ioDispatcher: CoroutineDispatcher
