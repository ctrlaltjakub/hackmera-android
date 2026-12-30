package computer.jakub.hackmera

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.PhoneThumbnails
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Real Android JPEG decoding with private, synthetic originals only. */
@RunWith(AndroidJUnit4::class) class ThumbnailCacheTest {
    @get:Rule val folder=TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    private fun photo(name:String,width:Int,height:Int):Item {
        val file=folder.newFile(name)
        val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(0xff517da0.toInt())
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)) }
        } finally { bitmap.recycle() }
        return Item(Entry("DCIM/$name",file.path,file.length(),123456),local=file,
            source="synthetic",digest=file.readBytes().sha256())
    }

    @Test fun repeatedLookupReusesBitmapAndEmptyLibraryEvictsBothCopies()=runBlocking {
        val cache=PhoneThumbnails().previews
        val shot=photo("PICT0001.JPG",960,720)
        val preview=cache.load(shot)
        val bitmap=checkNotNull(preview.bitmap)
        assertEquals(288,bitmap.width)
        assertEquals(216,bitmap.height)
        assertEquals(shot.rotationKey,preview.rotationKey)

        // A rescan creates new Item instances. Hide the synthetic source so
        // a second decode of the original cannot pass as a cache hit.
        val original=checkNotNull(shot.local)
        val parked=folder.root.resolve("parked")
        assertTrue(original.renameTo(parked))
        cache.retain(listOf(shot.copy()))
        assertSame(bitmap,cache.get(shot.key)?.bitmap)
        assertSame(bitmap,cache.load(shot.copy()).bitmap)

        cache.retain(emptyList())
        assertNull(cache.get(shot.key))
        // A forgotten compressed preview could still be decoded here.
        assertNull(cache.load(shot).bitmap)
        assertTrue(parked.renameTo(original))
        assertNotSame(bitmap,checkNotNull(cache.load(shot).bitmap))
    }

    @Test fun selectiveRetentionKeepsPortraitAspectAndNeverEnlargesSmallOriginals()=runBlocking {
        val cache=PhoneThumbnails().previews
        val portrait=photo("PICT0002.JPG",720,960)
        val small=photo("PICT0003.JPG",120,80)
        val tall=checkNotNull(cache.load(portrait).bitmap)
        val tiny=checkNotNull(cache.load(small).bitmap)
        assertEquals(216,tall.width)
        assertEquals(288,tall.height)
        assertEquals(120,tiny.width)
        assertEquals(80,tiny.height)
        cache.retain(listOf(portrait))
        assertSame(tall,cache.get(portrait.key)?.bitmap)
        assertNull(cache.get(small.key))
    }
}
