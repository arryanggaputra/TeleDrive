package com.drdisagree.teledrive.core.media

import com.drdisagree.teledrive.core.io.*
import okio.Path
import okio.Path.Companion.toPath
import okio.openZip

internal expect fun platformApkIconBytes(file: Path): ByteArray?

object ApkIconExtractor {

    /**
     * The platform renders the true adaptive icon where it can; elsewhere the best-scoring image in
     * the archive stands in.
     */
    fun extractIconBytes(file: Path): ByteArray? {
        if (!file.exists() || !file.isFile) return null
        platformApkIconBytes(file)?.takeIf { it.isNotEmpty() }?.let { return it }
        return zipEntryIconBytes(file)
    }

    private fun zipEntryIconBytes(file: Path): ByteArray? = runCatching {
        val zip = fileSystem.openZip(file)
        var bestEntry: Path? = null
        var maxScore = -1L
        for (entry in zip.listRecursively("/".toPath())) {
            val name = entry.toString().removePrefix("/").lowercase()
            val isImage = name.endsWith(".png") || name.endsWith(".webp") ||
                    name.endsWith(".jpg") || name.endsWith(".jpeg")
            if (!isImage) continue

            val priority = when {
                name.contains("ic_launcher") -> 100
                name.contains("app_icon") -> 50
                name.contains("icon") -> 20
                name.contains("res/mipmap") || name.contains("res/drawable") -> 10
                else -> 1
            }
            val size = zip.metadataOrNull(entry)?.size ?: 0L
            val score = priority * 1_000_000L + size
            if (score > maxScore) {
                maxScore = score
                bestEntry = entry
            }
        }
        bestEntry?.let { entry -> zip.read(entry) { readByteArray() } }
    }.getOrNull()
}
