package com.drdisagree.teledrive.ios

import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

internal fun dispatchMain(block: () -> Unit) {
    dispatch_async(dispatch_get_main_queue(), block)
}
