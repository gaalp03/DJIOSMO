package app.lumaia.app

import android.app.Application
import app.lumaia.app.system.LumaiaSystem

class LumaiaApp : Application() {
    /** Created when the capture service starts; lives as long as the service. */
    @Volatile var system: LumaiaSystem? = null
        internal set

    fun systemOrCreate(): LumaiaSystem = system ?: synchronized(this) { system ?: LumaiaSystem(this).also { system = it } }

    internal fun clearSystem() { system = null }
}
