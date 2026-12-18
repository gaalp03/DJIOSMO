package app.lumaia.app.system

import android.content.Context
import app.lumaia.core.api.KeyValueStore

/** SharedPreferences-backed store for pairing data, presets and settings (app-private storage). */
class PrefsStore(context: Context) : KeyValueStore {
    private val prefs = context.getSharedPreferences("lumaia", Context.MODE_PRIVATE)
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }
    fun getBool(key: String, def: Boolean) = getString(key)?.toBooleanStrictOrNull() ?: def
    fun putBool(key: String, v: Boolean) = putString(key, v.toString())
    fun getInt(key: String, def: Int) = getString(key)?.toIntOrNull() ?: def
    fun getFloat(key: String, def: Float) = getString(key)?.toFloatOrNull() ?: def
}
