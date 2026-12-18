package app.lumaia.gimbal

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import app.lumaia.core.gimbal.OsmoMobileProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ScanHit(
    val address: String,
    val name: String?,
    val rssi: Int,
    val serviceUuids: List<String>,
    val manufacturerIds: List<Int>,
    val connectable: Boolean,
    val lastSeenMs: Long,
) {
    /** The advertisement carries the Osmo protocol service UUID (FFF0). */
    val advertisesOsmoService: Boolean
        get() = serviceUuids.any { it.equals(OsmoMobileProtocol.SERVICE_UUID, true) }

    /** Heuristic only: name looks like a DJI Osmo Mobile or the protocol service is advertised. */
    val likelyOsmo: Boolean
        get() = advertisesOsmoService ||
            (name ?: "").let { n -> n.startsWith("OM", true) || n.contains("osmo", true) || n.contains("dji", true) }
}

/** BLE scanner that lists every advertising device (no filters, so nothing is hidden from diagnostics). */
@SuppressLint("MissingPermission")
class BleScanner(private val context: Context, private val log: BleLog) {
    private val _hits = MutableStateFlow<List<ScanHit>>(emptyList())
    val hits: StateFlow<List<ScanHit>> = _hits
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val main = Handler(Looper.getMainLooper())
    private val map = LinkedHashMap<String, ScanHit>()

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = record(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::record)
        override fun onScanFailed(errorCode: Int) {
            _error.value = "scan_failed_$errorCode"; _scanning.value = false
            log.e("BLE scan failed: $errorCode")
        }
    }

    private fun record(r: ScanResult) {
        val rec = r.scanRecord
        val manu = ArrayList<Int>()
        rec?.manufacturerSpecificData?.let { sa -> for (i in 0 until sa.size()) manu += sa.keyAt(i) }
        val hit = ScanHit(
            address = r.device.address,
            name = rec?.deviceName ?: runCatching { r.device.name }.getOrNull(),
            rssi = r.rssi,
            serviceUuids = rec?.serviceUuids?.map { it.uuid.toString() } ?: emptyList(),
            manufacturerIds = manu,
            connectable = r.isConnectable,
            lastSeenMs = System.currentTimeMillis(),
        )
        synchronized(map) {
            val isNew = hit.address !in map
            map[hit.address] = hit
            if (isNew) log.i("found ${hit.address} name=${hit.name} rssi=${hit.rssi} services=${hit.serviceUuids} manuf=${hit.manufacturerIds.map { "0x%04x".format(it) }}")
            _hits.value = map.values.sortedWith(compareByDescending<ScanHit> { it.likelyOsmo }.thenByDescending { it.rssi })
        }
    }

    fun start(durationMs: Long = 15_000): Boolean {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) { _error.value = "bluetooth_off"; return false }
        if (!BlePermissions.granted(context)) { _error.value = "no_permission"; return false }
        stop()
        synchronized(map) { map.clear(); _hits.value = emptyList() }
        _error.value = null
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        return runCatching { scanner.startScan(null, settings, callback) }
            .onSuccess { _scanning.value = true; log.i("BLE scan started"); main.postDelayed({ stop() }, durationMs) }
            .onFailure { _error.value = it.message; log.e("startScan: $it") }
            .isSuccess
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        if (!_scanning.value) return
        val scanner = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.bluetoothLeScanner
        runCatching { scanner?.stopScan(callback) }
        _scanning.value = false
        log.i("BLE scan stopped")
    }
}
