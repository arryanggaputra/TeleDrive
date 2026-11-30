package com.drdisagree.teledrive.core.telegram

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * A caption counts as this session's only when it matches exactly, so another device's edit still
 * gets through.
 */
class OwnWrites(private val capacity: Int = DEFAULT_CAPACITY) {

    private val lock = SynchronizedObject()

    // Insertion order makes the first key the eldest, as LinkedHashMap.removeEldestEntry did.
    private val captions = LinkedHashMap<Long, String>()
    private val deletions = LinkedHashMap<Long, Unit>()

    fun wroteCaption(messageId: Long, caption: String) = synchronized(lock) {
        captions.remove(messageId)
        captions[messageId] = caption
        trim(captions)
    }

    fun deleted(messageIds: Collection<Long>) = synchronized(lock) {
        messageIds.forEach { deletions[it] = Unit }
        trim(deletions)
    }

    fun isOwnContent(messageId: Long, caption: String?): Boolean = synchronized(lock) {
        caption != null && captions[messageId] == caption
    }

    fun deletedElsewhere(messageIds: Collection<Long>): List<Long> = synchronized(lock) {
        messageIds.filter { it !in deletions }
    }

    private fun trim(map: LinkedHashMap<Long, *>) {
        while (map.size > capacity) map.remove(map.keys.first())
    }

    private companion object {
        const val DEFAULT_CAPACITY = 4096
    }
}
