package app.lumaia.gimbal

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import app.lumaia.core.gimbal.toHex
import java.util.UUID
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One GATT connection with a strictly serial operation queue (Android allows a single outstanding
 * GATT operation). Motion frames are coalesced: if a newer motion frame arrives while an older one
 * is still waiting, the older one is dropped, so commands never pile up behind a slow link.
 *
 * This class only transports bytes. It never decides what to send.
 */
@SuppressLint("MissingPermission")
class GattSession(private val context: Context, private val log: BleLog) {
    enum class State { IDLE, CONNECTING, DISCOVERING, READY, DISCONNECTED, FAILED }

    sealed interface Event {
        data class Notification(val uuid: UUID, val value: ByteArray) : Event
        data class Read(val uuid: UUID, val value: ByteArray?, val status: Int) : Event
    }

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state
    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<Event> = _events
    @Volatile var lastStatus: Int = 0; private set
    @Volatile var mtu: Int = 23; private set
    @Volatile var gatt: BluetoothGatt? = null; private set
    @Volatile var deviceName: String? = null; private set

    private val thread = HandlerThread("lumaia-gatt").apply { start() }
    private val handler = Handler(thread.looper)

    private class Op(val label: String, val motion: Boolean, val run: (BluetoothGatt) -> Boolean)
    private val queue = ArrayDeque<Op>()
    private var busy: Op? = null
    private val timeout = Runnable { busy?.let { log.w("GATT op timeout: ${it.label}") }; busy = null; next() }

    fun connect(address: String, requestMtu: Int = 185) {
        handler.post {
            closeLocked()
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (adapter == null || !adapter.isEnabled) { log.e("Bluetooth is off"); _state.value = State.FAILED; return@post }
            val device: BluetoothDevice = runCatching { adapter.getRemoteDevice(address) }.getOrElse {
                log.e("bad address $address"); _state.value = State.FAILED; return@post
            }
            deviceName = runCatching { device.name }.getOrNull()
            wantedMtu = requestMtu
            _state.value = State.CONNECTING
            log.i("connecting to $address (${deviceName ?: "?"})")
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE, 0, handler)
        }
    }

    fun disconnect() = handler.post {
        log.i("disconnect requested")
        closeLocked()
        _state.value = State.DISCONNECTED
    }

    fun release() { disconnect(); handler.post { thread.quitSafely() } }

    private var wantedMtu = 185
    /** Android 15 reported onMtuChanged twice per link; a second discoverServices() doubled the service list. */
    private var discoveryStarted = false
    private val discoveryFallback = Runnable { gatt?.let { startDiscovery(it) } }

    private fun startDiscovery(g: BluetoothGatt) {
        handler.removeCallbacks(discoveryFallback)
        if (discoveryStarted || g !== gatt || _state.value != State.DISCOVERING) return
        discoveryStarted = true
        if (!g.discoverServices()) { log.e("discoverServices failed to start"); _state.value = State.FAILED }
    }

    private fun closeLocked() {
        handler.removeCallbacks(timeout); handler.removeCallbacks(discoveryFallback)
        discoveryStarted = false
        queue.clear(); busy = null
        gatt?.let { g -> runCatching { g.disconnect() }; runCatching { g.close() } }
        gatt = null
        mtu = 23
    }

    // ------------------------------------------------------------------ queue

    private fun enqueue(op: Op) = handler.post {
        if (op.motion) queue.removeAll { it.motion }   // keep only the newest motion command
        queue.addLast(op)
        if (busy == null) next()
    }

    private fun next() {
        handler.removeCallbacks(timeout)
        val g = gatt ?: run { queue.clear(); busy = null; return }
        while (true) {
            val op = queue.removeFirstOrNull() ?: run { busy = null; return }
            busy = op
            val started = runCatching { op.run(g) }.getOrElse { log.e("${op.label}: $it"); false }
            if (started) { handler.postDelayed(timeout, 2000); return }
            log.w("GATT op not started: ${op.label}")
        }
    }

    private fun complete() = handler.post { busy = null; next() }

    fun characteristic(service: UUID, ch: UUID): BluetoothGattCharacteristic? = gatt?.getService(service)?.getCharacteristic(ch)

    @Suppress("DEPRECATION")
    fun write(service: UUID, ch: UUID, value: ByteArray, noResponse: Boolean, motion: Boolean = false, label: String = "write") =
        enqueue(Op("$label ${value.toHex()}", motion) { g ->
            val c = g.getService(service)?.getCharacteristic(ch) ?: return@Op false
            val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
            else { c.writeType = type; c.value = value; g.writeCharacteristic(c) }
        })

    fun read(service: UUID, ch: UUID) = enqueue(Op("read $ch", false) { g ->
        val c = g.getService(service)?.getCharacteristic(ch) ?: return@Op false
        g.readCharacteristic(c)
    })

    /** Subscribes to notifications (or indications) – listening only, nothing is written to the device's characteristics. */
    @Suppress("DEPRECATION")
    fun subscribe(service: UUID, ch: UUID) = enqueue(Op("subscribe $ch", false) { g ->
        val c = g.getService(service)?.getCharacteristic(ch) ?: return@Op false
        if (!g.setCharacteristicNotification(c, true)) return@Op false
        val cccd = c.getDescriptor(CCCD) ?: return@Op false
        val v = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, v) == BluetoothStatusCodes.SUCCESS
        else { cccd.value = v; g.writeDescriptor(cccd) }
    })

    // ------------------------------------------------------------------ callbacks

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            lastStatus = status
            if (g !== gatt) { runCatching { g.close() }; return }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                log.i("connected (status $status), requesting MTU $wantedMtu")
                _state.value = State.DISCOVERING
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                discoveryStarted = false
                if (g.requestMtu(wantedMtu)) handler.postDelayed(discoveryFallback, 1500) else startDiscovery(g)
            } else {
                log.w("disconnected (status $status, state $newState)")
                closeLocked()
                _state.value = if (status == BluetoothGatt.GATT_SUCCESS) State.DISCONNECTED else State.FAILED
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (g !== gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
            if (discoveryStarted) return   // repeated MTU callback of the same link
            log.i("MTU $newMtu (status $status)")
            startDiscovery(g)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt || _state.value != State.DISCOVERING) return
            log.i("services discovered (status $status): ${g.services.size}")
            _state.value = if (status == BluetoothGatt.GATT_SUCCESS) State.READY else State.FAILED
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) log.w("write ${c.uuid} status $status")
            complete()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            log.i("descriptor ${d.characteristic.uuid}/${d.uuid} status $status")
            complete()
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            _events.tryEmit(Event.Read(c.uuid, value, status)); complete()
        }

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= 33) return
            _events.tryEmit(Event.Read(c.uuid, c.value, status)); complete()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            _events.tryEmit(Event.Notification(c.uuid, value))
        }

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return   // the framework calls both on 33+
            _events.tryEmit(Event.Notification(c.uuid, c.value ?: return))
        }
    }

    companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
