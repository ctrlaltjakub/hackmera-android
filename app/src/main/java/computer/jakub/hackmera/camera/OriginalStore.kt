package computer.jakub.hackmera.camera

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.net.ssl.HttpsURLConnection

/** A private subdirectory of noBackupFilesDir, never the card. The program
 * identifies a file, not the camera. All methods perform blocking IO. */
internal class OriginalStore(private val directory: File) {
    companion object {
        private const val REPO = "the-dumping-grounds/charmera-firmware-v008_test"
        private const val REVISION = "57f517e959d6147ec636202bce99e03175fa8ef9"
        const val SOURCE = "https://github.com/$REPO/blob/$REVISION/README.md"
        private const val DOWNLOAD = "https://raw.githubusercontent.com/$REPO/$REVISION/charmera-v008_test-2025-11-19.bin"
        private const val BINARY = "application/octet-stream"
        private const val SAVE_ERROR = "Couldn’t save the verified software. Check the phone’s free space and try again."
        private val diskLock = Any()
    }

    private val saved = File(directory, "v008.bin")
    private val pending = File(directory, "v008.part")

    /** Only an explicit user download calls this. The request has no camera inputs. */
    fun download(): OriginalProgram = downloadFrom { it.openConnection() as HttpsURLConnection }

    internal fun downloadFrom(open: (URL) -> HttpsURLConnection): OriginalProgram {
        val original = try {
            val c = open(URL(DOWNLOAD))
            try {
                c.instanceFollowRedirects = false
                c.useCaches = false
                c.connectTimeout = 8500
                c.readTimeout = 12000
                c.requestMethod = "GET"
                c.setRequestProperty("Accept", BINARY)
                c.setRequestProperty("Accept-Encoding", "identity")
                check(c.responseCode == 200) { "GitHub couldn’t provide the original software. Try again later or choose a saved file." }
                val encoding = c.getHeaderField("Content-Encoding")
                require(c.getHeaderField("Content-Length") == OriginalProgram.LENGTH.toString() &&
                    c.getHeaderField("Content-Type").equals(BINARY, ignoreCase = true) &&
                    (encoding == null || encoding.equals("identity", ignoreCase = true)) &&
                    c.getHeaderField("Content-Range") == null && c.getHeaderField("Transfer-Encoding") == null) {
                    "GitHub returned an unexpected file. Try again later or choose a saved copy."
                }
                c.inputStream.use { verify(it, allowChip = false) }
            } finally {
                c.disconnect()
            }
        } catch (e: IOException) {
            throw IOException("The download failed. Check your connection or choose a saved file.", e)
        }
        return save(original)
    }

    /** The caller owns the stream. Never write the original input to disk. */
    fun importFile(input: InputStream): OriginalProgram {
        val original = try {
            verify(input, allowChip = true)
        } catch (e: IOException) {
            throw IOException("Couldn’t read this file. Choose a complete, locally saved copy.", e)
        }
        return save(original)
    }

    private fun verify(input: InputStream, allowChip: Boolean): OriginalProgram {
        val data = ByteArray(if (allowChip) OriginalProgram.CHIP else OriginalProgram.LENGTH)
        try {
            var size = 0
            while (size < data.size) {
                val n = input.read(data, size, data.size - size)
                if (n < 0) break
                require(n in 1..(data.size - size)) { "The file stopped loading. Try again." }
                size += n
            }
            require(size < data.size || input.read() == -1) { "This file is larger than expected. Choose the original v008 software." }
            require(allowChip || size == OriginalProgram.LENGTH) { "The download was incomplete. Try again." }
            try {
                return OriginalProgram.read(ByteArrayInputStream(data, 0, size))
            } catch (e: IllegalArgumentException) {
                val image = if (size == data.size) data else data.copyOf(size)
                val identity = try { ModificationEvidence.image(image) } finally { image.fill(0) }
                val reason = when (identity) {
                    ProgramIdentity.HACKMERA -> "This file already contains Hackmera."
                    ProgramIdentity.OTHER_MOD -> "This file contains another camera modification."
                    else -> throw e
                }
                throw IllegalArgumentException("$reason Choose an unmodified Kodak v008 file.", e)
            }
        } finally {
            data.fill(0)
        }
    }

    private fun checked(file: File): OriginalProgram? {
        if (!file.isFile || file.length() != OriginalProgram.LENGTH.toLong()) return null
        return try {
            file.inputStream().use(OriginalProgram::read)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun current(): OriginalProgram? = synchronized(diskLock) {
        try { checked(saved) } catch (_: IOException) { null }
    }

    private fun save(original: OriginalProgram): OriginalProgram = synchronized(diskLock) {
        try {
            check(directory.mkdirs() || directory.isDirectory) { SAVE_ERROR }
            Files.deleteIfExists(pending.toPath())
            check(pending.createNewFile()) { SAVE_ERROR }
            try {
                pending.outputStream().use {
                    it.write(original.copy())
                    it.fd.sync()
                }
                val verified = checkNotNull(checked(pending)) { SAVE_ERROR }
                Files.move(pending.toPath(), saved.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                verified
            } finally {
                pending.delete()
            }
        } catch (e: IOException) {
            throw IllegalStateException(SAVE_ERROR, e)
        }
    }

    fun clear() = synchronized(diskLock) {
        try {
            Files.deleteIfExists(pending.toPath())
            Files.deleteIfExists(saved.toPath())
            Unit
        } catch (e: IOException) {
            throw IOException("Couldn’t remove the saved software. Try again.", e)
        }
    }
}
