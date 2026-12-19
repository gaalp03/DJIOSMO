package app.lumaia.core.camera

import app.lumaia.core.model.LensInfo

/** Which lens to open: the back camera is the default, the front one only when nothing else is there or the user picked it. */
object LensPolicy {
    /** Lens to open at start: the remembered back lens if present, else the first back lens, else any lens. */
    fun initial(lenses: List<LensInfo>, preferredId: String? = null): LensInfo? =
        lenses.firstOrNull { it.id == preferredId && it.facing == "back" }
            ?: lenses.firstOrNull { it.facing == "back" }
            ?: lenses.firstOrNull { it.id == preferredId }
            ?: lenses.firstOrNull()

    /**
     * After a rescan: the lens to switch to, or null to stay. A switch happens only when the open lens
     * was a stand-in for a missing back camera ([fallback]) and a back camera is now there; a lens the
     * user picked is never changed. If the open lens disappeared, the best remaining one is chosen.
     */
    fun afterRescan(lenses: List<LensInfo>, currentId: String?, fallback: Boolean, preferredId: String? = null): String? {
        if (lenses.isEmpty()) return null
        if (currentId == null || lenses.none { it.id == currentId }) return initial(lenses, preferredId)?.id
        if (!fallback) return null
        val current = lenses.first { it.id == currentId }
        if (current.facing == "back") return null
        return lenses.firstOrNull { it.id == preferredId && it.facing == "back" }?.id ?: lenses.firstOrNull { it.facing == "back" }?.id
    }

    /** Short reason text for a camera that could not be read (no stack traces, no paths). */
    fun reason(t: Throwable): String {
        val name = t.javaClass.simpleName.ifEmpty { "Error" }
        val msg = t.message?.lineSequence()?.firstOrNull()?.take(120)
        return if (msg.isNullOrBlank()) name else "$name: $msg"
    }
}
