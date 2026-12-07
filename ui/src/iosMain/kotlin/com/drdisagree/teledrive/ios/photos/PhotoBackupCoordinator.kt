package com.drdisagree.teledrive.ios.photos

import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.common.currentTimeMillis
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.data.local.dao.FolderDao
import com.drdisagree.teledrive.data.local.dao.FolderTombstoneDao
import com.drdisagree.teledrive.data.local.database.TeleDriveDatabase
import com.drdisagree.teledrive.data.local.database.inImmediateTransaction
import com.drdisagree.teledrive.data.local.entity.FolderTombstoneEntity
import com.drdisagree.teledrive.data.repository.FolderPathResolver
import com.drdisagree.teledrive.domain.repository.ChannelRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import com.drdisagree.teledrive.ios.background.BackgroundTasks
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.mp.KoinPlatform
import platform.Photos.PHAccessLevelReadWrite
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHAuthorizationStatusNotDetermined
import platform.Photos.PHChange
import platform.Photos.PHPhotoLibrary
import platform.Photos.PHPhotoLibraryChangeObserverProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.darwin.NSObject
import kotlin.time.Duration.Companion.seconds

enum class PhotoAccess {
    NOT_DETERMINED,
    DENIED,

    /** The user chose "Limit Access": only the photos they picked are visible, new ones are not. */
    LIMITED,
    FULL;

    val granted: Boolean get() = this == LIMITED || this == FULL
}

/**
 * Ties photo library backup to the backup settings. When backup includes the photo library it asks
 * for access (only while the app is in front, where iOS can show the prompt), and it watches the
 * library so new photos are backed up soon after they are taken, if instant backup is on.
 */
object PhotoBackupCoordinator {

    private const val TAG = "PhotoBackup"

    private val _access = MutableStateFlow(currentAccess())
    val access: StateFlow<PhotoAccess> = _access.asStateFlow()

    private val activations = MutableStateFlow(0)
    private val libraryChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val observing = atomic(false)
    private val observer = LibraryObserver()

    fun refresh() {
        _access.value = currentAccess()
        if (_access.value.granted) observe()
    }

    /** Shows the system prompt if iOS has not asked yet; returns the access the user gave. */
    suspend fun requestAccess(): PhotoAccess {
        if (currentAccess() == PhotoAccess.NOT_DETERMINED) PhotoLibraryExporter.requestAccess()
        refresh()
        return _access.value
    }

    private var scope: CoroutineScope? = null

