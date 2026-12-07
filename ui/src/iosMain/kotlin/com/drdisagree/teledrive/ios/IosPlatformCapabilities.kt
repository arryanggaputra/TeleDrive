package com.drdisagree.teledrive.ios

import com.drdisagree.teledrive.presentation.platform.PlatformCapabilities

class IosPlatformCapabilities : PlatformCapabilities {
    override val supportsAutoBackup: Boolean = true
    override val supportsBackupConditions: Boolean = true
    override val supportsStartWithComputer: Boolean = false
    override val requiresPermissions: Boolean = false
    override val supportsPullToRefresh: Boolean = true
    override val supportsAppLock: Boolean = true
    override val supportsScreenCaptureBlocking: Boolean = false
    override val supportsDynamicColor: Boolean = false
    override val usesPointerSelection: Boolean = false
    override val compactTopBar: Boolean = true
    override val usesRemoteControl: Boolean = false
}
