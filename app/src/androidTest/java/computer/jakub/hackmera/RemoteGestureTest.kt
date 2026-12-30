package computer.jakub.hackmera

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.RemoteKey
import computer.jakub.hackmera.camera.RemoteScreen
import computer.jakub.hackmera.ui.RemoteFace
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real pointer sequences against the remote surface, without a USB device. */
@RunWith(AndroidJUnit4::class) class RemoteGestureTest {
    @get:Rule val test=createComposeRule()
    private fun screen(frame:Int,mode:Int,hash:Int,session:Int=7,controls:Int=0,menuTag:Int=0,
                       navigationTag:Int=0,locked:Boolean=false,galleryPlace:Int=0)=
        RemoteScreen(session,frame,hash,mode,locked,0,0,ByteArray(25600) { hash.toByte() },
            controls,menuTag,navigationTag,galleryPlace)

    private val sent=mutableListOf<Triple<Int,RemoteKey,Boolean>>()
    private var current by mutableStateOf(screen(1,2,10))

    private fun display() {
        test.setContent {
            val shown=current
            Theme {
                RemoteFace(shown,false,null,{}) { key,held ->
                    sent.add(Triple(shown.frame,key,held))
                }
            }
        }
    }

    private fun redraw(next:RemoteScreen) {
        test.runOnIdle { current=next }
        test.waitForIdle()
    }

    @Test fun topShortcutBoundsDoNotPaintOverTheBackgroundWhenDisabled() {
        current=screen(1,2,10,controls=0x9e,menuTag=0x31534d03,navigationTag=0x31564e48)
        display()
        fun background(key:RemoteKey)=test.onNodeWithTag("body/"+key.name).captureToImage().toPixelMap().let {
            it[it.width/2,it.height/4]
        }
        val back=background(RemoteKey.BACK)
        val shutter=background(RemoteKey.SHUTTER)
        test.onNodeWithContentDescription("Shutter").assertIsEnabled()
        redraw(screen(2,6,11,controls=0xac,navigationTag=0x31564e48,galleryPlace=0x10000))
        test.onNodeWithContentDescription("Shutter").assertIsNotEnabled()
        assertEquals(back,background(RemoteKey.BACK))
        assertEquals(shutter,background(RemoteKey.SHUTTER))
    }

    @Test fun slowBackAndStopSendOneTapOnReleaseAndCancelIfTheTargetChanges() {
        val nav=0x31564e48
        fun playing(frame:Int)=screen(frame,6,frame,controls=0xa2,navigationTag=nav,galleryPlace=0x0403002f)
        current=playing(1)
        display()
        val back=test.onNodeWithContentDescription("Back").assertIsEnabled()
        assertFalse(SemanticsActions.OnLongClick in back.fetchSemanticsNode().config)
        back.performTouchInput { down(center) }
        redraw(playing(2))
        test.runOnIdle { assertTrue(sent.isEmpty()) }
        back.performTouchInput { advanceEventTime(2200);up() }
        test.onNodeWithTag("body/SHUTTER").performTouchInput { longClick(durationMillis=2200) }
        test.runOnIdle {
            assertEquals(listOf(Triple(1,RemoteKey.BACK,false),Triple(2,RemoteKey.SHUTTER,false)),sent)
            sent.clear()
        }
        back.performTouchInput { down(center) }
        redraw(screen(3,6,3,controls=0xa2,navigationTag=nav,galleryPlace=0x3002f))
        back.performTouchInput { advanceEventTime(2200);up() }
        test.onNodeWithTag("body/BACK").performTouchInput { down(center);advanceEventTime(2200);cancel() }
        redraw(screen(4,5,4,controls=0x82))
        val shutter=test.onNodeWithContentDescription("Shutter").assertIsEnabled()
        shutter.performTouchInput { longClick(durationMillis=2200) }
        shutter.performTouchInput { down(center) }
        redraw(screen(5,4,5,controls=0xa2))
        shutter.performTouchInput { advanceEventTime(2200);up() }
        shutter.performTouchInput { longClick(durationMillis=2200) }
        test.runOnIdle { assertEquals(listOf(Triple(4,RemoteKey.SHUTTER,false)),sent) }
    }

