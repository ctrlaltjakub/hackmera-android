package computer.jakub.hackmera

import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.database.Cursor
import android.database.sqlite.SQLiteFullException
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.provider.MediaStore.MediaColumns
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.ui.Hackmera
import computer.jakub.hackmera.ui.ItemViewer
import computer.jakub.hackmera.ui.ImportCheck
import computer.jakub.hackmera.ui.ViewerImport
import computer.jakub.hackmera.ui.viewerImages
import androidx.compose.runtime.mutableStateOf
import computer.jakub.hackmera.ui.GalleryLibrary
import computer.jakub.hackmera.ui.Theme
import computer.jakub.hackmera.ui.Thumbnails
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.film.neutral
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** An isolated app directory and a read-only synthetic card. Even deletion
 * tests cannot open real originals, saved preferences or a shared gallery. */
class GalleryWorkflowTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(context.cacheDir)
    @get:Rule val test=createComposeRule()
    private val preferences=mutableSetOf<String>()
    private val prefix=UUID.randomUUID().toString()
    private var isolatedGallery:ContentResolver?=null
    private val app=object:Application() {
        init { attachBaseContext(context) }
        override fun getContentResolver()=isolatedGallery ?: super.getContentResolver()
        override fun getNoBackupFilesDir():File=folder.root
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
            preferences+=prefix+name
            return context.getSharedPreferences(prefix+name,mode)
        }
    }
    private lateinit var hub:Hub
    private lateinit var card:Card
    private lateinit var library:computer.jakub.hackmera.media.Collection

    @After fun cleanup() { preferences.forEach { context.deleteSharedPreferences(it) } }

    private fun landscape(n:Int):ByteArray {
        val bitmap=Bitmap.createBitmap(480,360,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        val sky=listOf(0xff7c9fb8,0xffe99477,0xfff0cc86,0xffbda6c6,0xffe7b5ac,0xff59aaa3)
        val tones=listOf(0xff31525d,0xff742a4b,0xff735449,0xff433757,0xff334453,0xff144353)
        canvas.drawColor(sky[n%6].toInt())
        paint.color=0xffffeabe.toInt()
        canvas.drawCircle(80f+((n*137)%320),80f+(n%3)*36,48f+(n%4)*8,paint)
        paint.color=tones[n%6].toInt()
        for(i in 0..3) {
            paint.alpha=65+i*58
            canvas.drawPath(Path().apply {
                moveTo(0f,360f)
                for(x in 0..8) lineTo(60f*x,130f+i*50+(77*kotlin.math.sin((x*1.1+n*2.7+i*2))).toFloat())
                lineTo(480f,360f)
                close()
            },paint)
        }
        val out=ByteArrayOutputStream()
        try { check(bitmap.compress(Bitmap.CompressFormat.JPEG,96,out)) } finally { bitmap.recycle() }
        return out.toByteArray()
    }

    private fun fixture(count:Int,writable:Boolean=false,imports:Int=count,movies:Int=0) {
        library=computer.jakub.hackmera.media.Collection(folder.root.resolve("gallery"))
        val files=(0 until count).associate {
            val number=(it+1).toString().padStart(4,'0')
            if(it>=count-movies) "DCIM/MOVI$number.AVI" to avi(landscape(it))
            else "DCIM/PICT$number.JPG" to landscape(it)
        }
        val drive=object:Drive {
            override val id="fixture"
            // A writable fixture advertises copy support to the UI only.
            // All mutation methods below remain hard failures.
            override val canWrite=writable
            override fun children(folder:Entry?):List<Entry> {
                if(folder==null) return listOf(Entry("DCIM","DCIM",0,0,true))
                return files.entries.mapIndexed { i,(name,bytes) ->
                    val date=LocalDateTime.of(2026,6,25,18,14).minusDays((i/6L)*2).minusMinutes(i.toLong())
                    Entry(name,name,bytes.size.toLong(),date.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
                }
            }
            override fun open(file:Entry)=files.getValue(file.path).inputStream()
            override fun create(folder:Entry?,name:String,directory:Boolean):Entry=error("Unexpected create")
            override fun rename(file:Entry,name:String):Entry=error("Unexpected rename")
            override fun delete(file:Entry):Unit=error("Unexpected card delete")
            override fun writeNew(file:Entry,write:(OutputStream)->Unit):Unit=error("Unexpected write")
        }
        card=inspect(drive,ReleaseIndex(app.assets.open("legacy.json").bufferedReader().use {it.readText()}))
        card.items().take(imports).forEach { library.import(it) }
    }

    private fun open(count:Int=5,movies:Int=0) {
        fixture(count,movies=movies)
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Hackmera(hub)
        }
        test.waitUntil(10000) { hub.phone.size==count }
        test.runOnIdle {
            assertTrue(hub.phone.all { it.digest.matches(Regex("[a-f0-9]{64}")) && it.card==null })
            assertTrue("Privacy missed during initial load",hub.phone.all { hub.isNsfw(it)==false })
        }
        if(InstrumentationRegistry.getArguments().getString("galleryScreen")=="synthetic" && count==16) {
            test.onRoot().captureToImage().asAndroidBitmap().let { image ->
                File(context.cacheDir,"test-first.png").outputStream().use {
                    check(image.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }
        }
        test.onNodeWithText("Gallery").performClick()
        waitFor(hasContentDescription("PICT0001.JPG"))
    }

    private fun waitFor(matcher:SemanticsMatcher) {
        test.waitUntil(10000) { test.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    // Keep every gallery request inside the fixture, including retries and separate copies.
    private class TestGallery:ContentProvider() {
        val attempts=java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun onCreate()=true
        override fun getType(uri:Uri)="image/jpeg"
        override fun query(uri:Uri,projection:Array<out String>?,selection:String?,
                           selectionArgs:Array<out String>?,sortOrder:String?):Cursor=error("Unexpected query")
        override fun insert(uri:Uri,values:ContentValues?):Uri {
            attempts.add(checkNotNull(values?.getAsString(MediaColumns.DISPLAY_NAME)))
            throw SQLiteFullException("Synthetic write refused")
        }
        override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=error("Unexpected delete")
        override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=
            error("Unexpected update")
    }

    @android.annotation.TargetApi(29)
    private fun startGallerySync(gallery:TestGallery) {
        isolatedGallery=ContentResolver.wrap(gallery)
        test.setContent {
            hub=viewModel<Hub> { Hub(app) }
            Hackmera(hub)
        }
        test.waitUntil(10000) { hub.galleryReady && hub.phone.size==1 }
        test.runOnIdle { assertTrue(hub.galleryPublic) }
        waitFor(hasText("Phone gallery sync"))
    }

    @SdkSuppress(minSdkVersion=29)
    @Test fun phoneGalleryFailureExplainsTheFileAndCanBeReopenedAndRetried() {
        fixture(2,imports=1)
        val gallery=TestGallery()
        startGallerySync(gallery)
        val failure=test.runOnIdle { hub.galleryFailures.single() }
        val name=failure.item.file.name
        assertEquals(listOf(name),gallery.attempts)
        assertEquals(GalleryIssue.FULL.describe(failure.item),failure)
        test.onNode(hasText(name) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        waitFor(hasContentDescription("Preview of $name"))
        test.onNodeWithText(failure.reason).assertExists()
        test.onNodeWithText(failure.remedy).performScrollTo().assertIsDisplayed()
        test.onNodeWithText("Synthetic write refused",substring=true).assertDoesNotExist()
        test.onNodeWithText("Save separate copy").assertDoesNotExist()
        test.onNodeWithText("Close").performClick()
        // A new file arriving after the failure must not be added by Retry.
        library.import(card.items().single { it.file.name!=name })
        test.onNodeWithText("Gallery").performClick()
        test.onNodeWithText("Settings").performClick()
        test.onNodeWithText("Review sync issues").performScrollTo().performClick()
        test.onNodeWithText("Retry").performClick()
        test.waitUntil(10000) { gallery.attempts.size>=2 && hub.busy==null }
        assertEquals(listOf(name,name),gallery.attempts)
        waitFor(hasText("Phone gallery sync"))
        test.onNodeWithText("Close").performClick()
        test.onNodeWithText("Show in phone gallery").assertDoesNotExist()
        test.onNodeWithText("Review sync issues").performScrollTo().assertIsDisplayed()
    }

    @SdkSuppress(minSdkVersion=29)
    @Test fun phoneGalleryConflictKeepsPrivatePreviewsHiddenAndExplainsSeparateCopy() {
        fixture(1)
        val photo=library.scan().single()
        val receipt=File(checkNotNull(photo.local).parentFile,"public")
        receipt.writeText("invalid")
        library.privacy.change(setOf(photo.digest),true)
        app.getSharedPreferences("workshop",Context.MODE_PRIVATE).edit().putBoolean("nsfwGallery",true).apply()
        val gallery=TestGallery()
        startGallerySync(gallery)
        test.onNodeWithContentDescription("Preview hidden").assertExists()
        test.onNodeWithContentDescription("Preview of "+photo.file.name).assertDoesNotExist()
        val separate=test.onNodeWithText("Save separate copy")
        separate.performScrollTo().performClick()
        test.onNodeWithText("Save a separate copy?").assertIsDisplayed()
        test.onNodeWithText("This photo is marked NSFW.").assertExists()
        test.onNodeWithText("Cancel").performClick()
        assertTrue(gallery.attempts.isEmpty())
        separate.performScrollTo().performClick()
        test.onNodeWithText("Save copy").performClick()
        test.waitUntil(10000) { gallery.attempts.isNotEmpty() && hub.busy==null }
        assertEquals(listOf(photo.file.name),gallery.attempts)
        assertEquals("invalid",receipt.readText())
        assertEquals(photo.digest,library.scan().single().digest)
    }

    @Test fun matchingPhonePhotosHaveNoCopyToCameraActionInViewerOrBatch() {
        fixture(2,writable=true)
        assertTrue(card.writable)
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Theme { GalleryLibrary(hub,card,hub.phone,{},{},initialSource=1) }
        }
        val matched=hasContentDescription("PICT0001.JPG") and hasStateDescription("On phone and camera")
        waitFor(matched)
        test.onNode(matched).performClick()
        waitFor(hasText("On camera"))
        test.onNodeWithText("Copy to camera",substring=true).assertDoesNotExist()
        test.onNodeWithContentDescription("Back").performClick()
        waitFor(matched)
        test.onNode(matched).performTouchInput { longClick() }
        test.onNodeWithText("Select all").performClick()
        waitFor(hasText("Already on camera"))
        test.onNodeWithText("Copy to camera",substring=true).assertDoesNotExist()
    }

    @Test fun oneTimelineMergesVerifiedCopiesAndKeepsBothTransferDirectionsDistinct() {
        fixture(3,writable=true,imports=2)
        val cardView=card.copy(index=card.index.filterValues { it.name!="PICT0002.JPG" })
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Theme { GalleryLibrary(hub,cardView,hub.phone,{},{}) }
        }
        val synced=hasContentDescription("PICT0001.JPG") and hasStateDescription("On phone and camera")
        val cameraOnly=hasContentDescription("PICT0003.JPG") and hasStateDescription("Camera only")
        waitFor(synced)
        waitFor(cameraOnly)
        test.onNodeWithText("Phone").assertDoesNotExist()
        test.onNodeWithText("Camera").assertDoesNotExist()
        for(i in 1..3) test.onAllNodesWithContentDescription("PICT000$i.JPG").assertCountEquals(1)
        test.onNodeWithText("New · 1").performClick()
        test.onNode(cameraOnly).assertIsDisplayed()
        test.onNode(synced).assertDoesNotExist()
        test.onNodeWithContentDescription("PICT0002.JPG").assertDoesNotExist()
        test.onNodeWithText("New · 1").performClick()
        test.onNode(synced).performTouchInput { longClick() }
        test.onNodeWithText("Select all").performClick()
        test.onNodeWithText("1 to import · 1 to copy to camera").assertExists()
        test.onNodeWithText("Copy to camera").performClick()
        test.onNodeWithText("Copy one file to the camera",substring=true).assertExists()
        test.onNodeWithText("Cancel").performClick()
    }

    @Test fun importCheckNeverOffersToImportDuringAPrivacyRescan() {
        val jpeg=Item(Entry("DCIM/PICT0001.JPG","one",300,10))
        val raw=Item(Entry("RAW/PICT0001.DNG","two",1000,10))
        val status=mutableStateOf<Map<String,ImportCheck>?>(null)
        val saved=mapOf(jpeg.key to ImportCheck("jpg",true),raw.key to ImportCheck("raw",true))
        var imported:List<Item>?=null
        test.setContent { Theme {
            ViewerImport(true,status.value,mapOf(jpeg.key to raw,raw.key to jpeg),jpeg,true) { imported=it }
        } }
        val action=test.onNodeWithText("Import JPEG + RAW")
        for(state in listOf(saved,null,saved,saved-raw.key)) {
            test.runOnIdle { status.value=state }
            action.assertDoesNotExist()
            test.onNodeWithText("Import to phone").assertDoesNotExist()
            test.onNodeWithText("Import missing",substring=true).assertDoesNotExist()
            if(state==saved) test.onNodeWithText("JPEG and RAW on phone").assertIsDisplayed()
        }
        test.runOnIdle { status.value=saved+(raw.key to ImportCheck("raw",false)) }
        test.onNodeWithText("Import missing RAW").performClick()
        test.runOnIdle {
            assertEquals(listOf(raw),imported)
            status.value=saved+(jpeg.key to ImportCheck("jpg",false))
        }
        test.onNodeWithText("Import missing JPEG").performClick()
        test.runOnIdle {
            assertEquals(listOf(jpeg),imported)
            status.value=saved.mapValues { it.value.copy(saved=false) }
        }
        action.performClick()
        test.runOnIdle { assertEquals(listOf(jpeg,raw),imported) }
    }

    @Test fun adjacentPageBecomesCurrentWithoutAThumbnailOrSecondDecode() {
        val row=(0..3).map { i ->
            val name="PICT000$i.JPG"
            val file=folder.newFile(name).apply { writeBytes(landscape(i)) }
            Item(Entry("DCIM/$name",name,file.length(),1),local=file)
        }
        val active=mutableStateOf(1)
        val visible=java.util.concurrent.atomic.AtomicReference<Map<Int,Bitmap?>>()
        test.setContent {
            val images=viewerImages(row,active.value)
            androidx.compose.runtime.SideEffect { visible.set(images.mapValues { it.value?.bitmap }) }
        }
        test.waitUntil(10000) { visible.get()?.get(2)!=null }
        val before=visible.get().getValue(2)!!
        assertEquals(480,before.width)
        test.runOnIdle { active.value=2 }
        test.waitUntil(10000) { visible.get()[3]!=null }
        assertSame(before,visible.get()[2])
        assertFalse(visible.get().containsKey(0))
    }

    @Test fun connectionControlsArePrivateAndIndependent() {
        open(2)
        test.onNodeWithText("Settings").performClick()
        val media=test.onNodeWithText("Auto-sync gallery")
        val clock=test.onNodeWithText("Auto-sync date and time")
        media.performScrollTo().assertIsOff().performClick()
        clock.performScrollTo().assertIsOff().performClick()
        test.runOnIdle {
            assertTrue(hub.automaticClock && hub.automaticImport)
        }
        media.performScrollTo().assertIsOn().performClick()
        clock.performScrollTo().assertIsOn()
        test.onNodeWithText("Gallery").performClick()
        test.onNodeWithText("Settings").performClick()
        clock.performScrollTo().assertIsOn()
        media.performScrollTo().assertIsOff()
        val saved=app.getSharedPreferences("workshop",Context.MODE_PRIVATE)
        assertTrue(saved.getBoolean("automaticClock",false))
        assertFalse(saved.getBoolean("automaticImport",true))
    }

    @Test fun swipeZoomAndBackReturnToTheTimeline() {
        open(16)
        test.waitForIdle()
        if(InstrumentationRegistry.getArguments().getString("galleryScreen")=="synthetic") {
            test.mainClock.advanceTimeBy(500)
            test.onRoot().captureToImage().asAndroidBitmap().let { image ->
                File(context.cacheDir,"test-timeline.png").outputStream().use {
                    check(image.compress(Bitmap.CompressFormat.PNG,100,it))
                }
            }
        }
        test.onNodeWithContentDescription("PICT0001.JPG").performClick()
        waitFor(hasContentDescription("Rotate image") and isEnabled())
        val page=test.onNodeWithTag("viewer-pager")
        page.performTouchInput { swipeLeft() }
        waitFor(hasText("PICT0002.JPG"))
        waitFor(hasContentDescription("Rotate image") and isEnabled())
        waitFor(hasTestTag("viewer-photo"))
        page.performTouchInput { doubleClick() }
        test.waitForIdle()
        page.performTouchInput { swipeLeft() }
        test.onNodeWithText("PICT0002.JPG").assertIsDisplayed()
        page.performTouchInput { doubleClick() }
        test.waitForIdle()
        page.performTouchInput { swipeRight() }
        waitFor(hasText("PICT0001.JPG"))
        test.onNodeWithContentDescription("Full screen").performClick()
        test.onNodeWithContentDescription("Details").assertIsDisplayed().performClick()
        test.onNodeWithContentDescription("Back").performClick()
        test.onNodeWithContentDescription("PICT0001.JPG").assertIsDisplayed()
    }

    @Test fun favoriteFollowsTheFileDuringSwipesAndDownwardDismissalOnlyWorksAtFit() {
        open(3)
        val first=test.onNodeWithContentDescription("PICT0001.JPG")
        val second=test.onNodeWithContentDescription("PICT0002.JPG")
        first.performClick()
        val add=hasContentDescription("Add to favorites") and isEnabled()
        val remove=hasContentDescription("Remove from favorites") and isEnabled()
        waitFor(add)
        test.onNode(add).performClick()
        waitFor(remove)
        test.runOnIdle {
            assertEquals(setOf(hub.phone.single { it.file.name=="PICT0001.JPG" }.digest),hub.starred)
        }
        val pager=test.onNodeWithTag("viewer-pager")
        pager.performTouchInput { swipeLeft() }
        waitFor(hasText("PICT0002.JPG"))
        waitFor(add)
        pager.performTouchInput { doubleClick() }
        test.waitForIdle()
        pager.performTouchInput { swipeDown() }
        test.onNodeWithText("PICT0002.JPG").assertIsDisplayed()
        pager.performTouchInput { doubleClick() }
        test.waitForIdle()
        pager.performTouchInput { swipeDown() }
        waitFor(hasTestTag("gallery-grid"))
        test.onNodeWithText("Favorites").performClick()
        test.waitForIdle()
        second.assertDoesNotExist()
        first.assert(hasStateDescription("Favorite")).performClick()
        waitFor(remove)
        test.onNode(remove).performClick()
        test.onNodeWithContentDescription("Back").performClick()
        test.onNodeWithText("No favorites in this view. Star a photo in the viewer.").assertExists()
        test.runOnIdle { assertTrue(hub.starred.isEmpty()) }
    }

    @Test fun pairedThumbnailSwitchesOriginalsAndRawOnlyDeleteRetainsTheJpegAndItsRecord() {
        library=computer.jakub.hackmera.media.Collection(folder.root.resolve("gallery"))
        val source=byteArrayOf(1,2,3).sha256()
        fun store(path:String,data:ByteArray,record:ByteArray?=null):Item {
            val file=folder.newFolder().resolve("original")
            file.writeBytes(data)
            if(record!=null) file.resolveSibling("shot.hmr").writeBytes(record)
            val item=Item(Entry(path,file.path,file.length(),123456),local=file,
                source=source,digest=data.sha256(),recordDigest=record?.sha256().orEmpty())
            return library.store(item,item.digest,record?.sha256(),{},item::open)
        }
        val encoded=landscape(0)
        val record=ByteArray(100)
        ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("HMR1".toByteArray())
            putInt(8,encoded.size)
            put(18,1)
            put(97,8)
            putInt(4,checksum(record,8))
        }
        val jpeg=store("DCIM/PICT0001.JPG",encoded,record)
        val module=app.assets.open("hybrid/v008.arm").use { it.readBytes() }
        val at=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        assertTrue(at>=0)
        val raw=store("RAW/PICT0001.DNG",module.copyOfRange(at,at+740).copyOf(1_843_940))
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Theme { GalleryLibrary(hub,null,hub.phone,{},{}) }
        }
        val paired=hasContentDescription(jpeg.file.name) and hasStateDescription("JPEG + RAW")
        waitFor(paired)
        test.onNodeWithContentDescription(raw.file.name).assertDoesNotExist()
        test.onNode(paired).performClick()
        val add=hasContentDescription("Add to favorites") and isEnabled()
        val remove=hasContentDescription("Remove from favorites") and isEnabled()
        waitFor(add)
        test.onNode(add).performClick()
        waitFor(remove)
        test.runOnIdle { assertEquals(setOf(jpeg.digest,raw.digest),hub.starred) }
        test.onNode(hasContentDescription("Delete") and isEnabled()).performClick()
        waitFor(hasText("Also delete RAW"))
        val also=test.onNodeWithText("Also delete RAW")
        also.assertIsOff()
        test.onNode(hasText(raw.file.name,substring=true) and hasAnyAncestor(isDialog())).assertDoesNotExist()
        also.performClick()
        also.assertIsOn()
        test.onNode(hasText(raw.file.name,substring=true) and hasAnyAncestor(isDialog())).assertExists()
        test.onNodeWithText("Cancel").performClick()
        test.runOnIdle { assertEquals(2,hub.phone.size) }
        test.onNode(remove).performClick()
        test.runOnIdle { assertTrue(hub.starred.isEmpty()) }
        test.onNodeWithText("RAW").performScrollTo().performClick()
        waitFor(hasText(raw.file.name))
        test.onNodeWithText("Delete RAW only").performScrollTo().performClick()
        waitFor(hasText("Delete RAW only?"))
        test.onNodeWithText("Your JPEG photos stay in place.").assertExists()
        test.onNodeWithText("Cancel").performClick()
        test.onNodeWithContentDescription("Back").performClick()
        test.onNode(paired).performTouchInput { longClick() }
        test.onNodeWithText("Develop 1 RAW").assertIsEnabled()
        test.onNodeWithText("Delete RAW only").performScrollTo().performClick()
        waitFor(hasText("Delete RAW only?"))
        test.onNode(hasText(raw.file.name) and hasAnyAncestor(isDialog())).assertExists()
        test.onNode(hasText("Delete RAW only") and hasAnyAncestor(isDialog())).performClick()
        test.waitUntil(10000) { hub.busy==null && hub.phone.size==1 }
        test.onNodeWithContentDescription(jpeg.file.name).assertIsDisplayed()
        test.onNode(paired).assertDoesNotExist()
        val saved=library.scan().single()
        assertEquals(jpeg.digest,saved.digest)
        assertArrayEquals(record,saved.captureBytes())
        assertArrayEquals(encoded,saved.open().use { it.readBytes() })
    }

    private fun captureViewer(name:String) {
        if(InstrumentationRegistry.getArguments().getString("galleryScreen")!="synthetic")return
        test.waitForIdle()
        val image=test.onNodeWithTag("viewer-root").captureToImage().asAndroidBitmap()
        context.cacheDir.resolve("test-viewer-$name.png").outputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG,100,it))
        }
    }

    /** Constrain the viewer in both orientations without changing device settings. */
    private fun showViewer(wide:Boolean) {
        val dir=folder.newFolder()
        val file=dir.resolve("original")
        file.writeBytes(landscape(0))
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,"2026:12:29 21:21:35")
            saveAttributes()
        }
        val record=ByteArray(100)
        ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("HMR1".toByteArray())
            putInt(8,file.length().toInt())
            put(16,12)
            "RIVER LIGHT".toByteArray().copyInto(record,20)
            neutral.forEachIndexed { index,v -> record[40+index]=v.toByte() }
            put(97,8)
            putInt(4,checksum(record,8))
        }
        dir.resolve("shot.hmr").writeBytes(record)
        val item=Item(Entry("DCIM/PICT0001.JPG",file.path,file.length(),123456),local=file,
            source="viewer",digest=file.readBytes().sha256(),recordDigest=record.sha256())
        val width=if(wide)824 else 380
        val height=if(wide)336 else 720
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            val thumbs=remember { Thumbnails() }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val density=Density(minOf(constraints.maxWidth/width.toFloat(),constraints.maxHeight/height.toFloat()))
                val config=Configuration(LocalConfiguration.current).apply {
                    orientation=if(wide)Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                }
                CompositionLocalProvider(LocalConfiguration provides config,LocalDensity provides density) {
                    Theme {
                        Box(Modifier.size(width.dp,height.dp).testTag("viewer-root")) {
                            ItemViewer(hub,listOf(item),0,emptyMap(),true,thumbs,{},{},{},{},{_,_->},false,{},{})
                        }
                    }
                }
            }
        }
        waitFor(hasTestTag("viewer-photo"))
        waitFor(hasText("21:21:35",substring=true))
        captureViewer(if(wide)"landscape" else "portrait")
    }

    @Test fun portraitFitsThePhotoAndZoomGrowsIntoTheDetailsArea() {
        showViewer(false)
        val page=test.onNodeWithTag("viewer-pager")
        val root=test.onNodeWithTag("viewer-root").fetchSemanticsNode().boundsInRoot
        val fit=page.fetchSemanticsNode().boundsInRoot
        assertEquals(root.width,fit.width,1f)
        assertEquals(4f/3,fit.width/fit.height,.01f)
        test.onNodeWithText("Film simulation").assertIsDisplayed()
        test.onNodeWithText("RIVER LIGHT").assertIsDisplayed()
        test.onNodeWithText("21:21:35",substring=true).assertIsDisplayed()
        page.performTouchInput { doubleClick() }
        test.waitForIdle()
        assertTrue(page.fetchSemanticsNode().boundsInRoot.height>fit.height*1.3f)
        captureViewer("zoom")
        page.performTouchInput { doubleClick() }
        test.waitForIdle()
        assertEquals(fit,page.fetchSemanticsNode().boundsInRoot)
        test.onNodeWithContentDescription("Rotate image").performClick()
        test.waitForIdle()
        val turned=page.fetchSemanticsNode().boundsInRoot
        assertEquals(3f/4,turned.width/turned.height,.01f)
    }

    @Test fun landscapeKeepsTheWholePhotoBesideScrollableDetails() {
        showViewer(true)
        val page=test.onNodeWithTag("viewer-pager")
        val root=test.onNodeWithTag("viewer-root").fetchSemanticsNode().boundsInRoot
        val fit=page.fetchSemanticsNode().boundsInRoot
        val info=test.onNodeWithTag("viewer-info")
        assertEquals(root.height,fit.height,1f)
        assertEquals(4f/3,fit.width/fit.height,.01f)
        assertTrue(info.fetchSemanticsNode().boundsInRoot.left>=fit.right-1f)
        test.onNodeWithText("File details").performScrollTo().performClick()
        test.onNodeWithText("Saved JPEG · 480 × 360").performScrollTo().assertIsDisplayed()
        assertEquals(fit,page.fetchSemanticsNode().boundsInRoot)
        test.onNodeWithContentDescription("Full screen").performClick()
        info.assertDoesNotExist()
        test.onNodeWithContentDescription("Details").assertIsDisplayed().performClick()
        info.assertIsDisplayed()
    }

    @Test fun markingCoversThePhotoAgainAfterSwipingAndBlocksPhoneGallerySharing() {
        open(2)
        val label=if(android.os.Build.VERSION.SDK_INT>=29)"Open in phone gallery" else "Save gallery copy"
        test.onNodeWithContentDescription("PICT0001.JPG").performClick()
        waitFor(hasTestTag("viewer-photo"))
        test.onNodeWithText(label).performScrollTo().assertIsEnabled()
        test.onNodeWithContentDescription("Mark NSFW").performClick()
        test.onNodeWithText("Mark NSFW").performClick()
        val reveal=test.onNodeWithText("Tap to reveal · NSFW")
        waitFor(hasText("Tap to reveal · NSFW"))
        test.onNodeWithTag("viewer-photo").assertDoesNotExist()
        test.onNodeWithText(label).assertDoesNotExist()
        test.onNodeWithText("NSFW · Phone gallery sharing is off").assertExists()
        test.onNodeWithContentDescription("Save original").assertIsNotEnabled()
        reveal.performClick()
        test.onNodeWithContentDescription("Save original").assertIsEnabled()
        test.onNodeWithText("Share").assertIsNotEnabled()
        test.onNodeWithText("Unmark NSFW to share this photo.").assertExists()
        test.onNodeWithTag("viewer-photo").assertIsDisplayed()
        test.onNodeWithText(label).assertDoesNotExist()
        val page=test.onNodeWithTag("viewer-pager")
        page.performTouchInput { swipeLeft() }
        waitFor(hasText("PICT0002.JPG"))
        waitFor(hasTestTag("viewer-photo"))
        test.onNodeWithText(label).assertIsEnabled()
        page.performTouchInput { swipeRight() }
        waitFor(hasText("Tap to reveal · NSFW"))
        test.onNodeWithTag("viewer-photo").assertDoesNotExist()
        test.onNodeWithText(label).assertDoesNotExist()
        test.onNodeWithContentDescription("Unmark NSFW").performClick()
        test.onNodeWithText("Unmark NSFW").performClick()
        waitFor(hasTestTag("viewer-photo"))
        waitFor(hasText(label) and isEnabled())
        reveal.assertDoesNotExist()
        assertEquals(2,library.scan().size)
    }

    @Test fun markedVideoWaitsForRevealBeforePlaybackAndLocksAgainOnReturn() {
        open(2,movies=1)
        val video=test.onNodeWithContentDescription("MOVI0002.AVI")
        val reveal=hasText("Tap to reveal · NSFW")
        video.performClick()
        waitFor(hasText("Play"))
        test.onNodeWithContentDescription("Mark NSFW").performClick()
        test.onNodeWithText("Mark NSFW").performClick()
        waitFor(reveal)
        test.onNodeWithText("Play").assertDoesNotExist()
        test.onNodeWithContentDescription("Save original").assertIsNotEnabled()
        test.onNodeWithText("NSFW · Phone gallery sharing is off").assertExists()
        test.onNode(reveal).performClick()
        waitFor(hasText("Play"))
        test.onNodeWithContentDescription("Save original").assertIsEnabled()
        test.onNodeWithText("Share").assertIsNotEnabled()
        test.onNodeWithText("Unmark NSFW to share this video.").assertExists()
        test.onNodeWithContentDescription("Back").performClick()
        video.assert(hasStateDescription("NSFW · hidden")).performClick()
        waitFor(reveal)
        test.onNodeWithText("Play").assertDoesNotExist()
        test.onNodeWithContentDescription("Unmark NSFW").performClick()
        test.onNodeWithText("Unmark NSFW").performClick()
        waitFor(hasText("Play"))
        test.onNodeWithText("Share").assertIsEnabled()
        test.onNode(reveal).assertDoesNotExist()
    }

    @Test fun googlePhotosGuideOpensInSettingsWithoutChangingPrivacyOrStartingSync() {
        open(1)
        test.onNodeWithText("Settings").performClick()
        test.onNodeWithText("How to show photos in Google Photos").performScrollTo().performClick()
        test.onNodeWithText("Find photos in Google Photos").assertIsDisplayed()
        test.onNodeWithText("Collections → On this device",substring=true).assertExists()
        test.onNodeWithText("Show content from other apps",substring=true).assertExists()
        test.onNodeWithText("Customize by app",substring=true).performScrollTo().assertIsDisplayed()
        test.onNodeWithText("Got it").performClick()
        test.onNodeWithText("Find photos in Google Photos").assertDoesNotExist()
        test.onNodeWithText("Show NSFW photos and videos in phone gallery").performScrollTo().assertIsOff()
        test.onNodeWithText("Show in phone gallery").assertDoesNotExist()
    }

    @Test fun nsfwSharingNeedsExplicitApprovalAndTurningItOffKeepsTheMark() {
        open(2)
        test.onNodeWithContentDescription("PICT0001.JPG").performClick()
        waitFor(hasTestTag("viewer-photo"))
        test.onNodeWithContentDescription("Mark NSFW").performClick()
        test.onNodeWithText("Mark NSFW").performClick()
        waitFor(hasText("Tap to reveal · NSFW"))
        test.onNodeWithText("Settings").performClick()
        val sharing=test.onNodeWithText("Show NSFW photos and videos in phone gallery")
        sharing.performScrollTo().assertIsOff()
        // An earlier success message must not block this row on a short phone.
        sharing.performClick()
        waitFor(hasText("Cancel"))
        test.onNodeWithText("Cancel").performClick()
        sharing.assertIsOff().performClick()
        test.onNodeWithText("Allow sharing").performClick()
        sharing.assertIsOn()
        test.onNodeWithText("Gallery").performClick()
        waitFor(hasText("Tap to reveal · NSFW"))
        val label=if(android.os.Build.VERSION.SDK_INT>=29)"Open in phone gallery" else "Save gallery copy"
        test.onNodeWithText(label).performScrollTo().assertIsEnabled()
        test.onNodeWithText("Settings").performClick()
        sharing.performScrollTo().performClick()
        sharing.assertIsOff()
        test.onNodeWithText("Gallery").performClick()
        waitFor(hasText("Tap to reveal · NSFW"))
        test.onNodeWithText(label).assertDoesNotExist()
    }

    @Test fun sensitiveStudioPreviewRemainsCoveredAfterLeavingTheTab() {
        val hash="sensitive raw".toByteArray().sha256()
        library=computer.jakub.hackmera.media.Collection(folder.root.resolve("gallery"))
        library.privacy.change(setOf(hash),true)
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Hackmera(hub)
        }
        test.runOnIdle {
            hub.useFrame(computer.jakub.hackmera.film.Frame(
                raw=ByteArray(1152000),width=800,name="PRIVATE.DNG",rotationKey="original:$hash"))
        }
        test.onNodeWithText("Films").performClick()
        waitFor(hasText("Tap to reveal · NSFW"))
        test.onNodeWithText("Develop").assertDoesNotExist()
        test.onNodeWithText("Tap to reveal · NSFW").performScrollTo().performClick()
        test.onNodeWithText("Develop").assertExists()
        test.onNodeWithText("Settings").performClick()
        test.onNodeWithText("Films").performClick()
        waitFor(hasText("Tap to reveal · NSFW"))
        test.onNodeWithText("Develop").assertDoesNotExist()
    }

    @Test fun maskedRawCannotOpenInStudioBeforeReveal() {
        val module=app.assets.open("hybrid/v008.arm").use { it.readBytes() }
        val at=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        assertTrue(at>=0)
        val data=module.copyOfRange(at,at+740).copyOf(1_843_940)
        val file=folder.newFile("original")
        file.writeBytes(data)
        val item=Item(Entry("RAW/PICT0001.DNG",file.path,file.length(),123456),local=file,
            source="viewer",digest=data.sha256())
        library=computer.jakub.hackmera.media.Collection(folder.root.resolve("gallery"))
        library.privacy.change(setOf(item.digest),true)
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Theme { GalleryLibrary(hub,null,listOf(item),{},{}) }
        }
        waitFor(hasContentDescription(item.file.name) and hasStateDescription("NSFW · hidden"))
        test.onNodeWithContentDescription(item.file.name).performClick()
        waitFor(hasText("Tap to reveal · NSFW"))
        val action=test.onNodeWithText("Open in film simulations")
        action.assertDoesNotExist()
        test.onNodeWithText("Tap to reveal · NSFW").performClick()
        waitFor(hasTestTag("viewer-photo"))
        action.performScrollTo().assertIsDisplayed()
        test.onNodeWithContentDescription("Back").performClick()
        test.onNodeWithContentDescription(item.file.name).performClick()
        waitFor(hasText("Tap to reveal · NSFW"))
        action.assertDoesNotExist()
    }

    private fun selectTwo(first:SemanticsNodeInteraction,second:SemanticsNodeInteraction) {
        fun notices()=test.onAllNodesWithTag("status-notice").fetchSemanticsNodes()
            .map { it.boundsInRoot }.filter { it.height>0f }
        val down=first.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center
        val before=notices()
        first.performTouchInput { longClick() }
        val tap=second.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center
        val after=notices()
        val firstSelected=test.onAllNodesWithText("1 selected").fetchSemanticsNodes().isNotEmpty()
        second.performClick()
        val evidence="Long press $down with notice $before, selected first $firstSelected. Tap $tap with notice $after."
        assertTrue(evidence,test.onAllNodesWithText("2 selected").fetchSemanticsNodes().size==1)
        assertFalse(evidence,before.any { it.contains(down) } || after.any { it.contains(tap) })
    }

    @Test fun bulkPrivacyOnlyMarksSelectedPhotosAndCanUnmarkBoth() {
        open(3)
        val hidden=hasStateDescription("NSFW · hidden")
        val first=test.onNodeWithContentDescription("PICT0001.JPG")
        val second=test.onNodeWithContentDescription("PICT0002.JPG")
        val untouched=test.onNodeWithContentDescription("PICT0003.JPG")
        fun change(label:String) {
            selectTwo(first,second)
            val privacy=hasText("NSFW") and hasClickAction() and !hasAnyAncestor(hasTestTag("gallery-grid"))
            test.onNode(privacy).performClick()
            val action=hasText(label) and hasAnyAncestor(isDialog())
            test.onNode(action).performScrollTo().performClick()
            test.onNode(action).performClick()
            test.waitUntil(10000) { hub.busy==null && test.onAllNodesWithText("2 selected").fetchSemanticsNodes().isEmpty() }
            untouched.assert(!hidden)
        }
        change("Mark NSFW")
        first.assert(hidden)
        second.assert(hidden)
        change("Unmark NSFW")
        first.assert(!hidden)
        second.assert(!hidden)
        assertEquals(3,library.scan().size)
    }

    @Test fun videoOnlyAndMixedSelectionsCanMarkAndUnmarkEverySelectedFile() {
        open(3,movies=2)
        val first=test.onNodeWithContentDescription("MOVI0002.AVI")
        val second=test.onNodeWithContentDescription("MOVI0003.AVI")
        val photo=test.onNodeWithContentDescription("PICT0001.JPG")
        val hidden=hasStateDescription("NSFW · hidden")
        for(other in listOf(second,photo)) {
            for(mark in listOf(true,false)) {
                selectTwo(first,other)
                if(!mark) test.onNodeWithContentDescription("Share").assertIsNotEnabled()
                test.onNode(hasText("NSFW") and hasClickAction() and !hasAnyAncestor(hasTestTag("gallery-grid"))).performClick()
                val action=hasText(if(mark)"Mark NSFW" else "Unmark NSFW") and hasAnyAncestor(isDialog())
                test.onNode(action).performScrollTo().performClick()
                test.onNode(action).performClick()
                test.waitUntil(10000) { hub.busy==null && test.onAllNodesWithText("2 selected").fetchSemanticsNodes().isEmpty() }
                first.assert(if(mark)hidden else !hidden)
                other.assert(if(mark)hidden else !hidden)
                (if(other===second)photo else second).assert(!hidden)
            }
        }
    }

    @Test fun reviewingDeletionNeverMovesThePhotoOrItsControls() {
        open(2)
        test.onNodeWithContentDescription("PICT0001.JPG").performClick()
        waitFor(hasTestTag("viewer-photo"))
        val photo=test.onNodeWithTag("viewer-pager")
        val trash=test.onNodeWithContentDescription("Delete")
        val imageBounds=photo.fetchSemanticsNode().boundsInRoot
        val buttonBounds=trash.fetchSemanticsNode().boundsInRoot
        // Hold the real review status long enough to inspect the layout. A
        // tiny synthetic file can finish its verification in a single frame.
        val release=CompletableDeferred<Unit>()
        try {
            test.runOnIdle { hub.runTask("Checking selected files",{release.await()},{}) }
            waitFor(hasContentDescription("Checking selected files"))
            trash.assertIsNotEnabled()
            assertEquals(imageBounds,photo.fetchSemanticsNode().boundsInRoot)
            assertEquals(buttonBounds,trash.fetchSemanticsNode().boundsInRoot)
        } finally { release.complete(Unit) }
        waitFor(hasContentDescription("Delete") and isEnabled())
        trash.performClick()
        waitFor(hasText("Delete from Hackmera?"))
        test.onNodeWithText("Cancel").performClick()
        assertEquals(imageBounds,photo.fetchSemanticsNode().boundsInRoot)
        assertEquals(buttonBounds,trash.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun privateDeleteCanBeCancelledAndSurvivesAutoImport() {
        open()
        val camera=card.items()
        test.onNodeWithContentDescription("PICT0001.JPG").performClick()
        val trash=hasContentDescription("Delete") and isEnabled()
        waitFor(trash)
        fun review() {
            test.onNode(trash).performClick()
            waitFor(hasText("Delete from Hackmera?"))
        }
        review()
        test.onNodeWithText("Cancel").performClick()
        assertEquals(5,library.scan().size)
        review()
        test.onNodeWithText("Delete").performClick()
        test.waitUntil(10000) { hub.busy==null && hub.phone.size==4 }
        test.onNodeWithContentDescription("PICT0001.JPG").assertDoesNotExist()
        selectTwo(test.onNodeWithContentDescription("PICT0002.JPG"),
            test.onNodeWithContentDescription("PICT0003.JPG"))
        // The first result may still be visible. It cannot cover another action.
        test.onAllNodesWithText("Moved 1 original",substring=true).fetchSemanticsNodes().forEach {
            assertTrue(it.boundsInRoot.bottom<=test.onNodeWithText("Delete").fetchSemanticsNode().boundsInRoot.top)
        }
        test.onNodeWithText("Delete").performClick()
        waitFor(hasText("Delete from Hackmera?"))
        test.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
        test.waitUntil(10000) { hub.busy==null && hub.phone.size==2 }
        assertEquals(setOf("PICT0004.JPG","PICT0005.JPG"),library.scan().map { it.file.name }.toSet())
        runBlocking {
            assertEquals(0,hub.autoImports.copyNew(card,camera,library,{true},{_,_->},null,{}).verified)
        }
        assertEquals(2,library.scan().size)
        library.import(camera.first())
        assertEquals(3,library.scan().size)
        assertEquals(5,card.media.size)
    }
}
