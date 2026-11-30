package com.drdisagree.teledrive.ios.files

import com.drdisagree.teledrive.core.files.PendingShare
import com.drdisagree.teledrive.core.io.delete
import com.drdisagree.teledrive.core.io.deleteRecursively
import com.drdisagree.teledrive.core.io.isDirectory
import com.drdisagree.teledrive.core.io.isFile
import com.drdisagree.teledrive.core.io.listFiles
import com.drdisagree.teledrive.core.io.pathOf
import com.drdisagree.teledrive.core.io.readText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okio.Path
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager

/**
 * Holds what the share extension and document opens hand over. The extension writes each share to
 * its own folder in the app group's inbox; [collectSharedInbox] picks them up when the app becomes
 * active.
 */
class IosPendingShare : PendingShare {

    private val _uris = MutableStateFlow<List<String>>(emptyList())
    override val uris: StateFlow<List<String>> = _uris.asStateFlow()

    private val _text = MutableStateFlow<String?>(null)
    override val text: StateFlow<String?> = _text.asStateFlow()

    override fun offer(incoming: List<String>) {
        if (incoming.isEmpty()) return
        _uris.update { incoming }
    }

    override fun clear() = _uris.update { emptyList() }

    override fun offerText(incoming: String?) {
        if (incoming.isNullOrBlank()) return
        _text.update { incoming }
    }

    override fun clearText() = _text.update { null }

    fun collectSharedInbox() {
        val inbox = sharedInbox() ?: return
        val shares = inbox.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }
        val files = mutableListOf<String>()
        for (share in shares) {
            val entries = share.listFiles().orEmpty().filter { it.isFile }
            val textEntry = entries.firstOrNull { it.name == SHARED_TEXT_FILE }
            if (textEntry != null) {
                offerText(runCatching { textEntry.readText() }.getOrNull())
                textEntry.delete()
            }
            files += entries.filter { it.name != SHARED_TEXT_FILE }.map { it.toString() }
            if (entries.size == 1 && textEntry != null) share.deleteRecursively()
        }
        offer(files)
    }

    companion object {
        /** Path segment the importer recognizes as a container it must move files out of. */
        const val SHARED_INBOX = "/TeleDriveShareInbox/"
        const val SHARED_TEXT_FILE = "shared-text.txt"
        private const val APP_GROUP_KEY = "TeleDriveAppGroup"

        fun sharedInbox(): Path? {
            val group = NSBundle.mainBundle.objectForInfoDictionaryKey(APP_GROUP_KEY) as? String
                ?: return null
            val container = NSFileManager.defaultManager
                .containerURLForSecurityApplicationGroupIdentifier(group)
                ?.path ?: return null
            return pathOf(container) / SHARED_INBOX.trim('/')
        }
    }
}
