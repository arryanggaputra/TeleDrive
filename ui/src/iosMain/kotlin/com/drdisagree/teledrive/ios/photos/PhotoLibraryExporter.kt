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
     * Copies up to [limit] assets not exported before, oldest first, stopping early once
     * [isStopped] says the time is up. Returns how many were written.
     */
    suspend fun exportNew(limit: Int = 200, isStopped: () -> Boolean = { false }): Int {
        if (!isAuthorized) return 0
        cameraDir.mkdirs()
        val exported = ledger()
        val options = PHFetchOptions().apply {
            sortDescriptors = listOf(NSSortDescriptor(key = "creationDate", ascending = true))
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
            if (id in exported) continue
            if (export(asset)) {
                remember(id)
                exported += id
                written++
            }
        }
        if (written > 0) SafeLog.d(TAG, "Exported $written new library items")
        return written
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

    fun reset() = synchronized(lock) { root.deleteRecursively() }

    private suspend fun export(asset: PHAsset): Boolean {
        val resources = PHAssetResource.assetResourcesForAsset(asset).filterIsInstance<PHAssetResource>()
        val preferred = listOf(
            PHAssetResourceTypeFullSizePhoto,
            PHAssetResourceTypePhoto,
            PHAssetResourceTypeFullSizeVideo,
            PHAssetResourceTypeVideo
        )
        val resource = preferred.firstNotNullOfOrNull { type -> resources.firstOrNull { it.type == type } }
            ?: return false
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
            return false
        }
        // Backup records the modification time; the capture date keeps re-exports recognizable.
        asset.creationDate?.let { date ->
            NSFileManager.defaultManager.setAttributes(
                mapOf<Any?, Any?>(NSFileModificationDate to date),
                ofItemAtPath = target.toString(),
                error = null
            )
        }
        return true
    }

    private fun ledger(): MutableSet<String> = synchronized(lock) {
        val file = root / LEDGER
        if (!file.exists()) return@synchronized mutableSetOf()
        runCatching { file.readText() }.getOrDefault("")
            .lineSequence()
            .filter { it.isNotBlank() }
            .toMutableSet()
    }

    private fun remember(id: String) = synchronized(lock) {
        root.mkdirs()
        (root / LEDGER).appendText(id + "\n")
    }
}
