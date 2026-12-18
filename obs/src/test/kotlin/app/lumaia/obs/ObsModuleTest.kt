package app.lumaia.obs

import app.lumaia.core.api.InMemoryKeyValueStore
import app.lumaia.core.protocol.ClientRole
import app.lumaia.core.protocol.StreamProfile
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsModuleTest {
    private fun hello(key: String, role: String = "obs", profile: String? = null) = buildJsonObject {
        put("role", JsonPrimitive(role)); put("obsKey", JsonPrimitive(key)); profile?.let { put("profile", JsonPrimitive(it)) }
    }

    @Test fun keyIsPersistedAndRandom() {
        val store = InMemoryKeyValueStore()
        val a = ObsModule(store)
        assertTrue(a.key.length >= 20)
        assertEquals(a.key, ObsModule(store).key)
        assertNotEquals(a.key, ObsModule(InMemoryKeyValueStore()).key)
    }

    @Test fun helloNeedsTheCurrentKeyAndGivesObsRoleOnly() {
        val m = ObsModule(InMemoryKeyValueStore())
        val auth = m.authenticateHello(hello(m.key), "10.0.0.5")!!
        assertEquals(ClientRole.OBS, auth.role)
        assertEquals(StreamProfile.QUALITY, auth.profile)
        assertEquals(StreamProfile.PERFORMANCE, m.authenticateHello(hello(m.key, profile = "performance"), "x")!!.profile)
        assertNull(m.authenticateHello(hello("wrong"), "x"))
        assertNull(m.authenticateHello(hello(m.key, role = "controller"), "x"))
    }

    @Test fun rotationInvalidatesTheOldKey() {
        val m = ObsModule(InMemoryKeyValueStore())
        val old = m.key
        assertTrue(m.rotateSecret())
        assertNull(m.authenticateHello(hello(old), "x"))
        assertEquals("http://h:8080/obs?k=${m.key}", m.describe("http://h:8080")["url"])
    }
}
