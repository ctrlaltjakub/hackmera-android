package computer.jakub.hackmera

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.RemoteKey
import computer.jakub.hackmera.camera.RemoteScreen
import computer.jakub.hackmera.camera.RemoteVideo
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic screens and a local exit callback. No USB manager or device. */
@RunWith(AndroidJUnit4::class) class RemoteExitUiTest {
    @get:Rule val test=createAndroidComposeRule<ComponentActivity>()
    private var screen by mutableStateOf<RemoteScreen?>(null)
    private var video by mutableStateOf(RemoteVideo.NONE)
    private var busy by mutableStateOf(false)
    private var note by mutableStateOf<String?>(null)
    private val sent=mutableListOf<RemoteKey>()
    private var exits=0
    private var retries=0

    @Test fun onlyAnExplicitFilesTapOnAnIdleCompatibleMenuLeavesRemoteForStorage() {
        var requests=0
        fun menu(tag:Int=0,locked:Boolean=false)=RemoteScreen(7,1,1,2,locked,0,0,ByteArray(25600),
            0x9e,0x31534d01,0x31564e48,shortcutTag=0x31534b48,shortcuts=0x1000,filesTag=tag)
        val files=0x31464d48
        screen=menu()
        test.setContent { Theme {
            RemoteContent(screen,busy,note,null,video,{ exits++ },{ retries++ },{ requests++ }) { key,_ -> sent.add(key) }
        } }
        val action=test.onNodeWithText("Switch to files")
        action.assertDoesNotExist()
        test.runOnIdle { screen=menu(files,locked=true) }
        action.assertDoesNotExist()
        test.runOnIdle { screen=menu(files);busy=true }
        action.assertDoesNotExist()
        test.runOnIdle { busy=false }
        action.assertIsDisplayed().assertIsEnabled().performClick()
        test.runOnIdle {
            assertEquals(1,requests)
            assertEquals(0,sent.size)
            assertEquals(0,exits)
            show(5)
        }
        action.assertDoesNotExist()
    }

    @Test fun fileSwitchWaitsForDetectionAndOffersAManualExitAfterTimeout() {
        var timedOut by mutableStateOf(false)
        test.setContent { Theme { WaitingForFiles(timedOut) { exits++ } } }
        test.onNodeWithText("Switching to files…").assertIsDisplayed()
        test.onNodeWithText("Keep the camera connected.").assertIsDisplayed()
        test.onNodeWithText("Switch to files").assertDoesNotExist()
        test.runOnIdle { timedOut=true }
        test.onNodeWithText("Still waiting for the drive").assertIsDisplayed()
        test.onNodeWithText("Try again").assertDoesNotExist()
        test.onNodeWithText("Close remote").performScrollTo().performClick()
        test.runOnIdle { assertEquals(1,exits) }
    }

    private fun show(mode:Int,controls:Int=0x82,locked:Boolean=false,result:Int=0) {
        val next=RemoteScreen(7,1,1,mode,locked,if(result==0) 0 else 1,result,ByteArray(25600),controls)
        screen=next
        video=video.observed(next,false)
        busy=false
    }

    private fun display() {
        test.setContent {
            Theme {
                RemoteContent(screen,busy,note,if(screen==null) "Disconnected" else null,video,
                    { exits++ },{ retries++ }) { key,_ ->
                    sent.add(key)
                    video=video.queued(key)
                    busy=true
                }
            }
        }
    }

    @Test fun waitForActualPictureBeforeEnablingButtons() {
        note="Allow USB access on this phone"
        test.setContent { Theme {
            RemoteContent(screen,busy,note,null,video,{ exits++ },{ retries++ }) { key,_ -> sent.add(key) }
        } }
        val progress=test.onNodeWithContentDescription("Connecting to camera")
        progress.assertIsDisplayed()
        test.onNodeWithText("Allow USB access on this phone").assertIsDisplayed()
        test.onNodeWithContentDescription("Shutter").assertIsNotEnabled()
        test.onNodeWithContentDescription("Close remote").assertIsEnabled()
        test.runOnIdle { note=null }
        test.onNodeWithText("Loading camera screen…").assertIsDisplayed()
        test.runOnIdle { show(2,0x9e) }
        progress.assertDoesNotExist()
        test.onNodeWithText("Loading camera screen…").assertDoesNotExist()
        test.onNodeWithContentDescription("Shutter").assertIsEnabled()
        test.runOnIdle { assertEquals(0,sent.size) }
    }

