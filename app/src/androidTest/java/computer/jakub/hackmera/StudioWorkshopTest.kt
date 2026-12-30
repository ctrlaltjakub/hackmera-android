package computer.jakub.hackmera

import android.app.Application
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.media.developed
import computer.jakub.hackmera.ui.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

@RunWith(AndroidJUnit4::class) class StudioWorkshopTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @get:Rule val folder=TemporaryFolder(context.cacheDir)
    @get:Rule val test=createComposeRule()
    private val prefix=UUID.randomUUID().toString()
    private val stores=mutableSetOf<String>()
    private val app=object:Application() {
        init { attachBaseContext(context) }
        override fun getNoBackupFilesDir()=folder.root
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences {
            stores+=prefix+name
            return context.getSharedPreferences(prefix+name,mode)
        }
    }
    private lateinit var hub:Hub
    private val active=Simulation("Workshop",values=neutral.toMutableList().apply { set(1,28) })
    private val other=Simulation("Workshop night")
    private val picker=object:ActivityResultRegistry(),ActivityResultRegistryOwner {
        override val activityResultRegistry:ActivityResultRegistry get()=this
        var code=0
        override fun <I,O> onLaunch(requestCode:Int,contract:ActivityResultContract<I,O>,input:I,
                                    options:ActivityOptionsCompat?) {
            assertTrue(contract.createIntent(app,input).getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false))
            code=requestCode
        }
    }

    @Before fun open() {
        test.setContent {
            hub=viewModel<Hub> { Hub(app).also { it.save(other);it.save(active) } }
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) { Theme { Studio(hub) } }
        }
        test.waitForIdle()
    }

    @After fun clean() {
        context.versionStore().edit().remove(active.id).apply()
        stores.forEach { context.deleteSharedPreferences(it) }
    }

    private fun waitFor(label:String) {
        test.waitUntil(10000) { test.onAllNodesWithContentDescription(label).fetchSemanticsNodes().size==1 }
    }

    private fun raw(pixels:Int):ByteArray {
        val data=ByteArray(1_164_848)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("CR10".toByteArray())
            for(n in listOf(1,1280,720,8,1600,1,1_164_800)) putInt(n)
            data.fill((pixels*93).toByte(),32,32+1_152_000)
            position(32+1_164_800)
            put("END!".toByteArray())
            putInt(checksum(data,32,32+1_164_800));putInt(1);putInt(1_164_800)
        }
        return data
    }

    @Test fun multipleDocumentsAreReviewedTogetherAndSwipedWithoutChangingTheRecipe() {
        val files=(0..1).map { i -> folder.newFile("source$i.r10").apply { writeBytes(raw(i)) } }
        val uris=files.map { Uri.fromFile(it) }
        fun pick(items:List<Uri>) {
            if(hub.frame!=null) test.onNodeWithText("Change source").performClick()
            test.onNodeWithText("Choose several",substring=true).performScrollTo().performClick()
            test.runOnIdle { assertTrue(picker.dispatchResult(picker.code,items)) }
            test.waitUntil(10000) { hub.busy==null }
        }
        pick(uris)
        val frames=test.runOnIdle {
            assertNull(hub.problem)
            assertEquals(files.map { "original:${it.readBytes().sha256()}" },hub.studioSources.map { it.rotationKey })
            hub.studioSources
        }
        waitFor(frames.first().name)
        test.onNodeWithContentDescription(frames.first().name).performTouchInput { swipeLeft() }
        test.waitUntil(5000) { hub.frame===frames.last() }
        test.onNodeWithText("Save all 2").performClick()
        test.onNodeWithText("Develop 2 JPEGs",substring=true).assertExists()
        test.onNodeWithText("This photo").performClick()
        test.onNodeWithText("Develop one JPEG",substring=true).assertExists()
        test.onNodeWithText("All 2").performClick()
        test.onNodeWithText("Save").performClick()
        test.waitUntil(15000) { hub.busy==null }
        test.runOnIdle {
            assertNull(hub.problem)
            assertEquals(2,hub.phone.count { it.developed })
        }
        test.onNodeWithContentDescription("Previous RAW").assertIsEnabled().performClick()
        test.onNodeWithContentDescription("Next RAW").assertIsEnabled()
        test.runOnIdle {
            assertSame(frames.first(),hub.frame)
            assertEquals(active,hub.library.single { it.id==hub.active })
        }
        pick(List(STUDIO_LIMIT+1){uris.first()})
        test.runOnIdle {
            assertEquals(frames,hub.studioSources)
            assertTrue(hub.problem.orEmpty().contains("up to $STUDIO_LIMIT"))
            hub.problem=null
        }
        val broken=folder.newFile("bad.r10").apply { writeText("not a RAW file") }
        pick(uris+Uri.fromFile(broken))
        test.runOnIdle {
            assertNotNull(hub.problem)
            assertEquals(frames,hub.studioSources)
        }
        files.forEachIndexed { i,file-> assertArrayEquals(raw(i),file.readBytes()) }
    }

    @Test fun contactSheetCanCompareTwoLooksWithoutSwitchingTheActiveFilm() {
        val frame=Frame(ByteArray(1_152_000),name="Workshop.raw")
        test.runOnIdle { hub.useFrame(frame) }
        waitFor(frame.name)
        test.onNodeWithText("Compare").performClick()
        test.onNodeWithText("Contact sheet").assertIsDisplayed()
        val target=hasContentDescription("Compare with ${other.name}")
        test.onNode(hasScrollToIndexAction()).performScrollToNode(target)
        test.onNode(target).performClick()
        waitFor("Comparison divider")
        val bar=test.onNodeWithContentDescription("Comparison divider")
        fun divider()=bar.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        val initial=divider()
        bar.performTouchInput { swipe(center,center+Offset(120f,0f)) }
        assertTrue(divider()>initial)
        test.onNodeWithContentDescription("End comparison").performClick()
        bar.assertDoesNotExist()
        test.runOnIdle { assertEquals(active.id,hub.active) }
    }

    @Test fun restoredVersionIsOneUndoableEditAndModifiedViewTracksDefaults() {
        fun versions() {
            test.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Versions"))
            test.onNodeWithText("Versions").performClick()
        }
        versions()
        test.onNodeWithText("Save version").performClick()
        test.onNodeWithText("Save").performClick()
        test.onNodeWithText("Current").assertExists()
        test.onNodeWithContentDescription("Back to editor").performClick()
        test.onNodeWithText("Modified").performClick()
        test.onNodeWithContentDescription("Reset Grain size").assertDoesNotExist()
        test.onNodeWithContentDescription("Reset Contrast").performClick()
        test.onNodeWithText("All adjustments are at their defaults.").assertExists()
        versions()
        test.onNodeWithText("Restore").performClick()
        test.runOnIdle { assertEquals(active,hub.library.single { it.id==active.id }) }
        test.onNodeWithContentDescription("Undo adjustment").performClick()
        test.runOnIdle { assertEquals(neutral,hub.library.single { it.id==active.id }.values) }
    }
}
