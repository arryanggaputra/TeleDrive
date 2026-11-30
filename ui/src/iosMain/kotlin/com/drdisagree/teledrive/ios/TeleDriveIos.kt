package com.drdisagree.teledrive.ios

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ComposeUIViewController
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.key.Keyer
import coil3.request.Options
import coil3.request.crossfade
import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.dispatchers.ioDispatcher
import com.drdisagree.teledrive.core.files.PendingShare
import com.drdisagree.teledrive.core.logging.DebugLogController
import com.drdisagree.teledrive.core.media.ThumbnailFetcherFactory
import com.drdisagree.teledrive.core.media.ThumbnailModel
import com.drdisagree.teledrive.core.media.ThumbnailStore
import com.drdisagree.teledrive.core.media.thumbnailCacheKey
import com.drdisagree.teledrive.core.publish.PublishScheduler
import com.drdisagree.teledrive.core.telegram.tdjson.TdDeviceInfo
import com.drdisagree.teledrive.core.telegram.tdjson.TdJsonTransport
import com.drdisagree.teledrive.core.transfer.TransferScheduler
import com.drdisagree.teledrive.data.repository.FolderOwnershipRepair
import com.drdisagree.teledrive.domain.repository.FileRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import com.drdisagree.teledrive.domain.repository.TransferRepository
import com.drdisagree.teledrive.domain.repository.TrashRepository
import com.drdisagree.teledrive.ios.background.BackgroundTasks
import com.drdisagree.teledrive.ios.di.iosModule
import com.drdisagree.teledrive.ios.files.IosPendingShare
import com.drdisagree.teledrive.ios.photos.PhotoBackupCoordinator
import com.drdisagree.teledrive.ios.photos.PhotoBackupPromptHost
import com.drdisagree.teledrive.ios.ui.ProvideIosPlatformActions
import com.drdisagree.teledrive.presentation.TeleDriveApp
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.context.startKoin
import org.koin.mp.KoinPlatform
import platform.UIKit.UIViewController

/**
 * What the Swift app calls. [start] must run before [MainViewController]; [registerBackgroundTasks]
 * must run in application(_:didFinishLaunchingWithOptions:).
 */
object TeleDriveIos {

    private val started = atomic(false)
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    var appVersion: String = "0"
        private set

    fun start(
        transport: TdJsonTransport,
        appVersion: String,
        deviceModel: String,
        systemVersion: String,
        languageCode: String,
        verboseLogging: Boolean
    ) {
        if (!started.compareAndSet(false, true)) return
        this.appVersion = appVersion
        SafeLog.verbose = verboseLogging
        startKoin {
            modules(
                iosModule(
                    transport = transport,
                    appVersion = appVersion,
                    device = TdDeviceInfo(
                        deviceModel = deviceModel,
                        systemVersion = systemVersion,
                        applicationVersion = appVersion,
                        languageCode = languageCode
                    )
                )
            )
        }
        val koin = KoinPlatform.getKoin()
        koin.get<DebugLogController>().start(scope, alwaysVerbose = verboseLogging)
        scope.launch {
            runCatching { koin.get<TransferRepository>().recoverOrphanedTransfers() }
            runCatching { koin.get<FileRepository>().sweepImportOrphans() }
            runCatching { koin.get<FolderOwnershipRepair>().refileStrayFiles() }
            koin.get<PublishScheduler>().kick()
            runCatching { koin.get<TrashRepository>().repairTrashTree() }
        }
        PhotoBackupCoordinator.start(scope)
    }

    fun registerBackgroundTasks() = BackgroundTasks.register()

    /** Picks up shares and new photos, and resumes the queue, each time the app comes forward. */
    fun onBecameActive() {
        if (!started.value) return
        val koin = KoinPlatform.getKoin()
        koin.get<IosPendingShare>().collectSharedInbox()
        PhotoBackupCoordinator.onBecameActive()
        scope.launch {
            val prefs = koin.get<SettingsRepository>().preferences.first()
            koin.get<TransferScheduler>().kick(allowMetered = !prefs.backupWifiOnly)
            if (prefs.autoBackupEnabled) {
                BackgroundTasks.withGracePeriod("backup") { expired ->
                    BackgroundTasks.runWork(backup = false, isStopped = expired)
                }
            }
        }
    }

    /** Files opened in TeleDrive from other apps ("Open in", Files app). */
    fun openFiles(paths: List<String>) {
        if (!started.value) return
        KoinPlatform.getKoin().get<PendingShare>().offer(paths)
    }
}

@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController = ComposeUIViewController {
    setSingletonImageLoaderFactory { context ->
        ImageLoader.Builder(context)
            .components {
                add(ThumbnailFetcherFactory(KoinPlatform.getKoin().get<ThumbnailStore>()))
                add(Keyer<ThumbnailModel> { data, _: Options -> thumbnailCacheKey(data.fileId) })
            }
            .crossfade(true)
            .build()
    }
    val pendingShare = remember { KoinPlatform.getKoin().get<PendingShare>() }
    ProvideIosPlatformActions(appVersion = TeleDriveIos.appVersion) {
        Box(Modifier.fillMaxSize()) {
            TeleDriveApp(
                pendingShare = pendingShare,
                notificationDestination = null,
                onDestinationHandled = {}
            )
            PhotoBackupPromptHost()
        }
    }
}
