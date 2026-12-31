package computer.jakub.hackmera.update

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.DigestOutputStream
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Only fixed messages may be displayed. Network exceptions can contain private paths or URLs. */
internal class ReleaseProblem(message: String, cause: Throwable? = null) : IOException(message, cause)

internal data class AppRelease(
    val version: String,
    val url: String,
    val sha256: String,
    val size: Long,
    val notes: String
)

/** Blocking operations. Checking reads release metadata only, including public alphas. */
internal object ReleaseFeed {
    private val github = ReleaseClient { it.openConnection() as HttpsURLConnection }

    fun latest(): AppRelease = github.latest()

    fun isNewer(candidate: String, installed: String): Boolean {
        val next = Version.parse(candidate) ?: return false
        val current = Version.parse(installed) ?: return false
        return next > current
    }

    fun download(release: AppRelease, file: File, progress: (Int) -> Unit) =
        github.download(release, file, progress)
}

private data class Version(
    val major: Int, val minor: Int, val patch: Int, val stage: Int, val build: Int
) : Comparable<Version> {
    override fun compareTo(other: Version) =
        compareValuesBy(this, other, Version::major, Version::minor, Version::patch, Version::stage, Version::build)

    companion object {
        // Earlier releases used zero-padded build numbers such as alpha08.
        private val format = Regex("""([0-9]{1,6})\.([0-9]{1,6})\.([0-9]{1,6})(?:-(alpha|beta|rc)([0-9]{1,6}))?""")
        private val stages = listOf("alpha", "beta", "rc", "")

        fun parse(tag: String): Version? {
            val (major, minor, patch, stage, build) = format.matchEntire(tag)?.destructured ?: return null
            return Version(major.toInt(), minor.toInt(), patch.toInt(), stages.indexOf(stage), build.toIntOrNull() ?: 0)
        }
    }
}

internal class ReleaseClient(private val open: (URL) -> HttpsURLConnection) {
    private companion object {
        const val REPO = "ctrlaltjakub/hackmera-android"
        const val FEED = "https://api.github.com/repos/$REPO/releases?per_page=20"
        const val MAX_FEED = 1024 * 1024L
        const val MAX_APK = 128 * 1024 * 1024L
        val digestFormat = Regex("[0-9a-f]{64}")
        val hosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

        fun apkUrl(tag: String) = "https://github.com/$REPO/releases/download/$tag/Hackmera-$tag.apk"
    }

    fun latest(): AppRelease {
        val bytes = ByteArrayOutputStream()
        request(FEED, MAX_FEED, metadata = true) { input ->
            transfer(input, bytes, MAX_FEED) {}
        }
        val list = try {
            JSONArray(bytes.toString("UTF-8"))
        } catch (e: JSONException) {
            throw ReleaseProblem("Couldn’t read the latest app updates.", e)
        }
        return (0 until list.length()).asSequence()
            .mapNotNull { list.optJSONObject(it)?.let(::release) }
            .maxByOrNull { it.first }?.second
            ?: throw ReleaseProblem("No verified Hackmera download is available. Try again later.")
    }

    private fun release(row: JSONObject): Pair<Version, AppRelease>? {
        if (row.opt("draft") != false) return null
        val tag = row.opt("tag_name") as? String ?: return null
        val version = Version.parse(tag) ?: return null
        val assets = row.optJSONArray("assets") ?: return null
        val asset = (0 until assets.length()).asSequence().mapNotNull { assets.optJSONObject(it) }
            .singleOrNull { it.opt("name") == "Hackmera-$tag.apk" } ?: return null
        if (asset.opt("state") != "uploaded" || asset.opt("browser_download_url") != apkUrl(tag)) return null
        val digest = asset.opt("digest") as? String ?: return null
        if (!digest.startsWith("sha256:")) return null
        val sha = digest.removePrefix("sha256:")
        val size = asset.opt("size") as? Number ?: return null
        if (size.toLong() !in 1..MAX_APK || size.toDouble() != size.toLong().toDouble() ||
            !digestFormat.matches(sha)) return null
        val notes = changes(row.opt("body") as? String ?: "")
        return version to AppRelease(tag, apkUrl(tag), sha, size.toLong(), notes)
    }

