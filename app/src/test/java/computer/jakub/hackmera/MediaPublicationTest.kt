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

    @Test fun exactCopiesForUnrotatedJpegAndAllVideoImports() {
        for(ext in listOf("jpg","JPEG","AVI","MOV","MP4")) {
            val item=original(ext)
            assertTrue(item.rollEligible)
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

    @Test fun reconnectedCopiesAcceptOnlyExactOrAndroidNumberedNames() {
        val photo=original("JPG")
        for(name in listOf("PICT0001.JPG","pict0001.jpg","PICT0001 (1).jpg","PICT0001 (22).JPG"))
            assertTrue(name,photo.matchesGalleryName(name))
        for(name in listOf("PICT0002.JPG","PICT0001.avi","PICT0001 (0).jpg","PICT0001 (1).jpg.bak",
            "PICT0001-edited.JPG","PICT0001 (3) (4).jpg","Pictures/PICT0001.JPG"))
            assertFalse(name,photo.matchesGalleryName(name))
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
        assertThrows(GalleryException::class.java) {
            item.withGalleryCopy(folder.root,0) { it.write(ByteArrayOutputStream()) }
        }
        assertFalse(File(original.parentFile,"public").exists())
    }

    @Test fun rawStaysPrivateButAnOlderDngReceiptCanStillBeVerified() {
        for(ext in listOf("DNG","R10","RF16","RAW","BIN")) {
            val item=original(ext)
            assertFalse(item.rollEligible)
            if(ext=="DNG") {
                item.withGalleryCopy(folder.root,0) { copy ->
                    copy.receipt.writeText("old-dng")
                    assertTrue(copy.alreadyShared { bytes.inputStream() })
                    assertFalse(copy.alreadyShared { ByteArray(bytes.size).inputStream() })
                }
            } else {
                assertNull(item.galleryMime)
                assertThrows(IllegalArgumentException::class.java) {
                    item.withGalleryCopy(folder.root,0) { fail("Unexpected public copy") }
                }
            }
        }
    }
}
