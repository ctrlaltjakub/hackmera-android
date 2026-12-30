package computer.jakub.hackmera

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.OriginalProgram
import computer.jakub.hackmera.camera.OriginalStore
import computer.jakub.hackmera.ui.*
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class OriginalSourceTest {
    @get:Rule val test=createComposeRule()

    @Test fun anUnverifiedModuleOffersTwoLocalPathsWithoutWriting() {
        val actions=mutableListOf<String>()
        val busy=mutableStateOf<String?>(null)
        val ready=mutableStateOf(false)
        val error=mutableStateOf<String?>(null)
        test.setContent {
            Theme { Page {
                OtherSoftwareNotice("HACK.BIN could not be verified.",true)
                OriginalPanel(false,ready.value,busy.value,error.value,true,
                    {actions.add("download")},{actions.add("choose")},{actions.add("clear")})
            } }
        }
        test.onNodeWithText("Possible camera modification").assertIsDisplayed()
        test.onNodeWithText("Starting the camera could run",substring=true).assertExists()
        test.onNodeWithText("Back up the card first",substring=true).assertExists()
        test.onNodeWithText("Don’t copy it to the card",substring=true).assertExists()
        val download=test.onNodeWithText("Download from GitHub")
        val own=test.onNodeWithText("Use my original file")
        test.runOnIdle { Assert.assertTrue(actions.isEmpty()) }
        own.performScrollTo().performClick()
        test.runOnIdle { error.value="Wrong program." }
        test.onNodeWithText("Wrong program.").performScrollTo().assertIsDisplayed()
        download.performScrollTo().performClick()
        test.runOnIdle { busy.value="Verifying…" }
        download.assertDoesNotExist()
        own.assertDoesNotExist()
        test.runOnIdle { ready.value=true; busy.value=null; error.value=null }
        test.onNodeWithText("Verified Kodak v008").performScrollTo().assertIsDisplayed()
        test.onNodeWithText("Back up & update").assertDoesNotExist()
        test.onNodeWithText("Remove copy from phone").performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(listOf("choose","download","clear"),actions) }
    }

    @Test fun sourceDetailsExplainTheReferenceWithoutOpeningTheBrowserOrChangingFiles() {
        val requests=mutableListOf<String>()
        val handler=object:UriHandler {
            override fun openUri(uri:String) { requests.add(uri);error("No browser") }
        }
        test.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) {
                Theme { Page {
                    OtherSoftwareNotice("Possible traces of another camera modification.",false)
                    OriginalPanel(false,true,null,null,true,{error("download")},{error("choose")},{error("remove")})
                } }
            }
        }
        test.onNodeWithText("Starting the camera could run",substring=true).assertDoesNotExist()
        test.onNodeWithText("Deleting files can leave",substring=true).assertExists()
        test.onNodeWithText("Source and file details").performScrollTo().performClick()
        test.onNodeWithText("independent of Kodak",substring=true).assertExists()
        test.onNodeWithText("leaving out personal settings and photos",substring=true).assertExists()
        test.onNodeWithText(OriginalProgram.DIGEST).performScrollTo().assertIsDisplayed()
        test.runOnIdle { Assert.assertTrue(requests.isEmpty()) }
        test.onNodeWithText("View the GitHub source").performScrollTo().performClick()
        test.runOnIdle { Assert.assertEquals(listOf(OriginalStore.SOURCE),requests) }
        test.onNodeWithText(OriginalStore.SOURCE).performScrollTo().assertIsDisplayed()
        test.onNodeWithText("Hide file details").performScrollTo().performClick()
        test.onNodeWithText(OriginalProgram.DIGEST).assertDoesNotExist()
    }

    @Test fun restoreExplainsWhyAReferenceIsDifferentAndDoesNotTriggerNetwork() {
        test.setContent {
            Theme { Page {
                OriginalPanel(true,false,null,null,false,{error("download")},{error("choose")},{error("remove")})
            } }
        }
        test.onNodeWithText("version your camera shipped with",substring=true).assertExists()
        test.onNodeWithText("Download from GitHub").assertIsNotEnabled()
        test.onNodeWithText("Use my original file").assertIsNotEnabled()
    }
}
