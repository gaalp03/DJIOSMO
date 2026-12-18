package app.lumaia.gimbal

import android.content.Context
import app.lumaia.core.gimbal.DumlStreamParser
import app.lumaia.core.gimbal.OsmoMobileProtocol
import app.lumaia.core.gimbal.OsmoMobileProtocol.RotationMode
import app.lumaia.core.gimbal.WriteGate
import app.lumaia.core.gimbal.toHex
import app.lumaia.core.model.GimbalCaps
import app.lumaia.core.motion.Attitude
import app.lumaia.core.motion.GimbalDriver
import app.lumaia.core.motion.GimbalLink
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * User-adjustable calibration of the UNVERIFIED parts of the public protocol description.
 *
 * @param speedUnitsPerDps protocol speed units per degree/second. The public reverse-engineering
 *        notes do not state the unit; the default assumes 0.1 °/s like the angle fields. Verify with
 *        the diagnostic app before relying on it.
 * @param maxProtocolSpeed hard clamp of the speed value sent (default: the magnitude used in the
 *        public example frame).
 * @param attitudeVerified the user confirmed in the diagnostic app that the candidate attitude
 *        decoder follows the real gimbal angles; only then is it used as position feedback.
 */
data class OsmoTuning(
    val speedUnitsPerDps: Float = 10f,
    val maxProtocolSpeed: Int = 1500,
    val attitudeVerified: Boolean = false,
)

/**
 * EXPERIMENTAL driver for DJI Osmo Mobile gimbals over BLE.
 *
 * Uses only the frame layout published by the MIT-licensed om-research project
 * (github.com/alkersan/om-research), which was tested by its author on OM2/OM3/OM4 – NOT on the
 * Osmo Mobile SE. Nothing here is endorsed by DJI. The driver never sends anything until the
 * protocol service is found, and the motion engine only uses it after an explicit user "arm".
 *
 * Listen-only by default ([WriteGate]): after connecting it only subscribes to notifications (the
 * standard CCCD descriptor write) and decodes what the gimbal sends. Movement frames are refused
 * until [motionAllowed] is set by an explicit arm, and a stop is written only if movement was sent.
 */
