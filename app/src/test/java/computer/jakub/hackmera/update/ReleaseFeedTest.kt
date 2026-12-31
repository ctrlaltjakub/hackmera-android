package computer.jakub.hackmera.update

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

class ReleaseFeedTest {
    @get:Rule val folder = TemporaryFolder()
    private val file get() = File(folder.root, "update.apk")
    private val apk = ByteArray(100_000) { it.toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).toHexString()
    private val tag = "0.1.0-alpha13"
    private val release = AppRelease(tag, url(tag), sha, apk.size.toLong(), "")
    private val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/42?token=short"
    private fun url(name: String) = "https://github.com/ctrlaltjakub/hackmera-android/releases/download/$name/Hackmera-$name.apk"

    private class Response(bytes: ByteArray, val status: Int = 200) : HttpsURLConnection(URL("https://example.invalid")) {
        var disconnected = false
        var opened = false
        val body = ByteArrayInputStream(bytes)
        val headers = sortedMapOf<String, String>(String.CASE_INSENSITIVE_ORDER)
        override fun getResponseCode() = status
        override fun getHeaderField(name: String) = headers[name]
        override fun getInputStream(): ByteArrayInputStream { opened = true; return body }
        override fun disconnect() { disconnected = true }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "unused"
        override fun getServerCertificates() = emptyArray<Certificate>()
        override fun getLocalCertificates() = emptyArray<Certificate>()
    }

    private fun row(name: String = tag, edit: JSONObject.() -> Unit = {}): JSONObject {
        val asset = JSONObject().put("name", "Hackmera-$name.apk").put("browser_download_url", url(name))
            .put("state", "uploaded").put("size", apk.size).put("digest", "sha256:$sha").apply(edit)
        return JSONObject().put("draft", false).put("tag_name", name).put("prerelease", true)
            .put("assets", JSONArray().put(JSONObject().put("name", "SHA256SUMS")).put(asset))
    }

    private fun list(vararg entries: JSONObject) = Response(JSONArray(entries.toList()).toString().toByteArray())

    @Test fun comparesNumericVersionsAcrossReleaseChannels() {
        val names = listOf("0.1.0-alpha08", "0.1.0-alpha9", "0.1.0-alpha10", "0.1.0-beta1",
            "0.1.0-rc1", "0.1.0", "0.1.1-alpha1", "0.2.0", "0.10.0", "1.0.0")
        for (i in names.indices) for (j in names.indices) {
            assertEquals(i > j, ReleaseFeed.isNewer(names[i], names[j]))
        }
        assertFalse(ReleaseFeed.isNewer("0.1.0-alpha08", "0.1.0-alpha8"))
        for (bad in listOf("", "alpha9", "0.1.0-rc", "0.1.0-alpha9999999999", "$tag/other", "0.1.0-dev")) {
            assertFalse(ReleaseFeed.isNewer(bad, tag))
            assertFalse(ReleaseFeed.isNewer(tag, bad))
        }
    }

    @Test fun checksReadOnlyMetadataAndShowOnlyChangesFromPublicReleases() {
        val notes = """
            [Download Hackmera](https://example.com)

            ## Phone gallery and RAW development

            - **Gallery** keeps dates.
            - See [the guide](https://example.com).

            Install the APK on your **phone** over the previous signed release.

            > [!WARNING]
            > No camera update is needed.
            **APK SHA-256**
        """.trimIndent()
        val response = list(row("1.0.0").put("draft", true), row("0.1.0-alpha9"),
            row().put("body", notes.replace("\n", "\r\n")), row("0.1.0-alpha11"))
        val urls = mutableListOf<String>()
        val latest = ReleaseClient { urls += it.toString(); response }.latest()
        assertEquals(listOf("https://api.github.com/repos/ctrlaltjakub/hackmera-android/releases?per_page=20"), urls)
        assertEquals(release.copy(notes = "• Gallery keeps dates.\n• See the guide."), latest)
        assertTrue(response.disconnected)
        assertFalse(response.useCaches || response.doOutput || response.instanceFollowRedirects)
        assertTrue(response.connectTimeout > 0 && response.readTimeout > 0)
    }

    @Test fun malformedOrIncompleteAssetsCannotBecomeUpdates() {
        val duplicate = row().also { it.getJSONArray("assets").put(it.getJSONArray("assets").get(1)) }
        val invalid = listOf(row().also { it.remove("draft") }, duplicate, row("$tag/../../other"),
            row { put("state", "new") }, row { put("size", 0) }, row { put("size", 1.5) },
            row { put("size", 128L * 1024 * 1024 + 1) }, row { put("digest", sha) },
            row { put("digest", "sha256:abc") }, row { put("name", "Hackmera-$tag-development.apk") },
            row { put("browser_download_url", url(tag).replace("ctrlaltjakub", "another-account")) })
        invalid.forEach { bad ->
            assertThrows(IOException::class.java) { ReleaseClient { list(bad) }.latest() }
        }
        assertEquals("0.1.0-alpha12", ReleaseClient { list(*invalid.toTypedArray(), row("0.1.0-alpha12")) }.latest().version)
    }

