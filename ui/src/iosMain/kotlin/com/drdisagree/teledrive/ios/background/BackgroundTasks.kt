package com.drdisagree.teledrive.ios.background

import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.common.SafeLog
import com.drdisagree.teledrive.core.dispatchers.ioDispatcher
import com.drdisagree.teledrive.core.telegram.TelegramAuthState
import com.drdisagree.teledrive.core.transfer.TransferQueueDrainer
import com.drdisagree.teledrive.data.local.dao.FileDao
import com.drdisagree.teledrive.domain.model.BackupTrigger
import com.drdisagree.teledrive.domain.repository.BackupRepository
import com.drdisagree.teledrive.domain.repository.CacheRepository
import com.drdisagree.teledrive.domain.repository.SettingsRepository
import com.drdisagree.teledrive.domain.repository.SyncRepository
import com.drdisagree.teledrive.domain.repository.TelegramAuthRepository
import com.drdisagree.teledrive.domain.repository.TrashRepository
import com.drdisagree.teledrive.ios.photos.PhotoLibraryExporter
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatform
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGProcessingTaskRequest
import platform.BackgroundTasks.BGTask
import platform.BackgroundTasks.BGTaskScheduler
import platform.Foundation.NSDate
import platform.Foundation.NSUserDefaults
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskInvalid

/**
 * iOS runs background work only when it chooses to. A processing task does the backup when the
 * device is idle (and charging, if asked); an app refresh task exports new photos and drains the
 * queue in short bursts. Both identifiers must be listed under BGTaskSchedulerPermittedIdentifiers.
 */
object BackgroundTasks {

    const val BACKUP_TASK = "com.drdisagree.teledrive.backup"
    const val REFRESH_TASK = "com.drdisagree.teledrive.refresh"

    private const val TAG = "BackgroundTasks"
    private const val KEY_ENABLED = "bg.backupEnabled"
    private const val KEY_INTERVAL = "bg.backupIntervalHours"
    private const val KEY_WIFI = "bg.wifiOnly"
    private const val KEY_CHARGING = "bg.chargingOnly"
    private const val REFRESH_INTERVAL_SECONDS = 30.0 * 60
    private const val AUTH_TIMEOUT_MS = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val defaults get() = NSUserDefaults.standardUserDefaults
    private val running = atomic(false)

    /** Must run before the app finishes launching, so the Swift app delegate calls it first. */
    fun register() {
        val scheduler = BGTaskScheduler.sharedScheduler
        scheduler.registerForTaskWithIdentifier(BACKUP_TASK, usingQueue = null) { task ->
            task?.let { handle(it, backup = true) }
        }
        scheduler.registerForTaskWithIdentifier(REFRESH_TASK, usingQueue = null) { task ->
            task?.let { handle(it, backup = false) }
        }
    }

    fun configure(
        backupEnabled: Boolean,
        backupIntervalHours: Int,
        wifiOnly: Boolean,
        chargingOnly: Boolean
    ) {
        defaults.setBool(backupEnabled, KEY_ENABLED)
        defaults.setInteger(backupIntervalHours.coerceAtLeast(1).toLong(), KEY_INTERVAL)
        defaults.setBool(wifiOnly, KEY_WIFI)
        defaults.setBool(chargingOnly, KEY_CHARGING)
        reschedule()
    }

    fun reschedule() {
        val scheduler = BGTaskScheduler.sharedScheduler
        if (!defaults.boolForKey(KEY_ENABLED)) {
            scheduler.cancelTaskRequestWithIdentifier(BACKUP_TASK)
            scheduler.cancelTaskRequestWithIdentifier(REFRESH_TASK)
            return
        }
        scheduleBackup(
            chargingOnly = defaults.boolForKey(KEY_CHARGING),
            wifiOnly = defaults.boolForKey(KEY_WIFI),
            afterSeconds = defaults.integerForKey(KEY_INTERVAL).coerceAtLeast(1) * 3600.0
        )
        val refresh = BGAppRefreshTaskRequest(identifier = REFRESH_TASK).apply {
            earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(REFRESH_INTERVAL_SECONDS)
        }
        submit(refresh)
    }

