package computer.jakub.hackmera

import android.app.Application
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import computer.jakub.hackmera.ui.OldRawCopies
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Collection
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.media.payload
import computer.jakub.hackmera.media.DeletionChoices
import computer.jakub.hackmera.media.GalleryFailure
import computer.jakub.hackmera.media.withGalleryCopy
import computer.jakub.hackmera.media.developed
import computer.jakub.hackmera.media.expose
import computer.jakub.hackmera.media.galleryMime
import computer.jakub.hackmera.media.matchesExport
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
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

// One silent MJPEG frame. Keep the fixture self-contained, including on
// an empty emulator with no recorded videos or guest firmware assets.
internal fun avi(frame:ByteArray):ByteArray {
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
    private val library by lazy { Collection(folder.root.resolve("gallery")) }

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

    private data class Row(val uri:Uri,val name:String,val pending:Int,val directory:String)

    // Include auto-renamed duplicates and any stray copies in Camera.
    private fun rows(trashed:Boolean=false):List<Row> = buildList {
        val stores=listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        val columns=arrayOf(MediaColumns._ID,MediaColumns.DISPLAY_NAME,MediaColumns.IS_PENDING,MediaColumns.RELATIVE_PATH)
        val where="${MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaColumns.OWNER_PACKAGE_NAME}=?"
        for(store in stores) {
            val args=Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION,where)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,arrayOf("%$prefix%",context.packageName))
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER,MediaColumns._ID)
                if(Build.VERSION.SDK_INT>=30) {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,if(trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
                }
            }
            checkNotNull(resolver.query(store,columns,args,null)).use { cursor ->
                while(cursor.moveToNext()) add(Row(ContentUris.withAppendedId(store,cursor.getLong(0)),
                    cursor.getString(1),cursor.getInt(2),cursor.getString(3)))
            }
        }
    }

    // MediaStore uses milliseconds for DATE_TAKEN and seconds for DATE_MODIFIED.
    private fun assertGalleryDate(uri:Uri,expected:Long) {
        val columns=arrayOf(MediaColumns.DATE_TAKEN,MediaColumns.DATE_MODIFIED)
        checkNotNull(resolver.query(uri,columns,null,null,null)).use {
            assertTrue(it.moveToFirst())
            assertFalse(it.isNull(1))
            assertEquals(expected/1000,it.getLong(1))
            assertEquals(expected,if(it.isNull(0)) it.getLong(1)*1000 else it.getLong(0))
        }
    }

    private fun sync() {
        test.waitUntil(20_000) { hub.galleryReady }
        test.runOnIdle { hub.syncPhoneGallery() }
        test.waitUntil(20_000) { hub.busy==null }
        test.runOnIdle {
            assertNull(hub.problem)
            assertTrue(hub.galleryPublic)
        }
    }

    private fun emulator() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("systemGallery")=="emulator")
        check(Build.VERSION.SDK_INT>=29 && Build.MODEL.startsWith("sdk_gphone") && Build.HARDWARE.startsWith("ranchu"))
    }

    private fun store(name:String,data:ByteArray,modified:Long=1700000000000L):Item {
        val entry=Entry("DCIM/$prefix-$name",name,data.size.toLong(),modified)
        val item=Item(entry,source=prefix.toByteArray().sha256())
        return library.store(item,data.sha256(),null,{}) { data.inputStream() }
    }

    // Seed an old export independently of the current publisher. Android
    // initially dates this byte-for-byte copy to the time it was written.
    private fun oldGalleryCopy(item:Item,pending:Boolean=false):Uri {
        val mime=checkNotNull(item.galleryMime)
        val video=mime.startsWith("video/")
        val store=if(video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val row=ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME,item.file.name)
            put(MediaColumns.RELATIVE_PATH,if(video) "Movies/Hackmera/" else "Pictures/Hackmera/")
            put(MediaColumns.MIME_TYPE,mime)
            put(MediaColumns.IS_PENDING,1)
        }
        val uri=checkNotNull(resolver.insert(store,row))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { output -> item.open().use { it.copyTo(output) } }
            if(!pending) assertEquals(1,resolver.update(uri,ContentValues().apply { put(MediaColumns.IS_PENDING,0) },null,null))
            item.local!!.parentFile!!.resolve("public").writeText(uri.toString())
            return uri
        } catch(e:Throwable) {
            resolver.delete(uri,null,null)
            throw e
        }
    }

    @Test fun interruptedPublicationKeepsItsLinkAndResumesWithoutDuplicates() {
        emulator()
        val item=store("pending.jpg",jpeg(0xff236476.toInt()))
        val uri=oldGalleryCopy(item,pending=true)
        try {
            // A rejected replacement must not orphan the earlier receipt.
            item.withGalleryCopy(context.cacheDir,0) { copy ->
                val other=ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,1)
                val failed=runCatching {
                    copy.publish(context.cacheDir,other) {
                        assertEquals(other.toString(),copy.receipt.readText())
                        error("Provider refused the change")
                    }
                }
                assertEquals("Provider refused the change",failed.exceptionOrNull()?.message)
                assertEquals(uri.toString(),copy.receipt.readText())
            }
            test.setContent { hub=viewModel<Hub> { Hub(app) } }
            test.waitUntil(10_000) { hub.phone.size==1 }
            sync()
            assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
            assertEquals(uri,rows().single().uri)
            assertEquals(0,rows().single().pending)
            assertGalleryDate(uri,item.file.modified)
            sync()
            assertEquals(uri,rows().single().uri)
        } finally {
            resolver.delete(uri,null,null)
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun galleryPickerRejectsOtherProvidersVolumesAndFoldersBeforeTakingPermission() {
        val grants=GalleryGrants(app)
        val authority="com.android.externalstorage.documents"
        fun tree(id:String,provider:String=authority)=DocumentsContract.buildTreeDocumentUri(provider,id)
        for(folder in listOf("Pictures","Movies")) {
            val id="$folder/Hackmera"
            val other=if(folder=="Movies") "Pictures" else "Movies"
            for(uri in listOf(tree("primary:"),tree("primary:$other"),tree("primary:$other/Hackmera"),
                tree("primary:$id/Another"),tree("primary:$folder/Other"),tree("primary:Documents/Hackmera"),
                tree("1000-3333:$id"),tree("primary:$id","unknown.provider"))) {
                assertThrows(IllegalArgumentException::class.java) { grants.accept(id,uri) }
            }
        }
    }

    @Test fun afterReinstallSameNumberAndTimeDoNotMatchAnotherPhotoButTheActualExportIsReused() {
        emulator()
        val source=jpeg(0xff719088.toInt())
        val original=store("prior.jpg",source)
        val uri=expose(context,original,1,roll=true) { true }
        try {
            val shared=checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val hash=shared.sha256()
            val oldEntry=original.file.copy(path="Recovered/"+original.file.name,size=shared.size.toLong())
            val earlier=library.store(Item(oldEntry,source="recovered-gallery"),hash,null,{}) { shared.inputStream() }
            val payload=computer.jakub.hackmera.media.PhonePayload
            payload.enable(app)
            payload.publicCopy(app,earlier,uri).replace(checkNotNull(earlier.local))
            check(original.local!!.parentFile!!.resolve("public-1").delete())
            var rotation=-1
            val migrate=computer.jakub.hackmera.media.GalleryRecovery(app,library,{ _,angle -> rotation=angle }) { true }
            val unrelated=store("prior.jpg",jpeg(0xffa0648a.toInt()))
            assertFalse(migrate.adopt(unrelated,listOf(earlier)))
            assertTrue(earlier.local!!.isFile)
            assertNull(unrelated.payload())
            // Same camera file, different timestamp after changing time zones.
            val camera=original.copy(file=original.file.copy(modified=original.file.modified+3600000L))
            assertTrue(migrate.adopt(camera,listOf(earlier)))
            assertFalse(migrate.adopt(camera,listOf(earlier)))
            assertEquals(1,rotation)
            assertFalse(earlier.local!!.exists())
            assertEquals(uri.toString(),original.payload()?.public?.uri)
            assertArrayEquals(source,original.open().use { it.readBytes() })
            assertEquals(listOf(uri),rows().map { it.uri })
            assertArrayEquals(shared,checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally { resolver.delete(uri,null,null) }
    }

    @Test fun datedAndRotatedCandidateRequiresTheExactExportEvenWithoutAReceipt() {
        emulator()
        val photo=store("prior.jpg",jpeg(0xffbb7624.toInt()))
        val uri=expose(context,photo,1,roll=true) { true }
        try {
            val exported=checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val size=exported.size.toLong()
            check(photo.local!!.parentFile!!.resolve("public-1").delete())
            photo.withGalleryCopy(context.cacheDir,0) { assertFalse(it.matchesExport(context,photo,uri,size)) }
            photo.withGalleryCopy(context.cacheDir,1) { copy ->
                assertTrue(copy.matchesExport(context,photo,uri,size))
                assertFalse(copy.matchesExport(context,photo,uri,size+1))
                val changed=exported.lastIndex-10
                exported[changed]=(exported[changed].toInt() xor 1).toByte()
                checkNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(exported) }
                assertFalse(copy.matchesExport(context,photo,uri,size))
                assertFalse(copy.receipt.exists())
            }
        } finally { resolver.delete(uri,null,null) }
    }

    @Test fun anInterruptedDocumentDeleteCannotAssumeAbsenceWhenAccessIsLost() {
        emulator()
        val grants=GalleryGrants(app)
        Assume.assumeTrue(grants.granted("Pictures/Hackmera")==null)
        val bytes=jpeg(0xff874126.toInt())
        val entry=Entry("DCIM/PICT0249.JPG","test",bytes.size.toLong(),1700000000000L)
        val photo=library.store(Item(entry,source=prefix),bytes.sha256(),null,{}) { bytes.inputStream() }
        val tree=DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents","primary:Pictures")
        val saved=DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Pictures/Hackmera/PICT0249 (1).JPG")
        val receipt=photo.local!!.parentFile!!.resolve("public").apply { writeText(saved.toString()) }
        assertThrows(GalleryPermission::class.java) { grants.interruptedLink(photo) }
        assertThrows(GalleryPermission::class.java) { grants.resumeExisting(photo) }
        assertNull(photo.payload())
        assertArrayEquals(bytes,photo.open().use { it.readBytes() })
        assertEquals(saved.toString(),receipt.readText())
    }

    @Test fun alpha11UpgradeRepairsDatesAndIncludesUnsharedPhotosWithoutDuplicates() {
        emulator()
        val photo=store("old.jpg",jpeg(0xff425271.toInt()))
        val clip=store("old.avi",avi(jpeg(0xff512916.toInt())),1664321000000L)
        val unshared=store("unshared.jpg",jpeg(0xff641489.toInt()))
        val hidden=store("hidden.jpg",jpeg(0xff527e89.toInt()))
        library.privacy.change(setOf(hidden.digest),true)
        try {
            val copies=listOf(photo,clip).associateWith(::oldGalleryCopy)
            val before=rows()
            assertEquals(copies.values.toList(),before.map { it.uri })
            for((item,uri) in copies) {
                checkNotNull(resolver.query(uri,arrayOf(MediaColumns.DATE_MODIFIED),null,null,null)).use {
                    assertTrue(it.moveToFirst())
                    assertNotEquals(item.file.modified/1000,it.getLong(0))
                }
            }
            val prefs=app.getSharedPreferences("workshop",0)
            prefs.edit().putBoolean("public",true).putBoolean("galleryBackfilled",true)
                .putBoolean("galleryIncludesExisting",true).putBoolean("hackmeraFoldersMigrated",true).commit()
            test.setContent { hub=viewModel<Hub> { Hub(app) } }
            test.waitUntil(15_000) { hub.galleryReady }
            assertTrue(prefs.getBoolean("hackmeraDatesMigrated",false))
            assertEquals(before,rows().filter { it.uri in copies.values })
            for((item,uri) in copies) {
                assertGalleryDate(uri,item.file.modified)
                assertEquals(item.digest,checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }.sha256())
                assertEquals(item.digest,item.open().use { it.readBytes() }.sha256())
            }
            assertTrue(unshared.local!!.parentFile!!.resolve("public").exists())
            assertEquals(3,rows().size)
            assertFalse(hidden.local!!.parentFile!!.resolve("public").exists())
            assertTrue(hub.galleryFailures.isEmpty())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun charmeraColonDateSurvivesMidnightBeforeTheFirstGalleryScan() {
        emulator()
        val file=folder.newFile("colon.jpg").apply { writeBytes(jpeg(0xff482431.toInt())) }
        val standard="2025:03:04 23:59:59"
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,standard)
            saveAttributes()
        }
        val bytes=file.readBytes()
        // Recreate the camera's exact nonstandard separator independently
        // of the app date writer. The card finished saving two seconds later.
        val pos=bytes.toString(Charsets.ISO_8859_1).indexOf(standard)
        assertTrue(pos>=0)
        bytes[pos+10]=':'.code.toByte()
        val shot=LocalDateTime.of(2025,3,4,23,59,59).atZone(ZoneId.systemDefault())
        val expected=shot.toInstant().toEpochMilli()
        val item=store("colon.jpg",bytes,expected+2000)
        test.setContent { hub=viewModel<Hub> { Hub(app) } }
        test.waitUntil(10_000) { hub.phone.size==1 }
        try {
            sync()
            val row=rows().single()
            val tags=checkNotNull(resolver.openInputStream(row.uri)).use { ExifInterface(it) }
            assertEquals(standard,tags.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertNotNull(tags.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
            assertGalleryDate(row.uri,expected)
            checkNotNull(resolver.query(row.uri,arrayOf(MediaColumns.DATE_TAKEN),null,null,null)).use {
                assertTrue(it.moveToFirst())
                assertEquals(expected,it.getLong(0))
            }
            sync()
            assertEquals(row,rows().single())
            assertTrue(hub.galleryFailures.isEmpty())
            assertArrayEquals(bytes,item.open().use { it.readBytes() })
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun newSyncUsesExifOffsetAcrossMidnightAndKeepsTheOriginalBytes() {
        emulator()
        val file=folder.newFile("offset.jpg").apply { writeBytes(jpeg(0xff186b3c.toInt())) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,"2021:05:04 01:02:03")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,"+05:30")
            saveAttributes()
        }
        val photo=store("offset.jpg",file.readBytes())
        val expected=Instant.parse("2021-05-03T19:32:03Z").toEpochMilli()
        test.setContent { hub=viewModel<Hub> { Hub(app) } }
        test.waitUntil(10_000) { hub.phone.size==1 }
        try {
            sync()
            val row=rows().single()
            assertGalleryDate(row.uri,expected)
            assertEquals(photo.digest,checkNotNull(resolver.openInputStream(row.uri)).use { it.readBytes() }.sha256())
            sync()
            assertEquals(row,rows().single())
            assertGalleryDate(row.uri,expected)
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    private fun setTrashed(uri:Uri,trashed:Boolean) {
        val values=ContentValues().apply { put(MediaColumns.IS_TRASHED,if(trashed) 1 else 0) }
        assertEquals(1,resolver.update(uri,values,null,null))
    }

    @Test fun galleryDeletionOnlyRemovesLinkedPhoneMediaAndSuppressesAutomaticReimport() {
        emulator()
        val photo=store("copy.jpg",jpeg(0xff811572.toInt()))
        val raw=store("copy.dng",byteArrayOf(11,12,13,14))
        val video=store("movie.avi",avi(jpeg(0xff801844.toInt())))
        val hidden=store("private.jpg",jpeg(0xff185987.toInt()))
        library.privacy.change(setOf(hidden.digest),true)
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app) } }
            test.waitUntil(20_000) { hub.galleryReady }
            assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
            val published=rows()
            assertEquals(setOf(photo.file.name,video.file.name),published.map { it.name }.toSet())
            test.runOnIdle { hub.rotate(photo.rotationKey) }
            test.waitUntil(15_000) { rows().size==2 && published.single { it.name==photo.file.name } !in rows() }
            sync()
            assertEquals(4,hub.phone.size) // Rotating retired the old orientation only.
            rows().forEach { assertEquals(1,resolver.delete(it.uri,null,null)) }
            // Return to the app from a gallery, without tapping Sync.
            test.runOnIdle { hub.resumed=true }
            test.waitUntil(20_000) { hub.phone.size==2 }
            assertEquals(setOf(raw,hidden),hub.phone.toSet())
            assertEquals(setOf(photo.digest,video.digest),hub.deleted.map { it.item.digest }.toSet())
            assertEquals(setOf(photo.digest,video.digest),app.getSharedPreferences("skipped-originals",0).all.keys)
            sync()
            assertTrue(rows().isEmpty())
            test.runOnIdle { hub.recover(hub.deleted) }
            test.waitUntil(15_000) { hub.busy==null }
            assertNull(hub.problem)
            assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
            assertEquals(4,hub.phone.size)
            assertEquals(2,rows().size)
            assertTrue(app.getSharedPreferences("skipped-originals",0).all.isEmpty())
        } finally {
            if(::hub.isInitialized) test.runOnIdle { hub.resumed=false }
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun primaryGalleryRetainsExactOriginalThroughRotationAndHonoursPermanentDeletion() {
        emulator()
        val data=jpeg(0xff801245.toInt())
        val photo=store("primary.jpg",data)
        val raw=store("primary.dng",byteArrayOf(11,12,13,14))
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app,compactGallery=true).also { it.phoneLibrary } } }
            test.waitUntil(20_000) { hub.galleryReady }
            val first=rows().single().uri
            assertEquals(first.toString(),photo.payload()?.public?.uri)
            assertArrayEquals(data,photo.open().use { it.readBytes() })
            test.runOnIdle { hub.rotate(photo.rotationKey) }
            test.waitUntil(20_000) { photo.payload()?.public?.uri?.let { it!=first.toString() }==true }
            sync()
            assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
            assertArrayEquals(data,photo.open().use { it.readBytes() })
            assertEquals(1,resolver.delete(rows().single().uri,null,null))
            test.runOnIdle { hub.resumed=true }
            test.waitUntil(20_000) { hub.phone==listOf(raw) }
            assertTrue(hub.deleted.isEmpty())
            assertEquals(setOf(photo.digest),app.getSharedPreferences("skipped-originals",0).all.keys)
            sync()
            assertTrue(rows().isEmpty())
        } finally {
            if(::hub.isInitialized) test.runOnIdle { hub.resumed=false }
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun inAppDeleteRetiresLinkedPhotoAndMovieAndUndoRestoresEachOnce() {
        emulator()
        val still=jpeg(0xff735142.toInt())
        val clip=avi(jpeg(0xff469353.toInt()))
        val photo=store("linked.jpg",still)
        val video=store("linked.avi",clip)
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app,compactGallery=true).also { it.phoneLibrary } } }
            test.waitUntil(20_000) { hub.galleryReady }
            val initial=rows()
            assertEquals(2,initial.size)
            val before=checkNotNull(photo.payload()?.public)
            assertNotNull(video.payload()?.public)
            test.runOnIdle { hub.rotate(photo.rotationKey) }
            test.waitUntil(20_000) { photo.payload()?.public?.uri?.let { it!=before.uri }==true }
            sync()
            // Some compacted imports have the shared link embedded in the
            // payload but no separate orientation receipt.
            assertTrue(video.local!!.parentFile!!.resolve("public").delete())
            var plan:DeletionChoices?=null
            test.runOnIdle { hub.reviewDeletion(listOf(photo,video)) { plan=it } }
            test.waitUntil(15_000) { hub.busy==null }
            test.runOnIdle { hub.deleteMedia(checkNotNull(plan).phone,null) {} }
            test.waitUntil(15_000) { hub.busy==null }
            assertNull(hub.problem)
            assertTrue(rows().isEmpty())
            assertTrue(hub.phone.isEmpty())
            assertEquals(2,hub.deleted.size)
            for(entry in hub.deleted) {
                assertNull(entry.item.payload())
                assertArrayEquals(if(entry.item.key==photo.key) still else clip,entry.item.open().use { it.readBytes() })
            }
            test.runOnIdle { hub.recover(hub.deleted) }
            test.waitUntil(15_000) { hub.busy==null }
            sync()
            assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
            assertEquals(initial.map { it.name }.sorted(),rows().map { it.name }.sorted())
            assertArrayEquals(still,photo.open().use { it.readBytes() })
            assertArrayEquals(clip,video.open().use { it.readBytes() })
            val restored=rows().single { it.name==photo.file.name }
            val tags=checkNotNull(resolver.openInputStream(restored.uri)).use { ExifInterface(it) }
            assertEquals(ExifInterface.ORIENTATION_ROTATE_90,tags.getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun losingGalleryAccessAfterReviewDoesNotDetachAnyOriginal() {
        emulator()
        val photo=store("available.jpg",jpeg(0xff426580.toInt()))
        val other=store("missing.jpg",jpeg(0xff650034.toInt()))
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app,compactGallery=true).also { it.phoneLibrary } } }
            test.waitUntil(20_000) { hub.galleryReady }
            val original=checkNotNull(photo.payload())
            var plan:DeletionChoices?=null
            test.runOnIdle { hub.reviewDeletion(listOf(photo,other)) { plan=it } }
            test.waitUntil(15_000) { hub.busy==null }
            assertEquals(1,resolver.delete(Uri.parse(checkNotNull(other.payload()?.public).uri),null,null))
            test.runOnIdle { hub.deleteMedia(checkNotNull(plan).phone,null) {} }
            test.waitUntil(15_000) { hub.busy==null }
            assertNotNull(hub.problem)
            assertEquals(original,photo.payload())
            assertEquals(photo.file.name,rows().single().name)
            assertEquals(2,hub.phone.size)
            assertTrue(hub.deleted.isEmpty())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun aSameSizeEditAfterReviewKeepsEveryOriginalAndTheEdit() {
        emulator()
        val first=store("first.jpg",jpeg(0xff263fc4.toInt()))
        val second=store("edited.avi",avi(jpeg(0xff997155.toInt())))
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app,compactGallery=true).also { it.phoneLibrary } } }
            test.waitUntil(20_000) { hub.galleryReady }
            val before=checkNotNull(first.payload())
            val uri=Uri.parse(checkNotNull(second.payload()?.public).uri)
            var plan:DeletionChoices?=null
            test.runOnIdle { hub.reviewDeletion(listOf(first,second)) { plan=it } }
            test.waitUntil(15_000) { hub.busy==null }
            val edit=checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            edit[edit.lastIndex]=(edit.last().toInt() xor 1).toByte()
            checkNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(edit) }
            test.runOnIdle { hub.deleteMedia(checkNotNull(plan).phone,null) {} }
            test.waitUntil(15_000) { hub.busy==null }
            assertNotNull(hub.problem)
            assertEquals(before,first.payload())
            assertArrayEquals(edit,checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            assertEquals(2,rows().size)
            assertEquals(2,hub.phone.size)
            assertTrue(hub.deleted.isEmpty())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun pendingTrashBeforeFirstLibrarySaveIsReconciledWithoutPublishingAnything() {
        emulator()
        Assume.assumeTrue(Build.VERSION.SDK_INT>=30)
        val photo=store("old-trash.jpg",jpeg(0xff174692.toInt()))
        val keep=store("keep.jpg",jpeg(0xff885599.toInt()))
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app,compactGallery=true) } }
            test.waitUntil(20_000) { hub.galleryReady }
            val before=rows()
            val trash=before.single { it.name==photo.file.name }
            val live=before.single { it.name==keep.file.name }
            setTrashed(trash.uri,true)
            test.runOnIdle { hub.phoneLibrary.start() }
            assertFalse(hub.phoneLibrary.ready)
            kotlinx.coroutines.runBlocking { hub.reconcileBeforeSetup() }
            assertEquals(listOf(keep),hub.phone)
            assertEquals(photo.digest,hub.deleted.single().item.digest)
            assertEquals(listOf(live.uri),rows().map { it.uri })
            assertEquals(listOf(trash.uri),rows(trashed=true).map { it.uri })
        } finally {
            for(row in rows()+rows(trashed=true)) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun verifiedTrashAndUndoWorkFromEitherGallery() {
        emulator()
        Assume.assumeTrue(Build.VERSION.SDK_INT>=30)
        val photo=store("trash.jpg",jpeg(0xff105892.toInt()))
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app,compactGallery=true).also { it.phoneLibrary } } }
            test.waitUntil(20_000) { hub.galleryReady }
            val uri=rows().single().uri
            test.runOnIdle { hub.resumed=true }
            setTrashed(uri,true)
            test.waitUntil(15_000) { hub.deleted.size==1 }
            assertTrue(hub.phone.isEmpty())
            assertEquals(uri,rows(trashed=true).single().uri)
            setTrashed(uri,false)
            test.waitUntil(15_000) { hub.deleted.isEmpty() && hub.phone.size==1 }
            assertEquals(photo,hub.phone.single())
            assertEquals(uri,rows().single().uri)
            setTrashed(uri,true)
            test.waitUntil(15_000) { hub.deleted.size==1 }
            test.runOnIdle { hub.recover(hub.deleted) }
            test.waitUntil(15_000) { hub.busy==null }
            assertNull(hub.problem)
            assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
            assertTrue(rows(trashed=true).isEmpty())
            assertEquals(uri,rows().single().uri)
            assertEquals(photo,hub.phone.single())
        } finally {
            if(::hub.isInitialized) test.runOnIdle { hub.resumed=false }
            for(row in rows()+rows(trashed=true)) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun hidingMarkedPhotosAndVideosIsNotAnExternalDeletion() {
        emulator()
        val photo=store("private.jpg",jpeg(0xff431078.toInt()))
        val raw=store("private.dng",byteArrayOf(1,2,3,4))
        val video=store("private.avi",avi(jpeg(0xff216678.toInt())))
        library.privacy.change(setOf(photo.digest,raw.digest),true)
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app,compactGallery=true).also { it.phoneLibrary } } }
            test.waitUntil(20_000) { hub.galleryReady }
            assertEquals(video.file.name,rows().single().name)
            assertNotNull(video.payload()?.public)
            val original=video.open().use { it.readBytes() }
            test.runOnIdle { hub.resumed=true;hub.setNsfw(listOf(video),true) }
            test.waitUntil(15_000) { hub.busy==null }
            assertTrue(rows().isEmpty())
            assertNull(video.payload()?.public)
            assertArrayEquals(original,video.open().use { it.readBytes() })
            test.runOnIdle { hub.allowNsfwGallery(true) }
            test.waitUntil(15_000) { hub.busy==null }
            assertEquals(setOf(photo.file.name,video.file.name),rows().map { it.name }.toSet())
            test.runOnIdle { hub.allowNsfwGallery(false) }
            test.waitUntil(15_000) { hub.busy==null }
            sync()
            assertTrue(rows().isEmpty())
            assertEquals(setOf(photo,raw,video),hub.phone.toSet())
            assertTrue(hub.deleted.isEmpty())
            assertTrue(app.getSharedPreferences("skipped-originals",0).all.isEmpty())
            test.runOnIdle { hub.setNsfw(listOf(video),false) }
            test.waitUntil(15_000) { hub.busy==null }
            assertEquals(video.file.name,rows().single().name)
            test.runOnIdle { hub.allowNsfwGallery(true) }
            test.waitUntil(15_000) { hub.busy==null }
            sync()
            assertEquals(setOf(photo.file.name,video.file.name),rows().map { it.name }.toSet())
            assertTrue(hub.galleryFailures.toString(),hub.galleryFailures.isEmpty())
        } finally {
            if(::hub.isInitialized) test.runOnIdle { hub.resumed=false }
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun missingPermissionOrDifferentMediaDatabaseCannotDeleteAnOriginal() {
        emulator()
        val previous=store("previous.jpg",jpeg(0xff446633.toInt()))
        val reset=store("reset.jpg",jpeg(0xff774425.toInt()))
        try {
            test.setContent { hub=viewModel<Hub> { Hub(app) } }
            test.waitUntil(20_000) { hub.galleryReady }
            assertEquals(2,rows().size)
            val proofs=app.getSharedPreferences("gallery-ledger",0)
            val record=org.json.JSONObject(proofs.getString(reset.digest,null)!!)
            proofs.edit().remove(previous.digest)
                .putString(reset.digest,record.put("version","another database").toString()).apply()
            rows().forEach { assertEquals(1,resolver.delete(it.uri,null,null)) }
            sync()
            assertTrue(rows().isEmpty())
            assertEquals(setOf(previous,reset),hub.phone.toSet())
            assertEquals(setOf(previous,reset),hub.galleryFailures.map { it.item }.toSet())
            assertTrue(hub.deleted.isEmpty())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    private fun withTrashedCopy(resolve:(GalleryFailure,Uri)->Unit) {
        emulator()
        Assume.assumeTrue(Build.VERSION.SDK_INT>=30)
        val photo=store("trashed.jpg",jpeg(0xff511234.toInt()))
        val other=store("visible.jpg",jpeg(0xff117463.toInt()))
        val hidden=store("private.jpg",jpeg(0xff923887.toInt()))
        library.privacy.change(setOf(hidden.digest),true)
        try {
            val old=oldGalleryCopy(photo)
            setTrashed(old,true)
            test.setContent { hub=viewModel<Hub> { Hub(app) } }
            test.waitUntil(10_000) { hub.phone.size==3 }
            sync()
            val failure=test.runOnIdle {
                assertTrue(hub.showGalleryFailures)
                hub.galleryFailures.single()
            }
            assertEquals(photo,failure.item)
            assertTrue(failure.inTrash)
            assertTrue(failure.canSaveSeparate)
            assertTrue(failure.reason.contains("Trash",ignoreCase=true))
            assertTrue(failure.remedy.isNotBlank())
            val visible=rows().single()
            assertEquals(other.file.name,visible.name)
            assertEquals(old,rows(trashed=true).single().uri)
            test.runOnIdle { hub.showGalleryFailures=false }
            resolve(failure,old)
            assertTrue(hub.galleryFailures.isEmpty())
            assertTrue(rows().contains(visible))
            assertFalse(hidden.local!!.parentFile!!.resolve("public").exists())
            assertEquals(photo.digest,photo.open().use { it.readBytes() }.sha256())
        } finally {
            for(row in rows()+rows(trashed=true)) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun keepInTrashDoesNotRepublishThePhotoOnSync() = withTrashedCopy { failure,old ->
        test.runOnIdle { hub.keepGalleryCopyInTrash(failure) }
        test.waitUntil(10_000) { hub.busy==null }
        assertTrue(hub.galleryFailures.isEmpty())
        sync()
        assertEquals(1,rows().size)
        assertEquals(old,rows(trashed=true).single().uri)
    }

    @Test fun retryAfterGalleryRestoreReusesTheSamePhoto() = withTrashedCopy { failure,old ->
        test.runOnIdle { hub.retryGalleryFailures() }
        test.waitUntil(10_000) { hub.busy==null }
        assertTrue(hub.galleryFailures.single().inTrash)
        assertEquals(1,rows().size)
        assertEquals(old,rows(trashed=true).single().uri)
        setTrashed(old,false)
        test.runOnIdle {
            hub.showGalleryFailures=false
            hub.retryGalleryFailures()
        }
        test.waitUntil(10_000) { hub.busy==null }
        assertEquals(2,rows().size)
        assertEquals(old,rows().single { it.name==failure.item.file.name }.uri)
        assertTrue(rows(trashed=true).isEmpty())
        assertGalleryDate(old,failure.item.file.modified)
    }

    @Test fun saveSeparateCopyLeavesTheOldPhotoInTrashAndReusesTheNewCopy() = withTrashedCopy { failure,old ->
        test.runOnIdle { hub.saveSeparateGalleryCopy(failure) }
        test.waitUntil(10_000) { hub.busy==null }
        assertTrue(hub.galleryFailures.isEmpty())
        val after=rows()
        assertEquals(2,after.size)
        val fresh=after.single { it.name.startsWith(failure.item.file.name.substringBeforeLast('.')) }
        assertNotEquals(old,fresh.uri)
        assertGalleryDate(fresh.uri,failure.item.file.modified)
        sync()
        assertEquals(after,rows())
        assertEquals(old,rows(trashed=true).single().uri)
    }

    @Test fun savingSeparatelyKeepsAnExternalEditAndTracksOnlyTheNewCopy() {
        emulator()
        val photo=store("edited.jpg",jpeg(0xff511234.toInt()))
        val edited=jpeg(0xff281932.toInt())
        try {
            val old=oldGalleryCopy(photo)
            checkNotNull(resolver.openOutputStream(old,"wt")).use { it.write(edited) }
            test.setContent { hub=viewModel<Hub> { Hub(app) } }
            test.waitUntil(10_000) { hub.phone.size==1 }
            sync()
            val failure=hub.galleryFailures.single()
            assertEquals(photo,failure.item)
            assertFalse(failure.inTrash)
            assertTrue(failure.canSaveSeparate)
            assertEquals(old,rows().single().uri)
            test.runOnIdle {
                hub.showGalleryFailures=false
                hub.saveSeparateGalleryCopy(failure)
            }
            test.waitUntil(10_000) { hub.busy==null }
            assertTrue(hub.galleryFailures.isEmpty())
            val after=rows()
            assertEquals(2,after.size)
            assertGalleryDate(after.single { it.uri!=old }.uri,photo.file.modified)
            sync()
            assertTrue(hub.galleryFailures.isEmpty())
            assertEquals(after,rows())
            assertArrayEquals(edited,checkNotNull(resolver.openInputStream(old)).use { it.readBytes() })
            assertEquals(photo.digest,photo.open().use { it.readBytes() }.sha256())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun savingSeparatelyAfterRotationReusesTheAlreadyPublishedRotation() {
        emulator()
        val photo=store("rotated.jpg",jpeg(0xff336078.toInt()))
        val edited=jpeg(0xff981038.toInt())
        test.setContent { hub=viewModel<Hub> { Hub(app) } }
        test.waitUntil(10_000) { hub.phone.size==1 }
        try {
            sync()
            assertTrue(hub.galleryFailures.isEmpty())
            val old=rows().single().uri
            checkNotNull(resolver.openOutputStream(old,"wt")).use { it.write(edited) }
            test.runOnIdle { hub.rotate(photo.rotationKey) }
            test.waitUntil(15_000) { hub.galleryFailures.isNotEmpty() }
            val failure=hub.galleryFailures.single()
            assertEquals(photo,failure.item)
            assertTrue(failure.canSaveSeparate)
            // The new rotation was published before cleanup noticed the edit.
            val before=rows()
            assertEquals(2,before.size)
            val rotated=before.single { it.uri!=old }
            assertEquals(0,rotated.pending)
            fun contents(uri:Uri)=checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val saved=contents(rotated.uri)
            val tags=ExifInterface(saved.inputStream())
            assertEquals(ExifInterface.ORIENTATION_ROTATE_90,tags.getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
            test.runOnIdle { hub.saveSeparateGalleryCopy(failure) }
            test.waitUntil(15_000) { hub.busy==null }
            assertNull(hub.problem)
            assertTrue(hub.galleryFailures.isEmpty())
            assertEquals(before,rows())
            sync()
            assertTrue(hub.galleryFailures.isEmpty())
            assertEquals(before,rows())
            assertArrayEquals(edited,contents(old))
            assertArrayEquals(saved,contents(rotated.uri))
            assertEquals(photo.digest,photo.open().use { it.readBytes() }.sha256())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun restoringAnIdenticalOriginalReusesTheSurvivingGalleryCopy()=identicalOriginals(primary=false)
    @Test fun twoReferencesToOnePublicOriginalSurviveDeletingAndRestoringTheFirst()=identicalOriginals(primary=true)

    private fun identicalOriginals(primary:Boolean) {
        emulator()
        val data=jpeg(0xff175378.toInt())
        // The restored original must sort first, ahead of the live receipt.
        val owner=store("newer.jpg",data,1700000000000L)
        val survivor=store("older.jpg",data,1689900000000L)
        test.setContent { hub=viewModel<Hub> { Hub(app,compactGallery=primary).also { it.phoneLibrary } } }
        test.waitUntil(10_000) { hub.phone.size==2 }
        try {
            sync()
            assertEquals(owner.file.name,rows().single().name)
            var plan:DeletionChoices?=null
            test.runOnIdle { hub.reviewDeletion(listOf(owner)) { plan=it } }
            test.waitUntil(10_000) { hub.busy==null }
            test.runOnIdle { hub.deleteMedia(checkNotNull(plan).phone,null) {} }
            test.waitUntil(15_000) { hub.busy==null }
            assertNull(hub.problem)
            assertEquals(listOf(survivor),hub.phone)
            assertEquals(owner.key,hub.deleted.single().item.key)
            val live=rows().single()
            assertEquals(0,live.pending)
            val saved=checkNotNull(resolver.openInputStream(live.uri)).use { it.readBytes() }
            test.runOnIdle { hub.recover(hub.deleted) }
            test.waitUntil(15_000) { hub.busy==null }
            assertNull(hub.problem)
            assertEquals(listOf(owner,survivor),hub.phone)
            assertEquals(live,rows().single())
            // A full sync now sees the restored receipt in the refreshed list.
            sync()
            assertTrue(hub.galleryFailures.isEmpty())
            assertEquals(live,rows().single())
            assertArrayEquals(saved,checkNotNull(resolver.openInputStream(live.uri)).use { it.readBytes() })
            for(item in hub.phone) assertArrayEquals(data,item.open().use { it.readBytes() })
            assertEquals(1,resolver.delete(live.uri,null,null))
            sync()
            assertTrue(hub.phone.isEmpty())
            // Permanent removal of the shared file has no recoverable
            // bytes. Only the legacy local originals can go to the bin.
            assertEquals(if(primary) 0 else 2,hub.deleted.size)
            assertTrue(rows().isEmpty())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun automaticallyPublishesPriorImportsOnceWhileSensitivePhotosStayPrivate() {
        emulator()
        val photo=store("visible.jpg",jpeg(0xff512846.toInt()))
        val clip=store("video.avi",avi(jpeg(0xff428e8e.toInt())),1689900000000L)
        val hidden=store("private.jpg",jpeg(0xff176c24.toInt()))
        val raw=store("source.dng",byteArrayOf(1,2,3,4))
        library.privacy.change(setOf(hidden.digest),true)
        val originals=library.scan()
        val legacy=expose(context,photo,0) { true }
        val legacyVideo=expose(context,clip,0) { true }
        test.setContent { hub=viewModel<Hub> { Hub(app) } }
        test.waitUntil(10_000) { hub.galleryReady && hub.phone.size==4 }
        test.runOnIdle {
            assertTrue(hub.galleryPublic)
            assertEquals(true,hub.isNsfw(hidden))
            assertFalse(hub.canPublish(hidden))
            assertFalse(hub.canPublish(raw))
        }
        try {
            val first=rows()
            assertEquals(listOf(legacy,legacyVideo),first.map { it.uri })
            assertEquals(listOf(photo.file.name,clip.file.name),first.map { it.name })
            assertEquals(listOf("Pictures/Hackmera/","Movies/Hackmera/"),first.map { it.directory })
            for((row,item) in first.zip(listOf(photo,clip))) {
                assertEquals(0,row.pending)
                assertGalleryDate(row.uri,item.file.modified)
                val bytes=checkNotNull(resolver.openInputStream(row.uri)).use { it.readBytes() }
                assertEquals(item.digest,bytes.sha256())
            }

            sync()
            assertEquals(first,rows())
            assertEquals(originals.sortedBy { it.key },library.scan().sortedBy { it.key })
            test.runOnIdle { hub.rotate(photo.rotationKey) }
            test.waitUntil(10_000) {
                val now=rows()
                now.size==2 && now.none { it.uri==legacy } && now.any { it.uri==legacyVideo }
            }
            val rotated=rows().first()
            assertEquals("Pictures/Hackmera/",rotated.directory)
            val tags=checkNotNull(resolver.openInputStream(rotated.uri)).use { ExifInterface(it) }
            assertEquals(ExifInterface.ORIENTATION_ROTATE_90,tags.getAttributeInt(ExifInterface.TAG_ORIENTATION,0))
            assertGalleryDate(rotated.uri,photo.file.modified)
            var plan:DeletionChoices?=null
            test.runOnIdle { hub.reviewDeletion(listOf(photo,clip)) { plan=it } }
            test.waitUntil(10_000) { hub.busy==null }
            test.runOnIdle { hub.deleteMedia(checkNotNull(plan).phone,null) {} }
            test.waitUntil(10_000) { hub.busy==null }
            assertTrue("Unexpected rows ${rows()} after deletion. ${hub.problem}",rows().isEmpty())
            test.runOnIdle { assertEquals(2,hub.deleted.size);hub.recover(hub.deleted) }
            test.waitUntil(10_000) { hub.busy==null }
            assertEquals(listOf("Pictures/Hackmera/","Movies/Hackmera/"),rows().map { it.directory })
            assertGalleryDate(rows().first().uri,photo.file.modified)
            assertGalleryDate(rows().last().uri,clip.file.modified)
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
            assertTrue(hub.problem.orEmpty().contains(photo.file.name))
            test.runOnIdle { hub.recover(hub.deleted) }
            test.waitUntil(10_000) { hub.busy==null }
            for(item in originals) assertEquals(item.digest,item.open().use { it.readBytes() }.sha256())
        } finally {
            // Only our uniquely named, app-owned rows.
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
        assertTrue(rows().isEmpty())
    }

    // Recreate alpha 10's receipt and location, including the fallback date
    // embedded in a synced JPEG with no camera-provided timestamp.
    private fun cameraRoll(item:Item):Uri {
        val uri=expose(context,item,0,roll=true) { true }
        val move=ContentValues().apply { put(MediaColumns.RELATIVE_PATH,"DCIM/Camera/") }
        assertEquals(1,resolver.update(uri,move,null,null))
        return uri
    }

    private fun upgradeFromAlpha10() {
        val prefs=app.getSharedPreferences("workshop",0)
        prefs.edit().putBoolean("public",true).putBoolean("galleryBackfilled",true)
            .putBoolean("galleryIncludesExisting",true).putBoolean("cameraRollMigrated",true).commit()
        test.setContent { hub=viewModel<Hub> { Hub(app) } }
        test.waitUntil(15_000) { hub.galleryReady }
        assertTrue(prefs.getBoolean("hackmeraFoldersMigrated",false))
    }

    @Test fun alpha10UpgradePreservesOldUrisAndDoesNotRecreateGoneRows() {
        emulator()
        val before=store("before.jpg",jpeg(0xff6e1d82.toInt()))
        val video=store("movie.avi",avi(jpeg(0xff242493.toInt())))
        val raw=store("private.dng",byteArrayOf(11,15,7))
        val unshared=store("other.jpg",jpeg(0xff856598.toInt()))
        val removed=store("removed.jpg",jpeg(0xff128bd8.toInt()))
        try {
            val old=cameraRoll(before)
            val oldVideo=cameraRoll(video)
            assertEquals(1,resolver.delete(cameraRoll(removed),null,null))
            assertEquals(listOf("DCIM/Camera/","DCIM/Camera/"),rows().map { it.directory })
            fun contents(uri:Uri)=checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            val dated=contents(old)
            assertNotEquals(before.digest,dated.sha256())
            upgradeFromAlpha10()
            val copies=rows()
            assertEquals(listOf(Row(old,before.file.name,0,"Pictures/Hackmera/"),
                Row(oldVideo,video.file.name,0,"Movies/Hackmera/")),copies.filter { it.uri==old || it.uri==oldVideo })
            assertArrayEquals(dated,contents(old))
            assertEquals(video.digest,contents(oldVideo).sha256())
            assertGalleryDate(old,before.file.modified)
            assertGalleryDate(oldVideo,video.file.modified)
            assertEquals(before.digest,before.open().use { it.readBytes() }.sha256())
            assertFalse(raw.local!!.parentFile!!.resolve("public").exists())
            assertTrue(unshared.local!!.parentFile!!.resolve("public").exists())
            // No per-install proof for a legacy URI. Neither erase its
            // original nor duplicate a potentially inaccessible public row.
            sync()
            val synced=rows()
            assertEquals(copies,synced)
            assertEquals(listOf(before,video,unshared).map { it.file.name }.sorted(),synced.map { it.name }.sorted())
            assertTrue(removed.local!!.isFile)
            assertEquals(removed,hub.galleryFailures.single().item)
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun alpha10UpgradeLeavesEditedAndUntrackedCameraCopiesAlone() {
        emulator()
        val edited=store("edited.jpg",jpeg(0xff2a9981.toInt()))
        val untracked=store("untracked.jpg",jpeg(0xff789a50.toInt()))
        val replacement=jpeg(0xff912fc3.toInt())
        try {
            val uri=cameraRoll(edited)
            checkNotNull(resolver.openOutputStream(uri,"wt")).use { it.write(replacement) }
            val other=cameraRoll(untracked)
            assertTrue(untracked.local!!.parentFile!!.resolve("public").delete())
            upgradeFromAlpha10()
            assertEquals(listOf(Row(uri,edited.file.name,0,"DCIM/Camera/"),
                Row(other,untracked.file.name,0,"DCIM/Camera/")),rows().filter { it.directory=="DCIM/Camera/" })
            assertArrayEquals(replacement,checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun cleanupRequiresConfirmationAndBothOriginalAndExportMustStillMatch() {
        emulator()
        val module=context.assets.open("hybrid/v008.arm").use { it.readBytes() }
        val at=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        check(at>=0)
        val dng=module.copyOfRange(at,at+740).copyOf(1_843_940)
        fun legacy(name:String,value:Byte):Pair<Item,Uri> {
            val data=dng.clone().apply { this[1000]=value }
            val item=store("$name.dng",data)
            return item to oldGalleryCopy(item)
        }
        try {
            val (keepPrivate,visible)=legacy("same",1)
            val (_,edited)=legacy("edited",2)
            val (damaged,other)=legacy("damaged",3)
            checkNotNull(resolver.openOutputStream(edited,"wt")).use { it.write(dng) }
            damaged.local!!.writeBytes(dng)
            test.setContent {
                hub=viewModel<Hub> { Hub(app) }
                if(hub.oldRawCopies) OldRawCopies(hub)
            }
            test.waitUntil(10_000) { hub.oldRawCopies }
            test.onNodeWithText("Remove old RAW copies").performClick()
            test.onNodeWithText("Cancel").performClick()
            assertEquals(setOf(visible,edited,other),rows().map { it.uri }.toSet())
            test.onNodeWithText("Remove old RAW copies").performClick()
            test.onNodeWithText("Remove copies").performClick()
            test.waitUntil(15_000) { hub.busy==null }
            assertEquals(setOf(edited,other),rows().map { it.uri }.toSet())
            assertEquals(3,library.scan().size)
            assertEquals(keepPrivate.digest,keepPrivate.open().use { it.readBytes() }.sha256())
            assertNotNull(hub.problem)
            assertFalse(keepPrivate.local!!.parentFile!!.resolve("public").exists())
        } finally {
            for(row in rows()) check(resolver.delete(row.uri,null,null)==1)
        }
    }

    @Test fun developOneTapSyncsOnlyTheFinishedJpegAndRespectsPrivacy() {
        emulator()
        val marked="fa".repeat(32)
        library.privacy.change(setOf(marked),true)
        test.setContent { hub=viewModel<Hub> { Hub(app) } }
        test.waitForIdle()
        sync()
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
                assertEquals("Pictures/Hackmera/",it.getString(0))
            }
        } finally {
            for(item in library.scan()) {
                val file=item.local!!.parentFile!!.resolve("public")
                if(file.isFile) resolver.delete(Uri.parse(file.readText()),null,null)
            }
        }
    }
}
