package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

class OriginalStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir get() = File(folder.root, "private")
    private val store by lazy { OriginalStore(dir) }

    private fun original(): ByteArray {
        val path = System.getenv("HACKMERA_TEST_ORIGINAL")
        Assume.assumeTrue(path != null)
        return File(checkNotNull(path)).inputStream().use { it.prefix(OriginalProgram.LENGTH) }
    }

    private class Body(data: ByteArray) : ByteArrayInputStream(data) {
        var closed = false
        override fun close() { closed = true }
    }

    private class Response(val body: InputStream) : HttpsURLConnection(URL("https://example.invalid")) {
        var status = 200
        var opened = false
        var disconnected = false
        val fields = mutableMapOf(
            "Content-Length" to OriginalProgram.LENGTH.toString(),
            "Content-Type" to "application/octet-stream"
        )
        override fun getResponseCode() = status
        override fun getHeaderField(name: String) = fields[name]
        override fun getInputStream(): InputStream { opened = true; return body }
        override fun disconnect() { disconnected = true }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "unused"
        override fun getServerCertificates() = emptyArray<Certificate>()
        override fun getLocalCertificates() = emptyArray<Certificate>()
    }

    @Test fun downloadIsFixedReadOnlyAndRejectsBadHeadersBeforeReading() {
        val invalid = listOf<Response.() -> Unit>(
            { status = 302; fields["Location"] = "https://example.invalid/elsewhere" },
            { status = 206 }, { status = 404 },
            { fields.remove("Content-Length") }, { fields["Content-Length"] = OriginalProgram.CHIP.toString() },
            { fields.remove("Content-Type") }, { fields["Content-Type"] = "text/html" },
            { fields["Content-Encoding"] = "gzip" }, { fields["Content-Range"] = "bytes 0-5/6" },
            { fields["Transfer-Encoding"] = "chunked" }
        )
        for (setup in invalid) {
            val c = Response(Body(ByteArray(0))).apply(setup)
            assertThrows(RuntimeException::class.java) {
                store.downloadFrom { url ->
                    assertEquals("https://raw.githubusercontent.com/the-dumping-grounds/charmera-firmware-v008_test/" +
                        "57f517e959d6147ec636202bce99e03175fa8ef9/charmera-v008_test-2025-11-19.bin", url.toString())
                    c
                }
            }
            assertTrue(c.disconnected)
            assertFalse(c.opened)
            assertFalse(c.instanceFollowRedirects || c.doOutput || c.useCaches)
            assertEquals("GET", c.requestMethod)
            assertEquals(setOf("Accept", "Accept-Encoding"), c.requestProperties.keys)
            assertEquals("identity", c.getRequestProperty("Accept-Encoding"))
            assertTrue(c.connectTimeout > 0 && c.readTimeout > 0)
        }
        assertFalse(dir.exists())
    }

    @Test fun bodyLengthAndFingerprintAreCheckedIndependentlyAndConnectionsClosed() {
        for (n in listOf(OriginalProgram.LENGTH - 1, OriginalProgram.LENGTH, OriginalProgram.CHIP)) {
            val body = Body(ByteArray(n))
            val c = Response(body)
            assertThrows(IllegalArgumentException::class.java) { store.downloadFrom { c } }
            assertTrue(body.closed && c.disconnected)
            assertTrue(n - body.available() <= OriginalProgram.LENGTH + 1)
        }
        val failed = Response(object : InputStream() {
            override fun read(): Int = throw IOException("network unavailable")
        })
        assertThrows(IOException::class.java) { store.downloadFrom { failed } }
        assertTrue(failed.disconnected)
        assertFalse(dir.exists())
    }

    @Test fun rejectedInputIsBoundedAndInternalBufferIsClearedOnReadFailure() {
        store.clear()
        assertNull(store.current())
        val huge = Body(ByteArray(OriginalProgram.CHIP + 10))
        assertThrows(IllegalArgumentException::class.java) { store.importFile(huge) }
        assertEquals(9, huge.available())
        assertFalse(huge.closed)
        lateinit var scratch: ByteArray
        val failed = object : InputStream() {
            override fun read(): Int = error("Unexpected single-byte read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                scratch = b
                b.fill(42)
                throw IOException("unavailable")
            }
        }
        assertThrows(IOException::class.java) { store.importFile(failed) }
        assertTrue(scratch.all { it == 0.toByte() })
        assertFalse(dir.exists())
    }

    @Test fun onlyVerifiedProgramSurvivesLocalChipImportAndIsRecheckedOnReopen() {
        val data = original()
        val chip = ByteArray(OriginalProgram.CHIP) { -1 }
        chip.fill(42, 0x170000)
        data.copyInto(chip)
        val input = Body(chip)
        assertArrayEquals(data, store.importFile(input).copy())
        assertFalse(input.closed)
        assertEquals(42.toByte(), chip.last())
        val saved = dir.listFiles()!!.single()
        assertArrayEquals(data, saved.readBytes())
        assertArrayEquals(data, OriginalStore(dir).current()!!.copy())
        val invalidPadding = chip.clone().apply { this[OriginalProgram.LENGTH] = 0 }
        assertThrows(IllegalArgumentException::class.java) { store.importFile(invalidPadding.inputStream()) }
        assertArrayEquals(data, store.current()!!.copy())
        saved.writeBytes(chip)
        assertNull(store.current())
        saved.writeBytes(data.clone().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
        assertNull(store.current())
        store.importFile(data.inputStream())
        assertArrayEquals(data, store.current()!!.copy())
        val unrelated = File(dir, "keep").apply { writeText("keep") }
        store.clear()
        store.clear()
        assertNull(store.current())
        assertEquals(listOf(unrelated), dir.listFiles()!!.toList())
    }

    @Test fun validDownloadAndFailedReplacementKeepTheLastGoodCopy() {
        val data = original()
        val body = Body(data)
        val c = Response(body).apply { fields["Content-Encoding"] = "identity" }
        assertArrayEquals(data, store.downloadFrom { c }.copy())
        assertTrue(body.closed && c.disconnected)
        val bad = data.copyOf(OriginalProgram.CHIP).apply { fill(-1, data.size, 0x170000) }
        assertThrows(IllegalArgumentException::class.java) { store.downloadFrom { Response(Body(bad)) } }
        assertThrows(IllegalArgumentException::class.java) { store.importFile(ByteArray(8).inputStream()) }
        assertArrayEquals(data, dir.listFiles()!!.single().readBytes())
        assertArrayEquals(data, store.current()!!.copy())
    }

    @Test fun interruptedSavesAreNeverPromotedAndBlockedWritesPreserveTheVerifiedCopy() {
        val data = original()
        assertTrue(dir.mkdirs())
        val pending = File(dir, "v008.part").apply { writeBytes(data) }
        assertNull(store.current())
        store.clear()
        assertFalse(pending.exists())
        store.importFile(data.inputStream())
        assertTrue(pending.mkdir())
        val other = File(pending, "keep").apply { writeText("keep") }
        val error = assertThrows(IllegalStateException::class.java) { store.importFile(data.inputStream()) }
        assertTrue(error.message!!.contains("save"))
        assertEquals("keep", other.readText())
        assertArrayEquals(data, store.current()!!.copy())
    }

    @Test fun modifiedInputsAreExplainedWithoutReplacingAnOriginal() {
        val original = store.importFile(original().inputStream())
        val kit = HybridKit.load { File("src/main/assets", it).readBytes() }
        val config = CardFormat(emptyList(), Preferences(), BuildFamily.EARLY)
        val modified = kit.install(HardwareMatch.SUPPORTED, original, config).last().copy()
        val failure = assertThrows(IllegalArgumentException::class.java) { store.importFile(modified.inputStream()) }
        assertTrue(failure.message!!.contains("already contains Hackmera"))
        assertArrayEquals(original.copy(), store.current()!!.copy())
    }

    @Test fun recognizesPublishedThirdPartyImage() {
        val path = System.getenv("HACKMERA_TEST_OTHER_MOD")
        Assume.assumeTrue(path != null)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            File(checkNotNull(path)).inputStream().use(store::importFile)
        }
        assertTrue(failure.message!!.contains("another camera modification"))
        assertFalse(dir.exists())
    }

    @Test fun rejectsTheSameModificationAsAnUpdateAndAsAFullChipWithUserSettings() {
        val path = System.getenv("HACKMERA_TEST_EXTERNAL_UPDATE")
        Assume.assumeTrue(path != null)
        val update = File(checkNotNull(path)).inputStream().use { it.prefix(0x1e0001) }
        val chip = ByteArray(OriginalProgram.CHIP) { -1 }
        update.copyInto(chip)
        chip.fill(42, 0x170000)
        for (input in listOf(update, chip)) {
            val failure = assertThrows(IllegalArgumentException::class.java) { store.importFile(input.inputStream()) }
            assertTrue(failure.message!!.contains("another camera modification"))
            assertFalse(dir.exists())
        }
        chip[0] = (chip[0].toInt() xor 1).toByte()
        val unknown = assertThrows(IllegalArgumentException::class.java) { store.importFile(chip.inputStream()) }
        assertFalse(unknown.message!!.contains("another camera modification"))
        assertFalse(dir.exists())
    }
}
