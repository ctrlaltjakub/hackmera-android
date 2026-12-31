package computer.jakub.hackmera

import android.app.Application
import android.content.ContentUris
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.DeletionChoices
import computer.jakub.hackmera.media.developed
import computer.jakub.hackmera.media.expose
import computer.jakub.hackmera.film.Frame
import computer.jakub.hackmera.film.Simulation
import androidx.exifinterface.media.ExifInterface
import org.junit.After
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

/** Opt in with -e systemGallery emulator, like SystemGalleryTest. No camera,
 * personal phone library or persistent preferences are used in this test. */
class PhoneGalleryBackfillTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(context.cacheDir)
    @get:Rule val test=createComposeRule()
    private val prefix="HM-backfill-"+UUID.randomUUID()
    private val preferences=mutableSetOf<String>()
    private val app=object:Application() {
        init { attachBaseContext(context) }
        override fun getNoBackupFilesDir():File=folder.root
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
            preferences+=prefix+name
            return context.getSharedPreferences(prefix+name,mode)
        }
    }
    private lateinit var hub:Hub
    private val resolver=context.contentResolver

    @After fun clearPreferences() { preferences.forEach { context.deleteSharedPreferences(it) } }

    private fun jpeg(colour:Int):ByteArray {
        val image=Bitmap.createBitmap(64,48,Bitmap.Config.ARGB_8888)
        val out=ByteArrayOutputStream()
        try {
            image.eraseColor(colour)
            check(image.compress(Bitmap.CompressFormat.JPEG,90,out))
        } finally { image.recycle() }
        return out.toByteArray()
    }

    // One silent MJPEG frame. Keep the fixture self-contained, including on
    // an empty emulator with no recorded videos or guest firmware assets.
    private fun avi(frame:ByteArray):ByteArray {
        val padded=frame.size+frame.size%2
        val b=ByteBuffer.allocate(256+padded).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(s:String) { b.put(s.toByteArray()) }
        fun ints(vararg fields:Int) { for(field in fields) b.putInt(field) }
        tag("RIFF"); ints(b.capacity()-8); tag("AVI ")
        tag("LIST"); ints(192); tag("hdrl")
        tag("avih"); ints(56,1_000_000,frame.size,0,16,1,0,1,frame.size,64,48,0,0,0,0)
        tag("LIST"); ints(116); tag("strl")
        tag("strh"); ints(56); tag("vidsMJPG")
        ints(0,0,0,1,1,0,1,frame.size,-1,0,0,64+(48 shl 16))
        tag("strf"); ints(40,40,64,48,1+(24 shl 16)); tag("MJPG")
        ints(frame.size,0,0,0,0)
        tag("LIST"); ints(12+padded); tag("movi00dc"); ints(frame.size); b.put(frame)
        if(padded!=frame.size) b.put(0)
        tag("idx1"); ints(16); tag("00dc"); ints(16,4,frame.size)
        check(!b.hasRemaining())
        return b.array()
    }

    private data class Row(val uri:Uri,val name:String,val pending:Int)

    // Include auto-renamed duplicates, such as a second "name (1).jpg".
    private fun rows():List<Row> = buildList {
        val stores=listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "DCIM/Camera/",
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "DCIM/Camera/")
        val columns=arrayOf(MediaColumns._ID,MediaColumns.DISPLAY_NAME,MediaColumns.IS_PENDING)
        val where="${MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaColumns.OWNER_PACKAGE_NAME}=? AND ${MediaColumns.RELATIVE_PATH}=?"
        for((store,directory) in stores) {
            val args=arrayOf("$prefix%",context.packageName,directory)
            checkNotNull(resolver.query(store,columns,where,args,MediaColumns._ID)).use { cursor ->
                while(cursor.moveToNext()) add(Row(ContentUris.withAppendedId(store,cursor.getLong(0)),
                    cursor.getString(1),cursor.getInt(2)))
            }
        }
    }

    private fun visibility(enabled:Boolean) {
        test.runOnIdle { hub.setVisibility(enabled) }
        test.waitUntil(20_000) { hub.busy==null }
        test.runOnIdle {
            assertNull(hub.problem)
            assertEquals(enabled,hub.galleryPublic)
        }
    }

    @Test fun enablingPublishesPriorImportsOnceWhileSensitivePhotosStayPrivate() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("systemGallery")=="emulator")
        check(Build.VERSION.SDK_INT>=29 && Build.MODEL.startsWith("sdk_gphone") && Build.HARDWARE.startsWith("ranchu"))
        val library=Collection(folder.root.resolve("gallery"))
        fun store(name:String,data:ByteArray):Item {
            val entry=Entry("DCIM/$prefix-$name",name,data.size.toLong(),1700000000000L)
            val item=Item(entry,source=prefix.toByteArray().sha256())
            return library.store(item,data.sha256(),null,{}) { data.inputStream() }
        }
        val photo=store("visible.jpg",jpeg(0xff512846.toInt()))
        val clip=store("video.avi",avi(jpeg(0xff428e8e.toInt())))
        val hidden=store("private.jpg",jpeg(0xff176c24.toInt()))
        val raw=store("source.dng",byteArrayOf(1,2,3,4))
        library.privacy.change(setOf(hidden.digest),true)
        val originals=library.scan()
        test.setContent { hub=viewModel<Hub> { Hub(app) } }
        test.waitUntil(10_000) { hub.phone.size==4 }
        test.runOnIdle {
            assertFalse(hub.galleryPublic)
            assertEquals(true,hub.isNsfw(hidden))
            assertFalse(hub.canPublish(hidden))
            assertTrue(hub.canPublish(raw)) // Explicit legacy export remains separate from sync.
        }
        assertTrue(rows().isEmpty())
        try {
            val legacy=expose(context,photo,0) { true }
            val legacyVideo=expose(context,clip,0) { true }
            visibility(true)
            val first=rows()
            assertEquals(listOf(legacy,legacyVideo),first.map { it.uri })
            assertEquals(listOf(photo.file.name,clip.file.name),first.map { it.name })
            for((row,item) in first.zip(listOf(photo,clip))) {
                assertEquals(0,row.pending)
                val bytes=checkNotNull(resolver.openInputStream(row.uri)).use { it.readBytes() }
                assertEquals(item.digest,bytes.sha256())
            }

            visibility(false)
            assertEquals(first,rows())
            visibility(true)
            assertEquals(first,rows())
            assertEquals(originals.sortedBy { it.key },library.scan().sortedBy { it.key })
            test.runOnIdle { hub.rotate(photo.rotationKey) }
            test.waitUntil(10_000) {
                val now=rows()
                now.size==2 && now.none { it.uri==legacy } && now.any { it.uri==legacyVideo }
            }
            val rotated=rows().first()
            val tags=checkNotNull(resolver.openInputStream(rotated.uri)).use { ExifInterface(it) }
            assertEquals(ExifInterface.ORIENTATION_ROTATE_90,tags.getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
            checkNotNull(resolver.query(rotated.uri,arrayOf(MediaColumns.DATE_TAKEN,MediaColumns.DATE_MODIFIED),null,null,null)).use {
                assertTrue(it.moveToFirst())
                assertEquals(photo.file.modified,if(it.isNull(0)) it.getLong(1)*1000 else it.getLong(0))
            }
            var plan:DeletionChoices?=null
            test.runOnIdle { hub.reviewDeletion(listOf(photo,clip)) { plan=it } }
            test.waitUntil(10_000) { hub.busy==null }
            test.runOnIdle { hub.deleteMedia(checkNotNull(plan).phone,null) {} }
            test.waitUntil(10_000) { hub.busy==null }
            assertTrue(rows().isEmpty())
            test.runOnIdle { assertEquals(2,hub.deleted.size);hub.recover(hub.deleted) }
            test.waitUntil(10_000) { hub.busy==null }
            assertEquals(2,rows().size)
            assertEquals(originals.sortedBy { it.key },library.scan().sortedBy { it.key })
            test.runOnIdle { hub.setNsfw(listOf(photo),true) }
            test.waitUntil(10_000) { hub.busy==null }
            assertEquals(listOf(clip.file.name),rows().map { it.name })
            test.runOnIdle { hub.setNsfw(listOf(photo),false) }
            test.waitUntil(10_000) { hub.busy==null }
            assertEquals(2,rows().size)
            val shared=rows().first().uri
            val edited=jpeg(0xff709ef1.toInt())
            checkNotNull(resolver.openOutputStream(shared,"wt")).use { it.write(edited) }
            test.runOnIdle { hub.reviewDeletion(listOf(photo)) { plan=it } }
            test.waitUntil(10_000) { hub.busy==null }
            test.runOnIdle { hub.deleteMedia(checkNotNull(plan).phone,null) {} }
            test.waitUntil(10_000) { hub.busy==null }
            assertArrayEquals(edited,checkNotNull(resolver.openInputStream(shared)).use { it.readBytes() })
            test.runOnIdle { hub.recover(hub.deleted) }
            test.waitUntil(10_000) { hub.busy==null }
            for(item in originals) assertEquals(item.digest,item.open().use { it.readBytes() }.sha256())
        } finally {
            // Only our uniquely named, app-owned rows in the test directories.
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
        assertTrue(rows().isEmpty())
    }

    @Test fun wholeGalleryUpgradeReusesPriorRowsAndSkipsRawWithoutUserInteraction() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("systemGallery")=="emulator")
        check(Build.VERSION.SDK_INT>=29 && Build.MODEL.startsWith("sdk_gphone") && Build.HARDWARE.startsWith("ranchu"))
        val library=Collection(folder.root.resolve("gallery"))
        fun original(name:String,data:ByteArray):Item {
            val entry=Entry("DCIM/$prefix-$name",name,data.size.toLong(),1700000000000L)
            return library.store(Item(entry,source=prefix.toByteArray().sha256()),data.sha256(),null,{}) { data.inputStream() }
        }
        val before=original("before.jpg",jpeg(0xff6e1d82.toInt()))
        val video=original("movie.avi",avi(jpeg(0xff242493.toInt())))
        val raw=original("private.dng",byteArrayOf(11,15,7))
        val edited=original("other.jpg",jpeg(0xff856598.toInt()))
        val old=expose(context,before,0) { true }
        val prefs=app.getSharedPreferences("workshop",0)
        prefs.edit().putBoolean("public",true).putBoolean("galleryBackfilled",true).commit()
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app) } }
            test.waitUntil(15_000) { prefs.getBoolean("cameraRollMigrated",false) || hub.earlierImportsPending }
            assertFalse(hub.earlierImportsPending)
            val copies=rows()
            assertEquals(3,copies.size)
            assertEquals(setOf(before.file.name,video.file.name,edited.file.name),copies.map { it.name }.toSet())
            assertTrue(copies.any { it.uri==old })
            assertFalse(raw.local!!.parentFile!!.resolve("public").exists())
            visibility(true)
            assertEquals(copies,rows())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun developOneTapSyncsOnlyTheFinishedJpegAndRespectsPrivacy() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("systemGallery")=="emulator")
        check(Build.VERSION.SDK_INT>=29 && Build.MODEL.startsWith("sdk_gphone") && Build.HARDWARE.startsWith("ranchu"))
        val library=Collection(folder.root.resolve("gallery"))
        val marked="fa".repeat(32)
        library.privacy.change(setOf(marked),true)
        test.setContent { hub=viewModel<Hub> { Hub(app) } }
        test.waitForIdle()
        visibility(true)
        val frame=Frame(ByteArray(1152000),960,"Example","original:"+"ac".repeat(32))
        val privateFrame=Frame(ByteArray(1152000) { 0x55 },960,"Hidden","original:"+marked)
        try {
            for(source in listOf(frame,privateFrame)) {
                test.runOnIdle { hub.saveDeveloped(listOf(source),Simulation.example()) }
                test.waitUntil(20_000) { hub.busy==null }
                test.runOnIdle { assertNull(hub.problem) }
            }
            val results=library.scan()
            assertEquals(2,results.size)
            assertTrue(results.all { it.developed })
            val (shown,hidden)=results.partition { hub.isNsfw(it)==false }
            val uri=Uri.parse(shown.single().local!!.parentFile!!.resolve("public").readText())
            assertFalse(hidden.single().local!!.parentFile!!.resolve("public").exists())
            checkNotNull(resolver.query(uri,arrayOf(MediaColumns.RELATIVE_PATH),null,null,null)).use {
                assertTrue(it.moveToFirst())
                assertEquals("DCIM/Camera/",it.getString(0))
            }
        } finally {
            for(item in library.scan()) {
                val file=item.local!!.parentFile!!.resolve("public")
                if(file.isFile) resolver.delete(Uri.parse(file.readText()),null,null)
            }
        }
    }
}
