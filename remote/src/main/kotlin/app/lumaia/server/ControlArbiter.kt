package app.lumaia.server

import java.util.UUID

/**
 * Ensures only one controller at a time and implements safe hand-over:
 *  * if nobody controls, the first eligible requester gets control
 *  * otherwise the current controller is asked; no answer within [requestTimeoutMs] = denied
 *  * when the controller disconnects control is released immediately
 */
class ControlArbiter(private val clock: () -> Long = System::currentTimeMillis, private val requestTimeoutMs: Long = 15_000) {
    data class Pending(val requestId: String, val fromClientId: String, val fromName: String, val ownerClientId: String, val createdAt: Long)

    sealed class Decision {
        object Granted : Decision()
        data class Asked(val pending: Pending) : Decision()
        data class Denied(val reason: String) : Decision()
    }

    @Volatile var controllerId: String? = null
        private set
    private val pending = LinkedHashMap<String, Pending>()

    @Synchronized fun request(clientId: String, name: String, canControl: Boolean): Decision {
        if (!canControl) return Decision.Denied("no_grant")
        val current = controllerId
        if (current == null || current == clientId) { controllerId = clientId; return Decision.Granted }
        pending.values.firstOrNull { it.fromClientId == clientId }?.let { return Decision.Asked(it) }
        val p = Pending(UUID.randomUUID().toString().take(8), clientId, name, current, clock())
        pending[p.requestId] = p
        return Decision.Asked(p)
    }

    /** Owner answers a request. Returns the client that received control, if any. */
    @Synchronized fun respond(responderId: String, requestId: String, accept: Boolean): String? {
        val p = pending[requestId] ?: return null
        if (p.ownerClientId != responderId || controllerId != responderId) return null
        pending.remove(requestId)
        if (!accept) return null
        controllerId = p.fromClientId
        pending.values.removeIf { it.ownerClientId == responderId }
        return p.fromClientId
    }

    @Synchronized fun release(clientId: String): Boolean {
        if (controllerId != clientId) return false
        controllerId = null
        pending.values.removeIf { it.ownerClientId == clientId }
        return true
    }

    /** Called when a client disconnects. Returns true if it was the controller. */
    @Synchronized fun clientGone(clientId: String): Boolean {
        pending.values.removeIf { it.fromClientId == clientId }
        return release(clientId)
    }

    /** Local override from the phone UI. */
    @Synchronized fun force(clientId: String?) {
        controllerId = clientId
        pending.clear()
    }

    @Synchronized fun expire(): List<Pending> {
        val now = clock()
        val expired = pending.values.filter { now - it.createdAt > requestTimeoutMs }
        expired.forEach { pending.remove(it.requestId) }
        return expired
    }

    @Synchronized fun pendingFor(ownerId: String): List<Pending> = pending.values.filter { it.ownerClientId == ownerId }
}
