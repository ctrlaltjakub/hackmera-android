package computer.jakub.hackmera

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.ui.*
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class UnsupportedTest {
    @get:Rule val test=createComposeRule()

    @Test fun twoContributionPathsOnlyAfterTap() {
        val calls=mutableListOf<String>()
        val fake=object: UriHandler {
            override fun openUri(uri:String) { calls.add(uri) }
        }
        test.setContent {
            CompositionLocalProvider(LocalUriHandler provides fake) {
                Theme { Page { UnsupportedHardware(false) } }
            }
        }
        test.onNodeWithText("Unsupported hardware").assertIsDisplayed()
        test.onNodeWithText("Help add support for your Charmera").assertExists()
        test.onNodeWithText("Develop support for your hardware version and contribute your code.").assertExists()
        test.onNodeWithText("If you don’t know how, email me").assertHasClickAction()
        test.onNodeWithText("jakubfleites@gmail.com").performScrollTo().assertIsDisplayed()
        Assert.assertTrue(calls.isEmpty())
        test.onNodeWithText("Contribute on GitHub").performScrollTo().performClick()
        test.onNodeWithText("jakubfleites@gmail.com").performScrollTo().performClick()
        Assert.assertEquals(listOf("https://github.com/ctrlaltjakub/hackmera-firmware","mailto:jakubfleites@gmail.com"),calls)
    }
}
