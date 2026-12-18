package app.lumaia.core.gimbal

import app.lumaia.core.motion.Attitude

/**
 * Osmo Mobile BLE command frames – EXPERIMENTAL.
 *
 * Source: the MIT-licensed public research project https://github.com/alkersan/om-research
 * ("Documenting Osmo Mobile BLE protocol", tested by its author on OM2, OM3 and OM4).
 * Nothing here was invented: the frame layout, UUIDs, command ids and rotation modes are taken
 * from that project's published driver (gimbal.py / web-bluetooth/app.js). No pairing,
 * authentication or encryption is involved or bypassed.
 *
 * NOT verified on the DJI Osmo Mobile SE. The diagnostic app checks whether the OM SE exposes the
 * same GATT service and lets the owner run a guarded low-speed motor test.
 */
object OsmoMobileProtocol {
    const val SERVICE_UUID = "0000fff0-0000-1000-8000-00805f9b34fb"
    const val NOTIFY_UUID = "0000fff4-0000-1000-8000-00805f9b34fb"
    const val WRITE_UUID = "0000fff5-0000-1000-8000-00805f9b34fb"

    /** Values of the "mode" byte (om-research RotationMode). */
    enum class RotationMode(val code: Int) { RELATIVE(0x04), ABSOLUTE(0x05), SPEED(0x80) }

    // Fixed header fields used by the om-research driver.
    private const val SENDER = 0x02
    private const val RECEIVER = 0x04
    private const val SEQ = 0x0001
    private const val ATTRIBUTES = 0x00
    const val CMD_SET_GIMBAL = 0x04
    const val CMD_ROTATE_SPEED = 0x0C
    const val CMD_ROTATE_ANGLE = 0x14

    /** Push packets documented by om-research (battery). */
    const val CMD_SET_BATTERY = 0x05
    const val CMD_BATTERY = 0x06

    /** Max value of the time byte (0.1 s units). */
    const val MAX_TIME_TENTHS = 255

    /**
     * Builds a rotate frame.
     * @param yawTenths   yaw in 0.1° (angle modes) – in SPEED mode the unit is unverified (see calibration)
     * @param rollTenths  roll in 0.1°
     * @param pitchTenths pitch in 0.1°
     * @param timeTenths  duration in 0.1 s (0..255)
     */
    fun rotateFrame(yawTenths: Int, rollTenths: Int, pitchTenths: Int, mode: RotationMode, timeTenths: Int): ByteArray {
        val payload = ByteArray(8)
        putInt16(payload, 0, yawTenths)
        putInt16(payload, 2, rollTenths)
        putInt16(payload, 4, pitchTenths)
        payload[6] = mode.code.toByte()
        payload[7] = timeTenths.coerceIn(0, MAX_TIME_TENTHS).toByte()
        val cmd = if (mode == RotationMode.SPEED) CMD_ROTATE_SPEED else CMD_ROTATE_ANGLE
        return Duml.build(SENDER, RECEIVER, SEQ, ATTRIBUTES, CMD_SET_GIMBAL, cmd, payload)
    }

    fun clampInt16(v: Int): Int = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

    private fun putInt16(buf: ByteArray, off: Int, value: Int) {
        val v = clampInt16(value)
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    /** Splits a frame into BLE writes of at most (mtu - 3) bytes. */
    fun chunk(frame: ByteArray, mtu: Int): List<ByteArray> {
        val size = (mtu - 3).coerceAtLeast(20)
        return (frame.indices step size).map { frame.copyOfRange(it, minOf(it + size, frame.size)) }
    }

    data class Battery(val level: Int, val charging: Boolean)

    /** Battery push as documented by om-research: cmd_set 0x05, cmd 0x06, payload[0] = level, last byte 1 = charging. */
    fun parseBattery(p: DumlPacket): Battery? {
        if (p.cmdSet != CMD_SET_BATTERY || p.cmdId != CMD_BATTERY || p.payload.isEmpty()) return null
        return Battery(p.payload[0].toInt() and 0xFF, (p.payload.last().toInt() and 0xFF) == 1)
    }

    /**
     * CANDIDATE attitude decoder – UNVERIFIED for Osmo Mobile.
     * In other DJI products cmd_set 0x04 / cmd 0x05 carries gimbal angles as int16 in 0.1°
     * (pitch, roll, yaw). The diagnostic app only displays this so the owner can check whether the
     * numbers follow the real gimbal; the motion engine uses it only after explicit verification.
     */
    fun parseAttitudeCandidate(p: DumlPacket, timestampMs: Long = 0L): Attitude? {
        if (p.cmdSet != CMD_SET_GIMBAL || p.cmdId != 0x05 || p.payload.size < 6) return null
        fun s16(i: Int) = ((p.payload[i].toInt() and 0xFF) or (p.payload[i + 1].toInt() shl 8)).toShort().toInt()
        // named fields on purpose: a positional result was once destructured with the axes swapped
        return Attitude(yaw = s16(4) / 10f, pitch = s16(0) / 10f, roll = s16(2) / 10f, timestampMs = timestampMs)
    }
}
