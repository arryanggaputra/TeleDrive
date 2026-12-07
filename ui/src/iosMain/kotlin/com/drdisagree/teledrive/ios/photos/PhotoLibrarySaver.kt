package com.drdisagree.teledrive.ios.photos

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.dispatchers.ioDispatcher
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSURL
import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAssetCreationRequest
import platform.Photos.PHAssetResourceCreationOptions
import platform.Photos.PHAssetResourceType
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHAssetResourceTypeVideo
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHAuthorizationStatusNotDetermined
import platform.Photos.PHPhotoLibrary

/**
 * Downloaded photos and videos are also added to the photo library, where iOS users look for them;
 * the copy in Documents/TeleDrive stays so the app can open it offline.
 */
object PhotoLibrarySaver {

    private const val TAG = "PhotoLibrarySaver"

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    /** Formats Photos can hold; anything else stays in the Files app only. */
    private val VIDEO_TYPES = setOf(
        "video/mp4",
        "video/quicktime",
        "video/x-m4v",
        "video/3gpp",
        "video/3gpp2"
    )

    fun saveIfMedia(path: String, fileName: String, mimeType: String) {
        val type = resourceType(mimeType.lowercase()) ?: return
        scope.launch {
            if (!authorize()) {
                SafeLog.d(TAG, "No permission to add to the photo library, kept in Files only")
                return@launch
            }
            save(path, fileName, type)
        }
    }

    private fun resourceType(mimeType: String): PHAssetResourceType? = when {
        mimeType == "image/svg+xml" -> null
        mimeType.startsWith("image/") -> PHAssetResourceTypePhoto
        mimeType in VIDEO_TYPES -> PHAssetResourceTypeVideo
        else -> null
    }

    private suspend fun authorize(): Boolean {
        val status = PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelAddOnly)
        if (status == PHAuthorizationStatusAuthorized || status == PHAuthorizationStatusLimited) {
            return true
        }
        if (status != PHAuthorizationStatusNotDetermined) return false
        return suspendCancellableCoroutine { continuation ->
            PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { granted ->
                continuation.resume(
                    granted == PHAuthorizationStatusAuthorized ||
                        granted == PHAuthorizationStatusLimited
                )
            }
        }
    }

    private suspend fun save(path: String, fileName: String, type: PHAssetResourceType) {
        var assetId: String? = null
        val saved = suspendCancellableCoroutine { continuation ->
            PHPhotoLibrary.sharedPhotoLibrary().performChanges({
                val request = PHAssetCreationRequest.creationRequestForAsset()
                val options = PHAssetResourceCreationOptions().apply {
                    originalFilename = fileName
                    shouldMoveFile = false
                }
                request.addResourceWithType(type, NSURL.fileURLWithPath(path), options)
                assetId = request.placeholderForCreatedAsset?.localIdentifier
            }) { success, error ->
                if (!success) {
                    SafeLog.w(TAG, "Adding a download to Photos failed: ${error?.localizedDescription}")
                }
                continuation.resume(success)
            }
        }
        val id = assetId
        if (saved && id != null) {
            PhotoLibraryExporter.rememberSaved(id, fileName)
            SafeLog.d(TAG, "Added a download to the photo library")
        }
    }
}
