package computer.jakub.hackmera

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import computer.jakub.hackmera.camera.HybridKit
import computer.jakub.hackmera.ui.Settings
import computer.jakub.hackmera.ui.Theme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class AboutTest {
    @get:Rule val test=createComposeRule()

    @Test fun creditsAndLicencesWorkOfflineWithoutChoosingACamera() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        test.setContent {
            val hub=viewModel<Hub> { Hub(app) }
            Theme { Settings(hub) { error("Unexpected drive access") } }
        }
        test.onNodeWithContentDescription("About Hackmera").performClick()
        test.onNodeWithText("Android ${BuildConfig.VERSION_NAME}").assertExists()
        test.onNodeWithText("Included card software · ${HybridKit.VERSION}").assertExists()
        for(text in listOf("Risk of permanent damage","Your files and privacy","hackmera.jakub.computer","Simply 9 · Obsidiportal"))
            test.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        for(name in listOf("Hackmera · PolyForm","Original imaging code","Camera extension","Charmera EX and Film Mods",
                            "Monocypher","AndroidX and Kotlin")) {
            test.onNode(hasText(name,substring=true) and hasClickAction()).performScrollTo().performClick()
            test.onNodeWithText("Done").performClick()
        }
        test.onNodeWithContentDescription("Back to settings").performScrollTo().performClick()
        test.onNodeWithText("Camera preferences").assertExists()
    }
}
