package com.drdisagree.teledrive.ios.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.drdisagree.teledrive.presentation.platform.DeleteConsentLauncher
import com.drdisagree.teledrive.presentation.platform.DeviceOwnerGate
import com.drdisagree.teledrive.presentation.platform.FilePicker
import com.drdisagree.teledrive.presentation.platform.FileSharer
import com.drdisagree.teledrive.presentation.platform.FolderPicker
import com.drdisagree.teledrive.presentation.platform.ImagePicker
import com.drdisagree.teledrive.presentation.platform.LocalAppIcon
import com.drdisagree.teledrive.presentation.platform.LocalAppVersion
import com.drdisagree.teledrive.presentation.platform.LocalDeleteConsentLauncher
import com.drdisagree.teledrive.presentation.platform.LocalDeviceOwnerGate
import com.drdisagree.teledrive.presentation.platform.LocalDownloadLocationConfigurable
import com.drdisagree.teledrive.presentation.platform.LocalFilePicker
import com.drdisagree.teledrive.presentation.platform.LocalFileSharer
import com.drdisagree.teledrive.presentation.platform.LocalFolderPicker
import com.drdisagree.teledrive.presentation.platform.LocalImagePicker
import com.drdisagree.teledrive.presentation.platform.LocalMultiFilePicker
import com.drdisagree.teledrive.presentation.platform.LocalPermissionRequester
import com.drdisagree.teledrive.presentation.platform.LocalPlatformBackupSources
import com.drdisagree.teledrive.presentation.platform.LocalPlatformCapabilities
import com.drdisagree.teledrive.presentation.platform.LocalPlatformScreens
import com.drdisagree.teledrive.presentation.platform.LocalSystemScreens
import com.drdisagree.teledrive.presentation.platform.LocalTelegramLinkOpener
import com.drdisagree.teledrive.presentation.platform.LocalUrlOpener
import com.drdisagree.teledrive.presentation.platform.MultiFilePicker
import com.drdisagree.teledrive.presentation.platform.PermissionRequester
import com.drdisagree.teledrive.presentation.platform.PickResult
import com.drdisagree.teledrive.presentation.platform.PlatformCapabilities
import com.drdisagree.teledrive.presentation.platform.PlatformScreens
import com.drdisagree.teledrive.presentation.platform.SystemScreens
import com.drdisagree.teledrive.presentation.platform.TelegramLinkOpener
import com.drdisagree.teledrive.presentation.platform.UrlOpener
import com.drdisagree.teledrive.ios.photos.PhotoBackupCoordinator
import com.drdisagree.teledrive.ios.photos.PhotoLibraryBackupSource
import com.drdisagree.teledrive.ios.dispatchMain
import com.drdisagree.teledrive.resources.Res
import com.drdisagree.teledrive.resources.common_cancel
import com.drdisagree.teledrive.resources.common_category_photos
import com.drdisagree.teledrive.resources.files
import com.drdisagree.teledrive.resources.ic_launcher
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import platform.Foundation.NSURL
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthentication
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString

