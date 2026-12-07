package com.drdisagree.teledrive.ios.photos

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.files.FileNameUtils
import com.drdisagree.teledrive.core.io.appendText
import com.drdisagree.teledrive.core.io.delete
import com.drdisagree.teledrive.core.io.deleteRecursively
import com.drdisagree.teledrive.core.io.exists
import com.drdisagree.teledrive.core.io.isFile
import com.drdisagree.teledrive.core.io.listFiles
import com.drdisagree.teledrive.core.io.mkdirs
import com.drdisagree.teledrive.core.io.readText
import com.drdisagree.teledrive.core.io.writeText
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.domain.model.BackupState
import com.drdisagree.teledrive.ios.files.IosStoragePaths
import kotlin.coroutines.resume
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.Path
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSSortDescriptor
import platform.Foundation.NSURL
import platform.Photos.PHAccessLevelReadWrite
import platform.Photos.PHAsset
import platform.Photos.PHAssetMediaTypeImage
import platform.Photos.PHAssetMediaTypeVideo
import platform.Photos.PHAssetResource
import platform.Photos.PHAssetResourceManager
import platform.Photos.PHAssetResourceRequestOptions
import platform.Photos.PHAssetResourceTypeFullSizePhoto
import platform.Photos.PHAssetResourceTypeFullSizeVideo
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHAssetResourceTypeVideo
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHFetchOptions
import platform.Photos.PHPhotoLibrary

/**
 * The photo library has no folder the backup scanner could walk, so new photos and videos are
 * copied into [cameraDir], one file per asset, and removed again once Telegram holds them. A ledger
 * of exported asset identifiers keeps a removed copy from being exported twice.
 */
object PhotoLibraryExporter {

    private const val TAG = "PhotoLibraryExporter"
    private const val LEDGER = "exported.txt"

    private val lock = SynchronizedObject()

    private val root: Path
        get() = IosStoragePaths.directory(NSApplicationSupportDirectory) / "TeleDrive" / "photo-library"

    /** Shown in backup settings as the camera folder. */
    val cameraDir: Path
        get() = root / "Camera"

    /**
     * iOS can move the app's container between installs and updates, which changes the absolute
     * path of [cameraDir]. Saved paths are matched by this tail, which stays the same.
     */
    private const val CAMERA_TAIL = "/TeleDrive/photo-library/Camera"

    /** Whether [path] is the camera folder, possibly saved under an earlier container path. */
    fun isCameraFolder(path: String): Boolean = path.trimEnd('/').endsWith(CAMERA_TAIL)

