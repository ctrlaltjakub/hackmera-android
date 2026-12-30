package computer.jakub.hackmera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/** Synthetic JPEGs only. No permissions, USB or shared library writes. */
@RunWith(AndroidJUnit4::class) class GalleryRotationTest {
    @get:Rule val folder=TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test fun identicalNumbersAndTimesKeepIndependentRotationsThroughRoundTrip() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="gallery-test-"+java.util.UUID.randomUUID()
        val prefs=context.getSharedPreferences(name,android.content.Context.MODE_PRIVATE)
        val entry=Entry("RAW/PICT0001.DNG","one",4096,123456)
        val card=Item(entry,source="same-camera")
        val first=card.copy(digest=ByteArray(4096){1}.sha256())
        val second=card.copy(digest=ByteArray(4096){2}.sha256())
        val returned=card.copy(file=entry.copy(modified=987654))
        assertNotEquals(first.rotationKey,second.rotationKey)
        try {
            val store=Rotations(prefs)
            store.rotate(card.rotationKey)
            val batch=store.Transfers()
            batch.verified(card,first)
            assertEquals(1,store.get(first.rotationKey))
            batch.verified(card,second)
            assertEquals(0,store.get(second.rotationKey))
            assertEquals(0,store.get(card.rotationKey))
            store.rotate(second.rotationKey)
            store.rotate(second.rotationKey)
            batch.verified(returned,first)
            batch.flush()

            val reopened=Rotations(prefs)
            assertEquals(2,reopened.get(card.rotationKey))
            assertEquals(1,reopened.get(returned.rotationKey))
            reopened.rotate(returned.rotationKey)
            reopened.rotate(returned.rotationKey)
            assertEquals(3,reopened.get(first.rotationKey))
            assertEquals(2,reopened.get(second.rotationKey))
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun existingGalleryEditsOnlyMigrateWhenOnePhotoOwnsTheOldKey() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="gallery-test-"+java.util.UUID.randomUUID()
        val prefs=context.getSharedPreferences(name,android.content.Context.MODE_PRIVATE)
        val single=Item(Entry("DCIM/PICT0001.JPG","one",40,3),source="card",digest=byteArrayOf(1).sha256())
        val other=single.copy(file=single.file.copy(modified=4),digest=byteArrayOf(2).sha256())
        val sameName=other.copy(digest=byteArrayOf(3).sha256())
        try {
            val old=Rotations(prefs)
            old.rotate(single.listingKey)
            old.rotate(other.listingKey)
            val next=Rotations(prefs)
            next.migrate(listOf(single,other,sameName))
            val current=Rotations(prefs)
            assertEquals(1,current.get(single.rotationKey))
            assertEquals(0,current.get(other.rotationKey))
            assertEquals(0,current.get(sameName.rotationKey))
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun sharedCopyKeepsPixelsAndChangesOnlyTheDisplayedOrientation() {
        val original=folder.newFile("original")
        val bitmap=Bitmap.createBitmap(48,32,Bitmap.Config.ARGB_8888)
        for(y in 0 until bitmap.height) for(x in 0 until bitmap.width) {
            bitmap.setPixel(x,y,android.graphics.Color.rgb(x*5,y*7,x+y))
        }
        original.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)) }
        ExifInterface(original).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,"2026:03:28 15:42:08")
            saveAttributes()
        }
        val bytes=original.readBytes()
        val decoded=checkNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
        val item=Item(Entry("DCIM/PICT0001.JPG","one",original.length(),0),local=original,digest=bytes.sha256())
        val cache=folder.newFolder()
        val receipts=hashSetOf<File>()
        for(turns in 1..3) {
            item.withGalleryCopy(cache,turns) { copy ->
                val out=ByteArrayOutputStream()
                copy.write(out)
                val result=out.toByteArray()
                assertTrue(decoded.sameAs(BitmapFactory.decodeByteArray(result,0,result.size)))
                val tags=ExifInterface(result.inputStream())
                assertEquals(turns*90,tags.rotationDegrees)
                assertEquals("2026:03:28 15:42:08",tags.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                assertTrue(receipts.add(copy.receipt))
                copy.receipt.writeText("test")
                assertTrue(copy.alreadyShared { result.inputStream() })
                assertFalse(copy.alreadyShared { bytes.inputStream() })
            }
            assertArrayEquals(bytes,original.readBytes())
            assertTrue(cache.listFiles()!!.isEmpty())
        }
        assertThrows(IllegalStateException::class.java) {
            item.withGalleryCopy(cache,1) { error("Interrupted") }
        }
        assertTrue(cache.listFiles()!!.isEmpty())
        assertArrayEquals(bytes,original.readBytes())
    }
}
