package de.mightycoco.fm1flasher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.File
import java.security.MessageDigest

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
    val tags: List<String>,
    val repository: String?,
    val tag: String?,
    val assetPattern: String?,
    val packageSize: Long?,
    val displayName: String = "",
    val videoUrl: String? = null,
    val playUrl: String? = null,
    val editorUrl: String? = null,
    val cheatUrl: String? = null
) {
    val canDownload: Boolean
        get() = !repository.isNullOrBlank() &&
            !releaseUrl.isNullOrBlank() &&
            sha256?.matches(Regex("[0-9a-fA-F]{64}")) == true &&
            packageSize != null && packageSize in 1L..64L * 1024L * 1024L
}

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


    fun downloadPackage(entry: FirmwareEntry, destinationDirectory: File): File {
        require(entry.canDownload) { "This catalogue entry has no verified downloadable package." }
        val repo = entry.repository!!
        require(repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) { "Invalid maker repository." }
        val releaseUrl = URL(entry.releaseUrl!!)
        val expectedReleasePath = "/$repo/releases/tag/"
        require(releaseUrl.protocol == "https" && releaseUrl.host == "github.com" &&
            releaseUrl.userInfo == null && releaseUrl.query == null && releaseUrl.ref == null &&
            releaseUrl.path.startsWith(expectedReleasePath)) { "Release link is not an allowed GitHub release URL." }
        val encodedTag = releaseUrl.path.removePrefix(expectedReleasePath)
        require(encodedTag.isNotBlank() && !encodedTag.contains("/")) { "Invalid release tag." }
        val decodedTag = java.net.URLDecoder.decode(encodedTag, "UTF-8")
        require(entry.tag.isNullOrBlank() || decodedTag == entry.tag) { "Release tag does not match the catalogue." }

        val apiTag = URLEncoder.encode(decodedTag, "UTF-8").replace("+", "%20")
        val apiUrl = "https://api.github.com/repos/$repo/releases/tags/$apiTag"
        val apiConnection = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        val releaseJson = try {
            check(apiConnection.responseCode in 200..299) { "GitHub release lookup HTTP ${apiConnection.responseCode}" }
            check(apiConnection.url.protocol == "https" && apiConnection.url.host == "api.github.com") {
                "GitHub release lookup redirected to an unexpected host."
            }
            val bytes = apiConnection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    check(total <= MAX_GITHUB_RESPONSE_BYTES) { "GitHub release response is too large." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            JSONObject(bytes.toString(Charsets.UTF_8))
        } finally {
            apiConnection.disconnect()
        }
        check(releaseJson.optString("tag_name") == decodedTag &&
            releaseJson.optString("html_url") == entry.releaseUrl) {
            "GitHub release does not match the selected repository and tag."
        }
        val assets = releaseJson.optJSONArray("assets") ?: error("GitHub release has no assets.")
        val matcher = entry.assetPattern?.let {
            runCatching { Regex(it) }.getOrElse { error("Invalid package filename pattern in catalogue.") }
        }
        val candidates = buildList {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                if (name.endsWith(".fwsc", ignoreCase = true) && (matcher == null || matcher.matches(name))) add(asset)
            }
        }
        check(candidates.size == 1) { "Expected exactly one matching .fwsc file in the maker release; found ${candidates.size}." }
        val asset = candidates.single()
        val assetName = asset.getString("name")
        val expectedSize = entry.packageSize!!
        check(asset.optLong("size", -1L) == expectedSize && expectedSize in 1..MAX_PACKAGE_BYTES) {
            "Package size does not match the catalogue or exceeds the safety limit."
        }
        val assetUrl = URL(asset.getString("browser_download_url"))
        val expectedAssetPrefix = "/$repo/releases/download/$encodedTag/"
        check(assetUrl.protocol == "https" && assetUrl.host == "github.com" &&
            assetUrl.userInfo == null && assetUrl.query == null && assetUrl.ref == null &&
            assetUrl.path.startsWith(expectedAssetPrefix) &&
            java.net.URLDecoder.decode(assetUrl.path.substringAfterLast('/'), "UTF-8") == assetName) {
            "GitHub returned a package URL outside the expected repository and release."
        }

        destinationDirectory.mkdirs()
        val safeIdPart = entry.id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        val idHash = MessageDigest.getInstance("SHA-256")
            .digest(entry.id.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val safeId = "$safeIdPart-$idHash"
        val rawVersion = entry.version.ifBlank { decodedTag }
        val safeVersion = rawVersion.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val versionHash = MessageDigest.getInstance("SHA-256")
            .digest(rawVersion.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val destination = File(destinationDirectory, "$safeId-$safeVersion-$versionHash.fwsc")
        val temporary = File(destinationDirectory, destination.name + ".part")
        val connection = (assetUrl.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/octet-stream")
        }
        try {
            check(connection.responseCode in 200..299) { "Firmware download HTTP ${connection.responseCode}" }
            val finalUrl = connection.url
            check(finalUrl.protocol == "https" && finalUrl.host in ALLOWED_ASSET_HOSTS) {
                "Firmware download redirected to an unexpected host."
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= expectedSize) { "Downloaded package is larger than expected." }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(total == expectedSize) { "Downloaded package size mismatch: expected $expectedSize bytes, received $total." }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            check(actualHash.equals(entry.sha256, ignoreCase = true)) { "SHA-256 verification failed. The package was not added to your library." }
            if (destination.exists()) check(destination.delete()) { "Could not replace the previous package file." }
            check(temporary.renameTo(destination)) { "Could not move the verified package into your library." }
            return destination
        } finally {
            connection.disconnect()
            if (temporary.exists()) temporary.delete()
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
                        description = item.string("what") ?: item.string("text") ?: item.string("description").orEmpty(),
                        version = item.string("version").orEmpty(),
                        imageUrl = (item.string("card") ?: item.string("picture") ?: item.string("image"))?.let(::absoluteHubUrl)?.takeIf { it.startsWith("https://") },
                        releaseUrl = item.string("release"),
                        chip = item.string("chip") ?: item.string("flash_chip"),
                        updateLoader = item.string("loader") ?: item.string("update_loader"),
                        device = item.string("device"),
                        licence = item.string("lic") ?: item.string("licence") ?: item.string("license"),
                        identity = item.string("product") ?: item.string("identity"),
                        sha256 = item.string("sha256"),
                        tags = (item.opt("kinds") ?: item.opt("kind")).let { kind ->
                            when (kind) {
                                is String -> listOf(kind)
                                is JSONArray -> buildList { for (i in 0 until kind.length()) kind.optString(i).takeIf(String::isNotBlank)?.let(::add) }
                                else -> tags
                            }
                        },
                        repository = item.string("repo"),
                        tag = item.string("tag"),
                        assetPattern = item.string("assetPkg"),
                        packageSize = item.opt("size").let { if (it is Number) it.toLong() else null },
                        displayName = item.string("displayname").orEmpty(),
                        videoUrl = item.string("video")?.let(::absoluteHubUrl)?.takeIf { it.startsWith("https://") },
                        playUrl = item.string("play")?.let(::absoluteHubUrl)?.takeIf { it.startsWith("https://") },
                        editorUrl = item.string("editor")?.let(::absoluteHubUrl)?.takeIf { it.startsWith("https://") },
                        cheatUrl = item.string("cheat")?.let(::absoluteHubUrl)?.takeIf { it.startsWith("https://") }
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
        private const val MAX_GITHUB_RESPONSE_BYTES = 1024 * 1024
        private const val MAX_PACKAGE_BYTES = 64L * 1024L * 1024L
        private val ALLOWED_ASSET_HOSTS = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
    }
}
