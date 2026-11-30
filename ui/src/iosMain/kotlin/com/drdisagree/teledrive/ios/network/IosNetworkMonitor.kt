package com.drdisagree.teledrive.ios.network

import com.drdisagree.teledrive.core.network.NetworkMonitor
import com.drdisagree.teledrive.core.network.NetworkStatus
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.dispatch_queue_create

/** Cellular and personal hotspots count as metered, as do networks in Low Data Mode. */
@OptIn(ExperimentalForeignApi::class)
class IosNetworkMonitor : NetworkMonitor {

    private val state = MutableStateFlow(NetworkStatus.UNMETERED)
    override val status: Flow<NetworkStatus> = state

    private val monitor = nw_path_monitor_create()

    init {
        nw_path_monitor_set_update_handler(monitor) { path ->
            state.value = when {
                nw_path_get_status(path) != nw_path_status_satisfied -> NetworkStatus.UNAVAILABLE
                nw_path_is_expensive(path) || nw_path_is_constrained(path) -> NetworkStatus.METERED
                else -> NetworkStatus.UNMETERED
            }
        }
        nw_path_monitor_set_queue(
            monitor,
            dispatch_queue_create("teledrive.network", null)
        )
        nw_path_monitor_start(monitor)
    }

    override fun currentStatus(): NetworkStatus = state.value
}
