package computer.jakub.hackmera

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.film.samplePhoto
import computer.jakub.hackmera.ui.Histogram
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class SampledColourTest {
    @get:Rule val test=createComposeRule()
    private val colours=listOf(Color.BLACK,Color.BLUE,Color.RED,Color.GREEN,Color.YELLOW,Color.WHITE)
    private fun stripes():Bitmap {
        val pixels=IntArray(96*11) { colours[it%96/16] }
        return Bitmap.createBitmap(pixels,96,11,Bitmap.Config.ARGB_8888)
    }

    @Test fun samplesEverySeventhPixelAcrossRowsAndOrdersTheSixShades() {
        val sample=samplePhoto(stripes())
        assertEquals(128,sample.brightness.size)
        assertEquals((96*11+6)/7,sample.brightness.sum())
        assertEquals(colours.toSet(),sample.colours.toSet())
        assertEquals(Color.BLACK,sample.colours.first())
        assertEquals(Color.WHITE,sample.colours.last())
    }

    @Test fun touchCopiesTheHexCodeAndAChangedPreviewReplacesOldTargets() {
        val copies=mutableListOf<String>()
        var image by mutableStateOf(stripes())
        test.setContent {
            Theme { Column(Modifier.width(232.dp)) { Histogram(image) { copies.add(it) } } }
        }
        fun awaitColour(name:String) {
            test.waitUntil(5000) { test.onAllNodesWithContentDescription(name).fetchSemanticsNodes().size==1 }
        }
        test.onNodeWithText("Dominant colours – tap to copy",ignoreCase=true).assertExists()
        awaitColour("Copy #ff0000")
        test.onNodeWithContentDescription("Copy #ff0000")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performTouchInput { click() }
        test.runOnIdle {
            assertEquals(listOf("#ff0000"),copies)
            image=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).apply { eraseColor(0xff00a0bd.toInt()) }
        }
        awaitColour("Copy #00a0bd")
        test.onNodeWithContentDescription("Copy #ff0000").assertDoesNotExist()
        test.onNodeWithContentDescription("Copy #00a0bd").performClick()
        test.runOnIdle { assertEquals(listOf("#ff0000","#00a0bd"),copies) }
    }
}
