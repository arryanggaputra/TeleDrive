package com.drdisagree.teledrive.presentation.common

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity

@Composable
actual fun imeTargetBottomInset(): Int = WindowInsets.ime.getBottom(LocalDensity.current)
