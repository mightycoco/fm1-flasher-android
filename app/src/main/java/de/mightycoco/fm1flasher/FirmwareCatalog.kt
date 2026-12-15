package de.mightycoco.fm1flasher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class FirmwareEntry(
    val id: String,
    val name: String,
    val maker: String,
    val description: String,
    val version: String,
    val imageUrl: String?,
    val releaseUrl: String?,
    val chip: String?,
    val updateLoader: String?,
    val device: String?,
    val licence: String?,
    val identity: String?,
    val sha256: String?,
    val tags: List<String>
)

class FirmwareCatalogRepository(private val context: Context) {
    private val preferences = context.getSharedPreferences("firmware_catalog", Context.MODE_PRIVATE)

    fun loadCached(): List<FirmwareEntry> {
        val raw = preferences.getString(KEY_JSON, null) ?: return emptyList()
        return runCatching { parse(raw) }.getOrDefault(emptyList())
    }

    fun lastFetchedAt(): Long = preferences.getLong(KEY_FETCHED_AT, 0L)

    fun shouldRefresh(): Boolean {
        val raw = preferences.getString(KEY_JSON, null)
        if (raw.isNullOrBlank() || loadCached().isEmpty()) return true
        val lastFetch = lastFetchedAt()
        return lastFetch == 0L || System.currentTimeMillis() - lastFetch >= ONE_DAY_MS
    }

    fun refresh(force: Boolean = false): List<FirmwareEntry> {
        if (!force) {
            check(shouldRefresh()) { "The catalogue was already refreshed in the last 24 hours." }
        }
        val connection = (URL(CATALOG_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        try {
            check(connection.responseCode in 200..299) { "Catalogue HTTP ${connection.responseCode}" }
            val raw = connection.inputStream.bufferedReader().use { it.readText() }
            check(raw.toByteArray().size <= MAX_CATALOG_BYTES) { "Catalogue exceeds the 8 MiB limit." }
            val parsed = parse(raw)
            check(parsed.isNotEmpty()) { "The catalogue contained no firmware entries." }
            check(
                preferences.edit()
                    .putString(KEY_JSON, raw)
                    .putLong(KEY_FETCHED_AT, System.currentTimeMillis())
                    .commit()
            ) { "Could not save the downloaded catalogue locally." }
            return parsed
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(raw: String): List<FirmwareEntry> {
        val rootArray = runCatching { JSONArray(raw) }.getOrNull()
        val rootObject = if (rootArray == null) JSONObject(raw) else null
        val array = rootArray ?: sequenceOf("firmwares", "items", "catalog", "data")
            .mapNotNull { rootObject?.optJSONArray(it) }
            .firstOrNull() ?: JSONArray()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val name = item.string("name") ?: continue
                val picture = item.string("picture")?.let(::absoluteHubUrl)?.takeIf { it.startsWith("https://") }
                val tags = item.optJSONArray("tags")?.let { values ->
                    buildList { for (i in 0 until values.length()) values.optString(i).takeIf(String::isNotBlank)?.let(::add) }
                }.orEmpty()
                add(
                    FirmwareEntry(
                        id = item.string("id") ?: item.string("identity") ?: "${name}_${index}",
                        name = name,
                        maker = item.string("maker") ?: item.string("author") ?: "Unknown maker",
                        description = item.string("text") ?: item.string("description").orEmpty(),
                        version = item.string("version").orEmpty(),
                        imageUrl = picture,
                        releaseUrl = item.string("release"),
                        chip = item.string("chip") ?: item.string("flash_chip"),
                        updateLoader = item.string("loader") ?: item.string("update_loader"),
                        device = item.string("device"),
                        licence = item.string("licence") ?: item.string("license"),
                        identity = item.string("identity"),
                        sha256 = item.string("sha256"),
                        tags = tags
                    )
                )
            }
        }
    }

    private fun JSONObject.string(key: String): String? =
        opt(key).let { value -> if (value is String && value.isNotBlank()) value else null }

    private fun absoluteHubUrl(path: String): String =
        if (path.startsWith("https://")) path else "https://thefirmwarehub.com/${path.trimStart('/')}"

    companion object {
        const val CATALOG_URL = "https://thefirmwarehub.com/catalog.json"
        const val HUB_URL = "https://thefirmwarehub.com"
        private const val USER_AGENT = "FM1-Flasher-Android/0.2 (https://github.com/mightycoco/fm1-flasher-android)"
        private const val KEY_JSON = "catalog_json"
        private const val KEY_FETCHED_AT = "catalog_fetched_at"
        private const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
        private const val MAX_CATALOG_BYTES = 8 * 1024 * 1024
    }
}
