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
        test.onNodeWithText("Simulations").performClick()
        test.onNodeWithText("Preview source").assertIsDisplayed()
        test.onNodeWithText("Choose RAW file").assertIsDisplayed()
        test.onNodeWithText("Charmera RAW files").assertExists()
        test.onNodeWithText("Use sample").assertDoesNotExist()
        test.onNodeWithText("Save JPEG").assertDoesNotExist()
        test.onNodeWithText("Export PNG").assertIsEnabled()
        test.onNodeWithText("How to shoot RAW").performScrollTo().performClick()
        test.onNodeWithText("The original camera software",substring=true).assertExists()
        test.onNodeWithText("Got it").performScrollTo().performClick()
        test.runOnIdle { assertNull(hub.frame) }
    }

    @Test fun newSimulationNeedsAVisibleCameraName() {
        test.onNodeWithText("Simulations").performClick()
        test.onNodeWithText("Library").performClick()
        test.onNodeWithText("New").performClick()
        val field=test.onNode(hasSetTextAction())
        field.performTextReplacement("\u0301")
        test.onNodeWithText(BLANK_CAMERA_LABEL).assertExists()
        test.onNodeWithText("Save").assertIsNotEnabled()
        field.performTextReplacement("Été")
        test.onNodeWithText("Save").assertIsEnabled()
        test.onNodeWithText("Cancel").performClick()
    }

    @Test fun rawRecipeRequiresAnExplicitChoiceAndReusesLocalSettings() {
        val hub=hub()
        val before=test.runOnIdle {
            val shot=Capture(12,800,"MONO",hub.library.first().values)
            hub.useFrame(Frame(raw=ByteArray(1152000),width=shot.width,name="001.DNG",capture=shot))
            hub.active=null
            hub.library
        }
        test.onNodeWithText("Simulations").performClick()
        val recorded=test.onNodeWithContentDescription("Recorded simulation")
        recorded.performClick()
        test.onNodeWithText("Captured with MONO").assertIsDisplayed()
        test.onNodeWithText("Cancel").performClick()
        test.runOnIdle { assertNull(hub.active) }
        recorded.performClick()
        test.onNodeWithText("Use recipe").performClick()
        test.runOnIdle {
            assertEquals(before.first().id,hub.active)
            assertEquals(before,hub.library)
        }
    }

    @Test fun matchesTheCardArtworkButNeverReplacesAPhonesEditedRecipe() {
        val camera=Simulation.example()
        val shot=Capture(12,960,camera.name,camera.values)
        assertSame(camera,shot.recordedSimulation(emptyList(),listOf(camera)))
        val edited=camera.copy(values=neutral)
        val recovered=checkNotNull(shot.recordedSimulation(listOf(edited),listOf(camera)))
        assertNotEquals(edited.cardId,recovered.cardId)
        assertEquals(camera.values,recovered.values)
        assertNull(shot.copy(values=null).recordedSimulation(emptyList(),listOf(camera)))
    }

    @Test fun returningFromAnotherTabKeepsAnIconDraftWithItsOriginalSimulation() {
        val hub=hub()
        val original=test.runOnIdle { hub.library.first() }
        val drawing=Simulation("Night",icon=Simulation.example().icon)
        try {
            test.runOnIdle { hub.save(drawing) }
            test.onNodeWithText("Simulations").performClick()
            test.onNodeWithContentDescription("Edit pixel icon").performClick()
            test.onNodeWithContentDescription("Clear icon").performClick()
            test.onNodeWithText("Gallery").performClick()
            test.runOnIdle { hub.active=original.id }
            test.onNodeWithText("Simulations").performClick()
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
