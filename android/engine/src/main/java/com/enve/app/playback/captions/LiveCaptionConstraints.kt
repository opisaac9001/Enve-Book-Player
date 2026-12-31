package com.enve.app.playback.captions

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.enve.engine.playback.LiveCaptionPause
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

private const val CHECK_INTERVAL_MS = 15_000L

@Singleton
class LiveCaptionConstraints @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    val pause: Flow<LiveCaptionPause?> = flow {
        while (true) {
            emit(current())
            delay(CHECK_INTERVAL_MS)
        }
    }.distinctUntilChanged()

    private fun current(): LiveCaptionPause? {
        val power = context.getSystemService(PowerManager::class.java)
        val battery = context.getSystemService(BatteryManager::class.java)
        val throttled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        return captionPause(
            powerSave = power.isPowerSaveMode,
            thermalThrottled = throttled,
            batteryPercent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 },
            charging = battery.isCharging,
        )
    }
}
