package computer.jakub.hackmera

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.Capture
import computer.jakub.hackmera.film.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class StudioSourceTest {
    @get:Rule val test=createAndroidComposeRule<MainActivity>()
    private fun hub()=test.runOnIdle { ViewModelProvider(test.activity)[Hub::class.java] }

    @Test fun simulationsStartsWithARawChooserAndNoPhotoExport() {
        val hub=hub()
        // The secondary Camera shortcut is only available when disconnected.
        // The tab opens the same Studio page without changing saved drives.
        test.onNodeWithText("Films").performClick()
        test.onNodeWithText("Preview source").assertIsDisplayed()
        test.onNodeWithText("Choose RAW photos").assertIsDisplayed()
        test.onNodeWithText("Use sample").assertDoesNotExist()
        test.onNodeWithText("Develop").assertDoesNotExist()
        test.onNodeWithText("Export PNG").assertDoesNotExist()
        test.onNodeWithText("Choose RAW photos").performClick()
        test.onNodeWithText("RAW photos").assertIsDisplayed()
        test.onNodeWithContentDescription("Back to preview").performClick()
        test.onNodeWithText("How to shoot RAW").performScrollTo().performClick()
        test.onNodeWithText("The original camera software",substring=true).assertExists()
        test.onNodeWithText("Got it").performScrollTo().performClick()
        test.runOnIdle { assertNull(hub.frame) }
    }

    @Test fun newSimulationNeedsAVisibleCameraName() {
        test.onNodeWithText("Films").performClick()
        test.onNodeWithContentDescription("Library").performClick()
        test.onNodeWithText("New").performClick()
        val field=test.onNode(hasSetTextAction())
        field.performTextReplacement("\u0301")
        test.onNodeWithText(BLANK_CAMERA_LABEL).assertExists()
        test.onNodeWithText("Save").assertIsNotEnabled()
        field.performTextReplacement("Été")
        test.onNodeWithText("Save").assertIsEnabled()
        test.onNodeWithText("Cancel").performClick()
    }

    @Test fun openingRawAutomaticallySelectsTheRecordedFilmOnlyForMatchingSettings() {
        val hub=hub()
        val other=Simulation("Second film")
        val original=test.runOnIdle { hub.library.first() }
        val shot=Capture(12,800,original.cameraName,original.values)
        val frame=Frame(ByteArray(1152000),width=shot.width,name="001.DNG",capture=shot)
        try {
            test.runOnIdle {
                val before=hub.library
                hub.save(other)
                hub.useFrame(frame)
                assertEquals(original.id,hub.active)
                assertEquals(before+other,hub.library)
            }
            test.onNodeWithText("Films").performClick()
            test.onNodeWithText(original.name).assertExists()
            test.onNodeWithContentDescription("Recorded simulation").assertDoesNotExist()
            test.onNodeWithContentDescription("Compare films").assertExists()
            test.runOnIdle {
                val before=hub.library
                val unmatched=shot.copy(values=neutral.toMutableList().apply { set(1,21) })
                hub.active=other.id
                hub.useFrame(Frame(frame.raw,shot.width,name="002.DNG",capture=unmatched))
                assertEquals(other.id,hub.active)
                assertEquals(before,hub.library)
            }
        } finally {
            test.runOnIdle { hub.remove(other) }
        }
    }

    @Test fun rawBatchUsesTheFirstMatchingLookAndKeepsTheUsersChoiceWhenPaging() {
        val hub=hub()
        val other=Simulation("Other film")
        val original=test.runOnIdle { hub.library.first() }
        fun raw(sim:Simulation)=Frame(ByteArray(1152000),name=sim.id,capture=Capture(12,960,sim.cameraName,sim.values))
        val batch=listOf(raw(original),raw(other))
        try {
            test.runOnIdle {
                hub.save(other)
                hub.useFrames(batch)
                assertEquals(original.id,hub.active)
                hub.selectFrame(batch.last())
                assertEquals(original.id,hub.active)
                hub.active=other.id
                hub.selectFrame(batch.first())
                assertEquals(other.id,hub.active)
            }
        } finally {
            test.runOnIdle { hub.remove(other) }
        }
    }

    @Test fun returningFromAnotherTabKeepsAnIconDraftWithItsOriginalSimulation() {
        val hub=hub()
        val original=test.runOnIdle { hub.library.first() }
        val drawing=Simulation("Night",icon=Simulation.example().icon)
        try {
            test.runOnIdle { hub.save(drawing) }
            test.onNodeWithText("Films").performClick()
            test.onNodeWithContentDescription("Edit pixel icon").performClick()
            test.onNodeWithContentDescription("Clear icon").performClick()
            test.onNodeWithText("Gallery").performClick()
            test.runOnIdle { hub.active=original.id }
            test.onNodeWithText("Films").performClick()
            test.onNodeWithText("NIGHT").assertIsDisplayed()
            test.onNodeWithContentDescription("Undo stroke").assertIsEnabled().performClick()
            test.onNodeWithContentDescription("Redo stroke").assertIsEnabled().performClick()
            test.onNodeWithText("Save icon").performClick()
            test.runOnIdle {
                assertEquals(original.id,hub.active)
                assertEquals(original,hub.library.first())
                assertTrue(hub.library.single { it.id==drawing.id }.icon.all { it==0 })
            }
        } finally {
            test.runOnIdle { hub.remove(drawing) }
        }
    }
}
