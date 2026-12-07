package com.drdisagree.teledrive.ios.files

import com.drdisagree.teledrive.core.common.AppResult
import com.drdisagree.teledrive.core.dispatchers.DispatcherProvider
import com.drdisagree.teledrive.core.files.SpaceCleanupScheduler
import com.drdisagree.teledrive.domain.repository.FileRepository
import com.drdisagree.teledrive.ios.background.BackgroundTasks
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Frees space in passes until a pass deletes nothing. Leaving the app keeps it going for the
 * usual grace period; what is left is picked up the next time the user asks.
 */
class IosSpaceCleanupScheduler(
    private val fileRepository: FileRepository,
    dispatchers: DispatcherProvider
) : SpaceCleanupScheduler {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val running = atomic(false)

    override fun freeUpSpace() {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                BackgroundTasks.withGracePeriod("free-up-space") { expired ->
                    while (!expired()) {
                        val result = fileRepository.freeUpSpace()
                        if (result !is AppResult.Success) break
                        if (result.value.deletedCount == 0) break
                    }
                }
            } finally {
                running.value = false
            }
        }
    }
}
