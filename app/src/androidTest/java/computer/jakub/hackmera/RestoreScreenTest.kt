package computer.jakub.hackmera

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.HybridRestore.Phase
import computer.jakub.hackmera.ui.*
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class RestoreScreenTest {
    @get:Rule val test=createComposeRule()

    @Test fun changingTheConnectionForgetsBothApprovals() {
        val link=mutableStateOf("first")
        var count=0
        test.setContent { Theme { Page {
            RestoreReview(link.value,true) { accepted,charged,owner->
                Assert.assertTrue(accepted && charged && !owner)
                count++
            }
        } } }
        val run=test.onNodeWithText("Back up & prepare restore")
        val boxes=test.onAllNodes(isToggleable()).assertCountEquals(2)
        run.performScrollTo().assertIsNotEnabled()
        boxes[0].performScrollTo().performClick()
        run.assertIsNotEnabled()
        boxes[1].performScrollTo().performClick()
        run.assertIsEnabled()
        test.runOnIdle { link.value="other" }
        boxes[0].assertIsOff()
        boxes[1].assertIsOff()
        run.assertIsNotEnabled()
        boxes[1].performScrollTo().performClick()
        boxes[0].performScrollTo().performClick()
        run.performScrollTo().performClick()
        run.assertIsNotEnabled()
        test.runOnIdle { Assert.assertEquals(1,count) }
    }

    @Test fun diagnosticRestoreRequiresANewDecisionForThisConnectionAndProgram() {
        val link=mutableStateOf("first")
        val owner=mutableStateOf(false)
        var calls=0
        test.setContent { Theme { Page {
            RestoreReview(link.value,true,owner.value) { accepted,charged,diagnostic->
                Assert.assertTrue(accepted && charged && diagnostic)
                calls++
            }
        } } }
        val run=test.onNodeWithText("Back up & prepare restore")
        val boxes=test.onAllNodes(isToggleable())
        boxes[0].performScrollTo().performClick()
        boxes[1].performScrollTo().performClick()
        run.assertIsEnabled()
        test.runOnIdle { owner.value=true }
        test.onNodeWithText("Experimental restore test").assertExists()
        boxes.assertCountEquals(3)
        for(i in 0..2) boxes[i].assertIsOff()
        for(i in 0..1) boxes[i].performScrollTo().performClick()
        run.assertIsNotEnabled()
        boxes[2].performScrollTo().performClick()
        run.assertIsEnabled()
        test.runOnIdle { link.value="other" }
        for(i in 0..2) boxes[i].assertIsOff()
        run.assertIsNotEnabled()
        for(i in 0..2) boxes[i].performScrollTo().performClick()
        run.performScrollTo().performClick()
        run.assertIsNotEnabled()
        test.runOnIdle { Assert.assertEquals(1,calls) }
    }

    @Test fun ownerConfirmationIsSeparateFromCleanupAndCannotFollowAnotherConnection() {
        val link=mutableStateOf("first")
        var count=0
        test.setContent { Theme { Page {
            RestoreStatus(Phase.READY,true,true,{},{error("ordinary cleanup")},{},
                confirmOwner={count++},connection=link.value)
        } } }
        val confirm=test.onNodeWithText("Confirm restore & remove files")
        confirm.assertIsNotEnabled()
        test.onNodeWithText("Clear without confirming").assertExists()
        test.onNode(isToggleable()).performScrollTo().performClick()
        confirm.assertIsEnabled()
        test.runOnIdle { link.value="other" }
        confirm.assertIsNotEnabled()
        test.onNode(isToggleable()).assertIsOff().performScrollTo().performClick()
        confirm.performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(1,count) }
    }

    @Test fun completedCleanupNeedsFreshConfirmationOnTheNewConnection() {
        val link=mutableStateOf("first")
        var count=0
        test.setContent { Theme { Page {
            RestoreStatus(Phase.INTERRUPTED,true,true,{},{error("ordinary cleanup")},{},
                confirmOwner={count++},connection=link.value)
        } } }
        test.onNodeWithText("Restore files removed").assertExists()
        test.onNodeWithText("Clear interrupted copy").assertDoesNotExist()
        val confirm=test.onNodeWithText("Confirm restore")
        confirm.assertIsNotEnabled()
        test.onNode(isToggleable()).performScrollTo().performClick()
        confirm.assertIsEnabled()
        test.runOnIdle { link.value="other" }
        confirm.assertIsNotEnabled()
        test.onNode(isToggleable()).assertIsOff().performScrollTo().performClick()
        confirm.performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(1,count) }
    }

    @Test fun ownerReceiptProtectsCleanupUntilTheConnectionCanBeConfirmed() {
        val pending=mutableStateOf(false)
        val seen=mutableStateOf(false)
        val eligible=mutableStateOf(false)
        val phase=mutableStateOf(Phase.READY)
        val canStart=mutableStateOf(false)
        var checks=0
        test.setContent { Theme { Page {
            RestoreStatus(phase.value,true,true,{checks++},{error("ordinary cleanup")},{},
                canStart=canStart.value,ownerPending=pending.value,sawConnection=seen.value,
                confirmOwner=if(eligible.value) ({error("unconfirmed restore")}) else null)
        } } }
        // Ordinary cleanup is unchanged. An open dialog must not survive
        // recognition of an owner receipt, even on the same connection.
        test.onNodeWithText("Remove restore files").performScrollTo().performClick()
        test.onNodeWithText("Clear restore").assertExists()
        test.runOnIdle { pending.value=true }
        test.onNodeWithText("Waiting to confirm restore").assertExists()
        test.onNodeWithText("reconnect with this app open",substring=true).assertExists()
        for(label in listOf("Clear restore","Remove restore files","Clear without confirming",
            "Confirm restore & remove files","Cancel prepared restore"))
            test.onNodeWithText(label).assertDoesNotExist()
        test.onNodeWithText("Check again").performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(1,checks);seen.value=true }
        test.onNodeWithText("Choose camera drive").assertExists()
        test.onNodeWithText("Remove restore files").assertDoesNotExist()
        test.runOnIdle { eligible.value=true }
        test.onNodeWithText("Waiting to confirm restore").assertDoesNotExist()
        test.onNodeWithText("Confirm restore & remove files").assertIsNotEnabled()
        test.onNode(isToggleable()).performScrollTo().performClick()
        test.onNodeWithText("Confirm restore & remove files").assertIsEnabled()
        test.runOnIdle { eligible.value=false;phase.value=Phase.INTERRUPTED }
        test.onNodeWithText("Waiting to confirm restore").assertExists()
        test.onNodeWithText("Clear interrupted copy").assertDoesNotExist()
        test.runOnIdle { eligible.value=true }
        test.onNodeWithText("Confirm restore").assertIsNotEnabled()
        test.runOnIdle { eligible.value=false;canStart.value=true;phase.value=Phase.READY }
        test.onNodeWithText("Cancel prepared restore").assertExists()
        test.onNodeWithText("Waiting to confirm restore").assertDoesNotExist()
    }

    @Test fun reconnectNeverGrantsCleanupConsent() {
        val connected=mutableStateOf(true)
        var calls=0
        test.setContent { Theme { Page {
            RestoreStatus(Phase.READY,connected.value,true,{},{calls++},{})
        } } }
        val remove=test.onNodeWithText("Remove restore files")
        val confirm=test.onNodeWithText("Clear restore")
        test.onNodeWithText("Kodak restore file verified").assertExists()
        remove.performScrollTo().performClick()
        confirm.assertExists()
        test.runOnIdle { connected.value=false }
        confirm.assertDoesNotExist()
        remove.assertDoesNotExist()
        test.onNodeWithText("Choose camera drive").assertExists()
        test.runOnIdle { connected.value=true }
        confirm.assertDoesNotExist()
        test.runOnIdle { Assert.assertEquals(0,calls) }
        remove.performScrollTo().performClick()
        confirm.performClick()
        test.runOnIdle { Assert.assertEquals(1,calls) }
    }

    @Test fun lossOfHardwareProofHidesStartupInstructions() {
        val safe=mutableStateOf(true)
        test.setContent { Theme { Page {
            RestoreStatus(Phase.READY,true,true,{},{},{},canStart=safe.value)
        } } }
        test.onNodeWithText("Start the restore").assertExists()
        test.onNodeWithText("Cancel prepared restore").performScrollTo().performClick()
        test.onNodeWithText("Clear restore").assertExists()
        test.runOnIdle { safe.value=false }
        test.onNodeWithText("Clear restore").assertDoesNotExist()
        test.onNodeWithText("Start the restore").assertDoesNotExist()
        test.onNodeWithText("Remove restore files").assertExists()
    }

    @Test fun offerNoDeletionOnChangedCardOrDamagedFile() {
        val phase=mutableStateOf(Phase.OTHER_CARD)
        test.setContent { Theme { Page {
            RestoreStatus(phase.value,true,true,{},{error("cleanup")},{})
        } } }
        test.onNodeWithText("Choose camera drive").assertExists()
        test.onNodeWithText("Remove restore files").assertDoesNotExist()
        test.runOnIdle { phase.value=Phase.CHECK_FILES }
        test.onNodeWithText("Check again").assertExists()
        test.onNodeWithText("Clear interrupted copy").assertDoesNotExist()
        test.runOnIdle { phase.value=Phase.INTERRUPTED }
        test.onNodeWithText("Clear interrupted copy").performScrollTo().performClick()
        test.onNodeWithText("Keep files").performClick()
        test.onNodeWithText("Clear restore").assertDoesNotExist()
    }
}
