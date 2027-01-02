package computer.jakub.hackmera

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.ItemViewer
import computer.jakub.hackmera.ui.Theme
import computer.jakub.hackmera.ui.Thumbnails
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class GalleryViewerMergeTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    @get:Rule val folder=TemporaryFolder(app.cacheDir)
    @get:Rule val test=createComposeRule()

    @Test fun rotatingLastPhotoWhilePagesMergePreservesSelectionAndNavigation() {
        val bitmap=Bitmap.createBitmap(48,32,Bitmap.Config.ARGB_8888)
        val originals=try {
            List(103) { i ->
                val file=folder.newFile("PICT${(i+1).toString().padStart(4,'0')}.JPG")
                bitmap.eraseColor(android.graphics.Color.rgb(i,255-i,42))
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)) }
                Item(Entry("DCIM/${file.name}",file.path,file.length(),123456),local=file,
                    digest=file.readBytes().sha256())
            }
        } finally { bitmap.recycle() }
        val last=originals.last()
        val merged=originals.drop(1)
        val reordered=merged.reversed()
        test.setContent {
            val hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            val thumbs=remember { Thumbnails() }
            var selected by remember { mutableStateOf(last.key) }
            val start=remember { hub.rotation(last.rotationKey) }
            // Deliver the smaller row in the same frame as the rotation. The
            // old pager could request page 102 from the 102 remaining files.
            val row=when((hub.rotation(last.rotationKey)-start+4)%4) {
                0 -> originals
                1 -> merged
                2 -> reordered
                else -> listOf(last)
            }
            Theme {
                ItemViewer(hub,row,row.indexOfFirst { it.key==selected },emptyMap(),true,thumbs,
                    {},{ selected=row[it].key },{},{},{_,_->},false,{},{})
            }
        }
        val previous=test.onNodeWithContentDescription("Previous file")
        val next=test.onNodeWithContentDescription("Next file")
        fun rotateLast() {
            test.waitUntil(10000) {
                test.onAllNodes(hasContentDescription("Rotate image") and isEnabled()).fetchSemanticsNodes().size==1
            }
            test.onNodeWithContentDescription("Rotate image").performClick()
            test.onNodeWithText(last.file.name).assertIsDisplayed()
        }
        rotateLast()
        previous.assertIsEnabled().performClick()
        test.onNodeWithText(merged[merged.lastIndex-1].file.name).assertIsDisplayed()
        next.assertIsEnabled().performClick()
        rotateLast()
        previous.assertIsNotEnabled()
        next.assertIsEnabled()
        rotateLast()
        previous.assertIsNotEnabled()
        next.assertIsNotEnabled()
        rotateLast()
        previous.assertIsEnabled()
        next.assertIsNotEnabled()
    }
}
