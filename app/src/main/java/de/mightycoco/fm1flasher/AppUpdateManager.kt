package de.mightycoco.fm1flasher

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal data class AppUpdate(
    val versionName: String,
    val apkName: String,
    val apkUrl: String,
    val checksumUrl: String,
    val apkSize: Long
)

internal data class AppUpdateCheckResult(
    val update: AppUpdate?,
    val hasPublishedRelease: Boolean
)

internal object AppUpdateManager {
    private const val RELEASES_API =
        "https://api.github.com/repos/mightycoco/fm1-flasher-android/releases/latest"
    private const val MAX_METADATA_BYTES = 1_048_576
    private const val MAX_APK_BYTES = 200L * 1024 * 1024
    private val versionPattern = Regex("^v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$")

    fun checkForUpdate(context: Context): AppUpdateCheckResult {
        val installed = packageInfo(context)
        val installedVersion = installed.versionName.orEmpty().removeSuffix("-debug")
        val connection = openConnection(URL(RELEASES_API), "application/vnd.github+json")
        try {
            val responseCode = connection.responseCode
            if (responseCode == HttpURLConnection.HTTP_NOT_FOUND) {
                return AppUpdateCheckResult(update = null, hasPublishedRelease = false)
            }
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("GitHub update check failed (HTTP $responseCode).")
            }
            if (connection.url.protocol != "https" ||
                connection.url.host !in setOf("api.github.com", "github.com")
            ) {
                throw IOException("The update check redirected to an unexpected address.")
            }
            if (connection.contentLengthLong > MAX_METADATA_BYTES) {
                throw IOException("GitHub returned an unexpectedly large update response.")
            }
            val release = JSONObject(readLimited(connection, MAX_METADATA_BYTES))
            if (release.optBoolean("draft", true) || release.optBoolean("prerelease", true)) {
                throw IOException("GitHub's latest release is not a published stable version.")
            }
            val tag = release.optString("tag_name")
            val version = tag.removePrefix("v")
            if (tag != "v$version") {
                throw IOException("GitHub returned an unsupported release tag.")
            }
            val parsedVersion = versionPattern.matchEntire(version)
                ?: throw IOException("GitHub returned an unsupported app version.")
            val installedMatch = versionPattern.matchEntire(installedVersion)
                ?: throw IOException("The installed app version cannot be compared with releases.")
            if (compareVersions(parsedVersion, installedMatch) <= 0) {
                return AppUpdateCheckResult(update = null, hasPublishedRelease = true)
            }

            val apkName = "fm1-flasher-$tag.apk"
            val checksumName = "$apkName.sha256"
            val assets = release.optJSONArray("assets")
                ?: throw IOException("GitHub returned incomplete release information.")
            val apkAssets = mutableListOf<JSONObject>()
            val checksumAssets = mutableListOf<JSONObject>()
            for (index in 0 until assets.length()) {
                val asset = assets.optJSONObject(index) ?: continue
                when (asset.optString("name")) {
                    apkName -> apkAssets += asset
                    checksumName -> checksumAssets += asset
                }
            }
            if (apkAssets.size != 1 || checksumAssets.size != 1) {
                throw IOException("Release $tag does not contain one APK and its checksum.")
            }
            val apk = apkAssets.single()
            val checksum = checksumAssets.single()
            if (apk.optString("state") != "uploaded" || checksum.optString("state") != "uploaded") {
                throw IOException("The APK for release $tag is not ready to download.")
            }
            val apkSize = apk.optLong("size", -1)
            if (apkSize !in 1L..MAX_APK_BYTES) {
                throw IOException("The release APK has an unsupported file size.")
            }
            return AppUpdateCheckResult(
                update = AppUpdate(
                    versionName = version,
                    apkName = apkName,
                    apkUrl = validatedAssetUrl(apk.optString("browser_download_url"), tag, apkName),
                    checksumUrl = validatedAssetUrl(
                        checksum.optString("browser_download_url"),
                        tag,
                        checksumName
                    ),
                    apkSize = apkSize
                ),
                hasPublishedRelease = true
            )
        } finally {
            connection.disconnect()
        }
    }

    fun downloadAndVerify(context: Context, update: AppUpdate): File {
        val directory = File(context.cacheDir, "updates")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create the update download directory.")
        }
        val expectedChecksum = readChecksum(update)
        val temporaryFile = File.createTempFile("fm1-flasher-update-", ".part", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var bytesRead = 0L
            val connection = openConnection(URL(update.apkUrl), "application/vnd.android.package-archive")
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    throw IOException("APK download failed (HTTP ${connection.responseCode}).")
                }
                validateDownloadHost(connection.url)
                if (connection.contentLengthLong > MAX_APK_BYTES ||
                    (connection.contentLengthLong >= 0 && connection.contentLengthLong != update.apkSize)
                ) {
                    throw IOException("The downloaded APK size does not match the release.")
                }
                connection.inputStream.use { input ->
                    FileOutputStream(temporaryFile).buffered().use { output ->
                        val buffer = ByteArray(16_384)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytesRead += count
                            if (bytesRead > update.apkSize) {
                                throw IOException("The downloaded APK is larger than advertised.")
                            }
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            val actualChecksum = digest.digest().joinToString("") {
                "%02x".format(it.toInt() and 0xff)
            }
            if (bytesRead != update.apkSize || actualChecksum != expectedChecksum) {
                throw IOException("The downloaded APK failed its SHA-256 checksum.")
            }
            verifyApk(context, temporaryFile, update)

            val apkFile = File(directory, update.apkName)
            if (apkFile.exists() && !apkFile.delete()) {
                throw IOException("Could not replace the previously downloaded update.")
            }
            if (!temporaryFile.renameTo(apkFile)) {
                throw IOException("Could not save the verified update APK.")
            }
            return apkFile
        } finally {
            temporaryFile.delete()
        }
    }

    fun installIntent(context: Context, apkFile: File): Intent {
        val updateDirectory = File(context.cacheDir, "updates").canonicalFile
        if (apkFile.canonicalFile.parentFile != updateDirectory ||
            !Regex("fm1-flasher-v[0-9]+\\.[0-9]+\\.[0-9]+\\.apk").matches(apkFile.name) ||
            !apkFile.isFile || apkFile.length() == 0L
        ) {
            throw IOException("The verified update is no longer available. Download it again.")
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("FM-1 Flasher update", uri)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(context: Context, file: File, update: AppUpdate) {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = manager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw IOException("The downloaded file is not a valid Android APK.")
        val installed = manager.getPackageInfo(context.packageName, flags)
        if (archive.packageName != context.packageName) {
            throw IOException("The downloaded APK is for a different app.")
        }
        if (archive.versionName.orEmpty() != update.versionName) {
            throw IOException("The APK version does not match the selected release.")
        }
        if (archive.versionCodeLong() <= installed.versionCodeLong()) {
            throw IOException("The downloaded APK is not newer than the installed app.")
        }
        if (!hasCompatibleSignature(installed, archive)) {
            throw IOException("The update uses a different signing key and cannot update this installation.")
        }
    }

    @Suppress("DEPRECATION")
    private fun hasCompatibleSignature(installed: PackageInfo, archive: PackageInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val installedInfo = installed.signingInfo ?: return false
            val archiveInfo = archive.signingInfo ?: return false
            if (installedInfo.hasMultipleSigners() || archiveInfo.hasMultipleSigners()) {
                return installedInfo.apkContentsSigners?.toSet()?.let { current ->
                    current.isNotEmpty() && current == archiveInfo.apkContentsSigners?.toSet()
                } == true
            }
            val currentSigner = installedInfo.apkContentsSigners?.singleOrNull() ?: return false
            return archiveInfo.signingCertificateHistory?.contains(currentSigner) == true
        }
        val installedSignatures = installed.signatures?.toSet().orEmpty()
        return installedSignatures.isNotEmpty() && installedSignatures == archive.signatures?.toSet()
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.versionCodeLong(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()

    private fun readChecksum(update: AppUpdate): String {
        val connection = openConnection(URL(update.checksumUrl), "text/plain")
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Could not download the APK checksum (HTTP ${connection.responseCode}).")
            }
            validateDownloadHost(connection.url)
            if (connection.contentLengthLong > 512) {
                throw IOException("The release APK checksum file is unexpectedly large.")
            }
            val content = readLimited(connection, 512).trim()
            val checksumLine = Regex("^([0-9a-fA-F]{64})\\s+\\*?${Regex.escape(update.apkName)}$")
                .matchEntire(content)
                ?: throw IOException("The release APK checksum is invalid.")
            return checksumLine.groupValues[1].lowercase()
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: URL, accept: String): HttpURLConnection =
        (url.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "GET"
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "FM1-Flasher-Android")
        }

    private fun readLimited(connection: HttpURLConnection, maxBytes: Int): String {
        val output = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(8_192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > maxBytes) {
                    throw IOException("GitHub returned an unexpectedly large response.")
                }
                output.write(buffer, 0, count)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun validatedAssetUrl(url: String, tag: String, name: String): String {
        val expectedPath = "/mightycoco/fm1-flasher-android/releases/download/$tag/$name"
        val uri = Uri.parse(url)
        if (uri.scheme != "https" || uri.host != "github.com" || uri.path != expectedPath) {
            throw IOException("The release asset has an unexpected download address.")
        }
        return url
    }

    private fun validateDownloadHost(url: URL) {
        if (url.protocol != "https" ||
            url.host !in setOf("github.com", "release-assets.githubusercontent.com")
        ) {
            throw IOException("The APK download redirected to an unexpected address.")
        }
    }

    private fun compareVersions(left: MatchResult, right: MatchResult): Int {
        for (index in 1..3) {
            val leftPart = left.groupValues[index].toLongOrNull()
                ?: throw IOException("GitHub returned an unsupported app version.")
            val rightPart = right.groupValues[index].toLongOrNull()
                ?: throw IOException("The installed app version cannot be compared with releases.")
            val comparison = leftPart.compareTo(rightPart)
            if (comparison != 0) return comparison
        }
        return 0
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(context: Context): PackageInfo =
        context.packageManager.getPackageInfo(context.packageName, 0)
}
