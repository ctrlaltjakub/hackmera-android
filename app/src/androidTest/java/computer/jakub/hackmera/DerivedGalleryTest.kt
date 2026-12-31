package computer.jakub.hackmera

import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.ui.galleryTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CancellationException

/** Synthetic images, an in-memory card and a dedicated private cache.
 * Inspect the share request without launching a recipient or using MediaStore. */
class DerivedGalleryTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(File(app.cacheDir,"outgoing").apply { mkdirs() })
    private val library by lazy { Collection(folder.newFolder()).also { it.privacy.load() } }
    private val recipe=Simulation.example().copy(name="Słońce / 夕暮れ")
    private val rawKey="original:"+"8f".repeat(32)
    private val sharing by lazy {
        // Resolve the real provider's root before narrowing the share cache
        // to the fixture. Even expire() can only see this test's files.
        FileProvider.getUriForFile(app,app.packageName+".share",folder.root)
        Sharing(object:ContextWrapper(app) {
            override fun getCacheDir():File=folder.root
        })
    }

    private fun jpeg(color:Int):ByteArray {
        val image=Bitmap.createBitmap(800,600,Bitmap.Config.ARGB_8888)
        val bytes=ByteArrayOutputStream()
        try {
            image.eraseColor(color)
            assertTrue(image.compress(Bitmap.CompressFormat.JPEG,94,bytes))
        } finally { image.recycle() }
        return bytes.toByteArray()
    }

    private fun develop(privatePhoto:Boolean=false,color:Int=0xff268970.toInt())=
        library.develop(jpeg(color),800,recipe,rawKey,privatePhoto) {}

    private fun tags(bytes:ByteArray) {
        val exif=ExifInterface(bytes.inputStream())
        val tag=checkNotNull(exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
        assertEquals(developedTag(800,recipe),tag)
        assertEquals("Hackmera Studio",exif.getAttribute(ExifInterface.TAG_SOFTWARE))
        assertEquals(recipe.values,Raw.description(tag)?.values)
        assertEquals(recipe.name,Raw.description(tag)?.name)
        val contents=bytes.toString(Charsets.ISO_8859_1)
        for(privateText in listOf(rawKey,rawKey.removePrefix("original:"),rawKey.toByteArray().sha256(),
                library.folder.absolutePath)) assertFalse(contents.contains(privateText))
    }

    @Test fun reopenAndRedevelopKeepOnePrivatePhotoAndItsRecipe() {
        val start=System.currentTimeMillis()
        val copy=develop(true)
        assertTrue(copy.file.modified in start..System.currentTimeMillis())
        assertNull(copy.galleryTags().date)
        assertTrue(copy.developed)
        assertTrue(copy.canReturnToCard)
        assertNull(copy.record)
        assertTrue(copy.recordDigest.isEmpty())
        val bytes=copy.open().use { it.readBytes() }
        assertEquals(copy.digest,bytes.sha256())
        tags(bytes)
        assertEquals(copy.digest,develop(false).digest)
        val reopened=Collection(library.folder)
        reopened.privacy.load()
        val saved=reopened.scan().single()
        assertEquals(copy,saved)
        assertEquals("Film simulation · "+recipe.name,saved.galleryTags().look)
        assertEquals(true,reopened.privacy.marked(saved))
        assertFalse(reopened.privacy.canPublish(saved,false))
        assertTrue(reopened.privacy.canPublish(saved,true))
    }

    @Test fun developedJpegKeepsTheRawTimeInTheLibraryAndInThePhoto() {
        val local=LocalDateTime.of(2024,6,18,0,17,23)
        val taken=local.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val bytes=jpeg(0xff268970.toInt())
        fun save()=library.develop(bytes,800,recipe,rawKey,false,taken) {}
        val copy=save()
        assertEquals(copy.digest,save().digest)
        val reopened=Collection(library.folder).scan().single()
        assertEquals(taken,reopened.file.modified)
        assertEquals(local,reopened.galleryTags().date)
        val exif=reopened.open().use { ExifInterface(it) }
        val offset=checkNotNull(exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        assertEquals(6,offset.length)
        assertEquals(taken,local.toInstant(ZoneOffset.of(offset)).toEpochMilli())
        tags(reopened.open().use { it.readBytes() })
    }

    @Test fun interruptedDevelopmentLeavesNoOriginalOrTemporaryFile() {
        var checks=0
        assertThrows(CancellationException::class.java) {
            library.develop(jpeg(0xff5110bf.toInt()),800,recipe,rawKey,false) {
                if(++checks==2) throw CancellationException()
            }
        }
        assertTrue(library.scan().isEmpty())
        assertTrue(library.folder.listFiles()!!.isEmpty())
    }

    @Test fun explicitReturnAndReimportCarryTheExactRecipeAndPrivacyWithoutACompanionRaw() {
        val releases=ReleaseIndex("""{"v008":{"version":"1","sha256":"one","previous":{}},"v012":{"version":"2","sha256":"two","previous":{}}}""")
        val drive=CardFiles()
        val before=inspect(drive,releases)
        val saved=develop(true)
        assertTrue(before.media.isEmpty())
        assertEquals(2,library.returnTo(before,returnDestinations(before,listOf(saved)) {},releases))
        val fresh=inspect(drive,releases)
        assertEquals(1,fresh.photos)
        assertEquals(0,fresh.raw)
        assertEquals(2,fresh.files.size)
        val camera=fresh.items().single()
        assertNull(camera.record)
        assertEquals("Film simulation · "+recipe.name,camera.galleryTags().look)
        val bytes=camera.open().use { it.readBytes() }
        tags(bytes)
        assertArrayEquals(saved.local!!.readBytes(),bytes)
        assertEquals(saved.digest,drive.readPrivacy(fresh.files.single { it.privacyMarker }))
        assertEquals(0,library.returnTo(fresh,returnDestinations(fresh,listOf(saved)) {},releases))
        val other=Collection(folder.newFolder())
        other.privacy.load()
        val imported=other.import(camera)
        assertEquals(saved.digest,imported.digest)
        assertEquals(true,other.privacy.marked(imported))
        assertFalse(other.privacy.canPublish(imported,false))
        assertEquals(saved.galleryTags().look,imported.galleryTags().look)
    }

    private fun share(items:List<Item>,turns:Int=0,active:(Item)->Unit={})=runBlocking {
        sharing.prepare(items,library.privacy,{ turns },active) {}
    }

    private fun contents(uri:Uri):ByteArray {
        assertEquals("content",uri.scheme)
        assertEquals(app.packageName+".share",uri.authority)
        return checkNotNull(app.contentResolver.openInputStream(uri)).use { it.readBytes() }
    }

    @Suppress("DEPRECATION")
    @Test fun sharingGrantsReadOnlyRotatedTemporaryCopiesAndLeavesOriginalsUnchanged() {
        val first=develop()
        val second=develop(color=0xff6832d4.toInt())
        val bytes=first.local!!.readBytes()
        val single=share(listOf(first),turns=1)
        assertEquals(Intent.ACTION_SEND,single.action)
        assertEquals("image/jpeg",single.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,single.flags)
        val uri=checkNotNull(single.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals(uri,single.clipData!!.getItemAt(0).uri)
        val rotated=contents(uri)
        tags(rotated)
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface(rotated.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
        assertArrayEquals(bytes,first.local!!.readBytes())
        val multiple=share(listOf(first,second))
        assertEquals(Intent.ACTION_SEND_MULTIPLE,multiple.action)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,multiple.flags)
        val streams=checkNotNull(multiple.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals(2,multiple.clipData!!.itemCount)
        assertEquals(2,streams.distinct().size)
        for((i,source) in listOf(first,second).withIndex()) {
            assertEquals(streams[i],multiple.clipData!!.getItemAt(i).uri)
            assertArrayEquals(source.local!!.readBytes(),contents(streams[i]))
        }
        sharing.expire(System.currentTimeMillis()+25*60*60*1000L)
        assertTrue(folder.root.resolve("outgoing").listFiles()!!.isEmpty())
        assertArrayEquals(bytes,first.local!!.readBytes())
        assertTrue(second.local!!.isFile)
    }

    @Test fun privateSelectionCancellationAndChangedBytesDiscardTheWholeShare() {
        val visible=develop()
        val hidden=develop(true,0xff6823da.toInt())
        fun clean()=assertTrue(folder.root.resolve("outgoing").listFiles()!!.isEmpty())
        assertThrows(IllegalStateException::class.java) { share(listOf(visible,hidden)) }
        clean()
        assertThrows(CancellationException::class.java) {
            share(listOf(visible,visible)) { throw CancellationException() }
        }
        clean()
        val bytes=visible.local!!.readBytes()
        bytes[bytes.lastIndex]=(bytes.last()+1).toByte()
        visible.local!!.writeBytes(bytes)
        assertThrows(IllegalStateException::class.java) { share(listOf(visible)) }
        clean()
        assertTrue(hidden.local!!.isFile)
    }

    private class CardFiles:Drive {
        override val id="synthetic"
        override val canWrite=true
        private val data=linkedMapOf<String,ByteArray?>("DCIM" to null)
        private fun entry(path:String):Entry {
            val bytes=data.getValue(path)
            return Entry(path,path,bytes?.size?.toLong() ?: 0L,0,bytes==null)
        }
        override fun children(folder:Entry?)=data.keys.filter {
            it.substringBeforeLast('/',"")==folder?.path.orEmpty()
        }.map(::entry)
        override fun open(file:Entry)=checkNotNull(data.getValue(file.path)).inputStream()
        override fun create(folder:Entry?,name:String,directory:Boolean):Entry {
            val path=(folder?.let { it.path+"/" } ?: "")+name.checkedName()
            check(path !in data)
            data[path]=if(directory) null else byteArrayOf()
            return entry(path)
        }
        override fun writeNew(file:Entry,write:(OutputStream)->Unit) {
            check(data.getValue(file.path)?.isEmpty()==true)
            val output=ByteArrayOutputStream()
            write(output)
            data[file.path]=output.toByteArray()
        }
        override fun rename(file:Entry,name:String):Entry {
            val path=file.path.substringBeforeLast('/')+"/"+name.checkedName()
            check(path !in data)
            data[path]=checkNotNull(data.remove(file.path))
            return entry(path)
        }
        override fun delete(file:Entry):Unit=error("Unexpected deletion")
    }
}
