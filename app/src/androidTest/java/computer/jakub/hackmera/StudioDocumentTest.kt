package computer.jakub.hackmera

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.RawPicker
import computer.jakub.hackmera.ui.Studio
import computer.jakub.hackmera.ui.Theme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Intercept the Android document picker. Only private synthetic files are used. */
@RunWith(AndroidJUnit4::class) class StudioDocumentTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    @get:Rule val folder=TemporaryFolder(app.cacheDir)
    @get:Rule val test=createComposeRule()
    private lateinit var hub:Hub
    private val picker=object:ActivityResultRegistry(),ActivityResultRegistryOwner {
        override val activityResultRegistry:ActivityResultRegistry get()=this
        var code=0
        lateinit var intent:Intent
        override fun <I,O> onLaunch(requestCode:Int,contract:ActivityResultContract<I,O>,input:I,
                                    options:ActivityOptionsCompat?) {
            code=requestCode
            intent=contract.createIntent(app,input)
        }

        fun finish(file:File?) {
            assertTrue(dispatchResult<Uri?>(code,file?.let { Uri.fromFile(it) }))
        }
    }

    private val sources=mutableStateOf<List<Item>?>(null)
    private fun showSources(vararg files:File) {
        val items=files.map { file ->
            Item(Entry(file.name,file.name,file.length(),file.lastModified()),local=file,digest=file.readBytes().sha256())
        }
        test.runOnIdle { sources.value=items }
    }

    private fun open(initial:Frame?=null) {
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false).apply { if(initial!=null) useFrame(initial) } }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                Theme {
                    val files=sources.value
                    if(files==null) Studio(hub)
                    else RawPicker(hub,files,help={},close={sources.value=null})
                }
            }
        }
        test.waitForIdle()
    }

    private fun completed() {
        test.waitUntil(10000) { hub.busy==null }
        test.runOnIdle {
            assertNull(hub.problem)
            assertNull(hub.studioExport)
        }
    }

    @Test fun jsonAndPngEachSaveTheSelectedSimulationAndCancelReleasesThePicker() {
        open()
        val current=test.runOnIdle { hub.library.first() }
        val export=test.onNodeWithText("Export PNG")
        val more=test.onNodeWithContentDescription("More options for ${current.name}")
        test.onNodeWithContentDescription("Library").performClick()
        more.performScrollTo().performClick()
        export.performClick()
        more.performClick()
        export.assertIsNotEnabled()
        test.runOnIdle { picker.finish(null) }
        export.assertIsEnabled().performClick()
        val png=folder.newFile("recipe.png")
        test.runOnIdle {
            assertEquals("image/png",picker.intent.type)
            picker.finish(png)
        }
        completed()
        assertEquals(current,Recipe.read(png.readBytes()))
        more.performClick()
        test.onNodeWithText("Back up as JSON").performClick()
        val json=folder.newFile("recipe.json")
        test.runOnIdle {
            assertEquals("application/json",picker.intent.type)
            assertTrue(picker.intent.getStringExtra(Intent.EXTRA_TITLE)!!.endsWith(".json"))
            picker.finish(json)
        }
        completed()
        assertTrue(json.readText().startsWith("{"))
        assertEquals(current,Recipe.read(json.readBytes()))
    }

    @Test fun returningFromSavePickerWithAnOfflineCameraStillExportsTheChosenFilm() {
        val prefs=app.getSharedPreferences("workshop",Context.MODE_PRIVATE)
        val original=prefs.getString("uri",null)
        val paused=if(prefs.contains("paused")) prefs.getBoolean("paused",false) else null
        val offline="content://computer.jakub.hackmera.test.offline/tree/CAFE-0000%3A"
        try {
            prefs.edit().putString("uri",offline).putBoolean("paused",false).apply()
            open()
        } finally {
            prefs.edit().putString("uri",original).apply {
                if(paused==null) remove("paused") else putBoolean("paused",paused)
            }.apply()
        }
        val film=test.runOnIdle {
            assertEquals(offline,hub.saved)
            hub.observing(true)
            hub.resumed=true
            hub.library.first()
        }
        completed()
        test.onNodeWithContentDescription("Library").performClick()
        test.onNodeWithContentDescription("More options for ${film.name}").performScrollTo().performClick()
        test.onNodeWithText("Export PNG").performClick()
        val destination=folder.newFile("offline.png")
        test.runOnIdle { hub.observing(false) }
        test.runOnIdle {
            // MainActivity.onStart runs before the picker result. No background
            // scan may claim the main task slot in the middle of this handoff.
            hub.observing(true)
            assertNull(hub.busy)
            picker.finish(destination)
            hub.resumed=true
        }
        completed()
        assertEquals(film,Recipe.read(destination.readBytes()))
        // A delayed result can also arrive after resume, including when
        // Android rebuilds the picker registration after rotation.
        test.onNodeWithContentDescription("More options for ${film.name}").performClick()
        test.onNodeWithText("Back up as JSON").performClick()
        val json=folder.newFile("offline.json")
        test.runOnIdle { hub.observing(false) }
        test.runOnIdle {
            hub.observing(true)
            hub.resumed=true
            hub.refreshUsb()
        }
        test.runOnIdle {
            assertNull(hub.busy)
            picker.finish(json)
        }
        completed()
        assertEquals(film,Recipe.read(json.readBytes()))
    }

    @Test fun rawPickerRejectsARenamedJpegAndKeepsTheReviewedFrame() {
        val source=Frame(raw=ByteArray(1_152_000),name="Original.dng")
        val jpeg=StudioExport(StudioFormat.JPEG,Simulation.example(),source).encode()
        val renamed=folder.newFile("Renamed.dng").apply { writeBytes(jpeg) }
        open(source)
        val library=test.runOnIdle { hub.library }
        test.onNodeWithText("Change RAW").performClick()
        test.onNodeWithText("RAW photos").assertIsDisplayed()
        test.onNodeWithContentDescription("Back to preview").performClick()
        showSources(renamed)
        test.onNodeWithContentDescription("RENAMED").performClick()
        test.waitUntil(10000) { hub.busy==null }
        test.runOnIdle {
            assertEquals(0,picker.code)
            assertTrue(hub.problem.orEmpty().contains("JPEG"))
            assertSame(source,hub.frame)
            assertEquals(library,hub.library)
            assertNull(hub.studioExport)
        }
        assertArrayEquals(jpeg,renamed.readBytes())
    }

    @Test fun busyOrLostRequestsLeaveTheDestinationAlone() {
        open(Frame(raw=ByteArray(1_152_000),width=800,name="Test.dng"))
        val destination=folder.newFile("unchanged").apply { writeText("keep") }
        val png=test.onNodeWithText("Export PNG")
        val jpg=test.onNodeWithText("Develop")
        val current=test.runOnIdle { hub.library.first() }
        val more=test.onNodeWithContentDescription("More options for ${current.name}")
        test.onNodeWithContentDescription("Library").performClick()
        more.performScrollTo().performClick()
        png.performClick()
        val pending=CompletableDeferred<Unit>()
        test.runOnIdle { hub.runTask("Pending save",{pending.await()}) {} }
        try {
            test.runOnIdle { picker.finish(destination) }
            test.onNodeWithContentDescription("Back to editor").performClick()
            jpg.assertIsNotEnabled()
            test.runOnIdle {
                assertTrue(hub.problem.orEmpty().contains("interrupted"))
                hub.problem=null
            }
        } finally { pending.complete(Unit) }
        completed()
        jpg.assertIsEnabled()
        test.onNodeWithContentDescription("Library").performClick()
        more.performScrollTo().performClick()
        png.performClick()
        test.runOnIdle {
            hub.studioExport=null // Process recreation lost the in-memory request.
            picker.finish(destination)
            assertTrue(hub.problem.orEmpty().contains("interrupted"))
        }
        assertEquals("keep",destination.readText())
    }

    private fun rawBytes(pixels:Int=0):ByteArray {
        val data=ByteArray(1_164_848)
        val end=32+1_164_800
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("CR10".toByteArray())
            for(n in listOf(1,1280,720,8,1600,1,1_164_800)) putInt(n)
            putInt(32,pixels)
            position(end)
            put("END!".toByteArray())
            putInt(checksum(data,32,end));putInt(1);putInt(1_164_800)
        }
        return data
    }

    @Test fun replacedRawDocumentDoesNotInheritAnEarlierImageOrUriRotation() {
        val raw=folder.newFile("test.r10")
        val uri=Uri.fromFile(raw).toString()
        open()
        test.runOnIdle { hub.rotate(uri) }
        fun pick(data:ByteArray,expected:Int) {
            raw.writeBytes(data)
            showSources(raw)
            test.onNodeWithContentDescription("TEST").performClick()
            completed()
            val key="original:${data.sha256()}"
            test.runOnIdle {
                val frame=checkNotNull(hub.frame)
                assertEquals(key,frame.rotationKey)
                assertNull(frame.partnerRotationKey)
                assertEquals(expected,hub.rotation(key))
                assertEquals(1,hub.rotation(uri))
            }
            assertArrayEquals(data,raw.readBytes())
        }
        val pixels=kotlin.random.Random.nextInt()
        pick(rawBytes(pixels),0)
        test.onNodeWithContentDescription("Rotate preview").performClick()
        pick(rawBytes(pixels xor 1),0)
        pick(rawBytes(pixels),1)
    }

    @Test fun untaggedRawUsesTheDetailChoiceAtOpen() {
        val raw=folder.newFile("test.r10").apply { writeBytes(rawBytes()) }
        open()
        test.runOnIdle { hub.updateSettings(hub.settings.copy(detail=false)) }
        showSources(raw)
        test.onNodeWithContentDescription("TEST").performClick()
        test.runOnIdle { hub.updateSettings(hub.settings.copy(detail=true)) }
        completed()
        test.runOnIdle { assertEquals(800,hub.frame?.width) }
    }

    @Test fun rawGallerySelectsInTapOrderAndExcludesJpegsWithoutOpeningAndroidFiles() {
        val first=folder.newFile("first.r10").apply { writeBytes(rawBytes(1)) }
        val second=folder.newFile("second.r10").apply { writeBytes(rawBytes(2)) }
        val jpeg=folder.newFile("third.jpg")
        open()
        showSources(first,jpeg,second)
        test.onNodeWithContentDescription("THIRD").assertDoesNotExist()
        test.onNodeWithText("Select").performClick()
        test.onNodeWithContentDescription("SECOND").performClick()
        test.onNodeWithContentDescription("FIRST").performClick()
        test.onNodeWithText("Open 2 photos").performClick()
        completed()
        test.runOnIdle {
            assertEquals(listOf("second.r10","first.r10"),hub.studioSources.map { it.name })
            assertEquals(0,picker.code)
        }
    }
}