    @Test fun closeAndSystemBackOfferAnExitWithoutSendingShutter() {
        show(5)
        display()
        test.onNodeWithText("Tap Shutter to stop",substring=true).assertIsDisplayed()
        test.onNodeWithContentDescription("Close remote").performClick()
        test.onNodeWithText("Closing the remote won’t stop recording",substring=true).assertExists()
        test.onNodeWithText("Stay").performClick()
        test.runOnIdle {
            assertEquals(0,exits)
            test.activity.onBackPressedDispatcher.onBackPressed()
        }
        test.onNodeWithText("Close remote?").assertExists()
        test.onNodeWithText("Close remote").performClick()
        test.runOnIdle { assertEquals(1,exits);assertEquals(0,sent.size) }
    }

    @Test fun interruptedShutterShowsPhysicalStopGuidanceThroughRetry() {
        show(4)
        display()
        test.onNodeWithContentDescription("Shutter").performSemanticsAction(SemanticsActions.OnClick)
        test.onNodeWithContentDescription("Close remote").performClick()
        test.onNodeWithText("Close remote?").assertExists()
        test.runOnIdle { screen=null;busy=false }
        test.onNodeWithText("Close remote?").assertDoesNotExist()
        test.onNodeWithText("press the camera’s shutter once",substring=true).assertExists()
        test.onNodeWithText("Try again").performScrollTo().performClick()
        test.onNodeWithText("Wait for saving",substring=true).assertExists()
        test.onNodeWithText("Close remote").performScrollTo().performClick()
        test.runOnIdle {
            assertEquals(1,retries)
            assertEquals(1,exits)
            assertEquals(listOf(RemoteKey.SHUTTER),sent)
        }
    }

    @Test fun pendingStopNeverSuggestsAnotherShutterPress() {
        show(5)
        display()
        val shutter=test.onNodeWithContentDescription("Shutter")
        shutter.performSemanticsAction(SemanticsActions.OnClick)
        test.onNodeWithText("Don’t press Shutter again",substring=true).assertIsDisplayed()
        shutter.assertIsNotEnabled()
        test.runOnIdle { show(5,controls=0x80,locked=true,result=1) }
        test.onNodeWithText("Don’t press Shutter again",substring=true).assertIsDisplayed()
        test.onNodeWithText("press its shutter once",substring=true).assertDoesNotExist()
        shutter.assertIsNotEnabled()
        test.onNodeWithContentDescription("Remote help").performClick()
        test.onNodeWithText("Tap Shutter to stop recording.").assertDoesNotExist()
        test.onNodeWithText("press its shutter once",substring=true).assertDoesNotExist()
        test.runOnIdle { assertEquals(listOf(RemoteKey.SHUTTER),sent) }
    }

    @Test fun offlineHasNoWarningAndStoppedVideoCanCloseImmediately() {
        display()
        test.onNodeWithText("Check the camera screen",substring=true).assertDoesNotExist()
        test.runOnIdle { show(5,controls=0x80,locked=true) }
        test.onNodeWithText("If it’s still recording, press its shutter once",substring=true).assertIsDisplayed()
        test.onNodeWithContentDescription("Shutter").assertIsNotEnabled()
        test.runOnIdle { note="The screen changed. Try again." }
        test.onNodeWithText("If it’s still recording, press its shutter once",substring=true).assertIsDisplayed()
        test.runOnIdle { note=null;show(4) }
        test.onNodeWithContentDescription("Close remote").performClick()
        test.onNodeWithText("Close remote?").assertDoesNotExist()
        test.runOnIdle { assertEquals(1,exits);assertEquals(0,sent.size) }
    }
}
