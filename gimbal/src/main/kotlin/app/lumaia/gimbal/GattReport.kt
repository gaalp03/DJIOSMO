package app.lumaia.gimbal

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import app.lumaia.core.gimbal.DumlPacket
import app.lumaia.core.gimbal.OsmoMobileProtocol

data class CharInfo(val uuid: String, val properties: List<String>, val descriptors: List<String>)
data class ServiceInfo(val uuid: String, val name: String?, val characteristics: List<CharInfo>)

/** Compatibility verdict for the publicly documented Osmo Mobile BLE protocol. */
enum class ProtocolVerdict { NOT_CHECKED, NOT_FOUND, PARTIAL, CANDIDATE, DUML_CONFIRMED }

data class GattReport(
    val address: String,
    val name: String?,
    val mtu: Int,
    val services: List<ServiceInfo>,
    val hasService: Boolean,
    val notifyOk: Boolean,
    val writeOk: Boolean,
    val writeNoResponse: Boolean,
    val verdict: ProtocolVerdict,
) {
    fun toText(): String = buildString {
        appendLine("Device: ${name ?: "?"} [$address]  MTU $mtu")
        appendLine("Osmo protocol service FFF0: ${yes(hasService)}, notify FFF4: ${yes(notifyOk)}, write FFF5: ${yes(writeOk)} (no-response: ${yes(writeNoResponse)})")
        appendLine("Verdict: $verdict")
        for (s in services) {
            appendLine("SERVICE ${s.uuid}${s.name?.let { " ($it)" } ?: ""}")
            for (c in s.characteristics) appendLine("  CHAR ${c.uuid} [${c.properties.joinToString(",")}]" + if (c.descriptors.isEmpty()) "" else " desc=${c.descriptors}")
        }
    }
    private fun yes(b: Boolean) = if (b) "yes" else "no"

    companion object {
        private val KNOWN = mapOf(
            "00001800" to "Generic Access", "00001801" to "Generic Attribute", "0000180a" to "Device Information",
            "0000180f" to "Battery", "0000fff0" to "Osmo Mobile protocol (om-research)",
        )

        fun from(gatt: BluetoothGatt, address: String, name: String?, mtu: Int): GattReport {
            val services = gatt.services.map { s ->
                ServiceInfo(s.uuid.toString(), KNOWN[s.uuid.toString().take(8)], s.characteristics.map { c ->
                    CharInfo(c.uuid.toString(), props(c.properties), c.descriptors.map { it.uuid.toString() })
                })
            }
            val svc = gatt.services.firstOrNull { it.uuid.toString().equals(OsmoMobileProtocol.SERVICE_UUID, true) }
            val notify = svc?.characteristics?.firstOrNull { it.uuid.toString().equals(OsmoMobileProtocol.NOTIFY_UUID, true) }
            val write = svc?.characteristics?.firstOrNull { it.uuid.toString().equals(OsmoMobileProtocol.WRITE_UUID, true) }
            val notifyOk = notify != null && notify.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            val wnr = write != null && write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
            val writeOk = write != null && (wnr || write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            val verdict = when {
                svc == null -> ProtocolVerdict.NOT_FOUND
                notifyOk && writeOk -> ProtocolVerdict.CANDIDATE
                else -> ProtocolVerdict.PARTIAL
            }
            return GattReport(address, name, mtu, services, svc != null, notifyOk, writeOk, wnr, verdict)
        }

        fun props(p: Int): List<String> = buildList {
            if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("read")
            if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("write")
            if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("writeNoResp")
            if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("notify")
            if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("indicate")
            if (p and BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE != 0) add("signedWrite")
            if (p and BluetoothGattCharacteristic.PROPERTY_BROADCAST != 0) add("broadcast")
        }
    }
}

/** Passive statistics of frames received on the notify characteristic. */
data class NotifyStats(
    val chunks: Int = 0,
    val bytes: Long = 0,
    val frames: Int = 0,
    val crcOk: Int = 0,
    val crcBad: Int = 0,
    /** "cmdSet:cmdId" → count */
    val commands: Map<String, Int> = emptyMap(),
    val lastFrames: List<String> = emptyList(),
) {
    fun add(raw: ByteArray, packets: List<DumlPacket>): NotifyStats {
        val cmds = HashMap(commands)
        packets.forEach { p -> val k = "0x%02x:0x%02x".format(p.cmdSet, p.cmdId); cmds[k] = (cmds[k] ?: 0) + 1 }
        return copy(
            chunks = chunks + 1, bytes = bytes + raw.size, frames = frames + packets.size,
            crcOk = crcOk + packets.count { it.crcOk }, crcBad = crcBad + packets.count { !it.crcOk },
            commands = cmds, lastFrames = (lastFrames + packets.map { it.toString() }).takeLast(30),
        )
    }
}
