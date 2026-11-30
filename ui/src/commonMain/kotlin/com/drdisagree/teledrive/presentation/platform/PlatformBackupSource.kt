package com.drdisagree.teledrive.presentation.platform

import androidx.compose.runtime.staticCompositionLocalOf
import com.drdisagree.teledrive.presentation.components.GroupedListScope

/**
 * A backup source the platform fills itself, such as the iOS photo library, which has no folder the
 * user could pick. It feeds [folderPath], a backup folder like any other, and draws its own rows in
 * backup settings in place of that folder's row.
 */
interface PlatformBackupSource {

    val folderPath: String

    /** Adds this source's rows; [onIncludedChange] adds or removes [folderPath] from backup. */
    fun GroupedListScope.rows(included: Boolean, onIncludedChange: (Boolean) -> Unit)
}

val LocalPlatformBackupSources = staticCompositionLocalOf<List<PlatformBackupSource>> {
    emptyList()
}
