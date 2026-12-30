package computer.jakub.hackmera

import android.app.Application
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.film.*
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

    private fun open(initial:Frame?=null) {
        test.setContent {
            hub=viewModel<Hub> { Hub(app).apply { if(initial!=null) useFrame(initial) } }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                Theme { Studio(hub) }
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
        export.performClick()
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
        test.onNode(hasScrollToIndexAction()).performScrollToIndex(7)
        test.onNodeWithText("Tools").performClick()
        test.onNodeWithText("Back up as JSON").performScrollTo().performClick()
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

    @Test fun rawPickerRejectsARenamedJpegAndKeepsTheReviewedFrame() {
        val source=Frame(raw=ByteArray(1_152_000),name="Original.dng")
        val jpeg=StudioExport(StudioFormat.JPEG,Simulation.example(),source).encode()
        val renamed=folder.newFile("Renamed.dng").apply { writeBytes(jpeg) }
        open(source)
        val library=test.runOnIdle { hub.library }
        test.onNodeWithText("Change source").performClick()
        test.onNodeWithText("Choose RAW file").performScrollTo().performClick()
        test.runOnIdle {
            val types=checkNotNull(picker.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
            assertTrue("image/x-adobe-dng" in types && "application/octet-stream" in types)
            assertFalse(types.any { it=="image/jpeg" || '*' in it })
            picker.finish(renamed)
        }
        test.waitUntil(10000) { hub.busy==null }
        test.runOnIdle {
            assertTrue(hub.problem.orEmpty().contains("JPEG"))
            assertSame(source,hub.frame)
            assertEquals(library,hub.library)
            assertNull(hub.studioExport)
        }
        assertArrayEquals(jpeg,renamed.readBytes())
    }

    @Test fun delayedJpegUsesTheReviewedSourceAndRotation() {
        val raw=ByteArray(1_152_000) { (it*31 xor (it ushr 5) xor 27).toByte() }
        val source=Frame(raw=raw,width=800,name="Selected.dng",rotationKey="test-studio-original")
        open(source)
        test.onNodeWithText("Save JPEG").performClick()
        val output=folder.newFile("reviewed.jpg")
        val film=test.runOnIdle {
            assertEquals("image/jpeg",picker.intent.type)
            assertTrue(picker.intent.getStringExtra(Intent.EXTRA_TITLE)!!.startsWith("Selected - "))
            val film=hub.library.first()
            hub.useFrame(Frame(raw=ByteArray(raw.size),width=960,name="Other.dng"))
            film
        }
        test.runOnIdle { picker.finish(output) }
        completed()
        val expected=StudioExport(StudioFormat.JPEG,film,source).encode()
        assertArrayEquals(expected,output.readBytes())
        val rotated=StudioExport(StudioFormat.JPEG,film,source,1).encode()
        val image=BitmapFactory.decodeByteArray(rotated,0,rotated.size)
        try {
            assertEquals(600,image.width)
            assertEquals(800,image.height)
        } finally { image.recycle() }
    }

    @Test fun busyOrLostRequestsLeaveTheDestinationAlone() {
        open(Frame(raw=ByteArray(1_152_000),width=800,name="Test.dng"))
        val destination=folder.newFile("unchanged").apply { writeText("keep") }
        val png=test.onNodeWithText("Export PNG")
        val jpg=test.onNodeWithText("Save JPEG")
        png.performClick()
        val pending=CompletableDeferred<Unit>()
        test.runOnIdle { hub.runTask("Pending save",{pending.await()}) {} }
        try {
            test.runOnIdle { picker.finish(destination) }
            png.assertIsNotEnabled()
            jpg.assertIsNotEnabled()
            test.runOnIdle {
                assertTrue(hub.problem.orEmpty().contains("interrupted"))
                hub.problem=null
            }
        } finally { pending.complete(Unit) }
        completed()
        jpg.performClick()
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
            if(hub.frame!=null)test.onNodeWithText("Change source").performClick()
            test.onNodeWithText("Choose RAW file").performClick()
            test.runOnIdle { picker.finish(raw) }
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
        test.onNodeWithText("Choose RAW file").performClick()
        test.runOnIdle {
            picker.finish(raw)
            hub.updateSettings(hub.settings.copy(detail=true))
        }
        completed()
        test.runOnIdle { assertEquals(800,hub.frame?.width) }
    }
}
