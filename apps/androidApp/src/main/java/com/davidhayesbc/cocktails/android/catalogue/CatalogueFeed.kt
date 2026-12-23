package com.davidhayesbc.cocktails.android.catalogue

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

internal const val CATALOGUE_REPO = "davidhayesbc/CockTAIlsData"
private const val API = "https://api.github.com/repos/$CATALOGUE_REPO/actions/"
private const val WORKFLOW = "recipe-catalogue.yml"
private const val MAX_ARCHIVE = 16 * 1024 * 1024
private val marker = Regex("recipe-db-v([0-9]+)-([0-9a-f]{64})")
private val checksum = Regex("sha256:([0-9a-f]{64})")

internal enum class SyncStatus(val message: String) {
    CURRENT("Your catalogue is up to date."),
    INSTALLED("Catalogue downloaded and verified."),
    ACCESS("GitHub access failed. Check token expiry, repository access and Actions read permission."),
    UNAVAILABLE("No verified build is available. Try again later."),
    INCOMPATIBLE("The latest catalogue requires a newer app."),
    NETWORK("GitHub is unavailable. Check your connection and try again."),
    INVALID("Catalogue verification failed. The previous copy was kept."),
    STORAGE("Could not save access on this device. Reconnect to enable updates."),
}

internal class FeedError(val status: SyncStatus) : Exception()
internal data class CatalogueBuild(val run: Long, val id: Long, val database: String, val archive: String)

internal interface CatalogueFeed {
    fun latest(): CatalogueBuild
    fun download(build: CatalogueBuild): ByteArray
}

internal fun limitedBytes(stream: InputStream, limit: Int): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(32768)
    while (true) {
        val n = stream.read(buffer)
        if (n < 0) return bytes.toByteArray()
        require(bytes.size() + n <= limit)
        bytes.write(buffer, 0, n)
    }
}

// Only the fixed GitHub API endpoint receives the credential. Asset redirects are separate requests.
internal fun assetUrl(value: String): URL {
    val uri = URI(value)
    val host = requireNotNull(uri.host).lowercase()
    require(uri.scheme == "https" && uri.rawUserInfo == null && uri.port in listOf(-1, 443))
    require(host.endsWith(".blob.core.windows.net") || host.endsWith(".actions.githubusercontent.com") ||
        host == "release-assets.githubusercontent.com" || host == "objects.githubusercontent.com")
    return uri.toURL()
}

internal class GitHubCatalogueFeed(
    private val token: String,
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpsURLConnection },
) : CatalogueFeed {
    private fun read(path: String, archive: Boolean = false): ByteArray {
        var target = URL(API + path)
        repeat(4) { hop ->
            val connection = open(target)
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.setRequestProperty("User-Agent", "CocktAIls-Android")
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (hop == 0) {
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.setRequestProperty("Accept", "application/vnd.github+json")
                    connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                when (connection.responseCode) {
                    200 -> return connection.inputStream.use { limitedBytes(it, if (archive) MAX_ARCHIVE else 1024 * 1024) }
                    301, 302, 303, 307, 308 -> {
                        require(archive)
                        target = assetUrl(requireNotNull(connection.getHeaderField("Location")))
                    }
                    401, 403, 404 -> throw FeedError(if (hop == 0 && !archive) SyncStatus.ACCESS else SyncStatus.UNAVAILABLE)
                    410 -> throw FeedError(SyncStatus.UNAVAILABLE)
                    else -> throw IOException()
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException()
    }

    private fun list(path: String, key: String): List<JSONObject> {
        val array = JSONObject(String(read(path), Charsets.UTF_8)).getJSONArray(key)
        return List(array.length()) { array.getJSONObject(it) }
    }

    override fun latest(): CatalogueBuild {
        val run = list("workflows/$WORKFLOW/runs?branch=main&status=success&per_page=10", "workflow_runs")
            .filter {
                it.optString("path") == ".github/workflows/$WORKFLOW" &&
                    it.optString("head_branch") == "main" && it.optString("conclusion") == "success" &&
                    it.optString("event") in setOf("push", "schedule", "workflow_dispatch") &&
                    it.optJSONObject("head_repository")?.optString("full_name") == CATALOGUE_REPO
            }.maxByOrNull { it.getLong("id") } ?: throw FeedError(SyncStatus.UNAVAILABLE)
        val runId = run.getLong("id")
        val artifacts = list("runs/$runId/artifacts", "artifacts").filter { !it.getBoolean("expired") }
        val revision = artifacts.mapNotNull { marker.matchEntire(it.getString("name")) }.singleOrNull()
            ?: throw FeedError(SyncStatus.UNAVAILABLE)
        if (revision.groupValues[1] != "8") throw FeedError(SyncStatus.INCOMPATIBLE)
        val pack = artifacts.singleOrNull { it.getString("name") == "private-recipe-review" }
            ?: throw FeedError(SyncStatus.UNAVAILABLE)
        require(pack.getLong("size_in_bytes") in 1L..MAX_ARCHIVE.toLong())
        val sha = requireNotNull(checksum.matchEntire(pack.getString("digest"))).groupValues[1]
        return CatalogueBuild(runId, pack.getLong("id"), revision.groupValues[2], sha)
    }

    override fun download(build: CatalogueBuild): ByteArray = read("artifacts/${build.id}/zip", archive = true)
}

internal fun refreshCatalogue(store: CatalogueStore, feed: CatalogueFeed, previousRun: Long): Pair<SyncStatus, Long> {
    val build = feed.latest()
    if (build.run < previousRun) throw FeedError(SyncStatus.UNAVAILABLE)
    if (store.installedDigest() == build.database) return SyncStatus.CURRENT to build.run
    val bytes = feed.download(build)
    require(digest(bytes) == build.archive)
    store.installVerified(bytes.inputStream(), build.database)
    return SyncStatus.INSTALLED to build.run
}
