package computer.jakub.hackmera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.HybridKit
import computer.jakub.hackmera.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class CameraPreviewScreenTest {
    @get:Rule val test=createComposeRule()
    private val session=SimulatorSession()
    private var exited=false
    private fun render(scene:Scene?=null) {
        session.sample=scene?.let { PreviewCamera(it) }
        test.setContent { Theme { CameraSimulator(session) { exited=true } } }
    }

    @Test fun switchResetAndExitAreAlwaysAvailable() {
        render()
        test.onNodeWithText("Original Kodak software").performClick()
        test.onNodeWithText("PREVIEW").assertIsDisplayed()
        test.onNodeWithText("Camera software").performScrollTo().performClick()
        test.onNodeWithText("Hardware unverified").assertExists()
        test.onNodeWithContentDescription("Change scenario").performClick()
        test.onNodeWithText("Find a scenario").performTextInput("unsupported display")
        test.onNodeWithText("Unsupported display").performClick()
        test.onNodeWithText("Unsupported hardware").assertExists()
        val previous=session.sample
        test.onNodeWithContentDescription("Reset scenario").performClick()
        test.runOnIdle {
            assertNotSame(previous,session.sample)
            assertEquals(Scene.UNSUPPORTED_DISPLAY,session.sample?.scene)
        }
        test.onNodeWithText("Exit").performClick()
        test.runOnIdle { assertTrue(exited) }
    }

    @Test fun finishingAConfirmedInstallationReturnsToCameraAfterCleanup() {
        // Keep CameraPage alive while cleanup finishes, as on a physical
        // connection. The scenario picker recreates it on every scene change.
        val demo=PreviewCamera(Scene.INSTALL_DONE)
        val ui=CameraUi(demo)
        test.setContent { Theme { CameraPage(ui,{}, {_,_->}, {}) } }
        test.onNodeWithText("Hackmera is running").assertExists()
        test.onNodeWithText("Finish installation").performScrollTo().performClick()
        test.runOnIdle {
            assertEquals(PreviewWork.CLEAN,demo.work)
            demo.finish()
            assertEquals(Scene.CURRENT,demo.scene)
        }
        test.onNodeWithText("Risk of permanent damage").assertDoesNotExist()
        test.onNodeWithContentDescription("Camera guide").assertExists()
    }

    @Test fun updateUsesProductionConsentAndARehearsedRestart() {
        render(Scene.UPDATE)
        test.onNodeWithText("Hackmera ${HybridKit.VERSION} available").performScrollTo().performClick()
        test.onNodeWithText("Back up & update").assertIsNotEnabled()
        test.onNodeWithText("I accept responsibility",substring=true).performScrollTo().performClick()
        test.onNodeWithText("Back up & update").performScrollTo().performClick()
        test.waitUntil(5000) { session.sample?.scene==Scene.UPDATE_RESTART }
        test.onNodeWithText("Copy verified").assertExists()
        test.onNodeWithText("Simulate restart").performClick()
        test.waitUntil(5000) { session.sample?.scene==Scene.UPDATE_CONFIRMED }
        test.onNodeWithText("Update confirmed").assertExists()
    }

    @Test fun exitStaysReachableWithLargeTextAndAShortScreen() {
        session.sample=PreviewCamera(Scene.PREVIOUS_UNSUPPORTED)
        test.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,1.7f)) {
                Theme { Box(Modifier.size(310.dp,300.dp)) { CameraSimulator(session) { exited=true } } }
            }
        }
        test.onNodeWithText("PREVIEW").assertIsDisplayed()
        test.onNodeWithText("Exit").assertIsDisplayed().assertHasClickAction().performClick()
        test.runOnIdle { assertTrue(exited) }
    }

    @Test fun everyScenarioOpensWithoutADeviceOrLibrary() {
        render(Scene.CURRENT)
        for(scene in Scene.entries) {
            test.runOnIdle { session.sample=PreviewCamera(scene) }
            test.onNodeWithText("PREVIEW").assertIsDisplayed()
            test.onNodeWithText("Exit").assertIsDisplayed()
            test.onNode(hasText("Settings") or hasContentDescription("Settings")).performClick()
            test.onNodeWithText("CHARMERA").assertExists()
        }
    }
}
