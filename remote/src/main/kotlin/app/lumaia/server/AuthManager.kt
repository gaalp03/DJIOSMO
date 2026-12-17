package app.lumaia.server

import app.lumaia.core.api.KeyValueStore
import app.lumaia.core.protocol.Grant
import app.lumaia.core.protocol.Wire
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class DeviceRecord(
    val id: String,
    val name: String,
    val grants: Set<Grant>,
    val createdAt: Long,
    val lastSeen: Long,
    val tokenHash: String,
)

sealed class PairOutcome {
    data class Success(val token: String, val device: DeviceRecord) : PairOutcome()
    /** code: bad_code | locked | bad_request */
    data class Failure(val code: String, val retryAfterSec: Int = 0) : PairOutcome()
}

/**
 * Pairing and session authentication.
 *
 *  * a random 6-digit PIN (manual entry) and a random QR secret grant CONTROL + VIEW
 *  * a separate random viewer secret grants VIEW only (read-only monitors)
 *  * pairing returns a 256-bit bearer token; only its SHA-256 hash is stored
 *  * failed attempts are rate limited per IP with exponential lock-out; a burst of failures from
 *    many addresses rotates the PIN automatically
 *  * tokens expire after [idleExpiryMs] without use and can be revoked individually or all at once
 */
class AuthManager(
    private val store: KeyValueStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val idleExpiryMs: Long = 30L * 24 * 3600 * 1000,
) {
    companion object {
        private const val KEY_DEVICES = "auth.devices.v1"
        private const val KEY_PIN = "auth.pin"
        private const val KEY_CONTROL_SECRET = "auth.controlSecret"
        private const val KEY_VIEW_SECRET = "auth.viewSecret"
        const val MAX_FAILURES_PER_IP = 5
        const val BASE_LOCK_SEC = 60
        const val GLOBAL_FAILURE_LIMIT = 20
        const val GLOBAL_WINDOW_MS = 10 * 60 * 1000L
        const val MAX_DEVICES = 32

        fun sha256(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        fun constantTimeEquals(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    @Volatile var pin: String = store.getString(KEY_PIN) ?: newPin().also { store.putString(KEY_PIN, it) }
        private set
    @Volatile var controlSecret: String = store.getString(KEY_CONTROL_SECRET) ?: newSecret().also { store.putString(KEY_CONTROL_SECRET, it) }
        private set
    @Volatile var viewSecret: String = store.getString(KEY_VIEW_SECRET) ?: newSecret().also { store.putString(KEY_VIEW_SECRET, it) }
        private set

    private val devices = ConcurrentHashMap<String, DeviceRecord>() // tokenHash -> record

    private data class FailState(var count: Int, var lockedUntil: Long, var lockLevel: Int)
    private val failures = ConcurrentHashMap<String, FailState>()
    private val globalFailures = ArrayDeque<Long>()

    /** Invoked after codes change so UIs can refresh the QR code. */
    @Volatile var onCodesChanged: (() -> Unit)? = null

    init {
        store.getString(KEY_DEVICES)?.let { s ->
            runCatching { Wire.json.decodeFromString(ListSerializer(DeviceRecord.serializer()), s) }.getOrNull()
                ?.forEach { devices[it.tokenHash] = it }
        }
        purgeExpired()
    }

    fun newPin(): String = (random.nextInt(900_000) + 100_000).toString()

    private fun newSecret(): String {
        val b = ByteArray(24); random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    private fun newToken(): String {
        val b = ByteArray(32); random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    @Synchronized fun rotatePin() {
        pin = newPin(); store.putString(KEY_PIN, pin)
        onCodesChanged?.invoke()
    }

    @Synchronized fun rotateAllCodes() {
        pin = newPin(); controlSecret = newSecret(); viewSecret = newSecret()
        store.putString(KEY_PIN, pin); store.putString(KEY_CONTROL_SECRET, controlSecret); store.putString(KEY_VIEW_SECRET, viewSecret)
        onCodesChanged?.invoke()
    }

    /**
     * Pairs a device. Exactly one of [pinAttempt] or [secretAttempt] should be given.
     */
    @Synchronized fun pair(pinAttempt: String?, secretAttempt: String?, deviceName: String, remoteIp: String): PairOutcome {
        val now = clock()
        val fs = failures[remoteIp]
        if (fs != null && fs.lockedUntil > now) return PairOutcome.Failure("locked", ((fs.lockedUntil - now + 999) / 1000).toInt())
        val grants: Set<Grant>? = when {
            !pinAttempt.isNullOrBlank() -> if (pinAttempt.length == 6 && constantTimeEquals(pinAttempt, pin)) setOf(Grant.CONTROL, Grant.VIEW) else null
            !secretAttempt.isNullOrBlank() -> when {
                constantTimeEquals(secretAttempt, controlSecret) -> setOf(Grant.CONTROL, Grant.VIEW)
                constantTimeEquals(secretAttempt, viewSecret) -> setOf(Grant.VIEW)
                else -> null
            }
            else -> return PairOutcome.Failure("bad_request")
        }
        if (grants == null) {
            registerFailure(remoteIp, now)
            val st = failures[remoteIp]!!
            return if (st.lockedUntil > now) PairOutcome.Failure("locked", ((st.lockedUntil - now + 999) / 1000).toInt())
            else PairOutcome.Failure("bad_code")
        }
        failures.remove(remoteIp)
        val token = newToken()
        val name = deviceName.filter { !it.isISOControl() }.trim().take(40).ifBlank { "Eszköz" }
        val rec = DeviceRecord(id = newSecret().take(12), name = name, grants = grants, createdAt = now, lastSeen = now, tokenHash = sha256(token))
        devices[rec.tokenHash] = rec
        trimDevices()
        persist()
        return PairOutcome.Success(token, rec)
    }

    private fun registerFailure(ip: String, now: Long) {
        val st = failures.getOrPut(ip) { FailState(0, 0, 0) }
        st.count++
        if (st.count >= MAX_FAILURES_PER_IP) {
            st.lockLevel = (st.lockLevel + 1).coerceAtMost(6)
            st.lockedUntil = now + BASE_LOCK_SEC * 1000L * (1L shl (st.lockLevel - 1))
            st.count = 0
        }
        globalFailures.addLast(now)
        while (globalFailures.isNotEmpty() && now - globalFailures.first() > GLOBAL_WINDOW_MS) globalFailures.removeFirst()
        if (globalFailures.size >= GLOBAL_FAILURE_LIMIT) {
            globalFailures.clear()
            rotatePin()
        }
    }

    /** Returns the device for a bearer token, refreshing its last-seen time. */
    fun authenticate(token: String?): DeviceRecord? {
        if (token.isNullOrBlank() || token.length > 128) return null
        val h = sha256(token)
        val rec = devices[h] ?: return null
        val now = clock()
        if (now - rec.lastSeen > idleExpiryMs) { devices.remove(h); persist(); return null }
        if (now - rec.lastSeen > 60_000) { devices[h] = rec.copy(lastSeen = now); persist() }
        return devices[h]
    }

    fun list(): List<DeviceRecord> = devices.values.sortedByDescending { it.lastSeen }

    fun revoke(deviceId: String): Boolean {
        val e = devices.entries.firstOrNull { it.value.id == deviceId } ?: return false
        devices.remove(e.key); persist(); return true
    }

    fun revokeAll() { devices.clear(); persist() }

    private fun purgeExpired() {
        val now = clock()
        val removed = devices.entries.removeIf { now - it.value.lastSeen > idleExpiryMs }
        if (removed) persist()
    }

    private fun trimDevices() {
        if (devices.size <= MAX_DEVICES) return
        devices.values.sortedBy { it.lastSeen }.take(devices.size - MAX_DEVICES).forEach { devices.remove(it.tokenHash) }
    }

    @Synchronized private fun persist() {
        store.putString(KEY_DEVICES, Wire.json.encodeToString(ListSerializer(DeviceRecord.serializer()), devices.values.toList()))
    }
}
