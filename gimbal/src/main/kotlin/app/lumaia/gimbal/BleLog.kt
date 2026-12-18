package app.lumaia.gimbal

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Thread-safe ring buffer of diagnostic lines; exported as plain text for bug reports. */
class BleLog(private val capacity: Int = 4000) {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _revision = MutableStateFlow(0)
    /** Increments on every new line (for UIs that want to refresh). */
    val revision: StateFlow<Int> = _revision

    fun i(msg: String) = add("I", msg)
    fun w(msg: String) = add("W", msg)
    fun e(msg: String) = add("E", msg)

    @Synchronized private fun add(level: String, msg: String) {
        // Mirror to logcat (tag LumaiaBle) so `adb logcat` shows gimbal traffic as well.
        runCatching { when (level) { "E" -> android.util.Log.e("LumaiaBle", msg); "W" -> android.util.Log.w("LumaiaBle", msg); else -> android.util.Log.i("LumaiaBle", msg) } }
        lines.addLast("${fmt.format(Date())} $level $msg")
        while (lines.size > capacity) lines.removeFirst()
        _revision.value = _revision.value + 1
    }

    @Synchronized fun tail(n: Int): List<String> = lines.toList().takeLast(n)
    @Synchronized fun export(): String = lines.joinToString("\n")
    @Synchronized fun clear() { lines.clear(); _revision.value = _revision.value + 1 }
}