class OsmoMobileBleDriver(
    context: Context,
    private val log: BleLog,
    tuning: OsmoTuning = OsmoTuning(),
) : GimbalDriver {
    override val id = "osmo_ble_experimental"
    override val displayName = "DJI Osmo Mobile – BLE (experimental)"
    override val experimental = true

    @Volatile var tuning: OsmoTuning = tuning
        set(value) { field = value; _caps.value = capsFor(value) }

    private val _caps = MutableStateFlow(capsFor(tuning))
    override val caps: GimbalCaps get() = _caps.value

    val session = GattSession(context, log)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _link = MutableStateFlow(GimbalLink.DISCONNECTED)
    override val link: StateFlow<GimbalLink> = _link
    private val _attitude = MutableStateFlow<Attitude?>(null)
    override val attitude: StateFlow<Attitude?> = _attitude
    private val _candidateAttitude = MutableStateFlow<Attitude?>(null)
    /** Decoded with the UNVERIFIED attitude hypothesis – for the verification screen only. */
    val candidateAttitude: StateFlow<Attitude?> = _candidateAttitude
    private val _battery = MutableStateFlow<OsmoMobileProtocol.Battery?>(null)
    val battery: StateFlow<OsmoMobileProtocol.Battery?> = _battery
    private val _report = MutableStateFlow<GattReport?>(null)
    val report: StateFlow<GattReport?> = _report
    private val _stats = MutableStateFlow(NotifyStats())
    val stats: StateFlow<NotifyStats> = _stats
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    @Volatile var address: String? = null; private set
    val deviceName: String? get() = session.deviceName

    private val gate = WriteGate()
    private val _writes = MutableStateFlow(WriteGate.Counts())
    /** Protocol frames written to / held back from the gimbal since the app started. */
    val writes: StateFlow<WriteGate.Counts> = _writes

    /** Movement frames pass only while true. Set by an explicit arm; cleared on every (re)connection. */
    var motionAllowed: Boolean
        get() = gate.motionAllowed
        set(value) {
            if (gate.motionAllowed == value) return
            gate.motionAllowed = value
            log.i(if (value) "motion frames ALLOWED (armed)" else "listen-only (motion frames blocked)")
        }

    private val parser = DumlStreamParser()
    private var reconnects = 0
    @Volatile private var userDisconnect = false
    @Volatile private var connectStartedMs = 0L

    init {
        scope.launch {
            session.state.collect { st ->
                when (st) {
                    GattSession.State.CONNECTING, GattSession.State.DISCOVERING -> _link.value = GimbalLink.CONNECTING
                    GattSession.State.READY -> onReady()
                    GattSession.State.DISCONNECTED, GattSession.State.FAILED -> onLost(st)
                    GattSession.State.IDLE -> Unit
                }
            }
        }
        scope.launch {
            session.events.collect { ev ->
                if (ev is GattSession.Event.Notification && ev.uuid == NOTIFY) onNotify(ev.value)
            }
        }
    }

    fun connect(address: String) {
        motionAllowed = false
        val st = session.state.value
        val busy = st == GattSession.State.READY || st == GattSession.State.DISCOVERING ||
            (st == GattSession.State.CONNECTING && System.currentTimeMillis() - connectStartedMs < 10_000)
        if (address == this.address && busy) { log.i("already connected/connecting to $address – request ignored"); return }
        connectStartedMs = System.currentTimeMillis()
        userDisconnect = false; reconnects = 0
        this.address = address
        _message.value = null
        session.connect(address)
    }

    fun disconnect() {
        userDisconnect = true
        stop()
        session.disconnect()
        _link.value = GimbalLink.DISCONNECTED
    }

    fun release() { disconnect(); session.release(); scope.cancel() }

    private fun onReady() {
        val g = session.gatt ?: return
        val r = GattReport.from(g, address ?: "?", session.deviceName, session.mtu)
        _report.value = r
        log.i("GATT report:\n" + r.toText())
        if (r.verdict != ProtocolVerdict.CANDIDATE) {
            _message.value = "protocol_not_found"
            _link.value = GimbalLink.FAULT
            log.w("Osmo protocol characteristics not found – the driver stays passive.")
            return
        }
        gate.linkReset()
        session.subscribe(SERVICE, NOTIFY)
        log.i("listen-only: subscribed to notifications, no command frame is sent until motion is armed")
        reconnects = 0
        _link.value = GimbalLink.CONNECTED
    }

    private fun onLost(st: GattSession.State) {
        gate.linkReset()
        _attitude.value = null
        if (userDisconnect) { _link.value = GimbalLink.DISCONNECTED; return }
        val addr = address
        if (addr != null && reconnects < 3 && _link.value != GimbalLink.FAULT) {
            reconnects++
            _link.value = GimbalLink.CONNECTING
            log.w("link lost ($st) – reconnect attempt $reconnects")
            scope.launch { kotlinx.coroutines.delay(800L * reconnects); if (!userDisconnect) session.connect(addr) }
        } else if (_link.value != GimbalLink.FAULT) {
            _link.value = GimbalLink.DISCONNECTED
        }
    }

    private fun onNotify(chunk: ByteArray) {
        val packets = parser.feed(chunk)
        _stats.value = _stats.value.add(chunk, packets)
        for (p in packets) {
            if (!p.crcOk) continue
            OsmoMobileProtocol.parseBattery(p)?.let { _battery.value = it }
            OsmoMobileProtocol.parseAttitudeCandidate(p, System.currentTimeMillis())?.let { a ->
                _candidateAttitude.value = a
                if (tuning.attitudeVerified) _attitude.value = a
            }
        }
    }

    // ------------------------------------------------------------------ motion

    private fun send(frame: ByteArray, motion: Boolean, label: String, kind: WriteGate.Kind = WriteGate.Kind.MOTION): Boolean {
        if (_link.value != GimbalLink.CONNECTED) return false
        val r = _report.value ?: return false
        val allowed = gate.tryWrite(kind)
        _writes.value = gate.counts()
        if (!allowed) {
            if (kind == WriteGate.Kind.MOTION) log.w("listen-only: '$label' frame blocked (not armed)")
            else log.i("listen-only: stop not sent – no movement frame was sent on this link")
            return false
        }
        for (part in OsmoMobileProtocol.chunk(frame, session.mtu))
            session.write(SERVICE, WRITE, part, noResponse = r.writeNoResponse, motion = motion, label = label)
        return true
    }

    override fun sendSpeed(yawDps: Float, pitchDps: Float, rollDps: Float, windowMs: Int): Boolean {
        val t = tuning
        fun units(dps: Float) = (dps * t.speedUnitsPerDps).roundToInt().coerceIn(-t.maxProtocolSpeed, t.maxProtocolSpeed)
        val time = (windowMs / 100).coerceIn(1, OsmoMobileProtocol.MAX_TIME_TENTHS)
        return send(OsmoMobileProtocol.rotateFrame(units(yawDps), units(rollDps), units(pitchDps), RotationMode.SPEED, time), true, "speed")
    }

    override fun sendAbsolute(yaw: Float, pitch: Float, roll: Float, durationMs: Int): Boolean =
        send(angleFrame(yaw, pitch, roll, durationMs, RotationMode.ABSOLUTE), false, "abs")

    override fun sendRelative(yaw: Float, pitch: Float, roll: Float, durationMs: Int): Boolean =
        send(angleFrame(yaw, pitch, roll, durationMs, RotationMode.RELATIVE), false, "rel")

    override fun stop(): Boolean {
        val ok = send(OsmoMobileProtocol.rotateFrame(0, 0, 0, RotationMode.SPEED, 1), true, "stop", WriteGate.Kind.STOP)
        if (ok) log.i("stop sent")
        return ok
    }

    private fun angleFrame(yaw: Float, pitch: Float, roll: Float, durationMs: Int, mode: RotationMode): ByteArray {
        val time = (durationMs / 100).coerceIn(1, OsmoMobileProtocol.MAX_TIME_TENTHS)
        fun tenths(deg: Float) = (deg * 10f).roundToInt()
        return OsmoMobileProtocol.rotateFrame(tenths(yaw), tenths(roll), tenths(pitch), mode, time)
    }

    /** Last frame sent, for the diagnostic display. */
    fun describeSpeedFrame(yawDps: Float, pitchDps: Float): String {
        val t = tuning
        fun units(dps: Float) = (dps * t.speedUnitsPerDps).roundToInt().coerceIn(-t.maxProtocolSpeed, t.maxProtocolSpeed)
        return OsmoMobileProtocol.rotateFrame(units(yawDps), 0, units(pitchDps), RotationMode.SPEED, 3).toHex()
    }

    companion object {
        val SERVICE: UUID = UUID.fromString(OsmoMobileProtocol.SERVICE_UUID)
        val NOTIFY: UUID = UUID.fromString(OsmoMobileProtocol.NOTIFY_UUID)
        val WRITE: UUID = UUID.fromString(OsmoMobileProtocol.WRITE_UUID)

        fun capsFor(t: OsmoTuning) = GimbalCaps(
            speed = true, absolute = true, relative = true, attitudeFeedback = t.attitudeVerified,
            recenter = true, orientationSwitch = false, horizonAdjust = true,
        )

    }
}
