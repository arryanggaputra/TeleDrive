package com.drdisagree.teledrive.ios.files

import com.drdisagree.teledrive.core.files.LocalCleanup
import com.drdisagree.teledrive.core.files.LocalCopyDeleter
import com.drdisagree.teledrive.core.io.delete
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.pathOf

class IosLocalCopyDeleter : LocalCopyDeleter {

    override fun delete(paths: List<String>): LocalCleanup {
        var deleted = 0
        for (path in paths) {
            val file = pathOf(path)
            if (!file.exists() || file.delete()) deleted++
        }
        return LocalCleanup(deletedCount = deleted)
    }

    override fun isGone(path: String): Boolean = !pathOf(path).exists()

    override fun needsUserConsent(): Boolean = false
}
