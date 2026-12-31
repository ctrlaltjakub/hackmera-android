package computer.jakub.hackmera

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import computer.jakub.hackmera.camera.Entry
import computer.jakub.hackmera.media.Item
import computer.jakub.hackmera.ui.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Synthetic identities and dialog callbacks only. No drive or phone storage access. */
class GalleryCopiesTest {
    @get:Rule val test=createComposeRule()
    private val jpeg=Item(Entry("DCIM/PICT0001.JPG","jpeg",150,42),local=File("phone-jpeg"),digest="1".repeat(64))
    private val raw=Item(Entry("RAW/PICT0001.DNG","raw",1024,42),local=File("phone-raw"),digest="2".repeat(64))
    private val matched=mapOf(jpeg.key to ImportCheck(jpeg.digest,true))

    @Test fun matchingPhonePhotoNeverOffersToCopyWhileCheckingOrAfterVerification() {
        val checks=mutableStateOf<Map<String,ImportCheck>?>(null)
        test.setContent {
            Theme { ViewerReturn(true,checks.value,emptyMap(),jpeg,true,true) { fail("Unexpected copy") } }
        }
        val send=test.onNodeWithText("Copy to camera")
        send.assertDoesNotExist()
        test.runOnIdle { checks.value=matched }
        test.onNodeWithText("On camera").assertExists()
        send.assertDoesNotExist()
        test.runOnIdle { checks.value=emptyMap() }
        send.assertDoesNotExist()
        test.runOnIdle { checks.value=mapOf(jpeg.key to ImportCheck(jpeg.digest,false)) }
        send.assertIsEnabled()
        test.runOnIdle { checks.value=null }
        send.assertDoesNotExist()
    }

    @Test fun returningTheMissingRawIncludesItsJpegInTheIdentityCheck() {
        val pairs=mapOf(jpeg.key to raw,raw.key to jpeg)
        val checks=mutableStateOf(matched)
        var transfer:CameraReturn?=null
        test.setContent {
            Theme { ViewerReturn(true,checks.value,pairs,jpeg,true,true) { transfer=it } }
        }
        val send=test.onNodeWithText("Copy missing RAW to camera")
        send.assertDoesNotExist()
        test.runOnIdle { checks.value=matched+(raw.key to ImportCheck(raw.digest,false)) }
        send.performClick()
        test.runOnIdle {
            assertEquals(listOf(raw),transfer?.missing)
            assertEquals(listOf(jpeg,raw),transfer?.originals)
            checks.value=matched+(raw.key to ImportCheck(raw.digest,true))
        }
        send.assertDoesNotExist()
        test.onNodeWithText("JPEG and RAW on camera").assertExists()
    }

    @Test fun sharedRemovalRequiresExplicitChoiceAndUsesTheVerifiedSubset() {
        val phone=RemovalSummary(listOf(jpeg.file.name,raw.file.name),1174,false,true)
        val camera=RemovalSummary(listOf(jpeg.file.name),150,false,false)
        val writable=mutableStateOf(true)
        var result:Pair<Boolean,Boolean>?=null
        test.setContent {
            Theme {
                GalleryRemovalDialog(phone,camera,false,true,writable.value,{}) { p,c -> result=p to c }
            }
        }
        test.onNodeWithText("Phone · 2 files",substring=true).assertExists()
        test.onNodeWithText("Camera · 1 file",substring=true).assertExists()
        val confirm=test.onNodeWithText("Delete")
        confirm.assertIsNotEnabled()
        for((label,expected) in listOf("Phone only" to (true to false),"Camera only" to (false to true),"Both" to (true to true))) {
            test.onNodeWithText(label).performScrollTo().performClick()
            test.onNodeWithText(label).assertIsSelected()
            confirm.assertIsEnabled().performClick()
            test.runOnIdle { assertEquals(expected,result) }
        }
        test.runOnIdle { writable.value=false }
        confirm.assertIsNotEnabled()
        test.onNodeWithText("Phone only").performScrollTo().performClick()
        confirm.assertIsEnabled()
    }

    @Test fun pairedRawChoicePreservesJpegsAndCancellationNeverDeletes() {
        val plan=RemovalSummary(listOf(raw.file.name),1024,false,false)
        var cancelled=false
        test.setContent {
            Theme { GalleryRemovalDialog(plan,plan,true,true,true,{cancelled=true}) { _,_-> fail("Cancelled") } }
        }
        test.onNodeWithText("Your JPEG photos stay in place.").assertExists()
        test.onNodeWithText("Delete RAW only").assertIsNotEnabled()
        test.onNodeWithText("Both").performScrollTo().performClick()
        test.onNodeWithText("Delete RAW only").assertIsEnabled()
        test.onNodeWithText("Cancel").performClick()
        test.runOnIdle { assertTrue(cancelled) }
    }

    @Test fun reusedNamesOnDifferentDevicesRemainDistinctAndOnlyPhoneRemovalWarnsAboutSyncedCopies() {
        val phone=RemovalSummary(listOf(jpeg.file.name),150,false,false,listOf("one"))
        val camera=phone.copy(contents=listOf("two"))
        test.setContent {
            Theme {
                GalleryRemovalDialog(phone,camera,false,true,true,{},syncGallery=true) { _,_-> fail("Cancelled") }
            }
        }
        test.onNodeWithText("Phone · 1 file",substring=true).assertExists()
        test.onNodeWithText("Camera · 1 file",substring=true).assertExists()
        val warning=test.onNodeWithText("synced copies",substring=true)
        test.onNodeWithText("Camera only").performScrollTo().performClick()
        warning.assertDoesNotExist()
        test.onNodeWithText("Phone only").performScrollTo().performClick()
        warning.assertExists()
    }
}
