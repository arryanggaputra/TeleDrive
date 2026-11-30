package com.drdisagree.teledrive.ios.files

import com.drdisagree.teledrive.core.files.AppStoragePaths
import com.drdisagree.teledrive.core.files.FileImporter
import com.drdisagree.teledrive.core.files.FileNameUtils
import com.drdisagree.teledrive.core.files.ImportSource
import com.drdisagree.teledrive.core.files.ImportedFile
import com.drdisagree.teledrive.core.files.expandDirectory
import com.drdisagree.teledrive.core.io.delete
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.isFile
import com.drdisagree.teledrive.core.io.length
import com.drdisagree.teledrive.core.io.listFiles
import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.io.pathOf
import com.drdisagree.teledrive.core.io.renameTo
import okio.Path
import platform.Foundation.NSTemporaryDirectory

/**
 * The document picker and share extension hand over copies in temporary or shared containers that
 * iOS may purge, so those are moved into the staging folder; other paths are used where they are.
 */
class IosFileImporter(
    private val storagePaths: AppStoragePaths
) : FileImporter {

    override fun import(reference: String): ImportedFile? {
        val source = runCatching { pathOf(reference) }.getOrNull() ?: return null
        if (!source.isFile) return null
        val file = if (isTransient(source)) stage(source) ?: return null else source
        return ImportedFile(
            path = file.toString(),
            name = FileNameUtils.sanitize(source.name),
            sizeBytes = file.length()
        )
    }

    override fun discard(imported: ImportedFile) {
        if (isStaged(imported.path)) pathOf(imported.path).delete()
    }

    override fun expand(reference: String): List<ImportSource> =
        expandDirectory(reference) ?: listOf(ImportSource(reference, ""))

    override fun isStaged(path: String): Boolean = pathOf(path).parent == stagingDir()

    override fun sweepOrphans(referencedPaths: Set<String>) {
        stagingDir().listFiles()
            ?.filter { it.isFile && it.toString() !in referencedPaths }
            ?.forEach { it.delete() }
    }

    private fun isTransient(path: Path): Boolean {
        val text = path.toString()
        val temporary = NSTemporaryDirectory().trimEnd('/')
        return text.startsWith(temporary) || text.contains("/Inbox/") ||
                text.contains(IosPendingShare.SHARED_INBOX)
    }

    private fun stage(source: Path): Path? {
        val dir = stagingDir().also { it.mkdirs() }
        val unique = FileNameUtils.uniqueName(FileNameUtils.sanitize(source.name)) { candidate ->
            (dir / candidate).exists()
        }
        val target = dir / unique
        return target.takeIf { source.renameTo(it) }
    }

    private fun stagingDir(): Path = storagePaths.filesDir / IMPORT_DIR

    private companion object {
        const val IMPORT_DIR = "imports"
    }
}
