package computer.jakub.hackmera

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.film.checksum
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.GalleryLibrary
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Synthetic private originals. No storage grant, camera or shared gallery. */
@RunWith(AndroidJUnit4::class) class GalleryFileDetailsTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    @get:Rule val folder=TemporaryFolder(app.cacheDir)
    @get:Rule val test=createComposeRule()
    private val details get()=test.onNodeWithText("File details")

    private fun jpeg(ticks:Int?=null,wrongSize:Boolean=false,paired:Boolean=false):Item {
        val dir=folder.newFolder()
        val file=dir.resolve("original")
        // Full-screen decoding samples this image down to half its stored size.
        val bitmap=Bitmap.createBitmap(5280,96,Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)) }
        } finally { bitmap.recycle() }
        val record=ticks?.let { time ->
            ByteArray(100).also { bytes ->
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                    put("HMR1".toByteArray())
                    putInt(8,file.length().toInt() + if(wrongSize) 1 else 0)
                    if(paired)put(18,1)
                    put(96,3)
                    put(97,8)
                    putShort(98,time.toShort())
                    putInt(4,checksum(bytes,8))
                }
                dir.resolve("shot.hmr").writeBytes(bytes)
            }
        }
        return Item(Entry("DCIM/PICT0001.JPG",file.path,file.length(),123456),local=file,
            source="details",digest=file.readBytes().sha256(),recordDigest=record?.sha256().orEmpty())
    }

    private fun show(item:Item,partner:Item?=null) {
        val phone=listOfNotNull(item,partner)
        test.setContent {
            val hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Theme { GalleryLibrary(hub,null,phone,{},{}) }
        }
        if(partner!=null && item.type==computer.jakub.hackmera.camera.MediaType.RAW)
            test.onNodeWithText("RAW").performScrollTo().performClick()
        test.onNodeWithContentDescription(item.file.name).performScrollTo().performClick()
        // Wait for the verified original, not just a small cached preview.
        test.waitUntil(10000) {
            test.onAllNodes(hasContentDescription("Rotate image") and isEnabled()).fetchSemanticsNodes().size==1
        }
        details.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Collapsed"))
        test.onNodeWithText("Saved JPEG",substring=true).assertDoesNotExist()
        details.performScrollTo().performClick()
        details.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Expanded"))
        test.onNodeWithText("Battery",substring=true,ignoreCase=true).assertDoesNotExist()
    }

    @Test fun jpegSizeIsIndependentOfSamplingAndCameraSource() {
        show(jpeg(ticks=129))
        test.onNodeWithText("Saved JPEG · 5280 × 96").performScrollTo().assertIsDisplayed()
        test.onNodeWithText("JPEG source · 800 × 600").assertExists()
        test.onNodeWithText("Recipe source · Camera record").assertExists()
        test.onNodeWithText("Shutter to JPEG · 1.29 s").performScrollTo().assertIsDisplayed()
        details.performScrollTo().performClick()
        test.onNodeWithText("Shutter to JPEG",substring=true).assertDoesNotExist()
    }

    @Test fun untaggedJpegStillHasFileDetails() {
        show(jpeg())
        test.onNodeWithText("Saved JPEG · 5280 × 96").assertExists()
        test.onNodeWithText("JPEG source",substring=true).assertDoesNotExist()
        test.onNodeWithText("Shutter to JPEG",substring=true).assertDoesNotExist()
    }

    @Test fun validOlderRecordWithoutTimingKeepsItsSource() {
        show(jpeg(ticks=0))
        test.onNodeWithText("JPEG source · 800 × 600").assertExists()
        test.onNodeWithText("Shutter to JPEG",substring=true).assertDoesNotExist()
    }

    @Test fun wrongJpegSizeInAnOtherwiseValidRecordCannotLabelThePhoto() {
        show(jpeg(ticks=129,wrongSize=true))
        test.onNodeWithText("Saved JPEG · 5280 × 96").assertExists()
        test.onNodeWithText("JPEG source",substring=true).assertDoesNotExist()
        test.onNodeWithText("Shutter to JPEG",substring=true).assertDoesNotExist()
    }

    @Test fun pairedRawShowsTheSensorAndPreviewSizesWithoutBorrowingJpegTiming() {
        // Use the same DNG header as GalleryPairTest with synthetic blank samples.
        val module=app.assets.open("hybrid/v008.arm").use { it.readBytes() }
        val at=module.toString(Charsets.ISO_8859_1).indexOf("Hackmera2/800/00/")-400
        assertTrue(at>=0)
        val data=module.copyOfRange(at,at+740).copyOf(1_843_940)
        val file=folder.newFolder().resolve("original")
        file.writeBytes(data)
        val raw=Item(Entry("RAW/PICT0001.DNG",file.path,file.length(),123456),local=file,
            source="details",digest=data.sha256())
        show(raw,jpeg(ticks=129,paired=true))
        test.onNodeWithText("Paired with PICT0001.JPG").assertExists()
        test.onNodeWithText("RAW image · 1280 × 720").assertExists()
        test.onNodeWithText("Preview · 800 × 600").assertExists()
        test.onNodeWithText("Recipe source · RAW").assertExists()
        test.onNodeWithText("Saved JPEG",substring=true).assertDoesNotExist()
        test.onNodeWithText("Shutter to JPEG",substring=true).assertDoesNotExist()
    }
}
