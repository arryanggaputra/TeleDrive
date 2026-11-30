package com.drdisagree.teledrive.ios.power

import com.drdisagree.teledrive.core.power.PowerMonitor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryState
import platform.UIKit.UIDeviceBatteryStateDidChangeNotification

class IosPowerMonitor : PowerMonitor {

    init {
        UIDevice.currentDevice.batteryMonitoringEnabled = true
    }

    override val charging: Flow<Boolean> = callbackFlow {
        trySend(isCharging())
        val observer = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIDeviceBatteryStateDidChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { _ -> trySend(isCharging()) }
        awaitClose { NSNotificationCenter.defaultCenter.removeObserver(observer) }
    }.distinctUntilChanged()

    override fun isCharging(): Boolean = when (UIDevice.currentDevice.batteryState) {
        UIDeviceBatteryState.UIDeviceBatteryStateCharging,
        UIDeviceBatteryState.UIDeviceBatteryStateFull -> true

        // The simulator reports an unknown state; treat it like a plugged-in desktop.
        UIDeviceBatteryState.UIDeviceBatteryStateUnknown -> true
        else -> false
    }
}
