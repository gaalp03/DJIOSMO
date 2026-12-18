package app.lumaia.camera

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import app.lumaia.core.model.DeviceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Battery, temperature, thermal throttling state and free storage. */
class DeviceMonitor(private val context: Context) {
    private val _state = MutableStateFlow(DeviceState())
    val state: StateFlow<DeviceState> = _state
    private val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    /** Recording bitrate in bits/s, used for the "minutes left" estimate. */
    @Volatile var recordBitrateBps: Long = 20_000_000L

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = onBattery(i)
    }
    private val thermal = PowerManager.OnThermalStatusChangedListener { refresh() }

    fun start() {
        context.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::onBattery)
        pm.addThermalStatusListener(context.mainExecutor, thermal)
        refresh()
    }

    fun stop() {
        runCatching { context.unregisterReceiver(battery) }
        runCatching { pm.removeThermalStatusListener(thermal) }
    }

    private fun onBattery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        _state.value = _state.value.copy(
            batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else null,
            batteryTempC = if (temp != Int.MIN_VALUE) temp / 10f else null,
            charging = plugged,
        )
    }

    /** Call about once a second. */
    fun refresh() {
        val stat = runCatching { StatFs(Environment.getExternalStorageDirectory().path) }.getOrNull()
        val free = stat?.availableBytes
        val headroom = if (Build.VERSION.SDK_INT >= 30) runCatching { pm.getThermalHeadroom(10) }.getOrNull()?.takeIf { !it.isNaN() } else null
        _state.value = _state.value.copy(
            thermalStatus = pm.currentThermalStatus,
            thermalHeadroom = headroom,
            storageFreeBytes = free,
            storageTotalBytes = stat?.totalBytes,
            recordMinutesLeft = free?.let { (it * 8 / recordBitrateBps.coerceAtLeast(1) / 60).toInt() },
        )
    }

    fun setDimmed(d: Boolean) { _state.value = _state.value.copy(screenDimmed = d) }
}