    /** Starts a backup run now, outliving the screen that asked for it. */
    fun backUpSoon() {
        scope?.launch { backUpNow() }
    }

    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope) {
        this.scope = scope
        refresh()
        scope.launch {
            runCatching { moveCameraFolder() }
                .onFailure { SafeLog.w(TAG, "Could not update the photo library folder", it) }
            runCatching { mergeCameraFolders() }
                .onFailure { SafeLog.w(TAG, "Could not merge duplicate camera folders", it) }
        }
        scope.launch {
            combine(wanted(), activations) { wanted, _ -> wanted }.collectLatest { wanted ->
                refresh()
                if (!wanted || _access.value != PhotoAccess.NOT_DETERMINED) return@collectLatest
                if (!isAppActive()) return@collectLatest
                if (requestAccess().granted) backUpNow()
            }
        }
        scope.launch {
            libraryChanges.debounce(3.seconds).collect {
                refresh()
                val prefs = KoinPlatform.getKoin().get<SettingsRepository>().preferences.first()
                if (prefs.instantBackupEnabled && wanted().first()) backUpNow()
            }
        }
    }

    /** Called each time the app comes to the foreground. */
    fun onBecameActive() {
        refresh()
        activations.value++
    }

    /** Whether backup is on and includes the photo library. */
    internal fun wanted(): Flow<Boolean> {
        val koin = KoinPlatform.getKoin()
        val folder = PhotoLibraryExporter.cameraDir.toString()
        return combine(
            koin.get<SettingsRepository>().preferences,
            koin.get<ChannelRepository>().observeChannels()
        ) { prefs, channels ->
            prefs.autoBackupEnabled &&
                    channels.firstOrNull { it.chatId == prefs.storageChatId }
                        ?.backupFolders.orEmpty().contains(folder)
        }.distinctUntilChanged()
    }

    /**
     * iOS can move the app's container between installs and updates. Backup folders hold absolute
     * paths, so one saved before the move points nowhere; point it at the current camera folder.
     */
    private suspend fun moveCameraFolder() {
        val channels = KoinPlatform.getKoin().get<ChannelRepository>()
        val current = PhotoLibraryExporter.cameraDir.toString()
        for (channel in channels.observeChannels().first()) {
            val folders = channel.backupFolders
            val stale = folders.filter { it != current && PhotoLibraryExporter.isCameraFolder(it) }
            if (stale.isEmpty()) continue
            SafeLog.d(TAG, "Photo library folder moved, updating ${channel.chatId}")
            channels.setBackupFolders(channel.chatId, folders - stale.toSet() + current)
        }
    }

    /**
     * Before the path fix, every reinstall's container UUID made a fresh, differently-parented
     * "Camera" folder instead of reusing the old one, so several can exist for one channel. Folds
     * them, and anything they hold, into the one the camera folder now resolves to.
     */
    private suspend fun mergeCameraFolders() {
        val koin = KoinPlatform.getKoin()
        val folderDao = koin.get<FolderDao>()
        val fileDao = koin.get<FileDao>()
        val tombstoneDao = koin.get<FolderTombstoneDao>()
        val folderPathResolver = koin.get<FolderPathResolver>()
        val database = koin.get<TeleDriveDatabase>()
        val channels = koin.get<ChannelRepository>()
        val cameraName = PhotoLibraryExporter.cameraDir.name
        for (channel in channels.observeChannels().first()) {
            val chatId = channel.chatId
            val duplicates = folderDao.allFolders(chatId)
                .filter { it.trashedAt == null && it.name.equals(cameraName, ignoreCase = true) }
            if (duplicates.size <= 1) continue
            val survivorId = folderPathResolver.resolveOrCreate(cameraName, chatId = chatId)
                ?: continue
            val now = currentTimeMillis()
            database.inImmediateTransaction {
                duplicates.filter { it.id != survivorId }.forEach { loser ->
                    fileDao.moveAllBetweenFolders(loser.id, survivorId)
                    fileDao.retargetTrashedBetweenFolders(loser.id, survivorId)
                    folderDao.reparentChildren(loser.id, survivorId, now)
                    folderDao.retargetTrashedChildren(loser.id, survivorId, now)
                    tombstoneDao.upsert(listOf(FolderTombstoneEntity(loser.id, chatId, now)))
                    folderDao.delete(loser.id)
                }
                folderDao.markPendingPublish()
            }
            SafeLog.d(TAG, "Merged ${duplicates.size - 1} duplicate camera folders for $chatId")
        }
    }

    private suspend fun backUpNow() {
        BackgroundTasks.withGracePeriod("photo-backup") { expired ->
            runCatching { BackgroundTasks.runWork(backup = false, isStopped = expired) }
                .onFailure { SafeLog.w(TAG, "Photo backup failed", it) }
        }
    }

    private suspend fun isAppActive(): Boolean = withContext(Dispatchers.Main) {
        UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive
    }

    private fun observe() {
        if (!observing.compareAndSet(false, true)) return
        PHPhotoLibrary.sharedPhotoLibrary().registerChangeObserver(observer)
    }

    private fun currentAccess(): PhotoAccess =
        when (PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite)) {
            PHAuthorizationStatusNotDetermined -> PhotoAccess.NOT_DETERMINED
            PHAuthorizationStatusAuthorized -> PhotoAccess.FULL
            PHAuthorizationStatusLimited -> PhotoAccess.LIMITED
            else -> PhotoAccess.DENIED
        }

    /** Fires for new photos, and in limited mode also when the user changes the selection. */
    private class LibraryObserver : NSObject(), PHPhotoLibraryChangeObserverProtocol {
        override fun photoLibraryDidChange(changeInstance: PHChange) {
            libraryChanges.tryEmit(Unit)
        }
    }
}
