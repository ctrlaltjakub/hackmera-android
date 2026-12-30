package computer.jakub.hackmera

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.ViewModelProvider
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class SoftwareTest {
    @get:Rule val test=createAndroidComposeRule<MainActivity>()

    // These are disconnected-state checks. A saved test folder can reopen
    // automatically when another test has exercised the Android picker.
    private var title="Connect your Charmera"
    @Before fun disconnected() {
        test.runOnIdle {
            val hub=ViewModelProvider(test.activity)[Hub::class.java]
            if(hub.saved!=null) {
                hub.disconnect()
                title="Camera disconnected"
            }
        }
        test.waitForIdle()
    }

    @Test fun brandFits() {
        val image=test.onNodeWithContentDescription("hackmera 1995").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val title=test.onNodeWithText(this.title).fetchSemanticsNode().boundsInRoot
        Assert.assertTrue("Camera mark $image overlaps title $title",image.bottom<title.top)
        Assert.assertEquals(image.width*28/66,image.height,1.1f)
        Assert.assertEquals(test.onRoot().fetchSemanticsNode().boundsInRoot.center.x,image.center.x,1.5f)
    }

    @Test fun neverOfferAWriteForAnUnknownBoard() {
        test.onNodeWithText("Camera software").performScrollTo().performClick()
        for((action,heading) in listOf(
            "Install" to "Installing Hackmera",
            "Update" to "Updating Hackmera",
            "Restore" to "Restoring Kodak software"
        )) {
            test.onNodeWithText(action).performScrollTo().performClick()
            test.onNodeWithText("Risk of permanent damage").assertIsDisplayed()
            test.onNodeWithText(heading).performScrollTo().assertIsDisplayed()
            test.onNodeWithText("Back up & update").assertDoesNotExist()
            test.onNodeWithText("Choose camera drive").performScrollTo().assertIsDisplayed()
        }
        test.onNodeWithContentDescription("Back to camera").performScrollTo().performClick()
        test.onNodeWithText("Camera software").assertExists()
    }
}
