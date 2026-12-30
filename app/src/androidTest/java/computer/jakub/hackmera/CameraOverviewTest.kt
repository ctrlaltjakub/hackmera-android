package computer.jakub.hackmera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class CameraOverviewTest {
    @get:Rule val test=createComposeRule()
    private var reading by mutableStateOf<Int?>(null)
    private var disconnected=false
    private var opened=false
    private fun show() {
        test.setContent {
            Theme { Page {
                CameraOverview("Hackmera 0.3.3-dev",reading,
                    listOf("Photos" to 38,"RAW" to 2,"Videos" to 1),
                    "30 GB free · about 12000 more shots",true,{disconnected=true},{opened=true})
            } }
        }
    }

    @Test fun remoteStepsMatchTheRunningVersion() {
        var version by mutableStateOf<String?>("0.3.6-dev")
        var waiting by mutableStateOf(false)
        test.setContent { Theme { RemoteGuide(version,waiting) {} } }
        test.onNodeWithText("Waiting for Remote…").assertDoesNotExist()
        test.runOnIdle { waiting=true }
        test.onNodeWithText("Waiting for Remote…").assertIsDisplayed()
        test.onNodeWithText("hold Up and plug",substring=true).assertExists()
        test.onNodeWithText("REMOTE - CONNECT USB",substring=true).assertDoesNotExist()
        test.runOnIdle { version=computer.jakub.hackmera.camera.HybridKit.VERSION }
        test.onNodeWithText("REMOTE - CONNECT USB",substring=true).assertExists()
        test.onNodeWithText("within 20 seconds",substring=true).assertExists()
        test.onNodeWithText("Then tap Open remote.").assertExists()
        test.onNodeWithText("hold Up and plug",substring=true).assertDoesNotExist()
        test.onNodeWithText("Tap Down",substring=true).assertDoesNotExist()
        test.onNodeWithText("Need help?").performClick()
        test.onNodeWithText("Tap Down",substring=true).assertExists()
        test.runOnIdle {version=null}
        test.onNodeWithText("0.3.6",substring=true).assertDoesNotExist()
        test.onNodeWithText("Need help?").performClick()
        test.onNodeWithText("0.3.6",substring=true).assertExists()
    }

    @Test fun largeTextOpensHelpInViewAndReturnsToTheGuide() {
        test.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,1.65f)) {
                Theme { RemoteGuide("0.3.7-dev",waiting=true) {} }
            }
        }
        test.onNodeWithText("Need help?").performClick()
        test.onNodeWithText("If the USB screen",substring=true).assertIsDisplayed()
        test.onNodeWithText("At SELECT MODE",substring=true).assertDoesNotExist()
        test.onNodeWithText("Back to steps").performClick()
        test.onNodeWithText("Turn on the unplugged camera.").assertIsDisplayed()
    }

    @Test fun guideNeverSuggestsUnpluggingDuringATransfer() {
        var ready by mutableStateOf(false)
        test.setContent { Theme { RemoteGuide("0.3.7-dev",ready=ready) {} } }
        test.onNodeWithText("Keep the camera connected",substring=true).assertIsDisplayed()
        test.onNodeWithText("Unplug",substring=true).assertDoesNotExist()
        test.runOnIdle { ready=true }
        test.onNodeWithText("Unplug",substring=true).assertExists()
        test.onNodeWithText("REMOTE - CONNECT USB").assertExists()
        test.onNodeWithText("0.3.",substring=true).assertDoesNotExist()
        test.onNodeWithText("Original Kodak",substring=true).assertDoesNotExist()
        test.onNodeWithText("Stop recording",substring=true).assertDoesNotExist()
    }

    @Test fun remoteArrivalBringsOpenIntoViewAndWaitsForATap() {
        var count by mutableIntStateOf(0)
        var opening by mutableStateOf(false)
        var calls=0
        test.setContent { Theme { Box(Modifier.height(240.dp)) {
            Page(scrollKey=count>0) {
                Title("hackmera")
                if(count>0) RemotePanel(count,true,opening) { calls++;opening=true }
                repeat(24) { Copy("Item $it") }
            }
        } } }
        test.onNodeWithText("Item 23").performScrollTo()
        test.runOnIdle { count=1 }
        test.onNodeWithText("Remote detected").assertIsDisplayed()
        test.runOnIdle { assertEquals(0,calls) }
        val open=test.onNodeWithText("Open remote")
        open.assertIsDisplayed().performClick()
        open.assertDoesNotExist()
        test.onNodeWithText("Opening remote…").assertIsDisplayed()
        test.runOnIdle { opening=false }
        open.assertIsDisplayed()
        test.runOnIdle { count=2 }
        open.assertDoesNotExist()
        test.onNodeWithText("Multiple cameras detected").assertIsDisplayed()
        test.runOnIdle { assertEquals(1,calls) }
    }

    @Test fun noEstimatedLevelFromTheCardOrAfterLossOfStatus() {
        show()
        fun battery()=test.onAllNodes(hasContentDescription("Camera battery",substring=true))
        battery().assertCountEquals(0)
        for(bars in 0..3) {
            test.runOnIdle { reading=bars }
            battery().assertCountEquals(1)
            test.onNodeWithContentDescription("Camera battery, $bars of 3 bars").assertIsDisplayed()
        }
        for(n in listOf(255,4,-1,null)) {
            test.runOnIdle { reading=n }
            battery().assertCountEquals(0)
        }
    }

    @Test fun narrowLayoutAndLargeTextKeepTheBatteryCountsAndActionsReachable() {
        test.setContent {
            val density=LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density,1.8f)) {
                Theme { Box(Modifier.width(320.dp)) { Page {
                    CameraOverview("Hackmera 0.3.3-dev",3,
                        listOf("Photos" to 9876,"RAW" to 8765,"Videos" to 7654),
                        "1 GB free",true,{disconnected=true},{opened=true})
                } } }
            }
        }
        test.onNodeWithContentDescription("Camera battery, 3 of 3 bars")
            .performScrollTo().assertIsDisplayed().assertWidthIsAtLeast(37.dp)
        for(value in listOf("9876","8765","7654")) test.onNodeWithText(value).performScrollTo().assertIsDisplayed()
        test.onNodeWithText("Disconnect").performScrollTo().performClick()
        test.onNodeWithText("Open gallery").performScrollTo().performClick()
        test.runOnIdle { assertTrue(opened && disconnected) }
    }

    @Test fun oneCameraSummaryHasBothActionsAndNoDiagnosticText() {
        show()
        test.onNodeWithText("Charmera").assertIsDisplayed()
        test.onAllNodesWithText("Hackmera 0.3.3-dev",ignoreCase=true).assertCountEquals(1)
        for(t in listOf("38","2","1","RAW","Photos","Videos","30 GB free"))
            test.onNodeWithText(t,substring=t=="30 GB free",ignoreCase=true).assertIsDisplayed()
        for(t in listOf("clock","startup","USB · Live","board","sensor","display","JPG"))
            test.onAllNodesWithText(t,substring=true,ignoreCase=true).assertCountEquals(0)
        test.onNodeWithText("Open gallery").performClick()
        test.onNodeWithText("Disconnect").performClick()
        test.runOnIdle { assertTrue(opened && disconnected) }
    }
}
