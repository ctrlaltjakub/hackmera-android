package computer.jakub.hackmera

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.film.dials
import computer.jakub.hackmera.ui.display
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class PreciseAdjustmentTest {
    @get:Rule val test = createAndroidComposeRule<MainActivity>()

    @Test fun exactValueCancelApplyUndoAndReset() {
        val hub=test.runOnIdle { ViewModelProvider(test.activity)[Hub::class.java] }
        val original=test.runOnIdle { hub.library.first { it.id==hub.active } }
        try {
            test.onNodeWithText("Simulations").performClick()
            val entry=test.onNodeWithContentDescription("Edit Exposure value")
            entry.performClick()
            val field=test.onNode(hasSetTextAction()).assertIsDisplayed()
            field.performTextReplacement("10")
            test.onNodeWithText("Apply").assertIsNotEnabled()
            field.performTextReplacement("1")
            test.onNodeWithContentDescription("Change sign").performClick()
            test.onNodeWithText("-0.33 EV",substring=true).assertExists()
            test.onNodeWithText("Cancel").performClick()
            test.runOnIdle { assertEquals(original,hub.library.first { it.id==original.id }) }
            val change=if(original.values[16]==-8) 8 else -8
            entry.performClick()
            field.performTextReplacement(change.toString())
            field.performImeAction()
            test.runOnIdle { assertEquals(change,hub.library.first { it.id==original.id }.values[16]) }
            test.onNodeWithContentDescription("Undo adjustment").performClick()
            test.runOnIdle { assertEquals(original,hub.library.first { it.id==original.id }) }
            test.onNodeWithContentDescription("Redo adjustment").performClick()
            test.onNodeWithContentDescription("Reset Exposure").performClick()
            test.runOnIdle { assertEquals(0,hub.library.first { it.id==original.id }.values[16]) }
        } finally { test.runOnIdle { hub.save(original) } }
    }

    @Test fun unitsAndLimits() {
        assertEquals("345°",dials.first { it.key=="shadowHue" }.display(23))
        assertEquals("Coarse",dials.first { it.key=="size" }.display(4))
        for(d in dials) for(v in d.min..d.max) assertTrue(d.display(v).isNotBlank())
    }
}
