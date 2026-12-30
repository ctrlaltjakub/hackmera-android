package computer.jakub.hackmera

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.iconForCard
import computer.jakub.hackmera.film.PixelTool
import computer.jakub.hackmera.film.Recipe
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class) class PixelCanvasTest {
    @get:Rule val test=createComposeRule()
    private val canvas get()=test.onNode(hasContentDescription("16 by 16",substring=true))
    private val view=PixelView()
    private val mint=0xff66ff9d.toInt()
    private var pixels by mutableStateOf(List(256){0})
    private var tool by mutableStateOf(PixelTool.PEN)
    private var edits=0
    private var picked:Int?=null

    private fun show() {
        test.setContent {
            Theme {
                Column {
                    Box(Modifier.size(240.dp)) {
                        PixelCanvas(pixels,tool,mint,view,{ pixels=it;edits++ },{ picked=it })
                    }
                    if(tool==PixelTool.PAN) ZoomTools(view)
                }
            }
        }
    }

    @Test fun interruptedStrokeOnlyUpdatesPreview() {
        show()
        canvas.performTouchInput { down(center);moveTo(center*1.4f) }
        test.runOnIdle {
            assertTrue(view.preview!!.contains(mint))
            assertEquals(0,edits)
        }
        canvas.performTouchInput { cancel() }
        test.runOnIdle {
            assertNull(view.preview)
            assertFalse(pixels.contains(mint))
            assertEquals(0,edits)
        }
    }

    @Test fun fastSingleFingerStrokeIsContinuousAndOneEdit() {
        show()
        canvas.performTouchInput {
            down(Offset(centerX*.5f,centerY))
            moveTo(Offset(centerX*1.5f,centerY))
            up()
        }
        test.runOnIdle {
            val ink=pixels.indices.filter { pixels[it]==mint }
            assertTrue(ink.size>=8)
            assertEquals((ink.first()..ink.last()).toList(),ink)
            assertEquals(1,edits)
            assertNull(view.preview)
        }
    }

    @Test fun aSecondFingerMovesAndZoomsWithoutApplyingFill() {
        tool=PixelTool.FILL
        show()
        canvas.performTouchInput {
            down(0,center*.8f)
            down(1,center*1.2f)
            updatePointerTo(0,center*.5f)
            updatePointerTo(1,center*1.5f)
            move()
            up(1)
            up(0)
        }
        test.runOnIdle {
            assertTrue(view.scale>1f)
            assertEquals(0,edits)
            assertNull(view.preview)
            assertFalse(pixels.contains(mint))
        }
    }

    @Test fun oneFingerZoomPanAndResetDoNotEditPixels() {
        tool=PixelTool.PAN
        show()
        val zoomIn=test.onNodeWithContentDescription("Zoom in")
        val zoomOut=test.onNodeWithContentDescription("Zoom out")
        val fit=test.onNodeWithText("Fit canvas")
        zoomOut.assertIsNotEnabled()
        zoomIn.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        canvas.performTouchInput { swipe(center,center*1.5f,200) }
        test.runOnIdle { assertTrue(view.origin.x>0f) }
        repeat(2) { zoomIn.performClick() }
        zoomIn.assertIsNotEnabled()
        test.onNodeWithText("800%").assertIsDisplayed()
        fit.performClick()
        test.runOnIdle {
            assertEquals(Offset.Zero,view.origin)
            assertEquals(1f,view.scale,0f)
            assertEquals(0,edits)
        }
    }

    @Test fun keyboardNavigationStaysOnTheGridAndRevealsZoomedPixels() {
        view.transform(4f)
        show()
        canvas.requestFocus().performKeyInput {
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionDown)
            pressKey(Key.Spacebar)
        }
        test.runOnIdle {
            assertEquals(mint,pixels[17])
            assertTrue(view.origin.x>0f && view.origin.y>0f)
        }
        canvas.performKeyInput { pressKey(Key.Delete) }
        test.runOnIdle {
            assertEquals(0,pixels[17])
            assertEquals(2,edits)
        }
    }

    @Test fun accessibilityActionsMovePaintSampleAndEraseOneCell() {
        show()
        canvas.performCustomAccessibilityActionWithLabel("Move down")
        canvas.performCustomAccessibilityActionWithLabel("Move right")
        canvas.performSemanticsAction(SemanticsActions.OnClick)
        canvas.assert(hasStateDescription("Column 2, row 2, #66ff9d. Pen."))
        canvas.performCustomAccessibilityActionWithLabel("Pick colour")
        test.runOnIdle {
            assertEquals(mint,picked)
            assertEquals(mint,pixels[17])
        }
        canvas.performCustomAccessibilityActionWithLabel("Erase pixel")
        test.runOnIdle {
            assertTrue(pixels.all { it==0 })
            assertEquals(2,edits)
        }
    }

    @Test fun transparentRecipeExportsTheCameraPictureWithoutChangingItsData() {
        val sim=Simulation("Blank")
        val png=sim.cover()
        assertEquals(sim,Recipe.read(png))
        val cover=BitmapFactory.decodeByteArray(png,0,png.size)
        val expected=sim.iconForCard()
        try {
            for(i in expected.indices) assertEquals(expected[i],cover.getPixel(i%16*16+8,i/16*16+8))
        } finally { cover.recycle() }
    }
}
