package com.drdisagree.teledrive.presentation.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Files reach the app through the share extension and document picker instead. */
@Composable
actual fun FileDropArea(
    onDropped: (List<String>) -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit
) {
    Box(modifier = modifier) {
        content()
    }
}
