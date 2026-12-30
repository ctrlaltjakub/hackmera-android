package computer.jakub.hackmera

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import computer.jakub.hackmera.camera.*
import computer.jakub.hackmera.film.Simulation
import computer.jakub.hackmera.film.neutral
import androidx.compose.foundation.layout.Column
import computer.jakub.hackmera.ui.CameraLibrary
import computer.jakub.hackmera.ui.SyncPanel
import computer.jakub.hackmera.ui.SimulationRow
import computer.jakub.hackmera.ui.Theme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class CameraLibraryTest {
    @get:Rule val test=createComposeRule()
    private val source=Simulation.example().copy(name="Été")
    private val camera=CardFormat.decode(CardFormat(listOf(source),Preferences(),BuildFamily.EARLY).encode()).films.single()
    private val edited=source.copy(values=neutral)
    private var phone by mutableStateOf(listOf(edited))
    private var card by mutableIntStateOf(1)
    private var active:Simulation?=null
    private var copies=0

    @Test fun removingACameraCopyCanLeavePreferenceEditsOnThePhone() {
        val cfg=CardFormat(listOf(camera),Preferences(),BuildFamily.EARLY)
        var saved:List<Simulation>?=null
        test.setContent { Theme { Column {
            SyncPanel("linked",cfg,phone,cfg.settings.copy(raw=true),true,null,null,{ enabled,remove ->
                SimulationRow(camera,true,{},{},onCamera=true,canRemove=enabled) { remove(camera.cardId) }
            },simulationsOnly={ saved=it }) { fail("Unexpected settings change") }
        } } }
        test.onNodeWithContentDescription("Remove ${camera.name} from camera").performClick()
        test.onNodeWithText("Remove ${camera.name} from this camera.",substring=true).assertExists()
        test.onNodeWithText("Include settings edits").assertExists()
        test.onNodeWithText("Changed settings").assertDoesNotExist()
        test.onNodeWithText("Save to camera").performClick()
        test.runOnIdle { assertEquals(emptyList<Simulation>(),saved) }
    }

    @Test fun readOnlyExportShowsNoCameraWriteActionAndRequiresReview() {
        val cfg=CardFormat(listOf(camera),Preferences(),BuildFamily.EARLY)
        var exported:List<Simulation>?=null
        test.setContent { Theme { Column {
            SyncPanel("read",cfg,emptyList(),cfg.settings,true,null,null,{_,_->},exportOnly=true) { exported=it }
        } } }
        test.onNodeWithText("Review & export").performClick()
        test.onNodeWithText("Export camera settings").assertExists()
        test.onNodeWithText("Save to camera").assertDoesNotExist()
        test.runOnIdle { assertNull(exported) }
        test.onNodeWithText("Save ZIP").assertIsEnabled().performClick()
        test.runOnIdle { assertEquals(listOf(camera),exported) }
    }

    @Test fun cameraRemovalReviewsOneCopyAndCannotFollowACardSwap() {
        val other=Simulation("Other")
        val config=CardFormat(listOf(camera,other),Preferences(),BuildFamily.EARLY)
        var saved:List<Simulation>?=null
        test.setContent {
            Theme { Column {
                SyncPanel(card.toString(),config,phone,config.settings,true,null,null,{ enabled,remove ->
                    for(f in config.films) SimulationRow(f,true,{},{},onCamera=true,canRemove=enabled) {remove(f.cardId)}
                }) { saved=it }
            } }
        }
        val remove=test.onNodeWithContentDescription("Remove ${camera.name} from camera")
        val confirm=test.onNodeWithText("Save to camera")
        remove.performClick()
        test.onNodeWithText("Remove ${camera.name} from this camera.",substring=true).assertExists()
        confirm.assertIsEnabled()
        test.runOnIdle { assertNull(saved); card++ }
        confirm.assertDoesNotExist()
        remove.performClick()
        test.onNodeWithText("Back").performClick()
        test.onNodeWithText("Review & sync").performClick()
        confirm.assertIsNotEnabled()
        test.onNodeWithText("Back").performClick()
        remove.performClick()
        confirm.assertIsEnabled().performClick()
        test.runOnIdle { assertEquals(listOf(other),saved);assertEquals(listOf(edited),phone) }
    }

    private fun library() {
        test.setContent {
            Theme {
                CameraLibrary(card,phone,open={ item,duplicate ->
                    val selected=if(duplicate) item.copy(id="copy"+(++copies)) else item
                    if(item !in phone) phone=phone+selected
                    active=selected
                }) { pick ->
                    TextButton(onClick={pick(camera)}) { Text("Camera row") }
                }
            }
        }
    }

    private fun pick() { test.onNodeWithText("Camera row").performClick() }

    @Test fun cancelAndOpenPhoneKeepEditsAndRepeatedCameraChoicesReuseTheSavedCopy() {
        library()
        pick()
        test.onNodeWithText("Choose a version").assertIsDisplayed()
        test.onNodeWithText("Cancel").performClick()
        test.runOnIdle { assertNull(active);assertEquals(listOf(edited),phone) }
        pick()
        test.onNodeWithText("Open phone version").performScrollTo().performClick()
        test.runOnIdle { assertSame(edited,active);assertEquals(listOf(edited),phone) }
        pick()
        test.onNodeWithText("Save camera copy").performScrollTo().performClick()
        val saved=test.runOnIdle {
            assertEquals(1,copies)
            assertNotEquals(camera.cardId,phone.last().cardId)
            assertEquals(camera.copy(id=phone.last().id),phone.last())
            assertSame(phone.last(),active)
            phone.last()
        }
        repeat(2) {
            pick()
            test.onNodeWithText("Save camera copy").assertDoesNotExist()
            test.onNodeWithText("Open saved camera copy").performScrollTo().performClick()
            test.runOnIdle {
                assertSame(saved,active)
                assertEquals(listOf(edited,saved),phone)
                assertEquals(1,copies)
            }
        }
    }

    @Test fun matchingPhonePixelsRetainTheirFullPrecisionAcrossDifferentIds() {
        val existing=source.copy(id="imported")
        assertNotEquals(existing.icon,camera.icon)
        phone=listOf(edited,existing)
        library()
        pick()
        test.onNodeWithText("Open saved camera copy").performScrollTo().performClick()
        test.runOnIdle {
            assertSame(existing,active)
            assertEquals(source.icon,active!!.icon)
            phone=listOf(existing,source)
        }
        pick()
        test.onNodeWithText("Choose a version").assertDoesNotExist()
        test.runOnIdle {
            assertSame(source,active)
            assertEquals(0,copies)
            phone=listOf(existing)
        }
        pick()
        test.runOnIdle { assertSame(existing,active);assertEquals(listOf(existing),phone) }
    }

    @Test fun aDifferentNameOrPixelDoesNotCountAsTheSavedCopy() {
        val artwork=source.icon.toMutableList().apply { this[0]=0xffff0000.toInt() }
        val newer=source.copy(icon=artwork)
        phone=listOf(newer,newer.copy(id="different_icon"),source.copy(name="Winter",id="different_name"))
        library()
        pick()
        test.onNodeWithText("Open saved camera copy").assertDoesNotExist()
        test.onNodeWithText("Save camera copy").performScrollTo().performClick()
        test.runOnIdle {
            assertEquals(1,copies)
            assertSame(newer,phone.first())
            assertEquals(camera.icon,active!!.icon)
        }
    }

    @Test fun cardAndLibraryChangesDismissStaleChoicesAndFirstImportRetainsTheLink() {
        library()
        pick()
        test.onNodeWithText("Save camera copy").assertExists()
        test.runOnIdle { card++ }
        test.onNodeWithText("Choose a version").assertDoesNotExist()
        pick()
        test.runOnIdle { phone=emptyList() }
        test.onNodeWithText("Choose a version").assertDoesNotExist()
        test.runOnIdle { assertNull(active) }
        repeat(2) { pick() }
        test.runOnIdle {
            assertEquals(0,copies)
            assertEquals(listOf(camera),phone)
            assertSame(camera,active)
        }
    }
}
