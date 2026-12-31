package computer.jakub.hackmera

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.ui.*
import computer.jakub.hackmera.update.AppRelease
import computer.jakub.hackmera.update.AppUpdateState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class AppUpdatePanelTest {
    @get:Rule val test=createComposeRule()
    private val current=AppUpdateState(installed="0.1.0-alpha13",development=false)
    private val release=AppRelease("0.1.0-alpha14","https://example.invalid","",9_300_000,"Check for updates in Settings.")
    private val offer=current.copy(available=release,checked=true)
    private val state=mutableStateOf(current)
    private val block=mutableStateOf<String?>(null)
    private val calls=mutableListOf<String>()

    private fun show(initial:AppUpdateState=current) {
        state.value=initial
        test.setContent {
            Theme { Page {
                SettingsIcon(state.value,"Settings")
                AppUpdatePanel(state.value,block.value,
                    check={ calls.add("check") }, update={ calls.add("update") },dismissError={ calls.add("dismiss") })
            } }
        }
    }

    @Test fun manualChecksAndNotesNeverStartTheDownload() {
        show()
        test.onNode(hasStateDescription("App update available")).assertDoesNotExist()
        test.onNodeWithText("Check now").performScrollTo().performClick()
        test.runOnIdle { state.value=current.copy(checking=true) }
        test.onNodeWithText("Checking for updates…").assertExists()
        test.onNodeWithText("Check now").assertDoesNotExist()
        test.runOnIdle { state.value=current.copy(checked=true) }
        test.onNodeWithText("Hackmera is up to date.").assertExists()
        test.runOnIdle { state.value=offer }
        test.onNode(hasStateDescription("App update available")).assertExists()
        test.onNodeWithText("0.1.0-alpha13 → 0.1.0-alpha14").assertExists()
        test.onNodeWithText(release.notes).assertDoesNotExist()
        test.onNodeWithText("What’s new").performScrollTo().performClick()
        test.onNodeWithText(release.notes).performScrollTo().assertIsDisplayed()
        test.onNodeWithText("What’s new").performScrollTo().performClick()
        test.onNodeWithText(release.notes).assertDoesNotExist()
        assertEquals(listOf("check"),calls)
        test.runOnIdle { block.value="Finish the camera software steps first." }
        test.onNodeWithText(block.value!!).assertExists()
        test.onNodeWithText("Update Hackmera").assertIsNotEnabled()
        test.runOnIdle { block.value=null }
        test.onNodeWithText("Update Hackmera").performScrollTo().assertIsEnabled().performClick()
        assertEquals(listOf("check","update"),calls)
    }

    @Test fun transferPermissionAndInstallReplaceTheStartButtonUntilRetry() {
        show(offer.copy(progress=35))
        fun assertStep(text:String) {
            test.onNodeWithText(text).assertExists()
            test.onNodeWithText("Update Hackmera").assertDoesNotExist()
        }
        assertStep("Downloading update · 35%")
        test.runOnIdle { state.value=offer.copy(progress=100) }
        assertStep("Verifying update…")
        test.runOnIdle { state.value=offer.copy(waitingForPermission=true) }
        assertStep("Allow installs from Hackmera, then return here.")
        test.runOnIdle { state.value=offer.copy(installing=true) }
        assertStep("Confirm the update in Android…")
        test.runOnIdle { state.value=offer.copy(error="Installation cancelled.") }
        test.onNodeWithText("Installation cancelled.").assertExists()
        test.onNodeWithContentDescription("Dismiss update message").performScrollTo().performClick()
        test.onNodeWithText("Update Hackmera").assertIsEnabled()
        test.onNodeWithContentDescription("Check for app updates").performScrollTo().performClick()
        test.runOnIdle { state.value=current.copy(checked=true,error="Check your connection.") }
        test.onNodeWithText("Hackmera is up to date.").assertDoesNotExist()
        test.onNodeWithText("Try again").performScrollTo().performClick()
        assertEquals(listOf("dismiss","check","check"),calls)
    }

    @Test fun developmentBuildNeverOffersPublicInstallOrDot() {
        show(offer.copy(development=true))
        test.onNodeWithText("Development build",substring=true).assertExists()
        test.onNodeWithText("Check now").assertDoesNotExist()
        test.onNodeWithText("Update Hackmera").assertDoesNotExist()
        test.onNode(hasStateDescription("App update available")).assertDoesNotExist()
    }
}
