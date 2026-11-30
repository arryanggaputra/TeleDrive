package com.drdisagree.teledrive.ios.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSURL
import platform.PDFKit.PDFDocument
import platform.PDFKit.PDFView

@OptIn(ExperimentalForeignApi::class)
@Composable
fun IosPdfView(path: String, modifier: Modifier = Modifier.fillMaxSize()) {
    UIKitView(
        factory = {
            PDFView().apply {
                autoScales = true
                document = PDFDocument(uRL = NSURL.fileURLWithPath(path))
            }
        },
        modifier = modifier,
        update = { view ->
            if (view.document?.documentURL?.path != path) {
                view.document = PDFDocument(uRL = NSURL.fileURLWithPath(path))
            }
        }
    )
}
