package app.lumaia.gimbal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GimbalAutoPickTest {
    private val fff0 = "0000fff0-0000-1000-8000-00805f9b34fb"
    private val hid = "00001812-0000-1000-8000-00805f9b34fb"
    private fun hit(addr: String, name: String?, rssi: Int, services: List<String>, connectable: Boolean = true) =
        ScanHit(addr, name, rssi, services, emptyList(), connectable, 0L)

    // what the owner's phone saw in the diagnostic scan on 2026-12-18
    private val omse = hit("CA:DE:88:19:EB:88", "OMSE-306C4J-4", -29, listOf(hid, fff0))
    private val phone = hit("D5:3C:51:D6:F9:92", null, -39, emptyList())
    private val mouse = hit("13:05:AA:00:02:1C", "BT5.2 Mouse", -92, listOf(hid))

    @Test fun picksTheDeviceAdvertisingTheOsmoServiceNotTheStrongest() =
        assertEquals(omse.address, GimbalAutoPick.pick(listOf(phone, mouse, omse), null))

    @Test fun nothingWithoutTheService() {
        assertNull(GimbalAutoPick.pick(listOf(phone, mouse), null))
        assertNull(GimbalAutoPick.pick(listOf(hit("11:22:33:44:55:66", "OM look-alike", -20, emptyList())), null))
    }

    @Test fun rememberedGimbalWinsAndCaseDoesNotMatter() {
        val other = hit("AA:AA:AA:AA:AA:AA", "OMSE-OTHER", -10, listOf(fff0))
        assertEquals(omse.address, GimbalAutoPick.pick(listOf(other, omse), "ca:de:88:19:eb:88"))
        assertEquals(other.address, GimbalAutoPick.pick(listOf(other, omse), null))   // strongest otherwise
    }

    @Test fun nonConnectableIsIgnored() =
        assertNull(GimbalAutoPick.pick(listOf(omse.copy(connectable = false)), omse.address))
}