@Composable
fun ProvideIosPlatformActions(appVersion: String, content: @Composable () -> Unit) {
    val capabilities = koinInject<PlatformCapabilities>()
    val photosLabel = stringResource(Res.string.common_category_photos)
    val filesLabel = stringResource(Res.string.files)
    val cancelLabel = stringResource(Res.string.common_cancel)

    val urlOpener = remember { UrlOpener { url -> openUrl(url) } }
    val telegramLinkOpener = remember {
        object : TelegramLinkOpener {
            override val canOpenTelegram: Boolean
                get() = NSURL.URLWithString("tg://")
                    ?.let { UIApplication.sharedApplication.canOpenURL(it) } == true

            // t.me links are universal links, which Telegram claims when installed.
            override fun open(link: String): Boolean = openUrl(link)
        }
    }
    val folderPicker = remember {
        FolderPicker { onPicked ->
            IosPickers.pickFolder { path ->
                onPicked(if (path == null) PickResult.Canceled else PickResult.Picked(path))
            }
        }
    }
    val filePicker = remember {
        FilePicker { onPicked ->
            IosPickers.pickDocuments(multiple = false) { paths ->
                onPicked(paths.firstOrNull()?.let(PickResult::Picked) ?: PickResult.Canceled)
            }
        }
    }
    val imagePicker = remember {
        ImagePicker { onPicked ->
            IosPickers.pickImage { path ->
                onPicked(path?.let(PickResult::Picked) ?: PickResult.Canceled)
            }
        }
    }
    val multiFilePicker = remember(photosLabel, filesLabel, cancelLabel) {
        MultiFilePicker { onPicked ->
            IosPickers.pickUploadSource(photosLabel, filesLabel, cancelLabel, onPicked)
        }
    }
    val fileSharer = remember { FileSharer { paths, _, _ -> share(paths) } }
    val deleteConsentLauncher = remember {
        DeleteConsentLauncher { _, onResult -> onResult(true) }
    }
    val permissionRequester = remember {
        PermissionRequester { _, onDone ->
            // Backup reads the photo library; that is the one permission the app asks for.
            MainScope().launch {
                PhotoBackupCoordinator.requestAccess()
                onDone()
            }
        }
    }
    val systemScreens = remember {
        object : SystemScreens {
            override fun openAppSettings() {
                openUrl(UIApplicationOpenSettingsURLString)
            }

            override fun openAllFilesAccess() = Unit
            override fun openBatteryOptimization() = Unit
        }
    }
    val deviceOwnerGate = remember {
        DeviceOwnerGate { title, _, onDenied, onConfirmed ->
            val context = LAContext()
            if (!context.canEvaluatePolicy(LAPolicyDeviceOwnerAuthentication, error = null)) {
                // No passcode is set, so there is nothing to confirm with.
                onConfirmed()
                return@DeviceOwnerGate
            }
            context.evaluatePolicy(LAPolicyDeviceOwnerAuthentication, localizedReason = title) { ok, error ->
                dispatchMain {
                    if (ok) onConfirmed() else onDenied(error?.localizedDescription)
                }
            }
        }
    }

    val appIcon: @Composable (Modifier) -> Unit = { modifier ->
        Image(
            painter = painterResource(Res.drawable.ic_launcher),
            contentDescription = null,
            modifier = modifier
        )
    }

    CompositionLocalProvider(
        LocalAppIcon provides appIcon,
        LocalUrlOpener provides urlOpener,
        LocalTelegramLinkOpener provides telegramLinkOpener,
        LocalFolderPicker provides folderPicker,
        LocalFilePicker provides filePicker,
        LocalImagePicker provides imagePicker,
        LocalMultiFilePicker provides multiFilePicker,
        LocalFileSharer provides fileSharer,
        LocalDeleteConsentLauncher provides deleteConsentLauncher,
        LocalPermissionRequester provides permissionRequester,
        LocalSystemScreens provides systemScreens,
        LocalDeviceOwnerGate provides deviceOwnerGate,
        LocalAppVersion provides appVersion,
        LocalDownloadLocationConfigurable provides false,
        LocalPlatformScreens provides IosPlatformScreens,
        LocalPlatformCapabilities provides capabilities,
        LocalPlatformBackupSources provides listOf(PhotoLibraryBackupSource),
        content = content
    )
}

object IosPlatformScreens : PlatformScreens {

    @Composable
    override fun Preview(onBack: () -> Unit, onEditNote: (String, String) -> Unit) {
        IosPreviewScreen(onBack = onBack)
    }
}

internal fun openUrl(url: String): Boolean {
    val target = NSURL.URLWithString(url) ?: return false
    UIApplication.sharedApplication.openURL(target, options = emptyMap<Any?, Any>(), completionHandler = null)
    return true
}

/** The share sheet doubles as "open in", since iOS has no default-app launcher. */
internal fun share(paths: List<String>): Boolean {
    val items = paths.map { NSURL.fileURLWithPath(it) }
    if (items.isEmpty()) return false
    val sheet = UIActivityViewController(activityItems = items, applicationActivities = null)
    IosPresenter.present(sheet)
    return true
}