    @Test fun limitedPhotoHasBackInsteadOfPowerAndDoesNotCaptureOnHold() {
        current=screen(1,3,10,controls=0xae)
        display()
        test.onNodeWithContentDescription("Power").assertDoesNotExist()
        test.onNodeWithTag("body/POWER").assertDoesNotExist()
        test.onNodeWithText("Taps only",substring=true).assertDoesNotExist()
        for(label in listOf("Back to menu","Shutter","Up","Down")) {
            val node=test.onNodeWithContentDescription(label).assertIsEnabled().assertHasClickAction()
            assertFalse(SemanticsActions.OnLongClick in node.fetchSemanticsNode().config)
            node.performTouchInput { longClick(durationMillis=2200) }
        }
        val play=test.onNodeWithContentDescription("Play").assertIsNotEnabled()
        assertFalse(SemanticsActions.OnClick in play.fetchSemanticsNode().config)
        play.performTouchInput { click() }
        test.onNodeWithTag("body/PLAY").performTouchInput { click() }
        test.runOnIdle {
            assertEquals(listOf(Triple(1,RemoteKey.BACK,false)),sent)
            sent.clear()
        }
        test.onNodeWithContentDescription("Back to menu").performSemanticsAction(SemanticsActions.OnClick)
        test.onNodeWithTag("body/BACK").performTouchInput { click() }
        test.runOnIdle { assertEquals(List(2) { Triple(1,RemoteKey.BACK,false) },sent) }
        test.onNodeWithContentDescription("Remote help").performClick()
        test.onNodeWithText("Tap Shutter to take a photo.").assertExists()
        test.onNodeWithText("Tap Up or Down to change the look.").assertExists()
        test.onNodeWithText("Tap Back to menu",substring=true).assertExists()
        test.onNodeWithText("Hold",substring=true).assertDoesNotExist()
        test.onNodeWithText("power",substring=true,ignoreCase=true).assertDoesNotExist()
    }

