package computer.jakub.hackmera

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.HybridUpdate.Phase
import computer.jakub.hackmera.ui.*
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class CardUpdateTest {
    @get:Rule val test=createComposeRule()

    @Test fun noUpdateOnDetectionOrAfterChangingCameras() {
        val verified=mutableStateOf(false)
        val link=mutableStateOf("first")
        var count=0
        test.setContent {
            Theme { Page { CardUpdatePlan(verified.value,true,link.value) { count++ } } }
        }
        test.onNodeWithText("REMOTE - CONNECT USB",substring=true).assertDoesNotExist()
        test.onNodeWithText("Keep USB-C connected until",substring=true).assertExists()
        val update=test.onNodeWithText("Back up & update")
        val consent=test.onNode(isToggleable())
        update.assertDoesNotExist()
        test.runOnIdle { verified.value=true }
        update.performScrollTo().assertIsNotEnabled()
        consent.performScrollTo().performClick()
        update.assertIsEnabled()
        test.runOnIdle { link.value="second" }
        update.assertIsNotEnabled()
        consent.assertIsOff().performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(0,count) }
        update.performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(1,count) }
        update.assertIsNotEnabled()
        test.runOnIdle { verified.value=false }
        update.assertDoesNotExist()
    }

    @Test fun waitingForLiveEvidenceDoesNotRecommendAnotherRestartOrRollback() {
        val ready=mutableStateOf(false)
        var calls=0
        test.setContent {
            Theme { Page {
                CardUpdateStatus(Phase.VERIFY,true,ready.value,{calls++},{},{},{})
            } }
        }
        test.onNodeWithText("Checking the camera…").assertExists()
        test.onNodeWithText("Check again").assertDoesNotExist()
        test.runOnIdle { ready.value=true }
        test.onNodeWithText("The backup stays on your phone",substring=true).assertExists()
        test.onNodeWithText("Start the camera").assertDoesNotExist()
        test.onNodeWithText("Update confirmed").assertDoesNotExist()
        test.onNodeWithText("Restore previous card file").assertDoesNotExist()
        test.onNodeWithText("Check again").performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(1,calls) }
    }

    @Test fun failedStartupRequiresAnExplicitRecoveryOnTheSameConnectedCard() {
        val phase=mutableStateOf(Phase.RESTART)
        val connected=mutableStateOf(true)
        val allowed=mutableStateOf(false)
        var recoveries=0
        test.setContent {
            Theme { Page {
                CardUpdateStatus(phase.value,connected.value,true,{},{recoveries++},{},{},
                    canUndoFailedStart=allowed.value)
            } }
        }
        val undo=test.onNodeWithText("Restore previous card file")
        undo.assertDoesNotExist()
        test.runOnIdle { phase.value=Phase.FAILED_START }
        test.onNodeWithText("The new version couldn’t start").assertExists()
        test.onNodeWithText("Start the camera").assertDoesNotExist()
        undo.assertDoesNotExist()
        test.runOnIdle { allowed.value=true;connected.value=false }
        undo.assertDoesNotExist()
        test.runOnIdle { connected.value=true }
        undo.performScrollTo().assertIsEnabled()
        test.runOnIdle { Assert.assertEquals(0,recoveries) }
        undo.performClick()
        test.runOnIdle { Assert.assertEquals(1,recoveries);phase.value=Phase.CHECK_FILES }
        undo.assertDoesNotExist()
    }

    @Test fun disconnectionAndInterruptedCopyGiveDifferentNextActions() {
        val phase=mutableStateOf(Phase.RESTART)
        val connected=mutableStateOf(true)
        val calls=mutableListOf<String>()
        test.setContent {
            Theme { Page {
                CardUpdateStatus(phase.value,connected.value,true,
                    {calls.add("read")},{calls.add("undo")},{calls.add("choose")},{calls.add("close")},loadedVersion="0.3.2-dev")
            } }
        }
        val undo=test.onNodeWithText("Restore previous card file")
        val choose=test.onNodeWithText("Choose camera drive")
        test.onNodeWithText("Copy verified").assertExists()
        test.onNodeWithText("Update confirmed").assertDoesNotExist()
        test.runOnIdle { connected.value=false }
        test.onNodeWithText("Copy verified").assertDoesNotExist()
        val waiting=test.onNodeWithText("Waiting for the camera…")
        waiting.assertExists()
        choose.performScrollTo().performClick()
        test.runOnIdle { phase.value=Phase.OTHER_CARD; connected.value=true }
        waiting.assertDoesNotExist()
        choose.assertExists()
        undo.assertDoesNotExist()
        test.runOnIdle { phase.value=Phase.INTERRUPTED }
        undo.performScrollTo().performClick()
        test.runOnIdle { phase.value=Phase.CHECK_FILES }
        undo.assertDoesNotExist()
        test.onNodeWithText("Check again").performScrollTo().performClick()
        test.runOnIdle { phase.value=Phase.CONFIRMED }
        test.onNodeWithText("Hackmera 0.3.2-dev started with your settings",substring=true).assertExists()
        test.onNodeWithText("Back to camera").performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(listOf("choose","undo","read","close"),calls) }
    }
}
