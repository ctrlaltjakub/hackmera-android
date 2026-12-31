package computer.jakub.hackmera

import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.sha256
import computer.jakub.hackmera.film.*
import computer.jakub.hackmera.ui.cover
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.nio.ByteBuffer

@RunWith(AndroidJUnit4::class) class StudioTest {
    @get:Rule val test = createAndroidComposeRule<MainActivity>()

    @Test fun comparisonToWebAssemblyOnSyntheticRaw() {
        val raw=ByteArray(1152000) { (it*31 xor (it ushr 5) xor 27).toByte() }
        val digests=listOf(
            "4a01f47ed29b05a849c4f60509ded19d9fd366fc4a09346d4c6164a2088cbea4",
            "81df85d84ce9045ec68c788f8486b5793fe0fb3af65a5533ae308feb246b1a31",
            "f2c5871b5f8ac333e68fa4fe264d61a68078e9eb2055962a00bea984631a850a",
            "36b95bcd11af3bd17169599a5338af3c7dc2fae1b788886b5f84d2a6f12a2549",
            "f46cf60d34bd8c5a2ab8caa804a9d595056c14e8e593dbc39ae9389b2403e2f4",
            "3ebbb5abb0f49e32311e12b369e76cec1d744f61c5c084d805e319197c564008"
        )
        var i=0
        for(w in listOf(800,960)) for(settings in listOf(neutral,Simulation.legacyExample().values,dials.mapIndexed { n,d -> if(n%2==0)d.min else d.max })) {
            val b=Engine.develop(Frame(raw=raw,width=w),settings)
            val out=ByteBuffer.allocate(b.byteCount)
            b.copyPixelsToBuffer(out)
            assertEquals("$w case $i",digests[i++],out.array().sha256())
            b.recycle()
        }
        val sample=Simulation.example()
        assertEquals(sample,Recipe.read(sample.cover()))
    }

    @Test fun editorAndPaletteWorkWithoutAPhoto() {
        test.onNodeWithText("Films").performClick()
        test.onNodeWithText("Choose RAW photos").assertExists()
        test.onNodeWithContentDescription("Edit pixel icon").performClick()
        test.onNodeWithContentDescription("#66ff9d").performClick()
        test.onNode(hasContentDescription("16 by 16",substring=true)).performTouchInput {
            swipe(topLeft+center*.45f,bottomRight-center*.25f,500)
        }
        test.onNodeWithContentDescription("Undo stroke").assertIsEnabled().performClick()
        test.onNodeWithContentDescription("Redo stroke").assertIsEnabled()
        test.onNodeWithText("Simply 9").performClick()
        test.onNodeWithText("Obsidiportal").assertIsDisplayed()
        val hub=test.runOnIdle { ViewModelProvider(test.activity)[Hub::class.java] }
        val existing=test.runOnIdle { hub.palettes }
        val proposed=paletteTitle("Simply 9",existing+hub.builtins,copy=true)
        test.onNodeWithContentDescription("Duplicate Simply 9").performClick()
        val field=test.onNode(hasSetTextAction()).assertIsDisplayed()
        field.assertTextContains(proposed)
        field.performTextReplacement("simply 9")
        test.onNodeWithText("Save").assertIsNotEnabled()
        test.onNodeWithText("This palette name is already in use.").assertIsDisplayed()
        field.performTextReplacement(proposed)
        test.onNodeWithText("Save").assertIsEnabled().performClick()
        test.onNodeWithText(proposed).assertIsDisplayed()
        test.runOnIdle {
            assertEquals(existing,hub.palettes.dropLast(1))
            assertEquals(proposed,hub.palettes.last().title)
            assertEquals(hub.builtins.first().colors,hub.palettes.last().colors)
            hub.savePalette(null,existing.size)
        }
        test.onNodeWithText("Save icon").performClick()
        test.onNodeWithText("Export PNG").assertDoesNotExist()
        test.onNodeWithText("Save to phone").assertDoesNotExist()
        test.onNodeWithContentDescription("Library").assertIsDisplayed()
    }
}
