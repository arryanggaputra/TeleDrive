package com.drdisagree.teledrive.ios.photos

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.repository.BackupSourcePreparer
import com.drdisagree.teledrive.domain.model.BackupTrigger

/**
 * Copies photos from the library into the backup folder before each scan, so every scan, including
 * "Scan now", sees the photos TeleDrive does not hold yet.
 */
class PhotoLibrarySourcePreparer(private val fileDao: FileDao) : BackupSourcePreparer {

    override suspend fun prepare(trigger: BackupTrigger, chatId: Long, folders: Set<String>) {
        if (folders.none(PhotoLibraryExporter::isCameraFolder)) {
            SafeLog.d(TAG, "Photo library is not among the ${folders.size} backup folders")
            return
        }
        // Copies take disk space until uploaded, so each run takes a slice of a large library.
        val limit = when (trigger) {
            BackupTrigger.SCHEDULED -> 1_000
            BackupTrigger.MANUAL -> 300
            BackupTrigger.AUTOMATIC -> 100
        }
        PhotoLibraryExporter.exportNew(
            limit = limit,
            heldNames = PhotoLibraryExporter.heldNames(fileDao, chatId)
        )
    }

    private companion object {
        const val TAG = "PhotoLibrarySource"
    }
}