    // Hackmera release notes put changes between the first heading and installation advice.
    private fun changes(body: String): String {
        val text = body.take(8000).replace("\r\n", "\n")
        val section = text.substringAfter("## ", text)
        val lines = if (text.contains("## ")) section.substringAfter('\n', "") else section
        return lines.lineSequence().map { it.trim() }
            .takeWhile { !it.startsWith('#') && !it.startsWith('>') && !it.startsWith("```") &&
                !it.startsWith("Install the APK") && !it.startsWith("**APK SHA-256") }
            .filterNot { it.startsWith("[Download ") || it.startsWith("[Verify ") }
            .map { it.replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1").replace("**", "").replace("`", "") }
            .map { if (it.startsWith("- ")) "• " + it.drop(2) else it }
            .joinToString("\n").trim().take(1200)
    }

    /** The caller supplies a dedicated private cache file, never a gallery or camera path. */
    fun download(release: AppRelease, file: File, progress: (Int) -> Unit) {
        var complete = false
        try {
            if (Version.parse(release.version) == null || release.url != apkUrl(release.version) ||
                release.size !in 1..MAX_APK || !digestFormat.matches(release.sha256)) {
                throw ReleaseProblem("Check for updates again before downloading.")
            }
            request(release.url, release.size, metadata = false) { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                var last = 0
                progress(0)
                val size = file.outputStream().use { output ->
                    transfer(input, DigestOutputStream(output, digest), release.size) { bytes ->
                        val percent = (bytes * 100 / release.size).toInt().coerceAtMost(99)
                        if (percent > last) {
                            progress(percent)
                            last = percent
                        }
                    }
                }
                if (size != release.size || digest.digest().toHexString() != release.sha256) {
                    throw ReleaseProblem("The app download did not match the release. Try again.")
                }
            }
            progress(100)
            complete = true
        } finally {
            if (!complete) file.delete()
        }
    }

    private fun transfer(input: InputStream, output: OutputStream, limit: Long, progress: (Long) -> Unit): Long {
        val buffer = ByteArray(32 * 1024)
        var copied = 0L
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit + 1 - copied).toInt())
            if (count < 0) return copied
            copied += count
            if (count == 0 || copied > limit) throw ReleaseProblem("The download size didn’t match. Try again.")
            output.write(buffer, 0, count)
            progress(copied)
        }
    }

    private fun request(address: String, limit: Long, metadata: Boolean, read: (InputStream) -> Unit) {
        var url = URL(address)
        repeat(4) {
            val connection = open(url)
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("User-Agent", "Hackmera-Android")
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Accept", if (metadata) "application/vnd.github+json" else "application/octet-stream")
                when (connection.responseCode) {
                    200 -> {
                        val length = connection.contentLengthLong
                        if (length > limit || (!metadata && length >= 0 && length != limit) ||
                            connection.getHeaderField("Content-Range") != null) {
                            throw ReleaseProblem("The download size didn’t match. Try again.")
                        }
                        connection.inputStream.use(read)
                        return
                    }
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location")
                        if (metadata || location == null) throw ReleaseProblem("Couldn’t verify the GitHub release page. Try again later.")
                        url = URL(url, location)
                        if (url.protocol != "https" || url.host !in hosts || url.userInfo != null ||
                            url.port !in setOf(-1, 443) || url.ref != null) {
                            throw ReleaseProblem("Hackmera blocked an unexpected download link.")
                        }
                    }
                    403, 429 -> throw ReleaseProblem("GitHub is limiting requests. Try again later.")
                    else -> throw ReleaseProblem("The GitHub release is unavailable. Try again later.")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw ReleaseProblem("Couldn’t locate the app download. Check for updates again.")
    }
}
