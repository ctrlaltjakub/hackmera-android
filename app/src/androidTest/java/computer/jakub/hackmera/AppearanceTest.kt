package computer.jakub.hackmera

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.HybridKit
import computer.jakub.hackmera.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AppearanceTest {
    @get:Rule val test=createComposeRule()
    @Test fun appColoursAndUserChoiceChangeTogether() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val prefs=app.getSharedPreferences("appearance",Context.MODE_PRIVATE)
        val old=prefs.getString("mode",null)
        var surface=Color.Unspecified
        try {
            test.setContent { Theme {
                val current=MaterialTheme.colorScheme.surface
                SideEffect { surface=current }
                Panel { AppearancePicker() }
            } }
            for((option,colour) in listOf("Dark" to Ink,"Light" to Paper)) {
                test.onNodeWithText(option).performClick()
                test.runOnIdle {
                    assertEquals(colour,surface)
                    assertEquals(option,prefs.getString("mode",null))
                }
            }
        } finally { prefs.edit().putString("mode",old).commit() }
    }

    @Test fun illustratedGuideStepsMatchTheCurrentAndOlderCamera() {
        test.setContent { Theme { CameraGuide(HybridKit.VERSION,true){} } }
        for(text in listOf("Film simulations","Flash","Camera settings","Photo stamp","Shoot RAW","Delete a shot","Camera remote")) {
            test.onNodeWithText(text).assertExists()
            if(text!="Camera remote") {
                test.onNodeWithText("Next").performClick()
                test.waitForIdle()
            }
        }
        test.onNodeWithText("At REMOTE - CONNECT USB",substring=true).assertExists()
        test.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test fun openExactlyThePublishedOriginalReadOnly() {
        val uri=Uri.parse("content://media/external/images/media/23")
        val intent=galleryViewIntent(uri,"image/jpeg")
        assertEquals(Intent.ACTION_VIEW,intent.action)
        assertEquals(uri,intent.data)
        assertEquals("image/jpeg",intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
    }
}
