package computer.jakub.hackmera

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.GalleryLibrary
import computer.jakub.hackmera.ui.Theme
import computer.jakub.hackmera.ui.develop
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Use only private, synthetic phone items. The app's saved card and imports
 * never supply the library or receive user actions in these tests. */
@RunWith(AndroidJUnit4::class) class GalleryTimelineTest {
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    @get:Rule val folder=TemporaryFolder(app.cacheDir)
    @get:Rule val test=createComposeRule()
    private val grid get()=test.onNodeWithTag("gallery-grid")
    private val recent=LocalDate.of(2026,3,28)
    private val earlier=LocalDate.of(2024,2,29)
    private val display=DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

    private fun item(name:String,date:LocalDate?,taken:String="2026:03:28 14:42:08"):Item {
        val file=folder.newFile(name)
        if(name.endsWith(".JPG")) {
            val bitmap=Bitmap.createBitmap(24,16,Bitmap.Config.ARGB_8888)
            try {
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,90,it)) }
            } finally { bitmap.recycle() }
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,taken)
                saveAttributes()
            }
        } else {
            // File dates and type filtering also work for items without a preview.
            file.writeBytes(ByteArray(16))
        }
        val modified=date?.atTime(12,0)?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: 0L
        return Item(Entry(name,file.path,file.length(),modified),local=file,source="timeline")
    }

    private fun open(items:List<Item>,firstDate:LocalDate=recent) {
        test.setContent {
            val hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Theme { GalleryLibrary(hub,null,items,{},{}) }
        }
        // Capture dates are read off the UI thread after the pairing scan.
        test.waitUntil(8000) {
            test.onAllNodesWithText(firstDate.format(display)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun pinchChangesGridDensityAndTheMonthSliderCanReachBothEnds() {
        val movies=List(48) { n -> item("MOVI"+(1000+n)+".MP4",recent.minusMonths(n.toLong())) }
        open(movies)
        val density=test.onNodeWithTag("gallery-density")
        fun columns()=density.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
            .substringBefore(' ').toInt()
        val before=columns()
        assertTrue(before>1)
        density.performTouchInput {
            down(0,center*.8f)
            down(1,center*1.2f)
            updatePointerTo(0,center*.6f)
            updatePointerTo(1,center*1.4f)
            move()
            up(1)
            up(0)
        }
        assertEquals(before-1,columns())
        test.onNodeWithTag("viewer-pager").assertDoesNotExist()
        val handle=test.onNodeWithTag("gallery-timeline")
        val month=DateTimeFormatter.ofPattern("LLLL yyyy")
        val select=test.onNodeWithText("Select").fetchSemanticsNode().boundsInRoot
        assertTrue("The timeline must not cover Select",select.right<=handle.fetchSemanticsNode().boundsInRoot.left)
        handle.assert(hasStateDescription(recent.format(month)))
        val distance=grid.fetchSemanticsNode().boundsInRoot.height
        handle.performTouchInput { swipe(center,center+Offset(0f,distance),500) }
        test.onNodeWithContentDescription(movies.last().file.name).assertIsDisplayed()
        handle.assert(hasStateDescription(recent.minusMonths(47).format(month)))
        handle.performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        test.onNodeWithContentDescription(movies.first().file.name).assertIsDisplayed()
        handle.assert(hasStateDescription(recent.format(month)))
    }

    @Test fun dayPickerCombinesWithSearchAndKeepsUndatedItemsReachable() {
        val jpeg=item("PICT0001.JPG",earlier)
        val raw=item("PICT0002.DNG",earlier)
        val video=item("MOVI0003.MP4",null)
        open(listOf(jpeg,raw,video))
        fun select(label:String) {
            test.onNodeWithContentDescription("Filter by date").performClick()
            if(label=="Date unknown") test.onNode(hasText(label) and hasAnyAncestor(isDialog())).performScrollTo().performClick()
            else {
                test.onNodeWithContentDescription("From year").performClick()
                test.onNodeWithContentDescription("Year 2024").performScrollTo().performClick()
                test.onNodeWithContentDescription("From month").performClick()
                test.onNodeWithText("Feb").performScrollTo().performClick()
                test.onNodeWithContentDescription("From day").performClick()
                test.onNodeWithContentDescription(label).performScrollTo().performClick()
            }
            test.onNodeWithText("Show 1 file").performClick()
        }
        select(earlier.format(display))
        test.onNodeWithContentDescription(raw.file.name).assertIsDisplayed()
        test.onNodeWithContentDescription(jpeg.file.name).assertDoesNotExist()
        test.onNodeWithContentDescription(video.file.name).assertDoesNotExist()
        test.onNodeWithContentDescription("Search files").performClick()
        test.onNode(hasSetTextAction()).performTextInput("0001")
        test.onNodeWithText("No matching files").assertExists()
        test.onNodeWithContentDescription("Clear search").performClick()
        select("Date unknown")
        test.onNodeWithContentDescription(video.file.name).assertIsDisplayed()
        test.onNodeWithContentDescription(raw.file.name).assertDoesNotExist()
        test.onNodeWithContentDescription("Clear date filter").performClick()
        test.onNodeWithContentDescription(jpeg.file.name).assertIsDisplayed()
        test.onNodeWithContentDescription("Clear date filter").assertDoesNotExist()
    }

    @Test fun recordedValuesUseStudioUnitsAndExcludeUnchangedDials() {
        val values=computer.jakub.hackmera.film.dials.map { it.initial }.toMutableList()
        values[11]=3
        values[16]=-2
        values[26]=19
        test.setContent { Theme { androidx.compose.foundation.layout.Column {
            computer.jakub.hackmera.ui.RecordedAdjustments(values)
        } } }
        val panel=test.onNodeWithText("Recorded adjustments · 3")
        panel.performClick()
        for(text in listOf("Grain size","Bold","Exposure","-0.67 EV","Shadow hue","285°"))
            test.onNodeWithText(text).assertExists()
        test.onNodeWithText("Brightness").assertDoesNotExist()
        panel.performClick()
        test.onNodeWithText("Exposure").assertDoesNotExist()
    }

    @Test fun sortsDayGroupsInBothDirectionsAndKeepsMissingDatesLast() {
        val newest=item("MOVI0001.MP4",recent)
        val oldest=item("MOVI9998.MP4",earlier)
        val unknown=item("MOVI9999.MP4",null)
        open(listOf(unknown,oldest,newest))
        fun checkOrder(first:LocalDate,a:Item,second:LocalDate,b:Item) {
            val nodes=listOf(
                test.onNodeWithText(first.format(display)),test.onNodeWithContentDescription(a.file.name),
                test.onNodeWithText(second.format(display)),test.onNodeWithContentDescription(b.file.name),
                test.onNodeWithText("Date unknown"),test.onNodeWithContentDescription(unknown.file.name)
            )
            // The first grid item contains the controls. Compare adjacent rows
            // so that even a short screen can exercise all three groups.
            nodes.zipWithNext().forEachIndexed { index,(before,after) ->
                grid.performScrollToIndex(index+1)
                val top=before.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
                val next=after.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
                assertTrue("Unexpected date or file at grid row ${index+1}",top<next)
            }
            grid.performScrollToIndex(0)
        }
        val ascending=test.onNodeWithContentDescription("Sort oldest first")
        val descending=test.onNodeWithContentDescription("Sort newest first")
        ascending.assertIsDisplayed().assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Newest first"))
        descending.assertDoesNotExist()
        checkOrder(recent,newest,earlier,oldest)
        ascending.performClick()
        ascending.assertDoesNotExist()
        descending.assertIsDisplayed().assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Oldest first"))
        checkOrder(earlier,oldest,recent,newest)
        descending.performClick()
        ascending.assertIsDisplayed()
        checkOrder(recent,newest,earlier,oldest)
    }

    @Test fun mixedLibraryUsesCaptureDateAndEachFilterKeepsItsOwnItems() {
        val jpeg=item("PICT0001.JPG",earlier) // Its embedded date is newer than its file date.
        val raw=item("PICT0002.DNG",recent)
        val video=item("MOVI0003.MP4",recent)
        val entries=listOf(jpeg,raw,video)
        open(entries)
        // The first frame may still be grouped by the JPEG's older file date.
        test.waitUntil(8000) {
            test.onAllNodesWithText(earlier.format(display)).fetchSemanticsNodes().isEmpty() &&
                test.onAllNodesWithContentDescription(jpeg.file.name).fetchSemanticsNodes().isNotEmpty()
        }
        fun filter(label:String)=test.onNode(hasText(label,substring=true,ignoreCase=true) and hasClickAction())
        fun visible(vararg selected:Item) {
            test.onAllNodesWithText(recent.format(display)).assertCountEquals(1)
            test.onNodeWithText(earlier.format(display)).assertDoesNotExist()
            for(item in entries) {
                val cell=test.onNodeWithContentDescription(item.file.name)
                if(item in selected) cell.assertIsDisplayed() else cell.assertDoesNotExist()
            }
        }
        visible(jpeg,raw,video)
        for((label,item) in listOf("JPEG" to jpeg,"RAW" to raw,"Videos" to video)) {
            filter(label).performScrollTo().performClick()
            visible(item)
        }
        filter("All").performScrollTo().performClick()
        visible(jpeg,raw,video)
    }

    private fun fakeCard(driveId:String):Card {
        // Selecting a folder here is purely UI state. Any file access is a failure.
        val fake=object:Drive {
            override val id=driveId
            override val canWrite=true
            override fun children(folder:Entry?):List<Entry> = error("Unexpected drive access")
            override fun open(file:Entry):InputStream=error("Unexpected read")
            override fun create(folder:Entry?,name:String,directory:Boolean):Entry=error("Unexpected create")
            override fun rename(file:Entry,name:String):Entry=error("Unexpected rename")
            override fun delete(file:Entry):Unit=error("Unexpected delete")
            override fun writeNew(file:Entry,write:(OutputStream)->Unit):Unit=error("Unexpected write")
        }
        val index=mapOf("DCIM" to Entry("DCIM","DCIM",0,0,true))
        return Card(fake,index,null,"",null,null,null,null,null,null)
    }

    @Test fun returningPhoneOriginalsRequiresFreshApprovalAfterAnotherCardAppears() {
        val camera=mutableStateOf<Card?>(fakeCard("first"))
        val photo=item("PICT0001.JPG",recent)
        val local=photo.copy(file=photo.file.copy(path="DCIM/"+photo.file.name))
        val privatePhoto=photo.copy(file=photo.file.copy(path="SPIDCIM/PICT0002.JPG"))
        val entries=listOf(local,privatePhoto)
        test.setContent {
            val hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            Theme { GalleryLibrary(hub,camera.value,entries,{},{}) }
        }
        test.onNodeWithText("Phone").assertDoesNotExist()
        test.onNodeWithText("Select").performClick()
        val send=test.onNodeWithText("Copy to camera",substring=true)
        test.onNodeWithContentDescription(privatePhoto.file.name).performClick()
        send.assertIsNotEnabled()
        test.onNodeWithContentDescription(privatePhoto.file.name).performClick()
        test.onNodeWithContentDescription(local.file.name).performClick()
        test.waitUntil(8000) {
            test.onAllNodes(hasText("Copy to camera",substring=true) and isEnabled()).fetchSemanticsNodes().size==1
        }
        send.performClick()
        test.onNodeWithText("Copy originals").assertIsEnabled()
        test.runOnIdle { camera.value=null }
        test.onNodeWithText("Copy originals").assertDoesNotExist()
        test.runOnIdle { camera.value=fakeCard("second") }
        test.onNodeWithText("Copy originals").assertDoesNotExist()
    }

    @Test fun fullViewerRereadsChangedOriginalWithTheSameKeyAndBlocksSavingWhileBusy() {
        val first=item("PICT0001.JPG",recent)
        // Writing EXIF a second time adds a directory and changes the length.
        // Generate two originals with the same length and different timestamps.
        val next=checkNotNull(item("replacement.JPG",recent,"2024:02:29 14:42:08").local)
        assertEquals("Fixture must keep the original file length",first.file.size,next.length())
        val second=first.copy(local=next)
        assertNotNull(second.develop(false).rotationKey)
        assertEquals(first.key,second.key)
        val entries=mutableStateOf(listOf(first))
        lateinit var workshop:Hub
        test.setContent {
            val hub=viewModel<Hub> { Hub(app,enableGallery=false) }
            workshop=hub
            Theme { GalleryLibrary(hub,null,entries.value,{},{}) }
        }
        fun waitForStamp(date:LocalDate) {
            val stamp=date.atTime(14,42,8)
                .format(display)+" · 14:42:08"
            test.waitUntil(8000) {
                test.onAllNodesWithText(stamp,substring=true).fetchSemanticsNodes().size==1
            }
        }
        test.onNodeWithContentDescription(first.file.name).performClick()
        waitForStamp(recent)
        test.runOnIdle { entries.value=listOf(second) }
        waitForStamp(earlier)
        val save=test.onNodeWithContentDescription("Save original")
        val pending=CompletableDeferred<Unit>()
        test.runOnIdle { workshop.runTask("Pending copy",{ pending.await() }) {} }
        try {
            save.assertIsNotEnabled()
        } finally { pending.complete(Unit) }
        test.waitUntil(8000) {
            test.onAllNodes(hasContentDescription("Save original") and isEnabled()).fetchSemanticsNodes().size==1
        }
    }

    @Test fun scrollingTheGridMovesTheGalleryHeaderOffscreenAndBack() {
        open(List(72) { item("MOVI${1000+it}.MP4",recent) })
        val title=test.onNodeWithText("Gallery")
        title.assertIsDisplayed()
        grid.performScrollToIndex(40)
        title.assertIsNotDisplayed()
        grid.performScrollToIndex(0)
        title.assertIsDisplayed()
    }
}
