package computer.jakub.hackmera

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.film.Palette
import computer.jakub.hackmera.ui.ColorPicker
import computer.jakub.hackmera.ui.PaletteEditor
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class) class PaletteEditorTest {
    @get:Rule val test=createComposeRule()
    private val saved=mutableListOf<Palette>()
    private var discarded=0
    private var deleted=0
    private val grid get()=test.onNodeWithTag("Palette colours")

    private fun edit(count:Int=64,copy:Boolean=false): Palette {
        val p=Palette("Night",List(count) { 0xff000000.toInt() or it })
        test.setContent {
            Theme {
                PaletteEditor(p,if(copy) emptyList() else listOf(p),if(copy) -1 else 0,
                    { discarded++ },{ saved.add(it) },{ deleted++ })
            }
        }
        return p
    }

    @Test fun moveLastSwatchToFirstWithoutLosingOtherColours() {
        val p=edit()
        grid.performScrollToIndex(63)
        test.onNodeWithContentDescription("Colour 64, #00003f")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        test.onNodeWithText("Move").performClick()
        test.onNodeWithText("Save").assertIsNotEnabled()
        grid.performScrollToIndex(0)
        test.onNodeWithContentDescription("Move to position 1").performClick()
        test.onNodeWithContentDescription("Colour 1, #00003f").assertIsSelected()
        test.onNodeWithText("Save").assertIsDisplayed().performClick()
        test.runOnIdle {
            assertEquals(listOf(p.colors.last())+p.colors.dropLast(1),saved.single().colors)
            assertEquals(0,deleted)
        }
    }

    @Test fun addAndRemovePreserveAtLeastOneSwatch() {
        val p=edit(1,true)
        val remove=test.onNodeWithContentDescription("Remove colour")
        test.onNodeWithContentDescription("Delete palette").assertDoesNotExist()
        remove.assertIsNotEnabled()
        test.onNodeWithText("Add colour").performClick()
        test.onNodeWithText("Use colour").performScrollTo().performClick()
        test.onNodeWithText("Colour 2 of 2").assertExists()
        remove.assertIsEnabled().performClick()
        remove.assertIsNotEnabled()
        test.onNodeWithText("Save").performClick()
        test.runOnIdle { assertEquals(p,saved.single()) }
    }

    @Test fun backCancelsAMoveBeforeAskingAboutUnsavedChanges() {
        edit(8)
        val back=test.onNodeWithContentDescription("Back")
        test.onNodeWithText("Move").performClick()
        back.performClick()
        test.onNodeWithText("Cancel move").assertDoesNotExist()
        test.onNodeWithContentDescription("Remove colour").performClick()
        back.performClick()
        test.onNodeWithText("Keep editing").performClick()
        test.onNodeWithText("Colour 1 of 7").assertExists()
        back.performClick()
        test.onNodeWithText("Discard changes").performClick()
        test.runOnIdle {
            assertEquals(1,discarded)
            assertEquals(0,deleted)
            assertTrue(saved.isEmpty())
        }
    }

    @Test fun fullPaletteStillAllowsEditsAndDeletionRequiresConfirmation() {
        edit(256)
        test.onNodeWithText("Add colour").assertIsNotEnabled()
        test.onNodeWithContentDescription("Edit colour").assertIsEnabled()
        val delete=test.onNodeWithContentDescription("Delete palette")
        delete.performClick()
        test.onNodeWithText("Keep palette").performClick()
        test.runOnIdle { assertEquals(0,deleted) }
        delete.performClick()
        test.onNodeWithText("Delete").performClick()
        test.runOnIdle {
            assertEquals(1,deleted)
            assertEquals(0,discarded)
            assertTrue(saved.isEmpty())
        }
    }

    @Test fun spectrumCanBeEditedWithoutADragGesture() {
        var selected=0
        test.setContent { Theme { ColorPicker(0xffff0000.toInt(),{}) { selected=it } } }
        val pad=test.onNodeWithContentDescription("Saturation and brightness")
        pad.performCustomAccessibilityActionWithLabel("Decrease saturation")
        pad.performCustomAccessibilityActionWithLabel("Decrease brightness")
        pad.assert(hasStateDescription("95% saturation, 95% brightness"))
        test.onNodeWithText("Use colour").performScrollTo().performClick()
        test.runOnIdle {
            assertTrue(selected ushr 16 and 255 in 241..243)
            assertTrue(selected and 255 in 11..13)
        }
    }

    @Test fun namedRgbSlidersAnnounceTheSavedChannels() {
        var selected=0
        test.setContent { Theme { ColorPicker(0xff000000.toInt(),{}) { selected=it } } }
        test.onNodeWithText("RGB").performClick()
        for((name,value) in listOf("Red" to 18,"Green" to 52,"Blue" to 86)) {
            val channel=test.onNodeWithContentDescription(name)
            channel.performSemanticsAction(SemanticsActions.SetProgress) { it(value.toFloat()) }
            channel.assert(hasStateDescription("$value of 255"))
        }
        test.onNodeWithText("Use colour").performScrollTo().performClick()
        test.runOnIdle { assertEquals(0xff123456.toInt(),selected) }
    }
}