    val isAuthorized: Boolean
        get() = PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite).let {
            it == PHAuthorizationStatusAuthorized || it == PHAuthorizationStatusLimited
        }

    suspend fun requestAccess(): Boolean = suspendCancellableCoroutine { continuation ->
        PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelReadWrite) { status ->
            continuation.resume(
                status == PHAuthorizationStatusAuthorized || status == PHAuthorizationStatusLimited
            )
        }
    }

    /**
     * Copies up to [limit] assets that TeleDrive does not hold, newest first so recent photos back
     * up right away while older ones backfill over later scans, stopping early once [isStopped] says
     * the time is up. Returns how many were written.
     *
     * An asset exported before is skipped while its copy is still waiting on disk or [heldNames]
     * says Telegram holds it, in the trash too. Once the user deletes it from TeleDrive for good it is
     * exported again, the same way a deleted file in an Android camera folder is backed up again on
     * the next scan. A trashed copy keeps its backup record, so exporting it would only be skipped.
     */
    suspend fun exportNew(
        limit: Int = 200,
        heldNames: Set<String> = emptySet(),
        isStopped: () -> Boolean = { false }
    ): Int {
        if (!isAuthorized) {
            SafeLog.d(TAG, "No photo library access, nothing exported")
            return 0
        }
        cameraDir.mkdirs()
        val exported = ledger()
        val options = PHFetchOptions().apply {
            sortDescriptors = listOf(NSSortDescriptor(key = "creationDate", ascending = false))
        }
        val assets = PHAsset.fetchAssetsWithOptions(options)
        var written = 0
        for (index in 0 until assets.count.toInt()) {
            if (written >= limit || isStopped()) break
            val asset = assets.objectAtIndex(index.toULong()) as? PHAsset ?: continue
            if (asset.mediaType != PHAssetMediaTypeImage && asset.mediaType != PHAssetMediaTypeVideo) {
                continue
            }
            val id = asset.localIdentifier
            val name = exported[id]
            if (name != null && (name in heldNames || (cameraDir / name).exists())) continue
            val target = export(asset) ?: continue
            remember(id, target.name)
            exported[id] = target.name
            written++
        }
        SafeLog.d(
            TAG,
            "Exported $written of ${assets.count} library items, ${heldNames.size} held by Telegram"
        )
        return written
    }

    /**
     * File names of exported copies Telegram holds, trashed ones included. Matched by name, not
     * localPath: "Delete local copy after upload" clears localPath once the upload finishes, which
     * would otherwise make an already-backed-up asset look new and export it again as a duplicate.
     */
    suspend fun heldNames(fileDao: FileDao, chatId: Long?): Set<String> {
        val exportedNames = ledger().values.filterNotNullTo(mutableSetOf())
        if (exportedNames.isEmpty()) return emptySet()
        return fileDao.heldNamesAmong(exportedNames, chatId).toSet()
    }

    /** Frees the space of copies Telegram now holds; the originals stay in the photo library. */
    suspend fun pruneBackedUp(fileDao: FileDao, chatId: Long?) {
        cameraDir.listFiles().orEmpty().filter { it.isFile }.forEach { copy ->
            val entity = fileDao.byLocalPath(copy.toString(), chatId) ?: return@forEach
            if (entity.backupState == BackupState.BACKED_UP && entity.messageId != null) {
                copy.delete()
            }
        }
    }

    /**
     * Marks an asset TeleDrive itself added to the library, a downloaded drive file, as exported
     * under its drive [name]. Telegram already holds that name, so backup skips the asset instead of
     * uploading the download as a second copy.
     */
    fun rememberSaved(id: String, name: String) {
        remember(id, name)
    }

    fun reset() = synchronized(lock) { root.deleteRecursively() }

    private suspend fun export(asset: PHAsset): Path? {
        val resources = PHAssetResource.assetResourcesForAsset(asset).filterIsInstance<PHAssetResource>()
        val preferred = listOf(
            PHAssetResourceTypeFullSizePhoto,
            PHAssetResourceTypePhoto,
            PHAssetResourceTypeFullSizeVideo,
            PHAssetResourceTypeVideo
        )
        val resource = preferred.firstNotNullOfOrNull { type -> resources.firstOrNull { it.type == type } }
            ?: return null
        val name = FileNameUtils.uniqueName(FileNameUtils.sanitize(resource.originalFilename)) {
            (cameraDir / it).exists()
        }
        val target = cameraDir / name
        val ok = suspendCancellableCoroutine { continuation ->
            val requestOptions = PHAssetResourceRequestOptions().apply { networkAccessAllowed = true }
            PHAssetResourceManager.defaultManager().writeDataForAssetResource(
                resource,
                toFile = NSURL.fileURLWithPath(target.toString()),
                options = requestOptions
            ) { error ->
                if (error != null) SafeLog.w(TAG, "Export failed: ${error.localizedDescription}")
                continuation.resume(error == null)
            }
        }
        if (!ok) {
            target.delete()
            return null
        }
        // Backup records the modification time; the capture date keeps re-exports recognizable.
        asset.creationDate?.let { date ->
            NSFileManager.defaultManager.setAttributes(
                mapOf<Any?, Any?>(NSFileModificationDate to date),
                ofItemAtPath = target.toString(),
                error = null
            )
        }
        return target
    }

    /**
     * Asset identifier to the file name of its last copy. Lines are "id<TAB>name", and a later line
     * for the same asset replaces an earlier one. Older versions wrote a full path, or nothing.
     */
    private fun ledger(): MutableMap<String, String?> = synchronized(lock) {
        val file = root / LEDGER
        if (!file.exists()) return@synchronized mutableMapOf()
        val lines = runCatching { file.readText() }.getOrDefault("")
            .lineSequence()
            .filter { it.isNotBlank() }
            .toList()
        val entries = mutableMapOf<String, String?>()
        for (line in lines) {
            val tab = line.indexOf('\t')
            if (tab < 0) {
                entries[line] = null
            } else {
                entries[line.substring(0, tab)] = line.substring(tab + 1).substringAfterLast('/')
            }
        }
        // Replaced entries pile up as photos are exported again; drop them now and then.
        if (lines.size > entries.size * 2 + 100) {
            file.writeText(entries.entries.joinToString("") { (id, name) ->
                if (name == null) "$id\n" else "$id\t$name\n"
            })
        }
        entries
    }

    private fun remember(id: String, name: String) = synchronized(lock) {
        root.mkdirs()
        (root / LEDGER).appendText("$id\t$name\n")
    }
}
