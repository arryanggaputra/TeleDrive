package com.drdisagree.teledrive.ios.permissions

import com.drdisagree.teledrive.core.permissions.AppPermission
import com.drdisagree.teledrive.core.permissions.PermissionChecker

/**
 * The app reads only files the user picks, which needs no permission; photo library access is asked
 * for by the backup exporter when backup is turned on.
 */
class IosPermissionChecker : PermissionChecker {
    override fun isGranted(permission: AppPermission): Boolean = true
    override fun hasAllFilesAccess(): Boolean = true
    override fun statuses(): Map<AppPermission, Boolean> =
        AppPermission.entries.associateWith { true }

    override fun missingCritical(): List<AppPermission> = emptyList()
    override fun isRequestable(permission: AppPermission): Boolean = false
}
