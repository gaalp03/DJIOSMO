package app.lumaia.server

import java.util.concurrent.ConcurrentHashMap

/** Serves the bundled web UI from the classpath (works on the JVM and inside an Android APK). */
class StaticAssets(private val loader: ClassLoader = StaticAssets::class.java.classLoader, private val cache: Boolean = true) {
    data class Asset(val bytes: ByteArray, val contentType: String, val etag: String)

    private val memo = ConcurrentHashMap<String, Asset>()
    private val missing = ConcurrentHashMap.newKeySet<String>()

    fun get(path: String): Asset? {
        val clean = path.trimStart('/')
        if (clean.isEmpty() || clean.contains("..") || clean.contains('\\') || clean.contains("//")) return null
        if (cache) { memo[clean]?.let { return it }; if (clean in missing) return null }
        val bytes = loader.getResourceAsStream(clean)?.use { it.readBytes() }
        if (bytes == null) { if (cache) missing += clean; return null }
        val asset = Asset(bytes, contentTypeFor(clean), "\"" + Integer.toHexString(bytes.contentHashCode()) + "-" + bytes.size + "\"")
        if (cache) memo[clean] = asset
        return asset
    }

    companion object {
        fun contentTypeFor(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
            "html" -> "text/html; charset=utf-8"
            "js", "mjs" -> "text/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            "webmanifest" -> "application/manifest+json; charset=utf-8"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "ico" -> "image/x-icon"
            "woff2" -> "font/woff2"
            "txt" -> "text/plain; charset=utf-8"
            else -> "application/octet-stream"
        }
    }
}
