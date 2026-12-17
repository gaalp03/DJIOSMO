package app.lumaia.core.gimbal

/**
 * DJI "DUML" frame codec.
 *
 * Frame layout (all little endian):
 * ```
 *  0      SOF 0x55
 *  1..2   length (10 bits) | version (6 bits) << 10
 *  3      CRC-8 of bytes 0..2   (poly 0x31 reflected, seed 0x77)
 *  4      sender
 *  5      receiver
 *  6..7   sequence number
 *  8      attributes (command type / ack flags)
 *  9      command set
 *  10     command id
 *  11..   payload
 *  n-2..  CRC-16 of bytes 0..n-3 (poly 0x1021 reflected, seed 0x3692)
 * ```
 * The CRC parameters were verified in unit tests against frames captured from real
 * Osmo Mobile traffic published by the MIT-licensed project github.com/alkersan/om-research.
 */
object Duml {
    const val SOF: Int = 0x55
    const val HEADER_SIZE = 4
    const val MIN_FRAME = 13

    fun crc8(data: ByteArray, offset: Int = 0, length: Int = data.size, seed: Int = 0x77): Int {
        var crc = seed and 0xFF
        for (i in offset until offset + length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8C else crc ushr 1 }
        }
        return crc and 0xFF
    }

    fun crc16(data: ByteArray, offset: Int = 0, length: Int = data.size, seed: Int = 0x3692): Int {
        var crc = seed and 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8408 else crc ushr 1 }
        }
        return crc and 0xFFFF
    }

    fun build(
        sender: Int,
        receiver: Int,
        seq: Int,
        attributes: Int,
        cmdSet: Int,
        cmdId: Int,
        payload: ByteArray,
        version: Int = 1,
    ): ByteArray {
        val length = 11 + payload.size + 2
        require(length <= 0x3FF) { "DUML frame too long" }
        val out = ByteArray(length)
        out[0] = SOF.toByte()
        out[1] = (length and 0xFF).toByte()
        out[2] = (((length ushr 8) and 0x03) or ((version and 0x3F) shl 2)).toByte()
        out[3] = crc8(out, 0, 3).toByte()
        out[4] = sender.toByte()
        out[5] = receiver.toByte()
        out[6] = (seq and 0xFF).toByte()
        out[7] = ((seq ushr 8) and 0xFF).toByte()
        out[8] = attributes.toByte()
        out[9] = cmdSet.toByte()
        out[10] = cmdId.toByte()
        payload.copyInto(out, 11)
        val crc = crc16(out, 0, length - 2)
        out[length - 2] = (crc and 0xFF).toByte()
        out[length - 1] = ((crc ushr 8) and 0xFF).toByte()
        return out
    }
}

data class DumlPacket(
    val length: Int,
    val sender: Int,
    val receiver: Int,
    val seq: Int,
    val attributes: Int,
    val cmdSet: Int,
    val cmdId: Int,
    val payload: ByteArray,
    val headerCrcOk: Boolean,
    val crcOk: Boolean,
    val raw: ByteArray,
) {
    override fun toString(): String =
        "DUML len=$length ${hex(sender)}->${hex(receiver)} seq=$seq attr=${hex(attributes)} " +
            "set=${hex(cmdSet)} id=${hex(cmdId)} crc=${if (crcOk) "ok" else "BAD"} payload=${payload.toHex()}"

    override fun equals(other: Any?): Boolean = other is DumlPacket && raw.contentEquals(other.raw)
    override fun hashCode(): Int = raw.contentHashCode()

    private fun hex(v: Int) = "0x%02x".format(v)
}

fun ByteArray.toHex(separator: String = " "): String = joinToString(separator) { "%02x".format(it.toInt() and 0xFF) }

fun hexToBytes(hex: String): ByteArray {
    val clean = hex.filter { !it.isWhitespace() }
    require(clean.length % 2 == 0)
    return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}

/**
 * Stream parser: BLE notifications may split or merge frames, so bytes are buffered until a
 * complete frame with a valid header CRC is available. Frames with a bad header are resynchronised.
 */
class DumlStreamParser(private val maxBuffer: Int = 4096) {
    private var buffer = ByteArray(0)

    fun feed(data: ByteArray): List<DumlPacket> {
        buffer = if (buffer.isEmpty()) data.copyOf() else buffer + data
        if (buffer.size > maxBuffer) buffer = buffer.copyOfRange(buffer.size - maxBuffer, buffer.size)
        val out = ArrayList<DumlPacket>()
        while (true) {
            val sof = buffer.indexOfFirst { (it.toInt() and 0xFF) == Duml.SOF }
            if (sof < 0) { buffer = ByteArray(0); break }
            if (sof > 0) buffer = buffer.copyOfRange(sof, buffer.size)
            if (buffer.size < Duml.HEADER_SIZE) break
            val headerOk = Duml.crc8(buffer, 0, 3) == (buffer[3].toInt() and 0xFF)
            val length = (buffer[1].toInt() and 0xFF) or ((buffer[2].toInt() and 0x03) shl 8)
            if (!headerOk || length < Duml.MIN_FRAME) {
                buffer = buffer.copyOfRange(1, buffer.size) // resync
                continue
            }
            if (buffer.size < length) break
            val frame = buffer.copyOfRange(0, length)
            buffer = buffer.copyOfRange(length, buffer.size)
            val crc = (frame[length - 2].toInt() and 0xFF) or ((frame[length - 1].toInt() and 0xFF) shl 8)
            out += DumlPacket(
                length = length,
                sender = frame[4].toInt() and 0xFF,
                receiver = frame[5].toInt() and 0xFF,
                seq = (frame[6].toInt() and 0xFF) or ((frame[7].toInt() and 0xFF) shl 8),
                attributes = frame[8].toInt() and 0xFF,
                cmdSet = frame[9].toInt() and 0xFF,
                cmdId = frame[10].toInt() and 0xFF,
                payload = frame.copyOfRange(11, length - 2),
                headerCrcOk = true,
                crcOk = crc == Duml.crc16(frame, 0, length - 2),
                raw = frame,
            )
        }
        return out
    }
}
