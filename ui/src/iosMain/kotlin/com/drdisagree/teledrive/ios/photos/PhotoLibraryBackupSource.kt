package com.drdisagree.teledrive.ios.photos

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.drdisagree.teledrive.ios.ui.IosPresenter
import com.drdisagree.teledrive.ios.ui.openUrl
import com.drdisagree.teledrive.presentation.components.GroupedListScope
import com.drdisagree.teledrive.presentation.platform.PlatformBackupSource
import com.drdisagree.teledrive.presentation.settings.SettingsClickRow
import com.drdisagree.teledrive.presentation.settings.SettingsSwitchRow
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.ios_photo_backup_all
import com.drdisagree.teledrive.resources.ios_photo_backup_allow
import com.drdisagree.teledrive.resources.ios_photo_backup_allow_all
import com.drdisagree.teledrive.resources.ios_photo_backup_allow_all_summary
import com.drdisagree.teledrive.resources.ios_photo_backup_choose
import com.drdisagree.teledrive.resources.ios_photo_backup_choose_summary
import com.drdisagree.teledrive.resources.ios_photo_backup_denied
import com.drdisagree.teledrive.resources.ios_photo_backup_limited
import com.drdisagree.teledrive.resources.ios_photo_backup_off
import com.drdisagree.teledrive.resources.ios_photo_backup_open_settings
import com.drdisagree.teledrive.resources.ios_photo_backup_title
import com.drdisagree.teledrive.resources.ios_photo_backup_waiting
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import platform.Photos.PHPhotoLibrary
import platform.PhotosUI.presentLimitedLibraryPickerFromViewController
import platform.UIKit.UIApplicationOpenSettingsURLString

/**
 * The photo library in backup settings. With full access every new photo and video is backed up;
 * with limited access only the ones the user picked, which they can change here.
 */
object PhotoLibraryBackupSource : PlatformBackupSource {

    override val folderPath: String
        get() = PhotoLibraryExporter.cameraDir.toString()

    override fun GroupedListScope.rows(included: Boolean, onIncludedChange: (Boolean) -> Unit) {
        add { Rows(included, onIncludedChange) }
    }

    @Composable
    private fun Rows(included: Boolean, onIncludedChange: (Boolean) -> Unit) {
        val access by PhotoBackupCoordinator.access.collectAsState()
        val scope = rememberCoroutineScope()

        // The user may change access in the Settings app and come back.
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) PhotoBackupCoordinator.refresh()
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        val requestAccess: () -> Unit = {
            scope.launch {
                if (PhotoBackupCoordinator.requestAccess().granted) onIncludedChange(true)
            }
        }

        Column {
            SettingsSwitchRow(
                title = stringResource(Res.string.ios_photo_backup_title),
                subtitle = stringResource(
                    when {
                        !included -> Res.string.ios_photo_backup_off
                        access == PhotoAccess.FULL -> Res.string.ios_photo_backup_all
                        access == PhotoAccess.LIMITED -> Res.string.ios_photo_backup_limited
                        access == PhotoAccess.DENIED -> Res.string.ios_photo_backup_denied
                        else -> Res.string.ios_photo_backup_waiting
                    }
                ),
                checked = included,
                onChange = { on ->
                    when {
                        !on -> onIncludedChange(false)
                        access == PhotoAccess.NOT_DETERMINED -> requestAccess()
                        access == PhotoAccess.DENIED -> openSettings()
                        else -> onIncludedChange(true)
                    }
                }
            )
            if (!included) return@Column
            when (access) {
                PhotoAccess.LIMITED -> {
                    SettingsClickRow(
                        title = stringResource(Res.string.ios_photo_backup_choose),
                        subtitle = stringResource(Res.string.ios_photo_backup_choose_summary),
                        onClick = ::chooseLimitedPhotos
                    )
                    SettingsClickRow(
                        title = stringResource(Res.string.ios_photo_backup_allow_all),
                        subtitle = stringResource(Res.string.ios_photo_backup_allow_all_summary),
                        onClick = ::openSettings
                    )
                }

                PhotoAccess.DENIED -> SettingsClickRow(
                    title = stringResource(Res.string.ios_photo_backup_open_settings),
                    onClick = ::openSettings
                )

                PhotoAccess.NOT_DETERMINED -> SettingsClickRow(
                    title = stringResource(Res.string.ios_photo_backup_allow),
                    onClick = requestAccess
                )

                PhotoAccess.FULL -> Unit
            }
        }
    }

    private fun chooseLimitedPhotos() {
        val presenter = IosPresenter.top() ?: return
        // The library change observer picks the new selection up and backs it up.
        PHPhotoLibrary.sharedPhotoLibrary().presentLimitedLibraryPickerFromViewController(presenter)
    }

    private fun openSettings() {
        openUrl(UIApplicationOpenSettingsURLString)
    }
}
