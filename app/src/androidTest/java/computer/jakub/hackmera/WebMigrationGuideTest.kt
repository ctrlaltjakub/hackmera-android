package computer.jakub.hackmera

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.ui.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class WebMigrationGuideTest {
    @get:Rule val test=createComposeRule()

    @Test fun requiresPreviousStartupAndExplainsCleanupWithoutOfferingAWrite() {
        test.setContent { Theme { Page { WebMigrationGuide() } } }
        for(text in listOf("already saw Startup Mode","don’t restart or remove files","Back up the card",
            "hackmera.jakub.computer/browser","Run locally","Link camera","If the installer stays on the card, stop",
            "choose Update to check the hardware"))
            test.onNodeWithText(text,substring=true).performScrollTo().assertIsDisplayed()
        test.onAllNodes(hasClickAction()).assertCountEquals(0)
    }
}
