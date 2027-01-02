package computer.jakub.hackmera

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.Frame
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.media.*
import computer.jakub.hackmera.ui.GalleryLibrary
import computer.jakub.hackmera.ui.Studio
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Private synthetic photos. The DNG header comes from the same bundled
 * camera module as TransferTest. No storage permissions or camera required. */
@RunWith(AndroidJUnit4::class) class GalleryPairTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    @get:Rule val folder=TemporaryFolder(app.cacheDir)
    @get:Rule val test=createComposeRule()
    private lateinit var hub:Hub
    private val items=mutableStateOf(emptyList<Item>())
    private val studio=mutableStateOf(false)

    private fun jpeg(withRaw:Boolean,recipe:List<Int>?=null):Item {
        val dir=folder.newFolder()
        val file=dir.resolve("original")
        val b=Bitmap.createBitmap(48,32,Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use {
                assertTrue(b.compress(Bitmap.CompressFormat.JPEG,90,it))
                // Same image, distinct originals. Include bytes following JPEG EOI.
                it.write(UUID.randomUUID().toString().toByteArray())
            }
        } finally { b.recycle() }
        val record=ByteArray(100)
        ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("HMR1".toByteArray())
            putInt(8,file.length().toInt())
            if(withRaw)put(18,1)
            if(recipe!=null) {
                put(16,12)
                "TEST".toByteArray().copyInto(record,20)
                recipe.forEachIndexed { index,v -> record[40+index]=v.toByte() }
            }
            put(97,8)
            putInt(4,checksum(record,8))
        }
        dir.resolve("shot.hmr").writeBytes(record)
        return Item(Entry("DCIM/PICT0001.JPG",file.path,file.length(),123456),local=file,
            source="camera",digest=file.readBytes().sha256(),recordDigest=record.sha256())
    }

    private fun raw():Item {
        val module=app.assets.open("hybrid/v008.arm").use { it.readBytes() }
        val at=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        assertTrue(at>=0)
        val data=module.copyOfRange(at,at+740).copyOf(1_843_940)
        UUID.randomUUID().toString().forEachIndexed { index,c -> data[740+index*2]=c.code.toByte() }
        val file=folder.newFolder().resolve("original")
        file.writeBytes(data)
        return Item(Entry("RAW/PICT0001.DNG",file.path,file.length(),123456),local=file,
            source="camera",digest=data.sha256())
    }

    private fun gallery() {
        test.setContent {
            hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Theme {
                if(studio.value) Studio(hub)
                else GalleryLibrary(hub,null,items.value,{},{studio.value=true})
            }
        }
        test.waitForIdle()
    }

    private fun click(matcher:SemanticsMatcher) {
        test.waitUntil(10000) { test.onAllNodes(matcher).fetchSemanticsNodes().size==1 }
        test.onNode(matcher).performClick()
    }

    @Test fun jpegRawAndStudioUseTheSameEditsWithoutWritingEitherOriginal() {
        val photo=jpeg(true)
        val raw=raw()
        items.value=listOf(photo,raw)
        gallery()
        click(hasContentDescription(photo.file.name))
        click(hasContentDescription("Rotate image") and isEnabled())
        test.runOnIdle {
            assertEquals(1,hub.rotation(photo.rotationKey))
            assertEquals(1,hub.rotation(raw.rotationKey))
        }
        test.onNodeWithText("Open in film simulations").assertDoesNotExist()
        click(hasText("RAW"))
        test.onNodeWithText("Show in phone gallery").assertDoesNotExist()
        test.onNodeWithText("Save gallery copy").assertDoesNotExist()
        test.onNodeWithText("Open in phone gallery").assertDoesNotExist()
        test.onNodeWithText("Open in film simulations").performScrollTo().performClick()
        click(hasContentDescription("Rotate preview"))
        test.runOnIdle {
            val frame=checkNotNull(hub.frame)
            assertEquals(raw.rotationKey,frame.rotationKey)
            assertEquals(photo.rotationKey,frame.partnerRotationKey)
            assertEquals(2,hub.rotation(photo.rotationKey))
            assertEquals(2,hub.rotation(raw.rotationKey))
        }
        for(item in items.value)assertEquals(item.digest,checkNotNull(item.local).readBytes().sha256())
    }

    @Test fun lookFilterDistinguishesCustomSimulationFromCameraFilter() {
        val custom=jpeg(false,computer.jakub.hackmera.film.neutral)
        val original=jpeg(false).let { it.copy(file=it.file.copy(path="DCIM/PICT0002.JPG")) }
        items.value=listOf(custom,original)
        gallery()
        fun choose(name:String) {
            click(hasContentDescription("Filter by look"))
            click(hasText(name) and hasAnyAncestor(isDialog()))
            test.waitForIdle()
        }
        choose("Film simulation · TEST")
        test.onNodeWithContentDescription(custom.file.name).assertIsDisplayed()
        test.onNodeWithContentDescription(original.file.name).assertDoesNotExist()
        choose("Camera filter · "+checkNotNull(original.shot()).name)
        test.onNodeWithContentDescription(custom.file.name).assertDoesNotExist()
        test.onNodeWithContentDescription(original.file.name).assertIsDisplayed()
        choose("All")
        test.onNodeWithContentDescription(custom.file.name).assertIsDisplayed()
        test.onNodeWithContentDescription(original.file.name).assertIsDisplayed()
    }

    @Test fun jpegRecipeIsReadOnlyEvenWithAnUnrelatedRawAlreadyInStudio() {
        gallery()
        val sim=test.runOnIdle {
            hub.useFrame(Frame(raw=ByteArray(1_152_000),name="Unrelated.dng"))
            hub.library.first()
        }
        val photo=jpeg(false,sim.values)
        assertEquals(sim.values,photo.shot()?.values)
        items.value=listOf(photo)
        click(hasContentDescription(photo.file.name))
        test.waitUntil(10000) { test.onAllNodesWithText("TEST").fetchSemanticsNodes().isNotEmpty() }
        test.onNodeWithText("Use settings on sample").assertDoesNotExist()
        test.onNodeWithText("Open in film simulations").assertDoesNotExist()
        test.runOnIdle {
            assertFalse(studio.value)
            assertEquals("Unrelated.dng",hub.frame?.name)
        }
        var entered=false
        test.runOnIdle { hub.preview(photo) { entered=true } }
        test.waitUntil(10000) { hub.busy==null }
        test.runOnIdle {
            assertFalse(entered)
            assertNotNull(hub.problem)
            assertEquals("Unrelated.dng",hub.frame?.name)
        }
    }

    @Test fun reusedNamesStaleMetadataAndReplacedBytesDoNotCarryEdits() {
        val photo=jpeg(true)
        val negative=raw()
        val stale=jpeg(false)
        val other=raw()
        assertNull(stale.partnerRotation(listOf(stale,negative)))
        assertNull(negative.partnerRotation(listOf(stale,negative)))
        assertNull(photo.partnerRotation(listOf(photo,negative,other)))
        assertNull(photo.partnerRotation(listOf(photo,negative.copy(source="other"))))
        val name="gallery-pair-"+UUID.randomUUID()
        val prefs=app.getSharedPreferences(name,0)
        try {
            val rotations=Rotations(prefs)
            val pair=listOf(photo,negative)
            rotations.rotate(photo.rotationKey,photo.partnerRotation(pair))
            val saved=Rotations(prefs)
            assertEquals(1,saved.get(negative.rotationKey))
            assertEquals(0,saved.get(stale.rotationKey))
            saved.rotate(other.rotationKey,other.partnerRotation(listOf(stale,other)))
            assertEquals(1,saved.get(other.rotationKey))
            assertEquals(0,saved.get(stale.rotationKey))
            val listing=negative.copy(digest="")
            assertEquals(negative.rotationKey,listing.readImage { it.skip(40);it.read() }.second)
            // Keep name, length, timestamp and DNG metadata. Change one pixel.
            val file=checkNotNull(negative.local)
            val data=file.readBytes()
            data[740]=(data[740]+1).toByte()
            file.writeBytes(data)
            assertEquals(0,saved.get(listing.readImage { it.read() }.second))
            assertTrue(runCatching { photo.partnerRotation(pair) }.isFailure)
            assertTrue(runCatching { negative.readImage { it.read() } }.isFailure)
        } finally { app.deleteSharedPreferences(name) }
    }
}