    @Test fun feedFailuresAreDistinctFromNoUpdate() {
        val invalid = listOf(Response("bad".toByteArray()), list(), Response(apk, 429), Response(apk, 503),
            Response(apk, 302).apply { headers["Location"] = cdn }, Response(ByteArray(1024 * 1024 + 2)))
        for (response in invalid) {
            assertThrows(IOException::class.java) { ReleaseClient { response }.latest() }
            assertTrue(response.disconnected)
        }
        assertEquals(1, invalid.last().body.available())
    }

    @Test fun onlySafeReleaseErrorsCanBeShownToTheUser() {
        val limited = assertThrows(ReleaseProblem::class.java) {
            ReleaseClient { Response(apk, 429) }.latest()
        }
        assertTrue(limited.message.orEmpty().contains("Try again later"))
        val network = assertThrows(IOException::class.java) {
            ReleaseClient { throw IOException("network exception containing a private URL") }.latest()
        }
        assertFalse(network is ReleaseProblem)
    }

    @Test fun interruptedDownloadDeletesPartialDataAndClosesConnection() {
        val response = Response(apk)
        assertThrows(InterruptedException::class.java) {
            ReleaseClient { response }.download(release, file) { if (it > 0) throw InterruptedException() }
        }
        assertTrue(response.disconnected)
        assertFalse(file.exists())
    }

    @Test fun downloadFollowsOnlyGitHubAssetRedirectAndFinishesAfterVerification() {
        val first = Response(ByteArray(0), 302).apply { headers["Location"] = cdn }
        val second = Response(apk).apply { headers["Content-Length"] = apk.size.toString() }
        val urls = mutableListOf<String>()
        val progress = mutableListOf<Int>()
        ReleaseClient {
            urls += it.toString()
            if (urls.size == 1) first else second
        }.download(release, file) { percent ->
            if (percent == 100) assertTrue(second.disconnected)
            progress += percent
        }
        assertArrayEquals(apk, file.readBytes())
        assertEquals(listOf(release.url, cdn), urls)
        assertTrue(first.disconnected && !first.opened)
        assertEquals(0, progress.first())
        assertEquals(100, progress.last())
        assertTrue(progress.size in 3..101)
        assertEquals(progress, progress.distinct().sorted())
    }

    @Test fun cachedValuesAndRedirectsCannotChangeTheDownloadSource() {
        val badReleases = listOf(release.copy(version = "$tag/other"), release.copy(url = cdn),
            release.copy(sha256 = ""), release.copy(size = 0), release.copy(size = Long.MAX_VALUE))
        for (bad in badReleases) {
            assertThrows(IOException::class.java) { ReleaseClient { error("Opened network") }.download(bad, file) {} }
        }
        for (redirect in listOf("http" + cdn.removePrefix("https"), cdn.replace(".com", ".com.example.org"),
            cdn.replace(".com", ".com:5000"), cdn.replace("//", "//person@"), "https://example.org/")) {
            val response = Response(apk, 302).apply { headers["Location"] = redirect }
            assertThrows(IOException::class.java) {
                ReleaseClient { assertEquals(release.url, it.toString()); response }.download(release, file) {}
            }
            assertTrue(response.disconnected && !response.opened)
            assertFalse(file.exists())
        }
    }

    @Test fun shortExtraOrModifiedApksNeverReachOneHundredAndLeaveNoFile() {
        val changed = apk.clone().also { it[it.lastIndex] = 77 }
        val invalid = listOf(Response(changed), Response(apk.copyOf(apk.size - 1)), Response(apk + byteArrayOf(1, 2)),
            Response(apk, 206), Response(apk).apply { headers["Content-Length"] = "5000" },
            Response(apk).apply { headers["Content-Range"] = "bytes 0-5/6" })
        for (response in invalid) {
            val progress = mutableListOf<Int>()
            assertThrows(IOException::class.java) {
                ReleaseClient { response }.download(release, file) { progress += it }
            }
            assertFalse(100 in progress)
            assertTrue(response.disconnected)
            assertFalse(file.exists())
        }
        assertEquals(1, invalid[2].body.available())
        assertTrue(invalid.takeLast(3).none { it.opened })
    }
}
