package com.drdisagree.teledrive.data.repository

import com.drdisagree.teledrive.domain.model.BackupTrigger

/**
 * Fills backup folders the platform populates itself, such as the iOS photo library copies, right
 * before a backup scan walks them. Platforms whose backup folders are real folders need none.
 */
fun interface BackupSourcePreparer {

    suspend fun prepare(trigger: BackupTrigger, chatId: Long, folders: Set<String>)

    companion object {
        val None = BackupSourcePreparer { _, _, _ -> }
    }
}
