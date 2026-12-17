package app.lumaia.server

import app.lumaia.core.api.InMemoryKeyValueStore
import app.lumaia.core.protocol.Grant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthAndArbiterTest {
    private var now = 1_000_000L
    private val store = InMemoryKeyValueStore()
    private val auth = AuthManager(store, clock = { now })

    @Test fun pinPairingGrantsControlAndTokenAuthenticates() {
        val r = auth.pair(auth.pin, null, "iPhone", "10.0.0.2") as PairOutcome.Success
        assertEquals(setOf(Grant.CONTROL, Grant.VIEW), r.device.grants)
        assertNotNull(auth.authenticate(r.token))
        assertNull(auth.authenticate(r.token + "x"))
        // persisted across restarts, only the hash is stored
        val again = AuthManager(store, clock = { now })
        assertNotNull(again.authenticate(r.token))
        assertTrue(store.getString("auth.devices.v1")!!.contains(AuthManager.sha256(r.token)))
        assertTrue(!store.getString("auth.devices.v1")!!.contains(r.token))
    }

    @Test fun viewerSecretGrantsViewOnly() {
        val r = auth.pair(null, auth.viewSecret, "Laptop", "10.0.0.3") as PairOutcome.Success
        assertEquals(setOf(Grant.VIEW), r.device.grants)
    }

    @Test fun wrongPinLocksOutAfterFiveAttempts() {
        val wrong = if (auth.pin == "123456") "654321" else "123456"
        repeat(4) { assertEquals("bad_code", (auth.pair(wrong, null, "x", "10.0.0.9") as PairOutcome.Failure).code) }
        val f = auth.pair(wrong, null, "x", "10.0.0.9") as PairOutcome.Failure
        assertEquals("locked", f.code)
        assertTrue(f.retryAfterSec in 55..60)
        // even the right PIN is refused while locked
        assertEquals("locked", (auth.pair(auth.pin, null, "x", "10.0.0.9") as PairOutcome.Failure).code)
        now += 61_000
        assertTrue(auth.pair(auth.pin, null, "x", "10.0.0.9") is PairOutcome.Success)
    }

    @Test fun manyFailuresFromManyAddressesRotatePin() {
        val pin = auth.pin
        val wrong = if (pin == "123456") "654321" else "123456"
        repeat(AuthManager.GLOBAL_FAILURE_LIMIT) { i -> auth.pair(wrong, null, "x", "10.0.1.$i") }
        assertNotEquals(pin, auth.pin)
    }

    @Test fun tokensExpireWhenIdleAndCanBeRevoked() {
        val a = auth.pair(auth.pin, null, "A", "1") as PairOutcome.Success
        val b = auth.pair(auth.pin, null, "B", "2") as PairOutcome.Success
        assertTrue(auth.revoke(a.device.id))
        assertNull(auth.authenticate(a.token))
        now += 31L * 24 * 3600 * 1000
        assertNull(auth.authenticate(b.token))
    }

    @Test fun arbiterAllowsOneControllerAndSafeHandover() {
        val arb = ControlArbiter(clock = { now })
        assertTrue(arb.request("a", "iPhone", true) is ControlArbiter.Decision.Granted)
        val asked = arb.request("b", "iPad", true) as ControlArbiter.Decision.Asked
        assertEquals("a", arb.controllerId)
        assertNull("only the owner may answer", arb.respond("b", asked.pending.requestId, true))
        assertEquals("b", arb.respond("a", asked.pending.requestId, true))
        assertEquals("b", arb.controllerId)
        assertTrue(arb.request("v", "viewer", false) is ControlArbiter.Decision.Denied)
        val asked2 = arb.request("a", "iPhone", true) as ControlArbiter.Decision.Asked
        now += 16_000
        assertEquals(listOf(asked2.pending.requestId), arb.expire().map { it.requestId })
        assertTrue(arb.clientGone("b"))
        assertNull(arb.controllerId)
    }
}
