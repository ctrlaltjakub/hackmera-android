package computer.jakub.hackmera

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.FirstInstall.Phase
import computer.jakub.hackmera.ui.FirstInstallPlan
import computer.jakub.hackmera.ui.FirstInstallStatus
import computer.jakub.hackmera.ui.Page
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class FirstInstallScreenTest {
    @get:Rule val test=createComposeRule()
    private val camera=mutableStateOf("first")
    private val ready=mutableStateOf(true)
    private val verified=mutableStateOf(true)
    private val calls=mutableListOf<String>()
    private val review get()=test.onNodeWithText("Review first installation")
    private val confirm get()=test.onNodeWithText("Back up & prepare install")
    private val boxes get()=test.onAllNodes(isToggleable() and SemanticsMatcher.expectValue(
        androidx.compose.ui.semantics.SemanticsProperties.Role,androidx.compose.ui.semantics.Role.Checkbox
    )).assertCountEquals(2)
    private val delay get()=test.onNodeWithText("Allow muting the startup sound")

    private fun show() {
        test.setContent { Theme { Page {
            val selected=camera.value
            FirstInstallPlan(selected,ready.value,verified.value) { calls.add(if(it) "delayed" else selected) }
        } } }
    }

    private fun assertReset() {
        confirm.assertDoesNotExist()
        boxes[0].assertIsOff()
        boxes[1].assertIsOff()
        review.assertIsNotEnabled()
    }

    private fun reviewBoth() {
        assertReset()
        boxes[0].performScrollTo().performClick()
        review.assertIsNotEnabled()
        boxes[1].performScrollTo().performClick()
        review.performScrollTo().assertIsEnabled().performClick()
        confirm.assertIsEnabled()
        test.runOnIdle { assertEquals(0,calls.size) }
    }

    @Test fun ownerReinstallOffersNormalStartupOnlyAndRefreshesConsent() {
        test.setContent { Theme { Page {
            FirstInstallPlan(camera.value,true,true,owner=true) { calls.add(if(it) "delayed" else "normal") }
        } } }
        test.onNodeWithText("Reinstall on this test camera").assertExists()
        delay.assertDoesNotExist()
        val action=test.onNodeWithText("Review reinstall")
        action.assertIsNotEnabled()
        for(i in 0..1) boxes[i].performScrollTo().performClick()
        action.performScrollTo().performClick()
        confirm.assertExists()
        test.runOnIdle { camera.value="second" }
        confirm.assertDoesNotExist()
        action.assertIsNotEnabled()
        for(i in 0..1) boxes[i].assertIsOff().performScrollTo().performClick()
        action.performScrollTo().performClick()
        confirm.performClick()
        test.runOnIdle { assertEquals(listOf("normal"),calls) }
    }

    @Test fun cancelClearsApprovalsAndOnlyFinalConfirmationStartsOnce() {
        show()
        test.onNodeWithText("Hardware unverified").assertExists()
        test.onNodeWithText("SP140A sensor and 0x9109 display",substring=true).assertExists()
        test.onNodeWithText("three cameras",substring=true).assertExists()
        test.onNodeWithText("can’t back up the program",substring=true).assertExists()
        test.onNodeWithText("Removing the card won’t undo it",substring=true).assertExists()
        test.onNodeWithText("recover it over USB",substring=true).assertExists()
        reviewBoth()
        test.onNodeWithText("Cancel").performClick()
        reviewBoth()
        confirm.performClick()
        assertReset()
        test.runOnIdle { assertEquals(listOf("first"),calls) }
    }

    @Test fun optionalDelayRequiresFreshConsentAndAppearsInTheReview() {
        show()
        delay.assertIsOff()
        boxes[0].performScrollTo().performClick()
        boxes[1].performScrollTo().performClick()
        review.assertIsEnabled()
        delay.performScrollTo().performClick().assertIsOn()
        reviewBoth()
        test.onNodeWithText("You chose a delayed startup sound",substring=true).performScrollTo().assertIsDisplayed()
        confirm.performClick()
        test.runOnIdle { assertEquals(listOf("delayed"),calls) }
    }

    @Test fun changingCameraOrLosingTheReferenceResetsTheOptionalDelay() {
        show()
        delay.performScrollTo().performClick().assertIsOn()
        test.runOnIdle { camera.value="second" }
        delay.assertIsOff().performScrollTo().performClick()
        test.runOnIdle { verified.value=false }
        delay.assertDoesNotExist()
        test.runOnIdle { verified.value=true }
        delay.assertIsOff()
        assertReset()
    }

    @Test fun changingTheSelectedCameraClosesTheDialogAndForgetsBothApprovals() {
        show()
        reviewBoth()
        test.runOnIdle { camera.value="second" }
        assertReset()
        test.runOnIdle { camera.value="first" }
        assertReset()
        test.runOnIdle { assertEquals(0,calls.size) }
    }

    @Test fun changingAvailabilityOrLosingTheVerifiedFileRequiresFreshConsent() {
        verified.value=false
        show()
        assertReset()
        boxes[0].assertIsNotEnabled()
        boxes[1].assertIsNotEnabled()
        test.runOnIdle { verified.value=true }
        for(condition in listOf(ready,verified)) {
            reviewBoth()
            test.runOnIdle { condition.value=false }
            assertReset()
            boxes[0].assertIsNotEnabled()
            boxes[1].assertIsNotEnabled()
            test.runOnIdle { condition.value=true }
            assertReset()
        }
        test.runOnIdle { assertEquals(0,calls.size) }
    }

    private val phase=mutableStateOf(Phase.READY)
    private val connected=mutableStateOf(true)
    private val confirmed=mutableStateOf(false)
    private val cancel get()=test.onNodeWithText("Cancel before startup")
    private val remove get()=test.onNodeWithText("Remove prepared files")
    private val finish get()=test.onNodeWithText("Finish installation")
    private val check get()=test.onNodeWithText("Check installation")

    private val beforeStart=mutableStateOf(true)
    private val failed=mutableStateOf(false)
    private val writable=mutableStateOf(true)
    private fun status() {
        test.setContent { Theme { Page {
            FirstInstallStatus(phase.value,connected.value,ready.value,confirmed.value,
                { calls.add("check") },{ calls.add("pick") },writable=writable.value,
                canRemove=beforeStart.value,failedStartup=failed.value,preserve={ calls.add("preserve") },
                loadedVersion="0.3.2-dev") { keep ->
                calls.add(if(keep) "keep" else "remove")
            }
        } } }
    }

    @Test fun changedReservationsHideStartupAndFullCancellationUntilTheLiveCameraConfirms() {
        phase.value=Phase.RECHECK
        status()
        test.onNodeWithText("Before the first startup").assertDoesNotExist()
        cancel.assertDoesNotExist()
        finish.assertDoesNotExist()
        test.onNodeWithText("Remove installer only").performScrollTo().performClick()
        test.onNodeWithText("Upgrade never started or finished at 100%",substring=true).assertExists()
        test.onNodeWithText("Keep files").performClick()
        test.runOnIdle { confirmed.value=true }
        finish.assertExists()
        test.onNodeWithText("Remove installer only").assertDoesNotExist()
    }

    @Test fun reconnectedWithNoLogNeverOffersToRestartOrDeleteTheModule() {
        status()
        cancel.performScrollTo().performClick()
        test.runOnIdle { connected.value=false;beforeStart.value=false }
        remove.assertDoesNotExist()
        test.runOnIdle { connected.value=true }
        cancel.assertDoesNotExist()
        finish.assertDoesNotExist()
        test.onNodeWithText("Before the first startup").assertDoesNotExist()
        test.onNodeWithText("Check the camera after startup").assertExists()
        test.onNodeWithText("Remove installer only").performScrollTo().performClick()
        test.runOnIdle { connected.value=false }
        test.onNodeWithText("Clear installer only").assertDoesNotExist()
        test.runOnIdle { connected.value=true;failed.value=true }
        test.onNodeWithText("Hackmera didn’t start").assertExists()
        test.onNodeWithText("Remove installer only").performScrollTo().performClick()
        test.onNodeWithText("Clear installer only").performClick()
        test.runOnIdle { assertEquals(listOf("preserve"),calls) }
    }

    @Test fun interruptedCancellationRequiresTheSameWritableCameraAndFreshConfirmation() {
        phase.value=Phase.CANCELLING
        status()
        val resume=test.onNodeWithText("Finish cancellation")
        val cleanup=test.onNodeWithText("Finish cleanup")
        test.onNodeWithText("Cancellation interrupted").assertExists()
        test.onNodeWithText("Before the first startup").assertDoesNotExist()
        cancel.assertDoesNotExist()
        finish.assertDoesNotExist()
        test.onNodeWithText("Remove installer only").assertDoesNotExist()
        for(guard in listOf(connected,beforeStart,writable)) {
            resume.performScrollTo().performClick()
            cleanup.assertExists()
            test.runOnIdle { guard.value=false }
            cleanup.assertDoesNotExist()
            resume.assertDoesNotExist()
            test.runOnIdle { guard.value=true }
            cleanup.assertDoesNotExist()
        }
        test.runOnIdle { ready.value=false }
        resume.assertIsNotEnabled()
        test.runOnIdle { ready.value=true;assertEquals(0,calls.size) }
        resume.performScrollTo().performClick()
        cleanup.performClick()
        test.runOnIdle { assertEquals(listOf("remove"),calls) }
    }

    @Test fun readOnlyReselectionOffersPermissionInsteadOfCleanup() {
        status()
        cancel.performScrollTo().performClick()
        test.runOnIdle { writable.value=false }
        remove.assertDoesNotExist()
        cancel.assertDoesNotExist()
        test.runOnIdle { confirmed.value=true }
        finish.assertDoesNotExist()
        test.onNodeWithText("Allow changes to the card").assertExists()
        test.onNodeWithText("Choose camera drive").performScrollTo().performClick()
        test.runOnIdle { assertEquals(listOf("pick"),calls) }
    }

    @Test fun startupStepsAndExplicitCancellationNeverReportSuccess() {
        status()
        test.onNodeWithText("Installer copied and verified").assertExists()
        test.onNodeWithText("Hackmera is running").assertDoesNotExist()
        test.runOnIdle { ready.value=false }
        test.onNodeWithText("Installer copied and verified").assertDoesNotExist()
        test.onNodeWithText("Installation unconfirmed").assertExists()
        test.runOnIdle { ready.value=true }
        test.onNodeWithText("wait for Android to finish writing",substring=true).assertExists()
        test.onNodeWithText("hold Power for two seconds",substring=true).assertExists()
        test.onNodeWithText("Allow USB access",substring=true).assertExists()
        finish.assertDoesNotExist()
        check.performScrollTo().performClick()
        cancel.performScrollTo().performClick()
        test.onNodeWithText("Never do this if Upgrade started",substring=true).assertExists()
        test.onNodeWithText("Keep files").performClick()
        remove.assertDoesNotExist()
        test.runOnIdle { assertEquals(listOf("check"),calls) }
        cancel.performScrollTo().performClick()
        remove.performClick()
        test.runOnIdle { assertEquals(listOf("check","remove"),calls) }
    }

    @Test fun disconnectWithdrawsCancellationAndWaitsForTheOriginalCard() {
        status()
        cancel.performScrollTo().performClick()
        remove.assertExists()
        test.runOnIdle { connected.value=false }
        test.onNodeWithText("Waiting for your camera").assertExists()
        test.onNodeWithText("even if this Software screen is still open",substring=true).assertExists()
        cancel.assertDoesNotExist()
        remove.assertDoesNotExist()
        finish.assertDoesNotExist()
        test.onNodeWithText("Choose camera drive").performScrollTo().performClick()
        test.runOnIdle { connected.value=true }
        remove.assertDoesNotExist()
        test.runOnIdle { confirmed.value=true;phase.value=Phase.OTHER_CARD }
        test.onNodeWithText("Choose the original card").assertExists()
        finish.assertDoesNotExist()
        cancel.assertDoesNotExist()
        check.assertDoesNotExist()
        test.runOnIdle { assertEquals(listOf("pick"),calls) }
    }

    @Test fun liveConfirmationKeepsTheModuleEvenIfTheCameraConsumedTheInstaller() {
        status()
        cancel.performScrollTo().performClick()
        test.runOnIdle { confirmed.value=true }
        test.onNodeWithText("camera reports Hackmera 0.3.2-dev",substring=true).assertExists()
        remove.assertDoesNotExist()
        cancel.assertDoesNotExist()
        finish.performScrollTo().performClick()
        test.runOnIdle { phase.value=Phase.INTERRUPTED;confirmed.value=false }
        finish.assertDoesNotExist()
        test.onNodeWithText("Installation unconfirmed").assertExists()
        test.onNodeWithText("Before the first startup").assertDoesNotExist()
        test.runOnIdle { confirmed.value=true }
        cancel.assertDoesNotExist()
        finish.performScrollTo().performClick()
        test.runOnIdle { connected.value=false }
        finish.assertDoesNotExist()
        test.onNodeWithText("Hackmera is running").assertDoesNotExist()
        test.runOnIdle { assertEquals(listOf("keep","keep"),calls) }
    }

    @Test fun busyOrUnmatchedFilesPreventCleanupAndMismatchesOfferNoRetry() {
        status()
        cancel.performScrollTo().performClick()
        test.runOnIdle { ready.value=false }
        remove.assertDoesNotExist()
        cancel.assertIsNotEnabled()
        check.assertIsNotEnabled()
        test.runOnIdle { confirmed.value=true }
        finish.assertIsNotEnabled()
        for(state in listOf(Phase.CHECK_FILES,Phase.NONE)) {
            test.runOnIdle { ready.value=true;phase.value=state }
            test.onNodeWithText("Hackmera is running").assertDoesNotExist()
            remove.assertDoesNotExist()
            cancel.assertDoesNotExist()
            finish.assertDoesNotExist()
            check.assertDoesNotExist()
        }
        test.runOnIdle { assertEquals(0,calls.size) }
    }
}
