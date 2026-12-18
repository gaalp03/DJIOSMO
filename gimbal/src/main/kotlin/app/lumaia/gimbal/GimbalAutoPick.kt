package app.lumaia.gimbal

/**
 * Picks the device to connect to without showing a list: the remembered gimbal when it is in range,
 * otherwise the strongest connectable device that advertises the Osmo protocol service (the Osmo Mobile SE
 * advertises FFF0). A matching name alone is not enough. Connecting only listens: motion still needs an arm.
 */
object GimbalAutoPick {
    fun pick(hits: List<ScanHit>, remembered: String?): String? {
        if (remembered != null) hits.firstOrNull { it.connectable && it.address.equals(remembered, ignoreCase = true) }?.let { return it.address }
        return hits.filter { it.connectable && it.advertisesOsmoService }.maxByOrNull { it.rssi }?.address
    }
}
