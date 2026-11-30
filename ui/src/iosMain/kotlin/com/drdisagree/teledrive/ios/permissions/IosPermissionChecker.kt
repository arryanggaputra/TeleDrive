package com.drdisagree.teledrive.ios.permissions

import com.drdisagree.teledrive.core.permissions.AppPermission
import com.drdisagree.teledrive.core.permissions.PermissionChecker
import com.drdisagree.teledrive.ios.photos.PhotoBackupCoordinator

/**
 * The app reads only files the user picks, which needs no permission. Photo library access, which
 * backup needs, is the one permission shown; it is optional, since uploads work without it, so it is
 * never reported as missing.
 */
class IosPermissionChecker : PermissionChecker {

    override fun isGranted(permission: AppPermission): Boolean =
        if (permission.isPhotos) {
            PhotoBackupCoordinator.refresh()
            PhotoBackupCoordinator.access.value.granted
        } else {
            true
        }

    override fun hasAllFilesAccess(): Boolean = true

    override fun statuses(): Map<AppPermission, Boolean> =
        AppPermission.entries.associateWith(::isGranted)

    override fun missingCritical(): List<AppPermission> = emptyList()

    override fun isRequestable(permission: AppPermission): Boolean = permission.isPhotos

    private val AppPermission.isPhotos: Boolean
        get() = this == AppPermission.MEDIA_IMAGES || this == AppPermission.MEDIA_VIDEO
}
