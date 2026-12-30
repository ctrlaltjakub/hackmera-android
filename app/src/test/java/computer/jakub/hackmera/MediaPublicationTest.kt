package computer.jakub.hackmera

import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File

class MediaPublicationTest {
    @get:Rule val folder=TemporaryFolder()
    private val bytes=ByteArray(170_000) { (it*7).toByte() }
    private fun original(ext:String):Item {
        val file=File(folder.newFolder(),"original").also { it.writeBytes(bytes) }
        return Item(Entry("DCIM/PICT0001.$ext","token",file.length(),0),local=file,digest=bytes.sha256())
    }

    @Test fun exactCopiesForUnrotatedJpegAndAllVideoAndDngImports() {
        for(ext in listOf("jpg","JPEG","DNG","AVI","MOV","MP4")) {
            val item=original(ext)
            val turns=if(item.type==MediaType.PHOTO) 0 else 3
            val out=ByteArrayOutputStream()
            item.withGalleryCopy(folder.root,turns) {
                it.write(out)
                assertEquals(File(item.local!!.parentFile,"public"),it.receipt)
            }
            assertArrayEquals(bytes,out.toByteArray())
            assertArrayEquals(bytes,item.local!!.readBytes())
        }
    }

    @Test fun existingReadableUriMustStillHaveTheSameContents() {
        original("JPG").withGalleryCopy(folder.root,0) { copy ->
            assertFalse(copy.alreadyShared { bytes.inputStream() })
            copy.receipt.writeText("some-export")
            assertTrue(copy.alreadyShared { if(it=="some-export") bytes.inputStream() else null })
            assertFalse(copy.alreadyShared { ByteArray(bytes.size).inputStream() })
            assertFalse(copy.alreadyShared { bytes.copyOf(100).inputStream() })
            assertFalse(copy.alreadyShared { bytes.copyOf(bytes.size+1).inputStream() })
            assertFalse(copy.alreadyShared { throw IOException() })
            assertFalse(copy.alreadyShared { null })
            assertEquals("some-export",copy.receipt.readText())
        }
    }

    @Test fun corruptedOriginalIsNeverReportedAsVerified() {
        val item=original("DNG")
        val original=checkNotNull(item.local)
        original.writeBytes(ByteArray(bytes.size))
        assertThrows(IllegalStateException::class.java) {
            item.withGalleryCopy(folder.root,0) { it.write(ByteArrayOutputStream()) }
        }
        assertFalse(File(original.parentFile,"public").exists())
    }

    @Test fun unsupportedRawStaysPrivate() {
        val item=original("R10")
        assertNull(item.galleryMime)
        assertThrows(IllegalArgumentException::class.java) {
            item.withGalleryCopy(folder.root,0) { fail("Unexpected public copy") }
        }
    }
}