    fun scheduleBackup(chargingOnly: Boolean, wifiOnly: Boolean, afterSeconds: Double) {
        val request = BGProcessingTaskRequest(identifier = BACKUP_TASK).apply {
            requiresNetworkConnectivity = true
            requiresExternalPower = chargingOnly
            earliestBeginDate = NSDate.dateWithTimeIntervalSinceNow(afterSeconds)
        }
        // BGProcessingTask has no Wi-Fi constraint; the drainer's metered check enforces it.
        if (wifiOnly) SafeLog.d(TAG, "Backup limited to unmetered networks by the queue")
        submit(request)
    }

    private fun submit(request: platform.BackgroundTasks.BGTaskRequest) {
        runCatching { BGTaskScheduler.sharedScheduler.submitTaskRequest(request, error = null) }
            .onFailure { SafeLog.w(TAG, "Could not schedule ${request.identifier}", it) }
    }

    private fun handle(task: BGTask, backup: Boolean) {
        reschedule()
        val expired = atomic(false)
        val job = scope.launch {
            val ok = runCatching { runWork(backup = backup, isStopped = { expired.value }) }
                .onFailure { SafeLog.e(TAG, "Background work failed", it) }
                .getOrDefault(false)
            task.setTaskCompletedWithSuccess(ok)
        }
        task.expirationHandler = {
            expired.value = true
            job.cancel()
            task.setTaskCompletedWithSuccess(false)
        }
    }

    /**
     * Exports new photos, runs a backup scan and drains the queue. Shared by the background tasks
     * and app activation; only one run happens at a time.
     */
    suspend fun runWork(backup: Boolean, isStopped: () -> Boolean): Boolean {
        if (!running.compareAndSet(false, true)) return true
        try {
            val koin = KoinPlatform.getKoin()
            val settings = koin.get<SettingsRepository>().preferences.first()
            val auth = koin.get<TelegramAuthRepository>()
            val started = auth.startFromStoredCredentials()
            if (started is AppResult.Failure || started.getOrNull() != true) return true
            val ready = withTimeoutOrNull(AUTH_TIMEOUT_MS.milliseconds) {
                auth.authState.first { it == TelegramAuthState.Ready }
            } != null
            if (!ready) return false

            if (!isStopped()) {
                runCatching { koin.get<SyncRepository>().incrementalSync() }
                    .onFailure { SafeLog.w(TAG, "Background sync failed", it) }
            }
            if (settings.autoBackupEnabled) {
                // The scan copies new library photos first (PhotoLibrarySourcePreparer).
                if (!isStopped()) koin.get<BackupRepository>().startBackup(
                    if (backup) BackupTrigger.SCHEDULED else BackupTrigger.AUTOMATIC
                )
            }
            if (!isStopped()) {
                koin.get<TransferQueueDrainer>().drain(isStopped = isStopped, onTerminalFailure = { })
            }
            PhotoLibraryExporter.pruneBackedUp(koin.get<FileDao>(), settings.storageChatId)
            if (backup && !isStopped()) {
                runCatching {
                    koin.get<CacheRepository>().enforceLimit(settings.maxCacheSizeMb.toLong() * 1024 * 1024)
                }
                if (settings.trashAutoClearDays > 0) {
                    runCatching { koin.get<TrashRepository>().clearExpired(settings.trashAutoClearDays) }
                }
            }
            return true
        } finally {
            running.value = false
        }
    }

    /** Runs [block] holding a UIKit background assertion, so leaving the app does not cut it off. */
    suspend fun <T> withGracePeriod(name: String, block: suspend (expired: () -> Boolean) -> T): T {
        val expired = atomic(false)
        val application = UIApplication.sharedApplication
        var identifier = UIBackgroundTaskInvalid
        identifier = application.beginBackgroundTaskWithName(name) {
            expired.value = true
            application.endBackgroundTask(identifier)
            identifier = UIBackgroundTaskInvalid
        }
        try {
            return block { expired.value }
        } finally {
            if (identifier != UIBackgroundTaskInvalid) application.endBackgroundTask(identifier)
        }
    }
}
