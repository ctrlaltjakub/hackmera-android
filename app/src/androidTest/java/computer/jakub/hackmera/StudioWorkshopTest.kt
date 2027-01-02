package computer.jakub.hackmera

import android.app.Application
import android.graphics.BitmapFactory
import android.content.SharedPreferences
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Item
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

    @Before fun open() {
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false).also { it.save(other);it.save(active) } }
            Theme { Studio(hub) }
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

    @Test fun multipleRawPhotosAreReviewedTogetherAndSwipedWithoutChangingTheRecipe() {
        val files=(0..1).map { i -> folder.newFile("source$i.r10").apply { writeBytes(raw(i)) } }
        fun local(file:java.io.File)=Item(Entry("RAW/"+file.name,file.path,file.length(),1),local=file,
            digest=file.readBytes().sha256())
        val photos=files.map(::local)
        fun pick(items:List<Item>) {
            test.runOnIdle { hub.previewMany(items,items) {} }
            test.waitUntil(10000) { hub.busy==null }
        }
        pick(photos)
        val frames=test.runOnIdle {
            assertNull(hub.problem)
            assertEquals(files.map { "original:${it.readBytes().sha256()}" },hub.studioSources.map { it.rotationKey })
            hub.studioSources
        }
        waitFor(frames.first().name)
        test.onNodeWithContentDescription(frames.first().name).performTouchInput { swipeLeft() }
        test.waitUntil(5000) { hub.frame===frames.last() }
        test.onNodeWithText("Develop 2").performClick()
        test.onNodeWithText("Save as file").assertDoesNotExist()
        test.onNodeWithText("Save to phone").assertDoesNotExist()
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
        pick(List(STUDIO_LIMIT+1){photos.first()})
        test.runOnIdle {
            assertEquals(frames,hub.studioSources)
            assertNotNull(hub.problem)
            hub.problem=null
        }
        val broken=folder.newFile("bad.r10").apply { writeText("not a RAW file") }
        pick(photos+local(broken))
        test.runOnIdle {
            assertNotNull(hub.problem)
            assertEquals(frames,hub.studioSources)
        }
        files.forEachIndexed { i,file-> assertArrayEquals(raw(i),file.readBytes()) }
    }

    @Test fun oneTapDevelopKeepsTheReviewedFilmAndRotationInTheGallery() {
        val raw=ByteArray(1_152_000) { (it*31 xor (it ushr 5) xor 27).toByte() }
        val frame=Frame(raw,width=800,name="Selected.dng",rotationKey="test-studio-original")
        test.runOnIdle { hub.useFrame(frame) }
        waitFor(frame.name)
        test.onNodeWithContentDescription("Rotate preview").performClick()
        test.onNodeWithText("Develop").performClick()
        test.onNodeWithText("Save as file").assertDoesNotExist()
        test.onNodeWithText("Save to phone").assertDoesNotExist()
        test.waitUntil(15000) { hub.busy==null }
        val photo=test.runOnIdle {
            assertNull(hub.problem)
            assertNull(hub.studioExport)
            hub.phone.single { it.developed }
        }
        val expected=StudioExport(StudioFormat.JPEG,active,frame,1).encode()
        val wanted=BitmapFactory.decodeByteArray(expected,0,expected.size)
        val actual=BitmapFactory.decodeFile(requireNotNull(photo.local).path)
        try {
            assertEquals(600,actual.width)
            assertEquals(800,actual.height)
            assertTrue(wanted.sameAs(actual))
        } finally { actual.recycle();wanted.recycle() }
    }

    @Test fun contactSheetCanCompareTwoLooksWithoutSwitchingTheActiveFilm() {
        val frame=Frame(ByteArray(1_152_000),name="Workshop.raw")
        test.runOnIdle { hub.useFrame(frame) }
        waitFor(frame.name)
        test.onNodeWithText("Compare").assertDoesNotExist()
        test.onNodeWithContentDescription("Compare films").performClick()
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
