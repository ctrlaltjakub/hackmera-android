package computer.jakub.hackmera

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.ui.Studio
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class StudioLibraryTest {
    @get:Rule val test=createComposeRule()
    private val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private lateinit var hub:Hub

    private fun open(wide:Boolean=false) {
        test.setContent {
            hub=viewModel<Hub> { Hub(app) }
            Theme {
                if(wide) {
                    // A landscape workspace that fits on a portrait test device.
                    val density=LocalDensity.current.density*.4f
                    CompositionLocalProvider(LocalDensity provides Density(density)) {
                        Box(Modifier.fillMaxSize()) { Box(Modifier.size(700.dp,280.dp)) { Studio(hub) } }
                    }
                } else Studio(hub)
            }
        }
        test.waitForIdle()
    }

    @Test fun deleteFromTheTopListTargetsTheRowAndPreservesAnUnrelatedSelection() {
        open()
        val one=Simulation("Studio red")
        val two=Simulation("Studio blue")
        val three=Simulation("Studio green")
        val added=listOf(one,two,three)
        val before=test.runOnIdle { hub.library }
        try {
            test.runOnIdle {
                added.forEach { hub.save(it) }
                hub.active=two.id
            }
            test.onNodeWithText(two.name).performClick()
            test.onNodeWithText("Delete simulation").assertDoesNotExist()
            test.onNodeWithText("Export PNG").assertDoesNotExist()
            for(item in added) test.onNodeWithContentDescription("More options for "+item.name).assertExists()
            fun delete(film:Simulation) {
                test.onNodeWithContentDescription("More options for "+film.name).performScrollTo().performClick()
                test.onNodeWithText("Export PNG").assertIsEnabled()
                test.onNodeWithText("Delete simulation").performClick()
            }
            delete(one)
            test.onNodeWithText("Delete simulation?").assertIsDisplayed()
            test.onNodeWithText("Cancel").performClick()
            test.runOnIdle { assertEquals(before+added,hub.library) }
            delete(one)
            test.onNodeWithText("Delete").performClick()
            test.runOnIdle {
                assertEquals(before+listOf(two,three),hub.library)
                assertEquals(two.id,hub.active)
            }
            delete(two)
            test.onNodeWithText("Delete").performClick()
            test.onNodeWithText("Connect your camera",substring=true).assertExists()
            test.runOnIdle {
                assertEquals(before+three,hub.library)
                assertEquals(three.id,hub.active)
            }
        } finally {
            test.runOnIdle { added.filter { it in hub.library }.forEach(hub::remove) }
        }
    }

    @Test fun overflowEditsTheTappedFilmAndDuplicatesItsSavedSettingsIndependently() {
        open()
        val before=test.runOnIdle { hub.library }
        val original=Simulation.example().copy(name="Menu test",id="menuTest")
        val unrelated=Simulation("Other film")
        try {
            test.runOnIdle { hub.save(original);hub.save(unrelated) }
            test.onNodeWithContentDescription("Library").performClick()
            test.onNodeWithContentDescription("More options for Menu test").performScrollTo().performClick()
            test.onNodeWithText("Edit name and icon").performClick()
            test.onNode(hasSetTextAction()).performTextReplacement("New name")
            test.onNodeWithText("Edit icon").performScrollTo().performClick()
            test.onNodeWithContentDescription("Clear icon").performClick()
            test.onNodeWithText("Save icon").performClick()
            test.onNodeWithText("Save").performClick()
            val saved=test.runOnIdle {
                val expected=original.copy(name="New name",icon=List(256){0})
                assertEquals(unrelated.id,hub.active)
                assertEquals(before+listOf(expected,unrelated),hub.library)
                expected
            }
            test.onNodeWithContentDescription("More options for New name").performScrollTo().performClick()
            test.onNodeWithText("Duplicate").performClick()
            test.onNode(hasSetTextAction()).assertTextContains("New name copy")
            test.onNodeWithText("Save").performClick()
            test.runOnIdle {
                val duplicate=hub.library.last()
                assertEquals(duplicate.id,hub.active)
                assertNotEquals(saved.id,duplicate.id)
                assertEquals(saved.copy(id=duplicate.id,name="New name copy"),duplicate)
                hub.save(duplicate.copy(values=neutral))
                assertEquals(saved,hub.library.single { it.id==saved.id })
            }
        } finally {
            test.runOnIdle { hub.library.filter { it !in before }.forEach(hub::remove) }
        }
    }

    @Test fun drawingBeforeSavingIsProvisionalAndChangingTheNamePreservesManualPixels() {
        open()
        val before=test.runOnIdle { hub.library }
        val title="Evening study"
        try {
            if(before.isNotEmpty()) test.onNodeWithContentDescription("Library").performClick()
            test.onNodeWithText("New").performClick()
            test.onNodeWithText("Edit icon").assertExists()
            test.onNode(hasSetTextAction()).performTextReplacement("Sky")
            test.onNodeWithContentDescription("Change icon colours").performScrollTo().performClick()
            test.onNodeWithText("Edit icon").performScrollTo().performClick()
            test.onNodeWithContentDescription("Clear icon").performClick()
            test.onNode(hasContentDescription("16 by 16",substring=true)).performTouchInput { click(center) }
            test.onNodeWithText("Save icon").performClick()
            test.runOnIdle { assertEquals(before,hub.library) }
            test.onNodeWithContentDescription("Change icon colours").assertDoesNotExist()
            test.onNode(hasSetTextAction()).performTextReplacement(title)
            test.onNodeWithText("Save").performClick()
            test.runOnIdle {
                val saved=hub.library.last()
                assertEquals(before+saved,hub.library)
                assertEquals(title,saved.name)
                assertEquals(saved.id,hub.active)
                assertEquals(1,saved.icon.count { it!=0 })
            }
        } finally {
            test.runOnIdle { hub.library.filter { it !in before && it.name==title }.forEach(hub::remove) }
        }
    }

    @Test fun cancellingTheNameAfterAnIconEditDoesNotCreateAFilm() {
        open()
        val before=test.runOnIdle { hub.library }
        if(before.isNotEmpty()) test.onNodeWithContentDescription("Library").performClick()
        test.onNodeWithText("New").performClick()
        test.onNode(hasSetTextAction()).performTextReplacement("Noon")
        test.onNodeWithText("Edit icon").performScrollTo().performClick()
        test.onNodeWithContentDescription("Clear icon").performClick()
        test.onNodeWithText("Save icon").performClick()
        test.onNodeWithText("Cancel").performClick()
        test.runOnIdle { assertEquals(before,hub.library) }
    }

    @Test fun landscapeKeepsThePhotoAndDrawingBesideTheirControls() {
        open(wide=true)
        val frame=Frame(raw=ByteArray(1_152_000),name="Landscape.dng")
        test.runOnIdle { hub.useFrame(frame) }
        test.waitUntil(10000) { test.onAllNodesWithContentDescription(frame.name).fetchSemanticsNodes().size==1 }
        val photo=test.onNodeWithContentDescription(frame.name).fetchSemanticsNode().boundsInRoot
        val edit=test.onNodeWithContentDescription("Edit pixel icon")
        assertTrue(photo.right<=edit.fetchSemanticsNode().boundsInRoot.left)
        val save=test.onNodeWithText("Develop").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(photo.bottom>=save.bottom)
        edit.performClick()
        val canvas=test.onNode(hasContentDescription("16 by 16",substring=true)).fetchSemanticsNode().boundsInRoot
        val back=test.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot
        assertTrue(canvas.right<=back.left)
        assertTrue(canvas.height>=photo.height-1f)
    }
}