    @Test fun photoHoldOpensQuickSettingsOnceAndNeverTurnsIntoAnArrowTap() {
        fun photo(frame:Int)=screen(frame,3,frame,controls=0xbe,navigationTag=0x31564e48)
        current=photo(1)
        display()
        val upKey=test.onNodeWithContentDescription("Up").assertIsEnabled()
        val play=test.onNodeWithContentDescription("Play").assertIsEnabled()
        assertEquals("open Gallery",play.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        assertEquals("open Quick settings",upKey.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
        for(label in listOf("Down","Shutter","Play","Back to menu")) {
            val node=test.onNodeWithContentDescription(label)
            assertFalse(SemanticsActions.OnLongClick in node.fetchSemanticsNode().config)
            node.performTouchInput { longClick(durationMillis=2200) }
        }
        test.runOnIdle {
            assertEquals(listOf(Triple(1,RemoteKey.BACK,false)),sent)
            sent.clear()
        }
        for((i,button) in listOf(upKey,test.onNodeWithTag("body/UP")).withIndex()) {
            button.performTouchInput { down(center) }
            redraw(photo(i+2))
            button.performTouchInput { advanceEventTime(800);up() }
            test.runOnIdle {
                assertEquals(listOf(Triple(i+1,RemoteKey.UP,true)),sent)
                sent.clear()
            }
        }
        upKey.performSemanticsAction(SemanticsActions.OnLongClick)
        upKey.performTouchInput { click() }
        play.performTouchInput { click() }
        test.runOnIdle {
            assertEquals(listOf(Triple(3,RemoteKey.UP,true),Triple(3,RemoteKey.UP,false),
                Triple(3,RemoteKey.PLAY,false)),sent)
        }
        test.onNodeWithContentDescription("Remote help").performClick()
        test.onNodeWithText("Tap Play to open Gallery.").assertExists()
        test.onNodeWithText("Hold Up to open Quick settings.").assertExists()
        test.onNodeWithText("Hold Play",substring=true).assertDoesNotExist()
    }

    @Test fun navigationActionsFollowTheSelectedScreenAndCancelOnAChange() {
        current=screen(1,2,10,controls=0x9e,menuTag=0x31534d03,navigationTag=0x31564e48)
        display()
        val play=test.onNodeWithContentDescription("Play")
        val shutter=test.onNodeWithContentDescription("Shutter")
        for(button in listOf(play,shutter))
            assertEquals("open Quick settings",button.assertIsEnabled().fetchSemanticsNode()
                .config[SemanticsActions.OnClick].label)
        redraw(screen(2,11,10,controls=0xbc,navigationTag=0x31564e48))
        shutter.assertIsNotEnabled()
        val back=test.onNodeWithContentDescription("Back").assertIsEnabled()
        assertEquals("return to Photo",back.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        play.performTouchInput { down(center) }
        redraw(screen(3,11,11,controls=0xbc,navigationTag=0x31564e48))
        play.performTouchInput { up() }
        test.onNodeWithContentDescription("Remote help").performClick()
        test.onNodeWithText("Tap Up or Down to choose a setting.").assertExists()
        test.onNodeWithText("Tap Play to change the selected setting.").assertExists()
        test.onNodeWithText("Tap Back to return to Photo.").assertExists()
        test.onNodeWithText("Got it").performClick()
        redraw(screen(4,11,11,controls=0xac,navigationTag=0x31564e48))
        play.assertIsNotEnabled()
        test.onNodeWithText("Tap Play to change",substring=true).assertDoesNotExist()
        redraw(screen(5,6,12,controls=0xac,navigationTag=0x31564e48,galleryPlace=0x10000))
        play.assertIsNotEnabled()
        shutter.assertIsNotEnabled()
        test.onNodeWithContentDescription("Up").assertIsEnabled()
        back.assertIsEnabled()
        redraw(screen(6,6,13,controls=0xae,navigationTag=0x31564e48,galleryPlace=0x30001))
        shutter.assertIsEnabled().performTouchInput { down(center) }
        redraw(screen(7,6,14,controls=0xae,navigationTag=0x31564e48,galleryPlace=0x30001))
        shutter.performTouchInput { up() }
        test.runOnIdle { assertTrue(sent.isEmpty()) }
        test.onNodeWithContentDescription("Remote help").performClick()
        test.onNodeWithText("Tap Shutter to play the selected video.").assertExists()
        test.onNodeWithText("Tap Up or Down to browse the gallery.").assertExists()
        test.onNodeWithText("delete",substring=true,ignoreCase=true).assertDoesNotExist()
    }

    @Test fun oneFileGalleryHidesBrowsingHintsAndStillOffersBackOrPlayVideo() {
        current=screen(1,6,10,controls=0xa0,navigationTag=0x31564e48,galleryPlace=0x10000)
        display()
        for(movie in listOf(false,true)) {
            if(movie) redraw(screen(2,6,11,controls=0xa2,navigationTag=0x31564e48,galleryPlace=0x30000))
            for(label in listOf("Play","Up","Down"))
                test.onNodeWithContentDescription(label).assertIsNotEnabled()
            test.onNodeWithContentDescription("Back").assertIsEnabled()
            val shutter=test.onNodeWithContentDescription("Shutter")
            if(movie) shutter.assertIsEnabled() else shutter.assertIsNotEnabled()
            test.onNodeWithContentDescription("Remote help").performClick()
            test.onNodeWithText("browse the gallery",substring=true).assertDoesNotExist()
            test.onNodeWithText("Tap Back to leave Gallery.").assertExists()
            val hint=test.onNodeWithText("Tap Shutter to play the selected video.")
            if(movie) hint.assertExists() else hint.assertDoesNotExist()
            test.onNodeWithText("Got it").performClick()
        }
    }

    @Test fun motionPreservesVideoTapsButChangingPlaybackOrFileCancelsThem() {
        fun video(frame:Int,hash:Int,place:Int)=
            screen(frame,6,hash,controls=0xa2,navigationTag=0x31564e48,galleryPlace=place)
        val playing=0x04030002
        val paused=0x0c030002
        current=video(1,10,playing)
        display()
        val shutter=test.onNodeWithContentDescription("Shutter").assertIsEnabled()
        val back=test.onNodeWithContentDescription("Back").assertIsEnabled()
        test.onNodeWithText("Tap Shutter to pause the video").assertExists()
        assertEquals("pause the video",shutter.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        for(label in listOf("Play","Up","Down"))
            test.onNodeWithContentDescription(label).assertIsNotEnabled()
        shutter.performTouchInput { down(center) }
        redraw(video(2,11,playing))
        shutter.performTouchInput { up() }
        back.performTouchInput { down(center) }
        redraw(video(3,12,playing))
        back.performTouchInput { up() }
        test.runOnIdle {
            assertEquals(listOf(Triple(1,RemoteKey.SHUTTER,false),Triple(2,RemoteKey.BACK,false)),sent)
            sent.clear()
        }
        shutter.performTouchInput { down(center) }
        redraw(video(4,12,paused))
        shutter.performTouchInput { up() }
        test.onNodeWithText("Tap Shutter to resume the video").assertExists()
        assertEquals("resume the video",shutter.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        val body=test.onNodeWithTag("body/SHUTTER")
        body.performTouchInput { down(center) }
        redraw(video(5,12,paused+1))
        body.performTouchInput { up() }
        test.runOnIdle { assertTrue(sent.isEmpty()) }
        test.onNodeWithContentDescription("Remote help").performClick()
        test.onNodeWithText("Tap Shutter to resume the video.").assertExists()
        test.onNodeWithText("Tap Back to stop playback and return to Gallery.").assertExists()
    }

    @Test fun olderGalleryIsViewOnlyEvenWhenTheCameraReportsLocked() {
        current=screen(1,6,10,controls=0x80,locked=true)
        display()
        test.onNodeWithText("View only",substring=true).assertIsDisplayed()
        test.onNodeWithText("Camera busy").assertDoesNotExist()
        for(label in listOf("Up","Down","Shutter","Play","Back"))
            test.onNodeWithContentDescription(label).assertIsNotEnabled()
    }

    @Test fun changingControlsCancelTouchesAndKeepThePreviewVisible() {
        current=screen(1,4,10,controls=0xa2)
        display()
        val shutter=test.onNodeWithContentDescription("Shutter")
        shutter.performTouchInput { down(center) }
        redraw(screen(2,4,10,controls=0x82))
        shutter.performTouchInput { up() }
        test.runOnIdle { assertTrue(sent.isEmpty()) }
        test.onNodeWithContentDescription("Back to menu").assertIsNotEnabled()
        shutter.assertIsEnabled().performTouchInput { click() }
        test.runOnIdle { assertEquals(listOf(Triple(2,RemoteKey.SHUTTER,false)),sent) }
        redraw(screen(3,5,10,controls=0xa2)) // Back is invalid during recording.
        test.onNodeWithContentDescription("Camera screen · Recording").assertIsDisplayed()
        test.onNodeWithText("View only",substring=true).assertIsDisplayed()
        for(label in listOf("Back to menu","Shutter","Up","Down","Play"))
            test.onNodeWithContentDescription(label).assertIsNotEnabled()
        redraw(screen(4,5,10,controls=0x82))
        shutter.assertIsEnabled()
        test.onNodeWithContentDescription("Remote help").performClick()
        test.onNodeWithText("Tap Shutter to stop recording.").assertExists()
        test.onNodeWithText("Tap Back to menu",substring=true).assertDoesNotExist()
    }

    @Test fun bothPlayTargetsSurviveAPulseButCancelWhenTheCursorMovesEvenOnIdenticalPixels() {
        fun menu(frame:Int,hash:Int,cursor:Int)=screen(frame,2,hash,controls=0x9e,menuTag=0x31534d00+cursor)
        current=menu(1,10,1)
        display()
        val outer=test.onNodeWithContentDescription("Play")
        val embedded=test.onNodeWithTag("body/PLAY")
        for((i,button) in listOf(outer,embedded).withIndex()) {
            val frame=1+2*i
            button.performTouchInput { down(center) }
            redraw(menu(frame+1,11+i,1+i))
            button.performTouchInput { up() }
            test.runOnIdle {
                assertEquals(listOf(Triple(frame,RemoteKey.PLAY,false)),sent)
                sent.clear()
            }
            button.performTouchInput { down(center) }
            redraw(menu(frame+2,11+i,2-i))
            button.performTouchInput { up() }
            test.runOnIdle { assertTrue(sent.isEmpty()) }
        }
    }

    @Test fun restrictedMenuWithoutAnIdStillCancelsOnRedrawAndUnknownIdsStayViewOnly() {
        current=screen(1,2,10,controls=0x9e)
        display()
        val play=test.onNodeWithContentDescription("Play")
        play.performTouchInput { down(center) }
        redraw(screen(2,2,11,controls=0x9e))
        play.performTouchInput { up() }
        redraw(screen(3,2,11,controls=0x8c,menuTag=0x31534d03))
        test.onNodeWithContentDescription("Up").assertIsEnabled()
        play.assertIsNotEnabled()
        test.onNodeWithContentDescription("Shutter").assertIsNotEnabled()
        redraw(screen(4,2,11,controls=0x9e,menuTag=0x31534d04))
        test.onNodeWithContentDescription("Camera screen · Menu").assertIsDisplayed()
        test.onNodeWithText("View only",substring=true).assertIsDisplayed()
        for(label in listOf("Shutter","Play","Up","Down"))
            test.onNodeWithContentDescription(label).assertIsNotEnabled()
        test.onNodeWithTag("body/PLAY").performTouchInput { click() }
        test.runOnIdle { assertTrue(sent.isEmpty()) }
    }

    @Test fun physicalMenuSelectionChangeCancelsBothPlayTargets() {
        display()
        val outer=test.onNodeWithContentDescription("Play")
        val embedded=test.onNodeWithTag("body/PLAY")
        for((i,button) in listOf(outer,embedded).withIndex()) {
            button.performTouchInput { down(center) }
            redraw(screen(2+i,2,11+i))
            button.performTouchInput { up() }
            test.runOnIdle { assertTrue(sent.isEmpty()) }
            button.performTouchInput { click() }
            test.runOnIdle {
                assertEquals(listOf(Triple(2+i,RemoteKey.PLAY,false)),sent)
                sent.clear()
            }
        }
    }

    @Test fun previewRedrawAllowsHoldBoundToFrameAtTouchDown() {
        current=screen(1,3,10)
        display()
        val upKey=test.onNodeWithContentDescription("Up")
        // A redraw before pressing must update the callback for the next press.
        redraw(screen(2,3,11))
        upKey.performTouchInput { down(center) }
        redraw(screen(3,3,12))
        upKey.performTouchInput { advanceEventTime(800);up() }
        test.runOnIdle { assertEquals(listOf(Triple(2,RemoteKey.UP,true)),sent) }
    }

    @Test fun identicalScreenInANewSessionCancelsShutter() {
        current=screen(1,3,10)
        display()
        val shutter=test.onNodeWithContentDescription("Shutter")
        shutter.performTouchInput { down(center) }
        redraw(screen(2,3,10,session=8))
        shutter.performTouchInput { up() }
        test.runOnIdle { assertTrue(sent.isEmpty()) }
    }
}
