package com.drdisagree.teledrive.ios.transfer

import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.core.publish.PublishOutboxDrainer
import com.drdisagree.teledrive.core.publish.PublishScheduler
import com.drdisagree.teledrive.core.transfer.BackupResumeScheduler
import com.drdisagree.teledrive.core.transfer.DamagedUploadNotifier
import com.drdisagree.teledrive.core.transfer.DamagedUploads
import com.drdisagree.teledrive.core.transfer.MaintenanceScheduler
import com.drdisagree.teledrive.core.transfer.TransferDrainResult
import com.drdisagree.teledrive.core.transfer.TransferQueueDrainer
import com.drdisagree.teledrive.core.transfer.TransferScheduler
import com.drdisagree.teledrive.ios.background.BackgroundTasks
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Drains while the app runs. Moving to the background asks iOS for the usual grace period, so a
 * transfer in flight can finish; whatever is left resumes in the next background task or launch.
 */
class IosTransferScheduler(
    private val drainer: TransferQueueDrainer,
    dispatchers: DispatcherProvider
) : TransferScheduler {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val draining = atomic(false)
    private val requested = atomic(false)

    override fun kick(allowMetered: Boolean) {
        requested.value = true
        if (!draining.compareAndSet(false, true)) return
        scope.launch {
            BackgroundTasks.withGracePeriod("transfers") { expired ->
                try {
                    while (requested.getAndSet(false)) {
                        while (drainer.drain(
                                isStopped = { expired() },
                                onTerminalFailure = { }
                            ) == TransferDrainResult.INTERRUPTED && !expired()
                        ) {
                            delay(RETRY_DELAY_SECONDS.seconds)
                        }
                    }
                } finally {
                    draining.value = false
                }
            }
            if (requested.value) kick(allowMetered)
        }
    }

    override fun rekick(allowMetered: Boolean) {
        kick(allowMetered)
    }

    private companion object {
        const val RETRY_DELAY_SECONDS = 15
    }
}

class IosPublishScheduler(
    private val drainer: PublishOutboxDrainer,
    dispatchers: DispatcherProvider
) : PublishScheduler {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val draining = atomic(false)

    override fun kick() {
        if (!draining.compareAndSet(false, true)) return
        scope.launch {
            try {
                var attempts = 0
                while (!drainer.drain(isStopped = { false }) && attempts++ < MAX_ATTEMPTS) {
                    delay(RETRY_DELAY_SECONDS.seconds)
                }
            } finally {
                draining.value = false
            }
        }
    }

    private companion object {
        const val RETRY_DELAY_SECONDS = 30
        const val MAX_ATTEMPTS = 10
    }
}

/** iOS decides when background work runs; the next scheduled task picks up interrupted backups. */
class IosBackupResumeScheduler : BackupResumeScheduler {
    override fun resumeWhen(chargingOnly: Boolean, wifiOnly: Boolean) {
        BackgroundTasks.scheduleBackup(chargingOnly = chargingOnly, wifiOnly = wifiOnly, afterSeconds = 0.0)
    }
}

class IosMaintenanceScheduler : MaintenanceScheduler {

    override fun scheduleUpdateCheck(enabled: Boolean) {
    }

    override fun scheduleAll(
        backupEnabled: Boolean,
        backupIntervalHours: Int,
        wifiOnly: Boolean,
        chargingOnly: Boolean,
        instantBackup: Boolean,
        updateChecks: Boolean
    ) {
        BackgroundTasks.configure(
            backupEnabled = backupEnabled,
            backupIntervalHours = backupIntervalHours,
            wifiOnly = wifiOnly,
            chargingOnly = chargingOnly
        )
    }
}

class IosDamagedUploadNotifier(
    private val damagedUploads: DamagedUploads
) : DamagedUploadNotifier {
    override fun report(fileName: String) = damagedUploads.add(fileName)
}
