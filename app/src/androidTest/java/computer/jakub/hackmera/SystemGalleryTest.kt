package computer.jakub.hackmera

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.expose
import computer.jakub.hackmera.media.items
import computer.jakub.hackmera.media.verifiedPairs
import computer.jakub.hackmera.media.withGalleryCopy
import computer.jakub.hackmera.media.withdrawShared
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Explicit opt-in on a disposable Android 16 AVD only. Verify the system
 * library's own records and bytes without a connected camera or a cloud app. */
class SystemGalleryTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(app.cacheDir)
    private val resolver=app.contentResolver
    private val runId="HM-test-"+UUID.randomUUID()

    private fun emulator() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("systemGallery")=="emulator")
        check(Build.VERSION.SDK_INT==36 && Build.MODEL.startsWith("sdk_gphone") &&
            Build.HARDWARE.startsWith("ranchu"))
    }

    private fun local(path:String,data:ByteArray,record:ByteArray?=null):Item {
        val dir=folder.newFolder()
        val source=dir.resolve("original").apply { writeBytes(data) }
        if(record!=null) dir.resolve("shot.hmr").writeBytes(record)
        return Item(Entry(path,source.path,source.length(),1700000000000L),
            local=source,source=runId,digest=data.sha256(),recordDigest=record?.sha256().orEmpty())
    }

    private fun exercise(ext:String,original:ByteArray,turns:Int) {
        val video=ext=="AVI"
        val store=if(video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val directory=if(video) "Movies/Hackmera/" else "Pictures/Hackmera/"
        val name="$runId.$ext"
        val item=local("DCIM/$name",original)
        val ids=mutableSetOf<Uri>()
        fun visibleCount()=checkNotNull(resolver.query(store,arrayOf(MediaColumns._ID),
            "${MediaColumns.DISPLAY_NAME}=? AND ${MediaColumns.RELATIVE_PATH}=?",arrayOf(name,directory),null))
            .use { it.count }
        fun publish():Uri {
            val opened=expose(app,item,turns) { true }
            var key:Uri?=null
            item.withGalleryCopy(app.cacheDir,turns) { copy ->
                val uri=Uri.parse(copy.receipt.readText())
                assertEquals("media",uri.authority)
                key=uri
                ids+=uri
                assertTrue(copy.alreadyShared { resolver.openInputStream(Uri.parse(it)) })
            }
            assertEquals(key,opened)
            return opened
        }
        try {
            assertEquals(0,visibleCount())
            val uri=publish()
            assertEquals(1,visibleCount())
            val columns=arrayOf(MediaColumns.DISPLAY_NAME,MediaColumns.RELATIVE_PATH,
                MediaColumns.IS_PENDING,MediaColumns.OWNER_PACKAGE_NAME,MediaColumns.MIME_TYPE)
            checkNotNull(resolver.query(uri,columns,null,null,null)).use {
                assertTrue(it.moveToFirst())
                assertEquals(name,it.getString(0))
                assertEquals(directory,it.getString(1))
                assertEquals(0,it.getInt(2))
                assertEquals(app.packageName,it.getString(3))
                assertTrue(it.getString(4).startsWith(if(video) "video/" else "image/"))
            }
            val saved=checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            if(ext=="JPG" && turns==1) {
                val exif=ExifInterface(saved.inputStream())
                assertEquals(ExifInterface.ORIENTATION_ROTATE_90,exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
            } else assertArrayEquals(original,saved)
            assertEquals(uri,publish())
            assertEquals(1,visibleCount())
            // Android can remove the shared copy independently. Restore just
            // that synthetic copy by user request, without touching the master.
            assertEquals(1,resolver.delete(uri,null,null))
            ids.remove(uri)
            assertEquals(0,visibleCount())
            val fresh=publish()
            assertEquals(1,visibleCount())
            if(!video) {
                assertTrue(runCatching { expose(app,item,turns) { false } }.isFailure)
                // A stale receipt is insufficient, even with an app-owned
                // row whose filename, content type and parent all match.
                val changed=local(item.file.path,saved.clone().apply { this[lastIndex]=(last()+1).toByte() })
                File(changed.local!!.parentFile,"public").writeText(fresh.toString())
                assertEquals(1,withdrawShared(app,changed))
                assertEquals(1,visibleCount())
                assertEquals(0,withdrawShared(app,item))
                assertEquals(0,visibleCount())
                ids.remove(fresh)
            }
            assertArrayEquals(original,checkNotNull(item.local).readBytes())
        } finally {
            ids.forEach { resolver.delete(it,null,null) }
        }
        assertEquals(0,visibleCount())
    }

    private fun jpeg():ByteArray {
        val image=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888)
        val data=ByteArrayOutputStream()
        try {
            image.eraseColor(0xff512846.toInt())
            assertTrue(image.compress(Bitmap.CompressFormat.JPEG,90,data))
        } finally { image.recycle() }
        return data.toByteArray()
    }

    private fun dng():ByteArray {
        val module=app.assets.open("hybrid/v008.arm").use { it.readBytes() }
        val offset=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        assertTrue(offset>=0)
        return module.copyOfRange(offset,offset+740).copyOf(1_843_940)
    }

    private fun avi():ByteArray {
        // The firmware guest produced this flat synthetic clip, with no microphone input.
        val clip=File(app.cacheDir,"test-guest.avi")
        check(clip.length()==1049088L)
        val bytes=clip.readBytes()
        check(bytes.sha256()=="7f94359aefeec6568faf4e1ecf95639182551e098b4e385e0061453e33c54188")
        return bytes
    }

    @Test fun rotatedJpeg() {
        emulator()
        exercise("JPG",jpeg(),1)
    }

    @Test fun singleDngStaysPrivate() {
        emulator()
        val original=dng()
        val item=local("RAW/$runId.DNG",original)
        val result=runCatching { expose(app,item,0) { true } }
        try {
            assertTrue(result.isFailure)
            assertFalse(File(item.local!!.parentFile,"public").exists())
            assertArrayEquals(original,item.open().use { it.readBytes() })
            checkNotNull(resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,arrayOf(MediaColumns._ID),
                "${MediaColumns.DISPLAY_NAME}=? AND ${MediaColumns.OWNER_PACKAGE_NAME}=?",
                arrayOf(item.file.name,app.packageName),null)).use { assertEquals(0,it.count) }
        } finally {
            result.getOrNull()?.let { resolver.delete(it,null,null) }
        }
    }

    @Test fun originalAvi() {
        emulator()
        exercise("AVI",avi(),0)
    }

    /** A separate opt-in for a throwaway folder in the emulator's Files app.
     * Exercise the real provider. Never use Gallery's camera deletion flow. */
    @Test fun providerRoundTrip() {
        emulator()
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("cardProbe")=="MediaProbe")
        val expected="content://com.android.externalstorage.documents/tree/primary%3AMediaProbe"
        check(app.getSharedPreferences("workshop",Context.MODE_PRIVATE).getString("uri",null)==expected) {
            "Select the emulator's internal MediaProbe folder in Hackmera first."
        }
        val tree=Uri.parse(expected)
        check(resolver.persistedUriPermissions.any { it.uri==tree && it.isReadPermission && it.isWritePermission })
        val drive=AndroidDrive(resolver,tree,true)
        val releases=ReleaseIndex(app.assets.open("legacy.json").bufferedReader().use { it.readText() })
        fun checkEmpty() {
            val dirs=drive.children()
            check(dirs.map { it.path }.containsAll(listOf("DCIM","SPIDCIM")))
            for(dir in dirs) {
                check(dir.directory && dir.path in setOf("DCIM","SPIDCIM","RAW","HMETA"))
                check(dir.token=="primary:MediaProbe/${dir.path}" && drive.children(dir).isEmpty())
            }
        }
        checkEmpty()
        val start=inspect(drive,releases)
        check(start.writable && start.files.isEmpty())
        val number=((runId.hashCode() and 0xffff)%10000).toString().padStart(4,'0')
        val jpg="DCIM/PICT$number.JPG"
        val raw="RAW/PICT$number.DNG"
        val movie="DCIM/MOVI$number.AVI"
        val hmr="HMETA/PICT$number.HMR"
        val photo=jpeg()
        val record=ByteArray(100)
        ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("HMR1".toByteArray())
            putInt(8,photo.size)
            put(18,1) // RAW companion
            put(97,8) // v008, mode 0, 800 pixels, matching the DNG
            putInt(4,checksum(record,8))
        }
        val data=mapOf(jpg to photo,raw to dng(),movie to avi(),hmr to record)
        val inputs=listOf(local(jpg,photo,record),local(raw,data.getValue(raw)),local(movie,data.getValue(movie)))
        val library=Collection(folder.newFolder())
        fun verify(items:List<Item>) {
            assertEquals(3,items.size)
            val files=items.associateBy { it.file.path }
            val image=files.getValue(jpg)
            val negative=files.getValue(raw)
            assertEquals(mapOf(image.key to negative,negative.key to image),verifiedPairs(items))
            assertArrayEquals(record,image.captureBytes())
            for(item in items) assertArrayEquals(data.getValue(item.file.path),item.open().use { it.readBytes() })
        }
        fun scan():Card {
            val card=inspect(drive,releases)
            assertEquals(data.keys,card.files.map { it.path }.toSet())
            verify(card.items())
            return card
        }
        // Only remove an exact synthetic file we could have published in
        // this initially empty tree. Keep changed or incomplete files intact.
        fun remove(path:String):Boolean {
            val bytes=data.getValue(path)
            val dir=drive.lookup(null,path.substringBefore('/')) ?: return false
            if(!dir.directory || dir.token!="primary:MediaProbe/${dir.path}") return false
            val entry=drive.lookup(dir,path.substringAfter('/')) ?: return false
            if(entry.directory || entry.path!=path || entry.token!="primary:MediaProbe/$path" ||
                entry.size!=bytes.size.toLong() || !bytes.contentEquals(drive.read(entry,bytes.size))) return false
            return DocumentsContract.deleteDocument(resolver,DocumentsContract.buildDocumentUriUsingTree(tree,entry.token))
        }
        verify(inputs)
        try {
            assertEquals(4,library.returnTo(start,inputs,releases))
            val card=scan()
            val report=runBlocking { library.importCard(card.items()) }
            assertEquals(3,report.verified)
            assertEquals(0,report.empty)
            val saved=library.scan()
            verify(saved)
            assertEquals(0,library.returnTo(card,saved,releases))
            assertTrue(remove(hmr))
            val missing=inspect(drive,releases)
            assertFalse(hmr in missing.index)
            assertTrue(verifiedPairs(missing.items()).isEmpty())
            assertEquals(1,library.returnTo(missing,saved,releases))
            val repaired=scan()
            for(item in card.media) assertEquals(item,repaired.index[item.key])
        } finally {
            for(path in data.keys) remove(path)
        }
        checkEmpty()
    }
}
